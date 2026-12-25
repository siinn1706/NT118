package vn.uit.healthos.feature.safety

import vn.uit.healthos.core.designsystem.component.PlainButton
import vn.uit.healthos.core.designsystem.component.GlassSwitch
import vn.uit.healthos.core.designsystem.glass.GlassTokens
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import vn.uit.healthos.core.designsystem.component.GlassBanner
import vn.uit.healthos.core.designsystem.component.GlassBannerTone
import vn.uit.healthos.core.designsystem.component.GlassDialog
import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContactEmergency
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import vn.uit.healthos.R
import vn.uit.healthos.core.designsystem.component.AdaptiveColumns
import vn.uit.healthos.core.designsystem.component.BentoCard
import vn.uit.healthos.core.designsystem.component.DetailScaffold
import vn.uit.healthos.core.designsystem.component.GlassSpinner
import vn.uit.healthos.core.designsystem.component.PrimaryButton
import vn.uit.healthos.core.designsystem.component.SecondaryButton
import vn.uit.healthos.core.designsystem.component.SectionHeader
import vn.uit.healthos.core.ui.asString
import vn.uit.healthos.feature.safety.card.EmergencyCardActivity
import vn.uit.healthos.feature.safety.card.NfcPayloadPolicy
import vn.uit.healthos.feature.safety.card.NfcTagWriter
import vn.uit.healthos.feature.safety.card.NfcValidationError
import vn.uit.healthos.feature.safety.card.NfcValidationResult
import vn.uit.healthos.feature.safety.card.NfcWriteFailureReason
import vn.uit.healthos.feature.safety.card.NfcWriteResult
import vn.uit.healthos.feature.safety.card.QrGenerator
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun SafetyScreen(
    state: SafetyUiState,
    onToggleFallDetection: (Boolean) -> Unit,
    onToggleTestMode: (Boolean) -> Unit,
    onToggleShowCardOnLockScreen: (Boolean) -> Unit,
    onMintQrToken: () -> Unit,
    onConfirmIncompleteProfileMint: () -> Unit,
    onDismissIncompleteProfile: () -> Unit,
    onEditContacts: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val qrBitmap = remember(state.local.shareUrl) {
        state.local.shareUrl?.let { QrGenerator.generate(it, sizePx = 380) }
    }

    // Re-read permission state whenever the screen resumes (e.g. back from system settings) or a request returns.
    var permissionRefresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        permissionRefresh++
        onPauseOrDispose { }
    }
    val canFullScreen = remember(context, permissionRefresh) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() ?: true
        } else {
            true
        }
    }
    val smsMissing = remember(context, permissionRefresh) { !context.isGranted(Manifest.permission.SEND_SMS) }
    val locationMissing = remember(context, permissionRefresh) {
        !context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !context.isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    val notificationsMissing = remember(context, permissionRefresh) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !context.isGranted(Manifest.permission.POST_NOTIFICATIONS)
    }
    var fallNeedsNotifications by rememberSaveable { mutableStateOf(false) }
    var nfcUnsupportedNotice by rememberSaveable { mutableStateOf(false) }
    var writeNfcOnceQrReady by remember { mutableStateOf(false) }
    var showNfcDisabledDialog by rememberSaveable { mutableStateOf(false) }
    var nfcWriteState by remember { mutableStateOf<NfcWriteDialogState>(NfcWriteDialogState.Closed) }

    val shareUrlCheck = remember(state.local.shareUrl, state.local.shareUrlExpiresAtMs, permissionRefresh) {
        NfcPayloadPolicy.validateShareUrl(
            shareUrl = state.local.shareUrl,
            expiresAtMs = state.local.shareUrlExpiresAtMs,
        )
    }
    // A tag holds the same link as the QR, so a missing or expired one is made first and the write continues with it.
    // Only a link no other phone could open leaves nothing to write.
    val shareUrlUnusable = (shareUrlCheck as? NfcValidationResult.Invalid)?.error == NfcValidationError.INVALID_URL
    LaunchedEffect(writeNfcOnceQrReady, shareUrlCheck) {
        if (writeNfcOnceQrReady && shareUrlCheck is NfcValidationResult.Valid) {
            writeNfcOnceQrReady = false
            nfcWriteState = NfcWriteDialogState.Waiting
        }
    }

    // Asked for ahead of time from the SOS card, never when SOS is pressed: an alert must not wait behind dialogs.
    // A refusal the system no longer asks about can only be changed in the app's settings page.
    val sosPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        permissionRefresh++
        val activity = context.findActivity()
        val blocked = results.any { (permission, granted) ->
            !granted && activity?.shouldShowRequestPermissionRationale(permission) == false
        }
        if (blocked && results.values.none { it }) {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            )
            runCatching { context.startActivity(intent) }
        }
    }

    // Fall detection needs cancellable SOS alert notifications; SMS/location only degrade it.
    val enableFallDetection = {
        SosNotifications.ensureChannels(context)
        val canNotify = SosNotifications.canDeliverFallAlert(context)
        fallNeedsNotifications = !canNotify
        if (canNotify) onToggleFallDetection(true)
    }
    val fallPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionRefresh++
        enableFallDetection()
    }

    state.incompleteProfilePrompt?.let { prompt ->
        GlassDialog(
            onDismissRequest = {
                writeNfcOnceQrReady = false
                onDismissIncompleteProfile()
            },
            title = stringResource(R.string.safety_incomplete_profile_title),
            message = stringResource(
                if (prompt.missingFields.isEmpty()) {
                    R.string.safety_incomplete_profile_message_generic
                } else {
                    R.string.safety_incomplete_profile_message
                },
            ),
            dismissLabel = stringResource(R.string.safety_incomplete_profile_complete_action),
            onDismiss = {
                writeNfcOnceQrReady = false
                onDismissIncompleteProfile()
                onEditContacts()
            },
            confirmLabel = stringResource(R.string.safety_incomplete_profile_mint_anyway),
            onConfirm = onConfirmIncompleteProfileMint,
            icon = Icons.Rounded.WarningAmber,
        ) {
            if (prompt.missingFields.isNotEmpty()) {
                prompt.missingFields.forEach { field ->
                    Text(
                        text = "• ${missingFieldLabel(field)}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    if (showNfcDisabledDialog) {
        GlassDialog(
            onDismissRequest = { showNfcDisabledDialog = false },
            title = stringResource(R.string.safety_nfc_disabled_title),
            message = stringResource(R.string.safety_nfc_disabled_message),
            dismissLabel = stringResource(R.string.action_cancel),
            confirmLabel = stringResource(R.string.safety_nfc_open_settings),
            onConfirm = {
                showNfcDisabledDialog = false
                val nfcSettings = Intent(Settings.ACTION_NFC_SETTINGS)
                runCatching { context.startActivity(nfcSettings) }
                    .onFailure {
                        runCatching { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }
                    }
            },
            icon = Icons.Rounded.Nfc,
        )
    }

    if (nfcWriteState !is NfcWriteDialogState.Closed) {
        NfcWriteTagDialog(
            dialogState = nfcWriteState,
            shareUrl = state.local.shareUrl,
            expiresAtMs = state.local.shareUrlExpiresAtMs,
            onStateChange = { nfcWriteState = it },
            onNfcDisabledWhileOpen = {
                nfcWriteState = NfcWriteDialogState.Closed
                showNfcDisabledDialog = true
            },
            onDismiss = { nfcWriteState = NfcWriteDialogState.Closed },
        )
    }

    DetailScaffold(
        title = stringResource(R.string.feature_safety),
        onBack = onBack,
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (state.contacts.isEmpty() && !state.loading) {
                BentoCard(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.profile_contacts_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(
                        text = stringResource(R.string.profile_contacts_add_action),
                        onClick = onEditContacts,
                        leadingIcon = Icons.Rounded.PersonAdd,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Big Manual SOS Button
            BentoCard(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.safety_manual_sos_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.safety_manual_sos_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.height(12.dp))
                if (smsMissing || locationMissing || notificationsMissing) {
                    if (smsMissing) {
                        Text(
                            text = stringResource(R.string.safety_sos_perm_sms_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (locationMissing) {
                        Text(
                            text = stringResource(R.string.safety_sos_perm_location_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    if (notificationsMissing) {
                        Text(
                            text = stringResource(R.string.safety_sos_perm_notifications_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    PlainButton(
                        text = stringResource(R.string.safety_sos_perm_grant),
                        onClick = { sosPermissionLauncher.launch(context.missingPermissions(sosPermissions())) },
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                PrimaryButton(
                    text = stringResource(R.string.safety_trigger_sos_action),
                    // Without SMS it still emails, without location it omits the map link.
                    onClick = { context.startActivity(SosCountdownActivity.manualSosIntent(context)) },
                    leadingIcon = Icons.Rounded.Sos,
                    destructive = true,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                )
            }

            if (!canFullScreen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                BentoCard(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                        Text(
                            text = stringResource(R.string.safety_fullscreen_perm_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        PlainButton(
                            text = stringResource(R.string.action_enable),
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:${context.packageName}"),
                                )
                                runCatching { context.startActivity(intent) }
                            },
                        )
                    }
                }
            }

            // Fall detection toggles
            SectionHeader(title = stringResource(R.string.safety_fall_section))
            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val onFallToggle: (Boolean) -> Unit = { enable ->
                        if (enable) {
                            val missing = context.missingPermissions(
                                sosPermissions() + Manifest.permission.ACTIVITY_RECOGNITION,
                            )
                            if (missing.isEmpty()) {
                                enableFallDetection()
                            } else {
                                fallPermissionLauncher.launch(missing)
                            }
                        } else {
                            onToggleFallDetection(false)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = GlassTokens.MinTouchTarget)
                            .toggleable(
                                value = state.local.fallDetectionEnabled,
                                role = Role.Switch,
                                onValueChange = onFallToggle,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.safety_fall_toggle_title), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.safety_fall_toggle_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = state.local.fallDetectionEnabled, onCheckedChange = null)
                    }

                    if (fallNeedsNotifications && !state.local.fallDetectionEnabled) {
                        Text(
                            text = stringResource(R.string.safety_fall_needs_notifications),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = GlassTokens.MinTouchTarget)
                            .toggleable(
                                value = state.local.testModeEnabled,
                                role = Role.Switch,
                                onValueChange = onToggleTestMode,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.safety_test_mode_title), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.safety_test_mode_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = state.local.testModeEnabled, onCheckedChange = null)
                    }
                }
            }

            // Emergency Card & QR
            SectionHeader(title = stringResource(R.string.safety_card_title))
            BentoCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.safety_card_qr_cd),
                            modifier = Modifier.size(180.dp),
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.safety_card_no_qr),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // Side by side only while both labels fit on one line; otherwise stacked at full width.
                    AdaptiveColumns(modifier = Modifier.fillMaxWidth(), maxColumns = 2, horizontalSpacing = 10.dp) {
                        PrimaryButton(
                            text = stringResource(R.string.safety_mint_qr_action),
                            onClick = {
                                writeNfcOnceQrReady = false
                                onMintQrToken()
                            },
                            loading = state.mintingToken,
                            leadingIcon = Icons.Rounded.QrCode2,
                        )
                        SecondaryButton(
                            text = stringResource(R.string.safety_open_card_action),
                            onClick = {
                                context.startActivity(EmergencyCardActivity.openIntent(context))
                            },
                        )
                    }

                    SecondaryButton(
                        text = stringResource(R.string.safety_nfc_write_action),
                        onClick = {
                            nfcUnsupportedNotice = false
                            val linkReady = NfcPayloadPolicy.canEnableWriteButton(
                                shareUrl = state.local.shareUrl,
                                expiresAtMs = state.local.shareUrlExpiresAtMs,
                            )
                            val adapter = NfcAdapter.getDefaultAdapter(context)
                            when {
                                adapter == null -> nfcUnsupportedNotice = true
                                !adapter.isEnabled -> showNfcDisabledDialog = true
                                linkReady -> nfcWriteState = NfcWriteDialogState.Waiting
                                else -> {
                                    // Re-reads the clock, so a link that ran out while this screen was open counts too.
                                    permissionRefresh++
                                    writeNfcOnceQrReady = true
                                    onMintQrToken()
                                }
                            }
                        },
                        enabled = !shareUrlUnusable && !state.mintingToken,
                        leadingIcon = Icons.Rounded.Nfc,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (shareUrlCheck is NfcValidationResult.Invalid) {
                        Text(
                            text = stringResource(
                                if (shareUrlUnusable) R.string.safety_nfc_hint_link_unusable else R.string.safety_nfc_hint_needs_qr,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (nfcUnsupportedNotice) {
                        GlassBanner(
                            message = stringResource(R.string.safety_nfc_not_supported),
                            tone = GlassBannerTone.Warning,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }


                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = GlassTokens.MinTouchTarget)
                            .toggleable(
                                value = state.local.showCardOnLockScreen,
                                role = Role.Switch,
                                onValueChange = onToggleShowCardOnLockScreen,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.safety_card_lock_screen_title),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = stringResource(R.string.safety_card_lock_screen_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = state.local.showCardOnLockScreen, onCheckedChange = null)
                    }
                }
            }

            // Contacts
            SectionHeader(
                title = stringResource(R.string.profile_emergency_contacts_section),
                actionLabel = stringResource(
                    if (state.contacts.isEmpty()) {
                        R.string.profile_contacts_add_action
                    } else {
                        R.string.profile_contacts_edit_action
                    },
                ),
                onAction = onEditContacts,
            )
            BentoCard(onClick = onEditContacts, modifier = Modifier.fillMaxWidth()) {
                if (state.contacts.isEmpty()) {
                    Text(
                        text = stringResource(R.string.profile_contacts_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.contacts.forEach { contact ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.ContactEmergency,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "${contact.name} (${contact.relationship})",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        listOfNotNull(contact.phone, contact.email).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            state.error?.let { err ->
                GlassBanner(
                    message = err.asString(),
                    tone = GlassBannerTone.Error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** Runtime permissions an SOS uses: SMS to contacts, location for the map link, notifications for the alert. */
internal fun sosPermissions(): Array<String> = buildList {
    add(Manifest.permission.SEND_SMS)
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}.toTypedArray()

private fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private fun Context.missingPermissions(permissions: Array<String>): Array<String> =
    permissions.filterNot { isGranted(it) }.toTypedArray()

@Composable
private fun missingFieldLabel(field: String): String = when (field) {
    "emergency_contacts" -> stringResource(R.string.safety_missing_field_emergency_contacts)
    "blood_type" -> stringResource(R.string.safety_missing_field_blood_type)
    "allergies" -> stringResource(R.string.safety_missing_field_allergies)
    "chronic_conditions" -> stringResource(R.string.safety_missing_field_chronic_conditions)
    "medications" -> stringResource(R.string.safety_missing_field_medications)
    else -> field.replace('_', ' ')
}

private sealed interface NfcWriteDialogState {
    data object Closed : NfcWriteDialogState
    data object Waiting : NfcWriteDialogState
    data object Writing : NfcWriteDialogState
    data class Succeeded(val bytesWritten: Int) : NfcWriteDialogState
    data class Error(val reason: NfcWriteFailureReason) : NfcWriteDialogState
}

@Composable
private fun NfcWriteTagDialog(
    dialogState: NfcWriteDialogState,
    shareUrl: String?,
    expiresAtMs: Long?,
    onStateChange: (NfcWriteDialogState) -> Unit,
    onNfcDisabledWhileOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val adapter = remember(context) { NfcAdapter.getDefaultAdapter(context) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val writingGuard = remember { AtomicBoolean(false) }

    val latestShareUrl by rememberUpdatedState(shareUrl)
    val latestExpiresAtMs by rememberUpdatedState(expiresAtMs)
    val latestOnStateChange by rememberUpdatedState(onStateChange)

    var lifecycleResumed by remember { mutableStateOf(true) }
    // Keep reader mode active during Writing so Android does not drop the NFC RF field mid-transfer;
    // writingGuard prevents re-entrant writes, and reader mode disables on Succeeded, dismiss, or ON_PAUSE.
    val shouldListen = lifecycleResumed && dialogState !is NfcWriteDialogState.Succeeded

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        lifecycleResumed = false
        if (activity != null && adapter != null) {
            runCatching { adapter.disableReaderMode(activity) }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        lifecycleResumed = true
        if (dialogState !is NfcWriteDialogState.Succeeded && adapter != null && !adapter.isEnabled) {
            onNfcDisabledWhileOpen()
        }
    }

    DisposableEffect(shouldListen, activity, adapter) {
        if (shouldListen && activity != null && adapter != null && adapter.isEnabled) {
            val callback = NfcAdapter.ReaderCallback { tag ->
                if (!writingGuard.compareAndSet(false, true)) return@ReaderCallback
                scope.launch {
                    // Keep the guard latched after a successful write so a second tap cannot rewrite the
                    // sticker while reader mode is being torn down; release it on every other exit path.
                    var succeeded = false
                    try {
                        latestOnStateChange(NfcWriteDialogState.Writing)
                        val result = NfcTagWriter.writeEmergencyUrl(
                            tag = tag,
                            shareUrl = latestShareUrl,
                            expiresAtMs = latestExpiresAtMs,
                        )
                        when (result) {
                            is NfcWriteResult.Success -> {
                                succeeded = true
                                runCatching { adapter.disableReaderMode(activity) }
                                NfcTagWriter.triggerSuccessHaptic(context)
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                latestOnStateChange(NfcWriteDialogState.Succeeded(result.bytesWritten))
                            }
                            is NfcWriteResult.Failure -> {
                                latestOnStateChange(NfcWriteDialogState.Error(result.reason))
                            }
                        }
                    } finally {
                        if (!succeeded) writingGuard.set(false)
                    }
                }
            }
            runCatching {
                adapter.enableReaderMode(
                    activity,
                    callback,
                    NfcTagWriter.READER_MODE_FLAGS,
                    null,
                )
            }
        }
        onDispose {
            if (activity != null && adapter != null) {
                runCatching { adapter.disableReaderMode(activity) }
            }
        }
    }

    val title = when (dialogState) {
        is NfcWriteDialogState.Succeeded -> stringResource(R.string.safety_nfc_dialog_success_title)
        else -> stringResource(R.string.safety_nfc_dialog_title)
    }
    val message = when (dialogState) {
        NfcWriteDialogState.Waiting -> stringResource(R.string.safety_nfc_dialog_waiting)
        NfcWriteDialogState.Writing -> stringResource(R.string.safety_nfc_dialog_writing)
        is NfcWriteDialogState.Succeeded -> stringResource(
            R.string.safety_nfc_dialog_success_message,
            dialogState.bytesWritten,
        )
        is NfcWriteDialogState.Error -> nfcFailureMessage(dialogState.reason)
        NfcWriteDialogState.Closed -> ""
    }
    val icon = when (dialogState) {
        is NfcWriteDialogState.Succeeded -> Icons.Rounded.CheckCircle
        is NfcWriteDialogState.Error -> Icons.Rounded.WarningAmber
        else -> Icons.Rounded.Nfc
    }
    val confirmLabel = when (dialogState) {
        is NfcWriteDialogState.Succeeded -> stringResource(R.string.action_close)
        else -> stringResource(R.string.action_cancel)
    }

    // Closing the dialog disables reader mode; doing that while NDEF pages are being written can leave
    // a half-written sticker, so Back, scrim and Cancel are all locked during Writing.
    val dismissible = dialogState !is NfcWriteDialogState.Writing
    val guardedDismiss: () -> Unit = { if (dismissible) onDismiss() }
    GlassDialog(
        onDismissRequest = guardedDismiss,
        title = title,
        message = message,
        confirmLabel = confirmLabel,
        onConfirm = guardedDismiss,
        confirmEnabled = dismissible,
        icon = icon,
        dismissOnScrimClick = dismissible,
    ) {
        if (dialogState is NfcWriteDialogState.Waiting || dialogState is NfcWriteDialogState.Writing) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                GlassSpinner(size = 28.dp)
            }
        }
    }
}

@Composable
private fun nfcFailureMessage(reason: NfcWriteFailureReason): String = when (reason) {
    NfcWriteFailureReason.MissingUrl,
    NfcWriteFailureReason.ExpiredUrl,
    -> stringResource(R.string.safety_nfc_error_missing_or_expired)
    NfcWriteFailureReason.InvalidUrl -> stringResource(R.string.safety_nfc_error_invalid_url)
    NfcWriteFailureReason.UnsupportedTag -> stringResource(R.string.safety_nfc_error_unsupported)
    NfcWriteFailureReason.ReadOnlyTag -> stringResource(R.string.safety_nfc_error_read_only)
    is NfcWriteFailureReason.InsufficientCapacity -> stringResource(
        R.string.safety_nfc_error_capacity,
        reason.requiredBytes,
        reason.availableBytes,
    )
    NfcWriteFailureReason.TagLost -> stringResource(R.string.safety_nfc_error_tag_lost)
    NfcWriteFailureReason.IoError -> stringResource(R.string.safety_nfc_error_io)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
