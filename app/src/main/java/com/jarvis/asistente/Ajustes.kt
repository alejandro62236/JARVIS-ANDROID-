package com.jarvis.asistente

import android.content.Context

/** Ajustes privados de la app. La API key NO va dentro del APK: la escribes tú en AJUSTES. */
class Ajustes(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)

    var apiKey: String
        get() = p.getString("api_key", "") ?: ""
        set(v) { p.edit().putString("api_key", v.trim()).apply() }

    var modelo: String
        get() = (p.getString("modelo", "") ?: "").ifBlank { "gpt-4o-mini" }
        set(v) { p.edit().putString("modelo", v.trim()).apply() }

    /** Si está activa, JARVIS aprende datos tuyos de la conversación (usa una segunda llamada a OpenAI). */
    var memoriaAuto: Boolean
        get() = p.getBoolean("memoria_auto", true)
        set(v) { p.edit().putBoolean("memoria_auto", v).apply() }

    /** Lectura de correo (IMAP de Gmail). La contraseña de aplicación se guarda solo en este teléfono. */
    var correoUsuario: String
        get() = p.getString("correo_usuario", "") ?: ""
        set(v) { p.edit().putString("correo_usuario", v.trim()).apply() }

    var correoClave: String
        get() = p.getString("correo_clave", "") ?: ""
        set(v) { p.edit().putString("correo_clave", v.replace(" ", "").trim()).apply() }

    /** Cuidado proactivo: JARVIS te pregunta cada cierto tiempo cómo estás. */
    var cuidado: Boolean
        get() = p.getBoolean("cuidado", true)
        set(v) { p.edit().putBoolean("cuidado", v).apply() }

    var cuidadoMinutos: Int
        get() = p.getInt("cuidado_min", 60).coerceIn(15, 600)
        set(v) { p.edit().putInt("cuidado_min", v.coerceIn(15, 600)).apply() }

    var ultimoCuidado: Long
        get() = p.getLong("ultimo_cuidado", 0L)
        set(v) { p.edit().putLong("ultimo_cuidado", v).apply() }

    var ultimoBriefing: String
        get() = p.getString("ultimo_briefing", "") ?: ""
        set(v) { p.edit().putString("ultimo_briefing", v).apply() }

    /** Voz neuronal de OpenAI (grave y serena). Si falla, se usa la voz del teléfono. */
    var vozIA: Boolean
        get() = p.getBoolean("voz_ia", true)
        set(v) { p.edit().putBoolean("voz_ia", v).apply() }

    /** Modo diagnóstico: muestra en pantalla lo que JARVIS oye mientras espera «Jarvis». */
    var diagnostico: Boolean
        get() = p.getBoolean("diagnostico", true)
        set(v) { p.edit().putBoolean("diagnostico", v).apply() }
}
