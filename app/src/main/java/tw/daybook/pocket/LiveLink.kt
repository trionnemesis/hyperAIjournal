package tw.daybook.pocket

import tw.daybook.memory.Delivery
import tw.daybook.memory.Mode
import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Handler
import android.os.Looper
import android.webkit.*
import android.widget.FrameLayout
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Either a fixed HTTPS deployment or the existing ADB loopback. No retry or implicit fallback. */
internal object Gateway {
    private const val BASE = "http://127.0.0.1:47521/"
    fun register(pin:String) {
        require(DeviceIdentity.available && Regex("[0-9]{12}").matches(pin))
        val body=JSONObject().put("pin",pin).put("publicKey",DeviceIdentity.publicKey())
        check(post("pair",null,null,body,true).getBoolean("registered"))
    }
    suspend fun exchange(code:String,sdp:String):JSONObject {
        if(code==DeviceIdentity.PRIVATE){
            val proof=DeviceIdentity.sign(sdp)
            currentCoroutineContext().ensureActive()
            val grant=post("grant",null,null,JSONObject().put("time",proof.time)
                .put("nonce",proof.nonce).put("digest",proof.digest).put("signature",proof.signature),true)
            val token=grant.getString("token")
            require(token.matches(Regex("[a-f0-9]{48}")) && grant.getInt("expiresIn")==45)
            currentCoroutineContext().ensureActive()
            return post("session","Authorization","Bearer $token",JSONObject().put("sdp",sdp),true).also {
                val answer=it.getString("sdp")
                require(answer.startsWith("v=0") && answer.length<=65536)
                require(it.getString("ticket").matches(Regex("[a-f0-9]{48}")))
            }
        }
        require(Regex("[0-9]{8}").matches(code) && sdp.length <= 65536)
        return post("session","X-Daybook-Pair",code,JSONObject().put("sdp",sdp)).also {
            val answer=it.getString("sdp")
            require(answer.startsWith("v=0") && answer.length<=65536)
        }
    }
    fun decide(ticket:String,turn:Int,text:String,remote:Boolean):DecisionAnswer {
        require(ticket.matches(Regex("[a-f0-9]{48}")) && text.length in 1..240)
        val answer=post("decision",if(remote)"Authorization" else "X-Daybook-Ticket",
            if(remote)"Bearer $ticket" else ticket,JSONObject().put("turn",turn).put("text",text),remote)
        val fields=answer.keys().asSequence().toSet()
        if(fields!=setOf("intent") && fields!=setOf("intent","diagnostic"))
            return DecisionAnswer.parse(null,"invalid")
        val reason=if(answer.has("diagnostic"))answer.opt("diagnostic") as? String ?: "invalid" else null
        return DecisionAnswer.parse(answer.opt("intent") as? String,reason)
    }
    private fun post(path:String,header:String?,code:String?,data:JSONObject,remote:Boolean=false):JSONObject {
        val root=if(remote){require(DeviceIdentity.available);DeviceIdentity.origin+"/"}else BASE
        val bytes=data.toString().toByteArray()
        val request = URL(root+path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            request.requestMethod = "POST"
            request.instanceFollowRedirects = false
            request.connectTimeout = if(remote)6500 else 3000
            request.readTimeout = 18000
            request.useCaches = false
            request.doOutput = true
            request.setFixedLengthStreamingMode(bytes.size)
            request.setRequestProperty("Content-Type", "application/json")
            if(header!=null)request.setRequestProperty(header,requireNotNull(code))
            if(!remote && path=="session")request.setRequestProperty("X-Daybook-Hybrid","1")
            request.outputStream.use { it.write(bytes) }
            val status = request.responseCode
            if (status != (if(path=="session")201 else 200)) throw GatewayFailure(status)
            val answer = request.inputStream.bufferedReader().use {
                val chars = CharArray(8192)
                val body = StringBuilder()
                while (true) {
                    val n = it.read(chars)
                    if (n < 0) break
                    require(body.length + n <= 98304)
                    body.append(chars, 0, n)
                }
                JSONObject(body.toString())
            }
            return answer
        } finally { request.disconnect() }
    }
}
internal class GatewayFailure(val status: Int) : Exception()

