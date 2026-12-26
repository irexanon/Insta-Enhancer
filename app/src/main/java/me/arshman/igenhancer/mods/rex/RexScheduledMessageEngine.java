package me.arshman.igenhancer.mods.rex;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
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

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import me.arshman.igenhancer.utils.feature.FeatureFlags;
import me.arshman.igenhancer.utils.feature.FeatureStatusTracker;
import me.arshman.igenhancer.utils.log.ModuleLog;

/**
 * Native Instagram DM Scheduled Messages Engine (Per-Chat, Selected Chats, and All Loaded Chats).
 *
 * Verified against IG v457 bytecode:
 *  - Discovers DirectSendMessageManager dynamically via DexKit anchors
 *    ("DirectSendMessageManager_retry" / "DirectSendMessageManager_cancel" / "direct_delete_message")
 *  - Resolves static factory getInstance(UserSession) -> SendManager
 *  - Resolves native sendTextMessage(DirectThreadKey, String) -> void (handles standard & E2EE)
 *  - Harvests inbox chats natively from DirectThreadStoreImpl.getSortedCopyOfThreadSummaries
 *    for Selected Chats multi-select & All Chats broadcast with anti-ban stagger pacing.
 */
public final class RexScheduledMessageEngine {

    public enum TargetMode {
        PER_CHAT("per_chat", "This Chat"),
        SELECTED_CHATS("selected", "Selected Chats"),
        ALL_CHATS("all", "All Chats");

        public final String wire;
        public final String label;

        TargetMode(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public static TargetMode fromWire(String s) {
            if (s != null) {
                for (TargetMode m : values()) {
                    if (m.wire.equalsIgnoreCase(s)) return m;
                }
            }
            return PER_CHAT;
        }
    }

    public enum JobStatus {
        PENDING, SENDING, SENT, PARTIAL, FAILED, CANCELED;

        public static JobStatus fromString(String s) {
            if (s != null) {
                try {
                    return JobStatus.valueOf(s.toUpperCase(Locale.US));
                } catch (Throwable ignored) {}
            }
            return PENDING;
        }
    }

    public static final class ThreadInfo {
        public final String threadId;
        public final String displayName;
        public final long lastSeenMs;

        public ThreadInfo(String threadId, String displayName, long lastSeenMs) {
            this.threadId = threadId;
            this.displayName = displayName;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public static final class ScheduledJob {
        public final String id;
        public final String messageText;
        public final TargetMode targetMode;
        public final List<String> threadIds;
        public final List<String> threadNames;
        public final long scheduledAtMs;
        public final long createdAtMs;
        public volatile JobStatus status;
        public volatile int sentCount;
        public volatile int totalCount;
        public volatile String lastError;

        public ScheduledJob(String id, String messageText, TargetMode targetMode,
                            List<String> threadIds, List<String> threadNames,
                            long scheduledAtMs, long createdAtMs, JobStatus status,
                            int sentCount, int totalCount, String lastError) {
            this.id = id;
            this.messageText = messageText;
            this.targetMode = targetMode;
            this.threadIds = threadIds != null ? new ArrayList<>(threadIds) : new ArrayList<>();
            this.threadNames = threadNames != null ? new ArrayList<>(threadNames) : new ArrayList<>();
            this.scheduledAtMs = scheduledAtMs;
            this.createdAtMs = createdAtMs;
            this.status = status != null ? status : JobStatus.PENDING;
            this.sentCount = sentCount;
            this.totalCount = totalCount;
            this.lastError = lastError != null ? lastError : "";
        }

        public String targetSummary() {
            if (targetMode == TargetMode.ALL_CHATS) {
                int n = Math.max(totalCount, threadIds.size());
                return n > 0 ? "All Chats (" + n + ")" : "All Loaded Chats";
            }
            if (targetMode == TargetMode.SELECTED_CHATS) {
                if (threadNames.size() == 1) return "Selected: " + threadNames.get(0);
                return "Selected (" + Math.max(threadIds.size(), threadNames.size()) + " chats)";
            }
            return !threadNames.isEmpty() ? threadNames.get(0) : "Direct Chat";
        }
    }

    private static final String DTK_CLASS = "com.instagram.model.direct.DirectThreadKey";
    private static final String USER_SESSION_CLASS = "com.instagram.common.session.UserSession";
    private static final String INBOX_ANCHOR = "DirectThreadStoreImpl.getSortedCopyOfThreadSummaries";
    private static final String[] SEND_MGR_ANCHORS = {
            "DirectSendMessageManager_retry",
            "DirectSendMessageManager_cancel",
            "direct_delete_message"
    };

    private static final String PREFS_NAME = "ie_rex_scheduled_dms";
    private static final String KEY_JOBS_JSON = "scheduled_jobs_json";
    private static final String KEY_KNOWN_THREADS_JSON = "known_threads_json";
    private static final int MAX_PERSISTED_JOBS = 80;
    private static final int MAX_PERSISTED_THREADS = 120;

    private static final Set<String> HOOKED_SIGS = ConcurrentHashMap.newKeySet();
    private static final Map<String, ThreadInfo> sKnownThreads = new ConcurrentHashMap<>();
    private static final Object JOBS_LOCK = new Object();
    private static final Random JITTER_RNG = new Random();
    private static final AtomicBoolean sSchedulerStarted = new AtomicBoolean(false);
    private static final AtomicBoolean sProcessingTick = new AtomicBoolean(false);

    private static volatile Handler sMainHandler = null;
    private static volatile Class<?> sSendManagerClass = null;
    private static volatile Method sSendMgrFactoryMethod = null;
    private static volatile Method sSendTextMethod = null;
    private static volatile Object sSendManagerInstance = null;
    private static volatile boolean sThreadsLoadedFromPrefs = false;

    private static final ScheduledExecutorService SCHEDULER_EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ie-rex-dm-scheduler");
                t.setDaemon(true);
                return t;
            });

