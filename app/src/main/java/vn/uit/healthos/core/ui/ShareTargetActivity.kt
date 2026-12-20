package vn.uit.healthos.core.ui

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import vn.uit.healthos.MainActivity
import vn.uit.healthos.R
import java.io.File

/**
 * Trampoline activity (`noHistory="true"`, `excludeFromRecents="true"`) that accepts `ACTION_SEND` image shares
 * from external apps (Google Photos, Zalo, Gallery), validates the URI/FD against Confused Deputy attacks via
 * [IncomingSharedImage], copies the verified image into `cacheDir/shared/shared_<uuid>.img`, strips untrusted extras,
 * and hands off to HealthOS's singleTask [MainActivity] so HealthOS never gets trapped inside the caller's task.
 */
class ShareTargetActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        if (incoming?.action != Intent.ACTION_SEND) {
            IncomingSharedImage.stripShareExtras(incoming)
            finish()
            return
        }

        lifecycleScope.launch {
            var acceptedFile: File? = null
            try {
                when (val result = IncomingSharedImage.ingestFromIntent(applicationContext, incoming)) {
                    is SharedImageIngestResult.Accepted -> {
                        acceptedFile = result.file
                        val forward = Intent(this@ShareTargetActivity, MainActivity::class.java).apply {
                            action = IncomingSharedImage.ACTION_HANDLE_SHARED_IMAGE
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
                            )
                            putExtra(IncomingSharedImage.EXTRA_SHARED_IMAGE_PATH, result.file.absolutePath)
                        }
                        try {
                            startActivity(forward)
                            acceptedFile = null
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not forward the shared image: ${e.javaClass.simpleName}")
                            IncomingSharedImage.deleteTempFile(applicationContext.cacheDir, result.file)
                            acceptedFile = null
                        }
                    }
                    is SharedImageIngestResult.Rejected -> {
                        Log.w(TAG, "Rejected incoming share: ${result.reason}")
                        if (result.reason != SharedImageRejectionReason.CANCELLED) {
                            val messageRes = if (result.reason == SharedImageRejectionReason.FILE_TOO_LARGE) {
                                R.string.share_target_error_too_large
                            } else {
                                R.string.share_target_error_invalid_image
                            }
                            Toast.makeText(applicationContext, messageRes, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                finish()
            } catch (e: CancellationException) {
                acceptedFile?.let { IncomingSharedImage.deleteTempFile(applicationContext.cacheDir, it) }
                throw e
            }
        }
    }

    private companion object {
        const val TAG = "ShareTarget"
    }
}
