package com.cataratas.camerascde

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebChromeClient
import android.graphics.Bitmap
import java.io.ByteArrayInputStream
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Una cámara de la grilla: su WebView, el cartel de estado y el vigilante
 * que la mantiene funcionando sola (recarga si no arranca, si se corta
 * internet, si el WebView se cae, y cada tanto por las dudas).
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class CeldaCamara(
    private val contexto: Context,
    val camara: Camara,
    /** Posición en la lista: sirve para no cargar todas las cámaras al mismo tiempo. */
    private val indice: Int,
    alTocar: () -> Unit,
    /** El reproductor pidió pantalla completa ("Tela cheia"). */
    private val alAbrirTelaCheia: (View, WebChromeClient.CustomViewCallback) -> Unit,
    /** El reproductor salió solo de pantalla completa. */
    private val alCerrarTelaCheia: () -> Unit,
    /** En modo rotación: true si esta cámara tiene que tener el video apagado. */
    private val debeDormir: () -> Boolean = { false },
) {
    /** Lo que va en la grilla. */
    val vista = FrameLayout(contexto)

    private val estado = TextView(contexto)
    private val toque = View(contexto)
    private var web: WebView? = null
    private val handler = Handler(Looper.getMainLooper())

    private var listo = false          // el reproductor ya quedó solo en pantalla
    private var enError = false        // no hubo conexión al cargar
    private var pausada = false
    private var cargadaEn = 0L
    private var errorEn = 0L
    private var verificando = false
    private var verificandoDesde = 0L    // la página muestra la verificación de seguridad de Cloudflare
    private var arrancada = false
    /** Video apagado (modo rotación): la página sigue cargada, pero la TV no gasta su decodificador. */
    var dormida = false
        private set
    /** Ya se ve el video de la cámara. */
    val enVivo get() = listo && !enError

    /** Revisa la cámara cada 2 s mientras carga y cada 10 s cuando ya anda. */
    private val vigilante = object : Runnable {
        override fun run() {
            revisar()
            handler.postDelayed(this, if (listo) 10_000L else 2_000L)
        }
    }

    init {
        vista.setBackgroundColor(Color.BLACK)
        // El foco nunca entra a la página: así todas las teclas del control llegan a la app.
        vista.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS

        estado.setTextColor(Color.WHITE)
        estado.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        estado.gravity = Gravity.CENTER
        estado.setPadding(dp(12), dp(6), dp(12), dp(6))
        estado.background = GradientDrawable().apply {
            setColor(0xAA000000.toInt())
            cornerRadius = dp(6).toFloat()
        }

        // Capa transparente encima del video: un toque abre la cámara en grande.
        toque.isClickable = true
        toque.setOnClickListener { alTocar() }

        vista.addView(estado, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        vista.addView(toque, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // Las cámaras arrancan de a una (cada 4 s): abrir todas juntas gasta tanta memoria
        // que en un TV Box (o celular) con poca RAM Android cierra la app.
        mostrarEstado("En espera: ${camara.nombre}")
        esperarTurno(SystemClock.elapsedRealtime())
    }

    /**
     * La primera cámara arranca enseguida. Las demás esperan a que alguna pase la
     * verificación de seguridad del sitio: así la hace una sola cámara y las otras
     * entran con el permiso ya guardado (si arrancan todas juntas, un TV no la pasa).
     */
    private fun esperarTurno(desde: Long) {
        val espera = SystemClock.elapsedRealtime() - desde
        if (indice == 0 || verificacionPasada || espera > ESPERA_MAXIMA_VERIFICACION) {
            val demora = if (indice == 0) 0L else (indice - 1) * ESPERA_ENTRE_CAMARAS
            handler.postDelayed({
                arrancada = true
                crearWeb()
                handler.post(vigilante)
            }, demora)
        } else {
            handler.postDelayed({ esperarTurno(desde) }, 1_000L)
        }
    }

    // ---------- WebView ----------

    private fun crearWeb() {
        web?.let {
            vista.removeView(it)
            it.destroy()
        }
        val w = WebView(contexto)
        w.setBackgroundColor(Color.BLACK)
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        w.isVerticalScrollBarEnabled = false
        w.isHorizontalScrollBarEnabled = false

        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false   // que el video arranque solo
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)           // nada de ventanas de publicidad
            allowFileAccess = false
            textZoom = 100
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)

        w.webViewClient = Cliente()
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                alAbrirTelaCheia(view, callback)
            }

            override fun onHideCustomView() {
                alCerrarTelaCheia()
            }

            // Sin esto, mientras el video carga Android pone un ícono gris de "play" encima.
            override fun getDefaultVideoPoster(): Bitmap =
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        }
        vista.addView(w, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        web = w
        cargar()
    }

    fun cargar() {
        val w = web ?: return
        listo = false
        enError = false
        verificando = false
        dormida = false
        cargadaEn = SystemClock.elapsedRealtime()
        mostrarEstado("Cargando ${camara.nombre}…")
        w.loadUrl(camara.url)
    }

    private inner class Cliente : WebViewClient() {

        // Solo se navega dentro del sitio oficial; publicidades y links a otros sitios no se abren.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val host = request.url.host ?: return true
            return !(host == "portaldacidade.com" || host.endsWith(".portaldacidade.com"))
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!enError) aislarReproductor()
            CookieManager.getInstance().flush()   // guarda el permiso de la verificación para la próxima vez
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) {
                enError = true
                listo = false
                errorEn = SystemClock.elapsedRealtime()
                mostrarEstado("Sin conexión · reintentando…")
            }
        }

        // Si el motor del WebView se cae (pasa en TV Box con poca memoria), se crea uno nuevo.
        @TargetApi(Build.VERSION_CODES.O)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === web) {
                web = null
                listo = false
                vista.removeView(view)
                view.destroy()
                mostrarEstado("Reiniciando ${camara.nombre}…")
                // Si se cayó por falta de memoria, se cayeron todas: vuelven de a una, no juntas.
                handler.postDelayed({ if (web == null) crearWeb() }, 3_000L + indice * ESPERA_ENTRE_CAMARAS)
            }
            return true
        }

        // Publicidad y rastreadores de la página no se descargan: son lo que más memoria gasta.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val host = request.url.host ?: return null
            // En rotación, una cámara que no se ve no arranca su video (le sacaría el decodificador a la que sí).
            val videoDormido = !request.isForMainFrame && host.endsWith("kingcast.com.br") && debeDormir()
            return if (videoDormido || BLOQUEADOS.any { host == it || host.endsWith(".$it") }) {
                WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            } else null
        }
    }

    /** Deja en la página solamente el reproductor, ocupando todo el cuadro. */
    private fun aislarReproductor() {
        val w = web ?: return
        w.evaluateJavascript(JS_AISLAR) { r ->
            if (r != null && r.contains("ok")) {
                verificando = false
                verificacionPasada = true
                if (!listo) {
                    listo = true
                    ocultarEstado()
                    Log.i(TAG, "${camara.nombre}: en vivo")
                    if (debeDormir()) dormir()
                }
            } else if (r != null && r.contains("chl")) {
                if (!verificando) {
                    verificando = true
                    verificandoDesde = SystemClock.elapsedRealtime()
                }
                mostrarEstado("Verificación de seguridad del sitio…\n${camara.nombre}")
                Log.i(TAG, "${camara.nombre}: verificando $r")
            } else {
                verificando = false
                Log.i(TAG, "${camara.nombre}: esperando $r")
            }
        }
    }

    // ---------- Vigilante ----------

    private fun revisar() {
        if (pausada || web == null || dormida) return
        val ahora = SystemClock.elapsedRealtime()
        when {
            enError -> if (ahora - errorEn > REINTENTO_SIN_RED) cargar()
            // La verificación de Cloudflare se deja terminar: recargarla la hace empezar de nuevo.
            verificando && ahora - verificandoDesde < TIEMPO_MAXIMO_VERIFICACION -> aislarReproductor()
            !listo && !verificando && ahora - cargadaEn > TIEMPO_MAXIMO_CARGA -> cargar()
            !listo && verificando -> cargar()
            ahora - cargadaEn > RECARGA_PERIODICA -> cargar()
            // Se repite cada tanto: el sitio a veces agrega carteles o publicidad después.
            else -> aislarReproductor()
        }
    }

    // ---------- Modo rotación ----------

    /** Apaga el video sin descargar la página (sólo si ya estaba andando). */
    fun dormir() {
        if (dormida || !listo) return
        dormida = true
        web?.evaluateJavascript(JS_DORMIR, null)
        Log.i(TAG, "${camara.nombre}: dormida")
    }

    /**
     * Vuelve a prender el video. No recarga la página: el reproductor arranca de cero
     * igual, y recargarla haría que el sitio pida otra vez la verificación de seguridad.
     * Sólo si la página perdió el reproductor se recarga entera.
     */
    fun despertar() {
        if (!dormida) return
        dormida = false
        cargadaEn = SystemClock.elapsedRealtime()   // el video es nuevo: no hace falta la recarga periódica
        val w = web ?: return
        w.evaluateJavascript(JS_DESPERTAR) { r ->
            if (r == null || !r.contains("ok")) cargar()
        }
        Log.i(TAG, "${camara.nombre}: despierta")
    }

    /** Volvió internet: las cámaras que estaban caídas se recargan ya. */
    fun alVolverInternet() {
        if (enError || !listo) cargar()
    }

    // ---------- Pantalla completa / selección ----------

    fun modoPantallaCompleta(activo: Boolean) {
        // En grande se deja tocar el reproductor (por ejemplo el botón de sonido).
        toque.visibility = if (activo) View.GONE else View.VISIBLE
    }

    fun marcarSeleccion(seleccionada: Boolean) {
        vista.foreground = if (seleccionada) GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setStroke(dp(3), contexto.getColor(R.color.seleccion))
            cornerRadius = dp(4).toFloat()
        } else null
    }

    // ---------- Ciclo de vida ----------

    fun pausar() {
        if (pausada) return
        pausada = true
        web?.onPause()
    }

    fun reanudar() {
        if (!pausada) return
        pausada = false
        web?.onResume()
        // Si estuvo mucho tiempo en pausa, el video seguro quedó atrasado: se recarga.
        if (SystemClock.elapsedRealtime() - cargadaEn > RECARGA_PERIODICA) cargar()
    }

    fun destruir() {
        handler.removeCallbacksAndMessages(null)
        web?.let {
            it.loadUrl("about:blank")
            vista.removeView(it)
            it.destroy()
        }
        web = null
    }

    // ---------- Ayudas ----------

    private fun mostrarEstado(texto: String) {
        estado.text = texto
        estado.visibility = View.VISIBLE
    }

    private fun ocultarEstado() {
        estado.visibility = View.GONE
    }

    private fun dp(v: Int) = (v * contexto.resources.displayMetrics.density).toInt()

    companion object {
        private const val ESPERA_ENTRE_CAMARAS = 4_000L        // una cámara nueva cada 4 s al arrancar
        private const val ESPERA_MAXIMA_VERIFICACION = 120_000L // si nadie pasa la verificación, arrancan igual
        private const val TIEMPO_MAXIMO_VERIFICACION = 150_000L // tiempo que se le da a la verificación
        private const val TAG = "CamerasCDE"

        /** Alguna cámara ya pasó la verificación de seguridad: las demás pueden arrancar. */
        @Volatile private var verificacionPasada = false

        /** Sitios de publicidad y estadísticas que la página carga y la app no necesita. */
        private val BLOQUEADOS = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "googletagmanager.com", "googletagservices.com", "google-analytics.com",
            "adservice.google.com", "adservice.google.com.br", "pagead2.googlesyndication.com",
            "facebook.net", "facebook.com", "connect.facebook.net",
            "amazon-adsystem.com", "adnxs.com", "criteo.com", "criteo.net", "pubmatic.com",
            "rubiconproject.com", "taboola.com", "outbrain.com", "onesignal.com",
            "hotjar.com", "clarity.ms", "scorecardresearch.com", "tiktok.com", "analytics.tiktok.com",
        )

        private const val TIEMPO_MAXIMO_CARGA = 45_000L        // si no aparece el video en 45 s, recarga
        private const val REINTENTO_SIN_RED = 15_000L          // sin internet: reintenta cada 15 s
        private const val RECARGA_PERIODICA = 45 * 60_000L     // cada 45 min recarga por si el video se trabó

        /** Apaga el reproductor: le saca la dirección y la guarda para después. */
        private val JS_DORMIR = """
            (function () {
              var f = document.querySelector('iframe[data-cde]');
              if (!f) return 'no';
              if (!f.getAttribute('data-cde-src')) f.setAttribute('data-cde-src', f.src);
              f.src = 'about:blank';
              return 'ok';
            })();
        """.trimIndent()

        /** Vuelve a poner el reproductor con su dirección original. */
        private val JS_DESPERTAR = """
            (function () {
              var f = document.querySelector('iframe[data-cde]');
              if (!f) return 'no';
              var s = f.getAttribute('data-cde-src');
              if (s && f.src !== s) f.src = s;
              return 'ok';
            })();
        """.trimIndent()

        /**
         * Busca el reproductor de la cámara en la página oficial, lo pone a
         * pantalla completa y saca todo lo demás (menús, noticias, publicidad).
         * Devuelve "ok" si lo encontró, "esperar" si la página todavía no lo tiene.
         */
        private val JS_AISLAR = """
            (function () {
              var f = document.querySelector('iframe[data-cde], iframe[src*="kingcast"], iframe[src*="logicahost"], iframe[src*="cam.php"]');
              if (!f) {
                var t = document.title || '';
                var chl = /just a moment|um momento|un momento|verifica|attention required/i.test(t) ||
                  !!document.querySelector('#challenge-form, #challenge-stage, .cf-turnstile, iframe[src*="challenges.cloudflare.com"], script[src*="challenge-platform"]');
                var txt = document.body ? document.body.innerText.replace(/\s+/g, ' ').slice(0, 160) : '';
                return (chl ? 'chl' : 'esperar') + ' | ' + t + ' | ' + txt;
              }
              if (!document.getElementById('cde-estilo')) {
                var st = document.createElement('style');
                st.id = 'cde-estilo';
                st.textContent = 'html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important;width:100%!important;height:100%!important}';
                (document.head || document.documentElement).appendChild(st);
              }
              f.setAttribute('allow', 'autoplay; fullscreen');
              f.setAttribute('data-cde', '1');
              var props = [['position','fixed'],['left','0'],['top','0'],['right','auto'],['bottom','auto'],
                ['width','100vw'],['height','100vh'],['max-width','none'],['max-height','none'],
                ['min-width','0'],['min-height','0'],['margin','0'],['padding','0'],['border','0'],
                ['transform','none'],['z-index','2147483647'],['background','#000'],
                ['visibility','visible'],['display','block'],['opacity','1']];
              for (var i = 0; i < props.length; i++) f.style.setProperty(props[i][0], props[i][1], 'important');
              var n = f;
              while (n.parentElement) {
                var p = n.parentElement;
                for (var j = p.children.length - 1; j >= 0; j--) {
                  var c = p.children[j];
                  if (c !== n && c.tagName !== 'HEAD' && c.tagName !== 'STYLE' && c.tagName !== 'SCRIPT') c.remove();
                }
                if (p !== document.documentElement) {
                  p.style.setProperty('transform', 'none', 'important');
                  p.style.setProperty('filter', 'none', 'important');
                  p.style.setProperty('contain', 'none', 'important');
                }
                n = p;
              }
              return 'ok';
            })();
        """.trimIndent()
    }
}
