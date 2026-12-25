package org.telegram.messenger.auto;

import android.content.Intent;

import androidx.annotation.NonNull;
import androidx.car.app.Screen;
import androidx.car.app.ScreenManager;
import androidx.car.app.Session;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.duress.EmergencyPasscode;
import org.telegram.messenger.places.PlaceDetailsResolver;

/**
 * Shows the account that was selected when the car connected. When it signs out, the session moves
 * to another signed-in account, or asks to sign in and continues once somebody does. While the
 * phone app is locked by its passcode the session holds no account at all: chats, places and
 * read-aloud are gone until it is unlocked on the phone.
 */
public class FoldogramAutoSession extends Session implements NotificationCenter.NotificationCenterDelegate {

    static final int NO_ACCOUNT = -1;

    /** Everything bound to one account; released as a whole on sign-out or disconnect. */
    private final class AccountScope {
        final int account;
        final AutoSessionConnectionLease connectionLease;
        final AutoDialogsRepository dialogsRepository;
        final AutoVoiceRecorderController voiceRecorderController;
        final AutoSpeechController speechController;
        final AutoPlacesRepository placesRepository;
        final AutoPlaceItemFactory placeItemFactory;
        final AutoConversationItemFactory conversationItemFactory;
        final AutoAvatarProvider avatarProvider;
        final AccountInstance accountInstance;

        AccountScope(int account) {
            this.account = account;
            accountInstance = AccountInstance.getInstance(account);
            connectionLease = new AutoSessionConnectionLease(account);
            avatarProvider = new AutoAvatarProvider(account, accountInstance);
            AutoMessagePreviewRepository messagePreviewRepository = new AutoMessagePreviewRepository(accountInstance, () -> {
            });
            dialogsRepository = new AutoDialogsRepository(account, accountInstance, avatarProvider, messagePreviewRepository);
            messagePreviewRepository.setOnStateChanged(() -> dialogsRepository.scheduleRebuild(0L));
            voiceRecorderController = new AutoVoiceRecorderController(getCarContext(), account);
            speechController = new AutoSpeechController(getCarContext(), voiceRecorderController);
            placesRepository = new AutoPlacesRepository(account, accountInstance, avatarProvider,
                    new PlaceDetailsResolver(getCarContext().getApplicationContext(), account));
            placeItemFactory = new AutoPlaceItemFactory(getCarContext(), avatarProvider);
            conversationItemFactory = new AutoConversationItemFactory(
                    getCarContext(), account, accountInstance, avatarProvider,
                    messagePreviewRepository, voiceRecorderController);
            connectionLease.acquire();
            dialogsRepository.start();
            placesRepository.start();
        }

        Screen createScreen() {
            return new ChatListScreen(getCarContext(), account, accountInstance,
                    dialogsRepository, conversationItemFactory, voiceRecorderController, avatarProvider,
                    placesRepository, placeItemFactory, speechController);
        }

        void destroy() {
            voiceRecorderController.destroy();
            speechController.destroy();
            placesRepository.destroy();
            dialogsRepository.destroy();
            connectionLease.release();
        }
    }

    private static final long LOCK_CHECK_MS = 1000L;

    private final Runnable checkAccount = this::checkAccount;
    // The phone's auto-lock is a matter of elapsed time: nothing is posted when it takes effect.
    private final Runnable checkLock = new Runnable() {
        @Override
        public void run() {
            if (getLifecycle().getCurrentState() == Lifecycle.State.DESTROYED) return;
            AndroidUtilities.runOnUIThread(this, LOCK_CHECK_MS);
            if (AutoAppLock.isLocked() != locked) checkAccount();
        }
    };
    private AccountScope scope;
    private boolean initialized;
    private boolean locked;
    private boolean emergencyMode;

