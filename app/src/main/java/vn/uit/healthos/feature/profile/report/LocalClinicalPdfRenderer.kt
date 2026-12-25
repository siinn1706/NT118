package vn.uit.healthos.feature.profile.report

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withTranslation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import vn.uit.healthos.R
import vn.uit.healthos.core.data.session.AppPreferences
import vn.uit.healthos.feature.home.CachedDashboard
import vn.uit.healthos.feature.home.toKpis
import vn.uit.healthos.feature.hydration.DailyHydrationTotal
import vn.uit.healthos.feature.meals.MealLocalDays
import vn.uit.healthos.feature.meals.MealResponseDto
import vn.uit.healthos.feature.meals.PendingMealEntity
import vn.uit.healthos.feature.meals.unsyncedPendingMeals
import vn.uit.healthos.feature.meds.DoseCacheEntity
import vn.uit.healthos.feature.meds.MedsPlansCache
import vn.uit.healthos.feature.ppg.LatestPpgReading
import vn.uit.healthos.feature.profile.EmergencyContactDto
import vn.uit.healthos.feature.profile.HealthGoalDto
import vn.uit.healthos.feature.profile.UserProfileDto
import vn.uit.healthos.feature.safety.SafetyLocalState
import vn.uit.healthos.feature.steps.DailyStepEntity
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.pow
import kotlin.math.roundToInt

data class ClinicalMedicationItem(
    val name: String,
    val strength: String? = null,
    val instructions: String? = null,
    val dosesPerDay: Int = 0,
    val adherencePercent: Int? = null,
)

data class ClinicalHeartRateSample(
    val bpm: Int,
    val label: String,
    val source: String,
)

data class LocalClinicalReportModel(
    val patientName: String,
    val dateOfBirth: String?,
    val genderLabel: String?,
    val heightCm: Double?,
    val weightKg: Double?,
    val bmi: Double?,
    val bmiCategory: String?,
    val targetWeightKg: Double?,
    val bloodType: String?,
    val allergies: String?,
    val chronicConditions: String?,
    val emergencyContactSummary: String?,
    val period: ReportPeriod,
    val generatedDateLabel: String,
    val rangeLabel: String,
    val avgDailySteps: Int?,
    val stepsDaysCount: Int,
    val avgDailyHydrationMl: Int?,
    val hydrationDaysCount: Int,
    val avgDailyCaloriesKcal: Int?,
    val caloriesDaysCount: Int,
    val calorieTargetKcal: Int?,
    val avgSleepMinutes: Int?,
    val overallAdherencePercent: Int?,
    val activeMedications: List<ClinicalMedicationItem>,
    val fallbackMedicationsText: String?,
    val latestPpgBpm: Int?,
    val latestPpgTimeLabel: String?,
    val recentHeartRates: List<ClinicalHeartRateSample>,
    val disclaimer: String,
)

/**
 * Pure clinical summary aggregator for the offline/fallback PDF renderer.
 * Synthesizes real cached Room/DataStore records without making any network calls.
 */
object LocalClinicalReportBuilder {
    const val MEDICAL_DISCLAIMER =
        "Miễn trừ trách nhiệm y khoa: Báo cáo này tổng hợp dữ liệu tự theo dõi từ HealthOS, " +
            "chỉ mang tính tham khảo hỗ trợ trao đổi với bác sĩ và không thay thế chẩn đoán " +
            "hay chỉ định y khoa chính thức."

    private val DATE_DISPLAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private val SHORT_DAY_DISPLAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM")
    private val SHORT_DATE_TIME_DISPLAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private const val MAX_HEART_RATE_SAMPLES = 5

