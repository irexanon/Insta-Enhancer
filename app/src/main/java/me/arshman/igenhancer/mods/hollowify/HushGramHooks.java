package me.arshman.igenhancer.mods.hollowify;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native LSPosed / Xposed port of the HushGram Suite + IG v457 MobileConfig overrides
 * from Hollowify v1.0.4-ig-v457. Strictly flag-gated: installs zero hooks when all flags are OFF.
 */
public class HushGramHooks {

    private static final String PREF_HUSH = "ie_hushgram_state_v1";
    private static final String KEY_SEEN_REELS = "seen_reel_ids";
    private static final String KEY_STORY_VIEWERS_PREFIX = "story_viewers_";
    private static final long CONFIG_MASK_56 = 0x00FF_FFFF_FFFF_FFFFL;

    // Exact IG v457 MobileConfig flag specifiers
    private static final Set<Long> REEL_SEEKBAR_BOOL_FALSE_FLAGS = new HashSet<>(Arrays.asList(
            0x8108b1001031dcL, // ORGANIC_LAZY
            0x8108b1001431dfL, // UNIVERSAL_PASS_THROUGH
            0x8108b1001131ddL  // ATTACHED_PASS_THROUGH
    ));
    private static final long REEL_SEEKBAR_ORGANIC_MIN_SECONDS_FLAG = 0x8208b100291340L;

    private static final Set<Long> FEED_2X_AND_ZOOM_BOOL_TRUE_FLAGS = new HashSet<>(Arrays.asList(
            0x810e7300025129L, 0x810e730004512bL, 0x810e730005512cL,
            0x810e730003512aL, 0x810e7300015128L, 0x810e7300005127L,
            0x20810e730006512dL, 0x810e730006512dL,
            0x8105b700011aa5L, 0x208105b700021aa6L, 0x8105b700021aa6L
    ));

    private static final long STORY_LOOP_FLAG = 0x810f4a00015588L;

    private static final Set<Long> HIDE_META_AI_BOOL_FALSE_FLAGS = new HashSet<>(Arrays.asList(
            0x8103d0001b0fe1L, 0x8103d200060febL, 0x8103d5001b0fe8L, 0x8103d700060ff2L,
            0x8103d9001b1007L, 0x8103db00061011L, 0x8103e4001b1031L, 0x8103e60006103bL,
            0x8103fe001b105eL, 0x81040000061068L, 0x81061f00111db1L, 0x81062600111dbbL,
            0x81062e00111dfbL, 0x81063c00111e3bL, 0x81066200111e66L, 0x810776001628c5L, 0x8115ab00017750L,
            0x8115d5000176efL, 0x8115fa00017601L, 0x811616000174d6L, 0x81166400017394L
    ));

    private static final Set<Long> LOCAL_INSTAGRAM_PLUS_RAW_TRUE_FLAGS = new HashSet<>(Arrays.asList(
            0x81171100007b80L, // DM Custom Typing gate (LX/0Oxr;.A00)
            0x81115700006222L, // DM Custom Typing renderer (LX/046f;.A03)
            0x81115700016223L, // DM Custom Typing renderer 2 (LX/046f;.A03)
            0x8111fa00006501L, // DM Customize Chat entrypoint (LX/0HKk; / LX/07Op;)
            0x8111fa00016502L, // DM Customize Chat entrypoint 2
            0x81137500026cc3L, // DM Chat Fonts enabled (LX/01B4;.A01 returns font name when true)
            0x81137500036cc4L, // DM Chat Fonts downloadable preloader (LX/08iX;.A06)
            0x81137500016cc2L, // DM Chat Fonts NUX/gate (LX/0foq;)
            0x8111c500026405L, // DM Peek gate (LX/02UF;.Hnb / LX/0QEL;.A00)
            0x8111c600016408L, // Custom App Icon picker
            0x8111c60004640aL, // Custom App Icon header/recovery
            0x8111c60006640cL, // Custom App Icon picker v2
            0x810d08000049ffL, // Custom App Icon enabled gate (LX/0DKk;.A00)
            0x8113a500026d74L, // Custom Bio Font action bar gate (LX/0Vq6;.Ai0)
            0x8113a5000b6d7cL, // Custom Bio Font action bar gate 2
            0x81135f00016be2L, // Story Premium Fonts gate (LX/02O5;)
            0x81135f00026be3L, // Story Premium Fonts gate 2
            0x81163c00007930L, // Story 2x Playback gate (LX/0PHQ;)
            0x81163c000f7939L, // Story 2x Playback gate 2
            36326210619330818L, // aura custom app icon picker (legacy)
            36332189214008995L, // custom app icon header entry (legacy)
            36332184918976160L  // DM peek long-press gate (legacy)
    ));

    private static final Set<Long> LOCAL_INSTAGRAM_PLUS_RAW_FALSE_FLAGS = new HashSet<>(Arrays.asList(
            0x8113dc00226e5dL, // Try Plus upsell fallback gate (LX/07wA;.A00 / A02)
            0x8113dc00166e55L, // Try Plus upsell stale-read fallback (LX/07wA;.A02)
            0x8113dc00006e41L  // Upsell entrypoint cache prefetch (LX/07wA;.A01)
    ));

    private static final Set<Long> REEL_DOWNLOAD_BOOL_TRUE_FLAGS = new HashSet<>(Arrays.asList(
            0x81030600020b8eL, // ClipsDownloadUtil eligible (IG v457)
            0x81030600080b91L, // ClipsDownloadUtil viewer enabled (IG v457)
            36313978552585585L // legacy IG 437-450 eligible
    ));

    private static final Set<Long> REEL_DOWNLOAD_BOOL_FALSE_FLAGS = new HashSet<>(Arrays.asList(
            0x81030600060b90L, // ClipsOrganicMediaItemViewMoreOptionsController restricted gate (IG v457)
            36313978552847731L // legacy IG 437-450 restricted gate
    ));

    private static final Set<Long> RESTORE_OLD_CONTEXT_MENU_FALSE_FLAGS = new HashSet<>(Arrays.asList(
            // Verified IG v457 SimplifiedMediaOverflowBottomSheet (config 0x0ea9) flags
            // from LX/01c5;.FMB (Posts), LX/03r1; (Post sheet), and LX/0BgQ; (Reels)
            0x810ea9000151d5L,
            0x810ea9000251d6L,
            0x810ea9000451d8L,
            0x810ea9000651daL,
            0x810ea9000f51e0L,
            0x810ea9001151e2L,
            // Legacy IG 437-450 simplified post/reel context menu flags
            36318715901388696L, 36318715902437276L, 36318715902568350L, 36318715902633887L,
            36315417367090355L, 36315417367483575L, 36315417367614648L,
            36318514038253429L, 36318514038777720L,
            36319428867403105L, 36319712335244821L, 36326584281682353L,
            36328821959514430L, 36328821959579967L, 36328821959842115L,
            36328821960431946L, 36328821960497483L, 36328821960563020L
    ));

    private static final Map<Field, Object> AMOLED_ORIGINAL_FIELDS = new ConcurrentHashMap<>();

