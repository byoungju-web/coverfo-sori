package com.coverfo.sori

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * ⏱ 하루 시간표 알림 (v46 · 공휴일 포함) — coverfo 홈의 '30초 하루 시간표' · 하루 대행(/day/) 단계 알림.
 * · 웹 화면은 앱이 꺼져 있으면 알림을 울리지 못해서, 화면이 CoverfoApp.dayAlarms(목록) 을 부르면 이 앱이 폰 알람을 건다.
 * · 목록은 화면이 통째로 보낸다 (알림 끈 단계는 화면이 빼고 보냄) → 받은 목록으로 바꿔 쓴다. 이 폰(SharedPreferences "dayalarm")에만 둔다.
 *   - 한 번짜리: {id, t, at}            (하루 대행 단계)
 *   - 평일 반복: {id, t, wd:1, h, m, after}  (월~금 h:m · 주말은 쉼 · after 전에는 울리지 않음 = 오늘 이미 끝낸 단계)
 * · 가장 가까운 시각 하나에 알람을 건다. 울리면 그때 된 것을 띄우고, 평일 반복은 다음 평일로 옮겨 다시 건다.
 * · v46 🇰🇷 공휴일: 화면이 {items, hol:["20260101",…]} 로 공휴일 날짜(대체공휴일·선거일 포함)도 보낸다 → 평일 반복은 주말과 함께 공휴일도 건너뜀
 * · 정각 알람 권한(SCHEDULE_EXACT_ALARM)은 쓰지 않는다 (아침 브리핑 · ⏰ 알림과 같음, 구글 정책) → 폰 절전 상태에 따라 몇 분 늦을 수 있다.
 * · 폰을 다시 켜거나 앱을 업데이트하면 BriefBootReceiver 가 schedule() 을 다시 부른다.
 */
object DayAlarm {
    private const val CH = "day"
    private const val REQ = 4377
    private const val LATE = 3_600_000L   // 1시간 넘게 늦게 깨어났으면 지난 알림은 띄우지 않는다

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dayalarm", Context.MODE_PRIVATE)

    private fun list(ctx: Context): JSONArray = try { JSONArray(prefs(ctx).getString("list", "[]") ?: "[]") } catch (e: Exception) { JSONArray() }

    /** 화면에서 받은 목록으로 바꾸고 알람 다시 걸기 */
    fun set(ctx: Context, json: String) {
        val app = ctx.applicationContext
        /* v46 새 모양 {items:[…], hol:[…]} · 옛 모양 [ … ] 도 받음 */
        val obj = try { if (json.trimStart().startsWith("{")) JSONObject(json) else null } catch (e: Exception) { null }
        val src = obj?.optJSONArray("items") ?: try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        val hj = obj?.optJSONArray("hol")
        if (hj != null) {
            val hs = HashSet<String>()
            for (i in 0 until minOf(hj.length(), 400)) { val d = hj.optString(i); if (d.length == 8 && d.all { it.isDigit() }) hs.add(d) }
            prefs(app).edit().putStringSet("hol", hs).apply()
            hol = hs
        }
        val now = System.currentTimeMillis()
        val out = JSONArray()
        for (i in 0 until minOf(src.length(), 80)) {
            val o = src.optJSONObject(i) ?: continue
            val id = o.optString("id").take(24)
            val t = o.optString("t").replace(Regex("[\\u0000-\\u001f]"), " ").trim().take(60).ifBlank { "알림" }
            if (o.optInt("wd", 0) == 1) {
                val h = o.optInt("h", -1)
                val m = o.optInt("m", -1)
                if (h !in 0..23 || m !in 0..59) continue
                val after = maxOf(now, o.optLong("after", 0L))
                out.put(JSONObject().put("id", id).put("t", t).put("wd", 1).put("h", h).put("m", m).put("next", nextWd(app, h, m, after)))
            } else {
                val at = o.optLong("at", 0L)
                if (at <= now) continue
                out.put(JSONObject().put("id", id).put("t", t).put("next", at))
            }
        }
        prefs(app).edit().putString("list", out.toString()).apply()
        schedule(app)
    }