    fun build(
        profile: UserProfileDto?,
        healthGoal: HealthGoalDto?,
        safetyLocal: SafetyLocalState,
        cachedContacts: List<EmergencyContactDto>,
        preferences: AppPreferences,
        dailySteps: List<DailyStepEntity>,
        hydrationTotals: List<DailyHydrationTotal>,
        todayServerHydrationBaselineMl: Int,
        cachedMeals: List<MealResponseDto>,
        todayPendingMeals: List<PendingMealEntity>,
        medsCache: MedsPlansCache?,
        cachedDoses: List<DoseCacheEntity>,
        latestPpg: LatestPpgReading?,
        cachedDashboard: CachedDashboard?,
        period: ReportPeriod,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): LocalClinicalReportModel {
        val fromDate = today.minusDays(period.days - 1L)
        val dashboardTodayKpis = cachedDashboard
            ?.takeIf { Instant.ofEpochMilli(it.updatedAtMs).atZone(zone).toLocalDate() == today }
            ?.summary
            ?.toKpis()
        val dashboardAnyKpis = cachedDashboard?.summary?.toKpis()

        // 1. Patient demographics & emergency medical profile
        val patientName = profile?.fullName?.trim()?.takeIf { it.isNotEmpty() }
            ?: profile?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: safetyLocal.cardFullName.trim().takeIf { it.isNotEmpty() }
            ?: "Người dùng HealthOS"
        val heightCm = profile?.heightCm?.takeIf { it > 0.0 }
        val weightKg = profile?.weightKg?.takeIf { it > 0.0 }
        val bmi = computeBmi(heightCm, weightKg)
        val bloodType = profile?.bloodType?.trim()?.takeIf { it.isNotEmpty() }
            ?: safetyLocal.cardBloodType.trim().takeIf { it.isNotEmpty() }
        val allergies = profile?.medicalInfo?.allergies?.trim()?.takeIf { it.isNotEmpty() }
            ?: safetyLocal.cardAllergies.trim().takeIf { it.isNotEmpty() }
        val chronicConditions = profile?.medicalInfo?.chronicConditions?.trim()?.takeIf { it.isNotEmpty() }
            ?: safetyLocal.cardConditions.trim().takeIf { it.isNotEmpty() }
        val primaryContact = profile?.emergencyContacts.orEmpty().firstOrNull()
            ?: cachedContacts.firstOrNull()
        val emergencyContactSummary = when {
            primaryContact != null -> buildString {
                append(primaryContact.name.trim())
                if (primaryContact.relationship.isNotBlank()) {
                    append(" (").append(primaryContact.relationship.trim()).append(')')
                }
                if (primaryContact.phone.isNotBlank()) {
                    append(" · ").append(primaryContact.phone.trim())
                }
            }.ifBlank { null }
            safetyLocal.cardPrimaryContactName.isNotBlank() || safetyLocal.cardPrimaryContactPhone.isNotBlank() ->
                listOf(safetyLocal.cardPrimaryContactName.trim(), safetyLocal.cardPrimaryContactPhone.trim())
                    .filter { it.isNotEmpty() }
                    .joinToString(" · ")
            else -> null
        }

        // 2. Daily steps across the selected period (merge local sensor Room rows + dashboard vitals)
        val stepsByDay = LinkedHashMap<LocalDate, Int>()
        dailySteps.forEach { row ->
            val date = parseLocalDate(row.date) ?: return@forEach
            if (date.isWithin(fromDate, today) && row.steps > 0) {
                stepsByDay[date] = maxOf(stepsByDay[date] ?: 0, row.steps)
            }
        }
        cachedDashboard?.vitals.orEmpty().forEach { vital ->
            val date = parseLocalDate(vital.date) ?: return@forEach
            val s = vital.steps?.roundToInt() ?: return@forEach
            if (date.isWithin(fromDate, today) && s > 0) {
                stepsByDay[date] = maxOf(stepsByDay[date] ?: 0, s)
            }
        }
        dashboardTodayKpis?.steps?.takeIf { it > 0 }?.let { todayServerSteps ->
            stepsByDay[today] = maxOf(stepsByDay[today] ?: 0, todayServerSteps)
        }
        val avgDailySteps = stepsByDay.values.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        // 3. Daily hydration across the selected period
        val hydrationByDay = LinkedHashMap<LocalDate, Int>()
        hydrationTotals.forEach { row ->
            val date = parseLocalDate(row.date) ?: return@forEach
            if (date.isWithin(fromDate, today) && row.totalMl > 0) {
                hydrationByDay[date] = row.totalMl
            }
        }
        if (todayServerHydrationBaselineMl > 0) {
            hydrationByDay[today] = (hydrationByDay[today] ?: 0) + todayServerHydrationBaselineMl
        }
        dashboardTodayKpis?.hydrationMl?.takeIf { it > 0 }?.let { serverMl ->
            hydrationByDay[today] = maxOf(hydrationByDay[today] ?: 0, serverMl)
        }
        val avgDailyHydrationMl = hydrationByDay.values.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        // 4. Daily calories across the selected period
        val syncedTodayMeals = MealLocalDays.withinLocalDays(cachedMeals, today, today, zone)
        val visiblePendingToday = unsyncedPendingMeals(todayPendingMeals, syncedTodayMeals)
        val dailyCaloriePoints = MealLocalDays.dailyCalories(
            meals = cachedMeals,
            from = fromDate,
            to = today,
            zone = zone,
            pending = visiblePendingToday,
        ).filter { it.totalCalories > 0.0 }
        val caloriesByDay = LinkedHashMap<LocalDate, Double>()
        dailyCaloriePoints.forEach { point ->
            parseLocalDate(point.date)?.let { d -> caloriesByDay[d] = point.totalCalories }
        }
        if (caloriesByDay.isEmpty()) {
            dashboardTodayKpis?.caloriesIn?.takeIf { it > 0.0 }?.let { kcal ->
                caloriesByDay[today] = kcal
            }
        }
        val avgDailyCaloriesKcal = caloriesByDay.values.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val calorieTargetKcal = preferences.dailyCalorieTarget ?: dashboardAnyKpis?.calorieTarget

        // 5. Average sleep minutes from cached dashboard vitals
        val sleepValues = cachedDashboard?.vitals.orEmpty()
            .filter { vital ->
                val date = parseLocalDate(vital.date)
                date != null && date.isWithin(fromDate, today) && (vital.sleepMinutes ?: 0.0) > 0.0
            }
            .mapNotNull { it.sleepMinutes }
        val avgSleepMinutes = sleepValues.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        // 6. Active medications & adherence
        val periodStartMs = fromDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMs = now.toEpochMilli()
        val dosesInWindow = cachedDoses.filter { it.scheduledAtMs in periodStartMs..nowMs }
        val activePlans = medsCache?.plans.orEmpty()
            .filter { it.status.equals("active", ignoreCase = true) }
        val activeMedications = activePlans.map { plan ->
            val cachedAdherence = medsCache?.adherence?.get(plan.id)?.coerceIn(0, 100)
            val fallbackLocalAdherence = computeLocalAdherencePercent(
                dosesInWindow.filter { dose ->
                    (dose.planId.isNotBlank() && dose.planId == plan.id) ||
                        dose.planName.equals(plan.name, ignoreCase = true)
                },
            )
            ClinicalMedicationItem(
                name = plan.name.trim(),
                strength = plan.strength?.trim()?.takeIf { it.isNotEmpty() },
                instructions = plan.instructions?.trim()?.takeIf { it.isNotEmpty() },
                dosesPerDay = plan.doseCount,
                adherencePercent = cachedAdherence ?: fallbackLocalAdherence,
            )
        }
        val planAdherences = activeMedications.mapNotNull { it.adherencePercent }
        val overallAdherencePercent = when {
            planAdherences.isNotEmpty() -> planAdherences.average().roundToInt()
            else -> computeLocalAdherencePercent(dosesInWindow)
        }
        val fallbackMedicationsText = profile?.medicalInfo?.currentMedications?.trim()?.takeIf { it.isNotEmpty() }

        // 7. Heart rate & latest PPG readings
        val latestPpgTimeLabel = latestPpg?.let { reading ->
            Instant.ofEpochMilli(reading.measuredAtMs).atZone(zone).format(SHORT_DATE_TIME_DISPLAY)
        }
        val heartRates = buildList {
            if (latestPpg != null && latestPpg.bpm > 0) {
                add(
                    ClinicalHeartRateSample(
                        bpm = latestPpg.bpm,
                        label = latestPpgTimeLabel.orEmpty(),
                        source = "Camera PPG",
                    ),
                )
            }
            cachedDashboard?.vitals.orEmpty()
                .mapNotNull { vital ->
                    val date = parseLocalDate(vital.date) ?: return@mapNotNull null
                    val bpm = vital.heartRate?.roundToInt()?.takeIf { it > 0 } ?: return@mapNotNull null
                    if (!date.isWithin(fromDate, today)) return@mapNotNull null
                    date to bpm
                }
                .sortedByDescending { it.first }
                .forEach { (date, bpm) ->
                    if (size < MAX_HEART_RATE_SAMPLES) {
                        add(
                            ClinicalHeartRateSample(
                                bpm = bpm,
                                label = date.format(SHORT_DAY_DISPLAY),
                                source = "Đồng bộ",
                            ),
                        )
                    }
                }
            if (isEmpty()) {
                dashboardAnyKpis?.heartRateBpm?.roundToInt()?.takeIf { it > 0 }?.let { bpm ->
                    add(
                        ClinicalHeartRateSample(
                            bpm = bpm,
                            label = today.format(SHORT_DAY_DISPLAY),
                            source = "Tổng quan",
                        ),
                    )
                }
            }
        }

        return LocalClinicalReportModel(
            patientName = patientName,
            dateOfBirth = profile?.dateOfBirth?.trim()?.takeIf { it.isNotEmpty() },
            genderLabel = formatGender(profile?.gender),
            heightCm = heightCm,
            weightKg = weightKg,
            bmi = bmi,
            bmiCategory = bmi?.let(::bmiCategoryVi),
            targetWeightKg = healthGoal?.targetWeightKg?.takeIf { it > 0.0 },
            bloodType = bloodType,
            allergies = allergies,
            chronicConditions = chronicConditions,
            emergencyContactSummary = emergencyContactSummary,
            period = period,
            generatedDateLabel = today.format(DATE_DISPLAY),
            rangeLabel = "${fromDate.format(DATE_DISPLAY)} – ${today.format(DATE_DISPLAY)}",
            avgDailySteps = avgDailySteps,
            stepsDaysCount = stepsByDay.size,
            avgDailyHydrationMl = avgDailyHydrationMl,
            hydrationDaysCount = hydrationByDay.size,
            avgDailyCaloriesKcal = avgDailyCaloriesKcal,
            caloriesDaysCount = caloriesByDay.size,
            calorieTargetKcal = calorieTargetKcal,
            avgSleepMinutes = avgSleepMinutes,
            overallAdherencePercent = overallAdherencePercent,
            activeMedications = activeMedications,
            fallbackMedicationsText = fallbackMedicationsText,
            latestPpgBpm = latestPpg?.bpm?.takeIf { it > 0 },
            latestPpgTimeLabel = latestPpgTimeLabel,
            recentHeartRates = heartRates,
            disclaimer = MEDICAL_DISCLAIMER,
        )
    }

