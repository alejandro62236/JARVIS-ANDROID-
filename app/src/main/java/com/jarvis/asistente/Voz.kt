package com.jarvis.asistente

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Voz neuronal de OpenAI con estilo grave, sereno y refinado.
 * No imita a ninguna persona real: es una voz estándar de OpenAI con instrucciones de estilo.
 */
object Voz {
    private const val MODELO = "gpt-4o-mini-tts"
    private const val VOZ = "onyx"
    private const val ESTILO =
        "Voz masculina grave, serena y elegante, en español de México. Habla con calma, precisión y un tono " +
        "refinado de mayordomo digital: ritmo pausado, sin exagerar ni sonar robótico."

    /** Devuelve un archivo mp3 o null si falla (entonces se usa la voz del teléfono). Llamar fuera del hilo principal. */
    fun sintetizar(ctx: Context, clave: String, texto: String): File? {
        var con: HttpURLConnection? = null
        try {
            val limite = System.currentTimeMillis() - 5 * 60_000L
            ctx.cacheDir.listFiles { f -> f.name.startsWith("voz_") && f.lastModified() < limite }?.forEach { it.delete() }

            val cuerpo = JSONObject().put("model", MODELO).put("voice", VOZ).put("input", texto.take(1500))
                .put("instructions", ESTILO).put("response_format", "mp3")
            con = URL("https://api.openai.com/v1/audio/speech").openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 15000
            con.readTimeout = 60000
            con.doOutput = true
            con.setRequestProperty("Authorization", "Bearer $clave")
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
            if (con.responseCode !in 200..299) {
                Log.e("JARVIS", "voz HTTP ${con.responseCode}")
                return null
            }
            val f = File(ctx.cacheDir, "voz_${System.nanoTime()}.mp3")
            con.inputStream.use { ins -> f.outputStream().use { ins.copyTo(it) } }
            return f
        } catch (e: Exception) {
            Log.e("JARVIS", "voz", e)
            return null
        } finally {
            con?.disconnect()
        }
    }
}
