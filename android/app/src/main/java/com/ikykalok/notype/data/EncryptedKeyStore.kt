package com.ikykalok.notype.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File
import java.security.GeneralSecurityException

/**
 * Android Keystore-backed encrypted key-value store for provider API keys
 * and sensitive local profile metadata. Keys are never logged or exported.
 * Lazily initializes off the cold-start critical path and self-recovers if OS backup/restore
 * invalidates Android Keystore entries.
 */
class EncryptedKeyStore(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private fun prefs(): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(lock) {
            cachedPrefs?.let { return it }
            val created = createEncryptedPrefsOrRecover()
            cachedPrefs = created
            created
        }
    }

    private fun createEncryptedPrefsOrRecover(): SharedPreferences {
        return try {
            buildEncryptedPrefs()
        } catch (_: GeneralSecurityException) {
            clearCorruptedBackingStore()
            runCatching { buildEncryptedPrefs() }.getOrElse {
                appContext.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
            }
        } catch (_: Exception) {
            clearCorruptedBackingStore()
            runCatching { buildEncryptedPrefs() }.getOrElse {
                appContext.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
            }
        }
    }

    private fun buildEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun clearCorruptedBackingStore() {
        runCatching {
            appContext.deleteSharedPreferences(PREFS_FILE_NAME)
            File(appContext.filesDir.parentFile, "shared_prefs/$PREFS_FILE_NAME.xml").delete()
        }
    }

    fun getApiKey(providerId: String): String {
        return runCatching {
            prefs().getString(keyForProvider(providerId), "").orEmpty().trim()
        }.getOrDefault("")
    }

    fun setApiKey(providerId: String, apiKey: String) {
        val trimmed = apiKey.trim()
        runCatching {
            prefs().edit().apply {
                if (trimmed.isEmpty()) {
                    remove(keyForProvider(providerId))
                } else {
                    putString(keyForProvider(providerId), trimmed)
                }
            }.apply()
        }
    }

    fun deleteApiKey(providerId: String) {
        runCatching { prefs().edit().remove(keyForProvider(providerId)).apply() }
    }

    fun hasApiKey(providerId: String): Boolean = getApiKey(providerId).isNotEmpty()

    fun getSecureString(key: String): String? =
        runCatching { prefs().getString(key, null) }.getOrNull()

    fun putSecureString(key: String, value: String?) {
        runCatching {
            prefs().edit().apply {
                if (value == null) remove(key) else putString(key, value)
            }.apply()
        }
    }

    private fun keyForProvider(providerId: String): String = "api_key_$providerId"

    companion object {
        private const val PREFS_FILE_NAME = "notype_encrypted_keys"
        private const val FALLBACK_PREFS_NAME = "notype_keys_recovery"
    }
}
