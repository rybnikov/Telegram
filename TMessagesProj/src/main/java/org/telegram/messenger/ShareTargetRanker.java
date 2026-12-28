package org.telegram.messenger;

import android.os.SystemClock;
import android.text.TextUtils;

import androidx.collection.LongSparseArray;

import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLitePreparedStatement;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

class ShareTargetRanker extends BaseController {

    private static final String TABLE_NAME = "share_hints_v1";
    private static final String BOOTSTRAP_PREF_KEY = "share_ranker_bootstrap_v1";

    private static final double SHARE_EVENT_WEIGHT = 1.0;
    private static final double SEND_EVENT_WEIGHT = 0.30;
    private static final double LONG_TERM_SEND_WEIGHT = 0.45;
    private static final double SHORT_TERM_OPEN_WEIGHT = 0.60;
    private static final double SHORT_TERM_SEND_WEIGHT = 0.25;
    private static final double SHORT_TERM_SESSION_OPEN_WEIGHT = 0.15;
    // Server hints lag behind and ignore what this device knows, so they only fill free slots.
    private static final double REMOTE_WEIGHT = 0.05;
    private static final double SHARE_WEIGHT = 0.50;
    private static final double SESSION_ALPHA_BASE = 0.15;
    private static final double SESSION_ALPHA_OPEN_BONUS = 0.20;
    private static final double SESSION_ALPHA_SEND_BONUS = 0.20;
    private static final double SESSION_ALPHA_MAX = 0.60;
    private static final double SESSION_SEND_NORMALIZER = 2.0;
    private static final double SESSION_OPEN_NORMALIZER = 3.0;
    private static final int SHARE_HALF_LIFE = 7 * 24 * 60 * 60;
    private static final int SEND_HALF_LIFE = 14 * 24 * 60 * 60;
    private static final int SESSION_WINDOW = 30 * 60;
    private static final int OPEN_DECAY_WINDOW = 10 * 60;
    private static final int SESSION_GATE_WINDOW = 10 * 60;
    private static final int SESSION_GATE_HALF_LIFE = 30 * 60;
    // Outweighs a chat used heavily every day right after a send, and is gone the next day.
    private static final double RECENT_SEND_WEIGHT = 6.0;
    private static final int RECENT_SEND_DECAY_WINDOW = 3 * 60 * 60;
    // Shares are recorded when the upload finishes, so this must outlast a large video.
    private static final int PENDING_SHARE_TTL = 10 * 60;
    private static final int DAY = 24 * 60 * 60;
    private static final int HISTORY_LOOKBACK = 30 * DAY;
    private static final int HISTORY_DECAY_WINDOW = 5 * DAY;
    private static final int HISTORY_FULL_DAY_MESSAGES = 20;
    private static final double HISTORY_ACTIVE_DAY_WEIGHT = 0.40;
    private static final long HISTORY_REFRESH_INTERVAL = 30 * 60 * 1000L;
    private static final int REMOTE_HINT_WEIGHTED_LIMIT = 20;
    private static final int BOOTSTRAP_LIMIT = 64;
    private static final int BOOTSTRAP_LOOKBACK = 30 * 24 * 60 * 60;

    private static final History NO_HISTORY = new History(0, 0);

    private final Object sync = new Object();
    private final LongSparseArray<Entry> entries = new LongSparseArray<>();
    private final LongSparseArray<Long> pendingShare = new LongSparseArray<>();

    /** Activity per dialog from messages the user sent from any device. */
    private HashMap<Long, History> history = new HashMap<>();
    private long historyLoadTime;
    private final ArrayList<Runnable> onLoaded = new ArrayList<>();

    private boolean loaded;
    private boolean loading;
    private volatile boolean tableReady;

    ShareTargetRanker(int currentAccount) {
        super(currentAccount);
    }

