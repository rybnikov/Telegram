package org.telegram.messenger.auto;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.text.TextUtils;
import android.util.LongSparseArray;

import androidx.annotation.NonNull;
import androidx.car.app.model.CarIcon;
import androidx.core.app.Person;
import androidx.core.graphics.drawable.IconCompat;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.AvatarDrawable;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.CopyOnWriteArrayList;

final class AutoAvatarProvider {

    private static final int AVATAR_MAX_SIZE = 128;
    private static final String NAME_NOT_FOUND = "\0";

    private final int currentAccount;
    private final AccountInstance accountInstance;
    private final LongSparseArray<CarIcon> avatarCache = new LongSparseArray<>();
    private final LongSparseArray<CarIcon> rowAvatarCache = new LongSparseArray<>();
    private final LongSparseArray<IconCompat> senderIconCache = new LongSparseArray<>();
    private final LongSparseArray<String> nameCache = new LongSparseArray<>();
    private final CopyOnWriteArrayList<Runnable> peerListeners = new CopyOnWriteArrayList<>();
    // Peers being read from storage, and peers storage does not have. UI thread only.
    private final HashSet<Long> loadingPeers = new HashSet<>();
    private final HashSet<Long> absentPeers = new HashSet<>();
    private boolean peerLoadScheduled;
    // Small photos being downloaded, by attach name; the letter avatar is cached until they arrive.
    private final HashMap<String, Long> awaitedPhotos = new HashMap<>();
    private Person cachedSelfPerson;

    AutoAvatarProvider(int currentAccount, @NonNull AccountInstance accountInstance) {
        this.currentAccount = currentAccount;
        this.accountInstance = accountInstance;
    }

    /** Called on the UI thread when peers that had no name or picture yet were read from storage. */
    void addPeerListener(@NonNull Runnable listener) {
        peerListeners.addIfAbsent(listener);
    }

    void removePeerListener(@NonNull Runnable listener) {
        peerListeners.remove(listener);
    }

    void clearNames() {
        nameCache.clear();
        absentPeers.clear();
    }

    void clearAvatars() {
        avatarCache.clear();
        rowAvatarCache.clear();
        senderIconCache.clear();
        cachedSelfPerson = null;
    }

    /** Drops the placeholder of the peer whose photo has just arrived; true when there was one. */
    boolean onFileLoaded(@NonNull String fileName) {
        Long dialogId = awaitedPhotos.remove(fileName);
        if (dialogId == null) {
            return false;
        }
        avatarCache.remove(dialogId);
        rowAvatarCache.remove(dialogId);
        senderIconCache.remove(dialogId);
        return true;
    }

    String resolveDialogName(long dialogId) {
        String cached = nameCache.get(dialogId);
        if (cached != null) {
            return NAME_NOT_FOUND.equals(cached) ? null : cached;
        }
        TLObject dialogObject = loadDialogObject(dialogId);
        String title = dialogObject != null ? DialogObject.getDialogTitle(dialogObject) : accountInstance.getMessagesController().getPeerName(dialogId);
        if (!loadingPeers.contains(dialogId)) {
            nameCache.put(dialogId, TextUtils.isEmpty(title) ? NAME_NOT_FOUND : title);
        }
        return TextUtils.isEmpty(title) ? null : title;
    }

    CarIcon getDialogIcon(long dialogId) {
        CarIcon cached = avatarCache.get(dialogId);
        if (cached != null) {
            return cached;
        }
        TLObject dialogObject = loadDialogObject(dialogId);
        if (dialogObject == null) {
            return null;
        }

        TLRPC.FileLocation photoLocation = extractPhoto(dialogObject);
        if (photoLocation != null && photoLocation.volume_id != 0) {
            File avatarFile = FileLoader.getInstance(currentAccount).getPathToAttach(photoLocation, true);
            if (avatarFile != null && avatarFile.exists()) {
                Bitmap bitmap = decodeSizedBitmap(avatarFile.getAbsolutePath(), AVATAR_MAX_SIZE);
                if (bitmap != null) {
                    CarIcon icon = new CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build();
                    avatarCache.put(dialogId, icon);
                    return icon;
                }
            }
            ImageLocation imageLocation = ImageLocation.getForUserOrChat(dialogObject, ImageLocation.TYPE_SMALL);
            if (imageLocation != null) {
                awaitedPhotos.put(FileLoader.getAttachFileName(photoLocation), dialogId);
                FileLoader.getInstance(currentAccount).loadFile(
                        imageLocation, dialogObject, null, FileLoader.PRIORITY_NORMAL, 1);
            }
        }

        AvatarDrawable avatarDrawable = new AvatarDrawable();
        DialogObject.setDialogPhotoTitle(null, avatarDrawable, dialogObject);
        Bitmap bitmap = renderAvatarDrawable(avatarDrawable);
        if (bitmap == null) {
            return null;
        }
        CarIcon icon = new CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build();
        avatarCache.put(dialogId, icon);
        return icon;
    }

