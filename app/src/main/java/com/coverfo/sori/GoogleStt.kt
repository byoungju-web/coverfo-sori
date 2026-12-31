package com.coverfo.sori

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * v16 🎙 대화 받아쓰기를 폰 기본 음성 인식(구글)으로 — coverfo 웹(크롬)의 🎙 마이크와 같은 엔진.
 * · 한 마디가 끝날 때마다 글자로 받아 → SoriService 가 그 글자를 음성 대화(OpenAI)에 '글'로 넘기고 목소리로 대답을 듣는다.
 * · 소리가 말하는 동안은 듣기를 잠깐 멈춘다(hold) — 스피커 소리를 내 말로 받아쓰지 않게.
 * · 이 폰에서 쓸 수 없으면(음성 인식 앱 없음 · 권한 · 계속 오류) onFatal → 예전 방식(소리를 그대로 보내기)으로 돌아간다.
 * · 모든 호출은 메인 스레드에서.
 */
class GoogleStt(private val ctx: Context, private val lang: String, private val cb: Cb) : RecognitionListener {

    interface Cb {
        fun onReady() {}              // v61 폰이 듣기 시작함 (이제 말해도 됨)
        fun onBegin()                 // 말하기 시작
        fun onText(text: String)      // 한 마디 받아쓰기 끝
        fun onFatal(why: String)      // 이 폰에서는 쓸 수 없음 → 예전 방식으로
        fun onPause() {}              // v44 ⏸ 한 번 들었는데 말이 없어 듣기를 쉼 (누르면 다시)
        fun onResume() {}             // v44 ▶ 쉬던 듣기를 다시 켬
    }

