package com.jarvis.asistente

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService

/**
 * Detector de la palabra «Jarvis» 100 % en el teléfono (sin cuenta ni claves) con Vosk y su modelo pequeño en español.
 * Mantiene UN solo micrófono abierto (sin pitidos ni reinicios) y avisa cuando oye algo parecido a «Jarvis».
 * Como el modelo es de español, «Jarvis» se reconoce por variantes de pronunciación (jarvis, yarvis, harvis, jarbis...).
 */
class WakeVosk(
    private val ctx: Context,
    private val alOir: () -> Unit,
    private val alTexto: (String) -> Unit,
    private val alError: (String) -> Unit
) {
    private var modelo: Model? = null
    @Volatile private var corriendo = false
    @Volatile private var liberado = false
    private var hilo: Thread? = null
    // El modelo es de español: «Jarvis» puede salir como jarvis, yarvis, carbis, marvis, «ya ves»...
    private val patron = Regex("\\b(?:[a-zñ]{0,3}ar[vb]i[sz]?|ya ?v[ei][sz]|[jyh]ar[vb]e[sz]?)\\b")
    private val extractor = Regex("\"(?:text|partial)\"\\s*:\\s*\"([^\"]*)\"")

    /** Copia el modelo (la primera vez tarda unos segundos) y lo carga. Los callbacks llegan en el hilo principal. */
    fun cargar(listo: () -> Unit, error: (String) -> Unit) {
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        StorageService.unpack(ctx, "model-es", "model",
            { m -> if (liberado) m.close() else { modelo = m; listo() } },
            { e -> error(e.message ?: "no se encontró el modelo de voz") })
    }

    fun start() {
        val m = modelo ?: return
        if (corriendo) return
        corriendo = true
        hilo = Thread { bucle(m) }.also { it.start() }
    }

    /** Suelta el micrófono (espera a que el hilo termine). */
    fun stop() {
        corriendo = false
        try { hilo?.join(1500) } catch (_: InterruptedException) {}
        hilo = null
    }

    fun liberar() {
        liberado = true
        stop()
        try { modelo?.close() } catch (_: Exception) {}
        modelo = null
    }

    @SuppressLint("MissingPermission")
    private fun bucle(m: Model) {
        val minimo = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimo <= 0) { corriendo = false; alError("No pude abrir el micrófono para escuchar «Jarvis»."); return }
        val grab = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimo * 2, 8192))
        if (grab.state != AudioRecord.STATE_INITIALIZED) {
            grab.release(); corriendo = false
            alError("No pude abrir el micrófono para escuchar «Jarvis» (¿lo está usando otra app?).")
            return
        }
        val rec = Recognizer(m, 16000.0f)
        val buf = ShortArray(1600)                    // 100 ms
        var disparado = false
        try {
            grab.startRecording()
            while (corriendo) {
                val n = grab.read(buf, 0, buf.size)
                if (n < 0) break
                if (n == 0) continue
                val terminado = rec.acceptWaveForm(buf, n)
                val texto = if (terminado) rec.result else rec.partialResult
                if (!disparado && patron.containsMatchIn(texto)) {
                    disparado = true
                    rec.reset()
                    alOir()
                }
                if (terminado) {
                    disparado = false
                    val t = extractor.find(texto)?.groupValues?.get(1)?.trim().orEmpty()
                    if (t.isNotBlank()) alTexto(t)
                }
            }
        } catch (e: Exception) {
            Log.e("JARVIS", "wake vosk", e)
        } finally {
            try { grab.stop() } catch (_: Exception) {}
            grab.release()
            try { rec.close() } catch (_: Exception) {}
        }
    }
}
