package me.arshman.igenhancer.mods.hollowify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class HollowifyParityHooksTest {

    @Before
    public void setUp() {
        FeatureFlags.resetAllToDefaults();
    }

    @After
    public void tearDown() {
        FeatureFlags.resetAllToDefaults();
    }

    @Test
    public void transformSharedText_stripsTrackingParamsAndPreservesNonTracking() {
        FeatureFlags.stripShareTrackingParameters = true;
        FeatureFlags.replaceShareLinkDomain = false;

        String raw = "Check this reel https://www.instagram.com/reel/ABC123/?igsh=xyz&utm_source=ig_web_copy_link&fbclid=999&img_index=2";
        String out = HollowifyParityHooks.transformSharedText(raw);

        assertEquals("Check this reel https://www.instagram.com/reel/ABC123/?img_index=2", out);
    }

    @Test
    public void transformSharedText_normalizesCustomShareDomainAndReplacesHost() {
        FeatureFlags.stripShareTrackingParameters = true;
        FeatureFlags.replaceShareLinkDomain = true;
        FeatureFlags.customShareDomain = "  https://vxinstagram.com/  ";

        String raw = "https://www.instagram.com/p/XYZ789/?igsh=secret_tag&utm_medium=share_sheet";
        String out = HollowifyParityHooks.transformSharedText(raw);

        assertEquals("https://vxinstagram.com/p/XYZ789/", out);
    }

    @Test
    public void transformSharedText_handlesBlankCustomDomainWithDefaultFallback() {
        FeatureFlags.replaceShareLinkDomain = true;
        FeatureFlags.customShareDomain = "   ";

        String raw = "https://instagram.com/stories/user/12345/";
        String out = HollowifyParityHooks.transformSharedText(raw);

        assertEquals("https://kkinstagram.com/stories/user/12345/", out);
    }

    @Test
    public void transformSharedText_leavesNonInstagramLinksUntouched() {
        FeatureFlags.replaceShareLinkDomain = true;
        FeatureFlags.stripShareTrackingParameters = true;

        String raw = "https://example.com/watch?v=123&utm_source=test";
        assertEquals(raw, HollowifyParityHooks.transformSharedText(raw));
        assertNull(HollowifyParityHooks.transformSharedText(null));
    }

    @Test
    public void parseRelativeTimestampToEpochMs_parsesShortLongAndSpecialStrings() {
        long before = System.currentTimeMillis();

        Long now = HollowifyParityHooks.parseRelativeTimestampToEpochMs("now");
        Long justNow = HollowifyParityHooks.parseRelativeTimestampToEpochMs("Just now");
        assertNotNull(now);
        assertNotNull(justNow);
        assertTrue(Math.abs(now - before) < 5_000L);

        Long yesterday = HollowifyParityHooks.parseRelativeTimestampToEpochMs("Yesterday");
        assertNotNull(yesterday);
        long yDiff = before - yesterday;
        assertTrue(yDiff >= 86_390_000L && yDiff <= 86_410_000L);

        Long fiveSec = HollowifyParityHooks.parseRelativeTimestampToEpochMs("5s");
        assertNotNull(fiveSec);
        assertTrue((before - fiveSec) >= 4_000L && (before - fiveSec) <= 10_000L);

        Long twelveMin = HollowifyParityHooks.parseRelativeTimestampToEpochMs("12m");
        assertNotNull(twelveMin);
        assertTrue(Math.abs((before - twelveMin) - 12L * 60_000L) < 5_000L);

        Long twoHoursAgo = HollowifyParityHooks.parseRelativeTimestampToEpochMs("2 hours ago");
        assertNotNull(twoHoursAgo);
        assertTrue(Math.abs((before - twoHoursAgo) - 2L * 3_600_000L) < 5_000L);

        Long fourWeeks = HollowifyParityHooks.parseRelativeTimestampToEpochMs("4w");
        assertNotNull(fourWeeks);
        assertTrue(Math.abs((before - fourWeeks) - 4L * 7L * 86_400_000L) < 5_000L);
    }

    @Test
    public void parseRelativeTimestampToEpochMs_returnsNullForNonRelativeStrings() {
        assertNull(HollowifyParityHooks.parseRelativeTimestampToEpochMs(null));
        assertNull(HollowifyParityHooks.parseRelativeTimestampToEpochMs(""));
        assertNull(HollowifyParityHooks.parseRelativeTimestampToEpochMs("2026-04-01 12:30"));
        assertNull(HollowifyParityHooks.parseRelativeTimestampToEpochMs("April 14"));
        assertNull(HollowifyParityHooks.parseRelativeTimestampToEpochMs("Seen"));
    }
}
