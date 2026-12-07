package app.aichatmcp

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.aichatmcp.core.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Zugangsdaten für Portale (z. B. der API-Schlüssel von Chub), verschlüsselt im App-Ordner (Gegenstück: chat_app/credentials.py).
 * Schlüssel im Android Keystore (AES-256/GCM, verlässt das Gerät nie); Datei = 12 Byte IV + verschlüsseltes JSON. Werte erscheinen nie im Log.
 * Nicht lesbare Daten (z. B. nach Neuinstallation: Keystore-Schlüssel weg) gelten als leer.
 */
class CredentialStore(private val file: File) {
    companion object {
        const val CHUB_API_KEY = "chub_api_key"
        private const val ALIAS = "aichatmcp_credentials"
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build(),
        )
        return generator.generateKey()
    }

    @Synchronized
    fun load(): Map<String, String> = runCatching {
        if (!file.isFile) return emptyMap()
        val bytes = file.readBytes()
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        val json = AppJson.parseToJsonElement(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)) as JsonObject
        json.mapValues { (it.value as JsonPrimitive).content }
    }.getOrDefault(emptyMap())

    fun get(key: String): String = load()[key].orEmpty()

    /** Setzt (oder löscht bei leerem Wert) einen Eintrag und schreibt die Datei verschlüsselt neu. */
    @Synchronized
    fun put(key: String, value: String) {
        val values = load().toMutableMap()
        if (value.isBlank()) values.remove(key) else values[key] = value.trim()
        if (values.isEmpty()) {
            file.delete()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val plain = AppJson.encodeToString(JsonObject.serializer(), JsonObject(values.mapValues { JsonPrimitive(it.value) })).toByteArray(Charsets.UTF_8)
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(cipher.iv + cipher.doFinal(plain))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
