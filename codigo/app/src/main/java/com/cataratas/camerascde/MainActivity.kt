package com.cataratas.camerascde

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.webkit.WebChromeClient
import android.media.MediaCodecList

/**
 * Pantalla única: grilla con las cámaras.
 *
 * Control remoto: flechas eligen, OK abre en grande, Atrás vuelve a la grilla.
 * En grande, izquierda/derecha pasan a la cámara anterior/siguiente.
 * Con dedo: tocar una cámara la abre en grande; Atrás vuelve.
 *
 * Modo rotación (TV que no puede reproducir todos los videos juntos): una cámara a
 * pantalla completa por 30 s y pasa a la siguiente. Sólo la que se ve tiene el video
 * prendido; las demás lo tienen apagado.
 * Mantener OK, tecla 0 o Menú: cambia entre rotación y grilla (queda guardado).
 */
class MainActivity : Activity() {

    private lateinit var grilla: LinearLayout
    private val filas = mutableListOf<LinearLayout>()
    private val celdas = mutableListOf<CeldaCamara>()
    private var columnas = 2
    private var seleccion = 0
    private var enGrande = -1          // índice de la cámara en pantalla completa, -1 = grilla
    private var tragarAtras = false
    private lateinit var actualizador: Actualizador
    private var okLargo = false        // OK se mantuvo apretado: ya se cambió de modo
    private val handler = Handler(Looper.getMainLooper())
    private var avisoRed: ConnectivityManager.NetworkCallback? = null

    // "Tela cheia" del reproductor: el video que el sistema pone a pantalla completa.
    private lateinit var raiz: FrameLayout
    private var telaCheia: FrameLayout? = null
    private var avisoTelaCheia: WebChromeClient.CustomViewCallback? = null

