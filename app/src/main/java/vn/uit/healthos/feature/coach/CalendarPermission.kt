package vn.uit.healthos.feature.coach

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat

/** The calendar permission as the UI needs it: how to ask, and whether the system will refuse to ask again. */
class CalendarPermissionRequest internal constructor(
    val request: () -> Unit,
    val permanentlyDenied: Boolean,
    val openAppSettings: () -> Unit,
)

/**
 * Asks for `READ_CALENDAR` only when [CalendarPermissionRequest.request] is called, never on its own. [onResult]
 * receives the system's answer. After a refusal that the system will not let the app repeat, [permanentlyDenied]
 * becomes true so the screen can point to App info instead.
 */
@Composable
fun rememberCalendarPermissionRequest(onResult: (granted: Boolean) -> Unit): CalendarPermissionRequest {
    val context = LocalContext.current
    var permanentlyDenied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context.findActivity()
        permanentlyDenied = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CALENDAR)
        onResult(granted)
    }
    return CalendarPermissionRequest(
        request = { launcher.launch(Manifest.permission.READ_CALENDAR) },
        permanentlyDenied = permanentlyDenied,
        openAppSettings = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
    )
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
