package dev.atdev.nexora

import android.app.Activity
import android.content.Context
import android.net.Uri

/**
 * Offline account adapter for the F-Droid build.
 * The F-Droid variant does not include hosted OAuth or account networking.
 */
class SupabaseAuth(context: Context) {
    fun accountLabel(): String? = null

    fun startOAuth(activity: Activity, provider: String) {
        throw UnsupportedOperationException("NEXORA Accounts are not included in this F-Droid build.")
    }

    fun handleDeepLink(uri: Uri?, callback: (Result<String>) -> Unit): Boolean = false

    fun refreshIfNeeded(callback: (Result<String?>) -> Unit) {
        callback(Result.success(null))
    }

    fun signOut(callback: (Result<Unit>) -> Unit) {
        callback(Result.success(Unit))
    }
}
