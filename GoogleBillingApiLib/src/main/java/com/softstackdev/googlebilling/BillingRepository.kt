package com.softstackdev.googlebilling

import android.app.Activity
import android.app.Application
import android.util.Log
import androidx.lifecycle.MutableLiveData
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.ConsumeResponseListener
import com.android.billingclient.api.ProductDetailsResponseListener
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryProductDetailsResult
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.queryPurchasesAsync
import com.softstackdev.googlebilling.BillingRepository.RetryPolicies.connectionRetryPolicy
import com.softstackdev.googlebilling.BillingRepository.RetryPolicies.resetConnectionRetryPolicyCounter
import com.softstackdev.googlebilling.BillingRepository.RetryPolicies.taskExecutionRetryPolicy
import com.softstackdev.googlebilling.Products.CONSUMABLE_PRODUCTS
import com.softstackdev.googlebilling.Products.INAPP_PRODUCTS
import com.softstackdev.googlebilling.Products.STORE_APP_PRODUCTS
import com.softstackdev.googlebilling.Products.SUBSCRIPTION_PRODUCTS
import com.softstackdev.googlebilling.Products.getQueryProductList
import com.softstackdev.googlebilling.typesProductDetails.AugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.CreditConsumableAugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.InstantConsumableProductDetails
import com.softstackdev.googlebilling.typesProductDetails.StoreAppAugmentedProductDetails
import com.softstackdev.googlebilling.utils.openPlayStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Created by Nena_Schmidt on 05.03.2019.
 */
