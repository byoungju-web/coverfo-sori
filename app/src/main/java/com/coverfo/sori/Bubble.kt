package com.coverfo.sori

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * 다른 앱(카카오맵·유튜브…) 위에 떠 있는 🗣️ 아이콘. '다른 앱 위에 표시' 권한이 있을 때만.
 * · 끌어서 옮기기(위치는 기억) · 누르면 coverfo 소리 화면(대화 내용)으로.
 * · 소리가 말하는 중이면 분홍색, 듣는 중이면 보라색.
 * · v8: 작게 (60dp → 44dp) — '소리야' 로 대화가 시작될 때도 뜬다.
 * · v23: coverfo 소리 화면에서 고른 큐브(8색)면 큐브 그림으로 — 듣는 중 = 듣기 · 말하는 중 = 말하기 · 대화가 끝난 대기 = 대기 표정
 *        (고른 색은 웹이 CoverfoApp.setChar 로 알려 준다 · prefs "chr" 0~8 · 0 이면 예전 보라 🗣️)
 * · v49 끌고 있으면 화면 아래에 ✕ 가 나오고, 거기에 놓으면 아이콘이 꺼진다(onClose) · 놓으면 가까운 옆 가장자리에 붙는다.
 *        구글 플레이판(store)은 이용자가 소리 화면에서 '다른 앱 위 아이콘'을 켰을 때만 뜬다 (allowed).
 */
/* v54 아이콘 오른쪽 위에 작은 ✕ — ✕ 를 누르면 끄기(들어가기). tapCloses = true 면 아이콘 어디를 눌러도 끄기 (소리 대화 아이콘) */
class Bubble(private val ctx: Context, private val onClose: (() -> Unit)? = null, private val tapCloses: Boolean = false, private val onTap: () -> Unit) {

