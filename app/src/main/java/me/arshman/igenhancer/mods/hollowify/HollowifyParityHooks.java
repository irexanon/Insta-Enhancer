package me.arshman.igenhancer.mods.hollowify;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.ClassData;
import org.luckypray.dexkit.result.MethodData;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.mods.media.FeedVideoDownloadHook;
import me.arshman.igenhancer.mods.rex.RexNativeDirectEngine;
import me.arshman.igenhancer.mods.ui.UIHookManager;
import me.arshman.igenhancer.utils.core.DexKitCache;
import me.arshman.igenhancer.utils.core.SettingsManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native Xposed implementation of the 23 verified Hollowify Instagram Parity features,
 * verified code-by-code against Instagram v457 DEX and Android framework APIs.
 */
public class HollowifyParityHooks {

    private static final String PREFS_HISTORY = "ie_hollowify_history";
    private static final String KEY_ACTIVITY_LOG = "activity_history_json";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    // Tracking query params stripped when FeatureFlags.disableTrackingLinks is active
    private static final Set<String> TRACKING_PARAMS = new HashSet<>(Arrays.asList(
            "igsh", "igshid", "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "ig_rid", "ig_mid", "share_id", "s"
    ));

    private static final Pattern RELATIVE_TIME_SHORT = Pattern.compile("^(\\d+)\\s*([smhdwy])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELATIVE_TIME_LONG = Pattern.compile(
            "^(\\d+)\\s+(sec|second|seconds|min|minute|minutes|hr|hour|hours|day|days|wk|week|weeks|mo|month|months|yr|year|years)(?:\\s+ago)?$",
            Pattern.CASE_INSENSITIVE);

    private static volatile long sLastReplyTimestampMs = 0L;
    private static final Map<String, Long> sLastReplyTimestampByThread = new ConcurrentHashMap<>();
    private static volatile long sLastStoryInteractionMs = 0L;