class BillingRepository private constructor(private var application: Application) :
    PurchasesUpdatedListener, BillingClientStateListener,
    ProductDetailsResponseListener, ConsumeResponseListener {

    companion object {

        @Volatile
        private var instance: BillingRepository? = null

        fun getInstance(application: Application): BillingRepository =
            instance ?: synchronized(this) {
                instance ?: BillingRepository(application).also {
                    instance = it
                }
            }

        @Volatile
        var playStoreLoaded: MutableLiveData<Boolean> = MutableLiveData()
        const val TAG = "SSDBillingRepository"
    }


    private lateinit var playStoreBillingClient: BillingClient
    private val consumptionProducts = ConcurrentHashMap<String, CreditConsumableAugmentedProductDetails>()
    private val checkoutScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val checkoutTracker = CheckoutTracker { listener, event ->
        checkoutScope.launch {
            runCatching { listener(event) }.onFailure {
                Log.w(TAG, "Checkout diagnostics listener failed: ${it.javaClass.simpleName}")
            }
        }
    }

    private val playStoreResponseCount = AtomicInteger(0)
    private val playStoreResponseCountExpected = AtomicInteger(0)

    private fun getCoroutineScope() = CoroutineScope(Job() + Dispatchers.IO)

    private fun instantiateAndConnectToPlayBillingService() {
        Log.i(TAG, "Creating billing client for ${application.packageName}")
        playStoreBillingClient = BillingClient
            .newBuilder(application.applicationContext)
            .enablePendingPurchases(
                PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .build()
            )
            .enableAutoServiceReconnection()
            .setListener(this).build()

        // Always register the initial setup callback, including when automatic
        // reconnection makes a newly created client report that it is ready.
        playStoreBillingClient.startConnection(this)
    }

    private fun connectToPlayBillingService() {
        Log.i(TAG, "Connecting billing client; ready=${playStoreBillingClient.isReady}")
        if (!playStoreBillingClient.isReady) {
            try {
                playStoreBillingClient.startConnection(this)
            } catch (e: IllegalStateException) {
                e.printStackTrace()
                Log.e(
                    TAG,
                    "IllegalStateException Failed to connect to billing client: ${e.message}"
                )
            } catch (e: SecurityException) {
                e.printStackTrace()
                Log.e(TAG, "SecurityException Failed to connect to billing client: ${e.message}")
            }
        }
    }

    override fun onBillingServiceDisconnected() {
        Log.e(TAG, "Billing Service Disconnected")
        connectionRetryPolicy { connectToPlayBillingService() }
    }

    override fun onBillingSetupFinished(billingResult: BillingResult) {
        Log.i(TAG, "Billing setup: ${billingResult.responseCode} ${billingResult.debugMessage}")
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                resetConnectionRetryPolicyCounter()//for retry policy
                playStoreLoaded.postValue(false)
                playStoreResponseCount.set(0)
                playStoreResponseCountExpected.set(0)

                queryProductDetailsAsync(INAPP_PRODUCTS)
                queryProductDetailsAsync(SUBSCRIPTION_PRODUCTS)
                queryProductDetailsAsync(getQueryProductList(CONSUMABLE_PRODUCTS))
                queryProductDetailsAsync(STORE_APP_PRODUCTS)

                queryPurchasesAsync()
            }

            else -> {
                Log.e(TAG, "onBillingSetupFinished - ${billingResult.debugMessage}")
            }
        }
    }

    private fun queryProductDetailsAsync(
        productList: List<QueryProductDetailsParams.Product>
    ) {
        if (productList.isEmpty()) {
            return
        }

        playStoreResponseCountExpected.incrementAndGet()
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        taskExecutionRetryPolicy(playStoreBillingClient, this) {
            playStoreBillingClient.queryProductDetailsAsync(params, this)
        }
    }

    override fun onProductDetailsResponse(
        billingResult: BillingResult,
        queryProductDetailsResult: QueryProductDetailsResult
    ) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                getCoroutineScope().launch {
                    try {
                        applyProductDetailsResult(queryProductDetailsResult)
                    } finally {
                        markLoadResponseReceived("product details")
                    }
                }
            }

            else -> Log.e(
                TAG,
                "onProductDetailsResponse (${billingResult.responseCode}) - " +
                    "${billingResult.debugMessage}; unfetched=" +
                    queryProductDetailsResult.unfetchedProductList
            )
        }

        if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            markLoadResponseReceived("product details failure")
        }
    }

    private fun queryPurchasesAsync() {
        playStoreResponseCountExpected.incrementAndGet()
        taskExecutionRetryPolicy(playStoreBillingClient, this) {
            val purchasesResult = mutableListOf<Purchase>()
            var allQueriesSucceeded = true

            getCoroutineScope().launch {
                try {
                    var result = playStoreBillingClient.queryPurchasesAsync(
                        QueryPurchasesParams.newBuilder()
                            .setProductType(BillingClient.ProductType.INAPP)
                            .build()
                    )

                    if (result.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        purchasesResult.addAll(result.purchasesList)
                    } else {
                        allQueriesSucceeded = false
                        Log.e(TAG, "query INAPP purchases - ${result.billingResult.debugMessage}")
                    }

                    if (isSubscriptionSupported()) {
                        result = playStoreBillingClient.queryPurchasesAsync(
                            QueryPurchasesParams.newBuilder()
                                .setProductType(BillingClient.ProductType.SUBS)
                                .build()
                        )

                        if (result.billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                            purchasesResult.addAll(result.purchasesList)
                        } else {
                            allQueriesSucceeded = false
                            Log.e(TAG, "query SUBS purchases - ${result.billingResult.debugMessage}")
                        }
                    } else if (SUBSCRIPTION_PRODUCTS.isNotEmpty()) {
                        allQueriesSucceeded = false
                    }

                    // A failed restore query must not revoke cached purchases.
                    if (allQueriesSucceeded) AugmentedProductDetailsDao.resetPurchasesForAll()
                    processPurchasesResponseAsync(purchasesResult)
                } finally {
                    markLoadResponseReceived("purchases")
                }
            }
        }
    }


    private fun processPurchasesResponseAsync(purchasesResult: List<Purchase>, fromRestore: Boolean = true) {
        getCoroutineScope().launch {
            val validPurchases = mutableListOf<Purchase>()
            purchasesResult.forEach { purchase ->
                val attempt = checkoutTracker.observe(purchase.products, purchase.purchaseToken, fromRestore, purchase.purchaseTime)
                when (purchase.purchaseState) {
                    Purchase.PurchaseState.PENDING -> attempt?.let(checkoutTracker::pending)
                    Purchase.PurchaseState.PURCHASED -> {
                        if (isSignatureValid(purchase)) {
                            attempt?.let(checkoutTracker::verified)
                            validPurchases.add(purchase)
                        } else {
                            attempt?.let { checkoutTracker.invalid(it, CheckoutReason.INVALID_SIGNATURE) }
                        }
                    }
                    else -> attempt?.let { checkoutTracker.invalid(it, CheckoutReason.UNKNOWN_PURCHASE_STATE) }
                }
            }

            val (consumables, nonConsumables) = validPurchases.partition { purchase ->
                CONSUMABLE_PRODUCTS.map { it.productId }.contains(purchase.products[0])
            }

            acknowledgeNonConsumablePurchasesAsync(nonConsumables)
            handleConsumablePurchasesAsync(consumables)
        }
    }

    private fun handleConsumablePurchasesAsync(consumables: List<Purchase>) {
        consumables.forEach { purchase ->

            AugmentedProductDetailsDao.augmentedProductDetailsList.find {
                it.productId == purchase.products[0]
            }?.apply {
                when (this) {
                    is CreditConsumableAugmentedProductDetails -> {
                        consumptionProducts[purchase.purchaseToken] = this
                        pendingToBeConsumedPurchaseToken = purchase.purchaseToken
                        consumePurchase(purchase.purchaseToken)
                    }

                    is InstantConsumableProductDetails -> consumePurchase(purchase.purchaseToken)
                }
            }
        }
    }

    private fun acknowledgeNonConsumablePurchasesAsync(nonConsumables: List<Purchase>) {
        val acknowledgedPurchase = mutableListOf<Purchase>()
        nonConsumables.forEach { purchase ->
            if (purchase.isAcknowledged) {
                acknowledgedPurchase.add(purchase)
            } else {
                acknowledgePurchase(purchase)
            }
        }

        AugmentedProductDetailsDao.updateAcknowledgedPurchases(acknowledgedPurchase)
        acknowledgedPurchase.forEach {
            checkoutTracker.delivered(it.purchaseToken, CheckoutStage.ACKNOWLEDGEMENT)
        }
    }

    private fun acknowledgePurchase(purchase: Purchase) {
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()

        playStoreBillingClient.acknowledgePurchase(params) { billingResult ->
            when (billingResult.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    AugmentedProductDetailsDao.updateAcknowledgedPurchase(purchase)
                    checkoutTracker.delivered(purchase.purchaseToken, CheckoutStage.ACKNOWLEDGEMENT)
                }

                else -> {
                    checkoutTracker.processingFailed(purchase.purchaseToken,
                        CheckoutStage.ACKNOWLEDGEMENT, billingResult.responseCode)
                    Log.d(TAG, "Acknowledgement failed: ${billingResult.responseCode}")
                }
            }
        }
    }

    private fun markLoadResponseReceived(source: String) {
        val responseCount = playStoreResponseCount.incrementAndGet()
        val expectedCount = playStoreResponseCountExpected.get()
        Log.d(TAG, "Shop load response $responseCount/$expectedCount from $source")
        if (expectedCount > 0 && responseCount >= expectedCount) {
            playStoreLoaded.postValue(true)
        }
    }

    /**
     * @param billingPeriod e.g. p1m, p6m, p1y
     *
     */
    fun makePurchase(
        activity: Activity,
        augmentedProductDetails: AugmentedProductDetails,
        billingPeriod: String = ""
    ): Boolean = makePurchase(activity, augmentedProductDetails, billingPeriod) { }

    /** Returns whether the request was accepted, NOT whether payment succeeded.
     * Diagnostics are delivered on main, contain no tokens, and can outlive the Activity.
     * The listener must not capture an Activity/View. Existing three-argument callers remain valid.
     */
    fun makePurchase(
        activity: Activity,
        augmentedProductDetails: AugmentedProductDetails,
        billingPeriod: String,
        onCheckoutEvent: (CheckoutEvent) -> Unit
    ): Boolean {
        val attempt = checkoutTracker.begin(augmentedProductDetails.productId, billingPeriod, onCheckoutEvent)
        if (attempt == null) {
            Log.w(TAG, "Checkout rejected: another checkout is active")
            return false
        }
        checkoutTracker.remember(augmentedProductDetails.purchaseToken)
        if (augmentedProductDetails is CreditConsumableAugmentedProductDetails) {
            checkoutTracker.remember(augmentedProductDetails.lastConsumedPurchaseToken)
        }
        if (augmentedProductDetails is StoreAppAugmentedProductDetails) {
            checkoutTracker.unresolved(attempt, CheckoutReason.EXTERNAL_STORE)
            openPlayStore(activity, augmentedProductDetails.packageName)
            return true
        }

        if (activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Checkout rejected: ${CheckoutReason.ACTIVITY_UNAVAILABLE}")
            checkoutTracker.reject(attempt, CheckoutReason.ACTIVITY_UNAVAILABLE)
            return false
        }
        val initial = when (val resolved = resolveCheckoutParams(augmentedProductDetails, billingPeriod)) {
            is CheckoutParamsResolution.Rejected -> {
                Log.w(TAG, "Checkout rejected: ${resolved.reason}")
                checkoutTracker.reject(attempt, resolved.reason)
                return false
            }
            is CheckoutParamsResolution.Ready -> resolved
        }

        // launchBillingFlow must run on main, including after reconnecting.
        checkoutScope.launch {
            executeCheckoutLaunch(
                checkoutTracker = checkoutTracker,
                attempt = attempt,
                ensureReady = {
                    if (!playStoreBillingClient.isReady) {
                        connectToPlayBillingService()
                        delay(2000)
                    }
                },
                isActivityUnavailable = { activity.isFinishing || activity.isDestroyed },
                revalidate = {
                    revalidateCheckoutParams(augmentedProductDetails, billingPeriod, initial.snapshot)
                },
                launchBillingFlow = { params ->
                    playStoreBillingClient.launchBillingFlow(activity, params)
                },
                onAlreadyOwned = { queryPurchasesAsync() }
            )
        }
        return true
    }

    override fun onPurchasesUpdated(
        billingResult: BillingResult,
        purchases: MutableList<Purchase>?
    ) {
        if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            checkoutTracker.purchaseResponseFailure(billingResult.responseCode)
        }
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                if (purchases.isNullOrEmpty()) checkoutTracker.emptyResponse()
                else processPurchasesResponseAsync(purchases, fromRestore = false)
            }

            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                //item already owned? call queryPurchasesAsync to verify and process all such items
                queryPurchasesAsync()
            }

            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> {
                connectToPlayBillingService()
            }

            else -> {
                Log.e(TAG, "onPurchasesUpdated - ${billingResult.debugMessage}")
            }
        }
    }

    private fun consumePurchase(purchaseToken: String) {
        val params = ConsumeParams.newBuilder()
            .setPurchaseToken(purchaseToken)
            .build()
        playStoreBillingClient.consumeAsync(params, this)
    }

    override fun onConsumeResponse(billingResult: BillingResult, purchaseToken: String) {
        if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            checkoutTracker.processingFailed(purchaseToken, CheckoutStage.CONSUMPTION, billingResult.responseCode)
        }
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                getCoroutineScope().launch {
                    consumptionProducts.remove(purchaseToken)?.addCreditOnePurchase(purchaseToken)
                    checkoutTracker.delivered(purchaseToken, CheckoutStage.CONSUMPTION)
                }
            }

            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> {
                connectToPlayBillingService()
            }

            else -> {
                Log.e(TAG, "onConsumeResponse - ${billingResult.debugMessage}")
            }
        }
    }

    private fun isSignatureValid(purchase: Purchase): Boolean {
        return if (verifyPurchase(
                BillingDependency.base64EncodedPublicKey,
                purchase.originalJson,
                purchase.signature
            )
        ) {
            true
        } else {
            Log.e(TAG, "Invalid purchase signature; entitlement not granted")
            false
        }
    }

    /**
     * Checks if the user's device supports subscriptions
     *
     * Some Android phones might have an older version of the Google Play Store app
     * that does not support certain product types, such as subscriptions
     */
    private fun isSubscriptionSupported(): Boolean {
        val billingResult =
            playStoreBillingClient.isFeatureSupported(BillingClient.FeatureType.SUBSCRIPTIONS)
        var succeeded = false
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> succeeded = true
            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED -> connectToPlayBillingService()
            else -> Log.e(TAG, "isSubscriptionSupported - ${billingResult.debugMessage}")
        }
        return succeeded
    }

    /**
     * This private object class shows example retry policies. You may choose to replace it with
     * your own policies.
     */
    private object RetryPolicies {

        private const val maxRetry = 5
        private const val baseDelayMillis = 500
        private const val taskDelay = 2000L
        private var retryCounter = AtomicInteger(1)

        fun resetConnectionRetryPolicyCounter() {
            retryCounter.set(1)
        }

        /**
         * This works because it actually makes one call. Then it waits for success or failure.
         * onSuccess it makes no more calls and resets the retryCounter to 1. onFailure another
         * call is made, until too many failures cause retryCounter to reach maxRetry and the
         * policy stops trying. This is a safe algorithm: the initial calls to
         * connectToPlayBillingService from instantiateAndConnectToPlayBillingService is always
         * independent of the RetryPolicies. And so the Retry Policy exists only to help and never
         * to hurt.
         */
        fun connectionRetryPolicy(block: () -> Unit) {
            val scope = CoroutineScope(Job() + Dispatchers.IO)
            scope.launch {
                val counter = retryCounter.getAndIncrement()
                if (counter < maxRetry) {
                    val waitTime: Long = (2f.pow(counter) * baseDelayMillis).toLong()
                    delay(waitTime)
                    block()
                }
            }

        }

        /**
         * All this is doing is check that billingClient is connected and if it's not, request
         * connection, wait x number of seconds and then proceed with the actual task.
         */
        fun taskExecutionRetryPolicy(
            billingClient: BillingClient,
            listener: BillingRepository,
            task: () -> Unit
        ) {
            val scope = CoroutineScope(Job() + Dispatchers.IO)
            scope.launch {
                if (!billingClient.isReady) {
                    try {
                        billingClient.startConnection(listener)
                    } catch (e: IllegalStateException) {
                        e.printStackTrace()
                        Log.e(
                            TAG,
                            "IllegalStateException on RetryPolicy Failed to connect to billing client: ${e.message}"
                        )
                    } catch (e: SecurityException) {
                        e.printStackTrace()
                        Log.e(
                            TAG,
                            "SecurityException on RetryPolicy Failed to connect to billing client: ${e.message}"
                        )
                    }
                    delay(taskDelay)
                }
                task()
            }
        }
    }

    init {
        instantiateAndConnectToPlayBillingService()
    }
}

