package com.coverfo.sori

import android.content.Context
import java.io.IOException

/**
 * v49 구글 플레이판(store)용 빈 껍데기 — '이름 부르면 시작'(웨이크워드)을 플레이판에서 뺐다.
 * · 마이크는 이용자가 소리 단추 · 아이콘을 눌렀을 때만 켜진다 (늘 켜 두고 기다리지 않음).
 * · 음성 인식 엔진(Vosk · JNA)도 플레이판 설치 파일에 넣지 않는다 (build.gradle.kts 의 fullImplementation).
 * · 이름은 APK판(src/full/.../WakeWord.kt)과 같게 두어 SoriService · MainActivity 를 고치지 않아도 되게 한다.
 *   (이름 대기는 v23 부터 켤 수 없게 막혀 있어서 이 껍데기가 실제로 불릴 일은 없다)
 */
object VoskStore {
    fun ready(ctx: Context) = false

    /** 플레이판에는 음성 모델을 내려받지 않는다 */
    fun download(ctx: Context, progress: (Int) -> Unit) {
        throw IOException("이 앱에서는 '이름 부르면 시작'을 쓰지 않아요")
    }
}

class WakeListener(private val ctx: Context, private val cb: Callback) {

    interface Callback {
        fun onWake()
        fun onCommand()
        fun onCancel()
        fun onHeard(text: String, hit: Boolean)
        fun onError(msg: String)
    }

    @Volatile var names: List<String> = listOf("소리야")
    @Volatile var test = false

    val running: Boolean get() = false

    fun start() { cb.onError("이 앱에서는 '이름 부르면 시작'을 쓰지 않아요") }
    fun stop() { }
    fun join(ms: Long) { }
    fun takeAndStop(): ByteArray = ByteArray(0)
    fun armNow() { }
    fun cancelCommand() { }
}
