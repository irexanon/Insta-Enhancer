package me.arshman.igenhancer.mods.media;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.widget.Toast;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.result.ClassData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.R;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.i18n.I18n;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Save a received Instant (#184). "Instants" is internally `quicksnap`, and its viewer is Jetpack
 * Compose (so no button can be injected). An Instant item is the model carrying a
 * {@code com.instagram.feed.media.Media} field; the module's existing downloader understands that
 * Media directly.
 *
 * Verified against IG v457:
 *  - Viewer current-item cache: dynamically discovers QuickSnapMediaViewerScreenKt lambdas via
 *    DexKit (e.g. $30$1$1$21$1 on v457, $16$1$8$1 on v447) AND hooks QuickSnapConsumptionViewModel
 *    methods taking the item model so currentMedia stays accurate across version bumps.
 *  - Long-press callback: PointerTouchKt$handleTapAndLongPressWithRelease$2$1$1$1 stores
 *    onLongPress in a kotlin.jvm.functions.Function0 field (A0A on v457; Function1 on older builds).
 *    We locate that callback field by type and wrap it dynamically with Proxy.newProxyInstance.
 */
public class InstantSaveHook {

    private static final String VIEWER_LAMBDA_PREFIX =
            "com.instagram.quicksnap.viewer.compose.QuickSnapMediaViewerScreenKt$QuickSnapMediaViewerScreen$";
    private static final String[] VIEWER_LAMBDA_FALLBACKS = {
            "com.instagram.quicksnap.viewer.compose.QuickSnapMediaViewerScreenKt$QuickSnapMediaViewerScreen$30$1$1$21$1", // IG v457
            "com.instagram.quicksnap.viewer.compose.QuickSnapMediaViewerScreenKt$QuickSnapMediaViewerScreen$16$1$8$1"     // legacy IG
    };
    private static final String CONSUMPTION_VM_CLASS =
            "com.instagram.quicksnap.viewer.viewmodel.QuickSnapConsumptionViewModel";
    private static final String LONGPRESS_LAMBDA =
            "com.instagram.quicksnap.viewer.compose.PointerTouchKt$handleTapAndLongPressWithRelease$2$1$1$1";

    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    // The current on-screen Instant's Media (com.instagram.feed.media.Media), cached at bind time.
    private static volatile Object currentMedia;

    public void install(ClassLoader cl) {
        install(null, cl);
    }

    public void install(DexKitBridge bridge, ClassLoader cl) {
        cacheCurrentInstant(bridge, cl);
        wrapLongPress(cl);
    }

    /** Hook the viewer coroutine ctor(s) and QuickSnapConsumptionViewModel to cache current Instant Media. */
    private void cacheCurrentInstant(DexKitBridge bridge, ClassLoader cl) {
        XC_MethodHook captureHook = new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!FeatureFlags.saveInstants) return;
                try {
                    Object media = findInstantMedia(p.args);
                    if (media != null) currentMedia = media;
                } catch (Throwable ignored) {}
            }
        };

        int hooked = 0;
        List<String> viewerClasses = new ArrayList<>();
        if (bridge != null) {
            try {
                for (ClassData cd : bridge.findClass(FindClass.create().matcher(
                        ClassMatcher.create().className(VIEWER_LAMBDA_PREFIX, StringMatchType.StartsWith)))) {
                    viewerClasses.add(cd.getName());
                }
            } catch (Throwable ignored) {}
        }
        for (String fb : VIEWER_LAMBDA_FALLBACKS) {
            if (!viewerClasses.contains(fb)) viewerClasses.add(fb);
        }

        for (String clsName : viewerClasses) {
            try {
                Class<?> lambda = XposedHelpers.findClassIfExists(clsName, cl);
                if (lambda == null) continue;
                for (java.lang.reflect.Constructor<?> c : lambda.getDeclaredConstructors()) {
                    // Only hook viewer lambdas that receive UserSession or >= 6 args (item + state)
                    boolean interesting = c.getParameterCount() >= 6;
                    if (!interesting) {
                        for (Class<?> pt : c.getParameterTypes()) {
                            if ("com.instagram.common.session.UserSession".equals(pt.getName())) {
                                interesting = true;
                                break;
                            }
                        }
                    }
                    if (!interesting) continue;
                    String sig = lambda.getName() + ".<init>:" + c.getParameterCount() + ":instant_cache";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(c, captureHook);
                    hooked++;
                }
            } catch (Throwable ignored) {}
        }

        // Also hook QuickSnapConsumptionViewModel methods that take a QuickSnap item (e.g. A00/A0B/A0L/A0M on v457)
        try {
            Class<?> vmCls = XposedHelpers.findClassIfExists(CONSUMPTION_VM_CLASS, cl);
            if (vmCls != null) {
                for (Method m : vmCls.getDeclaredMethods()) {
                    if (m.isSynthetic() || m.isBridge()) continue;
                    int pc = m.getParameterCount();
                    if (pc < 1 || pc > 4) continue;
                    boolean hasCandidateObj = false;
                    for (Class<?> pt : m.getParameterTypes()) {
                        if (pt != vmCls && !pt.isPrimitive() && !pt.getName().startsWith("java.")
                                && !pt.getName().startsWith("android.") && !pt.getName().startsWith("kotlin.")) {
                            hasCandidateObj = true;
                            break;
                        }
                    }
                    if (!hasCandidateObj) continue;
                    String sig = vmCls.getName() + "." + m.getName() + ":" + pc + ":instant_vm_cache";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    try {
                        XposedBridge.hookMethod(m, captureHook);
                        hooked++;
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}

        ModuleLog.line("(IE|InstantSave) ✅ viewer cache hooked (" + hooked + " target(s))");
    }

    /**
     * Finds the current Instant's Media among the args by FIELD TYPE, not by the obfuscated
     * field letter — the arg is the Instant item (or Media itself), and its Media lives in the
     * field whose type is com.instagram.feed.media.Media. Survives field-letter/arg-order drift.
     */
    private static Object findInstantMedia(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a == null) continue;
            String cn = a.getClass().getName();
            if ("com.instagram.feed.media.Media".equals(cn)) return a;
            if (cn.startsWith("java.") || cn.startsWith("android") || cn.startsWith("kotlin")) continue;
            for (Field f : a.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                if (!"com.instagram.feed.media.Media".equals(f.getType().getName())) continue;
                try {
                    f.setAccessible(true);
                    Object media = f.get(a);
                    if (media != null) return media;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    // Debounce so both preloaded viewer instances (and any duplicate invoke) don't double-save.
    private static volatile long lastSaveMs = 0;

    /**
     * Hook the viewer pointer handler and wrap its onLongPress callback.
     * Verified in IG v457 DEX: PointerTouchKt$handleTapAndLongPressWithRelease$2$1$1$1 stores
     * onLongPress in field A0A of type kotlin.jvm.functions.Function0 (invoked once per long-press),
     * while A0B/A0C are Function1 (tap/press state callbacks). On older builds, A0A was Function1.
     * Locating the Function0 field dynamically (with Function1 fallback) handles both cleanly.
     */
    private void wrapLongPress(ClassLoader cl) {
        try {
            final Class<?> function0 = XposedHelpers.findClassIfExists("kotlin.jvm.functions.Function0", cl);
            final Class<?> function1 = XposedHelpers.findClassIfExists("kotlin.jvm.functions.Function1", cl);
            Class<?> handler = XposedHelpers.findClass(LONGPRESS_LAMBDA, cl);
            int hooked = 0;
            for (java.lang.reflect.Constructor<?> c : handler.getDeclaredConstructors()) {
                String sig = handler.getName() + ".<init>:" + c.getParameterCount() + ":instant_longpress";
                if (!HOOKED_SIGS.add(sig)) continue;
                XposedBridge.hookMethod(c, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam p) {
                        try {
                            Field targetField = null;
                            Class<?> targetIface = null;
                            // Prefer the Function0 callback field (verified IG v457: A0A = onLongPress)
                            if (function0 != null) {
                                for (Field f : p.thisObject.getClass().getDeclaredFields()) {
                                    if (!Modifier.isStatic(f.getModifiers()) && f.getType() == function0) {
                                        targetField = f;
                                        targetIface = function0;
                                        break;
                                    }
                                }
                            }
                            // Legacy IG fallback: A0A as Function1
                            if (targetField == null && function1 != null) {
                                try {
                                    Field a0a = p.thisObject.getClass().getDeclaredField("A0A");
                                    if (a0a.getType() == function1) {
                                        targetField = a0a;
                                        targetIface = function1;
                                    }
                                } catch (Throwable ignored) {}
                            }
                            if (targetField == null || targetIface == null) return;
                            targetField.setAccessible(true);
                            final Object orig = targetField.get(p.thisObject);
                            if (orig == null || !targetIface.isInstance(orig)) return;
                            if (Proxy.isProxyClass(orig.getClass())) return; // already wrapped
                            Object wrapper = Proxy.newProxyInstance(cl, new Class[]{targetIface}, (proxy, method, a) -> {
                                if ("invoke".equals(method.getName()) && FeatureFlags.saveInstants) {
                                    long now = android.os.SystemClock.uptimeMillis();
                                    if (now - lastSaveMs > 1000) { lastSaveMs = now; saveCurrent(); }
                                }
                                return a != null ? method.invoke(orig, a) : method.invoke(orig);
                            });
                            targetField.set(p.thisObject, wrapper);
                        } catch (Throwable ignored) {}
                    }
                });
                hooked++;
            }
            if (hooked > 0) FeatureStatusTracker.setHooked("SaveInstants");
            ModuleLog.line("(IE|InstantSave) ✅ long-press hooked (" + hooked + " ctor(s))");
        } catch (Throwable t) {
            ModuleLog.line("(IE|InstantSave) ⚠️ long-press: " + t.getMessage());
        }
    }

    /** Saves the cached current Instant's media via the module's downloader. */
    private static void saveCurrent() {
        final Object media = currentMedia;
        final Context ctx = AndroidAppHelper.currentApplication();
        if (ctx == null) return;
        if (media == null) {
            FeedVideoDownloadHook.mainHandler.post(() ->
                    Toast.makeText(ctx, I18n.t(ctx, R.string.ig_instant_save_none), Toast.LENGTH_SHORT).show());
            return;
        }
        FeedVideoDownloadHook.executor.submit(() -> {
            try {
                List<String> urls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, media);
                if (urls == null || urls.isEmpty()) {
                    FeedVideoDownloadHook.mainHandler.post(() ->
                            Toast.makeText(ctx, I18n.t(ctx, R.string.ig_instant_save_none), Toast.LENGTH_SHORT).show());
                    return;
                }
                String url = urls.get(0);
                boolean isVid = FeedVideoDownloadHook.isVideoUrl(url);
                String username = FeedVideoDownloadHook.extractUsernameFromMediaObject(media);
                if (username == null) username = "instant";
                String mediaId = "0";
                try {
                    Object id = media.getClass().getMethod("getId").invoke(media);
                    if (id instanceof String s && !s.isEmpty()) mediaId = s;
                } catch (Throwable ignored) {}
                String fn = FeedVideoDownloadHook.buildFilename(username, "instant", mediaId, isVid);
                final String fUser = username;
                FeedVideoDownloadHook.mainHandler.post(() ->
                        Toast.makeText(ctx, I18n.t(ctx, R.string.ig_instant_saving), Toast.LENGTH_SHORT).show());
                boolean delegated = FeedVideoDownloadHook.downloadAndSave(ctx, url, fn, isVid, fUser);
                if (!delegated) {
                    FeedVideoDownloadHook.mainHandler.post(() ->
                            Toast.makeText(ctx, I18n.t(ctx, R.string.ig_instant_saved), Toast.LENGTH_SHORT).show());
                }
            } catch (Throwable e) {
                ModuleLog.line("(IE|InstantSave) ❌ save failed: " + e);
            }
        });
    }
}
