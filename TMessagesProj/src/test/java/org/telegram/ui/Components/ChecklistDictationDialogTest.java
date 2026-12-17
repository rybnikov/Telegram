package org.telegram.ui.Components;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Application;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.checklist.ChecklistModel;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, qualifiers = "ru-rRU-xhdpi", instrumentedPackages = "org.telegram.messenger",
    shadows = {ChecklistItemsHeaderTest.LocalStrings.class, ChecklistItemsHeaderTest.Settings.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChecklistDictationDialogTest {
    @Test public void onlyTheFinalConfirmedTranscriptIsInserted() {
        ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationLoaderInstance = new ApplicationLoader();
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        AndroidUtilities.density = ApplicationLoader.applicationContext.getResources().getDisplayMetrics().density;
        // The JVM fixture has no APK-only Lottie metadata. Set up just the checkbox paints.
        Theme.checkboxSquare_backgroundPaint = new Paint();
        Theme.checkboxSquare_checkPaint = new Paint();
        Theme.checkboxSquare_eraserPaint = new Paint();
        try (ActivityController<Activity> controller = Robolectric.buildActivity(Activity.class).setup()) {
            AtomicReference<ChecklistModel.Draft> inserted = new AtomicReference<>();
            ChecklistDictationDialog input = new ChecklistDictationDialog(controller.get(), null, 0, 0,
                    (draft, emoji, ready) -> ready.run(draft.items), (draft, items) -> {
                assertEquals(draft.items, items);
                assertTrue(inserted.compareAndSet(null, draft));
                return 0;
            });
            // Open the editor without starting an account, microphone or recognizer.
            BottomSheet dialog = ReflectionHelpers.getField(input, "dialog");
            ChecklistDictationView composer = ReflectionHelpers.getField(input, "view");
            EditText field = composer.field.text;
            CheckBoxCell keep = composer.keepNumbers;
            dialog.show();
            try {
                View add = composer.add;
                assertFalse(add.isEnabled());
                composer.setMode(ChecklistDictationView.Mode.LISTENING, 0);
                assertTrue(field.isEnabled());
                assertFalse(field.isFocusable());
                assertNull(field.getBackground());
                // Add was pressed while listening, then an empty final replaced the provisional words.
                String prefix = "до записи\n";
                field.setText(prefix);
                composer.field.update(prefix, "промежуточный текст", 0);
                assertTrue(add.isEnabled());
                composer.setMode(ChecklistDictationView.Mode.BUSY, 0);
                assertFalse(add.isEnabled());
                assertFalse(composer.mic.isEnabled());
                ReflectionHelpers.setField(input, "convertOnStop", true);
                ReflectionHelpers.callInstanceMethod(input, "finishCapture", ClassParameter.from(String.class, prefix),
                        ClassParameter.from(String.class, ""), ClassParameter.from(String.class, null));
                assertNull(inserted.get());
                assertFalse((boolean) ReflectionHelpers.getField(input, "converting"));
                assertEquals(prefix, field.getText().toString());
                assertTrue(field.isEnabled());
                assertTrue(field.isFocusable());
                assertTrue(add.isEnabled());

                String source = "Первый рис, второй курица, третья приправа для плова.";
                field.setText(source);
                add.performClick();
                assertNull(inserted.get());
                assertEquals(View.VISIBLE, keep.getVisibility());
                assertFalse(keep.isChecked());
                ChecklistModel.Draft preview = ReflectionHelpers.getField(input, "awaitingReview");
                assertEquals(Arrays.asList("рис", "курица", "приправа для плова"), preview.items);
                keep.performClick();
                assertTrue(keep.isChecked());
                assertEquals(source, field.getText().toString());
                field.setText("Первый рис, второй курица, третья соль.");
                assertEquals(View.GONE, keep.getVisibility());
                add.performClick();
                assertNull(inserted.get());
                assertFalse(keep.isChecked());
                keep.performClick();
                add.performClick();
                assertTrue(inserted.get().explicitItems);
                assertEquals(Arrays.asList("Первый рис", "второй курица", "третья соль"), inserted.get().items);
            } finally {
                input.dismiss();
            }
        } finally {
            Theme.checkboxSquare_backgroundPaint = null;
            Theme.checkboxSquare_checkPaint = null;
            Theme.checkboxSquare_eraserPaint = null;
        }
    }
}
