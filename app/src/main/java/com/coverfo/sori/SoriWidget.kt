package com.coverfo.sori

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.widget.RemoteViews

/* v50 🎙 바탕화면 '소리' — 누르면 coverfo 가 열리면서 바로 소리 대화 시작 (https://coverfo.com/?sori=talk · MainActivity 가 이미 처리)
   · 위젯(1×1): 바탕화면 길게 누르기 → 위젯 → coverfo 소리, 또는 소리 설정의 [위젯 놓기]
   · 바로가기 아이콘: 소리 설정의 [바탕화면에 아이콘 놓기] (폰이 '홈 화면에 추가할까요?' 를 물음)
   · 마이크는 대화를 시작할 때 앱 화면에서 켜짐 (화면 없이 몰래 켜지지 않음) */
object SoriPin {
    const val TALK = "https://coverfo.com/?sori=talk"

    fun talkIntent(ctx: Context): Intent =
        Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(TALK))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** 바탕화면에 '소리' 바로가기 아이콘 놓기 — 폰이 지원하면 true (확인 창은 폰이 띄움) */
    fun shortcut(ctx: Context): Boolean {
        val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return false
        if (!sm.isRequestPinShortcutSupported) return false
        val info = ShortcutInfo.Builder(ctx, "sori_pin")
            .setShortLabel(ctx.getString(R.string.w_label))
            .setLongLabel(ctx.getString(R.string.sc_talk_long))
            .setIcon(Icon.createWithResource(ctx, R.mipmap.ic_sori))
            .setIntent(talkIntent(ctx))
            .build()
        return sm.requestPinShortcut(info, null)
    }

    /** 바탕화면에 '소리' 위젯 놓기 — 폰이 지원하면 true */
    fun widget(ctx: Context): Boolean {
        val am = AppWidgetManager.getInstance(ctx)
        if (!am.isRequestPinAppWidgetSupported) return false
        return am.requestPinAppWidget(ComponentName(ctx, SoriWidget::class.java), null, null)
    }
}

class SoriWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pi = PendingIntent.getActivity(context, 50, SoriPin.talkIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        for (id in ids) {
            val v = RemoteViews(context.packageName, R.layout.widget_sori)
            v.setOnClickPendingIntent(R.id.w_root, pi)
            manager.updateAppWidget(id, v)
        }
    }
}