    internal fun computeBmi(heightCm: Double?, weightKg: Double?): Double? {
        if (heightCm == null || weightKg == null || heightCm <= 0.0 || weightKg <= 0.0) return null
        val raw = weightKg / (heightCm / 100.0).pow(2.0)
        return (raw * 10.0).roundToInt() / 10.0
    }

    internal fun bmiCategoryVi(bmi: Double): String = when {
        bmi < 18.5 -> "Thiếu cân"
        bmi < 25.0 -> "Bình thường"
        bmi < 30.0 -> "Thừa cân"
        else -> "Béo phì"
    }

    private fun formatGender(raw: String?): String? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "" -> null
        "male", "nam" -> "Nam"
        "female", "nu", "nữ" -> "Nữ"
        "other", "khac", "khác" -> "Khác"
        else -> raw.trim()
    }

    private fun computeLocalAdherencePercent(doses: List<DoseCacheEntity>): Int? {
        var taken = 0
        var decided = 0
        doses.forEach { dose ->
            when (dose.status.lowercase(Locale.ROOT)) {
                "taken", "done" -> {
                    taken++
                    decided++
                }
                "missed", "skipped" -> decided++
            }
        }
        if (decided == 0) return null
        return ((taken * 100.0) / decided).roundToInt().coerceIn(0, 100)
    }

    private fun parseLocalDate(raw: String): LocalDate? =
        runCatching { LocalDate.parse(raw.trim().take(10)) }.getOrNull()

    private fun LocalDate.isWithin(from: LocalDate, to: LocalDate): Boolean =
        !isBefore(from) && !isAfter(to)
}

