package com.jarvis.asistente

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private lateinit var web: WebView

    private val permisos = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.RECORD_AUDIO] == true || tienePermiso(Manifest.permission.RECORD_AUDIO)) arrancarVoz()
        else js("jarvis.evento('error','Sin permiso de micrófono no puedo escuchar, jefe. Puedes concederlo en los ajustes de Android.')")
    }

    private val permisosExtra = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        js("jarvis.evento('info','Permisos actualizados, jefe. Ya puedes pedirme contactos y agenda.')")
    }

    private fun tienePermiso(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun js(code: String) { runOnUiThread { web.evaluateJavascript(code, null) } }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisCore.init(this)
        Cuidado.programar(this, JarvisCore.brain.ajustes)
        web = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#050B14"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView?, r: WebResourceRequest?): Boolean = true
            }
            addJavascriptInterface(Puente(), "Android")
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    override fun onStart() {
        super.onStart()
        JarvisCore.visible = true
        JarvisCore.listener = { tipo, texto ->
            if (tipo == "voz") {
                if (texto == "on") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            js("jarvis.evento(${JSONObject.quote(tipo)},${JSONObject.quote(texto)})")
        }
        if (JarvisService.activo) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() {
        JarvisCore.visible = false
        JarvisCore.listener = null
        super.onStop()
    }

    override fun onDestroy() {
        web.removeJavascriptInterface("Android")
        web.destroy()
        super.onDestroy()
    }

    private fun pedirYArrancar() {
        val faltan = mutableListOf<String>()
        if (!tienePermiso(Manifest.permission.RECORD_AUDIO)) faltan += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && !tienePermiso(Manifest.permission.POST_NOTIFICATIONS)) faltan += Manifest.permission.POST_NOTIFICATIONS
        if (faltan.isEmpty()) arrancarVoz() else permisos.launch(faltan.toTypedArray())
    }

    private fun arrancarVoz() {
        ContextCompat.startForegroundService(this, Intent(this, JarvisService::class.java))
    }

    inner class Puente {
        @JavascriptInterface fun enviar(mensaje: String) { runOnUiThread { JarvisCore.procesar(mensaje) } }

        @JavascriptInterface fun alternarVoz() {
            runOnUiThread {
                if (JarvisService.activo) stopService(Intent(this@MainActivity, JarvisService::class.java))
                else pedirYArrancar()
            }
        }

        @JavascriptInterface fun estado(): String = JSONObject()
            .put("estado", "en línea")
            .put("modelo", JarvisCore.brain.ajustes.modelo)
            .put("apiKey", JarvisCore.brain.ajustes.apiKey.isNotBlank())
            .put("voz", JarvisService.activo)
            .put("motor", JarvisCore.motorVoz)
            .put("superposicion", Settings.canDrawOverlays(this@MainActivity))
            .toString()

        @JavascriptInterface fun cargarAjustes(): String = JSONObject()
            .put("modelo", JarvisCore.brain.ajustes.modelo)
            .put("tieneClave", JarvisCore.brain.ajustes.apiKey.isNotBlank())
            .put("memoria", JarvisCore.brain.ajustes.memoriaAuto)
            .put("diagnostico", JarvisCore.brain.ajustes.diagnostico)
            .put("cuidado", JarvisCore.brain.ajustes.cuidado)
            .put("minutos", JarvisCore.brain.ajustes.cuidadoMinutos)
            .put("vozIA", JarvisCore.brain.ajustes.vozIA)
            .put("correo", JarvisCore.brain.ajustes.correoUsuario)
            .put("tieneClaveCorreo", JarvisCore.brain.ajustes.correoClave.isNotBlank())
            .toString()

        @JavascriptInterface fun pedirPermisos() {
            runOnUiThread {
                val lista = mutableListOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)
                if (Build.VERSION.SDK_INT >= 33) lista += Manifest.permission.POST_NOTIFICATIONS
                permisosExtra.launch(lista.toTypedArray())
            }
        }

        @JavascriptInterface fun probarCuidado() {
            Thread {
                val m = try { Cuidado.ejecutar(applicationContext, true) } catch (e: Exception) { null }
                if (m == null) js("jarvis.evento('error','No pude generar el mensaje de cuidado.')")
            }.start()
        }

        @JavascriptInterface fun guardarAjustes(apiKey: String, modelo: String, memoria: Boolean, correo: String,
                                                claveCorreo: String, cuidado: Boolean, minutos: Int, vozIA: Boolean,
                                                diagnostico: Boolean) {
            val a = JarvisCore.brain.ajustes
            a.memoriaAuto = memoria
            a.vozIA = vozIA
            a.diagnostico = diagnostico
            val cambio = a.cuidado != cuidado || a.cuidadoMinutos != minutos
            a.cuidado = cuidado
            a.cuidadoMinutos = minutos
            if (cambio) Cuidado.programar(applicationContext, a, true)
            a.correoUsuario = correo
            if (claveCorreo.isNotBlank()) a.correoClave = claveCorreo
            if (apiKey.isNotBlank()) a.apiKey = apiKey
            if (modelo.isNotBlank()) a.modelo = modelo
        }

        @JavascriptInterface fun permisoSuperposicion() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
    }
}
