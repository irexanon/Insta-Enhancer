package me.arshman.igenhancer.mods.rex;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AndroidAppHelper;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import me.arshman.igenhancer.mods.ghost.KeepUnsentMessagesHook;
import me.arshman.igenhancer.mods.ui.UIHookManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * 100% Native Instagram In-Process Direct Engine for Rex Feats (F01–F04, F10, F12, F57).
 *
 * ZERO external HTTP / ZERO REST scraping!
 * Operates completely natively inside Instagram's process using:
 *   1. Native UserSession & userId discovery (UserSession hooks, Fragment/Activity scan, prefs fallback)
 *   2. Proven IG v457/v458 DirectThreadKey & FragmentManager / ViewTag tracking
 *   3. Multi-source message harvesting:
 *        - ThreadEntry reconcile hooks
 *        - DirectThreadStoreImpl (direct class + depth-3 Maps/LruCaches + thread getters)
 *        - Live DM RecyclerView (R.id.message_list) Adapter & Fragment/ViewModel inspection
 *        - Passive per-thread message cache
 *   4. Native IG Unsend & DirectMutationManager enqueue hooks (standard & E2EE/Instamadillo)
 */
public final class RexNativeDirectEngine {

    public enum UnsendScope {
        LAST_20,
        LAST_1H,
        LAST_24H,
        ALL_LOADED
    }

    public static final class NativeMessage {
        public final String itemId;
        public final String clientContext;
        public final String senderId;
        public final boolean isOwn;
        public final long timestampMs;
        public final String text;
        public final Object rawMessage;

        NativeMessage(String itemId, String clientContext, String senderId,
                      boolean isOwn, long timestampMs, String text, Object rawMessage) {
            this.itemId = itemId;
            this.clientContext = clientContext;
            this.senderId = senderId;
            this.isOwn = isOwn;
            this.timestampMs = timestampMs;
            this.text = text;
            this.rawMessage = rawMessage;
        }
    }

    private static final String DTK_CLASS = "com.instagram.model.direct.DirectThreadKey";
    private static final String DMI_CLASS = "com.instagram.model.direct.messageid.DirectMessageIdentifier";
    private static final String USER_SESSION_CLASS = "com.instagram.common.session.UserSession";
    private static final String STORE_IMPL_CLASS = "com.instagram.direct.store.impl.DirectThreadStoreImpl";
    private static final String LAYOUT_MGR_CLASS = "instagram.features.direct.messagethread.DirectMessageListLinearLayoutManager";
    private static final String RECONCILE_ANCHOR =
            " is not in cache, may need to double check if this message is deleted locally or not";
    private static final String[] STORE_ANCHORS = {
            "DirectThreadStoreImpl.getSortedCopyOfThreadSummaries",
            "Posted RemoveThreadEvent with null thread_id for threadKey = ",
            "Entry should exist before function call",
            "Can't find thread to update seen messages."
    };

    private static volatile Handler sMainHandler = null;
    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();

