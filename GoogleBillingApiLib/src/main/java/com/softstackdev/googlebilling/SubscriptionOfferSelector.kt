package com.softstackdev.googlebilling

import com.android.billingclient.api.ProductDetails
import com.softstackdev.googlebilling.typesProductDetails.subscription.SubscriptionOffer

private val isoDurationRegex = Regex("""^P([1-9]\d*)([DWMY])$""", RegexOption.IGNORE_CASE)

private data class OfferCandidate(
    val offer: SubscriptionOffer,
    val isUntagged: Boolean,
    val isBasePlan: Boolean,
    val trialDurationDays: Long,
    val index: Int
)

/**
 * Resolves the single best [SubscriptionOffer] per recurring billing period for [productDetails].
 * Prefers eligible direct 2-phase free-trial offers (free trial followed immediately by the
 * infinite recurring phase) over single-phase base plans, excluding multi-phase offers without
 * a valid direct free trial (such as 3-phase trial+intro offers or undisclosed paid intro offers)
 * from both the trial and regular checkout flows, while keeping `price` as the recurring price.
 */
internal fun resolveSubscriptionOffers(productDetails: ProductDetails): Map<String, SubscriptionOffer> {
    val groupedCandidates = linkedMapOf<String, MutableList<OfferCandidate>>()

    productDetails.subscriptionOfferDetails.orEmpty().forEachIndexed { index, offerDetails ->
        val phases = offerDetails.pricingPhases.pricingPhaseList
        if (phases.isEmpty() || phases.size > 2) return@forEachIndexed

        val recurringPhase = phases.lastOrNull {
            it.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING
        } ?: phases.last()

        val recurringPeriod = recurringPhase.billingPeriod
        val recurringPrice = recurringPhase.formattedPrice
        if (recurringPeriod.isBlank() || recurringPrice.isBlank()) return@forEachIndexed

        val (freeTrialPeriod, trialDays) = extractFreeTrial(phases, recurringPhase)
        if (phases.size > 1 && freeTrialPeriod == null) return@forEachIndexed
        val isBasePlan = offerDetails.offerId.isNullOrBlank() && phases.size == 1

        val candidate = OfferCandidate(
            offer = SubscriptionOffer(
                price = recurringPrice,
                billingPeriod = recurringPeriod,
                offerToken = offerDetails.offerToken,
                freeTrialPeriod = freeTrialPeriod,
                basePlanId = offerDetails.basePlanId,
                offerId = offerDetails.offerId
            ),
            isUntagged = offerDetails.offerTags.isEmpty(),
            isBasePlan = isBasePlan,
            trialDurationDays = trialDays,
            index = index
        )
        groupedCandidates.getOrPut(recurringPeriod.uppercase()) { mutableListOf() }.add(candidate)
    }

    val resolved = linkedMapOf<String, SubscriptionOffer>()
    groupedCandidates.values.forEach { candidates ->
        val winner = selectWinningCandidate(candidates) ?: return@forEach
        resolved[winner.offer.billingPeriod] = winner.offer
    }
    return resolved
}

internal fun selectSubscriptionOffer(
    productDetails: ProductDetails,
    billingPeriod: String
): SubscriptionOffer? {
    if (billingPeriod.isBlank()) return null
    return resolveSubscriptionOffers(productDetails).entries
        .firstOrNull { (key, _) -> key.equals(billingPeriod, ignoreCase = true) }
        ?.value
}

private fun extractFreeTrial(
    phases: List<ProductDetails.PricingPhase>,
    recurringPhase: ProductDetails.PricingPhase
): Pair<String?, Long> {
    if (phases.size != 2) return null to 0L
    val firstPhase = phases[0]
    val secondPhase = phases[1]
    if (secondPhase !== recurringPhase) return null to 0L
    if (recurringPhase.recurrenceMode != ProductDetails.RecurrenceMode.INFINITE_RECURRING) {
        return null to 0L
    }
    if (firstPhase.priceAmountMicros != 0L || recurringPhase.priceAmountMicros <= 0L) {
        return null to 0L
    }

    val match = isoDurationRegex.matchEntire(firstPhase.billingPeriod.trim()) ?: return null to 0L
    val baseCount = match.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: return null to 0L
    val unit = match.groupValues[2].uppercase()

    val cycles = if (
        firstPhase.recurrenceMode == ProductDetails.RecurrenceMode.FINITE_RECURRING &&
        firstPhase.billingCycleCount > 1
    ) {
        firstPhase.billingCycleCount.toLong()
    } else {
        1L
    }

    val totalCount = runCatching { Math.multiplyExact(baseCount, cycles) }.getOrNull() ?: return null to 0L
    val unitDays = when (unit) {
        "D" -> 1L
        "W" -> 7L
        "M" -> 30L
        "Y" -> 365L
        else -> return null to 0L
    }
    val approxDays = runCatching { Math.multiplyExact(totalCount, unitDays) }.getOrElse { Long.MAX_VALUE }
    return "P${totalCount}$unit" to approxDays
}

private fun selectWinningCandidate(candidates: List<OfferCandidate>): OfferCandidate? {
    if (candidates.isEmpty()) return null
    val pool = candidates.filter { it.offer.offerToken.isNotBlank() }.ifEmpty { candidates }

    val trialComparator = compareBy<OfferCandidate>(
        { it.isUntagged },
        { it.trialDurationDays },
        { it.index }
    )
    pool.filter { it.offer.hasFreeTrial }
        .maxWithOrNull(trialComparator)
        ?.let { return it }

    val baseComparator = compareBy<OfferCandidate>(
        { it.isUntagged },
        { it.index }
    )
    pool.filter { it.isBasePlan }
        .maxWithOrNull(baseComparator)
        ?.let { return it }

    return pool.maxWithOrNull(baseComparator)
}
