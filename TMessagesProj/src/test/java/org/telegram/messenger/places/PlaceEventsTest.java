package org.telegram.messenger.places;

import android.app.Application;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ChatActivity;
import java.util.ArrayList;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class)
public class PlaceEventsTest {
    private static boolean history(int id, Object... tail) {
        Object[] args = new Object[tail.length + 2];
        args[0] = 10L;
        args[1] = new ArrayList<>();
        System.arraycopy(tail, 0, args, 2, tail.length);
        return PlaceEvents.isHistory(id, args);
    }
    private static TLRPC.TL_message message(int id, long dialog) {
        TLRPC.TL_message message = new TLRPC.TL_message();
        message.id = id;
        message.dialog_id = dialog;
        return message;
    }
    @Test public void onlyChatHistoryEventsAreIndexed() {
        int received = NotificationCenter.didReceiveNewMessages;
        assertTrue(history(received, false, ChatActivity.MODE_DEFAULT));
        assertTrue(history(received, false));
        assertFalse(history(received, true, ChatActivity.MODE_SCHEDULED));
        assertFalse(history(received, false, ChatActivity.MODE_QUICK_REPLIES));
        assertFalse(history(received, false, ChatActivity.MODE_WELCOME_MESSAGES));
        assertTrue(history(NotificationCenter.replaceMessagesObjects));
        assertTrue(history(NotificationCenter.replaceMessagesObjects, false));
    }
    @Test public void messagesFromOtherIdSpacesAreRejected() {
        assertTrue(PlaceEvents.accepts(message(7, 10), false));
        assertFalse("Scheduled edit", PlaceEvents.accepts(message(7, 10), true));
        assertFalse("Temporary id", PlaceEvents.accepts(message(-7, 10), false));
        TLRPC.TL_message quickReply = message(7, 10);
        quickReply.flags |= 1073741824;
        assertFalse(PlaceEvents.accepts(quickReply, false));
        TLRPC.TL_message secret = message(-7, DialogObject.makeEncryptedDialogId(3));
        assertTrue(PlaceEvents.accepts(secret, false));
        secret.send_state = MessageObject.MESSAGE_SEND_STATE_SENDING;
        assertFalse(PlaceEvents.accepts(secret, false));
    }
}