    // Modo rotación
    private var rotando = false
    private var rotacionPausada = false
    private var actual = 0                 // cámara que se ve en rotación
    private var proxima = -1               // cámara que se conecta de fondo (por ahora ninguna)
    private val pasarALaSiguiente = Runnable { avanzar(+1, automatico = true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        grilla = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1A1A1A.toInt())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        Camaras.activas.forEachIndexed { i, camara ->
            celdas.add(
                CeldaCamara(
                    this, camara, i,
                    alTocar = { if (rotando) pausarRotacion(!rotacionPausada) else abrirEnGrande(i) },
                    alAbrirTelaCheia = { vista, aviso -> mostrarTelaCheia(vista, aviso) },
                    alCerrarTelaCheia = { cerrarTelaCheia(avisarAlReproductor = false) },
                    debeDormir = { rotando && i != actual && i != proxima },
                )
            )
        }
        armarGrilla()

        raiz = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(grilla, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        setContentView(raiz)

        escucharInternet()
        escucharAtras()
        actualizador = Actualizador(this)
        actualizador.empezar()

        // Si el aparato no puede reproducir todas las cámaras juntas, rotan (se puede cambiar con 0 o Menú).
        val preferido = getSharedPreferences("ajustes", MODE_PRIVATE)
        val modo = preferido.getString("modo", "auto")
        val rotar = when (modo) {
            "rotacion" -> true
            "grilla" -> false
            else -> celdas.size > 1 && videosALaVez() < celdas.size
        }
        if (rotar) {
            iniciarRotacion()
            Toast.makeText(this, "Rotación cada 30 s  •  ← →: cambiar  •  OK: detener/seguir  •  Mantener OK: ver las 6 juntas", Toast.LENGTH_LONG).show()
        } else {
            actualizarSeleccion()
            if (celdas.size > 1) {
                Toast.makeText(this, "Flechas: elegir  •  OK: ver en grande  •  Atrás: volver  •  Mantener OK: rotación", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Cuántos videos puede reproducir juntos el aparato (lo dice su decodificador de video).
     * Un Mi TV, por ejemplo, sólo puede 2.
     */
    private fun videosALaVez(): Int = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info ->
                !info.isEncoder && !info.name.contains("secure", ignoreCase = true) &&
                    info.supportedTypes.any { it.equals("video/avc", ignoreCase = true) } &&
                    !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")
            }
            .maxOfOrNull { it.getCapabilitiesForType("video/avc").maxSupportedInstances }
            ?: 16
    } catch (_: Exception) {
        16
    }

    // ---------- Rotación ----------

    private fun iniciarRotacion() {
        rotando = true
        rotacionPausada = false
        mostrarEnRotacion(actual.coerceIn(0, celdas.lastIndex))
    }

    private fun terminarRotacion() {
        rotando = false
        handler.removeCallbacks(pasarALaSiguiente)
        proxima = -1
        volverAGrilla()
        celdas.forEach { it.despertar() }
    }

    /** Muestra una cámara grande; la siguiente se conecta de fondo y las demás apagan el video. */
    private fun mostrarEnRotacion(i: Int) {
        actual = i
        // Sin cámara de fondo: el Mi TV en la práctica decodifica un solo video bien;
        // si se precarga la siguiente, le saca el decodificador a la que se está viendo.
        proxima = -1
        if (enGrande >= 0) restaurarCeldaGrande()
        mostrarSola(i)
        // Primero se apagan las demás (liberan el decodificador) y después se prende la que se ve.
        celdas.forEachIndexed { k, c ->
            c.modoPantallaCompleta(false)
            c.reanudar()
            if (k != actual) c.dormir()
        }
        celdas[actual].despertar()
        handler.removeCallbacks(pasarALaSiguiente)
        if (!rotacionPausada) handler.postDelayed(pasarALaSiguiente, TIEMPO_POR_CAMARA)
    }

    /**
     * Pasa a la cámara siguiente (o anterior). Si la rotación es automática y la que
     * toca todavía no cargó, se la saltea para no mostrar una pantalla negra.
     */
    private fun avanzar(paso: Int, automatico: Boolean = false) {
        if (celdas.size <= 1) return
        var j = actual
        for (intento in 1..celdas.size) {
            j = (j + paso + celdas.size) % celdas.size
            if (!automatico || celdas[j].enVivo) break
        }
        if (automatico && !celdas[j].enVivo) {
            // Ninguna lista todavía: se queda en la actual y prueba de nuevo en un rato.
            handler.postDelayed(pasarALaSiguiente, TIEMPO_POR_CAMARA)
            return
        }
        mostrarEnRotacion(j)
    }

    private fun pausarRotacion(pausar: Boolean) {
        rotacionPausada = pausar
        handler.removeCallbacks(pasarALaSiguiente)
        if (!pausar) handler.postDelayed(pasarALaSiguiente, TIEMPO_POR_CAMARA)
        Toast.makeText(this, if (pausar) "Rotación detenida en esta cámara (OK para seguir)" else "Rotación cada 30 s", Toast.LENGTH_SHORT).show()
    }

    private fun cambiarModo() {
        val nuevo = if (rotando) "grilla" else "rotacion"
        getSharedPreferences("ajustes", MODE_PRIVATE).edit().putString("modo", nuevo).apply()
        if (rotando) {
            terminarRotacion()
            Toast.makeText(this, "Las 6 juntas  (mantené OK para volver a la rotación)", Toast.LENGTH_SHORT).show()
        } else {
            iniciarRotacion()
            Toast.makeText(this, "Rotación cada 30 s  (mantené OK para ver las 6 juntas)", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Grilla y pantalla completa ----------

    /**
     * Acomoda las cámaras según cómo está la pantalla. No recarga nada: solo las cambia de lugar.
     * Horizontal: 2x2 (con 5 o 6, 3x2). Vertical: una debajo de otra.
     */
    private fun armarGrilla() {
        val n = celdas.size.coerceAtLeast(1)
        val vertical = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        columnas = when {
            n == 1 -> 1
            // En vertical, una sola columna aprovecha mejor la pantalla (los videos son anchos).
            vertical -> 1
            n <= 4 -> 2
            else -> 3
        }
        val cantidadFilas = (n + columnas - 1) / columnas

        filas.forEach { it.removeAllViews() }
        grilla.removeAllViews()
        filas.clear()
        repeat(cantidadFilas) {
            val fila = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            grilla.addView(fila, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            filas.add(fila)
        }
        celdas.forEachIndexed { i, celda ->
            filas[i / columnas].addView(celda.vista, paramsCelda(conMargen = true))
        }
        // Si la última fila queda incompleta, se rellena para que las cámaras no se estiren.
        val sobrantes = cantidadFilas * columnas - celdas.size
        repeat(sobrantes) { filas.last().addView(View(this), paramsCelda(conMargen = true)) }
    }

    /** Se giró la pantalla: se reacomoda la grilla sin recargar las cámaras. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (rotando) {
            restaurarCeldaGrande()
            armarGrilla()
            mostrarEnRotacion(actual)
            return
        }
        val grande = enGrande
        if (grande >= 0) volverAGrilla()
        armarGrilla()
        if (grande >= 0) abrirEnGrande(grande) else actualizarSeleccion()
    }

    private fun paramsCelda(conMargen: Boolean) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            val m = if (conMargen) dp(3) else 0
            setMargins(m, m, m, m)
        }

    /** Deja una sola cámara ocupando toda la pantalla (sin recargarla). */
    private fun mostrarSola(i: Int) {
        enGrande = i
        seleccion = i
        grilla.setPadding(0, 0, 0, 0)
        filas.forEachIndexed { f, fila -> fila.visibility = if (f == i / columnas) View.VISIBLE else View.GONE }
        val filaActiva = filas[i / columnas]
        for (k in 0 until filaActiva.childCount) {
            val v = filaActiva.getChildAt(k)
            v.visibility = if (v === celdas[i].vista) View.VISIBLE else View.GONE
        }
        celdas[i].vista.layoutParams = paramsCelda(conMargen = false)
        celdas.forEach { it.marcarSeleccion(false) }
    }

    /** La cámara que estaba grande vuelve a su tamaño de grilla. */
    private fun restaurarCeldaGrande() {
        if (enGrande < 0) return
        celdas[enGrande].vista.layoutParams = paramsCelda(conMargen = true)
        enGrande = -1
        grilla.setPadding(dp(4), dp(4), dp(4), dp(4))
        filas.forEach { fila ->
            fila.visibility = View.VISIBLE
            for (k in 0 until fila.childCount) fila.getChildAt(k).visibility = View.VISIBLE
        }
    }

    /** Agranda la cámara sin recargarla: se esconden las demás y ella ocupa todo. */
    private fun abrirEnGrande(i: Int) {
        if (i !in celdas.indices) return
        mostrarSola(i)
        celdas.forEachIndexed { k, c ->
            c.marcarSeleccion(false)
            c.modoPantallaCompleta(k == i)
            // Las que no se ven descansan: el TV Box tiene todo para la cámara grande.
            if (k == i) c.reanudar() else c.pausar()
        }
    }

    private fun volverAGrilla() {
        if (enGrande < 0) return
        restaurarCeldaGrande()
        celdas.forEach {
            it.modoPantallaCompleta(false)
            it.reanudar()
        }
        actualizarSeleccion()
    }

    private fun actualizarSeleccion() {
        if (celdas.size <= 1) return   // con una sola cámara no hace falta el marco
        celdas.forEachIndexed { k, c -> c.marcarSeleccion(k == seleccion) }
    }

    private fun mover(nueva: Int) {
        if (nueva in celdas.indices && nueva != seleccion) {
            seleccion = nueva
            actualizarSeleccion()
        }
    }

    // ---------- Control remoto ----------

    /**
     * Android 13 en adelante avisa el botón Atrás por acá (y en Android 16 ya no llega como tecla).
     * En grande: vuelve a la grilla. En la grilla: cierra la app.
     */
    private fun escucharAtras() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                when {
                    telaCheia != null -> cerrarTelaCheia(avisarAlReproductor = true)
                    rotando -> finish()
                    enGrande >= 0 -> volverAGrilla()
                    else -> finish()
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // En Android 13+ el Atrás lo maneja escucharAtras().
        if (event.keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return super.dispatchKeyEvent(event)
        }
        // OK: toque corto = acción normal; mantenido = cambiar entre las 6 juntas y la rotación
        // (los controles de Fire TV y Chromecast no tienen números ni, a veces, botón Menú).
        if (telaCheia == null && esOk(event.keyCode)) {
            when {
                event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 -> okLargo = false
                event.action == KeyEvent.ACTION_DOWN -> {
                    if (!okLargo && celdas.size > 1) {
                        okLargo = true
                        cambiarModo()
                    }
                }
                event.action == KeyEvent.ACTION_UP -> {
                    if (!okLargo) accionOk()
                    okLargo = false
                }
            }
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) {
            // Si Atrás ya se usó para volver a la grilla, al soltarlo no tiene que cerrar la app.
            if (event.keyCode == KeyEvent.KEYCODE_BACK && tragarAtras) {
                tragarAtras = false
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (telaCheia != null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) tragarAtras = true
                    cerrarTelaCheia(avisarAlReproductor = true); return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_0 || event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (celdas.size > 1) cambiarModo()
            return true
        }
        if (rotando) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_DPAD_DOWN -> { avanzar(+1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_DPAD_UP -> { avanzar(-1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { pausarRotacion(!rotacionPausada); return true }
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    val n = event.keyCode - KeyEvent.KEYCODE_1
                    if (n in celdas.indices) mostrarEnRotacion(n)
                    return true
                }
            }
            return super.dispatchKeyEvent(event)
        }
        if (enGrande >= 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) tragarAtras = true
                    volverAGrilla(); return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    cambiarEnGrande(+1); return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    cambiarEnGrande(-1); return true
                }
            }
        } else {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> { mover(seleccion - columnas); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { mover(seleccion + columnas); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (seleccion % columnas > 0) mover(seleccion - 1); return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (seleccion % columnas < columnas - 1) mover(seleccion + 1); return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    abrirEnGrande(seleccion); return true
                }
                // Números del control: 1 a 9 abren esa cámara directo.
                in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                    abrirEnGrande(event.keyCode - KeyEvent.KEYCODE_1); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun esOk(tecla: Int) = tecla == KeyEvent.KEYCODE_DPAD_CENTER ||
        tecla == KeyEvent.KEYCODE_ENTER || tecla == KeyEvent.KEYCODE_NUMPAD_ENTER

    /** OK apretado y soltado enseguida. */
    private fun accionOk() {
        when {
            rotando -> pausarRotacion(!rotacionPausada)
            enGrande >= 0 -> volverAGrilla()
            else -> abrirEnGrande(seleccion)
        }
    }

    private fun cambiarEnGrande(paso: Int) {
        if (celdas.size <= 1) return
        val siguiente = (enGrande + paso + celdas.size) % celdas.size
        volverAGrilla()
        abrirEnGrande(siguiente)
    }

    @Deprecated("Se sigue usando para celulares con Android viejo")
    override fun onBackPressed() {
        when {
            telaCheia != null -> cerrarTelaCheia(avisarAlReproductor = true)
            !rotando && enGrande >= 0 -> volverAGrilla()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    // ---------- "Tela cheia" del reproductor ----------

    /**
     * El botón "Tela cheia" de la página pide pantalla completa: se muestra el video
     * ocupando todo, con un botón "✕ Volver". Atrás u OK también salen.
     */
    private fun mostrarTelaCheia(video: View, aviso: WebChromeClient.CustomViewCallback) {
        if (telaCheia != null) {
            aviso.onCustomViewHidden()
            return
        }
        val capa = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        capa.addView(video, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val volver = TextView(this).apply {
            text = "✕  Volver"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(0x99000000.toInt())
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener { cerrarTelaCheia(avisarAlReproductor = true) }
        }
        capa.addView(volver, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END
        ).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) })
        raiz.addView(capa, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        telaCheia = capa
        avisoTelaCheia = aviso
        ocultarBarras()
    }

    /** Sale de "Tela cheia" y vuelve directo a los cuadros. */
    private fun cerrarTelaCheia(avisarAlReproductor: Boolean) {
        val capa = telaCheia ?: return
        val aviso = avisoTelaCheia
        telaCheia = null
        avisoTelaCheia = null
        capa.removeAllViews()
        raiz.removeView(capa)
        if (avisarAlReproductor) aviso?.onCustomViewHidden()
        if (rotando) mostrarEnRotacion(actual) else volverAGrilla()
        ocultarBarras()
    }

    // ---------- Internet ----------

    private fun escucharInternet() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val aviso = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { celdas.forEach { it.alVolverInternet() } }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(aviso)
            avisoRed = aviso
        } catch (_: Exception) {
            // Si el sistema no deja, igual cada cámara reintenta sola cada 15 s.
        }
    }

    // ---------- Ciclo de vida ----------

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ocultarBarras()
    }

    @Suppress("DEPRECATION")
    private fun ocultarBarras() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::actualizador.isInitialized) actualizador.alVolver()
        if (rotando) {
            celdas.forEach { it.reanudar() }
            if (!rotacionPausada) {
                handler.removeCallbacks(pasarALaSiguiente)
                handler.postDelayed(pasarALaSiguiente, TIEMPO_POR_CAMARA)
            }
        } else {
            celdas.forEachIndexed { k, c -> if (enGrande < 0 || k == enGrande) c.reanudar() }
        }
    }

    override fun onPause() {
        handler.removeCallbacks(pasarALaSiguiente)
        celdas.forEach { it.pausar() }
        super.onPause()
    }

    /** Respuesta del instalador de Android cuando se baja una actualización. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        actualizador.alResponderInstalador(intent)
    }

    override fun onDestroy() {
        actualizador.detener()
        avisoRed?.let {
            try {
                (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        handler.removeCallbacksAndMessages(null)
        celdas.forEach { it.destruir() }
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TIEMPO_POR_CAMARA = 30_000L   // cuánto se ve cada cámara en la rotación
    }
}
