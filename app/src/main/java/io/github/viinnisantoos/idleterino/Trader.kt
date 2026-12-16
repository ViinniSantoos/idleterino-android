package io.github.viinnisantoos.idleterino

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * 📈 TRADER NO CELULAR (16/12/2026): a aba que mostra a MESMA tela do Trader do PC (assets/trader/), roda o motor dele e
 * fala com a conta principal (⭐). O código do Trader vem criptografado no app (assets/trader/trader-codigo.idlcode) e só
 * abre na página do Trader com a licença do nick (teste, mensal ou vitalício — a mesma loja e o mesmo Pix do PC).
 *
 * O que o app faz por ela (o que no PC é o Node):
 *  · guarda os arquivos do Trader (licença, configuração, achados, preços) na pasta PRIVADA do app (files/trader);
 *  · busca na internet SÓ a loja do Premium, a hora do jogo e os dados do precificador (a página do jogo não deixa);
 *  · roda na conta principal o que o motor pede (executeJavaScript do PC) e devolve a resposta.
 * A ponte só aceita a página do Trader (https://appassets.androidplatform.net, quadro principal), nunca o jogo.
 */
@SuppressLint("SetJavaScriptEnabled")
class Trader(private val act: MainActivity, private val principal: () -> WebView?) {
    private val pasta = File(act.filesDir, "trader")
    private val laco = Handler(Looper.getMainLooper())
    private var porta: JavaScriptReplyProxy? = null
    // Pedidos à conta principal esperando a resposta do jogo: id -> quem pediu.
    private val esperando = HashMap<Int, JavaScriptReplyProxy>()
    private val carregador = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(act)).build()

    val web: WebView = WebView(act).apply {
        setBackgroundColor(Color.parseColor("#0B0A16"))
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        val s = settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setSupportMultipleWindows(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setGeolocationEnabled(false)
        s.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setDownloadListener { _, _, _, _, _ -> }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? = carregador.shouldInterceptRequest(req.url)
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (req.url.host == HOST) return false
                act.abrirFora(req.url.toString()); return true
            }
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                laco.postDelayed({ act.recriarTrader() }, 1500); return true
            }
        }
        WebViewCompat.addWebMessageListener(this, "IdleterinoTrader", setOf("https://$HOST")) { _: WebView, msg: WebMessageCompat, origem: Uri, doQuadroPrincipal: Boolean, resposta: JavaScriptReplyProxy ->
            if (!doQuadroPrincipal || origem.host != HOST) return@addWebMessageListener
            porta = resposta
            val j = try { JSONObject(msg.data ?: return@addWebMessageListener) } catch (_: Exception) { return@addWebMessageListener }
            pedido(j.optInt("id"), j.optString("acao"), j.optJSONObject("dados") ?: JSONObject(), resposta)
        }
        loadUrl("https://$HOST/assets/trader/index.html")
    }

    private fun responder(p: JavaScriptReplyProxy, id: Int, valor: Any?) {
        val t = JSONObject().put("id", id).put("valor", valor ?: JSONObject.NULL).toString()
        laco.post { try { p.postMessage(t) } catch (_: Exception) {} }
    }

    private fun pedido(id: Int, acao: String, d: JSONObject, p: JavaScriptReplyProxy) {
        when (acao) {
            "iniciar" -> thread { responder(p, id, JSONObject().put("arquivos", lerTudo()).put("versao", act.packageManager.getPackageInfo(act.packageName, 0).versionName)) }
            "gravar" -> { val f = arquivo(d.optString("nome")); val t = d.optString("texto"); thread { responder(p, id, f != null && gravar(f, t)) } }
            "apagar" -> { arquivo(d.optString("nome"))?.delete(); responder(p, id, true) }
            "http" -> { val u = d.optString("url"); val m = d.optString("metodo", "GET"); val c = if (d.isNull("corpo")) null else d.optString("corpo"); thread { responder(p, id, http(u, m, c)) } }
            "codigo" -> thread { responder(p, id, try { act.assets.open("trader/trader-codigo.idlcode").bufferedReader(Charsets.UTF_8).use { it.readText() } } catch (_: Exception) { null }) }
            "exec" -> exec(id, d.optString("js"), p)
            "abrirAnuncio" -> {
                val n = d.optLong("id")
                if (n <= 0) { responder(p, id, JSONObject().put("erro", "Link de anúncio inválido.")); return }
                act.irParaPrincipal()
                exec(id, abrirAnuncioJs(n), p)
            }
            "recarregarPrincipal" -> { principal()?.reload(); responder(p, id, true) }
            "aviso" -> { Avisos.mostrar(act, d.optString("titulo").take(120), d.optString("texto").take(400), "trader"); responder(p, id, true) }
            "copiar" -> {
                (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Idleterino", d.optString("texto").take(5000)))
                responder(p, id, true)
            }
            else -> responder(p, id, null)
        }
    }

    // ---------------- a conta principal ----------------
    /** Roda na página da conta principal e a resposta volta pela ponte do jogo ("TR:<id>:<json>", ver [resultado]). */
    private fun exec(id: Int, js: String, p: JavaScriptReplyProxy) {
        val w = principal() ?: run { laco.post { try { p.postMessage("R$id:null") } catch (_: Exception) {} }; return }
        esperando[id] = p
        val codigo = "(function(){var P=window.IdleterinoApp;function R(t){try{if(P)P.postMessage('TR:$id:'+t)}catch(e){}}" +
            "try{Promise.resolve((function(){return (\n$js\n);})()).then(function(v){var t;try{t=JSON.stringify(v===undefined?null:v)}catch(e){t=null}R(t==null?'null':t)},function(){R('null')})}catch(e){R('null')}return 1})()"
        // Erro de sintaxe (ou a página sem o jogo): o navegador devolve null na hora; responde null sem esperar.
        w.evaluateJavascript(codigo) { r -> if (r != "1") esperando.remove(id)?.let { q -> try { q.postMessage("R$id:null") } catch (_: Exception) {} } }
    }

    /** A resposta do jogo (só da conta principal: quem chama confere). Repassa sem abrir o JSON (pode ser grande). */
    fun resultado(t: String) {
        val i = t.indexOf(':', 3)
        if (i < 0) return
        val id = t.substring(3, i).toIntOrNull() ?: return
        val p = esperando.remove(id) ?: return
        try { p.postMessage("R$id:" + t.substring(i + 1)) } catch (_: Exception) {}
    }

    /** A notificação do Trader foi tocada: a aba abre e a tela vai para o Trader. */
    fun abrirTela() { porta?.let { p -> try { p.postMessage("{\"evento\":\"abrirTrader\"}") } catch (_: Exception) {} } }

    // O mesmo do PC (pokeidle.js › abrirAnuncio): sai do ULTRA se estiver e clica num link de anúncio do chat do jogo.
    private fun abrirAnuncioJs(n: Long) = "(async () => { const dorme = (ms) => new Promise((r) => setTimeout(r, ms));" +
        " for (let i = 0; i < 60; i++) { const box = document.getElementById('chat-msgs');" +
        " if (box && document.querySelector('.menu-topo')) {" +
        " const sair = document.documentElement.classList.contains('modo-ultra') && document.getElementById('ultra-sair');" +
        " if (sair) { sair.click(); await dorme(700); }" +
        " const b = document.createElement('button'); b.type = 'button'; b.className = 'm-anuncio-link';" +
        " b.dataset.anuncio = '$n'; b.style.display = 'none'; box.appendChild(b); b.click(); b.remove(); return { ok: true }; }" +
        " await dorme(250); } return { erro: 'O jogo ainda está carregando. Toque no link de novo em instantes.' }; })()"

    // ---------------- arquivos (só dentro de files/trader) ----------------
    private fun arquivo(nome: String): File? {
        if (!Regex("^[A-Za-z0-9_.-]{1,80}(/[A-Za-z0-9_.-]{1,80})?$").matches(nome) || nome.split('/').any { it.startsWith(".") }) return null
        return File(pasta, nome)
    }
    private fun gravar(f: File, t: String): Boolean = try {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(t, Charsets.UTF_8)
        if (!tmp.renameTo(f)) { f.writeText(t, Charsets.UTF_8); tmp.delete() }
        true
    } catch (_: Exception) { false }
    private fun lerTudo(): JSONObject {
        val o = JSONObject()
        if (!pasta.isDirectory) return o
        pasta.walkTopDown().maxDepth(2).filter { it.isFile && !it.name.endsWith(".tmp") && it.length() < 40L * 1024 * 1024 }.forEach { f ->
            try { o.put(f.relativeTo(pasta).invariantSeparatorsPath, f.readText(Charsets.UTF_8)) } catch (_: Exception) {}
        }
        return o
    }

    // ---------------- internet: só estes endereços ----------------
    private fun http(url: String, metodo: String, corpo: String?): JSONObject {
        val ok = url.startsWith("https://idleterino-loja.idleterino.workers.dev/") ||
            (url.startsWith("https://briaoale.github.io/tools/") && metodo == "GET") ||
            (url == "https://pokeidle.io/" && metodo == "HEAD")
        if (!ok || metodo !in setOf("GET", "POST", "HEAD")) return JSONObject().put("erro", "Endereço não permitido.")
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = metodo
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.useCaches = false
            c.setRequestProperty("Cache-Control", "no-store")
            if (corpo != null && metodo == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
            }
            val st = c.responseCode
            val txt = if (metodo == "HEAD") "" else try { (if (st < 400) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "" } catch (_: Exception) { "" }
            val r = JSONObject().put("status", st).put("corpo", txt).put("data", c.getHeaderField("Date") ?: JSONObject.NULL)
            c.disconnect()
            r
        } catch (e: Exception) { JSONObject().put("erro", "Sem conexão.") }
    }

    fun destruir() { esperando.clear(); (web.parent as? android.view.ViewGroup)?.removeView(web); web.destroy() }

    companion object {
        const val HOST = "appassets.androidplatform.net"
        /** Já tem licença guardada (o Trader abre junto com o app, para seguir comprando sem abrir a aba). */
        fun temLicenca(c: Context) = File(c.filesDir, "trader/licencas").listFiles()?.any { it.name.endsWith(".json") && it.name != "estado.json" } == true
    }
}
