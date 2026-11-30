package com.eve.assistant.data.api

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device-local backend settings. The master token is encrypted with an Android Keystore key. */
class BackendConnectionSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("eve_backend", Context.MODE_PRIVATE)
    var baseUrl: String
        get() = prefs.getString("base_url", null) ?: "http://127.0.0.1:3000"
        set(value) { prefs.edit { putString("base_url", value.trim().trimEnd('/')) } }
    var apiKey: String
        get() = decrypt(prefs.getString("api_key", null))
        set(value) { prefs.edit { if (value.isBlank()) remove("api_key") else putString("api_key", encrypt(value.trim())) } }

    fun checkConnection(): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("${baseUrl.trimEnd('/')}/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000; readTimeout = 4000
                setRequestProperty("X-EVE-API-KEY", apiKey)
            }
            if (conn.responseCode in 200..299) "Connected" else "Backend returned HTTP ${conn.responseCode}"
        } catch (e: Exception) { e.localizedMessage ?: "Connection failed" }
        finally { conn?.disconnect() }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val payload = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return JSONObject().put("iv", iv).put("data", payload).toString()
    }

    private fun decrypt(raw: String?): String = runCatching {
        if (raw.isNullOrBlank()) return ""
        val obj = JSONObject(raw)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(obj.getString("iv"), Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(obj.getString("data"), Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrDefault("")

    companion object { private const val KEY_ALIAS = "eve_backend_master_key" }
}
