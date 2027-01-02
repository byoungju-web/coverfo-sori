package com.coverfo.sori

/**
 * v65 APK판(full)용 빈 껍데기 — 구글 플레이 결제는 플레이판(store)에만 있다 (src/store/.../Gplay.kt).
 * APK판은 지금처럼 coverfo.com 의 충전 화면(토스)을 그대로 쓴다.
 */
object Gplay {
    const val ON = false
    fun products(act: MainActivity, once: String, subs: String) {}
    fun buy(act: MainActivity, id: String, kind: String, acct: String) {}
    fun restore(act: MainActivity, asked: Boolean) {}
    fun checkLeft(act: MainActivity) {}
}
