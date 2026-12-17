package org.telegram.ui.Components;

import static org.junit.Assert.*;
import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.os.Handler;
import android.os.Looper;
import android.text.Spanned;
import android.text.style.BulletSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.util.ReflectionHelpers;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.checklist.ChecklistEmojiModel;
import org.telegram.messenger.checklist.ChecklistModel;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeColors;
import org.telegram.ui.Components.ChecklistDictationView.Mode;
import org.telegram.ui.Dictation.Dictation;
import org.telegram.ui.Dictation.DictationTextAnimator;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, qualifiers = "ru-rRU-w360dp-h800dp-xhdpi", instrumentedPackages = "org.telegram.messenger",
    shadows = {ChecklistItemsHeaderTest.LocalStrings.class, ChecklistItemsHeaderTest.Settings.class,
        ChecklistDictationViewTest.Permission.class, ChecklistDictationViewTest.Simulation.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChecklistDictationViewTest {
    private ActivityController<Activity> controller;
    private Activity activity;
    private boolean previousSystemEmoji;

    @Implements(PermissionRequest.class)
    public static class Permission {
        @Implementation public static boolean hasPermission(String permission) { return true; }
    }

    // Exercise the real recognizer's scripted live results and delayed final without downloads or a microphone.
    @Implements(Dictation.class)
    public static class Simulation {
        @Implementation public static boolean isSimulated() { return true; }
        @Implementation public static void refreshModels() {}
    }

    @Before public void setup() {
        // Step the frame clock with idle(), including individual frames of the word animation.
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationLoaderInstance = new ApplicationLoader();
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        AndroidUtilities.density = ApplicationLoader.applicationContext.getResources().getDisplayMetrics().density;
        // The JVM test APK compresses emoji.pack, so it cannot be memory-mapped like the app asset.
        previousSystemEmoji = SharedConfig.useSystemEmoji;
        SharedConfig.useSystemEmoji = true;
        Theme.checkboxSquare_backgroundPaint = new Paint();
        Theme.checkboxSquare_checkPaint = new Paint();
        Theme.checkboxSquare_eraserPaint = new Paint();
        Theme.checkboxSquare_eraserPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        controller = Robolectric.buildActivity(Activity.class).setup();
        activity = controller.get();
    }

    @After public void cleanup() {
        SharedConfig.useSystemEmoji = previousSystemEmoji;
        controller.close();
        Theme.checkboxSquare_backgroundPaint = null;
        Theme.checkboxSquare_checkPaint = null;
        Theme.checkboxSquare_eraserPaint = null;
    }

    @Test public void liveTextStaysReadableAndRevisionsPreserveThePrefix() throws Exception {
        checkComposer("darkblue");
        checkComposer("day");
    }

    @Test public void tapToEditResumePauseAndDismissStopTheRightSession() throws Exception {
        Theme.ResourcesProvider colors = theme("darkblue");
        ChecklistDictationDialog input = new ChecklistDictationDialog(activity, colors, 0, 0,
            (draft, emoji, ready) -> ready.run(draft.items),
            (draft, items) -> { throw new AssertionError("Unexpected insertion"); });
        ChecklistDictationView view = ReflectionHelpers.getField(input, "view");
        BottomSheet dialog = ReflectionHelpers.getField(input, "dialog");
        EditText text = view.field.text;
        input.show();
        try {
            idle(2050);
            assertTrue(dialog.isShowing());
            assertTrue(text.length() > 0);
            assertFalse(text.isFocusable());
            assertTrue(view.add.isEnabled());
            assertTrue(text.performClick());
            assertFalse(view.mic.isEnabled());
            assertFalse(view.add.isEnabled());
            idle(450);
            assertTrue(text.isFocusable());
            assertTrue(text.hasFocus());
            assertTrue(view.mic.isEnabled());
            text.setText("Исправленный пункт\n");
            view.mic.performClick();
            idle(2050);
            assertTrue(text.getText().toString().startsWith("Исправленный пункт\n"));
            assertTrue(text.length() > "Исправленный пункт\n".length());
            input.pauseCapture();
            assertTrue(text.isFocusable());
            String paused = text.getText().toString();
            idle(1500);
            assertEquals(paused, text.getText().toString());
            view.mic.performClick();
            assertNotNull(ReflectionHelpers.getField(input, "recognizer"));
            view.close.performClick();
            assertTrue(dialog.isDismissed());
            assertNull(ReflectionHelpers.getField(input, "recognizer"));
            idle(900);
            assertEquals(paused, text.getText().toString());
        } finally {
            input.dismiss();
        }
    }

    @Test @Config(qualifiers = "en-rUS-w320dp-h640dp-xhdpi")
    public void compactEnglishComposer() throws Exception {
        checkComposer("darkblue");
    }

    @Test public void delayedSuggestionsRespectEditsNumberingAndTheAccountSwitch() throws Exception {
        Theme.ResourcesProvider colors = theme("darkblue");
        AtomicReference<Utilities.Callback<List<String>>> pending = new AtomicReference<>();
        AtomicReference<List<String>> inserted = new AtomicReference<>();
        ChecklistDictationDialog.Prepare prepare = (draft, enabled, ready) -> {
            if (enabled) pending.set(ready);
            else ready.run(draft.items);
        };
        ChecklistDictationDialog.Editor editor = (draft, items) -> {
            assertTrue(inserted.compareAndSet(null, items));
            return 0;
        };
        ChecklistDictationDialog input = new ChecklistDictationDialog(activity, colors, 0, 0, prepare, editor);
        BottomSheet sheet = ReflectionHelpers.getField(input, "dialog");
        ChecklistDictationView view = ReflectionHelpers.getField(input, "view");
        TextView preview = ReflectionHelpers.getField(view, "preview");
        sheet.show();
        try {
            String sentence = "Первый рис, второй курица, третья соль.";
            view.field.text.setText(sentence);
            view.add.performClick();
            assertFalse(view.add.isEnabled());
            Utilities.Callback<List<String>> stale = pending.getAndSet(null);
            view.emoji.performClick();
            assertFalse(view.emoji.isSelected());
            assertTrue(view.add.isEnabled());
            stale.run(Arrays.asList("🍚 рис", "🍗 курица", "🧂 соль"));
            assertEquals("рис\nкурица\nсоль", preview.getText().toString());
            ChecklistDictationDialog sameAccount = new ChecklistDictationDialog(activity, colors, 0, 0, prepare, editor);
            ChecklistDictationDialog otherAccount = new ChecklistDictationDialog(activity, colors, 1, 0, prepare, editor);
            assertFalse(((ChecklistDictationView) ReflectionHelpers.getField(sameAccount, "view")).emoji.isSelected());
            assertTrue(((ChecklistDictationView) ReflectionHelpers.getField(otherAccount, "view")).emoji.isSelected());
            view.emoji.performClick();
            view.field.text.setText("Первый рис, второй чай, третья соль.");
            pending.getAndSet(null).run(Arrays.asList("🍚 рис", "🍗 курица", "🧂 соль"));
            assertEquals(View.GONE, preview.getVisibility());
            view.add.performClick();
            stale = pending.getAndSet(null);
            view.keepNumbers.performClick();
            List<String> shown = Arrays.asList("🍚 Первый рис", "🍵 второй чай", "🧂 третья соль");
            pending.getAndSet(null).run(shown);
            stale.run(Arrays.asList("🍚 рис", "🍵 чай", "🧂 соль"));
            assertEquals(android.text.TextUtils.join("\n", shown), preview.getText().toString());
            assertTrue(view.add.isEnabled());
            assertNull(inserted.get());
            view.add.performClick();
            assertEquals(shown, inserted.get());
            assertTrue(sheet.isDismissed());
        } finally {
            input.dismiss();
        }
    }

    @Test public void telegramCanSpanEveryBundledLabelWithoutChangingTheText() throws Exception {
        SharedConfig.useSystemEmoji = false;
        try (BufferedReader labels = new BufferedReader(new InputStreamReader(
                activity.getAssets().open("checklist/emoji-labels.txt"), StandardCharsets.UTF_8))) {
            assertEquals("-", labels.readLine());
            String marker;
            int count = 0;
            while ((marker = labels.readLine()) != null) {
                assertTrue(marker, ChecklistEmojiModel.isMarker(marker));
                String text = marker + " Новый пункт";
                Spanned span = (Spanned) Emoji.replaceEmoji(text, new Paint().getFontMetricsInt(), true);
                assertEquals(text, span.toString());
                assertEquals(marker, 1, span.getSpans(0, span.length(), Emoji.EmojiSpan.class).length);
                count++;
            }
            assertTrue(count > 0);
        }
    }

    @Test public void onlyPlainItemsGetBulletsAndLateResultsNeverInsertIntoAClosedEditor() throws Exception {
        Theme.ResourcesProvider colors = theme("darkblue");
        AtomicReference<Utilities.Callback<List<String>>> pending = new AtomicReference<>();
        ChecklistDictationDialog input = new ChecklistDictationDialog(activity, colors, 0, 0,
            (draft, emoji, ready) -> pending.set(ready),
            (draft, items) -> { throw new AssertionError("Closed sheet inserted a draft"); });
        ChecklistDictationView view = ReflectionHelpers.getField(input, "view");
        BottomSheet dialog = ReflectionHelpers.getField(input, "dialog");
        dialog.show();
        try {
            view.field.text.setText("Молоко и что-нибудь ещё");
            view.review(Arrays.asList("🥛 Молоко", "Что-нибудь ещё"), 0, false);
            TextView preview = ReflectionHelpers.getField(view, "preview");
            Spanned lines = (Spanned) preview.getText();
            BulletSpan[] bullets = lines.getSpans(0, lines.length(), BulletSpan.class);
            assertEquals(1, bullets.length);
            assertEquals(lines.toString().indexOf("Что"), lines.getSpanStart(bullets[0]));
            view.setMode(Mode.BUSY, 0);
            ChecklistModel.Draft draft = ChecklistModel.Draft.lines(Arrays.asList("Молоко", "Что-нибудь ещё"), false);
            ReflectionHelpers.callInstanceMethod(input, "present",
                ReflectionHelpers.ClassParameter.from(ChecklistModel.Draft.class, draft),
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
            assertFalse(view.emoji.isEnabled());
            input.dismiss();
            pending.get().run(Arrays.asList("🥛 Молоко", "Что-нибудь ещё"));
        } finally {
            input.dismiss();
        }
    }

    private void checkComposer(String name) throws Exception {
        Theme.ResourcesProvider theme = theme(name);
        String id = name + "-" + activity.getString(R.string.ChecklistMicrophone);
        int background = theme.getColor(Theme.key_dialogBackground);
        ChecklistDictationView view = new ChecklistDictationView(activity, theme);
        EditText text = view.field.text;
        activity.setContentView(view, new ViewGroup.LayoutParams(-1, -2));
        view.setMode(Mode.LISTENING, 0);
        for (float sample : new float[]{.25f, .65f, .9f, .35f, .6f}) view.onLevel(sample);
        idle(350);
        int width = activity.getResources().getConfiguration().screenWidthDp;
        Bitmap frame = draw(view, width, 560, background, id + "-listen");
        int surface = frame.getPixel(dp(30), view.field.getTop() + view.field.getHeight() / 2);
        assertTrue(ColorUtils.calculateContrast(text.getCurrentHintTextColor(), surface) >= 4.5);
        assertTrue(ColorUtils.calculateContrast(text.getCurrentTextColor(), surface) >= 4.5);
        assertTrue(view.mic.getHeight() >= dp(48));
        assertEquals(dp(48), view.emoji.getWidth());
        assertTrue(view.emoji.createAccessibilityNodeInfo().isCheckable());
        assertTrue(view.emoji.createAccessibilityNodeInfo().isChecked());
        assertEquals(activity.getString(R.string.Stop), view.mic.getContentDescription());
        assertFalse(view.add.isEnabled());
        String prefix = "Купить молоко\n";
        text.setText(prefix);
        view.field.update(prefix, "забрать посылка", 7);
        view.field.update(prefix, "забрать посылку и позвонить маме", 16);
        idle(340);
        draw(view, width, 560, background, id + "-speech");
        assertEquals(prefix + "забрать посылку и позвонить маме", text.getText().toString());
        assertTrue(text.getText().getSpans(0, text.length(), DictationTextAnimator.DraftSpan.class).length > 0);
        assertTrue(view.add.isEnabled());
        view.setMode(Mode.EDIT, R.string.ChecklistDictationHint);
        idle(280);
        assertEquals(0, text.getText().getSpans(0, text.length(), DictationTextAnimator.DraftSpan.class).length);
        assertTrue(text.isFocusable());
        assertEquals(activity.getString(R.string.ChecklistMicrophone), view.mic.getContentDescription());
        draw(view, width, 560, background, id + "-edit");
        text.setText("Первое, купить молоко, второе, забрать посылку, третье, позвонить маме.");
        view.review(Arrays.asList("Купить молоко", "Забрать посылку", "Позвонить маме"), 0, true);
        idle(100);
        draw(view, width, 560, background, id + "-review");
        view.review(Arrays.asList("🥛 Купить молоко", "📦 Забрать посылку", "📞 Позвонить маме"), 0, true);
        idle(100);
        draw(view, width, 560, background, id + "-emoji");
        view.setAutoEmoji(false);
        assertFalse(view.emoji.createAccessibilityNodeInfo().isChecked());
        view.review(Arrays.asList("Купить молоко", "Забрать посылку", "Позвонить маме"), 0, true);
        draw(view, width, 560, background, id + "-plain");
        text.setText("Раз\nДва\nТри\nЧетыре\nПять\nШесть\nСемь\nВосемь");
        view.review(Arrays.asList("Раз", "Два", "Три", "Четыре", "Пять", "Шесть", "Семь", "Восемь"),
            R.string.ChecklistReviewNegation, false);
        Bitmap compact = draw(view, 260, 224, background, id + "-short");
        assertTrue(view.getHeight() <= dp(224));
        assertTrue(((View) view.add.getParent()).getBottom() <= view.getHeight());
        assertEquals(dp(48), view.add.getHeight());
        int controlsTop = ((View) view.add.getParent()).getTop();
        assertEquals(background, compact.getPixel(dp(69), controlsTop + dp(24)));
        assertEquals(background, compact.getPixel(dp(150), controlsTop - dp(2)));
    }

    @Test public void gradientMovesAcrossTheButtonBeyondTheInitialIconAnimation() throws Exception {
        Theme.ResourcesProvider theme = theme("darkblue");
        ChecklistItemsHeader header = new ChecklistItemsHeader(activity, theme, v -> {});
        activity.setContentView(header, new ViewGroup.LayoutParams(-1, -2));
        idle(48);
        controller.windowFocusChanged(false); // The attachment window need not own keyboard focus.
        idle(1500);
        int background = theme.getColor(Theme.key_dialogBackground);
        Bitmap a = draw(header, 328, 80, background, "header");
        idle(650);
        Bitmap b = draw(header, 328, 80, background, "header-later");
        Button action = (Button) header.getChildAt(1);
        assertNotEquals(a.getPixel(action.getRight() - dp(7), action.getTop() + dp(24)),
            b.getPixel(action.getRight() - dp(7), action.getTop() + dp(24)));
    }

    @Test public void reducedMotionPreservesTheLiveTranscriptWithoutAnimatedSpans() throws Exception {
        boolean enabled = SharedConfig.animationsEnabled();
        try {
            SharedConfig.setAnimationsEnabled(false);
            Theme.ResourcesProvider colors = theme("day");
            ChecklistDictationView view = new ChecklistDictationView(activity, colors);
            activity.setContentView(view, new ViewGroup.LayoutParams(-1, -2));
            view.setMode(Mode.LISTENING, 0);
            view.field.text.setText("Молоко");
            view.field.update("Молоко", "и хлеб", 0);
            view.onLevel(1);
            idle(400);
            EditText text = view.field.text;
            assertEquals("Молоко и хлеб", text.getText().toString());
            assertEquals(0, text.getText().getSpans(0, text.length(), DictationTextAnimator.DraftSpan.class).length);
            assertTrue(view.add.isEnabled());
            int bg = colors.getColor(Theme.key_dialogBackground);
            Bitmap a = draw(view.field, 320, 200, bg, "still");
            idle(750);
            assertTrue(a.sameAs(draw(view.field, 320, 200, bg, "still-later")));
        } finally {
            SharedConfig.setAnimationsEnabled(enabled);
        }
    }

    private static void idle(int ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private Theme.ResourcesProvider theme(String name) throws Exception {
        HashMap<String, Integer> colors = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(activity.getAssets().open(name + ".attheme")))) {
            String line;
            while ((line = reader.readLine()) != null && !line.equals("WPS")) {
                int eq = line.indexOf('=');
                if (eq > 0 && line.substring(eq + 1).matches("-?[0-9]+")) {
                    colors.put(line.substring(0, eq), Integer.parseInt(line.substring(eq + 1)));
                }
            }
        }
        return key -> colors.getOrDefault(ThemeColors.getStringName(key), Theme.getDefaultColor(key));
    }

    // Optional native-graphics snapshots for local visual checks. No chat, audio or device data.
    private static Bitmap draw(View view, int width, int height, int background, String name) throws Exception {
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.AT_MOST));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(background);
        view.draw(canvas);
        String dir = System.getenv("FOLDOGRAM_CHECKLIST_SNAPSHOTS");
        if (dir != null) {
            try (FileOutputStream stream = new FileOutputStream(new File(dir, name + ".png"))) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
            }
        }
        return bitmap;
    }
}
