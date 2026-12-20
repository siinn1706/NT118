package vn.uit.healthos.feature.profile.report

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferencesRepository
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.data.session.UserDataCleanup
import vn.uit.healthos.core.network.ApiResult
import vn.uit.healthos.core.network.apiCall
import vn.uit.healthos.feature.home.HomeRepository
import vn.uit.healthos.feature.hydration.HydrationDao
import vn.uit.healthos.feature.meals.MealsRepository
import vn.uit.healthos.feature.meds.DoseCacheDao
import vn.uit.healthos.feature.meds.MedsRepository
import vn.uit.healthos.feature.ppg.PpgRepository
import vn.uit.healthos.feature.profile.ProfileRepository
import vn.uit.healthos.feature.safety.SafetyPreferences
import vn.uit.healthos.feature.steps.StepCounterRepository
import vn.uit.healthos.feature.widget.ServerHydrationBaselineStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class PdfExportSource {
    /** Rendered by the backend Celery/WeasyPrint worker and streamed via `/v1/reports/export-pdf/{id}/file`. */
    SERVER,

    /** Device was offline; rendered immediately on-device via [LocalClinicalPdfRenderer]. */
    LOCAL_OFFLINE,

    /** Online export failed or exceeded the 6-second timeout cap; rendered immediately on-device. */
    LOCAL_FALLBACK,
}

data class ExportedPdfResult(
    val file: File,
    val contentUri: Uri?,
    val displayFileName: String,
    val period: ReportPeriod,
    val source: PdfExportSource,
    val sizeBytes: Long,
)

/**
 * Coordinates one-tap clinical health summary PDF export with a hybrid online-first / instant-offline-fallback
 * architecture and strict cross-account PHI cleanup (`[RT#14]`).
 *
 * - Every exported PDF lands in a brand-new random UUID directory `cacheDir/reports/<uuid>/healthos-summary-<period>-<date>.pdf`.
 * - Online WeasyPrint requests are hard-capped at 6 seconds (backoff `1s -> 1.5s -> 2s`) before falling back in `< 0.5s`
 *   to [LocalClinicalPdfRenderer].
 * - Every `content://` URI granted through [FileProvider] is tracked and explicitly revoked via
 *   `revokeUriPermission` alongside recursive deletion of `cacheDir/reports/` on sign-out, account switch, AND
 *   session expiry.
 */
