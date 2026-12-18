package com.softstackdev.googlebilling

import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.QueryProductDetailsResult
import com.android.billingclient.api.UnfetchedProduct
import com.softstackdev.googlebilling.typesProductDetails.AugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.subscription.SubscriptionAugmentedProductDetails
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SubscriptionOfferSelectorTest {

    private var savedProductsSize = 0
    private var savedSubscriptionProductsSize = 0

    @Before
    fun setUp() {
        savedProductsSize = AugmentedProductDetailsDao.augmentedProductDetailsList.size
        savedSubscriptionProductsSize = Products.SUBSCRIPTION_PRODUCTS.size
        BillingDependency.initWith(NoOpLocalProductDetails, "test-key")
    }

    @After
    fun tearDown() {
        while (AugmentedProductDetailsDao.augmentedProductDetailsList.size > savedProductsSize) {
            AugmentedProductDetailsDao.augmentedProductDetailsList.removeAt(
                AugmentedProductDetailsDao.augmentedProductDetailsList.lastIndex
            )
        }
        while (Products.SUBSCRIPTION_PRODUCTS.size > savedSubscriptionProductsSize) {
            Products.SUBSCRIPTION_PRODUCTS.removeAt(Products.SUBSCRIPTION_PRODUCTS.lastIndex)
        }
    }

    @Test
    fun selectsEligibleFreeTrialOfferWhileKeepingRecurringPrice() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","title":"Pro (App)","description":"All features","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-year-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val resolved = resolveSubscriptionOffers(product)
        assertEquals(setOf("P1Y"), resolved.keys)
        val offer = resolved.getValue("P1Y")
        assertEquals("€10.00", offer.price)
        assertEquals("P1Y", offer.billingPeriod)
        assertEquals("trial-year-token", offer.offerToken)
        assertEquals("P7D", offer.freeTrialPeriod)
        assertTrue(offer.hasFreeTrial)
        assertEquals("trial-7d", offer.offerId)
        assertEquals("annual-plan", offer.basePlanId)

        val params = buildPurchaseFlowParams(product, "p1y")!!
        assertEquals("trial-year-token", checkoutProduct(params).zzb())
    }

    @Test
    fun multipliesFiniteRecurringFreeTrialCycles() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-3x1d","offerIdToken":"trial-3d-token","pricingPhases":[
                {"billingPeriod":"P1D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":3},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("P3D", offer.freeTrialPeriod)
        assertEquals("€10.00", offer.price)
    }

    @Test
    fun fallsBackToBasePlanWhenUserIsIneligibleForTrial() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("base-year-token", offer.offerToken)
        assertEquals("€10.00", offer.price)
        assertNull(offer.freeTrialPeriod)
        assertFalse(offer.hasFreeTrial)

        val params = buildPurchaseFlowParams(product, "p1y")!!
        assertEquals("base-year-token", checkoutProduct(params).zzb())
    }

    @Test
    fun prefersBasePlanOverPaidIntroductoryOffer() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"intro-discount","offerIdToken":"intro-token","pricingPhases":[
                {"billingPeriod":"P1M","formattedPrice":"€1.00","priceAmountMicros":1000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("base-year-token", offer.offerToken)
        assertEquals("€10.00", offer.price)
        assertNull(offer.freeTrialPeriod)
    }

    @Test
    fun prefersUntaggedFreeTrialOverTaggedFreeTrial() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"tagged-longer","offerTags":["promo"],"offerIdToken":"tagged-token","pricingPhases":[
                {"billingPeriod":"P14D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"untagged-7d","offerIdToken":"untagged-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("untagged-token", offer.offerToken)
        assertEquals("P7D", offer.freeTrialPeriod)
    }

    @Test
    fun selectsLongestDurationWhenMultipleUntaggedFreeTrialsExist() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-3d","offerIdToken":"token-3d","pricingPhases":[
                {"billingPeriod":"P3D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"trial-1w","offerIdToken":"token-1w","pricingPhases":[
                {"billingPeriod":"P1W","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("token-1w", offer.offerToken)
        assertEquals("P1W", offer.freeTrialPeriod)
    }

    @Test
    fun excludesFreeTrialWithIntermediatePaidIntroPhaseAndFallsBackToBasePlan() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-then-intro","offerIdToken":"trial-intro-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1M","formattedPrice":"€1.99","priceAmountMicros":1990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("base-year-token", offer.offerToken)
        assertNull(offer.freeTrialPeriod)
        assertFalse(offer.hasFreeTrial)

        val params = buildPurchaseFlowParams(product, "p1y")!!
        assertEquals("base-year-token", checkoutProduct(params).zzb())
    }

    @Test
    fun prefersTwoPhaseFreeTrialOverThreePhaseTrialWithIntermediateIntro() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-then-intro","offerIdToken":"trial-intro-token","pricingPhases":[
                {"billingPeriod":"P14D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1M","formattedPrice":"€1.99","priceAmountMicros":1990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-7d-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val offer = resolveSubscriptionOffers(product).getValue("P1Y")
        assertEquals("trial-7d-token", offer.offerToken)
        assertEquals("P7D", offer.freeTrialPeriod)
        assertTrue(offer.hasFreeTrial)
    }

    @Test
    fun excludesThreePhaseOfferEvenWhenItIsTheOnlyCandidateForPeriod() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-then-intro","offerIdToken":"trial-intro-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1M","formattedPrice":"€1.99","priceAmountMicros":1990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        assertTrue(resolveSubscriptionOffers(product).isEmpty())
        assertNull(selectSubscriptionOffer(product, "p1y"))
        assertNull(buildPurchaseFlowParams(product, "p1y"))
    }

    @Test
    fun excludesThreePhaseOfferOnOnePeriodWhilePreservingOtherValidPeriods() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"monthly-plan","offerIdToken":"month-token","pricingPhases":[
                {"billingPeriod":"P1M","formattedPrice":"€4.99","priceAmountMicros":4990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"trial-then-intro","offerIdToken":"trial-intro-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1M","formattedPrice":"€1.99","priceAmountMicros":1990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€29.99","priceAmountMicros":29990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        val resolved = resolveSubscriptionOffers(product)
        assertEquals(setOf("P1M"), resolved.keys)
        assertEquals("month-token", resolved.getValue("P1M").offerToken)
        assertNull(buildPurchaseFlowParams(product, "p1y"))
        assertEquals("month-token", checkoutProduct(buildPurchaseFlowParams(product, "p1m")!!).zzb())
    }

    @Test
    fun excludesTwoPhasePaidIntroOfferWhenNoBasePlanExists() {
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"intro-discount","offerIdToken":"intro-token","pricingPhases":[
                {"billingPeriod":"P1M","formattedPrice":"€1.00","priceAmountMicros":1000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€10.00","priceAmountMicros":10000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        assertTrue(resolveSubscriptionOffers(product).isEmpty())
        assertNull(buildPurchaseFlowParams(product, "p1y"))
    }

    @Test
    fun daoUpdateDetailsPopulatesOffersAndSubscriptionOffers() {
        val details = SubscriptionAugmentedProductDetails(
            "subscription.pro.version",
            "Pro",
            "All features"
        )
        val product = product(
            """
            {"productId":"subscription.pro.version","type":"subs","title":"Pro (Map Coordinates)","description":"All features","subscriptionOfferDetails":[
              {"basePlanId":"monthly-plan","offerIdToken":"month-token","pricingPhases":[
                {"billingPeriod":"P1M","formattedPrice":"€4.00","priceAmountMicros":4000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-year-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        AugmentedProductDetailsDao.updateDetails(listOf(product))

        assertEquals(mapOf("P1M" to "€4.00", "P1Y" to "€24.00"), details.offers)
        assertEquals(setOf("P1M", "P1Y"), details.subscriptionOffers.keys)
        assertNull(details.subscriptionOffers.getValue("P1M").freeTrialPeriod)
        assertEquals("P7D", details.subscriptionOffers.getValue("P1Y").freeTrialPeriod)
        assertEquals("trial-year-token", details.subscriptionOffers.getValue("P1Y").offerToken)
        assertNotNull(details.originalProductDetails)
    }

    @Test
    fun unfetchedSubscriptionInvalidatesCachedTrialOffersWhilePreservingEntitlements() {
        val details = SubscriptionAugmentedProductDetails(
            "subscription.pro.version",
            "Pro",
            "All features"
        )
        val initialProduct = product(
            """
            {"productId":"subscription.pro.version","type":"subs","title":"Pro (Map Coordinates)","description":"All features","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-year-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialProduct), emptyList()))
        assertEquals("P7D", details.subscriptionOffers.getValue("P1Y").freeTrialPeriod)

        details.selectedBillingPeriod = "p1y"
        details.playStorePurchased(true, "purchase-tok-1", "GPA.1234")

        val unfetched = UnfetchedProduct.fromJson(
            """{"productId":"subscription.pro.version","type":"subs","statusCode":3}"""
        )
        applyProductDetailsResult(QueryProductDetailsResult.create(emptyList(), listOf(unfetched)))

        assertTrue(details.offers.isEmpty())
        assertTrue(details.subscriptionOffers.isEmpty())
        assertNull(details.originalProductDetails)
        assertTrue(details.isPurchased)
        assertEquals("purchase-tok-1", details.purchaseToken)
        assertEquals("GPA.1234", details.orderId)
        assertEquals("p1y", details.selectedBillingPeriod)
    }

    @Test
    fun unfetchedSubscriptionClearsOffersForUnpurchasedProductWhileKeepingFetchedSibling() {
        val pro = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val ads = SubscriptionAugmentedProductDetails("subscription.remove.ads", "No Ads", "Ad-free")

        val proInitial = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-year-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )
        val adsFetched = product(
            """
            {"productId":"subscription.remove.ads","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerIdToken":"ads-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€9.99","priceAmountMicros":9990000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )

        applyProductDetailsResult(
            QueryProductDetailsResult.create(listOf(proInitial, adsFetched), emptyList())
        )
        assertEquals("P7D", pro.subscriptionOffers.getValue("P1Y").freeTrialPeriod)

        val unfetchedPro = UnfetchedProduct.fromJson(
            """{"productId":"subscription.pro.version","type":"subs","statusCode":2}"""
        )
        applyProductDetailsResult(
            QueryProductDetailsResult.create(listOf(adsFetched), listOf(unfetchedPro))
        )

        assertTrue(pro.offers.isEmpty())
        assertTrue(pro.subscriptionOffers.isEmpty())
        assertNull(pro.originalProductDetails)
        assertEquals(mapOf("P1Y" to "€9.99"), ads.offers)
        assertEquals("ads-year-token", ads.subscriptionOffers.getValue("P1Y").offerToken)
    }

    @Test
    fun fetchedSubscriptionWithEmptyOfferListClearsStaleTrialOffers() {
        val details = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val initialProduct = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerId":"trial-7d","offerIdToken":"trial-year-token","pricingPhases":[
                {"billingPeriod":"P7D","formattedPrice":"Free","priceAmountMicros":0,
                 "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialProduct), emptyList()))
        assertEquals("P7D", details.subscriptionOffers.getValue("P1Y").freeTrialPeriod)

        val emptyOffersProduct = product(
            """{"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[]}"""
        )
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(emptyOffersProduct), emptyList()))

        assertTrue(details.offers.isEmpty())
        assertTrue(details.subscriptionOffers.isEmpty())
    }

    @Test
    fun fetchedDetailsTakePrecedenceIfProductAlsoListedUnfetchedAndInAppUnfetchedIgnored() {
        val details = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val fetched = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )
        val duplicateUnfetched = UnfetchedProduct.fromJson(
            """{"productId":"subscription.pro.version","type":"subs","statusCode":3}"""
        )
        val wrongTypeUnfetched = UnfetchedProduct.fromJson(
            """{"productId":"subscription.pro.version","type":"inapp","statusCode":2}"""
        )

        applyProductDetailsResult(
            QueryProductDetailsResult.create(listOf(fetched), listOf(duplicateUnfetched))
        )
        assertEquals(mapOf("P1Y" to "€24.00"), details.offers)
        assertEquals("base-year-token", details.subscriptionOffers.getValue("P1Y").offerToken)

        applyProductDetailsResult(
            QueryProductDetailsResult.create(emptyList(), listOf(wrongTypeUnfetched))
        )
        assertEquals(mapOf("P1Y" to "€24.00"), details.offers)
    }

    @Test
    fun revalidateCheckoutParamsSucceedsWhenOfferUnchangedAfterRefresh() = runBlocking {
        val details = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val initialProduct = subscriptionWithTrial(trialPeriod = "P7D", price = "€24.00", priceMicros = 24000000)
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialProduct), emptyList()))

        val initial = resolveCheckoutParams(details, "p1y") as CheckoutParamsResolution.Ready
        val events = mutableListOf<CheckoutEvent>()
        val tracker = CheckoutTracker()
        val attempt = tracker.begin("subscription.pro.version", "p1y") { events += it }!!
        var launchedToken: String? = null

        executeCheckoutLaunch(
            checkoutTracker = tracker,
            attempt = attempt,
            ensureReady = {
                val refreshedProduct = subscriptionWithTrial(trialPeriod = "P7D", price = "€24.00", priceMicros = 24000000)
                applyProductDetailsResult(QueryProductDetailsResult.create(listOf(refreshedProduct), emptyList()))
            },
            isActivityUnavailable = { false },
            revalidate = { revalidateCheckoutParams(details, "p1y", initial.snapshot) },
            launchBillingFlow = { params ->
                launchedToken = checkoutProduct(params).zzb()
                BillingResult.newBuilder().setResponseCode(BillingClient.BillingResponseCode.OK).build()
            },
            onAlreadyOwned = {}
        )

        assertEquals("trial-year-token", launchedToken)
        assertEquals(1, events.size)
        assertEquals(CheckoutStatus.LAUNCHED, events.single().status)
    }

    @Test
    fun revalidateCheckoutParamsRejectsWhenSubscriptionBecomesUnfetchedDuringWait() = runBlocking {
        val details = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val initialProduct = subscriptionWithTrial(trialPeriod = "P7D", price = "€24.00", priceMicros = 24000000)
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialProduct), emptyList()))

        val initial = resolveCheckoutParams(details, "p1y") as CheckoutParamsResolution.Ready
        val events = mutableListOf<CheckoutEvent>()
        val tracker = CheckoutTracker()
        val attempt = tracker.begin("subscription.pro.version", "p1y") { events += it }!!
        var launchCalled = false

        executeCheckoutLaunch(
            checkoutTracker = tracker,
            attempt = attempt,
            ensureReady = {
                val unfetched = UnfetchedProduct.fromJson(
                    """{"productId":"subscription.pro.version","type":"subs","statusCode":3}"""
                )
                applyProductDetailsResult(QueryProductDetailsResult.create(emptyList(), listOf(unfetched)))
            },
            isActivityUnavailable = { false },
            revalidate = { revalidateCheckoutParams(details, "p1y", initial.snapshot) },
            launchBillingFlow = {
                launchCalled = true
                BillingResult.newBuilder().setResponseCode(BillingClient.BillingResponseCode.OK).build()
            },
            onAlreadyOwned = {}
        )

        assertFalse(launchCalled)
        assertEquals(1, events.size)
        assertEquals(CheckoutStatus.FAILED, events.single().status)
        assertEquals(CheckoutStage.LAUNCH, events.single().stage)
        assertEquals(CheckoutReason.PRODUCT_UNAVAILABLE, events.single().reason)
        assertNotNull(tracker.begin("subscription.pro.version", "p1y") {})
    }

    @Test
    fun revalidateCheckoutParamsRejectsWhenTrialOfferDisappearsOrChangesDuringWait() = runBlocking {
        val details = SubscriptionAugmentedProductDetails("subscription.pro.version", "Pro", "All")
        val baseOnly = product(
            """
            {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
              {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
                {"billingPeriod":"P1Y","formattedPrice":"€24.00","priceAmountMicros":24000000,
                 "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
            """
        )
        val cases = listOf(
            baseOnly,
            subscriptionWithTrial(trialPeriod = "P3D", price = "€24.00", priceMicros = 24000000),
            subscriptionWithTrial(trialPeriod = "P7D", price = "€29.99", priceMicros = 29990000)
        )

        cases.forEach { mutatedProduct ->
            val initialProduct = subscriptionWithTrial(trialPeriod = "P7D", price = "€24.00", priceMicros = 24000000)
            applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialProduct), emptyList()))
            val initial = resolveCheckoutParams(details, "p1y") as CheckoutParamsResolution.Ready

            val events = mutableListOf<CheckoutEvent>()
            val tracker = CheckoutTracker()
            val attempt = tracker.begin("subscription.pro.version", "p1y") { events += it }!!
            var launchCalled = false

            executeCheckoutLaunch(
                checkoutTracker = tracker,
                attempt = attempt,
                ensureReady = {
                    applyProductDetailsResult(QueryProductDetailsResult.create(listOf(mutatedProduct), emptyList()))
                },
                isActivityUnavailable = { false },
                revalidate = { revalidateCheckoutParams(details, "p1y", initial.snapshot) },
                launchBillingFlow = {
                    launchCalled = true
                    BillingResult.newBuilder().setResponseCode(BillingClient.BillingResponseCode.OK).build()
                },
                onAlreadyOwned = {}
            )

            assertFalse(launchCalled)
            assertEquals(CheckoutStatus.FAILED, events.single().status)
            assertEquals(CheckoutStage.LAUNCH, events.single().stage)
            assertEquals(CheckoutReason.OFFER_UNAVAILABLE, events.single().reason)
        }
    }

    @Test
    fun revalidateCheckoutParamsHandlesOneTimeProductChangesAndUnfetched() {
        val oneTime = object : AugmentedProductDetails("inapp.credits.pack", "Credits", "") {}
        val initialInApp = product(
            """
            {"productId":"inapp.credits.pack","type":"inapp","oneTimePurchaseOfferDetails":{
              "formattedPrice":"€1.99","priceAmountMicros":1990000,"priceCurrencyCode":"EUR",
              "offerIdToken":"inapp-tok-1"}}
            """
        )
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(initialInApp), emptyList()))
        val initial = resolveCheckoutParams(oneTime, "") as CheckoutParamsResolution.Ready

        assertTrue(revalidateCheckoutParams(oneTime, "", initial.snapshot) is CheckoutParamsResolution.Ready)

        val repricedInApp = product(
            """
            {"productId":"inapp.credits.pack","type":"inapp","oneTimePurchaseOfferDetails":{
              "formattedPrice":"€2.99","priceAmountMicros":2990000,"priceCurrencyCode":"EUR",
              "offerIdToken":"inapp-tok-1"}}
            """
        )
        applyProductDetailsResult(QueryProductDetailsResult.create(listOf(repricedInApp), emptyList()))
        val changed = revalidateCheckoutParams(oneTime, "", initial.snapshot)
        assertEquals(CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE), changed)

        oneTime.originalProductDetails = null
        val missing = revalidateCheckoutParams(oneTime, "", initial.snapshot)
        assertEquals(CheckoutParamsResolution.Rejected(CheckoutReason.PRODUCT_UNAVAILABLE), missing)
    }

    private fun subscriptionWithTrial(trialPeriod: String, price: String, priceMicros: Long) = product(
        """
        {"productId":"subscription.pro.version","type":"subs","subscriptionOfferDetails":[
          {"basePlanId":"annual-plan","offerIdToken":"base-year-token","pricingPhases":[
            {"billingPeriod":"P1Y","formattedPrice":"$price","priceAmountMicros":$priceMicros,
             "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]},
          {"basePlanId":"annual-plan","offerId":"trial-offer","offerIdToken":"trial-year-token","pricingPhases":[
            {"billingPeriod":"$trialPeriod","formattedPrice":"Free","priceAmountMicros":0,
             "priceCurrencyCode":"EUR","recurrenceMode":2,"billingCycleCount":1},
            {"billingPeriod":"P1Y","formattedPrice":"$price","priceAmountMicros":$priceMicros,
             "priceCurrencyCode":"EUR","recurrenceMode":1,"billingCycleCount":0}]}]}
        """
    )

    private fun product(json: String): ProductDetails =
        ProductDetails::class.java.getDeclaredConstructor(String::class.java).let {
            it.isAccessible = true
            it.newInstance(json.trimIndent())
        }

    private fun checkoutProduct(params: BillingFlowParams) =
        params.zzk().single() as BillingFlowParams.ProductDetailsParams
}

private object NoOpLocalProductDetails : ILocalProductDetails {
    override fun getFree24Timestamp(productName: String): Long = 0L
    override fun setFreeFor24h(productName: String): Long = 0L
    override fun isPurchased(productName: String): Boolean = false
    override fun saveProductPurchase(productName: String, purchasedPlayStore: Boolean) = Unit
    override fun saveSubscription(
        productName: String,
        purchasedPlayStore: Boolean,
        selectedBillingPeriod: String
    ) = Unit
    override fun getSelectedBillingPeriod(productName: String): String = ""
    override fun getPurchaseToken(prefixName: String): String = ""
    override fun savePurchaseToken(prefixName: String, purchaseToken: String) = Unit
    override fun getCredits(prefixName: String, purchaseToken: String): Int = 0
    override fun saveCredits(prefixName: String, purchaseToken: String, productCredit: Int) = Unit
}
