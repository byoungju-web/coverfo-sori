package com.coverfo.sori

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.telephony.TelephonyManager

/**
 * v63 🇺🇸 미국(미국령 포함)에서 마이크를 처음 쓸 때 한 번 받는 동의.
 * · 다른 나라에서는 아무것도 하지 않는다 (듣기 순서·틱 소리 끄기도 그대로).
 * · 안드로이드 마이크 권한 창보다 먼저 묻는다. 동의하지 않으면 마이크를 켜지 않는다.
 * · 어느 나라인지: coverfo 화면이 알려 준 나라(하루 동안 유효) → 없으면 폰이 붙어 있는 통신망의 나라. 위치 권한은 쓰지 않는다.
 * · 동의 기록(날짜·나라·문구 판)은 coverfo 화면(cf-consent.js)이 로그인한 계정에 남긴다 — 앱은 동의했다는 것만 폰에 둔다.
 * · 문구를 바꾸면 VER 을 cf-consent.js 의 V93, geo-policy.js 의 V93_VER 과 같이 올린다.
 */
object UsMic {
    const val VER = "2026-12-29"
    private const val DAY = 86_400_000L
    private val US = setOf("US", "PR", "GU", "VI", "AS", "MP")
    private var asking: java.lang.ref.WeakReference<Activity>? = null   // 동의 창을 띄운 화면 (화면이 새로 만들어지면 저절로 풀림)

    /** 화면이 알려 준 나라 코드 (예: US · KR · CA-QC) */
    fun tell(ctx: Context, cc: String) {
        val c = cc.trim().uppercase().take(5)
        if (c.length < 2) return
        SoriService.prefs(ctx).edit().putString("geoCc", c).putLong("geoAt", System.currentTimeMillis()).apply()
    }

    private fun isUs(ctx: Context): Boolean {
        val p = SoriService.prefs(ctx)
        val told = p.getString("geoCc", "") ?: ""
        if (told.isNotEmpty() && System.currentTimeMillis() - p.getLong("geoAt", 0L) < DAY) return US.contains(told)
        val net = try {
            (ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkCountryIso ?: ""
        } catch (e: Exception) { "" }
        return US.contains(net.uppercase())
    }

    private fun agreed(ctx: Context): Boolean = SoriService.prefs(ctx).getString("usMicOk", "") == VER

    /** 지금 동의를 받아야 하는가 */
    fun need(ctx: Context): Boolean = isUs(ctx) && !agreed(ctx)

    /** 화면에 알려 줄 상태: "" 미국이 아님 · "need" 동의 전 · 문구 판 = 동의함 */
    fun state(ctx: Context): String = if (!isUs(ctx)) "" else if (agreed(ctx)) VER else "need"

    fun clear(ctx: Context) { SoriService.prefs(ctx).edit().remove("usMicOk").apply() }

    /**
     * 마이크를 켜기 전에 부른다 (메인 스레드). true = 그대로 진행.
     * false = 동의 창을 띄웠음 → 동의하면 onYes, 아니면 onNo 가 불린다.
     */
    fun pass(act: Activity, onNo: () -> Unit, onYes: () -> Unit): Boolean {
        if (!need(act)) return true
        if (asking?.get() === act || act.isFinishing) { onNo(); return false }
        asking = java.lang.ref.WeakReference(act)
        var yes = false
        try {
            AlertDialog.Builder(act)
                .setTitle("🎙 마이크 사용에 동의해 주세요")
                .setMessage(
                    "말로 시키거나 소리로 대화할 때만 써요.\n\n" +
                    "• 말을 글자로 바꾸는 일은 폰의 음성 인식이, 소리 비서 대화는 인공지능(Google Gemini 또는 OpenAI)이 처리해요\n" +
                    "• 녹음 파일은 coverfo 서버에 저장하지 않아요\n" +
                    "• 목소리로 누구인지 알아내지 않고, 목소리 특징(성문)을 만들거나 저장하지 않아요\n" +
                    "• 다른 사람의 말이 함께 들어간다면 먼저 그분의 동의를 받아 주세요\n" +
                    "• 동의한 날짜와 나라를 내 계정에 기록하고, 개인정보 보호 센터에서 언제든 끌 수 있어요\n\n" +
                    "I agree that my voice is sent to the speech and AI services above to answer me. coverfo does not identify me by my voice or create a voiceprint. I will get consent from others who may be heard."
                )
                .setNegativeButton("나중에", null)
                .setPositiveButton("동의 · I agree") { _, _ -> yes = true }
                .setOnDismissListener {
                    asking = null
                    if (yes) {
                        SoriService.prefs(act).edit().putString("usMicOk", VER).apply()
                        onYes()
                    } else onNo()
                }
                .show()
        } catch (e: Exception) {
            asking = null
            onNo()
        }
        return false
    }
}
