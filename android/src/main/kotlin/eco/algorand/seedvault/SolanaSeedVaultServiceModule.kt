package eco.algorand.seedvault

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Base64
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.UiThreadUtil
import com.facebook.react.modules.core.PermissionAwareActivity
import com.facebook.react.modules.core.PermissionListener
import com.solanamobile.seedvault.SigningRequest
import com.solanamobile.seedvault.Wallet
import com.solanamobile.seedvault.WalletContractV1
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

class SolanaSeedVaultServiceModule(
    private val reactContext: ReactApplicationContext,
) : NativeSolanaSeedVaultServiceSpec(reactContext), ActivityEventListener {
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
        promise.resolve(isVaultInstalled())
    }

    override fun hasUnauthorizedSeeds(promise: Promise) {
        launchServiceCall(promise) {
            Wallet.hasUnauthorizedSeedsForPurpose(
                reactContext,
                WalletContractV1.PURPOSE_SIGN_SOLANA_TRANSACTION,
            )
        }
    }

    override fun getAuthorizedSeeds(promise: Promise) {
        launchServiceCall(promise) {
            val seeds = mutableListOf<Pair<Long, String>>()
            Wallet.getAuthorizedSeeds(reactContext, WalletContractV1.AUTHORIZED_SEEDS_ALL_COLUMNS)?.use {
                val tokenIndex = it.getColumnIndexOrThrow(WalletContractV1.AUTHORIZED_SEEDS_AUTH_TOKEN)
                val nameIndex = it.getColumnIndexOrThrow(WalletContractV1.AUTHORIZED_SEEDS_SEED_NAME)
                while (it.moveToNext()) seeds.add(it.getLong(tokenIndex) to it.getString(nameIndex))
            }
            JSONArray().apply {
                seeds.forEach { (authToken, name) ->
                    put(
                        JSONObject().apply {
                            put("authToken", authToken.toString())
                            put("name", name)
                            put("accounts", userWalletAccounts(authToken))
                        },
                    )
                }
            }.toString()
        }
    }

    override fun authorizeSeed(promise: Promise) {
        if (!isVaultInstalled()) {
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
                launchForResult(
                    Wallet.authorizeSeed(reactContext, WalletContractV1.PURPOSE_SIGN_SOLANA_TRANSACTION),
                    promise,
                ) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) {
                        Wallet.onAuthorizeSeedResult(resultCode, data)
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
        launchSigning(address, message, isMessage = true, promise)
    }

    override fun signTransaction(address: String, transaction: String, promise: Promise) {
        launchSigning(address, transaction, isMessage = false, promise)
    }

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

    private fun userWalletAccounts(authToken: Long): JSONArray {
        val accounts = JSONArray()
        Wallet.getAccounts(
            reactContext,
            authToken,
            WalletContractV1.ACCOUNTS_ALL_COLUMNS,
            WalletContractV1.ACCOUNTS_ACCOUNT_IS_USER_WALLET,
            "1",
        )?.use {
            val idIndex = it.getColumnIndexOrThrow(WalletContractV1.ACCOUNTS_ACCOUNT_ID)
            val pathIndex = it.getColumnIndexOrThrow(WalletContractV1.ACCOUNTS_BIP32_DERIVATION_PATH)
            val keyIndex = it.getColumnIndexOrThrow(WalletContractV1.ACCOUNTS_PUBLIC_KEY_ENCODED)
            val nameIndex = it.getColumnIndexOrThrow(WalletContractV1.ACCOUNTS_ACCOUNT_NAME)
            while (it.moveToNext()) {
                accounts.put(
                    JSONObject().apply {
                        put("id", it.getLong(idIndex).toString())
                        put("address", it.getString(keyIndex))
                        put("name", if (it.isNull(nameIndex)) JSONObject.NULL else it.getString(nameIndex))
                        put("derivationPath", it.getString(pathIndex))
                    },
                )
            }
        }
        return accounts
    }

    private fun findAccount(address: String): Pair<Long, Uri>? {
        val tokens = mutableListOf<Long>()
        Wallet.getAuthorizedSeeds(reactContext, arrayOf(WalletContractV1.AUTHORIZED_SEEDS_AUTH_TOKEN))?.use {
            while (it.moveToNext()) tokens.add(it.getLong(0))
        }
        for (token in tokens) {
            Wallet.getAccounts(
                reactContext,
                token,
                arrayOf(
                    WalletContractV1.ACCOUNTS_BIP32_DERIVATION_PATH,
                    WalletContractV1.ACCOUNTS_PUBLIC_KEY_ENCODED,
                ),
                WalletContractV1.ACCOUNTS_PUBLIC_KEY_ENCODED,
                address,
            )?.use {
                if (it.moveToNext()) return token to Uri.parse(it.getString(0))
            }
        }
        return null
    }

    private fun launchSigning(address: String, payload: String, isMessage: Boolean, promise: Promise) {
        scope.launch {
            try {
                val (authToken, path) = findAccount(address)
                    ?: throw IllegalArgumentException("No authorized Seed Vault account matches $address")
                val requests = arrayListOf(SigningRequest(decode(payload), listOf(path)))
                val intent = if (isMessage) {
                    Wallet.signMessages(reactContext, authToken, requests)
                } else {
                    Wallet.signTransactions(reactContext, authToken, requests)
                }
                launchForResult(intent, promise) { resultCode, data ->
                    signatureOf(resultCode, data, isMessage)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reject(promise, error)
            }
        }
    }

    private fun signatureOf(resultCode: Int, data: Intent?, isMessage: Boolean): String? {
        if (resultCode != Activity.RESULT_OK) return null
        val responses = if (isMessage) {
            Wallet.onSignMessagesResult(resultCode, data)
        } else {
            Wallet.onSignTransactionsResult(resultCode, data)
        }
        val signature = responses.singleOrNull()?.signatures?.singleOrNull()
            ?: throw IllegalStateException("Seed Vault must return exactly one signature")
        return encode(signature)
    }

    private fun isVaultInstalled(): Boolean =
        try {
            @Suppress("DEPRECATION")
            reactContext.packageManager.getPackageInfo(VAULT_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun requestAccessPermission(
        activity: Activity,
        promise: Promise,
        onResult: (Boolean) -> Unit,
    ) {
        if (activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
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
            arrayOf(PERMISSION),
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

    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.DEFAULT)

    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)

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
        private const val VAULT_PACKAGE = "com.solanamobile.seedvaultimpl"
        private const val PERMISSION = "com.solanamobile.seedvault.ACCESS_SEED_VAULT"
        private const val REQUEST_CODE_START = 0x5F00
        private const val ERROR_SECURITY = "E_SEED_VAULT_SECURITY"
        private const val ERROR_INVALID_REQUEST = "E_SEED_VAULT_INVALID_REQUEST"
        private const val ERROR_UNAVAILABLE = "E_SEED_VAULT_UNAVAILABLE"
    }
}
