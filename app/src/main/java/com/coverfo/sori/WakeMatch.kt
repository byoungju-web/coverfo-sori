package com.coverfo.sori

/* v49 WakeWord.kt 에서 옮김 — 소리 대화(SoriService)가 이름 비슷한 말을 가려낼 때도 써서 두 설치판(full · store) 모두에 둔다 */
/** 받아쓴 글자에서 이름 찾기 — 띄어쓰기·문장부호 무시, 3글자 이상 이름은 한글 자모 1개 차이까지 같은 것으로 본다 */
object WakeMatch {
    private const val BASE = 0xAC00
    private const val CHO = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private const val JUNG = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
    private const val JONG = " ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ"

    fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    fun jamo(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            val code = c.code - BASE
            if (code in 0..11171) {
                sb.append(CHO[code / 588]).append(JUNG[(code % 588) / 28])
                val j = code % 28
                if (j > 0) sb.append(JONG[j])
            } else sb.append(c)
        }
        return sb.toString()
    }

    private fun dist(a: String, b: String): Int {
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val c = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + c)
            }
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
        return prev[b.length]
    }

    /** text 안에 names 중 하나가 (거의) 들어 있으면 true · maxD: 한글 자모 몇 개까지 달라도 같은 것으로 볼지 */
    fun hit(text: String, names: List<String>, maxD: Int = 1): Boolean {
        val t = norm(text)
        if (t.isEmpty()) return false
        for (raw in names) {
            val n = norm(raw)
            if (n.isEmpty()) continue
            if (t.contains(n)) return true
            if (n.length < 3) continue                      // 2글자 이하 이름은 정확히 같을 때만 (잘못 깨는 것 방지)
            val nj = jamo(n)
            for (len in (n.length - maxD)..(n.length + maxD)) {
                if (len < 2 || len > t.length) continue
                for (i in 0..(t.length - len)) {
                    if (dist(jamo(t.substring(i, i + len)), nj) <= maxD) return true
                }
            }
        }
        return false
    }
}
