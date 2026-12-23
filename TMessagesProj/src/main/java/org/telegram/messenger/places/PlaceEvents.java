package org.telegram.messenger.places;

import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.tgnet.TLRPC;
import java.util.ArrayList;

/**
 * Which messages of a didReceiveNewMessages or replaceMessagesObjects event belong to the chat
 * history. Scheduled messages, quick replies and welcome messages have their own id spaces: indexed
 * by id they would replace an unrelated message. Shared by the phone and car readers.
 */
public final class PlaceEvents {
    private PlaceEvents() {}

    /** didReceiveNewMessages carries (dialog, messages, scheduled, mode); edits carry no mode. */
    public static boolean isHistory(int id, Object... args) {
        if (id != NotificationCenter.didReceiveNewMessages) return true;
        if (args.length > 2 && Boolean.TRUE.equals(args[2])) return false;
        return !(args.length > 3 && args[3] instanceof Integer && (Integer) args[3] != 0);
    }

    public static ArrayList<MessageObject> messages(int id, Object... args) {
        ArrayList<MessageObject> result = new ArrayList<>();
        if (!isHistory(id, args) || args.length < 2 || !(args[1] instanceof ArrayList)) return result;
        for (Object value : (ArrayList<?>) args[1]) {
            if (!(value instanceof MessageObject)) continue;
            MessageObject object = (MessageObject) value;
            if (object.messageOwner == null) continue;
            object.messageOwner.dialog_id = object.getDialogId();
            if (accepts(object.messageOwner, object.scheduled)) result.add(object);
        }
        return result;
    }

    /**
     * A message being sent has a temporary negative id that is renamed in place on success (no
     * trigger fires), so indexing it would leave a duplicate row.
     */
    static boolean accepts(TLRPC.Message message, boolean scheduled) {
        return !scheduled && !MessageObject.isQuickReply(message) && !PlacesStorage.isTemporaryId(message)
                && !(message.send_state == MessageObject.MESSAGE_SEND_STATE_SENDING && message.id < 0);
    }
}
