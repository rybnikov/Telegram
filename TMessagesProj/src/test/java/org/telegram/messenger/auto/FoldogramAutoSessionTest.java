package org.telegram.messenger.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.Components.ForegroundDetector;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class FoldogramAutoSessionTest {
    @Test
    public void lockedLikeThePhoneApp() {
        String hash = SharedConfig.passcodeHash;
        boolean appLocked = SharedConfig.appLocked;
        int autoLockIn = SharedConfig.autoLockIn;
        int lastPauseTime = SharedConfig.lastPauseTime;
        // Constructed in the background, as when the car starts the process.
        new ForegroundDetector(RuntimeEnvironment.getApplication());
        int uptime = (int) (android.os.SystemClock.elapsedRealtime() / 1000);
        try {
            SharedConfig.passcodeHash = "";
            SharedConfig.appLocked = true;
            assertFalse("No passcode set", AutoAppLock.isLocked());
            SharedConfig.passcodeHash = "hash";
            assertTrue(AutoAppLock.isLocked());
            SharedConfig.appLocked = false;
            SharedConfig.autoLockIn = 60;
            SharedConfig.lastPauseTime = uptime + 1;
            assertFalse("Auto-lock has not run out", AutoAppLock.isLocked());
            SharedConfig.lastPauseTime = uptime - 61;
            assertTrue("Auto-lock has run out", AutoAppLock.isLocked());
        } finally {
            SharedConfig.passcodeHash = hash;
            SharedConfig.appLocked = appLocked;
            SharedConfig.autoLockIn = autoLockIn;
            SharedConfig.lastPauseTime = lastPauseTime;
        }
    }

    @Test
    public void usesTheSelectedAccountOnlyWhileItIsSignedIn() {
        assertEquals(1, FoldogramAutoSession.pickAccount(1, new boolean[]{true, true, false}));
        assertEquals(0, FoldogramAutoSession.pickAccount(1, new boolean[]{true, false, false}));
        assertEquals(2, FoldogramAutoSession.pickAccount(0, new boolean[]{false, false, true}));
        assertEquals(FoldogramAutoSession.NO_ACCOUNT, FoldogramAutoSession.pickAccount(0, new boolean[]{false, false, false}));
        assertEquals(FoldogramAutoSession.NO_ACCOUNT, FoldogramAutoSession.pickAccount(9, new boolean[]{false}));
    }
}