/**
 * Renders a crisp 1-page A4 clinical summary PDF directly on the device using [PdfDocument] and the bundled
 * `Be Vietnam Pro` font family so Vietnamese diacritics always render cleanly, even fully offline (< 0.5s).
 */
@Singleton
class LocalClinicalPdfRenderer @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    suspend fun render(
        model: LocalClinicalReportModel,
        targetFile: File,
    ): File = withContext(Dispatchers.IO) {
        val regular = loadFont(R.font.be_vietnam_pro_regular, Typeface.SANS_SERIF)
        val medium = loadFont(R.font.be_vietnam_pro_medium, regular)
        val semibold = loadFont(R.font.be_vietnam_pro_semibold, Typeface.create(regular, Typeface.BOLD))
        val bold = loadFont(R.font.be_vietnam_pro_bold, Typeface.create(regular, Typeface.BOLD))

        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create()
            val page = document.startPage(pageInfo)
            drawPage(page.canvas, model, Fonts(regular, medium, semibold, bold))
            document.finishPage(page)

            targetFile.parentFile?.mkdirs()
            FileOutputStream(targetFile).use { out ->
                document.writeTo(out)
                out.flush()
            }
            targetFile
        } finally {
            document.close()
        }
    }

    private fun loadFont(resId: Int, fallback: Typeface): Typeface =
        runCatching { ResourcesCompat.getFont(context, resId) }.getOrNull() ?: fallback

    private fun drawPage(canvas: Canvas, model: LocalClinicalReportModel, fonts: Fonts) {
        val bgPaint = Paint().apply { color = Color.WHITE }
        canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), PAGE_HEIGHT.toFloat(), bgPaint)

        val numberFormat = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"))
        var y = MARGIN_TOP

        // ─── Header ──────────────────────────────────────────────────────────
        y = drawHeader(canvas, model, fonts, y)
        y += 14f

        // ─── Section 1: Patient & Emergency Medical Info ─────────────────────
        y = drawSectionTitle(canvas, "1. THÔNG TIN BỆNH NHÂN & Y TẾ KHẨN CẤP", fonts, y)
        y = drawPatientCard(canvas, model, fonts, y)
        y += 14f

        // ─── Section 2: Lifestyle KPIs (7d / 30d averages) ───────────────────
        val periodHeading = if (model.period == ReportPeriod.SEVEN_DAYS) "7 NGÀY" else "30 NGÀY"
        y = drawSectionTitle(canvas, "2. CHỈ SỐ SINH HOẠT TRUNG BÌNH ($periodHeading)", fonts, y)
        y = drawKpiGrid(canvas, model, fonts, numberFormat, y)
        y += 14f

        // ─── Section 3: Medications & Adherence ──────────────────────────────
        val footerTopY = PAGE_HEIGHT - MARGIN_BOTTOM - FOOTER_HEIGHT
        if (y + 96f < footerTopY) {
            y = drawSectionTitle(canvas, "3. THUỐC ĐANG SỬ DỤNG & MỨC ĐỘ TUÂN THỦ", fonts, y)
            y = drawMedicationsSection(canvas, model, fonts, y, maxY = footerTopY - 118f)
            y += 12f
        }

        // ─── Section 4: Heart Rate & PPG Readings ────────────────────────────
        if (y + 68f < footerTopY) {
            y = drawSectionTitle(canvas, "4. NHỊP TIM & ĐO PPG GẦN NHẤT", fonts, y)
            drawHeartRateSection(canvas, model, fonts, y, maxY = footerTopY - 10f)
        }

        // ─── Footer: Vietnamese Medical Disclaimer ───────────────────────────
        drawFooterDisclaimer(canvas, model.disclaimer, fonts, footerTopY)
    }

    private fun drawHeader(
        canvas: Canvas,
        model: LocalClinicalReportModel,
        fonts: Fonts,
        startY: Float,
    ): Float {
        val brandPaint = textPaint(fonts.bold, 9.5f, COLOR_ACCENT)
        val titlePaint = textPaint(fonts.bold, 16f, COLOR_INK)
        val subPaint = textPaint(fonts.regular, 9.5f, COLOR_MUTED)
        val metaRightPaint = textPaint(fonts.medium, 8.5f, COLOR_MUTED).apply {
            textAlign = Paint.Align.RIGHT
        }

        var y = startY
        canvas.drawText("HEALTHOS · TÓM TẮT LÂM SÀNG", MARGIN_H, y + 10f, brandPaint)
        canvas.drawText("Ngày xuất: ${model.generatedDateLabel}", PAGE_WIDTH - MARGIN_H, y + 10f, metaRightPaint)

        // Leaves room for stacked accents such as "Ắ", which rise above the capital letters.
        y += 32f
        canvas.drawText("BÁO CÁO TÓM TẮT SỨC KHỎE", MARGIN_H, y, titlePaint)

        // Compact pill on the right indicating local offline synthesis
        val badgeText = "Bản dựng trên thiết bị"
        val badgePaint = textPaint(fonts.semibold, 8f, COLOR_ACCENT)
        val badgeW = badgePaint.measureText(badgeText) + 16f
        val badgeRect = RectF(
            PAGE_WIDTH - MARGIN_H - badgeW,
            y - 13f,
            PAGE_WIDTH - MARGIN_H,
            y + 3f,
        )
        canvas.drawRoundRect(badgeRect, 8f, 8f, fillPaint(COLOR_ACCENT_SOFT))
        canvas.drawText(badgeText, badgeRect.left + 8f, badgeRect.bottom - 4.5f, badgePaint)

        y += 15f
        val periodName = if (model.period == ReportPeriod.SEVEN_DAYS) "7 ngày qua" else "30 ngày qua"
        canvas.drawText("Giai đoạn: $periodName (${model.rangeLabel})", MARGIN_H, y, subPaint)

        y += 10f
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_ACCENT
            strokeWidth = 1.6f
        }
        canvas.drawLine(MARGIN_H, y, PAGE_WIDTH - MARGIN_H, y, linePaint)
        return y
    }

    private fun drawSectionTitle(canvas: Canvas, title: String, fonts: Fonts, startY: Float): Float {
        val paint = textPaint(fonts.bold, 9.5f, COLOR_ACCENT)
        canvas.drawText(title, MARGIN_H, startY + 10f, paint)
        return startY + 16f
    }

    private fun drawPatientCard(
        canvas: Canvas,
        model: LocalClinicalReportModel,
        fonts: Fonts,
        startY: Float,
    ): Float {
        val pad = 12f
        val innerWidth = (CONTENT_WIDTH - pad * 2).toInt()
        val namePaint = textPaint(fonts.bold, 12.5f, COLOR_INK)
        val metaPaint = textPaint(fonts.regular, 9f, COLOR_MUTED)
        val labelPaint = textPaint(fonts.semibold, 8.8f, COLOR_INK)
        val valuePaint = textPaint(fonts.regular, 8.8f, COLOR_INK)
        val alertPaint = textPaint(fonts.semibold, 8.8f, COLOR_DANGER)

        val demographics = buildList {
            model.dateOfBirth?.let { add("Ngày sinh: $it") }
            model.genderLabel?.let { add("Giới tính: $it") }
            model.heightCm?.let { add("Cao: ${formatOneDecimal(it)} cm") }
            model.weightKg?.let { add("Nặng: ${formatOneDecimal(it)} kg") }
            if (model.bmi != null) {
                val cat = model.bmiCategory?.let { " ($it)" }.orEmpty()
                add("BMI: ${formatOneDecimal(model.bmi)}$cat")
            }
            model.targetWeightKg?.let { add("Mục tiêu: ${formatOneDecimal(it)} kg") }
        }.joinToString("  ·  ").ifBlank { "Chưa cập nhật chỉ số cơ thể" }

        val demoLayout = buildLayout(demographics, metaPaint, innerWidth, maxLines = 2)
        val allergyText = "Dị ứng: ${model.allergies ?: "Chưa ghi nhận"}"
        val conditionText = "Bệnh nền: ${model.chronicConditions ?: "Chưa ghi nhận"}"
        val iceText = "Liên hệ khẩn cấp: ${model.emergencyContactSummary ?: "Chưa thiết lập"}"

        val allergyLayout = buildLayout(
            allergyText,
            if (model.allergies != null) alertPaint else valuePaint,
            innerWidth,
            maxLines = 4,
        )
        val conditionLayout = buildLayout(conditionText, valuePaint, innerWidth, maxLines = 4)
        val iceLayout = buildLayout(iceText, labelPaint, innerWidth, maxLines = 1)

        // Measure the blood type pill first so the patient name truncates cleanly before reaching it.
        val bloodLabel = "Nhóm máu: ${model.bloodType ?: "Chưa rõ"}"
        val bloodTextPaint = textPaint(
            fonts.bold,
            8.5f,
            if (model.bloodType != null) COLOR_DANGER else COLOR_MUTED,
        )
        val bloodW = bloodTextPaint.measureText(bloodLabel) + 14f
        val nameMaxWidth = computePatientNameMaxWidthPx(CONTENT_WIDTH, pad, bloodW)
        val nameLayout = buildLayout(model.patientName, namePaint, nameMaxWidth, maxLines = 1)
        val headerRowHeight = maxOf(18f, nameLayout.height.toFloat())

        val cardHeight = pad + headerRowHeight + 4f + demoLayout.height + 10f +
            allergyLayout.height + 4f + conditionLayout.height + 4f + iceLayout.height + pad

        val cardRect = RectF(MARGIN_H, startY, PAGE_WIDTH - MARGIN_H, startY + cardHeight)
        canvas.drawRoundRect(cardRect, 8f, 8f, fillPaint(COLOR_SURFACE))
        canvas.drawRoundRect(cardRect, 8f, 8f, strokePaint(COLOR_BORDER, 0.8f))

        var cursorY = startY + pad
        drawLayout(canvas, nameLayout, MARGIN_H + pad, cursorY)

        // Blood type pill at top-right of patient card
        val bloodRect = RectF(
            cardRect.right - pad - bloodW,
            cursorY,
            cardRect.right - pad,
            cursorY + 16f,
        )
        canvas.drawRoundRect(
            bloodRect,
            8f,
            8f,
            fillPaint(if (model.bloodType != null) COLOR_DANGER_SOFT else COLOR_CHIP_NEUTRAL),
        )
        canvas.drawText(bloodLabel, bloodRect.left + 7f, bloodRect.bottom - 4.5f, bloodTextPaint)

        cursorY += headerRowHeight + 4f
        drawLayout(canvas, demoLayout, MARGIN_H + pad, cursorY)
        cursorY += demoLayout.height + 6f

        val sepPaint = Paint().apply {
            color = COLOR_BORDER
            strokeWidth = 0.6f
        }
        canvas.drawLine(MARGIN_H + pad, cursorY, cardRect.right - pad, cursorY, sepPaint)
        cursorY += 5f

        drawLayout(canvas, allergyLayout, MARGIN_H + pad, cursorY)
        cursorY += allergyLayout.height + 4f
        drawLayout(canvas, conditionLayout, MARGIN_H + pad, cursorY)
        cursorY += conditionLayout.height + 4f
        drawLayout(canvas, iceLayout, MARGIN_H + pad, cursorY)

        return cardRect.bottom
    }

    private fun drawKpiGrid(
        canvas: Canvas,
        model: LocalClinicalReportModel,
        fonts: Fonts,
        numberFormat: NumberFormat,
        startY: Float,
    ): Float {
        val gap = 8f
        val count = 4
        val cardW = (CONTENT_WIDTH - gap * (count - 1)) / count
        val cardH = 72f

        val items = listOf(
            KpiBox(
                label = "Bước chân / ngày",
                value = model.avgDailySteps?.let { numberFormat.format(it) } ?: "—",
                caption = if (model.stepsDaysCount > 0) "${model.stepsDaysCount} ngày có dữ liệu" else "Chưa ghi nhận",
            ),
            KpiBox(
                label = "Nước uống / ngày",
                value = model.avgDailyHydrationMl?.let { "${numberFormat.format(it)} ml" } ?: "—",
                caption = if (model.hydrationDaysCount > 0) "${model.hydrationDaysCount} ngày có dữ liệu" else "Chưa ghi nhận",
            ),
            KpiBox(
                label = "Năng lượng / ngày",
                value = model.avgDailyCaloriesKcal?.let { "${numberFormat.format(it)} kcal" } ?: "—",
                caption = when {
                    model.calorieTargetKcal != null -> "Mục tiêu ${numberFormat.format(model.calorieTargetKcal)} kcal"
                    model.caloriesDaysCount > 0 -> "${model.caloriesDaysCount} ngày có dữ liệu"
                    else -> "Chưa ghi nhận"
                },
            ),
            KpiBox(
                label = "Tuân thủ thuốc",
                value = model.overallAdherencePercent?.let { "$it%" } ?: "—",
                caption = if (model.activeMedications.isNotEmpty()) {
                    "${model.activeMedications.size} thuốc đang dùng"
                } else {
                    "Chưa có lịch thuốc"
                },
            ),
        )

        val labelPaint = textPaint(fonts.semibold, 8f, COLOR_MUTED)
        val valuePaint = textPaint(fonts.bold, 13.5f, COLOR_INK)
        val captionPaint = textPaint(fonts.regular, 7.6f, COLOR_MUTED)

        items.forEachIndexed { idx, box ->
            val left = MARGIN_H + idx * (cardW + gap)
            val rect = RectF(left, startY, left + cardW, startY + cardH)
            canvas.drawRoundRect(rect, 7f, 7f, fillPaint(COLOR_SURFACE))
            canvas.drawRoundRect(rect, 7f, 7f, strokePaint(COLOR_BORDER, 0.8f))

            val innerW = (cardW - 16f).toInt()
            canvas.drawText(box.label, left + 8f, startY + 16f, labelPaint)
            val valueLayout = buildLayout(box.value, valuePaint, innerW, maxLines = 1)
            drawLayout(canvas, valueLayout, left + 8f, startY + 25f)
            val capLayout = buildLayout(box.caption, captionPaint, innerW, maxLines = 1)
            drawLayout(canvas, capLayout, left + 8f, startY + 52f)
        }
        return startY + cardH
    }

    private fun drawMedicationsSection(
        canvas: Canvas,
        model: LocalClinicalReportModel,
        fonts: Fonts,
        startY: Float,
        maxY: Float,
    ): Float {
        val headerPaint = textPaint(fonts.semibold, 8.5f, COLOR_INK)
        val cellBoldPaint = textPaint(fonts.semibold, 8.8f, COLOR_INK)
        val cellPaint = textPaint(fonts.regular, 8.5f, COLOR_MUTED)
        val adherencePaint = textPaint(fonts.bold, 8.8f, COLOR_ACCENT).apply {
            textAlign = Paint.Align.RIGHT
        }

        if (model.activeMedications.isEmpty()) {
            val emptyText = model.fallbackMedicationsText?.let { "Thuốc ghi nhận trong hồ sơ: $it" }
                ?: "Chưa ghi nhận đơn thuốc đang hoạt động trong giai đoạn này."
            val layout = buildLayout(emptyText, cellPaint, (CONTENT_WIDTH - 20f).toInt(), maxLines = 3)
            val rect = RectF(MARGIN_H, startY, PAGE_WIDTH - MARGIN_H, startY + layout.height + 16f)
            canvas.drawRoundRect(rect, 7f, 7f, fillPaint(COLOR_SURFACE))
            canvas.drawRoundRect(rect, 7f, 7f, strokePaint(COLOR_BORDER, 0.8f))
            drawLayout(canvas, layout, MARGIN_H + 10f, startY + 8f)
            return rect.bottom
        }

        val maxRows = 6
        val visibleMeds = model.activeMedications.take(maxRows)
        val hiddenCount = (model.activeMedications.size - visibleMeds.size).coerceAtLeast(0)
        val headerH = 22f
        val rowH = 24f
        val extraH = if (hiddenCount > 0) 18f else 0f
        val availableRows = ((maxY - startY - headerH - extraH) / rowH).toInt().coerceIn(1, visibleMeds.size)
        val drawnMeds = visibleMeds.take(availableRows)
        val totalHidden = (model.activeMedications.size - drawnMeds.size).coerceAtLeast(0)
        val tableH = headerH + drawnMeds.size * rowH + if (totalHidden > 0) 18f else 0f

        val tableRect = RectF(MARGIN_H, startY, PAGE_WIDTH - MARGIN_H, startY + tableH)
        canvas.drawRoundRect(tableRect, 7f, 7f, fillPaint(Color.WHITE))
        canvas.drawRoundRect(tableRect, 7f, 7f, strokePaint(COLOR_BORDER, 0.8f))

        // Header bar
        val headerRect = RectF(MARGIN_H, startY, PAGE_WIDTH - MARGIN_H, startY + headerH)
        canvas.drawRoundRect(headerRect, 7f, 7f, fillPaint(COLOR_SURFACE))
        val colNameX = MARGIN_H + 10f
        val nameWidth = 204
        val colGuideX = MARGIN_H + 225f
        val colAdhX = PAGE_WIDTH - MARGIN_H - 10f

        canvas.drawText("Tên thuốc & hàm lượng", colNameX, startY + 14.5f, headerPaint)
        canvas.drawText("Lịch / Hướng dẫn", colGuideX, startY + 14.5f, headerPaint)
        val rightHeaderPaint = textPaint(fonts.semibold, 8.5f, COLOR_INK).apply {
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("Tuân thủ", colAdhX, startY + 14.5f, rightHeaderPaint)

        val dividerPaint = Paint().apply {
            color = COLOR_BORDER
            strokeWidth = 0.6f
        }
        var rowY = startY + headerH
        drawnMeds.forEach { med ->
            canvas.drawLine(MARGIN_H, rowY, PAGE_WIDTH - MARGIN_H, rowY, dividerPaint)
            val title = fitMedicationTitle(med.name, med.strength, nameWidth.toFloat(), cellBoldPaint::measureText)
            val guide = buildList {
                if (med.dosesPerDay > 0) add("${med.dosesPerDay} liều/ngày")
                med.instructions?.let(::add)
            }.joinToString(" · ").ifBlank { "Theo đơn" }

            val titleLayout = buildLayout(title, cellBoldPaint, nameWidth + 1, maxLines = 1)
            val guideLayout = buildLayout(guide, cellPaint, 210, maxLines = 1)
            drawLayout(canvas, titleLayout, colNameX, rowY + 6f)
            drawLayout(canvas, guideLayout, colGuideX, rowY + 6f)
            val adhText = med.adherencePercent?.let { "$it%" } ?: "—"
            canvas.drawText(adhText, colAdhX, rowY + 15.5f, adherencePaint)
            rowY += rowH
        }

        if (totalHidden > 0) {
            canvas.drawLine(MARGIN_H, rowY, PAGE_WIDTH - MARGIN_H, rowY, dividerPaint)
            canvas.drawText(
                "+ $totalHidden loại thuốc đang dùng khác trong HealthOS",
                colNameX,
                rowY + 13f,
                cellPaint,
            )
        }
        return tableRect.bottom
    }

    private fun drawHeartRateSection(
        canvas: Canvas,
        model: LocalClinicalReportModel,
        fonts: Fonts,
        startY: Float,
        maxY: Float,
    ) {
        val primaryPaint = textPaint(fonts.bold, 10f, COLOR_INK)
        val mutedPaint = textPaint(fonts.regular, 8.5f, COLOR_MUTED)
        val chipBpmPaint = textPaint(fonts.bold, 9.5f, COLOR_ACCENT)
        val chipMetaPaint = textPaint(fonts.regular, 7.6f, COLOR_MUTED)

        val availableH = (maxY - startY).coerceAtLeast(52f)
        val cardH = minOf(availableH, if (model.recentHeartRates.isEmpty()) 48f else 88f)
        val cardRect = RectF(MARGIN_H, startY, PAGE_WIDTH - MARGIN_H, startY + cardH)
        canvas.drawRoundRect(cardRect, 7f, 7f, fillPaint(COLOR_SURFACE))
        canvas.drawRoundRect(cardRect, 7f, 7f, strokePaint(COLOR_BORDER, 0.8f))

        if (model.recentHeartRates.isEmpty()) {
            canvas.drawText(
                "Chưa ghi nhận lần đo nhịp tim PPG hoặc dữ liệu nhịp tim trong giai đoạn này.",
                MARGIN_H + 12f,
                startY + 28f,
                mutedPaint,
            )
            return
        }

        val summaryLine = buildString {
            if (model.latestPpgBpm != null) {
                append("Đo PPG gần nhất: ${model.latestPpgBpm} bpm")
                model.latestPpgTimeLabel?.let { append(" ($it)") }
            } else {
                val first = model.recentHeartRates.first()
                append("Nhịp tim gần nhất: ${first.bpm} bpm (${first.label})")
            }
            if (model.recentHeartRates.size >= 2) {
                val bpms = model.recentHeartRates.map { it.bpm }
                append("  ·  TB ${bpms.average().roundToInt()} bpm (${bpms.min()}–${bpms.max()})")
            }
            model.avgSleepMinutes?.let { mins ->
                val hours = mins / 60
                val rem = mins % 60
                append("  ·  Ngủ TB ${hours}g${rem.toString().padStart(2, '0')}p")
            }
        }
        val summaryLayout = buildLayout(summaryLine, primaryPaint, (CONTENT_WIDTH - 24f).toInt(), maxLines = 1)
        drawLayout(canvas, summaryLayout, MARGIN_H + 12f, startY + 10f)

        val chips = model.recentHeartRates.take(5)
        val chipGap = 6f
        val chipAreaW = CONTENT_WIDTH - 24f
        val chipW = (chipAreaW - chipGap * (chips.size - 1)) / chips.size
        val chipTop = startY + 36f
        val chipH = (cardRect.bottom - chipTop - 10f).coerceAtLeast(36f)

        chips.forEachIndexed { idx, sample ->
            val left = MARGIN_H + 12f + idx * (chipW + chipGap)
            val rect = RectF(left, chipTop, left + chipW, chipTop + chipH)
            canvas.drawRoundRect(rect, 6f, 6f, fillPaint(Color.WHITE))
            canvas.drawRoundRect(rect, 6f, 6f, strokePaint(COLOR_BORDER, 0.7f))

            val innerW = (chipW - 10f).toInt().coerceAtLeast(24)
            canvas.drawText("${sample.bpm} bpm", left + 6f, chipTop + 14f, chipBpmPaint)
            val metaLayout = buildLayout("${sample.source} · ${sample.label}", chipMetaPaint, innerW, maxLines = 1)
            drawLayout(canvas, metaLayout, left + 6f, chipTop + 21f)
        }
    }

    private fun drawFooterDisclaimer(
        canvas: Canvas,
        disclaimer: String,
        fonts: Fonts,
        topY: Float,
    ) {
        val rect = RectF(MARGIN_H, topY, PAGE_WIDTH - MARGIN_H, PAGE_HEIGHT - MARGIN_BOTTOM)
        canvas.drawRoundRect(rect, 6f, 6f, fillPaint(COLOR_DISCLAIMER_BG))
        canvas.drawRoundRect(rect, 6f, 6f, strokePaint(COLOR_DISCLAIMER_BORDER, 0.8f))

        val paint = textPaint(fonts.regular, 8f, COLOR_DISCLAIMER_TEXT)
        val layout = buildLayout(disclaimer, paint, (CONTENT_WIDTH - 20f).toInt(), maxLines = 3)
        drawLayout(canvas, layout, MARGIN_H + 10f, topY + 8f)
    }

    private fun buildLayout(
        text: String,
        paint: TextPaint,
        widthPx: Int,
        maxLines: Int,
    ): StaticLayout = StaticLayout.Builder
        .obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, 1.15f)
        .setIncludePad(false)
        .setMaxLines(maxLines)
        .setEllipsize(TextUtils.TruncateAt.END)
        .build()

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.withTranslation(x, y) {
            layout.draw(this)
        }
    }

    private fun textPaint(typeface: Typeface, sizePt: Float, colorInt: Int): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = sizePt
        color = colorInt
    }

    private fun fillPaint(colorInt: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = colorInt
    }

    private fun strokePaint(colorInt: Int, width: Float): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        color = colorInt
    }

    private fun formatOneDecimal(value: Double): String =
        String.format(Locale.US, "%.1f", value).removeSuffix(".0")

    private data class Fonts(
        val regular: Typeface,
        val medium: Typeface,
        val semibold: Typeface,
        val bold: Typeface,
    )

    private data class KpiBox(
        val label: String,
        val value: String,
        val caption: String,
    )

    companion object {
        /** ISO A4 at 72 dpi (`210 x 297 mm`). */
        const val PAGE_WIDTH = 595
        const val PAGE_HEIGHT = 842
        internal const val PATIENT_NAME_BLOOD_GAP_PX = 10f
        private const val MARGIN_H = 36f
        private const val MARGIN_TOP = 30f
        private const val MARGIN_BOTTOM = 28f
        internal const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN_H * 2
        private const val FOOTER_HEIGHT = 50f

        private const val MIN_MEDICATION_NAME_CHARS = 12

        /** "Name · strength" on one line. Only the name is shortened: "500 mg" cut to "50…" reads as another dose. */
        internal fun fitMedicationTitle(
            name: String,
            strength: String?,
            maxWidth: Float,
            measure: (String) -> Float,
        ): String {
            val suffix = strength?.let { " · $it" }.orEmpty()
            if (measure(name + suffix) <= maxWidth) return name + suffix
            val candidates = (name.length - 1 downTo minOf(MIN_MEDICATION_NAME_CHARS, name.length))
                .asSequence()
                .map { name.take(it).trimEnd() + "…" + suffix }
            return candidates.firstOrNull { measure(it) <= maxWidth } ?: candidates.lastOrNull() ?: (name + suffix)
        }

        internal fun computePatientNameMaxWidthPx(
            contentWidth: Float,
            pad: Float,
            bloodPillWidth: Float,
            gap: Float = PATIENT_NAME_BLOOD_GAP_PX,
        ): Int = (contentWidth - pad * 2f - bloodPillWidth - gap).toInt().coerceAtLeast(1)

        private const val COLOR_INK = 0xFF0F172A.toInt()
        private const val COLOR_MUTED = 0xFF475569.toInt()
        private const val COLOR_ACCENT = 0xFF0F766E.toInt()
        private const val COLOR_ACCENT_SOFT = 0xFFCCFBF1.toInt()
        private const val COLOR_SURFACE = 0xFFF8FAFC.toInt()
        private const val COLOR_BORDER = 0xFFCBD5E1.toInt()
        private const val COLOR_DANGER = 0xFFB91C1C.toInt()
        private const val COLOR_DANGER_SOFT = 0xFFFEE2E2.toInt()
        private const val COLOR_CHIP_NEUTRAL = 0xFFE2E8F0.toInt()
        private const val COLOR_DISCLAIMER_BG = 0xFFFFFBEB.toInt()
        private const val COLOR_DISCLAIMER_BORDER = 0xFFFDE68A.toInt()
        private const val COLOR_DISCLAIMER_TEXT = 0xFF92400E.toInt()
    }
}
