package com.coverfo.sori

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import org.json.JSONArray
import org.json.JSONObject

/**
 * v20 📞 끝까지 해 주기 1단계 — 연락처 찾기 · 바로 전화 걸기 · 문자 채워서 열기.
 * · 문자를 앱이 직접 보내는 권한(SEND_SMS)은 쓰지 않는다: 그 권한이 든 앱은 플레이 프로텍트가 '유해한 앱'으로 막았다 (2026-11-09 시험 1).
 *   → 번호와 내용을 채운 문자 앱을 열고, 보내기는 이용자가 한 번 누른다 (시험 2에서 설치·동작 확인).
 * · 연락처는 폰 안에서만 찾는다. 소리 대화에는 이름과 번호 끝 4자리만 넘긴다 (전체 번호는 넘기지 않음).
 * · v49 구글 플레이판(store): 연락처 전체를 읽는 권한(READ_CONTACTS)과 바로 걸기 권한(CALL_PHONE)을 쓰지 않는다.
 *   처음 한 번 연락처 선택기(안드로이드 기본 화면)로 고른 사람만 별명("엄마" 등)과 함께 이 폰에 저장해 두고 그 안에서 찾는다.
 *   전화는 늘 번호를 채운 키패드(다이얼 화면)로 열고, 통화 단추는 이용자가 누른다.
 */
object PhoneActs {

    class Person(val name: String, val number: String)

    fun digits(s: String): String = s.filter { it.isDigit() || it == '+' }

    /** 번호 끝 4자리만 (소리 대화·화면에 보여 줄 때) */
    fun last4(n: String): String {
        val d = digits(n)
        return if (d.length >= 4) d.takeLast(4) else d
    }

    fun has(ctx: Context, perm: String): Boolean = ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    /** 플레이판은 저장해 둔 사람 목록을 쓰므로 늘 찾을 수 있다 */
    fun canContacts(ctx: Context) = BuildConfig.STORE || has(ctx, Manifest.permission.READ_CONTACTS)
    fun canCall(ctx: Context) = !BuildConfig.STORE && has(ctx, Manifest.permission.CALL_PHONE)

    /** "엄마한테", "김 사장님께" → "엄마", "김 사장" */
    fun cleanName(raw: String): String = raw.trim().replace(Regex("\\s*(님|씨)?\\s*(한테|에게|께|이한테|이에게)$"), "").trim()

    /** 이름으로 찾기 (부분 일치) — "은혁이", "엄마한테" 처럼 말끝이 붙어도 한 번 더 찾아 본다 */
    fun find(ctx: Context, raw: String, max: Int = 8): List<Person> {
        val q = cleanName(raw)
        if (q.isEmpty() || !canContacts(ctx)) return emptyList()
        val look: (String) -> List<Person> = { x -> if (BuildConfig.STORE) favFind(ctx, x, max) else query(ctx, x, max) }
        var r = look(q)
        if (r.isEmpty() && q.length >= 3 && (q.endsWith("이") || q.endsWith("님") || q.endsWith("씨"))) r = look(q.dropLast(1))
        return r
    }

    /* ── v49 플레이판: 고른 사람 저장 (prefs "sori" · favPeople = [{a 별명, n 이름, p 번호}]) ── */
    private const val FAV = "favPeople"

    private fun favArr(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences("sori", Context.MODE_PRIVATE).getString(FAV, "[]") ?: "[]")
    } catch (e: Exception) { JSONArray() }

    private fun favFind(ctx: Context, q: String, max: Int): List<Person> {
        val a = favArr(ctx)
        val out = ArrayList<Person>()
        val qn = q.replace(" ", "")
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val al = o.optString("a").replace(" ", "")
            val nm = o.optString("n")
            val nn = nm.replace(" ", "")
            if (qn.isNotEmpty() && (al == qn || nn.contains(qn) || (al.isNotEmpty() && (al.contains(qn) || qn.contains(al))))) {
                out.add(Person(if (al == qn || nn.isEmpty()) o.optString("a").ifEmpty { nm } else nm, o.optString("p")))
            }
        }
        out.sortBy { if (it.name.replace(" ", "") == qn) 0 else 1 }
        return out.take(max)
    }

    /** 고른 사람 저장 (같은 별명이나 같은 번호면 바꿔 씀). 최대 50명 */
    fun favAdd(ctx: Context, alias: String, name: String, number: String) {
        val d = digits(number)
        if (d.length < 3) return
        val al = cleanName(alias).take(20)
        val a = favArr(ctx)
        val keep = JSONArray()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("p") == d || (al.isNotEmpty() && o.optString("a") == al)) continue
            keep.put(o)
        }
        keep.put(JSONObject().put("a", al.ifEmpty { name.take(20) }).put("n", name.take(40)).put("p", d))
        while (keep.length() > 50) keep.remove(0)
        ctx.getSharedPreferences("sori", Context.MODE_PRIVATE).edit().putString(FAV, keep.toString()).apply()
    }

    /** 저장한 사람 목록 (화면에 보여 줄 때: 별명 · 이름 · 번호 끝 4자리) */
    fun favList(ctx: Context): JSONArray {
        val a = favArr(ctx)
        val out = JSONArray()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            out.put(JSONObject().put("alias", o.optString("a")).put("name", o.optString("n")).put("last4", last4(o.optString("p"))))
        }
        return out
    }

    /** 별명으로 지우기 */
    fun favRemove(ctx: Context, alias: String) {
        val a = favArr(ctx)
        val keep = JSONArray()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("a") != alias) keep.put(o)
        }
        ctx.getSharedPreferences("sori", Context.MODE_PRIVATE).edit().putString(FAV, keep.toString()).apply()
    }

    private fun query(ctx: Context, q: String, max: Int): List<Person> {
        val out = ArrayList<Person>()
        val seen = HashSet<String>()
        try {
            val cols = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, cols,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?", arrayOf("%$q%"),
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { c ->
                while (c.moveToNext() && out.size < max) {
                    val nm = c.getString(0) ?: continue
                    val ph = digits(c.getString(1) ?: "")
                    if (ph.length < 3 || !seen.add(nm + "|" + ph)) continue
                    out.add(Person(nm, ph))
                }
            }
        } catch (e: Exception) { }
        /* 이름이 정확히 같은 사람이 있으면 그 사람을 앞으로 */
        out.sortBy { if (it.name == q) 0 else 1 }
        return out
    }

    /** 바로 전화 (전화 권한이 없거나 플레이판이면 키패드에 번호만 채워서) */
    fun call(ctx: Context, number: String): Boolean = try {
        val act = if (canCall(ctx)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        ctx.startActivity(Intent(act, Uri.parse("tel:" + digits(number))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { false }

    /** 번호와 내용을 채운 문자 앱 열기 — 보내기는 이용자가 누른다 */
    fun sms(ctx: Context, number: String, text: String): Boolean = try {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + digits(number))).putExtra("sms_body", text.take(1000))
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { false }
}
