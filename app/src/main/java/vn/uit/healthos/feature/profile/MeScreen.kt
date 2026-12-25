package vn.uit.healthos.feature.profile

import vn.uit.healthos.core.designsystem.motion.glassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.rememberGlassMorphAnchor
import vn.uit.healthos.core.designsystem.motion.GlassMorphAnchor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContactEmergency
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.motion.SharedBoundsSource
import vn.uit.healthos.navigation.SharedScreens
import vn.uit.healthos.core.designsystem.component.AdaptiveColumns
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassDialog
import vn.uit.healthos.core.designsystem.component.GlassListRow
import vn.uit.healthos.core.designsystem.component.GlassSegmentedControl
import vn.uit.healthos.core.designsystem.component.GlassSpinner
import vn.uit.healthos.core.designsystem.component.GlassToolbarItem
import vn.uit.healthos.core.designsystem.component.LargeTitleHeader
import vn.uit.healthos.core.designsystem.component.MetricTile
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.SectionHeader
import vn.uit.healthos.core.designsystem.glass.LocalBottomChromeInset
import vn.uit.healthos.core.designsystem.glass.glassInset
import vn.uit.healthos.core.designsystem.theme.LocalVitalColors
import vn.uit.healthos.core.ui.BackgroundRefreshBar
import vn.uit.healthos.core.ui.SkeletonList
import vn.uit.healthos.core.ui.TrustedApiImage
import vn.uit.healthos.core.ui.asString
import vn.uit.healthos.feature.profile.report.HealthReportPdfExporter
import vn.uit.healthos.feature.profile.report.PdfExportSource
import vn.uit.healthos.feature.profile.report.PdfPrintAdapter
import vn.uit.healthos.feature.profile.report.ReportPeriod
import kotlin.math.pow
import kotlin.math.roundToInt
import java.util.Locale

@Composable
fun MeScreen(
    state: ProfileUiState,
    onRefresh: () -> Unit,
    onOpenFriends: () -> Unit,
    onOpenLeaderboard: () -> Unit,
    onOpenSafety: () -> Unit,
    onOpenPpg: () -> Unit,
    onOpenReportExport: () -> Unit,
    onSelectReportPeriod: (ReportPeriod) -> Unit,
    onExportReport: (ReportPeriod) -> Unit,
    onDismissReportExport: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditContacts: () -> Unit,
    onOpenDesignGallery: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showLogoutConfirm by rememberSaveable { mutableStateOf(false) }
    val signOutAnchor = rememberGlassMorphAnchor()

    if (showLogoutConfirm) {
        GlassDialog(
            onDismissRequest = { showLogoutConfirm = false },
            title = stringResource(R.string.profile_logout_confirm_title),
            message = stringResource(R.string.profile_logout_confirm_body),
            confirmLabel = stringResource(R.string.profile_logout_action),
            onConfirm = {
                showLogoutConfirm = false
                onSignOut()
            },
            dismissLabel = stringResource(R.string.action_cancel),
            destructive = true,
            icon = Icons.AutoMirrored.Rounded.Logout,
            origin = signOutAnchor,
        )
    }

    if (state.reportExport !is ReportExportUiState.Hidden) {
        HealthReportExportDialog(
            exportState = state.reportExport,
            onSelectPeriod = onSelectReportPeriod,
            onConfirmExport = onExportReport,
            onDismiss = onDismissReportExport,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 8.dp, bottom = 16.dp + LocalBottomChromeInset.current),
    ) {
        LargeTitleHeader(
            title = stringResource(R.string.nav_me),
            modifier = Modifier.padding(horizontal = 4.dp),
            actions = {
                GlassToolbarItem(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.action_refresh),
                    onClick = onRefresh,
                    enabled = !state.refreshing,
                    busy = state.refreshing,
                )
                // The settings row further down can start out behind the floating tab bar on shorter screens.
                GlassToolbarItem(
                    icon = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.profile_settings_title),
                    onClick = onOpenSettings,
                )
            },
        )
        BackgroundRefreshBar(
            visible = state.refreshing && !state.showSkeleton,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            MeContent(
                state = state,
                onRefresh = onRefresh,
                onOpenFriends = onOpenFriends,
                onOpenLeaderboard = onOpenLeaderboard,
                onOpenSafety = onOpenSafety,
                onOpenPpg = onOpenPpg,
                onOpenReportExport = onOpenReportExport,
                onOpenSettings = onOpenSettings,
                onEditContacts = onEditContacts,
                onOpenDesignGallery = onOpenDesignGallery,
                onAskSignOut = { showLogoutConfirm = true },
                signOutAnchor = signOutAnchor,
            )
        }
    }
}