    public void markPendingShare(long dialogId) {
        if (!isEligibleDialogId(dialogId)) {
            return;
        }
        synchronized (sync) {
            pendingShare.put(dialogId, (long) now());
        }
    }

    public void markPendingShare(LongSparseArray<TLRPC.Dialog> dialogs) {
        if (dialogs == null) {
            return;
        }
        for (int i = 0; i < dialogs.size(); i++) {
            markPendingShare(dialogs.keyAt(i));
        }
    }

    public void recordDialogOpened(long dialogId) {
        if (!isEligibleDialogId(dialogId)) {
            return;
        }
        ensureLoaded();
        Entry snapshot;
        int now = now();
        synchronized (sync) {
            Entry entry = obtainEntryLocked(dialogId);
            resetSessionIfStale(entry, now);
            entry.lastOpenDate = now;
            entry.sessionOpenCount = Math.min(entry.sessionOpenCount + 1, 12);
            entry.lastSessionActivityDate = now;
            snapshot = entry.copy();
        }
        persist(snapshot);
    }

    public boolean recordSuccessfulSend(long dialogId) {
        if (!isEligibleDialogId(dialogId)) {
            return false;
        }
        ensureLoaded();
        Entry snapshot;
        boolean shareEvent;
        int now = now();
        synchronized (sync) {
            Entry entry = obtainEntryLocked(dialogId);
            resetSessionIfStale(entry, now);
            shareEvent = consumePendingShareLocked(dialogId, now);
            if (shareEvent) {
                entry.shareScore = decay(entry.shareScore, entry.lastShareDate, SHARE_HALF_LIFE, now) + SHARE_EVENT_WEIGHT;
                entry.lastShareDate = now;
            } else {
                entry.sendScore = decay(entry.sendScore, entry.lastSendDate, SEND_HALF_LIFE, now) + SEND_EVENT_WEIGHT;
                entry.lastSendDate = now;
            }
            entry.sessionSendCount = Math.min(entry.sessionSendCount + 1, 12);
            entry.lastSessionActivityDate = now;
            snapshot = entry.copy();
        }
        persist(snapshot);
        return shareEvent;
    }

    /** Runs the callback once local signals are in memory: inline if they already are, else on the UI thread. */
    public void runWhenLoaded(Runnable callback) {
        synchronized (sync) {
            if (!loaded || isHistoryStaleLocked()) {
                onLoaded.add(callback);
                callback = null;
            }
        }
        if (callback != null) {
            callback.run();
        } else {
            ensureLoaded();
        }
    }

    /**
     * @param includeOpens count recently opened chats. Leave off for rankings that outlive the
     *                     session, such as published system shortcuts.
     */
    public ArrayList<RankedDialog> getTopDialogs(int limit, List<TLRPC.TL_topPeer> remoteHints, boolean includeOpens) {
        ensureLoaded();
        if (limit <= 0) {
            return new ArrayList<>();
        }
        int now = now();
        HashMap<Long, Double> remoteScores = buildRemoteScores(remoteHints);
        HashSet<Long> candidates = new HashSet<>();
        HashMap<Long, History> historyScores;
        synchronized (sync) {
            historyScores = history;
            pruneExpiredPendingSharesLocked(now);
            for (int i = 0; i < entries.size(); i++) {
                candidates.add(entries.keyAt(i));
            }
        }
        candidates.addAll(remoteScores.keySet());
        candidates.addAll(historyScores.keySet());

        ArrayList<RankedDialog> rankedDialogs = new ArrayList<>();
        for (Long did : candidates) {
            Entry entry;
            synchronized (sync) {
                entry = entries.get(did);
                if (entry != null) {
                    entry = entry.copy();
                }
            }
            double score = computeScore(entry, historyScores.isEmpty() ? null : historyScores.getOrDefault(did, NO_HISTORY), remoteScores.getOrDefault(did, 0.0), now, includeOpens);
            if (score <= 0) {
                continue;
            }
            int lastShare = entry != null ? entry.lastShareDate : 0;
            int lastSend = entry != null ? entry.lastSendDate : 0;
            rankedDialogs.add(new RankedDialog(did, score, lastShare, lastSend));
        }

        if (rankedDialogs.isEmpty() && remoteHints != null) {
            ArrayList<RankedDialog> fallback = new ArrayList<>();
            for (TLRPC.TL_topPeer remoteHint : remoteHints) {
                long did = MessageObject.getPeerId(remoteHint.peer);
                if (!isEligibleDialogId(did)) {
                    continue;
                }
                fallback.add(new RankedDialog(did, remoteScores.getOrDefault(did, remoteHint.rating), 0, 0));
                if (fallback.size() == limit) {
                    break;
                }
            }
            return fallback;
        }

        Collections.sort(rankedDialogs, (left, right) -> {
            int result = Double.compare(right.score, left.score);
            if (result != 0) {
                return result;
            }
            result = Integer.compare(right.lastShare, left.lastShare);
            if (result != 0) {
                return result;
            }
            result = Integer.compare(right.lastSend, left.lastSend);
            if (result != 0) {
                return result;
            }
            return Long.compare(left.dialogId, right.dialogId);
        });

        if (rankedDialogs.size() > limit) {
            return new ArrayList<>(rankedDialogs.subList(0, limit));
        }
        return rankedDialogs;
    }

