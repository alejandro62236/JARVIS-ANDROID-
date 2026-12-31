package com.jarvis.asistente

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Núcleo compartido por la pantalla, el servicio de voz y el cuidado: cerebro, voz de salida y eventos hacia la UI. */
object JarvisCore {
    private lateinit var app: Context
    lateinit var brain: JarvisBrain
    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    private val execVoz = Executors.newSingleThreadExecutor()

    private var tts: TextToSpeech? = null
    private var ttsListo = false
    private var ttsFallo = false
    private var pendiente: String? = null
    private var idActual = ""
    private var player: MediaPlayer? = null
    private var contadorHabla = 0

    @Volatile var ocupado = false
    @Volatile var hablando = false
    @Volatile var visible = false

    /** True si JARVIS acaba de hacerle una pregunta al usuario por su cuenta (cuidado): se abre una ventana para responder. */
    @Volatile var esperarRespuesta = false

    /** Qué motor de voz está activo (se muestra en ESTADO). */
    @Volatile var motorVoz = "apagado"
    @Volatile var desdeHabla = 0L

    var listener: ((String, String) -> Unit)? = null
    var onHablaIniciada: (() -> Unit)? = null
    var onHablaTerminada: (() -> Unit)? = null

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        brain = JarvisBrain(app)
        tts = TextToSpeech(app) { estado ->
            main.post {
                val t = tts
                if (estado == TextToSpeech.SUCCESS && t != null) {
                    val r = t.setLanguage(Locale("es", "MX"))
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                        t.setLanguage(Locale("es", "ES"))
                    t.setPitch(0.8f)
                    t.setSpeechRate(0.92f)
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) { if (id == idActual) main.post { finHabla() } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { if (id == idActual) main.post { finHabla() } }
                    })
                    ttsListo = true
                } else {
                    ttsFallo = true
                    Log.e("JARVIS", "TextToSpeech no disponible")
                }
                pendiente?.let { pendiente = null; hablarTts(it) }
            }
        }
    }

    fun emit(tipo: String, texto: String) {
        main.post { listener?.invoke(tipo, texto) }
    }

    fun procesar(texto: String) {
        if (ocupado) return
        ocupado = true
        emit("escuchado", texto)
        emit("estado", "pensando")
        exec.execute {
            val r = try { brain.responder(texto) } catch (e: Exception) {
                Log.e("JARVIS", "procesar", e); "No pude procesar la solicitud, jefe."
            }
            main.post { ocupado = false; emit("respuesta", r); hablar(r) }
        }
    }

    /** Mensajes que JARVIS inicia por su cuenta (cuidado proactivo). */
    fun anunciar(texto: String) {
        main.post { esperarRespuesta = true; emit("respuesta", texto); hablar(texto) }
    }

    fun hablar(texto: String) {
        hablando = true
        desdeHabla = System.currentTimeMillis()
        onHablaIniciada?.invoke()
        liberarReproductor()
        val id = ++contadorHabla
        val a = brain.ajustes
        if (a.vozIA && a.apiKey.isNotBlank()) {
            emit("estado", "hablando")
            execVoz.execute {
                val f = Voz.sintetizar(app, a.apiKey, texto)
                main.post {
                    if (id != contadorHabla) { f?.delete(); return@post }
                    if (f == null) hablarTts(texto) else reproducir(f, texto)
                }
            }
        } else {
            hablarTts(texto)
        }
    }

    private fun reproducir(f: File, texto: String) {
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(f.path)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { liberarReproductor(); f.delete(); finHabla() }
            mp.setOnErrorListener { _, _, _ -> liberarReproductor(); f.delete(); hablarTts(texto); true }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.e("JARVIS", "reproducir", e)
            f.delete()
            hablarTts(texto)
        }
    }

    private fun liberarReproductor() {
        try { player?.release() } catch (_: Exception) {}
        player = null
    }

    private fun hablarTts(texto: String) {
        val t = tts
        if (ttsFallo || t == null) { finHabla(); return }
        if (!ttsListo) { pendiente = texto; return }
        emit("estado", "hablando")
        idActual = "jarvis-" + System.nanoTime()
        val r = t.speak(texto.take(3900), TextToSpeech.QUEUE_FLUSH, null, idActual)
        if (r != TextToSpeech.SUCCESS) finHabla()
    }

    private fun finHabla() {
        hablando = false
        emit("estado", "inactivo")
        onHablaTerminada?.invoke()
    }

    fun detenerHabla() {
        contadorHabla++
        liberarReproductor()
        tts?.stop()
        hablando = false
    }
}
