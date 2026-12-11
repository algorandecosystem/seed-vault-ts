package eco.algorand.seedvault

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.modules.core.PermissionAwareActivity
import com.facebook.react.modules.core.PermissionListener
import io.github.michaeltchuangllc.seedvault.sdk.client.SolanaSeedVaultClient
import io.github.michaeltchuangllc.seedvault.sdk.domain.model.SeedVaultLimits
import io.github.michaeltchuangllc.seedvault.sdk.domain.model.SolanaSigningRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * React Native bridge over the SDK's [SolanaSeedVaultClient] (the Solana Mobile Seed Vault).
 * The Solana Mobile vault types stay inside the SDK; this module only launches the intents it returns.
 */
class SolanaSeedVaultServiceModule(
    private val reactContext: ReactApplicationContext,
) : NativeSolanaSeedVaultServiceSpec(reactContext), ActivityEventListener {
    private val client = SolanaSeedVaultClient(reactContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingActivityResults = ConcurrentHashMap<Int, PendingResult>()
    private val nextRequestCode = AtomicInteger(REQUEST_CODE_START)

    private class PendingResult(
        val promise: Promise,
        val onResult: (resultCode: Int, data: Intent?) -> Any?,
    )

    init {
        reactContext.addActivityEventListener(this)
    }

    override fun getName(): String = NAME

    override fun isAvailable(promise: Promise) {
        promise.resolve(SolanaSeedVaultClient.isAvailable(reactContext))
    }

    override fun hasUnauthorizedSeeds(promise: Promise) {
        launchServiceCall(promise) { client.getSnapshot().hasUnauthorizedSeeds }
    }

    override fun getAuthorizedSeeds(promise: Promise) {
        launchServiceCall(promise) {
            JSONArray().apply {
                client.getSnapshot().seeds.forEach { seed ->
                    put(
                        JSONObject().apply {
                            put("authToken", seed.authToken.toString())
                            put("name", seed.name)
                            put(
                                "accounts",
                                JSONArray().apply {
                                    seed.accounts.forEach { account ->
                                        put(
                                            JSONObject().apply {
                                                put("id", account.accountId.toString())
                                                put("address", account.publicKeyEncoded)
                                                put("name", account.name)
                                                put("derivationPath", account.derivationPath.toString())
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            }.toString()
        }
    }

    override fun authorizeSeed(promise: Promise) {
        if (!SolanaSeedVaultClient.isAvailable(reactContext)) {
            reject(promise, IllegalStateException("Solana Seed Vault is not installed"))
            return
        }

        val activity = reactContext.currentActivity
        if (activity == null) {
            reject(promise, IllegalStateException("A foreground activity is required to authorize Seed Vault"))
            return
        }

        requestAccessPermission(activity, promise) { granted ->
            if (!granted) {
                promise.resolve(false)
                return@requestAccessPermission
            }
            try {
                launchForResult(client.authorizeSeedIntent(), promise) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) {
                        client.authorizationResult(resultCode, data)
                        true
                    } else {
                        false
                    }
                }
            } catch (error: Exception) {
                reject(promise, error)
            }
        }
    }

    override fun signMessage(address: String, message: String, promise: Promise) {
        signWithAccount(promise, address) { authToken, path, _ ->
            launchForResult(client.signMessageIntent(message, authToken, path), promise) { resultCode, data ->
                if (resultCode == Activity.RESULT_OK) client.messageSignatureResult(resultCode, data) else null
            }
        }
    }

    override fun signTransaction(address: String, transaction: String, promise: Promise) {
        signWithAccount(promise, address) { authToken, path, _ ->
            launchForResult(client.signingIntent(transaction, authToken, path), promise) { resultCode, data ->
                if (resultCode == Activity.RESULT_OK) client.signatureResult(resultCode, data) else null
            }
        }
    }

    override fun getMaxBatchSize(promise: Promise) {
        launchServiceCall(promise) { client.getSnapshot().limits.maxSigningRequests }
    }

    override fun signTransactions(address: String, transactions: ReadableArray, promise: Promise) {
        signWithAccount(promise, address) { authToken, path, limits ->
            val requests = signingRequests(transactions, path)
            launchForResult(client.signTransactionsIntent(authToken, requests, limits), promise) { resultCode, data ->
                if (resultCode == Activity.RESULT_OK) batchSignaturesJson(client.batchSignatureResult(resultCode, data)) else null
            }
        }
    }

    override fun signMessages(address: String, messages: ReadableArray, promise: Promise) {
        signWithAccount(promise, address) { authToken, path, limits ->
            val requests = signingRequests(messages, path)
            launchForResult(client.signMessagesIntent(authToken, requests, limits), promise) { resultCode, data ->
                if (resultCode == Activity.RESULT_OK) batchSignaturesJson(client.batchMessageSignatureResult(resultCode, data)) else null
            }
        }
    }

    /** Looks up the authorized account behind [address] and runs [launch] with its seed token, path and the vault limits. */
    private fun signWithAccount(
        promise: Promise,
        address: String,
        launch: (authToken: Long, path: Uri, limits: SeedVaultLimits) -> Unit,
    ) {
        scope.launch {
            try {
                val snapshot = client.getSnapshot()
                val (authToken, path) = snapshot.seeds.firstNotNullOfOrNull { seed ->
                    seed.accounts.firstOrNull { it.publicKeyEncoded == address }?.let { seed.authToken to it.derivationPath }
                } ?: throw IllegalArgumentException("No authorized Seed Vault account matches $address")
                launch(authToken, path, snapshot.limits)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reject(promise, error)
            }
        }
    }

    private fun signingRequests(payloads: ReadableArray, path: Uri): List<SolanaSigningRequest> =
        List(payloads.size()) { index ->
            val payload = requireNotNull(payloads.getString(index)) { "Payload $index must be a base64 string" }
            SolanaSigningRequest(payload, listOf(path))
        }

    /** One signature per request: each request is signed by the single account that was asked for. */
    private fun batchSignaturesJson(signatures: List<List<String>>): String =
        JSONArray(signatures.map { it.single() }).toString()

    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        val pending = pendingActivityResults.remove(requestCode) ?: return
        try {
            pending.promise.resolve(pending.onResult(resultCode, data))
        } catch (error: Exception) {
            reject(pending.promise, error)
        }
    }

    override fun onNewIntent(intent: Intent) = Unit

    override fun invalidate() {
        reactContext.removeActivityEventListener(this)
        scope.cancel()
        pendingActivityResults.values.forEach { pending ->
            pending.promise.reject("E_SEED_VAULT_UNAVAILABLE", "React Native context was invalidated")
        }
        pendingActivityResults.clear()
        super.invalidate()
    }

    private fun requestAccessPermission(
        activity: Activity,
        promise: Promise,
        onResult: (Boolean) -> Unit,
    ) {
        val permission = SolanaSeedVaultClient.PERMISSION_ACCESS_SEED_VAULT
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            onResult(true)
            return
        }

        val permissionAwareActivity = activity as? PermissionAwareActivity
        if (permissionAwareActivity == null) {
            reject(promise, IllegalStateException("The current activity cannot request Android permissions"))
            return
        }

        val requestCode = nextRequestCode.getAndIncrement()
        permissionAwareActivity.requestPermissions(
            arrayOf(permission),
            requestCode,
            PermissionListener { resultCode, _, grantResults ->
                if (resultCode != requestCode) {
                    false
                } else {
                    onResult(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
                    true
                }
            },
        )
    }

    private fun launchForResult(
        intent: Intent,
        promise: Promise,
        onResult: (resultCode: Int, data: Intent?) -> Any?,
    ) {
        val activity = reactContext.currentActivity
        if (activity == null) {
            reject(promise, IllegalStateException("A foreground activity is required for Seed Vault"))
            return
        }

        val requestCode = nextRequestCode.getAndIncrement()
        pendingActivityResults[requestCode] = PendingResult(promise, onResult)
        UiThreadUtil.runOnUiThread {
            try {
                activity.startActivityForResult(intent, requestCode)
            } catch (error: Exception) {
                pendingActivityResults.remove(requestCode)
                reject(promise, error)
            }
        }
    }

    private fun launchServiceCall(promise: Promise, operation: suspend () -> Any?) {
        scope.launch {
            try {
                promise.resolve(operation())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reject(promise, error)
            }
        }
    }

    private fun reject(promise: Promise, error: Exception) {
        val code = when (error) {
            is SecurityException -> ERROR_SECURITY
            is IllegalArgumentException -> ERROR_INVALID_REQUEST
            else -> ERROR_UNAVAILABLE
        }
        promise.reject(code, error.message, error)
    }

    companion object {
        const val NAME = "SolanaSeedVaultService"
        private const val REQUEST_CODE_START = 0x5F00
        private const val ERROR_SECURITY = "E_SEED_VAULT_SECURITY"
        private const val ERROR_INVALID_REQUEST = "E_SEED_VAULT_INVALID_REQUEST"
        private const val ERROR_UNAVAILABLE = "E_SEED_VAULT_UNAVAILABLE"
    }
}