    @NonNull
    @Override
    public Screen onCreateScreen(@NonNull Intent intent) {
        if (!initialized) {
            initialized = true;
            for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                NotificationCenter center = NotificationCenter.getInstance(account);
                center.addObserver(this, NotificationCenter.appDidLogout);
                center.addObserver(this, NotificationCenter.mainUserInfoChanged);
                center.addObserver(this, NotificationCenter.dialogsNeedReload);
            }
            getLifecycle().addObserver(new DefaultLifecycleObserver() {
                @Override
                public void onDestroy(@NonNull LifecycleOwner owner) {
                    AndroidUtilities.cancelRunOnUIThread(checkAccount);
                    AndroidUtilities.cancelRunOnUIThread(checkLock);
                    for (int account = 0; account < UserConfig.MAX_ACCOUNT_COUNT; account++) {
                        NotificationCenter center = NotificationCenter.getInstance(account);
                        center.removeObserver(FoldogramAutoSession.this, NotificationCenter.appDidLogout);
                        center.removeObserver(FoldogramAutoSession.this, NotificationCenter.mainUserInfoChanged);
                        center.removeObserver(FoldogramAutoSession.this, NotificationCenter.dialogsNeedReload);
                    }
                    if (scope != null) scope.destroy();
                    scope = null;
                }
            });
        }
        if (scope == null) openScope();
        AndroidUtilities.cancelRunOnUIThread(checkLock);
        AndroidUtilities.runOnUIThread(checkLock, LOCK_CHECK_MS);
        return createRootScreen();
    }

    private void openScope() {
        locked = AutoAppLock.isLocked();
        int account = locked ? NO_ACCOUNT : pickAccount(UserConfig.selectedAccount, activatedAccounts());
        scope = account != NO_ACCOUNT ? new AccountScope(account) : null;
        emergencyMode = scope != null && EmergencyPasscode.isActive(account);
    }

    private Screen createRootScreen() {
        if (scope != null) return scope.createScreen();
        return locked
                ? new AutoNoticeScreen(getCarContext(), "Locked",
                "Unlock the app on your phone to see your chats here.", this::scheduleCheck)
                : new AutoNoticeScreen(getCarContext(), "Not signed in",
                "Sign in on your phone to see your chats here.", this::scheduleCheck);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.dialogsNeedReload) {
            if (scope != null && account == scope.account) checkEmergencyMode();
            return;
        }
        // Sign-out is still running its other observers, and sign-in may not have saved the user.
        scheduleCheck();
    }

    /**
     * FOLDOGRAM-DURESS: screens opened before the emergency code was entered may show a chat or a
     * place that is hidden now, and either may be being read aloud.
     */
    private void checkEmergencyMode() {
        boolean active = EmergencyPasscode.isActive(scope.account);
        if (active == emergencyMode) return;
        emergencyMode = active;
        if (!active) return;
        scope.speechController.stop();
        if (getLifecycle().getCurrentState() != Lifecycle.State.DESTROYED) {
            getCarContext().getCarService(ScreenManager.class).popToRoot();
        }
    }

    private void scheduleCheck() {
        AndroidUtilities.cancelRunOnUIThread(checkAccount);
        AndroidUtilities.runOnUIThread(checkAccount);
    }

    private void checkAccount() {
        if (getLifecycle().getCurrentState() == Lifecycle.State.DESTROYED) return;
        boolean nowLocked = AutoAppLock.isLocked();
        boolean valid = scope != null && UserConfig.getInstance(scope.account).isClientActivated();
        if (nowLocked == locked) {
            if (locked || valid) return;
            if (scope == null && pickAccount(UserConfig.selectedAccount, activatedAccounts()) == NO_ACCOUNT) return;
        } else if (nowLocked && valid && scope.voiceRecorderController.isRecording()) {
            // Locking now would discard what the driver is saying; the next check locks.
            return;
        }
        AccountScope previous = scope;
        openScope();
        ScreenManager manager = getCarContext().getCarService(ScreenManager.class);
        manager.popToRoot();
        Screen oldRoot = manager.getTop();
        manager.push(createRootScreen());
        manager.remove(oldRoot);
        if (previous != null) previous.destroy();
    }

    private static boolean[] activatedAccounts() {
        boolean[] activated = new boolean[UserConfig.MAX_ACCOUNT_COUNT];
        for (int account = 0; account < activated.length; account++) {
            activated[account] = UserConfig.getInstance(account).isClientActivated();
        }
        return activated;
    }

    /** The selected account if it is signed in, else the first one that is. */
    static int pickAccount(int selected, boolean[] activated) {
        if (selected >= 0 && selected < activated.length && activated[selected]) return selected;
        for (int account = 0; account < activated.length; account++) {
            if (activated[account]) return account;
        }
        return NO_ACCOUNT;
    }
}
