package me.arshman.igenhancer.utils.feature;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import me.arshman.igenhancer.utils.backup.SettingsBackupManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class FeatureFlagsAndBackupTest {

    @Before
    public void setUp() {
        FeatureFlags.resetAllToDefaults();
    }

    @After
    public void tearDown() {
        FeatureFlags.resetAllToDefaults();
    }

    @Test
    public void resetAllToDefaults_restoresCoreHollowifyHushGramAndRexFlags() {
        FeatureFlags.isAdBlockEnabled = true;
        FeatureFlags.isGhostSeen = true;
        FeatureFlags.autoClearCacheSizeMb = 450;
        FeatureFlags.spoofLat = 37.7749;
        FeatureFlags.spoofLng = -122.4194;
        FeatureFlags.customFontEnabled = true;
        FeatureFlags.customFontPath = "/tmp/custom.ttf";

        // Hollowify parity + v457 extras
        FeatureFlags.replaceShareLinkDomain = true;
        FeatureFlags.customShareDomain = "vxinstagram.com";
        FeatureFlags.enableUnlimitedReplays = true;
        FeatureFlags.localInstagramPlus = true;
        FeatureFlags.reelDownloadControlMode = "both";
        FeatureFlags.customDateFormatFeed = false;

        // HushGram + Rex suites
        FeatureFlags.hushPureBlackAmoled = true;
        FeatureFlags.hushHidePlusUpsells = true;
        FeatureFlags.rexMassUnsendAll = true;
        FeatureFlags.rexAutoUnsendAfterSeenSec = 95;
        FeatureFlags.rexLiveTrafficInspector = true;

        FeatureFlags.resetAllToDefaults();

        assertFalse(FeatureFlags.isAdBlockEnabled);
        assertFalse(FeatureFlags.isGhostSeen);
        assertEquals(100, FeatureFlags.autoClearCacheSizeMb);
        assertEquals(0.0, FeatureFlags.spoofLat, 0.0001);
        assertEquals(0.0, FeatureFlags.spoofLng, 0.0001);
        assertFalse(FeatureFlags.customFontEnabled);
        assertEquals("", FeatureFlags.customFontPath);

        assertFalse(FeatureFlags.replaceShareLinkDomain);
        assertEquals("kkinstagram.com", FeatureFlags.customShareDomain);
        assertFalse(FeatureFlags.enableUnlimitedReplays);
        assertFalse(FeatureFlags.localInstagramPlus);
        assertEquals("menu", FeatureFlags.reelDownloadControlMode);
        assertTrue(FeatureFlags.customDateFormatFeed);

        assertFalse(FeatureFlags.hushPureBlackAmoled);
        assertFalse(FeatureFlags.hushHidePlusUpsells);
        assertFalse(FeatureFlags.rexMassUnsendAll);
        assertEquals(30, FeatureFlags.rexAutoUnsendAfterSeenSec);
        assertFalse(FeatureFlags.rexLiveTrafficInspector);
    }

    @Test
    public void settingsBackupManager_v2RoundTripPreservesTypesAcrossReset() throws Exception {
        FeatureFlags.isGhostStory = true;
        FeatureFlags.removeMetaAI = true;
        FeatureFlags.forceReelQuality = 1080;
        FeatureFlags.spoofLocation = true;
        FeatureFlags.spoofLat = 51.5074;
        FeatureFlags.spoofLng = -0.1278;
        FeatureFlags.customShareDomain = "ddinstagram.com";
        FeatureFlags.localInstagramPlus = true;
        FeatureFlags.hushLoopStories = true;
        FeatureFlags.rexAutoUnsendAfterSeenSec = 75;

        String json = SettingsBackupManager.toJson();
        JSONObject parsed = new JSONObject(json);
        assertEquals(2, parsed.getInt("version"));
        assertTrue(parsed.has("settings"));

        FeatureFlags.resetAllToDefaults();
        assertFalse(FeatureFlags.isGhostStory);
        assertEquals(0, FeatureFlags.forceReelQuality);

        SettingsBackupManager.fromJson(json);

        assertTrue(FeatureFlags.isGhostStory);
        assertTrue(FeatureFlags.removeMetaAI);
        assertEquals(1080, FeatureFlags.forceReelQuality);
        assertTrue(FeatureFlags.spoofLocation);
        assertEquals(51.5074, FeatureFlags.spoofLat, 0.0001);
        assertEquals(-0.1278, FeatureFlags.spoofLng, 0.0001);
        assertEquals("ddinstagram.com", FeatureFlags.customShareDomain);
        assertTrue(FeatureFlags.localInstagramPlus);
        assertTrue(FeatureFlags.hushLoopStories);
        assertEquals(75, FeatureFlags.rexAutoUnsendAfterSeenSec);
    }

    @Test
    public void settingsBackupManager_supportsV1FlatJsonAndIgnoresUnknownKeys() throws Exception {
        String flatV1 = "{"
                + "\"isAdBlockEnabled\": true,"
                + "\"autoClearCacheSizeMb\": 256,"
                + "\"spoofLat\": \"40.7128\","
                + "\"navigationDefaultTab\": \"direct\","
                + "\"removedLegacyFlag\": true,"
                + "\"anotherUnknownInt\": 42"
                + "}";

        SettingsBackupManager.fromJson(flatV1);

        assertTrue(FeatureFlags.isAdBlockEnabled);
        assertEquals(256, FeatureFlags.autoClearCacheSizeMb);
        assertEquals(40.7128, FeatureFlags.spoofLat, 0.0001);
        assertEquals("direct", FeatureFlags.navigationDefaultTab);
    }
}
