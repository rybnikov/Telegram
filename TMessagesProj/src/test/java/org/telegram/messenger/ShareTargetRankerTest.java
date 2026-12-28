package org.telegram.messenger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, manifest = Config.NONE, sdk = 28)
public final class ShareTargetRankerTest {

    private static final int NOW = 1_800_000_000;
    private static final int HOUR = 60 * 60;
    private static final int DAY = 24 * HOUR;

    @Test
    public void openingFrequentChatDoesNotDemoteIt() {
        ShareTargetRanker.Entry entry = sent(40, NOW - HOUR);
        double before = score(entry, 0, true);
        entry.lastOpenDate = NOW;
        entry.sessionOpenCount = 1;
        entry.lastSessionActivityDate = NOW;
        assertTrue(score(entry, 0, true) > before);
    }

    @Test
    public void remoteHintDoesNotDemoteFrequentChat() {
        ShareTargetRanker.Entry entry = sent(40, NOW - HOUR);
        assertTrue(score(entry, 0.3, false) > score(entry, 0, false));
    }

    @Test
    public void openedOnlyChatIsNotPublished() {
        ShareTargetRanker.Entry entry = new ShareTargetRanker.Entry(1);
        entry.lastOpenDate = NOW;
        entry.sessionOpenCount = 3;
        entry.lastSessionActivityDate = NOW;
        assertEquals(0, score(entry, 0, false), 0);
        assertTrue(score(entry, 0, true) > 0);
    }

    @Test
    public void currentChatBeatsEveryOtherButFadesByTomorrow() {
        double current = active(1, 0, 0);
        assertTrue(current > active(7, 14, 14 * DAY));
        assertTrue(current > active(30, 0, 12 * HOUR));
        assertTrue(active(1, 1, DAY) < active(30, 0, 12 * HOUR));
    }

    /** Score of a chat used on consecutive days, starting firstDay days ago and last used lastSendAge ago. */
    private static double active(int days, int firstDay, int lastSendAge) {
        double history = 0;
        for (int day = firstDay; day < firstDay + days; day++) {
            history += ShareTargetRanker.computeActiveDay(days == 1 ? 1 : 20, day * DAY);
        }
        return ShareTargetRanker.computeScore(null, new ShareTargetRanker.History(history, NOW - lastSendAge), 0, NOW, false);
    }

    @Test
    public void chatFromThisWeekBeatsTopServerHintAndOldChat() {
        double thisWeek = scoreWithHistory(null, ShareTargetRanker.computeActiveDay(2, 6 * DAY), 0);
        double serverHint = scoreWithHistory(null, 0, 1);
        double oldChat = scoreWithHistory(null, ShareTargetRanker.computeActiveDay(20, 20 * DAY), 1);
        assertTrue(thisWeek > serverHint);
        assertTrue(thisWeek > oldChat);
    }

    @Test
    public void regularChatBeatsFewShares() {
        double regular = 0;
        for (int day = 0; day < 5; day++) {
            regular += ShareTargetRanker.computeActiveDay(5, day * DAY);
        }
        ShareTargetRanker.Entry shared = new ShareTargetRanker.Entry(2);
        shared.shareScore = 3;
        shared.lastShareDate = NOW - DAY;
        assertTrue(scoreWithHistory(null, regular, 0) > scoreWithHistory(shared, 0, 1));
    }

    private static double scoreWithHistory(ShareTargetRanker.Entry entry, double history, double remote) {
        return ShareTargetRanker.computeScore(entry, new ShareTargetRanker.History(history, 0), remote, NOW, false);
    }

    private static ShareTargetRanker.Entry sent(double sendScore, int date) {
        ShareTargetRanker.Entry entry = new ShareTargetRanker.Entry(1);
        entry.sendScore = sendScore;
        entry.lastSendDate = date;
        return entry;
    }

    private static double score(ShareTargetRanker.Entry entry, double remote, boolean includeOpens) {
        return ShareTargetRanker.computeScore(entry, null, remote, NOW, includeOpens);
    }

    @Test
    public void onlyTopTargetsHeldByNotificationsFloat() {
        java.util.List<String> targets = java.util.Arrays.asList("self", "alina", "igor", "mama");
        java.util.Set<String> cached = new java.util.HashSet<>(java.util.Arrays.asList("alina", "igor", "mama", "other"));
        org.junit.Assert.assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("alina", "igor")),
                ShareTargetRanker.getShortcutsToFloat(targets, cached));
        org.junit.Assert.assertTrue(ShareTargetRanker.getShortcutsToFloat(targets, new java.util.HashSet<>()).isEmpty());
    }
}