    private static volatile Handler sMainHandler;
    private static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMainHandler = h;
        }
        return h;
    }
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();
    private static final Set<String> LOGGED_LOCAL_IG_PLUS_EVENTS = ConcurrentHashMap.newKeySet();
    private static final Set<String> SEEN_REEL_IDS = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final Map<String, Set<String>> CACHED_STORY_VIEWERS = new ConcurrentHashMap<>();
    private static final Map<String, String> INBOX_PREVIEW_SNIPPETS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> CONFIRM_BYPASS = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final AtomicBoolean CONFIRM_DIALOG_OPEN = new AtomicBoolean(false);
    private static volatile long sLastConfirmDismissMs = 0L;
    private static volatile Class<?> sFollowButtonBaseClass = null;
    private static final AtomicBoolean RUNTIME_INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean MC_BOOL_DONE = new AtomicBoolean(false);
    private static final AtomicBoolean MC_LONG_DONE = new AtomicBoolean(false);

    private static volatile WeakReference<Activity> sForegroundActivity = new WeakReference<>(null);
    private static volatile SharedPreferences sPrefs = null;
    private static volatile String sLastVoiceAudioUrl = null;
    private static volatile Class<?> sMediaClassRef = null;
    private static volatile Method sMediaIdGetter = null;

    public static boolean needsAnyHook() {
        return FeatureFlags.hushHidePlusUpsells
                || FeatureFlags.hushChatPreview
                || FeatureFlags.hushShowFollowsYou
                || FeatureFlags.hushVoiceDownload
                || FeatureFlags.hushCommentMediaSave
                || FeatureFlags.hushVideoSeekbarsAndControls
                || FeatureFlags.hushBackgroundPlay
                || FeatureFlags.hushConfirmActions
                || FeatureFlags.hushCallBlocker
                || FeatureFlags.hushPureBlackAmoled
                || FeatureFlags.hushHideSeenReels
                || FeatureFlags.hushKeepStoryViewers
                || FeatureFlags.hushLoopStories
                || FeatureFlags.hushStripPhotoExifLocation
                || FeatureFlags.localInstagramPlus
                || FeatureFlags.restoreOldPostReelContextMenu
                || FeatureFlags.removeMetaAI
                || FeatureFlags.enableReelDownload;
    }

    private static boolean needsMobileConfigHook() {
        return FeatureFlags.hushVideoSeekbarsAndControls
                || FeatureFlags.hushLoopStories
                || FeatureFlags.removeMetaAI
                || FeatureFlags.localInstagramPlus
                || FeatureFlags.restoreOldPostReelContextMenu
                || FeatureFlags.hushHidePlusUpsells
                || FeatureFlags.enableReelDownload;
    }

    public void install(Context context, DexKitBridge bridge, ClassLoader classLoader) {
        if (!needsAnyHook()) return;

        Context appCtx = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        if (appCtx != null && sPrefs == null) {
            sPrefs = appCtx.getSharedPreferences(PREF_HUSH, Context.MODE_PRIVATE);
            loadPersistedSeenReels();
        }

        if (RUNTIME_INSTALLED.compareAndSet(false, true)) {
            installActivityTracker();
        }

        if (FeatureFlags.hushPureBlackAmoled) {
            installPureBlackAmoledHooks(classLoader);
        }
        if (FeatureFlags.hushStripPhotoExifLocation) {
            installStripExifRuntimeHooks();
            installStripExifDexHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushVoiceDownload) {
            installVoiceMediaPlayerCaptureHook();
        }
        if (FeatureFlags.hushVoiceDownload || FeatureFlags.hushCommentMediaSave
                || FeatureFlags.hushChatPreview || FeatureFlags.hushHidePlusUpsells) {
            installViewRuntimeHelpers();
        }
        if (needsMobileConfigHook()) {
            installMobileConfigOverrides(bridge, classLoader);
        }
        if (FeatureFlags.localInstagramPlus) {
            installLocalInstagramPlusRuntimeHooks(classLoader);
            installLocalInstagramPlusHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushBackgroundPlay) {
            installBackgroundPlayHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushCallBlocker || FeatureFlags.hushConfirmActions) {
            installCallAndConfirmActionHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushHideSeenReels) {
            installHideSeenReelsHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushKeepStoryViewers) {
            installKeepStoryViewersHooks(bridge, classLoader);
        }
        if (FeatureFlags.hushLoopStories) {
            installLoopStoriesDexHook(bridge, classLoader);
        }
        if (FeatureFlags.hushShowFollowsYou) {
            installFollowsYouBadgeHooks(bridge, classLoader);
        }
    }

    // ── Activity Lifecycle Tracker ──────────────────────────────────────────

    private void installActivityTracker() {
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Activity act = (Activity) param.thisObject;
                    sForegroundActivity = new WeakReference<>(act);
                    if (FeatureFlags.hushPureBlackAmoled) {
                        applyPureBlackToWindow(act);
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    // ── 1. Unified MobileConfig Boolean & Long Overrides ────────────────────

    public static Boolean resolveBoolOverride(long specifier) {
        long masked = specifier & CONFIG_MASK_56;
        if (FeatureFlags.hushVideoSeekbarsAndControls) {
            if (REEL_SEEKBAR_BOOL_FALSE_FLAGS.contains(specifier) || REEL_SEEKBAR_BOOL_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
            if (FEED_2X_AND_ZOOM_BOOL_TRUE_FLAGS.contains(specifier) || FEED_2X_AND_ZOOM_BOOL_TRUE_FLAGS.contains(masked)) {
                return Boolean.TRUE;
            }
        }
        if (FeatureFlags.hushLoopStories) {
            if (specifier == STORY_LOOP_FLAG || masked == STORY_LOOP_FLAG) {
                return Boolean.TRUE;
            }
        }
        if (FeatureFlags.removeMetaAI) {
            if (HIDE_META_AI_BOOL_FALSE_FLAGS.contains(specifier) || HIDE_META_AI_BOOL_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
        }
        if (FeatureFlags.localInstagramPlus) {
            if (LOCAL_INSTAGRAM_PLUS_RAW_FALSE_FLAGS.contains(specifier) || LOCAL_INSTAGRAM_PLUS_RAW_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
            if (LOCAL_INSTAGRAM_PLUS_RAW_TRUE_FLAGS.contains(specifier) || LOCAL_INSTAGRAM_PLUS_RAW_TRUE_FLAGS.contains(masked)) {
                return Boolean.TRUE;
            }
        }
        if (FeatureFlags.hushHidePlusUpsells) {
            if (LOCAL_INSTAGRAM_PLUS_RAW_FALSE_FLAGS.contains(specifier) || LOCAL_INSTAGRAM_PLUS_RAW_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
        }
        if (FeatureFlags.enableReelDownload) {
            if (REEL_DOWNLOAD_BOOL_FALSE_FLAGS.contains(specifier) || REEL_DOWNLOAD_BOOL_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
            if (REEL_DOWNLOAD_BOOL_TRUE_FLAGS.contains(specifier) || REEL_DOWNLOAD_BOOL_TRUE_FLAGS.contains(masked)) {
                return Boolean.TRUE;
            }
        }
        if (FeatureFlags.restoreOldPostReelContextMenu) {
            if (RESTORE_OLD_CONTEXT_MENU_FALSE_FLAGS.contains(specifier) || RESTORE_OLD_CONTEXT_MENU_FALSE_FLAGS.contains(masked)) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    private static Long resolveLongOverride(long specifier) {
        if (!FeatureFlags.hushVideoSeekbarsAndControls) return null;
        long masked = specifier & CONFIG_MASK_56;
        if (specifier == REEL_SEEKBAR_ORGANIC_MIN_SECONDS_FLAG || masked == REEL_SEEKBAR_ORGANIC_MIN_SECONDS_FLAG) {
            return 0L;
        }
        return null;
    }

    private void installMobileConfigOverrides(DexKitBridge bridge, ClassLoader classLoader) {
        boolean needBool = !MC_BOOL_DONE.get();
        boolean needLong = FeatureFlags.hushVideoSeekbarsAndControls && !MC_LONG_DONE.get();
        if (!needBool && !needLong) return;

        XC_MethodHook boolHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null) return;
                for (Object arg : param.args) {
                    if (arg instanceof Long) {
                        long spec = (Long) arg;
                        Boolean ov = resolveBoolOverride(spec);
                        if (ov != null) {
                            if (FeatureFlags.localInstagramPlus
                                    && (LOCAL_INSTAGRAM_PLUS_RAW_TRUE_FLAGS.contains(spec)
                                    || LOCAL_INSTAGRAM_PLUS_RAW_TRUE_FLAGS.contains(spec & CONFIG_MASK_56))
                                    && LOGGED_LOCAL_IG_PLUS_EVENTS.size() < 40
                                    && LOGGED_LOCAL_IG_PLUS_EVENTS.add("mc:" + spec)) {
                                ModuleLog.line("(HushGram | LocalIG+): ⚡ MC hit 0x" + Long.toHexString(spec) + " -> " + ov);
                            }
                            param.setResult(ov);
                        }
                        return;
                    }
                }
            }
        };

        XC_MethodHook longHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (param.args == null) return;
                for (Object arg : param.args) {
                    if (arg instanceof Long) {
                        Long ov = resolveLongOverride((Long) arg);
                        if (ov != null) {
                            param.setResult(ov);
                        }
                        return;
                    }
                }
            }
        };

        try {
            int boolCount = 0;
            int longCount = 0;

            if (DexKitCache.isCacheValid()) {
                if (needBool) {
                    List<Method> cachedBool = DexKitCache.loadMethods("HushGram_mc_bool_v2", classLoader);
                    if (cachedBool != null && !cachedBool.isEmpty()) {
                        for (Method m : cachedBool) {
                            String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterTypes().length + ":mc_bool";
                            if (HOOKED_SIGS.add(sig)) {
                                XposedBridge.hookMethod(m, boolHook);
                            }
                            boolCount++;
                        }
                        MC_BOOL_DONE.set(true);
                        needBool = false;
                    }
                }
                if (needLong) {
                    List<Method> cachedLong = DexKitCache.loadMethods("HushGram_mc_long_v2", classLoader);
                    if (cachedLong != null && !cachedLong.isEmpty()) {
                        for (Method m : cachedLong) {
                            String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterTypes().length + ":mc_long";
                            if (HOOKED_SIGS.add(sig)) {
                                XposedBridge.hookMethod(m, longHook);
                            }
                            longCount++;
                        }
                        MC_LONG_DONE.set(true);
                        needLong = false;
                    }
                }
                if (!needBool && !needLong) {
                    ModuleLog.line("(HushGram | MobileConfig): ✅ cached bool=" + boolCount + ", long=" + longCount);
                    return;
                }
            }

            if (bridge == null) return;

            Class<?> mcUnsafeIface = XposedHelpers.findClassIfExists(
                    "com.facebook.mobileconfig.factory.MobileConfigUnsafeContext", classLoader);

            // Fast BFS over MobileConfig hierarchy + com.facebook.mobileconfig.* implementations
            Set<String> visited = new LinkedHashSet<>();
            java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
            for (String root : Arrays.asList(
                    "com.facebook.mobileconfig.factory.MobileConfigUnsafeContext",
                    "com.facebook.mobileconfig.factory.MobileConfigContext",
                    "X.0A4")) {
                if (visited.add(root)) queue.add(root);
            }
            try {
                for (ClassData cd : bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create().className("com.facebook.mobileconfig.", StringMatchType.StartsWith)))) {
                    String cn = cd.getName();
                    if (cn != null && visited.add(cn)) {
                        queue.add(cn);
                    }
                }
            } catch (Throwable ignored) {}

            int maxVisited = 128;
            while (!queue.isEmpty() && visited.size() < maxVisited) {
                String parent = queue.poll();
                try {
                    for (ClassData cd : bridge.findClass(FindClass.create()
                            .matcher(ClassMatcher.create().addInterface(parent)))) {
                        String cn = cd.getName();
                        if (cn != null && visited.add(cn)) {
                            queue.add(cn);
                        }
                    }
                } catch (Throwable ignored) {}
                try {
                    for (ClassData cd : bridge.findClass(FindClass.create()
                            .matcher(ClassMatcher.create().superClass(parent)))) {
                        String cn = cd.getName();
                        if (cn != null && visited.add(cn)) {
                            queue.add(cn);
                        }
                    }
                } catch (Throwable ignored) {}
            }

            // Collect ALL non-interface classes in the MobileConfigUnsafeContext hierarchy —
            // INCLUDING abstract superclasses (e.g. MobileConfigContextBase / X.07e), because
            // Meta declares the concrete non-abstract B7g(long)/C1z(long) methods there!
            Set<Class<?>> targetMcClasses = new LinkedHashSet<>();
            for (String cn : visited) {
                try {
                    Class<?> cls = Class.forName(cn, false, classLoader);
                    if (cls.isInterface()) continue;
                    if (mcUnsafeIface != null && !mcUnsafeIface.isAssignableFrom(cls)) continue;
                    for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                        if (!cur.isInterface()) {
                            targetMcClasses.add(cur);
                        }
                    }
                } catch (Throwable ignored) {}
            }

            List<Method> toCacheBool = new ArrayList<>();
            List<Method> toCacheLong = new ArrayList<>();

            for (Class<?> cls : targetMcClasses) {
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isAbstract(m.getModifiers()) || Modifier.isNative(m.getModifiers())) continue;
                    Class<?> rt = m.getReturnType();
                    if (rt != boolean.class && rt != long.class) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 0 || pts.length > 3) continue;
                    boolean hasLongParam = false;
                    for (Class<?> pt : pts) {
                        if (pt == long.class) { hasLongParam = true; break; }
                    }
                    if (!hasLongParam) continue;

                    if (needBool && rt == boolean.class) {
                        String sig = cls.getName() + "." + m.getName() + ":" + pts.length + ":mc_bool";
                        m.setAccessible(true);
                        if (HOOKED_SIGS.add(sig)) {
                            XposedBridge.hookMethod(m, boolHook);
                        }
                        toCacheBool.add(m);
                        boolCount++;
                    } else if (needLong && rt == long.class) {
                        String sig = cls.getName() + "." + m.getName() + ":" + pts.length + ":mc_long";
                        m.setAccessible(true);
                        if (HOOKED_SIGS.add(sig)) {
                            XposedBridge.hookMethod(m, longHook);
                        }
                        toCacheLong.add(m);
                        longCount++;
                    }
                }
            }

            if (needBool) {
                if (!toCacheBool.isEmpty()) DexKitCache.saveMethods("HushGram_mc_bool_v2", toCacheBool);
                MC_BOOL_DONE.set(true);
            }
            if (needLong) {
                if (!toCacheLong.isEmpty()) DexKitCache.saveMethods("HushGram_mc_long_v2", toCacheLong);
                MC_LONG_DONE.set(true);
            }

            ModuleLog.line("(HushGram | MobileConfig): ✅ classes=" + targetMcClasses.size()
                    + ", bool=" + boolCount + ", long=" + longCount);
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | MobileConfig): ⚠️ " + t.getMessage());
        }
    }

    private static final String[] LOCAL_IG_PLUS_NEGATIVE_TERMS = {
            "upsell", "nux", "seen", "shown", "tooltip", "banner", "prompt",
            "dismiss", "impression", "dialog", "bottom_sheet", "bottomsheet",
            "education", "onboarding", "ftux", "opt_out", "optout", "disable",
            "block", "restrict", "ineligible", "kill_switch", "killswitch",
            "hide_", "should_hide", "paywall", "purchase", "billing", "checkout",
            "promo", "monetization", "paid_partnership", "branded_content", "boost",
            "analytics", "telemetry", "track", "logger",
            "_locked", "is_locked", "islocked", "require_plus", "requires_plus",
            "requiresplus", "requireplus", "requires_aura", "requiresaura",
            "requires_ig_plus", "requiresigplus", "requireigplus",
            "requires_instagram_plus", "requiresinstagramplus", "requireinstagramplus",
            "try_plus", "tryplus",
            "is_paid", "is_premium_only", "plus_only"
    };

    public static boolean isLocalIgPlusBenefitPrefKey(String key) {
        if (key == null || key.isEmpty()) return false;
        String k = key.toLowerCase(Locale.US);
        for (String bad : LOCAL_IG_PLUS_NEGATIVE_TERMS) {
            if (k.contains(bad)) return false;
        }
        if (k.startsWith("has_custom_app_icon_benefit_") || k.startsWith("has_custom_typing_benefit_")) {
            return true;
        }
        if ((k.startsWith("has_") || k.startsWith("is_")) && k.contains("_benefit")) {
            return k.endsWith("_benefit")
                    || k.contains("_benefit_")
                    || k.contains("aura")
                    || k.contains("ig_plus")
                    || k.contains("instagram_plus")
                    || k.contains("app_icon")
                    || k.contains("story_extend")
                    || k.contains("story_spotlight")
                    || k.contains("super_heart")
                    || k.contains("super_react")
                    || k.contains("profile_pin")
                    || k.contains("bio_font")
                    || k.contains("story_preview")
                    || k.contains("dm_peek")
                    || k.contains("custom_typing")
                    || k.contains("typing_indicator")
                    || k.contains("chat_theme")
                    || k.contains("message_effect")
                    || k.contains("dm_effect")
                    || k.contains("custom_emoji")
                    || k.contains("sticker")
                    || k.contains("badge")
                    || k.contains("note_");
        }
        return k.startsWith("is_instagram_plus_")
                || k.startsWith("has_instagram_plus_")
                || k.startsWith("is_ig_plus_")
                || k.startsWith("has_ig_plus_")
                || k.startsWith("has_aura_")
                || k.startsWith("is_aura_")
                || (k.startsWith("aura_") && k.endsWith("_enabled"))
                || k.equals("ig_plus_enabled")
                || k.equals("instagram_plus_enabled");
    }

    private static boolean isLocalIgPlusDiagnosticPrefKey(String key) {
        if (key == null || key.isEmpty()) return false;
        String k = key.toLowerCase(Locale.US);
        return k.contains("aura")
                || k.contains("ig_plus")
                || k.contains("igplus")
                || k.contains("instagram_plus")
                || k.contains("_benefit")
                || k.contains("custom_typing")
                || k.contains("typing_indicator")
                || k.contains("try_plus")
                || k.contains("dm_peek")
                || k.contains("custom_app_icon");
    }

    public static boolean isSafeIgPlusClassAndMethodName(String className, String methodName) {
        String c = className != null ? className.toLowerCase(Locale.US) : "";
        String m = methodName != null ? methodName.toLowerCase(Locale.US) : "";
        if (c.startsWith("android.") || c.startsWith("androidx.") || c.startsWith("java.")
                || c.startsWith("kotlin.") || c.startsWith("kotlinx.") || c.startsWith("dalvik.")
                || c.startsWith("com.google.") || c.startsWith("com.facebook.mobileconfig.")
                || c.startsWith("com.facebook.analytics.") || c.startsWith("com.facebook.common.")) {
            return false;
        }
        for (String bad : LOCAL_IG_PLUS_NEGATIVE_TERMS) {
            if (c.contains(bad) || m.contains(bad)) return false;
        }
        if (m.equals("equals") || m.equals("hashcode") || m.equals("tostring")
                || m.equals("compareto") || m.equals("isempty")
                || m.equals("onclick") || m.equals("ontouch") || m.equals("onlongclick")) {
            return false;
        }
        return !m.startsWith("log") && !m.contains("logger") && !m.contains("logevent")
                && !m.contains("logexposure") && !m.contains("click") && !m.contains("dispatch")
                && !m.contains("bind") && !m.contains("render");
    }

    private static void logLocalIgPlusProbe(String dedupeKey, String message) {
        if (!FeatureFlags.localInstagramPlus) return;
        if (LOGGED_LOCAL_IG_PLUS_EVENTS.size() < 70 && LOGGED_LOCAL_IG_PLUS_EVENTS.add("probe:" + dedupeKey)) {
            ModuleLog.line("(HushGram | LocalIG+ | Probe): " + message);
        }
    }

    private void hookSharedPreferencesClassForLocalIgPlus(Class<?> spCls, String label) {
        if (spCls == null) return;
        String base = spCls.getName();
        if (HOOKED_SIGS.add(base + ".getBoolean:local_ig_plus")) {
            XposedHelpers.findAndHookMethod(spCls, "getBoolean", String.class, boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && isLocalIgPlusBenefitPrefKey(key)) {
                        if (LOGGED_LOCAL_IG_PLUS_EVENTS.size() < 70
                                && LOGGED_LOCAL_IG_PLUS_EVENTS.add("pref:" + key)) {
                            ModuleLog.line("(HushGram | LocalIG+): ✅ " + label + " hit -> " + key + " = true");
                        }
                        param.setResult(Boolean.TRUE);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && !isLocalIgPlusBenefitPrefKey(key)
                            && isLocalIgPlusDiagnosticPrefKey(key)) {
                        logLocalIgPlusProbe("pref_b:" + label + ":" + key,
                                label + ".getBoolean(" + key + ") -> " + param.getResult());
                    }
                }
            });
        }
        if (HOOKED_SIGS.add(base + ".contains:local_ig_plus")) {
            XposedHelpers.findAndHookMethod(spCls, "contains", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && isLocalIgPlusBenefitPrefKey(key)) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            });
        }
        if (HOOKED_SIGS.add(base + ".getString:local_ig_plus_probe")) {
            XposedHelpers.findAndHookMethod(spCls, "getString", String.class, String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && isLocalIgPlusDiagnosticPrefKey(key)) {
                        logLocalIgPlusProbe("pref_s:" + label + ":" + key,
                                label + ".getString(" + key + ") -> " + param.getResult());
                    }
                }
            });
        }
        if (HOOKED_SIGS.add(base + ".getStringSet:local_ig_plus_probe")) {
            XposedHelpers.findAndHookMethod(spCls, "getStringSet", String.class, Set.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && isLocalIgPlusDiagnosticPrefKey(key)) {
                        logLocalIgPlusProbe("pref_ss:" + label + ":" + key,
                                label + ".getStringSet(" + key + ") -> " + param.getResult());
                    }
                }
            });
        }
        if (HOOKED_SIGS.add(base + ".getInt:local_ig_plus_probe")) {
            XposedHelpers.findAndHookMethod(spCls, "getInt", String.class, int.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                    if (param.args[0] instanceof String key && isLocalIgPlusDiagnosticPrefKey(key)) {
                        logLocalIgPlusProbe("pref_i:" + label + ":" + key,
                                label + ".getInt(" + key + ") -> " + param.getResult());
                    }
                }
            });
        }
    }

    private void installLocalInstagramPlusRuntimeHooks(ClassLoader classLoader) {
        int hooked = 0;
        // 1. Intercept SharedPreferencesImpl & UserPreferences benefit keys + probe Aura/IG+ reads
        try {
            Class<?> spImpl = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl", classLoader);
            if (spImpl != null) {
                hookSharedPreferencesClassForLocalIgPlus(spImpl, "SharedPrefs");
                hooked++;
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ SharedPrefs hook failed: " + t.getMessage());
        }
        try {
            Class<?> userPrefs = XposedHelpers.findClassIfExists("com.instagram.preferences.user.UserPreferences", classLoader);
            if (userPrefs != null) {
                hookSharedPreferencesClassForLocalIgPlus(userPrefs, "UserPrefs");
                hooked++;
            }
        } catch (Throwable ignored) {}

        // 2. Inspect com.instagram.user.model.User Instagram+/Aura getters
        try {
            Class<?> userCls = XposedHelpers.findClassIfExists("com.instagram.user.model.User", classLoader);
            if (userCls != null) {
                for (Method m : userCls.getDeclaredMethods()) {
                    String lowName = m.getName().toLowerCase(Locale.US);
                    boolean relatedName = lowName.contains("instagramplus")
                            || lowName.contains("igplus")
                            || lowName.contains("aurabenefit")
                            || lowName.contains("aurasub")
                            || lowName.contains("plusbenefit")
                            || lowName.contains("plussub")
                            || lowName.contains("aura");
                    if (!relatedName) continue;
                    logLocalIgPlusProbe("user:" + m.getName() + ":" + m.getParameterTypes().length,
                            "User." + m.getName() + "(" + m.getParameterTypes().length + ") -> " + m.getReturnType().getSimpleName());
                    if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
                    if (m.getParameterTypes().length != 0) continue;
                    Class<?> rt = m.getReturnType();
                    if (rt != boolean.class && rt != Boolean.class) continue;
                    if (!isSafeIgPlusClassAndMethodName(userCls.getName(), m.getName())) continue;
                    String sig = userCls.getName() + "." + m.getName() + ":0:local_ig_plus";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.localInstagramPlus) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
                    hooked++;
                    ModuleLog.line("(HushGram | LocalIG+): ✅ Hooked [User] " + userCls.getName() + "." + m.getName());
                }
            }
        } catch (Throwable ignored) {}

        if (hooked > 0) {
            FeatureStatusTracker.setHooked("LocalInstagramPlus");
        }
    }

    private void installLocalInstagramPlusHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            final int maxHooks = 64;
            int hooked = 0;
            XC_MethodHook forceTrue = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (FeatureFlags.localInstagramPlus) {
                        param.setResult(Boolean.TRUE);
                    }
                }
            };

            // Tier -1 (Bytecode-Verified Core Pipeline for IG v457+):
            // 1) Master Benefit Enum (LX/07tt;), 2) Master Sync Gate (LX/013b;.A00(Enum, UserSession):Z),
            // 3) SUBSBenefitDataProvider (LX/07ua;), 4) Master Try Plus Upsell Gate (LX/07wA;),
            // 5) Custom App Icon Lock Enum (LX/0XwK;), 6) DM Custom Typing Gate (LX/0Oxr;.A00).
            int coreHooked = installVerifiedIgPlusCoreHooks(bridge, classLoader, forceTrue);
            hooked += coreHooked;

            // When the verified core pipeline succeeded, skip slow speculative Tier 1-4 brute-force scans
            // so cold start stays instant and no unrelated methods are accidentally hooked.
            if (coreHooked >= 4) {
                FeatureStatusTracker.setHooked("LocalInstagramPlus");
                ModuleLog.line("(HushGram | LocalIG+): ✅ Core pipeline active (" + coreHooked + " hook(s))");
                return;
            }

            // Tier 0: Hook any IG SharedPreferences wrapper classes (IgSharedPreferences / UserPreferences)
            try {
                List<ClassData> spClasses = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create().className("IgSharedPreferences", StringMatchType.Contains, true)));
                for (ClassData cd : spClasses) {
                    try {
                        Class<?> cls = Class.forName(cd.getName(), false, classLoader);
                        if (cls.isInterface() || Modifier.isAbstract(cls.getModifiers())) continue;
                        hookSharedPreferencesClassForLocalIgPlus(cls, cls.getSimpleName());
                        logLocalIgPlusProbe("igsp:" + cls.getName(), "Hooked IgSharedPrefs impl: " + cls.getName());
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}

            // Tier 1 & Tier 2: Case-insensitive substring discovery across Instagram+/Aura/DM anchors
            String[] positiveSubstringAnchors = {
                    "has_custom_app_icon_benefit",
                    "instagram_plus",
                    "ig_plus",
                    "aura_benefit",
                    "aura_custom",
                    "custom_typing"
            };
            Set<String> inspectedAnchorClasses = new HashSet<>();
            for (String anchor : positiveSubstringAnchors) {
                if (hooked >= maxHooks) break;
                List<MethodData> hits = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .addUsingString(anchor, StringMatchType.Contains, true)));
                int scanned = 0;
                int probed = 0;
                for (MethodData md : hits) {
                    if (hooked >= maxHooks || scanned++ >= 24) break;
                    if (probed < 4) {
                        logLocalIgPlusProbe("t1:" + anchor + ":" + md.getClassName() + "." + md.getName() + ":" + md.getParamCount(),
                                "[" + anchor + "] " + describeMethodForProbe(md));
                        probed++;
                    }
                    String retName = md.getReturnTypeName();
                    boolean returnsBool = "boolean".equals(retName) || "java.lang.Boolean".equals(retName);
                    if (returnsBool && !hasNegativeUsingStrings(md)
                            && isSafeIgPlusClassAndMethodName(md.getClassName(), md.getName())) {
                        if (tryHookLocalIgPlusMethod(md, classLoader, forceTrue, "T1:" + anchor, false)) {
                            hooked++;
                        }
                    }

                    if (!isSafeIgPlusClassAndMethodName(md.getClassName(), md.getName())) continue;
                    hooked += inspectCalleeAndCallerGates(bridge, md, classLoader, forceTrue,
                            inspectedAnchorClasses, maxHooks - hooked, "T2:" + anchor);
                }
            }

            // Probe-only anchors for "try_plus" / "try plus" (never blindly force the UI method true;
            // instead log exact method + invokes so we can verify DM Try Plus gates bit-by-bit)
            for (String probeAnchor : new String[]{"try_plus", "try plus"}) {
                List<MethodData> hits = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .addUsingString(probeAnchor, StringMatchType.Contains, true)));
                int probed = 0;
                for (MethodData md : hits) {
                    if (probed >= 5) break;
                    logLocalIgPlusProbe("tryplus:" + md.getClassName() + "." + md.getName() + ":" + md.getParamCount(),
                            "[" + probeAnchor + "] " + describeMethodForProbe(md));
                    probed++;
                    try {
                        for (MethodData inv : md.getInvokes()) {
                            String ir = inv.getReturnTypeName();
                            if (!"boolean".equals(ir) && !"java.lang.Boolean".equals(ir)) continue;
                            if (hooked < maxHooks
                                    && isReadablePositiveGateName(inv.getName())
                                    && isSafeIgPlusClassAndMethodName(inv.getClassName(), inv.getName())) {
                                if (tryHookLocalIgPlusMethod(inv, classLoader, forceTrue, "T2:tryPlusPos", true)) {
                                    hooked++;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            // Tier 3: Package/Class-name discovery for Instagram+ / Aura / CustomAppIcon helpers + caller traversal
            String[] classTokens = {
                    "igplus", "instagramplus", "aurabenefit", "auraentitlement",
                    "com.instagram.aura.", "com.instagram.igplus.", "com.instagram.appicon.",
                    "com.instagram.launchericon.", "customappicon", "appiconswitcher"
            };
            Set<String> inspectedClasses = new HashSet<>();
            int callerWalkMethods = 0;
            for (String token : classTokens) {
                if (hooked >= maxHooks) break;
                try {
                    List<ClassData> matchedClasses = bridge.findClass(FindClass.create()
                            .matcher(ClassMatcher.create().className(token, StringMatchType.Contains, true)));
                    for (ClassData cd : matchedClasses) {
                        if (hooked >= maxHooks) break;
                        String cn = cd.getName();
                        if (cn == null || !inspectedClasses.add(cn)) continue;
                        if (cn.startsWith("android.") || cn.startsWith("androidx.") || cn.startsWith("java.")) continue;

                        List<MethodData> allClsMethods = bridge.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create().declaredClass(cn)));
                        int loggedClsMethods = 0;
                        boolean isInnerModelClass = cn.contains("$");
                        for (MethodData md : allClsMethods) {
                            if (hooked >= maxHooks) break;
                            String mn = md.getName();
                            if ("<init>".equals(mn) || "<clinit>".equals(mn)) continue;
                            if (loggedClsMethods < 3) {
                                logLocalIgPlusProbe("t3:" + cn + "." + mn + ":" + md.getParamCount(),
                                        "[T3] " + describeMethodForProbe(md));
                                loggedClsMethods++;
                            }

                            // Walk callers of com.instagram.aura.* / igplus methods to locate DM controllers
                            if (callerWalkMethods < 16) {
                                callerWalkMethods++;
                                try {
                                    int cLogged = 0;
                                    for (MethodData caller : md.getCallers()) {
                                        if (hooked >= maxHooks || cLogged >= 3) break;
                                        logLocalIgPlusProbe("t3c:" + caller.getClassName() + "." + caller.getName() + ":" + caller.getParamCount(),
                                                "[Caller of " + cd.getSimpleName() + "." + mn + "] " + describeMethodForProbe(caller));
                                        cLogged++;
                                        for (MethodData sibInv : caller.getInvokes()) {
                                            if (hooked >= maxHooks) break;
                                            if (isLikelyMobileConfigOrPrefsGate(sibInv)) {
                                                if (tryHookLocalIgPlusMethod(sibInv, classLoader, forceTrue, "T3:callerGate", true)) {
                                                    hooked++;
                                                }
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }

                            if (!isSafeIgPlusClassAndMethodName(cn, mn)) continue;
                            String rt = md.getReturnTypeName();
                            if (!"boolean".equals(rt) && !"java.lang.Boolean".equals(rt)) continue;

                            boolean readablePositive = isReadablePositiveGateName(mn);
                            // Never blindly force obfuscated 0-arg model/sealed class methods (e.g. TypingIndicatorType$Sticker.A00)
                            boolean allowedObfuscatedGate = !isInnerModelClass
                                    && isLikelyMobileConfigOrPrefsGate(md)
                                    && (md.getParamCount() >= 1 || invokesConfigOrPrefs(md));
                            if (!readablePositive && !allowedObfuscatedGate) {
                                continue;
                            }
                            if (tryHookLocalIgPlusMethod(md, classLoader, forceTrue, "T3:class", true)) {
                                hooked++;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }

            // Tier 4: Known IG v457 MobileConfig specifier fallbacks (excluding upsell-only flags)
            long[] rawIds = {
                    0x81171100007b80L,
                    0x8111c500026405L,
                    0x810d08000049ffL,
                    36326210619330818L,
                    36332189214008995L,
                    36332184918976160L
            };
            for (long id : rawIds) {
                if (hooked >= maxHooks) break;
                for (Class<?> retCls : new Class<?>[]{boolean.class, Boolean.class}) {
                    if (hooked >= maxHooks) break;
                    List<MethodData> hits = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .returnType(retCls)
                                    .usingNumbers(id)));
                    for (MethodData md : hits) {
                        if (hooked >= maxHooks) break;
                        if (tryHookLocalIgPlusMethod(md, classLoader, forceTrue, "T4:id", false)) {
                            hooked++;
                        }
                    }
                }
            }

            FeatureStatusTracker.setHooked("LocalInstagramPlus");
            ModuleLog.line("(HushGram | LocalIG+): ✅ Total hooked " + hooked + " benefit/feature gate(s)");
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ " + t.getMessage());
        }
    }

    /**
     * Bytecode-verified core pipeline for Instagram+ / Aura entitlements (IG v457+):
     * hooks the master benefit enum, synchronous benefit gate (BenefitEnum, UserSession) -> Z,
     * SUBSBenefitDataProvider repository, master "Try Plus" upsell gate, Custom App Icon
     * IG_PLUS_LOCKED -> IG_PLUS_AVAILABLE remapper, and DM Custom Typing gate.
     *
     * Safety invariants:
     *  - Never initializes IG classes (Class.forName(..., false, cl)) during Application.attach().
     *  - Resolves enum constants lazily on first runtime hook invocation (after Application.onCreate()).
     *  - Never mutates raw Set fields on SUBSBenefitDataProvider (which also holds CopyOnWriteArraySet listeners).
     *  - Caches resolved classes/methods in DexKitCache so subsequent cold starts take <5ms.
     */
    private int installVerifiedIgPlusCoreHooks(DexKitBridge bridge, ClassLoader classLoader, XC_MethodHook forceTrue) {
        int hooked = 0;
        final Class<?>[] benefitEnumClsRef = new Class<?>[1];
        final Set<Object> lazyBenefitEnums = Collections.synchronizedSet(new LinkedHashSet<>());
        final Set<String> lazyBenefitCodes = Collections.synchronizedSet(new LinkedHashSet<>());
        final AtomicBoolean benefitEnumsPopulated = new AtomicBoolean(false);

        final Runnable ensureBenefitEnumsLoaded = () -> {
            if (benefitEnumsPopulated.get()) return;
            Class<?> enumCls = benefitEnumClsRef[0];
            if (enumCls == null) return;
            synchronized (benefitEnumsPopulated) {
                if (benefitEnumsPopulated.get()) return;
                try {
                    Object[] constants = enumCls.getEnumConstants();
                    if (constants == null || constants.length == 0) return;
                    Field strField = null;
                    for (Field f : enumCls.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                            f.setAccessible(true);
                            strField = f;
                            break;
                        }
                    }
                    for (Object c : constants) {
                        lazyBenefitEnums.add(c);
                        if (c instanceof Enum<?> e) lazyBenefitCodes.add(e.name());
                        if (strField != null) {
                            Object code = strField.get(c);
                            if (code instanceof String s && !s.isEmpty()) lazyBenefitCodes.add(s);
                        }
                    }
                    benefitEnumsPopulated.set(true);
                } catch (Throwable ignored) {}
            }
        };

        XC_MethodHook forceFalse = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (FeatureFlags.localInstagramPlus || FeatureFlags.hushHidePlusUpsells) {
                    param.setResult(Boolean.FALSE);
                }
            }
        };

        boolean cacheValid = DexKitCache.isCacheValid();

        // 1. Master Benefit Enums (GraphQL enum + client enum with CHAT_FONTS, DIRECT_MESSAGE_PEEK, CUSTOM_APP_ICON)
        final List<Class<?>> discoveredBenefitEnums = new ArrayList<>();
        final List<String> benefitEnumClassNames = new ArrayList<>();
        try {
            String cachedEnums = cacheValid ? DexKitCache.loadString("HushGram_igplus_enums_v2") : null;
            if (cachedEnums != null && !cachedEnums.isEmpty()) {
                for (String s : cachedEnums.split(",")) {
                    if (!s.trim().isEmpty()) benefitEnumClassNames.add(s.trim());
                }
            }
            if (benefitEnumClassNames.isEmpty() && bridge != null) {
                List<ClassData> enumClasses = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .superClass("java.lang.Enum")
                                .usingStrings("CHAT_FONTS", "DIRECT_MESSAGE_PEEK", "CUSTOM_APP_ICON")));
                for (ClassData cd : enumClasses) {
                    if (cd.getName() != null && !benefitEnumClassNames.contains(cd.getName())) {
                        benefitEnumClassNames.add(cd.getName());
                    }
                }
                if (!benefitEnumClassNames.isEmpty()) {
                    DexKitCache.saveString("HushGram_igplus_enums_v2", String.join(",", benefitEnumClassNames));
                }
            }
            for (String enumName : benefitEnumClassNames) {
                try {
                    final Class<?> enumCls = Class.forName(enumName, false, classLoader);
                    if (!enumCls.isEnum()) continue;
                    discoveredBenefitEnums.add(enumCls);
                    if (benefitEnumClsRef[0] == null) benefitEnumClsRef[0] = enumCls;

                    // Hook static (Set) -> Set resolver (e.g. LX/07tt;.A00) returning constants of THIS enum
                    for (Method m : enumCls.getDeclaredMethods()) {
                        if (!Modifier.isStatic(m.getModifiers())) continue;
                        Class<?>[] pts = m.getParameterTypes();
                        if (pts.length == 1 && Set.class.isAssignableFrom(pts[0])
                                && Set.class.isAssignableFrom(m.getReturnType())) {
                            String sig = enumCls.getName() + "." + m.getName() + ":set_resolver:igplus_core";
                            if (HOOKED_SIGS.add(sig)) {
                                m.setAccessible(true);
                                XposedBridge.hookMethod(m, new XC_MethodHook() {
                                    @Override
                                    protected void beforeHookedMethod(MethodHookParam param) {
                                        if (!FeatureFlags.localInstagramPlus) return;
                                        Object[] constants = enumCls.getEnumConstants();
                                        if (constants != null && constants.length > 0) {
                                            Set<Object> all = new LinkedHashSet<>();
                                            Collections.addAll(all, constants);
                                            param.setResult(all);
                                        }
                                    }
                                });
                                hooked++;
                                ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:Enum] " + enumCls.getName() + "." + m.getName());
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ [Core:Enum] " + t.getMessage());
        }

        // 2. Master Synchronous Benefit Gate: static (BenefitEnum, UserSession) -> boolean (e.g. LX/013b;.A00)
        if (!benefitEnumClassNames.isEmpty()) {
            try {
                List<Method> masterGates = null;
                if (cacheValid) {
                    masterGates = DexKitCache.loadMethods("HushGram_igplus_master_gates_v2", classLoader);
                }
                if ((masterGates == null || masterGates.isEmpty()) && bridge != null) {
                    masterGates = new ArrayList<>();
                    Set<String> seenGateSigs = new HashSet<>();
                    for (String enumName : benefitEnumClassNames) {
                        List<MethodData> gates = new ArrayList<>();
                        gates.addAll(bridge.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .returnType("boolean")
                                        .paramTypes(enumName, "com.instagram.common.session.UserSession"))));
                        gates.addAll(bridge.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .returnType("boolean")
                                        .paramTypes("com.instagram.common.session.UserSession", enumName))));
                        for (MethodData md : gates) {
                            try {
                                Method m = md.getMethodInstance(classLoader);
                                if (Modifier.isAbstract(m.getModifiers())) continue;
                                if (!isSafeIgPlusClassAndMethodName(m.getDeclaringClass().getName(), m.getName())) continue;
                                String key = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterTypes().length;
                                if (seenGateSigs.add(key)) {
                                    masterGates.add(m);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                    if (!masterGates.isEmpty()) {
                        DexKitCache.saveMethods("HushGram_igplus_master_gates_v2", masterGates);
                    }
                }
                if (masterGates != null) {
                    for (Method m : masterGates) {
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":2:igplus_master_gate";
                        if (!HOOKED_SIGS.add(sig)) { hooked++; continue; }
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, forceTrue);
                        hooked++;
                        ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:MasterGate] "
                                + m.getDeclaringClass().getName() + "." + m.getName() + " -> true");
                    }
                }
            } catch (Throwable t) {
                ModuleLog.line("(HushGram | LocalIG+): ⚠️ [Core:MasterGate] " + t.getMessage());
            }
        }

        // 3. Master Benefit Repository: SUBSBenefitDataProvider (e.g. LX/07ua;)
        try {
            String subsClassName = cacheValid ? DexKitCache.loadString("HushGram_igplus_subs") : null;
            if (subsClassName == null && bridge != null) {
                List<ClassData> providers = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .usingStrings("SUBSBenefitDataProvider", "subs_active_benefits")));
                for (ClassData cd : providers) {
                    try {
                        Class<?> c = Class.forName(cd.getName(), false, classLoader);
                        if (!c.isInterface() && !Modifier.isAbstract(c.getModifiers())) {
                            subsClassName = cd.getName();
                            DexKitCache.saveString("HushGram_igplus_subs", subsClassName);
                            break;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            if (subsClassName != null) {
                Class<?> cls = Class.forName(subsClassName, false, classLoader);
                for (Method m : cls.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    Class<?> rt = m.getReturnType();
                    String baseSig = cls.getName() + "." + m.getName() + ":" + pts.length + ":igplus_subs";
                    if (pts.length == 1 && pts[0] == String.class && rt == boolean.class) {
                        // A0R(String)Z: hasBenefit(benefitId)
                        if (HOOKED_SIGS.add(baseSig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, forceTrue);
                            hooked++;
                            ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:SUBS] " + cls.getName() + "." + m.getName() + "(String)->true");
                        }
                    } else if (pts.length == 0 && rt == boolean.class && Modifier.isPublic(m.getModifiers())) {
                        // A0Q()Z: hasActiveSubscription()
                        if (HOOKED_SIGS.add(baseSig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, forceTrue);
                            hooked++;
                            ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:SUBS] " + cls.getName() + "." + m.getName() + "()->true");
                        }
                    } else if (pts.length == 0 && rt == String.class && Modifier.isPublic(m.getModifiers())) {
                        // A0G()String: active tier id (fallback "MP4B")
                        if (HOOKED_SIGS.add(baseSig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.localInstagramPlus) return;
                                    Object r = param.getResult();
                                    if (!(r instanceof String s) || s.isEmpty()) {
                                        param.setResult("MP4B");
                                    }
                                }
                            });
                            hooked++;
                        }
                    } else if (pts.length == 0 && Set.class.isAssignableFrom(rt) && Modifier.isPublic(m.getModifiers())) {
                        // A0H()Set: getActiveBenefits()
                        if (HOOKED_SIGS.add(baseSig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.localInstagramPlus) return;
                                    ensureBenefitEnumsLoaded.run();
                                    if (!lazyBenefitCodes.isEmpty()) {
                                        param.setResult(new LinkedHashSet<>(lazyBenefitCodes));
                                    }
                                }
                            });
                            hooked++;
                            ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:SUBS] " + cls.getName() + "." + m.getName() + "()->Set");
                        }
                    } else if (rt == void.class && ((pts.length == 1 && List.class.isAssignableFrom(pts[0]))
                            || (pts.length == 2 && List.class.isAssignableFrom(pts[0]) && pts[1] == String.class))) {
                        // A0A(List<String>)V / A0P(List<String>, String)V: prevent server sync from wiping active benefits
                        if (HOOKED_SIGS.add(baseSig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                                    Object arg0 = param.args[0];
                                    if (!(arg0 instanceof List<?> incoming)) return;
                                    if (!incoming.isEmpty() && !(incoming.get(0) instanceof String)) return;
                                    ensureBenefitEnumsLoaded.run();
                                    if (!lazyBenefitCodes.isEmpty()) {
                                        param.args[0] = new ArrayList<>(lazyBenefitCodes);
                                    }
                                    if (param.args.length == 2 && (param.args[1] == null || String.valueOf(param.args[1]).isEmpty())) {
                                        param.args[1] = "MP4B";
                                    }
                                }
                            });
                            hooked++;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ [Core:SUBS] " + t.getMessage());
        }

        // 4. Master "Try Plus" Upsell Entrypoint Gate (e.g. LX/07wA;.A02 + A00 + A01)
        try {
            List<Method> upsellMethods = cacheValid
                    ? DexKitCache.loadMethods("HushGram_igplus_upsell_gates", classLoader) : null;
            if ((upsellMethods == null || upsellMethods.isEmpty()) && bridge != null) {
                upsellMethods = new ArrayList<>();
                List<MethodData> upsellGates = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .returnType("boolean")
                                .usingStrings("eligibility_decision", "triggered_disk_load", "allow_disk_load")));
                for (MethodData md : upsellGates) {
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        if (!upsellMethods.contains(m)) upsellMethods.add(m);
                    } catch (Throwable ignored) {}
                }
                if (!upsellMethods.isEmpty()) {
                    DexKitCache.saveMethods("HushGram_igplus_upsell_gates", upsellMethods);
                }
            }
            if (upsellMethods != null) {
                for (Method m : upsellMethods) {
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":igplus_upsell_false";
                    if (!HOOKED_SIGS.add(sig)) { hooked++; continue; }
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, forceFalse);
                    hooked++;
                    ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:UpsellGate] "
                            + m.getDeclaringClass().getName() + "." + m.getName() + " -> false");
                }
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ [Core:UpsellGate] " + t.getMessage());
        }

        // 5. Custom App Icon GraphQL Lock Enum Remapper (LX/0XwK;: IG_PLUS_LOCKED -> IG_PLUS_AVAILABLE)
        try {
            String iconEnumClassName = cacheValid ? DexKitCache.loadString("HushGram_igplus_icon_enum") : null;
            if (iconEnumClassName == null && bridge != null) {
                List<ClassData> iconStatusEnums = bridge.findClass(FindClass.create()
                        .matcher(ClassMatcher.create()
                                .superClass("java.lang.Enum")
                                .usingStrings("IG_PLUS_AVAILABLE", "IG_PLUS_LOCKED")));
                if (!iconStatusEnums.isEmpty()) {
                    iconEnumClassName = iconStatusEnums.get(0).getName();
                    DexKitCache.saveString("HushGram_igplus_icon_enum", iconEnumClassName);
                }
            }
            if (iconEnumClassName != null) {
                final Class<?> enumCls = Class.forName(iconEnumClassName, false, classLoader);
                if (enumCls.isEnum()) {
                    final Object[] availCache = new Object[1];
                    Method vo = enumCls.getDeclaredMethod("valueOf", String.class);
                    String sig = enumCls.getName() + ".valueOf:igplus_icon_unlock";
                    if (HOOKED_SIGS.add(sig)) {
                        vo.setAccessible(true);
                        XposedBridge.hookMethod(vo, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.localInstagramPlus || param.args == null || param.args.length == 0) return;
                                if ("IG_PLUS_LOCKED".equals(param.args[0])) {
                                    Object avail = availCache[0];
                                    if (avail == null) {
                                        Object[] vals = enumCls.getEnumConstants();
                                        if (vals != null) {
                                            for (Object v : vals) {
                                                if ("IG_PLUS_AVAILABLE".equals(v.toString())) {
                                                    avail = v;
                                                    availCache[0] = v;
                                                    break;
                                                }
                                            }
                                        }
                                    }
                                    if (avail != null) {
                                        param.setResult(avail);
                                    }
                                }
                            }
                        });
                        hooked++;
                        ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:AppIcon] " + enumCls.getName() + ".valueOf IG_PLUS_LOCKED->IG_PLUS_AVAILABLE");
                    }
                }
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | LocalIG+): ⚠️ [Core:AppIcon] " + t.getMessage());
        }

        // 6. DM Custom Typing Indicator Gate: (UserSession, int, boolean) -> boolean using 0x81171100007b80L
        try {
            List<Method> typingMethods = cacheValid
                    ? DexKitCache.loadMethods("HushGram_igplus_typing_gates", classLoader) : null;
            if ((typingMethods == null || typingMethods.isEmpty()) && bridge != null) {
                typingMethods = new ArrayList<>();
                List<MethodData> typingGates = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .returnType("boolean")
                                .paramTypes("com.instagram.common.session.UserSession", "int", "boolean")
                                .usingNumbers(0x81171100007b80L)));
                for (MethodData md : typingGates) {
                    try {
                        typingMethods.add(md.getMethodInstance(classLoader));
                    } catch (Throwable ignored) {}
                }
                if (!typingMethods.isEmpty()) {
                    DexKitCache.saveMethods("HushGram_igplus_typing_gates", typingMethods);
                }
            }
            if (typingMethods != null) {
                for (Method m : typingMethods) {
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":3:igplus_typing";
                    if (!HOOKED_SIGS.add(sig)) { hooked++; continue; }
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.localInstagramPlus
                                    && param.args != null && param.args.length >= 3
                                    && Boolean.FALSE.equals(param.args[2])) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    });
                    hooked++;
                    ModuleLog.line("(HushGram | LocalIG+): ✅ [Core:CustomTyping] "
                            + m.getDeclaringClass().getName() + "." + m.getName());
                }
            }
        } catch (Throwable ignored) {}

        return hooked;
    }

    private int inspectCalleeAndCallerGates(DexKitBridge bridge, MethodData anchorMd, ClassLoader classLoader,
                                            XC_MethodHook forceTrue, Set<String> inspectedAnchorClasses,
                                            int remainingBudget, String tierPrefix) {
        int hooked = 0;
        if (remainingBudget <= 0 || anchorMd == null) return 0;
        try {
            for (MethodData invoked : anchorMd.getInvokes()) {
                if (hooked >= remainingBudget) break;
                if (!isLikelyMobileConfigOrPrefsGate(invoked)) continue;
                if (tryHookLocalIgPlusMethod(invoked, classLoader, forceTrue, tierPrefix + ":callee", true)) {
                    hooked++;
                }
            }
        } catch (Throwable ignored) {}

        try {
            int callerScanned = 0;
            for (MethodData caller : anchorMd.getCallers()) {
                if (hooked >= remainingBudget || callerScanned++ >= 8) break;
                if (!isSafeIgPlusClassAndMethodName(caller.getClassName(), caller.getName())) continue;
                if (isLikelyMobileConfigOrPrefsGate(caller)) {
                    if (tryHookLocalIgPlusMethod(caller, classLoader, forceTrue, tierPrefix + ":caller", true)) {
                        hooked++;
                    }
                }
                for (MethodData siblingCallee : caller.getInvokes()) {
                    if (hooked >= remainingBudget) break;
                    if (!isLikelyMobileConfigOrPrefsGate(siblingCallee)) continue;
                    if (tryHookLocalIgPlusMethod(siblingCallee, classLoader, forceTrue, tierPrefix + ":callerCallee", true)) {
                        hooked++;
                    }
                }
            }
        } catch (Throwable ignored) {}

        String declClass = anchorMd.getClassName();
        if (declClass != null && inspectedAnchorClasses.add(declClass)) {
            try {
                String lowCls = declClass.toLowerCase(Locale.US);
                boolean namedAuraClass = lowCls.contains("aura")
                        || lowCls.contains("igplus")
                        || lowCls.contains("instagramplus")
                        || lowCls.contains("appicon")
                        || lowCls.contains("launchericon");
                List<MethodData> siblings = new ArrayList<>();
                siblings.addAll(bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().declaredClass(declClass).returnType(boolean.class))));
                siblings.addAll(bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().declaredClass(declClass).returnType(Boolean.class))));
                if (namedAuraClass || siblings.size() <= 12) {
                    for (MethodData sib : siblings) {
                        if (hooked >= remainingBudget) break;
                        if (!isLikelyMobileConfigOrPrefsGate(sib)) continue;
                        if (tryHookLocalIgPlusMethod(sib, classLoader, forceTrue, tierPrefix + ":sibling", true)) {
                            hooked++;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return hooked;
    }

    private static String describeMethodForProbe(MethodData md) {
        if (md == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append(md.getClassName()).append(".").append(md.getName()).append("(");
        List<String> params = md.getParamTypeNames();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) sb.append(",");
            String p = params.get(i);
            int dot = p.lastIndexOf('.');
            sb.append(dot >= 0 ? p.substring(dot + 1) : p);
        }
        String rt = md.getReturnTypeName();
        int rdot = rt.lastIndexOf('.');
        sb.append(")->").append(rdot >= 0 ? rt.substring(rdot + 1) : rt);
        try {
            List<String> strs = md.getUsingStrings();
            if (strs != null && !strs.isEmpty()) {
                sb.append(" str=[");
                int added = 0;
                for (String s : strs) {
                    if (added >= 3) break;
                    if (s != null && !s.isEmpty()) {
                        if (added > 0) sb.append(",");
                        sb.append(s.length() > 36 ? s.substring(0, 36) + "…" : s);
                        added++;
                    }
                }
                sb.append("]");
            }
        } catch (Throwable ignored) {}
        try {
            List<MethodData> invs = md.getInvokes();
            if (invs != null && !invs.isEmpty()) {
                List<String> notable = new ArrayList<>();
                for (MethodData inv : invs) {
                    String ic = inv.getClassName();
                    if (ic == null) continue;
                    String lowIc = ic.toLowerCase(Locale.US);
                    if (lowIc.contains("mobileconfig") || lowIc.contains("sharedpref")
                            || lowIc.contains("aura") || lowIc.contains("plus")
                            || "boolean".equals(inv.getReturnTypeName())) {
                        int d = ic.lastIndexOf('.');
                        notable.add((d >= 0 ? ic.substring(d + 1) : ic) + "." + inv.getName()
                                + "(" + inv.getParamCount() + ")->" + inv.getReturnTypeName());
                        if (notable.size() >= 3) break;
                    }
                }
                if (!notable.isEmpty()) {
                    sb.append(" inv=").append(notable);
                }
            }
        } catch (Throwable ignored) {}
        return sb.toString();
    }

    private static boolean isReadablePositiveGateName(String name) {
        if (name == null || name.length() < 4) return false;
        // Skip obfuscated A00 / A01 / etc.
        if ((name.charAt(0) == 'A' || name.charAt(0) == 'B' || name.charAt(0) == 'C')
                && Character.isDigit(name.charAt(1))) {
            return false;
        }
        String low = name.toLowerCase(Locale.US);
        return low.startsWith("has")
                || low.startsWith("is")
                || low.startsWith("can")
                || low.startsWith("allow")
                || low.startsWith("enable")
                || low.startsWith("support")
                || low.startsWith("unlock");
    }

    private static boolean hasNegativeUsingStrings(MethodData md) {
        try {
            List<String> strs = md.getUsingStrings();
            if (strs == null) return false;
            for (String s : strs) {
                if (s == null) continue;
                String low = s.toLowerCase(Locale.US);
                for (String bad : LOCAL_IG_PLUS_NEGATIVE_TERMS) {
                    if (low.contains(bad)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean invokesConfigOrPrefs(MethodData md) {
        try {
            for (MethodData inner : md.getInvokes()) {
                String ic = inner.getClassName();
                if (ic != null && (ic.contains("MobileConfigUnsafeContext")
                        || ic.contains("MobileConfigContext")
                        || ic.contains("SharedPreferences")
                        || ic.contains("UserPreferences"))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isDexEnumParam(MethodData md, int index) {
        try {
            List<ClassData> pts = md.getParamTypes();
            if (pts == null || index < 0 || index >= pts.size()) return false;
            ClassData sup = pts.get(index).getSuperClass();
            return sup != null && "java.lang.Enum".equals(sup.getName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLikelyMobileConfigOrPrefsGate(MethodData md) {
        if (md == null) return false;
        String cn = md.getClassName();
        String mn = md.getName();
        if (!isSafeIgPlusClassAndMethodName(cn, mn)) return false;
        if (hasNegativeUsingStrings(md)) return false;

        String lowCn = cn != null ? cn.toLowerCase(Locale.US) : "";
        boolean namedAuraClass = lowCn.contains("aura")
                || lowCn.contains("igplus")
                || lowCn.contains("instagramplus")
                || lowCn.contains("appicon")
                || lowCn.contains("launchericon")
                || lowCn.contains("benefit")
                || lowCn.contains("entitlement")
                || lowCn.contains("customtyping");
        boolean isDirectFeatureClass = lowCn.startsWith("com.instagram.direct.")
                || lowCn.startsWith("instagram.features.direct.");
        if (cn != null && cn.startsWith("com.instagram.") && !namedAuraClass && !isDirectFeatureClass && !lowCn.contains("launcher")) {
            return false;
        }
        List<String> paramNames = md.getParamTypeNames();
        int pCount = paramNames != null ? paramNames.size() : 0;
        if (pCount > 2) return false;
        if (pCount == 1) {
            String p0 = paramNames.get(0);
            boolean isSession = "com.instagram.common.session.UserSession".equals(p0);
            boolean isNamedAuraArg = namedAuraClass && ("java.lang.String".equals(p0) || "boolean".equals(p0)
                    || p0.toLowerCase(Locale.US).contains("aura") || p0.toLowerCase(Locale.US).contains("benefit")
                    || p0.toLowerCase(Locale.US).contains("icon") || isDexEnumParam(md, 0));
            if (!isSession && !isNamedAuraArg) return false;
        } else if (pCount == 2) {
            String p0 = paramNames.get(0);
            String p1 = paramNames.get(1);
            boolean sessionFirst = "com.instagram.common.session.UserSession".equals(p0);
            boolean sessionSecond = "com.instagram.common.session.UserSession".equals(p1);
            if (!sessionFirst && !sessionSecond) return false;
            int otherIdx = sessionFirst ? 1 : 0;
            String other = paramNames.get(otherIdx);
            boolean allowedOther = "java.lang.String".equals(other) || "boolean".equals(other)
                    || isDexEnumParam(md, otherIdx)
                    || other.toLowerCase(Locale.US).contains("aura")
                    || other.toLowerCase(Locale.US).contains("benefit")
                    || other.toLowerCase(Locale.US).contains("icon")
                    || other.toLowerCase(Locale.US).contains("plus")
                    || other.toLowerCase(Locale.US).contains("typing");
            if (!allowedOther) return false;
        }
        try {
            if (md.getOpCodes() != null && md.getOpCodes().size() > 96) {
                return false;
            }
            boolean touchesConfigOrPrefs = invokesConfigOrPrefs(md);
            if (!touchesConfigOrPrefs && !(namedAuraClass && pCount >= 1)) {
                return false;
            }
            if (cn != null && (cn.startsWith("X.") || cn.startsWith("p000X."))) {
                Set<String> callerClasses = new HashSet<>();
                for (MethodData caller : md.getCallers()) {
                    callerClasses.add(caller.getClassName());
                    if (callerClasses.size() > 12) return false;
                }
            }
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean tryHookLocalIgPlusMethod(MethodData md, ClassLoader classLoader,
                                                    XC_MethodHook hook, String tier, boolean strictParams) {
        try {
            String cn = md.getClassName();
            String mn = md.getName();
            if ("<init>".equals(mn) || "<clinit>".equals(mn)) return false;
            if (!isSafeIgPlusClassAndMethodName(cn, mn)) return false;
            Method m = md.getMethodInstance(classLoader);
            if (Modifier.isAbstract(m.getModifiers()) || Modifier.isNative(m.getModifiers())) return false;
            Class<?> rt = m.getReturnType();
            if (rt != boolean.class && rt != Boolean.class) return false;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length > 2) return false;
            if (strictParams) {
                if (pts.length == 1) {
                    Class<?> p0 = pts[0];
                    boolean ok = "com.instagram.common.session.UserSession".equals(p0.getName())
                            || p0.isEnum()
                            || p0 == String.class
                            || p0 == boolean.class;
                    if (!ok) return false;
                } else if (pts.length == 2) {
                    boolean sessionFirst = "com.instagram.common.session.UserSession".equals(pts[0].getName());
                    boolean sessionSecond = "com.instagram.common.session.UserSession".equals(pts[1].getName());
                    if (!sessionFirst && !sessionSecond) return false;
                    Class<?> other = sessionFirst ? pts[1] : pts[0];
                    boolean ok = other.isEnum() || other == String.class || other == boolean.class;
                    if (!ok) return false;
                }
            } else {
                for (Class<?> pt : pts) {
                    String pn = pt.getName();
                    if (pn.startsWith("android.view.") || pn.equals("android.app.Activity")
                            || pn.equals("android.content.Intent") || pn.equals("android.os.Bundle")) {
                        return false;
                    }
                }
            }
            String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + pts.length + ":local_ig_plus";
            if (!HOOKED_SIGS.add(sig)) return false;
            m.setAccessible(true);
            XposedBridge.hookMethod(m, hook);
            ModuleLog.line("(HushGram | LocalIG+): ✅ [" + tier + "] " + m.getDeclaringClass().getName()
                    + "." + m.getName() + "(" + pts.length + ") -> " + rt.getSimpleName());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ── 2. Pure Black AMOLED Mode ───────────────────────────────────────────

    private void installPureBlackAmoledHooks(ClassLoader classLoader) {
        try {
            Class<?> colorDataCls = Class.forName("com.facebook.dsp.core.ColorData", false, classLoader);
            for (Constructor<?> ctor : colorDataCls.getDeclaredConstructors()) {
                String sig = colorDataCls.getName() + ".<init>:" + ctor.getParameterTypes().length + ":amoled";
                if (!HOOKED_SIGS.add(sig)) continue;
                ctor.setAccessible(true);
                XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.hushPureBlackAmoled || param.args == null) return;
                        for (int i = 0; i < param.args.length; i++) {
                            if (param.args[i] instanceof Integer) {
                                int c = (Integer) param.args[i];
                                if (isDarkSurfaceColor(c)) {
                                    param.args[i] = me.arshman.igenhancer.mods.ui.theme.IgThemeEngine.toAmoledBlack(c);
                                }
                            }
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}

        for (String clsName : Arrays.asList(
                "com.instagram.compose.core.theme.BasePrismColors",
                "com.instagram.compose.core.theme.BasePrismColorsV2")) {
            try {
                Class<?> cls = Class.forName(clsName, true, classLoader);
                int patched = patchStaticPrismColors(cls);
                for (Class<?> nested : cls.getDeclaredClasses()) {
                    patched += patchStaticPrismColors(nested);
                }
                if (patched > 0) {
                    ModuleLog.line("(HushGram | AMOLED): ✅ Patched " + patched + " colors in " + clsName);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static int patchStaticPrismColors(Class<?> cls) {
        int patched = 0;
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                if (f.getType() == long.class) {
                    long cur = f.getLong(null);
                    int argb = (int) (cur >>> 32);
                    if (isDarkSurfaceColor(argb)) {
                        AMOLED_ORIGINAL_FIELDS.putIfAbsent(f, cur);
                        f.setLong(null, ((long) me.arshman.igenhancer.mods.ui.theme.IgThemeEngine.toAmoledBlack(argb) & 0xFFFFFFFFL) << 32);
                        patched++;
                    }
                } else if (f.getType() == int.class) {
                    int cur = f.getInt(null);
                    if (isDarkSurfaceColor(cur)) {
                        AMOLED_ORIGINAL_FIELDS.putIfAbsent(f, cur);
                        f.setInt(null, me.arshman.igenhancer.mods.ui.theme.IgThemeEngine.toAmoledBlack(cur));
                        patched++;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return patched;
    }

    public static void restorePureBlackAmoledStaticColors() {
        for (Map.Entry<Field, Object> entry : AMOLED_ORIGINAL_FIELDS.entrySet()) {
            try {
                Field f = entry.getKey();
                Object val = entry.getValue();
                f.setAccessible(true);
                if (val instanceof Long) {
                    f.setLong(null, (Long) val);
                } else if (val instanceof Integer) {
                    f.setInt(null, (Integer) val);
                }
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isDarkSurfaceColor(int color) {
        return me.arshman.igenhancer.mods.ui.theme.IgThemeEngine.isAmoledDarkSurfaceColor(color);
    }

    private static void applyPureBlackToWindow(Activity act) {
        if (!me.arshman.igenhancer.mods.ui.theme.IgThemeHook.isActivityDarkTheme(act)) return;
        try {
            if (act.getWindow() == null) return;
            act.getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            View decor = act.getWindow().getDecorView();
            if (decor != null) {
                Drawable bg = decor.getBackground();
                if (bg instanceof ColorDrawable && isDarkSurfaceColor(((ColorDrawable) bg).getColor())) {
                    decor.setBackgroundColor(Color.BLACK);
                }
            }
        } catch (Throwable ignored) {}
    }

    // ── 3. Background Play ──────────────────────────────────────────────────

    private void installBackgroundPlayHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            int hooked = 0;
            List<MethodData> hits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("fragment_paused", "single_tap_paused")));
            Set<String> classNames = new LinkedHashSet<>();
            for (MethodData md : hits) classNames.add(md.getClassName());
            if (classNames.isEmpty()) {
                for (MethodData md : bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings("fragment_paused")))) {
                    classNames.add(md.getClassName());
                    if (classNames.size() >= 6) break;
                }
            }
            for (String clsName : classNames) {
                try {
                    Class<?> cls = Class.forName(clsName, false, classLoader);
                    for (Method m : cls.getDeclaredMethods()) {
                        if (Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
                        boolean takesString = false;
                        for (Class<?> pt : m.getParameterTypes()) {
                            if (pt == String.class) { takesString = true; break; }
                        }
                        if (!takesString) continue;
                        String sig = cls.getName() + "." + m.getName() + ":" + m.getParameterTypes().length + ":bg_play";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.hushBackgroundPlay || param.args == null) return;
                                for (Object a : param.args) {
                                    if (a instanceof String) {
                                        String reason = (String) a;
                                        if ("fragment_paused".equals(reason)
                                                || "activity_paused".equals(reason)
                                                || "backgrounded".equals(reason)) {
                                            param.setResult(null);
                                            return;
                                        }
                                    }
                                }
                            }
                        });
                        hooked++;
                    }
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(HushGram | BackgroundPlay): ✅ Hooked " + hooked + " methods");
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | BackgroundPlay): ⚠️ " + t.getMessage());
        }
    }

    // ── 4. Call Blocker & Confirm Actions (Like / Follow / Call) ────────────

    private void installCallAndConfirmActionHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            // A) Incoming Call Blocker
            if (FeatureFlags.hushCallBlocker) {
                int incomingCount = 0;
                List<MethodData> inc = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .returnType(void.class)
                                .usingStrings("rtc_call_activity_intent_action_incoming_call")));
                for (MethodData md : inc) {
                    if (incomingCount >= 6) break;
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":inc_call";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (FeatureFlags.hushCallBlocker) {
                                    param.setResult(null);
                                    ModuleLog.line("(HushGram | CallBlocker): 🛡️ Dropped incoming IG call");
                                }
                            }
                        });
                        incomingCount++;
                    } catch (Throwable ignored) {}
                }
            }

            // B) Outgoing Call Blocker / Confirm
            List<MethodData> outCalls = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .returnType(void.class)
                            .usingStrings("DirectStartCallDelegate.startCall called while in cleared state. Entry point: %s")));
            for (MethodData md : outCalls) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":out_call";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(CONFIRM_BYPASS.get())) return;
                            if (FeatureFlags.hushCallBlocker) {
                                param.setResult(null);
                                Activity act = sForegroundActivity.get();
                                if (act != null) {
                                    getMainHandler().post(() -> Toast.makeText(act, "Call blocked by IgEnhancer", Toast.LENGTH_SHORT).show());
                                }
                                return;
                            }
                            if (FeatureFlags.hushConfirmActions) {
                                interceptWithConfirm(m, param, "Confirm Call", "Start this Instagram call?");
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }

            // C) Like & Follow Confirmation — hook ONLY real user taps via View.performClick().
            // Never hook FollowButtonHelper (X.04p8) bind methods or like_media binders: those run
            // automatically for every visible post on app launch and cause infinite popup loops!
            if (FeatureFlags.hushConfirmActions) {
                if (sFollowButtonBaseClass == null) {
                    try {
                        sFollowButtonBaseClass = Class.forName("com.instagram.user.follow.FollowButtonBase", false, classLoader);
                    } catch (Throwable ignored) {}
                }
                String clickSig = "View.performClick:hush_confirm_like_follow";
                if (HOOKED_SIGS.add(clickSig)) {
                    XposedHelpers.findAndHookMethod(View.class, "performClick", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hushConfirmActions || Boolean.TRUE.equals(CONFIRM_BYPASS.get())) return;
                            View view = (View) param.thisObject;
                            if (view == null || !view.isShown() || !view.isAttachedToWindow()) return;

                            String actionKind = classifyConfirmableActionView(view);
                            if (actionKind == null) return;

                            Activity act = sForegroundActivity.get();
                            if (act == null || act.isFinishing() || act.isDestroyed()) return;
                            long now = System.currentTimeMillis();
                            if (now - sLastConfirmDismissMs < 300L) return;
                            if (!CONFIRM_DIALOG_OPEN.compareAndSet(false, true)) {
                                param.setResult(Boolean.TRUE);
                                return;
                            }

                            param.setResult(Boolean.TRUE);
                            final String title = "follow".equals(actionKind) ? "Confirm Follow" : "Confirm Like";
                            final String msg = "follow".equals(actionKind)
                                    ? "Change follow status for this account?"
                                    : "Like or unlike this post?";
                            getMainHandler().post(() -> {
                                try {
                                    AlertDialog dlg = new AlertDialog.Builder(act)
                                            .setTitle(title)
                                            .setMessage(msg)
                                            .setPositiveButton("Confirm", (d, w) -> {
                                                sLastConfirmDismissMs = System.currentTimeMillis();
                                                CONFIRM_DIALOG_OPEN.set(false);
                                                CONFIRM_BYPASS.set(Boolean.TRUE);
                                                try {
                                                    view.performClick();
                                                } catch (Throwable ignored) {
                                                } finally {
                                                    CONFIRM_BYPASS.set(Boolean.FALSE);
                                                }
                                            })
                                            .setNegativeButton("Cancel", (d, w) -> {
                                                sLastConfirmDismissMs = System.currentTimeMillis();
                                                CONFIRM_DIALOG_OPEN.set(false);
                                            })
                                            .setOnCancelListener(d -> {
                                                sLastConfirmDismissMs = System.currentTimeMillis();
                                                CONFIRM_DIALOG_OPEN.set(false);
                                            })
                                            .create();
                                    dlg.setOnDismissListener(d -> {
                                        sLastConfirmDismissMs = System.currentTimeMillis();
                                        CONFIRM_DIALOG_OPEN.set(false);
                                    });
                                    dlg.show();
                                } catch (Throwable t) {
                                    CONFIRM_DIALOG_OPEN.set(false);
                                }
                            });
                        }
                    });
                    ModuleLog.line("(HushGram | ConfirmActions): ✅ User-tap Like/Follow confirmation active");
                }
            }
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | ConfirmCalls): ⚠️ " + t.getMessage());
        }
    }

    /** Returns "follow", "like", or null for a View clicked by the user. */
    private static String classifyConfirmableActionView(View view) {
        if (view == null) return null;
        // 1. Follow button: exact FollowButtonBase class check (works even with obfuscated resource IDs)
        Class<?> fbCls = sFollowButtonBaseClass;
        if (fbCls != null && fbCls.isInstance(view)) {
            return "follow";
        }
        String clsName = view.getClass().getName();
        if (clsName.contains("FollowButton")) {
            return "follow";
        }
        // Also catch Litho/Compose follow buttons by exact short text/contentDescription
        CharSequence cd = view.getContentDescription();
        String cdLow = cd != null ? cd.toString().trim().toLowerCase(Locale.US) : "";
        if (view instanceof TextView tv && !(view instanceof android.widget.EditText)) {
            CharSequence txt = tv.getText();
            String tLow = txt != null ? txt.toString().trim().toLowerCase(Locale.US) : "";
            if ("follow".equals(tLow) || "follow back".equals(tLow) || "following".equals(tLow) || "requested".equals(tLow)) {
                if (view.getHeight() > 0 && view.getHeight() < 220) {
                    return "follow";
                }
            }
        }
        // 2. Like button: check stable resource ID name (when present) OR exact short contentDescription
        // (never match large containers or comment/caption textviews)
        if (view.getId() != View.NO_ID) {
            try {
                String resName = view.getResources().getResourceEntryName(view.getId()).toLowerCase(Locale.US);
                if (resName.equals("row_feed_button_like")
                        || resName.equals("like_button")
                        || resName.contains("clips_ufi_like")
                        || resName.contains("clips_like_button")
                        || resName.contains("ufi_like")
                        || resName.equals("story_like_button")
                        || resName.equals("toolbar_like_button")) {
                    return "like";
                }
            } catch (Throwable ignored) {}
        }
        if (!cdLow.isEmpty() && view.getWidth() > 0 && view.getWidth() < 260 && view.getHeight() > 0 && view.getHeight() < 260) {
            if ("like".equals(cdLow) || "unlike".equals(cdLow) || "liked".equals(cdLow)
                    || cdLow.startsWith("like,") || cdLow.startsWith("unlike,")) {
                return "like";
            }
        }
        return null;
    }

    private static void interceptWithConfirm(Method method, XC_MethodHook.MethodHookParam param, String title, String msg) {
        Activity act = sForegroundActivity.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        if (!CONFIRM_DIALOG_OPEN.compareAndSet(false, true)) {
            param.setResult(null);
            return;
        }
        Object thisObj = param.thisObject;
        Object[] argsCopy = param.args != null ? param.args.clone() : new Object[0];
        param.setResult(null);
        getMainHandler().post(() -> {
            try {
                AlertDialog dlg = new AlertDialog.Builder(act)
                        .setTitle(title)
                        .setMessage(msg)
                        .setPositiveButton("Confirm", (d, w) -> {
                            CONFIRM_DIALOG_OPEN.set(false);
                            CONFIRM_BYPASS.set(Boolean.TRUE);
                            try {
                                method.setAccessible(true);
                                method.invoke(thisObj, argsCopy);
                            } catch (Throwable ignored) {
                            } finally {
                                CONFIRM_BYPASS.set(Boolean.FALSE);
                            }
                        })
                        .setNegativeButton("Cancel", (d, w) -> CONFIRM_DIALOG_OPEN.set(false))
                        .setOnCancelListener(d -> CONFIRM_DIALOG_OPEN.set(false))
                        .create();
                dlg.setOnDismissListener(d -> CONFIRM_DIALOG_OPEN.set(false));
                dlg.show();
            } catch (Throwable ignored) {
                CONFIRM_DIALOG_OPEN.set(false);
            }
        });
    }

    // ── 5. Hide Already-Seen Reels & Paid Partnerships ──────────────────────

    private void installHideSeenReelsHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            sMediaClassRef = Class.forName("com.instagram.feed.media.Media", false, classLoader);
            for (Method m : sMediaClassRef.getDeclaredMethods()) {
                if ("getId".equals(m.getName()) && m.getParameterTypes().length == 0 && m.getReturnType() == String.class) {
                    m.setAccessible(true);
                    sMediaIdGetter = m;
                    break;
                }
            }
            if (sMediaClassRef == null || sMediaIdGetter == null) return;

            // 1. Record reel IDs via IG v457 Clips seen-state store (anchored by "clips/write_seen_state/")
            int trackerCount = 0;
            List<MethodData> writeSeenHits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("clips/write_seen_state/")));
            for (MethodData md : writeSeenHits) {
                try {
                    Class<?> seenStoreCls = md.getDeclaredClass().getInstance(classLoader);
                    for (Method m : seenStoreCls.getDeclaredMethods()) {
                        if (m.isSynthetic() || m.isBridge()) continue;
                        Class<?>[] pts = m.getParameterTypes();
                        boolean takesIdStr = (pts.length == 2 && pts[0] == String.class && pts[1] == String.class)
                                || (pts.length == 4 && pts[1] == String.class && pts[2] == long.class);
                        if (!takesIdStr) continue;
                        String sig = seenStoreCls.getName() + "." + m.getName() + ":" + pts.length + ":record_seen_reel_v457";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.hushHideSeenReels || param.args == null) return;
                                for (Object a : param.args) {
                                    if (a instanceof String s && s.length() >= 8 && Character.isDigit(s.charAt(0))) {
                                        recordSeenReelId(s);
                                        break;
                                    }
                                }
                            }
                        });
                        trackerCount++;
                    }
                } catch (Throwable ignored) {}
            }

            // Legacy clips_viewer_seen_state fallback
            List<MethodData> seenTrackers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("clips_viewer_seen_state")));
            for (MethodData md : seenTrackers) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":record_seen_reel";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hushHideSeenReels || param.args == null) return;
                            for (Object a : param.args) {
                                Object media = unwrapMedia(a);
                                if (media != null) {
                                    try {
                                        String id = (String) sMediaIdGetter.invoke(media);
                                        if (id != null && !id.isEmpty()) recordSeenReelId(id);
                                    } catch (Throwable ignored) {}
                                }
                            }
                        }
                    });
                    trackerCount++;
                } catch (Throwable ignored) {}
            }

            // 2. Filter clips feed responses via IG v457 "clips_items" parsers + legacy "clips_feed_items"
            int hooked = 0;
            List<MethodData> clipsJsonParsers = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("unsafeParseFromJson")
                            .usingStrings("clips_items")));
            for (MethodData md : clipsJsonParsers) {
                if (hooked >= 12) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":filter_seen_reels_v457";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hushHideSeenReels || SEEN_REEL_IDS.isEmpty()) return;
                            Object resp = param.getResult();
                            if (resp == null) return;
                            for (Field f : resp.getClass().getDeclaredFields()) {
                                if (Modifier.isStatic(f.getModifiers()) || !List.class.isAssignableFrom(f.getType())) continue;
                                try {
                                    f.setAccessible(true);
                                    Object val = f.get(resp);
                                    if (val instanceof List<?> list && list.size() > 1) {
                                        List<?> filtered = filterSeenReels(list);
                                        if (filtered != list) {
                                            f.set(resp, filtered);
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }

            List<MethodData> clipsLists = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("clips_feed_items")));
            for (MethodData md : clipsLists) {
                if (hooked >= 18) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":filter_seen_reels";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hushHideSeenReels) return;
                            if (param.getResult() instanceof List<?>) {
                                List<?> list = (List<?>) param.getResult();
                                List<?> filtered = filterSeenReels(list);
                                if (filtered != list) param.setResult(filtered);
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(HushGram | HideSeenReels): ✅ Hooked " + trackerCount + " tracker(s), " + hooked + " feed filter(s)");
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | HideSeenReels): ⚠️ " + t.getMessage());
        }
    }

    private static Object unwrapMedia(Object item) {
        if (item == null || sMediaClassRef == null) return null;
        if (sMediaClassRef.isInstance(item)) return item;
        Class<?> cls = item.getClass();
        int checked = 0;
        while (cls != null && cls != Object.class && checked < 12) {
            for (Field f : cls.getDeclaredFields()) {
                if (checked++ >= 12 || f.getType().isPrimitive() || Modifier.isStatic(f.getModifiers())) continue;
                if (f.getType() == sMediaClassRef) {
                    try {
                        f.setAccessible(true);
                        return f.get(item);
                    } catch (Throwable ignored) {}
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private static List<?> filterSeenReels(List<?> list) {
        if (list == null || list.isEmpty() || SEEN_REEL_IDS.isEmpty()) return list;
        List<Object> kept = new ArrayList<>(list.size());
        boolean changed = false;
        for (Object item : list) {
            Object media = unwrapMedia(item);
            if (media != null && sMediaIdGetter != null) {
                try {
                    String id = (String) sMediaIdGetter.invoke(media);
                    if (id != null && SEEN_REEL_IDS.contains(id)) {
                        changed = true;
                        continue;
                    }
                } catch (Throwable ignored) {}
            }
            kept.add(item);
        }
        return (changed && !kept.isEmpty()) ? kept : list;
    }

    private static void loadPersistedSeenReels() {
        try {
            if (sPrefs == null) return;
            Set<String> saved = sPrefs.getStringSet(KEY_SEEN_REELS, null);
            if (saved != null) SEEN_REEL_IDS.addAll(saved);
        } catch (Throwable ignored) {}
    }

    private static void recordSeenReelId(String id) {
        if (!SEEN_REEL_IDS.add(id)) return;
        if (SEEN_REEL_IDS.size() > 1200) {
            synchronized (SEEN_REEL_IDS) {
                java.util.Iterator<String> it = SEEN_REEL_IDS.iterator();
                int drop = SEEN_REEL_IDS.size() - 1000;
                while (drop-- > 0 && it.hasNext()) { it.next(); it.remove(); }
            }
        }
        try {
            if (sPrefs != null) {
                sPrefs.edit().putStringSet(KEY_SEEN_REELS, new HashSet<>(SEEN_REEL_IDS)).apply();
            }
        } catch (Throwable ignored) {}
    }

    // ── 6. Keep Story Viewers Beyond 24h ────────────────────────────────────

    private void installKeepStoryViewersHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            List<MethodData> hits = new ArrayList<>();
            hits.addAll(bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("fetched_ig_viewers_count"))));
            hits.addAll(bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("media/%s/list_reel_media_viewer/"))));
            int hooked = 0;
            for (MethodData md : hits) {
                if (hooked >= 10) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":story_viewers";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.hushKeepStoryViewers) return;
                            Set<String> names = new LinkedHashSet<>();
                            extractUsernames(param.getResult(), names, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
                            if (param.args != null) {
                                for (Object a : param.args) {
                                    extractUsernames(a, names, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
                                }
                            }
                            if (!names.isEmpty()) {
                                String key = "latest";
                                Set<String> stored = CACHED_STORY_VIEWERS.computeIfAbsent(key, k -> Collections.synchronizedSet(new LinkedHashSet<>()));
                                int before = stored.size();
                                stored.addAll(names);
                                if (stored.size() > before && sPrefs != null) {
                                    sPrefs.edit().putStringSet(KEY_STORY_VIEWERS_PREFIX + key, new HashSet<>(stored)).apply();
                                    ModuleLog.line("(HushGram | StoryViewers): ✅ Saved " + stored.size() + " viewers");
                                }
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(HushGram | StoryViewers): ✅ Hooked " + hooked + " viewer loaders");
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | StoryViewers): ⚠️ " + t.getMessage());
        }
    }

    public static String exportSavedStoryViewersText(Context context) {
        if (context == null) return "";
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> s : CACHED_STORY_VIEWERS.values()) {
            if (s != null) {
                synchronized (s) {
                    for (String v : s) if (v != null && !v.isEmpty()) all.add("@" + v);
                }
            }
        }
        SharedPreferences prefs = context.getSharedPreferences(PREF_HUSH, Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith(KEY_STORY_VIEWERS_PREFIX) && e.getValue() instanceof Set<?>) {
                for (Object v : (Set<?>) e.getValue()) {
                    if (v instanceof String s && !s.isEmpty()) all.add("@" + s);
                }
            }
        }
        if (all.isEmpty()) {
            return "No cached story viewers yet.\n\nOpen your Story viewers list inside Instagram with 'Keep Story Viewers Beyond 24h' enabled.";
        }
        return "Saved Story Viewers (" + all.size() + "):\n\n" + String.join("\n", all);
    }

    public static void showSavedStoryViewersDialog(Context context) {
        if (context == null) return;
        String msg = exportSavedStoryViewersText(context);
        new AlertDialog.Builder(context)
                .setTitle("Saved Story Viewers")
                .setMessage(msg)
                .setPositiveButton("Close", null)
                .show();
    }

    private static void extractUsernames(Object obj, Set<String> out, int depth, Set<Object> visited) {
        if (obj == null || depth > 2 || out.size() >= 150 || !visited.add(obj)) return;
        if (obj instanceof Iterable<?>) {
            for (Object item : (Iterable<?>) obj) {
                extractUsernames(item, out, depth + 1, visited);
            }
            return;
        }
        String clsName = obj.getClass().getName();
        if (clsName.startsWith("android.") || clsName.startsWith("java.")) return;
        try {
            Method m = obj.getClass().getMethod("getUsername");
            Object v = m.invoke(obj);
            if (v instanceof String && !((String) v).isEmpty()) {
                out.add((String) v);
                return;
            }
        } catch (Throwable ignored) {}
        int scanned = 0;
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (scanned++ >= 12 || f.getType().isPrimitive() || Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(obj);
                if ("username".equalsIgnoreCase(f.getName()) && v instanceof String && !((String) v).isEmpty()) {
                    out.add((String) v);
                } else if (v instanceof Iterable<?>) {
                    extractUsernames(v, out, depth + 1, visited);
                }
            } catch (Throwable ignored) {}
        }
    }

    // ── 7. Loop Stories DexKit Boolean Hook ─────────────────────────────────

    private void installLoopStoriesDexHook(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            List<MethodData> hits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .returnType(boolean.class)
                            .usingNumbers(STORY_LOOP_FLAG)));
            int hooked = 0;
            for (MethodData md : hits) {
                if (hooked >= 6) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":loop_stories";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.hushLoopStories) param.setResult(Boolean.TRUE);
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(HushGram | LoopStories): ✅ Hooked " + hooked + " methods");
        } catch (Throwable ignored) {}
    }

    // ── 8. Strip Photo EXIF / GPS Location on Upload ────────────────────────

    private void installStripExifRuntimeHooks() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                String sig = "MediaStore.setRequireOriginal:hush_exif";
                if (HOOKED_SIGS.add(sig)) {
                    XposedHelpers.findAndHookMethod(MediaStore.class, "setRequireOriginal", Uri.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.hushStripPhotoExifLocation && param.args[0] instanceof Uri) {
                                param.setResult(param.args[0]);
                            }
                        }
                    });
                }
            } catch (Throwable ignored) {}
        }

        try {
            String sig = "ExifInterface.<init>:hush_exif";
            if (HOOKED_SIGS.add(sig)) {
                XposedBridge.hookAllConstructors(ExifInterface.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.hushStripPhotoExifLocation) return;
                        if (!(param.thisObject instanceof ExifInterface)) return;
                        String path = null;
                        if (param.args != null && param.args.length > 0) {
                            if (param.args[0] instanceof String) path = (String) param.args[0];
                            else if (param.args[0] instanceof File) path = ((File) param.args[0]).getAbsolutePath();
                        }
                        if (path == null || (!path.contains("/cache/") && !path.contains("temp"))) return;
                        try {
                            ExifInterface exif = (ExifInterface) param.thisObject;
                            String[] tags = {
                                    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                                    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
                                    ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
                                    ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
                                    ExifInterface.TAG_GPS_PROCESSING_METHOD
                            };
                            boolean dirty = false;
                            for (String tag : tags) {
                                if (exif.getAttribute(tag) != null) {
                                    exif.setAttribute(tag, null);
                                    dirty = true;
                                }
                            }
                            if (dirty) exif.saveAttributes();
                        } catch (Throwable ignored) {}
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void installStripExifDexHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            List<MethodData> hits = new ArrayList<>();
            hits.addAll(bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("Could not extract media location."))));
            hits.addAll(bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("GPSLatitude"))));
            int hooked = 0;
            for (MethodData md : hits) {
                if (hooked >= 8) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getReturnType() != double[].class) continue;
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":strip_gps";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.hushStripPhotoExifLocation) param.setResult(null);
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(HushGram | StripEXIF): ✅ Hooked " + hooked + " GPS extractors");
        } catch (Throwable ignored) {}
    }

    // ── 9. Profile "Follows You" Badge (Driven by FollowStatusHook /friendships/show/) ──

    private static volatile String sLastProfileFollowUserId = null;

    private void installFollowsYouBadgeHooks(DexKitBridge bridge, ClassLoader classLoader) {
        // Driven accurately per-profile by FollowStatusHook.handleRequest -> updateProfileFollowsYouBadge(...)
        ModuleLog.line("(HushGram | FollowsYou): ✅ Ready (backed by real /friendships/show/ API)");
    }

    /**
     * Called directly from FollowStatusHook when Instagram resolves /api/v1/friendships/show/{userId}/.
     * Injects a real "Follows You" pill into the active profile header if true, or clears any stale pill if false.
     */
    public static void updateProfileFollowsYouBadge(String userId, boolean followsYou) {
        if (!FeatureFlags.hushShowFollowsYou) return;
        sLastProfileFollowUserId = userId;
        getMainHandler().post(() -> applyFollowsYouBadgeOnUi(userId, followsYou));
        getMainHandler().postDelayed(() -> {
            if (userId != null && userId.equals(sLastProfileFollowUserId)) {
                applyFollowsYouBadgeOnUi(userId, followsYou);
            }
        }, 400L);
    }

    private static void applyFollowsYouBadgeOnUi(String userId, boolean followsYou) {
        Activity act = sForegroundActivity.get();
        if (act == null || act.isFinishing() || act.getWindow() == null) return;
        try {
            View root = act.getWindow().getDecorView();
            View existing = root.findViewWithTag("ie_follows_you_badge");
            if (!followsYou) {
                if (existing != null && existing.getParent() instanceof ViewGroup p) {
                    p.removeView(existing);
                }
                return;
            }
            if (existing instanceof TextView tv) {
                tv.setVisibility(View.VISIBLE);
                return;
            }
            int bioId = act.getResources().getIdentifier("profile_header_bio_text", "id", act.getPackageName());
            if (bioId == 0) bioId = act.getResources().getIdentifier("profile_header_full_name", "id", act.getPackageName());
            if (bioId == 0) return;
            View anchor = root.findViewById(bioId);
            if (anchor == null || !(anchor.getParent() instanceof ViewGroup parent)) return;
            TextView pill = new TextView(act);
            pill.setTag("ie_follows_you_badge");
            pill.setText("Follows You");
            pill.setTextSize(11.5f);
            pill.setTextColor(0xFFFFD6E5);
            pill.setPadding(22, 6, 22, 6);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF2B111E);
            bg.setStroke(2, 0xFFE1306C);
            bg.setCornerRadius(999f);
            pill.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = 6;
            lp.bottomMargin = 6;
            int idx = parent.indexOfChild(anchor);
            parent.addView(pill, Math.max(0, idx), lp);
        } catch (Throwable ignored) {}
    }

    // ── 10. Voice Note Download, Comment Media Save, Chat Preview, Hide Upsells ──

    private void installVoiceMediaPlayerCaptureHook() {
        try {
            String sig = "MediaPlayer.setDataSource:hush_voice";
            if (HOOKED_SIGS.add(sig)) {
                XposedBridge.hookAllMethods(MediaPlayer.class, "setDataSource", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.hushVoiceDownload || param.args == null) return;
                        for (Object a : param.args) {
                            if (a instanceof String s && isHttpUrl(s)) {
                                sLastVoiceAudioUrl = s;
                            } else if (a instanceof Uri u && isHttpUrl(u.toString())) {
                                sLastVoiceAudioUrl = u.toString();
                            }
                        }
                    }
                });
            }
            // Modern Instagram plays Direct voice notes via HeroPlayer / ExoPlayer (Uri.parse on CDN audio streams)
            String uriSig = "Uri.parse:hush_voice";
            if (HOOKED_SIGS.add(uriSig)) {
                XposedHelpers.findAndHookMethod(Uri.class, "parse", String.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.hushVoiceDownload) return;
                        if (!(param.args[0] instanceof String s) || !isHttpUrl(s)) return;
                        String low = s.toLowerCase(Locale.US);
                        if ((low.contains("cdninstagram.com") || low.contains("fbcdn.net"))
                                && (low.contains("audioclip") || low.contains("voice") || low.contains("direct_audio")
                                || low.contains(".m4a") || low.contains(".aac") || low.contains(".mp4a")
                                || low.contains("audio_mp4") || low.contains("/t42."))) {
                            sLastVoiceAudioUrl = s;
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void installViewRuntimeHelpers() {
        try {
            String sig = "View.onAttachedToWindow:hush_helpers";
            if (!HOOKED_SIGS.add(sig)) return;
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    View v = (View) param.thisObject;
                    if (v == null || v.getId() == View.NO_ID) return;
                    String name = getResName(v);
                    if (name.isEmpty()) return;

                    // Hide Plus / Verified Upsells
                    if (FeatureFlags.hushHidePlusUpsells) {
                        String low = name.toLowerCase(Locale.US);
                        if (low.contains("aura_upsell") || low.contains("ig_plus_upsell") || low.contains("meta_verified_upsell")) {
                            v.setVisibility(View.GONE);
                            return;
                        }
                    }

                    // Voice Note Download long-press helper
                    if (FeatureFlags.hushVoiceDownload && (name.contains("voice_message") || name.contains("audio_playback") || name.contains("voice_note"))) {
                        v.setOnLongClickListener(view -> {
                            String url = sLastVoiceAudioUrl;
                            if (url == null || url.isEmpty()) {
                                Toast.makeText(view.getContext(), "Tap play on the voice note once, then long-press to download.", Toast.LENGTH_SHORT).show();
                                return true;
                            }
                            enqueueDownload(view.getContext(), url, "ig_voice_" + System.currentTimeMillis() + ".m4a", "Downloading voice note…");
                            return true;
                        });
                    }

                    // Comment Media Save long-press helper (supports IgImageView typedUrl + view tags)
                    if (FeatureFlags.hushCommentMediaSave && v instanceof ImageView
                            && (name.contains("comment_gif") || name.contains("comment_image")
                            || name.contains("comment_media") || name.contains("comment_sticker"))) {
                        v.setOnLongClickListener(view -> {
                            String url = extractImageUrlFromView(view);
                            if (url != null) {
                                String ext = url.toLowerCase(Locale.US).contains(".gif") ? ".gif"
                                        : (url.toLowerCase(Locale.US).contains(".webp") ? ".webp" : ".jpg");
                                enqueueDownload(view.getContext(), url, "ig_comment_" + System.currentTimeMillis() + ext, "Downloading comment media…");
                                return true;
                            }
                            Toast.makeText(view.getContext(), "Comment media URL not loaded yet", Toast.LENGTH_SHORT).show();
                            return true;
                        });
                    }

                    // Chat Preview snippet capture on inbox rows (pulls real recent messages from DirectThreadStoreImpl when available)
                    if (FeatureFlags.hushChatPreview && v instanceof TextView
                            && (name.contains("row_inbox_digest") || name.contains("row_inbox_username"))) {
                        CharSequence cs = ((TextView) v).getText();
                        if (cs != null && cs.length() > 0) {
                            INBOX_PREVIEW_SNIPPETS.put(name + "@" + System.identityHashCode(v.getParent()), cs.toString());
                        }
                        if (v.getParent() instanceof View) {
                            View row = (View) v.getParent();
                            if (row.getTag(0x52455801) == null) {
                                row.setTag(0x52455801, Boolean.TRUE);
                                row.setOnLongClickListener(r -> {
                                    StringBuilder sb = new StringBuilder();
                                    collectTexts(r, sb);
                                    String headerSummary = sb.toString().trim();
                                    String livePreview = buildLiveChatPreview(r, headerSummary);
                                    String display = !livePreview.isEmpty() ? livePreview : headerSummary;
                                    if (display.isEmpty()) return false;
                                    Activity act = sForegroundActivity.get();
                                    if (act != null && !act.isFinishing()) {
                                        new AlertDialog.Builder(act)
                                                .setTitle("Chat Preview (No Seen)")
                                                .setMessage(display)
                                                .setPositiveButton("Close", null)
                                                .show();
                                        return true;
                                    }
                                    return false;
                                });
                            }
                        }
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static String buildLiveChatPreview(View row, String fallbackHeader) {
        try {
            // Try resolving a DirectThreadKey from the row's tag or parent holder
            Object key = findThreadKeyOnObject(row.getTag());
            if (key == null && row.getParent() instanceof View p) {
                key = findThreadKeyOnObject(p.getTag());
            }
            if (key != null) {
                List<me.arshman.igenhancer.mods.rex.RexNativeDirectEngine.NativeMessage> msgs =
                        me.arshman.igenhancer.mods.rex.RexNativeDirectEngine.collectLiveMessages(key, null);
                if (msgs != null && !msgs.isEmpty()) {
                    StringBuilder out = new StringBuilder();
                    if (!fallbackHeader.isEmpty()) out.append(fallbackHeader).append("\n\n── Recent Messages ──\n");
                    int start = Math.max(0, msgs.size() - 8);
                    for (int i = start; i < msgs.size(); i++) {
                        var m = msgs.get(i);
                        if (m.text != null && !m.text.isEmpty()) {
                            out.append(m.isOwn ? "You: " : "• ").append(m.text).append("\n");
                        }
                    }
                    String built = out.toString().trim();
                    if (!built.isEmpty()) return built;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static Object findThreadKeyOnObject(Object obj) {
        if (obj == null) return null;
        if (obj.getClass().getName().contains("DirectThreadKey")) return obj;
        Class<?> c = obj.getClass();
        int checked = 0;
        while (c != null && c != Object.class && checked < 14) {
            for (Field f : c.getDeclaredFields()) {
                if (checked++ >= 14 || Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v != null && v.getClass().getName().contains("DirectThreadKey")) return v;
                } catch (Throwable ignored) {}
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static String extractImageUrlFromView(View view) {
        if (view == null) return null;
        String fromTag = findUrlInObject(view.getTag());
        if (fromTag != null) return fromTag;
        // IgImageView exposes getTypedUrl() / getImageUrl() or holds an ImageUrl field with getUrl()
        for (String getter : new String[]{"getTypedUrl", "getImageUrl", "getUrl"}) {
            try {
                Method m = view.getClass().getMethod(getter);
                Object res = m.invoke(view);
                String u = extractUrlFromCandidate(res);
                if (u != null) return u;
            } catch (Throwable ignored) {}
        }
        Class<?> cls = view.getClass();
        while (cls != null && cls != View.class && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    String u = extractUrlFromCandidate(f.get(view));
                    if (u != null) return u;
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private static String extractUrlFromCandidate(Object obj) {
        if (obj == null) return null;
        if (obj instanceof String s && isHttpUrl(s)) return s;
        String cn = obj.getClass().getName();
        if (cn.startsWith("android.") || cn.startsWith("java.")) return null;
        try {
            Method getUrl = obj.getClass().getMethod("getUrl");
            Object u = getUrl.invoke(obj);
            if (u instanceof String s && isHttpUrl(s)) return s;
        } catch (Throwable ignored) {}
        return findUrlInObject(obj);
    }

    private static void collectTexts(View v, StringBuilder sb) {
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(t);
            }
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTexts(vg.getChildAt(i), sb);
            }
        }
    }

    private static String getResName(View v) {
        try {
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isHttpUrl(String s) {
        return s != null && (s.startsWith("http://") || s.startsWith("https://"));
    }

    private static String findUrlInObject(Object obj) {
        if (obj == null) return null;
        if (obj instanceof String && isHttpUrl((String) obj)) return (String) obj;
        String cls = obj.getClass().getName();
        if (cls.startsWith("android.") || cls.startsWith("java.")) return null;
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v instanceof String && isHttpUrl((String) v)) return (String) v;
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    public static void enqueueDownload(Context ctx, String url, String fileName, String toastMsg) {
        try {
            DownloadManager dm = (DownloadManager) ctx.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle(fileName);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "IgEnhancer/" + fileName);
            dm.enqueue(req);
            getMainHandler().post(() -> Toast.makeText(ctx, toastMsg, Toast.LENGTH_SHORT).show());
        } catch (Throwable t) {
            ModuleLog.line("(HushGram | Download): ❌ " + t.getMessage());
        }
    }
}
