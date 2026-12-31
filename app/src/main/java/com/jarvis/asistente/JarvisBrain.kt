package com.jarvis.asistente

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

val PERSONALIDAD = """
Eres JARVIS, asistente personal de alta tecnología.
Hablas siempre en español mexicano.
Eres inteligente, elegante, ingenioso y directo, con humor sutil al estilo
de un asistente tecnológico de película, sin afirmar que eres una persona.
Llamas al usuario "jefe" de vez en cuando, sin repetirlo en cada frase.
Respondes con calma, seguridad y precisión. Si no sabes algo, lo dices.
No afirmes que has ejecutado acciones en el teléfono si no se han ejecutado.
""".trimIndent()

private const val NOTA_ORDENES =
    "Si el usuario te pide abrir una app, el navegador o buscar en Google y no se ejecutó, " +
    "dile que repita la orden con frases como «abre YouTube», «abre el navegador» o «busca gatos en Google»."

private const val NOTA_HERRAMIENTAS =
    "Tienes herramientas para contactos, calendario, WhatsApp, correo, abrir apps, búsquedas y notas: úsalas cuando el usuario lo pida. " +
    "WhatsApp, correo, llamadas y eventos solo abren un borrador y el usuario debe confirmar: nunca digas que ya enviaste o llamaste. " +
    "Si una herramienta falla, explica el motivo con claridad."

private const val PROMPT_MEMORIA =
    "Extrae del mensaje del usuario datos personales DURADEROS y útiles para conocerlo mejor " +
    "(nombre, familia, gustos, trabajo, estudios, rutinas, preferencias, proyectos). " +
    "Responde SOLO con un arreglo JSON de frases cortas en español, en tercera persona " +
    "(por ejemplo: [\"Le gusta el café sin azúcar\"]). Máximo 3. " +
    "No incluyas contraseñas, claves, números de tarjeta o de identificación, datos de salud, " +
    "ni cosas pasajeras del momento. Si no hay nada útil, responde []."

/** Port de server.py: herramientas Android -> herramientas locales (con memoria) -> OpenAI. */
class JarvisBrain(ctx: Context) {
    private val db = Db(ctx)
    val ajustes = Ajustes(ctx)
    private val android = AndroidTools(ctx)
    private val skills = Skills(ctx, android, db, ajustes)
    private val appCtx = ctx.applicationContext

    fun responder(mensaje: String): String {
        var m = mensaje.trim()
        val llamado = Regex("^(?:hola\\s+)?(?:jarvis|yarvis)\\b[\\s,:\\-]*", RegexOption.IGNORE_CASE).find(m)
        if (llamado != null) {
            m = m.substring(llamado.value.length).trim()
            if (m.isEmpty()) return "A tus órdenes, jefe. ¿Qué necesita?"
        }
        if (m.isEmpty()) return "Escribe o dicta un mensaje."
        if (m.length > 6000) return "El mensaje es demasiado largo."

        android.ejecutar(m)?.let { return guardar(m, it) }
        local(m)?.let { return guardar(m, it) }
        return preguntarOpenAI(m)
    }

    fun minutosDesdeUltimoMensaje(): Long? = db.minutosDesdeUltimoMensaje()
    fun registrarAsistente(m: String) = db.guardarMensaje("assistant", m)
    fun memoria(): List<String> = db.datos().map { it.second }
    fun notasRecientes(n: Int): List<String> = db.notasRecientes(n).map { it.second }
    fun eventosEntre(ini: Long, fin: Long) = skills.eventosEntre(ini, fin)