    CarIcon getRowDialogIcon(long dialogId) {
        CarIcon cached = rowAvatarCache.get(dialogId);
        if (cached != null) {
            return cached;
        }
        TLObject dialogObject = loadDialogObject(dialogId);
        if (dialogObject == null) {
            return null;
        }

        TLRPC.FileLocation photoLocation = extractPhoto(dialogObject);
        if (photoLocation != null && photoLocation.volume_id != 0) {
            File avatarFile = FileLoader.getInstance(currentAccount).getPathToAttach(photoLocation, true);
            if (avatarFile != null && avatarFile.exists()) {
                Bitmap bitmap = decodeSizedBitmap(avatarFile.getAbsolutePath(), AVATAR_MAX_SIZE);
                if (bitmap != null) {
                    Bitmap circularBitmap = circularCrop(bitmap);
                    if (circularBitmap != null) {
                        CarIcon icon = new CarIcon.Builder(IconCompat.createWithBitmap(circularBitmap)).build();
                        rowAvatarCache.put(dialogId, icon);
                        return icon;
                    }
                }
            }
            ImageLocation imageLocation = ImageLocation.getForUserOrChat(dialogObject, ImageLocation.TYPE_SMALL);
            if (imageLocation != null) {
                awaitedPhotos.put(FileLoader.getAttachFileName(photoLocation), dialogId);
                FileLoader.getInstance(currentAccount).loadFile(
                        imageLocation, dialogObject, null, FileLoader.PRIORITY_NORMAL, 1);
            }
        }

        CarIcon fallback = getDialogIcon(dialogId);
        if (fallback != null) {
            rowAvatarCache.put(dialogId, fallback);
        }
        return fallback;
    }

    Person getSelfPerson() {
        if (cachedSelfPerson != null) {
            return cachedSelfPerson;
        }
        TLRPC.User self = UserConfig.getInstance(currentAccount).getCurrentUser();
        String name = self != null ? UserObject.getFirstName(self) : null;
        if (TextUtils.isEmpty(name)) {
            name = "You";
        }
        Person.Builder builder = new Person.Builder()
                .setName(name)
                .setKey("self_" + (self != null ? self.id : 0));
        if (self != null) {
            IconCompat icon = getSenderIcon(self.id, self);
            if (icon != null) {
                builder.setIcon(icon);
            }
        }
        cachedSelfPerson = builder.build();
        return cachedSelfPerson;
    }

    Person buildSenderPerson(TLRPC.User user, String fallbackName) {
        String name = !TextUtils.isEmpty(fallbackName) ? fallbackName : "User";
        Person.Builder builder = new Person.Builder()
                .setName(name)
                .setKey("user_" + (user != null ? user.id : 0));
        if (user != null) {
            IconCompat icon = getSenderIcon(user.id, user);
            if (icon != null) {
                builder.setIcon(icon);
            }
        }
        return builder.build();
    }

    Person buildSenderPerson(TLRPC.Chat chat, String fallbackName) {
        String name = !TextUtils.isEmpty(fallbackName) ? fallbackName : "Chat";
        return new Person.Builder()
                .setName(name)
                .setKey("chat_" + (chat != null ? chat.id : 0))
                .build();
    }

    private IconCompat getSenderIcon(long senderId, TLRPC.User user) {
        IconCompat cached = senderIconCache.get(senderId);
        if (cached != null) {
            return cached;
        }
        if (user != null && user.photo != null && user.photo.photo_small != null) {
            File avatarFile = FileLoader.getInstance(currentAccount)
                    .getPathToAttach(user.photo.photo_small, true);
            if (avatarFile != null && avatarFile.exists()) {
                Bitmap bitmap = decodeSizedBitmap(avatarFile.getAbsolutePath(), AVATAR_MAX_SIZE);
                if (bitmap != null) {
                    IconCompat icon = IconCompat.createWithBitmap(bitmap);
                    senderIconCache.put(senderId, icon);
                    return icon;
                }
            }
        }
        return null;
    }

