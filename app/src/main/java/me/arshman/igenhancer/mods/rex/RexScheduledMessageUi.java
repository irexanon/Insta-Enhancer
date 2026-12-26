package me.arshman.igenhancer.mods.rex;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import me.arshman.igenhancer.utils.feature.FeatureFlags;

/**
 * In-Instagram UI dialogs for Rex Scheduled DMs (Per-Chat, Selected Chats, All Loaded Chats).
 */
public final class RexScheduledMessageUi {

    private RexScheduledMessageUi() {}

    public static void showSchedulerHubDialog(Context ctx, String currentThreadId, String currentThreadTitle) {
        if (ctx == null) return;
        if (!FeatureFlags.rexScheduledDmMessages) {
            Toast.makeText(ctx, "Enable 'Scheduled DM Messages' in Rex Direct Suite first.", Toast.LENGTH_LONG).show();
            return;
        }
        if (currentThreadId != null && !currentThreadId.isEmpty()) {
            RexScheduledMessageEngine.registerKnownThread(
                    ctx, currentThreadId, currentThreadTitle,
                    RexNativeDirectEngine.resolveStrictThreadKey(currentThreadId));
        }

        List<RexScheduledMessageEngine.ThreadInfo> known = RexScheduledMessageEngine.getKnownThreadsSnapshot(ctx);
        int pending = RexScheduledMessageEngine.getPendingJobCount(ctx);
        int totalJobs = RexScheduledMessageEngine.getAllJobs(ctx).size();
        String senderState = RexScheduledMessageEngine.isNativeSenderResolved() ? "Native Ready" : "Initializing";
        boolean hasCurrentChat = currentThreadId != null && !currentThreadId.isEmpty();
        String chatLabel = (currentThreadTitle != null && !currentThreadTitle.isEmpty())
                ? currentThreadTitle : "This Chat";

        List<String> items = new ArrayList<>();
        if (hasCurrentChat) {
            items.add("💬 Schedule for THIS Chat (" + chatLabel + ")");
        }
        items.add("☑️ Schedule for SELECTED Chats (" + known.size() + " known)");
        items.add("📢 Schedule for ALL Loaded Chats (" + known.size() + " chats)");
        items.add("📋 Manage Scheduled Queue (" + pending + " pending / " + totalJobs + " total)");
        items.add("🧹 Clear Completed & Canceled Jobs");

        new AlertDialog.Builder(ctx)
                .setTitle("⏰ Rex Scheduled DMs • " + senderState + "\n" + known.size() + " chats • " + pending + " pending")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    int idx = which;
                    if (hasCurrentChat) {
                        if (idx == 0) {
                            showComposerDialog(
                                    ctx,
                                    RexScheduledMessageEngine.TargetMode.PER_CHAT,
                                    Collections.singletonList(currentThreadId),
                                    Collections.singletonList(chatLabel)
                            );
                            return;
                        }
                        idx--;
                    }
                    switch (idx) {
                        case 0 -> showSelectedChatsPickerDialog(ctx, known);
                        case 1 -> confirmAndComposeAllChats(ctx, known);
                        case 2 -> showQueueManagerDialog(ctx, currentThreadId, currentThreadTitle);
                        case 3 -> {
                            int cleared = RexScheduledMessageEngine.clearFinishedJobs(ctx);
                            Toast.makeText(ctx, "🧹 Cleared " + cleared + " finished schedule(s).", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private static void showSelectedChatsPickerDialog(Context ctx, List<RexScheduledMessageEngine.ThreadInfo> known) {
        if (known == null || known.isEmpty()) {
            Toast.makeText(ctx, "ℹ️ Open your DM inbox (scroll briefly) so chats load first.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[known.size()];
        boolean[] checked = new boolean[known.size()];
        for (int i = 0; i < known.size(); i++) {
            labels[i] = known.get(i).displayName;
        }

        new AlertDialog.Builder(ctx)
                .setTitle("☑️ Pick Chats to Schedule (" + known.size() + " loaded)")
                .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Next: Compose", (dialog, which) -> {
                    List<String> ids = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    for (int i = 0; i < known.size(); i++) {
                        if (checked[i]) {
                            ids.add(known.get(i).threadId);
                            names.add(known.get(i).displayName);
                        }
                    }
                    if (ids.isEmpty()) {
                        Toast.makeText(ctx, "Select at least 1 chat first.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    showComposerDialog(ctx, RexScheduledMessageEngine.TargetMode.SELECTED_CHATS, ids, names);
                })
                .setNeutralButton("Select All", (dialog, which) -> {
                    List<String> ids = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    for (RexScheduledMessageEngine.ThreadInfo ti : known) {
                        ids.add(ti.threadId);
                        names.add(ti.displayName);
                    }
                    showComposerDialog(ctx, RexScheduledMessageEngine.TargetMode.SELECTED_CHATS, ids, names);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void confirmAndComposeAllChats(Context ctx, List<RexScheduledMessageEngine.ThreadInfo> known) {
        if (known == null || known.isEmpty()) {
            Toast.makeText(ctx, "ℹ️ Open your DM inbox (scroll briefly) so chats load first.", Toast.LENGTH_LONG).show();
            return;
        }
        List<String> ids = new ArrayList<>(known.size());
        List<String> names = new ArrayList<>(known.size());
        for (RexScheduledMessageEngine.ThreadInfo ti : known) {
            ids.add(ti.threadId);
            names.add(ti.displayName);
        }
        new AlertDialog.Builder(ctx)
                .setTitle("📢 Schedule for ALL Loaded Chats")
                .setMessage("This will schedule your DM to all " + known.size() + " loaded chats in your inbox.\n\n"
                        + "• Sends natively with safe anti-ban pacing (1.2–2.1s jitter + 5s cooldown every 15 chats).\n"
                        + "• Keep Instagram running/backgrounded around the scheduled time.")
                .setPositiveButton("Compose Message", (d, w) ->
                        showComposerDialog(ctx, RexScheduledMessageEngine.TargetMode.ALL_CHATS, ids, names))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void showComposerDialog(Context ctx,
                                           RexScheduledMessageEngine.TargetMode mode,
                                           List<String> threadIds,
                                           List<String> threadNames) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        int pad = Math.round(16 * dp);

        LinearLayout container = new LinearLayout(ctx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, Math.round(8 * dp), pad, 0);

        String targetDesc;
        if (mode == RexScheduledMessageEngine.TargetMode.ALL_CHATS) {
            targetDesc = "Target: ALL Loaded Chats (" + threadIds.size() + " chats)";
        } else if (mode == RexScheduledMessageEngine.TargetMode.SELECTED_CHATS) {
            targetDesc = "Target: " + threadIds.size() + " Selected Chat(s)";
        } else {
            targetDesc = "Target: " + (threadNames.isEmpty() ? "This Chat" : threadNames.get(0));
        }

        TextView header = new TextView(ctx);
        header.setText(targetDesc);
        header.setPadding(0, 0, 0, Math.round(8 * dp));
        container.addView(header);

        EditText input = new EditText(ctx);
        input.setHint("Type your DM message to schedule...");
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        container.addView(input);

        new AlertDialog.Builder(ctx)
                .setTitle("⏰ Compose Scheduled DM")
                .setView(container)
                .setPositiveButton("Pick Send Time", (d, w) -> {
                    String msg = input.getText() != null ? input.getText().toString().trim() : "";
                    if (msg.isEmpty()) {
                        Toast.makeText(ctx, "Message text cannot be empty.", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    showTimePresetDialog(ctx, mode, threadIds, threadNames, msg);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void showTimePresetDialog(Context ctx,
                                             RexScheduledMessageEngine.TargetMode mode,
                                             List<String> threadIds,
                                             List<String> threadNames,
                                             String messageText) {
        String[] presets = {
                "⚡ In 1 minute",
                "⏱️ In 5 minutes",
                "⏱️ In 15 minutes",
                "🕐 In 1 hour",
                "📅 Pick Custom Date & Time..."
        };
        new AlertDialog.Builder(ctx)
                .setTitle("🕐 When should this DM send?")
                .setItems(presets, (d, which) -> {
                    long now = System.currentTimeMillis();
                    switch (which) {
                        case 0 -> finalizeSchedule(ctx, mode, threadIds, threadNames, messageText, now + 60_000L);
                        case 1 -> finalizeSchedule(ctx, mode, threadIds, threadNames, messageText, now + 5 * 60_000L);
                        case 2 -> finalizeSchedule(ctx, mode, threadIds, threadNames, messageText, now + 15 * 60_000L);
                        case 3 -> finalizeSchedule(ctx, mode, threadIds, threadNames, messageText, now + 60 * 60_000L);
                        case 4 -> pickCustomDateTime(ctx, mode, threadIds, threadNames, messageText);
                    }
                })
                .setNegativeButton("Back", null)
                .show();
    }

    private static void pickCustomDateTime(Context ctx,
                                           RexScheduledMessageEngine.TargetMode mode,
                                           List<String> threadIds,
                                           List<String> threadNames,
                                           String messageText) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.MINUTE, 5);
        new DatePickerDialog(ctx, (view, year, month, dayOfMonth) -> {
            Calendar chosen = Calendar.getInstance();
            chosen.set(Calendar.YEAR, year);
            chosen.set(Calendar.MONTH, month);
            chosen.set(Calendar.DAY_OF_MONTH, dayOfMonth);
            new TimePickerDialog(ctx, (timeView, hourOfDay, minute) -> {
                chosen.set(Calendar.HOUR_OF_DAY, hourOfDay);
                chosen.set(Calendar.MINUTE, minute);
                chosen.set(Calendar.SECOND, 0);
                chosen.set(Calendar.MILLISECOND, 0);
                long ts = chosen.getTimeInMillis();
                if (ts <= System.currentTimeMillis() + 5_000L) {
                    Toast.makeText(ctx, "Please choose a time in the future.", Toast.LENGTH_LONG).show();
                    return;
                }
                finalizeSchedule(ctx, mode, threadIds, threadNames, messageText, ts);
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show();
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }

    private static void finalizeSchedule(Context ctx,
                                         RexScheduledMessageEngine.TargetMode mode,
                                         List<String> threadIds,
                                         List<String> threadNames,
                                         String messageText,
                                         long scheduledAtMs) {
        RexScheduledMessageEngine.ScheduledJob job = RexScheduledMessageEngine.scheduleJob(
                ctx, messageText, mode, threadIds, threadNames, scheduledAtMs);
        String timeStr = new SimpleDateFormat("MMM dd, HH:mm", Locale.US).format(new Date(scheduledAtMs));
        Toast.makeText(ctx,
                "⏰ Scheduled for " + timeStr + " → " + job.targetSummary(),
                Toast.LENGTH_LONG).show();
    }

    private static void showQueueManagerDialog(Context ctx, String currentThreadId, String currentThreadTitle) {
        List<RexScheduledMessageEngine.ScheduledJob> jobs = RexScheduledMessageEngine.getAllJobs(ctx);
        if (jobs.isEmpty()) {
            Toast.makeText(ctx, "No scheduled DM jobs in queue.", Toast.LENGTH_SHORT).show();
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MMM dd, HH:mm", Locale.US);
        String[] rows = new String[jobs.size()];
        for (int i = 0; i < jobs.size(); i++) {
            RexScheduledMessageEngine.ScheduledJob j = jobs.get(i);
            String icon = switch (j.status) {
                case PENDING -> "⏳";
                case SENDING -> "🚀";
                case SENT -> "✅";
                case PARTIAL -> "⚠️";
                case FAILED -> "❌";
                case CANCELED -> "🚫";
            };
            String preview = j.messageText.length() > 32
                    ? j.messageText.substring(0, 32) + "…" : j.messageText;
            rows[i] = icon + " " + fmt.format(new Date(j.scheduledAtMs))
                    + " • " + j.targetSummary()
                    + "\n\"" + preview + "\" (" + j.sentCount + "/" + j.totalCount + ")";
        }

        new AlertDialog.Builder(ctx)
                .setTitle("📋 Scheduled DM Queue (" + jobs.size() + ")")
                .setItems(rows, (d, which) -> showJobActionDialog(ctx, jobs.get(which), currentThreadId, currentThreadTitle))
                .setNegativeButton("Back", (d, w) -> showSchedulerHubDialog(ctx, currentThreadId, currentThreadTitle))
                .show();
    }

    private static void showJobActionDialog(Context ctx,
                                            RexScheduledMessageEngine.ScheduledJob job,
                                            String currentThreadId,
                                            String currentThreadTitle) {
        SimpleDateFormat fmt = new SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.US);
        String details = "Status: " + job.status.name() + " (" + job.sentCount + "/" + job.totalCount + ")\n"
                + "Mode: " + job.targetMode.label + " • " + job.targetSummary() + "\n"
                + "Scheduled: " + fmt.format(new Date(job.scheduledAtMs)) + "\n\n"
                + "Message:\n" + job.messageText
                + (job.lastError != null && !job.lastError.isEmpty() ? "\n\nNote: " + job.lastError : "");

        AlertDialog.Builder b = new AlertDialog.Builder(ctx)
                .setTitle("⏰ Scheduled Job #" + job.id)
                .setMessage(details)
                .setNegativeButton("Delete", (d, w) -> {
                    RexScheduledMessageEngine.deleteJob(ctx, job.id);
                    Toast.makeText(ctx, "🗑️ Deleted job #" + job.id, Toast.LENGTH_SHORT).show();
                    showQueueManagerDialog(ctx, currentThreadId, currentThreadTitle);
                })
                .setNeutralButton("Close", null);

        if (job.status == RexScheduledMessageEngine.JobStatus.PENDING) {
            b.setPositiveButton("⚡ Send Now", (d, w) -> {
                RexScheduledMessageEngine.triggerSendNow(ctx, job.id);
                Toast.makeText(ctx, "🚀 Triggering scheduled DM now…", Toast.LENGTH_SHORT).show();
            });
            b.setNeutralButton("🚫 Cancel", (d, w) -> {
                RexScheduledMessageEngine.cancelJob(ctx, job.id);
                Toast.makeText(ctx, "🚫 Canceled schedule #" + job.id, Toast.LENGTH_SHORT).show();
                showQueueManagerDialog(ctx, currentThreadId, currentThreadTitle);
            });
        }
        b.show();
    }
}
