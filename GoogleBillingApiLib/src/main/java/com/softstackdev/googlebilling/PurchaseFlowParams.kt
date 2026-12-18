package com.softstackdev.googlebilling

import android.util.Log
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.ProductDetails
import com.softstackdev.googlebilling.typesProductDetails.AugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.subscription.SubscriptionOffer

internal data class CheckoutOfferSnapshot(
    val productId: String,
    val productType: String,
    val subscriptionOffer: SubscriptionOffer? = null,
    val oneTimeOfferToken: String? = null,
    val oneTimeFormattedPrice: String? = null,
    val oneTimePriceAmountMicros: Long? = null,
    val oneTimeCurrencyCode: String? = null
)

internal sealed class CheckoutParamsResolution {
    data class Ready(
        val params: BillingFlowParams,
        val snapshot: CheckoutOfferSnapshot
    ) : CheckoutParamsResolution()

    data class Rejected(val reason: CheckoutReason) : CheckoutParamsResolution()
}

internal fun resolveCheckoutParams(
    augmentedProductDetails: AugmentedProductDetails,
    billingPeriod: String
): CheckoutParamsResolution {
    val product = augmentedProductDetails.originalProductDetails
        ?: return CheckoutParamsResolution.Rejected(CheckoutReason.PRODUCT_UNAVAILABLE)

    val snapshot = when (product.productType) {
        BillingClient.ProductType.SUBS -> {
            if (billingPeriod.isBlank()) {
                return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)
            }
            val selectedOffer = selectSubscriptionOffer(product, billingPeriod)
                ?.takeIf { it.offerToken.isNotBlank() }
                ?: return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)
            CheckoutOfferSnapshot(
                productId = product.productId,
                productType = product.productType,
                subscriptionOffer = selectedOffer
            )
        }
        BillingClient.ProductType.INAPP -> {
            val offer = product.oneTimePurchaseOfferDetails
                ?: return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)
            CheckoutOfferSnapshot(
                productId = product.productId,
                productType = product.productType,
                oneTimeOfferToken = offer.offerToken?.takeIf { it.isNotBlank() },
                oneTimeFormattedPrice = offer.formattedPrice,
                oneTimePriceAmountMicros = offer.priceAmountMicros,
                oneTimeCurrencyCode = offer.priceCurrencyCode
            )
        }
        else -> return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)
    }

    val params = try {
        buildPurchaseFlowParams(product, billingPeriod, augmentedProductDetails.purchaseToken)
    } catch (_: IllegalArgumentException) {
        Log.w(BillingRepository.TAG, "Checkout parameter construction failed")
        null
    } ?: return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)

    return CheckoutParamsResolution.Ready(params, snapshot)
}

internal fun revalidateCheckoutParams(
    augmentedProductDetails: AugmentedProductDetails,
    billingPeriod: String,
    expectedSnapshot: CheckoutOfferSnapshot
): CheckoutParamsResolution {
    val current = resolveCheckoutParams(augmentedProductDetails, billingPeriod)
    if (current is CheckoutParamsResolution.Rejected) return current
    val ready = current as CheckoutParamsResolution.Ready
    if (ready.snapshot != expectedSnapshot) {
        return CheckoutParamsResolution.Rejected(CheckoutReason.OFFER_UNAVAILABLE)
    }
    return ready
}

/** Returns null when checkout cannot use the product/period shown in the Shop. */
internal fun buildPurchaseFlowParams(
    product: ProductDetails,
    billingPeriod: String,
    oldPurchaseToken: String = ""
): BillingFlowParams? {
    val offerToken = when (product.productType) {
        BillingClient.ProductType.SUBS -> {
            if (billingPeriod.isBlank()) return null
            // Use the same offer selector as the Shop display so checkout uses the
            // eligible trial offer token or falls back to the base plan.
            selectSubscriptionOffer(product, billingPeriod)
                ?.offerToken
                ?.takeIf { it.isNotBlank() }
                ?: return null
        }
        BillingClient.ProductType.INAPP -> {
            val offer = product.oneTimePurchaseOfferDetails ?: return null
            offer.offerToken?.takeIf { it.isNotBlank() }
        }
        else -> return null
    }
    val productParams = BillingFlowParams.ProductDetailsParams.newBuilder()
        .setProductDetails(product)
    // Legacy one-time products have no offer token. Calling setOfferToken("")
    // throws in Billing Client 9.1.0; omit it for those products.
    if (offerToken != null) productParams.setOfferToken(offerToken)
    val params = BillingFlowParams.newBuilder()
        .setProductDetailsParamsList(listOf(productParams.build()))
    if (product.productType == BillingClient.ProductType.SUBS && oldPurchaseToken.isNotBlank()) {
        params.setSubscriptionUpdateParams(
            BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                .setOldPurchaseToken(oldPurchaseToken)
                .setSubscriptionReplacementMode(
                    BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.CHARGE_FULL_PRICE
                ).build()
        )
    }
    return params.build()
}
