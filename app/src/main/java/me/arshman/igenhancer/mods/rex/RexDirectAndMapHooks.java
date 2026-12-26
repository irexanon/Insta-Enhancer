package me.arshman.igenhancer.mods.rex;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.R;
import me.arshman.igenhancer.mods.ghost.KeepUnsentMessagesHook;
import me.arshman.igenhancer.utils.core.SettingsManager;
import me.arshman.igenhancer.utils.dialog.DialogUtils;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.ghost.UnsentLog;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native Xposed implementation of Rex Feats 01–22:
 * - Category 1 (F01–F12): Direct Messaging, REAL Mass Unsend & Self-Destruct Suite
 * - Category 2 (F13–F16): Friend Map & Live Location Radar Suite
 * - Category 3 (F17–F22): Inbox Notes, Pog Videos & Music Notes Suite
 */
public class RexDirectAndMapHooks {

    private static final String TAG_REX_DM_BTN = "ie_rex_dm_btn";
    private static final String PREFS_REX_DM = "ie_rex_dm_store";
    private static final String KEY_EDIT_HISTORY = "dm_edit_history_json";
    private static final String KEY_PER_CHAT_RULES = "per_chat_ghost_rules_json";
    private static final String KEY_LOCAL_PINS = "dm_local_pins_json";
    private static final int REQ_PICK_VOICE_AUDIO = 0x5205;