    companion object {
        fun available(ctx: Context): Boolean = try { SpeechRecognizer.isRecognitionAvailable(ctx) } catch (e: Exception) { false }

        /** 화면 언어(ko·en…) → 받아쓰기 언어 (ko-KR …) */
        fun langTag(code: String): String {
            val c = code.trim()
            if (c.contains('-')) return c
            return when (c.lowercase()) {
                "", "ko" -> "ko-KR"
                "en" -> "en-US"
                "ja" -> "ja-JP"
                "zh" -> "zh-CN"
                "th" -> "th-TH"
                "vi" -> "vi-VN"
                else -> c
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var on = false
    private var held = false
    private var listening = false
    private var errs = 0
    private var gotAny = false
    /* v44 ⏸ 한 번만 켜기: 계속 켜 두지 않는다 — 한 번 듣고(말이 없거나 한 마디 받아쓴 뒤) 쉬었다가,
       소리 대답이 끝날 때(hold → false) 또는 아이콘·캐릭터를 누를 때(kick) 다시 한 번만 켠다. 켜는 횟수가 줄어 '틱'도 준다 */
    var paused = false
        private set
    private var noted = false
    private val pauseNote = Runnable { if (on && paused && !held && !listening) { noted = true; cb.onPause() } }

    private fun pause() {
        paused = true
        main.removeCallbacks(go)
        main.removeCallbacks(pauseNote)
        main.postDelayed(pauseNote, 1500)          // 바로 대답이 시작되면(hold) 쉼 표시 안 함
    }

    private fun unpause() {
        paused = false
        main.removeCallbacks(pauseNote)
        if (noted) { noted = false; cb.onResume() }
    }

    /** v44 쉬는 중이면 지금 다시 한 번 듣기 (아이콘·캐릭터 누름) */
    fun kick() {
        if (!on || held || listening) return
        unpause()
        next(0)
    }

    /** h: 처음부터 멈춘 채로 시작 (소리가 말하는 중 등) */
    fun start(h: Boolean) {
        if (on) return
        on = true
        held = h
        paused = false; noted = false
        create()
        if (!h) next(0)
    }

    fun stop() {
        on = false
        listening = false
        main.removeCallbacks(go)
        main.removeCallbacks(fire)
        main.removeCallbacks(again)
        main.removeCallbacks(pauseNote)
        BeepMute.mute(ctx, 2500)   /* v64 🔇 소리를 닫을 때 나는 틱 — 끊기 전에 먼저 끔 (전에는 끄지 않았음) */
        try { sr?.cancel() } catch (e: Exception) { }
        try { sr?.destroy() } catch (e: Exception) { }
        sr = null
        BeepMute.release(1200)   /* v41 · v64 0.3→1.2초 */
    }

    /** true: 잠깐 멈춤(소리가 말하는 중) · false: 다시 듣기 */
    fun hold(h: Boolean) {
        if (!on || held == h) return
        held = h
        if (h) {
            main.removeCallbacks(go)
            main.removeCallbacks(fire)
            main.removeCallbacks(again)
            main.removeCallbacks(pauseNote)
            if (listening) {
                listening = false
                BeepMute.mute(ctx, 2000)   /* v41 멈출 때 나는 틱 소리도 */
                try { sr?.cancel() } catch (e: Exception) { }
                BeepMute.release(1000)
            }
        } else { unpause(); next(350) }   /* v44 대답이 끝나면 한 번 켜기 */
    }

    private fun create() {
        try { sr?.destroy() } catch (e: Exception) { }
        sr = try { SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(this) } } catch (e: Exception) { null }
    }

    /* v54 대답을 기다리다 대답이 없으면 다시 듣기 */
    private val again = Runnable { if (on && !held && !listening && !paused) next(0) }

    private fun next(ms: Long) {
        main.removeCallbacks(go)
        main.postDelayed(go, ms)
    }

    private val go = Runnable {
        if (!on || held || listening || paused) return@Runnable
        val s = sr ?: run { cb.onFatal("no recognizer"); return@Runnable }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)   /* v38 고른 언어로만 받아쓰기 */
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
        BeepMute.mute(ctx, 3000)   /* v41 🔇 듣기 시작 '틱' 소리 끄기 (준비되면 곧 되돌림) */
        listening = true
        ask = Pair(s, i)
        main.removeCallbacks(fire)
        main.postDelayed(fire, 60)   /* v64 소리가 꺼진 뒤에 켜기 (0.06초) */
    }

    private var ask: Pair<SpeechRecognizer, Intent>? = null
    private val fire = Runnable {
        val a = ask
        ask = null
        if (a == null || !on || held || !listening) return@Runnable
        try {
            a.first.startListening(a.second)
        } catch (e: Exception) {
            listening = false
            BeepMute.release(0)
            fail("start")
        }
    }

    private fun fail(why: String) {
        errs++
        if (errs >= 4 && !gotAny) { on = false; cb.onFatal(why); return }
        create()
        next(minOf(3000L, 300L * errs))
    }

    override fun onResults(results: Bundle?) {
        listening = false
        BeepMute.release(900)   /* v41 · v64 0.35→0.9초 */
        errs = 0
        gotAny = true
        val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
        if (t.isNotEmpty() && !held && on) cb.onText(t)
        /* v54 한 마디 받았으면 소리 대답을 기다림(hold) — 4초 안에 대답이 시작되지 않으면 다시 듣기 (예전: 쉼 ⏸) */
        if (on && !held) { main.removeCallbacks(again); main.postDelayed(again, 4000) }
    }

    override fun onError(error: Int) {
        listening = false
        BeepMute.release(900)   /* v41 · v64 0.35→0.9초 */
        if (!on || held) return                       // 멈추는 중에 오는 오류는 무시
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> { errs = 0; next(250) }   // v54 말이 없었어도 계속 다시 듣기 (30초 동안 말이 없으면 소리가 대화를 끔)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> { on = false; cb.onFatal("permission") }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> { create(); next(400) }
            12, 13 -> { on = false; cb.onFatal("language $error") }   // ERROR_LANGUAGE_NOT_SUPPORTED · ERROR_LANGUAGE_UNAVAILABLE
            else -> fail("error $error")
        }
    }

    override fun onBeginningOfSpeech() { if (on && !held) cb.onBegin() }
    override fun onReadyForSpeech(params: Bundle?) { BeepMute.release(1100); if (on && !held) cb.onReady() }   /* v41 시작 틱이 지나간 뒤 되돌림 · v44 0.4→0.7초 (늦게 울리는 폰) · v64 →1.1초 */
    override fun onRmsChanged(rmsdB: Float) { }
    override fun onBufferReceived(buffer: ByteArray?) { }
    override fun onEndOfSpeech() { BeepMute.mute(ctx, 2500) }   /* v41 🔇 말이 끝날 때 '틱' 소리 끄기 (결과가 오면 되돌림) */
    override fun onPartialResults(partialResults: Bundle?) { }
    override fun onEvent(eventType: Int, params: Bundle?) { }
}
