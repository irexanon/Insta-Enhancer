package me.arshman.igenhancer.mods.hollowify;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.mods.ghost.GhostDMMarkAsReadHook;
import me.arshman.igenhancer.mods.ghost.GhostStorySeenHook;
import me.arshman.igenhancer.mods.media.PostDownloadContextMenuHook;
import me.arshman.igenhancer.mods.media.ReelDownloadHook;
import me.arshman.igenhancer.mods.media.StoryDownloadHook;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native LSPosed / Xposed implementation of the remaining Hollowify v1.0.4-ig-v457
 * Instagram extensions: Unlimited Replays, Confirm Refresh, Feed Videos Start With Sound,
 * Hide Suggested For You, DM Any File Upload, DM Context Menu, Story Mark Seen / Repost,
 * Custom Story Emoji Reactions, Reel Thumbnail Download, Reel/DM Control Modes, and Nav Order/Default Tab.
 * Strictly flag-gated: installs zero hooks when all toggles are OFF.
 */
public class HollowifyV457ExtrasHooks {

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();
    private static volatile boolean sDefaultTabApplied = false;

    public static boolean needsAnyHook() {
        return FeatureFlags.enableUnlimitedReplays
                || FeatureFlags.enableConfirmRefresh
                || FeatureFlags.feedVideosStartWithSound
                || FeatureFlags.hideSuggestedForYouInFeed
                || FeatureFlags.sendCustomEmojiReactionsToStory
                || FeatureFlags.moreOptionsOnPost
                || FeatureFlags.enableStoryMarkSeenButton
                || FeatureFlags.enableStoryRepostButton
                || FeatureFlags.enableReelThumbnailDownload
                || FeatureFlags.enableDmContextMenuOptions
                || FeatureFlags.enableDmAnyFileUpload
                || "like_long_press".equals(FeatureFlags.reelDownloadControlMode)
                || "both".equals(FeatureFlags.reelDownloadControlMode)
                || "hold_gallery".equals(FeatureFlags.dmMarkSeenControlMode)
                || (FeatureFlags.enableNavigationTabCustomization
                && FeatureFlags.navigationDefaultTab != null
                && !"home".equalsIgnoreCase(FeatureFlags.navigationDefaultTab));
    }

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        if (!needsAnyHook()) return;

