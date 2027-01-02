package com.coverfo.sori

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.browser.customtabs.CustomTabsIntent
import com.kakao.sdk.common.KakaoSdk
import com.kakao.sdk.navi.NaviClient
import com.kakao.sdk.navi.model.CoordType
import com.kakao.sdk.navi.model.Location
import com.kakao.sdk.navi.model.NaviOption
import java.io.ByteArrayInputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * coverfo 소리 — coverfo.com 을 그대로 보여 주는 화면 + 음성 비서(SoriService) 연결.
 * · 웹 화면의 🗣️ 소리 → window.CoverfoApp.startSori(로그인키) → 이 앱의 마이크 서비스가 대화를 맡는다.
 *   (다른 앱 위에서도 계속 듣고 말하려면 웹이 아니라 앱의 '포그라운드 서비스'가 마이크를 써야 한다)
 * · 길안내·지도·쇼핑 같은 다른 앱 주소(intent:// · kakaomap:// · 외부 사이트)는 그 앱/브라우저로 넘긴다.
 */
class MainActivity : Activity() {

    companion object {
        @Volatile var current: MainActivity? = null
        /* v54 🗺 coverfo 가 카카오맵·카카오내비를 열어 그쪽으로 넘어갔으면 true → 그 위에는 소리 아이콘을 띄우지 않는다 (말로 하는 대화는 그대로)
           카카오모빌리티 답변(2026-11-25): "화면 위에 오버레이 팝업을 띄워 서비스 UI를 가리거나 변형하는 행위도 제재 대상" — 확인 답을 받을 때까지 안전하게 */
        @Volatile var kakaoOut = false
        val KAKAO_PKGS = setOf("net.daum.android.map", "com.locnall.KimGiSa")   /* v57 소리가 말로 여는 앱(open_app)도 같은 목록으로 */
        private const val REQ_MIC = 11
        private const val REQ_NOTI = 12
        private const val REQ_FILE = 13
        private const val REQ_WAKE = 14
        private const val REQ_BRIEF = 15
        private const val REQ_PHONE = 16
        private const val REQ_LOC = 17   /* v22 📍 내 위치 (근처 주유소·주차장) */
        private const val REQ_MIC2 = 18  /* v48 🎙 크롬에서 온 🎙 를 앱이 직접 듣기 */
        private const val REQ_PICK = 19  /* v49 플레이판 📇 연락처 선택기로 한 사람 고르기 */
        private const val HOME = "https://coverfo.com/"
        /* Google 로그인이 끝나면 돌아올 곳 — v59: 앱 주소로 바로 (Supabase Redirect URLs 에 coverfosori://login 등록 필요)
           전에는 coverfo.com/app-login.html 을 거쳐 앱으로 넘겼는데, 그 페이지에서 "로그인을 마쳤어요" 가 뜬 채 멈추고 단추를 눌러야 했음 (이용자 폰) */
        private const val APP_LOGIN = "coverfosori://login"
        /* v66 메일 로그인 링크는 크롬에서 열려 크롬만 로그인되고 앱은 그대로였음 → 앱에서 보낸 링크는 coverfo.com/app-login.html 을 거쳐 앱으로 돌아오게
           (Supabase Redirect URLs 에 https://coverfo.com/app-login.html 등록 필요). 웹 화면 파일은 바꾸지 않고 앱이 보낼 때 돌아올 곳만 바꾼다 */
        private const val MAIL_LOGIN_JS = """(function(){
  if(window.__cfMailBack) return; window.__cfMailBack=1;
  var n=0;(function go(){
    var a=window.__cfSbClient&&window.__cfSbClient.auth, f=a&&a.signInWithOtp;
    if(typeof f!=='function'){ if(++n<40) setTimeout(go,250); return; }
    a.signInWithOtp=function(o){
      o=Object.assign({},o||{}); o.options=Object.assign({},o.options||{},{emailRedirectTo:'https://coverfo.com/app-login.html'});
      return f.call(a,o);
    };
  })();
})();"""
        /* 이 앱 안(웹뷰)에서 그대로 여는 곳: coverfo 와 로그인(카카오·네이버·애플·수파베이스) */
        private val INSIDE = listOf("coverfo.com", "podotalk.kr", "supabase.co", "kauth.kakao.com", "accounts.kakao.com",
            "logins.daum.net", "nid.naver.com", "appleid.apple.com", "accounts.google.com")
        /* v30 🏨 Hotels.com 은 이 앱 안(웹 화면)에서 연다 — 휴대폰에 넘기면 Hotels.com 앱이 열리는데,
           제휴 링크로 들어간 검색 결과에서 호텔을 누르면 상세가 빈 화면이 됨 (웹에서는 정상 — 이용자 폰 확인) */
        private val TRAVEL_IN = listOf("hotels.com")
        /* v31 ✈️🚗 익스피디아 제휴 링크(expedia.com/affiliate)는 앱 안에서 넘겨받고, 넘어간 최종 주소(expedia.co.kr …)만 익스피디아 앱으로.
           전에는 제휴 링크를 바로 휴대폰에 넘겨서 크롬이 잠깐 열렸다 익스피디아 앱으로 넘어갔음 (크롬의 마지막 탭이 번쩍 보임 — 이용자 폰 확인) */
        private val HOP_IN = listOf("prf.hn")
    }

    /* v30 Hotels.com 화면을 앱 안에서 보는 동안에는 그 사이트 안의 이동(예약 단계 포함)도 앱 안에서 — coverfo 로 돌아오면 끝 */
    @Volatile private var travelIn = false
    @Volatile private var hop = false   /* v31 제휴 링크를 앱 안에서 넘겨받는 중 */
    /* v34 ✈️🏨🚗 여행 화면(익스피디아 앱 · 앱 안 Hotels.com) 위 소리 아이콘 — 소리 대화를 켜지 않고 🎙 로 시켜도 뜬다.
       (전에는 소리 대화(서비스)가 켜져 있을 때만 떴음) · 누르면 coverfo 로 돌아와 🎙 바로 듣기 */
    @Volatile private var travelAt = 0L
    private var tBubble: Bubble? = null
    private fun showTravelBubble() {
        runOnUiThread {
            try {
                /* v39 아이콘은 하나만: 대화 아이콘이 떠 있으면 여행 아이콘은 띄우지 않음 */
                if (tBubble != null || SoriService.instance?.running == true || SoriService.instance?.hasBubble == true) return@runOnUiThread
                if (kakaoOut) return@runOnUiThread   /* v54 카카오맵·카카오내비 위에는 띄우지 않음 */
                if (!Bubble.allowed(this)) return@runOnUiThread   /* v49 플레이판은 이용자가 켠 경우만 */
                tBubble = Bubble(applicationContext, onClose = { tBubble = null; travelAt = 0L }) { travelTap() }.also { it.show(); it.standby(false) }
            } catch (e: Exception) { tBubble = null }
        }
    }
    fun hideTravelBubble() { runOnUiThread { try { tBubble?.hide() } catch (e: Exception) { }; tBubble = null } }   /* v39 대화 아이콘이 뜰 때 SoriService 가 부름 */

    /* v39 지금 화면이 coverfo 인지 (Hotels.com 을 앱 안에서 보는 중이면 false) — WebView 는 다른 스레드에서 못 읽어서 주소가 바뀔 때마다 적어 둠 */
    @Volatile var curHost = "coverfo.com"
    fun onCoverfo(): Boolean = curHost == "coverfo.com" || curHost.endsWith(".coverfo.com")
    private val afterHome = mutableListOf<String>()
    /* v59 🏨 Hotels.com 은 coverfo 화면 위에 겹친 화면(tw)에서 연다.
       전에는 같은 화면에서 열어서, 뒤로가기를 누르면 coverfo 를 처음부터 다시 불러와 방금 보던 창(한 번에 준비 등)이 사라지고
       로그인이 풀린 홈이 보였음 (이용자 폰). 이제 coverfo 화면은 그대로 두고 겹친 화면만 닫는다. */
    private var tw: WebView? = null
    @SuppressLint("SetJavaScriptEnabled")
    private fun openTravel(u: String) {
        try {
            val t = tw ?: WebView(this).also { v ->
                val s = v.settings
                s.javaScriptEnabled = true
                s.domStorageEnabled = true
                s.databaseEnabled = true
                s.setSupportMultipleWindows(false)
                s.userAgentString = web.settings.userAgentString
                CookieManager.getInstance().setAcceptThirdPartyCookies(v, true)
                v.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        val url = request.url.toString()
                        val sc = (request.url.scheme ?: "").lowercase()
                        val h = (request.url.host ?: "").lowercase()
                        if (sc == "http" || sc == "https") {
                            if (h == "coverfo.com" || h.endsWith(".coverfo.com")) { closeTravel(); if (!handleUrl(url)) web.loadUrl(url); return true }
                            return false   /* Hotels.com 안에서 이어지는 이동(예약 단계 포함)은 이 화면 안에서 */
                        }
                        return handleUrl(url)   /* intent:// 등은 예전처럼 */
                    }
                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        try { if (tw != null) curHost = (Uri.parse(url ?: "").host ?: "").lowercase() } catch (e: Exception) { }
                    }
                }
                (web.parent as ViewGroup).addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                tw = v
            }
            travelIn = true
            curHost = (Uri.parse(u).host ?: "").lowercase()
            t.loadUrl(u)
        } catch (e: Exception) {
            tw = null
            web.loadUrl(u)   /* 겹친 화면을 못 만들면 예전처럼 같은 화면에서 */
        }
    }
    fun closeTravel() {
        val t = tw ?: return
        tw = null
        try { (t.parent as? ViewGroup)?.removeView(t); t.stopLoading(); t.destroy() } catch (e: Exception) { }
        if (travelIn) { SoriService.instance?.hideBubble(); hideTravelBubble() }
        travelIn = false; hop = false
        curHost = try { (Uri.parse(web.url ?: HOME).host ?: "coverfo.com").lowercase() } catch (e: Exception) { "coverfo.com" }
    }
    /* v39 Hotels.com 화면에서 "뒤로 가": 그 화면 안에서 한 칸 뒤로 (더 없으면 coverfo — v59 겹친 화면을 닫아 보던 화면 그대로) */
    fun travelBack() { runOnUiThread { try { val t = tw; if (t != null) { if (t.canGoBack()) t.goBack() else closeTravel() } else if (web.canGoBack()) web.goBack() else web.loadUrl(HOME) } catch (e: Exception) { } } }
    /* v39 Hotels.com 화면에서 다른 명령: coverfo 홈으로 돌아온 뒤(화면이 다 뜬 다음) 명령을 화면에 넘김 — Hotels.com 화면에는 명령 받는 곳이 없음 */
    fun homeThenEmit(json: String) {
        runOnUiThread {
            if (tw != null) { closeTravel(); emit(json); return@runOnUiThread }   /* v59 겹친 화면만 닫으면 coverfo 화면이 그대로 있음 */
            synchronized(afterHome) { afterHome.add(json) }
            try { web.loadUrl(HOME) } catch (e: Exception) { }
        }
    }
    private fun travelTap() {
        hideTravelBubble(); travelAt = 0L
        try {
            startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("https://coverfo.com/?sori=talk"))   /* v37 누르면 소리 대화 (받아쓰기는 폰 음성 인식 — SoriService v37) */
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (e: Exception) { }
    }

    lateinit var web: WebView
    @Volatile var resumed = false
    private var pendingToken: String? = null       // 마이크·다른 앱 위 권한을 받은 뒤 시작할 로그인 키
    private var waitOverlay = false
    private var webPermission: PermissionRequest? = null
    private var pendingGeo: Pair<String, GeolocationPermissions.Callback>? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingLogin: String? = null       // 화면을 다 불러온 뒤 넣을 로그인 값(JSON)
    /* v48 🎙 크롬에서 온 🎙 (coverfosori://mic2): 앱이 직접 한 번 듣기 */
    private var micOnce: MicOnce? = null
    private var pendingMic2 = false                // 화면을 다 불러온 뒤 듣기 시작
    private var pendingMicText: String? = null     // 홈 화면을 다시 불러온 뒤 넘길 들은 말
    private var kakaoKey = ""
    private var pendingWake: Pair<String, String>? = null   // 마이크 권한을 받은 뒤 켤 이름 대기 (이름, 로그인 키)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        BeepMute.recover(this)   /* v64 */

        val root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        /* 안드로이드 15: 화면이 상태바 밑까지 그려지므로 그만큼 띄운다 */
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                /* v32 여백은 여기서 이미 띄웠으니 웹 화면에는 넘기지 않는다 — 넘기면 웹(env(safe-area-inset-bottom))이 한 번 더 띄워
                   홈 하단 탭과 폰 아래 버튼 사이가 벌어짐 (크롬에서는 붙어 있음 — 이용자 폰 확인) */
                WindowInsets.CONSUMED
            }
        }

        val s = web.settings
        s.javaScriptEnabled = true
        s.setGeolocationEnabled(true)   /* v22 📍 */
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.setSupportMultipleWindows(false)
        /* 스토어용은 ' store' 를 붙여 웹이 구분할 수 있게 (스토어 정책상 화면에서 빼야 하는 것들) */
        s.userAgentString = s.userAgentString + " CoverfoSori/1" + (if (BuildConfig.STORE) " store" else "")
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "CoverfoApp")

        web.webViewClient = object : WebViewClient() {
            /* v65 🛒 플레이판에서는 토스 결제창을 불러오지 않는다 (앱 안 결제는 구글 결제만) */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (StoreGuard.otherPay(request.url)) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                else super.shouldInterceptRequest(view, request)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) {
                    /* v65 화면 안 화면(iframe)에서 충전으로 가도 구글 결제 화면으로 */
                    val g = StoreGuard.pay(request.url.toString()) ?: return false
                    view.post { view.loadUrl(g) }
                    return true
                }
                return handleUrl(request.url.toString())
            }

            /* v27 🛒 화면 안 이동(주소만 바뀌는 경우 포함)으로 충전 화면 등이 열리면 되돌린다 · 스크립트도 다시 넣는다 */
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                /* v30 🏨 뒤로가기 등으로 coverfo 화면에 돌아오면 Hotels.com 안 보기 끝 */
                if (tw == null) try { val h = (Uri.parse(url ?: "").host ?: "").lowercase(); curHost = h; if (h == "coverfo.com" || h.endsWith(".coverfo.com")) { if (travelIn) { SoriService.instance?.hideBubble(); hideTravelBubble() }; travelIn = false; hop = false } } catch (e: Exception) { }
                if (!BuildConfig.STORE) return
                StoreGuard.pay(url)?.let { g -> view.evaluateJavascript("location.replace('$g')", null); return }   /* v65 */
                if (StoreGuard.blocked(url)) {
                    storeBlocked()
                    view.post { if (view.canGoBack()) view.goBack() else view.loadUrl(HOME) }
                    return
                }
                view.evaluateJavascript(StoreGuard.JS, null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                /* v39 Hotels.com 에서 돌아온 뒤 미뤄 둔 소리 명령을 화면에 넘김 (화면 스크립트가 준비될 시간을 조금 줌) */
                try {
                    val h = (Uri.parse(url).host ?: "").lowercase(); if (tw == null) curHost = h
                    if (h == "coverfo.com" || h.endsWith(".coverfo.com")) {
                        val list = synchronized(afterHome) { val l = afterHome.toList(); afterHome.clear(); l }
                        if (list.isNotEmpty()) web.postDelayed({ list.forEach { emit(it) } }, 1500)
                    }
                } catch (e: Exception) { }
                /* v27 🛒 구글 플레이판: 충전·앱 내려받기·사람끼리 채팅을 화면에서 뺀다 (APK판은 그대로) */
                if (BuildConfig.STORE) view.evaluateJavascript(StoreGuard.JS, null)
                if (onCoverfo()) view.evaluateJavascript(MAIL_LOGIN_JS, null)   /* v66 */
                if (Gplay.ON && onCoverfo() && !url.startsWith(StoreGuard.PAY)) Gplay.checkLeft(this@MainActivity)   /* v65 결제는 됐는데 충전 안 된 것 마무리 */
                if (pendingLogin != null) giveLogin(0)   /* v67 */
                /* v48 🎙 크롬에서 온 🎙: 홈이 뜨면 듣기 시작 · 들은 말이 기다리고 있으면 넘기기 */
                if (onCoverfo()) {
                    if (pendingMic2) { pendingMic2 = false; web.postDelayed({ startMic2() }, 700) }
                    pendingMicText?.let { t -> pendingMicText = null; web.postDelayed({ micText(t, false) }, 1500) }
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            /* 웹의 🎙 음성 입력(마이크) */
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    /* v63 미국에서는 마이크 동의를 먼저 (UsMic) */
                    if (request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                        !UsMic.pass(this@MainActivity, { request.deny() }, { usMicDone(); webMic(request) })) return@runOnUiThread
                    webMic(request)
                }
            }
            private fun webMic(request: PermissionRequest) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    request.grant(request.resources)
                } else {
                    webPermission = request
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                }
            }

            /* v22 📍 내 위치: coverfo.com 화면이 물을 때만 · 처음 한 번 안드로이드 위치 권한을 묻는다 (대략 위치만 허용해도 됨) */
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                val ours = origin.startsWith("https://coverfo.com") || origin.startsWith("https://www.coverfo.com")
                if (!ours) { callback.invoke(origin, false, false); return }
                runOnUiThread {
                    val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (fine || coarse) callback.invoke(origin, true, false)
                    else {
                        pendingGeo?.let { it.second.invoke(it.first, false, false) }
                        pendingGeo = Pair(origin, callback)
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOC)
                    }
                }
            }

            /* 사진 올리기 */
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        takeLogin(intent)
        askPerm(intent)
        pendingMic2 = isMic2(intent)   /* v48 */
        val start = if (isMic(intent)) HOME + "?sori=mic" else if (pendingMic2) HOME else intent?.dataString?.takeIf { it.startsWith("https://coverfo.com") } ?: HOME   /* v47 크롬에서 온 🎙 */
        web.loadUrl(start)
    }

    /* ── 주소 처리: coverfo·로그인은 안에서, 나머지는 그 앱(카카오맵·카카오내비·쿠팡…)이나 브라우저로 ── */
    /* v27 🛒 구글 플레이판에서 열 수 없는 화면 */
    private fun storeBlocked() {
        runOnUiThread { try { android.widget.Toast.makeText(this, "구글 플레이 앱에서는 열 수 없는 화면이에요", android.widget.Toast.LENGTH_SHORT).show() } catch (e: Exception) { } }
    }

    fun handleUrl(u: String): Boolean {
        StoreGuard.pay(u)?.let { g -> runOnUiThread { web.loadUrl(g) }; return true }   /* v65 🛒 충전 → 구글 결제 화면 */
        if (StoreGuard.blocked(u)) { storeBlocked(); return true }
        val uri = Uri.parse(u)
        val scheme = (uri.scheme ?: "").lowercase()
        if (scheme == "http" || scheme == "https") {
            val host = (uri.host ?: "").lowercase()
            /* Google 로그인: Google 은 앱 안 화면(웹뷰) 로그인을 막는다 → 크롬 창(Custom Tab)에서 열고, 끝나면 APP_LOGIN 으로 돌아오게 */
            if (host.endsWith("supabase.co") && (uri.path ?: "").contains("/auth/v1/authorize") && uri.getQueryParameter("provider") == "google") {
                val b = uri.buildUpon().clearQuery()
                for (k in uri.queryParameterNames) {
                    if (k == "redirect_to") b.appendQueryParameter(k, APP_LOGIN)
                    else for (v in uri.getQueryParameters(k)) b.appendQueryParameter(k, v)
                }
                if (uri.getQueryParameter("redirect_to") == null) b.appendQueryParameter("redirect_to", APP_LOGIN)
                val target = b.build()
                try {
                    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, target)
                } catch (e: Exception) {
                    openExternal(Intent(Intent.ACTION_VIEW, target))
                }
                return true
            }
            if (INSIDE.any { host == it || host.endsWith(".$it") }) {
                if (host == "coverfo.com" || host.endsWith(".coverfo.com")) { if (travelIn) { SoriService.instance?.hideBubble(); hideTravelBubble() }; travelIn = false }
                return false
            }
            if (TRAVEL_IN.any { host == it || host.endsWith(".$it") }) {   /* v30 🏨 */
                openTravel(u)   /* v59 coverfo 화면 위 겹친 화면에서 */
                SoriService.instance?.showBubble(true)   /* v33 🏨 앱 안 Hotels.com 화면에도 소리 아이콘 · v39 명령 뒤 20초가 지나도 (대화 중이면 늘) */
                showTravelBubble()   /* v34 소리 대화가 꺼져 있어도 */
                return true
            }
            if (travelIn) return false   /* v30 🏨 Hotels.com 안에서 이어지는 이동 */
            /* v31 ✈️🚗 */
            if (((host == "expedia.com" || host == "www.expedia.com") && (uri.path ?: "").startsWith("/affiliate")) || HOP_IN.any { host == it || host.endsWith(".$it") }) { hop = true; travelAt = System.currentTimeMillis(); return false }
            if (host.contains("expedia.") || host.endsWith("hotels.com")) travelAt = System.currentTimeMillis()   /* v34 */
            openExternal(Intent(Intent.ACTION_VIEW, uri))
            if (hop) {   /* v31 넘겨받기가 끝나 최종 주소를 앱으로 넘겼으면, 이 앱 화면은 coverfo 그대로 (빈 화면이 남았으면 되돌림) */
                hop = false
                web.post { try { val h = (Uri.parse(web.url ?: "").host ?: "").lowercase(); if (!(h == "coverfo.com" || h.endsWith(".coverfo.com")) && web.canGoBack()) web.goBack() } catch (e: Exception) { } }
            }
            return true
        }
        if (scheme == "intent") {
            try {
                val it = Intent.parseUri(u, Intent.URI_INTENT_SCHEME)
                it.addCategory(Intent.CATEGORY_BROWSABLE)
                it.component = null
                it.selector = null
                try {
                    travelAt = System.currentTimeMillis()   /* v35 intent:// 로 연 앱(카카오맵·카카오내비 등) 위에도 소리 아이콘 */
                    kakaoOut = isKakao(it)   /* v54 카카오 앱이면 아이콘 없이 */
                    startActivity(it)
                } catch (e: ActivityNotFoundException) {
                    val fb = it.getStringExtra("browser_fallback_url")
                    if (!fb.isNullOrEmpty()) {
                        if (!handleUrl(fb)) web.loadUrl(fb)
                    } else {
                        val pkg = it.`package`
                        if (!pkg.isNullOrEmpty()) openExternal(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
                    }
                }
            } catch (e: Exception) {
            }
            return true
        }
        if (scheme == "about" || scheme == "javascript" || scheme == "data" || scheme == "blob") return false
        /* tel: sms: kakaomap: kakaonavi-sdk: supertoss: market: … */
        openExternal(Intent(Intent.ACTION_VIEW, uri))
        return true
    }

    /* v54 🗺 여는 곳이 카카오맵·카카오내비(앱 또는 카카오맵 주소)인가 */
    private fun isKakao(i: Intent): Boolean {
        return try {
            val d = i.data
            val sc = (d?.scheme ?: "").lowercase()
            val h = (d?.host ?: "").lowercase()
            val rp: String? = try { packageManager.resolveActivity(i, 0)?.activityInfo?.packageName } catch (e: Exception) { null }
            val pkg = i.`package` ?: rp ?: ""
            pkg in KAKAO_PKGS || sc.startsWith("kakaomap") || sc.startsWith("kakaonavi") ||
                h == "map.kakao.com" || h == "m.map.kakao.com" || h == "place.map.kakao.com" || h.endsWith(".map.kakao.com") || h.startsWith("kakaonavi")
        } catch (e: Exception) { false }
    }

    private fun openExternal(i: Intent) {
        /* v35 coverfo 가 연 다른 앱(지도·맛집·내비·익스피디아…) 위에도 소리 아이콘 — 전화·문자·메일·스토어는 빼고 */
        val sc = (i.data?.scheme ?: "").lowercase()
        if (sc !in listOf("tel", "sms", "smsto", "mailto", "market")) { travelAt = System.currentTimeMillis(); kakaoOut = isKakao(i) }   /* v54 */
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (e: Exception) {
        }
    }

    /* ── 화면(웹)에 알리기: window.cfLiveNative('{...}') ── */
    fun emit(json: String) {
        runOnUiThread {
            try {
                web.evaluateJavascript("window.cfLiveNative&&window.cfLiveNative(" + JSONObject.quote(json) + ")", null)
            } catch (e: Exception) {
            }
        }
    }

    fun js(code: String) {
        runOnUiThread {
            try {
                web.evaluateJavascript(code, null)
            } catch (e: Exception) {
            }
        }
    }

    /* ── 소리 시작: 마이크 권한 → (처음 한 번) 다른 앱 위에 표시 권한 안내 → 서비스 ── */
    fun startSori(token: String) {
        /* v63 미국에서는 마이크 동의를 먼저 (UsMic) — 다른 나라는 바로 아래로 */
        if (!UsMic.pass(this, { emit("{\"type\":\"sori.state\",\"state\":\"ended\",\"msg\":\"마이크 사용에 동의해야 말로 대화할 수 있어요\"}") }, { usMicDone(); startSori(token) })) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingToken = token
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            /* 알림(대화 중 표시·끝내기 단추)은 거절해도 대화는 된다 — 한 번만 묻는다 */
            val p = getSharedPreferences("sori", MODE_PRIVATE)
            if (!p.getBoolean("askedNoti", false)) {
                p.edit().putBoolean("askedNoti", true).apply()
                pendingToken = token
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTI)
                return
            }
        }
        /* v49 플레이판: '다른 앱 위 아이콘'은 이용자가 소리 화면에서 켜는 선택 기능 — 대화를 시작할 때 묻지 않는다 */
        if (!BuildConfig.STORE && !Settings.canDrawOverlays(this)) {
            val p = getSharedPreferences("sori", MODE_PRIVATE)
            if (!p.getBoolean("overlayLater", false)) {
                AlertDialog.Builder(this)
                    .setTitle("다른 앱 위에 표시를 허용할까요?")
                    .setMessage("카카오맵®·유튜브 같은 다른 앱을 보는 중에도 말로 한 명령(앱 열기·길안내 등)을 바로 실행하려면 허용해 주세요. (소리 아이콘은 소리 창에서 켤 때만 떠요)")
                    .setNegativeButton("다음에 하기") { _, _ ->
                        p.edit().putBoolean("overlayLater", true).apply()
                        launchService(token)
                    }
                    .setPositiveButton("권한 설정") { _, _ ->
                        pendingToken = token
                        waitOverlay = true
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } catch (e: Exception) {
                            waitOverlay = false
                            launchService(token)
                        }
                    }
                    .setCancelable(false)
                    .show()
                return
            }
        }
        launchService(token)
    }

    /* v63 동의한 것을 화면에 알린다 → cf-consent.js 가 로그인한 계정에 기록 */
    private fun usMicDone() { js("window.cfConsent&&window.cfConsent.appMic&&window.cfConsent.appMic()") }

    private fun launchService(token: String) {
        pendingToken = null
        val i = Intent(this, SoriService::class.java).putExtra("token", token)
        try {
            startForegroundService(i)
        } catch (e: Exception) {
            emit("{\"type\":\"sori.state\",\"state\":\"ended\",\"msg\":\"시작하지 못했어요\",\"error\":" + JSONObject.quote(e.message ?: "") + "}")
        }
    }

    /* v23: 예전에 켜 둔 '이름 부르기 대기'를 한 번 끈다 (업데이트 후 첫 화면) */
    private fun retireWake() {
        val p = SoriService.prefs(this)
        if (p.getBoolean("wakeRetired23", false)) return
        val was = p.getBoolean("wakeOn", false)
        p.edit().putBoolean("wakeOn", false).putBoolean("wakeRetired23", true).apply()
        if (was && SoriService.instance != null) {
            try { startService(Intent(this, SoriService::class.java).setAction("wake_off")) } catch (e: Exception) { }
        }
    }

    /* ── ① 이름 부르기 대기 켜기·끄기 ── */
    fun setWake(on: Boolean, name: String, token: String) {
        /* v859: 이름 부르기를 다시 쓸 수 있게 — 처음에는 꺼짐, 소리 창에서 직접 켠 사람만.
           coverfo 화면이 보일 때만 듣는다 (다른 앱으로 넘어가면 onStop 에서 마이크를 놓는다 — 주변 말소리에 덜 반응하게) */
        val p = SoriService.prefs(this)
        if (name.isNotBlank()) {
            val clean = name.filter { it.isLetterOrDigit() }.take(10)
            if (clean.isNotEmpty() && clean != SoriService.wakeName(this)) {
                p.edit().putString("wakeName", clean).putString("wakeAlts", "[]").apply()   // 이름이 바뀌면 시험으로 더한 말은 지운다
                if (SoriService.instance != null) startService(Intent(this, SoriService::class.java).setAction("wake_names"))
            }
        }
        if (token.isNotBlank()) fetchDevice(token)
        if (!on) {
            p.edit().putBoolean("wakeOn", false).apply()
            if (SoriService.instance != null) startService(Intent(this, SoriService::class.java).setAction("wake_off"))
            wakeEmitState()
            return
        }
        if (!UsMic.pass(this, { emit("{\"type\":\"sori.wake\",\"state\":\"error\",\"msg\":\"마이크 사용에 동의해야 이름을 듣고 대답할 수 있어요\"}") }, { usMicDone(); setWake(true, name, token) })) return   /* v63 */
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingWake = Pair(name, token)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_WAKE)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !p.getBoolean("askedNotiWake", false)) {
            p.edit().putBoolean("askedNotiWake", true).apply()
            pendingWake = Pair(name, token)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTI)
            return
        }
        /* 처음 한 번: 마이크가 늘 켜져 있다는 것을 분명히 알리고 동의를 받는다 (구글 플레이 정책) */
        if (!p.getBoolean("wakeAgreed", false)) {
            AlertDialog.Builder(this)
                .setTitle("'" + SoriService.wakeName(this) + "' 하고 부르면 대답할까요?")
                .setMessage("coverfo 화면이 보이는 동안 이름을 들으려고 마이크가 켜져 있어요. 다른 앱으로 넘어가면 꺼져요.\n\n" +
                    "• 소리는 폰 안에서만 이름을 찾는 데 쓰이고, 서버로 보내지 않아요.\n" +
                    "• 이름이 들린 뒤의 말만 대화로 보내요. 대화는 1분마다 크레딧이 차감돼요.\n" +
                    "• 대기 중에는 알림창에 표시가 늘 보이고, 알림의 '대기 끄기'나 이 화면에서 언제든 끌 수 있어요.\n" +
                    "• 처음 켤 때 음성 인식 파일(약 80MB)을 한 번 내려받아요. 와이파이에서 켜 주세요.")
                .setNegativeButton("취소") { _, _ -> wakeEmitState() }
                .setPositiveButton("동의하고 켜기") { _, _ ->
                    p.edit().putBoolean("wakeAgreed", true).apply()
                    setWake(true, "", "")
                }
                .setCancelable(false)
                .show()
            return
        }
        p.edit().putBoolean("wakeOn", true).apply()
        startWakeService()
        /* 다른 앱이 앞에 있을 때 앱을 열거나 coverfo 화면을 불러오려면 필요 (없어도 대기·대화는 됨) */
        if (!Settings.canDrawOverlays(this) && !p.getBoolean("overlayAskedWake", false)) {
            p.edit().putBoolean("overlayAskedWake", true).apply()
            AlertDialog.Builder(this)
                .setTitle("다른 앱 위에 표시를 허용할까요?")
                .setMessage("유튜브·카카오맵® 같은 다른 앱을 보는 중에 \"카톡 켜 줘\"처럼 말해서 앱을 열려면 이 권한이 필요해요.")
                .setNegativeButton("다음에 하기", null)
                .setPositiveButton("권한 설정") { _, _ ->
                    try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
                }
                .show()
        }
        wakeEmitState()
    }

    /* ── v5 💬 카톡 자동 보내기 켜기 (APK판만): 접근성은 이용자가 설정에서 직접 켜야 한다 ── */
    fun kakaoAutoSetup() {
        if (!KakaoSend.autoAvailable()) return
        if (KakaoSend.autoEnabled(this)) {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { }
            return
        }
        AlertDialog.Builder(this)
            .setTitle("카톡 자동 보내기를 켤까요?")
            .setMessage("\"소리야, 미팅 준비해서 카톡으로도 보내\"처럼 시키고 보내기를 확인하면, 카톡 공유 화면에서 받는 사람 이름으로 대화방을 찾아 대신 눌러 줘요.\n\n" +
                "• 카카오톡® 화면만 보고, 화면 내용은 저장하거나 어디로도 보내지 않아요.\n" +
                "• 보내기를 확인했을 때만 동작하고, 언제든 끌 수 있어요.\n\n" +
                "켜는 방법: 설정 열기 → '설치된 앱'(또는 '다운로드한 앱') → 'coverfo 소리 · 카톡 자동 보내기' → 켜기\n\n" +
                "'제한된 설정' 이라고 나오면: 아래 '앱 정보' → 오른쪽 위 ⋮ → '제한된 설정 허용' → 다시 설정 열기")
            .setNegativeButton("취소", null)
            .setNeutralButton("앱 정보") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
            }
            .setPositiveButton("설정 열기") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) { }
            }
            .show()
    }

    private fun startWakeService() {
        try {
            startForegroundService(Intent(this, SoriService::class.java).setAction("wake_on"))
        } catch (e: Exception) {
            emit("{\"type\":\"sori.wake\",\"state\":\"error\",\"msg\":" + JSONObject.quote("대기를 시작하지 못했어요: " + (e.message ?: "")) + "}")
        }
    }

    fun wakeStateJson(): String {
        val p = SoriService.prefs(this)
        val alts = JSONArray()
        SoriService.wakeAlts(this).forEach { alts.put(it) }
        return JSONObject()
            .put("on", p.getBoolean("wakeOn", false))
            .put("name", SoriService.wakeName(this))
            .put("alts", alts)
            .put("model", VoskStore.ready(this))
            .put("device", (p.getString("device", "") ?: "").isNotEmpty())
            .put("overlay", Settings.canDrawOverlays(this))
            .put("store", BuildConfig.STORE)
            .put("v2", true)   /* v859 */
            .toString()
    }

    private fun wakeEmitState() {
        emit(JSONObject(wakeStateJson()).put("type", "sori.wake").put("state", "config").toString())
    }

    /* 대기 중 대화를 시작할 때 쓰는 'coverfo 소리 기기 키' (30일) — 로그인 키(1시간)를 주고 받아 둔다 */
    private fun fetchDevice(token: String) {
        Thread {
            try {
                val req = Request.Builder().url("https://coverfo.com/api/talk-live")
                    .header("Authorization", "Bearer $token")
                    .post("{\"op\":\"device\"}".toRequestBody("application/json".toMediaType()))
                    .build()
                OkHttpClient().newCall(req).execute().use { r ->
                    val j = try { JSONObject(r.body?.string() ?: "") } catch (e: Exception) { null }
                    val d = j?.optString("device") ?: ""
                    if (r.code == 200 && d.isNotEmpty()) SoriService.prefs(this).edit().putString("device", d).apply()
                }
            } catch (e: Exception) { }
        }.start()
    }

    /* v20 📞 소리가 연락처·전화 권한이 필요할 때 화면에서 묻는다 (SoriService.askPerm → askPerm 꼬리표) */
    private fun askPerm(i: Intent?): Boolean {
        /* v49 플레이판: 소리가 아직 저장하지 않은 사람을 찾으면 연락처 선택기를 연다 */
        val pick = i?.getStringExtra("pickContact")
        if (pick != null) { i?.removeExtra("pickContact"); pickContact(pick); return true }
        val p = i?.getStringExtra("askPerm") ?: return false
        i.removeExtra("askPerm")
        if (p != Manifest.permission.READ_CONTACTS && p != Manifest.permission.CALL_PHONE) return true
        if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(p), REQ_PHONE)
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ok = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (requestCode == REQ_LOC) {   /* v22 📍: 정확·대략 중 하나라도 허용하면 */
            val any = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
            pendingGeo?.let { it.second.invoke(it.first, any, false) }
            pendingGeo = null
            return
        }
        if (requestCode == REQ_MIC2) {   /* v48 🎙 */
            if (ok) startMic2() else micState("error", "마이크 사용을 허용해야 들을 수 있어요 · 설정 → 애플리케이션 → coverfo 소리 → 권한")
            return
        }
        if (requestCode == REQ_PHONE) {
            val what = if (permissions.firstOrNull() == Manifest.permission.CALL_PHONE) "전화" else "연락처"
            SoriService.instance?.relayLog(if (ok) "✅ $what 권한을 허용했어요 · 다시 말씀해 주세요" else "⚠️ $what 권한을 허용하지 않았어요")
            return
        }
        if (requestCode == REQ_MIC) {
            webPermission?.let { if (ok) it.grant(it.resources) else it.deny() }
            webPermission = null
            val t = pendingToken
            if (t != null) {
                if (ok) startSori(t) else {
                    pendingToken = null
                    emit("{\"type\":\"sori.state\",\"state\":\"ended\",\"msg\":\"마이크 사용을 허용해 주세요\"}")
                }
            }
        } else if (requestCode == REQ_NOTI) {
            pendingToken?.let { startSori(it) }
            pendingWake?.let { (n, t) -> pendingWake = null; setWake(true, n, t) }
        } else if (requestCode == REQ_WAKE) {
            val pw = pendingWake
            pendingWake = null
            if (pw != null) {
                if (ok) setWake(true, pw.first, pw.second)
                else emit("{\"type\":\"sori.wake\",\"state\":\"error\",\"msg\":\"마이크 사용을 허용해야 이름을 듣고 대답할 수 있어요\"}")
            }
        }
    }

    /* ── v49 플레이판 📇 연락처 선택기 (READ_CONTACTS 없이 고른 한 사람만 읽음) ── */
    private var pickAlias = ""
    fun pickContact(alias: String) {
        runOnUiThread {
            pickAlias = alias
            try {
                startActivityForResult(Intent(Intent.ACTION_PICK, android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI), REQ_PICK)
            } catch (e: Exception) {
                SoriService.instance?.relayLog("⚠️ 연락처 고르는 화면을 열지 못했어요")
            }
        }
    }
    private fun onPicked(data: Intent?) {
        val alias = pickAlias
        pickAlias = ""
        val uri = data?.data ?: return
        try {
            val cols = arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER)
            contentResolver.query(uri, cols, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0) ?: ""
                    val num = c.getString(1) ?: ""
                    if (PhoneActs.digits(num).length >= 3) {
                        PhoneActs.favAdd(this, alias.ifEmpty { name }, name, num)
                        val a = PhoneActs.cleanName(alias.ifEmpty { name })
                        SoriService.instance?.contactPicked(a, name) ?: android.widget.Toast.makeText(this, "'$a' = $name 님으로 저장했어요", android.widget.Toast.LENGTH_SHORT).show()
                        emit(JSONObject().put("type", "sori.fav").put("list", PhoneActs.favList(this)).toString())
                    }
                }
            }
        } catch (e: Exception) {
            SoriService.instance?.relayLog("⚠️ 고른 연락처를 읽지 못했어요")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK) {
            if (resultCode == RESULT_OK) { onPicked(data) } else { pickAlias = "" }
            return
        }
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        current = this
        kakaoOut = false   /* v54 coverfo 로 돌아왔으면 풀기 */
        if (travelIn) { SoriService.instance?.showBubble(true); showTravelBubble() } else { SoriService.instance?.hideBubble(); hideTravelBubble() }   /* v33 🏨 · v34 */
        retireWake()
        /* 이름 대기를 켜 두었는데 서비스가 없으면(폰을 껐다 켰거나 앱이 정리됐을 때) 화면이 보일 때 다시 켠다 */
        if (SoriService.prefs(this).getBoolean("wakeOn", false) && SoriService.instance == null && !UsMic.need(this) &&   /* v63 동의 전에는 저절로 켜지 않음 */
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startWakeService()
        } else {
            /* v14: coverfo 화면이 보이면 '소리야' 대기가 멈춰 있지 않은지 확인하고 다시 켠다 */
            try { SoriService.instance?.ensureWake() } catch (e: Exception) { }
        }
        /* '권한 설정' 에서 돌아왔으면(허용 여부와 상관없이) 시작 */
        if (waitOverlay) {
            waitOverlay = false
            pendingToken?.let { launchService(it) }
        }
    }

    /* v859: coverfo 화면이 안 보이면 이름 듣기를 멈춘다 (대화 중이면 그대로 · 돌아오면 onResume 에서 다시 켬) */
    override fun onStop() {
        super.onStop()
        SoriService.instance?.sleepWake()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        micOnce?.cancel(); micOnce = null   /* v48 🎙 화면을 떠나면 그만 듣기 */
        /* 다른 앱으로 넘어가면(대화 중일 때) 다른 앱 위에 🗣️ 아이콘 */
        SoriService.instance?.showBubble()
        /* v34 coverfo 가 방금(20초 안) 여행 화면(익스피디아 등)을 열어 넘어간 거면 소리 대화가 꺼져 있어도 아이콘 */
        if (System.currentTimeMillis() - travelAt < 20_000L) showTravelBubble()
    }

    /* v47 🎙 coverfosori://mic — 크롬(웹) coverfo 에서 🎙 를 누르면 이 앱이 열려 홈 🎙 로 듣기 (틱 소리 없이) · v48 부터 웹은 mic2 를 씀 (예전 웹 주소를 위해 남겨 둠) */
    private fun isMic(i: Intent?): Boolean { val d = i?.data ?: return false; return d.scheme == "coverfosori" && d.host == "mic" }
    /* v48 🎙 coverfosori://mic2 — 웹 음성 인식을 거치지 않고 이 앱이 폰 음성 인식으로 직접 한 번 듣는다 (MicOnce)
       → "마이크 사용을 허용해 주세요" 창이 뜨지 않음 · 들은 말은 화면의 window.cfMicText 로 넘겨 홈 🎙 와 같이 실행 */
    private fun isMic2(i: Intent?): Boolean { val d = i?.data ?: return false; return d.scheme == "coverfosori" && d.host == "mic2" }

    private fun startMic2() {
        runOnUiThread {
            if (!UsMic.pass(this, { micState("error", "마이크 사용에 동의해야 들을 수 있어요") }, { usMicDone(); startMic2() })) return@runOnUiThread   /* v63 */
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC2)   /* 처음 한 번만 (허용하면 안드로이드가 기억) */
                return@runOnUiThread
            }
            micOnce?.cancel()
            val lang = GoogleStt.langTag(java.util.Locale.getDefault().language)
            micOnce = MicOnce(this, lang, object : MicOnce.Cb {
                override fun onState(state: String, msg: String) { micState(state, msg) }
                override fun onText(text: String) { micOnce = null; micText(text, true) }
            })
            micOnce?.start()
        }
    }

    private fun micState(state: String, msg: String) {
        if (state == "error") micOnce = null
        js("window.cfMicState&&window.cfMicState(" + JSONObject.quote(state) + "," + JSONObject.quote(msg) + ")")
    }

    /** 들은 말을 화면에 넘긴다. 지금 화면이 홈이 아니면(받을 곳이 없으면) 홈을 다시 불러온 뒤 한 번 더 */
    private fun micText(text: String, retry: Boolean) {
        runOnUiThread {
            try {
                web.evaluateJavascript("(function(t){return window.cfMicText&&window.cfMicText(t)?'ok':'no'})(" + JSONObject.quote(text) + ")") { r ->
                    if (retry && r?.contains("ok") != true) { pendingMicText = text; web.loadUrl(HOME) }
                }
            } catch (e: Exception) { }
        }
    }

    /* coverfosori://login?at=…&rt=… (또는 ?code=…) → 화면(웹)에 로그인 값 전달 */
    private fun takeLogin(i: Intent?): Boolean {
        val d = i?.data ?: return false
        if (d.scheme != "coverfosori" || d.host != "login") return false
        val j = JSONObject()
        d.getQueryParameter("code")?.let { j.put("code", it) }
        d.getQueryParameter("at")?.let { j.put("at", it) }
        d.getQueryParameter("rt")?.let { j.put("rt", it) }
        /* v59 Supabase 가 앱 주소로 바로 돌려보낼 때는 값이 # 뒤에 붙어 옴 (#access_token=…&refresh_token=…) */
        try {
            val f = d.encodedFragment
            if (!f.isNullOrEmpty()) {
                val q = Uri.parse("x://x?$f")
                q.getQueryParameter("access_token")?.let { j.put("at", it) }
                q.getQueryParameter("refresh_token")?.let { j.put("rt", it) }
                val er = q.getQueryParameter("error_description") ?: q.getQueryParameter("error")
                if (er != null && j.length() == 0) { runOnUiThread { try { android.widget.Toast.makeText(this, "로그인을 마치지 못했어요: $er", android.widget.Toast.LENGTH_LONG).show() } catch (e: Exception) { } } }
            }
        } catch (e: Exception) { }
        if (j.length() == 0) return true
        pendingLogin = j.toString()
        return true
    }

    /* v67 로그인 값을 홈 화면에 넘긴다. 받는 함수(cfAppSession)는 홈에만 있으므로 다른 화면(충전 등)이면 홈을 열고, 화면이 준비될 때까지 기다린다.
       전에는 홈이 아니거나 준비가 늦으면 값을 버리고 아무 말도 하지 않아, 로그인했는데 안 된 것처럼 보였음 */
    private var loginRun = 0
    private var loginHome = ""   /* 이 로그인 값 때문에 홈을 이미 열었는지 (한 번만) */
    private fun giveLogin(n: Int, run: Int = ++loginRun) {
        if (run != loginRun) return
        val p = pendingLogin ?: return
        val path = try { Uri.parse(web.url ?: "").path ?: "" } catch (e: Exception) { "" }
        if (n == 0 && !(onCoverfo() && (path.isEmpty() || path == "/")) && loginHome != p) { loginHome = p; web.loadUrl(HOME); return }   /* 다 불러오면 onPageFinished 가 다시 부른다 */
        web.evaluateJavascript("(typeof window.cfAppSession==='function'&&window.__cfSbClient)?(window.cfAppSession($p),'ok'):'no'") { v ->
            if (run != loginRun || pendingLogin == null) return@evaluateJavascript
            if (v?.contains("ok") == true) pendingLogin = null
            else if (n < 40) web.postDelayed({ giveLogin(n + 1, run) }, 500)
            else {
                pendingLogin = null
                try { android.widget.Toast.makeText(this, "로그인을 마치지 못했어요. 인터넷을 확인하고 다시 해 주세요", android.widget.Toast.LENGTH_LONG).show() } catch (e: Exception) { }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (askPerm(intent)) return
        closeTravel()   /* v59 소리 아이콘·알림 등으로 돌아오면 겹친 Hotels.com 화면은 닫고 coverfo 로 */
        /* v48 🎙 크롬에서 온 🎙 (mic2): 홈이 떠 있으면 바로 듣고, 아니면 홈을 불러온 뒤 듣기 */
        if (isMic2(intent)) {
            if (onCoverfo()) startMic2() else { pendingMic2 = true; web.loadUrl(HOME) }
            return
        }
        if (takeLogin(intent)) {
            if (pendingLogin != null) giveLogin(0)   /* v67 앱이 이미 열려 있으면 바로 */
            return
        }
        /* v33 Hotels.com 화면에서 아이콘을 누르면 coverfo 로 돌아와 소리 대화 창 */
        if (intent.getBooleanExtra("openChat", false)) js("window.cfLiveOpen?window.cfLiveOpen():(location.href='https://coverfo.com/?sori=talk')")
        /* v34 여행 화면 위 소리 아이콘을 누르면: coverfo 홈에서 🎙 바로 듣기 */
        if (intent.dataString?.startsWith("https://coverfo.com/?sori=mic") == true || isMic(intent)) {   /* v47 크롬에서 온 🎙 도 같은 길 */
            js("(function(){var b=/coverfo\\.com${'$'}/.test(location.hostname)&&document.querySelector('button[data-cf-mic]');if(b){b.click();}else{location.href='https://coverfo.com/?sori=mic';}})()")
            return
        }
        /* v8 🗣️ 바로가기(소리와 대화): 앱이 이미 열려 있으면 화면을 다시 읽지 않고 바로 대화 시작 (대화 중이면 창만 연다) */
        if (intent.dataString?.startsWith("https://coverfo.com/?sori=talk") == true) {
            js("window.cfLiveTalk?window.cfLiveTalk():(location.href='https://coverfo.com/?sori=talk')")
            return
        }
        /* v6 ☀️ 아침 브리핑 알림을 누르면: 앱이 이미 열려 있어도 그 주소(coverfo.com/brief?play=1)로 */
        intent.dataString?.takeIf { it.startsWith("https://coverfo.com/") }?.let { web.loadUrl(it) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        /* v59 🏨 겹친 Hotels.com 화면: 그 안에서 한 칸 뒤로, 더 없으면 닫기 → 아래 coverfo 화면(방금 보던 창 · 로그인)이 그대로 보임 */
        tw?.let { t -> if (t.canGoBack()) t.goBack() else closeTravel(); return }
        /* v9: 화면에 열린 소리 대화 창 · 결과 창이 있으면 먼저 하나씩 닫는다 (window.cfLiveBack). 없으면 예전처럼 뒤로 */
        try {
            web.evaluateJavascript("(window.cfLiveBack&&window.cfLiveBack())?1:0") { r ->
                if (r != "1") backDefault()
            }
        } catch (e: Exception) {
            backDefault()
        }
    }

    private fun backDefault() {
        if (web.canGoBack()) web.goBack() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        closeTravel()
        if (current === this) current = null
        super.onDestroy()
    }

    /* ── 웹 → 앱 (window.CoverfoApp) ── */
    inner class Bridge {
        @JavascriptInterface
        fun startSori(token: String) {
            runOnUiThread { this@MainActivity.startSori(token) }
        }

        @JavascriptInterface
        fun stopSori() {
            SoriService.instance?.shutdown("대화를 마쳤어요", null, false)
        }

        @JavascriptInterface
        fun send(json: String) {
            SoriService.instance?.sendRaw(json)
        }

        @JavascriptInterface
        fun setToken(token: String) {
            SoriService.instance?.token = token
        }

        @JavascriptInterface
        fun isRunning(): Boolean = SoriService.instance?.running == true

        /* v37 소리 대화 받아쓰기: true = 폰 음성 인식(구글) · false = 예전 방식 (다음 대화부터) */
        @JavascriptInterface
        fun sttGoogle(): Boolean = SoriService.sttGoogle(this@MainActivity)

        @JavascriptInterface
        fun setSttGoogle(on: Boolean) {
            SoriService.prefs(this@MainActivity).edit().putBoolean("sttGoogle2", on).apply()   /* v42 */
        }

        /* v43 🗣 말로 끊기: true = 소리가 말할 때 말을 걸면 멈춤 (폰 음성 인식 대화) · false = 캐릭터·아이콘 누르기로만 */
        @JavascriptInterface
        fun bargeVoice(): Boolean = SoriService.bargeVoice(this@MainActivity)

        @JavascriptInterface
        fun setBargeVoice(on: Boolean) {
            SoriService.prefs(this@MainActivity).edit().putBoolean("bargeVoice", on).apply()
        }

        /* v43 ✋ 소리 창 캐릭터를 누르면 소리 대답 멈추고 바로 듣기 */
        @JavascriptInterface
        fun interrupt() {
            SoriService.instance?.interruptFromScreen()
        }

        @JavascriptInterface
        fun isForeground(): Boolean = resumed

        /* v41 🔇 홈 🎙(폰 음성 인식)이 듣기 시작·끝날 때 내는 '틱' 소리를 잠깐 끔 — ms 뒤 저절로 되돌림 (최대 4초) · 0 이면 바로 되돌림 */
        @JavascriptInterface
        fun beepMute(ms: Int) {
            if (ms <= 0) BeepMute.release(0) else BeepMute.mute(this@MainActivity, ms.toLong())
        }

        /* v23 🎨 소리 모습: 웹에서 고른 큐브 색(1~8 · 0 = 예전 보라 🗣️) → 다른 앱 위 아이콘도 같은 큐브 */
        @JavascriptInterface
        fun setChar(n: Int) {
            SoriService.prefs(this@MainActivity).edit().putInt("chr", if (n in 1..8) n else 0).apply()
        }

        /* 카카오내비 바로 안내 (카카오 공식 Android SDK). 돌려주는 값: ok · noapp(카카오내비 없음) · err:… */
        @JavascriptInterface
        fun kakaoNavi(name: String, lat: String, lng: String, nativeKey: String): String {
            return try {
                if (kakaoKey != nativeKey) {
                    KakaoSdk.init(applicationContext, nativeKey)
                    kakaoKey = nativeKey
                }
                if (!NaviClient.instance.isKakaoNaviInstalled(this@MainActivity)) return "noapp"
                val i = NaviClient.instance.navigateIntent(
                    Location(name, lng, lat),
                    NaviOption(coordType = CoordType.WGS84)
                )
                kakaoOut = true   /* v54 카카오내비 위에는 아이콘 없이 */
                runOnUiThread {
                    try { startActivity(i) } catch (e: Exception) { }
                }
                "ok"
            } catch (e: Throwable) {
                "err:" + (e.message ?: e.javaClass.simpleName)
            }
        }

        /* ① 이름 부르기 대기: {"on":true,"name":"소리야","token":"로그인키"} */
        @JavascriptInterface
        fun wakeSet(json: String) {
            val j = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
            runOnUiThread {
                /* v859: 켜고 끄기는 새 단추(v=2)만 — 예전 화면 코드가 보내는 켜기·끄기는 지금 상태를 바꾸지 않는다 */
                val now = SoriService.prefs(this@MainActivity).getBoolean("wakeOn", false)
                val on = if (j.optInt("v") == 2) j.optBoolean("on") else now
                setWake(on, j.optString("name"), j.optString("token"))
            }
        }

        @JavascriptInterface
        fun wakeState(): String = wakeStateJson()

        /* v63 🇺🇸 미국 마이크 동의 (UsMic): 화면이 나라를 알려 줌 · 상태 보기 · 묻기 · 철회 */
        @JavascriptInterface
        fun usMicCountry(cc: String) { UsMic.tell(this@MainActivity, cc) }

        @JavascriptInterface
        fun usMic(): String = UsMic.state(this@MainActivity)

        @JavascriptInterface
        fun usMicAsk() { runOnUiThread { UsMic.pass(this@MainActivity, { }, { usMicDone() }) } }

        @JavascriptInterface
        fun usMicOff() {
            UsMic.clear(this@MainActivity)
            runOnUiThread {
                micOnce?.cancel(); micOnce = null
                if (SoriService.instance?.running == true) SoriService.instance?.shutdown("마이크 동의를 철회해서 대화를 마쳤어요", null, false)
                if (SoriService.prefs(this@MainActivity).getBoolean("wakeOn", false)) setWake(false, "", "")
            }
        }

        /* 시험: 켜면 이름을 불러도 대화를 시작하지 않고, 들린 말을 화면에 보여 준다 */
        @JavascriptInterface
        fun wakeTest(on: Boolean) {
            if (SoriService.instance != null) startService(Intent(this@MainActivity, SoriService::class.java).setAction("wake_test").putExtra("on", on))
        }

        /* 시험에서 들린 말을 '이름으로 인정'에 더하거나(op=add) 빼기(op=del) */
        @JavascriptInterface
        fun wakeAlt(op: String, text: String): String {
            val p = SoriService.prefs(this@MainActivity)
            val list = SoriService.wakeAlts(this@MainActivity).toMutableList()
            val t = text.filter { it.isLetterOrDigit() }.take(16)
            if (op == "add" && t.isNotEmpty() && !list.contains(t) && list.size < 8) list.add(t)
            if (op == "del") list.remove(t)
            val a = JSONArray(); list.forEach { a.put(it) }
            p.edit().putString("wakeAlts", a.toString()).apply()
            if (SoriService.instance != null) startService(Intent(this@MainActivity, SoriService::class.java).setAction("wake_names"))
            return wakeStateJson()
        }

        /* 화면이 열릴 때마다 로그인 키를 넘겨 '기기 키'를 새로 받아 둔다 (대기 중 대화용) */
        @JavascriptInterface
        fun wakeAuth(token: String) {
            if (token.isNotBlank()) fetchDevice(token)
        }

        /* 갤럭시 배터리 절약이 대기를 끄지 않도록: 배터리 최적화 설정 화면 열기 */
        @JavascriptInterface
        fun openBattery() {
            runOnUiThread {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e: Exception) {
                    try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) } catch (x: Exception) { }
                }
            }
        }

        /* v5 커넥션 허브 2.0: 구글 등 연결(로그인) 화면은 앱 안 화면(웹뷰)에서 막혀 있어 크롬 창으로 연다 */
        @JavascriptInterface
        fun openTab(url: String) {
            val u = Uri.parse(url)
            if (u.scheme != "https") return
            runOnUiThread {
                try {
                    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this@MainActivity, u)
                } catch (e: Exception) {
                    openExternal(Intent(Intent.ACTION_VIEW, u))
                }
            }
        }

        /* v20 📞 소리 확인 카드 [네]/[아니요] → 소리 대화에 그대로 전한다 */
        @JavascriptInterface
        fun soriConfirm(ok: Boolean) {
            runOnUiThread { SoriService.instance?.uiConfirm(ok) }
        }

        /* v5 카톡 보내기: {"to":["김철수"],"text":"…"} → "auto"(자동으로 찾는 중) · "share"(대화방을 눌러 주세요) · "noapp" */
        @JavascriptInterface
        fun kakaoSend(json: String): String {
            val j = try { JSONObject(json) } catch (e: Exception) { return "share" }
            val a = j.optJSONArray("to")
            val to = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
            return KakaoSend.send(this@MainActivity, to, j.optString("text"))
        }

        /* v5 카톡 자동 보내기 상태: available = APK판인지, enabled = 접근성을 켰는지 */
        @JavascriptInterface
        fun kakaoAutoState(): String = JSONObject()
            .put("available", KakaoSend.autoAvailable())
            .put("enabled", KakaoSend.autoEnabled(this@MainActivity))
            .toString()

        @JavascriptInterface
        fun kakaoAutoSetup() {
            runOnUiThread { this@MainActivity.kakaoAutoSetup() }
        }

        /* v6 ☀️ 아침 브리핑 알림: {"on":true,"hh":7,"mm":0,"days":[1,2,3,4,5]} — 알림 권한이 없으면 한 번 묻는다 */
        @JavascriptInterface
        fun briefAlarm(json: String): String {
            BriefAlarm.set(this@MainActivity, json)
            val on = try { JSONObject(json).optBoolean("on") } catch (e: Exception) { false }
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_BRIEF) }
            }
            return BriefAlarm.stateJson(this@MainActivity)
        }

        @JavascriptInterface
        fun briefState(): String = BriefAlarm.stateJson(this@MainActivity)

        /* v7 ⏰ 알림: 화면(coverfo.com)이 알림을 더하거나 지우면(ask=true), 또 앱을 열 때(ask=false) 부른다
           → 서버 목록을 받아 이 폰에 알람을 건다 (앱 안에서는 웹 알림이 오지 않아서). 알림 권한이 없으면 ask 일 때 한 번 묻는다 */
        @JavascriptInterface
        fun remindSync(token: String, ask: Boolean): String {
            if (token.isNotBlank() && (SoriService.prefs(this@MainActivity).getString("device", "") ?: "").isEmpty()) fetchDevice(token)
            RemindAlarm.sync(this@MainActivity, token)
            if (ask && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_BRIEF) }
            }
            return "ok"
        }

        /* v46 ⏱ 하루 시간표 알림: 화면(coverfo.com 홈 · /day/)이 알림 목록을 통째로 보낸다 → 이 폰에 알람을 건다 (앱이 꺼져 있어도 울림).
           ask=true 는 사람이 단추를 눌렀을 때 → 알림 권한이 없으면 한 번 묻는다 */
        @JavascriptInterface
        fun dayAlarms(json: String, ask: Boolean): String {
            DayAlarm.set(this@MainActivity, json)
            if (ask && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_BRIEF) }
            }
            return "ok"
        }

        /* v7 세계 어디서나: 화면의 '지금 있는 나라'·'화면 언어'를 소리를 시작할 때 서버에 같이 보낸다 (웹 소리와 같게) */
        @JavascriptInterface
        fun setCtx(json: String) {
            val j = try { JSONObject(json) } catch (e: Exception) { JSONObject() }
            val e = SoriService.prefs(this@MainActivity).edit()
            /* v8: 보낸 값만 바꾼다 (길안내 목적지만 따로 보낼 때 나라·언어가 지워지지 않게) */
            if (j.has("country")) e.putString("ctxCountry", j.optString("country").uppercase().filter { it in 'A'..'Z' }.take(2))
            if (j.has("lang")) e.putString("ctxLang", j.optString("lang").filter { it.isLetter() || it == '-' }.take(8))
            /* v38 소리 대화 받아쓰기 언어 (홈 🎙 과 같은 값 — 예: ko-KR) */
            if (j.has("stt")) e.putString("ctxStt", j.optString("stt").filter { it.isLetterOrDigit() || it == '-' }.take(12))
            /* v8: 마지막으로 길안내한 목적지 (이 폰에만 · 6시간 동안 소리에게 알려 줌) */
            if (j.has("navi")) e.putString("ctxNavi", j.optString("navi").replace(Regex("[\\u0000-\\u001f]"), " ").trim().take(60)).putLong("ctxNaviAt", System.currentTimeMillis())
            e.apply()
        }

        /* ── v49 플레이판: '다른 앱 위 🗣️ 아이콘' 켜기·끄기 (선택 기능) · {"store":true,"on":true,"perm":true} ── */
        @JavascriptInterface
        fun overlayState(): String {
            val perm = Settings.canDrawOverlays(this@MainActivity)
            val want = getSharedPreferences("sori", MODE_PRIVATE).getBoolean("bubbleOn", false)
            return JSONObject().put("store", BuildConfig.STORE).put("perm", perm).put("on", want && perm).put("opt", true).toString()   /* v58 APK판도 켜기·끄기 (opt = 이 앱은 켜기·끄기를 받음) */
        }

        @JavascriptInterface
        fun overlaySet(on: Boolean) {
            getSharedPreferences("sori", MODE_PRIVATE).edit().putBoolean("bubbleOn", on).apply()
            runOnUiThread {
                if (on && !Settings.canDrawOverlays(this@MainActivity)) {
                    try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
                }
                if (!on) { SoriService.instance?.hideBubble(); hideTravelBubble() }
            }
        }

        /* ── v49 플레이판: 소리가 전화·문자할 사람 (연락처 선택기로 고른 사람만) ── */
        @JavascriptInterface
        fun favList(): String = PhoneActs.favList(this@MainActivity).toString()

        @JavascriptInterface
        fun favRemove(alias: String) { PhoneActs.favRemove(this@MainActivity, alias) }

        @JavascriptInterface
        fun favPick(alias: String) { pickContact(alias.trim().take(20)) }

        /* ── v50 🎙 바탕화면에 '소리' 놓기: kind "icon"(바로가기 아이콘) · "widget"(1×1 위젯) → 폰이 지원하면 true (확인 창은 폰이 띄움) ── */
        @JavascriptInterface
        fun pinSori(kind: String): Boolean = try {
            if (kind == "widget") SoriPin.widget(this@MainActivity) else SoriPin.shortcut(this@MainActivity)
        } catch (e: Exception) {
            false
        }

        /* ── v65 🛒 구글 플레이 결제 (플레이판만 · coverfo.com/gplay/ 화면이 부름) ── */
        @JavascriptInterface
        fun gplayReady(): Boolean = Gplay.ON

        @JavascriptInterface
        fun gplayProducts(once: String, subs: String) { if (onCoverfo()) Gplay.products(this@MainActivity, once, subs) }

        @JavascriptInterface
        fun gplayBuy(id: String, kind: String, acct: String) { if (onCoverfo()) Gplay.buy(this@MainActivity, id, kind, acct) }

        @JavascriptInterface
        fun gplayRestore(asked: Boolean) { if (onCoverfo()) Gplay.restore(this@MainActivity, asked) }

        @JavascriptInterface
        fun version(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}
