package me.arshman.igenhancer.mods.rex;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.mods.hollowify.HollowifyParityHooks;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native Xposed implementation of Rex Feats 45–60:
 * - Category 7 (F45–F51): Feed, GraphQL AdBlock & Social Graph Intelligence
 * - Category 8 (F52–F60): Security, Biometrics, Anti-Ban & Developer Diagnostics
 */
public class RexFeedAndSecurityHooks {

    private static final int MAX_TRAFFIC_ENTRIES = 200;
    private static final Deque<String> TRAFFIC_RING_BUFFER = new ArrayDeque<>(MAX_TRAFFIC_ENTRIES);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    private static volatile boolean sStealthPanicModeActive = false;
    private static volatile boolean sDeepLinkAuthenticatedThisSession = false;
    private static volatile boolean sDeepLinkAuthInProgress = false;
    private static final int REQ_BIOMETRIC_DEEP_LINK = 0x5245;

    public static boolean isStealthPanicActive() {
        return FeatureFlags.rexStealthPanicDecoyMode && sStealthPanicModeActive;
    }

    public static void toggleStealthPanicMode(Context ctx) {
        sStealthPanicModeActive = !sStealthPanicModeActive;
        try {
            Activity act = me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
            if (act != null) {
                act.runOnUiThread(() -> me.arshman.igenhancer.mods.ui.UIHookManager.setupHooks(act));
            }
        } catch (Throwable ignored) {}
        if (ctx != null) {
            Toast.makeText(ctx,
                    sStealthPanicModeActive ? "🥷 Stealth Decoy Mode ON (Eclipse UI hidden)"
                                            : "⚡ Stealth Decoy Mode OFF (Eclipse UI restored)",
                    Toast.LENGTH_SHORT).show();
        }
    }

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        if (FeatureFlags.isAdBlockEnabled) {
            installGraphqlPandoAdBlockerHook(bridge, classLoader);
        }
        if (FeatureFlags.rexOneTapProfileXrayCard || FeatureFlags.rexStealthPanicDecoyMode) {
            installProfileHeaderXrayAndPanicHooks(classLoader);
        }
        if (FeatureFlags.rexHardwareBiometricDeepLinkGuard) {
            installDeepLinkBiometricGuardHook(classLoader);
        }
        if (FeatureFlags.rexDisableRageShakeBugPopup) {
            installRageShakeKillerHook(bridge, classLoader);
        }
    }

    public static boolean needsDexKit() {
        return FeatureFlags.isAdBlockEnabled;
    }

    // ── Network Interceptor Integration (F45, F46, F55, F57, F59) ───────────

    public static boolean inspectAndFilterNetworkRequest(Object requestObj, URI uri) {
        if (uri == null || uri.getPath() == null) return false;
        String path = uri.getPath();
        String query = uri.getQuery();

        // F55: Live API & GraphQL doc_id Traffic Inspector
        if (FeatureFlags.rexLiveTrafficInspector) {
            recordTrafficEntry(path, query);
        }

        // Extra GraphQL / Pando Sponsored endpoints merged directly into core isAdBlockEnabled
        if (FeatureFlags.isAdBlockEnabled) {
            if (path.contains("/commercial_break/")
                    || (query != null && query.contains("ad_id="))) {
                return true;
            }
        }

        // F57: Smart Anti-Ban Rate-Limit Circuit Breaker (network-level challenge / feedback_required detection)
        if (FeatureFlags.rexSmartAntiBanCircuitBreaker && RexNativeDirectEngine.isQueueRunning()) {
            String lowPath = path.toLowerCase(Locale.US);
            String lowQuery = query != null ? query.toLowerCase(Locale.US) : "";
            if (lowPath.contains("/challenge/") || lowPath.contains("/consent/")
                    || lowPath.contains("/checkpoint/") || lowPath.contains("feedback_required")
                    || lowQuery.contains("feedback_required")) {
                RexNativeDirectEngine.notifyNetworkRateLimitSignal("IG Challenge/Limit: " + path);
            }
        }

        // F59: Smart Mobile Data Video Prefetch Blocker
        if (FeatureFlags.rexSmartMobileDataPrefetchBlocker) {
            String lowPath = path.toLowerCase(Locale.US);
            String lowQuery = query != null ? query.toLowerCase(Locale.US) : "";
            boolean isPrefetch = lowPath.contains("prefetch")
                    || lowPath.contains("preload")
                    || lowPath.contains("warmup")
                    || lowQuery.contains("is_prefetch=1")
                    || lowQuery.contains("prefetch=1")
                    || (lowPath.contains("/clips/") && lowQuery.contains("next_media_ids="));
            if (isPrefetch && isOnMeteredCellularConnection()) {
                return true;
            }
        }

        return false;
    }

    private static void recordTrafficEntry(String path, String query) {
        try {
            SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
            String line = "[" + sdf.format(new Date()) + "] " + path
                    + (query != null && !query.isEmpty() ? ("?" + (query.length() > 64 ? query.substring(0, 64) + "…" : query)) : "");
            synchronized (TRAFFIC_RING_BUFFER) {
                TRAFFIC_RING_BUFFER.addFirst(line);
                while (TRAFFIC_RING_BUFFER.size() > MAX_TRAFFIC_ENTRIES) {
                    TRAFFIC_RING_BUFFER.removeLast();
                }
            }
            ModuleLog.line("(Rex | Traffic): " + line);
        } catch (Throwable ignored) {}
    }

    public static List<String> getTrafficInspectorSnapshot() {
        synchronized (TRAFFIC_RING_BUFFER) {
            return new ArrayList<>(TRAFFIC_RING_BUFFER);
        }
    }

    public static String exportLiveTrafficText() {
        List<String> entries = getTrafficInspectorSnapshot();
        if (entries.isEmpty()) {
            return "No API/GraphQL requests captured yet.\n\nEnable 'Live API & GraphQL Traffic Inspector (F55)' and browse Instagram.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Captured Requests (").append(entries.size()).append("):\n\n");
        for (String e : entries) {
            sb.append("• ").append(e).append("\n");
        }
        return sb.toString().trim();
    }

    public static void showLiveTrafficInspectorDialog(Context ctx) {
        String text = exportLiveTrafficText();
        new AlertDialog.Builder(ctx)
                .setTitle("📡 Rex Live Traffic Inspector")
                .setMessage(text)
                .setPositiveButton("Close", null)
                .setNeutralButton("Copy All", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("IG Traffic Log", text));
                    Toast.makeText(ctx, "Copied traffic log to clipboard", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private static boolean isOnMeteredCellularConnection() {
        try {
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx == null) return false;
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
            return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        } catch (Throwable t) {
            return false;
        }
    }

    // ── Extra Pando Ad-Pod Blocker (Merged into Core isAdBlockEnabled) ──────

    private void installGraphqlPandoAdBlockerHook(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        try {
            List<MethodData> adPodMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().returnType("boolean").usingStrings("Is ad pod")));
            for (MethodData md : adPodMethods) {
                try {
                    java.lang.reflect.Method m = md.getMethodInstance(classLoader);
                    if (!HOOKED_SIGS.add(m.getDeclaringClass().getName() + "." + m.getName() + ":adpod")) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.isAdBlockEnabled) {
                                param.setResult(false);
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    // ── F47, F48, F49, F53, F54: Profile X-Ray Card, Unfollowers Diff,
    //    Stealth Panic Mode Double-Tap, Portable SessionState JSON Exporter ──

    private void installProfileHeaderXrayAndPanicHooks(ClassLoader classLoader) {
        try {
            if (!HOOKED_SIGS.add("View.onAttachedToWindow:rex_profile")) return;
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @SuppressLint("DiscouragedApi")
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexOneTapProfileXrayCard && !FeatureFlags.rexStealthPanicDecoyMode) return;
                    try {
                        View v = (View) param.thisObject;
                        Context ctx = v.getContext();
                        if (ctx == null) return;
                        int id = v.getId();
                        if (id == View.NO_ID || (id >>> 24) == 0x01) return;
                        String idName;
                        try {
                            idName = v.getResources().getResourceEntryName(id);
                        } catch (Throwable t) {
                            return;
                        }
                        if (idName == null) return;

                        // F48: 1-Tap Profile X-Ray Card (Verified IG 457: action_bar_title, profile_header_full_name, followers_count, follower_number_text_view)
                        if (FeatureFlags.rexOneTapProfileXrayCard
                                && (idName.contains("action_bar_title")
                                || idName.contains("profile_header_full_name")
                                || idName.equals("followers_count")
                                || idName.equals("follower_number_text_view")
                                || idName.equals("profile_header_familiar_followers_value")
                                || idName.contains("row_profile_header_textview_followers_count"))) {
                            v.setOnLongClickListener(targetView -> {
                                String label = (targetView instanceof TextView tv && tv.getText() != null)
                                        ? tv.getText().toString() : "instagram_user";
                                showProfileXrayDialog(ctx, label, targetView);
                                return true;
                            });
                        }

                        // F53: Stealth Panic Decoy Mode (Long-press Instagram top logo / title bar container)
                        if (FeatureFlags.rexStealthPanicDecoyMode && idName.equals("title_logo")) {
                            v.setOnLongClickListener(logoView -> {
                                toggleStealthPanicMode(ctx);
                                return true;
                            });
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            ModuleLog.line("(Rex | ProfileXray): ⚠️ " + t.getMessage());
        }
    }

    public static void showProfileXrayDialog(Context ctx, final String usernameOrTitle) {
        showProfileXrayDialog(ctx, usernameOrTitle, null);
    }

    @SuppressLint("DiscouragedApi")
    public static void showProfileXrayDialog(Context ctx, final String usernameOrTitle, View anchorView) {
        String handle = usernameOrTitle != null ? usernameOrTitle.trim() : "";
        String fullName = null;
        String bioText = null;
        String postsCount = null;
        String followersCount = null;
        String followingCount = null;

        if (anchorView != null) {
            try {
                View root = anchorView.getRootView();
                String pkg = ctx.getPackageName();
                android.content.res.Resources res = ctx.getResources();

                String barTitle = readTextByIds(root, res, pkg, "action_bar_title");
                if (barTitle != null && barTitle.matches("[a-zA-Z0-9._]{2,30}")) {
                    handle = barTitle;
                }
                fullName = readTextByIds(root, res, pkg, "profile_header_full_name");
                bioText = readTextByIds(root, res, pkg, "profile_header_bio_text", "pbia_profile_header_bio");
                postsCount = readTextByIds(root, res, pkg, "row_profile_header_textview_post_count", "posts_count");
                followersCount = readTextByIds(root, res, pkg,
                        "row_profile_header_textview_followers_count", "followers_count", "follower_number_text_view");
                followingCount = readTextByIds(root, res, pkg,
                        "row_profile_header_textview_following_count", "following_count");
            } catch (Throwable ignored) {}
        }

        if (handle.isEmpty() || !handle.matches("[a-zA-Z0-9._]{1,30}")) {
            String fallbackClean = handle.replaceAll("\\s+", "");
            if (!fallbackClean.isEmpty()) handle = fallbackClean;
            else handle = "profile";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("👤 Username: @").append(handle).append("\n");
        if (fullName != null && !fullName.isEmpty()) {
            sb.append("🏷️ Name: ").append(fullName).append("\n");
        }
        if (postsCount != null || followersCount != null || followingCount != null) {
            sb.append("📊 Stats: ");
            if (postsCount != null) sb.append(postsCount).append(" posts");
            if (followersCount != null) {
                if (postsCount != null) sb.append(" • ");
                sb.append(followersCount).append(" followers");
            }
            if (followingCount != null) {
                if (postsCount != null || followersCount != null) sb.append(" • ");
                sb.append(followingCount).append(" following");
            }
            sb.append("\n");
        }
        if (bioText != null && !bioText.isEmpty()) {
            sb.append("\n📝 Bio:\n").append(bioText).append("\n");
        }
        sb.append("\n🔗 Profile URL: https://www.instagram.com/").append(handle).append("/");

        final String fullInfo = sb.toString().trim();
        final String finalBio = bioText;

        AlertDialog.Builder dialog = new AlertDialog.Builder(ctx)
                .setTitle("🩻 Profile X-Ray • @" + handle)
                .setMessage(fullInfo)
                .setPositiveButton("Copy Info", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Profile X-Ray", fullInfo));
                    Toast.makeText(ctx, "Copied Profile X-Ray info", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("🎵 Download Audio", (d, w) ->
                        RexStoriesMediaAndReelsHooks.downloadLatestCapturedAudioTrack(ctx));
        if (finalBio != null && !finalBio.isEmpty()) {
            dialog.setNegativeButton("Copy Bio", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Profile Bio", finalBio));
                Toast.makeText(ctx, "Copied Profile Bio", Toast.LENGTH_SHORT).show();
            });
        } else {
            dialog.setNegativeButton("Close", null);
        }
        dialog.show();
    }

    @SuppressLint("DiscouragedApi")
    private static String readTextByIds(View root, android.content.res.Resources res, String pkg, String... idNames) {
        if (root == null || res == null) return null;
        for (String name : idNames) {
            int id = res.getIdentifier(name, "id", pkg);
            if (id != 0) {
                View v = root.findViewById(id);
                if (v instanceof TextView tv && tv.getText() != null) {
                    String s = tv.getText().toString().trim();
                    if (!s.isEmpty()) return s;
                }
            }
        }
        return null;
    }

    // ── F52: Hardware Biometric & Deep-Link Notification Guard ──────────────

    private static boolean isDirectDeepLinkActivity(Activity act) {
        if (act == null) return false;
        String clsName = act.getClass().getName();
        Intent intent = act.getIntent();
        return clsName.contains("DirectUrlHandlerActivity")
                || (intent != null && intent.getData() != null
                    && intent.getData().toString().toLowerCase(Locale.US).contains("direct"));
    }

    private void installDeepLinkBiometricGuardHook(ClassLoader classLoader) {
        try {
            if (HOOKED_SIGS.add("Activity.onResume:biometric")) {
                XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexHardwareBiometricDeepLinkGuard
                            || sDeepLinkAuthenticatedThisSession
                            || sDeepLinkAuthInProgress) {
                        return;
                    }
                    Activity act = (Activity) param.thisObject;
                    if (!isDirectDeepLinkActivity(act)) return;

                    KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
                    if (km != null && km.isKeyguardSecure()) {
                        Intent authIntent = km.createConfirmDeviceCredentialIntent(
                                "🔒 InstaEclipse Biometric Guard",
                                "Authenticate to open Instagram Direct Deep-Link");
                        if (authIntent != null) {
                            sDeepLinkAuthInProgress = true;
                            try {
                                View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                                if (decor != null) decor.setVisibility(View.INVISIBLE);
                            } catch (Throwable ignored) {}
                            act.startActivityForResult(authIntent, REQ_BIOMETRIC_DEEP_LINK);
                        }
                    }
                }
            });
            }

            if (HOOKED_SIGS.add("Activity.onActivityResult:biometric")) {
                XposedHelpers.findAndHookMethod(Activity.class, "onActivityResult",
                    int.class, int.class, Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int reqCode = (int) param.args[0];
                            if (reqCode != REQ_BIOMETRIC_DEEP_LINK) return;
                            param.setResult(null);
                            int resCode = (int) param.args[1];
                            Activity act = (Activity) param.thisObject;
                            sDeepLinkAuthInProgress = false;
                            if (resCode == Activity.RESULT_OK) {
                                sDeepLinkAuthenticatedThisSession = true;
                                try {
                                    View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                                    if (decor != null) decor.setVisibility(View.VISIBLE);
                                } catch (Throwable ignored) {}
                            } else {
                                sDeepLinkAuthenticatedThisSession = false;
                                Toast.makeText(act, "🔒 Authentication cancelled", Toast.LENGTH_SHORT).show();
                                act.finish();
                            }
                        }
                    });
            }

            if (HOOKED_SIGS.add("Activity.onStop:biometric")) {
                XposedHelpers.findAndHookMethod(Activity.class, "onStop", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Activity act = (Activity) param.thisObject;
                        if (isDirectDeepLinkActivity(act) && !sDeepLinkAuthInProgress) {
                            sDeepLinkAuthenticatedThisSession = false;
                        }
                    }
                });
            }

        } catch (Throwable t) {
            ModuleLog.line("(Rex | BiometricGuard): ⚠️ " + t.getMessage());
        }
    }

    // ── F58: Disable Rage-Shake Bug Reporter Popup (SensorManager + Verified IG v458 BugReportLauncher) ──

    private void installRageShakeKillerHook(DexKitBridge bridge, ClassLoader classLoader) {
        try {
            int count = 0;
            if (HOOKED_SIGS.add("SensorManager.registerListener:rageshake")) {
                XposedHelpers.findAndHookMethod(SensorManager.class, "registerListener",
                        android.hardware.SensorEventListener.class,
                        android.hardware.Sensor.class,
                        int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.rexDisableRageShakeBugPopup) return;
                                Object listener = param.args[0];
                                if (listener != null) {
                                    String cn = listener.getClass().getName().toLowerCase(Locale.US);
                                    if (cn.contains("rageshake") || cn.contains("bugreport") || cn.contains("shake")) {
                                        param.setResult(false);
                                    }
                                }
                            }
                        });
                count++;
            }

            Object unitInstance = null;
            try {
                Class<?> unitCls = XposedHelpers.findClassIfExists("kotlin.Unit", classLoader);
                if (unitCls != null) {
                    unitInstance = XposedHelpers.getStaticObjectField(unitCls, "INSTANCE");
                }
            } catch (Throwable ignored) {}
            final Object finalUnit = unitInstance;

            Class<?> launcherCls = XposedHelpers.findClassIfExists(
                    "com.instagram.bugreporter.rageshake.compose.BugReportLauncher", classLoader);
            if (launcherCls != null) {
                for (java.lang.reflect.Method m : launcherCls.getDeclaredMethods()) {
                    String mSig = launcherCls.getName() + "." + m.getName() + ":rageshake:" + m.getParameterCount();
                    if (m.getReturnType() == void.class) {
                        if (!HOOKED_SIGS.add(mSig)) continue;
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (FeatureFlags.rexDisableRageShakeBugPopup) {
                                        param.setResult(null);
                                    }
                                }
                            });
                            count++;
                        } catch (Throwable ignored) {}
                    } else if (m.getReturnType() == Object.class && finalUnit != null) {
                        if (!HOOKED_SIGS.add(mSig)) continue;
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (FeatureFlags.rexDisableRageShakeBugPopup) {
                                        param.setResult(finalUnit);
                                    }
                                }
                            });
                            count++;
                        } catch (Throwable ignored) {}
                    }
                }
            }

        } catch (Throwable t) {
            ModuleLog.line("(Rex | RageShakeKiller): ⚠️ " + t.getMessage());
        }
    }
}
