package org.telegram.ui.Components;

import android.Manifest;
import android.content.Context;
import android.content.res.AssetManager;
import android.widget.EditText;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.checklist.ChecklistEmojiModel;
import org.telegram.messenger.checklist.ChecklistModel;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ChecklistDictationView.Mode;
import org.telegram.ui.Dictation.Dictation;
import org.telegram.ui.Dictation.DictationRecognizer;

import java.io.DataInputStream;
import java.io.InputStream;
import java.util.List;

/** Capture uses the same recognizer, account, dialogue and language routing as the message composer. */
final class ChecklistDictationDialog {
    interface Prepare {
        /** Apply learned boundaries before decorating. Return the final items on the UI thread. */
        void items(ChecklistModel.Draft draft, boolean emoji, Utilities.Callback<List<String>> ready);
    }

    interface Editor {
        /** Returns a localized error if the editable checklist cannot accept this draft. */
        int append(ChecklistModel.Draft draft, List<String> items);
    }

    private static final String AUTO_EMOJI = "checklist_auto_emoji";
    private static ChecklistModel model; // accessed only on globalQueue
    private static ChecklistEmojiModel emojiModel; // likewise, loaded on first use
    private final Context context;
    private final int account;
    private final long dialogId;
    private final Prepare prepare;
    private final Editor editor;
    private final BottomSheet dialog;
    private final ChecklistDictationView view;
    private final EditText transcript;
    private DictationRecognizer recognizer;
    private boolean converting, stopping, convertOnStop, editOnStop, waitingPermission;
    private ChecklistModel.Draft awaitingReview;
    private List<String> reviewItems;
    private int revision;
    private boolean numberedReview;
    private String reviewedText, recognizedLanguage;

    ChecklistDictationDialog(Context context, Theme.ResourcesProvider theme, int account, long dialogId, Prepare prepare, Editor editor) {
        this.context = context;
        this.account = account;
        this.dialogId = dialogId;
        this.prepare = prepare;
        this.editor = editor;
        dialog = new BottomSheet(context, true, theme);
        dialog.setApplyTopPadding(false);
        dialog.setApplyBottomPadding(false);
        dialog.setCanDismissWithSwipe(false);
        dialog.setOnHideListener(d -> releaseCapture());
        view = new ChecklistDictationView(context, dialog.getResourcesProvider());
        dialog.setCustomView(view);
        view.close.setOnClickListener(v -> dismiss());
        view.setAutoEmoji(MessagesController.getMainSettings(account).getBoolean(AUTO_EMOJI, true));
        view.emoji.setOnClickListener(v -> {
            boolean enabled = !v.isSelected();
            view.setAutoEmoji(enabled);
            MessagesController.getMainSettings(account).edit().putBoolean(AUTO_EMOJI, enabled).apply();
            if (awaitingReview != null) present(awaitingReview, numberedReview);
        });
        view.mic.setOnClickListener(v -> toggleMic());
        view.add.setOnClickListener(v -> submit());
        transcript = view.field.text;
        transcript.setOnClickListener(v -> {
            if (recognizer != null && !stopping) {
                editOnStop = true;
                stop(false);
            }
        });
        view.onReviewEdited = this::clearReview;
    }

    void show() {
        dialog.show();
        toggleMic();
    }

    private boolean active() {
        // BottomSheet stays attached during the exit animation.
        return dialog.isShowing() && !dialog.isDismissed();
    }

    void dismiss() {
        releaseCapture();
        if (active()) dialog.dismiss();
    }

    void pauseCapture() {
        if (recognizer != null) {
            releaseCapture();
            editMode(R.string.ChecklistDictationHint);
        }
    }

    private void releaseCapture() {
        if (recognizer != null) recognizer.cancel();
        recognizer = null;
        stopping = convertOnStop = editOnStop = false;
    }

    private void editMode(int message) {
        view.setMode(Mode.EDIT, message);
    }