    companion object {
        /** 아이콘을 띄워도 되는가: '다른 앱 위에 표시' 권한 + (플레이판이면) 이용자가 켠 경우만 */
        fun allowed(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) return false
            /* v58 APK판도 플레이판처럼: 이용자가 소리 창에서 '다른 앱 위 아이콘'을 켰을 때만 (처음 값 = 끄기 → 다른 앱을 보는 중에는 말로만) */
            return ctx.getSharedPreferences("sori", Context.MODE_PRIVATE).getBoolean("bubbleOn", false)
        }
    }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("sori", Context.MODE_PRIVATE)
    private val chr: Int = prefs.getInt("chr", 0).let { if (it in 1..8) it else 0 }
    private val size = ((if (chr > 0) 56 else 44) * ctx.resources.displayMetrics.density).toInt()
    /* 큐브 그림: [색 1~8][대기·듣기·말하기] */
    private val cube = arrayOf(
        intArrayOf(R.drawable.cube_c1_idle, R.drawable.cube_c1_listen, R.drawable.cube_c1_speak),
        intArrayOf(R.drawable.cube_c2_idle, R.drawable.cube_c2_listen, R.drawable.cube_c2_speak),
        intArrayOf(R.drawable.cube_c3_idle, R.drawable.cube_c3_listen, R.drawable.cube_c3_speak),
        intArrayOf(R.drawable.cube_c4_idle, R.drawable.cube_c4_listen, R.drawable.cube_c4_speak),
        intArrayOf(R.drawable.cube_c5_idle, R.drawable.cube_c5_listen, R.drawable.cube_c5_speak),
        intArrayOf(R.drawable.cube_c6_idle, R.drawable.cube_c6_listen, R.drawable.cube_c6_speak),
        intArrayOf(R.drawable.cube_c7_idle, R.drawable.cube_c7_listen, R.drawable.cube_c7_speak),
        intArrayOf(R.drawable.cube_c8_idle, R.drawable.cube_c8_listen, R.drawable.cube_c8_speak),
    )
    private var face = 1          // 0 대기 · 1 듣기 · 2 말하기 (대화 중에는 듣기로 시작)
    private var standbyOn = false
    private var anim: ObjectAnimator? = null
    private val bg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.parseColor("#6D3DF0"))
        setStroke((2 * ctx.resources.displayMetrics.density).toInt(), Color.WHITE)
    }
    private val view = TextView(ctx).apply {
        gravity = Gravity.CENTER
        if (chr > 0) {
            text = ""
            setBackgroundResource(cube[chr - 1][1])
        } else {
            text = "🗣️"
            textSize = 19f
            background = bg
            elevation = 12f
        }
    }

    /** v23 큐브: 표정 그림 + 살짝 움직임 (대기 = 없음 · 듣기 = 작게 숨쉬기 · 말하기 = 꿈틀) */
    private fun cubeFace(f: Int) {
        if (chr == 0) return
        face = f
        main.post {
            view.setBackgroundResource(cube[chr - 1][f])
            anim?.cancel(); anim = null
            view.scaleX = 1f; view.scaleY = 1f
            if (f == 0) return@post
            val big = if (f == 2) 1.07f else 1.03f
            anim = ObjectAnimator.ofPropertyValuesHolder(view,
                PropertyValuesHolder.ofFloat("scaleX", 1f, if (f == 2) 1.05f else big),
                PropertyValuesHolder.ofFloat("scaleY", 1f, if (f == 2) 0.95f else big)
            ).apply {
                duration = if (f == 2) 280L else 900L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
        }
    }
    /* v54 작은 ✕ 자리: 아이콘 오른쪽 위로 조금 튀어나오게 틀을 넓힌다 */
    private val pad = (9 * ctx.resources.displayMetrics.density).toInt()
    private val boxW = size + pad
    private val lp = WindowManager.LayoutParams(
        boxW, boxW,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt("bx", ctx.resources.displayMetrics.widthPixels - boxW - 24)
        y = prefs.getInt("by", ctx.resources.displayMetrics.heightPixels / 2)
    }
    private var shown = false

    /* v49 ✕ (끌어다 놓으면 끄기) */
    private val dp = ctx.resources.displayMetrics.density
    private val xSize = (56 * dp).toInt()
    private var xShown = false
    private val xView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        text = "✕"
        textSize = 22f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#CC1F1B2E")); setStroke((2 * dp).toInt(), Color.WHITE) }
    }
    private val xLp = WindowManager.LayoutParams(
        xSize, xSize,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        y = (72 * dp).toInt()
    }
    private fun showX(on: Boolean) {
        if (onClose == null || on == xShown) return
        try { if (on) wm.addView(xView, xLp) else wm.removeView(xView); xShown = on } catch (x: Exception) { }
    }
    /** 아이콘 가운데가 ✕ 가까이 있나 */
    private fun nearX(): Boolean {
        val m = ctx.resources.displayMetrics
        val cx = lp.x + size / 2f
        val cy = lp.y + size / 2f
        val tx = m.widthPixels / 2f
        val ty = m.heightPixels - xLp.y - xSize / 2f
        val dx = cx - tx
        val dy = cy - ty
        return dx * dx + dy * dy < (90 * dp) * (90 * dp)
    }

    /* v54 작은 ✕ (끄기를 받는 아이콘일 때만) */
    private val badgeSize = (20 * dp).toInt()
    private val badge = TextView(ctx).apply {
        gravity = Gravity.CENTER
        text = "✕"
        textSize = 10f
        setTextColor(Color.WHITE)
        includeFontPadding = false
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E61F1B2E")); setStroke((1.5f * dp).toInt(), Color.WHITE) }
        elevation = 14f
    }
    private val box = FrameLayout(ctx).apply {
        clipChildren = false
        clipToPadding = false
        addView(view, FrameLayout.LayoutParams(size, size, Gravity.BOTTOM or Gravity.START))
        if (onClose != null) addView(badge, FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.END))
    }
    /** ✕ 가까이를 눌렀나 (틀 오른쪽 위) */
    private fun onBadge(x: Float, y: Float): Boolean = onClose != null && x > boxW - badgeSize * 1.4f && y < badgeSize * 1.4f

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (shown) return
        var sx = 0f
        var sy = 0f
        var ox = 0
        var oy = 0
        var moved = false
        var downX = 0f
        var downY = 0f
        box.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; downX = e.x; downY = e.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx
                    val dy = e.rawY - sy
                    if (!moved && abs(dx) + abs(dy) > 12) { moved = true; showX(true) }
                    if (moved) {
                        lp.x = ox + dx.toInt()
                        lp.y = oy + dy.toInt()
                        try { wm.updateViewLayout(box, lp) } catch (x: Exception) { }
                        if (xShown) { val near = nearX(); xView.scaleX = if (near) 1.25f else 1f; xView.scaleY = xView.scaleX }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val closeIt = moved && xShown && nearX()
                    showX(false)
                    if (closeIt) {
                        hide()
                        onClose?.invoke()
                    } else if (moved) {
                        /* 가까운 옆 가장자리에 붙이기 */
                        val w = ctx.resources.displayMetrics.widthPixels
                        lp.x = if (lp.x + boxW / 2 < w / 2) 0 else w - boxW
                        try { wm.updateViewLayout(box, lp) } catch (x: Exception) { }
                        prefs.edit().putInt("bx", lp.x).putInt("by", lp.y).apply()
                    } else if (e.action == MotionEvent.ACTION_UP) {
                        /* v54 ✕ 를 눌렀거나(어느 아이콘이든) · 소리 대화 아이콘은 어디를 눌러도 → 들어가기(끄기) */
                        if (onClose != null && (tapCloses || onBadge(downX, downY))) { hide(); onClose.invoke() } else onTap()
                    }
                    true
                }
                else -> false
            }
        }
        try {
            wm.addView(box, lp)
            shown = true
            cubeFace(if (standbyOn) 0 else face)
        } catch (x: Exception) {
        }
    }

    fun hide() {
        showX(false)
        if (!shown) return
        main.post { anim?.cancel(); anim = null }
        try { wm.removeView(box) } catch (x: Exception) { }
        shown = false
    }

    /** v15: 대화는 끝났지만 아이콘은 남아 있는 '대기' 모양 (회색) — 누르면 다시 대화 */
    fun standby(on: Boolean) {
        standbyOn = on
        if (chr > 0) { cubeFace(if (on) 0 else 1); main.post { view.alpha = if (on) 0.85f else 1f }; return }
        main.post {
            bg.setColor(Color.parseColor(if (on) "#8E8AA0" else "#6D3DF0"))
            view.alpha = if (on) 0.85f else 1f
        }
    }

    fun speaking(on: Boolean) {
        if (chr > 0) { cubeFace(if (on) 2 else if (standbyOn) 0 else 1); return }
        main.post { bg.setColor(Color.parseColor(if (on) "#E548A8" else "#6D3DF0")) }
    }
}
