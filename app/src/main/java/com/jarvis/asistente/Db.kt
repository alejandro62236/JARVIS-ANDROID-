package com.jarvis.asistente

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Mismo esquema que server.py (mensajes, notas) más la tabla nueva «memoria». */
class Db(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "jarvis.db", null, 2) {

    private fun crearTablas(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS mensajes (id INTEGER PRIMARY KEY AUTOINCREMENT, rol TEXT NOT NULL, contenido TEXT NOT NULL, creado TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS notas (id INTEGER PRIMARY KEY AUTOINCREMENT, contenido TEXT NOT NULL, creado TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS memoria (id INTEGER PRIMARY KEY AUTOINCREMENT, dato TEXT NOT NULL, creado TEXT NOT NULL)")
    }

    override fun onCreate(db: SQLiteDatabase) = crearTablas(db)

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) = crearTablas(db)

    private fun ahora(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

    @Synchronized
    fun guardarMensaje(rol: String, contenido: String) {
        val db = writableDatabase
        val v = ContentValues().apply { put("rol", rol); put("contenido", contenido); put("creado", ahora()) }
        db.insert("mensajes", null, v)
        // Conserva los 80 mensajes más recientes, igual que server.py
        db.execSQL("DELETE FROM mensajes WHERE id NOT IN (SELECT id FROM mensajes ORDER BY id DESC LIMIT 80)")
    }

    @Synchronized
    fun historial(limite: Int = 12): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery("SELECT rol, contenido FROM mensajes ORDER BY id DESC LIMIT ?", arrayOf(limite.toString())).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        }
        out.reverse()
        return out
    }

    @Synchronized
    fun guardarNota(texto: String) {
        val v = ContentValues().apply { put("contenido", texto); put("creado", ahora()) }
        writableDatabase.insert("notas", null, v)
    }

    @Synchronized
    fun notasRecientes(limite: Int = 20): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id, contenido FROM notas ORDER BY id DESC LIMIT ?", arrayOf(limite.toString())).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to c.getString(1))
        }
        return out
    }

    @Synchronized
    fun minutosDesdeUltimoMensaje(): Long? =
        readableDatabase.rawQuery("SELECT creado FROM mensajes ORDER BY id DESC LIMIT 1", null).use { c ->
            if (!c.moveToFirst()) null else {
                val t = try { SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(c.getString(0))?.time } catch (e: Exception) { null }
                if (t == null) null else (System.currentTimeMillis() - t) / 60_000L
            }
        }

    // ---- Memoria: datos del usuario (máx. 100) ----

    /** Devuelve true si el dato era nuevo y se guardó. */
    @Synchronized
    fun guardarDato(dato: String): Boolean {
        val d = dato.trim().take(200)
        if (d.isEmpty()) return false
        val db = writableDatabase
        var existe = false
        db.rawQuery("SELECT 1 FROM memoria WHERE lower(dato) = lower(?) LIMIT 1", arrayOf(d)).use { existe = it.moveToFirst() }
        if (existe) return false
        val v = ContentValues().apply { put("dato", d); put("creado", ahora()) }
        db.insert("memoria", null, v)
        db.execSQL("DELETE FROM memoria WHERE id NOT IN (SELECT id FROM memoria ORDER BY id DESC LIMIT 100)")
        return true
    }

    @Synchronized
    fun datos(): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id, dato FROM memoria ORDER BY id ASC", null).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to c.getString(1))
        }
        return out
    }

    @Synchronized
    fun olvidar(texto: String): Int =
        writableDatabase.delete("memoria", "lower(dato) LIKE ?", arrayOf("%" + texto.trim().lowercase(Locale.ROOT) + "%"))

    @Synchronized
    fun olvidarTodo(): Int = writableDatabase.delete("memoria", null, null)
}
