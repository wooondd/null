package it.smartparking.core.persistence

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import it.smartparking.core.persistence.db.SmartParkingDb
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Database locale cifrato con SQLCipher (AES-256).
 *
 * La passphrase del database è casuale (32 byte), generata al primo avvio e salvata solo in forma
 * cifrata con una chiave AES-GCM non esportabile dell'Android Keystore. Senza il dispositivo
 * (e il suo Keystore) il file del database non è leggibile.
 */
object AndroidDatabase {
    private const val DB_NAME = "smartparking.db"
    private const val KEY_ALIAS = "smartparking.db.key"
    private const val PREFS = "smartparking.db"
    private const val PREF_WRAPPED = "wrapped_passphrase"

    init {
        System.loadLibrary("sqlcipher")
    }

    fun open(context: Context): SqlDriver {
        val passphrase = passphrase(context.applicationContext)
        return AndroidSqliteDriver(
            schema = SmartParkingDb.Schema,
            context = context.applicationContext,
            name = DB_NAME,
            factory = SupportOpenHelperFactory(passphrase),
        )
    }

    /** Cancellazione completa: file del database e chiave (cancellazione account). */
    fun destroy(context: Context) {
        context.deleteDatabase(DB_NAME)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
    }

    private fun passphrase(context: Context): ByteArray {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = keystoreKey()
        prefs.getString(PREF_WRAPPED, null)?.let { stored ->
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(bytes, 12, bytes.size - 12)
        }
        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val wrapped = cipher.iv + cipher.doFinal(fresh)
        prefs.edit().putString(PREF_WRAPPED, Base64.encodeToString(wrapped, Base64.NO_WRAP)).commit()
        return fresh
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }
}
