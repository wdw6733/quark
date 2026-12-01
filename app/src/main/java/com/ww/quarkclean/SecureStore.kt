package com.ww.quarkclean

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 只在本机保存夸克 Cookie，用 Android Keystore 中的 AES-GCM 密钥加密。
 * 不上传任何服务器。
 */
class SecureStore(context: Context) {

    private val prefs = context.getSharedPreferences("secure_store", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun put(name: String, value: String?) {
        if (value.isNullOrEmpty()) { prefs.edit().remove(name).apply(); return }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        prefs.edit().putString(name, packed).apply()
    }

    private fun get(name: String): String? {
        val packed = prefs.getString(name, null) ?: return null
        return try {
            val (ivB, dataB) = packed.split(":", limit = 2)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(ivB, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(dataB, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    /** 夸克网页版完整 Cookie（含 __pus / __puus 等） */
    var cookie: String?
        get() = get("cookie")
        set(v) = put("cookie", v)

    val isLoggedIn: Boolean get() = !cookie.isNullOrEmpty()

    /** 服务器刷新 __puus 等时，合并进本地 Cookie */
    @Synchronized
    fun mergeCookies(updates: Map<String, String>) {
        if (updates.isEmpty()) return
        val map = LinkedHashMap<String, String>()
        (cookie ?: "").split(";").map { it.trim() }.filter { it.contains("=") }.forEach {
            map[it.substringBefore("=")] = it.substringAfter("=")
        }
        var changed = false
        updates.forEach { (k, v) -> if (map[k] != v) { map[k] = v; changed = true } }
        if (changed) cookie = map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val ALIAS = "quarkclean_key"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