    private void toggleMic() {
        if (!active() || converting || waitingPermission || stopping) return;
        if (recognizer != null) {
            stop(false);
        } else if (PermissionRequest.hasPermission(Manifest.permission.RECORD_AUDIO)) {
            start();
        } else {
            waitingPermission = true;
            PermissionRequest.requestPermission(Manifest.permission.RECORD_AUDIO, allowed -> {
                waitingPermission = false;
                if (!active()) return;
                if (allowed) {
                    start();
                } else {
                    clearReview();
                    editMode(R.string.ChecklistMicDenied);
                }
            });
        }
    }

    private void start() {
        clearReview();
        recognizedLanguage = null;
        String prefix = transcript.getText().toString();
        view.setMode(Mode.LISTENING, 0);
        Dictation.refreshModels();
        recognizer = new DictationRecognizer(context, account, dialogId, Dictation.isSimulated(), new DictationRecognizer.Listener() {
            @Override public void onLevel(float level) { view.onLevel(level); }
            @Override public void onLanguage(String language) { recognizedLanguage = language; }
            @Override public void onText(String text) { onText(text, -1); }
            @Override public void onText(String text, int stable) {
                if (active() && !stopping) view.field.update(prefix, text, stable);
            }
            @Override public void onStopped(String full, String error) {
                finishCapture(prefix, full, error);
            }
        });
        recognizer.setForceDownload(true); // explicit microphone action, as in DictationController
        recognizer.start();
    }

    private void finishCapture(String prefix, String full, String error) {
        if (!active()) return;
        boolean submit = convertOnStop;
        boolean edit = editOnStop;
        recognizer = null;
        stopping = convertOnStop = editOnStop = false;
        boolean empty = full.trim().isEmpty();
        // A successful final replaces any provisional phrase. On failure keep editable text for recovery.
        if (error == null || !empty) transcript.setText(ChecklistDictationInput.append(prefix, full));
        transcript.setSelection(transcript.length());
        if (error != null) {
            editMode(R.string.ChecklistSpeechFailed);
        } else if (empty) {
            editMode(R.string.ChecklistNoSpeech);
        } else {
            editMode(R.string.ChecklistDictationHint);
            if (submit) convert();
        }
        if (edit && transcript.requestFocus()) AndroidUtilities.showKeyboard(transcript);
    }

    private void stop(boolean submit) {
        stopping = true;
        convertOnStop = submit;
        view.setMode(Mode.BUSY, 0);
        recognizer.stop();
    }

    private void submit() {
        if (!active() || converting || stopping || waitingPermission) return;
        if (recognizer != null) stop(true);
        else if (awaitingReview != null && transcript.getText().toString().trim().equals(reviewedText)) {
            if (reviewItems != null) insert(awaitingReview, reviewItems);
        } else convert();
    }

    private void clearReview() {
        revision++;
        awaitingReview = null;
        reviewItems = null;
        reviewedText = null;
        view.keepNumbers.setOnClickListener(null);
    }

    private void reviewNumbered(ChecklistDictationInput.Numbered proposal) {
        view.keepNumbers.setChecked(false, false);
        Runnable preview = () -> present(ChecklistModel.Draft.lines(
            view.keepNumbers.isChecked() ? proposal.withNumbers : proposal.withoutNumbers, true), true);
        view.keepNumbers.setOnClickListener(v -> {
            view.keepNumbers.setChecked(!view.keepNumbers.isChecked(), true);
            preview.run();
        });
        preview.run();
    }