    private var hol: Set<String>? = null
    private fun hols(ctx: Context): Set<String> = hol ?: (prefs(ctx).getStringSet("hol", emptySet()) ?: emptySet()).toSet().also { hol = it }
    private fun ymd(c: Calendar): String = String.format(java.util.Locale.US, "%04d%02d%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))

    /** 월~금 중 (공휴일 빼고) after 보다 뒤인 가장 가까운 h:m (폰 시간대) */
    private fun nextWd(ctx: Context, h: Int, m: Int, after: Long): Long {
        val hs = hols(ctx)
        val c = Calendar.getInstance()
        c.timeInMillis = after
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        var guard = 0
        while (guard < 40 && (c.timeInMillis <= after || c.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY || c.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY || ymd(c) in hs)) {
            c.add(Calendar.DAY_OF_MONTH, 1)
            guard++
        }
        return c.timeInMillis
    }

    private fun pending(ctx: Context): PendingIntent {
        val i = Intent(ctx, DayReceiver::class.java).setAction("com.coverfo.sori.DAY")
        return PendingIntent.getBroadcast(ctx, REQ, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** 가장 가까운 시각 하나에 알람 (오래 지난 것은 정리: 한 번짜리는 버리고 평일 반복은 다음 평일로) */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pending(ctx)
        am.cancel(pi)
        val now = System.currentTimeMillis()
        val l = list(ctx)
        val keep = JSONArray()
        var t = Long.MAX_VALUE
        for (i in 0 until l.length()) {
            val o = l.optJSONObject(i) ?: continue
            var n = o.optLong("next")
            if (n < now - LATE) {
                if (o.optInt("wd", 0) == 1) { n = nextWd(ctx, o.optInt("h"), o.optInt("m"), now); o.put("next", n) } else continue
            }
            keep.put(o)
            if (n > 0L && n < t) t = n
        }
        prefs(ctx).edit().putString("list", keep.toString()).apply()
        if (t == Long.MAX_VALUE) return
        val at = maxOf(t, now + 5_000L)
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: Exception) {
            try { am.set(AlarmManager.RTC_WAKEUP, at, pi) } catch (x: Exception) { }
        }
    }

    /** 알람이 울렸을 때 (백그라운드 스레드에서) */
    fun fire(ctx: Context) {
        val now = System.currentTimeMillis()
        val l = list(ctx)
        val keep = JSONArray()
        for (i in 0 until l.length()) {
            val o = l.optJSONObject(i) ?: continue
            val n = o.optLong("next")
            if (n <= now + 30_000L) {
                if (now - n <= LATE) notify(ctx, o.optString("id"), o.optString("t"))
                if (o.optInt("wd", 0) == 1) keep.put(o.put("next", nextWd(ctx, o.optInt("h"), o.optInt("m"), now + 60_000L)))
            } else keep.put(o)
        }
        prefs(ctx).edit().putString("list", keep.toString()).apply()
        schedule(ctx)
    }

    private fun notify(ctx: Context, id: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, "하루 시간표 알림", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = Intent(ctx, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("https://coverfo.com/day/?tab=run"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val nid = REQ + 10 + Math.floorMod(id.hashCode(), 500)
        val pi = PendingIntent.getActivity(ctx, nid, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⏱ 하루 시간표")
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try { nm.notify(nid, n) } catch (e: Exception) { }   // 알림 권한이 없으면 조용히 넘어감
    }
}

/** 알람 받기 (이 앱 안에서만 — exported=false) */
class DayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.coverfo.sori.DAY") return
        val app = context.applicationContext
        val pr = goAsync()
        Thread {
            try { DayAlarm.fire(app) } finally { pr.finish() }
        }.start()
    }
}
