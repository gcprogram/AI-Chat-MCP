package app.aichatmcp.local

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.aichatmcp.core.BACKEND_LOCAL
import app.aichatmcp.core.Config
import app.aichatmcp.core.LlmBackend
import app.aichatmcp.core.Providers
import app.aichatmcp.core.ServerFallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/**
 * Der eine Rückfall-Zustand der App ([ServerFallback]): Chat, Bücher, gemeinsame Geschichte und Figuren fragen hier, ob der Server da ist. Ist er zurück,
 * wird das Handy-Modell wieder aus dem Arbeitsspeicher genommen (mehrere GB).
 */
class ModelFallback private constructor(context: Context) {
    private val localLlm = LocalLlm.shared(context)

    /** Warum gerade das Handy rechnet (für die Oberfläche); null = der Server gilt als erreichbar. */
    var reason by mutableStateOf<String?>(null)
        private set

    val state = ServerFallback(onChange = { problem ->
        Log.i("AiChat", if (problem == null) "Server wieder erreichbar" else "Server nicht erreichbar, Handy-Modell übernimmt: $problem")
        reason = problem
        if (problem == null) thread { localLlm.unloadIfIdle() }
    })

    /** Das Backend zu einer (schon entschiedenen) Konfiguration. */
    fun plain(c: Config): LlmBackend = if (c.backend == BACKEND_LOCAL) localLlm.backend(c) else Providers.client(c.baseUrl, c.apiKey, c.caPem)

    suspend fun resolve(c: Config): Config = if (!ServerFallback.available(c)) c else withContext(Dispatchers.IO) { state.resolve(c) }

    companion object {
        @Volatile
        private var instance: ModelFallback? = null

        fun shared(context: Context): ModelFallback = instance ?: synchronized(this) { instance ?: ModelFallback(context.applicationContext).also { instance = it } }
    }
}
