package io.github.viinnisantoos.idleterino

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Idleterino no celular: as contas do PokeIdle, cada uma num navegador interno com PERFIL PRÓPRIO (login e armazenamento
 * separados), rodando AO MESMO TEMPO. Aba "Principal" = a conta principal em tela cheia; aba "ALTs" = as outras (até 3),
 * empilhadas, no modo ULTRA do jogo (leve). Em cada conta, o mesmo núcleo do Idleterino do PC (nucleo.js) e o painel do
 * celular (painel.js) entram ANTES do jogo carregar.
 *
 * SEGURANÇA (o celular tem banco, WhatsApp...):
 *  · o app só pede internet, notificações e manter o jogo conectado — nada de contatos, SMS, arquivos, câmera ou microfone;
 *  · a ponte painel ↔ app só aceita a página https://pokeidle.io no quadro principal (addWebMessageListener);
 *  · o código de acesso das contas NUNCA volta para a página: o app coloca o login de cada conta no perfil dela por um
 *    script que só roda em https://pokeidle.io;
 *  · os logins ficam criptografados com chave do Android Keystore (Seguro.kt);
 *  · a WebView não abre arquivos, não usa câmera/microfone/localização, não baixa nada, usa o Safe Browsing e abre fora tudo
 *    o que não for o jogo; sem backup dos dados do app; a tela do PIN não deixa tirar print.
 */
