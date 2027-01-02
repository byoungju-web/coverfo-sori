package com.coverfo.sori

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import org.json.JSONArray
import org.json.JSONObject

/**
 * v65 🛒 구글 플레이 결제 (플레이판 store 만) — 충전 화면 coverfo.com/gplay/ 와 짝.
 * · 이 파일이 하는 일: 상품 · 가격 받아 오기, 구글 결제창 열기, 산 것(영수증 토큰)을 화면에 넘기기. 그게 전부다.
 * · 충전은 coverfo 서버가 구글에 영수증을 직접 확인한 뒤에 한다. 앱은 '샀다'고 믿지도, 구글에 처리 끝을 알리지도 않는다
 *   (먼저 알려 버리면 서버 충전이 실패했을 때 구글의 자동 환불이 사라진다).
 */
object Gplay {
    const val ON = true
    private var client: BillingClient? = null
    private val details = HashMap<String, ProductDetails>()
    private var checked = false
    private val waiting = ArrayList<Pair<Boolean, (BillingClient) -> Unit>>()   /* 화면 스레드에서만 만진다 */

    private fun tell(o: JSONObject) {
        val act = MainActivity.current ?: return
        act.runOnUiThread { if (act.onCoverfo()) act.js("window.cfGplay&&window.cfGplay($o)") }
    }

    private fun err(r: BillingResult) {
        val t = when (r.responseCode) {
            BillingClient.BillingResponseCode.USER_CANCELED -> { tell(JSONObject().put("type", "cancel")); return }
            BillingClient.BillingResponseCode.BILLING_UNAVAILABLE -> "이 폰의 구글 플레이에서 결제를 쓸 수 없어요. 플레이 스토어에 로그인했는지 확인해 주세요"
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> "이미 산 상품이 아직 처리 중이에요. 아래 '결제했는데 크레딧이 안 들어왔어요'를 눌러 주세요"
            BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> "지금은 살 수 없는 상품이에요"
            BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE, BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
            BillingClient.BillingResponseCode.NETWORK_ERROR -> "구글 플레이에 연결하지 못했어요. 인터넷을 확인하고 다시 해 주세요"
            else -> "구글 결제를 열지 못했어요 (${r.responseCode})"
        }
        tell(JSONObject().put("type", "error").put("error", t))
    }

    private fun list(ps: List<Purchase>, kind: String?): JSONArray {
        val a = JSONArray()
        for (p in ps) {
            val id = p.products.firstOrNull() ?: continue
            if (p.purchaseState == Purchase.PurchaseState.UNSPECIFIED_STATE) continue
            a.put(JSONObject().put("token", p.purchaseToken).put("product", id)
                .put("kind", kind ?: if (id.startsWith("sub_")) "sub" else "once")
                .put("pending", p.purchaseState == Purchase.PurchaseState.PENDING))
        }
        return a
    }

