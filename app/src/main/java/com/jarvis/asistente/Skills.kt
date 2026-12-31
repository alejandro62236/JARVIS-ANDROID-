package com.jarvis.asistente

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Properties
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.search.FlagTerm

/** Código de país que se antepone a números de 10 dígitos para WhatsApp (52 = México). */
private const val CODIGO_PAIS = "52"

/**
 * Habilidades que ChatGPT puede usar (function calling).
 * Las que envían algo (WhatsApp, correo, evento) SOLO abren el borrador: el usuario toca enviar/guardar.
 */
class Skills(
    private val ctx: Context,
    private val tools: AndroidTools,
    private val db: Db,
    private val ajustes: Ajustes
) {
    private class Contacto(val nombre: String, val telefonos: List<String>, val correos: List<String>)

    // ---------- Definiciones para OpenAI ----------

    private fun prop(tipo: String, desc: String) = JSONObject().put("type", tipo).put("description", desc)

    private fun herramienta(nombre: String, desc: String, props: JSONObject, requeridos: List<String>): JSONObject =
        JSONObject().put("type", "function").put("function",
            JSONObject().put("name", nombre).put("description", desc).put("parameters",
                JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(requeridos))))

    fun definiciones(): JSONArray {
        val a = JSONArray()
        a.put(herramienta("buscar_contacto", "Busca un contacto del teléfono por nombre y devuelve sus teléfonos y correos.",
            JSONObject().put("nombre", prop("string", "Nombre o parte del nombre")), listOf("nombre")))
        a.put(herramienta("llamar", "Abre el marcador con el número listo; el usuario toca llamar.",
            JSONObject().put("destino", prop("string", "Nombre del contacto o número de teléfono")), listOf("destino")))
        a.put(herramienta("ver_agenda", "Lista los eventos del calendario de los próximos días.",
            JSONObject().put("dias", prop("integer", "Cuántos días hacia adelante (1 = hoy y mañana próximo, máx. 30)")), listOf()))
        a.put(herramienta("crear_evento", "Abre el calendario con un evento listo; el usuario toca Guardar.",
            JSONObject()
                .put("titulo", prop("string", "Título del evento"))
                .put("inicio", prop("string", "Inicio en hora local ISO sin zona, ej. 2026-12-01T17:00"))
                .put("duracion_min", prop("integer", "Duración en minutos, por defecto 60"))
                .put("lugar", prop("string", "Lugar (opcional)")),
            listOf("titulo", "inicio")))
        a.put(herramienta("enviar_whatsapp", "Abre WhatsApp con el chat y el mensaje listos; el usuario toca enviar. No envía nada por sí mismo.",
            JSONObject()
                .put("destino", prop("string", "Nombre del contacto o número"))
                .put("mensaje", prop("string", "Texto del mensaje")),
            listOf("destino", "mensaje")))
        a.put(herramienta("redactar_correo", "Abre la app de correo con un borrador listo; el usuario toca enviar.",
            JSONObject()
                .put("para", prop("string", "Dirección de correo o nombre del contacto"))
                .put("asunto", prop("string", "Asunto"))
                .put("cuerpo", prop("string", "Texto del correo")),
            listOf("asunto", "cuerpo")))
        a.put(herramienta("leer_correos_nuevos", "Lee remitente, asunto y fecha de los correos no leídos de Gmail (solo lectura).",
            JSONObject().put("cantidad", prop("integer", "Cuántos mostrar (máx. 10)")), listOf()))
        a.put(herramienta("abrir_app", "Abre una app instalada en el teléfono.",
            JSONObject().put("nombre", prop("string", "Nombre de la app")), listOf("nombre")))
        a.put(herramienta("buscar_en_google", "Abre una búsqueda de Google en el navegador.",
            JSONObject().put("consulta", prop("string", "Texto a buscar")), listOf("consulta")))
        a.put(herramienta("recordar_dato", "Guarda en la memoria un dato duradero sobre el usuario.",
            JSONObject().put("dato", prop("string", "Frase corta")), listOf("dato")))
        a.put(herramienta("guardar_nota", "Guarda una nota de texto.",
            JSONObject().put("texto", prop("string", "Contenido de la nota")), listOf("texto")))
        return a
    }

    // ---------- Ejecución ----------

    fun ejecutar(nombre: String, a: JSONObject): String = try {
        when (nombre) {
            "buscar_contacto" -> buscarContacto(a.optString("nombre"))
            "llamar" -> llamar(a.optString("destino"))
            "ver_agenda" -> verAgenda(a.optInt("dias", 1))
            "crear_evento" -> crearEvento(a)
            "enviar_whatsapp" -> whatsapp(a.optString("destino"), a.optString("mensaje"))
            "redactar_correo" -> redactarCorreo(a.optString("para"), a.optString("asunto"), a.optString("cuerpo"))
            "leer_correos_nuevos" -> leerCorreos(a.optInt("cantidad", 5))
            "abrir_app" -> tools.abrirApp(a.optString("nombre"))
            "buscar_en_google" -> tools.buscarGoogle(a.optString("consulta"))
            "recordar_dato" -> if (db.guardarDato(a.optString("dato"))) "Dato guardado." else "Ya estaba guardado."
            "guardar_nota" -> { db.guardarNota(a.optString("texto")); "Nota guardada." }
            else -> "Herramienta desconocida: $nombre"
        }
    } catch (e: Exception) {
        Log.e("JARVIS", "skill $nombre", e)
        "Error al ejecutar $nombre: ${e.message}"
    }

    private fun tienePermiso(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun confirmar(resultado: String, aviso: String): String =
        if (resultado.startsWith("No pude") || resultado.startsWith("Para abrir")) resultado else "$resultado $aviso"

    // ---------- Contactos ----------

    private fun datosDe(id: Long, uri: Uri, colId: String, col: String): List<String> {
        val l = ArrayList<String>()
        ctx.contentResolver.query(uri, arrayOf(col), "$colId = ?", arrayOf(id.toString()), null)?.use {
            while (it.moveToNext()) it.getString(0)?.let { v -> l.add(v) }
        }
        return l.distinct()
    }

    private fun buscarContactos(consulta: String, max: Int = 5): List<Contacto>? {
        if (!tienePermiso(Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(consulta))
        val out = ArrayList<Contacto>()
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < max) {
                val id = c.getLong(0)
                val nombre = c.getString(1) ?: continue
                val tel = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
                val mail = ContactsContract.CommonDataKinds.Email.CONTENT_URI
                out.add(Contacto(nombre,
                    datosDe(id, tel, ContactsContract.CommonDataKinds.Phone.CONTACT_ID, ContactsContract.CommonDataKinds.Phone.NUMBER),
                    datosDe(id, mail, ContactsContract.CommonDataKinds.Email.CONTACT_ID, ContactsContract.CommonDataKinds.Email.ADDRESS)))
            }
        }
        return out
    }

    private val sinPermisoContactos = "Falta el permiso de contactos. El usuario debe concederlo en AJUSTES > PERMISOS."

    private fun buscarContacto(nombre: String): String {
        val lista = buscarContactos(nombre) ?: return sinPermisoContactos
        if (lista.isEmpty()) return "No encontré a «$nombre» en los contactos."
        return lista.joinToString("\n") {
            "${it.nombre}: teléfonos ${it.telefonos.ifEmpty { listOf("ninguno") }.joinToString(", ")}; correos ${it.correos.ifEmpty { listOf("ninguno") }.joinToString(", ")}"
        }
    }

    private fun numeroInternacional(n: String): String {
        val solo = n.filter { it.isDigit() }
        return if (!n.trim().startsWith("+") && solo.length == 10) CODIGO_PAIS + solo else solo
    }

    /** Devuelve (número, "") o (null, mensaje de error). */
    private fun resolverTelefono(destino: String): Pair<String?, String> {
        val d = destino.trim()
        if (Regex("^[+0-9 ()\\-]{7,}$").matches(d)) return numeroInternacional(d) to ""
        val lista = buscarContactos(d) ?: return null to sinPermisoContactos
        val conTel = lista.filter { it.telefonos.isNotEmpty() }
        if (conTel.isEmpty()) return null to "No encontré un teléfono para «$d» en los contactos."
        if (conTel.size > 1) {
            val exacto = conTel.firstOrNull { it.nombre.equals(d, ignoreCase = true) }
                ?: return null to "Hay varios contactos que coinciden: " + conTel.joinToString("; ") { it.nombre } + ". Pregunta al usuario cuál."
            return numeroInternacional(exacto.telefonos[0]) to ""
        }
        return numeroInternacional(conTel[0].telefonos[0]) to ""
    }

    private fun resolverCorreo(para: String): Pair<String?, String> {
        val d = para.trim()
        if (d.isEmpty()) return "" to ""
        if ("@" in d) return d to ""
        val lista = buscarContactos(d) ?: return null to sinPermisoContactos
        val conMail = lista.filter { it.correos.isNotEmpty() }
        if (conMail.isEmpty()) return null to "No encontré un correo para «$d» en los contactos."
        if (conMail.size > 1) {
            val exacto = conMail.firstOrNull { it.nombre.equals(d, ignoreCase = true) }
                ?: return null to "Hay varios contactos que coinciden: " + conMail.joinToString("; ") { it.nombre } + ". Pregunta al usuario cuál."
            return exacto.correos[0] to ""
        }
        return conMail[0].correos[0] to ""
    }

    private fun llamar(destino: String): String {
        if (destino.isBlank()) return "Falta el destino."
        val (num, err) = resolverTelefono(destino)
        if (num == null) return err
        val r = tools.lanzar("el marcador", Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num))))
        return confirmar(r, "El usuario debe tocar llamar; no se llamó.")
    }

    private fun whatsapp(destino: String, mensaje: String): String {
        if (destino.isBlank()) return "Falta el destinatario."
        val (num, err) = resolverTelefono(destino)
        if (num == null) return err
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$num?text=" + Uri.encode(mensaje))).setPackage("com.whatsapp")
        return confirmar(tools.lanzar("WhatsApp con el mensaje listo", i), "El usuario debe tocar enviar; no se envió nada.")
    }

    private fun redactarCorreo(para: String, asunto: String, cuerpo: String): String {
        val (dir, err) = resolverCorreo(para)
        if (dir == null) return err
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            .putExtra(Intent.EXTRA_SUBJECT, asunto)
            .putExtra(Intent.EXTRA_TEXT, cuerpo)
        if (dir.isNotBlank()) i.putExtra(Intent.EXTRA_EMAIL, arrayOf(dir))
        return confirmar(tools.lanzar("el correo listo", i), "El usuario debe tocar enviar; no se envió nada.")
    }

    // ---------- Calendario ----------

    private fun parseFecha(s: String): Long? {
        for (p in listOf("yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm")) {
            try { return SimpleDateFormat(p, Locale.US).parse(s.trim())?.time } catch (_: Exception) {}
        }
        return null
    }

    private fun verAgenda(dias: Int): String {
        if (!tienePermiso(Manifest.permission.READ_CALENDAR))
            return "Falta el permiso de calendario. El usuario debe concederlo en AJUSTES > PERMISOS."
        val n = dias.coerceIn(1, 30)
        val ini = System.currentTimeMillis()
        val fin = ini + n * 86_400_000L
        val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, ini)
        ContentUris.appendId(b, fin)
        val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale("es", "MX"))
        val filas = ArrayList<String>()
        ctx.contentResolver.query(b.build(),
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext() && filas.size < 20) {
                val titulo = c.getString(0) ?: "(sin título)"
                val inicio = c.getLong(1)
                val todoDia = c.getInt(2) == 1
                val lugar = c.getString(3).orEmpty()
                val cuando = if (todoDia) SimpleDateFormat("EEE d MMM", Locale("es", "MX")).format(inicio) + " (todo el día)" else fmt.format(inicio)
                filas.add("$cuando — $titulo" + if (lugar.isNotBlank()) " ($lugar)" else "")
            }
        }
        return if (filas.isEmpty()) "No hay eventos en los próximos $n días." else filas.joinToString("\n")
    }

    /** (inicio en ms, título, lugar) de los eventos del calendario del teléfono; null si falta el permiso. */
    fun eventosEntre(ini: Long, fin: Long): List<Triple<Long, String, String>>? {
        if (!tienePermiso(Manifest.permission.READ_CALENDAR)) return null
        val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, ini)
        ContentUris.appendId(b, fin)
        val out = ArrayList<Triple<Long, String, String>>()
        ctx.contentResolver.query(b.build(),
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext() && out.size < 20) {
                out.add(Triple(c.getLong(1), c.getString(0) ?: "(sin título)", c.getString(2).orEmpty()))
            }
        }
        return out
    }

    private fun crearEvento(a: JSONObject): String {
        val titulo = a.optString("titulo").ifBlank { "Evento" }
        val inicio = parseFecha(a.optString("inicio")) ?: return "No entendí la fecha. Usa el formato 2026-12-01T17:00."
        val dur = a.optInt("duracion_min", 60).coerceIn(5, 24 * 60)
        val lugar = a.optString("lugar")
        val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, titulo)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, inicio)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, inicio + dur * 60_000L)
        if (lugar.isNotBlank()) i.putExtra(CalendarContract.Events.EVENT_LOCATION, lugar)
        return confirmar(tools.lanzar("el calendario con «$titulo»", i), "El usuario debe tocar Guardar para confirmar.")
    }

    // ---------- Correo (lectura por IMAP, solo Gmail con contraseña de aplicación) ----------

    private fun leerCorreos(cantidad: Int): String {
        val usuario = ajustes.correoUsuario
        val clave = ajustes.correoClave
        if (usuario.isBlank() || clave.isBlank())
            return "Falta configurar el correo en AJUSTES (dirección de Gmail y contraseña de aplicación)."
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.connectiontimeout", "15000")
            put("mail.imaps.timeout", "20000")
        }
        val store = Session.getInstance(props).getStore("imaps")
        try {
            store.connect("imap.gmail.com", 993, usuario, clave)
            val inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY)
            val sinLeer = inbox.search(FlagTerm(Flags(Flags.Flag.SEEN), false))
            if (sinLeer.isEmpty()) { inbox.close(false); return "No tienes correos sin leer." }
            val fmt = SimpleDateFormat("d MMM, HH:mm", Locale("es", "MX"))
            val texto = sinLeer.takeLast(cantidad.coerceIn(1, 10)).reversed().joinToString("\n") { m ->
                val primero = m.from?.firstOrNull()
                val de = (primero as? InternetAddress)?.let { it.personal ?: it.address } ?: primero?.toString() ?: "desconocido"
                val fecha = m.sentDate?.let { fmt.format(it) } ?: ""
                "• ${m.subject ?: "(sin asunto)"} — de $de $fecha"
            }
            inbox.close(false)
            return "Correos sin leer (${sinLeer.size} en total):\n$texto"
        } catch (e: Exception) {
            Log.e("JARVIS", "imap", e)
            return "No pude leer el correo: ${e.message}. Revisa la contraseña de aplicación y que IMAP esté activo en Gmail."
        } finally {
            try { store.close() } catch (_: Exception) {}
        }
    }
}
