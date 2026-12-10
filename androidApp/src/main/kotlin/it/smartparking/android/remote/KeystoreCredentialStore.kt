package it.smartparking.android.remote

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import it.smartparking.core.remote.CredentialStore
import it.smartparking.core.remote.StoredTokens
import it.smartparking.core.remote.apiJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Token del backend cifrati con una chiave AES-GCM non esportabile dell'Android Keystore. */
@SuppressLint("ApplySharedPref")
class KeystoreCredentialStore(context: Context) : CredentialStore {
    private val prefs = context.getSharedPreferences("connection_secure", Context.MODE_PRIVATE)
    @Volatile private var cache: StoredTokens? = null

    override fun load(): StoredTokens? {
        cache?.let { return it }
        val stored = prefs.getString(PREF, null) ?: return null
        return runCatching {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            apiJson.decodeFromString(StoredTokens.serializer(), String(cipher.doFinal(bytes, 12, bytes.size - 12)))
        }.getOrNull().also { cache = it }
    }

    override fun save(tokens: StoredTokens?) {
        cache = tokens
        if (tokens == null) { prefs.edit().remove(PREF).commit(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(apiJson.encodeToString(StoredTokens.serializer(), tokens).toByteArray())
        prefs.edit().putString(PREF, Base64.encodeToString(data, Base64.NO_WRAP)).commit()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    private companion object {
        const val ALIAS = "smartparking.tokens.key"
        const val PREF = "tokens"
    }
}