    /** 구글 플레이에 연결한 뒤 할 일을 한다 (연결돼 있으면 바로) */
    private fun ready(act: MainActivity, quiet: Boolean, run: (BillingClient) -> Unit) {
        act.runOnUiThread {
            val c = client ?: BillingClient.newBuilder(act.applicationContext)
                .setListener { r, ps ->
                    if (r.responseCode == BillingClient.BillingResponseCode.OK && ps != null)
                        tell(JSONObject().put("type", "purchases").put("fresh", true).put("items", list(ps, null)))
                    else err(r)
                }
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build().also { client = it }
            if (c.isReady) { run(c); return@runOnUiThread }
            waiting.add(Pair(quiet, run))
            if (waiting.size > 1) return@runOnUiThread   /* 이미 연결하는 중 — 연결되면 차례로 */
            c.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(r: BillingResult) {
                    act.runOnUiThread {
                        val l = waiting.toList()
                        waiting.clear()
                        if (r.responseCode == BillingClient.BillingResponseCode.OK) l.forEach { it.second(c) }
                        else if (l.any { !it.first }) err(r)
                    }
                }
                override fun onBillingServiceDisconnected() { }
            })
        }
    }

    /** 상품과 가격 — once · subs 는 쉼표로 이은 상품 ID */
    fun products(act: MainActivity, once: String, subs: String) = ready(act, false) { c ->
        val out = JSONArray()
        fun ask(ids: String, type: String, next: () -> Unit) {
            val l = ids.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (l.isEmpty()) { next(); return }
            val q = QueryProductDetailsParams.newBuilder().setProductList(l.map {
                QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(type).build()
            }).build()
            c.queryProductDetailsAsync(q) { r, res ->
                if (r.responseCode == BillingClient.BillingResponseCode.OK) {
                    for (d in res.productDetailsList) {
                        val price = if (type == BillingClient.ProductType.SUBS) plan(d)?.pricingPhases?.pricingPhaseList?.lastOrNull()?.formattedPrice
                                    else d.oneTimePurchaseOfferDetails?.formattedPrice
                        if (price.isNullOrEmpty()) continue
                        synchronized(details) { details[d.productId] = d }
                        out.put(JSONObject().put("id", d.productId).put("price", price))
                    }
                } else err(r)
                next()
            }
        }
        ask(once, BillingClient.ProductType.INAPP) { ask(subs, BillingClient.ProductType.SUBS) { tell(JSONObject().put("type", "products").put("items", out)) } }
    }

    /** 할인 · 무료 체험이 아닌 기본 요금제 (offerId 가 없는 것) */
    private fun plan(d: ProductDetails) = d.subscriptionOfferDetails?.firstOrNull { it.offerId == null }

    fun buy(act: MainActivity, id: String, kind: String, acct: String) = ready(act, false) { c ->
        val d = synchronized(details) { details[id] }
        val p = BillingFlowParams.ProductDetailsParams.newBuilder()
        val offer = if (d != null && kind == "sub") plan(d)?.offerToken else ""
        if (d == null || offer == null) {
            tell(JSONObject().put("type", "error").put("error", "상품을 아직 불러오지 못했어요. 이 화면을 다시 열어 주세요"))
            return@ready
        }
        p.setProductDetails(d)
        if (offer.isNotEmpty()) p.setOfferToken(offer)
        val r = c.launchBillingFlow(act, BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(p.build())).setObfuscatedAccountId(acct).build())
        if (r.responseCode != BillingClient.BillingResponseCode.OK) err(r)
    }

    /** 샀는데 아직 충전되지 않은 것 찾기 (결제 직후 앱이 꺼졌거나, 편의점 결제처럼 나중에 끝난 것) */
    private fun left(act: MainActivity, quiet: Boolean, all: Boolean, done: (JSONArray) -> Unit) = ready(act, quiet) { c ->
        val out = JSONArray()
        fun ask(type: String, next: () -> Unit) {
            c.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(type).build()) { r, ps ->
                if (r.responseCode == BillingClient.BillingResponseCode.OK) {
                    val kind = if (type == BillingClient.ProductType.SUBS) "sub" else "once"
                    val a = list(ps.filter { all || kind == "once" || !it.isAcknowledged }, kind)   /* 한 번 충전은 처리되면 목록에서 사라진다 · 구독은 처리된 것도 남는다 */
                    for (i in 0 until a.length()) out.put(a.get(i))
                }
                next()
            }
        }
        ask(BillingClient.ProductType.INAPP) { ask(BillingClient.ProductType.SUBS) { done(out) } }
    }

    fun restore(act: MainActivity, asked: Boolean) = left(act, !asked, asked) { a ->
        tell(JSONObject().put("type", "purchases").put("asked", asked).put("items", a))
    }

    /** 앱을 켰을 때 한 번: 결제는 끝났는데 충전되지 않은 것이 있으면 충전 화면을 열어 마무리한다 (3일 안에 마무리하지 않으면 구글이 자동 환불) */
    fun checkLeft(act: MainActivity) {
        if (checked) return
        checked = true
        left(act, true, false) { a ->
            var n = 0
            for (i in 0 until a.length()) if (!a.getJSONObject(i).getBoolean("pending")) n++
            if (n > 0) act.runOnUiThread { act.web.loadUrl(StoreGuard.PAY) }
        }
    }
}
