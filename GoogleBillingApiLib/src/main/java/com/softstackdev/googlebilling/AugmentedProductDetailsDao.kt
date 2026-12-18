package com.softstackdev.googlebilling

import androidx.lifecycle.MutableLiveData
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.UnfetchedProduct
import com.softstackdev.googlebilling.BillingDependency.localProductDetails
import com.softstackdev.googlebilling.typesProductDetails.AugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.CreditConsumableAugmentedProductDetails
import com.softstackdev.googlebilling.typesProductDetails.IFreeOneDayProductDetails
import com.softstackdev.googlebilling.typesProductDetails.subscription.SubscriptionAugmentedProductDetails

/**
 * Created by Nena_Schmidt on 07.03.2019.
 */
object AugmentedProductDetailsDao {

    val productDetails = MutableLiveData<MutableList<AugmentedProductDetails>>()
    internal val augmentedProductDetailsList = arrayListOf<AugmentedProductDetails>()

    val consumableAugmentedProductDetailsList =
        arrayListOf<CreditConsumableAugmentedProductDetails>()


    fun addProductDetail(augmentedProductDetails: AugmentedProductDetails) {
        augmentedProductDetailsList.add(augmentedProductDetails)
    }

    @JvmOverloads
    fun updateDetails(
        productDetailsListPlayStore: List<ProductDetails>,
        unfetchedProductList: List<UnfetchedProduct> = emptyList()
    ) {
        val fetchedProductIds = productDetailsListPlayStore.mapTo(mutableSetOf()) { it.productId }

        unfetchedProductList.forEach { unfetched ->
            if (unfetched.productId in fetchedProductIds) return@forEach
            if (!unfetched.productType.equals(BillingClient.ProductType.SUBS, ignoreCase = true)) {
                return@forEach
            }
            augmentedProductDetailsList.find { it.productId == unfetched.productId }?.apply {
                if (this is SubscriptionAugmentedProductDetails) {
                    offers = emptyMap()
                    subscriptionOffers = emptyMap()
                    originalProductDetails = null
                }
            }
        }

        productDetailsListPlayStore.forEach { productDetails ->
            augmentedProductDetailsList.find { it.productId == productDetails.productId }?.apply {

                // title= "MGRS (Map Coordinates)" -> title= "MGRS"
                title = productDetails.title.replace(Regex(""" \(.*\)"""), "")
                description = productDetails.description
                if (this is SubscriptionAugmentedProductDetails) {
                    val resolvedOffers = if (!productDetails.subscriptionOfferDetails.isNullOrEmpty()) {
                        resolveSubscriptionOffers(productDetails)
                    } else {
                        emptyMap()
                    }
                    this.subscriptionOffers = resolvedOffers
                    this.offers = resolvedOffers.mapValues { it.value.price }
                } else {
                    price = productDetails.oneTimePurchaseOfferDetails?.formattedPrice ?: ""
                }
                originalProductDetails = productDetails
            }
        }

        notifyUpdateInternalValue()
    }


    fun resetPurchasesForAll() {
        augmentedProductDetailsList.forEach { augmentedProductDetails ->
            augmentedProductDetails.playStorePurchased(false)
        }

        notifyUpdateInternalValue()
    }

    fun updateAcknowledgedPurchases(listWithPurchases: MutableList<Purchase>) {
        listWithPurchases.forEach { purchase ->
            augmentedProductDetailsList.find { it.productId == purchase.products[0] }?.apply {
                playStorePurchased(true, purchase.purchaseToken, purchase.orderId)
            }
        }

        notifyUpdateInternalValue()
    }

    fun updateAcknowledgedPurchase(purchase: Purchase) {
        augmentedProductDetailsList.find { it.productId == purchase.products[0] }?.apply {
            playStorePurchased(true, purchase.purchaseToken, purchase.orderId)
            notifyUpdateInternalValue()
        }
    }

    fun updateCreditOnConsumed(purchaseToken: String) {
        consumableAugmentedProductDetailsList.find { it.pendingToBeConsumedPurchaseToken == purchaseToken }
            ?.apply {
                addCreditOnePurchase(purchaseToken)
            }
    }

    fun updateMakeFree24(productId: String) {
        augmentedProductDetailsList.find { it.productId == productId }?.apply {
            if (this is IFreeOneDayProductDetails) {
                free24Timestamp = localProductDetails.setFreeFor24h(productId)
                notifyUpdateInternalValue()
            }
        }
    }

    /**
     * this is to notify that values have been changed
     */
    fun notifyUpdateInternalValue() {
        productDetails.postValue(augmentedProductDetailsList)
    }
}
