@file:Suppress("DEPRECATION")

package subflow.translation.android

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class GeminiKeyStore(context: Context, private val fileName: String = "subflow_gemini_secrets") {
    private val appContext = context.applicationContext
    private val preferences by lazy {
        val master = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            fileName,
            master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun read(): String? = preferences.getString("api_key", null)

    fun readKeys(): List<String> = preferences.getString("api_keys", null)?.lines()
        ?: listOfNotNull(read())

    @Synchronized
    fun updateKeys(change: (List<String>) -> List<String>): Int {
        val keys = change(readKeys()).map(String::trim).filter(String::isNotEmpty).distinct()
        require(keys.size <= 10 && keys.all { key -> key.length <= 256 && key.none { it.isWhitespace() || it.isISOControl() } }) {
            "Introduce hasta diez claves válidas, una por línea"
        }
        val editor = preferences.edit().remove("api_key")
        if (keys.isEmpty()) editor.remove("api_keys") else editor.putString("api_keys", keys.joinToString("\n"))
        check(editor.commit()) { "No se pudieron guardar las claves" }
        return keys.size
    }

    /** Run on a worker dispatcher. Returns after the change reaches disk. */
    fun store(value: String?) {
        val key = value?.trim()?.takeIf(String::isNotEmpty)
        require(key == null || key.none { it.isWhitespace() || it.isISOControl() }) { "Clave de API inválida" }
        val editor = preferences.edit()
        if (key == null) editor.remove("api_key") else editor.putString("api_key", key)
        check(editor.commit()) { "No se pudo guardar la clave de API" }
    }
}
