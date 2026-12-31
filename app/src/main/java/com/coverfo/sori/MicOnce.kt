package com.coverfo.sori

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * v48 🎙 크롬(웹) coverfo 에서 누른 🎙 (coverfosori://mic2) — 이 앱이 폰 음성 인식으로 '한 번' 직접 듣는다.
 * · 예전(v47)에는 앱이 화면 속 🎙 단추를 코드로 대신 눌러서 웹 음성 인식으로 들었는데,
 *   사람이 누른 게 아니라서 웹 음성 인식이 '허용 안 됨'으로 끝나고 "마이크 사용을 허용해 주세요" 창이 매번 떴다.
 *   이제는 웹 음성 인식을 거치지 않으니 그 창이 없다. (마이크 권한이 없을 때만 안드로이드 권한 창이 처음 한 번)
 * · 틱 소리는 BeepMute 로 끈다 (듣기 시작 · 끝나는 짧은 동안만 — GoogleStt 와 같은 방식)
 * · 결과: cb.onText(들은 말) · 상태: cb.onState("listen" | "part" | "error", 글)
 * · 모든 호출은 메인 스레드에서.
 */
class MicOnce(private val ctx: Context, private val lang: String, private val cb: Cb) : RecognitionListener {

    interface Cb {
        fun onState(state: String, msg: String)
        fun onText(text: String)
    }

    private var sr: SpeechRecognizer? = null
    private var best = ""
    private var done = false

    fun start() {
        if (!GoogleStt.available(ctx)) { done = true; cb.onState("error", "이 폰에서는 음성 인식을 쓸 수 없어요"); return }
        try {
            BeepMute.mute(ctx, 3000)                      // 듣기 켤 때 틱
            sr = SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(this) }
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr?.startListening(i)
            cb.onState("listen", "")
        } catch (e: Exception) {
            finish("", "음성 인식을 시작하지 못했어요 · 다시 눌러 주세요")
        }
    }

    /** 화면을 떠나면 그만 듣기 */
    fun cancel() {
        if (done) return
        done = true
        BeepMute.mute(ctx, 2500)                          // v64 끊기 전에 먼저 끔
        try { sr?.cancel() } catch (e: Exception) { }
        try { sr?.destroy() } catch (e: Exception) { }
        sr = null
        BeepMute.release(1200)
        cb.onState("end", "")
    }

    private fun finish(text: String, err: String) {
        if (done) return
        done = true
        BeepMute.mute(ctx, 1200)                          // v64
        try { sr?.destroy() } catch (e: Exception) { }
        sr = null
        val t = text.trim()
        if (t.isNotEmpty()) cb.onText(t) else cb.onState("error", err.ifEmpty { "잘 못 들었어요 · 다시 눌러 말해 주세요" })
    }

    private fun first(b: Bundle?): String =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""

    override fun onReadyForSpeech(params: Bundle?) { BeepMute.release(1100) }   // 시작 틱이 지나간 뒤 소리 되돌림
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() { BeepMute.mute(ctx, 2500) }                 // 끝날 때 틱
    override fun onPartialResults(partialResults: Bundle?) {
        val t = first(partialResults)
        if (t.isNotEmpty() && !done) { best = t; cb.onState("part", t) }
    }
    override fun onResults(results: Bundle?) { finish(first(results).ifEmpty { best }, "") }
    override fun onError(error: Int) {
        val msg = when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한을 허용해야 들을 수 있어요"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "인터넷 연결을 확인해 주세요"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "마이크를 다른 곳에서 쓰고 있어요 · 잠시 뒤 다시 눌러 주세요"
            else -> "잘 못 들었어요 · 다시 눌러 말해 주세요"            // 말이 없음 · 못 알아들음 등
        }
        finish(best, msg)                                           // 들은 데까지 있으면 그걸로 실행
    }
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