        if (FeatureFlags.enableUnlimitedReplays) {
            installUnlimitedReplaysHooks(bridge, classLoader);
        }
        if (FeatureFlags.enableConfirmRefresh) {
            installConfirmRefreshHooks(bridge, classLoader);
        }
        if (FeatureFlags.feedVideosStartWithSound) {
            installFeedVideosStartWithSoundHook(bridge, classLoader);
        }
        if (FeatureFlags.enableDmAnyFileUpload) {
            installDmAnyFileUploadHook();
        }
        if (needsViewHook()) {
            installExtraViewHooks();
        }
    }

    private static boolean needsViewHook() {
        return FeatureFlags.hideSuggestedForYouInFeed
                || FeatureFlags.sendCustomEmojiReactionsToStory
                || FeatureFlags.moreOptionsOnPost
                || FeatureFlags.enableStoryMarkSeenButton
                || FeatureFlags.enableStoryRepostButton
                || FeatureFlags.enableReelThumbnailDownload
                || FeatureFlags.enableDmContextMenuOptions
                || "like_long_press".equals(FeatureFlags.reelDownloadControlMode)
                || "both".equals(FeatureFlags.reelDownloadControlMode)
                || "hold_gallery".equals(FeatureFlags.dmMarkSeenControlMode)
                || (FeatureFlags.enableNavigationTabCustomization
                && FeatureFlags.navigationDefaultTab != null
                && !"home".equalsIgnoreCase(FeatureFlags.navigationDefaultTab));
    }

    // ── 1. Unlimited Replays for View-Once / Replay Media ───────────────────

    private void installUnlimitedReplaysHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            int hooked = 0;
            // A. Legacy replay_expiring_at_us anchor
            List<MethodData> hits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("replay_expiring_at_us")));
            for (MethodData md : hits) {
                if (hooked >= 8) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":unlimited_replays";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    Class<?> rt = m.getReturnType();
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.enableUnlimitedReplays) return;
                            if (rt == boolean.class || rt == Boolean.class) {
                                param.setResult(Boolean.TRUE);
                            }
                            zeroReplayFields(param.thisObject);
                            if (param.getResult() != null && param.getResult() != param.thisObject) {
                                zeroReplayFields(param.getResult());
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }

            // B. Verified IG v457 expiring_media_client_seen_count JSON parser (e.g. X.03eD.unsafeParseFromJson)
            List<MethodData> expiringHits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .name("unsafeParseFromJson")
                            .usingStrings("expiring_media_client_seen_count")));
            for (MethodData md : expiringHits) {
                if (hooked >= 12) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":unlimited_replays_expiring_json";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.enableUnlimitedReplays) return;
                            Object parsed = param.getResult();
                            if (parsed == null) return;
                            zeroReplayFields(parsed);
                            if (!FeatureFlags.permanentViewMode) {
                                rewriteOnceToReplayable(parsed);
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }

            // C. Verified IG v457 archived_media_timestamp + view_mode getter
            List<MethodData> viewModeHits = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("archived_media_timestamp", "view_mode")
                            .paramCount(1)));
            for (MethodData md : viewModeHits) {
                if (hooked >= 16) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getReturnType() != String.class) continue;
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":1:unlimited_replays_view_mode";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.enableUnlimitedReplays || FeatureFlags.permanentViewMode) return;
                            if (param.getResult() instanceof String mode && "once".equalsIgnoreCase(mode)) {
                                param.setResult("replayable");
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Hollowify | UnlimitedReplays): ✅ Hooked " + hooked + " replay handlers");
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | UnlimitedReplays): ⚠️ " + t.getMessage());
        }
    }

    private static void zeroReplayFields(Object obj) {
        if (obj == null) return;
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            String n = f.getName().toLowerCase(Locale.US);
            if ((n.contains("replay") || n.contains("seen_count") || n.contains("seencount"))
                    && (f.getType() == int.class || f.getType() == Integer.class)) {
                try {
                    f.setAccessible(true);
                    if (f.getType() == int.class) f.setInt(obj, 0);
                    else f.set(obj, 0);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void rewriteOnceToReplayable(Object obj) {
        if (obj == null) return;
        for (Field f : obj.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(obj);
                if (v instanceof String s && "once".equalsIgnoreCase(s)) {
                    f.set(obj, "replayable");
                }
            } catch (Throwable ignored) {}
        }
    }

    // ── 2. Confirm Before Refresh (Feed / Reels / Both) ─────────────────────

    private void installConfirmRefreshHooks(DexKitBridge bridge, ClassLoader classLoader) {
        List<String> refreshClasses = Arrays.asList(
                "com.instagram.ui.widget.refresh.IgSwipeRefreshLayout",
                "instagram.features.clips.viewer.ui.ClipsSwipeRefreshLayout",
                "instagram.features.clips.viewer.ui.HomecomingSwipeRefreshLayout",
                "androidx.swiperefreshlayout.widget.SwipeRefreshLayout",
                "com.instagram.ui.widget.refresh.RefreshableNestedScrollingParent"
        );
        int count = 0;
        for (String clsName : refreshClasses) {
            try {
                Class<?> cls = Class.forName(clsName, false, classLoader);
                // Walk superclass chain: on IG v457, IgSwipeRefreshLayout extends obfuscated X.060N
                // which declares setOnRefreshListener(X.0Mtm).
                Class<?> cur = cls;
                while (cur != null && cur != Object.class && !cur.getName().startsWith("android.view.")) {
                    for (Method m : cur.getDeclaredMethods()) {
                        String mn = m.getName();
                        boolean isRefreshSetter = "setOnRefreshListener".equals(mn)
                                || ("setListener".equals(mn) && cur.getName().endsWith("RefreshableNestedScrollingParent"));
                        if (!isRefreshSetter || m.getParameterTypes().length != 1) continue;
                        Class<?> iface = m.getParameterTypes()[0];
                        if (!iface.isInterface()) continue;
                        String sig = cur.getName() + "." + mn + ":confirm_refresh";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Object original = param.args[0];
                                if (original == null || Proxy.isProxyClass(original.getClass())) return;
                                param.args[0] = wrapRefreshListener(param.thisObject, original, iface);
                            }
                        });
                        count++;
                    }
                    cur = cur.getSuperclass();
                }
            } catch (Throwable ignored) {}
        }
        if (bridge != null) {
            try {
                List<MethodData> dexHits = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .name("setOnRefreshListener")
                                .returnType(void.class)
                                .paramCount(1)));
                for (MethodData md : dexHits) {
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        Class<?> iface = m.getParameterTypes()[0];
                        if (!iface.isInterface()) continue;
                        String sig = m.getDeclaringClass().getName() + ".setOnRefreshListener:confirm_refresh";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Object original = param.args[0];
                                if (original == null || Proxy.isProxyClass(original.getClass())) return;
                                param.args[0] = wrapRefreshListener(param.thisObject, original, iface);
                            }
                        });
                        count++;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        ModuleLog.line("(Hollowify | ConfirmRefresh): ✅ Hooked " + count + " refresh layouts");
    }

    private static Object wrapRefreshListener(Object hostView, Object original, Class<?> listenerInterface) {
        return Proxy.newProxyInstance(
                listenerInterface.getClassLoader(),
                new Class<?>[]{listenerInterface},
                (proxy, method, args) -> {
                    // On IG v457, the refresh callback interface (X.0Mtm / X.0qke) obfuscates
                    // onRefresh() to GEK()V. Intercept any 0-arg void method declared on the interface.
                    boolean isRefreshTrigger = method.getDeclaringClass() == listenerInterface
                            && method.getReturnType() == void.class
                            && method.getParameterCount() == 0;
                    if (!FeatureFlags.enableConfirmRefresh || !isRefreshTrigger) {
                        return args != null ? method.invoke(original, args) : method.invoke(original);
                    }
                    String hostName = hostView != null ? hostView.getClass().getName().toLowerCase(Locale.US) : "";
                    boolean isReelsHost = hostName.contains("clips") || hostName.contains("homecoming");
                    String scope = FeatureFlags.confirmRefreshScope != null ? FeatureFlags.confirmRefreshScope : "both";
                    if ("feed".equals(scope) && isReelsHost) {
                        return args != null ? method.invoke(original, args) : method.invoke(original);
                    }
                    if ("reels".equals(scope) && !isReelsHost) {
                        return args != null ? method.invoke(original, args) : method.invoke(original);
                    }

                    Context ctx = (hostView instanceof View) ? ((View) hostView).getContext() : null;
                    if (ctx == null) {
                        return args != null ? method.invoke(original, args) : method.invoke(original);
                    }

                    // Stop spinner immediately while user decides
                    stopRefreshSpinner(hostView);
                    MAIN_HANDLER.post(() -> {
                        try {
                            new AlertDialog.Builder(ctx)
                                    .setTitle("Refresh " + (isReelsHost ? "Reels" : "Feed") + "?")
                                    .setMessage("Confirm pull-to-refresh to avoid losing your scroll position.")
                                    .setPositiveButton("Refresh", (d, w) -> {
                                        try {
                                            if (args != null) method.invoke(original, args);
                                            else method.invoke(original);
                                        } catch (Throwable ignored) {}
                                    })
                                    .setNegativeButton("Cancel", null)
                                    .show();
                        } catch (Throwable ignored) {}
                    });
                    return null;
                }
        );
    }

    private static void stopRefreshSpinner(Object hostView) {
        if (hostView == null) return;
        try {
            Method setRefreshing = hostView.getClass().getMethod("setRefreshing", boolean.class);
            setRefreshing.invoke(hostView, false);
        } catch (Throwable ignored) {}
    }

    // ── 3. Feed Videos Start With Sound ─────────────────────────────────────

    // Tracks player instances whose initial auto-mute (0f) has already been lifted to 1.0f,
    // so an explicit subsequent user mute tap still mutes normally.
    private static final java.util.Map<Object, Boolean> sPlayerInitialUnmuted =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private void installFeedVideosStartWithSoundHook(DexKitBridge bridge, ClassLoader classLoader) {
        try {
            String sig = "AudioManager.isStreamMute:feed_sound";
            if (HOOKED_SIGS.add(sig)) {
                XposedHelpers.findAndHookMethod(AudioManager.class, "isStreamMute", int.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (FeatureFlags.feedVideosStartWithSound && Integer.valueOf(AudioManager.STREAM_MUSIC).equals(param.args[0])) {
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
            }
            // Prevent initial 0f mute on MediaPlayer when feed video starts
            String mpSig = "MediaPlayer.setVolume:feed_sound";
            if (HOOKED_SIGS.add(mpSig)) {
                XposedHelpers.findAndHookMethod(android.media.MediaPlayer.class, "setVolume",
                        float.class, float.class, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.feedVideosStartWithSound) return;
                                float l = (Float) param.args[0];
                                float r = (Float) param.args[1];
                                if (l == 0f && r == 0f && sPlayerInitialUnmuted.put(param.thisObject, Boolean.TRUE) == null) {
                                    param.args[0] = 1.0f;
                                    param.args[1] = 1.0f;
                                }
                            }
                        });
            }
            // Verified IG v457 HeroServicePlayer.setVolume(float) (e.g. X.06Wz.A2T(float)V)
            int heroHooked = 0;
            if (bridge != null) {
                try {
                    for (MethodData md : bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create()
                                    .usingStrings("HeroServicePlayer.setVolume")
                                    .returnType(void.class)
                                    .paramTypes(float.class)))) {
                        try {
                            Method m = md.getMethodInstance(classLoader);
                            String hSig = m.getDeclaringClass().getName() + "." + m.getName() + ":hero_v457_sound";
                            if (!HOOKED_SIGS.add(hSig)) continue;
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.feedVideosStartWithSound) return;
                                    if (param.args.length >= 1 && param.args[0] instanceof Float f && f == 0f) {
                                        if (sPlayerInitialUnmuted.put(param.thisObject, Boolean.TRUE) == null) {
                                            param.args[0] = 1.0f;
                                        }
                                    }
                                }
                            });
                            heroHooked++;
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
            }
            // Legacy HeroPlayer / IgHeroPlayer fallback for older IG builds
            for (String heroClsName : Arrays.asList(
                    "com.facebook.video.heroplayer.ipc.HeroPlayer",
                    "com.instagram.video.player.hero.IgHeroPlayer")) {
                try {
                    Class<?> cls = Class.forName(heroClsName, false, classLoader);
                    for (Method m : cls.getDeclaredMethods()) {
                        if ("setVolume".equals(m.getName()) && m.getParameterTypes().length >= 1
                                && m.getParameterTypes()[0] == float.class) {
                            String hSig = cls.getName() + ".setVolume:" + m.getParameterTypes().length + ":feed_sound";
                            if (!HOOKED_SIGS.add(hSig)) continue;
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.feedVideosStartWithSound) return;
                                    if (param.args[0] instanceof Float f && f == 0f) {
                                        if (param.args.length >= 2 && param.args[1] instanceof String reason
                                                && reason.toLowerCase(Locale.US).contains("user")) {
                                            return;
                                        }
                                        if (sPlayerInitialUnmuted.put(param.thisObject, Boolean.TRUE) == null) {
                                            param.args[0] = 1.0f;
                                        }
                                    }
                                }
                            });
                            heroHooked++;
                        }
                    }
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Hollowify | FeedSound): ✅ Hooked " + heroHooked + " HeroPlayer volume target(s)");
        } catch (Throwable ignored) {}
    }

    // ── 4. DM Any File Upload (MIME wildcard override on document picker) ───

    private void installDmAnyFileUploadHook() {
        try {
            String sig = "Intent.setType:dm_any_file";
            if (!HOOKED_SIGS.add(sig)) return;
            XposedHelpers.findAndHookMethod(Intent.class, "setType", String.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.enableDmAnyFileUpload) return;
                    Intent self = (Intent) param.thisObject;
                    String action = self.getAction();
                    if (Intent.ACTION_GET_CONTENT.equals(action) || Intent.ACTION_OPEN_DOCUMENT.equals(action)) {
                        param.args[0] = "*/*";
                    }
                }
            });
            ModuleLog.line("(Hollowify | DmAnyFile): ✅ Wildcard picker hook active");
        } catch (Throwable ignored) {}
    }

    // ── 5. View-Level Extras (Suggested For You, Story/DM/Reel Controls, Default Tab) ──

    private void installExtraViewHooks() {
        try {
            String sig = "View.onAttachedToWindow:hollowify_v457_extras";
            if (!HOOKED_SIGS.add(sig)) return;
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    View v = (View) param.thisObject;
                    if (v == null) return;

                    // Hide "Suggested for you" banner label safely — never collapse a RecyclerView,
                    // Litho ComponentHost, or tall container (which previously wiped out the whole feed!).
                    if (FeatureFlags.hideSuggestedForYouInFeed && v instanceof TextView) {
                        CharSequence txt = ((TextView) v).getText();
                        if (txt != null && "suggested for you".equalsIgnoreCase(txt.toString().trim())) {
                            v.setVisibility(View.GONE);
                            android.view.ViewParent p = v.getParent();
                            if (p instanceof ViewGroup pv
                                    && !(pv instanceof androidx.recyclerview.widget.RecyclerView)
                                    && !(pv instanceof android.widget.AbsListView)
                                    && !(pv instanceof android.widget.ScrollView)
                                    && !pv.getClass().getName().contains("Litho")
                                    && !pv.getClass().getName().contains("ComponentHost")
                                    && !pv.getClass().getName().contains("Refresh")
                                    && pv.getChildCount() <= 3
                                    && pv.getHeight() > 0
                                    && pv.getHeight() <= (int) (72 * v.getResources().getDisplayMetrics().density)) {
                                pv.setVisibility(View.GONE);
                            }
                            return;
                        }
                    }

                    if (v.getId() == View.NO_ID) return;
                    String resName = "";
                    try {
                        resName = v.getResources().getResourceEntryName(v.getId());
                    } catch (Throwable ignored) {
                        return;
                    }

                    // Default Startup Tab when Nav Customization is active
                    if (FeatureFlags.enableNavigationTabCustomization
                            && !sDefaultTabApplied
                            && FeatureFlags.navigationDefaultTab != null
                            && !"home".equalsIgnoreCase(FeatureFlags.navigationDefaultTab)) {
                        String want = FeatureFlags.navigationDefaultTab.toLowerCase(Locale.US);
                        if (matchesNavTabRes(resName, want)) {
                            sDefaultTabApplied = true;
                            v.postDelayed(v::performClick, 350L);
                        }
                    }

                    // Reel Download via Like Button Long-Press (invokes real ReelDownloadHook)
                    if (("like_long_press".equals(FeatureFlags.reelDownloadControlMode)
                            || "both".equals(FeatureFlags.reelDownloadControlMode))
                            && (resName.contains("clips_ufi_like") || resName.contains("clips_like") || resName.equals("like_button"))) {
                        v.setOnLongClickListener(btn -> ReelDownloadHook.downloadLastReel(btn.getContext()));
                    }

                    // Reel Thumbnail Download via Reel Share/More long-press (also injected in Reel 3-dot menu)
                    if (FeatureFlags.enableReelThumbnailDownload
                            && (resName.contains("clips_ufi_more") || resName.contains("clips_ufi_share")
                            || resName.contains("clips_overflow") || resName.contains("clips_share"))) {
                        v.setOnLongClickListener(btn -> {
                            boolean ok = ReelDownloadHook.downloadLastReelThumbnail(btn.getContext());
                            if (!ok) {
                                Toast.makeText(btn.getContext(), "Tap Reel 3-dot menu → Download Thumbnail", Toast.LENGTH_SHORT).show();
                            }
                            return true;
                        });
                    }

                    // More Options on Post via Post overflow long-press (also expands IG simplified sheet allowlist)
                    if (FeatureFlags.moreOptionsOnPost
                            && (resName.equals("feed_more_button_stub") || resName.equals("button_overflow")
                            || resName.equals("media_option_button") || resName.contains("feed_more_button"))) {
                        v.setOnLongClickListener(btn -> PostDownloadContextMenuHook.openMoreOptionsSheet(btn.getContext()));
                    }

                    // DM Mark Seen via Hold Gallery Button (invokes real GhostDMMarkAsReadHook seen sender!)
                    if ("hold_gallery".equals(FeatureFlags.dmMarkSeenControlMode)
                            && (resName.contains("row_thread_composer_button_gallery") || resName.contains("composer_gallery"))) {
                        v.setOnLongClickListener(btn -> {
                            GhostDMMarkAsReadHook.triggerSeenLogic(btn);
                            return true;
                        });
                    }

                    // DM Context Menu Quick Copy on message bubbles
                    if (FeatureFlags.enableDmContextMenuOptions && v instanceof TextView
                            && (resName.contains("direct_text_message_text_view") || resName.contains("message_text"))) {
                        v.setOnLongClickListener(tv -> {
                            CharSequence msg = ((TextView) tv).getText();
                            if (msg == null || msg.length() == 0) return false;
                            ClipboardManager cm = (ClipboardManager) tv.getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("DM Message", msg));
                                Toast.makeText(tv.getContext(), "Copied DM message", Toast.LENGTH_SHORT).show();
                            }
                            return false; // allow IG's native reaction/menu sheet to open as well
                        });
                    }

                    // Story Custom Emoji Reaction Picker (long-press quick reaction bar -> injects & sends directly via Story reply composer)
                    if (FeatureFlags.sendCustomEmojiReactionsToStory
                            && (resName.contains("quick_reaction") || resName.contains("reel_viewer_emoji"))) {
                        v.setOnLongClickListener(btn -> {
                            Context ctx = btn.getContext();
                            EditText input = new EditText(ctx);
                            input.setHint("Type any emoji (e.g. 🔥, 👑, 💀)");
                            new AlertDialog.Builder(ctx)
                                    .setTitle("Send Custom Story Emoji")
                                    .setView(input)
                                    .setPositiveButton("Send", (d, w) -> {
                                        String em = input.getText().toString().trim();
                                        if (em.isEmpty()) return;
                                        if (!sendCustomStoryEmojiDirectly(btn.getRootView(), em)) {
                                            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Emoji", em));
                                            Toast.makeText(ctx, "Replies closed on this story — copied " + em + " to clipboard", Toast.LENGTH_SHORT).show();
                                        } else {
                                            Toast.makeText(ctx, "Sent " + em, Toast.LENGTH_SHORT).show();
                                        }
                                    })
                                    .setNegativeButton("Cancel", null)
                                    .show();
                            return true;
                        });
                    }

                    // Story Manual Mark Seen / Story Repost helper on Story overflow long-press (also injected into Story 3-dot menu)
                    if ((FeatureFlags.enableStoryMarkSeenButton || FeatureFlags.enableStoryRepostButton)
                            && (resName.contains("reel_viewer_overflow") || resName.contains("story_more_button"))) {
                        v.setOnLongClickListener(btn -> {
                            Context ctx = btn.getContext();
                            java.util.List<String> labels = new java.util.ArrayList<>();
                            java.util.List<Runnable> actions = new java.util.ArrayList<>();
                            if (FeatureFlags.enableStoryMarkSeenButton) {
                                labels.add("Mark This Story Seen");
                                actions.add(() -> {
                                    boolean sent = GhostStorySeenHook.sendLastBlockedStorySeen();
                                    HollowifyParityHooks.notifyStoryInteraction();
                                    Toast.makeText(ctx,
                                            sent ? "Story marked as seen" : "Story seen armed (Ghost Story Seen is OFF or already seen)",
                                            Toast.LENGTH_SHORT).show();
                                });
                            }
                            if (FeatureFlags.enableStoryRepostButton) {
                                labels.add("Repost Story to My Story");
                                actions.add(() -> {
                                    if (!StoryDownloadHook.repostLastStory(ctx)) {
                                        Toast.makeText(ctx, "Tap Story 3-dot menu → Repost Story", Toast.LENGTH_SHORT).show();
                                    }
                                });
                            }
                            if (labels.isEmpty()) return false;
                            new AlertDialog.Builder(ctx)
                                    .setTitle("Story Quick Actions")
                                    .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                                    .show();
                            return true;
                        });
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    /** Finds the live Story reply EditText + Send button in the Story viewer hierarchy and sends the emoji natively. */
    private static boolean sendCustomStoryEmojiDirectly(View root, String emoji) {
        if (root == null || emoji == null || emoji.isEmpty()) return false;
        try {
            EditText composer = findVisibleStoryComposer(root);
            if (composer == null) return false;
            composer.setText(emoji);
            composer.setSelection(emoji.length());
            View sendBtn = findVisibleStorySendButton(root);
            if (sendBtn != null) {
                sendBtn.postDelayed(sendBtn::performClick, 80L);
                return true;
            }
            // If send button appears only after focus, request focus and retry once
            composer.requestFocus();
            composer.postDelayed(() -> {
                View delayedSend = findVisibleStorySendButton(root);
                if (delayedSend != null) delayedSend.performClick();
            }, 140L);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static EditText findVisibleStoryComposer(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        if (v instanceof EditText et) {
            String n = safeEntryName(et);
            if (n.contains("message_composer") || n.contains("reel_viewer") || n.contains("reply") || n.contains("composer")) {
                return et;
            }
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                EditText found = findVisibleStoryComposer(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findVisibleStorySendButton(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return null;
        String n = safeEntryName(v);
        if (v.isClickable() && (n.contains("send_button") || n.contains("composer_send") || n.contains("message_send"))) {
            return v;
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findVisibleStorySendButton(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String safeEntryName(View v) {
        if (v == null || v.getId() == View.NO_ID) return "";
        try {
            return v.getResources().getResourceEntryName(v.getId()).toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean matchesNavTabRes(String resName, String tabKey) {
        String low = resName.toLowerCase(Locale.US);
        switch (tabKey) {
            case "search": return low.contains("search_tab");
            case "reels": return low.contains("clips_tab") || low.contains("reels_tab");
            case "create": return low.contains("creation_tab") || low.contains("camera_tab");
            case "direct": return low.contains("direct_tab");
            case "profile": return low.contains("profile_tab");
            default: return low.contains("feed_tab");
        }
    }
}
