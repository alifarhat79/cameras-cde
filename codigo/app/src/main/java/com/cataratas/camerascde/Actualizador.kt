package com.cataratas.camerascde

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Busca en GitHub si hay una versión nueva de la app y, si la hay, la ofrece:
 * la baja y abre el instalador de Android (que pide confirmar con OK).
 *
 * Las versiones se publican en https://github.com/alifarhat79/cameras-cde/releases
 * con el archivo CamerasCDE.apk y una etiqueta como v1.7.0.
 */
class Actualizador(private val actividad: Activity) {

    private val handler = Handler(Looper.getMainLooper())
    private var preguntando = false
    private var bajando = false
    /** Se fue a pedir el permiso de instalar: al volver a la app se sigue con este link. */
    private var linkPendiente: String? = null

    /** Revisa al rato de abrir la app y después cada 6 horas. */
    private val revisarCadaTanto = object : Runnable {
        override fun run() {
            buscar(avisarSiNoHay = false)
            handler.postDelayed(this, CADA_CUANTO)
        }
    }

    /** Escucha la respuesta del instalador de Android (no se puede abrir la pantalla desde atrás). */
    private val respuesta = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            alResponderInstalador(intent)
        }
    }

    fun empezar() {
        val filtro = IntentFilter(ACCION_INSTALAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            actividad.registerReceiver(respuesta, filtro, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            actividad.registerReceiver(respuesta, filtro)
        }
        handler.postDelayed(revisarCadaTanto, PRIMERA_REVISION)
    }

    fun detener() {
        handler.removeCallbacksAndMessages(null)
        try {
            actividad.unregisterReceiver(respuesta)
        } catch (_: Exception) {
        }
    }

    /** Pregunta a GitHub cuál es la última versión publicada. */
    fun buscar(avisarSiNoHay: Boolean) {
        if (preguntando || bajando) return
        Thread {
            try {
                val json = JSONObject(leerTexto(API_ULTIMA))
                val etiqueta = json.optString("tag_name").removePrefix("v").trim()
                var link: String? = null
                val archivos = json.optJSONArray("assets")
                if (archivos != null) {
                    for (k in 0 until archivos.length()) {
                        val a = archivos.getJSONObject(k)
                        if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                            link = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                val actual = versionActual()
                Log.i(TAG, "versión instalada $actual, última publicada $etiqueta")
                handler.post {
                    if (link != null && esMasNueva(etiqueta, actual)) ofrecer(etiqueta, link)
                    else if (avisarSiNoHay) aviso("Ya tenés la última versión ($actual)")
                }
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo buscar actualización: $e")
                if (avisarSiNoHay) handler.post { aviso("No se pudo buscar actualizaciones (sin internet?)") }
            }
        }.start()
    }

    private fun ofrecer(version: String, link: String) {
        if (actividad.isFinishing || preguntando) return
        preguntando = true
        AlertDialog.Builder(actividad)
            .setTitle("Hay una versión nueva")
            .setMessage("Cameras CDE $version está disponible (tenés la ${versionActual()}).\n\n¿Actualizar ahora?")
            .setPositiveButton("Actualizar") { _, _ -> bajarEInstalar(link) }
            .setNegativeButton("Más tarde", null)
            .setOnDismissListener { preguntando = false }
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE)?.let {
                // Que el OK del control apriete "Actualizar" de entrada.
                it.isFocusableInTouchMode = true
                it.requestFocus()
            }
    }

    private fun bajarEInstalar(link: String) {
        // Android 8+: la app necesita permiso para instalar apps. La primera vez se abre el ajuste.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !actividad.packageManager.canRequestPackageInstalls()
        ) {
            aviso("Activá \"Permitir instalar apps\" para Cameras CDE y volvé a la app")
            try {
                actividad.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${actividad.packageName}"))
                )
            } catch (_: Exception) {
                aviso("Buscá en Ajustes → Apps → Cameras CDE → Instalar apps desconocidas")
            }
            // Al volver a la app (alVolver) se sigue solo.
            linkPendiente = link
            return
        }
        linkPendiente = null
        bajando = true
        aviso("Bajando la actualización…")
        Thread {
            try {
                val instalador = actividad.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = instalador.createSession(params)
                instalador.openSession(id).use { sesion ->
                    abrir(link).inputStream.use { entrada ->
                        sesion.openWrite("CamerasCDE.apk", 0, -1).use { salida ->
                            entrada.copyTo(salida)
                            sesion.fsync(salida)
                        }
                    }
                    // Android avisa por "respuesta" y ahí se muestra la confirmación de instalar.
                    val volver = Intent(ACCION_INSTALAR).setPackage(actividad.packageName)
                    val banderas = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                    sesion.commit(PendingIntent.getBroadcast(actividad, 1, volver, banderas).intentSender)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Falló la actualización: $e")
                handler.post { aviso("No se pudo bajar la actualización") }
            } finally {
                bajando = false
            }
        }.start()
    }

    /** La app volvió a primer plano: si se había ido a dar el permiso, sigue con la descarga. */
    fun alVolver() {
        val link = linkPendiente ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !actividad.packageManager.canRequestPackageInstalls()
        ) {
            linkPendiente = null
            aviso("Sin el permiso no se puede actualizar. Se vuelve a ofrecer más tarde.")
            return
        }
        bajarEInstalar(link)
    }

    /** Respuesta del instalador de Android. */
    fun alResponderInstalador(intent: Intent): Boolean {
        if (intent.action != ACCION_INSTALAR) return false
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmar = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmar != null) actividad.startActivity(confirmar.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> aviso("Actualizada")
            else -> {
                val porque = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                Log.w(TAG, "Instalación no hecha: $porque")
                aviso("No se instaló la actualización")
            }
        }
        return true
    }

    // ---------- Ayudas ----------

    private fun versionActual(): String = try {
        actividad.packageManager.getPackageInfo(actividad.packageName, 0).versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    private fun aviso(texto: String) = Toast.makeText(actividad, texto, Toast.LENGTH_LONG).show()

    private fun abrir(direccion: String): HttpURLConnection {
        var url = URL(direccion)
        // GitHub manda el archivo desde otro servidor: se siguen las redirecciones a mano.
        repeat(5) {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "CamerasCDE")
            val codigo = c.responseCode
            if (codigo in 300..399) {
                val destino = c.getHeaderField("Location") ?: throw IllegalStateException("redirección sin destino")
                c.disconnect()
                url = URL(url, destino)
            } else if (codigo == 200) {
                return c
            } else {
                throw IllegalStateException("HTTP $codigo")
            }
        }
        throw IllegalStateException("demasiadas redirecciones")
    }

    private fun leerTexto(direccion: String): String =
        abrir(direccion).inputStream.bufferedReader().use { it.readText() }

    companion object {
        private const val TAG = "CamerasCDE"
        private const val API_ULTIMA = "https://api.github.com/repos/alifarhat79/cameras-cde/releases/latest"
        const val ACCION_INSTALAR = "com.cataratas.camerascde.INSTALAR"
        private const val PRIMERA_REVISION = 20_000L          // 20 s después de abrir
        private const val CADA_CUANTO = 6 * 60 * 60_000L      // y cada 6 horas

        /** "1.10.0" es más nueva que "1.9.2". */
        fun esMasNueva(publicada: String, instalada: String): Boolean {
            val a = publicada.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            val b = instalada.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