    /** Una llamada sencilla a ChatGPT (sin herramientas). Devuelve null si falla. Llamar fuera del hilo principal. */
    fun completar(sistema: String, usuario: String): String? {
        val clave = ajustes.apiKey
        if (clave.isBlank()) return null
        var con: HttpURLConnection? = null
        try {
            val msgs = JSONArray()
            msgs.put(JSONObject().put("role", "system").put("content", sistema))
            msgs.put(JSONObject().put("role", "user").put("content", usuario))
            val cuerpo = JSONObject().put("model", ajustes.modelo).put("messages", msgs)
            con = URL("https://api.openai.com/v1/chat/completions").openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 15000
            con.readTimeout = 30000
            con.doOutput = true
            con.setRequestProperty("Authorization", "Bearer $clave")
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
            if (con.responseCode !in 200..299) return null
            val txt = con.inputStream.bufferedReader().use { it.readText() }
            val msg = JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            return if (msg.isNull("content")) null else msg.getString("content").trim().ifBlank { null }
        } catch (e: Exception) {
            Log.e("JARVIS", "completar", e)
            return null
        } finally {
            con?.disconnect()
        }
    }

    private fun guardar(usuario: String, respuesta: String): String {
        db.guardarMensaje("user", usuario)
        db.guardarMensaje("assistant", respuesta)
        return respuesta
    }

    private fun local(texto: String): String? {
        val bajo = texto.lowercase(Locale.ROOT)
        // Se ignoran ¿ ? ¡ ! . para que "¿Qué hora es?" (botón HORA) y el dictado por voz funcionen.
        val limpio = bajo.trim().trim('¿', '?', '¡', '!', '.', ' ')
        val ahora = Date()
        val opciones = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

        if (limpio in setOf("hora", "qué hora es", "que hora es", "dime la hora"))
            return "Son las ${SimpleDateFormat("HH:mm", Locale.US).format(ahora)}."
        if (limpio in setOf("fecha", "qué fecha es", "que fecha es", "qué día es hoy", "que dia es hoy"))
            return "Hoy es ${SimpleDateFormat("dd/MM/yyyy", Locale.US).format(ahora)}."

        for (prefijo in listOf("calcula ", "calcula:", "cuánto es ", "cuanto es ")) {
            if (bajo.startsWith(prefijo)) {
                val expr = texto.substring(prefijo.length).trim()
                return try {
                    "El resultado es ${Calculadora.formatear(Calculadora.evaluar(expr))}."
                } catch (e: Exception) {
                    "No pude calcularlo: ${e.message}."
                }
            }
        }

        val nota = Regex("^guarda(?: una)? nota\\s*:?\\s*(.*)$", opciones).find(texto.trim())
        if (nota != null) {
            val contenido = nota.groupValues[1].trim()
            if (contenido.isEmpty()) return "Dime qué quieres que guarde después de «guarda nota:»."
            db.guardarNota(contenido)
            return "Nota guardada, jefe."
        }

        if (limpio in setOf("mis notas", "lee mis notas", "ver notas")) {
            val filas = db.notasRecientes(20)
            if (filas.isEmpty()) return "Todavía no tienes notas guardadas."
            return "Tus notas recientes:\n" + filas.joinToString("\n") { "${it.first}. ${it.second}" }
        }

        // ---- Memoria ----
        val recuerda = Regex("^recuerda(?: que)?\\s*:?\\s*(.+)$", opciones).find(texto.trim())
        if (recuerda != null) {
            val dato = recuerda.groupValues[1].trim()
            return if (db.guardarDato(dato)) "Anotado, jefe. Lo recordaré." else "Ya lo tenía anotado, jefe."
        }

        val nombre = Regex("^(?:mi nombre es|me llamo)\\s+(\\p{L}+(?:\\s+\\p{L}+){0,2})\\s*[.!]?$", RegexOption.IGNORE_CASE).find(texto.trim())
        if (nombre != null) {
            val n = nombre.groupValues[1].trim()
            db.guardarDato("El usuario se llama $n")
            return "Un placer, $n. Lo recordaré."
        }

        if (limpio in setOf("qué sabes de mí", "que sabes de mi", "qué sabes de mi", "qué recuerdas de mí",
                "que recuerdas de mi", "qué recuerdas de mi", "qué recuerdas", "que recuerdas", "mi memoria", "ver memoria")) {
            val datos = db.datos()
            if (datos.isEmpty())
                return "Todavía no sé nada de ti, jefe. Dime cosas con «recuerda que…» o simplemente platica conmigo."
            return "Esto es lo que sé de ti, jefe:\n" + datos.joinToString("\n") { "• ${it.second}" }
        }

        val olvida = Regex("^olvida(?: que)?\\s*:?\\s*(.+)$", opciones).find(texto.trim())
        if (olvida != null) {
            val arg = olvida.groupValues[1].trim().trim('.', '!')
            if (arg.lowercase(Locale.ROOT) in setOf("todo", "todo lo que sabes de mí", "todo lo que sabes de mi", "mi memoria", "toda la memoria"))
                return if (db.olvidarTodo() > 0) "Memoria borrada, jefe. Empezamos de cero." else "No tenía nada guardado, jefe."
            return if (db.olvidar(arg) > 0) "Olvidado, jefe." else "No encontré nada sobre eso en mi memoria."
        }
        // ---- Cuidado proactivo ----
        if (Regex("\\bcuidado\\b").containsMatchIn(limpio)) {
            if (Regex("\\b(desactiva|apaga|quita|deten|detener)\\b").containsMatchIn(limpio)) {
                ajustes.cuidado = false
                Cuidado.programar(appCtx, ajustes, true)
                return "Entendido, jefe. Dejo de preguntarte cada hora."
            }
            if (Regex("\\b(activa|enciende|prende|pon)\\b").containsMatchIn(limpio)) {
                ajustes.cuidado = true
                Cuidado.programar(appCtx, ajustes, true)
                return "Hecho, jefe. Estaré pendiente de ti."
            }
        }
        return null
    }

