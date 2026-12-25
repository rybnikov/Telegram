package org.telegram.messenger.auto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class AutoChatCardTest {

    @Test
    public void oldPrivateChatStaysBelowNewerGroups() {
        ArrayList<TLRPC.Dialog> dialogs = new ArrayList<>(Arrays.asList(dialog(777000, 100), dialog(-5, 300), dialog(42, 200)));
        AutoDialogsRepository.sortByDate(dialogs);
        assertEquals(-5, dialogs.get(0).id);
        assertEquals(42, dialogs.get(1).id);
        assertEquals(777000, dialogs.get(2).id);
    }

    @Test
    public void microphoneIsOfferedOnlyWhereVoiceCanBeSent() {
        assertTrue(AutoConversationItemFactory.canSendVoice(42, null, null));
        assertFalse("Service chat", AutoConversationItemFactory.canSendVoice(777000, null, null));
        TLRPC.UserFull user = new TLRPC.TL_userFull();
        assertTrue(AutoConversationItemFactory.canSendVoice(42, null, user));
        user.voice_messages_forbidden = true;
        assertFalse(AutoConversationItemFactory.canSendVoice(42, null, user));
        assertFalse("Unknown group", AutoConversationItemFactory.canSendVoice(-5, null, null));
    }

    @Test
    public void playAloudWaitsForTheDownload() {
        File file = new File("voice.ogg");
        int[] calls = new int[1];
        assertSame(file, AutoMediaProvider.await(() -> ++calls[0] < 3 ? null : file, 5_000));
        assertEquals(3, calls[0]);
        assertNull(AutoMediaProvider.await(() -> null, 0));
    }

    @Test
    public void timedPreviewLabel() {
        assertEquals("Voice message, 0:12", AutoDialogPreviewFormatter.timedLabel("Voice message", 12, null));
        assertEquals("Video, 1:40. look", AutoDialogPreviewFormatter.timedLabel("Video", 100, "look"));
        assertEquals("Video message", AutoDialogPreviewFormatter.timedLabel("Video message", 0, ""));
    }

    private static TLRPC.Dialog dialog(long id, int date) {
        TLRPC.Dialog dialog = new TLRPC.TL_dialog();
        dialog.id = id;
        dialog.last_message_date = date;
        return dialog;
    }
}