    private boolean isHistoryStaleLocked() {
        return SystemClock.elapsedRealtime() - historyLoadTime > HISTORY_REFRESH_INTERVAL;
    }

    private void ensureLoaded() {
        boolean loadEntries;
        synchronized (sync) {
            if (loading || loaded && !isHistoryStaleLocked()) {
                return;
            }
            loading = true;
            loadEntries = !loaded;
        }
        getMessagesStorage().getStorageQueue().postRunnable(() -> {
            ArrayList<Entry> loadedEntries = new ArrayList<>();
            ArrayList<TLRPC.User> users = new ArrayList<>();
            ArrayList<TLRPC.Chat> chats = new ArrayList<>();
            HashMap<Long, History> loadedHistory = null;
            try {
                if (loadEntries) {
                    ensureTable();
                    SQLiteCursor cursor = getMessagesStorage().getDatabase().queryFinalized("SELECT did, share_score, send_score, last_share_date, last_send_date, last_open_date, session_open_count, session_send_count, last_session_activity_date FROM " + TABLE_NAME);
                    while (cursor.next()) {
                        Entry entry = new Entry(cursor.longValue(0));
                        entry.shareScore = cursor.doubleValue(1);
                        entry.sendScore = cursor.doubleValue(2);
                        entry.lastShareDate = cursor.intValue(3);
                        entry.lastSendDate = cursor.intValue(4);
                        entry.lastOpenDate = cursor.intValue(5);
                        entry.sessionOpenCount = cursor.intValue(6);
                        entry.sessionSendCount = cursor.intValue(7);
                        entry.lastSessionActivityDate = cursor.intValue(8);
                        loadedEntries.add(entry);
                    }
                    cursor.dispose();
                    if (loadedEntries.isEmpty() && !getMainPrefs().getBoolean(BOOTSTRAP_PREF_KEY, false)) {
                        loadedEntries = bootstrapEntries();
                        if (!loadedEntries.isEmpty()) {
                            for (Entry entry : loadedEntries) {
                                persistInternal(entry);
                            }
                        }
                        getMainPrefs().edit().putBoolean(BOOTSTRAP_PREF_KEY, true).apply();
                    }
                }
                loadedHistory = loadHistory();
                HashSet<Long> dialogIds = new HashSet<>(loadedHistory.keySet());
                for (int i = 0; i < loadedEntries.size(); i++) {
                    dialogIds.add(loadedEntries.get(i).dialogId);
                }
                loadPeers(dialogIds, users, chats);
            } catch (Exception e) {
                FileLog.e(e);
            }
            ArrayList<Entry> finalLoadedEntries = loadedEntries;
            HashMap<Long, History> finalLoadedHistory = loadedHistory;
            AndroidUtilities.runOnUIThread(() -> {
                // Ranked chats missing from memory would be dropped as not shareable.
                getMessagesController().putUsers(users, true);
                getMessagesController().putChats(chats, true);
                ArrayList<Runnable> callbacks;
                synchronized (sync) {
                    for (int i = 0; i < finalLoadedEntries.size(); i++) {
                        Entry loadedEntry = finalLoadedEntries.get(i);
                        Entry existing = entries.get(loadedEntry.dialogId);
                        if (existing == null) {
                            entries.put(loadedEntry.dialogId, loadedEntry);
                        } else {
                            existing.mergeFrom(loadedEntry);
                        }
                    }
                    if (finalLoadedHistory != null) {
                        history = finalLoadedHistory;
                    }
                    historyLoadTime = SystemClock.elapsedRealtime();
                    loaded = true;
                    loading = false;
                    callbacks = new ArrayList<>(onLoaded);
                    onLoaded.clear();
                }
                for (int i = 0; i < callbacks.size(); i++) {
                    callbacks.get(i).run();
                }
            });
        });
    }

