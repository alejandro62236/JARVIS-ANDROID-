package com.jarvis.asistente

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.provider.Settings
import android.util.Log
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * Port de herramienta_android() de server.py, pero con APIs nativas de Android
 * (ya no depende de Termux, termux-api, `am` ni `monkey`).
 * Devuelve null si el mensaje no es una orden de Android.
 * El texto se normaliza (sin acentos ni signos) para tolerar cómo dicta el reconocedor de voz.
 */
class AndroidTools(private val ctx: Context) {

    private val verbo = Regex("\\b(abre|abrir|abreme|abrelo|inicia|iniciar|lanza|lanzar|ejecuta|ejecutar|entra|pon)\\b")
    private val verboApp = Regex("\\b(?:abre|abrir|abreme|inicia|iniciar|lanza|lanzar|ejecuta|ejecutar)\\b\\s*(?:me\\s+)?(?:la\\s+|el\\s+)?(?:aplicacion\\s+|app\\s+)?(?:de\\s+)?(.+)$")
    private val alias = mapOf("mapas" to "maps", "correo" to "gmail", "tienda" to "play store")

    fun ejecutar(mensaje: String): String? {
        val t = normalizar(mensaje)
            .replace("you tube", "youtube")
            .replace(Regex("whats ?app|wasap|guasap|whatsap|guats ?app"), "whatsapp")
        val hayVerbo = verbo.containsMatchIn(t)

        // «busca gatos en google», «busca en google gatos»
        busqueda(t)?.let { q ->
            return lanzar("la búsqueda en Google",
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + URLEncoder.encode(q, "UTF-8"))))
        }

        if (hayVerbo && "youtube" in t)
            return abrir("YouTube", "com.google.android.youtube",
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")),
                "No pude abrir YouTube.")

        val esMensaje = Regex("\\b(manda|mandale|mandar|envia|enviale|enviar|escribe|escribele|mensaje)\\b").containsMatchIn(t)
        if (hayVerbo && !esMensaje && "whatsapp" in t)
            return abrir("WhatsApp", "com.whatsapp", null,
                "No pude abrir WhatsApp. Comprueba que esté instalado.")

        // «abre el navegador», «abre el navegador chrome»
        if (hayVerbo && Regex("\\b(navegador|browser)\\b").containsMatchIn(t)) {
            if ("chrome" in t) {
                ctx.packageManager.getLaunchIntentForPackage("com.android.chrome")?.let { return lanzar("Chrome", it) }
            }
            return lanzar("el navegador", Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER))
        }

        if ("bateria" in t) {
            return try {
                val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (pct in 0..100) "Jefe, tu batería está al $pct por ciento." else "No pude consultar la batería."
            } catch (e: Exception) {
                Log.e("JARVIS", "bateria", e); "No pude consultar la batería."
            }
        }

        // «abre <nombre de app>» para cualquier app instalada con icono de lanzador.
        val m = verboApp.find(t)
        if (m != null) {
            val nombre = m.groupValues[1]
            val encontrada = buscarApp(nombre)
            if (encontrada != null) return lanzar(encontrada.first, encontrada.second)
            if (normalizar(nombre) in setOf("google", "internet"))
                return lanzar("Google", Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
        }
        return null
    }

    /** Para las habilidades de ChatGPT. */
    fun abrirApp(nombre: String): String {
        buscarApp(nombre)?.let { return lanzar(it.first, it.second) }
        val n = normalizar(nombre)
        if (n.contains("navegador")) return lanzar("el navegador", Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER))
        if (n == "google" || n == "internet") return lanzar("Google", Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
        return "No encontré una app llamada «$nombre»."
    }

    fun buscarGoogle(consulta: String): String =
        lanzar("la búsqueda en Google",
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + URLEncoder.encode(consulta, "UTF-8"))))

    private fun busqueda(t: String): String? {
        Regex("\\b(?:busca|buscar|googlea)\\s+en\\s+(?:google|internet|el navegador)\\s+(.+)$").find(t)
            ?.let { return it.groupValues[1] }
        return Regex("\\b(?:busca|buscar|googlea)\\s+(.+?)\\s+en\\s+(?:google|internet|el navegador)$").find(t)
            ?.groupValues?.get(1)
    }

    private fun abrir(nombre: String, paquete: String, respaldo: Intent?, falla: String): String {
        val intent = ctx.packageManager.getLaunchIntentForPackage(paquete) ?: respaldo ?: return falla
        return lanzar(nombre, intent)
    }

    fun lanzar(nombre: String, intent: Intent): String {
        val visible = JarvisCore.visible
        if (!visible && !Settings.canDrawOverlays(ctx))
            return "Para abrir apps con JARVIS en segundo plano necesito el permiso «Mostrar sobre otras apps». Actívalo en AJUSTES, jefe."
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            // En segundo plano Android puede bloquear el arranque sin avisar: por eso la frase cambia.
            if (visible) "Abriendo $nombre, jefe." else "Enviando la orden para abrir $nombre, jefe."
        } catch (e: Exception) {
            Log.e("JARVIS", "lanzar", e); "No pude abrir $nombre."
        }
    }

    private fun normalizar(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun buscarApp(nombre: String): Pair<String, Intent>? {
        val pedido = normalizar(nombre)
        val n = alias[pedido] ?: pedido
        if (n.length < 3) return null
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val apps = pm.queryIntentActivities(main, 0)
        val c = apps.firstOrNull { normalizar(it.loadLabel(pm).toString()) == n }
            ?: apps.firstOrNull { normalizar(it.loadLabel(pm).toString()).contains(n) }
            ?: apps.firstOrNull { val l = normalizar(it.loadLabel(pm).toString()); l.length >= 4 && n.contains(l) }
            ?: return null
        val intent = pm.getLaunchIntentForPackage(c.activityInfo.packageName) ?: return null
        return c.loadLabel(pm).toString() to intent
    }
}
