package es.zombielawng.nom.homeandi.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction over the secure secret storage so callers (and unit tests) can
 * swap the Keystore-backed [SecretManager] for an in-memory fake.
 *
 * Account naming mirrors iOS `KeychainManager`:
 *  - [ACCOUNT_GLOBAL_API_KEY] global server API key
 *  - `preset.<uuid>` per-preset API key
 *  - `mcp.<uuid>` per-MCP-server bearer token
 */
interface SecretStore {
    fun put(account: String, value: String)
    fun get(account: String): String?
    fun delete(account: String)

    companion object {
        const val ACCOUNT_GLOBAL_API_KEY = "global_api_key"

        fun presetAccount(presetId: String) = "preset.$presetId"
        fun mcpAccount(serverId: String) = "mcp.$serverId"
    }
}

/**
 * Android counterpart of iOS `KeychainManager` (decision D4): secrets are
 * encrypted with a 256-bit AES-GCM key held in the Android Keystore
 * (hardware-backed where available) and only the ciphertext — stored as
 * base64 in a dedicated, backup-excluded SharedPreferences file — ever hits
 * disk. The Keystore key never leaves the device, so backed-up or extracted
 * ciphertext is unreadable elsewhere.
 *
 * All failures are logged and swallowed (reads return null): a broken Keystore
 * must not crash settings or chat flows.
 */
class SecretManager(context: Context) : SecretStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun put(account: String, value: String) {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            }
            // payload = 12-byte IV || ciphertext+GCM tag
            val payload = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString(entryName(account), Base64.encodeToString(payload, Base64.NO_WRAP))
                .apply()
        } catch (e: Exception) {
            Log.e(TAG, "Unable to encrypt secret [$account]", e)
        }
    }

    override fun get(account: String): String? {
        val encoded = prefs.getString(entryName(account), null) ?: return null
        return try {
            val payload = Base64.decode(encoded, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(
                    Cipher.DECRYPT_MODE,
                    getOrCreateKey(),
                    GCMParameterSpec(TAG_LENGTH_BITS, payload, 0, IV_LENGTH_BYTES)
                )
            }
            String(
                cipher.doFinal(payload, IV_LENGTH_BYTES, payload.size - IV_LENGTH_BYTES),
                Charsets.UTF_8
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to decrypt secret [$account]", e)
            null
        }
    }

    override fun delete(account: String) {
        try {
            prefs.edit().remove(entryName(account)).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to delete secret [$account]", e)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }
            .generateKey()
    }

    private fun entryName(account: String) = "secret.$account"

    private companion object {
        const val PREFS_NAME = "home_and_i_secrets"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "homeandi_secret_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH_BYTES = 12
        const val TAG_LENGTH_BITS = 128
        const val TAG = "SecretManager"
    }
}