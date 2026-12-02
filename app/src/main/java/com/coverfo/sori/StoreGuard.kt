package com.coverfo.sori

import android.net.Uri

/**
 * v27 🛒 구글 플레이용(store) 설치 파일에서만 — 플레이 밖에서 앱을 내려받거나 업데이트하게 하는 링크를 뺀다.
 * (구글 플레이 정책: 플레이 앱은 플레이 밖에서 자기 자신을 설치·업데이트하게 하면 안 됨)
 * · coverfo.com/app (앱 받기 화면) · .apk 파일 · GitHub 릴리스(coverfo-sori) 주소를 열지 않고, 그 링크를 화면에서 숨긴다.
 * · APK판(full)·웹(coverfo.com)은 아무것도 바뀌지 않는다 (BuildConfig.STORE 가 false 면 모두 그냥 통과).
 * · v49 크레딧 충전 · 구독 화면(/buy · /pricing · /subscribe)도 열지 않고, 그리로 가는 링크 · '충전하기' 단추를 숨긴다.
 *   (구글 플레이 결제 정책: 앱 안에서 디지털 상품을 사게 하거나 다른 결제로 안내하면 안 됨) — 결제 코드는 건드리지 않는다.
 *   이미 가진 크레딧을 쓰는 것은 그대로 된다. 채팅 · 통역톡도 그대로.
 */
object StoreGuard {
    private val PATH = Regex("^/(app|buy|pricing|subscribe)(/|$)", RegexOption.IGNORE_CASE)

    /** 플레이 앱에서 열면 안 되는 주소인가 */
    fun blocked(u: String?): Boolean {
        if (!BuildConfig.STORE || u.isNullOrEmpty()) return false
        return try {
            val uri = Uri.parse(u)
            val host = (uri.host ?: "").lowercase()
            val path = uri.path ?: "/"
            if (path.lowercase().endsWith(".apk")) return true
            if (host == "github.com" && path.contains("coverfo-sori", true) && path.contains("release", true)) return true
            val ours = host == "coverfo.com" || host.endsWith(".coverfo.com") || host == "coverfo.world" || host.endsWith(".coverfo.world")
            ours && PATH.containsMatchIn(path)
        } catch (e: Exception) { false }
    }

    /** 화면에 넣는 스크립트 (여러 번 넣어도 한 번만 동작) — 앱 받기 링크만 숨기고 누름을 막는다 */
    val JS: String = """
(function(){
  var BAD=/^\/(app|buy|pricing|subscribe)(\/|$)/i, OURS=/(^|\.)coverfo\.(com|world)$/i;
  var CSS='a[href="/app"],a[href^="/app?"],a[href^="/app#"],a[href="https://coverfo.com/app"],a[href^="https://coverfo.com/app?"],a[href*=".apk"],a[href*="github.com/byoungju-web/coverfo-sori/releases"],'
    +'a[href^="/buy"],a[href^="/pricing"],a[href^="/subscribe"],a[href^="https://coverfo.com/buy"],a[href^="https://coverfo.com/pricing"],a[href^="https://coverfo.com/subscribe"]{display:none !important}';
  var WORD=/(크레딧\s*충전|충전\s*하기|충전하러|충전\s*→|구독\s*하기|요금제\s*보기|매달\s*자동\s*충전)/;
  function bad(href,base){ try{ var u=new URL(href,base); return (OURS.test(u.hostname)&&BAD.test(u.pathname))||/\.apk$/i.test(u.pathname)||(/github\.com$/i.test(u.hostname)&&/coverfo-sori\/releases/i.test(u.pathname)); }catch(x){ return false; } }
  function sweep(d){
    try{ d.querySelectorAll('button,a,[role=button]').forEach(function(b){ if(b.__cfS) return; var t=(b.textContent||'').trim(); if(t.length<=30&&WORD.test(t)){ b.style.setProperty('display','none','important'); b.__cfS=1; } }); }catch(x){}
  }
  function guard(d,base){
    if(!d||d.__cfStore) return; d.__cfStore=1;
    try{ d.documentElement.classList.add('cf-store'); }catch(e){}
    try{ var st=d.createElement('style'); st.id='cf-store-css'; st.textContent=CSS; (d.head||d.documentElement).appendChild(st); }catch(e){}
    d.addEventListener('click',function(e){
      var t=e.target; if(!t||!t.closest) return;
      var a=t.closest('a[href]'); if(!a) return;
      if(bad(a.getAttribute('href'),base)){ e.preventDefault(); e.stopImmediatePropagation(); }
    },true);
    sweep(d);
    try{ var tm=0; new MutationObserver(function(){ if(tm) return; tm=setTimeout(function(){ tm=0; sweep(d); frames(); },400); }).observe(d.documentElement,{childList:true,subtree:true}); }catch(e){}
  }
  /* 같은 주소(coverfo.com) 안 iframe 화면(릴레이 등)에도 */
  function frames(){ try{ document.querySelectorAll('iframe').forEach(function(f){ try{ var cd=f.contentDocument; if(cd&&cd.documentElement){ guard(cd,f.contentWindow.location.href); } else f.addEventListener('load',frames,{once:true}); }catch(x){} }); }catch(x){} }
  guard(document,location.href); frames();
})();
"""
}