    // Cached v457 bottom-nav tab resource IDs for fast View.setVisibility guarding
    private static final Map<Integer, String> sNavTabIdToKey = new ConcurrentHashMap<>();
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();
    private static volatile String sLastObservedProfileBio = null;
    private static final java.util.Deque<String> sRecentProfileBios = new java.util.concurrent.ConcurrentLinkedDeque<>();

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        installImmediateHooks(classLoader);
        installDexKitHooks(bridge, classLoader);
    }

    /** Fast non-DexKit hooks safe to install during Application.attach() — strictly flag-gated! */
    public void installImmediateHooks(ClassLoader classLoader) {
        if (FeatureFlags.enableHighQualityStoryUpload) {
            installHighQualityStoryUploadHook();
        }
        if (FeatureFlags.improveImageViewing) {
            installImageViewingArgb8888Hook();
        }
        if (FeatureFlags.replaceShareLinkDomain || FeatureFlags.disableTrackingLinks || FeatureFlags.stripShareTrackingParameters) {
            installClipboardAndShareLinkHooks(classLoader);
        }
        if (FeatureFlags.openLinksExternally) {
            installOpenLinksExternallyHook(classLoader);
        }
        if (FeatureFlags.disableAv1Decoder) {
            installDisableAv1DecoderHook(classLoader);
        }
        if (FeatureFlags.doNotSaveRecentSearches) {
            installRecentSearchPrefsBlocker(classLoader);
        }
        if (isAnyHollowifyViewFeatureEnabled() || FeatureFlags.enableCustomDateFormat) {
            installViewHierarchyHooks(classLoader);
        }
        if (FeatureFlags.enableCopyBio) {
            installCopyBioLongPressDetector();
        }
    }

    /** Heavy DexKit-anchored hooks — run on background daemon thread, strictly flag-gated! */
    public void installDexKitHooks(DexKitBridge bridge, ClassLoader classLoader) {
        installDexKitAnchoredHooks(bridge, classLoader);
    }

    public static boolean needsDexKit() {
        return FeatureFlags.hideVoiceMessageSeen
                || FeatureFlags.changeLikeReactions
                || FeatureFlags.storiesStartWithSound
                || FeatureFlags.enableActivityHistory
                || FeatureFlags.preventDmMessageListAutoscroll
                || FeatureFlags.enableCopyBio;
    }

    private static boolean isAnyHollowifyViewFeatureEnabled() {
        return FeatureFlags.captureUiElementIdsEnabled
                || (FeatureFlags.hiddenUiElementIds != null && !FeatureFlags.hiddenUiElementIds.isEmpty())
                || FeatureFlags.hideSuggestionsInDm
                || FeatureFlags.enableCopyBio
                || FeatureFlags.customizeStoryRingSize
                || FeatureFlags.removeEmptyBottomSpace
                || FeatureFlags.enableShareSheetEmojiShortcuts
                || FeatureFlags.disableGroupCreationFromShareSheet
                || FeatureFlags.enableStoryTrayLongPressActions
                || FeatureFlags.enableNavigationTabCustomization;
    }

    /**
     * Checks whether a DM seen request should be permitted because the user just replied
     * in the active thread and {@link FeatureFlags#markTextsSeenAfterReply} is enabled.
     */
    public static boolean shouldAllowDmSeenAfterReply() {
        if (!FeatureFlags.markTextsSeenAfterReply) return false;
        long now = System.currentTimeMillis();
        String tid = RexNativeDirectEngine.getCurrentThreadId();
        if (tid != null && !tid.isEmpty()) {
            Long threadTs = sLastReplyTimestampByThread.get(tid);
            if (threadTs != null) {
                return (now - threadTs) < 8_000L;
            }
            // If another thread was replied to, do NOT leak seen into this thread
            if (!sLastReplyTimestampByThread.isEmpty()) return false;
        }
        return (now - sLastReplyTimestampMs) < 8_000L;
    }

    /**
     * Checks whether a Story seen request should be permitted because the user interacted
     * (liked/replied/voted) and {@link FeatureFlags#storyInteractionSendsSeen} is enabled.
     */
    public static boolean shouldAllowStorySeenOnInteraction() {
        if (!FeatureFlags.storyInteractionSendsSeen) return false;
        return (System.currentTimeMillis() - sLastStoryInteractionMs) < 8_000L;
    }

    public static void notifyOutgoingDmReply() {
        long now = System.currentTimeMillis();
        sLastReplyTimestampMs = now;
        String tid = RexNativeDirectEngine.getCurrentThreadId();
        if (tid != null && !tid.isEmpty()) {
            sLastReplyTimestampByThread.put(tid, now);
        }
    }

    public static void notifyStoryInteraction() {
        sLastStoryInteractionMs = System.currentTimeMillis();
    }

    /**
     * Network-level hook helper invoked by {@link me.arshman.igenhancer.mods.network.IGNetworkInterceptor}.
     * Returns true if the request should be dropped.
     */
    public static boolean shouldDropNetworkRequest(URI uri) {
        if (uri == null || uri.getPath() == null) return false;
        String path = uri.getPath();
        String query = uri.getQuery() != null ? uri.getQuery() : "";

        // Track outgoing DM replies for markTextsSeenAfterReply (exclude non-reply endpoints)
        if (path.contains("/direct_v2/threads/broadcast/")
                && !path.contains("reaction") && !path.contains("seen")) {
            notifyOutgoingDmReply();
            if (FeatureFlags.markTextsSeenAfterReply) {
            }
        }

        // Track story interactions for storyInteractionSendsSeen (verified v457 endpoints)
        if (path.contains("story_poll_vote") || path.contains("story_slider_vote")
                || path.contains("story_quiz_answer") || path.contains("reel_react")
                || path.contains("story_like") || path.contains("send_story_like")
                || path.contains("/direct_v2/threads/broadcast/reel_share")
                || path.contains("/direct_v2/threads/broadcast/story_share")
                || path.contains("/direct_v2/threads/broadcast/reel_react")) {
            notifyStoryInteraction();
            if (FeatureFlags.storyInteractionSendsSeen) {
            }
        }

        // Hide Voice Message Seen (network fallback alongside DexKit native voice_media hook)
        if (FeatureFlags.hideVoiceMessageSeen) {
            if (path.contains("voice_item_seen") || path.contains("voice_message_marked_as_seen")
                    || (path.contains("/item_seen/") && (path.contains("voice") || path.contains("audio") || query.contains("voice")))) {
                return true;
            }
        }

        // Do Not Save Recent Searches (verified v457 fbsearch endpoints)
        if (FeatureFlags.doNotSaveRecentSearches) {
            if (path.contains("/fbsearch/register_recent_search_click/")
                    || path.contains("/fbsearch/recent_searches/")
                    || path.contains("/fbsearch/nullstate_dynamic_sections/")
                    || path.contains("/search/recent_ding/")) {
                return true;
            }
        }

        // Hide Account Suggestions in DM Inbox (verified v457 endpoints)
        if (FeatureFlags.hideSuggestionsInDm) {
            if (path.contains("/direct_v2/get_suggestions/")
                    || path.contains("/direct_v2/direct_invite_main/")
                    || (path.contains("/direct_v2/ranked_recipients/")
                        && (query.contains("show_threads=false") || query.contains("mode=raven") || query.contains("suggested")))) {
                return true;
            }
        }

        return false;
    }

    // ── 1. High Quality Story Upload (JPEG/WebP 100%) ────────────────────────
    private void installHighQualityStoryUploadHook() {
        try {
            if (!HOOKED_SIGS.add("Bitmap.compress:hq_story")) return;
            XposedHelpers.findAndHookMethod(Bitmap.class, "compress",
                    Bitmap.CompressFormat.class, int.class, java.io.OutputStream.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (FeatureFlags.enableHighQualityStoryUpload) {
                                int q = (int) param.args[1];
                                if (q > 0 && q < 100) {
                                    param.args[1] = 100;
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | HQStoryUpload): ⚠️ " + t.getMessage());
        }
    }

    // ── 2. Improve Image Viewing (Force ARGB_8888 full quality decode across decode paths) ──
    private void installImageViewingArgb8888Hook() {
        if (!FeatureFlags.improveImageViewing) {
            return;
        }
        try {
            XC_MethodHook optsHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.improveImageViewing) return;
                    for (Object arg : param.args) {
                        if (arg instanceof BitmapFactory.Options opts && !opts.inJustDecodeBounds) {
                            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                            opts.inSampleSize = 1;
                            break;
                        }
                    }
                }
            };
            if (HOOKED_SIGS.add("BitmapFactory.decodeByteArray:argb8888")) {
                XposedHelpers.findAndHookMethod(BitmapFactory.class, "decodeByteArray",
                        byte[].class, int.class, int.class, BitmapFactory.Options.class, optsHook);
            }
            try {
                if (HOOKED_SIGS.add("BitmapFactory.decodeStream:argb8888")) {
                    XposedHelpers.findAndHookMethod(BitmapFactory.class, "decodeStream",
                            InputStream.class, android.graphics.Rect.class, BitmapFactory.Options.class, optsHook);
                }
            } catch (Throwable ignored) {}
            try {
                if (HOOKED_SIGS.add("BitmapFactory.decodeFile:argb8888")) {
                    XposedHelpers.findAndHookMethod(BitmapFactory.class, "decodeFile",
                            String.class, BitmapFactory.Options.class, optsHook);
                }
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | ImageViewing): ⚠️ " + t.getMessage());
        }
    }

    // ── 3. Share Link Domain Replacement & Tracking Parameter Stripper ───────
    public static String transformSharedText(String input) {
        if (input == null || !input.contains("instagram.com")) return input;
        String out = input;

        if (FeatureFlags.disableTrackingLinks || FeatureFlags.stripShareTrackingParameters) {
            out = stripTrackingFromText(out);
        }

        if (FeatureFlags.replaceShareLinkDomain) {
            String targetDomain = FeatureFlags.customShareDomain;
            if (targetDomain == null || targetDomain.trim().isEmpty()) {
                targetDomain = "kkinstagram.com";
            }
            targetDomain = targetDomain.trim()
                    .replaceFirst("^https?://", "")
                    .replaceAll("/+$", "");
            out = out.replace("www.instagram.com", targetDomain)
                     .replace("://instagram.com", "://" + targetDomain);
        }
        return out;
    }

    private static String stripTrackingFromText(String text) {
        try {
            int httpIdx = text.indexOf("http");
            if (httpIdx < 0) return text;
            int endIdx = text.indexOf(' ', httpIdx);
            String urlPart = endIdx > httpIdx ? text.substring(httpIdx, endIdx) : text.substring(httpIdx);
            Uri uri = Uri.parse(urlPart);
            if (uri.getQuery() == null || uri.getQuery().isEmpty()) return text;
            Uri.Builder builder = uri.buildUpon().clearQuery();
            for (String name : uri.getQueryParameterNames()) {
                if (!TRACKING_PARAMS.contains(name.toLowerCase(Locale.US))
                        && !name.toLowerCase(Locale.US).startsWith("utm_")) {
                    for (String val : uri.getQueryParameters(name)) {
                        builder.appendQueryParameter(name, val);
                    }
                }
            }
            String cleanUrl = builder.build().toString();
            return text.replace(urlPart, cleanUrl);
        } catch (Throwable ignored) {
            return text;
        }
    }

    private void installClipboardAndShareLinkHooks(ClassLoader classLoader) {
        try {
            if (HOOKED_SIGS.add("ClipData.newPlainText:share")) {
                XposedHelpers.findAndHookMethod(ClipData.class, "newPlainText",
                        CharSequence.class, CharSequence.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.replaceShareLinkDomain && !FeatureFlags.disableTrackingLinks && !FeatureFlags.stripShareTrackingParameters) return;
                                CharSequence cs = (CharSequence) param.args[1];
                                if (cs != null) {
                                    String cleaned = transformSharedText(cs.toString());
                                    if (!cleaned.equals(cs.toString())) {
                                    }
                                    param.args[1] = cleaned;
                                }
                            }
                        });
            }

            if (HOOKED_SIGS.add("Intent.putExtra:share")) {
                XposedHelpers.findAndHookMethod(Intent.class, "putExtra",
                        String.class, String.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.replaceShareLinkDomain && !FeatureFlags.disableTrackingLinks && !FeatureFlags.stripShareTrackingParameters) return;
                                if (Intent.EXTRA_TEXT.equals(param.args[0]) && param.args[1] instanceof String s) {
                                    String cleaned = transformSharedText(s);
                                    if (!cleaned.equals(s)) {
                                    }
                                    param.args[1] = cleaned;
                                }
                            }
                        });
            }
            if (HOOKED_SIGS.add("Intent.createChooser:share")) {
                XposedHelpers.findAndHookMethod(Intent.class, "createChooser",
                        Intent.class, CharSequence.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.replaceShareLinkDomain && !FeatureFlags.disableTrackingLinks && !FeatureFlags.stripShareTrackingParameters) return;
                                if (param.args[0] instanceof Intent target) {
                                    String txt = target.getStringExtra(Intent.EXTRA_TEXT);
                                    if (txt != null) {
                                        String cleaned = transformSharedText(txt);
                                        if (!cleaned.equals(txt)) {
                                            target.putExtra(Intent.EXTRA_TEXT, cleaned);
                                        }
                                    }
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | ShareLink): ⚠️ " + t.getMessage());
        }
    }

    // ── 4. Open External Links Directly (Bypass IG In-App Browser & Shim) ────
    private void installOpenLinksExternallyHook(ClassLoader classLoader) {
        try {
            XC_MethodHook startActivityHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.openLinksExternally) return;
                    if (param.args.length == 0 || !(param.args[0] instanceof Intent intent)) return;
                    Uri data = intent.getData();
                    String urlCandidate = data != null ? data.toString() : intent.getStringExtra("BrowserLiteIntent.EXTRA_INITIAL_URL");
                    if (urlCandidate == null) {
                        urlCandidate = intent.getStringExtra("extra_url");
                    }
                    if (urlCandidate == null || !urlCandidate.startsWith("http")) return;

                    // Unwrap l.instagram.com/?u=... shim
                    Uri parsed = Uri.parse(urlCandidate);
                    if (parsed.getHost() != null && parsed.getHost().contains("l.instagram.com")) {
                        String u = parsed.getQueryParameter("u");
                        if (u != null && u.startsWith("http")) {
                            parsed = Uri.parse(u);
                        }
                    }

                    // If the intent is targeting IG's internal BrowserLite / InAppBrowser activity, redirect externally
                    if (intent.getComponent() != null) {
                        String clsName = intent.getComponent().getClassName();
                        if (clsName.contains("Browser") || clsName.contains("InAppBrowser") || clsName.contains(" Modal")) {
                            if (parsed.getHost() != null && !parsed.getHost().endsWith("instagram.com")) {
                                Intent external = new Intent(Intent.ACTION_VIEW, Uri.parse(transformSharedText(parsed.toString())));
                                external.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                param.args[0] = external;
                            }
                        }
                    }
                }
            };
            if (HOOKED_SIGS.add("Activity.startActivity(1):external")) {
                XposedHelpers.findAndHookMethod(Activity.class, "startActivity", Intent.class, startActivityHook);
            }
            if (HOOKED_SIGS.add("Activity.startActivity(2):external")) {
                XposedHelpers.findAndHookMethod(Activity.class, "startActivity", Intent.class, android.os.Bundle.class, startActivityHook);
            }
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | OpenLinksExternally): ⚠️ " + t.getMessage());
        }
    }

    // ── 5. Disable AV1 Software Decoder (libdav1d / c2.android.av1) ──────────
    private void installDisableAv1DecoderHook(ClassLoader classLoader) {
        try {
            if (!HOOKED_SIGS.add("MediaCodec.createByCodecName:av1")) return;
            XposedHelpers.findAndHookMethod(android.media.MediaCodec.class, "createByCodecName",
                    String.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.disableAv1Decoder) return;
                            String name = (String) param.args[0];
                            if (name != null && (name.toLowerCase(Locale.US).contains("av1")
                                    || name.toLowerCase(Locale.US).contains("dav1d")
                                    || name.toLowerCase(Locale.US).contains("gav1"))) {
                                param.setThrowable(new java.io.IOException("AV1 decoder disabled by InstaEclipse (Hollowify Parity)"));
                            }
                        }
                    });
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | DisableAv1): ⚠️ " + t.getMessage());
        }
    }

    // ── 5b. Block Local Recent Search Cache in SharedPreferences ───────────────
    private void installRecentSearchPrefsBlocker(ClassLoader classLoader) {
        if (!FeatureFlags.doNotSaveRecentSearches) return;
        try {
            if (!HOOKED_SIGS.add("SharedPreferencesImpl.EditorImpl.putString:recent_search")) return;
            Class<?> editorImpl = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl$EditorImpl", classLoader);
            if (editorImpl == null) {
                try { editorImpl = Class.forName("android.app.SharedPreferencesImpl$EditorImpl"); } catch (Throwable ignored) {}
            }
            if (editorImpl != null) {
                XposedHelpers.findAndHookMethod(editorImpl, "putString", String.class, String.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.doNotSaveRecentSearches) return;
                        if (!(param.args[0] instanceof String key)) return;
                        String low = key.toLowerCase(Locale.US);
                        if (low.contains("recent_user_search") || low.contains("recent_hashtag_search")
                                || low.contains("recent_place_search") || low.contains("recent_keyword_search")
                                || low.contains("recent_audio_search") || low.contains("recent_searches")) {
                            param.setResult(param.thisObject);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    // ── 6. View Hierarchy Hooks (Copy Bio, UI Element ID Capture/Hider,
    //       Story Ring Size, Remove Empty Bottom Space, Custom Date Format,
    //       Share Sheet Emoji Shortcuts, DM Mark Seen hold_gallery, Confirm Refresh) ──
    private void installViewHierarchyHooks(ClassLoader classLoader) {
        try {
            if (isAnyHollowifyViewFeatureEnabled() && HOOKED_SIGS.add("View.onAttachedToWindow:hollowify_view")) {
                XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @SuppressLint("DiscouragedApi")
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!isAnyHollowifyViewFeatureEnabled()) return;
                    try {
                        View v = (View) param.thisObject;
                        Context ctx = v.getContext();
                        if (ctx == null) return;
                        int id = v.getId();
                        String idName = null;
                        if (id != View.NO_ID && (id >>> 24) != 0x01) {
                            try {
                                idName = v.getResources().getResourceEntryName(id);
                            } catch (Throwable ignored) {}
                        }

                        // A. UI Element Hider & Tap-to-Capture ID
                        if (idName != null) {
                            if (FeatureFlags.hiddenUiElementIds != null && !FeatureFlags.hiddenUiElementIds.isEmpty()) {
                                for (String hidden : FeatureFlags.hiddenUiElementIds.split(",")) {
                                    if (idName.equals(hidden.trim())) {
                                        v.setVisibility(View.GONE);
                                        ViewGroup.LayoutParams lp = v.getLayoutParams();
                                        if (lp != null) {
                                            lp.height = 0;
                                            lp.width = 0;
                                        }
                                        return;
                                    }
                                }
                            }
                            if (FeatureFlags.captureUiElementIdsEnabled && !v.isLongClickable()) {
                                final String capturedId = idName;
                                v.setOnLongClickListener(view -> {
                                    if (!FeatureFlags.captureUiElementIdsEnabled) return false;
                                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (cm != null) {
                                        cm.setPrimaryClip(ClipData.newPlainText("UI Element ID", capturedId));
                                    }
                                    Toast.makeText(ctx, "Captured View ID: " + capturedId + " (Copied)", Toast.LENGTH_SHORT).show();
                                    return true;
                                });
                            }
                        } else if (FeatureFlags.captureUiElementIdsEnabled && v.isClickable() && !v.isLongClickable()) {
                            // Compose / Litho fallback when view has no XML resource ID
                            CharSequence cd = v.getContentDescription();
                            if (cd != null && cd.length() > 0) {
                                final String label = v.getClass().getSimpleName() + "[" + cd + "]";
                                v.setOnLongClickListener(view -> {
                                    if (!FeatureFlags.captureUiElementIdsEnabled) return false;
                                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("UI Element", label));
                                    Toast.makeText(ctx, "Captured Compose/Litho View: " + label, Toast.LENGTH_SHORT).show();
                                    return true;
                                });
                            }
                        }

                        // A2. Hide DM Inbox Suggested Accounts UI rows when hideSuggestionsInDm is enabled
                        if (FeatureFlags.hideSuggestionsInDm && idName != null
                                && (idName.contains("direct_inbox_suggested")
                                || idName.contains("inbox_suggested_section")
                                || idName.equals("direct_row_suggested_ssc_item")
                                || idName.equals("direct_private_story_recipients_view_more_suggestions_row")
                                || idName.equals("fragment_direct_suggested_recipients_list")
                                || idName.equals("suggested_users_header")
                                || idName.equals("row_direct_suggested_user"))) {
                            v.setVisibility(View.GONE);
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            if (lp != null) lp.height = 0;
                            return;
                        }

                        // B. Copy Bio & Selectable Bio (Legacy XML ID path + IG v457 Litho/obfuscated fallback)
                        if (FeatureFlags.enableCopyBio && v instanceof TextView tv && idName != null) {
                            if (idName.equals("profile_header_bio_text")
                                    || idName.equals("pbia_profile_header_bio")
                                    || idName.contains("profile_header_bio")
                                    || idName.contains("profile_bio")) {
                                tv.setTextIsSelectable(true);
                                tv.setOnLongClickListener(view -> {
                                    CharSequence bio = tv.getText();
                                    if (bio != null && bio.length() > 0) {
                                        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                        if (cm != null) {
                                            cm.setPrimaryClip(ClipData.newPlainText("Instagram Bio", bio));
                                        }
                                        Toast.makeText(ctx, "Bio copied to clipboard", Toast.LENGTH_SHORT).show();
                                        return true;
                                    }
                                    return false;
                                });
                            }
                        }

                        // C. Customize Story Ring Size (Verified IG 457: featured_user_reel_ring, avatar_image_view, avatar_on_profile_header_view)
                        if (FeatureFlags.customizeStoryRingSize && idName != null
                                && (idName.contains("reel_ring")
                                || idName.equals("avatar_image_view")
                                || idName.equals("avatar_on_profile_header_view"))) {
                            float scale = 1.0f;
                            if ("small".equalsIgnoreCase(FeatureFlags.storyRingSizePreset)) {
                                scale = 0.82f;
                            } else if ("large".equalsIgnoreCase(FeatureFlags.storyRingSizePreset)) {
                                scale = 1.18f;
                            }
                            if (scale != 1.0f) {
                                v.setScaleX(scale);
                                v.setScaleY(scale);
                            }
                        }

                        // D. Remove Empty Bottom Space (Verified IG 457: tab_bar_shadow, nav_bar_divider, tab_bar_insets_binding)
                        if (FeatureFlags.removeEmptyBottomSpace && idName != null
                                && (idName.equals("tab_bar_shadow")
                                || idName.equals("nav_bar_divider")
                                || idName.equals("tab_bar_insets_binding")
                                || idName.equals("navigation_bar_background")
                                || idName.equals("bottom_gap_spacer"))) {
                            v.setVisibility(View.GONE);
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            if (lp != null) lp.height = 0;
                        }

                        // E. Share Sheet Emoji Shortcuts (Verified IG 457: direct_private_share_container_view, direct_private_share_search_box)
                        if (FeatureFlags.enableShareSheetEmojiShortcuts && idName != null
                                && (idName.equals("direct_private_share_container_view")
                                || idName.contains("direct_private_share_search_box")
                                || idName.contains("direct_share_sheet"))
                                && v instanceof ViewGroup vg) {
                            vg.post(() -> injectShareSheetEmojiRowIfNeeded(vg));
                        }

                        // F. Disable Group Creation From Share Sheet (Verified IG 457: direct_private_share_create_group_button + GroupSendButton)
                        if (FeatureFlags.disableGroupCreationFromShareSheet) {
                            String clsName = v.getClass().getName();
                            boolean isGroupSendBtn = clsName.contains("GroupSendButton")
                                    || (idName != null && (idName.equals("direct_private_share_create_group_button")
                                    || idName.contains("direct_share_sheet_create_group")
                                    || idName.contains("create_group_button")));
                            if (isGroupSendBtn) {
                                v.setVisibility(View.GONE);
                                ViewGroup.LayoutParams lp = v.getLayoutParams();
                                if (lp != null) { lp.width = 0; lp.height = 0; }
                            }
                        }

                        // G. Story Tray Long-Press Actions (scoped strictly to Story Tray items!)
                        if (FeatureFlags.enableStoryTrayLongPressActions && idName != null
                                && idName.equals("outer_container")
                                && isInsideStoryTray(v)) {
                            v.setOnLongClickListener(trayItem -> {
                                if (!FeatureFlags.enableStoryTrayLongPressActions) return false;
                                showStoryTrayLongPressSheet(trayItem);
                                return true;
                            });
                        }

                        // H. Navigation Tab Customization (Verified IG 457: feed_tab, search_tab, clips_tab, creation_tab, share_tab, direct_tab, profile_tab)
                        if (idName != null) {
                            String tabKey = mapNavTabIdToKey(idName);
                            if (tabKey != null) {
                                sNavTabIdToKey.put(id, tabKey);
                                if (FeatureFlags.enableNavigationTabCustomization) {
                                    if (!isNavTabVisible(tabKey)) {
                                        v.setVisibility(View.GONE);
                                    }
                                    if (v.getParent() instanceof ViewGroup tabBar) {
                                        tabBar.post(() -> reorderNavTabsIfNeeded(tabBar));
                                    }
                                }
                            }
                        }

                    } catch (Throwable ignored) {}
                }
            });
            }

            // Lock hidden navigation tabs against IG visibility resets — ONLY hook View.setVisibility
            // when Navigation Tab Customization is actually enabled (avoids global ART deopt of View.setVisibility!).
            if (FeatureFlags.enableNavigationTabCustomization
                    && HOOKED_SIGS.add("View.setVisibility:hollowify_nav")) {
                XposedHelpers.findAndHookMethod(View.class, "setVisibility", int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.enableNavigationTabCustomization || sNavTabIdToKey.isEmpty()) return;
                        if ((int) param.args[0] == View.GONE) return;
                        View v = (View) param.thisObject;
                        String tabKey = sNavTabIdToKey.get(v.getId());
                        if (tabKey != null && !isNavTabVisible(tabKey)) {
                            param.args[0] = View.GONE;
                        }
                    }
                });
            }

            // Custom Date Format hook on TextView.setText — ONLY hook TextView.setText globally
            // when Custom Date Format is actually enabled (avoids global ART deopt of TextView.setText!).
            if (FeatureFlags.enableCustomDateFormat
                    && HOOKED_SIGS.add("TextView.setText:hollowify_date")) {
                XposedHelpers.findAndHookMethod(TextView.class, "setText",
                        CharSequence.class, TextView.BufferType.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.enableCustomDateFormat) return;
                                CharSequence cs = (CharSequence) param.args[0];
                                if (cs == null || cs.length() < 2 || cs.length() > 28) return;
                                TextView tv = (TextView) param.thisObject;
                                int id = tv.getId();
                                if (id == View.NO_ID || (id >>> 24) == 0x01) return;
                                try {
                                    String entry = tv.getResources().getResourceEntryName(id);
                                    if (entry != null && (entry.equals("time_ago")
                                            || entry.equals("row_comment_textview_time_ago")
                                            || entry.equals("body_message_timestamp")
                                            || entry.equals("comment_timestamp")
                                            || entry.equals("card_timestamp")
                                            || entry.contains("timestamp")
                                            || entry.contains("time_ago"))) {
                                        if (!isCustomDateSurfaceEnabled(entry)) return;
                                        String txt = cs.toString().trim();
                                        if (!txt.contains("•")) {
                                            Long estimatedEpochMs = parseRelativeTimestampToEpochMs(txt);
                                            if (estimatedEpochMs != null) {
                                                SimpleDateFormat sdf = new SimpleDateFormat(
                                                        FeatureFlags.customDateFormat != null && !FeatureFlags.customDateFormat.isEmpty()
                                                                ? FeatureFlags.customDateFormat : "dd/MM/yyyy HH:mm",
                                                        Locale.getDefault());
                                                param.args[0] = txt + " • " + sdf.format(new Date(estimatedEpochMs));
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        });
            }
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | ViewHierarchy): ⚠️ " + t.getMessage());
        }
    }

    private static boolean isCustomDateSurfaceEnabled(String entry) {
        String low = entry.toLowerCase(Locale.US);
        if (low.contains("comment")) return FeatureFlags.customDateFormatComments;
        if (low.contains("message") || low.contains("direct")) return FeatureFlags.customDateFormatDirect;
        if (low.contains("story") || low.contains("reel_viewer")) return FeatureFlags.customDateFormatStories;
        if (low.contains("clips") || low.contains("reel")) return FeatureFlags.customDateFormatReels;
        return FeatureFlags.customDateFormatFeed;
    }

    private static String mapNavTabIdToKey(String idName) {
        return switch (idName) {
            case "feed_tab" -> "home";
            case "search_tab" -> "search";
            case "clips_tab" -> "reels";
            case "creation_tab", "share_tab", "create_tab" -> "create";
            case "direct_tab" -> "direct";
            case "profile_tab" -> "profile";
            default -> null;
        };
    }

    private static boolean isNavTabVisible(String tabKey) {
        String visible = FeatureFlags.navigationVisibleTabs != null
                ? FeatureFlags.navigationVisibleTabs.toLowerCase(Locale.US) : "";
        return visible.contains(tabKey);
    }

    private static final int TAG_TAB_BAR_ORDER = 0x52455809;

    private static void reorderNavTabsIfNeeded(ViewGroup tabBar) {
        if (tabBar == null || !FeatureFlags.enableNavigationTabCustomization) return;
        String order = FeatureFlags.navigationTabOrder;
        if (order == null || order.trim().isEmpty()) return;
        if (order.equals(tabBar.getTag(TAG_TAB_BAR_ORDER))) return;
        try {
            int count = tabBar.getChildCount();
            if (count < 2) return;
            List<String> desired = new ArrayList<>();
            for (String p : order.split(",")) {
                String t = p.trim().toLowerCase(Locale.US);
                if (!t.isEmpty()) desired.add(t);
            }
            if (desired.isEmpty()) return;

            List<View> children = new ArrayList<>(count);
            int matchedTabs = 0;
            for (int i = 0; i < count; i++) {
                View c = tabBar.getChildAt(i);
                children.add(c);
                if (sNavTabIdToKey.containsKey(c.getId())) matchedTabs++;
            }
            if (matchedTabs < 2) return;

            List<View> sorted = new ArrayList<>(children);
            sorted.sort((a, b) -> {
                String ka = sNavTabIdToKey.get(a.getId());
                String kb = sNavTabIdToKey.get(b.getId());
                int ia = ka != null ? desired.indexOf(ka) : -1;
                int ib = kb != null ? desired.indexOf(kb) : -1;
                if (ia < 0) ia = 999;
                if (ib < 0) ib = 999;
                return Integer.compare(ia, ib);
            });

            boolean changed = false;
            for (int i = 0; i < count; i++) {
                if (children.get(i) != sorted.get(i)) { changed = true; break; }
            }
            tabBar.setTag(TAG_TAB_BAR_ORDER, order);
            if (!changed) return;

            for (View c : sorted) {
                tabBar.removeView(c);
            }
            for (View c : sorted) {
                tabBar.addView(c);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Parses Instagram's relative timestamp strings ("5s", "12m", "3h", "2d", "4w", "2 hours ago",
     * "Yesterday", "Just now") into an approximate epoch millisecond timestamp.
     * Returns null for already-absolute or non-relative strings so we never stamp a bogus date.
     */
    public static Long parseRelativeTimestampToEpochMs(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.US);
        long now = System.currentTimeMillis();
        if (s.equals("now") || s.equals("just now")) return now;
        if (s.equals("yesterday")) return now - 86_400_000L;

        Matcher mShort = RELATIVE_TIME_SHORT.matcher(s);
        if (mShort.matches()) {
            long val = Long.parseLong(mShort.group(1));
            char unit = mShort.group(2).charAt(0);
            return now - unitToMillis(val, unit);
        }
        Matcher mLong = RELATIVE_TIME_LONG.matcher(s);
        if (mLong.matches()) {
            long val = Long.parseLong(mLong.group(1));
            String unit = mLong.group(2);
            if (unit.startsWith("sec")) return now - val * 1_000L;
            if (unit.startsWith("min")) return now - val * 60_000L;
            if (unit.startsWith("hr") || unit.startsWith("hour")) return now - val * 3_600_000L;
            if (unit.startsWith("day")) return now - val * 86_400_000L;
            if (unit.startsWith("wk") || unit.startsWith("week")) return now - val * 7L * 86_400_000L;
            if (unit.startsWith("mo")) return now - val * 30L * 86_400_000L;
            if (unit.startsWith("yr") || unit.startsWith("year")) return now - val * 365L * 86_400_000L;
        }
        return null;
    }

    private static long unitToMillis(long val, char unit) {
        return switch (unit) {
            case 's' -> val * 1_000L;
            case 'm' -> val * 60_000L;
            case 'h' -> val * 3_600_000L;
            case 'd' -> val * 86_400_000L;
            case 'w' -> val * 7L * 86_400_000L;
            case 'y' -> val * 365L * 86_400_000L;
            default -> 0L;
        };
    }

    private static boolean isInsideStoryTray(View v) {
        android.view.ViewParent p = v.getParent();
        int depth = 0;
        while (p instanceof View pv && depth++ < 6) {
            int pid = pv.getId();
            if (pid != View.NO_ID && (pid >>> 24) != 0x01) {
                try {
                    String name = pv.getResources().getResourceEntryName(pid);
                    if (name != null && (name.contains("tray") || name.contains("reel_tray") || name.contains("stories_tray"))) {
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
            p = pv.getParent();
        }
        // Fallback: confirm this outer_container actually holds a story avatar ring
        return findChildByIdSuffix(v, "avatar_image_view") != null || findChildByIdSuffix(v, "reel_ring") != null;
    }

    private static View findChildByIdSuffix(View root, String idPart) {
        if (root == null) return null;
        int id = root.getId();
        if (id != View.NO_ID && (id >>> 24) != 0x01) {
            try {
                String n = root.getResources().getResourceEntryName(id);
                if (n != null && n.contains(idPart)) return root;
            } catch (Throwable ignored) {}
        }
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View f = findChildByIdSuffix(vg.getChildAt(i), idPart);
                if (f != null) return f;
            }
        }
        return null;
    }

    private void injectShareSheetEmojiRowIfNeeded(ViewGroup candidate) {
        if (candidate == null) return;
        View root = candidate.getRootView();
        if (root != null && root.findViewWithTag("ie_share_emoji_row") != null) return;

        // Find a safe vertical LinearLayout container so the bar never overlaps FrameLayout/ConstraintLayout children
        LinearLayout targetLayout = findVerticalLinearLayout(candidate);
        if (targetLayout == null) {
            EditText et = findFirstEditText(candidate);
            if (et != null && et.getParent() instanceof LinearLayout ll && ll.getOrientation() == LinearLayout.VERTICAL) {
                targetLayout = ll;
            }
        }
        if (targetLayout == null) return;

        Context ctx = targetLayout.getContext();
        float dp = ctx.getResources().getDisplayMetrics().density;

        LinearLayout emojiRow = new LinearLayout(ctx);
        emojiRow.setTag("ie_share_emoji_row");
        emojiRow.setOrientation(LinearLayout.HORIZONTAL);
        emojiRow.setGravity(Gravity.CENTER_VERTICAL);
        emojiRow.setPadding((int) (12 * dp), (int) (6 * dp), (int) (12 * dp), (int) (6 * dp));
        emojiRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final ViewGroup searchRoot = candidate;
        String[] emojis = {"🔥", "❤️", "😂", "💀", "😭", "✨", "🙏", "👀"};
        for (String emoji : emojis) {
            TextView chip = new TextView(ctx);
            chip.setText(emoji);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            chip.setPadding((int) (10 * dp), (int) (6 * dp), (int) (10 * dp), (int) (6 * dp));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x2AE1306C);
            bg.setStroke(1, 0x45E1306C);
            bg.setCornerRadius(16 * dp);
            chip.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = (int) (6 * dp);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                EditText et = findFirstEditText(searchRoot.getRootView());
                if (et != null) {
                    et.append(emoji);
                } else {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Emoji", emoji));
                    Toast.makeText(ctx, "Copied " + emoji, Toast.LENGTH_SHORT).show();
                }
            });
            emojiRow.addView(chip);
        }
        try {
            targetLayout.addView(emojiRow, 0);
        } catch (Throwable ignored) {}
    }

    private static LinearLayout findVerticalLinearLayout(View v) {
        if (v instanceof LinearLayout ll && ll.getOrientation() == LinearLayout.VERTICAL) return ll;
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View c = vg.getChildAt(i);
                if (c instanceof LinearLayout ll && ll.getOrientation() == LinearLayout.VERTICAL) return ll;
            }
        }
        if (v.getParent() instanceof LinearLayout ll && ll.getOrientation() == LinearLayout.VERTICAL) return ll;
        return null;
    }

    private static EditText findFirstEditText(View root) {
        if (root == null) return null;
        if (root instanceof EditText et && et.isShown()) return et;
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                EditText found = findFirstEditText(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void showStoryTrayLongPressSheet(View trayItem) {
        Context ctx = trayItem.getContext();
        String foundUsername = extractStoryTrayUsername(trayItem);
        if (foundUsername == null || foundUsername.isEmpty()) {
            Toast.makeText(ctx, "Could not identify username for this story ring", Toast.LENGTH_SHORT).show();
            return;
        }
        final String username = foundUsername;

        String[] items = {
                "👤 Open Profile (@" + username + ")",
                "📋 Copy Username (@" + username + ")",
                "👻 View Stories with Ghost Mode ON"
        };
        new AlertDialog.Builder(ctx)
                .setTitle("Story Ring • @" + username)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/" + username + "/"));
                        intent.setPackage(ctx.getPackageName());
                        ctx.startActivity(intent);
                    } else if (which == 1) {
                        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Username", username));
                        Toast.makeText(ctx, "Copied @" + username, Toast.LENGTH_SHORT).show();
                    } else if (which == 2) {
                        FeatureFlags.isGhostStory = true;
                        SettingsManager.saveAllFlags();
                        Toast.makeText(ctx, "Ghost Story View activated", Toast.LENGTH_SHORT).show();
                        trayItem.performClick();
                    }
                })
                .show();
    }

    private static String extractStoryTrayUsername(View trayItem) {
        // 1. Prefer explicit username TextView ID
        View named = findChildByIdSuffix(trayItem, "username");
        if (named instanceof TextView tv && tv.getText() != null) {
            String s = tv.getText().toString().trim().replaceFirst("^@", "");
            if (s.matches("[a-zA-Z0-9._]{1,30}") && !s.equalsIgnoreCase("Your story")) {
                return s;
            }
        }
        // 2. Fallback: first handle-like TextView inside this story tray item
        return extractHandleFromViewTree(trayItem);
    }

    private static String extractHandleFromViewTree(View v) {
        if (v instanceof TextView tv && tv.getText() != null) {
            String s = tv.getText().toString().trim().replaceFirst("^@", "");
            if (s.matches("[a-zA-Z0-9._]{2,30}") && !s.equalsIgnoreCase("live") && !s.equalsIgnoreCase("new")) {
                return s;
            }
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                String r = extractHandleFromViewTree(vg.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    // ── 7. Verified IG v457 Class & DexKit Hooks (Voice Seen, Like Reaction Enum, Sound/Activity, DM Autoscroll) ──
    private void installDexKitAnchoredHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (!FeatureFlags.hideVoiceMessageSeen) {
        } else if (bridge != null) {
            // 0. Native Voice Message Seen Blocker (Verified IG v457: "direct_v2/visual_threads/%s/item_seen/" + "voice_media")
            try {
                int voiceHooks = 0;
                XC_MethodHook voiceSeenBlocker = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (FeatureFlags.hideVoiceMessageSeen) {
                            param.setResult(null);
                        }
                    }
                };
            List<MethodData> voiceMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("direct_v2/visual_threads/%s/item_seen/", "voice_media")));
            for (MethodData md : voiceMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getReturnType() == void.class) {
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":voice_seen";
                        if (!HOOKED_SIGS.add(sig)) continue;
                        XposedBridge.hookMethod(m, voiceSeenBlocker);
                        voiceHooks++;
                    }
                } catch (Throwable ignored) {}
            }
            if (voiceHooks == 0) {
                for (String anchor : new String[]{"send_voice_item_seen_marker", "voice_item_seen"}) {
                    List<MethodData> fb = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().usingStrings(anchor).returnType("void")));
                    for (MethodData md : fb) {
                        try {
                            Method m = md.getMethodInstance(classLoader);
                            String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":voice_seen_fb";
                            if (!HOOKED_SIGS.add(sig)) continue;
                            XposedBridge.hookMethod(m, voiceSeenBlocker);
                            voiceHooks++;
                        } catch (Throwable ignored) {}
                    }
                    if (voiceHooks > 0) break;
                }
            }
            if (voiceHooks > 0) {
            }
        } catch (Throwable t) {
        }
        }

        // A. Custom Like Reaction Animation — hooks IG v457's real ARES_LIKE_ACTIVATION / RINGS_LIKE_LAUFEY enum resolver
        if (!FeatureFlags.changeLikeReactions) {
        } else if (bridge != null) {
        try {
            int likeCount = 0;
            StringBuilder resolvedVia = new StringBuilder();

            List<ClassData> enumClasses = bridge.findClass(FindClass.create()
                    .matcher(ClassMatcher.create().usingStrings("ARES_LIKE_ACTIVATION", "RINGS_LIKE_LAUFEY")));
            for (ClassData cd : enumClasses) {
                try {
                    Class<?> enumCls = XposedHelpers.findClassIfExists(cd.getName(), classLoader);
                    if (enumCls == null || !enumCls.isEnum()) continue;
                    final Object[] constants = enumCls.getEnumConstants();
                    if (constants == null || constants.length == 0) continue;

                    List<MethodData> providers = bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().returnType(enumCls.getName())));
                    int providerHooks = 0;
                    for (MethodData pmd : providers) {
                        if (providerHooks >= 12) break;
                        if (cd.getName().equals(pmd.getClassName())) continue; // skip enum valueOf/values
                        try {
                            Method pm = pmd.getMethodInstance(classLoader);
                            if (Modifier.isAbstract(pm.getModifiers())) continue;
                            String sig = pm.getDeclaringClass().getName() + "." + pm.getName() + ":" + pm.getParameterCount() + ":like_anim";
                            if (!HOOKED_SIGS.add(sig)) { providerHooks++; continue; }
                            XposedBridge.hookMethod(pm, new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    if (!FeatureFlags.changeLikeReactions) return;
                                    String desired = FeatureFlags.likeReactionAnimation;
                                    if (desired == null || desired.isEmpty() || "DEFAULT".equalsIgnoreCase(desired)) return;
                                    Object matched = resolveLikeEnumConstant(constants, desired);
                                    if (matched != null) {
                                        param.setResult(matched);
                                    }
                                }
                            });
                            providerHooks++;
                            likeCount++;
                        } catch (Throwable ignored) {}
                    }
                    if (providerHooks > 0) {
                        resolvedVia.append(enumCls.getSimpleName()).append("(").append(providerHooks).append(") ");
                        break;
                    }
                } catch (Throwable ignored) {}
            }

            // Secondary visual burst on IgBouncyUfiButtonImageView for immediate tactile feedback
            Class<?> bouncyClass = XposedHelpers.findClassIfExists(
                    "com.instagram.ui.widget.bouncyufibutton.IgBouncyUfiButtonImageView", classLoader);
            if (bouncyClass != null && HOOKED_SIGS.add("IgBouncyUfiButtonImageView.setSelected:like_anim")) {
                XposedHelpers.findAndHookMethod(bouncyClass, "setSelected", boolean.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.changeLikeReactions) return;
                        if (Boolean.TRUE.equals(param.args[0]) && param.thisObject instanceof View v) {
                            String customAnim = FeatureFlags.likeReactionAnimation;
                            if (customAnim != null && !customAnim.isEmpty() && !"DEFAULT".equalsIgnoreCase(customAnim)) {
                                float peak = "VALENTINE_LIKE".equalsIgnoreCase(customAnim) ? 1.42f
                                        : "RINGS_LIKE_LAUFEY".equalsIgnoreCase(customAnim) ? 1.36f : 1.30f;
                                v.animate().scaleX(peak).scaleY(peak).setDuration(130)
                                        .withEndAction(() -> v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(130).start())
                                        .start();
                            }
                        }
                    }
                });
                likeCount++;
                resolvedVia.append("IgBouncyUfiButtonImageView");
            }
        } catch (Throwable t) {
        }
        }

        // D. Activity History Logger & Feed/Story Sound Unmuter on ReelViewerFragment / Media bind
        if (!FeatureFlags.storiesStartWithSound && !FeatureFlags.enableActivityHistory) {
        } else if (bridge != null) {
        try {
            List<MethodData> bindMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("ReelViewerFragment.onCurrentActiveItemBound")));
            int bindCount = 0;
            for (MethodData md : bindMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":reel_bind";
                    if (!HOOKED_SIGS.add(sig)) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context ctx = AndroidAppHelper.currentApplication();
                            if (ctx == null) return;

                            // Stories Start With Sound
                            if (FeatureFlags.storiesStartWithSound) {
                                forceAudioUnmuted(ctx);
                            }

                            // Log real Story metadata (username, type, mediaId) to Activity History
                            if (FeatureFlags.enableActivityHistory) {
                                for (Object arg : param.args) {
                                    if (arg != null && arg.getClass().getName().equals("com.instagram.model.reels.ReelItem")) {
                                        recordReelItemActivity(ctx, arg);
                                        break;
                                    }
                                }
                            }
                        }
                    });
                    bindCount++;
                } catch (Throwable ignored) {}
            }
            if (bindCount > 0) {
            }
        } catch (Throwable t) {
        }
        }

        // E. Prevent DM Message List Autoscroll when reading older messages (R8-safe!)
        if (!FeatureFlags.preventDmMessageListAutoscroll) {
        } else if (bridge != null) {
        try {
            int autoScrollHooks = 0;
            StringBuilder detail = new StringBuilder();
            XC_MethodHook scrollPosGuard = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.preventDmMessageListAutoscroll) return;
                    if (param.args.length < 1 || !(param.args[0] instanceof Integer targetPos)) return;
                    if (targetPos == 0 && param.thisObject instanceof View rv) {
                        int id = rv.getId();
                        if (id != View.NO_ID && (id >>> 24) != 0x01) {
                            try {
                                String entry = rv.getResources().getResourceEntryName(id);
                                if (entry != null && entry.contains("message_list") && rv.canScrollVertically(1)) {
                                    param.setResult(null);
                                }
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            };

            // 1. Try exact unobfuscated RecyclerView methods if present
            Class<?> rvClass = XposedHelpers.findClassIfExists("androidx.recyclerview.widget.RecyclerView", classLoader);
            if (rvClass != null) {
                Method exactScroll = XposedHelpers.findMethodExactIfExists(rvClass, "scrollToPosition", int.class);
                if (exactScroll != null) {
                    if (HOOKED_SIGS.add("RV.scrollToPosition:autoscroll")) {
                        XposedBridge.hookMethod(exactScroll, scrollPosGuard);
                    }
                    autoScrollHooks++;
                    detail.append("RV.scrollToPosition ");
                }
                Method exactSmooth = XposedHelpers.findMethodExactIfExists(rvClass, "smoothScrollToPosition", int.class);
                if (exactSmooth != null) {
                    if (HOOKED_SIGS.add("RV.smoothScrollToPosition:autoscroll")) {
                        XposedBridge.hookMethod(exactSmooth, scrollPosGuard);
                    }
                    autoScrollHooks++;
                    detail.append("RV.smoothScrollToPosition ");
                }
            }

            // 2. If R8 obfuscated RecyclerView.scrollToPosition(int), locate it via AOSP log strings
            if (autoScrollHooks == 0) {
                String[] rvAnchors = {
                        "Cannot scroll to position a LayoutManager set",
                        "Cannot smooth scroll without a LayoutManager set"
                };
                for (String anchor : rvAnchors) {
                    try {
                        List<MethodData> rvMethods = bridge.findMethod(FindMethod.create()
                                .matcher(MethodMatcher.create()
                                        .declaredClass("androidx.recyclerview.widget.RecyclerView")
                                        .paramTypes("int")
                                        .usingStrings(anchor)));
                        for (MethodData md : rvMethods) {
                            try {
                                Method m = md.getMethodInstance(classLoader);
                                String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":autoscroll";
                                if (!HOOKED_SIGS.add(sig)) { autoScrollHooks++; continue; }
                                XposedBridge.hookMethod(m, scrollPosGuard);
                                autoScrollHooks++;
                                detail.append("RV.").append(m.getName()).append("(int) ");
                            } catch (Throwable ignored) {}
                        }
                    } catch (Throwable ignored) {}
                }
            }

            // 3. Only attach View.scrollBy(int, int) fallback when Prevent DM Autoscroll is actually enabled
            //    (hooking View.scrollBy globally deoptimizes touch scrolling across the entire app!).
            if (FeatureFlags.preventDmMessageListAutoscroll && autoScrollHooks == 0
                    && HOOKED_SIGS.add("View.scrollBy:autoscroll")) {
                XposedHelpers.findAndHookMethod(View.class, "scrollBy", int.class, int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.preventDmMessageListAutoscroll) return;
                        int dy = (int) param.args[1];
                        if (dy <= 0) return;
                        View v = (View) param.thisObject;
                        int id = v.getId();
                        if (id == View.NO_ID || (id >>> 24) == 0x01) return;
                        try {
                            String entry = v.getResources().getResourceEntryName(id);
                            if (entry != null && entry.contains("message_list") && dy > 250 && v.canScrollVertically(1)) {
                                param.setResult(null);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                autoScrollHooks++;
                detail.append("View.scrollBy");
            }

        } catch (Throwable t) {
        }
        }

        // E. Copy Bio on IG v457 — hook User biography getter so Litho/R8-stripped profile bios always resolve cleanly
        if (FeatureFlags.enableCopyBio && bridge != null) {
            installCopyBioProfileHook(bridge, classLoader);
        }
    }

    // ── Copy Bio (IG v457 User biography capture + Litho/TextView long-press detector) ──

    private static void recordObservedBio(String raw) {
        if (raw == null) return;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 800) return;
        sLastObservedProfileBio = trimmed;
        sRecentProfileBios.remove(trimmed);
        sRecentProfileBios.addFirst(trimmed);
        while (sRecentProfileBios.size() > 14) {
            sRecentProfileBios.pollLast();
        }
    }

    private void installCopyBioProfileHook(DexKitBridge bridge, ClassLoader classLoader) {
        try {
            XC_MethodHook bioCaptureHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.enableCopyBio) return;
                    Object res = param.getResult();
                    if (res instanceof String s && !s.trim().isEmpty()) {
                        recordObservedBio(s);
                    }
                }
            };

            if (DexKitCache.isCacheValid()) {
                List<Method> cached = DexKitCache.loadMethods("Hollowify_user_bio_getters_v2", classLoader);
                if (cached != null && !cached.isEmpty()) {
                    for (Method m : cached) {
                        String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":copy_bio";
                        if (HOOKED_SIGS.add(sig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, bioCaptureHook);
                        }
                    }
                    ModuleLog.line("(Hollowify | CopyBio): ✅ hooked " + cached.size() + " bio getter(s) from cache");
                    return;
                }
            }

            List<Method> hooked = new ArrayList<>();
            // Strategy 1: User's 0-arg String method referencing "biography" (verified User.A6e()String on IG v457)
            List<MethodData> userBioMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .declaredClass("com.instagram.user.model.User")
                            .returnType("java.lang.String")
                            .paramCount(0)
                            .usingStrings("biography")));
            for (MethodData md : userBioMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (Modifier.isAbstract(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) continue;
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":copy_bio";
                    if (HOOKED_SIGS.add(sig)) {
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, bioCaptureHook);
                    }
                    hooked.add(m);
                } catch (Throwable ignored) {}
            }

            // Strategy 2: Any 0-arg String getter referencing "biography" (UserDict / LiveTreeUserDict fallback)
            if (hooked.isEmpty()) {
                List<MethodData> dictBioMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .returnType("java.lang.String")
                                .paramCount(0)
                                .usingStrings("biography")));
                for (MethodData md : dictBioMethods) {
                    if (hooked.size() >= 6) break;
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        if (Modifier.isAbstract(m.getModifiers()) || Modifier.isStatic(m.getModifiers())) continue;
                        String cn = m.getDeclaringClass().getName();
                        if (cn.contains("Json") || cn.contains("Parser") || cn.contains("Helper")) continue;
                        String sig = cn + "." + m.getName() + ":copy_bio";
                        if (HOOKED_SIGS.add(sig)) {
                            m.setAccessible(true);
                            XposedBridge.hookMethod(m, bioCaptureHook);
                        }
                        hooked.add(m);
                    } catch (Throwable ignored) {}
                }
            }

            if (!hooked.isEmpty()) {
                DexKitCache.saveMethods("Hollowify_user_bio_getters_v2", hooked);
                ModuleLog.line("(Hollowify | CopyBio): ✅ hooked " + hooked.size() + " User bio getter(s)");
            }
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | CopyBio): ⚠️ " + t.getMessage());
        }
    }

    private static Runnable sPendingBioLongPress = null;
    private static float sBioDownX = 0f;
    private static float sBioDownY = 0f;

    private static void installCopyBioLongPressDetector() {
        if (!HOOKED_SIGS.add("Activity.dispatchTouchEvent:hollowify_copy_bio")) return;
        try {
            XposedHelpers.findAndHookMethod(Activity.class, "dispatchTouchEvent", MotionEvent.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.enableCopyBio) return;
                    MotionEvent ev = (MotionEvent) param.args[0];
                    if (ev == null) return;
                    final Activity act = (Activity) param.thisObject;
                    if (act == null || act.isFinishing()) return;

                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        cancelPendingBioLongPress();
                        final float rawX = ev.getRawX();
                        final float rawY = ev.getRawY();
                        sBioDownX = rawX;
                        sBioDownY = rawY;
                        sPendingBioLongPress = () -> {
                            sPendingBioLongPress = null;
                            try {
                                handleBioLongPressAt(act, rawX, rawY);
                            } catch (Throwable ignored) {}
                        };
                        MAIN_HANDLER.postDelayed(sPendingBioLongPress, 560L);
                    } else if (action == MotionEvent.ACTION_MOVE) {
                        if (sPendingBioLongPress != null) {
                            int slop = ViewConfiguration.get(act).getScaledTouchSlop();
                            float dx = Math.abs(ev.getRawX() - sBioDownX);
                            float dy = Math.abs(ev.getRawY() - sBioDownY);
                            if (dx > slop || dy > slop) {
                                cancelPendingBioLongPress();
                            }
                        }
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                            || action == MotionEvent.ACTION_POINTER_DOWN) {
                        cancelPendingBioLongPress();
                    }
                }
            });
        } catch (Throwable t) {
            ModuleLog.line("(Hollowify | CopyBio): ⚠️ touch detector failed: " + t.getMessage());
        }
    }

    private static void cancelPendingBioLongPress() {
        Runnable r = sPendingBioLongPress;
        if (r != null) {
            MAIN_HANDLER.removeCallbacks(r);
            sPendingBioLongPress = null;
        }
    }

    private static void handleBioLongPressAt(Activity act, float rawX, float rawY) {
        if (!FeatureFlags.enableCopyBio || act == null || act.isFinishing() || act.getWindow() == null) return;
        View decor = act.getWindow().getDecorView();
        if (decor == null) return;

        View hit = findDeepestVisibleViewAt(decor, rawX, rawY);
        if (hit == null || hit instanceof EditText) return;

        // Ignore full-screen views (e.g. story/reel video canvas)
        int rootH = decor.getHeight();
        if (rootH > 0 && hit.getHeight() > rootH * 0.55f) return;

        // Collect candidate text from hit view and its immediate parent (for Litho ComponentHost text spans)
        List<String> texts = new ArrayList<>();
        collectViewTexts(hit, texts);
        if (texts.isEmpty() && hit.getParent() instanceof View parentView
                && (rootH <= 0 || parentView.getHeight() <= rootH * 0.40f)) {
            collectViewTexts(parentView, texts);
        }

        // 1. Exact/prefix/substring match against real User.biography strings observed on IG v457
        String matchedBio = matchObservedBio(texts);

        // 2. Fallback: XML ID contains "bio" (legacy builds)
        if (matchedBio == null && hasBioIdInHierarchy(hit)) {
            if (!texts.isEmpty()) {
                matchedBio = longestNonTrivial(texts);
            } else if (sLastObservedProfileBio != null && !sLastObservedProfileBio.isEmpty()) {
                matchedBio = sLastObservedProfileBio;
            }
        }

        // 3. Fallback: we are clearly on a Profile header screen (has Posts/Followers/Following or Edit profile/Follow)
        //    and the user long-pressed a non-button text block in the upper half of the screen
        if (matchedBio == null && rootH > 0 && rawY < rootH * 0.52f && isProfileHeaderVisible(decor)) {
            String cand = longestNonTrivial(texts);
            if (cand != null && !isProfileActionOrStatLabel(cand)) {
                // If we also observed a User bio whose first line overlaps, prefer the full untruncated bio
                matchedBio = cand;
            }
        }

        if (matchedBio == null || matchedBio.trim().isEmpty()) return;
        String finalBio = matchedBio.trim();

        ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Instagram Bio", finalBio));
        }
        try {
            hit.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Throwable ignored) {}
        Toast.makeText(act, "Bio copied to clipboard", Toast.LENGTH_SHORT).show();
    }

    private static View findDeepestVisibleViewAt(View root, float rawX, float rawY) {
        if (root == null || root.getVisibility() != View.VISIBLE || root.getAlpha() <= 0.01f) return null;
        int[] loc = new int[2];
        root.getLocationOnScreen(loc);
        int left = loc[0], top = loc[1], right = left + root.getWidth(), bottom = top + root.getHeight();
        if (rawX < left || rawX > right || rawY < top || rawY > bottom) return null;

        if (root instanceof ViewGroup vg) {
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                View child = vg.getChildAt(i);
                View found = findDeepestVisibleViewAt(child, rawX, rawY);
                if (found != null) return found;
            }
        }
        return root;
    }

    private static void collectViewTexts(View v, List<String> out) {
        if (v == null) return;
        if (v instanceof TextView tv) {
            CharSequence t = tv.getText();
            if (t != null && t.length() > 0) out.add(t.toString().trim());
        }
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0) out.add(cd.toString().trim());

        // Litho ComponentHost renders text via TextDrawable exposed through getTextContent().getTextItems()
        String cn = v.getClass().getName();
        if (cn.contains("ComponentHost") || cn.contains("Litho")) {
            try {
                Method gtc = v.getClass().getMethod("getTextContent");
                Object tc = gtc.invoke(v);
                if (tc != null) {
                    Method gti = tc.getClass().getMethod("getTextItems");
                    Object items = gti.invoke(tc);
                    if (items instanceof List<?> list) {
                        for (Object item : list) {
                            if (item instanceof CharSequence cs && cs.length() > 0) {
                                out.add(cs.toString().trim());
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private static String matchObservedBio(List<String> tappedTexts) {
        if (tappedTexts.isEmpty() || sRecentProfileBios.isEmpty()) return null;
        for (String tapped : tappedTexts) {
            if (tapped == null) continue;
            String normTap = normalizeForBioMatch(tapped);
            if (normTap.length() < 3) continue;
            for (String bio : sRecentProfileBios) {
                String normBio = normalizeForBioMatch(bio);
                if (normBio.isEmpty()) continue;
                if (normBio.equals(normTap)) return bio;
                // Handle truncated "... more" bio rendered on profile header
                String strippedMore = normTap.replaceAll("(\\.\\.\\.|…)\\s*more$", "").trim();
                if (strippedMore.length() >= 6 && (normBio.startsWith(strippedMore) || normBio.contains(strippedMore))) {
                    return bio;
                }
                if (normBio.length() >= 8 && normTap.contains(normBio.substring(0, Math.min(normBio.length(), 18)))) {
                    return bio;
                }
            }
        }
        return null;
    }

    private static String normalizeForBioMatch(String s) {
        return s.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim().toLowerCase(Locale.US);
    }

    private static boolean hasBioIdInHierarchy(View v) {
        View cur = v;
        int depth = 0;
        while (cur != null && depth++ < 4) {
            int id = cur.getId();
            if (id != View.NO_ID && (id >>> 24) != 0x01) {
                try {
                    String name = cur.getResources().getResourceEntryName(id);
                    if (name != null && name.toLowerCase(Locale.US).contains("bio")) return true;
                } catch (Throwable ignored) {}
            }
            cur = (cur.getParent() instanceof View pv) ? pv : null;
        }
        return false;
    }

    private static boolean isProfileHeaderVisible(View root) {
        boolean[] flags = new boolean[2]; // [0]=followers/posts stat, [1]=edit/follow/message action
        scanProfileHeaderMarkers(root, flags, 0);
        return flags[0] && flags[1];
    }

    private static void scanProfileHeaderMarkers(View v, boolean[] flags, int depth) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth > 14 || (flags[0] && flags[1])) return;
        String text = null;
        if (v instanceof TextView tv && tv.getText() != null) {
            text = tv.getText().toString().trim().toLowerCase(Locale.US);
        } else if (v.getContentDescription() != null) {
            text = v.getContentDescription().toString().trim().toLowerCase(Locale.US);
        }
        if (text != null && !text.isEmpty() && text.length() <= 32) {
            if (text.equals("followers") || text.equals("following") || text.contains("followers")) {
                flags[0] = true;
            } else if (text.equals("edit profile") || text.equals("share profile")
                    || text.equals("follow") || text.equals("following") || text.equals("message")) {
                flags[1] = true;
            }
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                scanProfileHeaderMarkers(vg.getChildAt(i), flags, depth + 1);
                if (flags[0] && flags[1]) return;
            }
        }
    }

    private static String longestNonTrivial(List<String> texts) {
        String best = null;
        for (String t : texts) {
            if (t == null) continue;
            String s = t.trim();
            if (s.length() < 3) continue;
            if (best == null || s.length() > best.length()) best = s;
        }
        return best;
    }

    private static boolean isProfileActionOrStatLabel(String s) {
        String low = s.trim().toLowerCase(Locale.US);
        return low.equals("follow") || low.equals("following") || low.equals("requested")
                || low.equals("message") || low.equals("email") || low.equals("edit profile")
                || low.equals("share profile") || low.equals("posts") || low.equals("followers")
                || low.equals("highlights") || low.equals("new") || low.matches("^[\\d.,kmb]+$");
    }

    private static boolean containsLabel(List<CharSequence> list, String target) {
        for (CharSequence cs : list) {
            if (cs != null && target.contentEquals(cs)) return true;
        }
        return false;
    }

    private static void forceAudioUnmuted(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, max / 4), 0);
            }
        } catch (Throwable ignored) {}
    }

    // ── Like Animation Enum Resolver & Activity History Persistence / Viewer ──

    private static Object resolveLikeEnumConstant(Object[] constants, String desired) {
        for (Object c : constants) {
            if (c != null && desired.equalsIgnoreCase(c.toString())) return c;
        }
        String key = desired.toUpperCase(Locale.US);
        for (Object c : constants) {
            if (c != null && c.toString().toUpperCase(Locale.US).contains(key)) return c;
        }
        // Fallback for VALENTINE_LIKE if named slightly differently in newer builds
        if (key.contains("VALENTINE")) {
            for (Object c : constants) {
                if (c != null && c.toString().toUpperCase(Locale.US).contains("ARES")) return c;
            }
        }
        return null;
    }

    private static volatile String sLastLoggedReelId = null;

    private static void recordReelItemActivity(Context ctx, Object reelItem) {
        try {
            String mediaId = null;
            try {
                Object rid = reelItem.getClass().getMethod("getId").invoke(reelItem);
                if (rid instanceof String s && !s.isEmpty()) mediaId = s.split("_")[0];
            } catch (Throwable ignored) {}
            if (mediaId != null && mediaId.equals(sLastLoggedReelId)) return; // deduplicate rapid re-binds
            sLastLoggedReelId = mediaId;

            String username = extractUsernameReflective(reelItem);
            boolean isVideo = false;
            try {
                List<String> urls = FeedVideoDownloadHook.extractAllUrlsFromMedia(ctx, reelItem);
                if (urls != null && !urls.isEmpty()) {
                    isVideo = FeedVideoDownloadHook.isVideoUrl(urls.get(0));
                }
            } catch (Throwable ignored) {}

            String label = (username != null && !username.isEmpty() ? "@" + username : "Story")
                    + " • " + (isVideo ? "Video" : "Photo")
                    + (mediaId != null ? " (#" + mediaId + ")" : "");
            recordActivityHistoryItem(ctx, "STORY_VIEW", label, username);
        } catch (Throwable ignored) {}
    }

    private static String extractUsernameReflective(Object obj) {
        if (obj == null) return null;
        try {
            // Walk fields up to depth 2 looking for a com.instagram.user.model.User or getUsername()
            Object user = findUserObject(obj, 0);
            if (user != null) {
                try {
                    Object u = user.getClass().getMethod("getUsername").invoke(user);
                    if (u instanceof String s && !s.isEmpty()) return s;
                } catch (Throwable ignored) {}
                for (Method m : user.getClass().getDeclaredMethods()) {
                    if (m.getParameterCount() == 0 && m.getReturnType() == String.class
                            && m.getName().toLowerCase(Locale.US).contains("username")) {
                        m.setAccessible(true);
                        Object u = m.invoke(user);
                        if (u instanceof String s && !s.isEmpty()) return s;
                    }
                }
            }
            String fallback = FeedVideoDownloadHook.extractUsernameFromMediaObject(obj);
            if (fallback != null && !fallback.isEmpty() && !"unknown".equalsIgnoreCase(fallback)) {
                return fallback;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object findUserObject(Object obj, int depth) {
        if (obj == null || depth > 2) return null;
        String cn = obj.getClass().getName();
        if (cn.equals("com.instagram.user.model.User")) return obj;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v == null) continue;
                    String vcn = v.getClass().getName();
                    if (vcn.equals("com.instagram.user.model.User")) return v;
                    if (depth < 2 && (vcn.startsWith("com.instagram.") || vcn.startsWith("X."))) {
                        Object nested = findUserObject(v, depth + 1);
                        if (nested != null) return nested;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    public static void recordActivityHistoryItem(Context context, String type, String summary) {
        recordActivityHistoryItem(context, type, summary, null);
    }

    public static void recordActivityHistoryItem(Context context, String type, String summary, String username) {
        if (context == null || !FeatureFlags.enableActivityHistory) return;
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_HISTORY, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY_ACTIVITY_LOG, "[]");
            JSONArray arr = new JSONArray(raw);
            JSONObject entry = new JSONObject();
            entry.put("ts", System.currentTimeMillis());
            entry.put("type", type);
            entry.put("summary", summary != null && summary.length() > 140 ? summary.substring(0, 140) : summary);
            if (username != null && !username.isEmpty()) {
                entry.put("username", username);
            }

            JSONArray next = new JSONArray();
            next.put(entry);
            int limit = Math.min(arr.length(), 149);
            for (int i = 0; i < limit; i++) {
                next.put(arr.get(i));
            }
            sp.edit().putString(KEY_ACTIVITY_LOG, next.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static String exportActivityHistoryText(Context context) {
        if (context == null) return "";
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_HISTORY, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_ACTIVITY_LOG, "[]"));
            if (arr.length() == 0) {
                return "No activity recorded yet.\n\nEnable 'Activity History Logger' and view Stories in Instagram.";
            }
            SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault());
            StringBuilder sb = new StringBuilder();
            sb.append("Recorded Story Activity (").append(arr.length()).append("):\n\n");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                sb.append("[").append(sdf.format(new Date(o.optLong("ts")))).append("] ")
                        .append(o.optString("summary")).append("\n");
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return "Error loading activity history: " + t.getMessage();
        }
    }

    public static void showActivityHistoryDialog(Context context) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS_HISTORY, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_ACTIVITY_LOG, "[]"));
            SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault());
            if (arr.length() == 0) {
                new AlertDialog.Builder(context)
                        .setTitle("📜 Hollowify Activity History (0)")
                        .setMessage("No activity recorded yet.\n\nEnable 'Activity History' and view Stories in Instagram.")
                        .setPositiveButton("Close", null)
                        .show();
                return;
            }
            final String[] rows = new String[arr.length()];
            final String[] users = new String[arr.length()];
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                users[i] = o.optString("username", "");
                rows[i] = "[" + sdf.format(new Date(o.optLong("ts"))) + "] " + o.optString("summary");
            }
            new AlertDialog.Builder(context)
                    .setTitle("📜 Activity History (" + arr.length() + ") — Tap to Open Profile")
                    .setItems(rows, (d, which) -> {
                        String u = users[which];
                        if (u != null && !u.isEmpty()) {
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/" + u + "/"));
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                context.startActivity(i);
                            } catch (Throwable t) {
                                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Username", "@" + u));
                                Toast.makeText(context, "Copied @" + u, Toast.LENGTH_SHORT).show();
                            }
                        } else {
                            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Activity", rows[which]));
                            Toast.makeText(context, "Copied entry", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Clear History", (d, w) -> {
                        sp.edit().putString(KEY_ACTIVITY_LOG, "[]").apply();
                        Toast.makeText(context, "Activity history cleared", Toast.LENGTH_SHORT).show();
                    })
                    .show();
        } catch (Throwable t) {
            Toast.makeText(context, "Error loading activity history: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}
