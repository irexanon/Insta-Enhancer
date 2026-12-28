package me.arshman.igenhancer.Xposed;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;

import androidx.core.content.ContextCompat;

import org.luckypray.dexkit.DexKitBridge;

import java.util.List;
import java.util.Map;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import me.arshman.igenhancer.mods.ads.AdBlocker;
import me.arshman.igenhancer.mods.feed.FeedPhotoZoomHook;
import me.arshman.igenhancer.mods.location.LocationSpoofHook;
import me.arshman.igenhancer.utils.log.Logging;
import me.arshman.igenhancer.mods.media.ForceReelQualityHook;
import me.arshman.igenhancer.mods.feed.HidePaidPartnershipsHook;
import me.arshman.igenhancer.mods.feed.HideSuggestedFeedItemsHook;
import me.arshman.igenhancer.mods.ads.TrackingLinkDisable;
import me.arshman.igenhancer.mods.devops.BuildExpiredPopupHook;
import me.arshman.igenhancer.mods.devops.DevOptionsUnlockHook;
import me.arshman.igenhancer.mods.ghost.GhostChannelMarkAsReadHook;
import me.arshman.igenhancer.mods.ghost.GhostDMMarkAsReadHook;
import me.arshman.igenhancer.mods.ghost.GhostDMSeenHook;
import me.arshman.igenhancer.mods.ghost.GhostEphemeralKeepHook;
import me.arshman.igenhancer.mods.ghost.GhostPermanentViewHook;
import me.arshman.igenhancer.mods.ghost.ViewOnceBadgeHook;
import me.arshman.igenhancer.mods.ghost.KeepUnsentMessagesHook;
import me.arshman.igenhancer.mods.ghost.GhostScreenshotDetectionHook;
import me.arshman.igenhancer.mods.ghost.GhostStorySeenHook;
import me.arshman.igenhancer.mods.ghost.GhostTypingIndicatorHook;
import me.arshman.igenhancer.mods.ghost.GhostViewOnceHook;
import me.arshman.igenhancer.mods.ghost.ScreenshotPermissionHook;
import me.arshman.igenhancer.mods.media.FeedVideoDownloadHook;
import me.arshman.igenhancer.mods.media.PostDownloadContextMenuHook;
import me.arshman.igenhancer.mods.media.ProfilePicDownloadHook;
import me.arshman.igenhancer.mods.media.ReelDownloadHook;
import me.arshman.igenhancer.mods.media.StoryDownloadHook;
import me.arshman.igenhancer.mods.misc.CommentCopyHook;
import me.arshman.igenhancer.mods.misc.CaptionCopyContextMenuHook;
import me.arshman.igenhancer.mods.misc.DisableDoubleTapLikeHook;
import me.arshman.igenhancer.mods.misc.DisableStoryFlippingHook;
import me.arshman.igenhancer.mods.misc.DisableVideoAutoPlayHook;
import me.arshman.igenhancer.mods.misc.StoryMentionHook;
import me.arshman.igenhancer.mods.network.IGNetworkInterceptor;
import me.arshman.igenhancer.mods.ui.UIHookManager;
import me.arshman.igenhancer.mods.ui.theme.IgThemeEngine;
import me.arshman.igenhancer.mods.ui.theme.IgThemeHook;
import me.arshman.igenhancer.mods.hollowify.HollowifyParityHooks;
import me.arshman.igenhancer.mods.hollowify.HollowifyV457ExtrasHooks;
import me.arshman.igenhancer.mods.hollowify.HushGramHooks;
import me.arshman.igenhancer.mods.rex.RexDirectAndMapHooks;
import me.arshman.igenhancer.mods.rex.RexFeedAndSecurityHooks;
import me.arshman.igenhancer.mods.rex.RexStoriesMediaAndReelsHooks;
import me.arshman.igenhancer.utils.core.CommonUtils;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.core.PrefsSyncProvider;
import me.arshman.igenhancer.utils.core.SettingsManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureManager;
import me.arshman.igenhancer.utils.log.ModuleLog;


