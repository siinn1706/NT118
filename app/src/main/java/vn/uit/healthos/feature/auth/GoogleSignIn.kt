package vn.uit.healthos.feature.auth

import android.app.Activity
import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.withTimeoutOrNull
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.core.data.session.UserDataCleanup
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Singleton

/** A Google ID token together with the nonce it was requested with; the server checks that the two belong together. */
class GoogleIdentity(val idToken: String, val nonce: String)

sealed interface GoogleSignInResult {
    data class Success(val identity: GoogleIdentity) : GoogleSignInResult

    /** The user closed Google's sheet. */
    data object Cancelled : GoogleSignInResult

    /** No Google account on the phone, or Google Play services is missing or too old. */
    data object Unavailable : GoogleSignInResult

    data object Failed : GoogleSignInResult
}

/** Asks the phone for the user's Google account. */
interface GoogleSignIn {
    /** False when the build has no Google client id; the screens then hide the button. */
    val isConfigured: Boolean

    suspend fun requestIdentity(activity: Activity): GoogleSignInResult

    /** Makes Google ask for the account again next time. */
    suspend fun forgetAccount()
}

internal class CredentialManagerGoogleSignIn(
    private val context: Context,
    private val webClientId: String,
) : GoogleSignIn {

    override val isConfigured: Boolean = webClientId.isNotBlank()

    override suspend fun requestIdentity(activity: Activity): GoogleSignInResult {
        val nonce = newNonce()
        val option = GetSignInWithGoogleOption.Builder(webClientId)
            .setNonce(sha256Hex(nonce))
            .build()
        return try {
            val credential = CredentialManager.create(activity)
                .getCredential(activity, GetCredentialRequest(listOf(option)))
                .credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                GoogleSignInResult.Success(GoogleIdentity(idToken, nonce))
            } else {
                GoogleSignInResult.Failed
            }
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Google sign-in ended without a credential", e)
            e.toResult()
        } catch (e: GoogleIdTokenParsingException) {
            Log.w(TAG, "Google returned an unreadable credential", e)
            GoogleSignInResult.Failed
        }
    }

    override suspend fun forgetAccount() {
        if (!isConfigured) return
        // Sign-out waits for this, so a phone whose Play services do not answer must not hold it up.
        withTimeoutOrNull(FORGET_TIMEOUT_MILLIS) {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        }
    }

    private companion object {
        const val TAG = "GoogleSignIn"
        const val FORGET_TIMEOUT_MILLIS = 3_000L
    }
}

internal fun GetCredentialException.toResult(): GoogleSignInResult = when (this) {
    // Play services uses status 16 both for "Cancelled by user" and for a client id or signing key it does not
    // recognise ("Account reauth failed"); only the text tells them apart.
    is GetCredentialCancellationException -> {
        val message = errorMessage?.toString().orEmpty()
        if (message.startsWith("[16]") && !message.contains("cancel", ignoreCase = true)) {
            GoogleSignInResult.Failed
        } else {
            GoogleSignInResult.Cancelled
        }
    }
    is NoCredentialException,
    is GetCredentialProviderConfigurationException,
    is GetCredentialUnsupportedException,
    -> GoogleSignInResult.Unavailable
    else -> GoogleSignInResult.Failed
}

private fun newNonce(): String {
    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}

/** What the server recomputes from the raw nonce, so the format is part of the API contract. */
internal fun sha256Hex(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

@Module
@InstallIn(SingletonComponent::class)
object GoogleSignInModule {
    @Provides
    @Singleton
    fun provideGoogleSignIn(@ApplicationContext context: Context): GoogleSignIn =
        CredentialManagerGoogleSignIn(context, BuildConfig.GOOGLE_WEB_CLIENT_ID)

    @Provides
    @IntoSet
    fun provideGoogleSignInCleanup(googleSignIn: GoogleSignIn): UserDataCleanup = object : UserDataCleanup {
        override suspend fun clear() = googleSignIn.forgetAccount()

        // Runs while the next account is signing in, whose own Google choice must stay.
        override suspend fun clearForAccountSwitch() = Unit
    }
}
