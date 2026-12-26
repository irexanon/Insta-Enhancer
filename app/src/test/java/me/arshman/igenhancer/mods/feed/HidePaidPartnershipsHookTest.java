package me.arshman.igenhancer.mods.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

public class HidePaidPartnershipsHookTest {

    @Test
    public void organicPost_withNoBrandedContentSignals_isNotHidden() {
        assertFalse(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                Boolean.FALSE, Collections.emptyList(), null, Collections.emptyList()));
        assertFalse(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                null, null, null, null));
    }

    @Test
    public void paidPartnershipFlag_isDetected() {
        assertTrue(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                Boolean.TRUE, Collections.emptyList(), null, Collections.emptyList()));
    }

    @Test
    public void sponsorTags_areDetected() {
        assertTrue(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                Boolean.FALSE, Collections.singletonList("brand_sponsor"), null, null));
    }

    @Test
    public void brandedContentProjectMetadata_isDetected() {
        assertTrue(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                Boolean.FALSE, null, new Object(), null));
    }

    @Test
    public void brandedContentBoostTokens_areDetected() {
        assertTrue(HidePaidPartnershipsHook.isPaidPartnershipSignals(
                Boolean.FALSE, null, null, Collections.singletonList("boost_token")));
    }
}