    private void loadPeers(HashSet<Long> dialogIds, ArrayList<TLRPC.User> users, ArrayList<TLRPC.Chat> chats) throws Exception {
        ArrayList<Long> userIds = new ArrayList<>();
        ArrayList<Long> chatIds = new ArrayList<>();
        for (long dialogId : dialogIds) {
            if (DialogObject.isUserDialog(dialogId)) {
                userIds.add(dialogId);
            } else {
                chatIds.add(-dialogId);
            }
        }
        if (!userIds.isEmpty()) {
            getMessagesStorage().getUsersInternal(userIds, users);
        }
        if (!chatIds.isEmpty()) {
            getMessagesStorage().getChatsInternal(TextUtils.join(",", chatIds), chats);
        }
    }

    // Live events miss most messages sent from other devices: they arrive batched and count once.
    private HashMap<Long, History> loadHistory() throws Exception {
        HashMap<Long, History> result = new HashMap<>();
        int now = now();
        int cutoff = now - HISTORY_LOOKBACK;
        // The unary plus keeps SQLite on the covering (uid, out, ...) index instead of reading messages.
        SQLiteCursor cursor = getMessagesStorage().getDatabase().queryFinalized(String.format(Locale.US,
                "SELECT m.uid, COUNT(*), MAX(m.date) FROM dialogs d CROSS JOIN messages_v2 m ON m.uid = d.did AND m.out = 1 " +
                        "WHERE d.date >= %1$d AND +m.date >= %1$d GROUP BY m.uid, (%2$d - m.date) / %3$d",
                cutoff, now, DAY));
        try {
            while (cursor.next()) {
                long dialogId = cursor.longValue(0);
                if (isEligibleDialogId(dialogId)) {
                    int lastSend = cursor.intValue(2);
                    History previous = result.getOrDefault(dialogId, NO_HISTORY);
                    result.put(dialogId, new History(
                            previous.score + computeActiveDay(cursor.intValue(1), now - lastSend),
                            Math.max(previous.lastSend, lastSend)));
                }
            }
        } finally {
            cursor.dispose();
        }
        return result;
    }

    /** Talking on many days matters more than sending many messages on one of them. */
    static double computeActiveDay(int messages, int age) {
        double volume = Math.min(1.0, Math.log1p(messages) / Math.log1p(HISTORY_FULL_DAY_MESSAGES));
        double weight = HISTORY_ACTIVE_DAY_WEIGHT + (1.0 - HISTORY_ACTIVE_DAY_WEIGHT) * volume;
        return weight * Math.exp(-(double) Math.max(0, age) / HISTORY_DECAY_WINDOW);
    }

