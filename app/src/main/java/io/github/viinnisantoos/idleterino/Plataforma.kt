package io.github.viinnisantoos.idleterino

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Twitch e Kick no celular — o mesmo jeito do PC (Twitchterino/Kickterino dentro do Idleterino):
 *  · login da pessoa num navegador interno com PERFIL PRÓPRIO (o da Twitch não enxerga o do jogo nem o da Kick);
 *  · uma página "vazia" (robots.txt) do próprio site lê canais e pontos, como o site faz;
 *  · até 2 lives oficiais tocando escondidas, SEM SOM e na menor qualidade (160p) — é isso que conta como "assistindo";
 *  · até 4 contas por plataforma (03/12/2026, pedido do dono): cada uma com o perfil e os ajustes dela, todas farmando;
 *  · "Pegar boosts": resgata o pacote escolhido em todos os canais com pontos (botão ou sozinho), clicando na loja oficial;
 *  · o baú de bônus da Twitch o app pega sozinho (igual ao PC; não gasta pontos), dá para desligar;
 *  · por padrão só no Wi-Fi, para não gastar o plano de dados.
 */
class Plataforma(private val a: MainActivity, val ns: String, private val fundo: FrameLayout, val conta: Int = 1) {
    /** "twitch", "twitch2"…: o perfil e os ajustes de cada conta. A conta 1 é a de sempre. */
    val chave = if (conta > 1) "$ns$conta" else ns
    val twitch = ns == "twitch"
    val nome = if (twitch) "Twitch" else "Kick"
    private val base = if (twitch) "https://www.twitch.tv" else "https://kick.com"
    private val dominio = if (twitch) "twitch.tv" else "kick.com"
    private val leve = "$base/robots.txt"
    private val cor = Color.parseColor(if (twitch) "#A970FF" else "#53FC18")
    private val perfil: String? = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) "plat-$chave" else null
    private val prefs = a.getSharedPreferences("plat-$chave", Context.MODE_PRIVATE)
    private val laco = Handler(Looper.getMainLooper())
    private val MAX = 2

    private val padrao = if (twitch) listOf(
        "clovaobengala", "dersin2k", "mecmeno", "guaxilol1", "denissnidertv", "faturetosl", "patopapao", "axtlol",
        "matta", "rodil", "biscoitao", "cogu", "tftoddy", "luccatv", "techzz", "revolta", "yetz",
    ) else listOf(
        "yetz", "biscoitao", "surskity", "tftoddy", "techzz", "clovaobengalalol", "axt", "yulla", "faturetosl",
        "cogu", "rodil", "patopapao2", "matta", "luccatv", "guaxilol1", "dersin2k", "mecmeno",
    )
    private val parceiros = "https://viinnisantoos.github.io/${if (twitch) "twitchterino" else "kickterino"}/parceiros.json"
    private val slugOk = if (twitch) Regex("^[a-z0-9_]{2,25}$") else Regex("^[a-z0-9_-]{2,30}$")

    private class Estado {
        var nome = ""; var live = false; var viewers = 0; var pontos: Long? = null; var ganho = 0L
        var bau = false; var erro: String? = null; var desde = 0L; var vistoEm = 0L; var ultimoGanho = 0L
        // A conta é sub do canal: rende mais pontos (Twitch: até 2×; Kick: o dobro) — entra na frente, igual ao PC.
        var sub = false
        // Recompensas do PokeIdle na loja do canal (só a Twitch manda): tipo, horas, preço e o título exato.
        var recompensas: List<Recompensa> = emptyList()
    }
    class Recompensa(val tipo: String, val horas: Int, val custo: Long, val titulo: String)
    private val estado = HashMap<String, Estado>()
    private fun est(s: String) = estado.getOrPut(s) { Estado() }
    private val vigias = LinkedHashMap<String, WebView>()
    private var usuario: String? = null
    private var logado = false
    private var api: WebView? = null
    private var apiPronto = false
    private val pendentes = HashMap<Int, (Int, String) -> Unit>()
    private var seq = 0
    private var lendo = false
    private var lendoDesde = 0L
    private var ultimaLeitura = 0L // fim da última leitura completa (ms)
    private var bauAvisadoEm = 0L

    val tela = FrameLayout(a)
    private val lista = LinearLayout(a)
    private val rolagem = ScrollView(a)
    private val siteBox = LinearLayout(a)
    private val siteTitulo = TextView(a)
    private var site: WebView? = null

    // ---------------- ajustes guardados ----------------
    private fun canais(): MutableList<String> {
        val s = prefs.getString("canais", null) ?: return padrao.toMutableList()
        return try { val j = JSONArray(s); MutableList(j.length()) { j.getString(it) } } catch (_: Exception) { padrao.toMutableList() }
    }
    private fun gravarCanais(l: List<String>) { prefs.edit().putString("canais", JSONArray(l.distinct()).toString()).apply() }
    private var ligado: Boolean
        get() = prefs.getBoolean("ligado", true)
        set(v) { prefs.edit().putBoolean("ligado", v).apply() }
    private var autoBau: Boolean
        get() = prefs.getBoolean("autoBau", true)
        set(v) { prefs.edit().putBoolean("autoBau", v).apply() }
    private fun bausHoje() = if (prefs.getString("diaBau", "") == hoje()) prefs.getInt("baus", 0) else 0
    private var soWifi: Boolean
        get() = prefs.getBoolean("soWifi", true)
        set(v) { prefs.edit().putBoolean("soWifi", v).apply() }
    private fun hoje() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    private fun ganhoHoje() = if (prefs.getString("dia", "") == hoje()) prefs.getLong("hoje", 0) else 0L
    private fun somarHoje(n: Long) { val d = hoje(); prefs.edit().putString("dia", d).putLong("hoje", ganhoHoje() + n).apply() }
    private fun medido() = try { a.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false } catch (_: Exception) { false }

    // ---------------- ciclo ----------------
    fun iniciar() {
        montarTela()
        // Conta extra sem login não abre a página leitora (economiza memória): ela nasce quando a conta entra.
        if (conta == 1 || cookieDeLogin() != null) criarApi()
        buscarParceiros()
        laco.postDelayed(ciclo, 90_000L)
    }
    private val ciclo = object : Runnable { override fun run() { ler(); laco.postDelayed(this, 90_000L) } }

    /** tudo = false (modo farm ligado e o app fechando): as lives seguem tocando. */
    fun parar(tudo: Boolean) {
        laco.removeCallbacksAndMessages(null)
        if (!tudo) return
        vigias.values.forEach { destruir(it) }; vigias.clear()
        bauWeb?.let { destruir(it) }; bauWeb = null; filaBau.clear(); bauOcupado = null
        api?.let { destruir(it) }; api = null
        site?.let { destruir(it) }; site = null
    }

    /** Farmando aqui agora (o PC, avisado pelo Wi-Fi, para a dele). */
    fun farmandoAqui() = ligado && logado && !(soWifi && medido())

    fun aoVoltarParaATela() { if (siteBox.visibility != View.VISIBLE) desenhar() }

    // ---------------- navegador interno da plataforma ----------------
    private fun cookies(): CookieManager = if (perfil != null) ProfileStore.getInstance().getOrCreateProfile(perfil).cookieManager else CookieManager.getInstance()
    private fun cookie(n: String): String? = try {
        cookies().getCookie(base)?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("$n=") }?.substringAfter("=")?.let { Uri.decode(it) }?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }
    private fun cookieDeLogin() = cookie(if (twitch) "auth-token" else "session_token")

    private val confiaveis = if (twitch) listOf("twitch.tv", "apple.com", "facebook.com", "amazon.com", "google.com", "accounts.youtube.com", "gstatic.com", "x.com", "twitter.com")
        else listOf("kick.com", "google.com", "accounts.youtube.com", "apple.com", "discord.com", "gstatic.com", "x.com", "twitter.com")
    private fun confiavel(h: String) = confiaveis.any { h == it || h.endsWith(".$it") } || Regex("^accounts\\.google\\.(com?\\.)?[a-z]{2}$").matches(h)

    @SuppressLint("SetJavaScriptEnabled")
    private fun novaWeb(): WebView {
        val w = WebView(a)
        // Com a tela apagada o Android não congela o navegador interno (senão a live para de contar).
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        if (perfil != null) { ProfileStore.getInstance().getOrCreateProfile(perfil); WebViewCompat.setProfile(w, perfil) }
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setGeolocationEnabled(false)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) WebSettingsCompat.setSafeBrowsingEnabled(s, true)
        s.userAgentString = s.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+ "), "")
        cookies().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
        w.setDownloadListener { _, _, _, _, _ -> }
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) { callback.invoke(origin, false, false) }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean { cb.onReceiveValue(null); return true }
        }
        return w
    }
    private fun destruir(w: WebView) {
        (w.parent as? ViewGroup)?.removeView(w)
        try { w.stopLoading(); w.loadUrl("about:blank"); w.destroy() } catch (_: Exception) {}
    }

    // ---------------- leitura (de dentro do próprio site, como o site faz) ----------------
    private fun criarApi() {
        val w = novaWeb()
        w.settings.blockNetworkImage = true
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !r.url.toString().startsWith(base)
            override fun onPageFinished(v: WebView, url: String) {
                val pronto = url.startsWith(base)
                if (pronto && !apiPronto) { apiPronto = true; laco.postDelayed({ ler() }, 1500) }
                apiPronto = pronto
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) { apiPronto = false; laco.postDelayed({ if (api == v) v.loadUrl(leve) }, 30_000) }
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                laco.post { if (api == v) { destruir(v); api = null; apiPronto = false; criarApi() } }
                return true
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(w, "IdleterinoPlat", setOf(base)) { _, msg, origem, principal, _ ->
                if (!principal || "${origem.scheme}://${origem.host}" != base) return@addWebMessageListener
                val j = try { JSONObject(msg.data ?: return@addWebMessageListener) } catch (_: Exception) { return@addWebMessageListener }
                pendentes.remove(j.optInt("id"))?.invoke(j.optInt("status"), j.optString("texto"))
            }
        }
        fundo.addView(w, FrameLayout.LayoutParams(dp(8), dp(8)))
        api = w
        w.loadUrl(leve)
    }

    /** Roda `js` (que preenche s = status e t = texto) na página do site e devolve o resultado. */
    private fun buscar(js: String, cb: (Int, String) -> Unit) {
        val w = api
        if (w == null || !apiPronto) { cb(0, ""); return }
        val id = ++seq
        pendentes[id] = cb
        laco.postDelayed({ pendentes.remove(id)?.invoke(0, "") }, 20_000)
        w.evaluateJavascript("(async()=>{let s=0,t='';try{$js}catch(e){}try{IdleterinoPlat.postMessage(JSON.stringify({id:$id,status:s,texto:t}))}catch(e){}})()", null)
    }

    private fun ler() {
        // 19/12/2026: uma leitura que nunca terminou (página leitora presa) não pode travar a compra automática para sempre.
        if (lendo && System.currentTimeMillis() - lendoDesde > 3 * 60_000L) lendo = false
        if (lendo || !apiPronto) return
        lendo = true
        lendoDesde = System.currentTimeMillis()
        logado = cookieDeLogin() != null
        val fim = {
            lendo = false; ultimaLeitura = System.currentTimeMillis(); organizar()
            if (twitch && logado && autoBau) canais().filter { est(it).bau }.forEach { enfileirarBau(it) } else avisarBau()
            if (logado) autoTick()
            desenhar()
        }
        if (twitch) lerTwitch(fim) else lerKick(fim)
    }

    private val CAMPOS = "login displayName stream{ viewersCount } self{ subscriptionBenefit{ tier } } channel{ self{ communityPoints{ balance availableClaim{ id } } } communityPointsSettings{ customRewards{ title cost isEnabled isPaused isInStock } } }"
    private fun lerTwitch(fim: () -> Unit) {
        val token = cookie("auth-token"); val dev = cookie("unique_id")
        val partes = canais().filter { slugOk.matches(it) }.chunked(10)
        if (partes.isEmpty()) { fim(); return }
        var faltam = partes.size
        partes.forEachIndexed { i, parte ->
            val q = "query{ ${if (i == 0) "currentUser{ login displayName }" else ""} " + parte.mapIndexed { j, s -> "c$j: user(login: \"$s\"){ $CAMPOS }" }.joinToString(" ") + " }"
            val corpo = JSONObject().put("query", q).toString()
            val js = "const h={'Client-Id':'kimne78kx3ncx6brgo4mv6wki5h1ko','Content-Type':'text/plain;charset=UTF-8'};" +
                (if (token != null) "h['Authorization']='OAuth '+${JSONObject.quote(token)};" else "") +
                (if (dev != null) "h['X-Device-Id']=${JSONObject.quote(dev)};" else "") +
                "const r=await fetch('https://gql.twitch.tv/gql',{method:'POST',headers:h,body:${JSONObject.quote(corpo)}});s=r.status;t=await r.text();"
            buscar(js) { st, txt ->
                val data = try { JSONObject(txt).optJSONObject("data") } catch (_: Exception) { null }
                if (st == 200 && data != null) {
                    if (i == 0) { val u = data.optJSONObject("currentUser"); usuario = u?.let { it.optString("displayName").ifBlank { it.optString("login") }.ifBlank { null } }; loginTwitch = u?.optString("login")?.ifBlank { null } }
                    parte.forEachIndexed { j, slug -> aplicarTwitch(slug, data.optJSONObject("c$j")) }
                } else parte.forEach { est(it).erro = if (st == 0) "sem resposta" else "Twitch respondeu $st" }
                if (--faltam == 0) fim()
            }
        }
    }
    private fun aplicarTwitch(slug: String, u: JSONObject?) {
        val s = est(slug)
        if (u == null) { s.erro = "canal não encontrado"; s.live = false; return }
        s.erro = null
        s.nome = u.optString("displayName").ifBlank { slug }
        val st = u.optJSONObject("stream")
        s.live = st != null
        s.viewers = st?.optInt("viewersCount") ?: 0
        s.sub = u.optJSONObject("self")?.optJSONObject("subscriptionBenefit") != null
        val cp =u.optJSONObject("channel")?.optJSONObject("self")?.optJSONObject("communityPoints")
        s.bau = cp?.optJSONObject("availableClaim") != null
        val rs = u.optJSONObject("channel")?.optJSONObject("communityPointsSettings")?.optJSONArray("customRewards")
        if (rs != null) s.recompensas = (0 until rs.length()).mapNotNull { i ->
            val r = rs.optJSONObject(i) ?: return@mapNotNull null
            val tit = r.optString("title")
            if (!r.optBoolean("isEnabled") || r.optBoolean("isPaused") || (r.has("isInStock") && !r.isNull("isInStock") && !r.optBoolean("isInStock"))) return@mapNotNull null
            if (!Regex("15\\s*%|pokeidle|b[oô]nus", RegexOption.IGNORE_CASE).containsMatchIn(tit)) return@mapNotNull null
            val tipo = tipoDe(tit) ?: return@mapNotNull null
            Recompensa(tipo, horasDe(tit), r.optLong("cost"), tit)
        }
        if (cp != null && cp.has("balance") && !cp.isNull("balance")) novoSaldo(slug, s, cp.optLong("balance"))
    }

    private fun lerKick(fim: () -> Unit) {
        val token = cookie("session_token")
        val cab = "const h={'Accept':'application/json'};const x=decodeURIComponent((document.cookie.match(/XSRF-TOKEN=([^;]+)/)||[])[1]||'');if(x)h['X-XSRF-TOKEN']=x;" +
            (if (token != null) "h['Authorization']='Bearer '+${JSONObject.quote(token)};" else "")
        val slugs = canais().filter { slugOk.matches(it) }
        fun proximo(i: Int) {
            if (i >= slugs.size) { fim(); return }
            val slug = slugs[i]
            val js = cab + "const r=await fetch('/api/v2/channels/$slug',{headers:h,credentials:'include'});s=r.status;const c=await r.json().catch(()=>null);let p=null;" +
                (if (token != null) "if(c){try{const q=await fetch('/api/v2/channels/$slug/points',{headers:h,credentials:'include'});if(q.status===200)p=await q.json()}catch(e){}}" else "") +
                // Sub do canal (mesma leitura do PC): /me traz "subscription" para quem está logado.
                "let m=null;" + (if (token != null) "if(c){try{const q=await fetch('/api/v2/channels/$slug/me',{headers:h,credentials:'include'});if(q.status===200){const o=await q.json();if(o&&'subscription' in o)m=!!o.subscription}}catch(e){}}" else "") +
                "t=JSON.stringify({c,p,m});"
            buscar(js) { st, txt -> aplicarKick(slug, st, txt); proximo(i + 1) }
        }
        if (token != null && usuario == null) {
            buscar(cab + "const r=await fetch('/api/v1/user',{headers:h,credentials:'include'});s=r.status;t=await r.text();") { st, txt ->
                if (st == 200) usuario = try { JSONObject(txt).optString("username").ifBlank { null } } catch (_: Exception) { null }
                proximo(0)
            }
        } else proximo(0)
    }
    private fun aplicarKick(slug: String, st: Int, txt: String) {
        val s = est(slug)
        val j = try { JSONObject(txt) } catch (_: Exception) { null }
        val c = j?.optJSONObject("c")
        if (st != 200 || c == null) { s.erro = if (st == 0) "sem resposta" else "Kick respondeu $st"; return }
        s.erro = null
        val ls = c.optJSONObject("livestream")
        s.live = ls != null
        s.viewers = ls?.optInt("viewer_count") ?: 0
        s.nome = c.optJSONObject("user")?.optString("username")?.ifBlank { null } ?: slug
        if (j.has("m") && !j.isNull("m")) s.sub = j.optBoolean("m")
        val p = j.optJSONObject("p")
        val d = p?.optJSONObject("data") ?: p
        if (d != null && d.has("points") && !d.isNull("points")) novoSaldo(slug, s, d.optLong("points"))
    }

    private fun novoSaldo(slug: String, s: Estado, p: Long) {
        val ant = s.pontos
        if (ant != null && p > ant) { s.ganho += p - ant; somarHoje(p - ant); if (vigias.containsKey(slug)) s.ultimoGanho = System.currentTimeMillis() }
        if (ant != null && p < ant) s.ganho = 0 // gastou na loja: o "+X" recomeça
        s.pontos = p
    }

    private fun avisarBau() {
        if (!twitch || !logado) return
        val com = canais().filter { est(it).bau }
        if (com.isEmpty() || System.currentTimeMillis() - bauAvisadoEm < 15 * 60_000L) return
        bauAvisadoEm = System.currentTimeMillis()
        val nomes = com.take(3).joinToString(", ") { est(it).nome.ifBlank { it } } + if (com.size > 3) "…" else ""
        Avisos.mostrar(a, "🎁 Baú de bônus na Twitch", "Em $nomes. Abra o Idleterino > Twitch e toque no canal para pegar os pontos extras.")
    }

    // ---------------- baú de bônus da Twitch: abre o chat escondido, clica no baú uma vez e fecha (um por vez) ----------------
    private val filaBau = ArrayDeque<String>()
    private var bauOcupado: String? = null
    private var bauWeb: WebView? = null
    private val tentativaBau = HashMap<String, Long>()
    private val ACHAR_BAU = "(function(){var n=0;var achar=function(){var i=document.querySelector('.claimable-bonus__icon');if(i&&i.closest('button'))return i.closest('button');" +
        "var box=document.querySelector('[data-test-selector=\"community-points-summary\"]');var bs=[].slice.call((box||document).querySelectorAll('button'));" +
        "return bs.find(function(b){return /claim bonus|resgatar b[oô]nus|coletar|claim/i.test(b.getAttribute('aria-label')||'')})};" +
        "var t=setInterval(function(){var b=achar();if(b){clearInterval(t);b.click();IdleterinoBau.postMessage('ok');return}if(++n>80){clearInterval(t);IdleterinoBau.postMessage('nao')}},500)})();"

    private fun enfileirarBau(slug: String) {
        val agora = System.currentTimeMillis()
        if (bauOcupado == slug || slug in filaBau || agora - (tentativaBau[slug] ?: 0L) < 90_000L) return
        filaBau.addLast(slug)
        rodarBau()
    }
    private fun rodarBau() {
        if (bauOcupado != null || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val slug = filaBau.removeFirstOrNull() ?: return
        bauOcupado = slug
        tentativaBau[slug] = System.currentTimeMillis()
        val w = novaWeb()
        // O chat do site de computador (o do celular não tem o mesmo botão do baú).
        val chrome = Regex("Chrome/[\\d.]+").find(w.settings.userAgentString)?.value ?: "Chrome/130.0.0.0"
        w.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        w.settings.useWideViewPort = true
        var rodou = false
        var acabou = false
        fun terminar(ok: Boolean) {
            if (acabou) return
            acabou = true
            val fechar = {
                if (bauWeb == w) bauWeb = null
                destruir(w)
                bauOcupado = null
                if (ok) {
                    val e = est(slug); e.bau = false
                    prefs.edit().putString("diaBau", hoje()).putInt("baus", bausHoje() + 1).apply()
                    android.widget.Toast.makeText(a, "🎁 Baú pego em ${e.nome.ifBlank { slug }}: +50 pts", android.widget.Toast.LENGTH_SHORT).show()
                    desenhar()
                }
                rodarBau()
            }
            // Deixa a Twitch confirmar antes de fechar.
            if (ok) laco.postDelayed(fechar, 3000) else laco.post(fechar)
        }
        WebViewCompat.addWebMessageListener(w, "IdleterinoBau", setOf(base)) { _, msg, _, principal, _ ->
            if (principal) terminar(msg.data == "ok")
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val h = r.url.host ?: return true
                return !(h == dominio || h.endsWith(".$dominio"))
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = interceptar(r)
            override fun onPageFinished(v: WebView, url: String) {
                if (!rodou && url.startsWith(base)) { rodou = true; v.evaluateJavascript(ACHAR_BAU, null) }
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) terminar(false) }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { terminar(false); return true }
        }
        fundo.addView(w, FrameLayout.LayoutParams(dp(400), dp(640)))
        bauWeb = w
        laco.postDelayed({ terminar(false) }, 90_000L)
        w.loadUrl("$base/popout/$slug/chat?popout=")
    }

    // ---------------- pegar boosts (03/12/2026, pedido do dono; igual ao PC 0.3.73) ----------------
    // Abre a loja oficial do canal (o chat) escondida, abre os pontos, toca na recompensa do pacote escolhido e confirma.
    // Um canal por vez. Só conta como pego quando o saldo do canal cai pelo menos o preço.
    private val PRECO_KICK = mapOf("xp" to 200L, "capture" to 500L, "lure" to 1000L)
    private val PRECO_TWITCH = mapOf("xp" to 300L, "capture" to 500L, "lure" to 1000L)
    private val NOME_TIPO = mapOf("xp" to "XP", "capture" to "Capture Boost", "lure" to "Secret Lure")
    val pacotes = listOf("xp", "capture", "lure").flatMap { t -> listOf(1, 3, 5, 10).map { h -> "$t:$h" } }
    fun nomePacote(p: String): String { val (t, h) = p.split(":"); return "${NOME_TIPO[t]} · $h h" }
    private fun tipoDe(tit: String) = when {
        Regex("\\bXP\\b", RegexOption.IGNORE_CASE).containsMatchIn(tit) -> "xp"
        Regex("capture", RegexOption.IGNORE_CASE).containsMatchIn(tit) -> "capture"
        Regex("lure|shiny", RegexOption.IGNORE_CASE).containsMatchIn(tit) -> "lure" // na Twitch o Lure é "Shiny Boost"
        else -> null
    }
    private fun horasDe(tit: String) = Regex("\\((\\d+)\\s*h\\)", RegexOption.IGNORE_CASE).find(tit)?.groupValues?.get(1)?.toIntOrNull() ?: 1
    var alvo: String
        get() = prefs.getString("alvoBoost", "xp:1") ?: "xp:1"
        set(v) { prefs.edit().putString("alvoBoost", v).apply() }
    var pegarSozinho: Boolean
        get() = prefs.getBoolean("pegarSozinho", false)
        set(v) { prefs.edit().putBoolean("pegarSozinho", v).apply() }

    /** Preço do pacote neste canal (null = o canal não vende esse pacote). */
    private fun custo(slug: String, p: String): Long? {
        val (t, h) = p.split(":"); val horas = h.toInt()
        // 15/12/2026 (PC 0.3.92): o jogo identifica o bônus pelo PREÇO. Na Twitch, só a recompensa de preço padrão (300/500/1.000
        // por hora): o mecmeno tem "XP (5h)" por 650 e por 1.500, e o de 650 o jogo não sabe o que é.
        return if (twitch) est(slug).recompensas.firstOrNull { it.tipo == t && it.horas == horas && it.custo == PRECO_TWITCH[t]?.times(horas) }?.custo else PRECO_KICK[t]?.times(horas)
    }
    fun prontos(p: String = alvo) = if (!logado) 0 else canais().count { s -> val c = custo(s, p); c != null && (est(s).pontos ?: 0) >= c }

    private val filaBoost = ArrayDeque<String>()
    private var boostOcupado: String? = null
    private val tentativaBoost = HashMap<String, Long>()
    private var ultimoBoost: String? = null

    /** Põe na fila todos os canais com pontos para o pacote. Devolve quantos entraram. */
    fun pegarBoosts(p: String, auto: Boolean = false): Int {
        if (!logado || p !in pacotes) return 0
        val agora = System.currentTimeMillis()
        var n = 0
        for (s in canais()) {
            val c = custo(s, p) ?: continue
            if ((est(s).pontos ?: 0) < c || boostOcupado == s || s in filaBoost) continue
            if (auto && agora - (tentativaBoost[s] ?: 0L) < 10 * 60_000L) continue
            filaBoost.addLast(s); n++
        }
        if (n > 0) rodarBoost(p)
        return n
    }

    // 19/12/2026 (dono: "no Android ele não resgata"): os mesmos passos do PC 0.3.94, que resgata certo.
    // Twitch: o "300" do próprio cartão da lista só abre o detalhe. O celular clicava nele, dizia "ok" e nada era resgatado.
    // Agora prefere os botões que apareceram DEPOIS de abrir a recompensa, exige o preço do pacote, tenta até 4 botões e só
    // dá certo quando a própria Twitch aceita o pedido (RedeemCustomReward sem erro). Kick: o passo a passo da loja do PC.
    // A página devolve {ok, fase, aceito, ...} em JSON para o aviso dizer onde parou.
    private fun clicarJs(p: String, titulo: String?, preco: Long): String {
        val (t, h) = p.split(":")
        val fimJs = "var fim=function(o){clearInterval(t);try{IdleterinoBoost.postMessage(JSON.stringify(o))}catch(e){}};"
        val base = "var vis=function(e){return !!(e&&e.getClientRects().length)};var cl=function(e){return e.closest('button,[role=\"button\"]')||e};" +
            "var so=function(s){return String(s||'').toLowerCase().replace(/\\s+/g,' ').trim()};"
        if (twitch) return """(function(){var T=${JSONObject.quote((titulo ?: "").trim().lowercase())},C=$preco;$base$fimJs
var precos=[String(C),C.toLocaleString('pt-BR'),C.toLocaleString('en-US'),(C/1000).toLocaleString('pt-BR')+' mil',(C/1000).toLocaleString('en-US')+'k',(C/1000).toLocaleString('pt-BR')+'k'].map(so);
var dig=function(b){return so(b.textContent).replace(/[^0-9]/g,'')};
var temPreco=function(b){return C&&(precos.indexOf(so(b.textContent))>=0||(dig(b)===String(C)&&so(b.textContent).length<=12))};
var nomeResgatar=function(b){return /resgatar|redeem|trocar|confirm/i.test((b.textContent||'')+' '+(b.getAttribute('aria-label')||''))};
var comPreco=function(b){return C&&(temPreco(b)||(nomeResgatar(b)&&dig(b)===String(C)))};
window.__idleResgate=null;
if(!window.__idleFetch){window.__idleFetch=window.fetch;window.fetch=function(){var a=arguments;return window.__idleFetch.apply(this,a).then(function(r){try{var corpo=a[1]&&typeof a[1].body==='string'?a[1].body:'';
if(corpo.indexOf('RedeemCustomReward')>=0)r.clone().text().then(function(x){try{var l=[].concat(JSON.parse(x)),c=null;for(var i=0;i<l.length;i++){var d=l[i]&&l[i].data;var k=d&&Object.keys(d).find(function(z){return /redeem/i.test(z)});if(k){c=d[k];break}}
window.__idleResgate=c?(!c.error?'ok':'erro:'+JSON.stringify(c.error)):(l.every(function(y){return y&&!y.errors})?'ok':'erro:'+JSON.stringify((l.find(function(y){return y&&y.errors})||{}).errors||null).slice(0,200))}catch(e){window.__idleResgate='erro:leitura'}})}catch(e){}return r})}}
var fase=0,n=0,total=0,cartao=null,antes=[],tentados=[],clicouEm=0,rotulo='';
var t=setInterval(function(){n++;total++;
if(window.__idleResgate==='ok')return fim({ok:true,aceito:true,fase:4,botao:rotulo});
if(window.__idleResgate&&window.__idleResgate.indexOf('erro')===0)return fim({ok:false,fase:4,botao:rotulo,twitch:window.__idleResgate});
if(fase===0){var box=document.querySelector('[data-test-selector="community-points-summary"]');
var bts=box?[].slice.call(box.querySelectorAll('button')).filter(function(b){return !b.querySelector('.claimable-bonus__icon')}):[];
var b=bts.find(function(x){return /pontos|points|recompensa|reward|saldo|balance/i.test(x.getAttribute('aria-label')||'')})||bts[0];
if(b){b.click();fase=1;n=0}}
else if(fase===1){var folhas=[].slice.call(document.querySelectorAll('p,span,div')).filter(function(e){return !e.children.length&&vis(e)});
var alvo=folhas.find(function(e){return so(e.textContent)===T});
if(alvo){antes=[].slice.call(document.querySelectorAll('button')).filter(vis);cartao=cl(alvo);cartao.click();fase=2;n=0}else if(n>=12){fase=0;n=0}}
else if(fase===2){if(n<3)return;
var bs=[].slice.call(document.querySelectorAll('button')).filter(function(b){return vis(b)&&!b.disabled&&tentados.indexOf(b)<0&&b!==cartao&&!(cartao&&cartao.contains(b))&&!/cancel|voltar|back|fechar|close/i.test((b.textContent||'')+' '+(b.getAttribute('aria-label')||''))});
var novos=bs.filter(function(b){return antes.indexOf(b)<0});
var ok=novos.find(comPreco)||bs.find(comPreco);
if(ok){tentados.push(ok);rotulo=(ok.textContent||ok.getAttribute('aria-label')||'').trim().slice(0,40);ok.click();clicouEm=total;fase=3;n=0}else if(n>=20){fase=1;n=0}}
else if(fase===3){if(total-clicouEm>=10){if(tentados.length>=4)return fim({ok:false,fase:3,botao:rotulo});fase=2;n=3}}
if(total>120)fim({ok:false,fase:fase})},500)})();"""
        val re = when (t) { "xp" -> "\\bXP\\b"; "capture" -> "capture"; else -> "lure|shiny" }
        return """(function(){var K=new RegExp(${JSONObject.quote(re)},'i'),H=$h;$base$fimJs
var hr=function(x){var m=/\((\d+)\s*h\)/i.exec(x);return m?+m[1]:1};var fase=0,n=0,total=0,titulo='';
var t=setInterval(function(){n++;total++;
if(fase===0){var b=[].slice.call(document.querySelectorAll('button')).filter(vis).find(function(x){return /pontos|points|recompensa|reward/i.test((x.getAttribute('aria-label')||'')+' '+(x.title||'')+' '+(x.getAttribute('data-testid')||''))});
if(b){b.click();fase=1;n=0}}
else if(fase===1){var fs=[].slice.call(document.querySelectorAll('p,span,div,button')).filter(function(e){return vis(e)&&e.textContent.length<80&&![].some.call(e.children,function(c){return c.textContent===e.textContent})});
var a=fs.find(function(e){return K.test(e.textContent)&&/15\s*%|pokeidle|b[oô]nus/i.test(e.textContent)&&hr(e.textContent)===H});
if(a){titulo=a.textContent.trim().slice(0,80);cl(a).click();fase=2;n=0}else if(n>=12){fase=0;n=0}}
else if(fase===2){var ok=[].slice.call(document.querySelectorAll('button')).find(function(b){return vis(b)&&!b.disabled&&/resgatar|redeem|confirmar|confirm/i.test(b.textContent||'')&&!/cancel/i.test(b.textContent||'')});
if(ok){ok.click();return fim({ok:true,fase:3,titulo:titulo})}}
if(total>90)fim({ok:false,fase:fase,titulo:titulo})},500)})();"""
    }

    private fun rodarBoost(p: String) {
        if (boostOcupado != null || !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        val slug = filaBoost.removeFirstOrNull() ?: run { desenhar(); return }
        val c = custo(slug, p)
        val antes = est(slug).pontos ?: 0
        if (c == null || antes < c) { rodarBoost(p); return }
        boostOcupado = slug
        tentativaBoost[slug] = System.currentTimeMillis()
        desenhar()
        val titulo = if (twitch) est(slug).recompensas.firstOrNull { "${it.tipo}:${it.horas}" == p && it.custo == c }?.titulo else null
        val w = novaWeb()
        val chrome = Regex("Chrome/[\\d.]+").find(w.settings.userAgentString)?.value ?: "Chrome/130.0.0.0"
        w.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        w.settings.useWideViewPort = true
        var rodou = false
        var acabou = false
        val nomeCanal = est(slug).nome.ifBlank { slug }
        fun terminar(r: JSONObject?) {
            if (acabou) return
            acabou = true
            val clicou = r?.optBoolean("ok") == true
            val aceito = r?.optBoolean("aceito") == true // a Twitch respondeu ao pedido sem erro
            laco.postDelayed({
                destruir(w)
                boostOcupado = null
                val pediu = System.currentTimeMillis()
                ler()
                // Confere pelo saldo com uma leitura FEITA DEPOIS do resgate (se outra leitura estava no meio, espera a próxima).
                fun conferir(vez: Int) {
                    if (ultimaLeitura < pediu && vez < 4) { ler(); laco.postDelayed({ conferir(vez + 1) }, 10_000); return }
                    val depois = est(slug).pontos ?: antes
                    val pego = aceito || (clicou && antes - depois >= c * 9 / 10)
                    val k = p.split(":")[0]
                    // Compra do Bônus automático: espera o jogo mostrar as horas novas (conferirCredito).
                    val au = autoDaVez; autoDaVez = null
                    if (pego && au != null && au.first == p) aguardando[k] = Aguardo(System.currentTimeMillis(), nomeCanal, p.split(":")[1].toInt(), au.second, slug)
                    if (!pego) {
                        // Igual ao PC: o canal que falhou fica de lado 30 min e a compra automática tenta de novo em 2 min, em outro canal.
                        canalFalhou[slug] = System.currentTimeMillis()
                        if (au != null && au.first == p) autoTentou[k] = System.currentTimeMillis() - 8 * 60_000L
                    } else canalFalhou.remove(slug)
                    val onde = when {
                        pego -> ""
                        r == null -> " (a página não abriu a tempo)"
                        r.has("twitch") -> " (a Twitch recusou)"
                        clicou -> " (o saldo não baixou)"
                        else -> when (r.optInt("fase")) { 0 -> " (não achou o botão dos pontos)"; 1 -> " (não achou a recompensa)"; else -> " (não achou o botão de confirmar)" }
                    }
                    ultimoBoost = (if (pego) "✓ " else "⚠ ") + nomeCanal + onde
                    android.widget.Toast.makeText(a, if (pego) "🛒 $nomeCanal: ${nomePacote(p)} resgatado (−${nf(c)} pts)" else "⚠ $nomeCanal: não deu para resgatar ${nomePacote(p)}$onde.", android.widget.Toast.LENGTH_SHORT).show()
                    desenhar()
                    // Bônus automático: já olha de novo (renova o próximo, ou tenta outro canal daqui a 2 min).
                    if (filaBoost.isEmpty() && boostOcupado == null) autoTick()
                }
                laco.postDelayed({ conferir(0) }, 12_000)
                rodarBoost(p)
            }, if (clicou) 4000 else 0)
        }
        WebViewCompat.addWebMessageListener(w, "IdleterinoBoost", setOf(base)) { _, msg, _, principal, _ ->
            if (principal) terminar(try { JSONObject(msg.data ?: "") } catch (_: Exception) { JSONObject().put("ok", msg.data == "ok") })
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { val h = r.url.host ?: return true; return !(h == dominio || h.endsWith(".$dominio")) }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = interceptar(r)
            override fun onPageFinished(v: WebView, url: String) { if (!rodou && url.startsWith(base)) { rodou = true; v.evaluateJavascript(clicarJs(p, titulo, if (twitch) c else 0L), null) } }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) { if (r.isForMainFrame) terminar(null) }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { terminar(null); return true }
        }
        fundo.addView(w, FrameLayout.LayoutParams(dp(420), dp(720)))
        laco.postDelayed({ terminar(null) }, 120_000L)
        w.loadUrl(loja(slug))
    }


    // ---------------- ⚡ bônus automático por prioridade (igual ao PC 0.3.76, ideia do Gabriel) ----------------
    // Cada bônus (XP, Capture, Lure) tem "Comprar", o pacote e a posição na fila. A cada leitura, o mais prioritário que está
    // desligado ou acaba em menos de 5 min é renovado UMA vez, no canal com mais pontos. Um bônus de baixo só usa um canal
    // se os de cima ainda tiverem quem pague depois. O fim de cada bônus vem do próprio jogo (a conta do PokeIdle aberta).
    var autoOn: Boolean
        get() = prefs.getBoolean("autoOn", prefs.getBoolean("pegarSozinho", false))
        set(v) { prefs.edit().putBoolean("autoOn", v).apply() }
    fun ordemAuto(): List<String> {
        val l = (prefs.getString("autoOrdem", null) ?: "xp,capture,lure").split(",").filter { it in listOf("xp", "capture", "lure") }.distinct()
        return if (l.size == 3) l else listOf("xp", "capture", "lure")
    }
    fun subirAuto(t: String) { val l = ordemAuto().toMutableList(); val i = l.indexOf(t); if (i > 0) { l.removeAt(i); l.add(i - 1, t); prefs.edit().putString("autoOrdem", l.joinToString(",")).apply() } }
    fun ligadoAuto(t: String) = prefs.getBoolean("autoLig_$t", t == "xp")
    fun ligarAuto(t: String, v: Boolean) { naoCreditado.remove(t); pausaNivel.remove(t); prefs.edit().putBoolean("autoLig_$t", v).apply() }
    fun horasAuto(t: String) = prefs.getInt("autoH_$t", 1).let { if (it in listOf(1, 3, 5, 10)) it else 1 }
    fun mudarHorasAuto(t: String, h: Int) { prefs.edit().putInt("autoH_$t", h).apply() }
    /** Copia a configuração de outra conta (botão "Usar em todas as contas"). */
    fun copiarAuto(de: Plataforma) {
        val e = prefs.edit().putBoolean("autoOn", de.autoOn).putString("autoOrdem", de.ordemAuto().joinToString(","))
        for (t in listOf("xp", "capture", "lure")) e.putBoolean("autoLig_$t", de.ligadoAuto(t)).putInt("autoH_$t", de.horasAuto(t))
        e.apply()
    }
    var finsBonus: Map<String, Long> = emptyMap() // tipo -> fim (ms), lido do jogo
    private var jogoVisto = true // a conta do PokeIdle vinculada a esta conta mandou o bônus na última olhada
    private var loginTwitch: String? = null // login da Twitch (o jogo mostra a conta vinculada pelo login)
    // 21/12/2026: a pausa de uma compra que o jogo não mostrou acaba sozinha (15, 30, 60 e 120 min seguidos) e a nova tentativa
    // vai para outro canal. Antes ficava pausada até desligar e ligar o bônus. Se o jogo mostrar o bônus subindo, sai antes.
    private val PAUSAS = listOf(15, 30, 60, 120).map { it * 60_000L }
    private val pausaNivel = HashMap<String, Int>()
    private fun pausado(k: String, agora: Long = System.currentTimeMillis()) = (naoCreditado[k]?.ate ?: 0L) > agora
    // ✅ CONFERE NO JOGO (15/12/2026, igual ao PC 0.3.92): o jogo leva 1–2 min para mostrar o bônus resgatado. Depois de cada
    // compra automática o cartão diz "esperando o jogo"; se em 10 min o jogo não mostrar as horas novas, avisa e pausa a compra
    // automática daquele bônus (os pontos não somem em outros canais). Desligar e ligar o bônus tira a pausa.
    class Aguardo(val t: Long, val canal: String, val horas: Int, val fimAntes: Long, val slug: String = "") { var ate = 0L; var fimJogo = 0L }
    private val aguardando = HashMap<String, Aguardo>()
    private val naoCreditado = HashMap<String, Aguardo>()
    private var autoDaVez: Pair<String, Long>? = null // pacote da compra automática em andamento + fim do bônus antes dela
    private fun conferirCredito(fins: Map<String, Long>) {
        val agora = System.currentTimeMillis()
        for ((k, nc) in naoCreditado.toMap()) if ((fins[k] ?: 0L) > nc.fimJogo + 5 * 60_000L) { naoCreditado.remove(k); pausaNivel.remove(k) }
        for ((k, g) in aguardando.toMap()) {
            val creditou = (fins[k] ?: 0L) >= maxOf(g.fimAntes, g.t) + g.horas * 3_600_000L - 5 * 60_000L
            if (!creditou && agora - g.t < 10 * 60_000L) continue
            aguardando.remove(k)
            if (creditou) { naoCreditado.remove(k); pausaNivel.remove(k); continue }
            val nivel = minOf(pausaNivel[k] ?: 0, PAUSAS.size - 1)
            pausaNivel[k] = nivel + 1
            g.ate = agora + PAUSAS[nivel]; g.fimJogo = fins[k] ?: 0L
            naoCreditado[k] = g
            if (g.slug.isNotEmpty()) canalFalhou[g.slug] = agora // a próxima tentativa vai para outro canal
            val hh = SimpleDateFormat("HH:mm", Locale.US).format(Date(g.ate))
            android.widget.Toast.makeText(a, "⚠ O jogo não mostrou o ${NOME_TIPO[k]} resgatado em ${g.canal}. A compra automática dele pausa até $hh e depois tenta em outro canal.", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private val autoTentou = HashMap<String, Long>()
    private val canalFalhou = HashMap<String, Long>() // canal -> quando o resgate falhou (fica de lado 30 min)
    /** O jogo identifica o bônus pelo PREÇO: Shiny 3 h = XP 10 h = 3.000 virou XP (04/12/2026). Compra só pacote com preço
     *  único naquele canal: o mais perto do escolhido (no empate de distância, o menor). */
    private fun pacoteSeguro(slug: String, t: String, h: Int): String? {
        fun empata(hh: Int): Boolean {
            val c = custo(slug, "$t:$hh") ?: return true
            for (t2 in listOf("xp", "capture", "lure")) { if (t2 == t) continue; for (h2 in listOf(1, 3, 5, 10)) if (custo(slug, "$t2:$h2") == c) return true }
            return false
        }
        return listOf(1, 3, 5, 10).sortedWith(compareBy({ Math.abs(it - h) }, { it })).firstOrNull { !empata(it) }?.let { "$t:$it" }
    }
    private fun autoTick() {
        if (!autoOn || !logado || boostOcupado != null || filaBoost.isNotEmpty()) return
        a.fimBonus(ns, if (twitch) loginTwitch else usuario) { lido ->
            jogoVisto = lido != null
            // Sem leitura da conta do PokeIdle vinculada (jogo carregando, ou a conta vinculada não está aberta no celular): não
            // compra às cegas (antes, leitura vazia = "acabou" = comprava).
            if (lido == null) { finsBonus = emptyMap(); desenhar(); return@fimBonus }
            val fins: Map<String, Long> = lido
            finsBonus = fins
            conferirCredito(fins)
            if (!autoOn || boostOcupado != null || filaBoost.isNotEmpty()) return@fimBonus
            val agora = System.currentTimeMillis()
            val ativos = ordemAuto().filter { ligadoAuto(it) && !pausado(it, agora) && it !in aguardando }
            val saldo = canais().associateWith { est(it).pontos ?: 0L }
            val livres = canais().filter { agora - (canalFalhou[it] ?: 0L) >= 30 * 60_000L }
            fun pag(k: String, sem: String?, custoSem: Long) = livres.filter { s ->
                val pp = pacoteSeguro(s, k, horasAuto(k)); val c = pp?.let { custo(s, it) }; c != null && (saldo[s] ?: 0L) - (if (s == sem) custoSem else 0L) >= c
            }
            for ((i, k) in ativos.withIndex()) {
                val fim = fins[k] ?: 0L
                // 19/12/2026: renova com 15 min de folga (o jogo soma as horas; dá tempo até de uma 2ª tentativa, 10 min depois).
                if (fim - agora > 15 * 60_000L) continue
                if (agora - (autoTentou[k] ?: 0L) < 10 * 60_000L) continue
                val acima = ativos.take(i)
                val slug = pag(k, null, 0L).sortedByDescending { saldo[it] ?: 0L }.firstOrNull { s ->
                    val c = pacoteSeguro(s, k, horasAuto(k))?.let { custo(s, it) } ?: return@firstOrNull false
                    acima.all { kk -> pag(kk, null, 0L).isEmpty() || pag(kk, s, c).isNotEmpty() }
                } ?: continue
                autoTentou[k] = agora
                filaBoost.addLast(slug)
                val pac = pacoteSeguro(slug, k, horasAuto(k)) ?: "$k:${horasAuto(k)}"
                autoDaVez = pac to fim
                rodarBoost(pac)
                return@fimBonus
            }
            desenhar()
        }
    }

    /** Uma frase para as abas de conta: está farmando? */
    fun resumo(): String = when {
        !logado -> "sem login"
        !ligado -> "parada"
        soWifi && medido() -> "pausada (dados móveis)"
        vigias.isEmpty() -> "nenhuma live no ar"
        vigias.keys.any { System.currentTimeMillis() - est(it).ultimoGanho < 13 * 60_000L } -> "▶ farmando · ${vigias.size} lives"
        else -> "▶ aquecendo ${vigias.size} lives"
    }
    fun nomeConta() = usuario

    // ---------------- as lives escondidas ----------------
    private fun organizar() {
        if (!(ligado && logado && !(soWifi && medido()))) { vigias.keys.toList().forEach { pararVigia(it) }; return }
        val noAr = canais().filter { est(it).live && est(it).erro == null }
        vigias.keys.toList().filter { it !in noAr }.forEach { pararVigia(it) }
        val agora = System.currentTimeMillis()
        val esperando = noAr.filter { it !in vigias }
        // SUB PRIMEIRO (17/11/2026, igual ao PC): canal em que a conta é sub rende mais pontos — entra na frente e fica
        // enquanto estiver ao vivo (fora do rodízio). Sub esperando tira a live comum que está há mais tempo.
        val subsEsperando = esperando.count { est(it).sub }
        val faltaVaga = subsEsperando - (MAX - vigias.size)
        if (faltaVaga > 0) vigias.keys.toList().filter { !est(it).sub }.sortedBy { est(it).desde }.take(faltaVaga).forEach { pararVigia(it) }
        // Rodízio (só entre as comuns): quem está há mais de 45 min dá a vez a outra live oficial que está esperando.
        if (esperando.isNotEmpty()) vigias.keys.toList().filter { !est(it).sub && agora - est(it).desde > 45 * 60_000L }.take(esperando.size).forEach { pararVigia(it) }
        esperando.sortedWith(compareByDescending<String> { est(it).sub }.thenBy { est(it).vistoEm }).take(MAX - vigias.size).forEach { iniciarVigia(it) }
    }

    private val MUDO = "(function(){var m=function(){document.querySelectorAll('video,audio').forEach(function(v){v.muted=true;v.volume=0})};" +
        "document.addEventListener('play',m,true);document.addEventListener('playing',m,true);setInterval(m,1500)})();"

    private fun iniciarVigia(slug: String) {
        if (vigias.containsKey(slug)) return
        val w = novaWeb()
        w.settings.blockNetworkImage = true
        val url = if (twitch) "https://player.twitch.tv/?channel=$slug&parent=www.twitch.tv&muted=true" else "$base/$slug"
        val origens = setOf(if (twitch) "https://player.twitch.tv" else base)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(w, MUDO, origens)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val h = r.url.host ?: return true
                return !(h == dominio || h.endsWith(".$dominio"))
            }
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = interceptar(r)
            override fun onPageFinished(v: WebView, url: String) {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) v.evaluateJavascript(MUDO, null)
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) laco.post { if (vigias[slug] == v) pararVigia(slug) }
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                laco.post { if (vigias[slug] == v) { vigias.remove(slug); destruir(v) } }
                return true
            }
        }
        fundo.addView(w, FrameLayout.LayoutParams(dp(320), dp(180)))
        vigias[slug] = w
        est(slug).desde = System.currentTimeMillis()
        w.loadUrl(url)
    }
    private fun pararVigia(slug: String) {
        val w = vigias.remove(slug) ?: return
        est(slug).vistoEm = System.currentTimeMillis()
        destruir(w)
    }

    private val STRIPE = listOf("js.stripe.com", "m.stripe.network", "stripe.network", "r.stripe.com")
    private val BLOQUEADOS = listOf("googlesyndication.com", "doubleclick.net", "googletagmanager.com", "google-analytics.com",
        "googleadservices.com", "adservice.google.com", "imasdk.googleapis.com", "amazon-adsystem.com", "facebook.net",
        "criteo.com", "criteo.net", "adnxs.com", "rubiconproject.com", "pubmatic.com", "taboola.com", "hotjar.com", "clarity.ms", "scorecardresearch.com")

    /** Anúncios fora; e a lista de qualidades da live só com a menor (160p), como escolher 160p no player. */
    private fun interceptar(r: WebResourceRequest): WebResourceResponse? {
        val u = r.url
        val h = u.host ?: return null
        if (BLOQUEADOS.any { h == it || h.endsWith(".$it") }) return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        // 15/12/2026 (PC 0.3.91/0.3.92, medido): na página da Kick, o Stripe (pagamento, ~280 MB por live) e o popup de
        // recompensas (Natal/diária/semanal: 3 vídeos de até 1348×1080 em loop) não servem para nada numa janela escondida.
        if (!twitch && (STRIPE.any { h == it || h.endsWith(".$it") } || (h == "static.kick.com" && u.path?.startsWith("/rewards/") == true)))
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        if (r.method != "GET" || u.path?.endsWith(".m3u8") != true) return null
        val mestre = if (twitch) h == "usher.ttvnw.net" else h.endsWith("live-video.net") && u.path?.contains("/api/video/v1/") == true
        if (!mestre) return null
        return try {
            val c = URL(u.toString()).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            for ((k, v) in r.requestHeaders) if (!k.equals("Accept-Encoding", true)) c.setRequestProperty(k, v)
            if (c.responseCode != 200) { c.disconnect(); return null }
            val txt = c.inputStream.bufferedReader().use { it.readText() }
            val corpo = menorQualidade(txt) ?: txt
            val origem = r.requestHeaders.entries.firstOrNull { it.key.equals("Origin", true) }?.value
            val cab = hashMapOf("Cache-Control" to "no-cache", "Access-Control-Allow-Origin" to (origem ?: "*"))
            if (origem != null) cab["Access-Control-Allow-Credentials"] = "true"
            WebResourceResponse("application/vnd.apple.mpegurl", "utf-8", 200, "OK", cab, ByteArrayInputStream(corpo.toByteArray()))
        } catch (_: Exception) { null }
    }
    private fun menorQualidade(lista: String): String? {
        val linhas = lista.split("\n")
        val resto = mutableListOf<String>(); val variantes = mutableListOf<Pair<String, String>>()
        var i = 0
        while (i < linhas.size) {
            if (linhas[i].startsWith("#EXT-X-STREAM-INF") && i + 1 < linhas.size) { variantes.add(linhas[i] to linhas[i + 1]); i += 2 }
            else { resto.add(linhas[i]); i++ }
        }
        val video = variantes.filter { it.first.contains("RESOLUTION=") && !it.first.contains("audio_only", true) }
        if (video.size < 2) return null
        val menor = video.minByOrNull { Regex("BANDWIDTH=(\\d+)").find(it.first)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE } ?: return null
        return (resto.filter { it.isNotBlank() } + menor.first + menor.second).joinToString("\n") + "\n"
    }

    // ---------------- canais oficiais novos (lista do site do Idleterino) ----------------
    private fun buscarParceiros() = thread {
        try {
            val c = URL(parceiros).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            if (c.responseCode != 200) return@thread
            val arr = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("channels") ?: return@thread
            val l = (0 until minOf(arr.length(), 60)).map { arr.optString(it).lowercase() }.filter { slugOk.matches(it) }
            laco.post {
                val vistos = (prefs.getStringSet("vistos", null) ?: padrao.toSet()).toMutableSet()
                val cs = canais()
                val novos = l.filter { it !in vistos && it !in cs }
                vistos += l; vistos += padrao
                prefs.edit().putStringSet("vistos", vistos).apply()
                if (novos.isNotEmpty()) { gravarCanais(cs + novos); ler() }
            }
        } catch (_: Exception) {}
    }

    // ---------------- tela ----------------
    private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
    private fun nf(n: Long) = String.format(Locale("pt", "BR"), "%,d", n)

    private fun montarTela() {
        tela.setBackgroundColor(Color.parseColor("#0B0A16"))
        lista.orientation = LinearLayout.VERTICAL
        lista.setPadding(dp(10), dp(10), dp(10), dp(16))
        rolagem.addView(lista)
        tela.addView(rolagem, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        siteBox.orientation = LinearLayout.VERTICAL
        siteBox.visibility = View.GONE
        siteBox.setBackgroundColor(Color.parseColor("#0B0A16"))
        val topo = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.parseColor("#1C1733")) }
        topo.addView(Button(a).apply { text = "← Lista"; isAllCaps = false; setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { fecharSite() } })
        siteTitulo.setTextColor(Color.WHITE); siteTitulo.textSize = 14f; siteTitulo.typeface = Typeface.DEFAULT_BOLD
        topo.addView(siteTitulo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        siteBox.addView(topo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        tela.addView(siteBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        logado = cookieDeLogin() != null
        desenhar()
    }

    private fun abrirSite(url: String, titulo: String) {
        val w = site ?: novaWeb().also { w ->
            w.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val u = r.url
                    if (u.scheme != "https") return true
                    if (confiavel(u.host ?: "")) return false
                    a.abrirFora(u.toString()); return true
                }
                override fun onPageFinished(v: WebView, url: String) {
                    if (!logado && cookieDeLogin() != null) { logado = true; CookieManager.getInstance().flush(); a.runOnUiThread { android.widget.Toast.makeText(a, "Pronto, você entrou na $nome!", android.widget.Toast.LENGTH_SHORT).show() } }
                }
                override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                    laco.post { if (site == v) { destruir(v); site = null; fecharSite() } }
                    return true
                }
            }
            siteBox.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            site = w
        }
        siteTitulo.text = titulo
        w.loadUrl(url)
        rolagem.visibility = View.GONE
        siteBox.visibility = View.VISIBLE
    }
    private fun fecharSite() {
        siteBox.visibility = View.GONE
        rolagem.visibility = View.VISIBLE
        site?.loadUrl("about:blank")
        logado = cookieDeLogin() != null
        if (logado && api == null) criarApi()
        desenhar()
        laco.postDelayed({ ler() }, 1200)
    }
    /** Botão "voltar" do celular nesta aba. */
    fun voltar(): Boolean {
        if (siteBox.visibility != View.VISIBLE) return false
        val w = site
        if (w != null && w.canGoBack() && w.url != "about:blank") w.goBack() else fecharSite()
        return true
    }

    private fun loja(slug: String) = if (twitch) "$base/popout/$slug/chat?popout=" else "$base/popout/$slug/chat"

    private fun cartao() = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply { setColor(Color.parseColor("#17132A")); cornerRadius = dp(14).toFloat(); setStroke(1, Color.parseColor("#2A2445")) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
    }
    private fun texto(t: String, tam: Float = 13f, negrito: Boolean = false, c: String = "#E8E4FF") = TextView(a).apply {
        text = t; textSize = tam; setTextColor(Color.parseColor(c)); if (negrito) typeface = Typeface.DEFAULT_BOLD; setLineSpacing(0f, 1.15f)
    }
    private fun botao(t: String, cheio: Boolean, f: () -> Unit) = Button(a).apply {
        text = t; isAllCaps = false; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (cheio) Color.parseColor("#141024") else Color.WHITE)
        background = GradientDrawable().apply { setColor(if (cheio) cor else Color.parseColor("#2A2445")); cornerRadius = dp(10).toFloat() }
        setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) }
    }
    @SuppressLint("UseSwitchCompatOrMaterialCode")
    private fun chave(t: String, v: Boolean, f: (Boolean) -> Unit) = Switch(a).apply {
        text = t; isChecked = v; setTextColor(Color.parseColor("#E8E4FF")); textSize = 14f
        setPadding(0, dp(6), 0, dp(6))
        setOnCheckedChangeListener { _, x -> f(x) }
    }

    fun desenhar() {
        lista.removeAllViews()
        lista.addView(a.barraContas(ns))
        val cab = cartao()
        cab.addView(texto((if (logado) "$nome · ${usuario ?: "conectado"}" else nome) + if (a.qtdContas(ns) > 1) "  (conta $conta)" else "", 18f, true))
        if (!logado) {
            cab.addView(texto("Entre na sua conta da $nome para o Idleterino assistir às lives oficiais do PokeIdle escondidas, sem som, e juntar pontos de canal para os bônus do jogo." +
                if (twitch) "" else "\nNa Kick, use e-mail e senha (o Google não deixa entrar por app)."))
            cab.addView(botao("Entrar na $nome", true) { abrirSite(if (twitch) "$base/login" else base, "Entrar na $nome") })
        } else {
            cab.addView(chave("Farmar pontos (até 2 lives escondidas, sem som, em 160p)", ligado) { ligado = it; organizar(); desenhar() })
            cab.addView(chave("Só no Wi-Fi (não gasta o plano de dados)", soWifi) { soWifi = it; organizar(); desenhar() })
            if (twitch) cab.addView(chave("Pegar o baú de bônus sozinho (+50 pts, não gasta nada)", autoBau) { autoBau = it; if (it) ler(); desenhar() })
            val st = when {
                !ligado -> "Parado."
                soWifi && medido() -> "Pausado: você está nos dados móveis."
                vigias.isEmpty() -> "Nenhuma live oficial no ar agora. O app confere a cada 1,5 min."
                else -> "▶ Assistindo: " + vigias.keys.joinToString(", ") { est(it).nome.ifBlank { it } }
            }
            cab.addView(texto(if (Elo.pareado(a)) "🖥 Com o Wi-Fi de casa, o Idleterino do PC para a $nome dele enquanto ela farma aqui e volta quando você fechar o app." else "🖥 Para o PC parar a $nome dele quando você farmar aqui: traga as contas pelo QR do PC de novo (Idleterino do PC atualizado).", 12f, false, "#8F88B8"))
            cab.addView(texto("$st\nHoje: +${nf(ganhoHoje())} pontos" + if (twitch && bausHoje() > 0) " · ${bausHoje()} baú(s) pego(s)" else "", 13f, false, "#B7B0DD"))
        }
        lista.addView(cab)

        // ⚡ Bônus automático: chave principal e um cartão por bônus, na ordem da fila.
        if (logado) lista.addView(cartao().apply {
            addView(texto("⚡ BÔNUS AUTOMÁTICO", 11f, true, "#A9A2D4"))
            val ligados = ordemAuto().filter { ligadoAuto(it) }
            addView(texto(if (!autoOn) "Desligado. Ligue e o app renova seus bônus sozinho, 15 min antes de acabar." else if (ligados.isEmpty()) "Ligado, mas nenhum bônus marcado para comprar." else "Ligado · renova " + ligados.joinToString(" → ") { NOME_TIPO[it] ?: it } + " 15 min antes de acabar, nessa ordem.", 12f, false, "#B7B0DD"))
            addView(chave("Trocar pontos sozinho", autoOn) { on -> autoOn = on; naoCreditado.clear(); pausaNivel.clear(); if (on) autoTick(); desenhar() })
            if (autoOn && !jogoVisto) addView(texto("Sem leitura do jogo para esta conta: abra no celular a conta do PokeIdle vinculada a ${usuario ?: "este login"} (Bônus ${if (twitch) "Twitch" else "na Kick"}). Enquanto isso não compra às cegas.", 12f, false, "#FFC46B"))
            val agora = System.currentTimeMillis()
            ordemAuto().forEachIndexed { i, t ->
                val fim = finsBonus[t] ?: 0L
                val linha = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(4)) }
                val hora = { x: Long -> SimpleDateFormat("HH:mm", Locale.US).format(Date(x)) }
                val ag = aguardando[t]; val nc = naoCreditado[t]
                val est = if (ag != null) "Comprado às ${hora(ag.t)} · esperando o jogo mostrar (1–2 min)"
                    else if (nc != null && nc.ate > agora) "Pausado até ${hora(nc.ate)}: o jogo não mostrou o resgatado às ${hora(nc.t)} em ${nc.canal}. Depois tenta em outro canal"
                    else if (fim > agora) { val m = (fim - agora) / 60_000L; "Ativo · ${m / 60}h${(m % 60).toString().padStart(2, '0')}" } else if (ligadoAuto(t)) "Inativo · compra na próxima leitura" else "Desligado"
                linha.addView(texto("${i + 1}º  ${NOME_TIPO[t]}  ·  $est", 14f, true, if (fim > agora) "#7DF0B0" else "#E8E4FF"))
                val bts = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                val p = "$t:${horasAuto(t)}"
                val preco = canais().mapNotNull { custo(it, p) }.minOrNull()
                fun mini(tx: String, f: () -> Unit) = Button(a).apply { text = tx; isAllCaps = false; textSize = 12f; setTextColor(Color.WHITE); minHeight = 0; minimumHeight = 0; setPadding(dp(10), dp(4), dp(10), dp(4)); background = GradientDrawable().apply { setColor(Color.parseColor("#2A2445")); cornerRadius = dp(8).toFloat() }; setOnClickListener { f() }; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) } }
                if (i > 0) bts.addView(mini("▲ subir") { subirAuto(t); desenhar() })
                bts.addView(mini("Pacote ${horasAuto(t)} h${if (preco != null) " · ${nf(preco)} pts" else ""}") {
                    val hs = listOf(1, 3, 5, 10)
                    AlertDialog.Builder(a).setTitle("Pacote de ${NOME_TIPO[t]}").setSingleChoiceItems(hs.map { "$it h" }.toTypedArray(), hs.indexOf(horasAuto(t))) { d, k -> mudarHorasAuto(t, hs[k]); d.dismiss(); desenhar() }.setNegativeButton("Cancelar", null).show()
                })
                linha.addView(bts)
                linha.addView(chave("Comprar ${NOME_TIPO[t]}", ligadoAuto(t)) { on -> ligarAuto(t, on); if (on) autoTick(); desenhar() })
                addView(linha)
            }
            if (a.qtdContas(ns) > 1) addView(botao("Usar em todas as contas", false) { a.boostEmTodas(ns) { if (it !== this@Plataforma) it.copiarAuto(this@Plataforma) }; android.widget.Toast.makeText(a, "⚡ Copiado para as outras contas.", android.widget.Toast.LENGTH_SHORT).show(); desenhar() })
            addView(texto("Os pontos vão primeiro para o 1º: um bônus de baixo só é comprado se sobrar ponto para renovar os de cima. O tempo de cada bônus vem do jogo.", 12f, false, "#8F88B8"))
        })

        // 🛒 Resgate manual: escolhe o pacote e pega em todas as lives com pontos (de todas as contas).
        if (logado) lista.addView(cartao().apply {
            addView(texto("🛒 RESGATE MANUAL", 11f, true, "#A9A2D4"))
            addView(botao("Boost: ${nomePacote(alvo)}  ▾", false) {
                AlertDialog.Builder(a).setTitle("Qual boost pegar?")
                    .setSingleChoiceItems(pacotes.map { nomePacote(it) }.toTypedArray(), pacotes.indexOf(alvo)) { d, i -> a.boostEmTodas(ns) { it.alvo = pacotes[i] }; d.dismiss(); desenhar() }
                    .setNegativeButton("Cancelar", null).show()
            })
            val n = a.prontosEmTodas(ns, alvo)
            addView(botao("Pegar em todas as lives${if (a.qtdContas(ns) > 1) " de todas as contas" else ""} ($n)", true) {
                var fila = 0
                a.boostEmTodas(ns) { fila += it.pegarBoosts(alvo) }
                android.widget.Toast.makeText(a, if (fila > 0) "🛒 Pegando ${nomePacote(alvo)} em $fila canais, um por vez." else "Nenhum canal com pontos para esse boost agora.", android.widget.Toast.LENGTH_SHORT).show()
                desenhar()
            }.apply { isEnabled = n > 0; alpha = if (n > 0) 1f else .5f })
            val st = listOfNotNull(boostOcupado?.let { "pegando em ${est(it).nome.ifBlank { it }}…" + if (filaBoost.isNotEmpty()) " · fila ${filaBoost.size}" else "" }, ultimoBoost?.let { "último: $it" })
            if (st.isNotEmpty()) addView(texto(st.joinToString("\n"), 12f, false, "#B7B0DD"))
        })

        val cs = canais()
        val ordem = cs.sortedWith(compareByDescending<String> { vigias.containsKey(it) }.thenByDescending { est(it).live }.thenByDescending { est(it).sub }.thenByDescending { est(it).pontos ?: -1 })
        val card = cartao()
        card.addView(texto("CANAIS OFICIAIS · ${cs.count { est(it).live }} AO VIVO", 11f, true, "#A9A2D4"))
        for (slug in ordem) card.addView(linhaCanal(slug))
        card.addView(texto("Toque no canal para abrir a loja (o chat) e resgatar à mão. Para pegar em todas de uma vez, use 🛒 Boosts. Segure o dedo para tirar o canal da lista.", 12f, false, "#8F88B8").apply { setPadding(0, dp(8), 0, 0) })
        lista.addView(card)

        val add = cartao()
        add.addView(texto("ADICIONAR CANAL", 11f, true, "#A9A2D4"))
        val campo = EditText(a).apply { hint = "nome do canal na $nome"; setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#6F6896")); isSingleLine = true }
        add.addView(campo)
        add.addView(botao("Adicionar", false) {
            val s = campo.text.toString().trim().lowercase().removePrefix("@").substringAfterLast("/")
            if (!slugOk.matches(s)) { android.widget.Toast.makeText(a, "Nome de canal inválido.", android.widget.Toast.LENGTH_SHORT).show(); return@botao }
            gravarCanais(cs + s); desenhar(); ler()
        })
        lista.addView(add)

        if (logado) lista.addView(cartao().apply {
            addView(botao("Abrir a $nome", false) { abrirSite(base, nome) })
            addView(botao("Sair da conta da $nome", false) {
                AlertDialog.Builder(a).setMessage("Sair da conta da $nome neste celular? As lives escondidas param.")
                    .setPositiveButton("Sair") { _, _ ->
                        vigias.keys.toList().forEach { pararVigia(it) }
                        cookies().removeAllCookies { cookies().flush(); a.runOnUiThread { logado = false; usuario = null; estado.values.forEach { it.pontos = null; it.ganho = 0 }; if (conta > 1) { api?.let { destruir(it) }; api = null; apiPronto = false }; desenhar() } }
                    }.setNegativeButton("Cancelar", null).show()
            })
        })
    }

    private fun linhaCanal(slug: String): View {
        val s = est(slug)
        val l = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9)) }
        val esq = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val vendo = vigias.containsKey(slug)
        esq.addView(texto((if (s.live) "● " else "○ ") + s.nome.ifBlank { slug } + (if (s.sub) "  ⭐ sub" else "") + (if (s.bau) "  🎁" else ""), 15f, true, if (s.live) (if (twitch) "#C9A8FF" else "#7DFF57") else "#8F88B8"))
        val sub = when {
            s.erro != null -> s.erro!!
            bauOcupado == slug -> "🎁 pegando o baú…"
            vendo && s.ultimoGanho > 0 && System.currentTimeMillis() - s.ultimoGanho < 13 * 60_000L -> "▶ assistindo · ganhando pontos"
            vendo -> "▶ assistindo · o 1º ponto leva uns 5 min"
            s.live -> "ao vivo · ${nf(s.viewers.toLong())} assistindo"
            else -> "offline"
        }
        esq.addView(texto(sub, 12f, false, "#8F88B8"))
        l.addView(esq, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val dir = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        dir.addView(texto(s.pontos?.let { nf(it) } ?: "—", 15f, true, "#FFD166").apply { gravity = Gravity.END })
        if (s.ganho > 0 && vendo) dir.addView(texto("+${nf(s.ganho)}", 12f, true, "#7DF0B0").apply { gravity = Gravity.END })
        l.addView(dir)
        l.setOnClickListener { abrirSite(loja(slug), "Loja · ${s.nome.ifBlank { slug }}") }
        l.setOnLongClickListener {
            AlertDialog.Builder(a).setMessage("Tirar ${s.nome.ifBlank { slug }} da lista?")
                .setPositiveButton("Tirar") { _, _ -> pararVigia(slug); gravarCanais(canais().filter { it != slug }); estado.remove(slug); organizar(); desenhar() }
                .setNegativeButton("Cancelar", null).show()
            true
        }
        return l
    }
}
