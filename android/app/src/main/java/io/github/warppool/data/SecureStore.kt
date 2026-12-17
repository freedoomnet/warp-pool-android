package io.github.warppool.data

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

private val Context.secureDataStore: DataStore<Preferences> by preferencesDataStore(name = "warp_pool_secure")

@Serializable
data class AppSettings(
    val count: Int = 20,
    val sample: Int = 12,
    val mtu: Int = 1280,
    val presetTimeoutSec: Int = 120,
    val excludeCountry: String = "RU",
    val excludeNode: String = "DME",
    val proxiesOnly: Boolean = false,
    val routeAiViaPersonal: Boolean = true,
    val personalProxyYaml: String = "",
    val customDnsEnabled: Boolean = false,
    val defaultDns: String = "1.1.1.1\n8.8.8.8",
    val routeAiViaSmartDns: Boolean = false,
    val aiSmartDns: String = "",
    val domainListUrl: String = "",
    val cachedRemoteDomains: String = "",
    val customAiDomains: String = "",
    val warpInWarpEnabled: Boolean = false,
    val warpInWarpOuter: String = ""
)

class SecureStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val settingsKey = stringPreferencesKey("settings_enc")
    private val accountKey = stringPreferencesKey("account_enc")
    private val lastYamlKey = stringPreferencesKey("last_yaml_enc")
    private val aadSettings = "settings".encodeToByteArray()
    private val aadAccount = "account".encodeToByteArray()
    private val aadYaml = "last_yaml".encodeToByteArray()

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "warp_pool_keyset", "warp_pool_keyset_prefs")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://warp_pool_master_key")
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    private fun encrypt(plain: String, aad: ByteArray): String =
        Base64.encodeToString(aead.encrypt(plain.encodeToByteArray(), aad), Base64.NO_WRAP)

    private fun decrypt(encoded: String?, aad: ByteArray): String? = encoded?.let {
        runCatching {
            aead.decrypt(Base64.decode(it, Base64.NO_WRAP), aad).decodeToString()
        }.getOrNull()
    }

    val settingsFlow: Flow<AppSettings> = context.secureDataStore.data.map { prefs ->
        decrypt(prefs[settingsKey], aadSettings)?.let {
            runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull()
        } ?: AppSettings()
    }

    val hasAccountFlow: Flow<Boolean> = context.secureDataStore.data.map { prefs ->
        !decrypt(prefs[accountKey], aadAccount).isNullOrBlank()
    }

    val lastYamlFlow: Flow<String?> = context.secureDataStore.data.map { prefs ->
        decrypt(prefs[lastYamlKey], aadYaml)
    }

    suspend fun saveSettings(settings: AppSettings) {
        val raw = json.encodeToString(AppSettings.serializer(), settings)
        context.secureDataStore.edit { it[settingsKey] = encrypt(raw, aadSettings) }
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun saveAccountJson(accountJson: String) {
        context.secureDataStore.edit { it[accountKey] = encrypt(accountJson, aadAccount) }
    }

    suspend fun getAccountJson(): String? =
        decrypt(context.secureDataStore.data.first()[accountKey], aadAccount)

    suspend fun clearAccount() {
        context.secureDataStore.edit { it.remove(accountKey) }
    }

    suspend fun saveLastYaml(yaml: String) {
        context.secureDataStore.edit { it[lastYamlKey] = encrypt(yaml, aadYaml) }
    }

    /** Materializes account JSON to a private temp file for Go core, or returns target path for registration. */
    suspend fun prepareAccountFile(): File {
        val file = File(context.filesDir, "warpscout-account.json")
        val saved = getAccountJson()
        if (!saved.isNullOrBlank()) {
            file.writeText(saved)
        } else if (file.exists()) {
            file.delete()
        }
        return file
    }

    suspend fun persistAccountFile(file: File) {
        if (file.exists()) {
            saveAccountJson(file.readText())
            file.delete()
        }
    }
}