@Composable
private fun MeContent(
    state: ProfileUiState,
    onRefresh: () -> Unit,
    onOpenFriends: () -> Unit,
    onOpenLeaderboard: () -> Unit,
    onOpenSafety: () -> Unit,
    onOpenPpg: () -> Unit,
    onOpenReportExport: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditContacts: () -> Unit,
    onOpenDesignGallery: () -> Unit,
    onAskSignOut: () -> Unit,
    signOutAnchor: GlassMorphAnchor,
) {
    val profile = state.profile
    if (state.showSkeleton) {
        SkeletonList(count = 1, itemHeight = 104.dp)
    } else {
        ProfileHeaderCard(profile = profile)
    }

    val heightCm = profile?.heightCm
    val weightKg = profile?.weightKg
    val bmiValue = if (heightCm != null && weightKg != null && heightCm > 0) {
        ((weightKg / (heightCm / 100.0).pow(2.0)) * 10.0).roundToInt() / 10.0
    } else {
        null
    }
    // Two tiles side by side only while both fit their column unbroken; otherwise one full-width tile each.
    AdaptiveColumns(
        modifier = Modifier.fillMaxWidth(),
        maxColumns = 2,
        horizontalSpacing = 12.dp,
        equalHeight = true,
    ) {
        MetricTile(
            label = stringResource(R.string.profile_metric_bmi),
            value = bmiValue?.toString() ?: "—",
            caption = if (heightCm != null && weightKg != null) {
                // Non-breaking spaces keep each number with its unit.
                "${heightCm.roundToInt()} cm · $weightKg kg"
            } else {
                null
            },
        )
        MetricTile(
            label = stringResource(R.string.profile_metric_calorie_goal),
            value = state.preferences.dailyCalorieTarget?.toString() ?: "—",
            unit = stringResource(R.string.unit_kcal),
            caption = state.healthGoal?.targetWeightKg?.let {
                stringResource(R.string.profile_target_weight_caption, it.toString())
            },
            iconTint = LocalVitalColors.current.energy,
        )
    }

    SectionHeader(title = stringResource(R.string.profile_social_section))
    BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
        SharedBoundsSource(target = SharedScreens.FRIENDS) {
            GlassListRow(
                title = stringResource(R.string.profile_friends_title),
                subtitle = stringResource(R.string.profile_friends_subtitle),
                leadingIcon = Icons.Rounded.Group,
                iconBackground = MaterialTheme.colorScheme.primary,
                onClick = onOpenFriends,
                divider = true,
            )
        }
        SharedBoundsSource(target = SharedScreens.LEADERBOARD) {
            GlassListRow(
                title = stringResource(R.string.profile_leaderboard_title),
                subtitle = stringResource(R.string.profile_leaderboard_subtitle),
                leadingIcon = Icons.Rounded.Leaderboard,
                iconBackground = LocalVitalColors.current.energy,
                onClick = onOpenLeaderboard,
            )
        }
    }

    SectionHeader(title = stringResource(R.string.profile_tools_section))
    BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
        SharedBoundsSource(target = SharedScreens.SAFETY) {
            GlassListRow(
                title = stringResource(R.string.feature_safety),
                subtitle = stringResource(R.string.profile_safety_subtitle),
                leadingIcon = Icons.Rounded.Shield,
                iconBackground = MaterialTheme.colorScheme.error,
                onClick = onOpenSafety,
                divider = true,
            )
        }
        SharedBoundsSource(target = SharedScreens.PPG) {
            GlassListRow(
                title = stringResource(R.string.feature_ppg),
                subtitle = stringResource(R.string.profile_ppg_subtitle),
                leadingIcon = Icons.Rounded.Favorite,
                iconBackground = MaterialTheme.colorScheme.tertiary,
                onClick = onOpenPpg,
                divider = true,
            )
        }
        GlassListRow(
            title = stringResource(R.string.profile_export_pdf_title),
            subtitle = stringResource(R.string.profile_export_pdf_subtitle),
            leadingIcon = Icons.Rounded.PictureAsPdf,
            iconBackground = MaterialTheme.colorScheme.primary,
            onClick = onOpenReportExport,
            divider = true,
        )
        SharedBoundsSource(target = SharedScreens.SETTINGS) {
            GlassListRow(
                title = stringResource(R.string.profile_settings_title),
                subtitle = stringResource(R.string.profile_settings_subtitle),
                leadingIcon = Icons.Rounded.Settings,
                iconBackground = MaterialTheme.colorScheme.outline,
                onClick = onOpenSettings,
                divider = BuildConfig.DEBUG,
            )
        }
        if (BuildConfig.DEBUG) {
            GlassListRow(
                title = stringResource(R.string.feature_design_gallery),
                subtitle = stringResource(R.string.profile_gallery_subtitle),
                leadingIcon = Icons.Rounded.Palette,
                iconBackground = LocalVitalColors.current.energy,
                onClick = onOpenDesignGallery,
            )
        }
    }

    if (profile != null) {
        val contacts = profile.emergencyContacts.orEmpty()
        SectionHeader(
            title = stringResource(R.string.profile_emergency_contacts_section),
            actionLabel = stringResource(
                if (contacts.isEmpty()) R.string.profile_contacts_add_action else R.string.profile_contacts_edit_action,
            ),
            onAction = onEditContacts,
        )
        if (contacts.isEmpty()) {
            GlassBanner(
                message = stringResource(R.string.profile_contacts_empty),
                tone = GlassBannerTone.Warning,
                actionLabel = stringResource(R.string.profile_contacts_add_action),
                onAction = onEditContacts,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            BentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
                contacts.forEachIndexed { index, contact ->
                    GlassListRow(
                        title = "${contact.name} (${contact.relationship})",
                        subtitle = listOfNotNull(contact.phone, contact.email).joinToString(" · "),
                        leadingIcon = Icons.Rounded.ContactEmergency,
                        iconBackground = MaterialTheme.colorScheme.primary,
                        onClick = onEditContacts,
                        divider = index < contacts.lastIndex,
                    )
                }
            }
        }
    }

    state.error?.let { error ->
        GlassBanner(
            message = error.asString(),
            tone = GlassBannerTone.Error,
            actionLabel = stringResource(R.string.action_retry),
            onAction = onRefresh,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    SecondaryButton(
        text = stringResource(R.string.profile_logout_action),
        onClick = onAskSignOut,
        enabled = !state.loggingOut,
        leadingIcon = Icons.AutoMirrored.Rounded.Logout,
        destructive = true,
        modifier = Modifier.fillMaxWidth().glassMorphAnchor(signOutAnchor),
    )
}

@Composable
private fun ProfileHeaderCard(profile: UserProfileDto?) {
    val displayName = profile?.fullName ?: profile?.displayName ?: stringResource(R.string.profile_default_user)
    BentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ProfileAvatar(name = displayName, avatarUrl = profile?.avatarUrl, size = 72)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                profile?.username?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = "@$it",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                profile?.email?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                profile?.bloodType?.takeIf { it.isNotBlank() }?.let { blood ->
                    Text(
                        text = stringResource(R.string.profile_blood_type_badge, blood),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .glassInset(Capsule(), tint = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}

/** Round avatar: the profile photo, or the first letter of [name] on the accent container. */
@Composable
fun ProfileAvatar(name: String, avatarUrl: String?, size: Int, modifier: Modifier = Modifier) {
    TrustedApiImage(
        url = avatarUrl,
        contentDescription = null,
        modifier = modifier.size(size.dp).clip(CircleShape),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.firstOrNull()?.uppercase() ?: "H",
                style = if (size >= 56) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun HealthReportExportDialog(
    exportState: ReportExportUiState,
    onSelectPeriod: (ReportPeriod) -> Unit,
    onConfirmExport: (ReportPeriod) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var actionWarning by remember(exportState) { mutableStateOf<Int?>(null) }

    when (exportState) {
        ReportExportUiState.Hidden -> Unit
        is ReportExportUiState.Selecting -> {
            val periods = ReportPeriod.entries
            val selectedIndex = periods.indexOf(exportState.period).coerceAtLeast(0)
            GlassDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.report_pdf_dialog_title),
                message = stringResource(R.string.report_pdf_dialog_select_message),
                dismissLabel = stringResource(R.string.action_cancel),
                confirmLabel = stringResource(R.string.report_pdf_export_action),
                onConfirm = { onConfirmExport(exportState.period) },
                icon = Icons.Rounded.PictureAsPdf,
            ) {
                GlassSegmentedControl(
                    options = listOf(
                        stringResource(R.string.report_pdf_period_7d),
                        stringResource(R.string.report_pdf_period_30d),
                    ),
                    selectedIndex = selectedIndex,
                    onSelect = { idx -> periods.getOrNull(idx)?.let(onSelectPeriod) },
                )
            }
        }
        is ReportExportUiState.Exporting -> {
            GlassDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.report_pdf_exporting_title),
                message = stringResource(R.string.report_pdf_exporting_message),
                confirmLabel = stringResource(R.string.action_cancel),
                onConfirm = onDismiss,
                icon = Icons.Rounded.PictureAsPdf,
                dismissOnScrimClick = false,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    GlassSpinner(size = 28.dp)
                }
            }
        }
        is ReportExportUiState.Ready -> {
            val result = exportState.result
            val periodLabel = stringResource(
                if (result.period == ReportPeriod.SEVEN_DAYS) {
                    R.string.report_pdf_period_7d
                } else {
                    R.string.report_pdf_period_30d
                },
            )
            val sizeLabel = formatFileSizeLabel(result.sizeBytes)
            val messageRes = when (result.source) {
                PdfExportSource.SERVER -> R.string.report_pdf_ready_server
                PdfExportSource.LOCAL_OFFLINE -> R.string.report_pdf_ready_local_offline
                PdfExportSource.LOCAL_FALLBACK -> R.string.report_pdf_ready_local_fallback
            }
            GlassDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.report_pdf_ready_title),
                message = stringResource(messageRes, periodLabel, sizeLabel),
                dismissLabel = stringResource(R.string.action_close),
                onDismiss = onDismiss,
                confirmLabel = stringResource(R.string.report_pdf_share_action),
                onConfirm = {
                    actionWarning = null
                    val shareIntent = HealthReportPdfExporter.buildShareIntent(context, result)
                    val launched = runCatching { context.startActivity(shareIntent) }.isSuccess
                    if (!launched) {
                        actionWarning = R.string.report_pdf_share_unavailable
                    }
                },
                icon = Icons.Rounded.CheckCircle,
            ) {
                Text(
                    text = result.displayFileName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                SecondaryButton(
                    text = stringResource(R.string.report_pdf_print_action),
                    onClick = {
                        actionWarning = null
                        val launched = runCatching { PdfPrintAdapter.printPdf(context, result) }.getOrDefault(false)
                        if (!launched) {
                            actionWarning = R.string.report_pdf_print_unavailable
                        }
                    },
                    leadingIcon = Icons.Rounded.Print,
                    modifier = Modifier.fillMaxWidth(),
                )
                actionWarning?.let { warningRes ->
                    GlassBanner(
                        message = stringResource(warningRes),
                        tone = GlassBannerTone.Warning,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        is ReportExportUiState.Failed -> {
            GlassDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.report_pdf_dialog_title),
                message = exportState.message.asString(),
                dismissLabel = stringResource(R.string.action_close),
                confirmLabel = stringResource(R.string.action_retry),
                onConfirm = { onConfirmExport(exportState.period) },
                icon = Icons.Rounded.WarningAmber,
            )
        }
    }
}

private fun formatFileSizeLabel(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L -> String.format(Locale.forLanguageTag("vi"), "%.1f MB", safe / (1024.0 * 1024.0))
        safe >= 1024L -> "${(safe / 1024L).coerceAtLeast(1L)} KB"
        else -> "$safe B"
    }
}
