package org.telegram.messenger.auto;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.duress.EmergencyPasscode;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Voice and round messages for the car's Play aloud. Android Auto passes the address on to Google
 * Assistant, which opens it when it gets to the message. The address is valid before the file is
 * on the phone: opening it waits for the download, so a tap right after the message arrived still
 * plays it. Only messages shown on a chat card can be opened, and only by apps given access.
 */
public final class AutoMediaProvider extends ContentProvider {
    private static final long DOWNLOAD_TIMEOUT_MS = 20_000L;
    private static final long POLL_MS = 100L;
    private static final int MAX_MESSAGES = 500;
    private static final String ASSISTANT = "com.google.android.googlequicksearchbox";

    interface FileSource { @Nullable File get(); }

    private static final Map<String, MessageObject> messages = new LinkedHashMap<String, MessageObject>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Entry<String, MessageObject> eldest) {
            return size() > MAX_MESSAGES;
        }
    };

    /** Makes the message openable and starts its download; null when it has nothing to play. */
    @Nullable
    static Uri publish(@NonNull MessageObject message) {
        if (!isPlayable(message)) return null;
        String path = "/" + message.currentAccount + "/" + message.getDialogId() + "/" + message.getId();
        synchronized (messages) {
            messages.put(path, message);
        }
        if (localFile(message) == null) download(message);
        return new Uri.Builder().scheme("content").authority(ApplicationLoader.getApplicationId() + ".auto_media")
                .path(path).build();
    }

    /** View-once and self-destructing media must be opened in the chat itself. */
    static boolean isPlayable(@NonNull MessageObject message) {
        return (message.isVoice() || message.isRoundVideo()) && message.getDocument() != null
                && (message.messageOwner.media == null || message.messageOwner.media.ttl_seconds == 0);
    }

    @Nullable
    private static File localFile(@NonNull MessageObject message) {
        String attachPath = message.messageOwner.attachPath;
        if (attachPath != null && !attachPath.isEmpty()) {
            File file = new File(attachPath);
            if (file.exists()) return file;
        }
        File file = FileLoader.getInstance(message.currentAccount).getPathToMessage(message.messageOwner);
        return file != null && file.exists() ? file : null;
    }

    private static void download(@NonNull MessageObject message) {
        FileLoader.getInstance(message.currentAccount).loadFile(message.getDocument(), message, FileLoader.PRIORITY_HIGH, 0);
    }

    @Nullable
    static File await(@NonNull FileSource source, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            File file = source.get();
            if (file != null || SystemClock.elapsedRealtime() >= deadline) return file;
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
    }

    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
        MessageObject message;
        synchronized (messages) {
            message = messages.get(uri.getPath());
        }
        if (!"r".equals(mode) || message == null || AutoAppLock.isLocked()
                || EmergencyPasscode.isHidden(message.currentAccount, message.getDialogId())) {
            throw new FileNotFoundException("Not available");
        }
        String caller = getCallingPackage();
        long start = SystemClock.elapsedRealtime();
        File file = localFile(message);
        if (file == null) {
            download(message);
            file = await(() -> localFile(message), DOWNLOAD_TIMEOUT_MS);
        }
        FileLog.d("[AutoMedia] open by=" + caller + " voice=" + message.isVoice() + " found=" + (file != null)
                + " waited=" + (SystemClock.elapsedRealtime() - start));
        if (file == null) throw new FileNotFoundException("Download timed out");
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        // Assistant opens the file only to play it.
        if (ASSISTANT.equals(caller)) AndroidUtilities.runOnUIThread(() -> markPlayed(message));
        return descriptor;
    }

    private static void markPlayed(@NonNull MessageObject message) {
        if (message.isOut() || !message.isContentUnread()) return;
        MessagesController.getInstance(message.currentAccount).markMessageContentAsRead(message);
        message.setContentIsRead();
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public String getType(@NonNull Uri uri) {
        MessageObject message;
        synchronized (messages) {
            message = messages.get(uri.getPath());
        }
        return message == null ? null : message.isVoice() ? "audio/ogg" : "audio/mp4";
    }

    @Override
    public Cursor query(@NonNull Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    @Override public Uri insert(@NonNull Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(@NonNull Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override
    public int update(@NonNull Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