@Singleton
class HealthReportPdfExporter internal constructor(
    private val reportsApi: ReportsApi,
    private val json: Json,
    private val tokenStore: TokenStore,
    private val reportsRootDir: File,
    private val isOnlineCheck: () -> Boolean,
    private val buildLocalModel: suspend (ReportPeriod, LocalDate, ZoneId) -> LocalClinicalReportModel,
    private val renderLocalPdf: suspend (LocalClinicalReportModel, File) -> File,
    private val uriForFile: (File) -> Uri?,
    private val revokeUriGrant: (Uri) -> Unit,
    private val revokeFileGrant: (File) -> Unit,
    private val delayFn: suspend (Long) -> Unit = ::delay,
    private val uuidProvider: () -> String = { UUID.randomUUID().toString() },
    private val todayProvider: () -> LocalDate = { LocalDate.now(ZoneId.systemDefault()) },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onlineTimeoutMs: Long = ONLINE_TOTAL_TIMEOUT_MS,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        reportsApi: ReportsApi,
        json: Json,
        tokenStore: TokenStore,
        profileRepository: ProfileRepository,
        safetyPreferences: SafetyPreferences,
        preferencesRepository: AppPreferencesRepository,
        stepCounterRepository: StepCounterRepository,
        hydrationDao: HydrationDao,
        hydrationBaselineStore: ServerHydrationBaselineStore,
        mealsRepository: MealsRepository,
        medsRepository: MedsRepository,
        doseCacheDao: DoseCacheDao,
        ppgRepository: PpgRepository,
        homeRepository: HomeRepository,
        localRenderer: LocalClinicalPdfRenderer,
    ) : this(
        reportsApi = reportsApi,
        json = json,
        tokenStore = tokenStore,
        reportsRootDir = File(context.cacheDir, REPORTS_DIR_NAME),
        isOnlineCheck = { isNetworkConnected(context) },
        buildLocalModel = { period, today, zone ->
            val fromDate = today.minusDays(period.days - 1L)
            val profileSnapshot = profileRepository.cachedProfile.first()?.value
            val safetyLocal = safetyPreferences.current()
            val cachedContacts = safetyPreferences.cachedContacts()
            val prefs = preferencesRepository.current()
            val steps = stepCounterRepository.observeRecentDays(limit = period.days + 1).first()
            val hydration = hydrationDao.dailyTotalsInRange(fromDate.toString(), today.toString())
            val todayBaselineMl = hydrationBaselineStore.observeBaselineFor(today).first()
            val cachedMeals = mealsRepository.cachedWeek.first()?.value.orEmpty()
            val todayPendingMeals = mealsRepository.observeTodayPendingMeals().first()
            val medsCache = medsRepository.cachedPlans.first()?.value
            val cachedDoses = doseCacheDao.getAll()
            val latestPpg = ppgRepository.observeLatestHeartRate().first()
            val cachedDashboard = homeRepository.observeCached().first()

            LocalClinicalReportBuilder.build(
                profile = profileSnapshot?.profile,
                healthGoal = profileSnapshot?.healthGoal,
                safetyLocal = safetyLocal,
                cachedContacts = cachedContacts,
                preferences = prefs,
                dailySteps = steps,
                hydrationTotals = hydration,
                todayServerHydrationBaselineMl = todayBaselineMl,
                cachedMeals = cachedMeals,
                todayPendingMeals = todayPendingMeals,
                medsCache = medsCache,
                cachedDoses = cachedDoses,
                latestPpg = latestPpg,
                cachedDashboard = cachedDashboard,
                period = period,
                today = today,
                zone = zone,
                now = Instant.now(),
            )
        },
        renderLocalPdf = { model, file -> localRenderer.render(model, file) },
        uriForFile = { file -> FileProvider.getUriForFile(context, fileProviderAuthority(context), file) },
        revokeUriGrant = { uri ->
            runCatching { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        },
        revokeFileGrant = { file ->
            runCatching {
                val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
                context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        },
    )

    private val cleanupMutex = Mutex()
    private var cleanupEpoch: Long = 0L
    private val trackedUris = LinkedHashSet<Uri>()
    private val trackedFiles = LinkedHashSet<File>()

    suspend fun export(period: ReportPeriod): ExportedPdfResult = withContext(ioDispatcher) {
        val startUserId = tokenStore.current()?.userId
            ?: throw CancellationException("No active session for PDF export")
        val startEpoch = cleanupMutex.withLock { cleanupEpoch }

        val zone = zoneProvider()
        val today = todayProvider()
        val fileName = buildFileName(period, today)
        val exportDir = File(reportsRootDir, uuidProvider())
        val targetFile = File(exportDir, fileName)

        suspend fun isSessionValid(): Boolean =
            cleanupMutex.withLock {
                cleanupEpoch == startEpoch && tokenStore.current()?.userId == startUserId
            }

        suspend fun discardExportDirLocked() {
            runCatching { revokeFileGrant(targetFile) }
            if (exportDir.exists()) {
                exportDir.deleteRecursively()
            }
            if (reportsRootDir.isDirectory && reportsRootDir.listFiles().isNullOrEmpty()) {
                reportsRootDir.delete()
            }
        }

        try {
            if (!exportDir.mkdirs() && !exportDir.isDirectory) {
                throw IOException("Unable to create PDF cache directory: ${exportDir.absolutePath}")
            }

            val online = isOnlineCheck()
            val source: PdfExportSource = if (online) {
                val serverSucceeded = tryExportOnline(period, targetFile)
                if (serverSucceeded) {
                    PdfExportSource.SERVER
                } else {
                    // Wipe any partial online file before checking session validity for local fallback.
                    if (targetFile.exists()) targetFile.delete()
                    if (!isSessionValid()) {
                        throw CancellationException("Session ended before local PDF fallback")
                    }
                    val model = buildLocalModel(period, today, zone)
                    if (!isSessionValid()) {
                        throw CancellationException("Session ended while preparing local PDF fallback")
                    }
                    if (!exportDir.exists() && !exportDir.mkdirs() && !exportDir.isDirectory) {
                        throw IOException("Unable to create PDF cache directory: ${exportDir.absolutePath}")
                    }
                    renderLocalPdf(model, targetFile)
                    PdfExportSource.LOCAL_FALLBACK
                }
            } else {
                val model = buildLocalModel(period, today, zone)
                if (!isSessionValid()) {
                    throw CancellationException("Session ended while preparing offline PDF")
                }
                if (!exportDir.exists() && !exportDir.mkdirs() && !exportDir.isDirectory) {
                    throw IOException("Unable to create PDF cache directory: ${exportDir.absolutePath}")
                }
                renderLocalPdf(model, targetFile)
                PdfExportSource.LOCAL_OFFLINE
            }

            val uri = cleanupMutex.withLock {
                if (cleanupEpoch != startEpoch || tokenStore.current()?.userId != startUserId) {
                    discardExportDirLocked()
                    throw CancellationException("Session ended before PDF export completed")
                }
                val resolvedUri = uriForFile(targetFile)
                trackedFiles += targetFile
                if (resolvedUri != null) trackedUris += resolvedUri
                resolvedUri
            }
            ExportedPdfResult(
                file = targetFile,
                contentUri = uri,
                displayFileName = fileName,
                period = period,
                source = source,
                sizeBytes = targetFile.length(),
            )
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                cleanupMutex.withLock { discardExportDirLocked() }
            }
            throw e
        } catch (e: Exception) {
            withContext(NonCancellable) {
                cleanupMutex.withLock { discardExportDirLocked() }
            }
            throw e
        }
    }

    /**
     * Revokes every tracked `content://` read grant (plus any leftover files on disk from earlier processes) and
     * recursively deletes `cacheDir/reports/`. Called on sign-out, account switch, AND session expiry.
     */
    suspend fun cleanupAll() = withContext(ioDispatcher) {
        cleanupMutex.withLock {
            cleanupEpoch++
            val urisToRevoke = LinkedHashSet<Uri>(trackedUris)
            trackedUris.clear()

            val filesToRevoke = LinkedHashSet<File>(trackedFiles)
            trackedFiles.clear()

            if (reportsRootDir.exists()) {
                reportsRootDir.walkBottomUp()
                    .filter { it.isFile }
                    .forEach { file ->
                        filesToRevoke += file
                        runCatching { uriForFile(file) }.getOrNull()?.let { urisToRevoke += it }
                    }
            }

            urisToRevoke.forEach { uri ->
                runCatching { revokeUriGrant(uri) }
            }
            filesToRevoke.forEach { file ->
                runCatching { revokeFileGrant(file) }
            }

            if (reportsRootDir.exists()) {
                reportsRootDir.deleteRecursively()
            }
        }
    }

    private suspend fun tryExportOnline(period: ReportPeriod, targetFile: File): Boolean {
        val outcome = try {
            withTimeoutOrNull(onlineTimeoutMs) {
                requestPollAndDownload(period, targetFile)
            }
        } catch (_: TimeoutCancellationException) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Online PDF export failed; falling back to local renderer", e)
            false
        }
        return outcome == true
    }

    private suspend fun requestPollAndDownload(period: ReportPeriod, targetFile: File): Boolean {
        val created = apiCall(json) {
            reportsApi.requestPdfExport(
                ReportExportRequestBody(
                    period = period.apiValue,
                    sections = ReportExportRequestBody.DEFAULT_SECTIONS,
                    locale = "vi",
                    // A deliberate one-tap clinical export must carry the same emergency
                    // profile and medication data as the offline renderer.
                    includeSensitive = true,
                ),
            ).data
        }
        val initialJob = (created as? ApiResult.Success)?.data ?: return false
        var ready = initialJob.isCompleted
        if (initialJob.isFailed) return false

        if (!ready) {
            for (backoffMs in POLL_BACKOFF_MS) {
                delayFn(backoffMs)
                val poll = apiCall(json) { reportsApi.getPdfExportStatus(initialJob.id).data }
                val job = (poll as? ApiResult.Success)?.data ?: return false
                if (job.isFailed) return false
                if (job.isCompleted) {
                    ready = true
                    break
                }
            }
        }
        if (!ready) return false

        val download = apiCall(json) { reportsApi.downloadPdfFile(initialJob.id) }
        val body = (download as? ApiResult.Success)?.data ?: return false
        return writeValidatedPdfStream(body, targetFile)
    }

    private fun writeValidatedPdfStream(body: ResponseBody, targetFile: File): Boolean {
        return try {
            body.use { responseBody ->
                responseBody.byteStream().use { input ->
                    val header = ByteArray(PDF_MAGIC_HEADER.size)
                    var headerRead = 0
                    while (headerRead < header.size) {
                        val n = input.read(header, headerRead, header.size - headerRead)
                        if (n == -1) break
                        headerRead += n
                    }
                    if (headerRead != PDF_MAGIC_HEADER.size || !header.contentEquals(PDF_MAGIC_HEADER)) {
                        return false
                    }
                    FileOutputStream(targetFile).use { output ->
                        output.write(header)
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                        }
                        output.flush()
                    }
                }
            }
            targetFile.exists() && targetFile.length() > PDF_MAGIC_HEADER.size
        } catch (e: IOException) {
            Log.w(TAG, "Failed streaming server PDF response", e)
            if (targetFile.exists()) targetFile.delete()
            false
        }
    }

    companion object {
        private const val TAG = "HealthReportPdfExporter"
        const val REPORTS_DIR_NAME = "reports"

        /** Validation Session 1 decision: hard 6-second cap before instant on-device fallback (< 0.5s). */
        const val ONLINE_TOTAL_TIMEOUT_MS = 6_000L

        /** Backoff schedule inside the 6-second cap (`1s -> 1.5s -> 2s`). */
        val POLL_BACKOFF_MS = longArrayOf(1_000L, 1_500L, 2_000L)

        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private val PDF_MAGIC_HEADER = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D) // "%PDF-"

        fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

        fun buildFileName(period: ReportPeriod, date: LocalDate): String =
            "healthos-summary-${period.apiValue}-$date.pdf"

        fun buildShareIntent(context: Context, result: ExportedPdfResult): Intent {
            val uri = result.contentUri ?: FileProvider.getUriForFile(
                context,
                fileProviderAuthority(context),
                result.file,
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, result.displayFileName)
                clipData = ClipData.newRawUri(result.displayFileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return Intent.createChooser(send, context.getString(R.string.report_pdf_share_chooser_title))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        private fun isNetworkConnected(context: Context): Boolean {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val capabilities = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
object ReportPdfCleanupModule {
    /**
     * Explicit `object : UserDataCleanup` (never a SAM lambda) so BOTH `clear()` (sign-out & account switch) AND
     * `onSessionEnded()` (session expiry) revoke every granted FileProvider URI and wipe `cacheDir/reports/`.
     */
    @Provides
    @IntoSet
    fun provideReportPdfCleanup(exporter: HealthReportPdfExporter): UserDataCleanup =
        object : UserDataCleanup {
            override suspend fun clear() {
                exporter.cleanupAll()
            }

            override suspend fun onSessionEnded() {
                exporter.cleanupAll()
            }
        }
}
