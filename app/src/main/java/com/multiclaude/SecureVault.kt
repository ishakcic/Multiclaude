package com.multiclaude

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore (AES-256-GCM) tabanlı güvenli API anahtarı kasası.
 * Ham anahtarlar yalnızca şifrelenmiş olarak SharedPreferences'ta saklanır.
 */
object SecureVault {
    private const val PREF_NAME = "multiclaude_secure_vault"
    private const val KEY_ALIAS = "multiclaude_api_vault_key"
    private const val META_KEY = "keys_meta"
    private const val SECRET_PREFIX = "secret_"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun getOrCreateAesKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateAesKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val obj = JSONObject()
            .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            .put("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
        return obj.toString()
    }

    private fun decrypt(encoded: String): String? {
        return try {
            val obj = JSONObject(encoded)
            val iv = Base64.decode(obj.getString("iv"), Base64.NO_WRAP)
            val ct = Base64.decode(obj.getString("ct"), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateAesKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun saveKey(c: Context, id: String, label: String, masked: String, rawKey: String) {
        val arr = try { JSONArray(prefs(c).getString(META_KEY, "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.put("active", false)
        }
        val entry = JSONObject()
            .put("id", id)
            .put("label", label)
            .put("masked", masked)
            .put("active", true)
            .put("backend", "android-keystore")
        arr.put(entry)
        prefs(c).edit()
            .putString(META_KEY, arr.toString())
            .putString(SECRET_PREFIX + id, encrypt(rawKey))
            .apply()
    }

    @Synchronized
    fun listKeysJson(c: Context): String {
        return prefs(c).getString(META_KEY, "[]") ?: "[]"
    }

    @Synchronized
    fun removeKey(c: Context, id: String): Boolean {
        val arr = try { JSONArray(prefs(c).getString(META_KEY, "[]")) } catch (_: Exception) { return false }
        val next = JSONArray()
        var removed = false
        var hasActive = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) {
                removed = true
            } else {
                if (o.optBoolean("active")) hasActive = true
                next.put(o)
            }
        }
        if (next.length() > 0 && !hasActive) {
            next.optJSONObject(0)?.put("active", true)
        }
        prefs(c).edit()
            .putString(META_KEY, next.toString())
            .remove(SECRET_PREFIX + id)
            .apply()
        return removed
    }

    @Synchronized
    fun setActiveKey(c: Context, id: String): Boolean {
        val arr = try { JSONArray(prefs(c).getString(META_KEY, "[]")) } catch (_: Exception) { return false }
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val match = o.optString("id") == id
            o.put("active", match)
            if (match) found = true
        }
        if (found) prefs(c).edit().putString(META_KEY, arr.toString()).apply()
        return found
    }

    @Synchronized
    fun getKeyById(c: Context, id: String): String {
        val enc = prefs(c).getString(SECRET_PREFIX + id, null) ?: return ""
        return decrypt(enc) ?: ""
    }

    @Synchronized
    fun getActiveKey(c: Context): String {
        val arr = try { JSONArray(prefs(c).getString(META_KEY, "[]")) } catch (_: Exception) { return "" }
        var fallbackId = ""
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (fallbackId.isEmpty()) fallbackId = id
            if (o.optBoolean("active")) return getKeyById(c, id)
        }
        return if (fallbackId.isNotEmpty()) getKeyById(c, fallbackId) else ""
    }
}
