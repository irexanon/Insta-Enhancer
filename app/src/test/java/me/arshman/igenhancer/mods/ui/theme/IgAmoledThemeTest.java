package me.arshman.igenhancer.mods.ui.theme;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Color;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

public class IgAmoledThemeTest {

    @Before
    public void setUp() {
        FeatureFlags.resetAllToDefaults();
    }

    @After
    public void tearDown() {
        FeatureFlags.resetAllToDefaults();
    }

    @Test
    public void isAmoledDarkSurfaceColor_matchesInstagramDarkGraysAndSkipsLightOrAccentColors() {
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF0C1014));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF0B1014));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF121212));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF18191A));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF1C1E21));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF212328));
        assertTrue(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF262626));

        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(Color.BLACK));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(Color.TRANSPARENT));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(Color.WHITE));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(0xFFFAFAFA));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(0x800C1014));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF0095F6));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(0xFF00376B));
        assertFalse(IgThemeEngine.isAmoledDarkSurfaceColor(0xFFFF3040));
    }

    @Test
    public void isAmoledBarColor_handlesSemiOpaqueBarsAndSkipsTransparent() {
        assertTrue(IgThemeEngine.isAmoledBarColor(0xFF0C1014));
        assertTrue(IgThemeEngine.isAmoledBarColor(0xE60C1014));
        assertFalse(IgThemeEngine.isAmoledBarColor(Color.TRANSPARENT));
        assertFalse(IgThemeEngine.isAmoledBarColor(Color.WHITE));
    }

    @Test
    public void toAmoledBlack_preservesAlphaOrReturnsSolidBlack() {
        assertEquals(Color.BLACK, IgThemeEngine.toAmoledBlack(0xFF0C1014));
        assertEquals(0xF0000000, IgThemeEngine.toAmoledBlack(0xF00C1014));
    }

    @Test
    public void isProtectedAmoledSlot_protectsTextIconsDividersAndAccents() {
        assertFalse(IgThemeEngine.isProtectedAmoledSlot(-1));
        assertFalse(IgThemeEngine.isProtectedAmoledSlot(0));
        assertFalse(IgThemeEngine.isProtectedAmoledSlot(1));
        assertFalse(IgThemeEngine.isProtectedAmoledSlot(10));
        assertFalse(IgThemeEngine.isProtectedAmoledSlot(11));

        assertTrue(IgThemeEngine.isProtectedAmoledSlot(2));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(3));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(4));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(5));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(6));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(7));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(8));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(9));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(12));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(13));
        assertTrue(IgThemeEngine.isProtectedAmoledSlot(14));
    }

    @Test
    public void standaloneAmoledFlag_activatesAmoledModeWithoutCustomTheme() {
        FeatureFlags.hushPureBlackAmoled = true;
        FeatureFlags.customThemeEnabled = false;
        assertTrue(IgThemeEngine.isAmoledActive());
        assertFalse(IgThemeEngine.isActive());

        IgColorRemapEngine.withBypass(() -> assertFalse(IgThemeEngine.isAmoledActive()));
        assertTrue(IgThemeEngine.isAmoledActive());
    }

    @Test
    public void resolveEffectivePalette_blackensDarkPresetWhenAmoledOnAndKeepsLightPreset() {
        FeatureFlags.hushPureBlackAmoled = true;
        FeatureFlags.themePresetId = 1; // Midnight Eclipse (dark)
        IgThemePalette dark = ThemeSettingsHelper.resolveEffectivePalette();
        assertEquals(Color.BLACK, dark.background);
        assertEquals(Color.BLACK, dark.statusBar);
        assertEquals(Color.BLACK, dark.navigation);

        FeatureFlags.themePresetId = 3; // Arctic Frost (light)
        IgThemePalette light = ThemeSettingsHelper.resolveEffectivePalette();
        assertNotEquals(Color.BLACK, light.background);
    }
}