class MainActivity : Activity() {
    private val jogo = "https://pokeidle.io/app"
    private val ORIGEM = setOf("https://pokeidle.io")
    private val multiPerfil get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    private class Conta(val nick: String, val web: WebView, val alt: Boolean) { var celula: View? = null; var script: ScriptHandler? = null }
    private val contas = mutableListOf<Conta>()
    private lateinit var area: FrameLayout
    private lateinit var tabPrincipal: Button
    private lateinit var tabAlts: Button
    private lateinit var tabTwitch: Button
    private lateinit var tabKick: Button
    private lateinit var tabTrader: Button
    // 📈 Trader (16/12/2026): a tela do Trader do PC, numa página do próprio app por cima da conta principal (Trader.kt).
    private var trader: Trader? = null
    // Lives da Twitch/Kick tocam aqui, ATRÁS das abas (escondidas, mas "na tela" para o vídeo andar).
    private lateinit var fundo: FrameLayout
    private val plataformas = mutableListOf<Plataforma>()
    private var reconstruindo = false
    private val gradeAlts by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0B0A16")) } }
    private var aba = "principal"
    private var ampliada: Conta? = null
    // Rede: conta que não carregou tenta de novo sozinha (5 s, 10 s, 20 s… até 60 s) e recarrega quando a internet volta.
    private val laco = Handler(Looper.getMainLooper())
    private val falhas = mutableMapOf<WebView, Int>()
    private var redeCb: ConnectivityManager.NetworkCallback? = null
    private lateinit var escuro: TextView
    private var engolirToque = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Avisos.criarCanais(this)
        WebView.setWebContentsDebuggingEnabled(false)
        montarTela()
        montarContas()
        vigiarRede()
        pedirPermissaoDeAviso()
        Atualizacao.verificar(this)
        if (!abrirAbaSeVeio(intent)) importarSeVeio(intent)
    }

    /** Toque numa notificação do Trader: abre a aba dele. */
    private fun abrirAbaSeVeio(i: Intent?): Boolean {
        if (i?.getStringExtra("aba") != "trader") return false
        i.removeExtra("aba")
        mostrar("trader")
        trader?.abrirTela()
        return true
    }

    // BARRAS DO SISTEMA (Shimoda, Galaxy S26, 13/11/2026: "não consigo clicar, tá embaixo dos botões do Android"): do
    // Android 15 em diante o app é desenhado ATRÁS da barra de status e da barra de navegação (botões ou gestos). A tela
    // inteira ganha uma margem do tamanho delas (e do recorte da câmera e do teclado aberto), então as abas de baixo
    // ficam sempre acima dos botões do Android, em qualquer tamanho de celular. Nos Androids antigos o sistema já
    // reserva esse espaço e a margem dá zero.
    private fun respeitarBarrasDoSistema(raiz: View) {
        raiz.setOnApplyWindowInsetsListener { v, ins ->
            val esq: Int; val topo: Int; val dir: Int; val baixo: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val b = ins.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                val tec = ins.getInsets(android.view.WindowInsets.Type.ime())
                esq = b.left; topo = b.top; dir = b.right; baixo = maxOf(b.bottom, tec.bottom)
            } else {
                @Suppress("DEPRECATION")
                run { esq = ins.systemWindowInsetLeft; topo = ins.systemWindowInsetTop; dir = ins.systemWindowInsetRight; baixo = ins.systemWindowInsetBottom }
            }
            v.setPadding(esq, topo, dir, baixo)
            ins
        }
        raiz.requestApplyInsets()
    }

    // ---------------- tela: área das contas + abas embaixo ----------------
    private fun montarTela() {
        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0B0A16")) }
        val palco = FrameLayout(this)
        fundo = FrameLayout(this)
        area = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#0B0A16")) }
        val cheio = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        palco.addView(fundo, FrameLayout.LayoutParams(cheio))
        palco.addView(area, FrameLayout.LayoutParams(cheio))
        this.palco = palco
        // Até 4 contas por plataforma (03/12/2026): cada uma é uma Plataforma com perfil próprio; todas farmam juntas.
        for (ns in listOf("twitch", "kick")) for (n in 1..qtdContas(ns)) criarConta(ns, n)
        raiz.addView(palco, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val barra = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.parseColor("#141024")) }
        fun botao(t: String, f: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; setTextColor(Color.WHITE); textSize = 12f; setBackgroundColor(Color.TRANSPARENT); setPadding(0, 0, 0, 0); setOnClickListener { f() }
        }
        tabPrincipal = botao("⭐ Principal") { mostrar("principal") }
        tabAlts = botao("👥 ALTs") { mostrar("alts") }
        barra.addView(tabPrincipal, LinearLayout.LayoutParams(0, dp(48), 1f))
        barra.addView(tabAlts, LinearLayout.LayoutParams(0, dp(48), 1f))
        tabTwitch = botao("🟣 Twitch") { mostrar("twitch") }
        tabKick = botao("🟢 Kick") { mostrar("kick") }
        barra.addView(tabTwitch, LinearLayout.LayoutParams(0, dp(48), 1f))
        barra.addView(tabKick, LinearLayout.LayoutParams(0, dp(48), 1f))
        tabTrader = botao("📈 Trader") { mostrar("trader") }
        barra.addView(tabTrader, LinearLayout.LayoutParams(0, dp(48), 1f))
        raiz.addView(barra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // "Manter a tela ligada": por cima de tudo, uma tela PRETA que entra depois de 1 min sem toque (com o brilho no
        // mínimo). O jogo continua "na tela" por baixo (nada congela) e gasta pouca bateria; um toque acorda.
        val janela = FrameLayout(this)
        janela.addView(raiz, FrameLayout.LayoutParams(cheio))
        escuro = TextView(this).apply {
            setBackgroundColor(Color.BLACK); setTextColor(Color.parseColor("#3A3550")); textSize = 13f; gravity = Gravity.CENTER
            text = "Idleterino farmando\ntoque para acordar a tela"; visibility = View.GONE; isClickable = true
        }
        janela.addView(escuro, FrameLayout.LayoutParams(cheio))
        setContentView(janela)
        respeitarBarrasDoSistema(raiz)
        plataformas.forEach { it.iniciar() }
        iniciado = true
        laco.post(eloCiclo)
    }

    // A cada minuto: se a Twitch/Kick está farmando aqui, avisa o Idleterino do PC (Wi-Fi de casa) para ele parar a dele.
    private val eloCiclo = object : Runnable {
        override fun run() {
            val tw = plataformas.any { it.twitch && it.farmandoAqui() }
            val kk = plataformas.any { !it.twitch && it.farmandoAqui() }
            Elo.avisar(this@MainActivity, tw, kk)
            laco.postDelayed(this, 60_000L)
        }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------- várias contas da Twitch/Kick ----------------
    private lateinit var palco: FrameLayout
    private var iniciado = false
    private val prefContas by lazy { getSharedPreferences("contas-plat", Context.MODE_PRIVATE) }
    fun qtdContas(ns: String) = prefContas.getInt("qtd-$ns", 1).coerceIn(1, 4)
    private fun contaAtual(ns: String) = prefContas.getInt("atual-$ns", 1).coerceIn(1, qtdContas(ns))
    private fun criarConta(ns: String, n: Int): Plataforma {
        plataformas.firstOrNull { it.ns == ns && it.conta == n }?.let { return it }
        val pl = Plataforma(this, ns, fundo, n)
        plataformas.add(pl)
        pl.tela.visibility = View.GONE
        palco.addView(pl.tela, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (iniciado) pl.iniciar()
        return pl
    }
    private fun trocarConta(ns: String, n: Int) { prefContas.edit().putInt("atual-$ns", n).apply(); mostrar(ns) }
    /** Faz o mesmo em todas as contas da plataforma (boost escolhido, pegar em todas, pegar sozinho). */
    fun boostEmTodas(ns: String, f: (Plataforma) -> Unit) = plataformas.filter { it.ns == ns }.forEach(f)
    fun prontosEmTodas(ns: String, alvo: String) = plataformas.filter { it.ns == ns }.sumOf { it.prontos(alvo) }
    /** Fim de cada bônus (xp, capture, lure) da plataforma, lido do jogo na conta principal aberta. */
    /**
     * Fim de cada bônus (tipo -> ms) na conta do PokeIdle vinculada a esta conta da Twitch/Kick, ou null sem leitura do jogo.
     * 21/12/2026 (relatório do gaprieo): antes todas as contas da Twitch/Kick do app usavam o bônus da conta principal do jogo, e
     * uma leitura vazia (página do jogo recarregando) virava "bônus acabou" e comprava. Agora lê todas as contas abertas, usa a
     * que o jogo mostra vinculada a este login e, sem leitura, não compra às cegas.
     */
    fun fimBonus(ns: String, login: String?, cb: (Map<String, Long>?) -> Unit) {
        val ws = contas.map { it.web }
        if (ws.isEmpty()) { cb(null); return }
        val js = "(function(){try{var m=window.__idleterinoMercado;var c=m&&m.canais?m.canais():null;var x=c&&c['" + ns + "'];" +
            // 22/12/2026: vale a CONEXÃO do jogo viva, não a hora da última mudança (o jogo só manda a Twitch/Kick quando algo muda:
            // com 10 min parado, a leitura "vencia" e o celular deixava de comprar). Os fins vêm na hora do servidor: soma o desvio.
            "if(!x||!x.bonus||x.vivo===false)return '';var b=x.bonus,d=Math.abs(+x.desvio||0)<21600000?(+x.desvio||0):0;var f=function(v){return +v>0?+v+d:0};" +
            "return JSON.stringify({xp:f(b.xp),capture:f(b.captura),lure:f(b.shiny),login:x.login||''})}catch(e){return ''}})()"
        val lidas = arrayOfNulls<JSONObject>(ws.size)
        var faltam = ws.size
        var pronto = false
        val norm = { s: String? -> (s ?: "").lowercase().replace(Regex("[^a-z0-9]"), "") }
        fun decidir() {
            if (pronto) return
            pronto = true
            val ok = lidas.filterNotNull()
            if (ok.isEmpty()) { cb(null); return }
            val eu = norm(login)
            val minhas = if (ok.any { it.optString("login").isNotBlank() }) { if (eu.isEmpty()) emptyList() else ok.filter { norm(it.optString("login")) == eu } }
                else listOfNotNull(lidas[0]) // jogo sem o login vinculado (versão antiga): a conta principal, como antes
            if (minhas.isEmpty()) { cb(null); return }
            cb(listOf("xp", "capture", "lure").associateWith { k -> minhas.maxOf { it.optLong(k, 0L) } })
        }
        ws.forEachIndexed { i, w ->
            w.evaluateJavascript(js) { r ->
                lidas[i] = try { (org.json.JSONTokener(r ?: "\"\"").nextValue() as? String)?.takeIf { it.isNotBlank() }?.let { JSONObject(it) } } catch (_: Exception) { null }
                if (--faltam == 0) decidir()
            }
        }
        Handler(mainLooper).postDelayed({ decidir() }, 5_000) // uma conta travada não segura a resposta
    }

    /** Abas "Conta 1 · Conta 2 · + Conta" no topo da Twitch/Kick, com o status de cada uma. */
    fun barraContas(ns: String): View {
        val rolar = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val linha = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(8)) }
        val cor = Color.parseColor(if (ns == "twitch") "#A970FF" else "#53FC18")
        fun chip(t: String, on: Boolean, f: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 12f; setTextColor(Color.WHITE); setPadding(dp(12), dp(4), dp(12), dp(4)); minHeight = 0; minimumHeight = 0
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Color.parseColor(if (on) "#2A2445" else "#17132A")); cornerRadius = dp(10).toFloat(); setStroke(dp(1), if (on) cor else Color.parseColor("#2A2445")) }
            setOnClickListener { f() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) }
        }
        for (pl in plataformas.filter { it.ns == ns }.sortedBy { it.conta }) {
            val nome = pl.nomeConta()?.let { " · $it" } ?: ""
            linha.addView(chip("Conta ${pl.conta}$nome\n${pl.resumo()}", pl.conta == contaAtual(ns)) { trocarConta(ns, pl.conta) })
        }
        val q = qtdContas(ns)
        if (q < 4) linha.addView(chip("+ Conta", false) {
            prefContas.edit().putInt("qtd-$ns", q + 1).apply()
            criarConta(ns, q + 1)
            trocarConta(ns, q + 1)
        })
        if (q > 1 && contaAtual(ns) == q) linha.addView(chip("Remover conta $q", false) {
            AlertDialog.Builder(this).setMessage("Remover a conta $q? As lives dela param. O login fica guardado: adicionando de novo, ela volta conectada.")
                .setPositiveButton("Remover") { _, _ ->
                    plataformas.firstOrNull { it.ns == ns && it.conta == q }?.let { it.parar(true); palco.removeView(it.tela); plataformas.remove(it) }
                    prefContas.edit().putInt("qtd-$ns", q - 1).putInt("atual-$ns", q - 1).apply()
                    mostrar(ns)
                }.setNegativeButton("Cancelar", null).show()
        })
        rolar.addView(linha)
        return rolar
    }

    private fun montarContas() {
        laco.removeCallbacksAndMessages(null); falhas.clear(); laco.postDelayed(eloCiclo, 5_000L)
        // Com licença guardada, o Trader abre junto (segue comprando/avisando sem a pessoa abrir a aba).
        if (trader == null && Trader.temLicenca(this)) laco.postDelayed({ garantirTrader() }, 8_000L)
        for (c in contas) { c.script?.remove(); (c.web.parent as? ViewGroup)?.removeView(c.web); c.web.destroy() }
        contas.clear(); area.removeAllViews(); gradeAlts.removeAllViews(); ampliada = null
        val nicks = Contas.ordem(this)
        if (!multiPerfil || nicks.isEmpty()) {
            // Uma conta por vez (celular sem perfis no navegador interno, ou ainda sem contas guardadas).
            val w = criarWeb(null, nicks.firstOrNull(), false)
            contas.add(Conta(nicks.firstOrNull() ?: "", w, false))
            area.addView(w)
            if (!multiPerfil && nicks.size > 1) Toast.makeText(this, "Atualize o \"Android System WebView\" na Play Store para usar as contas juntas.", Toast.LENGTH_LONG).show()
        } else {
            nicks.forEachIndexed { i, nick ->
                val alt = i > 0
                val w = criarWeb("conta-${nick.lowercase()}", nick, alt)
                val c = Conta(nick, w, alt)
                contas.add(c)
                if (!alt) area.addView(w) else gradeAlts.addView(celulaAlt(c), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            if (nicks.size > 1) area.addView(gradeAlts)
        }
        tabAlts.visibility = if (contas.size > 1) View.VISIBLE else View.GONE
        mostrar(if (contas.size > 1 || aba != "alts") aba else "principal")
        // A principal abre na hora; as ALTs logo depois, uma a cada 1,5 s (não pede tudo de uma vez).
        contas.forEachIndexed { i, c -> laco.postDelayed({ if (contas.contains(c)) c.web.loadUrl(jogo) }, i * 1500L) }
        acordarTela() // o removeCallbacks lá em cima também tirou o "escurecer em 1 min"
    }

    // ---------------- "Manter a tela ligada" (17/11/2026: "o celular desliga a tela e para de farmar") ----------------
    private var telaLigada: Boolean
        get() = getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("telaLigada", false)
        set(v) { getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("telaLigada", v).apply() }
    private val escurecer = object : Runnable {
        override fun run() {
            if (!telaLigada) return
            if (escuro.visibility != View.VISIBLE) {
                escuro.visibility = View.VISIBLE
                window.attributes = window.attributes.apply { screenBrightness = 0.01f }
            }
            // O texto muda de lugar a cada minuto (tela preta parada por horas pode marcar a tela).
            escuro.translationY = ((Math.random() - .5) * escuro.height * .7).toFloat()
            laco.postDelayed(this, 60_000L)
        }
    }
    private fun acordarTela() {
        laco.removeCallbacks(escurecer)
        if (escuro.visibility == View.VISIBLE) {
            escuro.visibility = View.GONE
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
        if (telaLigada) { window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); laco.postDelayed(escurecer, 60_000L) }
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // Com a tela preta, o toque só acorda (não clica no jogo sem querer).
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) engolirToque = escuro.visibility == View.VISIBLE
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN || ev.actionMasked == android.view.MotionEvent.ACTION_UP) acordarTela()
        if (engolirToque) { if (ev.actionMasked == android.view.MotionEvent.ACTION_UP || ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) engolirToque = false; return true }
        return super.dispatchTouchEvent(ev)
    }

    /** Cada ALT: uma faixa com o nick e "Ampliar", e o jogo embaixo. */
    private fun celulaAlt(c: Conta): View {
        val cel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topo = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.parseColor("#1C1733")); setPadding(dp(10), 0, 0, 0) }
        topo.addView(TextView(this).apply { text = c.nick; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; textSize = 13f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val amp = Button(this).apply { text = "Ampliar"; isAllCaps = false; textSize = 12f; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT) }
        amp.setOnClickListener { alternarAmpliar(c, amp) }
        topo.addView(amp, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)))
        cel.addView(topo)
        cel.addView(c.web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        c.celula = cel
        return cel
    }
    private fun alternarAmpliar(c: Conta, b: Button) {
        ampliada = if (ampliada == c) null else c
        for (o in contas) if (o.alt) o.celula?.visibility = if (ampliada == null || ampliada == o) View.VISIBLE else View.GONE
        b.text = if (ampliada == c) "Ver as 3" else "Ampliar"
    }

    private fun mostrar(qual: String) {
        aba = qual
        val noTrader = qual == "trader"
        val jogoNaTela = qual == "principal" || qual == "alts"
        // No Trader, a conta principal segue "na tela" (por baixo): é nela que o Trader compra, e assim ela não fica lenta.
        area.visibility = if (jogoNaTela || noTrader) View.VISIBLE else View.INVISIBLE
        contas.firstOrNull()?.web?.visibility = if (qual == "principal" || noTrader) View.VISIBLE else View.GONE
        gradeAlts.visibility = if (qual == "alts") View.VISIBLE else View.GONE
        if (noTrader) garantirTrader().web.apply { visibility = View.VISIBLE; bringToFront() } else trader?.web?.visibility = View.GONE
        tabTrader.alpha = if (noTrader) 1f else .55f
        for (p in plataformas) { val on = qual == p.ns && p.conta == contaAtual(p.ns); p.tela.visibility = if (on) View.VISIBLE else View.GONE; if (on) p.aoVoltarParaATela() }
        tabPrincipal.alpha = if (qual == "principal") 1f else .55f
        tabAlts.alpha = if (qual == "alts") 1f else .55f
        tabTwitch.alpha = if (qual == "twitch") 1f else .55f
        tabKick.alpha = if (qual == "kick") 1f else .55f
    }

    // ---------------- 📈 Trader ----------------
    private fun garantirTrader(): Trader {
        trader?.let { return it }
        val t = Trader(this) { contas.firstOrNull()?.web }
        t.web.visibility = if (aba == "trader") View.VISIBLE else View.GONE
        palco.addView(t.web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        trader = t
        return t
    }
    /** O navegador do Trader caiu (falta de memória): abre de novo. */
    fun recriarTrader() { trader?.destruir(); trader = null; if (aba == "trader" || Trader.temLicenca(this)) garantirTrader() }
    fun irParaPrincipal() { if (aba != "principal") mostrar("principal") }

    // ---------------- cada conta: um navegador interno fechado, com o perfil dela ----------------
    @SuppressLint("SetJavaScriptEnabled")
    private fun criarWeb(perfil: String?, nick: String?, alt: Boolean): WebView {
        val web = WebView(this)
        // TELA APAGADA (17/11/2026, "quando o celular desliga a tela ele para de farmar"): por padrão o Android rebaixa o
        // processo do navegador interno quando ele some da tela, e o sistema congela/mata esse processo — o jogo cai.
        // Prioridade IMPORTANTE e sem abrir mão dela fora da tela: ele segue com a mesma prioridade do app (serviço em
        // primeiro plano).
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        if (perfil != null) { ProfileStore.getInstance().getOrCreateProfile(perfil); WebViewCompat.setProfile(web, perfil) }
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setGeolocationEnabled(false)
        s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) WebSettingsCompat.setSafeBrowsingEnabled(s, true)
        s.userAgentString = s.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+ "), "")
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.setDownloadListener { _, _, _, _, _ -> }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) { callback.invoke(origin, false, false) }
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean { cb.onReceiveValue(null); return true }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (u.scheme != "https") return true
                if (dentroDoApp(u.host ?: "")) return false
                abrirFora(u.toString()); return true
            }
            override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
                if (req.isForMainFrame) tentarDeNovo(view)
            }
            // O navegador interno caiu (falta de memória): em vez de o app fechar, abre as contas de novo.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (!reconstruindo) { reconstruindo = true; laco.postDelayed({ reconstruindo = false; montarContas() }, 1500) }
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                val noJogo = Uri.parse(url).host?.let { it == "pokeidle.io" || it.endsWith(".pokeidle.io") } == true
                // Negativo = tentando de novo; se chegou aqui sem erro (o erro vem antes), carregou: zera as tentativas.
                if (noJogo && (falhas[view] ?: 0) < 0) falhas.remove(view)
                if (noJogo && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    Contas.pendente(this@MainActivity)?.let { ses -> Contas.aplicada(this@MainActivity); view.evaluateJavascript("localStorage.setItem('sessao', ${JSONObject.quote(ses)});", null); view.reload(); return }
                    view.evaluateJavascript(lerAsset("nucleo.js"), null); view.evaluateJavascript(lerAsset("painel.js"), null)
                }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // 1) o login desta conta (só se o perfil está sem login ou com outra conta); 2) ALT no modo ULTRA (leve).
            val ses = if (perfil != null && nick != null) Contas.sessaoDe(this, nick) else Contas.pendente(this)?.also { Contas.aplicada(this) }
            val partes = StringBuilder("try{")
            if (ses != null) partes.append("var s=${JSONObject.quote(ses)};var a=localStorage.getItem('sessao');var n=JSON.parse(s).nick;var an=null;try{an=a?JSON.parse(a).nick:null}catch(e){}if(!a||an!==n)localStorage.setItem('sessao',s);")
            if (alt) partes.append("localStorage.setItem('cfg-ultra','1');localStorage.setItem('cfg-economia','0');localStorage.setItem('cfg-otimizado','0');")
            partes.append("}catch(e){}")
            WebViewCompat.addDocumentStartJavaScript(web, partes.toString(), ORIGEM)
            // ✨ 15/12/2026 (PC 0.3.93, medido): os enfeites do jogo que piscam sem parar (botão de afiliado, números da economia,
            // selos) faziam a tela inteira redesenhar ~110 vezes por segundo — no PC, metade da CPU do app. No celular vale para
            // TODAS as contas (bateria): só as animações em loop infinito param; o jogo segue atualizando normal.
            WebViewCompat.addDocumentStartJavaScript(web, "setInterval(function(){try{if(document.hidden||!document.getAnimations)return;document.getAnimations().forEach(function(an){try{var t=an.effect&&an.effect.getTiming();if(t&&t.iterations===Infinity&&an.playState==='running')an.pause()}catch(e){}})}catch(e){}},1000);", ORIGEM)
            WebViewCompat.addDocumentStartJavaScript(web, lerAsset("nucleo.js"), ORIGEM)
            WebViewCompat.addDocumentStartJavaScript(web, lerAsset("painel.js"), ORIGEM)
        }
        ligarPonte(web, nick ?: "")
        return web
    }

    private fun tentarDeNovo(web: WebView) {
        val n = kotlin.math.abs(falhas[web] ?: 0) + 1
        falhas[web] = n
        val espera = minOf(60_000L, 5_000L * (1L shl minOf(n - 1, 4)))
        laco.postDelayed({ if (contas.any { it.web == web }) { falhas[web] = -n; web.loadUrl(jogo) } }, espera)
    }
    private fun vigiarRede() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                laco.post { for ((w, n) in falhas.toMap()) if (n > 0 && contas.any { it.web == w }) { falhas[w] = -n; w.loadUrl(jogo) } }
            }
        }
        try { cm.registerDefaultNetworkCallback(cb); redeCb = cb } catch (_: Exception) {}
    }

    private fun dentroDoApp(h: String) = h == "pokeidle.io" || h.endsWith(".pokeidle.io") ||
        h == "accounts.google.com" || h.endsWith(".googleusercontent.com") || h == "www.gstatic.com" || h == "discord.com"

    private fun lerAsset(nome: String) = assets.open(nome).bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun abrirFora(url: String) {
        if (!url.startsWith("https://")) return
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)) } catch (_: Exception) {}
    }

    // ---------------- ponte com o painel de cada conta: só https://pokeidle.io, só no quadro principal ----------------
    private fun ligarPonte(web: WebView, nickDaView: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(web, "IdleterinoApp", ORIGEM) { _: WebView, msg: WebMessageCompat, origem: Uri, principal: Boolean, resposta: JavaScriptReplyProxy ->
            if (!principal || origem.host != "pokeidle.io") return@addWebMessageListener
            val dado = msg.data ?: return@addWebMessageListener
            // Resposta do jogo a um pedido do Trader: só vale da conta principal.
            if (dado.startsWith("TR:")) { if (contas.firstOrNull()?.web == web) trader?.resultado(dado); return@addWebMessageListener }
            val j = try { JSONObject(dado) } catch (_: Exception) { return@addWebMessageListener }
            val d = j.optJSONObject("dados") ?: JSONObject()
            val valor: Any? = when (j.optString("acao")) {
                "versao" -> packageManager.getPackageInfo(packageName, 0).versionName
                "aviso" -> { val quem = nickDaView.takeIf { it.isNotBlank() && contas.size > 1 }?.let { "$it · " } ?: ""; Avisos.mostrar(this, (quem + d.optString("titulo")).take(80), d.optString("texto").take(300)); true }
                "farmLigado" -> telaDesligada
                "farm" -> { telaDesligada = d.optBoolean("ligar"); FarmService.ligar(this, telaDesligada); if (telaDesligada) pedirSemEconomiaDeBateria(); true }
                "telaLigada" -> telaLigada
                "setTelaLigada" -> { telaLigada = d.optBoolean("ligar"); acordarTela(); true }
                "colarCodigo" -> { colarCodigoDoPc(); true }
                "atualizacao" -> Atualizacao.estado()
                "atualizarAgora" -> { Atualizacao.instalar(this); true }
                "atualizarNavegador" -> { Atualizacao.baixarPeloNavegador(this); true }
                "copiar" -> { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Idleterino", d.optString("texto").take(500))); true }
                "abrir" -> { abrirFora(d.optString("url")); true }
                "verificarAtualizacao" -> { Atualizacao.verificar(this, true); true }
                "lembrarSessao" -> { Contas.guardar(this, d.optString("sessao")); true }
                "contas" -> Contas.listaParaPainel(this)
                "trocarConta" -> { Contas.marcarAtiva(this, d.optString("nick")); if (!multiPerfil) Contas.usar(this, d.optString("nick")); montarContas(); true }
                "removerConta" -> { Contas.remover(this, d.optString("nick")); true }
                "novaConta" -> { web.evaluateJavascript("localStorage.removeItem('sessao');", null); web.loadUrl(jogo); true }
                "multi" -> multiPerfil
                "souPrincipal" -> contas.firstOrNull()?.web == web
                else -> null
            }
            resposta.postMessage(JSONObject().put("id", j.optInt("id")).put("valor", valor ?: JSONObject.NULL).toString())
        }
    }

    // ---------------- "Levar para o celular": o QR do PC chega aqui ----------------
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Atualizacao.ACAO) { Atualizacao.resultado(this, intent); return }
        if (abrirAbaSeVeio(intent)) return
        importarSeVeio(intent)
    }

    private fun importarSeVeio(i: Intent?) {
        val d = i?.getStringExtra("d") ?: return
        i.removeExtra("d")
        if (!Contas.pacoteValido(d)) { aviso("Este link não é um QR válido do Idleterino. Gere outro no PC."); return }
        pedirPin(d)
    }

    // QR que não abre no celular (rede de casa que separa os aparelhos, firewall do PC…): o PC mostra o CÓDIGO (o mesmo
    // pacote criptografado, que só abre com o PIN). A pessoa copia (câmera › copiar texto, ou manda para si mesma) e toca
    // em "Colar o código do PC". Quem lê a área de transferência é o APP, não a página: o pacote nunca passa pelo jogo.
    private fun colarCodigoDoPc() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = try { cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() } catch (_: Exception) { null } ?: ""
        val d = Regex("c2\\.[A-Za-z0-9_-]{40,}").find(txt)?.value
        if (d == null || !Contas.pacoteValido(d)) {
            aviso("Não achei o código do PC na área de transferência.\n\nNo PC: Levar para o celular › Gerar › \"Não abriu no celular?\" › copie o código (ou leia o QR do código com a câmera e toque em \"Copiar texto\"). Depois volte aqui e toque em \"Colar o código do PC\".")
            return
        }
        pedirPin(d)
    }

    private fun pedirPin(d: String) {
        val campo = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "PIN de 8 números" }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Trazer as contas do PC")
            .setMessage("Digite o PIN de 8 números que aparece na tela do PC. Só faça isso com o SEU PC, na sua frente.")
            .setView(campo)
            .setPositiveButton("Entrar") { _, _ ->
                val pin = campo.text.toString().filter { it.isDigit() }
                thread {
                    try {
                        val nicks = Contas.abrirPacote(this, d, pin).mapNotNull { Contas.guardar(this, it) }
                        runOnUiThread {
                            if (nicks.isEmpty()) { aviso("Nenhuma conta veio no QR."); return@runOnUiThread }
                            if (Contas.ativa(this) == null || Contas.ordem(this).none { it.equals(Contas.ativa(this), true) }) Contas.marcarAtiva(this, nicks.first())
                            if (!multiPerfil) Contas.usar(this, Contas.ativa(this) ?: nicks.first())
                            Toast.makeText(this, "${nicks.size} conta(s) trazidas: ${nicks.joinToString(", ")}", Toast.LENGTH_LONG).show()
                            montarContas()
                        }
                    } catch (e: Exception) { runOnUiThread { aviso(e.message ?: "Não deu para abrir o QR.") } }
                }
            }
            .setNegativeButton("Cancelar", null)
            .create()
        dlg.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        dlg.show()
    }

    private fun aviso(t: String) { AlertDialog.Builder(this).setMessage(t).setPositiveButton("Ok", null).show() }

    private fun pedirPermissaoDeAviso() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** "Tela desligada" = o modo farm de antes (segura o processador com a tela apagada). */
    private var telaDesligada: Boolean
        // Ligado de fábrica desde a 0.3.13: o app existe para farmar, e muita gente não achava a opção e perdia o farm
        // ao apagar a tela. Quem desligou na mão continua desligado (a escolha fica salva).
        get() = getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("telaDesligada", true)
        set(v) { getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("telaDesligada", v).apply() }

    override fun onStart() {
        super.onStart()
        // Enquanto o app estiver aberto (mesmo indo para outro app), tudo segue farmando: o serviço com a notificação fixa
        // impede o Android de congelar o app. Fechar o app (tirar dos recentes) para tudo.
        FarmService.ligar(this, telaDesligada)
    }

    override fun onPause() {
        super.onPause()
        // Não pausa nada: o jogo, as ALTs e as lives seguem rodando quando a pessoa troca de app.
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        contas.forEach { it.web.onResume() }
        acordarTela()
        Atualizacao.aoVoltar(this)
        // Uma vez só: sem liberar a economia de bateria, vários celulares (Xiaomi, Samsung, Motorola) matam o jogo no bolso.
        val pref = getSharedPreferences("app", Context.MODE_PRIVATE)
        if (telaDesligada && !pref.getBoolean("pediuBateria", false)) { pref.edit().putBoolean("pediuBateria", true).apply(); pedirSemEconomiaDeBateria() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        plataformas.firstOrNull { it.ns == aba && it.conta == contaAtual(aba) }?.let { if (!it.voltar()) mostrar("principal"); return }
        if (aba == "trader") { mostrar("principal"); return }
        val atual = if (aba == "alts") (ampliada ?: contas.getOrNull(1)) else contas.firstOrNull()
        when {
            aba == "alts" && ampliada != null -> { val c = ampliada!!; alternarAmpliar(c, (c.celula as? ViewGroup)?.let { ((it.getChildAt(0) as ViewGroup).getChildAt(1) as Button) } ?: return) }
            atual != null && atual.web.canGoBack() -> atual.web.goBack()
            aba == "alts" -> mostrar("principal")
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        if (isFinishing) FarmService.desligar(this)
        laco.removeCallbacksAndMessages(null)
        redeCb?.let { try { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        plataformas.forEach { it.parar(!FarmService.ligado) }
        if (!FarmService.ligado) { contas.forEach { it.web.destroy() }; trader?.destruir() }
        super.onDestroy()
    }

    /** Sem isso, vários celulares "dormem" o app com a tela desligada mesmo com o serviço. */
    private fun pedirSemEconomiaDeBateria() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        AlertDialog.Builder(this)
            .setTitle("Deixar o Idleterino rodar com a tela desligada")
            .setMessage("Para o jogo não desconectar no bolso, permita que o Idleterino ignore a economia de bateria.")
            .setPositiveButton("Permitir") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
            }
            .setNegativeButton("Agora não", null)
            .show()
    }
}