/** No addJavascriptInterface, no remote pages, no universal file access. */
internal class LiveLink(
    private val host: FrameLayout,
    private val code: String,
    private val onReady: () -> Unit,
    private val onWords: (Fragment) -> Unit,
    private val onEnd: (String,Boolean) -> Unit,
    private val localFixture: Boolean = false,
    private val onState:(String,Long)->Unit={_,_->}
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val web = WebView(host.context)
    private var port: WebMessagePort? = null
    private var done = false
    private var finishing = false
    private var offered = false
    private var ticket=""
    private var turn=0
    private var active = false
    fun microphone(pause:Boolean){
        if(active && !done && !finishing)send(JSONObject().put("kind",if(pause)"pause" else "resume"))
    }
    fun share(delivery:Delivery):Boolean {
        if(!active || done || finishing || port==null)return false
        val kind=if(delivery.mode==Mode.LIVE)"shareLive" else "share"
        return runCatching {
            send(JSONObject().put("kind",kind).put("text",delivery.text).put("sequence",delivery.id))
        }.isSuccess
    }
    val decisionAvailable get()=active && !done && !finishing && ticket.isNotEmpty() && turn<12
    suspend fun decision(text:String):DecisionAnswer {
        check(decisionAvailable && !LiveIntent.protectedText(text))
        val key=ticket
        val n=++turn
        return withContext(Dispatchers.IO){Gateway.decide(key,n,text,code==DeviceIdentity.PRIVATE)}
    }
    private val origin = "https://appassets.androidplatform.net".toUri()
    private val hardStop = Runnable { finish("timeout",false) }
    private val timeLimit = Runnable { stop() }

    @SuppressLint("SetJavaScriptEnabled")
    fun connect() {
        host.addView(web, FrameLayout.LayoutParams(1,1))
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(req: PermissionRequest) {
                val allowed = req.origin.scheme == origin.scheme && req.origin.authority == origin.authority &&
                    req.resources.contentEquals(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) &&
                    host.context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (!done && !finishing && allowed) req.grant(req.resources) else req.deny()
            }
            override fun onConsoleMessage(message: ConsoleMessage) = true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                WebResourceResponse("text/plain","utf-8","".byteInputStream())
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                finish("webrtc",false)
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (done || port!=null || url != "$origin/") return
                val pair = view.createWebMessageChannel()
                port = pair[0]
                pair[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage) {
                        if (done) return
                        try {
                            require(message.data.length <= 98304)
                            event(JSONObject(message.data))
                        } catch (_: Exception) { finish("event",false) }
                    }
                })
                view.postWebMessage(WebMessage("daybook",arrayOf(pair[1])),origin)
            }
        }
        fun asset(path: String) = host.resources.assets.open(path).bufferedReader().use { it.readText() }
        val script = (if (localFixture) asset("rtc-test.js") else "") + "\n" + asset("rtc.js")
        val html = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; media-src blob:; base-uri 'none'; form-action 'none'"><script>$script</script>"""
        web.loadDataWithBaseURL("$origin/", html,"text/html","UTF-8",null)
        main.postDelayed(hardStop,40000)
    }
    private fun event(json: JSONObject) {
        when (json.getString("kind")) {
            "offer" -> {
                require(!offered && !finishing)
                offered = true
                val sdp = json.getString("sdp")
                scope.launch {
                    try {
                        val answer = withContext(Dispatchers.IO) { Gateway.exchange(code,sdp) }
                        if (!done && !finishing) {
                            ticket=answer.optString("ticket")
                            send(JSONObject().put("kind","answer").put("sdp",answer.getString("sdp")))
                        }
                    } catch (e: GatewayFailure) {
                        finish(when (e.status) { 403 -> "pair"; 429 -> "quota"; 502 -> "service"; 503 -> "setup"; else -> "gateway" }, false)
                    } catch (_: Exception) { finish("gateway", false) }
                }
            }
            "paused","resumed" -> if(active && !finishing)onState(json.getString("kind"),0)
            "shared","pending","unconfirmed" -> if(active && !finishing)onState(json.getString("kind"),json.getLong("sequence"))
            "started" -> {
                if (active || finishing) return
                active = true
                main.removeCallbacks(hardStop)
                main.postDelayed(timeLimit,300000)
                onReady()
            }
            "fragment" -> onWords(Fragment(json.getString("id"),json.getBoolean("user"),
                json.getLong("start"),json.getLong("end"),json.getString("text")))
            "end" -> finish(json.getString("reason"), json.getBoolean("confirmed"))
        }
    }
    private fun send(body: JSONObject) { port?.postMessage(WebMessage(body.toString())) }
    fun stop() {
        if (done || finishing) return
        finishing = true
        if (port == null) return finish("cancelled",false)
        main.removeCallbacks(hardStop)
        main.postDelayed(hardStop,9000)
        runCatching { send(JSONObject().put("kind","stop")) }.onFailure { finish("transport",false) }
    }
    fun abort(reason: String = "background") = finish(reason,false)
    private fun finish(reason: String, confirmed: Boolean) {
        if (done) return
        done = true
        ticket=""
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        runCatching { port?.close() }
        host.removeView(web)
        web.destroy()
        onEnd(reason,confirmed)
    }
}
