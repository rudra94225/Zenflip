package com.zenflip.focus;

import org.junit.Test;

import static org.junit.Assert.*;

public class SupportDeveloperTierTest {

    @Test
    public void amountBoundsAndSanitizationAreStrict() {
        assertFalse(SupportDeveloperManager.isValidAmountInr(0));
        assertFalse(SupportDeveloperManager.isValidAmountInr(9));
        assertTrue(SupportDeveloperManager.isValidAmountInr(10));
        assertTrue(SupportDeveloperManager.isValidAmountInr(50));
        assertTrue(SupportDeveloperManager.isValidAmountInr(100));
        assertFalse(SupportDeveloperManager.isValidAmountInr(101));

        assertEquals(10, SupportDeveloperManager.sanitizeAmountInr(-5));
        assertEquals(10, SupportDeveloperManager.sanitizeAmountInr(3));
        assertEquals(75, SupportDeveloperManager.sanitizeAmountInr(75));
        assertEquals(100, SupportDeveloperManager.sanitizeAmountInr(500));
    }

    @Test
    public void tieredHideDurationsMatchExactSpecification() {
        assertEquals(SupportDeveloperManager.HIDE_TIER_10_TO_50_MS,
                SupportDeveloperManager.computeHideDurationMillis(10));
        assertEquals(SupportDeveloperManager.HIDE_TIER_10_TO_50_MS,
                SupportDeveloperManager.computeHideDurationMillis(50));
        assertEquals("5 months", SupportDeveloperManager.getTierLabelForAmount(30));

        assertEquals(SupportDeveloperManager.HIDE_TIER_60_TO_80_MS,
                SupportDeveloperManager.computeHideDurationMillis(60));
        assertEquals(SupportDeveloperManager.HIDE_TIER_60_TO_80_MS,
                SupportDeveloperManager.computeHideDurationMillis(80));
        assertEquals("8 months", SupportDeveloperManager.getTierLabelForAmount(70));

        assertEquals(SupportDeveloperManager.HIDE_TIER_90_TO_100_MS,
                SupportDeveloperManager.computeHideDurationMillis(90));
        assertEquals(SupportDeveloperManager.HIDE_TIER_90_TO_100_MS,
                SupportDeveloperManager.computeHideDurationMillis(100));
        assertEquals("1.5 years", SupportDeveloperManager.getTierLabelForAmount(100));
    }
}