internal fun applyProductDetailsResult(queryProductDetailsResult: QueryProductDetailsResult) {
    val unfetchedProducts = queryProductDetailsResult.unfetchedProductList
    if (unfetchedProducts.isNotEmpty()) {
        Log.w(BillingRepository.TAG, "onProductDetailsResponse unfetched=$unfetchedProducts")
    }
    AugmentedProductDetailsDao.updateDetails(
        queryProductDetailsResult.productDetailsList,
        unfetchedProducts
    )
}

internal suspend fun executeCheckoutLaunch(
    checkoutTracker: CheckoutTracker,
    attempt: CheckoutTracker.Attempt,
    ensureReady: suspend () -> Unit,
    isActivityUnavailable: () -> Boolean,
    revalidate: () -> CheckoutParamsResolution,
    launchBillingFlow: (BillingFlowParams) -> BillingResult,
    onAlreadyOwned: () -> Unit
) {
    try {
        ensureReady()
        if (isActivityUnavailable()) {
            Log.w(BillingRepository.TAG, "Checkout Activity became unavailable before launch")
            checkoutTracker.reject(attempt, CheckoutReason.ACTIVITY_UNAVAILABLE)
            return
        }
        when (val revalidated = revalidate()) {
            is CheckoutParamsResolution.Rejected -> {
                Log.w(BillingRepository.TAG, "Checkout rejected after revalidation: ${revalidated.reason}")
                checkoutTracker.reject(attempt, revalidated.reason)
            }
            is CheckoutParamsResolution.Ready -> {
                val result = launchBillingFlow(revalidated.params)
                checkoutTracker.launchResult(attempt, result.responseCode)
                if (result.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                    onAlreadyOwned()
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(BillingRepository.TAG, "Checkout launch failed: ${e.javaClass.simpleName}")
        checkoutTracker.reject(attempt, CheckoutReason.LAUNCH_EXCEPTION)
    }
}
