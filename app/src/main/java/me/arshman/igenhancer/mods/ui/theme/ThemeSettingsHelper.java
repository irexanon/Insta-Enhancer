package me.arshman.igenhancer.mods.ui.theme;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

/**
 * Pure helpers for resolving the effective palette from a preset id / custom JSON pair.
 * Preset id 0 means "use the custom JSON palette"; any other id looks up a built-in preset.
 */
public final class ThemeSettingsHelper {

    public static final int CUSTOM_PRESET_ID = 0;

    private ThemeSettingsHelper() {}

    public static boolean isCustomMode(int presetId) {
        return presetId == CUSTOM_PRESET_ID;
    }

    public static IgThemePalette resolveEffectivePalette() {
        IgThemePalette palette = resolveEffectivePalette(FeatureFlags.themePresetId, FeatureFlags.themePaletteJson);
        if (FeatureFlags.hushPureBlackAmoled && IgThemeEngine.isAmoledDarkSurfaceColor(palette.background)) {
            palette.background = android.graphics.Color.BLACK;
            palette.statusBar = android.graphics.Color.BLACK;
            palette.navigation = android.graphics.Color.BLACK;
        }
        return palette;
    }

    public static IgThemePalette resolveEffectivePalette(int presetId, String paletteJson) {
        if (presetId > 0) return ThemePresets.getById(presetId).palette.copy();
        return IgThemePalette.fromJson(paletteJson);
    }
}