    private ArrayList<Entry> bootstrapEntries() {
        ArrayList<Entry> result = new ArrayList<>();
        int cutoff = now() - BOOTSTRAP_LOOKBACK;
        try {
            SQLiteCursor cursor = getMessagesStorage().getDatabase().queryFinalized(String.format(Locale.US,
                    "SELECT uid, COUNT(mid), MAX(date) FROM messages_v2 WHERE out = 1 AND date >= %d GROUP BY uid ORDER BY COUNT(mid) DESC LIMIT %d",
                    cutoff, BOOTSTRAP_LIMIT));
            while (cursor.next()) {
                long dialogId = cursor.longValue(0);
                if (!isEligibleDialogId(dialogId)) {
                    continue;
                }
                Entry entry = new Entry(dialogId);
                int count = cursor.intValue(1);
                entry.sendScore = Math.min(12, count) * SEND_EVENT_WEIGHT;
                entry.lastSendDate = cursor.intValue(2);
                entry.lastSessionActivityDate = entry.lastSendDate;
                result.add(entry);
            }
            cursor.dispose();
        } catch (Exception e) {
            FileLog.e(e);
        }
        return result;
    }

    private void ensureTable() {
        if (tableReady) {
            return;
        }
        try {
            getMessagesStorage().getDatabase().executeFast(
                    "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + "(" +
                            "did INTEGER PRIMARY KEY, " +
                            "share_score REAL, " +
                            "send_score REAL, " +
                            "last_share_date INTEGER, " +
                            "last_send_date INTEGER, " +
                            "last_open_date INTEGER, " +
                            "session_open_count INTEGER, " +
                            "session_send_count INTEGER, " +
                            "last_session_activity_date INTEGER)").stepThis().dispose();
            getMessagesStorage().getDatabase().executeFast(
                    "CREATE INDEX IF NOT EXISTS " + TABLE_NAME + "_last_activity_idx ON " + TABLE_NAME + "(last_session_activity_date)").stepThis().dispose();
            tableReady = true;
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    private void persist(Entry entry) {
        getMessagesStorage().getStorageQueue().postRunnable(() -> persistInternal(entry));
    }

    private void persistInternal(Entry entry) {
        try {
            ensureTable();
            SQLitePreparedStatement state = getMessagesStorage().getDatabase().executeFast(
                    "REPLACE INTO " + TABLE_NAME + " VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)");
            state.requery();
            state.bindLong(1, entry.dialogId);
            state.bindDouble(2, entry.shareScore);
            state.bindDouble(3, entry.sendScore);
            state.bindInteger(4, entry.lastShareDate);
            state.bindInteger(5, entry.lastSendDate);
            state.bindInteger(6, entry.lastOpenDate);
            state.bindInteger(7, entry.sessionOpenCount);
            state.bindInteger(8, entry.sessionSendCount);
            state.bindInteger(9, entry.lastSessionActivityDate);
            state.step();
            state.dispose();
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    private HashMap<Long, Double> buildRemoteScores(List<TLRPC.TL_topPeer> remoteHints) {
        HashMap<Long, Double> remoteScores = new HashMap<>();
        if (remoteHints == null) {
            return remoteScores;
        }
        int limit = Math.min(remoteHints.size(), REMOTE_HINT_WEIGHTED_LIMIT);
        for (int i = 0; i < limit; i++) {
            long dialogId = MessageObject.getPeerId(remoteHints.get(i).peer);
            if (!isEligibleDialogId(dialogId)) {
                continue;
            }
            double score = Math.log(2.0) / Math.log(i + 2.0);
            remoteScores.put(dialogId, score);
        }
        return remoteScores;
    }

    // Signals only ever add to the score. Averaging them would push a frequent chat down for being
    // opened or for appearing in the remote hints, because its long-term score exceeds both.
    // A null history means it is not available at all, so counted send events stand in for it.
    static double computeScore(Entry entry, History history, double remote, int now, boolean includeOpens) {
        double score = computeShares(entry, now) + computeRecentSend(entry, history, now) + REMOTE_WEIGHT * remote;
        score += history != null ? history.score : computeSends(entry, now);
        if (includeOpens) {
            score += computeSessionAlpha(entry, now) * computeShortTerm(entry, now);
        }
        return score;
    }

    private static double computeRecentSend(Entry entry, History history, int now) {
        int lastSend = entry == null ? 0 : Math.max(entry.lastShareDate, entry.lastSendDate);
        if (history != null) {
            lastSend = Math.max(lastSend, history.lastSend);
        }
        if (lastSend == 0) {
            return 0;
        }
        return RECENT_SEND_WEIGHT * Math.exp(-(double) Math.max(0, now - lastSend) / RECENT_SEND_DECAY_WINDOW);
    }

    private static double computeShares(Entry entry, int now) {
        return entry == null ? 0 : SHARE_WEIGHT * Math.log1p(decay(entry.shareScore, entry.lastShareDate, SHARE_HALF_LIFE, now));
    }

    private static double computeSends(Entry entry, int now) {
        return entry == null ? 0 : LONG_TERM_SEND_WEIGHT * Math.log1p(decay(entry.sendScore, entry.lastSendDate, SEND_HALF_LIFE, now));
    }

    private static double computeShortTerm(Entry entry, int now) {
        if (entry == null || entry.lastSessionActivityDate == 0 || now - entry.lastSessionActivityDate > SESSION_WINDOW) {
            return 0;
        }
        double recentOpen = entry.lastOpenDate == 0 ? 0 : Math.exp(-(double) (now - entry.lastOpenDate) / OPEN_DECAY_WINDOW);
        double sendComponent = SHORT_TERM_SEND_WEIGHT * Math.min(1.0, entry.sessionSendCount / SESSION_SEND_NORMALIZER);
        double openComponent = SHORT_TERM_SESSION_OPEN_WEIGHT * Math.min(1.0, entry.sessionOpenCount / SESSION_OPEN_NORMALIZER);
        return SHORT_TERM_OPEN_WEIGHT * recentOpen + sendComponent + openComponent;
    }

    private static double computeSessionAlpha(Entry entry, int now) {
        if (entry == null || entry.lastSessionActivityDate == 0 || now - entry.lastSessionActivityDate > SESSION_WINDOW) {
            return 0;
        }
        double gate = SESSION_ALPHA_BASE;
        if (entry.lastOpenDate != 0 && now - entry.lastOpenDate <= SESSION_GATE_WINDOW) {
            gate += SESSION_ALPHA_OPEN_BONUS;
        }
        if (entry.sessionSendCount >= 2) {
            gate += SESSION_ALPHA_SEND_BONUS;
        }
        double decay = Math.exp(-(double) (now - entry.lastSessionActivityDate) / SESSION_GATE_HALF_LIFE);
        return Math.min(SESSION_ALPHA_MAX, gate) * decay;
    }

    private void resetSessionIfStale(Entry entry, int now) {
        if (entry.lastSessionActivityDate == 0 || now - entry.lastSessionActivityDate <= SESSION_WINDOW) {
            return;
        }
        entry.sessionOpenCount = 0;
        entry.sessionSendCount = 0;
    }

    private static double decay(double value, int lastTimestamp, int halfLifeSeconds, int now) {
        if (value <= 0 || lastTimestamp <= 0 || halfLifeSeconds <= 0) {
            return value;
        }
        int delta = Math.max(0, now - lastTimestamp);
        return value * Math.exp(-(double) delta / halfLifeSeconds);
    }

    private Entry obtainEntryLocked(long dialogId) {
        Entry entry = entries.get(dialogId);
        if (entry == null) {
            entry = new Entry(dialogId);
            entries.put(dialogId, entry);
        }
        return entry;
    }

    private boolean consumePendingShareLocked(long dialogId, int now) {
        Long timestamp = pendingShare.get(dialogId);
        if (timestamp == null) {
            return false;
        }
        pendingShare.remove(dialogId);
        return now - timestamp <= PENDING_SHARE_TTL;
    }

    private void pruneExpiredPendingSharesLocked(int now) {
        for (int i = pendingShare.size() - 1; i >= 0; i--) {
            long timestamp = pendingShare.valueAt(i);
            if (now - timestamp > PENDING_SHARE_TTL) {
                pendingShare.removeAt(i);
            }
        }
    }

    private boolean isEligibleDialogId(long dialogId) {
        return dialogId != 0 && !DialogObject.isEncryptedDialog(dialogId);
    }

    private int now() {
        return (int) (System.currentTimeMillis() / 1000);
    }

    private android.content.SharedPreferences getMainPrefs() {
        return getMessagesController().getMainSettings();
    }

    static class History {
        final double score;
        final int lastSend;

        History(double score, int lastSend) {
            this.score = score;
            this.lastSend = lastSend;
        }
    }

    static class Entry {
        final long dialogId;
        double shareScore;
        double sendScore;
        int lastShareDate;
        int lastSendDate;
        int lastOpenDate;
        int sessionOpenCount;
        int sessionSendCount;
        int lastSessionActivityDate;

        Entry(long dialogId) {
            this.dialogId = dialogId;
        }

        Entry copy() {
            Entry entry = new Entry(dialogId);
            entry.shareScore = shareScore;
            entry.sendScore = sendScore;
            entry.lastShareDate = lastShareDate;
            entry.lastSendDate = lastSendDate;
            entry.lastOpenDate = lastOpenDate;
            entry.sessionOpenCount = sessionOpenCount;
            entry.sessionSendCount = sessionSendCount;
            entry.lastSessionActivityDate = lastSessionActivityDate;
            return entry;
        }

        void mergeFrom(Entry other) {
            shareScore = Math.max(shareScore, other.shareScore);
            sendScore = Math.max(sendScore, other.sendScore);
            lastShareDate = Math.max(lastShareDate, other.lastShareDate);
            lastSendDate = Math.max(lastSendDate, other.lastSendDate);
            lastOpenDate = Math.max(lastOpenDate, other.lastOpenDate);
            sessionOpenCount = Math.max(sessionOpenCount, other.sessionOpenCount);
            sessionSendCount = Math.max(sessionSendCount, other.sessionSendCount);
            lastSessionActivityDate = Math.max(lastSessionActivityDate, other.lastSessionActivityDate);
        }
    }

    static class RankedDialog {
        final long dialogId;
        final double score;
        final int lastShare;
        final int lastSend;

        RankedDialog(long dialogId, double score, int lastShare, int lastSend) {
            this.dialogId = dialogId;
            this.score = score;
            this.lastShare = lastShare;
            this.lastSend = lastSend;
        }
    }

    // The share sheet shows at most this many chats per app.
    private static final int MAX_FLOATING_SHARE_TARGETS = 3;

    /**
     * Shortcuts of one app get ranks 0, 1, 2..., and the share sheet takes the lowest ranks across all apps,
     * so only one chat per app can compete. A shortcut held by a notification and not dynamic always has
     * rank 0. Dropping the dynamic flag of a held shortcut keeps it, together with its share history.
     */
    static java.util.Set<String> getShortcutsToFloat(java.util.List<String> targetIds, java.util.Set<String> cachedIds) {
        java.util.HashSet<String> result = new java.util.HashSet<>();
        for (int a = 0; a < Math.min(MAX_FLOATING_SHARE_TARGETS, targetIds.size()); a++) {
            if (cachedIds.contains(targetIds.get(a))) {
                result.add(targetIds.get(a));
            }
        }
        return result;
    }
}
