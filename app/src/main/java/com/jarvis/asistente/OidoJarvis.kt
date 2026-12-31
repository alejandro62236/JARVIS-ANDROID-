package com.jarvis.asistente

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale

/**
 * Escucha continua SIN el reconocedor de Google (sin pitidos ni parpadeo del micrófono):
 *  1) Vosk (modelo en español, sin cuenta) detecta «Jarvis» en el propio teléfono; el audio no sale del teléfono.
 *  2) Después se graba lo que dices hasta que callas y se transcribe con OpenAI.
 *  3) Tras cada respuesta se abre una ventana para seguir la conversación sin repetir «Jarvis».
 */
class OidoJarvis(
    private val ctx: Context,
    private val ajustes: Ajustes,
    private val alFallar: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private var wake: WakeVosk? = null
    @Volatile private var activo = false
    @Volatile private var wakeActivo = false
    @Volatile private var conversando = false
    @Volatile private var capturando = false
    @Volatile private var transcribiendo = false
    private var fallos = 0

    /** Prepara el modelo de voz en segundo plano y empieza a escuchar «Jarvis» cuando está listo. */
    fun iniciar(): Boolean {
        JarvisCore.motorVoz = "cargando el modelo de voz…"
        val w = WakeVosk(ctx,
            { alOirJarvis() },
            { t -> if (ajustes.diagnostico && wakeActivo) JarvisCore.emit("info", "Oigo: «$t»") },
            { m -> main.post { JarvisCore.motorVoz = "reconocedor básico (falló el micrófono)"; alFallar(m) } })
        wake = w
        w.cargar(
            listo = {
                if (wake === w) {
                    activo = true
                    w.start()
                    wakeActivo = true
                    JarvisCore.motorVoz = "Vosk (sin pitidos) escuchando «Jarvis»"
                    JarvisCore.emit("info", "Escuchando «Jarvis» en segundo plano, jefe. Puedes usar otras apps.")
                }
            },
            error = { msg ->
                Log.e("JARVIS", "modelo de voz: $msg")
                JarvisCore.motorVoz = "reconocedor básico (falló el modelo: $msg)"
                alFallar("No pude cargar el modelo de voz sin pitidos ($msg). Uso el reconocedor básico.")
            })
        return true
    }

    fun detener() {
        activo = false
        wakeActivo = false
        wake?.liberar()
        wake = null
    }

    /** Lo llama el servicio cuando JARVIS termina de hablar (hilo principal). */
    fun terminoHabla() {
        if (!activo || capturando || transcribiendo) return
        if (conversando) { abrirVentana(7000); return }
        if (JarvisCore.esperarRespuesta) {
            JarvisCore.esperarRespuesta = false
            conversando = true
            abrirVentana(10000)
            return
        }
        reanudarWake()
    }

    // ---- palabra de activación ----

    private fun alOirJarvis() {
        // Si «hablando» se quedó pegado (la voz no avisó que terminó), se libera para no ignorar «Jarvis» para siempre.
        if (JarvisCore.hablando && System.currentTimeMillis() - JarvisCore.desdeHabla > 30_000) JarvisCore.detenerHabla()
        if (!activo || JarvisCore.hablando || JarvisCore.ocupado || capturando || transcribiendo) return
        main.post {
            if (!activo || capturando) return@post
            conversando = true
            vibrar()
            JarvisCore.emit("estado", "escuchando")
            abrirVentana(8000)
        }
    }

    private fun detenerWake() {
        if (wakeActivo) { try { wake?.stop() } catch (_: Exception) {}; wakeActivo = false }
    }

    private fun reanudarWake() {
        if (!activo || wakeActivo) return
        try { wake?.start(); wakeActivo = true } catch (e: Exception) { Log.e("JARVIS", "reanudar wake", e) }
    }

    private fun vibrar() {
        try {
            @Suppress("DEPRECATION")
            val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    // ---- captura de la orden ----

    private fun abrirVentana(ms: Long) {
        capturando = true
        detenerWake()
        capturar(ms)
    }

    private fun finConversacion() {
        conversando = false
        capturando = false
        fallos = 0
        JarvisCore.emit("estado", "inactivo")
        reanudarWake()
    }

    @SuppressLint("MissingPermission")
    private fun crearGrabadora(): AudioRecord? {
        val minimo = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimo <= 0) return null
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimo * 2, 4096))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        return rec
    }

    private fun capturar(ventanaMs: Long) {
        Thread {
            var pcm: ByteArray? = null
            val rec = crearGrabadora()
            if (rec == null) {
                main.post { JarvisCore.emit("error", "No pude abrir el micrófono."); finConversacion() }
                return@Thread
            }
            try {
                rec.startRecording()
                pcm = escucharHabla(rec, ventanaMs)
            } catch (e: Exception) {
                Log.e("JARVIS", "captura", e)
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release()
            }
            if (!activo) return@Thread
            if (pcm == null) { main.post { finConversacion() }; return@Thread }
            transcribiendo = true
            capturando = false
            main.post { JarvisCore.emit("estado", "pensando") }
            val texto = Transcribir.wav(ajustes.apiKey, Transcribir.envolverWav(pcm))
            transcribiendo = false
            main.post { alTranscribir(texto) }
        }.start()
    }

    private fun escribir(salida: ByteArrayOutputStream, tramo: ShortArray) {
        for (s in tramo) { salida.write(s.toInt() and 0xFF); salida.write((s.toInt() shr 8) and 0xFF) }
    }

    /** Espera a que hables y devuelve el audio cuando callas; null si no hablaste a tiempo. */
    private fun escucharHabla(rec: AudioRecord, ventanaMs: Long): ByteArray? {
        val tramo = ShortArray(512)               // 32 ms
        val salida = ByteArrayOutputStream()
        val previos = ArrayDeque<ShortArray>()
        var habla = false
        var consecutivos = 0
        var silencio = 0
        var tramas = 0
        var tramasConVoz = 0
        var piso = 800.0
        val limite = System.currentTimeMillis() + ventanaMs
        while (activo) {
            val n = rec.read(tramo, 0, tramo.size)
            if (n < 0) return null
            if (n == 0) continue
            var suma = 0.0
            for (i in 0 until n) suma += tramo[i].toDouble() * tramo[i]
            val rms = Math.sqrt(suma / n)
            if (!habla) piso = minOf(piso, maxOf(rms, 150.0))
            val umbral = maxOf(1000.0, piso * 3.0)
            if (!habla) {
                previos.addLast(tramo.copyOf(n))
                if (previos.size > 10) previos.removeFirst()
                if (rms > umbral) consecutivos++ else consecutivos = 0
                if (consecutivos >= 3) {
                    habla = true
                    for (p in previos) escribir(salida, p)
                    previos.clear()
                    tramasConVoz = consecutivos
                } else if (System.currentTimeMillis() > limite) {
                    return null
                }
            } else {
                escribir(salida, tramo.copyOf(n))
                tramas++
                if (rms > umbral) { silencio = 0; tramasConVoz++ } else silencio++
                if (silencio >= 38 || tramas >= 470) {            // ~1,2 s de silencio o 15 s máx.
                    if (tramasConVoz >= 6) return salida.toByteArray()
                    habla = false; salida.reset(); consecutivos = 0; silencio = 0; tramas = 0; tramasConVoz = 0   // ruido breve
                    if (System.currentTimeMillis() > limite) return null
                }
            }
        }
        return null
    }

    private fun despedida(texto: String): Boolean {
        val t = Normalizer.normalize(texto.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        return t.split(" ").size <= 5 &&
            Regex("\\b(gracias|eso es todo|es todo|adios|hasta luego|nada mas|ya no)\\b").containsMatchIn(t)
    }

    private fun alTranscribir(texto: String?) {
        val t = texto?.trim().orEmpty()
        if (t.length < 2) {
            fallos++
            if (fallos >= 2) finConversacion() else abrirVentana(6000)   // un intento más por si no se entendió
            return
        }
        fallos = 0
        if (despedida(t)) conversando = false
        JarvisCore.procesar(t)
        if (!JarvisCore.ocupado) finConversacion()
    }
}
