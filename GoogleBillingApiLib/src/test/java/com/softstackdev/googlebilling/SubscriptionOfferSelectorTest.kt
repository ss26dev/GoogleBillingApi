package com.softstackdev.googlebilling

import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.ProductDetails
import com.softstackdev.googlebilling.typesProductDetails.subscription.SubscriptionAugmentedProductDetails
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
