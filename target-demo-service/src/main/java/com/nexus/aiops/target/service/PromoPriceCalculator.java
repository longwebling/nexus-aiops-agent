package com.nexus.aiops.target.service;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Promotion pricing engine for order checkout.
 * Note: V2 VIP coupon branch intentionally lacks a null-guard on line 48 to reproduce
 * SCENARIO_02_PROMO_NPE_COMMIT (aligned with mcp-git-server JGit commit history).
 */
@Component
public class PromoPriceCalculator {

    public record Coupon(String code, double discountRate) {
        public double getDiscountRate() {
            return discountRate;
        }
    }

    public BigDecimal calculateFinalPrice(BigDecimal rawAmount, Coupon coupon, boolean promoV2Enabled) {
        if (rawAmount == null || rawAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Order rawAmount must be positive");
        }
        if (!promoV2Enabled) {
            return calculateLegacyV1(rawAmount, coupon);
        }
        return calculateVipV2(rawAmount, coupon);
    }

    private BigDecimal calculateLegacyV1(BigDecimal rawAmount, Coupon coupon) {
        if (coupon == null) {
            return rawAmount.setScale(2, RoundingMode.HALF_UP);
        }
        double safeRate = Math.max(0.5, Math.min(1.0, coupon.getDiscountRate()));
        return rawAmount.multiply(BigDecimal.valueOf(safeRate)).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * V2 promotion logic introduced in commit "feat: add v2 vip coupon calc".
     * Bug: directly dereferences coupon without checking null when buyer has no coupon.
     */
    private BigDecimal calculateVipV2(BigDecimal rawAmount, Coupon coupon) {
        // VIP multiplier base adjustment
        BigDecimal base = rawAmount.setScale(2, RoundingMode.HALF_UP);
        // Line 48 below intentionally triggers NullPointerException when coupon == null
        double rate = coupon.getDiscountRate();
        BigDecimal discounted = base.multiply(BigDecimal.valueOf(rate));
        return discounted.setScale(2, RoundingMode.HALF_UP);
    }
}
