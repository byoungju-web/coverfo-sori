package com.coverfo.sori

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.Timer
import java.util.TimerTask

/**
 * v60 🟦 Gemini Live 연결 (서버 설정 SORI_ENGINE=gemini 일 때)
 *
 * · SoriService 는 예전처럼 OpenAI 모양으로 보내고 받는다. 이 통로가 그 사이에서 Gemini 모양으로 바꿔 준다.
 *   (okhttp WebSocket 처럼 보이게 만들어서 SoriService 의 ws?.send(...) 코드를 그대로 씀)
 * · 마이크: OpenAI 용 24kHz PCM → 16kHz 로 줄여서 보냄 · 목소리: Gemini 24kHz PCM → 그대로 재생 줄로
 * · Gemini 는 약 10분마다 연결을 바꾸라고 알려 줌(goAway) → 새 임시 키로 이어서 다시 연결 (대화 이어 하기 표)
 */
class GemLink(
    private val http: OkHttpClient,
    private val outer: WebSocketListener,
    firstToken: String,
    setup: JSONObject,
    private val newToken: () -> String?,
    private val note: (String) -> Unit
) : WebSocket {
    companion object {
        private val URLS = arrayOf(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained?access_token=",
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained?access_token="
        )
        /* 설정 모양 · 주소 차례 (거절되면 다음 것으로) */
        private val TRIES = arrayOf(intArrayOf(0, 0), intArrayOf(0, 1), intArrayOf(1, 0), intArrayOf(2, 0))
    }

    private val lock = Any()
    private val variants: List<JSONObject> = makeVariants(setup)
    private var ti = 0
    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var opened = false
    @Volatile private var closed = false
    @Volatile private var swapping = false
    @Volatile private var muted = false
    private var handle = ""
    private var recon = 0
    private var lastResp: Response? = null
    private val names = HashMap<String, String>()
    private var uIn: StringBuilder? = null
    private var inResp = false
    private val aT = StringBuilder()
    private var timer: Timer? = null
    /* 24k → 16k 줄이기 상태 */
    private var carry = ShortArray(0)
    private var pos = 0.0

    init { open(firstToken) }

    private fun makeVariants(setup: JSONObject): List<JSONObject> {
        val a = JSONObject(setup.toString())
        val b = JSONObject(setup.toString())
        val gc = b.optJSONObject("generationConfig")
        b.remove("generationConfig")
        b.put("responseModalities", gc?.optJSONArray("responseModalities") ?: org.json.JSONArray().put("AUDIO"))
        gc?.optJSONObject("speechConfig")?.let { b.put("speechConfig", it) }
        val c = JSONObject(setup.toString())
        c.optJSONObject("generationConfig")?.remove("speechConfig")
        c.remove("contextWindowCompression")
        return listOf(a, b, c)
    }

    private fun open(tok: String) {
        if (closed) return
        val p = TRIES[minOf(ti, TRIES.size - 1)]
        val cur = JSONObject(variants[p[0]].toString())
        if (handle.isNotEmpty()) cur.put("sessionResumption", JSONObject().put("handle", handle))
        val req = try { Request.Builder().url(URLS[p[1]] + URLEncoder.encode(tok, "UTF-8")).build() } catch (e: Exception) { fail("Gemini 주소 오류"); return }
        val inner = Inner(cur)
        http.newWebSocket(req, inner)
        /* 12초 안에 준비가 안 되면 실패로 보고 다음 방법으로 */
        timer?.cancel()
        val t = Timer(true)
        timer = t
        t.schedule(object : TimerTask() {
            override fun run() { if (!ready && !closed) inner.sock?.cancel() }
        }, 12_000)
    }

    private inner class Inner(val cur: JSONObject) : WebSocketListener() {
        @Volatile var sock: WebSocket? = null
        @Volatile var mine = false
        @Volatile var done = false
        override fun onOpen(webSocket: WebSocket, response: Response) {
            sock = webSocket
            if (closed) { try { webSocket.close(1000, null) } catch (e: Exception) { }; return }
            val old = ws
            ws = webSocket; mine = true; ready = false; lastResp = response
            try { webSocket.send(JSONObject().put("setup", cur).toString()) } catch (e: Exception) { }
            if (old != null && old !== webSocket) try { old.close(1000, "swap") } catch (e: Exception) { }
        }
        override fun onMessage(webSocket: WebSocket, text: String) { if (webSocket === ws) onMsg(text) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { if (webSocket === ws) onMsg(bytes.utf8()) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            try { webSocket.close(1000, null) } catch (e: Exception) { }
            ended(this, webSocket, "$reason ($code)")
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { ended(this, webSocket, "$reason ($code)") }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            sock = webSocket
            ended(this, webSocket, (t.message ?: "연결 실패") + (response?.let { " (${it.code})" } ?: ""))
        }
    }

    private fun ended(inner: Inner, w: WebSocket, why: String) {
        synchronized(lock) {
            if (closed || inner.done) return
            inner.done = true
            if (inner.mine && w !== ws) return   /* 바꾸기 전 옛 연결이 닫힌 것 */
            if (!ready && handle.isEmpty() && !swapping) {
                ti++
                if (ti < TRIES.size) { note("🟦 Gemini 다시 시도 $ti · $why"); later { newToken()?.let { open(it) } ?: fail("Gemini 임시 키를 받지 못했어요") }; return }
                fail("Gemini 연결 실패: $why"); return
            }
            if (swapping && !ready) { swapping = false; reconnect(); return }
            if (handle.isNotEmpty()) { reconnect(); return }
            fail("연결이 끊겼어요 · $why")
        }
    }

    private fun later(f: () -> Unit) { Thread { try { f() } catch (e: Exception) { fail("Gemini 오류: ${e.message}") } }.start() }

    private fun reconnect() {
        if (closed || swapping) return
        recon++
        if (recon > 12) { fail("연결이 끊겼어요"); return }
        swapping = true; ready = false
        later { newToken()?.let { open(it) } ?: fail("Gemini 다시 연결 임시 키를 받지 못했어요") }
    }

    private fun fail(msg: String) {
        if (closed) return
        closed = true
        cleanup()
        outer.onFailure(this, Exception(msg), null)
    }

    private fun cleanup() {
        timer?.cancel(); timer = null
        val w = ws
        ws = null
        try { w?.close(1000, "bye") } catch (e: Exception) { }
    }

    /* ── Gemini → OpenAI 모양 ── */
    private fun emit(o: JSONObject) { try { outer.onMessage(this, o.toString()) } catch (e: Exception) { } }
    private fun startResp() { if (!inResp) { inResp = true; aT.setLength(0); emit(JSONObject().put("type", "response.created")) } }
    private fun endResp() {
        if (!inResp) return
        if (aT.isNotEmpty()) emit(JSONObject().put("type", "response.output_audio_transcript.done").put("transcript", aT.toString()))
        emit(JSONObject().put("type", "response.done"))
        inResp = false; aT.setLength(0)
    }
    private fun flushUser() {
        val u = uIn ?: return
        uIn = null
        val t = u.toString().trim()
        if (t.isNotEmpty()) emit(JSONObject().put("type", "conversation.item.input_audio_transcription.completed").put("transcript", t))
    }

    private fun onMsg(text: String) {
        val m = try { JSONObject(text) } catch (e: Exception) { return }
        if (m.has("setupComplete") && !ready) {
            timer?.cancel(); timer = null
            ready = true
            val first = !opened
            opened = true
            swapping = false
            if (first) lastResp?.let { outer.onOpen(this, it) }
            return
        }
        m.optJSONObject("sessionResumptionUpdate")?.let { su ->
            val h = su.optString("newHandle")
            if (su.optBoolean("resumable") && h.isNotEmpty()) handle = h
        }
        if (m.has("goAway")) { reconnect(); return }
        val sc = m.optJSONObject("serverContent")
        if (sc != null) {
            val it1 = sc.optJSONObject("inputTranscription")?.optString("text") ?: ""
            if (it1.isNotEmpty()) { val u = uIn ?: StringBuilder().also { uIn = it }; u.append(it1) }
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { ps ->
                for (i in 0 until ps.length()) {
                    val p = ps.optJSONObject(i) ?: continue
                    if (p.optBoolean("thought")) continue
                    val d = p.optJSONObject("inlineData")?.optString("data") ?: ""
                    if (d.isNotEmpty()) {
                        flushUser(); startResp()
                        if (!muted) emit(JSONObject().put("type", "response.output_audio.delta").put("delta", d))
                    }
                }
            }
            val ot = sc.optJSONObject("outputTranscription")?.optString("text") ?: ""
            if (ot.isNotEmpty()) {
                flushUser(); startResp()
                if (!muted) { aT.append(ot); emit(JSONObject().put("type", "response.output_audio_transcript.delta").put("delta", ot)) }
            }
            /* 말을 끊었을 때: 앱은 speech_started 를 받으면 재생 중인 목소리를 멈춘다 */
            if (sc.optBoolean("interrupted")) { emit(JSONObject().put("type", "input_audio_buffer.speech_started")); endResp(); muted = false }
            if (sc.optBoolean("turnComplete")) { flushUser(); endResp(); muted = false }
        }
        m.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { fcs ->
            flushUser(); startResp()
            for (i in 0 until fcs.length()) {
                val fc = fcs.optJSONObject(i) ?: continue
                val id = fc.optString("id"); val nm = fc.optString("name")
                names[id] = nm
                emit(JSONObject().put("type", "response.function_call_arguments.done").put("name", nm).put("call_id", id)
                    .put("arguments", (fc.optJSONObject("args") ?: JSONObject()).toString()))
            }
        }
    }

    /* ── OpenAI 모양 → Gemini ── */
    private fun wsSend(o: JSONObject): Boolean = try { ws?.send(o.toString()) ?: false } catch (e: Exception) { false }

    private fun toResp(out: String): JSONObject {
        val t = out.trim()
        if (t.startsWith("{")) try { return JSONObject(t) } catch (e: Exception) { }
        return JSONObject().put("result", out)
    }

    /* 24kHz → 16kHz (1.5 칸마다 한 칸 · 사이는 이어서 계산) */
    private fun to16k(b: ByteArray): ByteArray {
        val n = b.size / 2
        val s = ShortArray(carry.size + n)
        System.arraycopy(carry, 0, s, 0, carry.size)
        for (i in 0 until n) s[carry.size + i] = ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort()
        val out = ByteArrayOutputStream(n)
        var x = pos
        while (x + 1 < s.size) {
            val i = x.toInt()
            val fr = x - i
            val v = (s[i] + (s[i + 1] - s[i]) * fr).toInt().coerceIn(-32768, 32767)
            out.write(v and 0xff); out.write((v shr 8) and 0xff)
            x += 1.5
        }
        val keep = minOf(x.toInt(), s.size)
        carry = s.copyOfRange(keep, s.size)
        pos = x - keep
        return out.toByteArray()
    }

    override fun send(text: String): Boolean {
        val ev = try { JSONObject(text) } catch (e: Exception) { return false }
        when (ev.optString("type")) {
            "input_audio_buffer.append" -> {
                if (!ready) return true
                val pcm = try { Base64.decode(ev.optString("audio"), Base64.DEFAULT) } catch (e: Exception) { return true }
                val o = to16k(pcm)
                if (o.isNotEmpty()) wsSend(JSONObject().put("realtimeInput", JSONObject().put("audio",
                    JSONObject().put("data", Base64.encodeToString(o, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000"))))
            }
            "conversation.item.create" -> {
                val item = ev.optJSONObject("item") ?: return true
                when (item.optString("type")) {
                    "function_call_output" -> {
                        val id = item.optString("call_id")
                        val fr = JSONObject().put("id", id).put("name", names[id] ?: "").put("response", toResp(item.optString("output")))
                        wsSend(JSONObject().put("toolResponse", JSONObject().put("functionResponses", org.json.JSONArray().put(fr))))
                    }
                    "message" -> {
                        val cs = item.optJSONArray("content")
                        val sb = StringBuilder()
                        if (cs != null) for (i in 0 until cs.length()) cs.optJSONObject(i)?.optString("text")?.let { t -> sb.append(t) }
                        if (sb.isEmpty()) return true
                        muted = false
                        val tx = if (item.optString("role") == "system") "[App note — not said by the user. Tell the user about it briefly.] $sb" else sb.toString()
                        wsSend(JSONObject().put("realtimeInput", JSONObject().put("text", tx)))
                    }
                }
            }
            "response.cancel", "output_audio_buffer.clear" -> muted = true
            /* response.create · session.update 등: Gemini 는 도구 답·글을 받으면 스스로 이어서 말함 */
        }
        return true
    }

    override fun send(bytes: ByteString): Boolean = false
    override fun request(): Request = ws?.request() ?: Request.Builder().url("https://generativelanguage.googleapis.com/").build()
    override fun queueSize(): Long = ws?.queueSize() ?: 0L
    override fun close(code: Int, reason: String?): Boolean {
        synchronized(lock) { if (closed) return false; closed = true; cleanup() }
        return true
    }
    override fun cancel() { close(1000, null) }
}
