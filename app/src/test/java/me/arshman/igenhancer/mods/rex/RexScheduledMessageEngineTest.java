package me.arshman.igenhancer.mods.rex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import me.arshman.igenhancer.utils.backup.SettingsBackupManager;
import me.arshman.igenhancer.utils.feature.FeatureFlags;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class RexScheduledMessageEngineTest {

    @Before
    public void setUp() {
        FeatureFlags.resetAllToDefaults();
    }

    @After
    public void tearDown() {
        FeatureFlags.resetAllToDefaults();
    }

    @Test
    public void jobsJsonRoundTrip_preservesAllModesAndFields() {
        RexScheduledMessageEngine.ScheduledJob perChat = new RexScheduledMessageEngine.ScheduledJob(
                "job1", "Hello friend!", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("3402823668417103001"),
                Collections.singletonList("@ali"),
                1_800_000_000_000L, 1_799_999_000_000L,
                RexScheduledMessageEngine.JobStatus.PENDING, 0, 1, ""
        );
        RexScheduledMessageEngine.ScheduledJob selected = new RexScheduledMessageEngine.ScheduledJob(
                "job2", "Eid Mubarak!", RexScheduledMessageEngine.TargetMode.SELECTED_CHATS,
                Arrays.asList("100001", "100002", "100003"),
                Arrays.asList("@sara", "@hamza", "@zain"),
                1_800_005_000_000L, 1_799_999_500_000L,
                RexScheduledMessageEngine.JobStatus.PARTIAL, 2, 3, "Paused"
        );
        RexScheduledMessageEngine.ScheduledJob allChats = new RexScheduledMessageEngine.ScheduledJob(
                "job3", "New drop live!", RexScheduledMessageEngine.TargetMode.ALL_CHATS,
                Arrays.asList("100001", "100004"),
                Arrays.asList("@sara", "@bilal"),
                1_800_010_000_000L, 1_799_999_900_000L,
                RexScheduledMessageEngine.JobStatus.SENT, 2, 2, ""
        );

        String json = RexScheduledMessageEngine.jobsToJson(Arrays.asList(perChat, selected, allChats));
        List<RexScheduledMessageEngine.ScheduledJob> restored = RexScheduledMessageEngine.jobsFromJson(json);

        assertEquals(3, restored.size());
        assertEquals(RexScheduledMessageEngine.TargetMode.PER_CHAT, restored.get(0).targetMode);
        assertEquals("Hello friend!", restored.get(0).messageText);
        assertEquals("@ali", restored.get(0).targetSummary());

        assertEquals(RexScheduledMessageEngine.TargetMode.SELECTED_CHATS, restored.get(1).targetMode);
        assertEquals(3, restored.get(1).threadIds.size());
        assertEquals(RexScheduledMessageEngine.JobStatus.PARTIAL, restored.get(1).status);
        assertEquals("Paused", restored.get(1).lastError);

        assertEquals(RexScheduledMessageEngine.TargetMode.ALL_CHATS, restored.get(2).targetMode);
        assertEquals(RexScheduledMessageEngine.JobStatus.SENT, restored.get(2).status);
    }

    @Test
    public void selectDueJobs_returnsOnlyPendingDueJobsSortedByTime() {
        long now = 1_800_000_000_000L;
        RexScheduledMessageEngine.ScheduledJob dueLate = new RexScheduledMessageEngine.ScheduledJob(
                "b", "second", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("1"), Collections.singletonList("@a"),
                now - 1000L, now - 5000L, RexScheduledMessageEngine.JobStatus.PENDING, 0, 1, ""
        );
        RexScheduledMessageEngine.ScheduledJob dueEarly = new RexScheduledMessageEngine.ScheduledJob(
                "a", "first", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("2"), Collections.singletonList("@b"),
                now - 5000L, now - 9000L, RexScheduledMessageEngine.JobStatus.PENDING, 0, 1, ""
        );
        RexScheduledMessageEngine.ScheduledJob future = new RexScheduledMessageEngine.ScheduledJob(
                "c", "later", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("3"), Collections.singletonList("@c"),
                now + 60_000L, now, RexScheduledMessageEngine.JobStatus.PENDING, 0, 1, ""
        );
        RexScheduledMessageEngine.ScheduledJob canceled = new RexScheduledMessageEngine.ScheduledJob(
                "d", "canceled", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("4"), Collections.singletonList("@d"),
                now - 2000L, now - 8000L, RexScheduledMessageEngine.JobStatus.CANCELED, 0, 1, ""
        );

        List<RexScheduledMessageEngine.ScheduledJob> due =
                RexScheduledMessageEngine.selectDueJobs(Arrays.asList(dueLate, future, canceled, dueEarly), now);

        assertEquals(2, due.size());
        assertEquals("a", due.get(0).id);
        assertEquals("b", due.get(1).id);
    }

    @Test
    public void resolveTargetThreadIds_handlesPerChatSelectedAndAllChatsMerge() {
        List<String> liveInbox = Arrays.asList("t1", "t2", "t3", "t4");

        RexScheduledMessageEngine.ScheduledJob perChat = new RexScheduledMessageEngine.ScheduledJob(
                "1", "hi", RexScheduledMessageEngine.TargetMode.PER_CHAT,
                Collections.singletonList("t2"), Collections.singletonList("@u2"),
                0L, 0L, RexScheduledMessageEngine.JobStatus.PENDING, 0, 1, ""
        );
        assertEquals(Collections.singletonList("t2"),
                RexScheduledMessageEngine.resolveTargetThreadIds(perChat, liveInbox));

        RexScheduledMessageEngine.ScheduledJob selected = new RexScheduledMessageEngine.ScheduledJob(
                "2", "hi", RexScheduledMessageEngine.TargetMode.SELECTED_CHATS,
                Arrays.asList("t1", "t3"), Arrays.asList("@u1", "@u3"),
                0L, 0L, RexScheduledMessageEngine.JobStatus.PENDING, 0, 2, ""
        );
        assertEquals(Arrays.asList("t1", "t3"),
                RexScheduledMessageEngine.resolveTargetThreadIds(selected, liveInbox));

        RexScheduledMessageEngine.ScheduledJob all = new RexScheduledMessageEngine.ScheduledJob(
                "3", "hi", RexScheduledMessageEngine.TargetMode.ALL_CHATS,
                Arrays.asList("t2", "t5"), Arrays.asList("@u2", "@u5"),
                0L, 0L, RexScheduledMessageEngine.JobStatus.PENDING, 0, 2, ""
        );
        List<String> allTargets = RexScheduledMessageEngine.resolveTargetThreadIds(all, liveInbox);
        assertEquals(Arrays.asList("t1", "t2", "t3", "t4", "t5"), allTargets);
    }

    @Test
    public void computeStaggerDelayMs_appliesJitterAndBatchCooldownEvery15Chats() {
        assertEquals(1500L, RexScheduledMessageEngine.computeStaggerDelayMs(0, 300));
        assertEquals(1700L, RexScheduledMessageEngine.computeStaggerDelayMs(13, 500));
        // 15th sent chat (index 14) triggers +5000ms anti-ban cooldown
        assertEquals(6500L, RexScheduledMessageEngine.computeStaggerDelayMs(14, 300));
    }

    @Test
    public void newFeatureFlags_backupAndResetRoundTrip() throws Exception {
        assertFalse(FeatureFlags.rexScheduledDmMessages);
        assertFalse(FeatureFlags.hidePaidPartnerships);

        FeatureFlags.rexScheduledDmMessages = true;
        FeatureFlags.hidePaidPartnerships = true;
        String json = SettingsBackupManager.toJson();

        FeatureFlags.resetAllToDefaults();
        assertFalse(FeatureFlags.rexScheduledDmMessages);
        assertFalse(FeatureFlags.hidePaidPartnerships);

        SettingsBackupManager.fromJson(json);
        assertTrue(FeatureFlags.rexScheduledDmMessages);
        assertTrue(FeatureFlags.hidePaidPartnerships);
    }
}
