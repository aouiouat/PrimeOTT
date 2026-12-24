package com.primeott.app.presentation.auth

import android.app.Activity
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.primeott.app.core.AppConfig
import java.security.MessageDigest
import java.util.UUID

sealed class GoogleAuthResult {
    data class Success(
        val idToken: String,
        val email: String,
        val displayName: String,
        val profilePictureUrl: String
    ) : GoogleAuthResult()

    object Cancelled : GoogleAuthResult()
    object NoAccount : GoogleAuthResult()
    object MissingClientId : GoogleAuthResult()
    data class Error(val message: String) : GoogleAuthResult()
}

/**
 * Official Android Credential Manager helper for Sign in with Google.
 * Displays the modern Google Sign-In bottom sheet with profile photos and returns a real Google ID Token.
 */
object GoogleCredentialAuthHelper {
    private const val TAG = "GoogleCredAuth"

    suspend fun signInWithGoogle(activity: Activity): GoogleAuthResult {
        val webClientId = AppConfig.GOOGLE_WEB_CLIENT_ID.trim()
        if (webClientId.isEmpty()) {
            Log.e(TAG, "GOOGLE_WEB_CLIENT_ID is empty. Configure it in secrets.properties.")
            return GoogleAuthResult.MissingClientId
        }

        val credentialManager = CredentialManager.create(activity)
        val rawNonce = UUID.randomUUID().toString()
        val hashedNonce = MessageDigest.getInstance("SHA-256")
            .digest(rawNonce.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val googleOption = GetSignInWithGoogleOption.Builder(webClientId)
            .setNonce(hashedNonce)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleOption)
            .build()

        return try {
            val result = credentialManager.getCredential(
                context = activity,
                request = request
            )
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                GoogleAuthResult.Success(
                    idToken = googleCred.idToken,
                    email = googleCred.id.trim(),
                    displayName = (googleCred.displayName ?: "").trim(),
                    profilePictureUrl = googleCred.profilePictureUri?.toString().orEmpty()
                )
            } else {
                Log.e(TAG, "Unexpected credential type: ${credential.type}")
                GoogleAuthResult.Error("Unexpected Google credential type")
            }
        } catch (_: GetCredentialCancellationException) {
            GoogleAuthResult.Cancelled
        } catch (e: NoCredentialException) {
            Log.w(TAG, "No Google credential available on device", e)
            GoogleAuthResult.NoAccount
        } catch (e: GoogleIdTokenParsingException) {
            Log.e(TAG, "Failed to parse Google ID token", e)
            GoogleAuthResult.Error(e.message ?: "Invalid Google ID token")
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Credential Manager error: ${e.type} - ${e.message}", e)
            GoogleAuthResult.Error(e.errorMessage?.toString() ?: e.message ?: "Google Sign-In failed")
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error during Google Sign-In", e)
            GoogleAuthResult.Error(e.message ?: "Google Sign-In failed")
        }
    }
}