    private void convert() {
        final String text = transcript.getText().toString().trim();
        clearReview();
        if (text.isEmpty()) {
            editMode(R.string.ChecklistNoItems);
            return;
        }
        AndroidUtilities.hideKeyboard(transcript);
        transcript.clearFocus();
        final boolean russian = ChecklistDictationInput.isRussian(text, recognizedLanguage);
        if (russian) {
            ChecklistDictationInput.Numbered proposal = ChecklistDictationInput.numbered(text);
            if (proposal != null) {
                reviewNumbered(proposal);
                return;
            }
        }
        // A hard line break is an explicit boundary, including in Russian. Soft wrapping never adds one.
        converting = true;
        view.setMode(Mode.BUSY, 0);
        Utilities.globalQueue.postRunnable(() -> {
            ChecklistModel.Draft result = null;
            int error = 0;
            try {
                if (russian && !ChecklistDictationInput.multiline(text)) {
                    result = getModel(context.getAssets()).predict(text);
                } else {
                    result = ChecklistModel.Draft.lines(ChecklistDictationInput.lines(text), !russian);
                }
            } catch (IllegalArgumentException e) {
                error = R.string.ChecklistTooLong;
            } catch (Exception | LinkageError e) {
                FileLog.e(e);
                error = R.string.ChecklistModelFailed;
            }
            final ChecklistModel.Draft draft = result;
            final int failure = error;
            AndroidUtilities.runOnUIThread(() -> {
                if (!active()) return;
                converting = false;
                if (failure != 0 || draft.items.isEmpty()) {
                    editMode(failure != 0 ? failure : R.string.ChecklistNoItems);
                } else {
                    present(draft, false);
                }
            });
        });
    }

    private void present(ChecklistModel.Draft draft, boolean numbered) {
        int request = ++revision;
        boolean review = draft.review || draft.detachedNegation;
        int warning = draft.detachedNegation ? R.string.ChecklistReviewNegation : 0;
        if (review) {
            awaitingReview = draft;
            reviewedText = transcript.getText().toString().trim();
            numberedReview = numbered;
            reviewItems = null;
        } else {
            converting = true;
        }
        prepare.items(draft, view.emoji.isSelected(), items -> {
            // Editing, changing either option or closing the sheet invalidates pending inference.
            if (!active() || revision != request) return;
            if (review) {
                reviewItems = items;
                view.review(items, warning, numbered);
            } else {
                converting = false;
                insert(draft, items);
            }
        });
        if (review && reviewItems == null) {
            view.review(draft.items, warning, numbered);
            view.add.setEnabled(false);
        }
    }

    private void insert(ChecklistModel.Draft draft, List<String> items) {
        int error = editor.append(draft, items);
        if (error == 0) dismiss();
        else {
            clearReview();
            editMode(error);
        }
    }

    static void suggestEmoji(AssetManager assets, List<String> items, int limit, Utilities.Callback<List<String>> ready) {
        Utilities.globalQueue.postRunnable(() -> {
            List<String> result = items;
            try {
                if (emojiModel == null) {
                    try (InputStream labels = assets.open("checklist/emoji-labels.txt")) {
                        emojiModel = new ChecklistEmojiModel(graph(assets, "emoji.onnx"), labels);
                    }
                }
                result = emojiModel.decorate(items, limit);
            } catch (Exception | LinkageError e) {
                // Emoji are optional. A missing or incompatible graph must not lose the draft.
                FileLog.e(e);
            }
            List<String> prepared = result;
            AndroidUtilities.runOnUIThread(() -> ready.run(prepared));
        });
    }

    private static byte[] graph(AssetManager assets, String name) throws java.io.IOException {
        try (DataInputStream input = new DataInputStream(assets.open("checklist/" + name))) {
            // AssetInputStream.available() is the uncompressed length remaining in this asset.
            byte[] graph = new byte[input.available()];
            input.readFully(graph);
            return graph;
        }
    }

    private static ChecklistModel getModel(AssetManager assets) throws Exception {
        if (model == null) {
            try (InputStream vocab = assets.open("checklist/vocab.txt")) {
                model = new ChecklistModel(graph(assets, "checklist.int8.onnx"), vocab);
            }
        }
        return model;
    }
}
