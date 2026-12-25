package org.telegram.messenger.auto;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.media.CarAudioRecord;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicReference;

final class AutoVoiceRecorder {

    private static final int SAMPLE_RATE = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE;
    private static final int INPUT_BUFFER_SIZE = CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE;
    private static final int ENCODER_FRAME_BYTES = 1920;
    private static final long MAX_RECORD_DURATION_MS = 60_000L;
    /** CarAudioRecord.read(): the host or stopRecording() closed the microphone stream. */
    private static final int END_OF_STREAM = -1;

    interface RecordingCallback {
        void onRecordingStarted();
        void onRecordingSending();
        void onRecordingSent();
        void onRecordingDiscarded();
        void onRecordingError(String error);
    }

    enum Outcome { SEND, DISCARD, FAIL }

    /**
     * The Opus encoder is one set of native globals for the whole process, shared with the phone
     * recorder and not synchronized. Only the owner may touch it, and only from its record thread
     * once that thread runs.
     */
    private static final AtomicReference<AutoVoiceRecorder> ENCODER_OWNER = new AtomicReference<>();

    private final CarContext carContext;
    private final int currentAccount;
    private final long dialogId;
    private final Handler autoStopHandler = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;
    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        // A call or another app took the audio: keep what was said so far, like a host-side stop.
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            stopAndSend();
        }
    };

    private CarAudioRecord carAudioRecord;
    private volatile boolean recording;
    private volatile boolean stopAndSendRequested;
    private volatile boolean cancelRequested;
    private File recordingFile;
    private Thread recordThread;
    private long recordedBytes;
    private volatile RecordingCallback callback;
    private TLRPC.TL_document audioDocument;
    private ByteBuffer fileBuffer;

    AutoVoiceRecorder(@NonNull CarContext carContext, int currentAccount, long dialogId) {
        this.carContext = carContext;
        this.currentAccount = currentAccount;
        this.dialogId = dialogId;
        this.audioManager = (AudioManager) carContext.getSystemService(Context.AUDIO_SERVICE);
    }

    void setCallback(RecordingCallback callback) {
        this.callback = callback;
    }

    void detachCallback() {
        callback = null;
    }

    void startRecording() {
        if (recording) {
            return;
        }
        if (carContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            notifyError("Mic permission denied");
            return;
        }
        if (MediaController.getInstance().isRecordingAudio()) {
            notifyError("Phone is already recording");
            return;
        }
        if (!ENCODER_OWNER.compareAndSet(null, this)) {
            // The previous recording is still closing its file.
            notifyError("Please wait");
            return;
        }
        boolean encoderStarted = false;
        try {
            if (!requestFocus()) {
                ENCODER_OWNER.set(null);
                notifyError("Microphone is busy");
                return;
            }
            carAudioRecord = CarAudioRecord.create(carContext);
            audioDocument = createAudioDocument();
            recordingFile = new File(
                    FileLoader.getDirectory(FileLoader.MEDIA_DIR_AUDIO),
                    System.currentTimeMillis() + "_" + FileLoader.getAttachFileName(audioDocument));
            FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE).mkdirs();
            if (MediaController.getInstance().startOpusEncode(recordingFile.getPath(), SAMPLE_RATE) == 0) {
                throw new IllegalStateException("Failed to init encoder");
            }
            encoderStarted = true;
            fileBuffer = ByteBuffer.allocateDirect(ENCODER_FRAME_BYTES);
            fileBuffer.order(ByteOrder.nativeOrder());
            fileBuffer.rewind();

            carAudioRecord.startRecording();
            recording = true;
            recordedBytes = 0;
            recordThread = new Thread(this::recordLoop, "AutoVoiceRecorder");
            recordThread.start();
            autoStopHandler.postDelayed(this::stopAndSend, MAX_RECORD_DURATION_MS);
            notifyStarted();
        } catch (Exception e) {
            FileLog.e(e);
            recording = false;
            stopRecorder();
            abandonFocus();
            if (encoderStarted) {
                MediaController.getInstance().stopOpusEncode();
            }
            ENCODER_OWNER.set(null);
            deleteRecordingFile();
            notifyError("Recording failed");
        }
    }

    void stopAndSend() {
        if (!recording || cancelRequested) {
            return;
        }
        stopAndSendRequested = true;
        recording = false;
        autoStopHandler.removeCallbacksAndMessages(null);
        stopRecorder();
    }

    /** The record thread closes the encoder and deletes the file; it may still be writing now. */
    void cancelAndDiscard() {
        cancelRequested = true;
        recording = false;
        autoStopHandler.removeCallbacksAndMessages(null);
        stopRecorder();
    }

    private void recordLoop() {
        MediaController mediaController = MediaController.getInstance();
        byte[] readBuffer = new byte[INPUT_BUFFER_SIZE];
        boolean failed = false;
        boolean phoneTookEncoder = false;

        try {
            while (recording && !cancelRequested) {
                int bytesRead = carAudioRecord.read(readBuffer, 0, readBuffer.length);
                // The phone recorder re-initializes the shared encoder: from here it is not ours.
                phoneTookEncoder = mediaController.isRecordingAudio();
                if (phoneTookEncoder || bytesRead == END_OF_STREAM) {
                    break;
                }
                if (bytesRead < 0) {
                    failed = true;
                    break;
                }
                if (bytesRead > 0) {
                    recordedBytes += bytesRead;
                    writePcm(readBuffer, bytesRead, false, mediaController);
                }
            }
        } catch (Exception e) {
            // Stopping closes the stream under a blocked read; that is not a failure.
            if (recording) {
                FileLog.e(e);
                failed = true;
            }
        }
        recording = false;
        autoStopHandler.removeCallbacksAndMessages(null);
        stopRecorder();

        Outcome outcome = resolveOutcome(cancelRequested, stopAndSendRequested, failed, phoneTookEncoder, recordedBytes);
        if (!phoneTookEncoder && !mediaController.isRecordingAudio()) {
            try {
                if (outcome == Outcome.SEND) {
                    writePcm(null, 0, true, mediaController);
                }
            } catch (Exception e) {
                FileLog.e(e);
                outcome = Outcome.FAIL;
            }
            mediaController.stopOpusEncode();
        } else if (outcome == Outcome.SEND) {
            outcome = Outcome.FAIL;
        }
        ENCODER_OWNER.compareAndSet(this, null);
        abandonFocus();

        if (outcome == Outcome.SEND) {
            finishAndSend(durationMs(recordedBytes));
            return;
        }
        deleteRecordingFile();
        if (outcome == Outcome.DISCARD) {
            notifyDiscarded();
        } else {
            notifyError("Recording failed");
        }
    }

    /**
     * What happens to the file once the loop ends. A stop closes the stream, so the read may
     * report its end or an error: a requested stop always sends what was recorded. When the host
     * ends the stream itself, the recorded part is sent too.
     */
    static Outcome resolveOutcome(boolean cancelled, boolean stopRequested, boolean failed,
                                  boolean phoneTookEncoder, long recordedBytes) {
        if (cancelled) return Outcome.DISCARD;
        if (phoneTookEncoder || recordedBytes <= 0) return Outcome.FAIL;
        return failed && !stopRequested ? Outcome.FAIL : Outcome.SEND;
    }

    /** 16-bit mono PCM. Wall-clock time would include the microphone's start-up and shutdown. */
    static long durationMs(long pcmBytes) {
        return pcmBytes * 1000L / (SAMPLE_RATE * 2L);
    }

    private void writePcm(byte[] bytes, int length, boolean flush, MediaController mediaController) {
        int offset = 0;
        while (offset < length) {
            int copySize = Math.min(length - offset, fileBuffer.remaining());
            fileBuffer.put(bytes, offset, copySize);
            offset += copySize;
            if (!fileBuffer.hasRemaining()) {
                fileBuffer.rewind();
                writeFrame(mediaController, fileBuffer.limit());
            }
        }
        if (flush && fileBuffer.position() > 0) {
            int finalSize = fileBuffer.position();
            fileBuffer.rewind();
            writeFrame(mediaController, finalSize);
        }
    }

    private void writeFrame(MediaController mediaController, int size) {
        if (mediaController.writeOpusFrame(fileBuffer, size) == 0) {
            throw new IllegalStateException("Encoder write failed");
        }
        fileBuffer.rewind();
    }

    private void finishAndSend(long durationMs) {
        AndroidUtilities.runOnUIThread(() -> {
            if (cancelRequested || !UserConfig.getInstance(currentAccount).isClientActivated()) {
                deleteRecordingFile();
                notifyDiscarded();
                return;
            }
            notifySending();
            if (recordingFile == null || !recordingFile.exists() || recordingFile.length() == 0) {
                notifyError("Recording file empty");
                return;
            }

            audioDocument.date = ConnectionsManager.getInstance(currentAccount).getCurrentTime();
            audioDocument.size = (int) recordingFile.length();

            TLRPC.TL_documentAttributeAudio audioAttribute = new TLRPC.TL_documentAttributeAudio();
            audioAttribute.voice = true;
            audioAttribute.duration = durationMs / 1000.0;
            audioAttribute.waveform = MediaController.getWaveform(recordingFile.getAbsolutePath());
            if (audioAttribute.waveform != null) {
                audioAttribute.flags |= 4;
            }
            audioDocument.attributes.clear();
            audioDocument.attributes.add(audioAttribute);

            TLRPC.TL_documentAttributeFilename filenameAttribute = new TLRPC.TL_documentAttributeFilename();
            filenameAttribute.file_name = "voice.ogg";
            audioDocument.attributes.add(filenameAttribute);

            AccountInstance.getInstance(currentAccount).getSendMessagesHelper().sendMessage(
                    SendMessagesHelper.SendMessageParams.of(
                            audioDocument, null, recordingFile.getAbsolutePath(),
                            dialogId, null, null, null, null,
                            null, null, true, 0, 0, 0, null, null, false
                    ));
            notifySent();
        });
    }

    private TLRPC.TL_document createAudioDocument() {
        TLRPC.TL_document document = new TLRPC.TL_document();
        document.file_reference = new byte[0];
        document.dc_id = Integer.MIN_VALUE;
        document.id = SharedConfig.getLastLocalId();
        document.user_id = UserConfig.getInstance(currentAccount).getClientUserId();
        document.mime_type = "audio/ogg";
        SharedConfig.saveConfig();
        return document;
    }

    private void stopRecorder() {
        try {
            if (carAudioRecord != null) {
                carAudioRecord.stopRecording();
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    private boolean requestFocus() {
        return audioManager == null || audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (audioManager != null) {
            audioManager.abandonAudioFocus(focusListener);
        }
    }

    private void deleteRecordingFile() {
        if (recordingFile != null && recordingFile.exists()) {
            recordingFile.delete();
        }
    }

    private void notifyStarted() {
        AndroidUtilities.runOnUIThread(() -> {
            if (callback != null) {
                callback.onRecordingStarted();
            }
        });
    }

    private void notifySending() {
        AndroidUtilities.runOnUIThread(() -> {
            if (callback != null) {
                callback.onRecordingSending();
            }
        });
    }

    private void notifySent() {
        AndroidUtilities.runOnUIThread(() -> {
            if (callback != null) {
                callback.onRecordingSent();
            }
        });
    }

    private void notifyDiscarded() {
        AndroidUtilities.runOnUIThread(() -> {
            if (callback != null) {
                callback.onRecordingDiscarded();
            }
        });
    }

    private void notifyError(String error) {
        AndroidUtilities.runOnUIThread(() -> {
            if (callback != null) {
                callback.onRecordingError(error);
            }
        });
    }
}
