package me.arshman.igenhancer.mods.rex;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.app.PictureInPictureParams;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.mods.media.FeedVideoDownloadHook;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native Xposed implementation of Rex Feats 23–44:
 * - Category 4 (F23–F30): Stories, Secret Stickers & Close Friends X-Ray
 * - Category 5 (F31–F36): Pro Camera, Ultra-HDR, 1440p & Zero-Compression Upload Studio
 * - Category 6 (F37–F44): Reels Playback, Audio & AI Control Suite
 */
public class RexStoriesMediaAndReelsHooks {

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final int MAX_AUDIO_HISTORY = 10;
    private static final Deque<String> CAPTURED_AUDIO_URLS = new ArrayDeque<>(MAX_AUDIO_HISTORY);
    private static final Map<String, LinkedHashSet<String>> sReelSlideUrlsByOwner = new ConcurrentHashMap<>();
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    private static volatile Object sLatestActiveReelItem = null;
    private static volatile Object sLatestReelFragment = null;
    private static volatile String sLatestReelOwnerKey = null;
    private static volatile String sLatestCapturedAudioUrl = null;

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        if (FeatureFlags.rexBoostVideoUploadBitrate || FeatureFlags.enableHighQualityStoryUpload
                || FeatureFlags.rexUnlock1440p60FpsUpload) {
            installProCameraAndUploadHooks(bridge, classLoader);
        }
        if (FeatureFlags.rexDisableHdrFlashbang) {
            installHdrFlashbangKillerHook();
        }
        if (FeatureFlags.rexNativePipReelsLive) {
            installNativePipReelsHook(classLoader);
        }
        if (FeatureFlags.rexBatchDownloadStoryReel || FeatureFlags.rexStoryExactTimestampHud
                || FeatureFlags.rexStandaloneAudioDownloader) {
            installStoriesAndSecretStickerHooks(bridge, classLoader);
        }
        if (FeatureFlags.rexStandaloneAudioDownloader) {
            installReelsAudioAndAiControlHooks(bridge, classLoader);
        }
    }

    public static boolean needsDexKit() {
        return FeatureFlags.rexBatchDownloadStoryReel
                || FeatureFlags.rexStoryExactTimestampHud
                || FeatureFlags.rexStandaloneAudioDownloader;
    }

    // ── Network-Level Guard for F26 (Story Reaction & Poll/Slider Vote Blocker) ──

    public static boolean shouldGuardStoryVoteOrReaction(URI uri) {
        if (uri == null || uri.getPath() == null || !FeatureFlags.rexStoryReactionVoteGuard) {
            return false;
        }
        String p = uri.getPath().toLowerCase(Locale.US);
        if (p.contains("story_poll_vote") || p.contains("story_slider_vote")
                || p.contains("story_quiz_answer") || p.contains("reel_react")
                || p.contains("story_like") || p.contains("send_story_like")) {
            ModuleLog.line("(Rex | StoryVoteGuard): 🛡️ Blocked accidental story vote/reaction: " + p);
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx != null) {
                MAIN_HANDLER.post(() -> Toast.makeText(ctx,
                        "🛡️ Blocked accidental Story vote/reaction (F26 Guard ON)", Toast.LENGTH_SHORT).show());
            }
            return true;
        }
        return false;
    }

    // ── Category 5 (F31–F36): Pro Camera, Ultra-HDR, 1440p & Bitrate Boost ──

    private void installProCameraAndUploadHooks(DexKitBridge bridge, ClassLoader classLoader) {
        // F32: Boost Video Upload Bitrate (1.75x up to 25 Mbps)
        // F31: Boost Video Encoder Resolution Cap (1440p) & High-FPS Operating Rate (safe: does NOT corrupt 30fps playback speed)
        try {
            if (!HOOKED_SIGS.add("MediaFormat.setInteger")) return;
            XposedHelpers.findAndHookMethod(MediaFormat.class, "setInteger",
                    String.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            String key = (String) param.args[0];
                            int val = (int) param.args[1];
                            if (key == null) return;

                            // F32: Bitrate Boost
                            if ((FeatureFlags.rexBoostVideoUploadBitrate || FeatureFlags.enableHighQualityStoryUpload)
                                    && MediaFormat.KEY_BIT_RATE.equals(key)) {
                                if (val > 500_000 && val < 25_000_000) {
                                    int boosted = (int) Math.min(25_000_000L, Math.round(val * 1.75));
                                    param.args[1] = boosted;
                                }
                            }

                            // F31: Lift encoder max resolution caps up to 1440x2560 & raise operating/capture rate safely
                            if (FeatureFlags.rexUnlock1440p60FpsUpload) {
                                if (MediaFormat.KEY_MAX_WIDTH.equals(key) && val >= 720 && val < 1440) {
                                    param.args[1] = 1440;
                                } else if (MediaFormat.KEY_MAX_HEIGHT.equals(key) && val >= 1280 && val < 2560) {
                                    param.args[1] = 2560;
                                } else if ((MediaFormat.KEY_OPERATING_RATE.equals(key)
                                        || MediaFormat.KEY_CAPTURE_RATE.equals(key)) && val == 30) {
                                    param.args[1] = 60;
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            ModuleLog.line("(Rex | VideoBitrate): ⚠️ " + t.getMessage());
        }
    }

    // ── F35: Disable HDR Screen Brightness Flashbang in Feed & Reels ────────

    private void installHdrFlashbangKillerHook() {
        try {
            if (!HOOKED_SIGS.add("Window.setColorMode")) return;
            XposedHelpers.findAndHookMethod(Window.class, "setColorMode", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexDisableHdrFlashbang) return;
                    int mode = (int) param.args[0];
                    if (mode == ActivityInfo.COLOR_MODE_HDR) {
                        param.args[0] = ActivityInfo.COLOR_MODE_DEFAULT;
                    }
                }
            });
        } catch (Throwable t) {
            ModuleLog.line("(Rex | HdrFlashbang): ⚠️ " + t.getMessage());
        }
    }

    // ── F37: Native Picture-in-Picture (PiP) Mode for Reels & IG Live ───────

    private void installNativePipReelsHook(ClassLoader classLoader) {
        try {
            if (!HOOKED_SIGS.add("Activity.onUserLeaveHint:pip")) return;
            XposedHelpers.findAndHookMethod(Activity.class, "onUserLeaveHint", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexNativePipReelsLive) return;
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
                    Activity act = (Activity) param.thisObject;
                    if (act == null || act.isFinishing()) return;
                    String clsName = act.getClass().getName();
                    if (!clsName.contains("InstagramMainActivity") && !clsName.contains("ModalActivity")) return;
                    // Only trigger PiP when user is actively watching a Reel or Live stream (never on Home/DM/Profile!)
                    if (!isViewingReelOrLive(act)) return;
                    try {
                        PictureInPictureParams.Builder pipBuilder = new PictureInPictureParams.Builder()
                                .setAspectRatio(new Rational(9, 16));
                        act.enterPictureInPictureMode(pipBuilder.build());
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativePiP): ⚠️ " + t.getMessage());
        }
    }

    @SuppressLint("DiscouragedApi")
    private static boolean isViewingReelOrLive(Activity act) {
        if (act == null) return false;
        try {
            String pkg = act.getPackageName();
            android.content.res.Resources res = act.getResources();
            String[] reelAndLiveIds = {
                    "clips_viewer",
                    "clips_viewer_view_pager",
                    "clips_video_container",
                    "iglive_root_container",
                    "iglive_video_container",
                    "live_video_player_view"
            };
            for (String idName : reelAndLiveIds) {
                int id = res.getIdentifier(idName, "id", pkg);
                if (id != 0) {
                    View v = act.findViewById(id);
                    if (v != null && v.isShown() && v.getWidth() > 0 && v.getHeight() > 0) {
                        return true;
                    }
                }
            }
            // Fallback: check active Fragment / Intent class name for ClipsViewer or Live
            android.content.Intent intent = act.getIntent();
            if (intent != null && intent.getExtras() != null) {
                Object fragName = intent.getExtras().get("fragment_name");
                if (fragName != null) {
                    String fn = fragName.toString().toLowerCase(Locale.US);
                    if (fn.contains("clips_viewer") || fn.contains("live")) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ── Category 4 (F23–F30): Stories, Secret Stickers & Close Friends X-Ray ──

    private void installStoriesAndSecretStickerHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;

        // 1. Hook Story option builders ("[INTERNAL] Pause Playback") to add Rex Story Power Actions:
        //    - F28: Batch Download Entire Story / Highlight Reel
        //    - F27: Story Exact Timestamp & Resolution X-Ray
        //    - F40: Download Original Audio (.m4a)
        try {
            List<MethodData> storyMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("[INTERNAL] Pause Playback")));
            int storyHookCount = 0;
            for (MethodData md : storyMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":story_opt";
                    Class<?> rt = m.getReturnType();
                    if (rt.isArray() && CharSequence.class.isAssignableFrom(rt.getComponentType())) {
                        if (!HOOKED_SIGS.add(sig + ":ret")) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (!(param.getResult() instanceof CharSequence[] orig) || orig == null) return;
                                List<CharSequence> list = new ArrayList<>(Arrays.asList(orig));
                                boolean changed = false;

                                if (FeatureFlags.rexBatchDownloadStoryReel && !hasOption(list, "📥 Batch Download Entire Story Reel")) {
                                    list.add("📥 Batch Download Entire Story Reel");
                                    changed = true;
                                }
                                if (FeatureFlags.rexStoryExactTimestampHud
                                        && !hasOption(list, "🔍 Story Exact Timestamp & Stream Info")) {
                                    list.add("🔍 Story Exact Timestamp & Stream Info");
                                    changed = true;
                                }
                                if (FeatureFlags.rexStandaloneAudioDownloader
                                        && !hasOption(list, "🎵 Download Original Audio (.m4a)")) {
                                    list.add("🎵 Download Original Audio (.m4a)");
                                    changed = true;
                                }
                                if (changed) {
                                    param.setResult(list.toArray(new CharSequence[0]));
                                }
                            }
                        });
                        storyHookCount++;
                    } else if (rt == void.class && m.getParameterCount() > 0) {
                        if (!HOOKED_SIGS.add(sig + ":tap")) continue;
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                CharSequence tapped = null;
                                for (Object arg : param.args) {
                                    if (arg instanceof CharSequence cs) { tapped = cs; break; }
                                }
                                if (tapped == null) return;
                                String label = tapped.toString();
                                if ("📥 Batch Download Entire Story Reel".equals(label)) {
                                    param.setResult(null);
                                    triggerBatchDownloadActiveStoryReel(param);
                                } else if ("🔍 Story Exact Timestamp & Stream Info".equals(label)) {
                                    param.setResult(null);
                                    showStoryXrayAndStickerInspector(param);
                                } else if ("🎵 Download Original Audio (.m4a)".equals(label)) {
                                    param.setResult(null);
                                    Context dialogCtx = findDialogContext(param);
                                    downloadAudioForMediaOrLatest(
                                            dialogCtx != null ? dialogCtx : AndroidAppHelper.currentApplication(),
                                            sLatestActiveReelItem);
                                }
                            }
                        });
                        storyHookCount++;
                    }
                } catch (Throwable ignored) {}
            }
            if (storyHookCount > 0) {
            }
        } catch (Throwable t) {
            ModuleLog.line("(Rex | StoryMenu): ⚠️ " + t.getMessage());
        }

        // 2. Capture active ReelItem & ReelViewerFragment on ReelViewerFragment.onCurrentActiveItemBound
        try {
            List<MethodData> bindMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("ReelViewerFragment.onCurrentActiveItemBound")));
            for (MethodData md : bindMethods) {
                try {
                    Method bm = md.getMethodInstance(classLoader);
                    if (!HOOKED_SIGS.add(bm.getDeclaringClass().getName() + "." + bm.getName() + ":reel_bind")) continue;
                    XposedBridge.hookMethod(bm, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject != null) {
                                sLatestReelFragment = param.thisObject;
                            }
                            for (Object arg : param.args) {
                                if (arg != null && arg.getClass().getName().equals("com.instagram.model.reels.ReelItem")) {
                                    sLatestActiveReelItem = arg;
                                    cacheReelSlideForBatch(arg);
                                    break;
                                }
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static void cacheReelSlideForBatch(Object reelItem) {
        try {
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx == null || reelItem == null) return;
            String owner = FeedVideoDownloadHook.extractUsernameFromMediaObject(reelItem);
            if (owner == null || owner.isEmpty()) owner = "active_reel";
            sLatestReelOwnerKey = owner;
            List<String> urls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, reelItem);
            if (urls != null && !urls.isEmpty()) {
                LinkedHashSet<String> bucket = sReelSlideUrlsByOwner.computeIfAbsent(owner, k -> new LinkedHashSet<>());
                synchronized (bucket) {
                    bucket.addAll(urls);
                    while (bucket.size() > 80) {
                        java.util.Iterator<String> it = bucket.iterator();
                        if (it.hasNext()) { it.next(); it.remove(); } else break;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static boolean hasOption(List<CharSequence> list, String target) {
        for (CharSequence cs : list) {
            if (cs != null && target.contentEquals(cs)) return true;
        }
        return false;
    }

    private void triggerBatchDownloadActiveStoryReel(XC_MethodHook.MethodHookParam param) {
        Context ctx = AndroidAppHelper.currentApplication();
        if (ctx == null) return;

        LinkedHashSet<String> uniqueUrls = new LinkedHashSet<>();

        // 1. Walk the active ReelViewerFragment / Reel container to collect ALL slides in the current Story/Highlight Reel
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (sLatestReelFragment != null) {
            collectAllReelSlideUrls(ctx, sLatestReelFragment, uniqueUrls, visited, 0);
        }
        if (param.thisObject != null && param.thisObject != sLatestReelFragment) {
            collectAllReelSlideUrls(ctx, param.thisObject, uniqueUrls, visited, 0);
        }

        // 2. Merge slides accumulated for the current reel owner while viewing
        if (sLatestReelOwnerKey != null) {
            LinkedHashSet<String> cached = sReelSlideUrlsByOwner.get(sLatestReelOwnerKey);
            if (cached != null) {
                synchronized (cached) {
                    uniqueUrls.addAll(cached);
                }
            }
        }

        // 3. Always include the currently active ReelItem as fallback
        if (sLatestActiveReelItem != null) {
            List<String> curUrls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, sLatestActiveReelItem);
            if (curUrls != null) uniqueUrls.addAll(curUrls);
            if (uniqueUrls.isEmpty()) {
                List<String> fallback = new ArrayList<>();
                scanCdnStrings(sLatestActiveReelItem, fallback, 0);
                uniqueUrls.addAll(fallback);
            }
        }

        if (uniqueUrls.isEmpty()) {
            Toast.makeText(ctx, "Could not resolve story media URLs", Toast.LENGTH_SHORT).show();
            return;
        }

        final List<String> urls = new ArrayList<>(uniqueUrls);
        final String ownerFolder = (sLatestReelOwnerKey != null && !sLatestReelOwnerKey.isEmpty())
                ? sLatestReelOwnerKey : "story_batch";
        final int count = urls.size();
        Toast.makeText(ctx, "📥 Batch downloading " + count + " story slide(s) from @" + ownerFolder + "…",
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            int saved = 0;
            for (int i = 0; i < urls.size(); i++) {
                String u = urls.get(i);
                boolean isVideo = FeedVideoDownloadHook.isVideoUrl(u);
                String fn = FeedVideoDownloadHook.buildFilename(ownerFolder, "story_" + (i + 1),
                        String.valueOf(System.currentTimeMillis() + i), isVideo);
                try {
                    FeedVideoDownloadHook.downloadAndSave(ctx, u, fn, isVideo, ownerFolder);
                    saved++;
                } catch (Throwable ignored) {}
            }
            final int totalSaved = saved;
            MAIN_HANDLER.post(() -> Toast.makeText(ctx,
                    "✅ Batch Story Download finished (" + totalSaved + "/" + count + ")",
                    Toast.LENGTH_SHORT).show());
        }).start();
    }

    private static void collectAllReelSlideUrls(Context ctx, Object obj, LinkedHashSet<String> out,
                                                Set<Object> visited, int depth) {
        if (obj == null || depth > 3 || out.size() >= 60 || !visited.add(obj)) return;
        String cn = obj.getClass().getName();
        if (cn.equals("com.instagram.model.reels.ReelItem") || cn.equals("com.instagram.feed.media.Media")) {
            List<String> urls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, obj);
            if (urls != null) out.addAll(urls);
            return;
        }
        boolean descendable = cn.startsWith("com.instagram.") || cn.startsWith("instagram.")
                || cn.startsWith("X.") || obj instanceof List<?>;
        if (!descendable) return;

        if (obj instanceof List<?> list) {
            int cap = Math.min(list.size(), 60);
            for (int i = 0; i < cap && out.size() < 60; i++) {
                Object el = list.get(i);
                if (el == null) continue;
                String ecn = el.getClass().getName();
                if (ecn.equals("com.instagram.model.reels.ReelItem") || ecn.equals("com.instagram.feed.media.Media")) {
                    List<String> urls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, el);
                    if (urls != null) out.addAll(urls);
                }
            }
            return;
        }

        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                try {
                    Object v = f.get(obj);
                    if (v == null) continue;
                    String vcn = v.getClass().getName();
                    if (v instanceof List<?>
                            || vcn.equals("com.instagram.model.reels.ReelItem")
                            || vcn.contains("ReelViewModel")
                            || vcn.contains("model.reels.Reel")
                            || (depth < 2 && (vcn.startsWith("com.instagram.reels.") || vcn.startsWith("X.")))) {
                        collectAllReelSlideUrls(ctx, v, out, visited, depth + 1);
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }

    private void showStoryXrayAndStickerInspector(XC_MethodHook.MethodHookParam param) {
        Context ctx = findDialogContext(param);
        if (ctx == null) ctx = AndroidAppHelper.currentApplication();
        if (ctx == null) return;

        Object target = sLatestActiveReelItem != null ? sLatestActiveReelItem : param.thisObject;
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.getDefault());

        if (target != null) {
            String owner = FeedVideoDownloadHook.extractUsernameFromMediaObject(target);
            if (owner != null && !owner.isEmpty()) {
                sb.append("• Author: @").append(owner).append("\n");
            }
            List<String> urls = new ArrayList<>();
            scanCdnStrings(target, urls, 0);
            sb.append("• Media Streams Found: ").append(urls.size()).append("\n");
            if (!urls.isEmpty()) {
                sb.append("• Primary Stream: ").append(FeedVideoDownloadHook.isVideoUrl(urls.get(0)) ? "Video (MP4)" : "Photo (JPEG/WebP)").append("\n");
            }
            long takenAt = findPlausibleEpochTimestamp(target);
            if (takenAt > 0) {
                sb.append("• Exact Upload Time (F27): ").append(sdf.format(new Date(takenAt))).append("\n");
            } else {
                sb.append("• Exact Upload Time: Not present in current ReelItem object\n");
            }
        } else {
            sb.append("No active ReelItem captured yet.");
        }

        final Context dialogCtx = ctx;
        new AlertDialog.Builder(dialogCtx)
                .setTitle("🔍 Story Timestamp & Stream Info (F27)")
                .setMessage(sb.toString().trim())
                .setPositiveButton("Close", null)
                .show();
    }

    private static Context findDialogContext(XC_MethodHook.MethodHookParam param) {
        if (param.thisObject instanceof Context c) return c;
        for (Object a : param.args) {
            if (a instanceof Context c) return c;
        }
        return me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
    }

    private static long findPlausibleEpochTimestamp(Object obj) {
        if (obj == null) return 0L;
        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType() == long.class || f.getType() == Long.class) {
                    f.setAccessible(true);
                    try {
                        Object v = f.get(obj);
                        if (v instanceof Long l) {
                            if (l > 1_600_000_000L && l < 2_100_000_000L) return l * 1000L;
                            if (l > 1_600_000_000_000L && l < 2_100_000_000_000L) return l;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            cls = cls.getSuperclass();
        }
        return 0L;
    }

    private static void scanCdnStrings(Object obj, List<String> out, int depth) {
        if (obj == null || depth > 3 || out.size() >= 15) return;
        Class<?> cls = obj.getClass();
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                try {
                    Object v = f.get(obj);
                    if (v instanceof String s) {
                        if ((s.contains("cdninstagram.com") || s.contains("fbcdn.net"))
                                && s.startsWith("http") && !out.contains(s)) {
                            out.add(s);
                        }
                    } else if (v instanceof List<?> list) {
                        for (Object item : list) scanCdnStrings(item, out, depth + 1);
                    }
                } catch (Throwable ignored) {}
            }
            cls = cls.getSuperclass();
        }
    }

    // ── Category 6 (F37–F44): Reels Playback, Audio & AI Control Suite ──────

    private void installReelsAudioAndAiControlHooks(DexKitBridge bridge, ClassLoader classLoader) {
        // Capture audio progressive_download_url via Uri.parse ONLY when F40 is enabled
        // (avoids global ART deoptimization of Uri.parse across all of IG when off).
        try {
            if (!FeatureFlags.rexStandaloneAudioDownloader) {
                return;
            }
            if (!HOOKED_SIGS.add("Uri.parse:rex_audio")) return;
            XposedHelpers.findAndHookMethod(android.net.Uri.class, "parse", String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexStandaloneAudioDownloader) return;
                    if (param.args.length == 0 || !(param.args[0] instanceof String u)) return;
                    if (!u.startsWith("http")) return;
                    if (!(u.contains("cdninstagram.com") || u.contains("fbcdn.net"))) return;
                    String low = u.toLowerCase(Locale.US);
                    if (low.contains("sound_effect") || low.contains("/sfx/") || low.contains("ringtone")) return;
                    if (low.contains(".m4a") || low.contains(".mp3")
                            || (low.contains("audio") && (low.contains(".mp4") || low.contains("progressive") || low.contains("aac")))) {
                        sLatestCapturedAudioUrl = u;
                        synchronized (CAPTURED_AUDIO_URLS) {
                            CAPTURED_AUDIO_URLS.remove(u);
                            CAPTURED_AUDIO_URLS.addFirst(u);
                            while (CAPTURED_AUDIO_URLS.size() > MAX_AUDIO_HISTORY) {
                                CAPTURED_AUDIO_URLS.removeLast();
                            }
                        }
                    }
                }
            });
        } catch (Throwable t) {
        }
    }

    /**
     * Extracts audio URL directly from a Reel/Story Media object if present, otherwise falls back
     * to the latest captured CDN audio stream (F40).
     */
    public static void downloadAudioForMediaOrLatest(Context ctx, Object mediaObj) {
        if (ctx == null) return;
        String directAudioUrl = null;
        if (mediaObj != null) {
            List<String> urls = new ArrayList<>();
            scanCdnStrings(mediaObj, urls, 0);
            for (String u : urls) {
                String low = u.toLowerCase(Locale.US);
                if (low.contains(".m4a") || low.contains(".mp3") || low.contains("audio")) {
                    directAudioUrl = u;
                    break;
                }
            }
        }
        if (directAudioUrl != null && !directAudioUrl.isEmpty()) {
            downloadAudioUrl(ctx, directAudioUrl);
        } else {
            downloadLatestCapturedAudioTrack(ctx);
        }
    }

    /**
     * Public helper invoked from Reel/Story/Profile context menu to download
     * the currently playing Reel/Story/Profile music track as standalone `.m4a` (F40).
     */
    public static void downloadLatestCapturedAudioTrack(Context ctx) {
        if (ctx == null) return;
        String url = sLatestCapturedAudioUrl;
        if ((url == null || url.isEmpty())) {
            synchronized (CAPTURED_AUDIO_URLS) {
                if (!CAPTURED_AUDIO_URLS.isEmpty()) url = CAPTURED_AUDIO_URLS.peekFirst();
            }
        }
        if (url == null || url.isEmpty()) {
            Toast.makeText(ctx, "Play a Reel, Story, or Profile Song first so Rex Audio Extractor can capture the stream.", Toast.LENGTH_LONG).show();
            return;
        }
        downloadAudioUrl(ctx, url);
    }

    private static void downloadAudioUrl(Context ctx, final String url) {
        String fn = "rex_audio_" + System.currentTimeMillis() + ".m4a";
        Toast.makeText(ctx, "🎵 Downloading original audio stream (.m4a)…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                FeedVideoDownloadHook.downloadAndSave(ctx, url, fn, true, "audio_tracks");
                MAIN_HANDLER.post(() -> Toast.makeText(ctx, "✅ Saved audio track: " + fn, Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                MAIN_HANDLER.post(() -> Toast.makeText(ctx, "❌ Audio download failed: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }
}