    private TLObject loadDialogObject(long dialogId) {
        if (DialogObject.isUserDialog(dialogId)) {
            TLRPC.User user = accountInstance.getMessagesController().getUser(dialogId);
            if (user == null) {
                requestPeer(dialogId);
            }
            return user;
        }
        if (DialogObject.isChatDialog(dialogId)) {
            TLRPC.Chat chat = accountInstance.getMessagesController().getChat(-dialogId);
            if (chat == null) {
                requestPeer(dialogId);
            }
            return chat;
        }
        return null;
    }

    /**
     * Templates are built on the UI thread, which must not wait for the storage queue: a long
     * write there froze the car screen. The peer is read in the background, one query for all
     * peers asked for in the same pass.
     */
    private void requestPeer(long dialogId) {
        if (dialogId == 0 || absentPeers.contains(dialogId) || !loadingPeers.add(dialogId) || peerLoadScheduled) {
            return;
        }
        peerLoadScheduled = true;
        AndroidUtilities.runOnUIThread(this::loadRequestedPeers);
    }

    private void loadRequestedPeers() {
        peerLoadScheduled = false;
        ArrayList<Long> userIds = new ArrayList<>();
        ArrayList<Long> chatIds = new ArrayList<>();
        ArrayList<Long> requested = new ArrayList<>(loadingPeers);
        for (long id : requested) {
            if (id > 0) userIds.add(id);
            else chatIds.add(-id);
        }
        accountInstance.getMessagesStorage().getStorageQueue().postRunnable(() -> {
            ArrayList<TLRPC.User> users = userIds.isEmpty()
                    ? new ArrayList<>() : accountInstance.getMessagesStorage().getUsers(userIds);
            ArrayList<TLRPC.Chat> chats = chatIds.isEmpty()
                    ? new ArrayList<>() : accountInstance.getMessagesStorage().getChats(chatIds);
            AndroidUtilities.runOnUIThread(() -> onPeersLoaded(requested, users, chats));
        });
    }

    private void onPeersLoaded(ArrayList<Long> requested, ArrayList<TLRPC.User> users, ArrayList<TLRPC.Chat> chats) {
        loadingPeers.removeAll(requested);
        absentPeers.addAll(requested);
        for (TLRPC.User user : users) {
            accountInstance.getMessagesController().putUser(user, true);
            absentPeers.remove(user.id);
        }
        for (TLRPC.Chat chat : chats) {
            accountInstance.getMessagesController().putChat(chat, true);
            absentPeers.remove(-chat.id);
        }
        if (users.isEmpty() && chats.isEmpty()) {
            return;
        }
        for (Runnable listener : peerListeners) listener.run();
    }

    private static TLRPC.FileLocation extractPhoto(TLObject dialogObject) {
        if (dialogObject instanceof TLRPC.User) {
            TLRPC.User user = (TLRPC.User) dialogObject;
            return user.photo != null ? user.photo.photo_small : null;
        }
        if (dialogObject instanceof TLRPC.Chat) {
            TLRPC.Chat chat = (TLRPC.Chat) dialogObject;
            return chat.photo != null ? chat.photo.photo_small : null;
        }
        return null;
    }

    private static Bitmap renderAvatarDrawable(AvatarDrawable avatarDrawable) {
        try {
            Bitmap bitmap = Bitmap.createBitmap(AVATAR_MAX_SIZE, AVATAR_MAX_SIZE, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            avatarDrawable.setBounds(0, 0, AVATAR_MAX_SIZE, AVATAR_MAX_SIZE);
            avatarDrawable.draw(canvas);
            return bitmap;
        } catch (Throwable ignore) {
            return null;
        }
    }

    private static Bitmap decodeSizedBitmap(String path, int maxSize) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        options.inSampleSize = Math.max(1, Math.max(options.outWidth / maxSize, options.outHeight / maxSize));
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(path, options);
    }

    private static Bitmap circularCrop(Bitmap source) {
        try {
            int size = Math.min(source.getWidth(), source.getHeight());
            if (size <= 0) {
                return null;
            }
            int x = (source.getWidth() - size) / 2;
            int y = (source.getHeight() - size) / 2;
            Bitmap squared = Bitmap.createBitmap(source, x, y, size, size);
            Bitmap output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(output);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new BitmapShader(squared, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
            float radius = size / 2f;
            canvas.drawCircle(radius, radius, radius, paint);
            return output;
        } catch (Throwable ignore) {
            return null;
        }
    }
}
