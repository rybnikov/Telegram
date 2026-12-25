package org.telegram.messenger.auto;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.SharedConfig;

/** Whether the phone app would ask for its passcode now; the car shows nothing private then. */
final class AutoAppLock {
    private AutoAppLock() {
    }

    static boolean isLocked() {
        return !SharedConfig.passcodeHash.isEmpty()
                && (SharedConfig.appLocked || SharedConfig.isWaitingForPasscodeEnter || AndroidUtilities.needShowPasscode());
    }
}
