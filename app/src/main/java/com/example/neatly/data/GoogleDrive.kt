package com.example.neatly.data

import android.accounts.Account
import android.content.Context
import android.content.Intent
import com.example.neatly.sync.DriveFolder
import com.example.neatly.sync.SyncProblem
import com.example.neatly.sync.SyncStoppedException
import com.example.neatly.sync.UnreachableException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Signing in with a Google account that's on this device, and the hidden folder in its Drive. Google Play
 * services keeps the person signed in, so Neatly only remembers which account it was.
 */
object GoogleDrive {
    private val scope = Scope("https://www.googleapis.com/auth/drive.appdata")
    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).build() }

    /** Some devices don't have Google Play services. */
    fun isAvailable(context: Context) = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) !in listOf(ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_INVALID)

    private fun request(email: String?) = AuthorizationRequest.builder().setRequestedScopes(listOf(scope)).apply {
        if (email != null) setAccount(Account(email, "com.google")) else setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
    }.build()

    /** Waits for Google Play services. Call it off the main thread. */
    private fun <T> wait(task: Task<T>): T = try { Tasks.await(task, 60, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw (e.cause as? ApiException)?.let(::plain) ?: IOException("Google Play services didn't answer", e) }
        catch (e: TimeoutException) { throw UnreachableException(e) }

    private fun unregistered(e: ApiException) = e.statusCode == CommonStatusCodes.DEVELOPER_ERROR || listOf("28444", "UNREGISTERED").any { it in e.message.orEmpty() }

    /** [asking] is while the person is signing in, when "internal error" nearly always means the app isn't registered. */
    private fun plain(e: ApiException, asking: Boolean = false): Exception = when {
        // This app's id and signing key aren't registered with Google: see windows/README.md.
        unregistered(e) -> IOException("Google doesn't recognise this copy of Neatly, so it can't sign in", e)
        asking && e.statusCode == CommonStatusCodes.INTERNAL_ERROR -> IOException("Google couldn't sign you in. It may not recognise this copy of Neatly.", e)
        e.statusCode in listOf(CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT, CommonStatusCodes.INTERNAL_ERROR, CommonStatusCodes.INTERRUPTED, CommonStatusCodes.CONNECTION_SUSPENDED_DURING_CALL, CommonStatusCodes.RECONNECTION_TIMED_OUT) -> UnreachableException(e)
        // "Cancelled" is also what it says when the account isn't on this device any more.
        e.statusCode in listOf(CommonStatusCodes.CANCELED, CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT, CommonStatusCodes.RESOLUTION_REQUIRED) -> SyncStoppedException(SyncProblem.SignedOut)
        else -> IOException("Google couldn't sign you in (${e.statusCode})", e)
    }

    /**
     * Starts signing in. If the answer has something to show (hasResolution), show it and give what comes
     * back to [finish]; otherwise it's ready for [email]. [again] is the account to sign in to again. If
     * that's not on this device any more, the person can add it.
     */
    suspend fun start(context: Context, again: String?): AuthorizationResult = withContext(Dispatchers.IO) {
        val client = Identity.getAuthorizationClient(context)
        try { wait(client.authorize(request(again))) } catch (e: SyncStoppedException) { if (again == null) throw e; wait(client.authorize(request(null))) }
    }

    /** Null if the person changed their mind. */
    suspend fun finish(context: Context, data: Intent?): String? {
        if (data == null) return null
        val result = try { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data) } catch (e: ApiException) {
            if (e.statusCode == CommonStatusCodes.CANCELED && !unregistered(e)) return null
            throw plain(e, asking = true)
        }
        return email(result)
    }

    /** Which account it was. */
    suspend fun email(result: AuthorizationResult): String = withContext(Dispatchers.IO) {
        val token = result.accessToken
        if (token == null || scope.scopeUri !in result.grantedScopes) throw IOException("Neatly needs permission to keep its own data in Google Drive. Try again.")
        DriveFolder(http) { token }.account()
    }

    fun folder(context: Context, email: String): DriveFolder {
        val client = Identity.getAuthorizationClient(context.applicationContext)
        val lock = Any()
        var token: String? = null
        var until = 0L
        return DriveFolder(http) { renew ->
            synchronized(lock) {
                token?.takeIf { !renew && System.currentTimeMillis() < until } ?: run {
                    token?.let { if (renew) wait(client.clearToken(ClearTokenRequest.builder().setToken(it).build())) }
                    val result = wait(client.authorize(request(email)))
                    if (result.hasResolution()) throw SyncStoppedException(SyncProblem.SignedOut)
                    // They last an hour. Play services hands out the same one until it's nearly over.
                    (result.accessToken ?: throw SyncStoppedException(SyncProblem.SignedOut)).also { token = it; until = System.currentTimeMillis() + 5 * 60_000 }
                }
            }
        }
    }
}
