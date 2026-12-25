package org.flexstudios.notes.plus;

import javafx.application.Platform;

import java.util.concurrent.CancellationException;

/**
 * What changed in the gallery goes to its Drive backup when its vault is left, by itself: its key is only
 * at hand then, and stays in memory until this ends ({@link Vault#working}). Only with Drive connected, and
 * only when something differs from what the last backup carried. {@link Background} keeps Notes+ running for it.
 */
final class VaultSync {

    private VaultSync() {}

    /** Seconds before another try; after the last, the next visit to the gallery sends the rest. */
    private static final int[] WAITS = {15, 30, 60, 120};

    private static volatile boolean running, stop;
    private static volatile String message = "", trouble;
    private static volatile double progress = -1;

    static boolean running() {
        return running;
    }

    /** How far it is, 0 to 1, or -1 when that can't be said. */
    static double progress() {
        return progress;
    }

    static String message() {
        return message;
    }

    /** Why the last one gave up, or null. */
    static String trouble() {
        return trouble;
    }

    /** Quitting without waiting: it ends after the file it's on. */
    static void stop() {
        stop = true;
    }

    /** The open vault is being left. On the FX thread, while its key is still here. */
    static void leaving() {
        if (running || CloudBackup.working() || !CloudBackup.connected()) return;
        running = true;
        stop = false;
        trouble = null;
        progress = -1;
        message = "";
        Vault.working(true);
        Thread t = new Thread(VaultSync::work, "vault-sync-leaving");
        t.setDaemon(true);
        t.start();
    }

    private static void work() {
        try {
            if (!CloudBackup.changed()) return;
            AppLog.info("[VAULT-SYNC] Something changed; backing up");
            for (int attempt = 0; ; attempt++) {
                try {
                    CloudBackup.backup(null, new Backup.Progress() {
                        @Override
                        public void update(long done, long total, String text) {
                            message = text;
                            progress = total > 0 ? (double) done / total : -1;
                        }

                        @Override
                        public boolean stopped() {
                            return stop;
                        }
                    });
                    AppLog.info("[VAULT-SYNC] Done");
                    return;
                } catch (CancellationException e) {
                    return;
                } catch (Drive.AuthException | Drive.QuotaException | Backup.WrongPassword needsAPerson) {
                    throw needsAPerson;
                } catch (java.io.IOException network) {
                    if (attempt >= WAITS.length) throw network;
                    message = "Waiting for the connection";
                    progress = -1;
                    for (int s = 0; s < WAITS[attempt] && !stop; s++) Thread.sleep(1000);
                    if (stop) return;
                }
            }
        } catch (Exception e) {
            trouble = e.getMessage() == null ? "Couldn't reach Google Drive" : e.getMessage();
            System.getLogger("VaultSync").log(System.Logger.Level.WARNING, "The vault's sync didn't finish", e);
        } finally {
            Platform.runLater(() -> {
                running = false;
                Vault.working(false);
            });
        }
    }
}
