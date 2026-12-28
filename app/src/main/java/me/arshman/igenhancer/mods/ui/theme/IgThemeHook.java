package me.arshman.igenhancer.mods.ui.theme;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;

import java.lang.reflect.Field;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.R;
import me.arshman.igenhancer.mods.ui.UIHookManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Custom Theme & Pure Black AMOLED: hooks the standard Android resource/color-resolution APIs
 * (Resources.Theme, Resources, Context, TypedArray), View/Drawable surface setters, and
 * Activity/PhoneWindow lifecycle so either a custom palette or pitch-black AMOLED (#000000) is
 * applied everywhere Instagram resolves or renders a themed surface.
 */
public class IgThemeHook {

    private static volatile boolean installed;
    private static volatile Field typedArrayAttrsField;
    private static volatile Field typedArrayResourcesField;

    public void install(ClassLoader classLoader) {
        if (installed) return;
        try {
            hookResolveAttribute(classLoader);
            hookGetColor(classLoader);
            hookContextGetColor();
            hookTypedArrayGetColor(classLoader);
            hookSurfaceViewsAndDrawables();
            hookActivityLifecycle();
            hookPhoneWindowColors(classLoader);
            installed = true;
            FeatureStatusTracker.setHooked("CustomTheme");
            ModuleLog.line("(InstaEclipse | Theme): hooks installed enabled=" + FeatureFlags.customThemeEnabled
                    + " amoled=" + FeatureFlags.hushPureBlackAmoled);
        } catch (Throwable t) {
            ModuleLog.line("(InstaEclipse | Theme): hook failed", t);
        }
    }

    private void hookResolveAttribute(final ClassLoader cl) {
        XposedHelpers.findAndHookMethod("android.content.res.Resources$Theme", cl, "resolveAttribute",
                int.class, TypedValue.class, boolean.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (IgColorRemapEngine.isBypassing()) return;
                        boolean custom = FeatureFlags.customThemeEnabled;
                        boolean amoled = !custom && FeatureFlags.hushPureBlackAmoled;
                        if (!custom && !amoled) return;
                        int attrId = (Integer) param.args[0];
                        TypedValue out = (TypedValue) param.args[1];
                        if (out == null) return;
                        if (!IgThemeEngine.isInitialized()) {
                            try {
                                Resources res = (Resources) XposedHelpers.getObjectField(param.thisObject, "mResources");
                                if (res != null) IgThemeEngine.ensureInitialized(res, cl);
                            } catch (Throwable ignored) {}
                        }
                        if (custom) {
                            Integer override = IgThemeEngine.colorForAttr(attrId);
                            if (override != null) {
                                IgThemeEngine.applyAttrOverride(attrId, out);
                                param.setResult(true);
                            } else if (IgColorRemapEngine.isReady()) {
                                if ((out.type == TypedValue.TYPE_INT_COLOR_ARGB8 || out.type == TypedValue.TYPE_INT_COLOR_RGB8)) {
                                    int remapped = IgColorRemapEngine.remap(out.data);
                                    if (remapped != out.data) {
                                        out.data = remapped;
                                        param.setResult(true);
                                    }
                                }
                            }
                        } else if (out.type == TypedValue.TYPE_INT_COLOR_ARGB8 || out.type == TypedValue.TYPE_INT_COLOR_RGB8) {
                            int slot = IgThemeEngine.slotForAttr(attrId);
                            if (!IgThemeEngine.isProtectedAmoledSlot(slot)
                                    && IgThemeEngine.isAmoledDarkSurfaceColor(out.data)) {
                                out.data = IgThemeEngine.toAmoledBlack(out.data);
                            }
                        }
                    }
                });
    }

    private void hookGetColor(final ClassLoader cl) {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!FeatureFlags.customThemeEnabled || IgColorRemapEngine.isBypassing()) return;
                int resId = (Integer) param.args[0];
                if (IgThemeEngine.looksLikeDirectColor(resId)) {
                    param.setResult(IgColorRemapEngine.remap(resId));
                    return;
                }
                if (IgThemeEngine.looksLikeResourceId(resId)) {
                    if (!IgThemeEngine.isInitialized()) {
                        Resources res = (Resources) param.thisObject;
                        IgThemeEngine.ensureInitialized(res, cl);
                    }
                    Integer override = IgThemeEngine.colorForResource(resId);
                    if (override != null) param.setResult(override);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (IgColorRemapEngine.isBypassing() || param.getThrowable() != null) return;
                boolean custom = FeatureFlags.customThemeEnabled;
                boolean amoled = !custom && FeatureFlags.hushPureBlackAmoled;
                if (!custom && !amoled) return;
                int resId = (Integer) param.args[0];
                if (custom) {
                    if (!IgColorRemapEngine.isReady()) return;
                    if (!IgThemeEngine.looksLikeDirectColor(resId) && IgThemeEngine.looksLikeResourceId(resId)
                            && IgThemeEngine.colorForResource(resId) == null) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int resolved = (Integer) result;
                            int remapped = IgColorRemapEngine.remap(resolved);
                            if (remapped != resolved) param.setResult(remapped);
                        }
                    }
                } else if (!IgThemeEngine.looksLikeDirectColor(resId) && IgThemeEngine.looksLikeResourceId(resId)) {
                    if (!IgThemeEngine.isInitialized()) {
                        Resources res = (Resources) param.thisObject;
                        IgThemeEngine.ensureInitialized(res, cl);
                    }
                    int slot = IgThemeEngine.slotForResource(resId);
                    if (!IgThemeEngine.isProtectedAmoledSlot(slot)) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int resolved = (Integer) result;
                            if (IgThemeEngine.isAmoledDarkSurfaceColor(resolved)) {
                                param.setResult(IgThemeEngine.toAmoledBlack(resolved));
                            }
                        }
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(Resources.class, "getColor", int.class, Resources.Theme.class, hook);
        } catch (Throwable ignored) {}
        try {
            XposedHelpers.findAndHookMethod(Resources.class, "getColor", int.class, hook);
        } catch (Throwable ignored) {}
    }

    private void hookContextGetColor() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!FeatureFlags.customThemeEnabled || IgColorRemapEngine.isBypassing()) return;
                int resId = (Integer) param.args[0];
                if (IgThemeEngine.looksLikeDirectColor(resId)) {
                    param.setResult(IgColorRemapEngine.remap(resId));
                    return;
                }
                if (IgThemeEngine.looksLikeResourceId(resId)) {
                    if (!IgThemeEngine.isInitialized()) {
                        Context ctx = (Context) param.thisObject;
                        IgThemeEngine.ensureInitialized(ctx);
                    }
                    Integer override = IgThemeEngine.colorForResource(resId);
                    if (override != null) param.setResult(override);
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (IgColorRemapEngine.isBypassing() || param.getThrowable() != null) return;
                boolean custom = FeatureFlags.customThemeEnabled;
                boolean amoled = !custom && FeatureFlags.hushPureBlackAmoled;
                if (!custom && !amoled) return;
                int resId = (Integer) param.args[0];
                if (custom) {
                    if (!IgColorRemapEngine.isReady()) return;
                    if (!IgThemeEngine.looksLikeDirectColor(resId) && IgThemeEngine.looksLikeResourceId(resId)
                            && IgThemeEngine.colorForResource(resId) == null) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int resolved = (Integer) result;
                            int remapped = IgColorRemapEngine.remap(resolved);
                            if (remapped != resolved) param.setResult(remapped);
                        }
                    }
                } else if (!IgThemeEngine.looksLikeDirectColor(resId) && IgThemeEngine.looksLikeResourceId(resId)) {
                    if (!IgThemeEngine.isInitialized()) {
                        Context ctx = (Context) param.thisObject;
                        IgThemeEngine.ensureInitialized(ctx);
                    }
                    int slot = IgThemeEngine.slotForResource(resId);
                    if (!IgThemeEngine.isProtectedAmoledSlot(slot)) {
                        Object result = param.getResult();
                        if (result instanceof Integer) {
                            int resolved = (Integer) result;
                            if (IgThemeEngine.isAmoledDarkSurfaceColor(resolved)) {
                                param.setResult(IgThemeEngine.toAmoledBlack(resolved));
                            }
                        }
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(Context.class, "getColor", int.class, hook);
        } catch (Throwable ignored) {}
    }

    private void hookTypedArrayGetColor(final ClassLoader cl) {
        XposedHelpers.findAndHookMethod(TypedArray.class, "getColor", int.class, int.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (IgColorRemapEngine.isBypassing()) return;
                boolean custom = FeatureFlags.customThemeEnabled;
                boolean amoled = !custom && FeatureFlags.hushPureBlackAmoled;
                if (!custom && !amoled) return;
                try {
                    TypedArray ta = (TypedArray) param.thisObject;
                    int index = (Integer) param.args[0];
                    int[] attrs = typedArrayAttributes(ta);
                    if (attrs == null || index < 0 || index >= attrs.length) return;
                    if (!IgThemeEngine.isInitialized()) {
                        Resources res = typedArrayResources(ta);
                        if (res != null) IgThemeEngine.ensureInitialized(res, cl);
                    }
                    if (custom) {
                        Integer override = IgThemeEngine.colorForAttr(attrs[index]);
                        if (override != null) {
                            param.setResult(override);
                            return;
                        }
                        if (IgColorRemapEngine.isReady()) {
                            Object result = param.getResult();
                            if (result instanceof Integer) {
                                int resolved = (Integer) result;
                                int remapped = IgColorRemapEngine.remap(resolved);
                                if (remapped != resolved) param.setResult(remapped);
                            }
                        }
                    } else {
                        int slot = IgThemeEngine.slotForAttr(attrs[index]);
                        if (!IgThemeEngine.isProtectedAmoledSlot(slot)) {
                            Object result = param.getResult();
                            if (result instanceof Integer) {
                                int resolved = (Integer) result;
                                if (IgThemeEngine.isAmoledDarkSurfaceColor(resolved)) {
                                    param.setResult(IgThemeEngine.toAmoledBlack(resolved));
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private void hookSurfaceViewsAndDrawables() {
        XC_MethodHook viewBgColorHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!IgThemeEngine.isAmoledActive() || IgColorRemapEngine.isModuleUiTarget(param.thisObject)) return;
                int color = (Integer) param.args[0];
                if (IgThemeEngine.isAmoledDarkSurfaceColor(color)) {
                    param.args[0] = IgThemeEngine.toAmoledBlack(color);
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(View.class, "setBackgroundColor", int.class, viewBgColorHook);
        } catch (Throwable ignored) {}

        XC_MethodHook viewBgTintHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!IgThemeEngine.isAmoledActive() || IgColorRemapEngine.isModuleUiTarget(param.thisObject)) return;
                if (param.args[0] instanceof ColorStateList) {
                    ColorStateList csl = (ColorStateList) param.args[0];
                    if (!csl.isStateful() && IgThemeEngine.isAmoledDarkSurfaceColor(csl.getDefaultColor())) {
                        param.args[0] = ColorStateList.valueOf(IgThemeEngine.toAmoledBlack(csl.getDefaultColor()));
                    }
                }
            }
        };
        try {
            XposedHelpers.findAndHookMethod(View.class, "setBackgroundTintList", ColorStateList.class, viewBgTintHook);
        } catch (Throwable ignored) {}

        XC_MethodHook colorDrawableHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!IgThemeEngine.isAmoledActive()) return;
                int color = (Integer) param.args[0];
                if (IgThemeEngine.isAmoledDarkSurfaceColor(color)) {
                    param.args[0] = IgThemeEngine.toAmoledBlack(color);
                }
            }
        };
        try {
            XposedHelpers.findAndHookConstructor(ColorDrawable.class, int.class, colorDrawableHook);
            XposedHelpers.findAndHookMethod(ColorDrawable.class, "setColor", int.class, colorDrawableHook);
        } catch (Throwable ignored) {}

        try {
            XposedHelpers.findAndHookMethod(GradientDrawable.class, "setColor", int.class, colorDrawableHook);
            XposedHelpers.findAndHookMethod(GradientDrawable.class, "setColor", ColorStateList.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!IgThemeEngine.isAmoledActive()) return;
                    if (param.args[0] instanceof ColorStateList) {
                        ColorStateList csl = (ColorStateList) param.args[0];
                        if (!csl.isStateful() && IgThemeEngine.isAmoledDarkSurfaceColor(csl.getDefaultColor())) {
                            param.args[0] = ColorStateList.valueOf(IgThemeEngine.toAmoledBlack(csl.getDefaultColor()));
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private void hookActivityLifecycle() {
        XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!IgThemeEngine.isActive() && !IgThemeEngine.isAmoledActive()) return;
                Activity activity = (Activity) param.thisObject;
                IgThemeEngine.ensureInitialized(activity);
                if (IgThemeEngine.isActive()) IgColorRemapEngine.ensureBuilt(activity);
                applyWindowColors(activity);
            }
        });
        XposedHelpers.findAndHookMethod(Activity.class, "onCreate", Bundle.class, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!IgThemeEngine.isActive() && !IgThemeEngine.isAmoledActive()) return;
                Activity activity = (Activity) param.thisObject;
                IgThemeEngine.ensureInitialized(activity);
                if (IgThemeEngine.isActive()) IgColorRemapEngine.ensureBuilt(activity);
                applyWindowColors(activity);
            }
        });
    }

    private void hookPhoneWindowColors(ClassLoader cl) {
        XC_MethodHook statusHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (IgThemeEngine.isActive()) {
                    param.args[0] = IgThemeEngine.getActivePalette().statusBar;
                } else if (IgThemeEngine.isAmoledActive()) {
                    int color = (Integer) param.args[0];
                    if (IgThemeEngine.isAmoledBarColor(color)) {
                        param.args[0] = Color.BLACK;
                    }
                }
            }
        };
        XC_MethodHook navHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (IgThemeEngine.isActive()) {
                    param.args[0] = IgThemeEngine.getActivePalette().navigation;
                } else if (IgThemeEngine.isAmoledActive()) {
                    int color = (Integer) param.args[0];
                    if (IgThemeEngine.isAmoledBarColor(color)) {
                        param.args[0] = Color.BLACK;
                    }
                }
            }
        };
        if (!tryHookPhoneWindow(cl, statusHook, navHook)) tryHookPhoneWindow(null, statusHook, navHook);
    }

    private boolean tryHookPhoneWindow(ClassLoader cl, XC_MethodHook statusHook, XC_MethodHook navHook) {
        try {
            XposedHelpers.findAndHookMethod("com.android.internal.policy.PhoneWindow", cl, "setStatusBarColor", int.class, statusHook);
            XposedHelpers.findAndHookMethod("com.android.internal.policy.PhoneWindow", cl, "setNavigationBarColor", int.class, navHook);
            ModuleLog.line("(InstaEclipse | Theme): PhoneWindow color hooks installed");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Called after a settings sync so a theme change is visible immediately, rather than
     * waiting for the user to navigate away and back (which is the only other time the
     * Activity onResume/onCreate hooks would naturally re-run).
     */
    public static void refreshCurrentActivity() {
        if (!FeatureFlags.customThemeEnabled && !FeatureFlags.hushPureBlackAmoled) return;
        forceRefreshCurrentActivity();
    }

    /**
     * Refreshes and recreates the current foreground Activity regardless of whether custom theme /
     * AMOLED is turning ON or OFF, so toggling either switch takes effect immediately.
     */
    public static void forceRefreshCurrentActivity() {
        Activity activity = UIHookManager.getCurrentActivity();
        if (activity == null || activity.isFinishing()) return;
        IgThemeEngine.ensureInitialized(activity);
        if (FeatureFlags.customThemeEnabled) {
            IgColorRemapEngine.ensureBuilt(activity);
        }
        applyWindowColors(activity);
        Window window = activity.getWindow();
        if (window != null && window.getDecorView() != null) {
            window.getDecorView().post(activity::recreate);
        }
    }

    public static boolean isActivityDarkTheme(Activity activity) {
        if (activity == null) return false;
        try {
            int nightMode = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if (nightMode == Configuration.UI_MODE_NIGHT_YES) return true;
            int bgAttr = activity.getResources().getIdentifier("igds_color_primary_background", "attr", activity.getPackageName());
            if (bgAttr != 0) {
                TypedValue tv = new TypedValue();
                final boolean[] dark = {false};
                IgColorRemapEngine.withBypass(() -> {
                    if (activity.getTheme().resolveAttribute(bgAttr, tv, true)
                            && (tv.type == TypedValue.TYPE_INT_COLOR_ARGB8 || tv.type == TypedValue.TYPE_INT_COLOR_RGB8)) {
                        dark[0] = tv.data == Color.BLACK || IgThemeEngine.isAmoledDarkSurfaceColor(tv.data);
                    }
                });
                return dark[0];
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static void applyWindowColors(Activity activity) {
        if (activity == null) return;
        if (IgThemeEngine.isActive()) {
            try {
                IgThemePalette palette = IgThemeEngine.getActivePalette();
                Window window = activity.getWindow();
                if (window == null) return;
                window.setStatusBarColor(palette.statusBar);
                window.setNavigationBarColor(palette.navigation);
                View decor = window.getDecorView();
                if (decor != null) decor.setBackgroundColor(palette.background);
                if (Build.VERSION.SDK_INT >= 29) {
                    window.setStatusBarContrastEnforced(false);
                    window.setNavigationBarContrastEnforced(false);
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController controller = window.getInsetsController();
                    if (controller != null) {
                        boolean lightBg = Color.red(palette.background) + Color.green(palette.background) + Color.blue(palette.background) > 382;
                        controller.setSystemBarsAppearance(lightBg ? WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS : 0,
                                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                    }
                    return;
                }
                applyLegacySystemUiVisibility(window, palette.background);
            } catch (Throwable ignored) {}
        } else if (IgThemeEngine.isAmoledActive() && isActivityDarkTheme(activity)) {
            try {
                Window window = activity.getWindow();
                if (window == null) return;
                window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
                View decor = window.getDecorView();
                if (decor != null) {
                    Drawable bg = decor.getBackground();
                    if (bg == null || (bg instanceof ColorDrawable && IgThemeEngine.isAmoledDarkSurfaceColor(((ColorDrawable) bg).getColor()))) {
                        decor.setBackgroundColor(Color.BLACK);
                    }
                }
                if (IgThemeEngine.isAmoledBarColor(window.getStatusBarColor())) {
                    window.setStatusBarColor(Color.BLACK);
                }
                if (IgThemeEngine.isAmoledBarColor(window.getNavigationBarColor())) {
                    window.setNavigationBarColor(Color.BLACK);
                }
                if (Build.VERSION.SDK_INT >= 29) {
                    window.setStatusBarContrastEnforced(false);
                    window.setNavigationBarContrastEnforced(false);
                }
            } catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyLegacySystemUiVisibility(Window window, int backgroundColor) {
        int flags = window.getDecorView().getSystemUiVisibility();
        boolean lightBg = Color.red(backgroundColor) + Color.green(backgroundColor) + Color.blue(backgroundColor) > 382;
        if (lightBg) {
            flags = flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        } else {
            flags = flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    private static int[] typedArrayAttributes(TypedArray ta) {
        try {
            Field field = typedArrayAttrsField;
            if (field == null) {
                field = TypedArray.class.getDeclaredField("mAttributes");
                field.setAccessible(true);
                typedArrayAttrsField = field;
            }
            return (int[]) field.get(ta);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Resources typedArrayResources(TypedArray ta) {
        try {
            Field field = typedArrayResourcesField;
            if (field == null) {
                field = TypedArray.class.getDeclaredField("mResources");
                field.setAccessible(true);
                typedArrayResourcesField = field;
            }
            return (Resources) field.get(ta);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
