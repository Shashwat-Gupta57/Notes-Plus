package org.flexstudios.notes.plus;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Log;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Every long data job in the app, run by WorkManager so it survives the user leaving:
 *
 * <ul>
 *   <li><b>Drive backup</b>: debounced and unique ({@code np-drive-sync}). Fifty imports
 *       coalesce into one run that reads the database once.</li>
 *   <li><b>Local backup, local restore, Drive restore</b>: unique {@code np-data-job}, one at
 *       a time, started from Settings or setup and watched with {@link #watch}.</li>
 * </ul>
 *
 * Each runs as a foreground job with a progress notification and a Cancel action, because a
 * large vault takes far longer than WorkManager's ten-minute budget. The notification never
 * mentions a vault: it is visible to anyone holding the phone. Passwords are handed over in
 * memory ({@link #SECRETS}), never through WorkManager's input data, which is written to disk.
 */
public class SyncWorker extends Worker {

    private static final String TAG = "SyncWorker";
    private static final String UNIQUE_SYNC = "np-drive-sync";
    private static final String UNIQUE_TIDY = "np-drive-tidy";
    private static final String UNIQUE_KEYRING = "np-drive-keyring";
    private static final String UNIQUE_JOB = "np-data-job";

    /** Quiet period before a triggered backup starts, so a burst of imports is one run. */
    private static final long DEBOUNCE_SECONDS = 30;
    /** Long enough after a sync that the person has stopped looking. */
    private static final long TIDY_AFTER_SECONDS = 15 * 60;
    private static final long NOTIFY_INTERVAL_MS = 500;

    public static final String ACTION_BACKUP = "backup";
    /** Pull, then push: see {@link CloudSync#pullThenPush}. */
    public static final String ACTION_PULL_PUSH = "pull_push";
    public static final String ACTION_REPUBLISH_KEYRING = "republish_keyring";
    private static final String ACTION_TIDY = "tidy";
    public static final String ACTION_LOCAL_BACKUP = "local_backup";
    public static final String ACTION_LOCAL_RESTORE = "local_restore";
    public static final String ACTION_DRIVE_RESTORE = "drive_restore";
    public static final String ACTION_CHECK_BACKUP = "check_backup";

    private static final String KEY_ACTION = "action";
    private static final String KEY_TARGET = "target";
    private static final String KEY_REPLACE_LOCAL = "replace_local";
    private static final String KEY_SNAPSHOT_ID = "snapshot_id";

    // Progress and result channel.
    public static final String PROGRESS_STAGE = "stage";
    public static final String PROGRESS_DONE = "done";
    public static final String PROGRESS_TOTAL = "total";
    public static final String PROGRESS_BYTES_DONE = "bytes_done";
    public static final String PROGRESS_BYTES_TOTAL = "bytes_total";
    public static final String RESULT_MESSAGE = "message";
    public static final String RESULT_WRONG_PASSWORD = "wrong_password";
    /** A backup check finished and found the file damaged (not cancelled, not a wrong key). */
    public static final String RESULT_DAMAGED = "damaged";

    private static final String CHANNEL_ID = "sync";
    private static final String CHANNEL_DONE = "sync_done";
    private static final int NOTIFICATION_PROGRESS = 7301;
    private static final int NOTIFICATION_DONE = 7302;

    /** Passwords for queued jobs, by work id. Memory only; gone if the process dies. */
    private static final Map<UUID, String> SECRETS = new ConcurrentHashMap<>();

    private long lastNotified;

    public SyncWorker(@NonNull Context context, @NonNull WorkerParameters workerParams) {
        super(context, workerParams);
    }

    // ================================================================ scheduling

    /** When something was last changed that a backup should carry; gone once one has. */
    private static final String PREF_WANTED = "drive_backup_wanted";
    /** Why the last run didn't finish, in words, and what would help (a FIX_ below, or none). */
    private static final String PREF_PROBLEM = "drive_problem";
    private static final String PREF_PROBLEM_FIX = "drive_problem_fix";
    static final String FIX_CONNECT = "connect";
    static final String FIX_CHOOSE = "choose";

    /** Quiet period first, so a burst of imports is one run. */
    public static void requestBackup(Context context) {
        SecurityHelper.getAppPrefs(context).edit().putLong(PREF_WANTED, System.currentTimeMillis()).apply();
        enqueueSync(context, ACTION_BACKUP, false);
    }

    /** User tapped "Back up now": skip the quiet period. */
    public static void requestBackupNow(Context context) {
        enqueueSync(context, ACTION_BACKUP, true);
    }

    /** "Sync now", and every start when that's switched on: pull, then push. */
    public static void requestPullThenPush(Context context) {
        enqueueSync(context, ACTION_PULL_PUSH, true);
    }

    /**
     * At app start: a sync if this device does that at every start; otherwise just the backup that
     * something was waiting for and that never got through.
     */
    public static void syncOnStart(Context context) {
        SharedPreferences prefs = SecurityHelper.getAppPrefs(context);
        if (GoogleSignIn.getLastSignedInAccount(context) == null) return;
        if (prefs.getBoolean(PREF_SYNC_ON_START, false)) requestPullThenPush(context);
        else if (SecurityHelper.isAutoSyncEnabled(context)
                && (prefs.contains(PREF_WANTED) || !prefs.contains(CloudSync.PREF_MATCHED))) {
            enqueueSync(context, ACTION_BACKUP, false);
        }
    }

    public static final String PREF_SYNC_ON_START = "vault_sync_on_start";

    /** After a lock change, republish the keyring. Its own queue: it must not cost a waiting backup its place. */
    public static void requestKeyringRepublish(Context context) {
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_KEYRING, ExistingWorkPolicy.REPLACE,
                syncRequest(context, ACTION_REPUBLISH_KEYRING, true));
    }

    /** The Drive sync as it stands: running, waiting or finished. */
    static androidx.lifecycle.LiveData<java.util.List<WorkInfo>> watchSync(Context context) {
        return WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(UNIQUE_SYNC);
    }

    /** What stopped the last sync, or null when it went through. */
    static String problem(Context context) {
        return SecurityHelper.getAppPrefs(context).getString(PREF_PROBLEM, null);
    }

    static String problemFix(Context context) {
        return SecurityHelper.getAppPrefs(context).getString(PREF_PROBLEM_FIX, null);
    }

    /** Found out by a screen before the next run could. */
    static void accessLost(Context context, String text) {
        setProblem(context, text, FIX_CONNECT);
    }

    static void clearProblem(Context context) {
        SecurityHelper.getAppPrefs(context).edit().remove(PREF_PROBLEM).remove(PREF_PROBLEM_FIX).apply();
    }

    private static void setProblem(Context context, String text, String fix) {
        SecurityHelper.getAppPrefs(context).edit().putString(PREF_PROBLEM, text).putString(PREF_PROBLEM_FIX, fix).apply();
    }

    /**
     * One Drive sync at a time. A running one is left to finish (it looks at the end for anything
     * newer, {@link #PREF_WANTED}); one that is waiting, or waiting to try again, is replaced, so
     * an old failure's long delay never holds up a new photo.
     */
    private static void enqueueSync(Context context, String action, boolean immediate) {
        Context app = context.getApplicationContext();
        AppDatabase.IO.execute(() -> {
            WorkManager work = WorkManager.getInstance(app);
            String what = action;
            try {
                java.util.List<WorkInfo> queue = work.getWorkInfosForUniqueWork(UNIQUE_SYNC).get();
                boolean running = false, pulling = false;
                for (WorkInfo info : queue) {
                    running |= info.getState() == WorkInfo.State.RUNNING;
                    pulling |= !info.getState().isFinished() && info.getTags().contains(ACTION_PULL_PUSH);
                }
                if (running) {
                    if (ACTION_PULL_PUSH.equals(action) && !pulling) {
                        work.enqueueUniqueWork(UNIQUE_SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE, syncRequest(app, action, true));
                    }
                    return;
                }
                // A sync still waiting brings things down too; a backup in its place wouldn't.
                if (pulling) what = ACTION_PULL_PUSH;
            } catch (Exception e) {
                SyncLog.failed(app, "Couldn't see the sync queue", e);
            }
            work.enqueueUniqueWork(UNIQUE_SYNC, ExistingWorkPolicy.REPLACE, syncRequest(app, what, immediate));
        });
    }

    private static OneTimeWorkRequest syncRequest(Context context, String action, boolean immediate) {
        return syncRequest(context, action, immediate, DEBOUNCE_SECONDS);
    }

    private static OneTimeWorkRequest syncRequest(Context context, String action, boolean immediate, long delaySeconds) {
        OneTimeWorkRequest.Builder builder = new OneTimeWorkRequest.Builder(SyncWorker.class)
                .setInputData(new Data.Builder().putString(KEY_ACTION, action).build())
                .addTag(action)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(SecurityHelper.isSyncWifiOnly(context)
                                ? NetworkType.UNMETERED : NetworkType.CONNECTED)
                        .build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS);
        if (!immediate) builder.setInitialDelay(delaySeconds, TimeUnit.SECONDS);
        return builder.build();
    }

    /** Writes a .bak to a SAF document uri or a file path. */
    public static UUID startLocalBackup(Context context, String target) {
        return startJob(context, new Data.Builder()
                .putString(KEY_ACTION, ACTION_LOCAL_BACKUP)
                .putString(KEY_TARGET, target).build(), null, false);
    }

    public static UUID startLocalRestore(Context context, Uri backup, String password, boolean replaceLocal) {
        return startJob(context, new Data.Builder()
                .putString(KEY_ACTION, ACTION_LOCAL_RESTORE)
                .putString(KEY_TARGET, backup.toString())
                .putBoolean(KEY_REPLACE_LOCAL, replaceLocal).build(), password, false);
    }

    /** Reads a .bak end to end without restoring anything; see {@link BackupManager#verify}. */
    public static UUID startBackupCheck(Context context, Uri backup, String password) {
        return startJob(context, new Data.Builder()
                .putString(KEY_ACTION, ACTION_CHECK_BACKUP)
                .putString(KEY_TARGET, backup.toString()).build(), password, false);
    }

    public static UUID startDriveRestore(Context context, String snapshotId, String password,
                                         boolean replaceLocal) {
        return startJob(context, new Data.Builder()
                .putString(KEY_ACTION, ACTION_DRIVE_RESTORE)
                .putString(KEY_SNAPSHOT_ID, snapshotId)
                .putBoolean(KEY_REPLACE_LOCAL, replaceLocal).build(), password, true);
    }

    private static UUID startJob(Context context, Data input, String password, boolean needsNetwork) {
        OneTimeWorkRequest.Builder builder = new OneTimeWorkRequest.Builder(SyncWorker.class)
                .setInputData(input);
        if (needsNetwork) {
            builder.setConstraints(new Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED).build());
        }
        OneTimeWorkRequest request = builder.build();
        if (password != null) SECRETS.put(request.getId(), password);
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_JOB, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
        return request.getId();
    }

    // ======================================================================= run

    @NonNull
    @Override
    public Result doWork() {
        String action = getInputData().getString(KEY_ACTION);
        try {
            if (ACTION_LOCAL_BACKUP.equals(action)) return runLocalBackup();
            if (ACTION_LOCAL_RESTORE.equals(action)) return runLocalRestore();
            if (ACTION_DRIVE_RESTORE.equals(action)) return runDriveRestore();
            if (ACTION_CHECK_BACKUP.equals(action)) return runBackupCheck();
            return runDriveSync(action);
        } finally {
            SECRETS.remove(getId());
            CloudSync.clearStaging(getApplicationContext());
        }
    }

    private Result runDriveSync(String action) {
        Context context = getApplicationContext();
        GoogleSignInAccount account = GoogleSignIn.getLastSignedInAccount(context);
        if (account == null) {
            SyncLog.line(context, "! No Google account is connected");
            return stopped("Connect Google Drive to back up.", FIX_CONNECT);
        }

        long started = System.currentTimeMillis();
        CloudSync sync = new CloudSync(context, account);
        SyncLog.line(context, "Start: " + action + (getRunAttemptCount() > 0 ? ", try " + (getRunAttemptCount() + 1) : "")
                + (SecurityHelper.isSyncWifiOnly(context) ? ", Wi-Fi only" : ""));
        try {
            if (ACTION_REPUBLISH_KEYRING.equals(action)) {
                sync.republishKeyring();
                return Result.success();
            }
            if (ACTION_TIDY.equals(action)) {
                try {
                    sync.tidy();
                    SyncLog.line(context, "Tidied in " + CloudSync.seconds(started) + ", " + sync.requests() + " requests");
                } catch (Exception e) {
                    SyncLog.failed(context, "Not tidied this time", e); // Nothing the person has to know or do.
                }
                return Result.success();
            }
            if (ACTION_PULL_PUSH.equals(action)) {
                sync.pullThenPush(cloudProgress("Syncing"));
            } else {
                CloudSync.Plan plan = sync.plan();
                if (plan.needsChoice) {
                    // Never guess here: choosing wrong is what used to delete the whole backup.
                    SyncLog.line(context, "! This phone and Drive don't match; waiting for a choice");
                    return stopped("This phone and Google Drive hold different items.", FIX_CHOOSE);
                }
                sync.backup(plan, CloudSync.Resolution.MERGE, cloudProgress("Syncing"));
            }
            SyncLog.line(context, "Done in " + CloudSync.seconds(started) + ", " + sync.requests() + " requests ("
                    + sync.laps() + ")");
            if (CloudSync.tidyIsDue(context)) {
                WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_TIDY, ExistingWorkPolicy.KEEP,
                        syncRequest(context, ACTION_TIDY, false, TIDY_AFTER_SECONDS));
            }
            if (sync.failedItems > 0) {
                setProblem(context, sync.failedItems + (sync.failedItems == 1 ? " item" : " items")
                        + " couldn't be synced. The rest is safe.", null);
            } else {
                clearProblem(context);
            }
            followUp(context, started);
            return Result.success();
        } catch (DriveStore.AuthException e) {
            SyncLog.failed(context, "Google refused access", e);
            return stopped(e.getMessage(), FIX_CONNECT);
        } catch (DriveStore.QuotaException e) {
            SyncLog.failed(context, "Out of space", e);
            return stopped(e.getMessage(), null);
        } catch (VaultCrypto.WrongPasswordException e) {
            // The Drive backup is under another installation's key: unlocking it is a question
            // for the person, asked from Settings, never guessed here.
            SyncLog.failed(context, "The backup is under another key", e);
            return stopped("Your Drive backup needs unlocking. Use Backup file, Restore, Recover from the cloud.", null);
        } catch (IOException e) {
            if (isStopped()) {
                SyncLog.line(context, "Stopped after " + CloudSync.seconds(started) + "; it will go on from there");
                return Result.retry();
            }
            SyncLog.failed(context, "Stopped after " + CloudSync.seconds(started) + ", will try again", e);
            setProblem(context, "Couldn't reach Google Drive. It will try again by itself.", null);
            return Result.retry();
        } catch (Exception e) {
            SyncLog.failed(context, "Failed after " + CloudSync.seconds(started), e);
            return stopped("The backup didn't finish. The sync log says why.", null);
        }
    }

    private Result stopped(String text, String fix) {
        setProblem(getApplicationContext(), text, fix);
        return Result.failure(message(text));
    }

    /** Something changed while this ran: one more after it. Otherwise nothing is waiting any more. */
    private void followUp(Context context, long started) {
        SharedPreferences prefs = SecurityHelper.getAppPrefs(context);
        if (prefs.getLong(PREF_WANTED, 0) < started) {
            prefs.edit().remove(PREF_WANTED).apply();
            return;
        }
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_SYNC, ExistingWorkPolicy.APPEND_OR_REPLACE,
                syncRequest(context, ACTION_BACKUP, false));
    }

    private Result runLocalBackup() {
        Context context = getApplicationContext();
        String target = getInputData().getString(KEY_TARGET);
        notifyProgress("Saving backup", 0, 0, true);
        try {
            BackupManager.Result result;
            try (OutputStream out = openTarget(context, target)) {
                result = BackupManager.create(context, out, jobProgress("Saving backup"));
            }
            // Read the file back, decrypting every byte. A backup is only reported as saved
            // once it has been proven to restore.
            notifyProgress("Verifying backup", 0, 0, true);
            BackupManager.Result checked;
            try (InputStream in = openForReading(context, target)) {
                checked = BackupManager.verify(context, in, -1, password(), jobProgress("Verifying backup"));
            }
            if (checked.items != result.items) {
                throw new IOException("The saved file holds " + checked.items + " of " + result.items + " items");
            }
            notifyDone("Backup saved and verified",
                    result.items + " items · " + GallerySettingsActivity.formatBytes(result.bytes));
            return Result.success(message("Backup saved and verified · " + result.items + " items"));
        } catch (CancellationException e) {
            discardTarget(context, target);
            return Result.failure(message("Backup cancelled"));
        } catch (Exception e) {
            Log.e(TAG, "Local backup failed", e);
            discardTarget(context, target);
            notifyDone("Backup failed", readable(e));
            return Result.failure(message("Backup failed: " + readable(e)));
        }
    }

    private Result runLocalRestore() {
        Context context = getApplicationContext();
        Uri uri = Uri.parse(getInputData().getString(KEY_TARGET));
        notifyProgress("Restoring backup", 0, 0, true);
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Could not open that file");
            try (InputStream in = new BufferedInputStream(raw, 64 * 1024)) {
                BackupManager.Result result = BackupManager.restore(context, in, sizeOf(context, uri),
                        password(), getInputData().getBoolean(KEY_REPLACE_LOCAL, false),
                        jobProgress("Restoring backup"));
                notifyDone("Backup restored", result.items + " items added");
                return Result.success(message("Restored " + result.items + " items"));
            }
        } catch (VaultCrypto.WrongPasswordException e) {
            return Result.failure(new Data.Builder().putBoolean(RESULT_WRONG_PASSWORD, true).build());
        } catch (CancellationException e) {
            return Result.failure(message("Restore cancelled"));
        } catch (Exception e) {
            Log.e(TAG, "Local restore failed", e);
            notifyDone("Restore failed", readable(e));
            return Result.failure(message("Restore failed: " + readable(e)));
        }
    }

    private Result runBackupCheck() {
        Context context = getApplicationContext();
        Uri uri = Uri.parse(getInputData().getString(KEY_TARGET));
        notifyProgress("Checking backup", 0, 0, true);
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("Could not open that file");
            try (InputStream in = new BufferedInputStream(raw, 64 * 1024)) {
                BackupManager.Result result = BackupManager.verify(context, in, sizeOf(context, uri), password(),
                        jobProgress("Checking backup"));
                String summary = result.items + " items, " + GallerySettingsActivity.formatBytes(result.bytes);
                notifyDone("Backup checked: it's good", summary);
                return Result.success(message(summary));
            }
        } catch (VaultCrypto.WrongPasswordException e) {
            return Result.failure(new Data.Builder().putBoolean(RESULT_WRONG_PASSWORD, true).build());
        } catch (CancellationException e) {
            return Result.failure(message("Check cancelled"));
        } catch (Exception e) {
            Log.e(TAG, "Backup check failed", e);
            notifyDone("This backup has a problem", readable(e));
            return Result.failure(new Data.Builder().putBoolean(RESULT_DAMAGED, true)
                    .putString(RESULT_MESSAGE, readable(e)).build());
        }
    }

    private Result runDriveRestore() {
        Context context = getApplicationContext();
        GoogleSignInAccount account = GoogleSignIn.getLastSignedInAccount(context);
        if (account == null) return Result.failure(message("Connect Google Drive first."));
        notifyProgress("Restoring from Drive", 0, 0, true);
        try {
            new CloudSync(context, account).restore(getInputData().getString(KEY_SNAPSHOT_ID),
                    getInputData().getBoolean(KEY_REPLACE_LOCAL, false), password(),
                    cloudProgress("Restoring from Drive"));
            notifyDone("Restored from Google Drive", "Everything is back on this phone");
            return Result.success(message("Restored from Drive"));
        } catch (VaultCrypto.WrongPasswordException e) {
            return Result.failure(new Data.Builder().putBoolean(RESULT_WRONG_PASSWORD, true)
                    .putString(RESULT_MESSAGE, e.getMessage()).build());
        } catch (CancellationException e) {
            return Result.failure(message("Restore cancelled"));
        } catch (Exception e) {
            Log.e(TAG, "Drive restore failed", e);
            String text = SyncChoiceActivity.readable(e);
            notifyDone("Restore incomplete", text);
            return Result.failure(message(text));
        }
    }

    /** The password handed over in memory, or the main vault's lock as the natural first try. */
    private String password() {
        String given = SECRETS.get(getId());
        if (given != null) return given;
        VaultEntity main = AppDatabase.getInstance(getApplicationContext()).vaultDao().getMainVault();
        return main == null ? "" : main.getLockValue();
    }

    // ================================================================= progress

    private BackupManager.Progress jobProgress(String title) {
        return new BackupManager.Progress() {
            private long lastPublish;

            @Override
            public void update(long done, long total, String stage) {
                long now = System.currentTimeMillis();
                if (done >= total || now - lastPublish >= 250) {
                    lastPublish = now;
                    publish(stage, -1, -1, done, total);
                }
                notifyProgress(title, done, total, false);
            }

            @Override
            public boolean isStopped() {
                return SyncWorker.this.isStopped();
            }
        };
    }

    private CloudSync.Progress cloudProgress(String title) {
        return new CloudSync.Progress() {
            // Progress data is replaced wholesale, so a stage update repeats the last figures.
            private int lastDone = -1, lastTotal = -1;
            private long lastBytes = -1, lastBytesTotal = -1;

            @Override
            public void onStage(String stage) {
                publish(stage, lastDone, lastTotal, lastBytes, lastBytesTotal);
            }

            @Override
            public void onItem(int done, int total, long bytesDone, long bytesTotal) {
                lastDone = done;
                lastTotal = total;
                lastBytes = bytesDone;
                lastBytesTotal = bytesTotal;
                publish(null, done, total, bytesDone, bytesTotal);
                notifyProgress(title, bytesTotal > 0 ? bytesDone : done,
                        bytesTotal > 0 ? bytesTotal : total, false);
            }

            @Override
            public boolean isStopped() {
                return SyncWorker.this.isStopped();
            }
        };
    }

    private void publish(String stage, int done, int total, long bytesDone, long bytesTotal) {
        Data.Builder data = new Data.Builder()
                .putInt(PROGRESS_DONE, done).putInt(PROGRESS_TOTAL, total)
                .putLong(PROGRESS_BYTES_DONE, bytesDone).putLong(PROGRESS_BYTES_TOTAL, bytesTotal);
        if (stage != null) data.putString(PROGRESS_STAGE, stage);
        setProgressAsync(data.build());
    }

    /**
     * The ongoing notification, which is also what lifts the ten-minute limit. Best effort:
     * Android 12+ refuses foreground starts from the background in some states, and every
     * job here checkpoints or restarts cleanly without it.
     */
    private void notifyProgress(String title, long done, long total, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotified < NOTIFY_INTERVAL_MS) return;
        lastNotified = now;
        Context context = getApplicationContext();
        ensureChannels(context);

        int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
        String text = total > 0
                ? GallerySettingsActivity.formatBytes(done) + " of " + GallerySettingsActivity.formatBytes(total)
                + "  ·  " + percent + "%"
                : "Preparing…";
        PendingIntent cancel = WorkManager.getInstance(context).createCancelPendingIntent(getId());
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, percent, total <= 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setContentIntent(openApp(context))
                .addAction(0, "Cancel", cancel)
                .build();
        try {
            ForegroundInfo info = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? new ForegroundInfo(NOTIFICATION_PROGRESS, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    : new ForegroundInfo(NOTIFICATION_PROGRESS, notification);
            setForegroundAsync(info);
        } catch (Exception e) {
            Log.i(TAG, "Running without foreground promotion", e);
        }
    }

    /** A dismissible notice when a long job ends, since the user has probably left. */
    private void notifyDone(String title, String text) {
        Context context = getApplicationContext();
        ensureChannels(context);
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_DONE,
                    new NotificationCompat.Builder(context, CHANNEL_DONE)
                            .setSmallIcon(android.R.drawable.stat_sys_download_done)
                            .setContentTitle(title)
                            .setContentText(text)
                            .setAutoCancel(true)
                            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                            .setContentIntent(openApp(context))
                            .build());
        } catch (SecurityException noPermission) {
            // POST_NOTIFICATIONS was declined; the screen still shows the result.
        }
    }

    private static PendingIntent openApp(Context context) {
        // Opens the notes list, never the vault: the notification may be tapped by anyone.
        return PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void ensureChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_DONE) != null) return;
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Backup progress",
                NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(CHANNEL_DONE, "Backup results",
                NotificationManager.IMPORTANCE_DEFAULT));
    }

    // ================================================================== helpers

    private static OutputStream openTarget(Context context, String target) throws IOException {
        if (target.startsWith("content://")) {
            OutputStream out = context.getContentResolver().openOutputStream(Uri.parse(target), "wt");
            if (out == null) throw new IOException("Could not write there");
            return new BufferedOutputStream(out, 64 * 1024);
        }
        File file = new File(target);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new IOException("Could not create " + parent);
        return new BufferedOutputStream(new FileOutputStream(file), 64 * 1024);
    }

    private static InputStream openForReading(Context context, String target) throws IOException {
        if (target.startsWith("content://")) {
            InputStream in = context.getContentResolver().openInputStream(Uri.parse(target));
            if (in == null) throw new IOException("Could not read the backup back");
            return new BufferedInputStream(in, 64 * 1024);
        }
        return new BufferedInputStream(new FileInputStream(target), 64 * 1024);
    }

    /** Removes a half-written backup, so a cancelled or failed one is never mistaken for good. */
    private static void discardTarget(Context context, String target) {
        try {
            if (target.startsWith("content://")) {
                DocumentsContract.deleteDocument(context.getContentResolver(), Uri.parse(target));
            } else if (!new File(target).delete()) {
                Log.w(TAG, "Could not remove the partial backup");
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not remove the partial backup", e);
        }
    }

    private static long sizeOf(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
            // Unknown size: progress becomes indeterminate.
        }
        return -1;
    }

    private static String readable(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static Data message(String text) {
        return new Data.Builder().putString(RESULT_MESSAGE, text == null ? "Backup failed." : text).build();
    }

    // =================================================================== watching

    /** What a screen does when the job it started finishes while it is still showing. */
    public interface Watcher {
        void onFinished(WorkInfo info);
    }

    /**
     * Shows a job's live progress in a dialog the user can send to the background: a label in the
     * corner of this screen, which opens it again. Leaving the screen changes nothing either: the
     * job carries on with its notification.
     */
    public static void watch(AppCompatActivity activity, UUID id, String title, Watcher watcher) {
        float density = activity.getResources().getDisplayMetrics().density;
        int pad = Math.round(24 * density);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, Math.round(8 * density), pad, 0);
        LinearProgressIndicator bar = new LinearProgressIndicator(activity);
        bar.setIndeterminate(true);
        bar.setTrackCornerRadius(Math.round(3 * density));
        box.addView(bar);

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage("Starting…")
                .setView(box)
                .setPositiveButton("Do in background", null)
                .setNegativeButton("Cancel", (d, w) -> WorkManager.getInstance(activity).cancelWorkById(id))
                .setCancelable(false)
                .show();

        TextView label = cornerLabel(activity, title);
        label.setOnClickListener(v -> {
            label.setVisibility(View.GONE);
            dialog.show();
        });
        dialog.setOnDismissListener(d -> label.setVisibility(View.VISIBLE));

        WorkManager.getInstance(activity).getWorkInfoByIdLiveData(id).observe(activity, info -> {
            if (info == null) return;
            Data p = info.getProgress();
            long done = p.getLong(PROGRESS_BYTES_DONE, -1), total = p.getLong(PROGRESS_BYTES_TOTAL, -1);
            String stage = p.getString(PROGRESS_STAGE);
            if (total > 0 && done >= 0) {
                bar.setIndeterminate(false);
                bar.setProgressCompat((int) Math.min(100, done * 100 / total), true);
                label.setText(title + "  ·  " + Math.min(100, done * 100 / total) + "%");
                dialog.setMessage((stage == null ? "" : stage + "\n")
                        + GallerySettingsActivity.formatBytes(done) + " of " + GallerySettingsActivity.formatBytes(total));
            } else if (stage != null) {
                dialog.setMessage(stage);
            }
            if (info.getState().isFinished()) {
                dialog.setOnDismissListener(null);
                if (dialog.isShowing()) dialog.dismiss();
                if (label.getParent() != null) ((ViewGroup) label.getParent()).removeView(label);
                watcher.onFinished(info);
            }
        });
    }

    /** Bottom right of {@code activity}, hidden until its job goes to the background. */
    private static TextView cornerLabel(AppCompatActivity activity, String title) {
        float density = activity.getResources().getDisplayMetrics().density;
        TextView label = new TextView(activity);
        label.setText(title);
        label.setTextColor(activity.getColor(R.color.text_primary));
        label.setTextSize(14);
        label.setPadding(Math.round(16 * density), Math.round(14 * density), Math.round(16 * density), Math.round(14 * density));
        GradientDrawable back = new GradientDrawable();
        back.setColor(activity.getColor(R.color.app_surface));
        back.setCornerRadius(12 * density);
        back.setStroke(Math.round(density), activity.getColor(R.color.divider));
        label.setBackground(back);
        label.setElevation(6 * density);
        label.setVisibility(View.GONE);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        int margin = Math.round(20 * density);
        at.setMargins(margin, margin, margin, margin);
        ((ViewGroup) activity.findViewById(android.R.id.content)).addView(label, at);
        return label;
    }
}