@SuppressLint("UnsafeDynamicallyLoadedCode")
public class Module implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    // List of supported Instagram package names (maintained in CommonUtils)
    private static final List<String> SUPPORTED_PACKAGES = CommonUtils.SUPPORTED_PACKAGES;
    public static DexKitBridge dexKitBridge;
    public static ClassLoader hostClassLoader;
    public static String moduleSourceDir;
    private static String moduleLibDir;
    private static volatile Context sHostAppContext;
    private static final java.util.concurrent.ExecutorService DYNAMIC_HOOK_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ie-dynamic-hooks");
                t.setDaemon(true);
                return t;
            });

    // for dev usage
    /*
    public static void showToast(final String text) {
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(AndroidAppHelper.currentApplication().getApplicationContext(), text, Toast.LENGTH_LONG).show());
    }
    */

    @Override
    public void initZygote(StartupParam startupParam) {
        moduleSourceDir = startupParam.modulePath;

        String abi = Build.SUPPORTED_ABIS[0];
        String abiFolder;
        if (abi.equalsIgnoreCase("arm64-v8a")) abiFolder = "arm64";
        else if (abi.equalsIgnoreCase("armeabi-v7a") || abi.equalsIgnoreCase("armeabi") || abi.equalsIgnoreCase("armv8i"))
            abiFolder = "arm";
        else if (abi.equalsIgnoreCase("x86")) abiFolder = "x86";
        else if (abi.equalsIgnoreCase("x86_64")) abiFolder = "x86_64";
        else abiFolder = abi;

        moduleLibDir = moduleSourceDir.substring(0, moduleSourceDir.lastIndexOf("/")) + "/lib/" + abiFolder;
    }

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        // Ensure preferences are loaded


        // Hook into Instagram and its clones (main process only — skip :mqtt, :videoplayer, :browser, etc.)
        if (SUPPORTED_PACKAGES.contains(lpparam.packageName)) {
            if (lpparam.processName != null && lpparam.processName.contains(":")) return;
            try {
                if (dexKitBridge == null) {
                    // Load the .so file from your module (if not already loaded)
                    System.load(moduleLibDir + "/libdexkit.so");
                    // ModuleLog.line("libdexkit.so loaded successfully.");

                    // Initialize DexKitBridge with the target app's APK
                    dexKitBridge = DexKitBridge.create(lpparam.appInfo.sourceDir);
                    // ModuleLog.line("DexKitBridge initialized with target APK: " + lpparam.appInfo.sourceDir);
                }

                // Use the target app's ClassLoader
                hostClassLoader = lpparam.classLoader;

                // Call the method to hook the target app
                hookInstagram(lpparam);

            } catch (Exception e) {
                ModuleLog.line("(InstaEclipse): Failed to initialize DexKitBridge for " + lpparam.packageName + ": " + e.getMessage());
            }
        }
    }

    private void hookInstagram(XC_LoadPackage.LoadPackageParam lpparam) {

        try {


            XposedHelpers.findAndHookMethod("android.app.Application", lpparam.classLoader, "attach", Context.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Install CommentCopyButtonHook BEFORE Instagram's Application.attach() runs
                    // so we catch any ViewBinding pre-inflation that happens during attach()
                    Context context = (Context) param.args[0];
                    SettingsManager.init(context);
                    SettingsManager.loadAllFlags(context);

                    // Init DexKit cache — checks IG version to decide if saved descriptors are valid.
                    // Must run before any hook that calls DexKitCache.isCacheValid().
                    try {
                        android.content.pm.PackageInfo pi =
                                context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
                        long vc = pi.getLongVersionCode();
                        DexKitCache.init(context, String.valueOf(vc));
                    } catch (Throwable e) {
                        ModuleLog.line("(DexKitCache) ❌ init failed: " + e.getMessage());
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {

                    // Setup context, preferences
                    Context context = (Context) param.args[0];
                    sHostAppContext = context.getApplicationContext() != null
                            ? context.getApplicationContext() : context;
                    SettingsManager.init(context);
                    SettingsManager.loadAllFlags(context);

                    // In-app log viewer: every ModuleLog.line(...) call across the hook codebase
                    // appends to this buffer, which the companion app can read via IPC.
                    Logging.init(context, "instaeclipse_module.log");

                    // Pull companion app's settings first via PrefsSyncProvider (works on Android 11+ / LSPatch),
                    // falling back to XSharedPreferences if provider is unreachable.
                    boolean syncedFromProvider = pullCompanionSettingsViaProvider(context);
                    if (!syncedFromProvider) {
                        try {
                            XSharedPreferences cp = new XSharedPreferences(CommonUtils.MY_PACKAGE_NAME, "instaeclipse_cache");
                            cp.reload();
                            Map<String, ?> all = cp.getAll();
                            if (all != null && !all.isEmpty()) {
                                android.content.SharedPreferences localPrefs =
                                        context.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                                long localTs = localPrefs.getLong("_ie_sync_ts", 0L);
                                long companionTs = cp.getLong("_ie_sync_ts", 0L);
                                if (companionTs > localTs) {
                                    android.content.SharedPreferences.Editor ed = localPrefs.edit();
                                    for (Map.Entry<String, ?> entry : all.entrySet()) {
                                        Object val = entry.getValue();
                                        if (val instanceof Boolean) ed.putBoolean(entry.getKey(), (Boolean) val);
                                        else if (val instanceof String) ed.putString(entry.getKey(), (String) val);
                                        else if (val instanceof Integer) ed.putInt(entry.getKey(), (Integer) val);
                                        else if (val instanceof Long) ed.putLong(entry.getKey(), (Long) val);
                                        else if (val instanceof Float) ed.putFloat(entry.getKey(), (Float) val);
                                    }
                                    ed.apply();
                                    SettingsManager.loadAllFlags(context);
                                }
                            }
                            String path = cp.getString("downloaderCustomPath", "");
                            String uri  = cp.getString("downloaderCustomUri",  "");
                            if (!path.isEmpty()) FeatureFlags.downloaderCustomPath = path;
                            if (!uri.isEmpty())  FeatureFlags.downloaderCustomUri  = uri;
                        } catch (Throwable ignored) {
                        }
                    }

                    // Ensure custom font/emoji .ttf files are mirrored into IG's sandbox if needed
                    DYNAMIC_HOOK_EXEC.execute(() -> syncFontsFromProvider(sHostAppContext, false));

                    FeatureManager.refreshFeatureStatus(); // Update internal feature states

                    // Activate the LSPosed Sync Bridge to listen to FeaturesFragment updates
                    registerSyncReceiver(context);

                    try {
                        UIHookManager.registerConfigImportReceiver(context);
                    } catch (Throwable e) {
                        ModuleLog.line("(InstaEclipse | ImportReceiver): ❌ " + e.getMessage());
                    }
                    try {
                        UIHookManager.registerSettingsRestoreReceiver(context);
                    } catch (Throwable e) {
                        ModuleLog.line("(InstaEclipse | RestoreReceiver): ❌ " + e.getMessage());
                    }
                    UIHookManager instagramUI = new UIHookManager();
                    instagramUI.mainActivity(hostClassLoader);

                    IGNetworkInterceptor interceptor = new IGNetworkInterceptor();

                    // --- Feature Hooks ---

                    // Developer Options
                    try {
                        new DevOptionsUnlockHook().handleDevOptions(dexKitBridge);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | DevOptions): ❌ Failed to hook");
                    }

                    // Ghost Mode
                    try {
                        new GhostDMSeenHook().handleSeenBlock(dexKitBridge); // DM Seen
                        new GhostDMMarkAsReadHook(moduleSourceDir).install(lpparam.classLoader); // Mark as Read Button
                        new GhostChannelMarkAsReadHook().install(lpparam.classLoader); // Channel Mark as Read Button
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | GhostSeen): ❌ Failed to hook");
                    }

                    try {
                        new GhostTypingIndicatorHook().handleTypingBlock(dexKitBridge); // DM Typing
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | GhostTyping): ❌ Failed to hook");
                    }

                    try {
                        new GhostScreenshotDetectionHook().handleScreenshotBlock(dexKitBridge); // Screenshot
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | GhostScreenshot): ❌ Failed to hook");
                    }

                    try {
                        new ScreenshotPermissionHook().install(lpparam.classLoader); // Allow Screenshots
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ScreenshotPermission): ❌ Failed to hook");
                    }

                    try {
                        new GhostViewOnceHook().handleViewOnceBlock(dexKitBridge); // View Once
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | GhostViewOnce): ❌ Failed to hook");
                    }

                    try {
                        new GhostStorySeenHook().handleStorySeenBlock(dexKitBridge); // Story Seen
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | GhostStorySeen): ❌ Failed to hook");
                    }

                    try {
                        new KeepUnsentMessagesHook().install(dexKitBridge, lpparam.classLoader); // Keep Unsent
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | KeepUnsent): ❌ Failed to hook");
                    }

                    try {
                        new me.arshman.igenhancer.mods.ghost.UnsentThreadButtonHook().install(lpparam.classLoader); // per-thread unsent button
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | UnsentBtn): ❌ Failed to hook");
                    }

                    try {
                        new me.arshman.igenhancer.mods.ghost.HideChatsHook().install(dexKitBridge, lpparam.classLoader); // Hide Specific Chats
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | HideChats): ❌ Failed to hook");
                    }

                    try {
                        new me.arshman.igenhancer.mods.ui.CustomFontHook().install(dexKitBridge, lpparam.classLoader); // Custom UI font & emoji
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | CustomFont): ❌ Failed to hook");
                    }

                    try {
                        me.arshman.igenhancer.mods.ui.RemoveMetaAIHook metaAi = new me.arshman.igenhancer.mods.ui.RemoveMetaAIHook();
                        metaAi.install(lpparam.classLoader);              // composer/search XML layouts
                        metaAi.installReels(dexKitBridge, lpparam.classLoader); // reels Litho unit (#179)
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | RemoveMetaAI): ❌ Failed to hook");
                    }

                    // Disable Repost (feed + reels) — UI/action level; network drop is ineffective
                    try {
                        new me.arshman.igenhancer.mods.ui.DisableRepostHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | DisableRepost): ❌ Failed to hook");
                    }

                    try {
                        new me.arshman.igenhancer.mods.ui.LockDirectMessagesHook().install(lpparam.classLoader); // Lock DMs (#182)
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | LockDMs): ❌ Failed to hook");
                    }

                    // Hide in-feed widget units (suggested users panels, surveys, carousels, etc.) & Disable Feed parser hook
                    try {
                        new HideSuggestedFeedItemsHook().install(dexKitBridge, hostClassLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | HideSuggested): ❌ Failed to hook");
                    }

                    // Distraction Free cache blockers (ColdStartFeedCache / MainFeedCacheDataSource)
                    try {
                        me.arshman.igenhancer.mods.ui.DistractionFreeUIHook.installCacheHooks(lpparam.classLoader);
                    } catch (Throwable ignored) {}

                    // Hide Branded Content & Paid Partnership posts (Feed & Reels)
                    try {
                        new HidePaidPartnershipsHook().install(dexKitBridge, hostClassLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | HidePaidPartnerships): ❌ Failed to hook");
                    }

                    // Ads Blocker
                    try {
                        new AdBlocker().disableSponsoredContent(dexKitBridge, hostClassLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | AdBlocker): ❌ Failed to hook");
                    }

                    // tracking link disable
                    try {
                        new TrackingLinkDisable().disableTrackingLinks(hostClassLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | TrackingLinkDisable): ❌ Failed to hook");
                    }

                    // Miscellaneous
                    try {
                        new DisableStoryFlippingHook().handleStoryFlippingDisable(dexKitBridge); // Story Flipping
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | StoryFlipping): ❌ Failed to hook");
                    }

                    // Story Mentions
                    try {
                        new StoryMentionHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | StoryMentions): ❌ Failed to hook");
                    }

                    // Comment Copy
                    try {
                        new CommentCopyHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | CopyComment): ❌ Failed to hook");
                    }

                    // Caption Copy
                    try {
                        new CaptionCopyContextMenuHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | Caption): ❌ Failed to hook");
                    }

                    // Disable Double Tap to Like
                    try {
                        new DisableDoubleTapLikeHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | DoubleTapLike): ❌ Failed to hook");
                    }

                    // Photo Zoom (long-press)
                    try {
                        new FeedPhotoZoomHook().install(lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | PhotoZoom): ❌ Failed to hook");
                    }

                    // Location Spoof
                    try {
                        new LocationSpoofHook().install(lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | SpoofLocation): ❌ Failed to hook");
                    }

                    // Custom Theme
                    try {
                        new IgThemeHook().install(hostClassLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | Theme): ❌ Failed to hook");
                    }

                    // Force Reel Quality
                    try {
                        new ForceReelQualityHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ForceReelQuality): ❌ Failed to hook");
                    }

                    try {
                        new DisableVideoAutoPlayHook().handleAutoPlayDisable(dexKitBridge); // Video Autoplay
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | AutoPlayDisable): ❌ Failed to hook");
                    }

                    // Build Expired Popup
                    try {
                        new BuildExpiredPopupHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | BuildExpired): ❌ Failed to hook");
                    }

                    // Media Download (feed)
                    try {
                        new FeedVideoDownloadHook().install(lpparam.classLoader);
                        FeedVideoDownloadHook.installVideoUrlCaptureHook(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | MediaDownload): ❌ Failed to hook");
                    }

                    // Post Download — three-dots menu (replaces floating button + long-press)
                    try {
                        new PostDownloadContextMenuHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | PostDownload): ❌ Failed to hook");
                    }

                    // Save Instants (#184) — long-press a received Instant (quicksnap) to save it
                    try {
                        new me.arshman.igenhancer.mods.media.InstantSaveHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | InstantSave): ❌ Failed to hook");
                    }

                    // Upload Instants from gallery (#199) — swap gallery bitmap into quicksnap send
                    try {
                        new me.arshman.igenhancer.mods.media.InstantUploadHook().install(lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | InstantUpload): ❌ Failed to hook");
                    }

                    // Keep Ephemeral Messages
                    try {
                        new GhostEphemeralKeepHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | EphemeralHook): ❌ Failed to hook");
                    }

                    // Permanent View Mode (view-once / view-twice → permanent)
                    try {
                        new GhostPermanentViewHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ViewOnceMedia): ❌ Failed to hook");
                    }

                    // Restore IG's native view-once/twice corner icon when Permanent View is on
                    try {
                        new ViewOnceBadgeHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | VOBadge): ❌ Failed to hook");
                    }

                    // Story Download
                    try {
                        new StoryDownloadHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | StoryDownload): ❌ Failed to hook");
                    }

                    // Reel Download
                    try {
                        new ReelDownloadHook().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ReelDownload): ❌ Failed to hook");
                    }

                    // Profile Picture Download
                    try {
                        ProfilePicDownloadHook.install();
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ProfileDownload): ❌ Failed to hook");
                    }

                    // Network Interceptor
                    try {
                        interceptor.handleInterceptor(lpparam);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | Interceptor): ❌ Failed to hook");
                    }

                    // Crash guard: drop tasks rejected by already-shut-down executors (carousel/
                    // realtime teardown race on IG 446+/447.0.0.39+) instead of letting AbortPolicy
                    // throw and hard-crash the app.
                    try {
                        new me.arshman.igenhancer.mods.core.TerminatedExecutorGuard().install(lpparam.classLoader);
                    } catch (Throwable ignored) {
                        ModuleLog.line("(InstaEclipse | ExecGuard): ❌ Failed to hook");
                    }

                    // --- Hollowify Parity, HushGram Suite & Rex Native Suite (strictly flag-gated: zero hooks when OFF) ---
                    try {
                        new HollowifyParityHooks().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | HollowifyParity): ❌ " + t.getMessage());
                    }

                    try {
                        new HushGramHooks().install(context, dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | HushGram): ❌ " + t.getMessage());
                    }

                    try {
                        new HollowifyV457ExtrasHooks().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | HollowifyExtras): ❌ " + t.getMessage());
                    }

                    try {
                        new RexDirectAndMapHooks().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | RexDirectAndMap): ❌ " + t.getMessage());
                    }

                    try {
                        new RexStoriesMediaAndReelsHooks().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | RexStoriesMediaAndReels): ❌ " + t.getMessage());
                    }

                    try {
                        new RexFeedAndSecurityHooks().install(dexKitBridge, lpparam.classLoader);
                    } catch (Throwable t) {
                        ModuleLog.line("(InstaEclipse | RexFeedAndSecurity): ❌ " + t.getMessage());
                    }

                }

            });

        } catch (Exception e) {
            ModuleLog.line("(InstaEclipse): Failed to hook " + lpparam.packageName + ": " + e.getMessage());
        }
    }

    /**
     * Injects a dynamic receiver into Instagram to listen for settings changes
     * sent from the InstaEclipse companion app (FeaturesFragment staging system).
     */
    private void registerSyncReceiver(Context context) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                String action = intent.getAction();
                if ("me.arshman.igenhancer.ACTION_UPDATE_PREF".equals(action)) {
                    String key = intent.getStringExtra("key");
                    boolean value = intent.getBooleanExtra("value", false);

                    ModuleLog.line("(InstaEclipse) Sync: Updating " + key + " to " + value);

                    android.content.SharedPreferences prefs = ctx.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                    long syncTs = intent.getLongExtra("_ie_sync_ts", System.currentTimeMillis());
                    prefs.edit()
                            .putBoolean(key, value)
                            .putLong("_ie_sync_ts", syncTs)
                            .apply();

                    SettingsManager.loadAllFlags(ctx);
                    FeatureManager.refreshFeatureStatus();
                    if ("customFontEnabled".equals(key) || "customEmojiEnabled".equals(key)) {
                        DYNAMIC_HOOK_EXEC.execute(() -> {
                            syncFontsFromProvider(ctx, true);
                            me.arshman.igenhancer.mods.ui.CustomFontHook.invalidateCache();
                        });
                    }
                    IgThemeEngine.invalidate();
                    if ("hushPureBlackAmoled".equals(key) && !value) {
                        HushGramHooks.restorePureBlackAmoledStaticColors();
                    }
                    if ("customThemeEnabled".equals(key) || "hushPureBlackAmoled".equals(key)) {
                        IgThemeHook.forceRefreshCurrentActivity();
                    } else if ("themePaletteJson".equals(key) || "themePresetId".equals(key)) {
                        IgThemeHook.refreshCurrentActivity();
                    }
                    ensureDynamicHooksInstalled(ctx);

                } else if ("me.arshman.igenhancer.ACTION_UPDATE_PREF_STRING".equals(action)) {
                    String key = intent.getStringExtra("key");
                    String value = intent.getStringExtra("value");

                    ModuleLog.line("(InstaEclipse) Sync: Updating string pref " + key);

                    android.content.SharedPreferences prefs = ctx.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                    long syncTs = intent.getLongExtra("_ie_sync_ts", System.currentTimeMillis());
                    prefs.edit()
                            .putString(key, value)
                            .putLong("_ie_sync_ts", syncTs)
                            .apply();

                    SettingsManager.loadAllFlags(ctx);
                    FeatureManager.refreshFeatureStatus();
                    if ("customFontPath".equals(key) || "customEmojiPath".equals(key)) {
                        DYNAMIC_HOOK_EXEC.execute(() -> {
                            syncFontsFromProvider(ctx, true);
                            me.arshman.igenhancer.mods.ui.CustomFontHook.invalidateCache();
                        });
                    }
                    IgThemeEngine.invalidate();
                    if ("themePaletteJson".equals(key)) {
                        IgThemeHook.refreshCurrentActivity();
                    }
                    ensureDynamicHooksInstalled(ctx);

                } else if ("me.arshman.igenhancer.ACTION_UPDATE_PREF_INT".equals(action)) {
                    String key = intent.getStringExtra("key");
                    int value = intent.getIntExtra("value", 0);

                    ModuleLog.line("(InstaEclipse) Sync: Updating int pref " + key + " to " + value);

                    android.content.SharedPreferences prefs = ctx.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                    long syncTs = intent.getLongExtra("_ie_sync_ts", System.currentTimeMillis());
                    prefs.edit()
                            .putInt(key, value)
                            .putLong("_ie_sync_ts", syncTs)
                            .apply();

                    SettingsManager.loadAllFlags(ctx);
                    FeatureManager.refreshFeatureStatus();
                    IgThemeEngine.invalidate();
                    if ("themePresetId".equals(key)) {
                        IgThemeHook.refreshCurrentActivity();
                    }
                    ensureDynamicHooksInstalled(ctx);

                } else if ("me.arshman.igenhancer.ACTION_UPDATE_PREF_FLOAT".equals(action)) {
                    String key = intent.getStringExtra("key");
                    float value = intent.getFloatExtra("value", 1.0f);

                    ModuleLog.line("(InstaEclipse) Sync: Updating float pref " + key + " to " + value);

                    android.content.SharedPreferences prefs = ctx.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                    long syncTs = intent.getLongExtra("_ie_sync_ts", System.currentTimeMillis());
                    prefs.edit()
                            .putFloat(key, value)
                            .putLong("_ie_sync_ts", syncTs)
                            .apply();

                    SettingsManager.loadAllFlags(ctx);
                    FeatureManager.refreshFeatureStatus();
                    ensureDynamicHooksInstalled(ctx);

                } else if (CommonUtils.ACTION_REQUEST_LOGS.equals(action)) {
                    try {
                        Intent reply = new Intent(CommonUtils.ACTION_LOGS_REPLY);
                        reply.setPackage(CommonUtils.MY_PACKAGE_NAME);
                        reply.putExtra(CommonUtils.EXTRA_LOG_TEXT, Logging.getSnapshotForIpc());
                        reply.putExtra(CommonUtils.EXTRA_LOG_SOURCE, ctx.getPackageName());
                        ctx.sendBroadcast(reply);
                    } catch (Throwable t) {
                        Intent reply = new Intent(CommonUtils.ACTION_LOGS_REPLY);
                        reply.setPackage(CommonUtils.MY_PACKAGE_NAME);
                        reply.putExtra(CommonUtils.EXTRA_LOG_ERROR, String.valueOf(t.getMessage()));
                        reply.putExtra(CommonUtils.EXTRA_LOG_SOURCE, ctx.getPackageName());
                        ctx.sendBroadcast(reply);
                    }

                } else if (CommonUtils.ACTION_CLEAR_LOGS.equals(action)) {
                    Logging.clear();

                } else if ("me.arshman.igenhancer.ACTION_REQUEST_PREFS".equals(action)) {
                    ModuleLog.line("(InstaEclipse) Sync: Companion app requested current preferences.");

                    android.content.SharedPreferences prefs = ctx.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
                    Intent reply = new Intent("me.arshman.igenhancer.ACTION_SEND_PREFS");
                    reply.setPackage(CommonUtils.MY_PACKAGE_NAME);

                    Bundle bundle = new Bundle();
                    for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                        if (entry.getValue() instanceof Boolean) {
                            bundle.putBoolean(entry.getKey(), (Boolean) entry.getValue());
                        } else if (entry.getValue() instanceof String) {
                            bundle.putString(entry.getKey(), (String) entry.getValue());
                        } else if (entry.getValue() instanceof Integer) {
                            bundle.putInt(entry.getKey(), (Integer) entry.getValue());
                        } else if (entry.getValue() instanceof Long) {
                            bundle.putLong(entry.getKey(), (Long) entry.getValue());
                        } else if (entry.getValue() instanceof Float) {
                            bundle.putFloat(entry.getKey(), (Float) entry.getValue());
                        }
                    }
                    reply.putExtras(bundle);
                    ctx.sendBroadcast(reply);

                } else if ("me.arshman.igenhancer.ACTION_EXPORT_CONFIG".equals(action)) {
                    ModuleLog.line("(InstaEclipse) Sync: Companion app requested Dev Config export.");
                    try {
                        java.io.File source = new java.io.File(ctx.getFilesDir(), "mobileconfig/mc_overrides.json");
                        if (!source.exists()) {
                            ModuleLog.line("(InstaEclipse) Export: mc_overrides.json not found.");
                            Intent reply = new Intent("me.arshman.igenhancer.ACTION_SEND_CONFIG");
                            reply.setPackage(CommonUtils.MY_PACKAGE_NAME);
                            reply.putExtra("error", "mc_overrides.json not found.");
                            ctx.sendBroadcast(reply);
                            return;
                        }
                        StringBuilder sb = new StringBuilder();
                        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.FileReader(source))) {
                            String line;
                            while ((line = reader.readLine()) != null) sb.append(line).append("\n");
                        }
                        Intent reply = new Intent("me.arshman.igenhancer.ACTION_SEND_CONFIG");
                        reply.setPackage(CommonUtils.MY_PACKAGE_NAME);
                        reply.putExtra("json_content", sb.toString().trim());
                        ctx.sendBroadcast(reply);
                        ModuleLog.line("(InstaEclipse) Export: config reply sent to companion.");
                    } catch (Exception e) {
                        ModuleLog.line("(InstaEclipse) Export: failed: " + e.getMessage());
                    }

                } else if ("me.arshman.igenhancer.ACTION_BACKUP_SETTINGS".equals(action)) {
                    ModuleLog.line("(InstaEclipse) Sync: Companion app requested Settings backup.");
                    try {
                        String json = me.arshman.igenhancer.utils.backup.SettingsBackupManager.toJson();
                        Intent exportIntent = new Intent();
                        exportIntent.setComponent(new android.content.ComponentName(CommonUtils.MY_PACKAGE_NAME, "me.arshman.igenhancer.mods.devops.config.JsonExportActivity"));
                        exportIntent.putExtra("json_content", json);
                        exportIntent.putExtra("file_name", "instaeclipse_settings.json");
                        exportIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(exportIntent);
                    } catch (Exception e) {
                        ModuleLog.line("(InstaEclipse) Failed to create backup: " + e.getMessage());
                    }

                } else if ("me.arshman.igenhancer.ACTION_REQUEST_MODULE_DATA".equals(action)) {
                    String dataType = intent.getStringExtra("data_type");
                    String title = "Module Data";
                    String body = "";
                    try {
                        if ("story_viewers".equals(dataType)) {
                            title = "Saved Story Viewers";
                            body = HushGramHooks.exportSavedStoryViewersText(ctx);
                        } else if ("activity_history".equals(dataType)) {
                            title = "Activity History";
                            body = HollowifyParityHooks.exportActivityHistoryText(ctx);
                        } else if ("edit_history".equals(dataType)) {
                            title = "DM Edit History";
                            body = RexDirectAndMapHooks.exportEditHistoryText(ctx, null);
                        } else if ("live_traffic".equals(dataType)) {
                            title = "Live API & GraphQL Traffic";
                            body = RexFeedAndSecurityHooks.exportLiveTrafficText();
                        } else if ("scheduled_dms".equals(dataType)) {
                            title = "Scheduled DM Queue";
                            body = me.arshman.igenhancer.mods.rex.RexScheduledMessageEngine.exportQueueText(ctx);
                        }
                    } catch (Throwable t) {
                        body = "Error fetching live data: " + t.getMessage();
                    }
                    Intent reply = new Intent("me.arshman.igenhancer.ACTION_MODULE_DATA_REPLY");
                    reply.setPackage(CommonUtils.MY_PACKAGE_NAME);
                    reply.putExtra("data_type", dataType);
                    reply.putExtra("title", title);
                    reply.putExtra("body", body);
                    ctx.sendBroadcast(reply);
                }
            }
        };

        IntentFilter filter = new IntentFilter();
        filter.addAction("me.arshman.igenhancer.ACTION_UPDATE_PREF");
        filter.addAction("me.arshman.igenhancer.ACTION_UPDATE_PREF_STRING");
        filter.addAction("me.arshman.igenhancer.ACTION_UPDATE_PREF_INT");
        filter.addAction("me.arshman.igenhancer.ACTION_UPDATE_PREF_FLOAT");
        filter.addAction(CommonUtils.ACTION_REQUEST_LOGS);
        filter.addAction(CommonUtils.ACTION_CLEAR_LOGS);
        filter.addAction("me.arshman.igenhancer.ACTION_REQUEST_PREFS");
        filter.addAction("me.arshman.igenhancer.ACTION_EXPORT_CONFIG");
        filter.addAction("me.arshman.igenhancer.ACTION_BACKUP_SETTINGS");
        filter.addAction("me.arshman.igenhancer.ACTION_REQUEST_MODULE_DATA");

        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED);
        }
    }

    /**
     * Pulls the companion app's settings snapshot via {@link PrefsSyncProvider}.
     * Returns true if the provider responded (even when local preferences are already up to date).
     */
    @SuppressWarnings("deprecation")
    private static boolean pullCompanionSettingsViaProvider(Context context) {
        if (context == null) return false;
        try {
            android.net.Uri providerUri = android.net.Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY);
            Bundle res = context.getContentResolver().call(providerUri, PrefsSyncProvider.METHOD_GET_ALL, null, null);
            if (res == null) return false;

            Bundle values = res.getBundle(PrefsSyncProvider.KEY_VALUES);
            long companionTs = res.getLong(PrefsSyncProvider.KEY_SYNC_TS, 0L);

            android.content.SharedPreferences localPrefs =
                    context.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
            long localTs = localPrefs.getLong("_ie_sync_ts", 0L);

            if (values != null && !values.isEmpty() && (companionTs > localTs || localTs == 0L)) {
                android.content.SharedPreferences.Editor ed = localPrefs.edit();
                for (String key : values.keySet()) {
                    Object val = values.get(key);
                    if (val instanceof Boolean) ed.putBoolean(key, (Boolean) val);
                    else if (val instanceof String) ed.putString(key, (String) val);
                    else if (val instanceof Integer) ed.putInt(key, (Integer) val);
                    else if (val instanceof Long) ed.putLong(key, (Long) val);
                    else if (val instanceof Float) ed.putFloat(key, (Float) val);
                }
                if (companionTs > 0L) {
                    ed.putLong("_ie_sync_ts", companionTs);
                }
                ed.apply();
                SettingsManager.loadAllFlags(context);
            }

            if (values != null) {
                String path = values.getString("downloaderCustomPath", "");
                String uri = values.getString("downloaderCustomUri", "");
                if (!path.isEmpty()) FeatureFlags.downloaderCustomPath = path;
                if (!uri.isEmpty()) FeatureFlags.downloaderCustomUri = uri;
            }
            return true;
        } catch (Throwable t) {
            ModuleLog.line("(InstaEclipse | SyncProvider): fallback to XSP (" + t.getMessage() + ")");
            return false;
        }
    }

    /**
     * Mirrors user-picked custom font / emoji .ttf files from {@link PrefsSyncProvider}
     * into Instagram's sandbox {@code filesDir} so Typeface loading works under SELinux.
     */
    public static void syncFontsFromProvider(Context context, boolean forceRefresh) {
        if (context == null) return;
        try {
            android.net.Uri providerUri = android.net.Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY);
            Bundle res = context.getContentResolver().call(providerUri, PrefsSyncProvider.METHOD_GET_ALL, null, null);
            if (res == null) return;

            android.content.SharedPreferences localPrefs =
                    context.getSharedPreferences("instaeclipse_prefs", Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = localPrefs.edit();
            boolean updated = false;

            boolean hasFont = res.getBoolean(PrefsSyncProvider.KEY_HAS_CUSTOM_FONT, false);
            long remoteFontSize = res.getLong("custom_font_size", 0L);
            if (hasFont) {
                java.io.File localFont = new java.io.File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_FONT);
                if (forceRefresh || !localFont.isFile() || localFont.length() == 0L
                        || (remoteFontSize > 0L && localFont.length() != remoteFontSize)) {
                    if (copyProviderAsset(context, PrefsSyncProvider.PATH_CUSTOM_FONT, localFont)) {
                        updated = true;
                    }
                }
                if (localFont.isFile() && localFont.length() > 0L) {
                    String abs = localFont.getAbsolutePath();
                    if (!abs.equals(FeatureFlags.customFontPath)) {
                        FeatureFlags.customFontPath = abs;
                        ed.putString("customFontPath", abs);
                        updated = true;
                    }
                }
            }

            boolean hasEmoji = res.getBoolean(PrefsSyncProvider.KEY_HAS_CUSTOM_EMOJI, false);
            long remoteEmojiSize = res.getLong("custom_emoji_size", 0L);
            if (hasEmoji) {
                java.io.File localEmoji = new java.io.File(context.getFilesDir(), PrefsSyncProvider.FILE_CUSTOM_EMOJI);
                if (forceRefresh || !localEmoji.isFile() || localEmoji.length() == 0L
                        || (remoteEmojiSize > 0L && localEmoji.length() != remoteEmojiSize)) {
                    if (copyProviderAsset(context, PrefsSyncProvider.PATH_CUSTOM_EMOJI, localEmoji)) {
                        updated = true;
                    }
                }
                if (localEmoji.isFile() && localEmoji.length() > 0L) {
                    String abs = localEmoji.getAbsolutePath();
                    if (!abs.equals(FeatureFlags.customEmojiPath)) {
                        FeatureFlags.customEmojiPath = abs;
                        ed.putString("customEmojiPath", abs);
                        updated = true;
                    }
                }
            }

            if (updated || forceRefresh) {
                ed.apply();
                me.arshman.igenhancer.mods.ui.CustomFontHook.invalidateCache();
            }
        } catch (Throwable t) {
            ModuleLog.line("(InstaEclipse | FontSync): ⚠️ " + t.getMessage());
        }
    }

    private static boolean copyProviderAsset(Context context, String providerPath, java.io.File dest) {
        android.net.Uri assetUri = android.net.Uri.parse("content://" + CommonUtils.PREFS_SYNC_AUTHORITY + providerPath);
        java.io.File tmp = new java.io.File(dest.getParentFile(), dest.getName() + ".tmp");
        try (java.io.InputStream in = context.getContentResolver().openInputStream(assetUri);
             java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
            if (in == null) return false;
            byte[] buf = new byte[16384];
            int n;
            long total = 0L;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            out.flush();
            if (total <= 0L) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        if (dest.exists() && !dest.delete()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
        return tmp.renameTo(dest);
    }

    /**
     * Installs newly-enabled dynamic hooks on a background worker using idempotent HOOKED_SIGS
     * guards, then refreshes active Activity UI hooks on the main thread.
     */
    public static void ensureDynamicHooksInstalled(Context ctx) {
        final Context appCtx = sHostAppContext != null ? sHostAppContext
                : (ctx != null && ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx);
        final ClassLoader cl = hostClassLoader != null ? hostClassLoader
                : (appCtx != null ? appCtx.getClassLoader() : Module.class.getClassLoader());
        final DexKitBridge bridge = dexKitBridge;
        if (cl == null) return;

        DYNAMIC_HOOK_EXEC.execute(() -> {
            try {
                if (FeatureFlags.customFontEnabled || FeatureFlags.customEmojiEnabled) {
                    new me.arshman.igenhancer.mods.ui.CustomFontHook().install(bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                if (FeatureFlags.removeMetaAI) {
                    me.arshman.igenhancer.mods.ui.RemoveMetaAIHook metaAi =
                            new me.arshman.igenhancer.mods.ui.RemoveMetaAIHook();
                    metaAi.install(cl);
                    if (bridge != null) metaAi.installReels(bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                if (FeatureFlags.hideSuggestionsInFeed
                        || FeatureFlags.hideThreadsSuggestions
                        || FeatureFlags.hideSuggestedForYouInFeed
                        || FeatureFlags.disableFeed) {
                    new HideSuggestedFeedItemsHook().install(bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                if (FeatureFlags.disableFeed || FeatureFlags.disableExplore) {
                    me.arshman.igenhancer.mods.ui.DistractionFreeUIHook.installCacheHooks(cl);
                }
            } catch (Throwable ignored) {}
            try {
                if (FeatureFlags.hidePaidPartnerships) {
                    new HidePaidPartnershipsHook().install(bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                if (FeatureFlags.isAdBlockEnabled) {
                    new AdBlocker().disableSponsoredContent(bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                new HollowifyParityHooks().install(bridge, cl);
            } catch (Throwable ignored) {}
            try {
                if (appCtx != null) {
                    new HushGramHooks().install(appCtx, bridge, cl);
                }
            } catch (Throwable ignored) {}
            try {
                new HollowifyV457ExtrasHooks().install(bridge, cl);
            } catch (Throwable ignored) {}
            try {
                new RexDirectAndMapHooks().install(bridge, cl);
            } catch (Throwable ignored) {}
            try {
                new RexStoriesMediaAndReelsHooks().install(bridge, cl);
            } catch (Throwable ignored) {}
            try {
                new RexFeedAndSecurityHooks().install(bridge, cl);
            } catch (Throwable ignored) {}

            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try {
                    android.app.Activity act = UIHookManager.getCurrentActivity();
                    if (act != null && !act.isFinishing()) {
                        UIHookManager.setupHooks(act);
                    }
                } catch (Throwable ignored) {}
            });
        });
    }
}
