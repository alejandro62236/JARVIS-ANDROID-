package com.jarvis.asistente

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Cuidado proactivo: JARVIS te pregunta cada cierto tiempo cómo estás y te sugiere qué hacer según el día. */
object Cuidado {
    private const val TRABAJO = "cuidado_jarvis"
    private const val CANAL = "jarvis_cuidado"
    private const val HORA_INI = 8 * 60    // 08:00
    private const val HORA_FIN = 22 * 60   // 22:00
    private val DIAS = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")

    private class Datos(
        val dia: String, val fecha: String, val hora: String, val horaNum: Int, val momento: String,
        val finDeSemana: Boolean, val eventos: List<String>?, val proximo: Pair<Int, String>?,
        val notas: List<String>, val memoria: List<String>
    )

    /** Android reparte el trabajo periódico con margen: la hora exacta puede variar unos minutos. */
    fun programar(ctx: Context, a: Ajustes, reemplazar: Boolean = false) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!a.cuidado) { wm.cancelUniqueWork(TRABAJO); return }
        val req = PeriodicWorkRequestBuilder<CuidadoWorker>(a.cuidadoMinutos.toLong(), TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork(TRABAJO,
            if (reemplazar) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Genera el mensaje que toca (si toca) y lo dice en voz alta o lo muestra como notificación. */
    fun ejecutar(ctx: Context, forzar: Boolean): String? {
        JarvisCore.init(ctx)
        val msg = pendiente(JarvisCore.brain, forzar) ?: return null
        if (JarvisCore.visible || JarvisService.activo) JarvisCore.anunciar(msg) else notificar(ctx, msg)
        return msg
    }

    private fun pendiente(brain: JarvisBrain, forzar: Boolean): String? {
        val a = brain.ajustes
        val cal = Calendar.getInstance()
        if (!forzar) {
            if (!a.cuidado) return null
            val minutosDelDia = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            if (minutosDelDia < HORA_INI || minutosDelDia > HORA_FIN) return null
            val ultimo = brain.minutosDesdeUltimoMensaje()
            if (ultimo != null && ultimo < 10) return null   // no interrumpir si estaban platicando
        }
        val hoy = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val ahora = System.currentTimeMillis()
        val tipo = when {
            forzar -> "checkin"
            a.ultimoBriefing != hoy -> "buenos_dias"
            ahora - a.ultimoCuidado >= (a.cuidadoMinutos - 5) * 60_000L -> "checkin"
            else -> null
        } ?: return null
        val msg = generar(brain, tipo, contexto(brain))
        a.ultimoCuidado = ahora
        if (tipo == "buenos_dias") a.ultimoBriefing = hoy
        brain.registrarAsistente(msg)
        return msg
    }

    private fun contexto(brain: JarvisBrain): Datos {
        val cal = Calendar.getInstance()
        val ahoraMs = cal.timeInMillis
        val inicioDia = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val evs = brain.eventosEntre(inicioDia, inicioDia + 86_400_000L)
        val fmt = SimpleDateFormat("HH:mm", Locale.US)
        val eventos = evs?.map { "${fmt.format(it.first)} ${it.second}" + if (it.third.isNotBlank()) " (${it.third})" else "" }
        val prox = evs?.firstOrNull { it.first >= ahoraMs && it.first <= ahoraMs + 3 * 3_600_000L }
            ?.let { ((it.first - ahoraMs) / 60_000L).toInt() to it.second }
        val idx = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // lunes = 0
        val h = cal.get(Calendar.HOUR_OF_DAY)
        return Datos(
            dia = DIAS[idx], fecha = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date()),
            hora = SimpleDateFormat("HH:mm", Locale.US).format(Date()), horaNum = h,
            momento = if (h < 12) "mañana" else if (h < 19) "tarde" else "noche",
            finDeSemana = idx >= 5, eventos = eventos, proximo = prox,
            notas = brain.notasRecientes(3), memoria = brain.memoria()
        )
    }

    private fun textoContexto(x: Datos): String {
        val ev = when {
            x.eventos == null -> "sin acceso al calendario"
            x.eventos.isEmpty() -> "ninguno"
            else -> x.eventos.joinToString("; ")
        }
        val prox = x.proximo?.let { "en ${it.first} min: ${it.second}" } ?: "ninguno en las próximas 3 horas"
        return "Hoy es ${x.dia} ${x.fecha}, son las ${x.hora} (${x.momento}). " +
            (if (x.finDeSemana) "Es fin de semana. " else "Es día laborable. ") +
            "Eventos de hoy: $ev. Próximo evento: $prox. " +
            "Notas recientes: ${x.notas.joinToString("; ").ifEmpty { "ninguna" }}. " +
            "Lo que sabes del usuario: ${x.memoria.joinToString("; ").ifEmpty { "nada aún" }}."
    }

    private fun generar(brain: JarvisBrain, tipo: String, x: Datos): String {
        if (brain.ajustes.apiKey.isBlank()) return plantilla(tipo, x)
        val tarea = if (tipo == "buenos_dias")
            "Es la primera vez que hablas con el usuario hoy. Salúdalo, dile qué día es, resume en pocas frases su agenda de hoy " +
            "y sugiere 1 o 2 cosas concretas según el día (laborable: prioridades; fin de semana: descanso o planes). " +
            "Termina preguntando cómo amaneció."
        else
            "Pregúntale con calidez si todo está bien, preocupándote por él. En máximo 2 frases, añade una sugerencia breve y " +
            "concreta según la hora y el día (comida, agua, pausa, descanso, plan) y menciona el próximo evento si está cerca."
        val sistema = PERSONALIDAD + "\nNo inventes planes ni eventos que no estén en el contexto; si no hay, ofrécete a ayudar a planear. Máximo 60 palabras."
        return brain.completar(sistema, tarea + "\n\nContexto: " + textoContexto(x)) ?: plantilla(tipo, x)
    }

    /** Mensaje sin ChatGPT (sin API key o sin Internet). */
    private fun plantilla(tipo: String, x: Datos): String {
        if (tipo == "buenos_dias") {
            val plan = if (x.eventos.isNullOrEmpty()) "No tiene planes registrados hoy."
                else "Tiene ${x.eventos.size} ${if (x.eventos.size == 1) "evento" else "eventos"} hoy: ${x.eventos.take(3).joinToString("; ")}."
            val sug = if (x.finDeSemana) "Es buen día para descansar o hacer algo que disfrute. ¿Quiere que le ayude a planearlo?"
                else "Le sugiero empezar por lo más importante. ¿Cuál es su prioridad de hoy?"
            return "Buenos días, jefe. Hoy es ${x.dia}. $plan $sug"
        }
        val cuida = when {
            x.horaNum < 12 -> "¿Ya desayunó?"
            x.horaNum < 16 -> "¿Ya comió? No se salte los alimentos."
            x.horaNum < 20 -> "Tome agua y haga una pausa corta."
            else -> "Vaya cerrando el día y cuide su descanso."
        }
        val extra = x.proximo?.let { " En ${it.first} minutos tiene «${it.second}»." } ?: ""
        return "¿Todo bien, jefe? $cuida$extra"
    }

    private fun notificar(ctx: Context, msg: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Log.w("JARVIS", "Sin permiso de notificaciones para el cuidado")
            return
        }
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CANAL, "Cuidado de JARVIS", NotificationManager.IMPORTANCE_DEFAULT))
        val abrir = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(ctx, CANAL)
            .setContentTitle("JARVIS")
            .setContentText(msg)
            .setStyle(android.app.Notification.BigTextStyle().bigText(msg))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(abrir)
            .setAutoCancel(true)
            .build()
        nm.notify(2, n)
    }
}

class CuidadoWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        try {
            Cuidado.ejecutar(applicationContext, false)
        } catch (e: Exception) {
            Log.e("JARVIS", "cuidado", e)
        }
        return Result.success()
    }
}