    private RexScheduledMessageEngine() {}

    // ── Installation & Discovery ────────────────────────────────────────────

    public static void install(DexKitBridge bridge, ClassLoader classLoader) {
        if (!FeatureFlags.rexScheduledDmMessages) return;
        ensureSchedulerLoopStarted();
        if (bridge == null || classLoader == null) return;

        discoverNativeSendPipeline(bridge, classLoader);
        hookInboxSummaryHarvester(bridge, classLoader);

        if (isNativeSenderResolved()) {
            FeatureStatusTracker.setHooked("RexScheduledDmMessages");
        }
    }

    private static void discoverNativeSendPipeline(DexKitBridge bridge, ClassLoader classLoader) {
        if (sSendTextMethod != null && sSendManagerClass != null) return;

        Class<?> candidateClass = null;
        for (String anchor : SEND_MGR_ANCHORS) {
            try {
                List<MethodData> found = bridge.findMethod(FindMethod.create()
                        .matcher(MethodMatcher.create().usingStrings(anchor)));
                for (MethodData md : found) {
                    try {
                        Class<?> cls = md.getMethodInstance(classLoader).getDeclaringClass();
                        Method sendMethod = findTwoArgSendTextMethod(cls);
                        if (sendMethod != null) {
                            candidateClass = cls;
                            sSendManagerClass = cls;
                            sSendTextMethod = sendMethod;
                            sSendMgrFactoryMethod = findUserSessionFactory(cls);
                            break;
                        }
                    } catch (Throwable ignored) {}
                }
                if (candidateClass != null) break;
            } catch (Throwable ignored) {}
        }

        if (sSendTextMethod != null) {
            String sig = sSendManagerClass.getName() + "." + sSendTextMethod.getName() + ":capture_send_mgr";
            if (HOOKED_SIGS.add(sig)) {
                try {
                    XposedBridge.hookMethod(sSendTextMethod, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject != null) {
                                sSendManagerInstance = param.thisObject;
                            }
                        }
                    });
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Rex | ScheduledDM): ✅ Resolved native sender "
                    + sSendManagerClass.getName() + "." + sSendTextMethod.getName()
                    + " factory=" + (sSendMgrFactoryMethod != null ? sSendMgrFactoryMethod.getName() : "none"));
        } else {
            ModuleLog.line("(Rex | ScheduledDM): ⚠️ Native DirectSendMessageManager.sendText not found");
        }
    }

    private static Method findTwoArgSendTextMethod(Class<?> cls) {
        if (cls == null) return null;
        for (Method m : cls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || Modifier.isAbstract(m.getModifiers())) continue;
            if (m.getReturnType() != void.class) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 2
                    && DTK_CLASS.equals(pts[0].getName())
                    && pts[1] == String.class) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static Method findUserSessionFactory(Class<?> cls) {
        if (cls == null) return null;
        for (Method m : cls.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1) continue;
            if (USER_SESSION_CLASS.equals(m.getParameterTypes()[0].getName())
                    && cls.isAssignableFrom(m.getReturnType())) {
                m.setAccessible(true);
                return m;
            }
        }
        return null;
    }

    private static void hookInboxSummaryHarvester(DexKitBridge bridge, ClassLoader classLoader) {
        try {
            int hooked = 0;
            for (MethodData md : bridge.findMethod(FindMethod.create()
                    .matcher(MethodMatcher.create().usingStrings(INBOX_ANCHOR)))) {
                try {
                    Method m = md.getMethodInstance(classLoader);
                    String sig = m.getDeclaringClass().getName() + "." + m.getName() + ":" + m.getParameterCount() + ":sched_inbox";
                    if (!HOOKED_SIGS.add(sig)) {
                        hooked++;
                        continue;
                    }
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!FeatureFlags.rexScheduledDmMessages) return;
                            if (param.getResult() instanceof List<?> rows && !rows.isEmpty()) {
                                harvestInboxRows(rows);
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {}
            }
            ModuleLog.line("(Rex | ScheduledDM): ✅ Inbox thread harvester hooked (" + hooked + ")");
        } catch (Throwable t) {
            ModuleLog.line("(Rex | ScheduledDM): ⚠️ inbox harvester: " + t.getMessage());
        }
    }

    private static void harvestInboxRows(List<?> rows) {
        Context ctx = AndroidAppHelper.currentApplication();
        boolean anyNew = false;
        int limit = Math.min(rows.size(), 100);
        for (int i = 0; i < limit; i++) {
            Object row = rows.get(i);
            if (row == null) continue;
            Object dtk = extractDirectThreadKeyFromRow(row);
            String tid = dtk != null ? RexNativeDirectEngine.extractThreadId(dtk) : null;
            if (tid == null || tid.isEmpty()) continue;

            if (dtk != null) {
                RexNativeDirectEngine.cacheKnownThreadKey(tid, dtk);
            }
            String title = extractDisplayNameFromRow(row);
            ThreadInfo existing = sKnownThreads.get(tid);
            if (title == null || title.isEmpty()) {
                title = (existing != null && !existing.displayName.startsWith("Chat …"))
                        ? existing.displayName : fallbackThreadLabel(tid);
            }
            if (existing == null || (!existing.displayName.equals(title) && !title.startsWith("Chat …"))) {
                sKnownThreads.put(tid, new ThreadInfo(tid, title, System.currentTimeMillis()));
                anyNew = true;
            }
        }
        if (anyNew && ctx != null) {
            persistKnownThreadsAsync(ctx);
        }
    }

    public static void registerKnownThread(Context ctx, String threadId, String displayName, Object threadKey) {
        if (threadId == null || threadId.isEmpty()) return;
        if (threadKey != null) {
            RexNativeDirectEngine.cacheKnownThreadKey(threadId, threadKey);
        }
        String cleanName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim() : fallbackThreadLabel(threadId);
        ThreadInfo prev = sKnownThreads.get(threadId);
        if (prev == null || !prev.displayName.equals(cleanName)) {
            sKnownThreads.put(threadId, new ThreadInfo(threadId, cleanName, System.currentTimeMillis()));
            if (ctx != null) persistKnownThreadsAsync(ctx);
        }
    }

    public static boolean isNativeSenderResolved() {
        return sSendTextMethod != null && (sSendManagerInstance != null || sSendMgrFactoryMethod != null);
    }

    public static List<ThreadInfo> getKnownThreadsSnapshot(Context ctx) {
        ensureThreadsLoadedFromPrefs(ctx);
        // Merge any thread keys discovered by RexNativeDirectEngine
        for (String tid : RexNativeDirectEngine.getKnownThreadIdsSnapshot()) {
            if (tid != null && !tid.isEmpty() && !sKnownThreads.containsKey(tid)) {
                sKnownThreads.put(tid, new ThreadInfo(tid, fallbackThreadLabel(tid), System.currentTimeMillis()));
            }
        }
        List<ThreadInfo> list = new ArrayList<>(sKnownThreads.values());
        list.sort(Comparator.comparingLong((ThreadInfo t) -> t.lastSeenMs).reversed());
        return list;
    }

    // ── Scheduling & Queue Management ───────────────────────────────────────

    public static ScheduledJob scheduleJob(Context ctx, String messageText, TargetMode mode,
                                           List<String> threadIds, List<String> threadNames,
                                           long scheduledAtMs) {
        ensureSchedulerLoopStarted();
        String id = UUID.randomUUID().toString().substring(0, 8);
        List<String> cleanIds = new ArrayList<>(new LinkedHashSet<>(threadIds != null ? threadIds : Collections.emptyList()));
        List<String> cleanNames = threadNames != null ? new ArrayList<>(threadNames) : new ArrayList<>();
        int total = mode == TargetMode.ALL_CHATS
                ? Math.max(cleanIds.size(), getKnownThreadsSnapshot(ctx).size())
                : cleanIds.size();

        ScheduledJob job = new ScheduledJob(
                id, messageText.trim(), mode, cleanIds, cleanNames,
                scheduledAtMs, System.currentTimeMillis(),
                JobStatus.PENDING, 0, total, ""
        );

        synchronized (JOBS_LOCK) {
            List<ScheduledJob> jobs = loadJobsInternal(ctx);
            jobs.add(0, job);
            while (jobs.size() > MAX_PERSISTED_JOBS) {
                jobs.remove(jobs.size() - 1);
            }
            saveJobsInternal(ctx, jobs);
        }

        // Schedule immediate wakeup slightly after fire time
        long delayMs = Math.max(300L, scheduledAtMs - System.currentTimeMillis() + 250L);
        SCHEDULER_EXEC.schedule(RexScheduledMessageEngine::processDueJobsTick, delayMs, TimeUnit.MILLISECONDS);
        return job;
    }

    public static List<ScheduledJob> getAllJobs(Context ctx) {
        synchronized (JOBS_LOCK) {
            return loadJobsInternal(ctx);
        }
    }

    public static int getPendingJobCount(Context ctx) {
        int count = 0;
        for (ScheduledJob j : getAllJobs(ctx)) {
            if (j.status == JobStatus.PENDING || j.status == JobStatus.SENDING) count++;
        }
        return count;
    }

    public static boolean cancelJob(Context ctx, String jobId) {
        if (jobId == null) return false;
        synchronized (JOBS_LOCK) {
            List<ScheduledJob> jobs = loadJobsInternal(ctx);
            boolean changed = false;
            for (ScheduledJob j : jobs) {
                if (jobId.equals(j.id) && j.status == JobStatus.PENDING) {
                    j.status = JobStatus.CANCELED;
                    changed = true;
                }
            }
            if (changed) saveJobsInternal(ctx, jobs);
            return changed;
        }
    }

    public static boolean deleteJob(Context ctx, String jobId) {
        if (jobId == null) return false;
        synchronized (JOBS_LOCK) {
            List<ScheduledJob> jobs = loadJobsInternal(ctx);
            boolean removed = jobs.removeIf(j -> jobId.equals(j.id));
            if (removed) saveJobsInternal(ctx, jobs);
            return removed;
        }
    }

    public static int clearFinishedJobs(Context ctx) {
        synchronized (JOBS_LOCK) {
            List<ScheduledJob> jobs = loadJobsInternal(ctx);
            int before = jobs.size();
            jobs.removeIf(j -> j.status == JobStatus.SENT || j.status == JobStatus.CANCELED
                    || j.status == JobStatus.FAILED || j.status == JobStatus.PARTIAL);
            int removed = before - jobs.size();
            if (removed > 0) saveJobsInternal(ctx, jobs);
            return removed;
        }
    }

    public static void triggerSendNow(Context ctx, String jobId) {
        if (jobId == null) return;
        synchronized (JOBS_LOCK) {
            List<ScheduledJob> jobs = loadJobsInternal(ctx);
            for (ScheduledJob j : jobs) {
                if (jobId.equals(j.id) && j.status == JobStatus.PENDING) {
                    ScheduledJob immediate = new ScheduledJob(
                            j.id, j.messageText, j.targetMode, j.threadIds, j.threadNames,
                            System.currentTimeMillis() - 1000L, j.createdAtMs,
                            JobStatus.PENDING, 0, j.totalCount, ""
                    );
                    int idx = jobs.indexOf(j);
                    jobs.set(idx, immediate);
                    saveJobsInternal(ctx, jobs);
                    break;
                }
            }
        }
        ensureSchedulerLoopStarted();
        SCHEDULER_EXEC.execute(RexScheduledMessageEngine::processDueJobsTick);
    }

    // ── Background Tick & Native Dispatch ───────────────────────────────────

    private static void ensureSchedulerLoopStarted() {
        if (sSchedulerStarted.compareAndSet(false, true)) {
            SCHEDULER_EXEC.scheduleWithFixedDelay(
                    RexScheduledMessageEngine::processDueJobsTick,
                    8L, 10L, TimeUnit.SECONDS
            );
        }
    }

    private static void processDueJobsTick() {
        if (!FeatureFlags.rexScheduledDmMessages) return;
        if (!sProcessingTick.compareAndSet(false, true)) return;
        try {
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx == null) return;

            List<ScheduledJob> due;
            synchronized (JOBS_LOCK) {
                List<ScheduledJob> all = loadJobsInternal(ctx);
                due = selectDueJobs(all, System.currentTimeMillis());
                if (due.isEmpty()) return;
                for (ScheduledJob j : due) {
                    j.status = JobStatus.SENDING;
                }
                saveJobsInternal(ctx, all);
            }

            for (ScheduledJob job : due) {
                executeScheduledJob(ctx, job);
            }
        } catch (Throwable t) {
            ModuleLog.line("(Rex | ScheduledDM): ⚠️ tick error: " + t.getMessage());
        } finally {
            sProcessingTick.set(false);
        }
    }

    private static void executeScheduledJob(Context ctx, ScheduledJob job) {
        List<ThreadInfo> known = getKnownThreadsSnapshot(ctx);
        List<String> liveIds = new ArrayList<>(known.size());
        for (ThreadInfo ti : known) liveIds.add(ti.threadId);

        List<String> targets = resolveTargetThreadIds(job, liveIds);
        if (targets.isEmpty()) {
            updateJobOutcome(ctx, job.id, JobStatus.FAILED, 0, 0, "No target chats loaded");
            toast(ctx, "⚠️ Scheduled DM failed: no target chats loaded. Open DM inbox once first.");
            return;
        }

        int sent = 0;
        String lastErr = "";
        for (int i = 0; i < targets.size(); i++) {
            if (RexDirectAndMapHooks.isAntiBanPaused()) {
                lastErr = "Paused by Anti-Ban Circuit Breaker";
                break;
            }
            String tid = targets.get(i);
            boolean ok = sendTextNativeBlocking(tid, job.messageText);
            if (ok) {
                sent++;
            } else {
                lastErr = "Native send unavailable for thread " + tid;
            }

            if (i < targets.size() - 1) {
                long delayMs = computeStaggerDelayMs(i, JITTER_RNG.nextInt(900));
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    lastErr = "Interrupted";
                    break;
                }
            }
        }

        JobStatus finalStatus;
        if (sent == targets.size()) {
            finalStatus = JobStatus.SENT;
            lastErr = "";
        } else if (sent > 0) {
            finalStatus = JobStatus.PARTIAL;
        } else {
            finalStatus = JobStatus.FAILED;
        }
        updateJobOutcome(ctx, job.id, finalStatus, sent, targets.size(), lastErr);

        String summary = finalStatus == JobStatus.SENT
                ? "⏰ Scheduled DM sent to " + sent + "/" + targets.size() + " chat(s)!"
                : "⏰ Scheduled DM " + finalStatus.name() + " (" + sent + "/" + targets.size() + ")";
        toast(ctx, summary);
        ModuleLog.line("(Rex | ScheduledDM): " + summary + " mode=" + job.targetMode.wire + " err=" + lastErr);
    }

    private static void updateJobOutcome(Context ctx, String jobId, JobStatus status,
                                         int sentCount, int totalCount, String lastError) {
        synchronized (JOBS_LOCK) {
            List<ScheduledJob> all = loadJobsInternal(ctx);
            for (ScheduledJob j : all) {
                if (jobId.equals(j.id)) {
                    j.status = status;
                    j.sentCount = sentCount;
                    j.totalCount = totalCount;
                    j.lastError = lastError != null ? lastError : "";
                    break;
                }
            }
            saveJobsInternal(ctx, all);
        }
    }

    private static boolean sendTextNativeBlocking(String threadId, String text) {
        if (threadId == null || threadId.isEmpty() || text == null || text.isEmpty()) return false;
        if (sSendTextMethod == null) return false;

        final AtomicBoolean result = new AtomicBoolean(false);
        final CountDownLatch latch = new CountDownLatch(1);

        getMainHandler().post(() -> {
            try {
                Object mgr = resolveSendManagerInstance();
                Object dtk = RexNativeDirectEngine.resolveStrictThreadKey(threadId);
                if (mgr != null && dtk != null) {
                    sSendTextMethod.setAccessible(true);
                    sSendTextMethod.invoke(mgr, dtk, text);
                    result.set(true);
                } else {
                    ModuleLog.line("(Rex | ScheduledDM): ⚠️ Missing mgr=" + (mgr != null) + " dtk=" + (dtk != null) + " tid=" + threadId);
                }
            } catch (Throwable t) {
                ModuleLog.line("(Rex | ScheduledDM): ⚠️ sendText failed: " + t.getMessage());
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(6, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return result.get();
    }

    private static Object resolveSendManagerInstance() {
        if (sSendManagerInstance != null) return sSendManagerInstance;
        Object userSession = RexNativeDirectEngine.getUserSession();
        if (userSession == null || sSendMgrFactoryMethod == null) return null;
        try {
            Object inst = sSendMgrFactoryMethod.invoke(null, userSession);
            if (inst != null) {
                sSendManagerInstance = inst;
                return inst;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // ── Pure Testable Helpers ───────────────────────────────────────────────

    public static List<ScheduledJob> selectDueJobs(List<ScheduledJob> jobs, long nowMs) {
        List<ScheduledJob> due = new ArrayList<>();
        if (jobs == null) return due;
        for (ScheduledJob j : jobs) {
            if (j != null && j.status == JobStatus.PENDING && j.scheduledAtMs <= nowMs) {
                due.add(j);
            }
        }
        due.sort(Comparator.comparingLong(j -> j.scheduledAtMs));
        return due;
    }

    public static List<String> resolveTargetThreadIds(ScheduledJob job, Collection<String> liveInboxIds) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (job == null) return new ArrayList<>();
        if (job.targetMode == TargetMode.ALL_CHATS) {
            if (liveInboxIds != null) {
                for (String id : liveInboxIds) {
                    if (id != null && !id.isEmpty()) out.add(id);
                }
            }
            for (String id : job.threadIds) {
                if (id != null && !id.isEmpty()) out.add(id);
            }
        } else {
            for (String id : job.threadIds) {
                if (id != null && !id.isEmpty()) out.add(id);
            }
        }
        return new ArrayList<>(out);
    }

    public static long computeStaggerDelayMs(int sentIndexZeroBased, int jitterMs) {
        long clampedJitter = Math.max(0, Math.min(2000, jitterMs));
        long delay = 1200L + clampedJitter;
        if ((sentIndexZeroBased + 1) % 15 == 0) {
            delay += 5000L;
        }
        return delay;
    }

    public static String jobsToJson(List<ScheduledJob> jobs) {
        JSONArray arr = new JSONArray();
        if (jobs != null) {
            for (ScheduledJob j : jobs) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", j.id);
                    o.put("text", j.messageText);
                    o.put("mode", j.targetMode.wire);
                    JSONArray tids = new JSONArray();
                    for (String t : j.threadIds) tids.put(t);
                    o.put("threadIds", tids);
                    JSONArray tnames = new JSONArray();
                    for (String n : j.threadNames) tnames.put(n);
                    o.put("threadNames", tnames);
                    o.put("scheduledAtMs", j.scheduledAtMs);
                    o.put("createdAtMs", j.createdAtMs);
                    o.put("status", j.status.name());
                    o.put("sentCount", j.sentCount);
                    o.put("totalCount", j.totalCount);
                    o.put("lastError", j.lastError);
                    arr.put(o);
                } catch (Throwable ignored) {}
            }
        }
        return arr.toString();
    }

    public static List<ScheduledJob> jobsFromJson(String json) {
        List<ScheduledJob> list = new ArrayList<>();
        if (json == null || json.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                List<String> tids = new ArrayList<>();
                JSONArray ta = o.optJSONArray("threadIds");
                if (ta != null) {
                    for (int k = 0; k < ta.length(); k++) {
                        String s = ta.optString(k, "");
                        if (!s.isEmpty()) tids.add(s);
                    }
                }
                List<String> tnames = new ArrayList<>();
                JSONArray na = o.optJSONArray("threadNames");
                if (na != null) {
                    for (int k = 0; k < na.length(); k++) {
                        tnames.add(na.optString(k, ""));
                    }
                }
                list.add(new ScheduledJob(
                        o.optString("id", UUID.randomUUID().toString().substring(0, 8)),
                        o.optString("text", ""),
                        TargetMode.fromWire(o.optString("mode", "per_chat")),
                        tids, tnames,
                        o.optLong("scheduledAtMs", 0L),
                        o.optLong("createdAtMs", 0L),
                        JobStatus.fromString(o.optString("status", "PENDING")),
                        o.optInt("sentCount", 0),
                        o.optInt("totalCount", tids.size()),
                        o.optString("lastError", "")
                ));
            }
        } catch (Throwable ignored) {}
        return list;
    }

    public static String exportQueueText(Context ctx) {
        List<ScheduledJob> jobs = getAllJobs(ctx);
        if (jobs.isEmpty()) {
            return "No scheduled DM jobs yet.\n\nOpen any Instagram DM chat, tap ⚡ -> ⏰ Scheduled DMs (This / Selected / All) to schedule messages.";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MMM dd, HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("Scheduled DM Queue (").append(jobs.size()).append(" total)\n\n");
        for (ScheduledJob j : jobs) {
            sb.append("[").append(j.status.name()).append("] ")
                    .append(j.targetMode.label).append(" • ").append(j.targetSummary()).append("\n")
                    .append("Time: ").append(fmt.format(new Date(j.scheduledAtMs)))
                    .append("  (").append(j.sentCount).append("/").append(j.totalCount).append(" sent)\n")
                    .append("Msg: \"").append(j.messageText).append("\"\n");
            if (j.lastError != null && !j.lastError.isEmpty()) {
                sb.append("Note: ").append(j.lastError).append("\n");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    // ── Persistence & Row Reflection Helpers ────────────────────────────────

    private static List<ScheduledJob> loadJobsInternal(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return jobsFromJson(sp.getString(KEY_JOBS_JSON, "[]"));
    }

    private static void saveJobsInternal(Context ctx, List<ScheduledJob> jobs) {
        if (ctx == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_JOBS_JSON, jobsToJson(jobs)).apply();
    }

    private static void ensureThreadsLoadedFromPrefs(Context ctx) {
        if (sThreadsLoadedFromPrefs || ctx == null) return;
        sThreadsLoadedFromPrefs = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            JSONArray arr = new JSONArray(sp.getString(KEY_KNOWN_THREADS_JSON, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                long ts = o.optLong("ts", 0L);
                if (!id.isEmpty() && !sKnownThreads.containsKey(id)) {
                    sKnownThreads.put(id, new ThreadInfo(id, name.isEmpty() ? fallbackThreadLabel(id) : name, ts));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void persistKnownThreadsAsync(Context ctx) {
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        SCHEDULER_EXEC.execute(() -> {
            try {
                List<ThreadInfo> snap = new ArrayList<>(sKnownThreads.values());
                snap.sort(Comparator.comparingLong((ThreadInfo t) -> t.lastSeenMs).reversed());
                JSONArray arr = new JSONArray();
                int limit = Math.min(snap.size(), MAX_PERSISTED_THREADS);
                for (int i = 0; i < limit; i++) {
                    ThreadInfo ti = snap.get(i);
                    JSONObject o = new JSONObject();
                    o.put("id", ti.threadId);
                    o.put("name", ti.displayName);
                    o.put("ts", ti.lastSeenMs);
                    arr.put(o);
                }
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putString(KEY_KNOWN_THREADS_JSON, arr.toString()).apply();
            } catch (Throwable ignored) {}
        });
    }

    private static Object extractDirectThreadKeyFromRow(Object row) {
        try {
            for (Class<?> c = row.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    if (DTK_CLASS.equals(f.getType().getName())) {
                        f.setAccessible(true);
                        Object v = f.get(row);
                        if (v != null) return v;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractDisplayNameFromRow(Object row) {
        try {
            String myUid = RexNativeDirectEngine.getCurrentUserId();
            List<String> handles = new ArrayList<>();
            inspectObjectForUsers(row, myUid, handles, 0);
            if (!handles.isEmpty()) {
                if (handles.size() == 1) return "@" + handles.get(0);
                if (handles.size() == 2) return "@" + handles.get(0) + ", @" + handles.get(1);
                return "@" + handles.get(0) + ", @" + handles.get(1) + " +" + (handles.size() - 2);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void inspectObjectForUsers(Object obj, String myUid, List<String> handles, int depth) {
        if (obj == null || depth > 2 || handles.size() >= 4) return;
        try {
            for (Field f : obj.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                f.setAccessible(true);
                Object v = f.get(obj);
                if (v == null) continue;
                if (v instanceof List<?> list && !list.isEmpty()) {
                    Object first = list.get(0);
                    if (first != null && first.getClass().getName().endsWith(".User")) {
                        for (Object u : list) {
                            String uname = extractUsernameFromUser(u, myUid);
                            if (uname != null && !handles.contains(uname)) {
                                handles.add(uname);
                                if (handles.size() >= 4) return;
                            }
                        }
                    }
                } else if (depth < 2 && v.getClass().getName().startsWith("X.")) {
                    inspectObjectForUsers(v, myUid, handles, depth + 1);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static String extractUsernameFromUser(Object user, String myUid) {
        if (user == null) return null;
        try {
            // Skip own user if getId() matches current userId
            if (myUid != null) {
                try {
                    Method getId = user.getClass().getMethod("getId");
                    Object uid = getId.invoke(user);
                    if (myUid.equals(uid)) return null;
                } catch (Throwable ignored) {}
            }
            try {
                Method getUsername = user.getClass().getMethod("getUsername");
                Object un = getUsername.invoke(user);
                if (un instanceof String s && !s.isEmpty()) return s;
            } catch (Throwable ignored) {}
            // Fallback: scan zero-arg String getters for handle-like token
            for (Method m : user.getClass().getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == String.class
                        && !Modifier.isStatic(m.getModifiers())) {
                    m.setAccessible(true);
                    Object v = m.invoke(user);
                    if (v instanceof String s && s.matches("[a-zA-Z0-9._]{2,30}") && !s.matches("\\d+")) {
                        return s;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String fallbackThreadLabel(String tid) {
        if (tid == null || tid.length() <= 6) return "Chat " + (tid != null ? tid : "");
        return "Chat …" + tid.substring(tid.length() - 6);
    }

    private static Handler getMainHandler() {
        Handler h = sMainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            sMainHandler = h;
        }
        return h;
    }

    private static void toast(Context ctx, String msg) {
        if (ctx == null || msg == null) return;
        getMainHandler().post(() -> {
            try {
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {}
        });
    }
}