    private static final ScheduledExecutorService UNSEND_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ie-rex-unsend-queue");
                t.setDaemon(true);
                return t;
            });

    private static final AtomicBoolean sUnsendQueuePaused = new AtomicBoolean(false);
    private static final Random JITTER_RNG = new Random();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final long sSessionStartMs = System.currentTimeMillis();

    // Per-thread session message IDs for F02 (Auto-Unsend After Seen) & F03 (Auto-Unsend On Exit)
    private static final Map<String, Set<String>> sSentItemIdsByThread = new ConcurrentHashMap<>();
    private static volatile String sCurrentThreadId = null;

    public static void trackOwnSessionMessageIfRecent(String threadId, String itemId, long timestampMs) {
        if (threadId == null || threadId.isEmpty() || itemId == null || itemId.isEmpty()) return;
        // Only track messages sent during this session so F02/F03 never accidentally unsend old history
        if (timestampMs > 0L && timestampMs < (sSessionStartMs - 5_000L)) return;
        sSentItemIdsByThread.computeIfAbsent(threadId, k -> ConcurrentHashMap.newKeySet()).add(itemId);
    }

    public static boolean isPerChatRuleActiveForCurrentThread(int ruleBit) {
        if (!FeatureFlags.rexPerChatGhostRules) return false;
        String tid = sCurrentThreadId != null ? sCurrentThreadId : RexNativeDirectEngine.getCurrentThreadId();
        if (tid == null || tid.isEmpty()) return false;
        Context ctx = AndroidAppHelper.currentApplication();
        return ctx != null && (getPerChatGhostMask(ctx, tid) & ruleBit) != 0;
    }

    // Cache of messageId -> latest seen plaintext (for F04 Edit History & F10 Instamadillo E2EE)
    private static final Map<String, String> sMessagePlaintextCache =
            Collections.synchronizedMap(new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 400;
                }
            });

    // Cached IG resource IDs for DM thread & Chat Details action bar injection
    private static int sThreadHeaderId, sThreadDetailsHeaderId, sActionBarEndId, sBackButtonId, sLeftContainerId, sHeaderTitleId;

    // Per-Chat Ghost Rule Bitmask Constants (F08)
    public static final int RULE_GHOST_SEEN       = 1;
    public static final int RULE_GHOST_TYPING     = 1 << 1;
    public static final int RULE_GHOST_VIEW_ONCE  = 1 << 2;
    public static final int RULE_GHOST_SCREENSHOT = 1 << 3;
    public static final int RULE_AUTO_UNSEND_EXIT = 1 << 4;

    // Armed audio file path for F05 native MediaRecorder voice-note swap
    private static volatile String sArmedVoiceNoteAudioPath = null;
    private static volatile String sLastMediaRecorderOutputPath = null;
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    public void install(DexKitBridge bridge, ClassLoader classLoader) {
        installImmediateHooks(classLoader);
        installDexKitHooks(bridge, classLoader);
    }

    /** Fast non-DexKit hooks safe to install during Application.attach() — strictly flag-gated! */
    public void installImmediateHooks(ClassLoader classLoader) {
        RexNativeDirectEngine.installImmediateHooks(classLoader);
        if (isAnyRexDmSuiteEnabled() || FeatureFlags.rexVoiceNoteAudioFileUpload) {
            installDirectThreadActionButton();
        }
        if (FeatureFlags.rexBypassDmNudityBlur
                || FeatureFlags.rexHideInboxNotesTray
                || FeatureFlags.rexMultiLineStyledNotes
                || FeatureFlags.rexVoiceNoteAudioFileUpload) {
            installDmComposerAndNotesViewHooks(classLoader);
        }
    }

    /** Heavy DexKit-based Rex Direct & Map hooks — run on background daemon thread, flag-gated! */
    public void installDexKitHooks(DexKitBridge bridge, ClassLoader classLoader) {
        boolean needDmCore = isAnyRexDmSuiteEnabled();
        if (needDmCore) {
            RexNativeDirectEngine.installDexKitHooks(bridge, classLoader);
            installDirectThreadStoreHooks(bridge, classLoader);
        }
        if (FeatureFlags.rexScheduledDmMessages) {
            RexScheduledMessageEngine.install(bridge, classLoader);
        }
        if (FeatureFlags.rexVoiceNoteAudioFileUpload || FeatureFlags.rexAutoSendSilently
                || FeatureFlags.rexAutoUnsendAfterSeen || FeatureFlags.rexAutoUnsendOnExit) {
            installNativeVoiceSwapAndSilentHooks(bridge, classLoader);
        }
        if (FeatureFlags.rexTrueInvisiblePresence || FeatureFlags.spoofLastSeen) {
            installMqttTrueInvisiblePresenceHook(bridge, classLoader);
        }
        if (FeatureFlags.rexBypassDmNudityBlur) {
            installNudityDetectionBypassHook(bridge, classLoader);
        }
        if (FeatureFlags.rexGhostFriendMap) {
            installFriendMapAndNotesHooks(bridge, classLoader);
        }
    }

    public static boolean needsDexKit() {
        return isAnyRexDmSuiteEnabled()
                || FeatureFlags.rexVoiceNoteAudioFileUpload
                || FeatureFlags.rexTrueInvisiblePresence
                || FeatureFlags.spoofLastSeen
                || FeatureFlags.rexBypassDmNudityBlur
                || FeatureFlags.rexGhostFriendMap;
    }

    // ── Visible In-DM Rex Power Button (Multi-Trigger: ViewAttach + onResume) ──

    private static boolean isAnyRexDmSuiteEnabled() {
        if (RexFeedAndSecurityHooks.isStealthPanicActive()) return false;
        return FeatureFlags.rexMassUnsendAll
                || FeatureFlags.rexAutoUnsendAfterSeen
                || FeatureFlags.rexAutoUnsendOnExit
                || FeatureFlags.rexDmEditHistoryViewer
                || FeatureFlags.rexPerChatGhostRules
                || FeatureFlags.rexAutoSendSilently
                || FeatureFlags.rexLocalPinsAndChatExporter
                || FeatureFlags.rexScheduledDmMessages;
    }

    private void installDirectThreadActionButton() {
        if (!HOOKED_SIGS.add("installDirectThreadActionButton")) return;
        try {
            // Trigger 1: Activity.onResume (async pref sync + O(1) activity ref + one-shot DM header check)
            XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final Activity activity = (Activity) param.thisObject;
                    if (activity == null) return;
                    String clsName = activity.getClass().getName();
                    if (!clsName.equals("com.instagram.modal.ModalActivity")
                            && !clsName.equals("com.instagram.mainactivity.InstagramMainActivity")) {
                        return;
                    }
                    // Async off-UI-thread companion pref sync (NEVER block Main Thread on ContentProvider IPC!)
                    RexNativeDirectEngine.onActivityResumed(activity);
                    if (!isAnyRexDmSuiteEnabled()) return;
                    // One-shot check only — View.onAttachedToWindow handles newly opened DM threads
                    // without registering a permanent OnGlobalLayoutListener on decorView!
                    activity.runOnUiThread(() -> tryInjectRexDmButton(activity));
                }
            });

            // Trigger 2: View.onAttachedToWindow — fires EVERY time ANY DM chat fragment opens
            // (Chat #1, Chat #2, Chat #100 in InstagramMainActivity OR ModalActivity!)
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @SuppressLint("DiscouragedApi")
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!isAnyRexDmSuiteEnabled()) return;
                    View v = (View) param.thisObject;
                    int id = v.getId();
                    if (id == View.NO_ID || (id >>> 24) == 0x01) return;

                    Activity act = unwrapActivity(v.getContext());
                    if (act == null) return;
                    ensureDmHeaderIds(act);

                    if ((sThreadHeaderId != 0 && id == sThreadHeaderId)
                            || (sThreadDetailsHeaderId != 0 && id == sThreadDetailsHeaderId)
                            || (sBackButtonId != 0 && id == sBackButtonId)
                            || (sHeaderTitleId != 0 && id == sHeaderTitleId)) {
                        v.post(() -> tryInjectRexDmButton(act));
                        v.postDelayed(() -> tryInjectRexDmButton(act), 320);
                    }
                }
            });

            // Trigger 3: View.onDetachedFromWindow — triggers F03 Auto-Unsend On Exit inside BOTH
            // InstagramMainActivity (fragment pop / Back press) AND ModalActivity!
            XposedHelpers.findAndHookMethod(View.class, "onDetachedFromWindow", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    View v = (View) param.thisObject;
                    int id = v.getId();
                    if (sThreadHeaderId == 0 || id != sThreadHeaderId) return;
                    Activity act = unwrapActivity(v.getContext());
                    if (act == null) return;
                    String tid = resolveThreadIdFromActivity(act);
                    if (tid == null || tid.isEmpty()) tid = sCurrentThreadId;
                    maybeTriggerAutoUnsendOnExit(act, tid);
                }
            });

            // F03: Auto-Unsend on Chat Exit when ModalActivity finishes
            XposedHelpers.findAndHookMethod(Activity.class, "onDestroy", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Activity activity = (Activity) param.thisObject;
                    if (!activity.getClass().getName().equals("com.instagram.modal.ModalActivity")) return;
                    String tid = resolveThreadIdFromActivity(activity);
                    if (tid == null || tid.isEmpty()) tid = sCurrentThreadId;
                    maybeTriggerAutoUnsendOnExit(activity, tid);
                }
            });

            // F05: Handle audio file selection from system picker (ACTION_GET_CONTENT)
            XposedHelpers.findAndHookMethod(Activity.class, "onActivityResult",
                    int.class, int.class, Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int reqCode = (int) param.args[0];
                            if (reqCode != REQ_PICK_VOICE_AUDIO) return;
                            param.setResult(null);
                            int resCode = (int) param.args[1];
                            Intent data = (Intent) param.args[2];
                            Activity act = (Activity) param.thisObject;
                            if (resCode != Activity.RESULT_OK || data == null || data.getData() == null || act == null) {
                                return;
                            }
                            Uri pickedUri = data.getData();
                            new Thread(() -> {
                                try {
                                    java.io.File out = new java.io.File(act.getCacheDir(), "rex_armed_voice.m4a");
                                    try (java.io.InputStream in = act.getContentResolver().openInputStream(pickedUri);
                                         java.io.FileOutputStream fos = new java.io.FileOutputStream(out, false)) {
                                        if (in == null) return;
                                        byte[] buf = new byte[16384];
                                        int n;
                                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                                        fos.flush();
                                    }
                                    sArmedVoiceNoteAudioPath = out.getAbsolutePath();
                                    MAIN_HANDLER.post(() -> Toast.makeText(act,
                                            "🎙️ Audio file armed! Record a 1s voice note in DM to send it.",
                                            Toast.LENGTH_LONG).show());
                                } catch (Throwable t) {
                                    MAIN_HANDLER.post(() -> Toast.makeText(act,
                                            "⚠️ Failed to load picked audio: " + t.getMessage(),
                                            Toast.LENGTH_LONG).show());
                                }
                            }).start();
                        }
                    });

            ModuleLog.line("(Rex | DmActionBtn): ✅ installed multi-trigger DM header action button injector");
        } catch (Throwable t) {
            ModuleLog.line("(Rex | DmActionBtn): ⚠️ " + t.getMessage());
        }
    }

    private static Activity unwrapActivity(Context ctx) {
        Context c = ctx;
        int depth = 0;
        while (c instanceof android.content.ContextWrapper cw && !(c instanceof Activity) && depth++ < 8) {
            c = cw.getBaseContext();
        }
        return (c instanceof Activity a) ? a : null;
    }

    @SuppressLint("DiscouragedApi")
    private static void ensureDmHeaderIds(Activity a) {
        if (sThreadHeaderId != 0 && sBackButtonId != 0 && sThreadDetailsHeaderId != 0) return;
        String pkg = a.getPackageName();
        android.content.res.Resources r = a.getResources();
        if (sThreadHeaderId == 0)        sThreadHeaderId        = r.getIdentifier("direct_thread_header", "id", pkg);
        if (sThreadDetailsHeaderId == 0) sThreadDetailsHeaderId = r.getIdentifier("thread_details_header", "id", pkg);
        if (sActionBarEndId == 0)        sActionBarEndId        = r.getIdentifier("action_bar_end_action_buttons", "id", pkg);
        if (sBackButtonId == 0)          sBackButtonId          = r.getIdentifier("action_bar_button_back", "id", pkg);
        if (sLeftContainerId == 0)       sLeftContainerId       = r.getIdentifier("direct_thread_action_bar_left_aligned_container", "id", pkg);
        if (sHeaderTitleId == 0)         sHeaderTitleId         = r.getIdentifier("header_title", "id", pkg);
    }

    // Removed legacy registerThreadHeaderListener (OnGlobalLayoutListener replaced by View.onAttachedToWindow when enabled).

    /**
     * Injects the visible Rex ⚡ button directly into Instagram's DM thread header bar (proven
     * UnsentThreadButtonHook / HideChatsHook slot right beside action_bar_button_back) AND wires
     * long-press on header_title / header TextViews so users can open Rex Mass Unsend in 1 tap.
     */
    private boolean tryInjectRexDmButton(final Activity activity) {
        try {
            if (activity == null || activity.isFinishing() || !isAnyRexDmSuiteEnabled()) return false;
            ensureDmHeaderIds(activity);
            View header = sThreadHeaderId != 0 ? activity.findViewById(sThreadHeaderId) : null;
            if (header == null && sThreadDetailsHeaderId != 0) {
                header = activity.findViewById(sThreadDetailsHeaderId);
            }
            if (header == null) return false;

            // Bonus: wire long-press on IG's header_title AND header username TextViews!
            final int headerLongPressTagKey = 0x7E00A101;
            View headerTitle = sHeaderTitleId != 0 ? activity.findViewById(sHeaderTitleId) : null;
            if (headerTitle != null && headerTitle.getTag(headerLongPressTagKey) == null) {
                headerTitle.setTag(headerLongPressTagKey, Boolean.TRUE);
                headerTitle.setLongClickable(true);
                headerTitle.setOnLongClickListener(v -> {
                    openRexDirectSuiteForActivity(activity);
                    return true;
                });
            }
            if (header instanceof ViewGroup headerVg) {
                wireLongPressOnHeaderTitles(headerVg, activity, headerLongPressTagKey);
            }

            // If button already exists anywhere inside the header, we're done!
            if (header.findViewWithTag(TAG_REX_DM_BTN) != null) return true;

            // PROVEN PLACEMENT (identical to UnsentThreadButtonHook & HideChatsHook):
            // 1. Right beside action_bar_button_back INSIDE the DM header (never steals another fragment's back btn!)
            // 2. Fallbacks: activity back button -> left_aligned_container -> action_bar_end_action_buttons -> header
            ViewGroup target;
            int insertAt;
            View back = sBackButtonId != 0 ? header.findViewById(sBackButtonId) : null;
            if (back == null && sBackButtonId != 0) {
                back = activity.findViewById(sBackButtonId);
            }

            if (back != null && back.getParent() instanceof ViewGroup vg) {
                target = vg;
                int bi = vg.indexOfChild(back);
                boolean rtl = vg.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                insertAt = rtl ? bi : bi + 1;
            } else if (sLeftContainerId != 0 && header.findViewById(sLeftContainerId) instanceof ViewGroup vg) {
                target = vg;
                insertAt = 0;
            } else if (sActionBarEndId != 0 && header.findViewById(sActionBarEndId) instanceof ViewGroup vg) {
                target = vg;
                insertAt = 0;
            } else if (header instanceof ViewGroup vg) {
                target = vg;
                insertAt = 0;
            } else {
                return false;
            }

            if (target.findViewWithTag(TAG_REX_DM_BTN) != null) return true;

            float dp = activity.getResources().getDisplayMetrics().density;
            int sz = Math.round(38 * dp);
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setShape(GradientDrawable.OVAL);
            pillBg.setColor(0x3800FFD1);
            pillBg.setStroke(Math.max(1, Math.round(1.4f * dp)), 0xCC00FFD1);

            Drawable icon = DialogUtils.moduleIcon(R.drawable.ic_sparkle, 0xFF00FFD1);
            View btn;
            if (icon != null) {
                ImageView iv = new ImageView(activity);
                iv.setImageDrawable(icon);
                iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                int pad = Math.round(8 * dp);
                iv.setPadding(pad, pad, pad, pad);
                btn = iv;
            } else {
                // Fail-safe: visible bold ⚡ text badge if module drawable couldn't load
                TextView tv = new TextView(activity);
                tv.setText("⚡");
                tv.setTextColor(0xFF00FFD1);
                tv.setTextSize(17f);
                tv.setGravity(Gravity.CENTER);
                btn = tv;
            }
            btn.setTag(TAG_REX_DM_BTN);
            btn.setBackground(pillBg);
            btn.setClickable(true);
            btn.setFocusable(true);
            btn.setContentDescription("Rex Direct Suite & Mass Unsend");

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.setMarginStart(Math.round(4 * dp));
            lp.setMarginEnd(Math.round(4 * dp));
            btn.setLayoutParams(lp);

            Object dtkAtOpen = RexNativeDirectEngine.scanActivityForDirectThreadKey(activity);
            if (dtkAtOpen != null) {
                RexNativeDirectEngine.registerActiveThread(dtkAtOpen, null);
            }
            final String capturedAtOpen = resolveBestThreadId(activity, null);
            if (capturedAtOpen != null) {
                sCurrentThreadId = capturedAtOpen;
                if (FeatureFlags.rexScheduledDmMessages) {
                    RexScheduledMessageEngine.registerKnownThread(
                            activity, capturedAtOpen, resolveThreadDisplayName(activity), dtkAtOpen);
                }
            }

            btn.setOnClickListener(v -> openRexDirectSuiteForActivity(activity, capturedAtOpen));
            try {
                target.addView(btn, Math.min(insertAt, target.getChildCount()));
            } catch (Throwable t) {
                target.addView(btn);
            }
            ModuleLog.line("(Rex | DmActionBtn): ✅ Injected ⚡ button next to back in " + target.getClass().getSimpleName());
            return true;
        } catch (Throwable t) {
            ModuleLog.line("(Rex | DmActionBtn): ⚠️ inject error: " + t.getMessage());
            return false;
        }
    }

    private static void wireLongPressOnHeaderTitles(ViewGroup vg, Activity activity, int tagKey) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c instanceof TextView tv && tv.getText() != null && tv.getText().length() > 0) {
                if (tv.getTag(tagKey) == null) {
                    tv.setTag(tagKey, Boolean.TRUE);
                    tv.setLongClickable(true);
                    tv.setOnLongClickListener(v -> {
                        openRexDirectSuiteForActivity(activity);
                        return true;
                    });
                }
            } else if (c instanceof ViewGroup childVg) {
                wireLongPressOnHeaderTitles(childVg, activity, tagKey);
            }
        }
    }

    private static void openRexDirectSuiteForActivity(Activity activity) {
        openRexDirectSuiteForActivity(activity, null);
    }

    private static void openRexDirectSuiteForActivity(Activity activity, String fallbackThreadId) {
        RexNativeDirectEngine.onActivityResumed(activity);
        Object dtk = RexNativeDirectEngine.scanActivityForDirectThreadKey(activity);
        if (dtk != null) {
            RexNativeDirectEngine.registerActiveThread(dtk, null);
        }
        String threadId = resolveBestThreadId(activity, fallbackThreadId);
        if (threadId != null) {
            sCurrentThreadId = threadId;
        }
        String title = resolveThreadDisplayName(activity);
        showRexDirectThreadPowerSheet(activity, threadId, title != null ? title : "Direct Chat");
    }

    private static String resolveBestThreadId(Activity activity, String fallback) {
        String id = RexNativeDirectEngine.resolveBestThreadId(activity, fallback != null ? fallback : sCurrentThreadId);
        if (id != null && !id.isEmpty()) return id;
        return fallback != null ? fallback : sCurrentThreadId;
    }

    private static String resolveThreadDisplayName(Activity activity) {
        try {
            if (sHeaderTitleId != 0) {
                View tv = activity.findViewById(sHeaderTitleId);
                if (tv instanceof TextView textView && textView.getText() != null) {
                    String s = textView.getText().toString().trim();
                    if (!s.isEmpty()) return s;
                }
            }
            View header = sThreadHeaderId != 0 ? activity.findViewById(sThreadHeaderId) : null;
            if (header == null && sThreadDetailsHeaderId != 0) {
                header = activity.findViewById(sThreadDetailsHeaderId);
            }
            if (header instanceof ViewGroup vg) {
                List<String> texts = new ArrayList<>();
                collectHeaderTexts(vg, texts);
                for (String t : texts) {
                    if (t.matches("[a-zA-Z0-9._]{2,30}")) return t;
                }
                if (!texts.isEmpty()) return texts.get(0);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void collectHeaderTexts(ViewGroup vg, List<String> out) {
        for (int i = 0; i < vg.getChildCount() && out.size() < 12; i++) {
            View c = vg.getChildAt(i);
            if (c instanceof TextView tv && tv.getText() != null) {
                String s = tv.getText().toString().trim();
                if (!s.isEmpty()) out.add(s);
            } else if (c instanceof ViewGroup childVg) {
                collectHeaderTexts(childVg, out);
            }
        }
    }

    private static String resolveThreadIdFromActivity(Activity activity) {
        if (activity == null) return null;
        try {
            String direct = RexNativeDirectEngine.scanActivityForThreadIdString(activity);
            if (direct != null && !direct.isEmpty()) return direct;
            Bundle ex = activity.getIntent() != null ? activity.getIntent().getExtras() : null;
            if (ex != null) {
                for (String k : ex.keySet()) {
                    Object dtk = scanForDirectThreadKey(ex.get(k), 0,
                            Collections.newSetFromMap(new IdentityHashMap<>()), 4);
                    if (dtk != null) {
                        String id = RexNativeDirectEngine.extractThreadId(dtk);
                        if (id != null && !id.isEmpty()) return id;
                    }
                }
            }
            Object dtk = scanForDirectThreadKey(activity, 0,
                    Collections.newSetFromMap(new IdentityHashMap<>()), 6);
            return dtk != null ? RexNativeDirectEngine.extractThreadId(dtk) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object scanForDirectThreadKey(Object obj, int depth, Set<Object> seen, int maxDepth) {
        if (obj == null || depth > maxDepth || !seen.add(obj)) return null;
        String cn = obj.getClass().getName();
        if (cn.contains("DirectThreadKey")) return obj;
        boolean descendable = cn.startsWith("X.") || cn.startsWith("com.instagram.")
                || cn.startsWith("instagram.") || cn.startsWith("com.meta.")
                || cn.startsWith("com.facebook.") || cn.startsWith("androidx.lifecycle.")
                || obj instanceof Bundle;
        if (!descendable) return null;
        if (obj instanceof Bundle b) {
            try {
                for (String k : b.keySet()) {
                    Object r = scanForDirectThreadKey(b.get(k), depth + 1, seen, maxDepth);
                    if (r != null) return r;
                }
            } catch (Throwable ignored) {}
            return null;
        }
        try {
            for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    f.setAccessible(true);
                    Object v;
                    try {
                        v = f.get(obj);
                    } catch (Throwable e) {
                        continue;
                    }
                    if (v == null) continue;
                    if (v.getClass().getName().contains("DirectThreadKey")) return v;
                    Object r = scanForDirectThreadKey(v, depth + 1, seen, maxDepth);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String firstStringField(Object o) {
        String numericBest = null;
        String firstAny = null;
        try {
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object val = f.get(o);
                    if (val instanceof String s && !s.isEmpty()) {
                        if (firstAny == null) firstAny = s;
                        if (s.matches("\\d{6,64}") && (numericBest == null || s.length() > numericBest.length())) {
                            numericBest = s;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return numericBest != null ? numericBest : firstAny;
    }

    // ── Smart Mass Unsend Queue (F01, F02, F03, F57 Anti-Ban Integration) ────

    public static void pauseUnsendQueueOnRateLimit(String reason) {
        sUnsendQueuePaused.set(true);
        RexNativeDirectEngine.cancelActiveQueue();
        ModuleLog.line("(Rex | AntiBan): ⚠️ Smart Unsend Queue paused due to " + reason);
        Context ctx = AndroidAppHelper.currentApplication();
        if (ctx != null) {
            MAIN_HANDLER.post(() -> Toast.makeText(ctx,
                    "🛡️ Anti-Ban Circuit Breaker: Paused Native Unsend (" + reason + ")",
                    Toast.LENGTH_LONG).show());
        }
    }

    public static boolean isAntiBanPaused() {
        return sUnsendQueuePaused.get();
    }

    private static void maybeTriggerAutoUnsendOnExit(Context ctx, String tid) {
        if (tid == null || tid.isEmpty()) return;
        boolean perChatExit = FeatureFlags.rexPerChatGhostRules
                && (getPerChatGhostMask(ctx, tid) & RULE_AUTO_UNSEND_EXIT) != 0;
        if (!FeatureFlags.rexAutoUnsendOnExit && !perChatExit) return;
        Set<String> sent = sSentItemIdsByThread.remove(tid);
        if (sent != null && !sent.isEmpty()) {
            enqueueSmartUnsend(tid, new ArrayList<>(sent));
        }
    }

    public static void cancelUnsendQueue() {
        sUnsendQueuePaused.set(true);
        RexNativeDirectEngine.cancelActiveQueue();
        sSentItemIdsByThread.clear();
    }

    public static void enqueueSmartUnsend(final String threadId, final List<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) return;
        sUnsendQueuePaused.set(false);
        long cumulativeDelayMs = 250L;
        int batchCount = 0;

        for (final String itemId : itemIds) {
            if (itemId == null || itemId.isEmpty()) continue;
            batchCount++;
            cumulativeDelayMs += 850L + JITTER_RNG.nextInt(900);
            if (batchCount % 25 == 0) {
                cumulativeDelayMs += 6_000L;
            }
            final long fireAfter = cumulativeDelayMs;
            UNSEND_SCHEDULER.schedule(() -> {
                if (sUnsendQueuePaused.get()) return;
                RexNativeDirectEngine.unsendSingleNativeSync(threadId, itemId);
            }, fireAfter, TimeUnit.MILLISECONDS);
        }
    }

    public static void scheduleAutoUnsendAfterSeen(final String threadId, final String itemId) {
        if (!FeatureFlags.rexAutoUnsendAfterSeen || itemId == null) return;
        int delaySec = Math.max(5, Math.min(3600, FeatureFlags.rexAutoUnsendAfterSeenSec));
        UNSEND_SCHEDULER.schedule(() -> {
            if (!sUnsendQueuePaused.get()) {
                RexNativeDirectEngine.unsendSingleNativeSync(threadId, itemId);
            }
        }, delaySec, TimeUnit.SECONDS);
    }

    // ── Network-Level Enforcement for F06, F07, F08, F09, F13, F14 ──────────

    public static boolean shouldDropNetworkRequest(URI uri) {
        if (uri == null || uri.getPath() == null) return false;
        String path = uri.getPath();

        // F07: True Invisible Online Presence (See Other Users' Green Dots while hiding own)
        if (FeatureFlags.rexTrueInvisiblePresence) {
            if (path.contains("/direct_v2/get_presence/") || path.contains("/banyan/banyan/")) {
                return false;
            }
            if (path.contains("/push/setForegroundState/")
                    || path.contains("/foreground_state")
                    || path.contains("/accounts/update_active_status")
                    || path.contains("/accounts/set_presence_disabled")
                    || path.contains("/rich_presence")
                    || path.contains("/t_send_contextual_presence")
                    || path.contains("/t_update_presence_extra_data")) {
                return true;
            }
        }

        // F08: Per-Chat Custom Ghost Rules
        if (FeatureFlags.rexPerChatGhostRules) {
            String activeTid = sCurrentThreadId != null ? sCurrentThreadId : RexNativeDirectEngine.getCurrentThreadId();
            if (activeTid != null && !activeTid.isEmpty()) {
                Context ctx = AndroidAppHelper.currentApplication();
                int mask = getPerChatGhostMask(ctx, activeTid);
                if (mask != 0) {
                    if ((mask & RULE_GHOST_SEEN) != 0 && path.contains("/threads/") && path.contains("/opened")) {
                        return true;
                    }
                    if ((mask & RULE_GHOST_VIEW_ONCE) != 0 && (path.endsWith("/item_seen/") || path.endsWith("/item_replayed/"))) {
                        return true;
                    }
                    if ((mask & RULE_GHOST_SCREENSHOT) != 0 && path.contains("screenshot")) {
                        return true;
                    }
                }
            }
        }

        // F13: Ghost Mode on Friend Map (Freeze Live Location Updates while still reading friends' pins)
        if (FeatureFlags.rexGhostFriendMap) {
            String low = path.toLowerCase(Locale.US);
            if (low.contains("friend_map")
                    && !low.contains("get_") && !low.contains("fetch_") && !low.contains("notes")
                    && (low.contains("update_last_active_location")
                        || low.contains("update_location")
                        || low.contains("set_presence_location")
                        || low.contains("update_presence")
                        || low.contains("checkin")
                        || low.contains("/location"))) {
                return true;
            }
        }

        return false;
    }

    // ── DirectThreadStoreImpl Hooks (F01, F02, F03, F04, F10) ───────────────

    private void installDirectThreadStoreHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null || !HOOKED_SIGS.add("installDirectThreadStoreHooks")) return;

        // 1. Hook DirectThreadStoreImpl message entry mutation for F04 Edit History
        try {
            List<MethodData> entryMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("Entry should exist before function call")));
            int entryCount = 0;
            for (MethodData md : entryMethods) {
                try {
                    XposedBridge.hookMethod(md.getMethodInstance(classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.rexDmEditHistoryViewer
                                    && !FeatureFlags.rexAutoUnsendAfterSeen && !FeatureFlags.rexAutoUnsendOnExit) {
                                return;
                            }
                            try {
                                inspectDirectMessageMutation(param.args);
                            } catch (Throwable ignored) {}
                        }
                    });
                    entryCount++;
                } catch (Throwable ignored) {}
            }
            if (entryCount > 0) {
            }
        } catch (Throwable t) {
        }

        // 2. Hook DirectThreadStoreImpl seen marker ("Can't find thread to update seen messages.")
        try {
            List<MethodData> seenMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("Can't find thread to update seen messages.")));
            int seenCount = 0;
            for (MethodData md : seenMethods) {
                try {
                    XposedBridge.hookMethod(md.getMethodInstance(classLoader), new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.rexAutoUnsendAfterSeen) return;
                            String tid = null;
                            if (param.args != null) {
                                for (Object arg : param.args) {
                                    if (arg != null && arg.getClass().getName().contains("DirectThreadKey")) {
                                        tid = RexNativeDirectEngine.extractThreadId(arg);
                                        if (tid != null && !tid.isEmpty()) break;
                                    }
                                }
                            }
                            if (tid == null || tid.isEmpty()) {
                                tid = sCurrentThreadId != null ? sCurrentThreadId : KeepUnsentMessagesHook.currentThreadId;
                            }
                            if (tid != null && !tid.isEmpty()) {
                                Set<String> sent = sSentItemIdsByThread.remove(tid);
                                if (sent != null && !sent.isEmpty()) {
                                    for (String itemId : sent) {
                                        scheduleAutoUnsendAfterSeen(tid, itemId);
                                    }
                                }
                            }
                        }
                    });
                    seenCount++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
        }
    }

    /**
     * Native hooks for F05 (MediaRecorder voice-note audio swap), F06 (Gallery view_mode override),
     * and F09 (SEND_SILENTLY native DM silent send).
     */
    private void installNativeVoiceSwapAndSilentHooks(DexKitBridge bridge, ClassLoader classLoader) {
        // F05: Native MediaRecorder voice-note file swap (replaces recorded temp AAC before IG uploads it natively)
        if (HOOKED_SIGS.add("MediaRecorder.voiceSwap")) {
            try {
                XposedHelpers.findAndHookMethod(android.media.MediaRecorder.class, "setOutputFile", String.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.args.length > 0 && param.args[0] instanceof String p) {
                                    sLastMediaRecorderOutputPath = p;
                                }
                            }
                        });
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        XposedHelpers.findAndHookMethod(android.media.MediaRecorder.class, "setOutputFile", java.io.File.class,
                                new XC_MethodHook() {
                                    @Override
                                    protected void afterHookedMethod(MethodHookParam param) {
                                        if (param.args.length > 0 && param.args[0] instanceof java.io.File f) {
                                            sLastMediaRecorderOutputPath = f.getAbsolutePath();
                                        }
                                    }
                                });
                    } catch (Throwable ignored) {}
                }
                XposedHelpers.findAndHookMethod(android.media.MediaRecorder.class, "stop",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                String armed = sArmedVoiceNoteAudioPath;
                                String target = sLastMediaRecorderOutputPath;
                                if (!FeatureFlags.rexVoiceNoteAudioFileUpload || armed == null || target == null) return;
                                java.io.File src = new java.io.File(armed);
                                java.io.File dst = new java.io.File(target);
                                if (src.exists() && src.isFile() && src.canRead()) {
                                    try (java.io.FileInputStream in = new java.io.FileInputStream(src);
                                         java.io.FileOutputStream out = new java.io.FileOutputStream(dst, false)) {
                                        byte[] buf = new byte[16384];
                                        int n;
                                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                                        out.flush();
                                        sArmedVoiceNoteAudioPath = null;
                                        Context c = AndroidAppHelper.currentApplication();
                                        if (c != null) {
                                            MAIN_HANDLER.post(() -> Toast.makeText(c,
                                                    "🎙️ Swapped voice note with " + src.getName() + " natively!",
                                                    Toast.LENGTH_SHORT).show());
                                        }
                                    } catch (Throwable ignored) {}
                                }
                            }
                        });
            } catch (Throwable ignored) {}
        }

        // F09: Native DexKit hook for SEND_SILENTLY + verified DirectMessage.send_silently (A1f)
        if (bridge == null || !HOOKED_SIGS.add("RexDirect.silentSendDex")) return;
        try {
            int silentHooks = 0;
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("SEND_SILENTLY")))) {
                if (silentHooks >= 4) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class) {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (FeatureFlags.rexAutoSendSilently) {
                                    param.setResult(true);
                                }
                            }
                        });
                        silentHooks++;
                    }
                } catch (Throwable ignored) {}
            }
            Class<?> dmCls = RexNativeDirectEngine.getDirectMessageClass();
            Field silentField = RexNativeDirectEngine.getSendSilentlyField();
            if (dmCls != null && silentField != null) {
                try {
                    XposedBridge.hookAllConstructors(dmCls, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject == null) return;
                            try {
                                boolean wantSilent = FeatureFlags.rexAutoSendSilently;
                                boolean wantTrack = FeatureFlags.rexAutoUnsendAfterSeen || FeatureFlags.rexAutoUnsendOnExit;
                                if (!wantSilent && !wantTrack) return;
                                RexNativeDirectEngine.NativeMessage nm =
                                        RexNativeDirectEngine.parseMessageSnapshot(param.thisObject);
                                if (wantSilent && (nm == null || nm.senderId == null || nm.isOwn)) {
                                    silentField.setBoolean(param.thisObject, true);
                                }
                                if (wantTrack && nm != null && nm.isOwn && nm.itemId != null) {
                                    String tid = sCurrentThreadId != null ? sCurrentThreadId : RexNativeDirectEngine.getCurrentThreadId();
                                    trackOwnSessionMessageIfRecent(tid, nm.itemId, nm.timestampMs);
                                }
                            } catch (Throwable ignored) {}
                        }
                    });
                    silentHooks++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private void inspectDirectMessageMutation(Object[] args) {
        if (args == null) return;
        Context ctx = AndroidAppHelper.currentApplication();
        if (ctx == null) return;

        String tid = null;
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().contains("DirectThreadKey")) {
                tid = RexNativeDirectEngine.extractThreadId(arg);
                if (tid != null && !tid.isEmpty()) break;
            }
        }
        if (tid == null || tid.isEmpty()) {
            tid = sCurrentThreadId != null ? sCurrentThreadId : RexNativeDirectEngine.getCurrentThreadId();
        }

        for (Object arg : args) {
            if (arg == null) continue;
            RexNativeDirectEngine.NativeMessage nm = RexNativeDirectEngine.parseMessageSnapshot(arg);
            if (nm == null || nm.itemId == null || nm.itemId.isEmpty()) continue;

            if (nm.isOwn) {
                trackOwnSessionMessageIfRecent(tid, nm.itemId, nm.timestampMs);
            }
            if (nm.text != null && !nm.text.isEmpty()) {
                String prev = sMessagePlaintextCache.put(nm.itemId, nm.text);
                if (prev != null && !prev.equals(nm.text) && FeatureFlags.rexDmEditHistoryViewer) {
                    recordMessageEditRevision(ctx, tid, nm.itemId, prev, nm.text);
                }
            }
        }
    }

    // ── F07: MQTToT / MQTT Map Foreground True Invisible Presence Hook ──────

    private void installMqttTrueInvisiblePresenceHook(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null || !HOOKED_SIGS.add("installMqttTrueInvisiblePresenceHook")) return;
        try {
            int mqttCount = 0;

            // 1. IG v457 MQTT presence interceptor (e.g. X.0tdN.Bpt / Bpu checking Map "is_foreground" == "false" -> singleton)
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("is_foreground", "false")))) {
                if (mqttCount >= 8) break;
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (m.getParameterCount() == 1 && m.getReturnType() == m.getParameterTypes()[0]
                            && !m.getReturnType().isPrimitive()) {
                        final Class<?> packetType = m.getReturnType();
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @SuppressWarnings("unchecked")
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if ((!FeatureFlags.rexTrueInvisiblePresence && !FeatureFlags.spoofLastSeen)
                                        || param.args.length == 0 || param.args[0] == null) {
                                    return;
                                }
                                Object pkt = param.args[0];
                                for (Field f : pkt.getClass().getDeclaredFields()) {
                                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                                    if (Map.class.isAssignableFrom(f.getType())) {
                                        try {
                                            f.setAccessible(true);
                                            Object mObj = f.get(pkt);
                                            if (mObj instanceof Map<?, ?> map && map.containsKey("is_foreground")) {
                                                try {
                                                    ((Map<String, Object>) map).put("is_foreground", "false");
                                                    return;
                                                } catch (Throwable readOnly) {
                                                    // Immutable Map: return static empty/drop packet singleton if present on packetType
                                                    for (Field sf : packetType.getDeclaredFields()) {
                                                        if (java.lang.reflect.Modifier.isStatic(sf.getModifiers())
                                                                && packetType.isAssignableFrom(sf.getType())) {
                                                            sf.setAccessible(true);
                                                            Object emptyPkt = sf.get(null);
                                                            if (emptyPkt != null && emptyPkt != pkt) {
                                                                param.setResult(emptyPkt);
                                                                return;
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (Throwable ignored) {}
                                    }
                                }
                            }
                        });
                        mqttCount++;
                    }
                } catch (Throwable ignored) {}
            }

            // 2. IG v457 RealtimeClientManager.updateAppStateInternal(boolean) -> force background=false
            try {
                Class<?> rcm = XposedHelpers.findClassIfExists("com.instagram.realtimeclient.RealtimeClientManager", classLoader);
                if (rcm != null) {
                    for (Method m : rcm.getDeclaredMethods()) {
                        if ("updateAppStateInternal".equals(m.getName()) && m.getParameterCount() == 1
                                && m.getParameterTypes()[0] == boolean.class) {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (FeatureFlags.rexTrueInvisiblePresence || FeatureFlags.spoofLastSeen) {
                                        param.args[0] = Boolean.FALSE;
                                    }
                                }
                            });
                            mqttCount++;
                        }
                    }
                }
            } catch (Throwable ignored) {}

            // 3. IG v457 Thrift /foreground_state encoder (ThriftPayloadEncoder + X.* impls) -> force inForeground=false
            try {
                XC_MethodHook thriftFgHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if ((!FeatureFlags.rexTrueInvisiblePresence && !FeatureFlags.spoofLastSeen)
                                || param.args == null) return;
                        for (int i = 0; i < param.args.length; i++) {
                            if (param.args[i] instanceof Boolean) {
                                param.args[i] = Boolean.FALSE;
                                break;
                            }
                        }
                    }
                };
                for (MethodData md : bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .name("convertForegroundStateWithSubscriptionToThriftPayload")))) {
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        if (!java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                            XposedBridge.hookMethod(m, thriftFgHook);
                            mqttCount++;
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}

            // 4. Legacy MQTToT ConnectPayload fallback
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("noAutomaticForeground")))) {
                try {
                    XposedBridge.hookMethod(md.getMethodInstance(classLoader), new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if ((!FeatureFlags.rexTrueInvisiblePresence && !FeatureFlags.spoofLastSeen)
                                    || param.thisObject == null) return;
                            for (Field f : param.thisObject.getClass().getDeclaredFields()) {
                                try {
                                    f.setAccessible(true);
                                    if (f.getType() == boolean.class || f.getType() == Boolean.class) {
                                        String fname = f.getName().toLowerCase(Locale.US);
                                        if (fname.contains("foreground")) {
                                            f.set(param.thisObject, false);
                                        }
                                    }
                                } catch (Throwable ignored) {}
                            }
                        }
                    });
                    mqttCount++;
                } catch (Throwable ignored) {}
            }

            ModuleLog.line("(Rex | InvisiblePresence): ✅ Hooked " + mqttCount + " MQTT foreground target(s)");
        } catch (Throwable t) {
        }
    }

    // ── F11: Bypass On-Device DM Nudity Protection Blur (Verified IG v458 PrivacyMediaOverlayViewModel) ──

    private void installNudityDetectionBypassHook(DexKitBridge bridge, ClassLoader classLoader) {
        if (!HOOKED_SIGS.add("installNudityDetectionBypassHook")) return;
        try {
            int nudityCount = 0;
            StringBuilder detail = new StringBuilder();

            // 1. Verified IG v458 class: PrivacyMediaOverlayViewModel (classes7.dex)
            Class<?> overlayVm = XposedHelpers.findClassIfExists(
                    "com.instagram.direct.wellbeing.harmfulcontent.ondevicenudity.view.data.PrivacyMediaOverlayViewModel",
                    classLoader);
            if (overlayVm != null) {
                XposedBridge.hookAllConstructors(overlayVm, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!FeatureFlags.rexBypassDmNudityBlur || param.thisObject == null) return;
                        try {
                            for (Field f : param.thisObject.getClass().getDeclaredFields()) {
                                if (Modifier.isStatic(f.getModifiers())) continue;
                                if (f.getType() == boolean.class || f.getType() == Boolean.class) {
                                    f.setAccessible(true);
                                    f.set(param.thisObject, false);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                nudityCount++;
                detail.append("PrivacyMediaOverlayViewModel");
            }

            // 2. SharedPreferencesImpl guard — ONLY install when Bypass DM Nudity Blur is enabled
            //    (avoids global ART deoptimization of SharedPreferencesImpl.getBoolean across IG when off!).
            if (FeatureFlags.rexBypassDmNudityBlur) {
                Class<?> spImpl = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl", classLoader);
                if (spImpl == null) {
                    try { spImpl = Class.forName("android.app.SharedPreferencesImpl"); } catch (Throwable ignored) {}
                }
                if (spImpl != null) {
                    XposedHelpers.findAndHookMethod(spImpl, "getBoolean", String.class, boolean.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.rexBypassDmNudityBlur) return;
                            String key = (String) param.args[0];
                            if (key == null) return;
                            String k = key.toLowerCase(Locale.US);
                            if (k.contains("nudity") || k.contains("odnc") || k.contains("blurred_media_protection")) {
                                param.setResult(false);
                            }
                        }
                    });
                    nudityCount++;
                    if (detail.length() > 0) detail.append(" + ");
                    detail.append("SharedPreferencesImpl + ViewOverlayGuard");
                }
            } else {
                if (detail.length() > 0) detail.append(" + ");
                detail.append("ViewOverlayGuard (ready)");
                nudityCount++;
            }

            if (nudityCount > 0) {
            }
        } catch (Throwable t) {
        }
    }

    // ── F13: Ghost Mode on Friend Map (Verified IG v457 FriendMapPresenceRepository + ApiImpl + Tigon Drop) ──

    private void installFriendMapAndNotesHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (!HOOKED_SIGS.add("installFriendMapAndNotesHooks")) return;
        try {
            int mapHooks = 0;

            // 1. Hook FriendMapPresenceRepository (coroutine-safe: scrub lat/lng coords on suspend methods,
            //    only short-circuit void/boolean methods so Kotlin coroutine state machines never ClassCastException!)
            Class<?> repoCls = XposedHelpers.findClassIfExists(
                    "com.instagram.friendmap.data.presence.FriendMapPresenceRepository", classLoader);
            if (repoCls != null) {
                for (Method m : repoCls.getDeclaredMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    boolean hasCoords = false;
                    for (int i = 0; i + 1 < pts.length; i++) {
                        if (pts[i] == double.class && pts[i + 1] == double.class) {
                            hasCoords = true;
                            break;
                        }
                    }
                    if (!hasCoords) continue;
                    Class<?> rt = m.getReturnType();
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.rexGhostFriendMap) return;
                                if (rt == void.class) {
                                    param.setResult(null);
                                } else if (rt == boolean.class) {
                                    param.setResult(Boolean.TRUE);
                                } else {
                                    // Coroutine suspend method: zero out lat/lng coordinates cleanly
                                    // while TigonServiceLayer drops the outbound friend_map location request
                                    for (int i = 0; i < param.args.length; i++) {
                                        if (param.args[i] instanceof Double) {
                                            param.args[i] = 0.0d;
                                        }
                                    }
                                }
                            }
                        });
                        mapHooks++;
                    } catch (Throwable ignored) {}
                }
            }

            // 2. Hook FriendMapPresenceApiImpl (coroutine-safe coordinate scrubbing + void/boolean short-circuit)
            Class<?> apiImpl = XposedHelpers.findClassIfExists(
                    "com.instagram.friendmap.data.presence.FriendMapPresenceApiImpl", classLoader);
            if (apiImpl != null) {
                for (Method m : apiImpl.getDeclaredMethods()) {
                    Class<?>[] pts = m.getParameterTypes();
                    boolean hasCoords = false;
                    for (int i = 0; i + 1 < pts.length; i++) {
                        if (pts[i] == double.class && pts[i + 1] == double.class) {
                            hasCoords = true;
                            break;
                        }
                    }
                    if (!hasCoords) continue;
                    Class<?> rt = m.getReturnType();
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!FeatureFlags.rexGhostFriendMap) return;
                                if (rt == void.class) {
                                    param.setResult(null);
                                } else if (rt == boolean.class) {
                                    param.setResult(Boolean.TRUE);
                                } else {
                                    for (int i = 0; i < param.args.length; i++) {
                                        if (param.args[i] instanceof Double) {
                                            param.args[i] = 0.0d;
                                        }
                                    }
                                }
                            }
                        });
                        mapHooks++;
                    } catch (Throwable ignored) {}
                }
            }

        } catch (Throwable t) {
        }
    }

    // ── View-Level Hooks for DM Composer, Notes Tray, Multi-Line Notes,
    //    Voice File Picker, Nudity Blur Overlay Removal ──────────────────────

    private void installDmComposerAndNotesViewHooks(ClassLoader classLoader) {
        if (!HOOKED_SIGS.add("installDmComposerAndNotesViewHooks")) return;
        try {
            XposedHelpers.findAndHookMethod(View.class, "onAttachedToWindow", new XC_MethodHook() {
                @SuppressLint("DiscouragedApi")
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!FeatureFlags.rexBypassDmNudityBlur
                            && !FeatureFlags.rexHideInboxNotesTray
                            && !FeatureFlags.rexMultiLineStyledNotes
                            && !FeatureFlags.rexVoiceNoteAudioFileUpload) {
                        return;
                    }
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

                        // F11: Hide On-Device Nudity Blur overlay views directly if rendered (Verified IG 457 IDs)
                        if (FeatureFlags.rexBypassDmNudityBlur
                                && (idName.equals("direct_visual_message_blur_image_view")
                                || idName.equals("direct_expiring_media_blur_image_stub")
                                || idName.equals("blurred_image_view_overlay")
                                || idName.equals("on_device_nudity_nux_compose_view")
                                || idName.equals("odnc_resource_list_cell")
                                || idName.contains("nudity_blur")
                                || idName.contains("odnc_overlay"))) {
                            v.setVisibility(View.GONE);
                            return;
                        }

                        // F22: Hide Inbox Notes Tray Completely (Verified IG 457: cf_hub_recycler_view)
                        if (FeatureFlags.rexHideInboxNotesTray
                                && (idName.equals("cf_hub_recycler_view")
                                || idName.contains("direct_notes_tray")
                                || idName.contains("notes_tray_container"))) {
                            v.setVisibility(View.GONE);
                            ViewGroup.LayoutParams lp = v.getLayoutParams();
                            if (lp != null) lp.height = 0;
                            return;
                        }

                        // F21: Multi-Line & Unicode-Styled Notes Composer (Verified IG 457 IDs)
                        if (FeatureFlags.rexMultiLineStyledNotes && v instanceof EditText et
                                && (idName.equals("add_note_text")
                                || idName.equals("bottom_sheet_note_header_primary_note_text")
                                || idName.contains("note_text")
                                || idName.contains("pog_note")
                                || idName.contains("notes_composer"))) {
                            et.setSingleLine(false);
                            et.setMaxLines(6);
                            et.setFilters(new InputFilter[]{new InputFilter.LengthFilter(240)});
                            et.setOnLongClickListener(editView -> {
                                showUnicodeNoteStylerDialog(et);
                                return true;
                            });
                        }

                        // F05: Send Any Audio File as Native Waveform Voice Note (Long-press Mic in DM)
                        if (FeatureFlags.rexVoiceNoteAudioFileUpload
                                && (idName.equals("row_thread_composer_button_voice")
                                || idName.equals("row_thread_composer_voice")
                                || idName.contains("direct_voice_messaging_composer")
                                || idName.equals("reply_composer_voice_icon")
                                || idName.contains("voice_messaging")
                                || idName.contains("composer_voice_button"))) {
                            v.setOnLongClickListener(micBtn -> {
                                showVoiceNoteAudioPickerDialog(ctx);
                                return true;
                            });
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
        }
    }

    private void showUnicodeNoteStylerDialog(final EditText targetEditText) {
        Context ctx = targetEditText.getContext();
        final String current = targetEditText.getText() != null ? targetEditText.getText().toString() : "";
        if (current.isEmpty()) {
            Toast.makeText(ctx, "Type your Note text first, then long-press to style!", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] styles = {
                "𝗕𝗼𝗹𝗱 𝗦𝗮𝗻𝘀: " + toUnicodeStyled(current, 0x1D5D4, 0x1D5EE),
                "𝘐𝘵𝘢𝘭𝘪𝘤 𝘚𝘢𝘯𝘴: " + toUnicodeStyled(current, 0x1D608, 0x1D622),
                "𝙼𝚘𝚗𝚘𝚜𝚙𝚊𝚌𝚎: " + toUnicodeStyled(current, 0x1D670, 0x1D68A),
                "✨ Wrap with Sparkle Header"
        };
        new AlertDialog.Builder(ctx)
                .setTitle("✍️ Rex Multi-Line Note Styler")
                .setItems(styles, (d, which) -> {
                    if (which == 0) targetEditText.setText(toUnicodeStyled(current, 0x1D5D4, 0x1D5EE));
                    else if (which == 1) targetEditText.setText(toUnicodeStyled(current, 0x1D608, 0x1D622));
                    else if (which == 2) targetEditText.setText(toUnicodeStyled(current, 0x1D670, 0x1D68A));
                    else if (which == 3) targetEditText.setText("✨ " + current + "\n— via InstaEclipse");
                })
                .show();
    }

    private static String toUnicodeStyled(String input, int upperBase, int lowerBase) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                sb.append(Character.toChars(upperBase + (c - 'A')));
            } else if (c >= 'a' && c <= 'z') {
                sb.append(Character.toChars(lowerBase + (c - 'a')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void showVoiceNoteAudioPickerDialog(Context ctx) {
        final Activity act = unwrapActivity(ctx) != null
                ? unwrapActivity(ctx)
                : me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
        final EditText pathInput = new EditText(ctx);
        pathInput.setHint("/sdcard/Download/audio.m4a");
        if (sArmedVoiceNoteAudioPath != null) {
            pathInput.setText(sArmedVoiceNoteAudioPath);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle("🎙️ Native Voice Note Audio Swap (F05)")
                .setMessage("Pick an audio file (.m4a / .aac / .mp3) or enter its file path.\n\nWhen armed, record any 1-second voice clip in DM — InstaEclipse natively swaps MediaRecorder's temp file before Instagram uploads it!")
                .setView(pathInput)
                .setPositiveButton("📂 Pick Audio File", (d, w) -> {
                    if (act != null) {
                        try {
                            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                            pick.setType("audio/*");
                            pick.addCategory(Intent.CATEGORY_OPENABLE);
                            act.startActivityForResult(pick, REQ_PICK_VOICE_AUDIO);
                        } catch (Throwable t) {
                            Toast.makeText(ctx, "⚠️ Picker unavailable: " + t.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    } else {
                        Toast.makeText(ctx, "⚠️ Open inside a DM Activity to browse audio files.", Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton("Arm Path / Disarm", (d, w) -> {
                    String p = pathInput.getText() != null ? pathInput.getText().toString().trim() : "";
                    if (p.isEmpty()) {
                        sArmedVoiceNoteAudioPath = null;
                        Toast.makeText(ctx, "Voice note swap disarmed.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    java.io.File f = new java.io.File(p);
                    if (!f.exists() || !f.isFile()) {
                        Toast.makeText(ctx, "⚠️ File not found: " + p, Toast.LENGTH_LONG).show();
                        return;
                    }
                    sArmedVoiceNoteAudioPath = p;
                    Toast.makeText(ctx, "🎙️ Armed: " + f.getName() + " — now record a 1s voice note to send it!", Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null);
        b.show();
    }

    // ── Rex Direct Thread Power Sheet (100% Native IG Engine — Zero HTTP) ───

    public static void showRexDirectThreadPowerSheet(Context ctx, final String threadTitle) {
        Activity act = unwrapActivity(ctx);
        if (act == null) act = me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
        if (act != null) RexNativeDirectEngine.onActivityResumed(act);
        String tid = resolveBestThreadId(act, sCurrentThreadId);
        String resolvedName = act != null ? resolveThreadDisplayName(act) : null;
        showRexDirectThreadPowerSheet(ctx, tid, resolvedName != null ? resolvedName : threadTitle);
    }

    public static void showRexDirectThreadPowerSheet(Context ctx, final String threadId, final String threadTitle) {
        final Activity act = unwrapActivity(ctx) != null
                ? unwrapActivity(ctx)
                : me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
        final String displayTitle = (threadTitle != null && !threadTitle.isEmpty()) ? threadTitle : "Direct Chat";
        final Object threadKey = RexNativeDirectEngine.resolveThreadKey(threadId);
        final String statusLine = RexNativeDirectEngine.getEngineStatusSummary(act, threadKey, threadId);
        final String pinScopeKey = (threadId != null && !threadId.isEmpty()) ? threadId : displayTitle;
        final int pinCount = getLocalPins(ctx, pinScopeKey).size();
        final int scheduledPending = RexScheduledMessageEngine.getPendingJobCount(ctx);
        if (threadId != null && !threadId.isEmpty() && FeatureFlags.rexScheduledDmMessages) {
            RexScheduledMessageEngine.registerKnownThread(ctx, threadId, displayTitle, threadKey);
        }

        List<String> items = new ArrayList<>();
        items.add("⏰ Scheduled DMs (This / Selected / All) (" + scheduledPending + " pending)");
        items.add("🧹 Native Mass Unsend — Last 20 My Messages");
        items.add("⏱️ Native Mass Unsend — Last 1 Hour");
        items.add("📅 Native Mass Unsend — Last 24 Hours");
        items.add("🔥 Native Mass Unsend — ALL Loaded Messages in Chat");
        items.add("🛑 Stop Active Native Queue (" + RexNativeDirectEngine.getPendingCount() + " pending)");
        items.add("✏️ View DM Edit History Log (F04)");
        items.add("👻 Configure Per-Chat Ghost Rules (F08)");
        items.add("🔕 Silent Send Mode (@silent): " + (FeatureFlags.rexAutoSendSilently ? "ON" : "OFF") + " (F09)");
        items.add("📌 Local DM Pins (" + pinCount + ") (F12)");
        items.add("💾 Export Chat + Unsent + Edits JSON (F12)");

        final Context launchCtx = act != null ? act : ctx;
        new AlertDialog.Builder(ctx)
                .setTitle("⚡ Rex Native Direct Suite • " + displayTitle + "\n" + statusLine)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    switch (which) {
                        case 0 -> RexScheduledMessageUi.showSchedulerHubDialog(launchCtx, threadId, displayTitle);
                        case 1 -> confirmAndStartMassUnsend(launchCtx, threadKey, threadId, displayTitle,
                                RexNativeDirectEngine.UnsendScope.LAST_20, "last 20 of your loaded messages");
                        case 2 -> confirmAndStartMassUnsend(launchCtx, threadKey, threadId, displayTitle,
                                RexNativeDirectEngine.UnsendScope.LAST_1H, "your loaded messages from the last 1 hour");
                        case 3 -> confirmAndStartMassUnsend(launchCtx, threadKey, threadId, displayTitle,
                                RexNativeDirectEngine.UnsendScope.LAST_24H, "your loaded messages from the last 24 hours");
                        case 4 -> confirmAndStartMassUnsend(launchCtx, threadKey, threadId, displayTitle,
                                RexNativeDirectEngine.UnsendScope.ALL_LOADED, "ALL of your loaded messages in this chat");
                        case 5 -> {
                            cancelUnsendQueue();
                            Toast.makeText(ctx, "🛑 Native Mass Unsend Queue stopped.", Toast.LENGTH_SHORT).show();
                        }
                        case 6 -> showEditHistoryDialog(ctx, displayTitle);
                        case 7 -> showPerChatGhostRulesDialog(ctx, threadId != null ? threadId : displayTitle);
                        case 8 -> {
                            FeatureFlags.rexAutoSendSilently = !FeatureFlags.rexAutoSendSilently;
                            SettingsManager.saveAllFlags();
                            Toast.makeText(ctx, "Silent DM Mode: " + (FeatureFlags.rexAutoSendSilently ? "ON" : "OFF"), Toast.LENGTH_SHORT).show();
                        }
                        case 9 -> showLocalPinsDialog(launchCtx, threadKey, pinScopeKey, displayTitle);
                        case 10 -> exportThreadHistoryToClipboardAndToast(launchCtx, threadKey, threadId, displayTitle);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private static void confirmAndStartMassUnsend(Context ctx, Object threadKey, String threadId, String title,
                                                  RexNativeDirectEngine.UnsendScope scope, String scopeDesc) {
        new AlertDialog.Builder(ctx)
                .setTitle("🧹 Confirm Native Mass Unsend")
                .setMessage("Unsend " + scopeDesc + " in \"" + title + "\"?\n\n"
                        + "• 100% Native Instagram Engine (reads loaded chat messages directly & triggers IG's own unsend action — zero external APIs!).\n"
                        + "• Works on both standard & E2EE chats with anti-ban jitter (0.9–1.7s).\n"
                        + "• Tip: Scroll up slightly in chat if you want to load older messages.")
                .setPositiveButton("Start Native Unsend", (d, w) ->
                        RexNativeDirectEngine.startNativeMassUnsend(ctx, threadKey, threadId, title, scope))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ── F04: DM Edit History Storage & Viewer ───────────────────────────────

    public static void recordMessageEditRevision(Context ctx, String threadId, String itemId,
                                                 String oldText, String newText) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_EDIT_HISTORY, "[]"));
            JSONObject obj = new JSONObject();
            obj.put("ts", System.currentTimeMillis());
            obj.put("thread", threadId != null ? threadId : "Direct");
            obj.put("itemId", itemId);
            obj.put("oldText", oldText);
            obj.put("newText", newText);

            JSONArray next = new JSONArray();
            next.put(obj);
            int limit = Math.min(arr.length(), 199);
            for (int i = 0; i < limit; i++) {
                next.put(arr.get(i));
            }
            sp.edit().putString(KEY_EDIT_HISTORY, next.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static String exportEditHistoryText(Context ctx, String threadFilter) {
        if (ctx == null) return "";
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_EDIT_HISTORY, "[]"));
            StringBuilder sb = new StringBuilder();
            SimpleDateFormat sdf = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault());
            int count = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String t = o.optString("thread", "");
                if (threadFilter != null && !threadFilter.isEmpty() && !t.isEmpty()
                        && !t.equalsIgnoreCase(threadFilter) && !"Direct".equals(t)) {
                    continue;
                }
                count++;
                sb.append("✏️ [").append(sdf.format(new Date(o.optLong("ts")))).append("]\n")
                  .append("   Before: ").append(o.optString("oldText")).append("\n")
                  .append("   After:  ").append(o.optString("newText")).append("\n\n");
            }
            if (count == 0) {
                return "No edited messages captured yet.\n\nWhen anyone edits a DM in Instagram, Rex Edit History captures every prior revision before DirectThreadStoreImpl overwrites it.";
            }
            return "Captured Edit Revisions (" + count + "):\n\n" + sb.toString().trim();
        } catch (Throwable t) {
            return "Error loading Edit History: " + t.getMessage();
        }
    }

    public static void showEditHistoryDialog(Context ctx, String threadFilter) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            String body = exportEditHistoryText(ctx, threadFilter);
            new AlertDialog.Builder(ctx)
                    .setTitle("✏️ DM Edit History")
                    .setMessage(body)
                    .setPositiveButton("Close", null)
                    .setNeutralButton("Clear History", (d, w) -> {
                        sp.edit().putString(KEY_EDIT_HISTORY, "[]").apply();
                        Toast.makeText(ctx, "Edit history cleared", Toast.LENGTH_SHORT).show();
                    })
                    .show();
        } catch (Throwable t) {
            Toast.makeText(ctx, "Error opening Edit History: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    // ── F08: Per-Chat Custom Ghost Rules Dialog ─────────────────────────────

    public static int getPerChatGhostMask(Context ctx, String threadId) {
        if (ctx == null || threadId == null) return 0;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONObject map = new JSONObject(sp.getString(KEY_PER_CHAT_RULES, "{}"));
            return map.optInt(threadId, 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void setPerChatGhostMask(Context ctx, String threadId, int mask) {
        if (ctx == null || threadId == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONObject map = new JSONObject(sp.getString(KEY_PER_CHAT_RULES, "{}"));
            map.put(threadId, mask);
            sp.edit().putString(KEY_PER_CHAT_RULES, map.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void showPerChatGhostRulesDialog(Context ctx, final String threadId) {
        final int currentMask = getPerChatGhostMask(ctx, threadId);
        final String[] labels = {
                "Hide Seen Receipts in this chat",
                "Hide Typing Indicator in this chat",
                "Hide View-Once Opened Receipts in this chat",
                "Hide Screenshot Detection in this chat",
                "Auto-Unsend My Messages on Chat Exit"
        };
        final int[] bits = {
                RULE_GHOST_SEEN, RULE_GHOST_TYPING, RULE_GHOST_VIEW_ONCE,
                RULE_GHOST_SCREENSHOT, RULE_AUTO_UNSEND_EXIT
        };
        final boolean[] checked = new boolean[bits.length];
        for (int i = 0; i < bits.length; i++) {
            checked[i] = (currentMask & bits[i]) != 0;
        }

        new AlertDialog.Builder(ctx)
                .setTitle("👻 Per-Chat Ghost Rules • " + threadId)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Save Rules", (d, w) -> {
                    int newMask = 0;
                    for (int i = 0; i < bits.length; i++) {
                        if (checked[i]) newMask |= bits[i];
                    }
                    setPerChatGhostMask(ctx, threadId, newMask);
                    Toast.makeText(ctx, "Saved per-chat ghost rules for " + threadId, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ── F12: Local DM Pins Storage & Dialog ─────────────────────────────────

    public static List<String> getLocalPins(Context ctx, String threadScopeKey) {
        List<String> out = new ArrayList<>();
        if (ctx == null || threadScopeKey == null) return out;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONObject root = new JSONObject(sp.getString(KEY_LOCAL_PINS, "{}"));
            JSONArray arr = root.optJSONArray(threadScopeKey);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (!s.isEmpty()) out.add(s);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void addLocalPin(Context ctx, String threadScopeKey, String pinText) {
        if (ctx == null || threadScopeKey == null || pinText == null || pinText.trim().isEmpty()) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONObject root = new JSONObject(sp.getString(KEY_LOCAL_PINS, "{}"));
            JSONArray arr = root.optJSONArray(threadScopeKey);
            if (arr == null) arr = new JSONArray();
            JSONArray next = new JSONArray();
            next.put(pinText.trim());
            int limit = Math.min(arr.length(), 49);
            for (int i = 0; i < limit; i++) {
                next.put(arr.get(i));
            }
            root.put(threadScopeKey, next);
            sp.edit().putString(KEY_LOCAL_PINS, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void removeLocalPin(Context ctx, String threadScopeKey, int index) {
        if (ctx == null || threadScopeKey == null || index < 0) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
            JSONObject root = new JSONObject(sp.getString(KEY_LOCAL_PINS, "{}"));
            JSONArray arr = root.optJSONArray(threadScopeKey);
            if (arr == null || index >= arr.length()) return;
            JSONArray next = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                if (i != index) next.put(arr.get(i));
            }
            root.put(threadScopeKey, next);
            sp.edit().putString(KEY_LOCAL_PINS, root.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public static void showLocalPinsDialog(Context ctx, Object threadKey, String threadScopeKey, String displayTitle) {
        List<String> pins = getLocalPins(ctx, threadScopeKey);
        List<String> rows = new ArrayList<>();
        rows.add("➕ Pin Custom Note…");
        rows.add("💬 Pin From Recent Chat Messages…");
        for (int i = 0; i < pins.size(); i++) {
            rows.add("📌 " + pins.get(i));
        }

        new AlertDialog.Builder(ctx)
                .setTitle("📌 Local DM Pins • " + displayTitle + " (" + pins.size() + ")")
                .setItems(rows.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        final EditText et = new EditText(ctx);
                        et.setHint("Type note or important message to pin locally…");
                        new AlertDialog.Builder(ctx)
                                .setTitle("➕ Add Local DM Pin")
                                .setView(et)
                                .setPositiveButton("Pin", (d2, w2) -> {
                                    String txt = et.getText() != null ? et.getText().toString().trim() : "";
                                    if (!txt.isEmpty()) {
                                        addLocalPin(ctx, threadScopeKey, txt);
                                        Toast.makeText(ctx, "📌 Pinned locally!", Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else if (which == 1) {
                        Activity act = unwrapActivity(ctx) != null
                                ? unwrapActivity(ctx)
                                : me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
                        List<RexNativeDirectEngine.NativeMessage> msgs =
                                RexNativeDirectEngine.collectLiveMessages(act, threadKey, threadScopeKey);
                        List<String> textMsgs = new ArrayList<>();
                        for (RexNativeDirectEngine.NativeMessage m : msgs) {
                            if (m.text != null && !m.text.trim().isEmpty()) {
                                textMsgs.add((m.isOwn ? "You: " : "Them: ") + m.text.trim());
                                if (textMsgs.size() >= 25) break;
                            }
                        }
                        if (textMsgs.isEmpty()) {
                            Toast.makeText(ctx, "No loaded text messages found yet. Scroll in chat first.", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        new AlertDialog.Builder(ctx)
                                .setTitle("💬 Pick Message to Pin")
                                .setItems(textMsgs.toArray(new String[0]), (d2, idx) -> {
                                    addLocalPin(ctx, threadScopeKey, textMsgs.get(idx));
                                    Toast.makeText(ctx, "📌 Message pinned locally!", Toast.LENGTH_SHORT).show();
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else {
                        final int pinIdx = which - 2;
                        final String pinText = pins.get(pinIdx);
                        new AlertDialog.Builder(ctx)
                                .setTitle("📌 Pinned Note")
                                .setMessage(pinText)
                                .setPositiveButton("Copy", (d2, w2) -> {
                                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("DM Pin", pinText));
                                    Toast.makeText(ctx, "Copied pinned note", Toast.LENGTH_SHORT).show();
                                })
                                .setNeutralButton("Unpin / Delete", (d2, w2) -> {
                                    removeLocalPin(ctx, threadScopeKey, pinIdx);
                                    Toast.makeText(ctx, "Removed local pin", Toast.LENGTH_SHORT).show();
                                })
                                .setNegativeButton("Close", null)
                                .show();
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    // ── F12: 100% Native Thread + Unsent + Edit History Exporter ────────────

    private static void exportThreadHistoryToClipboardAndToast(Context ctx, Object threadKey,
                                                               String threadId, String threadTitle) {
        final Activity act = unwrapActivity(ctx) != null
                ? unwrapActivity(ctx)
                : me.arshman.igenhancer.mods.ui.UIHookManager.getCurrentActivity();
        Toast.makeText(ctx, "💾 Exporting chat natively…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(PREFS_REX_DM, Context.MODE_PRIVATE);
                JSONArray edits = new JSONArray(sp.getString(KEY_EDIT_HISTORY, "[]"));
                List<UnsentLog.Entry> unsent = UnsentLog.getAll();
                JSONArray nativeMessages = RexNativeDirectEngine.exportNativeThreadMessagesJson(act, threadKey, threadId);
                List<String> localPins = getLocalPins(ctx, (threadId != null && !threadId.isEmpty()) ? threadId : threadTitle);

                JSONObject export = new JSONObject();
                export.put("thread_id", threadId != null ? threadId : "");
                export.put("thread", threadTitle);
                export.put("source", "native_direct_thread_store");
                export.put("exported_at", System.currentTimeMillis());
                export.put("messages", nativeMessages);
                export.put("edit_history", edits);
                export.put("local_pins", new JSONArray(localPins));

                JSONArray unsentArr = new JSONArray();
                for (UnsentLog.Entry e : unsent) {
                    JSONObject u = new JSONObject();
                    u.put("time", e.time);
                    u.put("sender", e.sender);
                    u.put("text", e.text);
                    unsentArr.put(u);
                }
                export.put("unsent_messages", unsentArr);

                final String json = export.toString(2);
                final int msgCount = nativeMessages.length();
                MAIN_HANDLER.post(() -> {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Rex Native Chat Export", json));
                    }
                    Toast.makeText(ctx, "✅ Exported " + msgCount + " chat msgs + pins + unsent + edits JSON to clipboard!", Toast.LENGTH_LONG).show();
                });
            } catch (Throwable t) {
                MAIN_HANDLER.post(() -> Toast.makeText(ctx, "Export failed: " + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

}