    private static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMainHandler = h;
        }
        return h;
    }
    private static final Random JITTER = new Random();
    private static final ScheduledExecutorService QUEUE_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ie-rex-native-unsend");
                t.setDaemon(true);
                return t;
            });

    private static final ThreadLocal<Boolean> sInReplayCall =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    // ── Live Native Instagram Runtime State ─────────────────────────────────
    private static volatile WeakReference<Activity> sLastActivityRef = new WeakReference<>(null);
    private static volatile Object sUserSession = null;
    private static volatile String sCurrentUserId = null;
    private static volatile Object sDirectThreadStore = null;
    private static volatile Object sCurrentDirectThreadKey = null;
    private static volatile String sCurrentThreadId = null;

    private static final Map<String, Object> sThreadKeyById = new ConcurrentHashMap<>();
    private static final Map<String, Object> sThreadEntryById = new ConcurrentHashMap<>();
    private static final Map<String, List<Object>> sLiveListByThreadId = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, NativeMessage>> sCapturedMsgsByThreadId = new ConcurrentHashMap<>();

    private static final Map<String, String> sEditPlaintextCache =
            Collections.synchronizedMap(new LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 500;
                }
            });

    // ── Native Unsend Invoker Slots ─────────────────────────────────────────
    private static final class CapturedMethodInvoker {
        final Object receiver;
        final Method method;
        final Object[] templateArgs;
        final String templateItemId;
        final String templateClientContext;
        final String templateThreadId;
        final int mutationArgIndex; // >= 0 if DirectMutationManager.enqueue(mutation)

        CapturedMethodInvoker(Object receiver, Method method, Object[] templateArgs,
                              String templateItemId, String templateClientContext,
                              String templateThreadId, int mutationArgIndex) {
            this.receiver = receiver;
            this.method = method;
            this.templateArgs = templateArgs;
            this.templateItemId = templateItemId;
            this.templateClientContext = templateClientContext;
            this.templateThreadId = templateThreadId;
            this.mutationArgIndex = mutationArgIndex;
        }
    }

    private static volatile CapturedMethodInvoker sCapturedUnsender = null;
    private static volatile Method sDirectAutoUnsendMethod = null;
    private static volatile Object sDirectAutoUnsendReceiver = null;
    private static volatile int sHookedNativeUnsendCount = 0;

    // ── Verified IG 457/458 Zero-Tap Native Unsend & DirectMessage Reflection Cache ──
    private static volatile Class<?> sDirectMessageClass = null;      // LX/03db;
    private static volatile Class<?> sBaseMessageClass = null;        // LX/005Y;
    private static volatile Method sMsgGetIdMethod = null;            // LX/03db;.A0m() -> String (itemId)
    private static volatile Method sMsgGetClientCtxMethod = null;     // LX/03db;.A0l() -> String (clientContext)
    private static volatile Method sMsgGetTimestampMethod = null;     // LX/03db;.A0H() -> long (microseconds)
    private static volatile Method sMsgGetDmiMethod = null;           // LX/03db;.A0b() -> DirectMessageIdentifier
    private static volatile Field sMsgItemIdField = null;             // LX/005Y;.A0u (itemId)
    private static volatile Field sMsgClientCtxField = null;          // LX/005Y;.A0p (clientContext)
    private static volatile Field sMsgSenderIdField = null;           // LX/005Y;.A1E (senderUserId)
    private static volatile Field sMsgTextField = null;               // LX/005Y;.A19 (text body in IG 457)
    private static volatile Field sMsgLegacyTextField = null;         // LX/005Y;.A10 (fallback text)
    private static volatile Field sMsgTimestampStrField = null;       // LX/005Y;.A1A (timestamp string)
    private static volatile Field sMsgSendSilentlyField = null;       // LX/005Y;.A1f (send_silently bool)
    private static volatile Field sMsgContentTypeField = null;        // LX/005Y;.A0W (LX/03eh;)
    private static volatile Field sMsgThreadKeyField = null;          // LX/005Y;.A0T (LX/03gC;) or DirectThreadKey

    private static volatile Class<?> sUnsendMutationClass = null;     // LX/0JFd; (extends LX/0BJC;)
    private static volatile Method sMutationDispatchMethod = null;    // LX/05ja;.A0H(LX/0BJC;) -> boolean
    private static volatile Object sMutationManagerInstance = null;   // LX/05ja; singleton
    private static volatile Method sStoreRemoveMessageMethod = null;  // DirectThreadStoreImpl.H20(DirectThreadKey, String, String) -> void
    private static volatile Method sSendQueueUnsendMethod = null;     // LX/0064;.A0I(LX/0N8f;, DirectThreadKey) -> ListenableFuture
    private static volatile Object sSendQueueServiceInstance = null;  // LX/0064; instance
    private static volatile Class<?> sUnsendEnvelopeClass = null;     // LX/0JGg; (DirectMessage, DirectThreadKey) -> LX/0N8f;

    // ── Queue & Armed Auto-Replay State ─────────────────────────────────────
    private static final AtomicBoolean sCancelRequested = new AtomicBoolean(false);
    private static final AtomicBoolean sQueueRunning = new AtomicBoolean(false);
    private static final AtomicInteger sPendingCount = new AtomicInteger(0);

    private static final class PendingArmedJob {
        final String threadId;
        final Object threadKey;
        final String threadTitle;
        final List<NativeMessage> targets;
        final long armedAtMs;

        PendingArmedJob(String threadId, Object threadKey, String threadTitle, List<NativeMessage> targets) {
            this.threadId = threadId;
            this.threadKey = threadKey;
            this.threadTitle = threadTitle;
            this.targets = targets;
            this.armedAtMs = System.currentTimeMillis();
        }
    }

    private static volatile PendingArmedJob sPendingArmedJob = null;

    private RexNativeDirectEngine() {}

    // ── Public Status / Accessors ───────────────────────────────────────────

    private static final java.util.concurrent.ExecutorService HARVEST_EXEC =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "RexDirect-Harvest");
                t.setDaemon(true);
                return t;
            });

    private static boolean isAnyDirectHarvestFeatureEnabled() {
        return FeatureFlags.rexMassUnsendAll
                || FeatureFlags.rexAutoUnsendAfterSeen
                || FeatureFlags.rexAutoUnsendOnExit
                || FeatureFlags.rexDmEditHistoryViewer
                || FeatureFlags.rexPerChatGhostRules
                || FeatureFlags.rexAutoSendSilently
                || FeatureFlags.rexLocalPinsAndChatExporter
                || FeatureFlags.rexScheduledDmMessages;
    }

    public static void onActivityResumed(Activity activity) {
        if (activity == null) return;
        // O(1) reference update ONLY — NEVER walk Activity/Fragment object graphs on the Main Thread!
        // UserSession & DirectThreadStoreImpl are captured passively via their constructor/store hooks;
        // DirectThreadKey is scanned lazily on-demand when opening a DM thread or tapping Rex DM tools.
        sLastActivityRef = new WeakReference<>(activity);
    }

    private static Activity resolveBestActivity(Context ctx) {
        if (ctx instanceof Activity a && !a.isFinishing()) return a;
        Activity last = sLastActivityRef.get();
        if (last != null && !last.isFinishing()) return last;
        Activity cur = UIHookManager.getCurrentActivity();
        if (cur != null && !cur.isFinishing()) return cur;
        return null;
    }

    public static String getCurrentUserId() {
        return sCurrentUserId;
    }

    public static Object getUserSession() {
        if (sUserSession == null) {
            ensureUserSessionAndStore(resolveBestActivity(null));
        }
        return sUserSession;
    }

    public static void cacheKnownThreadKey(String threadId, Object dtk) {
        if (threadId != null && !threadId.isEmpty() && dtk != null) {
            sThreadKeyById.put(threadId, dtk);
        }
    }

    public static Set<String> getKnownThreadIdsSnapshot() {
        return new LinkedHashSet<>(sThreadKeyById.keySet());
    }

    public static String getCurrentThreadId() {
        if (sCurrentThreadId != null && !sCurrentThreadId.isEmpty()) return sCurrentThreadId;
        return KeepUnsentMessagesHook.currentThreadId;
    }

    public static Object getCurrentDirectThreadKey() {
        if (sCurrentDirectThreadKey != null) return sCurrentDirectThreadKey;
        return KeepUnsentMessagesHook.currentDirectThreadKey;
    }

    public static boolean isNativeUnsendReady() {
        return (sUnsendMutationClass != null && sMutationDispatchMethod != null)
                || (sSendQueueUnsendMethod != null && sSendQueueServiceInstance != null && sUnsendEnvelopeClass != null)
                || sCapturedUnsender != null
                || sDirectAutoUnsendMethod != null;
    }

    /** Public helper for RexDirectAndMapHooks & Ghost hooks to parse a DirectMessage/row wrapper consistently. */
    public static NativeMessage parseMessageSnapshot(Object msg) {
        return parseNativeMessage(msg);
    }

    /** Returns IG's verified LX/005Y;.A1f (send_silently) boolean field when resolved. */
    public static Field getSendSilentlyField() {
        return sMsgSendSilentlyField;
    }

    public static Class<?> getDirectMessageClass() {
        return sDirectMessageClass;
    }

    public static boolean isQueueRunning() {
        return sQueueRunning.get();
    }

    public static int getPendingCount() {
        return sPendingCount.get();
    }

    public static void cancelActiveQueue() {
        sCancelRequested.set(true);
        sPendingArmedJob = null;
        sPendingCount.set(0);
    }

    public static void registerActiveThread(Object dtk, String threadId) {
        if (dtk != null) {
            sCurrentDirectThreadKey = dtk;
            String id = (threadId != null && !threadId.isEmpty()) ? threadId : extractThreadId(dtk);
            if (id != null && !id.isEmpty()) {
                sCurrentThreadId = id;
                sThreadKeyById.put(id, dtk);
                KeepUnsentMessagesHook.currentThreadId = id;
                KeepUnsentMessagesHook.currentDirectThreadKey = dtk;
            }
        } else if (threadId != null && !threadId.isEmpty()) {
            sCurrentThreadId = threadId;
            KeepUnsentMessagesHook.currentThreadId = threadId;
        }
    }

    public static String getEngineStatusSummary(Object threadKey, String threadId) {
        return getEngineStatusSummary(resolveBestActivity(null), threadKey, threadId);
    }

    public static String getEngineStatusSummary(Activity activity, Object threadKey, String threadId) {
        Activity act = activity != null ? activity : resolveBestActivity(null);
        List<NativeMessage> all = collectLiveMessages(act, threadKey, threadId);
        int ownCount = 0;
        for (NativeMessage m : all) {
            if (m.isOwn) ownCount++;
        }
        String mode = isNativeUnsendReady() ? "Ready" : "Tap 1× to Arm";
        return "Loaded: " + all.size() + " msgs (" + ownCount + " yours) • " + mode;
    }

    // ── Initialization / Xposed Hook Installation ───────────────────────────

    public static void install(DexKitBridge bridge, ClassLoader classLoader) {
        installImmediateHooks(classLoader);
        installDexKitHooks(bridge, classLoader);
    }

    /** Fast non-DexKit hooks safe to install during Application.attach() — strictly flag-gated! */
    public static void installImmediateHooks(ClassLoader classLoader) {
        if (!isAnyDirectHarvestFeatureEnabled() && !FeatureFlags.rexSmartAntiBanCircuitBreaker) return;
        installUserSessionHook(classLoader);
        if (isAnyDirectHarvestFeatureEnabled()) {
            installDirectClassHooks(classLoader);
        }
        if (FeatureFlags.rexSmartAntiBanCircuitBreaker) {
            installNativeRateLimitCircuitBreaker();
        }
    }

    /** Heavy DexKit-based Direct model & unsend/mutation discovery — run on background thread, flag-gated! */
    public static void installDexKitHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (!isAnyDirectHarvestFeatureEnabled() || bridge == null) return;
        installVerifiedDirectMessageAndMutationModel(bridge, classLoader);
        installNativeStoreAndReconcileHooks(bridge, classLoader);
        installNativeUnsendAndMutationHooks(bridge, classLoader);
    }

    private static void installUserSessionHook(ClassLoader classLoader) {
        try {
            if (!HOOKED_SIGS.add("UserSession.<init>")) return;
            Class<?> usClass = XposedHelpers.findClassIfExists(USER_SESSION_CLASS, classLoader);
            if (usClass != null) {
                XposedBridge.hookAllConstructors(usClass, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        captureUserSession(param.thisObject);
                    }
                });
                ModuleLog.line("(Rex | NativeDirect): ✅ hooked UserSession constructors");
            }
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ UserSession hook: " + t.getMessage());
        }
    }

    /**
     * Hooks unobfuscated IG v458 Direct classes selectively (constructors + List-returning getters ONLY,
     * never all ~100 methods of DirectThreadStoreImpl!) so ART JIT & DM scrolling stay silky smooth.
     */
    private static void installDirectClassHooks(ClassLoader classLoader) {
        try {
            Class<?> storeCls = XposedHelpers.findClassIfExists(STORE_IMPL_CLASS, classLoader);
            if (storeCls != null && HOOKED_SIGS.add("DirectThreadStoreImpl.<init>")) {
                XposedBridge.hookAllConstructors(storeCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.thisObject != null) {
                            sDirectThreadStore = param.thisObject;
                            if (sUserSession == null) scanObjectForUserSession(param.thisObject);
                        }
                    }
                });

                int directMethods = 0;
                for (Method m : storeCls.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 0 || !DTK_CLASS.equals(pts[0].getName())) continue;
                    if (pts.length == 3 && pts[1] == String.class && pts[2] == String.class && m.getReturnType() == void.class) {
                        m.setAccessible(true);
                        sStoreRemoveMessageMethod = m;
                        continue;
                    }
                    // ONLY hook List-returning message getters (at most ~4-6 methods instead of ~100!)
                    if (!List.class.isAssignableFrom(m.getReturnType())) continue;
                    if (directMethods >= 8) break;
                    try {
                        String mSig = STORE_IMPL_CLASS + "." + m.getName() + "(" + pts.length + "):list";
                        if (!HOOKED_SIGS.add(mSig)) { directMethods++; continue; }
                        m.setAccessible(true);
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                if (param.thisObject != null) {
                                    sDirectThreadStore = param.thisObject;
                                    if (sUserSession == null) scanObjectForUserSession(param.thisObject);
                                }
                                if (param.args != null && param.args.length > 0 && param.args[0] != null) {
                                    Object dtk = param.args[0];
                                    String tid = extractThreadId(dtk);
                                    if (tid != null && !tid.isEmpty()) {
                                        sThreadKeyById.put(tid, dtk);
                                        Object res = param.getResult();
                                        if (res instanceof List<?> list && !list.isEmpty() && isAnyDirectHarvestFeatureEnabled()) {
                                            harvestAndCacheStoreMessages(tid, list);
                                        }
                                    }
                                }
                            }
                        });
                        directMethods++;
                    } catch (Throwable ignored) {}
                }
                ModuleLog.line("(Rex | NativeDirect): ✅ hooked DirectThreadStoreImpl selectively (" + directMethods + " List methods)");
            }
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ DirectThreadStoreImpl direct hook: " + t.getMessage());
        }

        // Hook DirectMessageListLinearLayoutManager constructor — fires whenever ANY DM chat opens!
        try {
            Class<?> lmCls = XposedHelpers.findClassIfExists(LAYOUT_MGR_CLASS, classLoader);
            if (lmCls != null && HOOKED_SIGS.add("DirectMessageListLinearLayoutManager.<init>")) {
                XposedBridge.hookAllConstructors(lmCls, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!isAnyDirectHarvestFeatureEnabled()) return;
                        Activity act = resolveBestActivity(null);
                        if (act != null) {
                            getMainHandler().postDelayed(() -> {
                                if (act.isFinishing()) return;
                                Object dtk = scanActivityForDirectThreadKey(act);
                                if (dtk != null) registerActiveThread(dtk, null);
                            }, 250);
                        }
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private static void harvestAndCacheStoreMessages(String tid, List<?> list) {
        if (tid == null || list == null || list.isEmpty()) return;
        try {
            // Take a quick bounded tail snapshot without locking IG's internal list (prevents deadlocks),
            // then run reflective NativeMessage parsing on a background daemon thread.
            int size = list.size();
            int start = Math.max(0, size - 80);
            final List<Object> copy = new ArrayList<>(Math.min(80, size));
            for (int i = start; i < size; i++) {
                try {
                    copy.add(list.get(i));
                } catch (Throwable ignored) {
                    break;
                }
            }
            if (copy.isEmpty()) return;
            HARVEST_EXEC.execute(() -> {
                try {
                    Map<String, NativeMessage> cachedMap = sCapturedMsgsByThreadId.computeIfAbsent(tid,
                            k -> Collections.synchronizedMap(new LinkedHashMap<String, NativeMessage>(256, 0.75f, true) {
                                @Override
                                protected boolean removeEldestEntry(Map.Entry<String, NativeMessage> eldest) {
                                    return size() > 400;
                                }
                            }));
                    for (int i = 0; i < copy.size(); i++) {
                        NativeMessage nm = parseNativeMessage(copy.get(i));
                        if (nm != null && nm.itemId != null) {
                            cachedMap.put(nm.itemId, nm);
                            if (nm.isOwn) {
                                RexDirectAndMapHooks.trackOwnSessionMessageIfRecent(tid, nm.itemId, nm.timestampMs);
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            });
        } catch (Throwable ignored) {}
    }

    /**
     * Resolves verified IG v457 DirectMessage (LX/03db; extends LX/005Y;),
     * DirectMutationManager (LX/05ja;), UnsendMutation (LX/0JFd;), and unified
     * Send/Unsend Queue Service (LX/0064;.A0I(LX/0JGg;(msg, dtk), dtk)) directly via DexKit.
     */
    private static void installVerifiedDirectMessageAndMutationModel(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;

        // 1. DirectMessage (LX/03db; extends LX/005Y;) exact 0-arg String getters (must NOT match 2-arg SQLite/equals helpers!)
        try {
            List<MethodData> idMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("DirectMessage_getId_null_client_context")
                            .paramCount(0)
                            .returnType("java.lang.String")));
            if (idMethods.isEmpty()) {
                idMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings("DirectMessage_getId_null_client_context")));
            }
            for (MethodData md : idMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0 || m.getReturnType() != String.class) {
                        continue;
                    }
                    m.setAccessible(true);
                    sMsgGetIdMethod = m;
                    sDirectMessageClass = m.getDeclaringClass();
                    sBaseMessageClass = sDirectMessageClass.getSuperclass();
                    if (sBaseMessageClass == Object.class) sBaseMessageClass = null;
                    break;
                } catch (Throwable ignored) {}
            }

            List<MethodData> ctxMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("DirectMessage_getClientContext_null")
                            .paramCount(0)
                            .returnType("java.lang.String")));
            if (ctxMethods.isEmpty()) {
                ctxMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings("DirectMessage_getClientContext_null")));
            }
            for (MethodData md : ctxMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0 || m.getReturnType() != String.class) {
                        continue;
                    }
                    if (sDirectMessageClass != null && m.getDeclaringClass() != sDirectMessageClass) {
                        continue;
                    }
                    m.setAccessible(true);
                    sMsgGetClientCtxMethod = m;
                    if (sDirectMessageClass == null) {
                        sDirectMessageClass = m.getDeclaringClass();
                        sBaseMessageClass = sDirectMessageClass.getSuperclass();
                        if (sBaseMessageClass == Object.class) sBaseMessageClass = null;
                    }
                    break;
                } catch (Throwable ignored) {}
            }

            if (sDirectMessageClass != null) {
                for (Method dm : sDirectMessageClass.getDeclaredMethods()) {
                    if (Modifier.isStatic(dm.getModifiers())) continue;
                    if (dm.getParameterCount() == 0 && DMI_CLASS.equals(dm.getReturnType().getName())) {
                        dm.setAccessible(true);
                        sMsgGetDmiMethod = dm;
                    } else if (dm.getParameterCount() == 0 && dm.getReturnType() == long.class) {
                        if (sMsgGetTimestampMethod == null || "A0H".equals(dm.getName())) {
                            dm.setAccessible(true);
                            sMsgGetTimestampMethod = dm;
                        }
                    }
                }
            }

            Class<?> dmiContentTypeClass = null;
            try {
                Class<?> dmiCls = XposedHelpers.findClassIfExists(DMI_CLASS, classLoader);
                if (dmiCls != null) {
                    for (Field f : dmiCls.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers()) && f.getType().isEnum()) {
                            dmiContentTypeClass = f.getType();
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}

            Field fallbackContentTypeField = null;
            for (Class<?> c = sDirectMessageClass; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    String fn = f.getName();
                    String ft = f.getType().getName();
                    if (DTK_CLASS.equals(ft) && sMsgThreadKeyField == null) {
                        sMsgThreadKeyField = f;
                    } else if (dmiContentTypeClass != null && f.getType() == dmiContentTypeClass) {
                        // Verified IG 457 LX/005Y;: A0W is contentType (A0V is another LX/03eh; field)
                        if ("A0W".equals(fn)) {
                            sMsgContentTypeField = f;
                        } else if (fallbackContentTypeField == null) {
                            fallbackContentTypeField = f;
                        }
                    } else if (f.getType() == boolean.class) {
                        // Verified IG 457 [60f536]: LX/005Y;.A1f is "send_silently"
                        if ("A1f".equals(fn)) sMsgSendSilentlyField = f;
                    } else if (f.getType() == String.class) {
                        if ("A0u".equals(fn)) sMsgItemIdField = f;
                        else if ("A0p".equals(fn)) sMsgClientCtxField = f;
                        else if ("A1E".equals(fn)) sMsgSenderIdField = f;
                        else if ("A19".equals(fn)) sMsgTextField = f;          // Verified IG 457 [60f0bc]: "text" -> A19
                        else if ("A10".equals(fn)) sMsgLegacyTextField = f;    // Secondary fallback
                        else if ("A1A".equals(fn)) sMsgTimestampStrField = f;  // Verified IG 457 [60efbe]: "timestamp" -> A1A
                    }
                }
            }
            if (sMsgContentTypeField == null) {
                sMsgContentTypeField = fallbackContentTypeField;
            }
            ModuleLog.line("(Rex | NativeDirect): ✅ resolved DirectMessage model: cls="
                    + (sDirectMessageClass != null ? sDirectMessageClass.getName() : "null")
                    + " getId=" + (sMsgGetIdMethod != null ? sMsgGetIdMethod.getName() : "null")
                    + " getCtx=" + (sMsgGetClientCtxMethod != null ? sMsgGetClientCtxMethod.getName() : "null")
                    + " ct=" + (sMsgContentTypeField != null ? sMsgContentTypeField.getName() : "null"));
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ DirectMessage model resolve: " + t.getMessage());
        }

        // 2. DirectMutationManager.dispatch ("MutationManager.dispatch") & UnsendMutation (LX/0JFd;)
        try {
            List<MethodData> dispatchMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("MutationManager.dispatch")));
            Class<?> baseMutationClass = null;
            if (!dispatchMethods.isEmpty()) {
                Method dm = dispatchMethods.get(0).getMethodInstance(classLoader);
                dm.setAccessible(true);
                sMutationDispatchMethod = dm;
                if (dm.getParameterCount() >= 1) {
                    baseMutationClass = dm.getParameterTypes()[0];
                }
                if (HOOKED_SIGS.add(dm.getDeclaringClass().getName() + "." + dm.getName() + ":dispatch")) {
                    XposedBridge.hookMethod(dm, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject != null) {
                                sMutationManagerInstance = param.thisObject;
                                scanObjectForUserSession(param.thisObject);
                            }
                        }
                    });
                }
            }

            List<MethodData> deleteEndpointMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings("direct_v2/threads/%s/items/%s/delete/")));
            for (MethodData md : deleteEndpointMethods) {
                for (MethodData inv : md.getInvokes()) {
                    try {
                        if (DTK_CLASS.equals(inv.getReturnTypeName()) && inv.getParamTypeNames().isEmpty()) {
                            Class<?> cand = XposedHelpers.findClassIfExists(inv.getClassName(), classLoader);
                            if (cand != null && !cand.isInterface() && !Modifier.isAbstract(cand.getModifiers())) {
                                if (baseMutationClass == null || baseMutationClass.isAssignableFrom(cand)) {
                                    sUnsendMutationClass = cand;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (sUnsendMutationClass != null) break;
            }

            // 3. Resolve IG 457 Unified Send/Unsend Queue (LX/0064;.A0I(LX/0JGg;, DirectThreadKey) -> ListenableFuture)
            try {
                List<MethodData> queueUnsendCandidates = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .returnType("com.google.common.util.concurrent.ListenableFuture")
                                .paramCount(2)));
                for (MethodData qmd : queueUnsendCandidates) {
                    try {
                        List<String> pts = qmd.getParamTypeNames();
                        if (pts.size() != 2 || !DTK_CLASS.equals(pts.get(1))) continue;
                        // Verified X.0064.A0I calls DirectMessage.A0m() ("DirectMessage_getId_null_client_context")
                        boolean callsGetId = false;
                        for (MethodData inv : qmd.getInvokes()) {
                            if (sDirectMessageClass != null && sDirectMessageClass.getName().equals(inv.getClassName())
                                    && sMsgGetIdMethod != null && sMsgGetIdMethod.getName().equals(inv.getName())) {
                                callsGetId = true;
                                break;
                            }
                        }
                        if (!callsGetId) continue;

                        Method qm = qmd.getMethodInstance(classLoader);
                        qm.setAccessible(true);
                        sSendQueueUnsendMethod = qm;
                        if (HOOKED_SIGS.add(qm.getDeclaringClass().getName() + ".<init>:send_queue")) {
                            XposedBridge.hookAllConstructors(qm.getDeclaringClass(), new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    if (param.thisObject != null) {
                                        sSendQueueServiceInstance = param.thisObject;
                                    }
                                }
                            });
                        }
                        if (HOOKED_SIGS.add(qm.getDeclaringClass().getName() + "." + qm.getName() + ":send_queue")) {
                            XposedBridge.hookMethod(qm, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (param.thisObject != null) {
                                        sSendQueueServiceInstance = param.thisObject;
                                    }
                                    if (sUnsendEnvelopeClass == null && param.args != null && param.args.length > 0 && param.args[0] != null) {
                                        sUnsendEnvelopeClass = param.args[0].getClass();
                                    }
                                }
                            });
                        }
                        // Resolve LX/0JGg;(LX/03db;, DirectThreadKey) envelope class via references or invokes
                        Class<?> envBase = qm.getParameterTypes()[0];
                        Class<?> dtkCls = XposedHelpers.findClassIfExists(DTK_CLASS, classLoader);
                        if (sDirectMessageClass != null && dtkCls != null) {
                            for (Class<?> c : collectEnvelopeCandidateClasses(bridge, qm.getDeclaringClass(), envBase, classLoader)) {
                                if (hasConstructorWithTypes(c, sDirectMessageClass, dtkCls)) {
                                    sUnsendEnvelopeClass = c;
                                    break;
                                }
                            }
                        }
                        break;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}

            ModuleLog.line("(Rex | NativeDirect): ✅ resolved Zero-Tap Unsend Pipeline: mutationCls="
                    + (sUnsendMutationClass != null ? sUnsendMutationClass.getName() : "null")
                    + " dispatch=" + (sMutationDispatchMethod != null
                    ? sMutationDispatchMethod.getDeclaringClass().getName() + "." + sMutationDispatchMethod.getName()
                    : "null")
                    + " queueService=" + (sSendQueueUnsendMethod != null
                    ? sSendQueueUnsendMethod.getDeclaringClass().getName() + "." + sSendQueueUnsendMethod.getName()
                    : "null"));
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ Zero-Tap Unsend pipeline resolve: " + t.getMessage());
        }
    }

    private static List<Class<?>> collectEnvelopeCandidateClasses(DexKitBridge bridge, Class<?> queueCls,
                                                                 Class<?> envBase, ClassLoader cl) {
        List<Class<?>> out = new ArrayList<>();
        try {
            if (sDirectMessageClass == null) return out;
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .paramTypes(sDirectMessageClass.getName(), DTK_CLASS)
                            .returnType("void")))) {
                try {
                    Class<?> cls = XposedHelpers.findClassIfExists(md.getClassName(), cl);
                    if (cls != null && envBase != null && envBase.isAssignableFrom(cls)) {
                        out.add(cls);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static boolean hasConstructorWithTypes(Class<?> cls, Class<?> p0, Class<?> p1) {
        if (cls == null || p0 == null || p1 == null) return false;
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            Class<?>[] pts = c.getParameterTypes();
            if (pts.length == 2 && pts[0].isAssignableFrom(p0) && pts[1].isAssignableFrom(p1)) {
                return true;
            }
        }
        return false;
    }

    private static void captureUserSession(Object obj) {
        if (obj == null) return;
        if (!USER_SESSION_CLASS.equals(obj.getClass().getName())) return;
        sUserSession = obj;
        String uid = extractUserIdFromSession(obj);
        if (uid != null && !uid.isEmpty()) {
            sCurrentUserId = uid;
        }
        // Also try resolving DirectThreadStoreImpl from UserSession's scoped cache map
        if (sDirectThreadStore == null) {
            findStoreInsideUserSession(obj);
        }
    }

    private static void findStoreInsideUserSession(Object session) {
        if (session == null) return;
        try {
            for (Class<?> c = session.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(session);
                    if (v == null) continue;
                    if (STORE_IMPL_CLASS.equals(v.getClass().getName())) {
                        sDirectThreadStore = v;
                        return;
                    }
                    if (v instanceof Map<?, ?> map) {
                        for (Object val : map.values()) {
                            if (val != null && STORE_IMPL_CLASS.equals(val.getClass().getName())) {
                                sDirectThreadStore = val;
                                return;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String extractUserIdFromSession(Object session) {
        if (session == null) return null;
        String[] knownFields = {"userId", "mUserId", "pk"};
        for (String fn : knownFields) {
            try {
                Object v = XposedHelpers.getObjectField(session, fn);
                if (v instanceof String s && s.matches("\\d{4,20}")) return s;
            } catch (Throwable ignored) {}
        }
        try {
            for (Class<?> c = session.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(session);
                    if (v instanceof String s && s.matches("\\d{5,20}")) return s;
                }
            }
        } catch (Throwable ignored) {}
        String[] safeGetters = {"getUserId", "userId", "getPk"};
        for (String mn : safeGetters) {
            try {
                Method m = session.getClass().getMethod(mn);
                if (m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                    Object v = m.invoke(session);
                    if (v instanceof String s && s.matches("\\d{5,20}")) return s;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static void ensureUserSessionAndStore(Activity act) {
        if (sUserSession != null && sCurrentUserId != null && sDirectThreadStore != null) return;

        if (act != null) {
            if (sUserSession == null) {
                Object foundUs = scanObjectGraphForType(act, USER_SESSION_CLASS, 4);
                if (foundUs == null) {
                    for (Object frag : collectAllFragments(act)) {
                        foundUs = scanObjectGraphForType(frag, USER_SESSION_CLASS, 4);
                        if (foundUs != null) break;
                    }
                }
                if (foundUs != null) captureUserSession(foundUs);
            }
            if (sDirectThreadStore == null) {
                Object foundStore = scanObjectGraphForType(act, STORE_IMPL_CLASS, 4);
                if (foundStore == null) {
                    for (Object frag : collectAllFragments(act)) {
                        foundStore = scanObjectGraphForType(frag, STORE_IMPL_CLASS, 4);
                        if (foundStore != null) break;
                    }
                }
                if (foundStore != null) sDirectThreadStore = foundStore;
            }
        }

        if (sUserSession == null) {
            Context app = AndroidAppHelper.currentApplication();
            if (app != null) {
                Object foundUs = scanObjectGraphForType(app, USER_SESSION_CLASS, 3);
                if (foundUs != null) captureUserSession(foundUs);
            }
        }

        if (sUserSession != null && sDirectThreadStore == null) {
            findStoreInsideUserSession(sUserSession);
            if (sDirectThreadStore == null) {
                // Static factory fallback: DirectThreadStoreImpl.getInstance(UserSession)
                try {
                    Class<?> storeCls = XposedHelpers.findClassIfExists(STORE_IMPL_CLASS, sUserSession.getClass().getClassLoader());
                    if (storeCls != null) {
                        for (Method m : storeCls.getDeclaredMethods()) {
                            if (!Modifier.isStatic(m.getModifiers())) continue;
                            if (m.getParameterCount() == 1
                                    && USER_SESSION_CLASS.equals(m.getParameterTypes()[0].getName())
                                    && STORE_IMPL_CLASS.equals(m.getReturnType().getName())) {
                                m.setAccessible(true);
                                Object res = m.invoke(null, sUserSession);
                                if (res != null) {
                                    sDirectThreadStore = res;
                                    break;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        // Last-resort userId fallback from Instagram SharedPreferences
        if (sCurrentUserId == null) {
            Context c = act != null ? act : AndroidAppHelper.currentApplication();
            if (c != null) {
                String uid = readUserIdFromIgPrefs(c);
                if (uid != null) sCurrentUserId = uid;
            }
        }
    }

    private static String readUserIdFromIgPrefs(Context ctx) {
        String[] prefFiles = {"USER_PREFERENCES", "ig_prefs", "com.instagram.android_preferences"};
        String[] keys = {"current_user_id", "user_id", "userid", "pk", "current_account_id"};
        for (String pf : prefFiles) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(pf, Context.MODE_PRIVATE);
                if (sp == null) continue;
                for (String k : keys) {
                    try {
                        String v = sp.getString(k, null);
                        if (v != null && v.matches("\\d{5,20}")) return v;
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static final int MAX_GRAPH_SCAN_NODES = 120;

    private static Object scanObjectGraphForType(Object root, String targetClassName, int maxDepth) {
        if (root == null) return null;
        int cappedDepth = Math.min(maxDepth, 3);
        return scanGraphHelper(root, targetClassName, 0, cappedDepth,
                Collections.newSetFromMap(new IdentityHashMap<>()), new int[]{0});
    }

    private static Object unwrapReactiveOrLazy(Object obj) {
        if (obj == null) return null;
        try {
            String cn = obj.getClass().getName();
            if (cn.startsWith("kotlin.SynchronizedLazyImpl")
                    || cn.startsWith("kotlin.SafePublicationLazyImpl")
                    || cn.startsWith("kotlin.UnsafeLazyImpl")
                    || cn.equals("kotlin.Lazy")) {
                // CRITICAL: NEVER force-initialize an uninitialized kotlin.Lazy!
                // Doing so triggers arbitrary IG singleton/UI init mid-reflection & deadlocks!
                Method isInit = obj.getClass().getMethod("isInitialized");
                if (!Boolean.TRUE.equals(isInit.invoke(obj))) {
                    return null;
                }
                Method gv = obj.getClass().getMethod("getValue");
                return gv.invoke(obj);
            }
            if (cn.contains("StateFlow") || cn.contains("LiveData") || cn.contains("MutableLiveData")) {
                Method gv = obj.getClass().getMethod("getValue");
                return gv.invoke(obj);
            }
            if (obj instanceof java.lang.ref.Reference<?> ref) {
                return ref.get();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object scanGraphHelper(Object obj, String targetClass, int depth, int maxDepth,
                                          Set<Object> seen, int[] visited) {
        if (obj == null || depth > maxDepth || visited[0] >= MAX_GRAPH_SCAN_NODES || !seen.add(obj)) return null;
        visited[0]++;
        Object unwrapped = unwrapReactiveOrLazy(obj);
        if (unwrapped != null && unwrapped != obj) {
            if (targetClass.equals(unwrapped.getClass().getName())) return unwrapped;
            Object res = scanGraphHelper(unwrapped, targetClass, depth, maxDepth, seen, visited);
            if (res != null) return res;
        }
        String cn = obj.getClass().getName();
        if (targetClass.equals(cn)) return obj;
        if (!isWalkableClass(cn)) return null;

        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (visited[0] >= MAX_GRAPH_SCAN_NODES) return null;
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(obj); } catch (Throwable e) { continue; }
                if (v == null) continue;
                if (targetClass.equals(v.getClass().getName())) return v;
                Object inner = unwrapReactiveOrLazy(v);
                if (inner != null && targetClass.equals(inner.getClass().getName())) return inner;
                if (depth < maxDepth && (isWalkableClass(v.getClass().getName()) || inner != null)) {
                    Object res = scanGraphHelper(inner != null ? inner : v, targetClass, depth + 1, maxDepth, seen, visited);
                    if (res != null) return res;
                }
            }
        }
        return null;
    }

    private static void scanObjectForUserSession(Object obj) {
        if (obj == null || (sUserSession != null && sCurrentUserId != null)) return;
        try {
            for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    if (!USER_SESSION_CLASS.equals(f.getType().getName())) continue;
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v != null) {
                        captureUserSession(v);
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void installNativeStoreAndReconcileHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;

        // 1. Track open thread DirectThreadKey natively:
        //    Tier 1: legacy "igThreadIgid" (IG <=447)
        //    Tier 2: IG 457/458+ structural (DirectThreadKey, boolean) -> void with currentTimeMillis + MobileConfigUnsafeContext
        try {
            List<MethodData> threadOpenMethods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create()
                            .usingStrings("igThreadIgid")
                            .paramTypes(DTK_CLASS, "boolean")));

            if (threadOpenMethods.isEmpty()) {
                threadOpenMethods = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create()
                                .paramTypes(DTK_CLASS, "boolean")
                                .returnType("void")
                                .addInvoke(MethodMatcher.create()
                                        .declaredClass("java.lang.System")
                                        .name("currentTimeMillis"))
                                .addInvoke(MethodMatcher.create()
                                        .declaredClass("com.facebook.mobileconfig.factory.MobileConfigUnsafeContext"))));
            }

            int openHooked = 0;
            for (MethodData md : threadOpenMethods) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    if (!HOOKED_SIGS.add(m.getDeclaringClass().getName() + "." + m.getName() + ":thread_open")) {
                        openHooked++;
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            scanObjectForUserSession(param.thisObject);
                            if (param.args != null && param.args.length > 0 && param.args[0] != null) {
                                Object dtk = param.args[0];
                                String id = extractThreadId(dtk);
                                if (id != null && !id.isEmpty()) {
                                    sThreadKeyById.put(id, dtk);
                                    if ((param.args.length > 1 && Boolean.TRUE.equals(param.args[1]))
                                            || sCurrentDirectThreadKey == null) {
                                        registerActiveThread(dtk, id);
                                    }
                                }
                            }
                        }
                    });
                    openHooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Rex | NativeDirect): ✅ hooked thread-open tracker (" + openHooked + " method)");
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ thread-open tracker: " + t.getMessage());
        }

        // 2. Capture DirectThreadStoreImpl + UserSession across ALL store anchors (never stop on 1st!)
        try {
            LinkedHashSet<Class<?>> storeClasses = new LinkedHashSet<>();
            for (String anchor : STORE_ANCHORS) {
                try {
                    for (MethodData md : bridge.findMethod(FindMethod.create()
                            .matcher(MethodMatcher.create().usingStrings(anchor)))) {
                        try {
                            Method m = md.getMethodInstance(classLoader);
                            storeClasses.add(m.getDeclaringClass());
                            if (!HOOKED_SIGS.add(m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":store_anchor")) continue;
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (param.thisObject != null) {
                                        if (STORE_IMPL_CLASS.equals(param.thisObject.getClass().getName())
                                                || sDirectThreadStore == null) {
                                            sDirectThreadStore = param.thisObject;
                                        }
                                        scanObjectForUserSession(param.thisObject);
                                    }
                                    if (param.args != null) {
                                        for (Object a : param.args) {
                                            if (a == null) continue;
                                            String cn = a.getClass().getName();
                                            if (DTK_CLASS.equals(cn)) {
                                                String tid = extractThreadId(a);
                                                if (tid != null) sThreadKeyById.put(tid, a);
                                            } else if (USER_SESSION_CLASS.equals(cn)) {
                                                captureUserSession(a);
                                            }
                                        }
                                    }
                                }
                            });
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Rex | NativeDirect): ✅ hooked DirectThreadStore anchors (" + storeClasses.size() + " classes)");
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ DirectThreadStore hook: " + t.getMessage());
        }

        // 3. Hook ThreadEntry reconcile (accept any method in the entry class taking >= 2 List args)
        try {
            List<MethodData> methods = bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings(RECONCILE_ANCHOR)));
            LinkedHashSet<Class<?>> entryClasses = new LinkedHashSet<>();
            for (MethodData md : methods) {
                try {
                    entryClasses.add(md.getMethodInstance(classLoader).getDeclaringClass());
                } catch (Throwable ignored) {}
            }
            int reconcileHooked = 0;
            for (Class<?> c : entryClasses) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getReturnType() != void.class) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length < 3 || p[0] != c) continue;
                    int listCount = 0;
                    for (int i = 1; i < p.length; i++) {
                        if (List.class.isAssignableFrom(p[i])) listCount++;
                    }
                    if (listCount < 2) continue;
                    if (!HOOKED_SIGS.add(c.getName() + "." + m.getName() + ":reconcile")) {
                        reconcileHooked++;
                        continue;
                    }
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                onThreadEntryReconciled(param.args);
                            } catch (Throwable ignored) {}
                        }
                    });
                    reconcileHooked++;
                    ModuleLog.line("(Rex | NativeDirect): ✅ hooked ThreadEntry reconcile " + c.getName() + "." + m.getName());
                }
            }
            if (reconcileHooked == 0) {
                ModuleLog.line("(Rex | NativeDirect): ℹ️ reconcile anchor skipped — RecyclerView/Store harvesters active");
            }
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ reconcile hook: " + t.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private static void onThreadEntryReconciled(Object[] args) {
        if (args == null || args.length < 2 || args[0] == null) return;
        Object threadEntry = args[0];
        List<Object> liveList = findLiveList(args);
        if (liveList == null) return;

        Object dtk = findDirectThreadKeyInEntry(threadEntry);
        String tid = dtk != null ? extractThreadId(dtk) : extractThreadIdFromEntry(threadEntry);
        if (tid == null || tid.isEmpty()) tid = getCurrentThreadId();
        if (tid == null || tid.isEmpty()) return;

        if (dtk != null) {
            sThreadKeyById.put(tid, dtk);
        }
        sThreadEntryById.put(tid, threadEntry);
        sLiveListByThreadId.put(tid, liveList);

        // Cache recent messages and detect edits for F04
        Context ctx = AndroidAppHelper.currentApplication();
        List<Object> snapshot;
        synchronized (liveList) {
            snapshot = new ArrayList<>(liveList);
        }
        Map<String, NativeMessage> cachedMap = sCapturedMsgsByThreadId.computeIfAbsent(tid,
                k -> Collections.synchronizedMap(new LinkedHashMap<String, NativeMessage>(256, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, NativeMessage> eldest) {
                        return size() > 400;
                    }
                }));

        int start = Math.max(0, snapshot.size() - 80);
        for (int i = start; i < snapshot.size(); i++) {
            NativeMessage nm = parseNativeMessage(snapshot.get(i));
            if (nm != null && nm.itemId != null) {
                cachedMap.put(nm.itemId, nm);
                if (FeatureFlags.rexDmEditHistoryViewer && ctx != null && nm.text != null && !nm.text.isEmpty()) {
                    String prev = sEditPlaintextCache.put(nm.itemId, nm.text);
                    if (prev != null && !prev.equals(nm.text)) {
                        RexDirectAndMapHooks.recordMessageEditRevision(ctx, tid, nm.itemId, prev, nm.text);
                    }
                }
            }
        }
    }

    // ── Native IG Unsend & DirectMutationManager Discovery ──────────────────

    private static void installNativeUnsendAndMutationHooks(DexKitBridge bridge, ClassLoader classLoader) {
        if (bridge == null) return;
        Set<Method> hookedSet = Collections.newSetFromMap(new IdentityHashMap<>());

        String[] unsendAnchors = {
                "direct_v2/threads/%s/items/%s/delete/",
                "unsend_message",
                "direct_unsend_message",
                "unsend_direct_message",
                "delete_item",
                "is_shh_mode"
        };

        for (String anchor : unsendAnchors) {
            try {
                List<MethodData> found = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings(anchor)));
                int perAnchor = 0;
                for (MethodData md : found) {
                    if (perAnchor >= 10 || hookedSet.size() >= 36) break;
                    try {
                        Method m = md.getMethodInstance(classLoader);
                        if (Modifier.isAbstract(m.getModifiers()) || Modifier.isNative(m.getModifiers())) continue;
                        if (m.getParameterCount() == 0) continue;

                        if (("is_shh_mode".equals(anchor) || "delete_item".equals(anchor))
                                && !looksLikeUnsendSignature(m)) {
                            continue;
                        }
                        if (!hookedSet.add(m)) continue;

                        attachNativeUnsendProbe(m, anchor);
                        perAnchor++;

                        if (sDirectAutoUnsendMethod == null && isAutoInvocableUnsend(m, anchor)) {
                            sDirectAutoUnsendMethod = m;
                            ModuleLog.line("(Rex | NativeDirect): ⚡ auto-invocable native unsend: "
                                    + m.getDeclaringClass().getName() + "." + m.getName());
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        // Layer 2: DirectMutationManager enqueue hook (standard & E2EE/Instamadillo)
        String[] mutationAnchors = {
                "DirectMutationManager",
                "Cannot enqueue mutation",
                "DirectSendMessageManager"
        };
        LinkedHashSet<Class<?>> mutationClasses = new LinkedHashSet<>();
        for (String anchor : mutationAnchors) {
            try {
                for (MethodData md : bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings(anchor)))) {
                    try {
                        mutationClasses.add(md.getMethodInstance(classLoader).getDeclaringClass());
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }

        int mutationHooks = 0;
        for (Class<?> cls : mutationClasses) {
            if (mutationHooks >= 12) break;
            for (Method m : cls.getDeclaredMethods()) {
                if (mutationHooks >= 12) break;
                if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length < 1 || p.length > 2) continue;
                String p0 = p[0].getName();
                if (!p0.startsWith("X.") && !p0.startsWith("com.instagram.direct.")) continue;
                if (!hookedSet.add(m)) continue;
                try {
                    attachMutationEnqueueProbe(m);
                    mutationHooks++;
                } catch (Throwable ignored) {}
            }
        }

        sHookedNativeUnsendCount = hookedSet.size();
        ModuleLog.line("(Rex | NativeDirect): ✅ attached " + sHookedNativeUnsendCount + " native unsend/mutation hook(s)");
    }

    private static boolean looksLikeUnsendSignature(Method m) {
        int strCount = 0;
        boolean hasIgParam = false;
        for (Class<?> p : m.getParameterTypes()) {
            String n = p.getName();
            if (p == String.class) strCount++;
            if (USER_SESSION_CLASS.equals(n) || DTK_CLASS.equals(n)
                    || DMI_CLASS.equals(n) || n.contains("DirectMessage")) {
                hasIgParam = true;
            }
        }
        return hasIgParam || strCount >= 2;
    }

    private static boolean isAutoInvocableUnsend(Method m, String anchor) {
        if ("is_shh_mode".equals(anchor) || "delete_item".equals(anchor)) return false;
        if (!Modifier.isStatic(m.getModifiers())) return false;
        Class<?>[] p = m.getParameterTypes();
        if (p.length < 2 || p.length > 6) return false;
        boolean hasSession = false;
        boolean hasIdOrKey = false;
        for (Class<?> pt : p) {
            String n = pt.getName();
            if (USER_SESSION_CLASS.equals(n)) {
                hasSession = true;
            } else if (DTK_CLASS.equals(n) || pt == String.class) {
                hasIdOrKey = true;
            } else if (pt == boolean.class || pt == Boolean.class || pt == int.class || pt == Integer.class) {
                // ok primitive
            } else {
                return false;
            }
        }
        return hasSession && hasIdOrKey && m.getReturnType() == void.class;
    }

    private static void attachNativeUnsendProbe(final Method method, final String anchor) {
        if (!HOOKED_SIGS.add(method.getDeclaringClass().getName() + "." + method.getName() + ":" + method.getParameterCount() + ":unsend_probe")) {
            return;
        }
        method.setAccessible(true);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(sInReplayCall.get())) return;
                try {
                    Object[] args = param.args;
                    if (args == null || args.length == 0) return;

                    String foundItemId = null;
                    String foundClientCtx = null;
                    String foundThreadId = null;

                    for (Object a : args) {
                        if (a == null) continue;
                        String cn = a.getClass().getName();
                        if (USER_SESSION_CLASS.equals(cn)) {
                            captureUserSession(a);
                        } else if (DTK_CLASS.equals(cn)) {
                            foundThreadId = extractThreadId(a);
                            if (foundThreadId != null) sThreadKeyById.put(foundThreadId, a);
                        } else if (DMI_CLASS.equals(cn)) {
                            String[] ids = extractFromDirectMessageIdentifier(a);
                            if (ids[0] != null && foundItemId == null) foundItemId = ids[0];
                            if (ids[1] != null && foundClientCtx == null) foundClientCtx = ids[1];
                        } else if (a instanceof String s) {
                            if (looksLikeItemId(s)) {
                                if (foundItemId == null) foundItemId = s;
                                else if (foundClientCtx == null && !s.equals(foundItemId)) foundClientCtx = s;
                            } else if (s.matches("\\d{6,64}") && foundThreadId == null) {
                                foundThreadId = s;
                            }
                        } else if (isIgClassName(cn)) {
                            NativeMessage parsed = parseNativeMessage(a);
                            if (parsed != null && parsed.itemId != null && foundItemId == null) {
                                foundItemId = parsed.itemId;
                                foundClientCtx = parsed.clientContext;
                            }
                        }
                    }

                    if (foundItemId == null && foundThreadId == null) return;

                    if (param.thisObject != null && sDirectAutoUnsendReceiver == null
                            && method == sDirectAutoUnsendMethod) {
                        sDirectAutoUnsendReceiver = param.thisObject;
                    }

                    CapturedMethodInvoker invoker = new CapturedMethodInvoker(
                            param.thisObject, method, args.clone(),
                            foundItemId, foundClientCtx,
                            foundThreadId != null ? foundThreadId : getCurrentThreadId(),
                            -1
                    );
                    sCapturedUnsender = invoker;
                    ModuleLog.line("(Rex | NativeDirect): ✅ captured native unsend "
                            + method.getDeclaringClass().getSimpleName() + "." + method.getName()
                            + " item=" + foundItemId);

                    maybeAutoLaunchArmedQueue(foundItemId);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void attachMutationEnqueueProbe(final Method method) {
        if (!HOOKED_SIGS.add(method.getDeclaringClass().getName() + "." + method.getName() + ":" + method.getParameterCount() + ":mutation_probe")) {
            return;
        }
        method.setAccessible(true);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (Boolean.TRUE.equals(sInReplayCall.get())) return;
                try {
                    if (param.thisObject == null || param.args == null || param.args.length == 0) return;
                    Object mutation = param.args[0];
                    if (mutation == null || !looksLikeUnsendMutation(mutation)) return;

                    String itemId = findItemIdInObject(mutation, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
                    String threadId = null;
                    Object dtk = findDirectThreadKeyInEntry(mutation);
                    if (dtk != null) {
                        threadId = extractThreadId(dtk);
                        if (threadId != null) sThreadKeyById.put(threadId, dtk);
                    }
                    if (itemId == null) return;

                    sCapturedUnsender = new CapturedMethodInvoker(
                            param.thisObject, method, param.args.clone(),
                            itemId, null,
                            threadId != null ? threadId : getCurrentThreadId(),
                            0
                    );
                    ModuleLog.line("(Rex | NativeDirect): ✅ captured native DirectMutation unsend "
                            + mutation.getClass().getName() + " item=" + itemId);

                    maybeAutoLaunchArmedQueue(itemId);
                } catch (Throwable ignored) {}
            }
        });
    }

    private static boolean looksLikeUnsendMutation(Object mutation) {
        try {
            String cn = mutation.getClass().getName().toLowerCase(Locale.US);
            if (cn.contains("unsend") || cn.contains("delete_item") || cn.contains("deletemessage")) {
                return true;
            }
            for (Class<?> c = mutation.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class) continue;
                    f.setAccessible(true);
                    Object v = f.get(mutation);
                    if (v instanceof String s) {
                        String low = s.toLowerCase(Locale.US);
                        if (low.contains("unsend") || low.equals("delete_item") || low.contains("direct_unsend")) {
                            return true;
                        }
                    }
                }
            }
            for (Method m : mutation.getClass().getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == String.class) {
                    m.setAccessible(true);
                    Object v = m.invoke(mutation);
                    if (v instanceof String s) {
                        String low = s.toLowerCase(Locale.US);
                        if (low.contains("unsend") || low.contains("delete_item")) return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void installNativeRateLimitCircuitBreaker() {
        try {
            if (HOOKED_SIGS.add("Toast.makeText:rate_limit")) {
                XposedHelpers.findAndHookMethod(Toast.class, "makeText",
                        Context.class, CharSequence.class, int.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!sQueueRunning.get() || !FeatureFlags.rexSmartAntiBanCircuitBreaker) return;
                                if (param.args.length > 1 && param.args[1] instanceof CharSequence cs) {
                                    checkRateLimitText(cs.toString(), "IG Rate-Limit Toast");
                                }
                            }
                        });
            }
            if (HOOKED_SIGS.add("AlertDialog.Builder.setMessage:rate_limit")) {
                XposedHelpers.findAndHookMethod(AlertDialog.Builder.class, "setMessage",
                        CharSequence.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (!sQueueRunning.get() || !FeatureFlags.rexSmartAntiBanCircuitBreaker) return;
                                if (param.args.length > 0 && param.args[0] instanceof CharSequence cs) {
                                    checkRateLimitText(cs.toString(), "IG Rate-Limit Dialog");
                                }
                            }
                        });
            }
        } catch (Throwable ignored) {}
    }

    private static void checkRateLimitText(String text, String source) {
        if (text == null || text.isEmpty()) return;
        String low = text.toLowerCase(Locale.US);
        if (low.contains("try again later")
                || low.contains("wait a few minutes")
                || low.contains("restrict certain activity")
                || low.contains("action blocked")
                || low.contains("feedback_required")
                || low.contains("temporarily blocked")
                || low.contains("we limit how often")) {
            RexDirectAndMapHooks.pauseUnsendQueueOnRateLimit(source);
        }
    }

    public static void notifyNetworkRateLimitSignal(String reason) {
        if (!sQueueRunning.get() || !FeatureFlags.rexSmartAntiBanCircuitBreaker) return;
        RexDirectAndMapHooks.pauseUnsendQueueOnRateLimit(reason != null ? reason : "Network Rate-Limit");
    }

    // ── Native Mass Unsend & Single Unsend Execution ────────────────────────

    public static void startNativeMassUnsend(Context ctx, Object threadKey,
                                             String threadId, String threadTitle,
                                             UnsendScope scope) {
        if (sQueueRunning.get()) {
            toast(ctx, "⏳ Mass Unsend is already running (" + sPendingCount.get() + " left). Tap Stop first.");
            return;
        }

        Activity act = resolveBestActivity(ctx);
        ensureUserSessionAndStore(act);

        Object resolvedKey = threadKey != null ? threadKey : resolveThreadKey(threadId);
        if (resolvedKey == null && act != null) {
            resolvedKey = scanActivityForDirectThreadKey(act);
            if (resolvedKey != null) registerActiveThread(resolvedKey, threadId);
        }
        String resolvedId = (threadId != null && !threadId.isEmpty()) ? threadId
                : (resolvedKey != null ? extractThreadId(resolvedKey) : getCurrentThreadId());

        List<NativeMessage> allMessages = collectLiveMessages(act, resolvedKey, resolvedId);
        if (allMessages.isEmpty()) {
            toast(ctx, "ℹ️ No loaded messages found in this chat yet. Open the chat thread and scroll slightly, then tap ⚡ again.");
            return;
        }

        List<NativeMessage> ownTargets = filterOwnMessagesForScope(allMessages, scope);
        if (ownTargets.isEmpty()) {
            if (sCurrentUserId == null) {
                toast(ctx, "⚠️ Found " + allMessages.size() + " messages, but active account ID is still initializing. Re-open the chat and tap ⚡ again.");
            } else {
                toast(ctx, "ℹ️ Found " + allMessages.size() + " messages in this chat, but 0 sent by you match this filter.");
            }
            return;
        }

        if (isNativeUnsendReady()) {
            launchNativeUnsendQueue(ctx, resolvedKey, resolvedId, threadTitle, ownTargets);
        } else {
            sPendingArmedJob = new PendingArmedJob(resolvedId, resolvedKey, threadTitle, ownTargets);
            final int count = ownTargets.size();
            getMainHandler().post(() -> {
                try {
                    new AlertDialog.Builder(ctx)
                            .setTitle("⚡ Ready to Mass Unsend (" + count + " msgs)")
                            .setMessage("Found " + count + " of your messages in this chat.\n\n"
                                    + "Long-press ANY 1 of your messages in this chat and tap 'Unsend' once.\n\n"
                                    + "InstaEclipse will lock onto Instagram's native unsend action and automatically unsend the remaining "
                                    + Math.max(0, count - 1) + " message(s) safely!")
                            .setPositiveButton("Got It", null)
                            .setNegativeButton("Cancel", (d, w) -> sPendingArmedJob = null)
                            .show();
                } catch (Throwable t) {
                    toast(ctx, "⚡ Found " + count + " msgs — Unsend 1 message manually to auto-unsend the rest!");
                }
            });
        }
    }

    private static void maybeAutoLaunchArmedQueue(String alreadyUnsentItemId) {
        PendingArmedJob job = sPendingArmedJob;
        if (job == null) return;
        if ((System.currentTimeMillis() - job.armedAtMs) > 180_000L) {
            sPendingArmedJob = null;
            return;
        }
        sPendingArmedJob = null;

        List<NativeMessage> remaining = new ArrayList<>();
        for (NativeMessage m : job.targets) {
            if (alreadyUnsentItemId != null && alreadyUnsentItemId.equals(m.itemId)) continue;
            remaining.add(m);
        }
        Context ctx = AndroidAppHelper.currentApplication();
        if (remaining.isEmpty()) {
            toast(ctx, "✅ Mass Unsend completed!");
            return;
        }
        toast(ctx, "⚡ Locked onto IG unsend! Unsending remaining " + remaining.size() + " message(s)…");
        launchNativeUnsendQueue(ctx, job.threadKey, job.threadId, job.threadTitle, remaining);
    }

    private static void launchNativeUnsendQueue(Context ctx, Object threadKey, String threadId,
                                                String threadTitle, List<NativeMessage> targets) {
        if (!sQueueRunning.compareAndSet(false, true)) {
            toast(ctx, "⏳ Mass Unsend queue is already running.");
            return;
        }
        sCancelRequested.set(false);
        final int total = targets.size();
        sPendingCount.set(total);
        toast(ctx, "🧹 Mass Unsend started: " + total + " message(s) in "
                + (threadTitle != null ? threadTitle : "chat") + "…");

        QUEUE_EXECUTOR.execute(() -> {
            int okCount = 0;
            int failCount = 0;
            try {
                for (int i = 0; i < total; i++) {
                    if (sCancelRequested.get()) {
                        toast(ctx, "🛑 Stopped Mass Unsend (" + okCount + "/" + total + " unsent).");
                        return;
                    }
                    final NativeMessage msg = targets.get(i);
                    boolean ok = invokeNativeUnsendBlocking(threadKey, threadId, msg);
                    sPendingCount.set(Math.max(0, total - (i + 1)));
                    if (ok) okCount++;
                    else failCount++;

                    if (okCount > 0 && okCount % 5 == 0 && i < total - 1) {
                        toast(ctx, "🧹 Unsending: " + okCount + "/" + total + "…");
                    }

                    if (i < total - 1 && !sCancelRequested.get()) {
                        long delayMs = 850L + JITTER.nextInt(800);
                        if ((i + 1) % 25 == 0) {
                            delayMs += 6_000L;
                            toast(ctx, "🛡️ Cooldown pause (6s) • " + okCount + "/" + total + " done");
                        }
                        try {
                            Thread.sleep(delayMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                String done = failCount == 0
                        ? "✅ Mass Unsend complete: " + okCount + "/" + total + " unsent!"
                        : "✅ Mass Unsend finished: " + okCount + " unsent, " + failCount + " skipped.";
                toast(ctx, done);
                ModuleLog.line("(Rex | NativeDirect): " + done + " thread=" + threadId);
            } finally {
                sQueueRunning.set(false);
                sPendingCount.set(0);
            }
        });
    }

    public static boolean unsendSingleNativeSync(String threadId, String itemId) {
        if (itemId == null || itemId.isEmpty() || !isNativeUnsendReady()) return false;
        Object key = resolveThreadKey(threadId);
        NativeMessage target = null;
        for (NativeMessage nm : collectLiveMessages(resolveBestActivity(null), key, threadId)) {
            if (itemId.equals(nm.itemId)) {
                target = nm;
                break;
            }
        }
        if (target == null) {
            target = new NativeMessage(itemId, null, sCurrentUserId, true, System.currentTimeMillis(), "", null);
        }
        return invokeNativeUnsendBlocking(key, threadId, target);
    }

    private static boolean invokeNativeUnsendBlocking(Object threadKey, String threadId, NativeMessage msg) {
        if (msg == null || msg.itemId == null || msg.itemId.isEmpty()) return false;
        KeepUnsentMessagesHook.allowSelfUnsend(msg.itemId);

        final AtomicBoolean result = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);

        getMainHandler().post(() -> {
            sInReplayCall.set(true);
            try {
                boolean ok = dispatchVerifiedUnsendMutation(threadKey, threadId, msg);
                if (!ok) {
                    CapturedMethodInvoker captured = sCapturedUnsender;
                    if (captured != null) {
                        ok = invokeCapturedInvoker(captured, threadKey, threadId, msg);
                    }
                }
                if (!ok && sDirectAutoUnsendMethod != null) {
                    ok = invokeDirectAutoMethod(sDirectAutoUnsendMethod, sDirectAutoUnsendReceiver, threadKey, threadId, msg);
                }
                result.set(ok);
            } catch (Throwable t) {
                ModuleLog.line("(Rex | NativeDirect): ⚠️ native unsend call failed: " + t.getMessage());
                result.set(false);
            } finally {
                sInReplayCall.set(false);
                latch.countDown();
            }
        });

        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return result.get();
    }

    /**
     * Zero-Tap Native Unsend Pipeline (Verified against IG v457.0.0.55.73 bytecode):
     *   Primary (when SendQueue LX/0064;.A0I & rawMessage LX/03db; are available):
     *     Instantiates LX/0JGg;(rawMsg, dtk) and dispatches via LX/0064;.A0I(envelope, dtk),
     *     which internally runs X.0Xdf.call() for BOTH standard HTTP & Armadillo/E2EE chats.
     *   Fallback (cold-start direct MutationManager path):
     *     1. Instantiates LX/0JFd; (0-arg ctor initializes LX/0BJC; envelope)
     *     2. Populates A00 = DirectThreadKey, A01 = LX/03eh; (A0W contentType), A02 = clientContext, A03 = itemId
     *     3. Dispatches to DirectMutationManager (LX/05ja;.A0H(LX/0BJC;))
     *     4. Removes locally via DirectThreadStoreImpl.H20(DirectThreadKey, itemId, clientContext)
     */
    private static boolean dispatchVerifiedUnsendMutation(Object threadKey, String threadId, NativeMessage msg) {
        if (msg == null || msg.itemId == null) return false;
        try {
            ensureUserSessionAndStore(resolveBestActivity(null));
            Object resolvedKey = threadKey != null ? threadKey : resolveThreadKey(threadId);
            if (resolvedKey == null && msg.rawMessage != null && sMsgThreadKeyField != null) {
                try {
                    Object rawKey = sMsgThreadKeyField.get(msg.rawMessage);
                    if (rawKey != null) {
                        if (DTK_CLASS.equals(rawKey.getClass().getName())) {
                            resolvedKey = rawKey;
                        } else {
                            String extractedTid = extractThreadId(rawKey);
                            if (extractedTid != null) resolvedKey = constructDirectThreadKey(extractedTid);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            if (resolvedKey == null && threadId != null && !threadId.isEmpty()) {
                resolvedKey = constructDirectThreadKey(threadId);
            }
            if (resolvedKey == null) return false;

            String clientCtx = (msg.clientContext != null && !msg.clientContext.isEmpty())
                    ? msg.clientContext : msg.itemId;

            // Path A: Official IG 457 Unified Queue (LX/0064;.A0I(LX/0JGg(LX/03db, DirectThreadKey), DirectThreadKey))
            if (sSendQueueUnsendMethod != null && sUnsendEnvelopeClass != null
                    && msg.rawMessage != null && sDirectMessageClass != null
                    && sDirectMessageClass.isInstance(msg.rawMessage)) {
                Object queueSvc = resolveSendQueueService();
                if (queueSvc != null) {
                    try {
                        Constructor<?> envCtor = sUnsendEnvelopeClass.getDeclaredConstructor(sDirectMessageClass, resolvedKey.getClass());
                        envCtor.setAccessible(true);
                        Object envelope = envCtor.newInstance(msg.rawMessage, resolvedKey);
                        sSendQueueUnsendMethod.invoke(queueSvc, envelope, resolvedKey);
                        if (sDirectThreadStore != null && sStoreRemoveMessageMethod != null) {
                            try {
                                sStoreRemoveMessageMethod.invoke(sDirectThreadStore, resolvedKey, msg.itemId, clientCtx);
                            } catch (Throwable ignored) {}
                        }
                        return true;
                    } catch (Throwable qErr) {
                        ModuleLog.line("(Rex | NativeDirect): ℹ️ queue unsend fallback: " + qErr.getMessage());
                    }
                }
            }

            // Path B: Direct UnsendMutation (LX/0JFd;) -> MutationManager.dispatch (LX/05ja;.A0H)
            if (sUnsendMutationClass == null || sMutationDispatchMethod == null) {
                return false;
            }
            Object mgr = resolveDirectMutationManager();
            if (mgr == null) return false;

            Constructor<?> ctor = sUnsendMutationClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object mutation = ctor.newInstance();

            Object contentType = null;
            if (msg.rawMessage != null && sMsgContentTypeField != null) {
                try { contentType = sMsgContentTypeField.get(msg.rawMessage); } catch (Throwable ignored) {}
            }
            if (contentType == null && msg.rawMessage != null && sMsgGetDmiMethod != null) {
                try {
                    Object dmi = sMsgGetDmiMethod.invoke(msg.rawMessage);
                    if (dmi != null) {
                        for (Field df : dmi.getClass().getDeclaredFields()) {
                            if (!Modifier.isStatic(df.getModifiers()) && df.getType().isEnum()) {
                                df.setAccessible(true);
                                contentType = df.get(dmi);
                                if (contentType != null) break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }

            int strSlot = 0;
            for (Field f : sUnsendMutationClass.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                String fn = f.getName();
                Class<?> ft = f.getType();
                if (DTK_CLASS.equals(ft.getName())) {
                    f.set(mutation, resolvedKey);
                } else if (ft.isEnum()) {
                    if (contentType != null && ft.isInstance(contentType)) {
                        f.set(mutation, contentType);
                    } else {
                        Object[] consts = ft.getEnumConstants();
                        if (consts != null && consts.length > 0) f.set(mutation, consts[0]);
                    }
                } else if (ft == String.class) {
                    // Verified in LX/0Xdf.call: A03 is itemId, A02 is clientContext
                    if ("A03".equals(fn)) {
                        f.set(mutation, msg.itemId);
                    } else if ("A02".equals(fn)) {
                        f.set(mutation, clientCtx);
                    } else {
                        f.set(mutation, strSlot == 0 ? clientCtx : msg.itemId);
                    }
                    strSlot++;
                }
            }

            sMutationDispatchMethod.setAccessible(true);
            sMutationDispatchMethod.invoke(mgr, mutation);

            if (sDirectThreadStore != null && sStoreRemoveMessageMethod != null) {
                try {
                    sStoreRemoveMessageMethod.invoke(sDirectThreadStore, resolvedKey, msg.itemId, clientCtx);
                } catch (Throwable ignored) {}
            }

            return true;
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ Zero-Tap unsend error: " + t.getMessage());
            return false;
        }
    }

    private static Object resolveSendQueueService() {
        if (sSendQueueServiceInstance != null) return sSendQueueServiceInstance;
        if (sSendQueueUnsendMethod == null || sUserSession == null) return null;
        try {
            Object found = scanObjectGraphForType(sUserSession, sSendQueueUnsendMethod.getDeclaringClass().getName(), 3);
            if (found != null) {
                sSendQueueServiceInstance = found;
                return found;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object resolveDirectMutationManager() {
        if (sMutationManagerInstance != null) return sMutationManagerInstance;
        if (sMutationDispatchMethod == null || sUserSession == null) return null;
        Class<?> mgrCls = sMutationDispatchMethod.getDeclaringClass();
        try {
            // 1. Direct static factory on LX/05hy; taking UserSession
            for (Method m : mgrCls.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1) continue;
                if (USER_SESSION_CLASS.equals(m.getParameterTypes()[0].getName())
                        && mgrCls.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    Object inst = m.invoke(null, sUserSession);
                    if (inst != null) {
                        sMutationManagerInstance = inst;
                        return inst;
                    }
                }
            }
            // 2. Companion field on LX/05hy; (A0U of type LX/05iA;) -> A01(UserSession) -> LX/05hy;
            for (Field sf : mgrCls.getDeclaredFields()) {
                if (!Modifier.isStatic(sf.getModifiers()) || sf.getType().isPrimitive()) continue;
                sf.setAccessible(true);
                Object companion = sf.get(null);
                if (companion == null || !isIgClassName(companion.getClass().getName())) continue;
                for (Method cm : companion.getClass().getDeclaredMethods()) {
                    if (cm.getParameterCount() == 1
                            && USER_SESSION_CLASS.equals(cm.getParameterTypes()[0].getName())
                            && mgrCls.isAssignableFrom(cm.getReturnType())) {
                        cm.setAccessible(true);
                        Object inst = cm.invoke(companion, sUserSession);
                        if (inst != null) {
                            sMutationManagerInstance = inst;
                            return inst;
                        }
                    }
                }
            }
            // 3. Scan UserSession's scoped service map
            Object found = scanObjectGraphForType(sUserSession, mgrCls.getName(), 3);
            if (found != null) {
                sMutationManagerInstance = found;
                return found;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object constructDirectThreadKey(String threadId) {
        if (threadId == null || threadId.isEmpty() || sUserSession == null) return null;
        try {
            Class<?> dtkCls = XposedHelpers.findClassIfExists(DTK_CLASS, sUserSession.getClass().getClassLoader());
            if (dtkCls == null) return null;
            for (Constructor<?> c : dtkCls.getDeclaredConstructors()) {
                Class<?>[] pts = c.getParameterTypes();
                if (pts.length == 2 && pts[0] == String.class && Collection.class.isAssignableFrom(pts[1])) {
                    c.setAccessible(true);
                    Object dtk = c.newInstance(threadId, null);
                    sThreadKeyById.put(threadId, dtk);
                    return dtk;
                }
            }
            Object dtk = allocateInstance(dtkCls);
            if (dtk != null) {
                for (Field f : dtkCls.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                        f.setAccessible(true);
                        if ("A00".equals(f.getName())) {
                            f.set(dtk, threadId);
                            break;
                        }
                    }
                }
                sThreadKeyById.put(threadId, dtk);
                return dtk;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static boolean invokeCapturedInvoker(CapturedMethodInvoker cap, Object threadKey,
                                                 String threadId, NativeMessage msg) {
        try {
            Object[] nextArgs = cap.templateArgs.clone();
            if (cap.mutationArgIndex >= 0 && cap.mutationArgIndex < nextArgs.length) {
                Object clonedMutation = cloneAndRetargetMutation(
                        nextArgs[cap.mutationArgIndex], cap.templateItemId, cap.templateThreadId,
                        threadKey, threadId, msg);
                if (clonedMutation == null) return false;
                nextArgs[cap.mutationArgIndex] = clonedMutation;
            } else {
                for (int i = 0; i < nextArgs.length; i++) {
                    Object a = nextArgs[i];
                    if (a == null) continue;
                    String cn = a.getClass().getName();
                    if (DTK_CLASS.equals(cn) && threadKey != null) {
                        nextArgs[i] = threadKey;
                    } else if (USER_SESSION_CLASS.equals(cn) && sUserSession != null) {
                        nextArgs[i] = sUserSession;
                    } else if (DMI_CLASS.equals(cn)) {
                        Object newDmi = cloneDirectMessageIdentifier(a, msg.itemId, msg.clientContext);
                        if (newDmi != null) nextArgs[i] = newDmi;
                    } else if (a instanceof String s) {
                        if (cap.templateItemId != null && cap.templateItemId.equals(s)) {
                            nextArgs[i] = msg.itemId;
                        } else if (cap.templateClientContext != null && cap.templateClientContext.equals(s)
                                && msg.clientContext != null) {
                            nextArgs[i] = msg.clientContext;
                        } else if (cap.templateThreadId != null && cap.templateThreadId.equals(s)
                                && threadId != null) {
                            nextArgs[i] = threadId;
                        }
                    } else if (msg.rawMessage != null && a.getClass().isInstance(msg.rawMessage)) {
                        nextArgs[i] = msg.rawMessage;
                    }
                }
            }
            cap.method.setAccessible(true);
            cap.method.invoke(cap.receiver, nextArgs);
            return true;
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ replay invoke error: " + t.getMessage());
            return false;
        }
    }

    private static Object cloneDirectMessageIdentifier(Object templateDmi, String newItemId, String newClientCtx) {
        if (templateDmi == null || newItemId == null) return null;
        try {
            Object copy = allocateInstance(templateDmi.getClass());
            if (copy == null) return null;
            int strIndex = 0;
            for (Class<?> c = templateDmi.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(templateDmi);
                    if (f.getType() == String.class) {
                        String fn = f.getName();
                        // Verified in IG 457/458 DirectMessageIdentifier: A02 is itemId, A00 is clientContext
                        if ("A02".equals(fn)) {
                            f.set(copy, newItemId);
                        } else if ("A00".equals(fn)) {
                            f.set(copy, newClientCtx != null ? newClientCtx : newItemId);
                        } else {
                            if (strIndex == 0) f.set(copy, newClientCtx != null ? newClientCtx : newItemId);
                            else if (strIndex == 1) f.set(copy, newItemId);
                            else f.set(copy, v);
                        }
                        strIndex++;
                    } else {
                        f.set(copy, v);
                    }
                }
            }
            return copy;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean invokeDirectAutoMethod(Method m, Object receiver, Object threadKey,
                                                  String threadId, NativeMessage msg) {
        try {
            Class<?>[] pts = m.getParameterTypes();
            Object[] args = new Object[pts.length];
            int stringIdx = 0;
            for (int i = 0; i < pts.length; i++) {
                Class<?> pt = pts[i];
                String n = pt.getName();
                if (USER_SESSION_CLASS.equals(n)) {
                    if (sUserSession == null) return false;
                    args[i] = sUserSession;
                } else if (DTK_CLASS.equals(n)) {
                    if (threadKey == null) return false;
                    args[i] = threadKey;
                } else if (pt == String.class) {
                    boolean hasDtkParam = false;
                    for (Class<?> x : pts) if (DTK_CLASS.equals(x.getName())) hasDtkParam = true;
                    if (!hasDtkParam && stringIdx == 0) {
                        args[i] = threadId;
                    } else if ((!hasDtkParam && stringIdx == 1) || (hasDtkParam && stringIdx == 0)) {
                        args[i] = msg.itemId;
                    } else {
                        args[i] = msg.clientContext != null ? msg.clientContext : msg.itemId;
                    }
                    stringIdx++;
                } else if (pt == boolean.class || pt == Boolean.class) {
                    args[i] = false;
                } else if (pt == int.class || pt == Integer.class) {
                    args[i] = 0;
                } else {
                    args[i] = null;
                }
            }
            m.setAccessible(true);
            m.invoke(Modifier.isStatic(m.getModifiers()) ? null : receiver, args);
            return true;
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ auto-invoke error: " + t.getMessage());
            return false;
        }
    }

    private static Object cloneAndRetargetMutation(Object template, String oldItemId, String oldThreadId,
                                                   Object newThreadKey, String newThreadId, NativeMessage msg) {
        if (template == null) return null;
        try {
            Object copy = allocateInstance(template.getClass());
            if (copy == null) return null;
            String freshUuid = UUID.randomUUID().toString();

            for (Class<?> c = template.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(template);
                    if (v != null && DTK_CLASS.equals(v.getClass().getName()) && newThreadKey != null) {
                        f.set(copy, newThreadKey);
                    } else if (v != null && DMI_CLASS.equals(v.getClass().getName())) {
                        Object dmi = cloneDirectMessageIdentifier(v, msg.itemId, msg.clientContext);
                        f.set(copy, dmi != null ? dmi : v);
                    } else if (v instanceof String s) {
                        if (oldItemId != null && oldItemId.equals(s)) {
                            f.set(copy, msg.itemId);
                        } else if (oldThreadId != null && oldThreadId.equals(s) && newThreadId != null) {
                            f.set(copy, newThreadId);
                        } else if (s.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                            f.set(copy, freshUuid);
                        } else {
                            f.set(copy, s);
                        }
                    } else if (v instanceof List<?> srcList && oldItemId != null && srcList.contains(oldItemId)) {
                        List<Object> replaced = new ArrayList<>(srcList.size());
                        for (Object el : srcList) {
                            replaced.add(oldItemId.equals(el) ? msg.itemId : el);
                        }
                        f.set(copy, replaced);
                    } else {
                        f.set(copy, v);
                    }
                }
            }
            return copy;
        } catch (Throwable t) {
            ModuleLog.line("(Rex | NativeDirect): ⚠️ mutation clone failed: " + t.getMessage());
            return null;
        }
    }

    private static Object allocateInstance(Class<?> cls) {
        try {
            Constructor<?> ctor = cls.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Throwable ignored) {}
        try {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field f = unsafeCls.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object unsafe = f.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
            return alloc.invoke(unsafe, cls);
        } catch (Throwable ignored) {}
        return null;
    }

    // ── Multi-Source In-Memory Chat Reader & Exporter (F01–F03, F12) ────────

    public static JSONArray exportNativeThreadMessagesJson(Object threadKey, String threadId) {
        return exportNativeThreadMessagesJson(resolveBestActivity(null), threadKey, threadId);
    }

    public static JSONArray exportNativeThreadMessagesJson(Activity activity, Object threadKey, String threadId) {
        JSONArray arr = new JSONArray();
        List<NativeMessage> msgs = collectLiveMessages(activity, threadKey, threadId);
        for (NativeMessage m : msgs) {
            try {
                JSONObject o = new JSONObject();
                o.put("item_id", m.itemId != null ? m.itemId : "");
                o.put("sender_id", m.senderId != null ? m.senderId : "");
                o.put("is_own", m.isOwn);
                o.put("timestamp_ms", m.timestampMs);
                if (m.text != null && !m.text.isEmpty()) o.put("text", m.text);
                arr.put(o);
            } catch (Throwable ignored) {}
        }
        return arr;
    }

    public static List<NativeMessage> collectLiveMessages(Object threadKey, String threadId) {
        return collectLiveMessages(resolveBestActivity(null), threadKey, threadId);
    }

    public static List<NativeMessage> collectLiveMessages(Activity activity, Object threadKey, String threadId) {
        Activity act = activity != null ? activity : resolveBestActivity(null);
        ensureUserSessionAndStore(act);

        Map<String, NativeMessage> byId = new LinkedHashMap<>();
        Object effKey = threadKey != null ? threadKey : resolveThreadKey(threadId);
        if (effKey == null && act != null) {
            effKey = scanActivityForDirectThreadKey(act);
            if (effKey != null) registerActiveThread(effKey, threadId);
        }
        String tid = (threadId != null && !threadId.isEmpty()) ? threadId
                : (effKey != null ? extractThreadId(effKey) : getCurrentThreadId());

        // Source 1: Direct live List<DirectMessage> captured from reconcile
        if (tid != null) {
            List<Object> live = sLiveListByThreadId.get(tid);
            if (live != null) {
                harvestMessageList(live, byId);
            }
        }

        // Source 2: Direct ThreadEntry captured from reconcile or DirectThreadStoreImpl
        if (tid != null) {
            Object entry = sThreadEntryById.get(tid);
            if (entry != null) {
                harvestMessagesFromObject(entry, 0, Collections.newSetFromMap(new IdentityHashMap<>()), byId);
            }
        }

        // Source 3: Direct query & deep cache scan inside IG's DirectThreadStoreImpl singleton
        if (sDirectThreadStore != null) {
            harvestFromDirectThreadStore(sDirectThreadStore, effKey, tid, byId);
        }

        // Source 4: Live UI RecyclerView (message_list) + active Fragment/ViewModel harvester
        if (act != null) {
            harvestFromLiveActivityUi(act, byId);
        }

        // Source 5: Passive per-thread message cache captured during sync/reconcile
        if (tid != null) {
            Map<String, NativeMessage> cached = sCapturedMsgsByThreadId.get(tid);
            if (cached != null) {
                synchronized (cached) {
                    for (NativeMessage nm : cached.values()) {
                        mergeNativeMessage(byId, nm);
                    }
                }
            }
        }

        // Fallback if tid missed but current reconciled thread has messages
        if (byId.isEmpty() && sCurrentThreadId != null && !sCurrentThreadId.equals(tid)) {
            List<Object> curLive = sLiveListByThreadId.get(sCurrentThreadId);
            if (curLive != null) harvestMessageList(curLive, byId);
        }

        List<NativeMessage> out = new ArrayList<>(byId.values());
        out.sort(Comparator.comparingLong((NativeMessage m) -> m.timestampMs).reversed());
        return out;
    }

    private static List<NativeMessage> filterOwnMessagesForScope(List<NativeMessage> all, UnsendScope scope) {
        long nowMs = System.currentTimeMillis();
        long cutoffMs = 0L;
        if (scope == UnsendScope.LAST_1H) cutoffMs = nowMs - 3_600_000L;
        else if (scope == UnsendScope.LAST_24H) cutoffMs = nowMs - 86_400_000L;

        List<NativeMessage> out = new ArrayList<>();
        for (NativeMessage m : all) {
            if (!m.isOwn || m.itemId == null || m.itemId.isEmpty()) continue;
            if (cutoffMs > 0L && m.timestampMs > 0L && m.timestampMs < cutoffMs) continue;
            out.add(m);
            if (scope == UnsendScope.LAST_20 && out.size() >= 20) break;
        }
        return out;
    }

    private static void harvestFromDirectThreadStore(Object store, Object threadKey, String tid,
                                                     Map<String, NativeMessage> out) {
        if (store == null) return;

        // 3a. If threadKey is null but we have tid, resolve DirectThreadKey via store's (String) -> ThreadSummary lookup (A0Z / Dp9)
        if (threadKey == null && tid != null && !tid.isEmpty()) {
            threadKey = lookupThreadKeyFromStoreById(store, tid);
        }

        if (threadKey != null) {
            try {
                for (Method m : store.getClass().getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers())) continue;
                    Class<?>[] pts = m.getParameterTypes();
                    if (pts.length == 0 || !DTK_CLASS.equals(pts[0].getName())) continue;
                    Class<?> rt = m.getReturnType();

                    // Verified IG 457/458 2-arg message list getters: BD9(DirectThreadKey, boolean) & DEF(DirectThreadKey, boolean) -> List
                    if (pts.length == 2 && pts[1] == boolean.class && List.class.isAssignableFrom(rt)) {
                        try {
                            m.setAccessible(true);
                            Object listFalse = m.invoke(store, threadKey, false);
                            if (listFalse instanceof List<?> lf && !lf.isEmpty()) {
                                harvestMessageList(lf, out);
                            }
                            if (out.isEmpty()) {
                                Object listTrue = m.invoke(store, threadKey, true);
                                if (listTrue instanceof List<?> lt && !lt.isEmpty()) {
                                    harvestMessageList(lt, out);
                                }
                            }
                        } catch (Throwable ignored) {}
                        continue;
                    }

                    // 1-arg getters: restrict strictly to List getters (e.g. DzQ(DirectThreadKey) -> ArrayList)
                    // or verified ThreadEntry-shaped IG classes (e.g. A0c(DirectThreadKey) -> LX/03GI;)
                    // so we NEVER accidentally invoke mutator / delete / side-effect methods on DirectThreadStoreImpl!
                    if (pts.length == 1) {
                        boolean isListRet = List.class.isAssignableFrom(rt);
                        boolean isEntryRet = !isListRet && isSafeThreadEntryReturnType(rt);
                        if (!isListRet && !isEntryRet) {
                            continue;
                        }
                        try {
                            m.setAccessible(true);
                            Object entry = m.invoke(store, threadKey);
                            if (entry != null) {
                                if (entry instanceof List<?> list) {
                                    harvestMessageList(list, out);
                                } else {
                                    if (tid != null) sThreadEntryById.put(tid, entry);
                                    harvestFromThreadEntryObject(entry, out);
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 3b. Deep scan Maps & LruCaches inside DirectThreadStoreImpl (up to depth 3)
        scanStoreMapsRecursive(store, threadKey, tid, 0,
                Collections.newSetFromMap(new IdentityHashMap<>()), out);
    }

    private static boolean isSafeThreadEntryReturnType(Class<?> rt) {
        if (rt == null || rt == void.class || rt.isPrimitive() || rt.isArray()
                || Boolean.class.equals(rt) || Number.class.isAssignableFrom(rt)
                || String.class.equals(rt) || CharSequence.class.isAssignableFrom(rt)) {
            return false;
        }
        String rn = rt.getName();
        if (!isIgClassName(rn)) return false;
        if (rn.contains("Flow") || rn.contains("Job") || rn.contains("Observable")
                || rn.contains("Future") || rn.contains("Unit") || rn.contains("Mutation")
                || rn.contains("Event") || rn.contains("Action")) {
            return false;
        }
        // Fast path: matches an already-captured ThreadEntry runtime class
        for (Object known : sThreadEntryById.values()) {
            if (known != null && rt.isAssignableFrom(known.getClass())) {
                return true;
            }
        }
        // Structural verification: ThreadEntry exposes a (boolean)->List or ()->List method or holds a List field
        try {
            for (Method em : rt.getDeclaredMethods()) {
                if (Modifier.isStatic(em.getModifiers())) continue;
                Class<?>[] epts = em.getParameterTypes();
                if (List.class.isAssignableFrom(em.getReturnType())
                        && (epts.length == 0 || (epts.length == 1 && epts[0] == boolean.class))) {
                    return true;
                }
            }
            for (Field ef : rt.getDeclaredFields()) {
                if (!Modifier.isStatic(ef.getModifiers()) && List.class.isAssignableFrom(ef.getType())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Harvests messages from an IG ThreadEntry (LX/03GI;) both by calling its verified
     * A0N(boolean) -> ArrayList getter and by walking its internal List/Collection fields.
     */
    private static void harvestFromThreadEntryObject(Object entry, Map<String, NativeMessage> out) {
        if (entry == null) return;
        try {
            for (Method em : entry.getClass().getDeclaredMethods()) {
                if (Modifier.isStatic(em.getModifiers())) continue;
                Class<?>[] pts = em.getParameterTypes();
                if (pts.length == 1 && pts[0] == boolean.class && List.class.isAssignableFrom(em.getReturnType())) {
                    try {
                        em.setAccessible(true);
                        Object res = em.invoke(entry, false);
                        if (res instanceof List<?> list && !list.isEmpty()) {
                            harvestMessageList(list, out);
                        }
                    } catch (Throwable ignored) {}
                } else if (pts.length == 0 && List.class.isAssignableFrom(em.getReturnType())) {
                    try {
                        em.setAccessible(true);
                        Object res = em.invoke(entry);
                        if (res instanceof List<?> list && !list.isEmpty()) {
                            harvestMessageList(list, out);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        harvestMessagesFromObject(entry, 0, Collections.newSetFromMap(new IdentityHashMap<>()), out);
    }

    private static Object lookupThreadKeyFromStoreById(Object store, String threadId) {
        if (store == null || threadId == null || threadId.isEmpty()) return null;
        try {
            for (Method m : store.getClass().getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1) continue;
                if (m.getParameterTypes()[0] != String.class) continue;
                Class<?> rt = m.getReturnType();
                if (rt == void.class || rt.isPrimitive() || rt == String.class
                        || Boolean.class.equals(rt) || rt == Object.class) continue;
                String rtName = rt.getName();
                if (rtName.contains("Flow") || rtName.contains("Future") || rtName.contains("Job")
                        || rtName.contains("Observable") || rtName.contains("Session")
                        || rtName.contains("Auth") || rtName.contains("Intent")) continue;
                try {
                    m.setAccessible(true);
                    Object summary = m.invoke(store, threadId);
                    if (summary != null) {
                        Object dtk = findDirectThreadKeyInEntry(summary);
                        if (dtk != null) {
                            sThreadKeyById.put(threadId, dtk);
                            return dtk;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void scanStoreMapsRecursive(Object obj, Object threadKey, String tid, int depth,
                                               Set<Object> seen, Map<String, NativeMessage> out) {
        if (obj == null || depth > 3 || !seen.add(obj)) return;
        String cn = obj.getClass().getName();
        if (!isWalkableClass(cn)) return;

        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(obj); } catch (Throwable e) { continue; }
                if (v == null) continue;

                if (v instanceof Map<?, ?> map && !map.isEmpty()) {
                    matchAndHarvestMap(map, threadKey, tid, out);
                } else if (v instanceof LruCache<?, ?> lru) {
                    try {
                        Map<?, ?> snap = lru.snapshot();
                        if (snap != null && !snap.isEmpty()) matchAndHarvestMap(snap, threadKey, tid, out);
                    } catch (Throwable ignored) {}
                } else if (v.getClass().getName().endsWith("LruCache")) {
                    try {
                        Method snapM = v.getClass().getMethod("snapshot");
                        Object snap = snapM.invoke(v);
                        if (snap instanceof Map<?, ?> m && !m.isEmpty()) matchAndHarvestMap(m, threadKey, tid, out);
                    } catch (Throwable ignored) {}
                } else if (depth < 2 && isWalkableClass(v.getClass().getName())) {
                    scanStoreMapsRecursive(v, threadKey, tid, depth + 1, seen, out);
                }
            }
        }
    }

    private static void matchAndHarvestMap(Map<?, ?> map, Object threadKey, String tid,
                                            Map<String, NativeMessage> out) {
        Object matchedEntry = null;
        if (threadKey != null) {
            try { matchedEntry = map.get(threadKey); } catch (Throwable ignored) {}
        }
        if (matchedEntry == null && tid != null) {
            try { matchedEntry = map.get(tid); } catch (Throwable ignored) {}
        }
        if (matchedEntry == null && tid != null) {
            int scanned = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (scanned++ > 300) break;
                Object k = e.getKey();
                if (k == null) continue;
                if (tid.equals(k) || tid.equals(extractThreadId(k))) {
                    matchedEntry = e.getValue();
                    break;
                }
            }
        }
        if (matchedEntry != null) {
            if (tid != null) sThreadEntryById.put(tid, matchedEntry);
            harvestFromThreadEntryObject(matchedEntry, out);
        }
    }

    private static void harvestMessagesFromObject(Object obj, int depth, Set<Object> seen,
                                                  Map<String, NativeMessage> out) {
        if (obj == null || depth > 3 || !seen.add(obj)) return;
        Object unwrapped = unwrapReactiveOrLazy(obj);
        if (unwrapped != null && unwrapped != obj) {
            harvestMessagesFromObject(unwrapped, depth, seen, out);
        }
        if (obj instanceof Collection<?> col) {
            if (!col.isEmpty()) harvestMessageList(new ArrayList<>(col), out);
            return;
        }
        if (obj instanceof Map<?, ?> map) {
            if (!map.isEmpty()) harvestMessageList(new ArrayList<>(map.values()), out);
            return;
        }
        String cn = obj.getClass().getName();
        if (!isWalkableClass(cn)) return;

        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(obj); } catch (Throwable e) { continue; }
                if (v == null) continue;
                Object vUnwrapped = unwrapReactiveOrLazy(v);
                Object targetVal = vUnwrapped != null ? vUnwrapped : v;

                if (targetVal instanceof Collection<?> col) {
                    if (!col.isEmpty()) harvestMessageList(new ArrayList<>(col), out);
                } else if (targetVal instanceof Map<?, ?> map) {
                    if (!map.isEmpty()) harvestMessageList(new ArrayList<>(map.values()), out);
                } else if (depth < 2 && isWalkableClass(targetVal.getClass().getName())) {
                    harvestMessagesFromObject(targetVal, depth + 1, seen, out);
                }
            }
        }
    }

    /**
     * Source 4: Harvests loaded messages straight from the open DM Activity's RecyclerView
     * (`message_list`) Adapter & active Direct Fragments/ViewModels (works even if reconcile
     * has not fired yet or store layout changed).
     */
    @SuppressLint("DiscouragedApi")
    private static void harvestFromLiveActivityUi(final Activity act, final Map<String, NativeMessage> out) {
        final Runnable task = () -> {
            try {
                // 4a. Scan R.id.message_list RecyclerView (and any RecyclerView with DirectMessageListLinearLayoutManager)
                View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                if (decor != null) {
                    int msgListId = act.getResources().getIdentifier("message_list", "id", act.getPackageName());
                    View msgListView = msgListId != 0 ? decor.findViewById(msgListId) : null;
                    if (msgListView != null) {
                        harvestFromRecyclerView(msgListView, out);
                    } else if (decor instanceof ViewGroup vg) {
                        List<View> rvs = new ArrayList<>();
                        findDirectRecyclerViews(vg, rvs);
                        for (View rv : rvs) harvestFromRecyclerView(rv, out);
                    }
                }

                // 4b. Scan active Direct Fragments & ViewModels in FragmentManager
                Set<Object> fragSeen = Collections.newSetFromMap(new IdentityHashMap<>());
                for (Object frag : collectAllFragments(act)) {
                    String fcn = frag.getClass().getName().toLowerCase(Locale.US);
                    if (fcn.contains("direct") || fcn.contains("thread") || fcn.contains("message")) {
                        harvestMessagesFromObject(frag, 0, fragSeen, out);
                    }
                }
            } catch (Throwable ignored) {}
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            CountDownLatch latch = new CountDownLatch(1);
            getMainHandler().post(() -> {
                try { task.run(); } finally { latch.countDown(); }
            });
            try { latch.await(1500, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        }
    }

    private static void findDirectRecyclerViews(ViewGroup root, List<View> out) {
        ArrayDeque<View> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        while (!q.isEmpty() && visited++ < 500) {
            View v = q.poll();
            if (v == null) continue;
            if (v.getClass().getName().contains("RecyclerView")) {
                try {
                    Method getLm = v.getClass().getMethod("getLayoutManager");
                    Object lm = getLm.invoke(v);
                    if (lm != null && lm.getClass().getName().contains("DirectMessageList")) {
                        out.add(v);
                    }
                } catch (Throwable ignored) {}
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) q.add(vg.getChildAt(i));
            }
        }
    }

    private static void harvestFromRecyclerView(View rv, Map<String, NativeMessage> out) {
        try {
            Method getAdapter = rv.getClass().getMethod("getAdapter");
            Object adapter = getAdapter.invoke(rv);
            if (adapter != null) {
                harvestMessagesFromObject(adapter, 0, Collections.newSetFromMap(new IdentityHashMap<>()), out);
                // Also try AsyncListDiffer / ListAdapter `getCurrentList()` if present
                for (Method m : adapter.getClass().getMethods()) {
                    if (m.getParameterCount() == 0 && List.class.isAssignableFrom(m.getReturnType())) {
                        try {
                            Object r = m.invoke(adapter);
                            if (r instanceof List<?> list && !list.isEmpty()) {
                                harvestMessageList(list, out);
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void harvestMessageList(List<?> list, Map<String, NativeMessage> out) {
        List<Object> copy;
        try {
            synchronized (list) {
                copy = new ArrayList<>(list);
            }
        } catch (Throwable t) {
            try {
                copy = new ArrayList<>(list);
            } catch (Throwable t2) {
                return;
            }
        }
        for (Object item : copy) {
            NativeMessage nm = parseNativeMessage(item);
            if (nm != null && nm.itemId != null) {
                mergeNativeMessage(out, nm);
            }
        }
    }

    private static void mergeNativeMessage(Map<String, NativeMessage> out, NativeMessage nm) {
        NativeMessage existing = out.get(nm.itemId);
        if (existing == null) {
            out.put(nm.itemId, nm);
        } else if (!existing.isOwn && nm.isOwn) {
            out.put(nm.itemId, nm);
        }
    }

    private static NativeMessage parseNativeMessage(Object msg) {
        if (msg == null) return null;
        String cn = msg.getClass().getName();
        if (!isIgClassName(cn)) return null;

        // If msg is a UI/RecyclerView row wrapper (e.g. LX/01EG; holding public LX/03db; A14),
        // unwrap the inner DirectMessage (LX/03db; / LX/005Y;) first!
        if (sDirectMessageClass != null && !sDirectMessageClass.isInstance(msg)) {
            try {
                for (Class<?> c = msg.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Field f : c.getDeclaredFields()) {
                        if (Modifier.isStatic(f.getModifiers())) continue;
                        if (sDirectMessageClass.isAssignableFrom(f.getType())
                                || (sBaseMessageClass != null && sBaseMessageClass.isAssignableFrom(f.getType()))) {
                            f.setAccessible(true);
                            Object inner = f.get(msg);
                            if (inner != null) {
                                msg = inner;
                                cn = msg.getClass().getName();
                                break;
                            }
                        }
                    }
                    if (sDirectMessageClass.isInstance(msg)) break;
                }
            } catch (Throwable ignored) {}
        }

        if (sCurrentUserId == null) {
            ensureUserSessionAndStore(null);
        }
        String myUid = sCurrentUserId;

        // Fast & deterministic path for verified IG 457 DirectMessage (LX/03db; / LX/005Y;)
        if ((sDirectMessageClass != null && sDirectMessageClass.isInstance(msg))
                || (sBaseMessageClass != null && sBaseMessageClass.isInstance(msg))) {
            try {
                if (sMsgContentTypeField != null) {
                    Object ct = sMsgContentTypeField.get(msg);
                    if (ct instanceof Enum<?> en) {
                        String enName = en.name();
                        if ("ACTION_LOG".equals(enName) || "PLACEHOLDER".equals(enName)) return null;
                    }
                }
                if (sMsgThreadKeyField != null) {
                    Object dtk = sMsgThreadKeyField.get(msg);
                    if (dtk != null) {
                        String tid = extractThreadId(dtk);
                        if (tid != null && !tid.isEmpty()) sThreadKeyById.put(tid, dtk);
                    }
                }

                String itemId = null;
                String clientCtx = null;
                if (sMsgGetIdMethod != null) {
                    try { itemId = (String) sMsgGetIdMethod.invoke(msg); } catch (Throwable ignored) {}
                }
                if (itemId == null && sMsgItemIdField != null) {
                    try { itemId = (String) sMsgItemIdField.get(msg); } catch (Throwable ignored) {}
                }
                if (sMsgGetClientCtxMethod != null) {
                    try { clientCtx = (String) sMsgGetClientCtxMethod.invoke(msg); } catch (Throwable ignored) {}
                }
                if (clientCtx == null && sMsgClientCtxField != null) {
                    try { clientCtx = (String) sMsgClientCtxField.get(msg); } catch (Throwable ignored) {}
                }
                if (itemId == null && sMsgGetDmiMethod != null) {
                    try {
                        Object dmi = sMsgGetDmiMethod.invoke(msg);
                        if (dmi != null) {
                            String[] ids = extractFromDirectMessageIdentifier(dmi);
                            itemId = ids[0];
                            if (clientCtx == null) clientCtx = ids[1];
                        }
                    } catch (Throwable ignored) {}
                }
                if (itemId == null || itemId.isEmpty()) return null;

                String senderId = null;
                if (sMsgSenderIdField != null) {
                    try { senderId = (String) sMsgSenderIdField.get(msg); } catch (Throwable ignored) {}
                }
                boolean isOwn = (myUid != null && myUid.equals(senderId));

                long tsMs = 0L;
                if (sMsgGetTimestampMethod != null) {
                    try {
                        Object tObj = sMsgGetTimestampMethod.invoke(msg);
                        if (tObj instanceof Long l && l > 0L) {
                            tsMs = (l > 1_000_000_000_000_000L) ? (l / 1000L) : l;
                        }
                    } catch (Throwable ignored) {}
                }
                if (tsMs <= 0L && sMsgTimestampStrField != null) {
                    try {
                        Object tsStr = sMsgTimestampStrField.get(msg);
                        if (tsStr instanceof String s && !s.isEmpty()) {
                            long l = Long.parseLong(s);
                            tsMs = (l > 1_000_000_000_000_000L) ? (l / 1000L) : l;
                        }
                    } catch (Throwable ignored) {}
                }

                String body = null;
                if (sMsgTextField != null) {
                    try { body = (String) sMsgTextField.get(msg); } catch (Throwable ignored) {}
                }
                if ((body == null || body.isEmpty()) && sMsgLegacyTextField != null) {
                    try { body = (String) sMsgLegacyTextField.get(msg); } catch (Throwable ignored) {}
                }
                if (body == null || body.isEmpty()) {
                    body = findBodyText(msg);
                }

                return new NativeMessage(itemId, clientCtx, senderId, isOwn, tsMs, body, msg);
            } catch (Throwable ignored) {}
        }

        String itemId = null;
        String clientCtx = null;
        String senderId = null;
        boolean isOwn = false;
        long tsMs = 0L;
        Long myUidLong = null;
        if (myUid != null) {
            try { myUidLong = Long.parseLong(myUid); } catch (Throwable ignored) {}
        }

        try {
            for (Class<?> c = msg.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v;
                    try { v = f.get(msg); } catch (Throwable e) { continue; }
                    if (v == null) continue;

                    String fn = f.getName();
                    if (v instanceof Enum<?> en) {
                        String enName = en.name();
                        if ("ACTION_LOG".equals(enName) || "PLACEHOLDER".equals(enName)) {
                            return null;
                        }
                    } else if (DMI_CLASS.equals(v.getClass().getName())) {
                        String[] dmiIds = extractFromDirectMessageIdentifier(v);
                        if (dmiIds[0] != null && itemId == null) itemId = dmiIds[0];
                        if (dmiIds[1] != null && clientCtx == null) clientCtx = dmiIds[1];
                    } else if (v instanceof String s && !s.isEmpty()) {
                        String fnLow = fn.toLowerCase(Locale.US);
                        if (("ACTION_LOG".equalsIgnoreCase(s) || "PLACEHOLDER".equalsIgnoreCase(s))
                                && (fnLow.contains("type") || fnLow.contains("content"))) {
                            return null;
                        }
                        if ("A0u".equals(fn) && looksLikeItemId(s)) {
                            itemId = s;
                        } else if ("A0p".equals(fn) && looksLikeItemId(s)) {
                            clientCtx = s;
                        } else if ("A1E".equals(fn) && s.matches("\\d{4,20}")) {
                            senderId = s;
                            if (myUid != null && myUid.equals(s)) isOwn = true;
                        } else if (myUid != null && myUid.equals(s)) {
                            senderId = s;
                            isOwn = true;
                        } else if (looksLikeItemId(s)) {
                            if (itemId == null) itemId = s;
                            else if (clientCtx == null && !s.equals(itemId)) clientCtx = s;
                        } else if (s.matches("\\d{5,15}") && senderId == null) {
                            senderId = s;
                        }
                    } else if (v instanceof Long l) {
                        if (myUidLong != null && myUidLong.equals(l)) {
                            senderId = myUid;
                            isOwn = true;
                        } else if (tsMs == 0L) {
                            if (l > 1_500_000_000_000_000L && l < 2_600_000_000_000_000L) {
                                tsMs = l / 1000L;
                            } else if (l > 1_500_000_000_000L && l < 2_600_000_000_000L) {
                                tsMs = l;
                            }
                        }
                    } else if (!f.getType().isPrimitive()) {
                        String vcn = v.getClass().getName();
                        if (vcn.equals(DMI_CLASS) || vcn.contains("User") || vcn.contains("DirectMessage")) {
                            if (myUid != null && !isOwn && objectContainsUserId(v, myUid, myUidLong)) {
                                senderId = myUid;
                                isOwn = true;
                            }
                            if (itemId == null) {
                                itemId = findItemIdInObject(v, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (itemId == null) {
            itemId = findItemIdInObject(msg, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
        }
        if (itemId == null) return null;

        String body = findBodyText(msg);
        return new NativeMessage(itemId, clientCtx, senderId, isOwn, tsMs, body, msg);
    }

    /**
     * Extracts [itemId, clientContext] from DirectMessageIdentifier.
     * Verified in IG v457.0.0.55.73: DirectMessageIdentifier(LX/02xK; A01, String A02_itemId, String A00_clientCtx)
     * stores itemId in A02 and clientContext in A00.
     */
    private static String[] extractFromDirectMessageIdentifier(Object dmi) {
        String[] res = new String[2];
        if (dmi == null) return res;
        try {
            String a02 = null;
            String a00 = null;
            String first = null;
            String second = null;
            for (Class<?> c = dmi.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(dmi);
                    if (v instanceof String s && !s.isEmpty()) {
                        String fn = f.getName();
                        if ("A02".equals(fn)) a02 = s;
                        else if ("A00".equals(fn)) a00 = s;
                        if (first == null) first = s;
                        else if (second == null && !s.equals(first)) second = s;
                    }
                }
            }
            if (a02 != null || a00 != null) {
                res[0] = a02 != null ? a02 : a00;
                res[1] = a00 != null ? a00 : a02;
            } else {
                res[0] = second != null ? second : first;
                res[1] = first;
            }
        } catch (Throwable ignored) {}
        return res;
    }

    private static boolean objectContainsUserId(Object obj, String myUid, Long myUidLong) {
        if (obj == null || myUid == null) return false;
        try {
            for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (v instanceof String s && myUid.equals(s)) return true;
                    if (v instanceof Long l && myUidLong != null && myUidLong.equals(l)) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // ── Structural Field & Fragment Helpers ─────────────────────────────────

    public static Object resolveThreadKey(String threadId) {
        Object strict = resolveStrictThreadKey(threadId);
        return strict != null ? strict : getCurrentDirectThreadKey();
    }

    /** Resolves or constructs the DirectThreadKey strictly for threadId without falling back to the open chat. */
    public static Object resolveStrictThreadKey(String threadId) {
        if (threadId == null || threadId.isEmpty()) return null;
        Object cached = sThreadKeyById.get(threadId);
        if (cached != null) return cached;
        if (sDirectThreadStore != null) {
            Object lookedUp = lookupThreadKeyFromStoreById(sDirectThreadStore, threadId);
            if (lookedUp != null) return lookedUp;
        }
        if (threadId.matches("\\d{6,64}")) {
            Object constructed = constructDirectThreadKey(threadId);
            if (constructed != null) return constructed;
        }
        return null;
    }

    public static String resolveBestThreadId(Activity activity, String fallback) {
        String id = scanActivityForThreadIdString(activity);
        if (id != null && !id.isEmpty()) return id;
        String nativeCur = getCurrentThreadId();
        if (nativeCur != null && !nativeCur.isEmpty()) return nativeCur;
        if (KeepUnsentMessagesHook.currentThreadId != null && !KeepUnsentMessagesHook.currentThreadId.isEmpty()) {
            return KeepUnsentMessagesHook.currentThreadId;
        }
        if (fallback != null && !fallback.isEmpty()) return fallback;
        return null;
    }

    public static List<Object> collectAllFragments(Activity activity) {
        List<Object> out = new ArrayList<>();
        if (activity == null) return out;
        try {
            Method getSfm = activity.getClass().getMethod("getSupportFragmentManager");
            Object fm = getSfm.invoke(activity);
            if (fm != null) collectFragmentsFromManager(fm, out, 0);
        } catch (Throwable ignored) {}
        return out;
    }

    private static void collectFragmentsFromManager(Object fm, List<Object> out, int depth) {
        if (fm == null || depth > 4) return;
        try {
            Method getFrags = fm.getClass().getMethod("getFragments");
            Object res = getFrags.invoke(fm);
            if (res instanceof List<?> frags) {
                for (Object f : frags) {
                    if (f == null) continue;
                    out.add(f);
                    try {
                        Method getChild = f.getClass().getMethod("getChildFragmentManager");
                        Object childFm = getChild.invoke(f);
                        if (childFm != null) collectFragmentsFromManager(childFm, out, depth + 1);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
    }

    private static final String[] THREAD_BUNDLE_KEYS = {
            "DirectFragment.DIRECT_FRAGMENT_ARGUMENT_THREAD_ID",
            "DirectThreadDetailFragment.THREAD_ID",
            "occamadillo_thread_id",
            "open_thread_id",
            "ig_thread_id",
            "arg_thread_id",
            "thread_id",
            "DIRECT_THREAD_KEY",
            "direct_thread_key"
    };

    /**
     * Resolves numeric Thread ID across DM Thread AND Chat Details screens:
     *   1. DirectThreadKey via Activity / Fragment / ViewTag / Intent graph
     *   2. Known String/Long/Parcelable Bundle keys (including LX/03gC; / MsysThreadId)
     *   3. View tags on direct_thread_header, thread_details_header, message_list
     */
    @SuppressLint("DiscouragedApi")
    public static String scanActivityForThreadIdString(Activity activity) {
        if (activity == null) return null;
        try {
            Object dtk = scanActivityForDirectThreadKey(activity);
            if (dtk != null) {
                String id = extractThreadId(dtk);
                if (id != null && !id.isEmpty()) return id;
            }
            Bundle ex = activity.getIntent() != null ? activity.getIntent().getExtras() : null;
            String fromIntent = extractThreadIdFromBundle(ex);
            if (fromIntent != null) return fromIntent;

            List<Object> frags = collectAllFragments(activity);
            for (int i = frags.size() - 1; i >= 0; i--) {
                try {
                    Method getArgs = frags.get(i).getClass().getMethod("getArguments");
                    Object args = getArgs.invoke(frags.get(i));
                    if (args instanceof Bundle b) {
                        String fromFrag = extractThreadIdFromBundle(b);
                        if (fromFrag != null) return fromFrag;
                    }
                } catch (Throwable ignored) {}
            }

            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null) {
                String[] viewIds = {"direct_thread_header", "thread_details_header", "message_list"};
                for (String vidName : viewIds) {
                    int vid = activity.getResources().getIdentifier(vidName, "id", activity.getPackageName());
                    View target = vid != 0 ? decor.findViewById(vid) : null;
                    if (target != null && target.getTag() != null) {
                        String id = extractThreadId(target.getTag());
                        if (id != null && !id.isEmpty()) return id;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractThreadIdFromBundle(Bundle b) {
        if (b == null || b.isEmpty()) return null;
        try {
            for (String key : THREAD_BUNDLE_KEYS) {
                if (!b.containsKey(key)) continue;
                String id = extractThreadIdFromBundleValue(b.get(key));
                if (id != null && !id.isEmpty()) return id;
            }
            for (String k : b.keySet()) {
                if (k == null) continue;
                String low = k.toLowerCase(Locale.US);
                if (low.contains("thread_id") || low.contains("threadkey") || low.contains("thread_key")) {
                    String id = extractThreadIdFromBundleValue(b.get(k));
                    if (id != null && !id.isEmpty()) return id;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractThreadIdFromBundleValue(Object val) {
        if (val == null) return null;
        if (val instanceof String s) {
            if (s.matches("\\d{6,64}")) return s;
            if (s.length() >= 6 && !s.contains(" ") && !s.contains("{")) return s;
            return null;
        }
        if (val instanceof Number n) {
            long l = n.longValue();
            if (l >= 100_000L) return String.valueOf(l);
            return null;
        }
        if (val instanceof Bundle nested) {
            return extractThreadIdFromBundle(nested);
        }
        return extractThreadId(val);
    }

    @SuppressLint("DiscouragedApi")
    public static Object scanActivityForDirectThreadKey(Activity activity) {
        if (activity == null) return null;
        try {
            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            int[] budget = {0};
            // 1. Activity Intent extras
            Bundle ex = activity.getIntent() != null ? activity.getIntent().getExtras() : null;
            if (ex != null) {
                for (String k : ex.keySet()) {
                    Object dtk = scanForDtk(ex.get(k), 0, seen, 3, budget);
                    if (dtk != null) return dtk;
                }
            }
            // 2. All active Fragments & child Fragments (arguments + fields + ViewModels)
            List<Object> frags = collectAllFragments(activity);
            for (int i = frags.size() - 1; i >= 0; i--) {
                if (budget[0] >= MAX_GRAPH_SCAN_NODES) break;
                Object frag = frags.get(i);
                try {
                    Method getArgs = frag.getClass().getMethod("getArguments");
                    Object args = getArgs.invoke(frag);
                    if (args instanceof Bundle b) {
                        Object dtk = scanForDtk(b, 0, seen, 3, budget);
                        if (dtk != null) return dtk;
                    }
                } catch (Throwable ignored) {}
                Object dtk = scanForDtk(frag, 0, seen, 3, budget);
                if (dtk != null) return dtk;
            }
            // 3. View tag (`direct_thread_view_layout_tag_key` or view tags)
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (decor != null) {
                int tagKeyId = activity.getResources().getIdentifier("direct_thread_view_layout_tag_key", "id", activity.getPackageName());
                if (tagKeyId != 0) {
                    Object dtk = scanViewTagsForDtk(decor, tagKeyId, seen);
                    if (dtk != null) return dtk;
                }
            }
            // 4. Bounded Activity object graph fallback (capped at depth 3 & 120 nodes)
            if (budget[0] < MAX_GRAPH_SCAN_NODES) {
                Object fromAct = scanForDtk(activity, 0, seen, 3, budget);
                if (fromAct != null) return fromAct;
            }

            // 5. Fallback: construct DirectThreadKey from numeric Bundle/ViewTag thread ID (fixes Chat Details)
            String tidFromBundle = extractThreadIdFromBundle(ex);
            if (tidFromBundle == null) {
                for (int i = frags.size() - 1; i >= 0 && tidFromBundle == null; i--) {
                    try {
                        Method getArgs = frags.get(i).getClass().getMethod("getArguments");
                        Object args = getArgs.invoke(frags.get(i));
                        if (args instanceof Bundle b) tidFromBundle = extractThreadIdFromBundle(b);
                    } catch (Throwable ignored) {}
                }
            }
            if (tidFromBundle != null && !tidFromBundle.isEmpty()) {
                return resolveThreadKey(tidFromBundle);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object scanViewTagsForDtk(View root, int tagKeyId, Set<Object> seen) {
        ArrayDeque<View> q = new ArrayDeque<>();
        q.add(root);
        int visited = 0;
        int[] budget = {0};
        while (!q.isEmpty() && visited++ < 150) {
            View v = q.poll();
            if (v == null) continue;
            Object t = v.getTag(tagKeyId);
            if (t != null) {
                Object r = scanForDtk(t, 0, seen, 2, budget);
                if (r != null) return r;
            }
            if (v instanceof ViewGroup vg) {
                for (int i = 0; i < vg.getChildCount(); i++) q.add(vg.getChildAt(i));
            }
        }
        return null;
    }

    private static Object scanForDtk(Object obj, int depth, Set<Object> seen, int maxDepth, int[] budget) {
        if (obj == null || depth > maxDepth || budget[0] >= MAX_GRAPH_SCAN_NODES || !seen.add(obj)) return null;
        budget[0]++;
        Object unwrapped = unwrapReactiveOrLazy(obj);
        if (unwrapped != null && unwrapped != obj) {
            Object r = scanForDtk(unwrapped, depth, seen, maxDepth, budget);
            if (r != null) return r;
        }
        String cn = obj.getClass().getName();
        if (cn.contains("DirectThreadKey")) return obj;
        if (!(isWalkableClass(cn) || obj instanceof Bundle)) {
            return null;
        }
        if (obj instanceof Bundle b) {
            try {
                for (String k : b.keySet()) {
                    if (budget[0] >= MAX_GRAPH_SCAN_NODES) return null;
                    Object r = scanForDtk(b.get(k), depth + 1, seen, maxDepth, budget);
                    if (r != null) return r;
                }
            } catch (Throwable ignored) {}
            return null;
        }
        try {
            for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (budget[0] >= MAX_GRAPH_SCAN_NODES) return null;
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                    f.setAccessible(true);
                    Object v;
                    try { v = f.get(obj); } catch (Throwable e) { continue; }
                    if (v == null) continue;
                    if (v.getClass().getName().contains("DirectThreadKey")) return v;
                    Object r = scanForDtk(v, depth + 1, seen, maxDepth, budget);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static String extractThreadId(Object dtk) {
        return RexThreadKeyUtils.extractThreadId(dtk);
    }

    private static Object findDirectThreadKeyInEntry(Object obj) {
        return scanForDtk(obj, 0, Collections.newSetFromMap(new IdentityHashMap<>()), 2, new int[]{0});
    }

    private static String extractThreadIdFromEntry(Object entry) {
        if (entry == null) return null;
        try {
            for (Class<?> c = entry.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(entry);
                    if (v instanceof String s && s.matches("\\d{10,64}")) return s;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> findLiveList(Object[] args) {
        if (args[0] == null) return null;
        Set<Object> fieldLists = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Field f : args[0].getClass().getDeclaredFields()) {
            if (!List.class.isAssignableFrom(f.getType())) continue;
            f.setAccessible(true);
            try {
                Object v = f.get(args[0]);
                if (v != null) fieldLists.add(v);
            } catch (Throwable ignored) {}
        }
        for (int i = 1; i < args.length; i++) {
            if (args[i] instanceof List && fieldLists.contains(args[i])) {
                return (List<Object>) args[i];
            }
        }
        return null;
    }

    private static boolean isIgClassName(String cn) {
        return cn != null && (cn.startsWith("X.") || cn.startsWith("com.instagram.")
                || cn.startsWith("instagram.") || cn.startsWith("com.meta.") || cn.startsWith("com.facebook."));
    }

    private static boolean isWalkableClass(String cn) {
        return isIgClassName(cn) || (cn != null && (cn.startsWith("androidx.lifecycle.")
                || cn.startsWith("androidx.recyclerview.")
                || cn.startsWith("kotlin.")
                || cn.startsWith("kotlinx.")
                || cn.startsWith("java.lang.ref.")));
    }

    private static boolean looksLikeItemId(String s) {
        if (s == null || s.isEmpty()) return false;
        return s.startsWith("mid.") || s.startsWith("tam_") || s.startsWith("miid_")
                || s.matches("\\d{16,42}");
    }

    private static String findItemIdInObject(Object obj, int depth, Set<Object> seen) {
        if (obj == null || depth > 2 || !seen.add(obj)) return null;
        if (DMI_CLASS.equals(obj.getClass().getName())) {
            String[] dmi = extractFromDirectMessageIdentifier(obj);
            if (dmi[0] != null) return dmi[0];
        }
        String cn = obj.getClass().getName();
        if (!isIgClassName(cn)) return null;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(obj); } catch (Throwable e) { continue; }
                if (v instanceof String s && looksLikeItemId(s)) return s;
                if (v != null && DMI_CLASS.equals(v.getClass().getName())) {
                    String[] dmi = extractFromDirectMessageIdentifier(v);
                    if (dmi[0] != null) return dmi[0];
                }
                if (v instanceof List<?> list && !list.isEmpty()) {
                    for (Object el : list) {
                        if (el instanceof String s && looksLikeItemId(s)) return s;
                    }
                }
                if (v != null && depth < 2) {
                    String r = findItemIdInObject(v, depth + 1, seen);
                    if (r != null) return r;
                }
            }
        }
        return null;
    }

    private static String findBodyText(Object msg) {
        String[] best = {null};
        scanBodyText(msg, 0, Collections.newSetFromMap(new IdentityHashMap<>()), best);
        return best[0];
    }

    private static void scanBodyText(Object obj, int depth, Set<Object> seen, String[] best) {
        if (obj == null || depth > 2 || !seen.add(obj)) return;
        String cn = obj.getClass().getName();
        if (!isIgClassName(cn)) return;
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v;
                try { v = f.get(obj); } catch (Throwable e) { continue; }
                if (v instanceof String s) {
                    if (looksLikeHumanText(s) && (best[0] == null || s.length() > best[0].length())) {
                        best[0] = s;
                    }
                } else if (v != null && depth < 2) {
                    scanBodyText(v, depth + 1, seen, best);
                }
            }
        }
    }

    private static boolean looksLikeHumanText(String s) {
        if (s == null || s.length() < 1 || s.length() > 4000) return false;
        if (s.startsWith("mid.") || s.contains("://") || s.contains("cdninstagram")) return false;
        if (s.matches("[0-9]+") || s.matches("[a-z0-9_]+")) return false;
        if (s.equals(s.toUpperCase(Locale.US)) && !s.equals(s.toLowerCase(Locale.US))) return false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) return true;
        }
        return false;
    }

    private static void toast(Context ctx, String msg) {
        Context app = ctx != null ? ctx : AndroidAppHelper.currentApplication();
        if (app == null) return;
        getMainHandler().post(() -> Toast.makeText(app, msg, Toast.LENGTH_SHORT).show());
    }
}
