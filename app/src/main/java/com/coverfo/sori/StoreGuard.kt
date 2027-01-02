package com.coverfo.sori

import android.net.Uri

/**
 * v27 🛒 구글 플레이용(store) 설치 파일에서만 — 플레이 밖에서 앱을 내려받거나 업데이트하게 하는 링크를 뺀다.
 * (구글 플레이 정책: 플레이 앱은 플레이 밖에서 자기 자신을 설치·업데이트하게 하면 안 됨)
 * · coverfo.com/app (앱 받기 화면) · .apk 파일 · GitHub 릴리스(coverfo-sori) 주소를 열지 않고, 그 링크를 화면에서 숨긴다.
 * · APK판(full)·웹(coverfo.com)은 아무것도 바뀌지 않는다 (BuildConfig.STORE 가 false 면 모두 그냥 통과).
 * · v65 크레딧 충전 · 구독 화면(/buy · /pricing · /subscribe)은 구글 결제 화면(/gplay/)으로 바꿔 연다.
 *   (구글 플레이 결제 정책: 앱 안의 디지털 상품은 구글 결제로 · 다른 결제로 안내하면 안 됨) — 토스 결제창 주소는 앱 안에서 아예 열리지 않게 막는다.
 *   웹 · APK판의 토스 결제는 그대로. 채팅 · 통역톡도 그대로.
 */
object StoreGuard {
    private val PATH = Regex("^/app(/|$)", RegexOption.IGNORE_CASE)
    private val MONEY = Regex("^/(buy|pricing|subscribe)(/|$)", RegexOption.IGNORE_CASE)
    const val PAY = "https://coverfo.com/gplay/"

    private fun ours(host: String) = host == "coverfo.com" || host.endsWith(".coverfo.com") || host == "coverfo.world" || host.endsWith(".coverfo.world")

    /** v65 웹 충전 화면 주소면 구글 결제 화면 주소를, 아니면 null 을 돌려준다 */
    fun pay(u: String?): String? {
        if (!BuildConfig.STORE || u.isNullOrEmpty()) return null
        return try {
            val uri = Uri.parse(u)
            val path = uri.path ?: "/"
            if (!ours((uri.host ?: "").lowercase()) || !MONEY.containsMatchIn(path)) null
            else if (path.startsWith("/subscribe", true) || uri.getQueryParameter("tab") == "sub") "$PAY?tab=sub" else PAY
        } catch (e: Exception) { null }
    }

    /** v65 플레이판에서 절대 불러오지 않는 주소 (토스 결제창) */
    fun otherPay(u: Uri): Boolean {
        if (!BuildConfig.STORE) return false
        val h = (u.host ?: "").lowercase()
        return h == "tosspayments.com" || h.endsWith(".tosspayments.com")
    }

    /** 플레이 앱에서 열면 안 되는 주소인가 */
    fun blocked(u: String?): Boolean {
        if (!BuildConfig.STORE || u.isNullOrEmpty()) return false
        return try {
            val uri = Uri.parse(u)
            val host = (uri.host ?: "").lowercase()
            val path = uri.path ?: "/"
            if (path.lowercase().endsWith(".apk")) return true
            if (host == "github.com" && path.contains("coverfo-sori", true) && path.contains("release", true)) return true
            ours(host) && PATH.containsMatchIn(path)
        } catch (e: Exception) { false }
    }

    /** 화면에 넣는 스크립트 (여러 번 넣어도 한 번만 동작) — 앱 받기 링크는 숨기고, 충전 링크는 구글 결제 화면으로 돌린다 */
    val JS: String = """
(function(){
  var BAD=/^\/app(\/|$)/i, MONEY=/^\/(buy|pricing|subscribe)(\/|$)/i, OURS=/(^|\.)coverfo\.(com|world)$/i;
  var CSS='a[href="/app"],a[href^="/app?"],a[href^="/app#"],a[href="https://coverfo.com/app"],a[href^="https://coverfo.com/app?"],a[href*=".apk"],a[href*="github.com/byoungju-web/coverfo-sori/releases"]{display:none !important}';
  function pay(href,base){ try{ var u=new URL(href,base); if(!OURS.test(u.hostname)||!MONEY.test(u.pathname)) return ''; return 'https://coverfo.com/gplay/'+(/^\/subscribe/i.test(u.pathname)||u.searchParams.get('tab')==='sub'?'?tab=sub':''); }catch(x){ return ''; } }
  function bad(href,base){ try{ var u=new URL(href,base); return (OURS.test(u.hostname)&&BAD.test(u.pathname))||/\.apk$/i.test(u.pathname)||(/github\.com$/i.test(u.hostname)&&/coverfo-sori\/releases/i.test(u.pathname)); }catch(x){ return false; } }
  function guard(d,base){
    if(!d||d.__cfStore) return; d.__cfStore=1;
    try{ d.documentElement.classList.add('cf-store'); }catch(e){}
    try{ var st=d.createElement('style'); st.id='cf-store-css'; st.textContent=CSS; (d.head||d.documentElement).appendChild(st); }catch(e){}
    d.addEventListener('click',function(e){
      var t=e.target; if(!t||!t.closest) return;
      var a=t.closest('a[href]'); if(!a) return;
      var g=pay(a.getAttribute('href'),base);
      if(g){ e.preventDefault(); e.stopImmediatePropagation(); try{ window.top.location.href=g; }catch(x){ location.href=g; } return; }
      if(bad(a.getAttribute('href'),base)){ e.preventDefault(); e.stopImmediatePropagation(); }
    },true);
    try{ var tm=0; new MutationObserver(function(){ if(tm) return; tm=setTimeout(function(){ tm=0; frames(); },400); }).observe(d.documentElement,{childList:true,subtree:true}); }catch(e){}
  }
  /* 같은 주소(coverfo.com) 안 iframe 화면(릴레이 등)에도 */
  function frames(){ try{ document.querySelectorAll('iframe').forEach(function(f){ try{ var cd=f.contentDocument; if(cd&&cd.documentElement){ guard(cd,f.contentWindow.location.href); } else f.addEventListener('load',frames,{once:true}); }catch(x){} }); }catch(x){} }
  guard(document,location.href); frames();
})();
"""
}
