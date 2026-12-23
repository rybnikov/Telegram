package org.telegram.messenger.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import android.app.Application;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.messenger.duress.EmergencyPasscode;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class AutoHiddenDialogsTest {
    private static final long HIDDEN = 42, VISIBLE = 43;

    @Before
    public void setUp() {
        EmergencyPasscode.clear();
        EmergencyPasscode.emergencyPasscodeHash = "hash";
        EmergencyPasscode.emergencyAccountId = 0;
        EmergencyPasscode.emergencyHiddenChats = new HashSet<>(Collections.singletonList(HIDDEN));
    }

    @After
    public void tearDown() {
        EmergencyPasscode.clear();
    }

    @Test
    public void emergencyModeRemovesHiddenChatsFromCarLists() {
        EmergencyPasscode.emergencyModeActive = true;
        ArrayList<TLRPC.Dialog> visible = AutoDialogsRepository.withoutHidden(0, dialogs());
        assertEquals(1, visible.size());
        assertEquals(VISIBLE, visible.get(0).id);
    }

    @Test
    public void normalModeAndOtherAccountsKeepTheList() {
        ArrayList<TLRPC.Dialog> dialogs = dialogs();
        assertSame(dialogs, AutoDialogsRepository.withoutHidden(0, dialogs));
        EmergencyPasscode.emergencyModeActive = true;
        assertSame(dialogs, AutoDialogsRepository.withoutHidden(1, dialogs));
    }

    private static ArrayList<TLRPC.Dialog> dialogs() {
        ArrayList<TLRPC.Dialog> result = new ArrayList<>();
        for (long id : new long[]{HIDDEN, VISIBLE}) {
            TLRPC.Dialog dialog = new TLRPC.TL_dialog();
            dialog.id = id;
            result.add(dialog);
        }
        return result;
    }
}