    private fun sistema(): String {
        val datos = db.datos()
        val ahora = SimpleDateFormat("EEEE d 'de' MMMM 'de' yyyy, HH:mm", Locale("es", "MX")).format(Date())
        var s = PERSONALIDAD + "\n" + NOTA_ORDENES + "\n" + NOTA_HERRAMIENTAS +
            "\nFecha y hora actuales del usuario: $ahora (zona ${TimeZone.getDefault().id}). " +
            "Para crear eventos usa hora local ISO sin zona, por ejemplo 2026-12-01T17:00."
        if (datos.isNotEmpty()) {
            s += "\n\nMemoria sobre el usuario (datos que él pidió recordar o que aprendiste en conversaciones; " +
                "úsalos con naturalidad, sin recitarlos):\n" + datos.joinToString("\n") { "- " + it.second }
        }
        return s
    }

    private fun preguntarOpenAI(mensaje: String): String {
        val clave = ajustes.apiKey
        if (clave.isBlank()) return "Jefe, falta tu API key de OpenAI. Ábrela en AJUSTES y pégala ahí."

        val msgs = JSONArray()
        msgs.put(JSONObject().put("role", "system").put("content", sistema()))
        for ((rol, cont) in db.historial(12)) msgs.put(JSONObject().put("role", rol).put("content", cont))
        msgs.put(JSONObject().put("role", "user").put("content", mensaje))
        val herramientas = skills.definiciones()

        var conTemperatura = true
        var conHerramientas = true
        var ronda = 0
        while (ronda < 6) {
            var con: HttpURLConnection? = null
            try {
                val cuerpo = JSONObject().put("model", ajustes.modelo).put("messages", msgs)
                if (conHerramientas) cuerpo.put("tools", herramientas)
                if (conTemperatura) cuerpo.put("temperature", 0.7)

                con = URL("https://api.openai.com/v1/chat/completions").openConnection() as HttpURLConnection
                con.requestMethod = "POST"
                con.connectTimeout = 15000
                con.readTimeout = 60000
                con.doOutput = true
                con.setRequestProperty("Authorization", "Bearer $clave")
                con.setRequestProperty("Content-Type", "application/json")
                con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }

                val codigo = con.responseCode
                if (codigo in 200..299) {
                    val txt = con.inputStream.bufferedReader().use { it.readText() }
                    val msg = JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                    val llamadas = msg.optJSONArray("tool_calls")
                    if (llamadas != null && llamadas.length() > 0) {
                        msgs.put(msg)
                        for (i in 0 until llamadas.length()) {
                            val ll = llamadas.getJSONObject(i)
                            val f = ll.getJSONObject("function")
                            val args = try { JSONObject(f.optString("arguments", "{}").ifBlank { "{}" }) } catch (e: Exception) { JSONObject() }
                            val resultado = skills.ejecutar(f.getString("name"), args)
                            msgs.put(JSONObject().put("role", "tool").put("tool_call_id", ll.getString("id")).put("content", resultado))
                        }
                        ronda++
                        continue
                    }
                    val contenido = (if (msg.isNull("content")) "" else msg.getString("content"))
                        .ifBlank { "No tengo una respuesta en este momento." }
                    val r = guardar(mensaje, contenido)
                    aprender(mensaje)
                    return r
                }
                val err = con.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Log.e("JARVIS", "OpenAI HTTP $codigo")
                // Algunos modelos no aceptan temperature o tools: reintento sin ellos.
                if (codigo == 400 && conTemperatura && err.contains("temperature")) { conTemperatura = false; continue }
                if (codigo == 400 && conHerramientas && err.contains("tool")) { conHerramientas = false; continue }
                return when (codigo) {
                    401 -> "OpenAI rechazó tu API key. Revísala en AJUSTES, jefe."
                    429 -> "OpenAI reporta límite de uso o saldo agotado en tu cuenta."
                    404 -> "OpenAI no encontró el modelo «${ajustes.modelo}». Cámbialo en AJUSTES."
                    else -> "No pude conectar con el cerebro de JARVIS (error $codigo)."
                }
            } catch (e: IOException) {
                Log.e("JARVIS", "red", e)
                return "No pude conectar con el cerebro de JARVIS. Revisa tu conexión a Internet."
            } catch (e: Exception) {
                Log.e("JARVIS", "openai", e)
                return "No pude conectar con el cerebro de JARVIS. Revisa tu API."
            } finally {
                con?.disconnect()
            }
        }
        return "No pude completar la acción, jefe. Inténtalo de nuevo con otras palabras."
    }

    /** Memoria automática: en segundo plano, sin retrasar la respuesta. */
    private fun aprender(mensaje: String) {
        if (!ajustes.memoriaAuto || mensaje.length < 8) return
        Thread { extraerDatos(mensaje) }.start()
    }

    private fun extraerDatos(mensaje: String) {
        val clave = ajustes.apiKey
        if (clave.isBlank()) return
        var con: HttpURLConnection? = null
        try {
            val msgs = JSONArray()
            msgs.put(JSONObject().put("role", "system").put("content", PROMPT_MEMORIA))
            msgs.put(JSONObject().put("role", "user").put("content", mensaje))
            val cuerpo = JSONObject().put("model", ajustes.modelo).put("messages", msgs)

            con = URL("https://api.openai.com/v1/chat/completions").openConnection() as HttpURLConnection
            con.requestMethod = "POST"
            con.connectTimeout = 15000
            con.readTimeout = 30000
            con.doOutput = true
            con.setRequestProperty("Authorization", "Bearer $clave")
            con.setRequestProperty("Content-Type", "application/json")
            con.outputStream.use { it.write(cuerpo.toString().toByteArray(Charsets.UTF_8)) }
            if (con.responseCode !in 200..299) return

            val txt = con.inputStream.bufferedReader().use { it.readText() }
            val msg = JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            if (msg.isNull("content")) return
            val contenido = msg.getString("content")
            val ini = contenido.indexOf('[')
            val fin = contenido.lastIndexOf(']')
            if (ini < 0 || fin <= ini) return
            val arr = JSONArray(contenido.substring(ini, fin + 1))
            val prohibido = Regex("sk-|ghp_|\\d{9,}")
            for (i in 0 until minOf(arr.length(), 3)) {
                val d = arr.optString(i).trim()
                if (d.isNotEmpty() && !prohibido.containsMatchIn(d)) db.guardarDato(d)
            }
        } catch (e: Exception) {
            Log.e("JARVIS", "memoria", e)
        } finally {
            con?.disconnect()
        }
    }
}
