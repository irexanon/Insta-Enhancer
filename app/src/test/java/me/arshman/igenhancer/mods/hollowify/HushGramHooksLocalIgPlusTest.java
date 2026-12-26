package me.arshman.igenhancer.mods.hollowify;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HushGramHooksLocalIgPlusTest {

    private boolean prevLocalIgPlus;

    @Before
    public void setUp() {
        prevLocalIgPlus = FeatureFlags.localInstagramPlus;
    }

    @After
    public void tearDown() {
        FeatureFlags.localInstagramPlus = prevLocalIgPlus;
    }

    @Test
    public void benefitPrefKeys_matchEntitlementsAndRejectUpsellsOrNux() {
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_custom_app_icon_benefit_123456789"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_custom_typing_benefit_123456789"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_custom_typing_indicator_benefit"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("aura_custom_typing_enabled"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_aura_story_extend_benefit_987"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_ig_plus_benefit_111"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("is_instagram_plus_user"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_instagram_plus_subscription"));
        assertTrue(HushGramHooks.isLocalIgPlusBenefitPrefKey("aura_custom_app_icon_enabled"));

        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey(null));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey(""));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_seen_aura_upsell_nux"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_custom_app_icon_benefit_upsell_seen"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("ig_plus_banner_dismissed"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("aura_tooltip_shown"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("is_instagram_plus_disabled"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("is_custom_typing_locked"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("has_aura_benefit_requires_plus"));
        assertFalse(HushGramHooks.isLocalIgPlusBenefitPrefKey("dark_mode_enabled"));
    }

    @Test
    public void safeClassAndMethodFilter_blocksUpsellsBillingAndFramework() {
        assertTrue(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.igplus.AuraBenefitsManager", "hasCustomAppIconBenefit"));
        assertTrue(HushGramHooks.isSafeIgPlusClassAndMethodName("X.07wA", "A00"));
        assertTrue(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.appicon.CustomAppIconCatalog", "isIconUnlocked"));

        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.igplus.AuraUpsellBottomSheet", "shouldShow"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.aura.messaging.customtyping.TypingIndicatorHelper", "isLocked"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.aura.messaging.customtyping.TypingIndicatorHelper", "requiresInstagramPlus"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.aura.messaging.customtyping.TypingIndicatorHelper", "shouldShowTryPlus"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.billing.IgPlusCheckoutHelper", "canPurchase"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "android.view.View", "isEnabled"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.igplus.Manager", "equals"));
        assertFalse(HushGramHooks.isSafeIgPlusClassAndMethodName(
                "com.instagram.igplus.Manager", "logExposure"));
    }

    @Test
    public void resolveBoolOverride_respectsLocalInstagramPlusAndReelDownloadFlags() {
        boolean prevReelDl = FeatureFlags.enableReelDownload;
        try {
            FeatureFlags.localInstagramPlus = false;
            FeatureFlags.enableReelDownload = false;
            assertNull(HushGramHooks.resolveBoolOverride(0x8113dc00226e5dL));
            assertNull(HushGramHooks.resolveBoolOverride(0x81137500026cc3L));
            assertNull(HushGramHooks.resolveBoolOverride(0x81171100007b80L));
            assertNull(HushGramHooks.resolveBoolOverride(0x8111c500026405L));
            assertNull(HushGramHooks.resolveBoolOverride(0x81030600060b90L));

            FeatureFlags.localInstagramPlus = true;
            // Upsell fallback gates must be FALSE so "Try Plus" is suppressed
            assertEquals(Boolean.FALSE, HushGramHooks.resolveBoolOverride(0x8113dc00226e5dL));
            assertEquals(Boolean.FALSE, HushGramHooks.resolveBoolOverride(0x208113dc00226e5dL));
            assertEquals(Boolean.FALSE, HushGramHooks.resolveBoolOverride(0x8113dc00166e55L));
            // Feature enable gates must be TRUE
            assertEquals(Boolean.TRUE, HushGramHooks.resolveBoolOverride(0x81137500026cc3L));
            assertEquals(Boolean.TRUE, HushGramHooks.resolveBoolOverride(0x81171100007b80L));
            assertEquals(Boolean.TRUE, HushGramHooks.resolveBoolOverride(0x8111c500026405L));
            assertEquals(Boolean.TRUE, HushGramHooks.resolveBoolOverride(36326210619330818L));

            FeatureFlags.enableReelDownload = true;
            assertEquals(Boolean.TRUE, HushGramHooks.resolveBoolOverride(0x81030600020b8eL));
            assertEquals(Boolean.FALSE, HushGramHooks.resolveBoolOverride(0x81030600060b90L));
        } finally {
            FeatureFlags.enableReelDownload = prevReelDl;
        }
    }
}
