package com.jarvis.asistente

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.ServiceCompat

/** Escucha continua con activación «Hola JARVIS» (port de la lógica de voz de index.html). */
class JarvisService : Service() {

    companion object {
        @Volatile var activo = false
        private const val CANAL = "jarvis_voz"
        private const val ID = 1
        private val WAKE = Regex("\\b(?:hola\\s+)?(?:jarvis|yarvis|jarbis|yarbis)\\b[\\s,:\\-]*(.*)$", RegexOption.IGNORE_CASE)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var escuchando = false
    private var esperandoComando = false
    private var erroresSeguidos = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var oido: OidoJarvis? = null
    private val reinicio = Runnable { iniciarEscucha() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        JarvisCore.init(this)
        JarvisCore.onHablaIniciada = {
            main.removeCallbacks(reinicio)
            try { recognizer?.cancel() } catch (_: Exception) {}
        }
        JarvisCore.onHablaTerminada = { if (oido != null) oido?.terminoHabla() else if (escuchando) programar(650) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CANAL, "Escucha de JARVIS", NotificationManager.IMPORTANCE_LOW))
            ServiceCompat.startForeground(this, ID, notificacion(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            Log.e("JARVIS", "startForeground", e)
            JarvisCore.emit("error", "Android no permitió iniciar la escucha en segundo plano. Abre la app y vuelve a activar la voz.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!activo) {
            activo = true
            escuchando = true
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:voz").apply { acquire(4 * 60 * 60 * 1000L) }
            JarvisCore.emit("voz", "on")
            val ajustes = JarvisCore.brain.ajustes
            if (ajustes.apiKey.isNotBlank()) {
                val o = OidoJarvis(this, ajustes) { msg -> JarvisCore.emit("error", msg); main.post { usarReconocedorBasico() } }
                if (o.iniciar()) {
                    oido = o
                    JarvisCore.emit("info", "Preparando la voz sin pitidos… (la primera vez tarda unos segundos)")
                    return START_NOT_STICKY
                }
            }
            JarvisCore.motorVoz = "reconocedor básico (con pitidos)"
            JarvisCore.hablar("Sistema de voz activado, jefe. Diga Hola JARVIS.")
        }
        return START_NOT_STICKY
    }

    private fun notificacion(): Notification {
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CANAL)
            .setContentTitle("JARVIS")
            .setContentText("Escuchando: di «Jarvis»")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(abrir)
            .setOngoing(true)
            .build()
    }

    private fun usarReconocedorBasico() {
        oido?.detener()
        oido = null
        JarvisCore.motorVoz = "reconocedor básico (con pitidos)"
        if (escuchando) JarvisCore.hablar("Uso el reconocedor básico, jefe. Diga Hola JARVIS.")
    }

    private fun programar(ms: Long) {
        main.removeCallbacks(reinicio)
        if (!escuchando) return
        main.postDelayed(reinicio, ms)
    }

    private fun iniciarEscucha() {
        if (!escuchando || JarvisCore.ocupado || JarvisCore.hablando) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            JarvisCore.emit("error", "Este teléfono no tiene reconocimiento de voz disponible. Puedes escribir tus mensajes.")
            stopSelf(); return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(oyente) }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try { recognizer?.startListening(i) } catch (e: Exception) {
            Log.e("JARVIS", "startListening", e); recrear(); programar(1000)
        }
    }

    private fun recrear() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
    }

    private fun manejarTexto(original: String) {
        val m = WAKE.find(original)
        if (m != null) {
            val orden = m.groupValues[1].trim()
            if (orden.isNotEmpty()) { esperandoComando = false; JarvisCore.procesar(orden) }
            else { esperandoComando = true; JarvisCore.hablar("A tus órdenes, jefe. ¿Qué necesita?") }
            return
        }
        if (esperandoComando) {
            esperandoComando = false
            JarvisCore.procesar(original)
        } else {
            JarvisCore.emit("info", "Te escuché: $original. Para activarme di «Hola JARVIS».")
            programar(500)
        }
    }

    private fun manejarError(error: Int) {
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> programar(300)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                JarvisCore.emit("error", "Falta el permiso de micrófono."); stopSelf()
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> { recrear(); programar(800) }
            else -> {
                erroresSeguidos++
                if (erroresSeguidos > 8) {
                    JarvisCore.emit("error", "El reconocimiento de voz falla repetidamente (código $error). Revisa Internet y el servicio de voz de Google.")
                    stopSelf()
                } else programar(1500)
            }
        }
    }

    private val oyente = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { JarvisCore.emit("estado", "escuchando") }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) { manejarError(error) }
        override fun onResults(results: Bundle?) {
            val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            erroresSeguidos = 0
            if (t.isEmpty()) programar(400) else manejarTexto(t)
        }
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    override fun onDestroy() {
        activo = false
        escuchando = false
        JarvisCore.motorVoz = "apagado"
        main.removeCallbacks(reinicio)
        oido?.detener()
        oido = null
        recrear()
        JarvisCore.onHablaIniciada = null
        JarvisCore.onHablaTerminada = null
        JarvisCore.detenerHabla()
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
        JarvisCore.emit("voz", "off")
        JarvisCore.emit("estado", "inactivo")
        super.onDestroy()
    }
}
