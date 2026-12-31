package com.jarvis.asistente

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Convierte lo que dices (audio WAV) en texto con la API de transcripción de OpenAI. */
object Transcribir {
    /** Devuelve el texto, "" si no se entendió nada, o null si falló la conexión. Llamar fuera del hilo principal. */
    fun wav(clave: String, wav: ByteArray): String? {
        for (modelo in listOf("gpt-4o-mini-transcribe", "whisper-1")) {
            val r = intentar(clave, wav, modelo)
            if (r != null) return r
        }
        return null
    }

    /** PCM de 16 bits, 16 kHz, mono -> archivo WAV. */
    fun envolverWav(pcm: ByteArray, frecuencia: Int = 16000): ByteArray {
        val b = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + pcm.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
        b.putInt(frecuencia); b.putInt(frecuencia * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.size); b.put(pcm)
        return b.array()
    }

    private fun intentar(clave: String, wav: ByteArray, modelo: String): String? {
        var con: HttpURLConnection? = null
        try {
            val borde = "----jarvis" + System.nanoTime()
            con = URL("https://api.openai.com/v1/audio/transcriptions").openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 15000
            con.readTimeout = 60000
            con.doOutput = true
            con.setRequestProperty("Authorization", "Bearer $clave")
            con.setRequestProperty("Content-Type", "multipart/form-data; boundary=$borde")
            con.outputStream.use { o ->
                fun campo(nombre: String, valor: String) {
                    o.write("--$borde\r\nContent-Disposition: form-data; name=\"$nombre\"\r\n\r\n$valor\r\n".toByteArray())
                }
                campo("model", modelo)
                campo("language", "es")
                o.write(("--$borde\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voz.wav\"\r\n" +
                    "Content-Type: audio/wav\r\n\r\n").toByteArray())
                o.write(wav)
                o.write("\r\n--$borde--\r\n".toByteArray())
            }
            if (con.responseCode !in 200..299) {
                Log.e("JARVIS", "transcripción ($modelo) HTTP ${con.responseCode}")
                return null
            }
            val txt = con.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(txt).optString("text", "").trim()
        } catch (e: Exception) {
            Log.e("JARVIS", "transcripción", e)
            return null
        } finally {
            con?.disconnect()
        }
    }
}
