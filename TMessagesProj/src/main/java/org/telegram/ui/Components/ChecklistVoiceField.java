package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.text.InputType;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Dictation.DictationController;
import org.telegram.ui.Dictation.DictationGlow;
import org.telegram.ui.Dictation.DictationTextAnimator;

/** The live and editable transcript share a layout, including line breaks and scroll position. */
final class ChecklistVoiceField extends FrameLayout {
    final EditText text;
    private final DictationGlow glow = new DictationGlow();
    private final DictationTextAnimator words;
    private final RectF bubble = new RectF();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int outline, accent;
    private boolean listening;
    private float level, smoothLevel;
    private long lastFrame;

    ChecklistVoiceField(Context context, Theme.ResourcesProvider theme) {
        super(context);
        int background = Theme.getColor(Theme.key_dialogBackground, theme);
        int foreground = Theme.getColor(Theme.key_dialogTextBlack, theme);
        int send = Theme.getColor(Theme.key_chat_messagePanelSend, theme);
        boolean dark = DictationGlow.isDark(background);
        int surface = ColorUtils.blendARGB(background, foreground, dark ? .065f : .042f);
        accent = DictationController.readableTone(send, surface, dark);
        outline = Theme.multAlpha(foreground, dark ? .12f : .08f);
        fill.setColor(surface);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(AndroidUtilities.dpf2(1));
        glow.setDark(dark);
        glow.setDayPalette(background, send);
        // VoiceFieldOverlay's softer night rim.
        glow.setNightTune(.70f, .60f, .85f);
        setWillNotDraw(false);

        int hint = ColorUtils.blendARGB(surface, foreground, .74f);
        // The same subtle moving tint as the live voice field, only while the hint is visible.
        text = new EditText(context) {
            private final Matrix matrix = new Matrix();
            private final LinearGradient shimmer = new LinearGradient(0, 0, dp(170), 0,
                hint, ColorUtils.blendARGB(hint, accent, .52f), Shader.TileMode.MIRROR);

            @Override
            protected void onDraw(Canvas canvas) {
                if (listening && length() == 0 && ChecklistItemsHeader.animationsEnabled()) {
                    matrix.setTranslate(dp(340) * (SystemClock.uptimeMillis() % 6000L) / 6000f, 0);
                    shimmer.setLocalMatrix(matrix);
                    getPaint().setShader(shimmer);
                    super.onDraw(canvas);
                    getPaint().setShader(null);
                    postInvalidateOnAnimation();
                } else {
                    super.onDraw(canvas);
                }
            }
        };
        text.setBackground(null);
        text.setTextColor(foreground);
        text.setHintTextColor(hint);
        text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        text.setHighlightColor(Theme.multAlpha(send, .3f));
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.CENTER_VERTICAL);
        text.setIncludeFontPadding(false);
        text.setMaxLines(6);
        text.setVerticalFadingEdgeEnabled(true);
        text.setFadingEdgeLength(dp(8));
        text.setMinHeight(dp(52));
        text.setPadding(dp(17), dp(14), dp(17), dp(14));
        text.setHint(getString(R.string.ChecklistDictationExample));
        text.setOnFocusChangeListener((v, focused) -> invalidate());
        addView(text, LayoutHelper.createFrame(-1, -2, Gravity.CENTER, 16, 11, 16, 11));
        words = new DictationTextAnimator(text, .8f);
        words.setColors(accent, foreground, dark);
        words.setWordListener(this::onWordBorn);
    }

    private void onWordBorn(int start, int end) {
        Layout layout = text.getLayout();
        if (!listening || layout == null || end > layout.getText().length()) return;
        int line = layout.getLineForOffset(start);
        float x = text.getLeft() + text.getTotalPaddingLeft() - text.getScrollX();
        float y = text.getTop() + text.getTotalPaddingTop() - text.getScrollY();
        float left = layout.getPrimaryHorizontal(start);
        float right = line == layout.getLineForOffset(end) ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
        glow.emitWord(x + Math.min(left, right), y + layout.getLineTop(line),
            x + Math.max(left, right), y + layout.getLineBottom(line), smoothLevel);
    }

    void setMode(boolean listening, boolean editable) {
        if (this.listening != listening) {
            this.listening = listening;
            level = smoothLevel = 0;
            lastFrame = 0;
            glow.resetParticles();
            words.clear();
            if (listening) DictationGlow.setNightAccent(accent);
        }
        if (!editable) {
            AndroidUtilities.hideKeyboard(text);
            text.clearFocus();
            BaseInputConnection.removeComposingSpans(text.getText());
        }
        // Keep the text at full contrast while the recognizer owns the tail.
        text.setFocusable(editable);
        text.setFocusableInTouchMode(editable);
        text.setCursorVisible(editable);
        text.setLongClickable(editable);
        text.setShowSoftInputOnFocus(editable);
        invalidate();
    }

    void setLevel(float value) {
        level = value;
    }

    void update(String prefix, String phrase, int stable) {
        String combined = ChecklistDictationInput.append(prefix, phrase);
        if (ChecklistItemsHeader.animationsEnabled()) {
            String tail = combined.substring(prefix.length());
            int confirmed = stable < 0 ? -1 : Math.max(0, stable + tail.length() - phrase.length());
            words.setRegionText(prefix.length(), tail, confirmed);
        } else {
            text.setText(combined);
        }
        text.setSelection(text.length());
        text.bringPointIntoView(text.length());
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        bubble.set(text.getLeft(), text.getTop(), text.getRight(), text.getBottom());
        float r = dp(24);
        canvas.drawRoundRect(bubble, r, r, fill);
        if (listening && ChecklistItemsHeader.animationsEnabled()) {
            long now = SystemClock.uptimeMillis();
            float dt = lastFrame == 0 ? 16 : Math.min(64, now - lastFrame);
            lastFrame = now;
            smoothLevel += (level - smoothLevel) * Math.min(1f, dt / (level > smoothLevel ? 65 : 200));
            glow.draw(canvas, bubble, r, 1, -1, smoothLevel);
            postInvalidateOnAnimation();
        } else {
            border.setColor(listening || text.hasFocus() ? accent : outline);
            canvas.drawRoundRect(bubble, r, r, border);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        words.clear();
        super.onDetachedFromWindow();
    }
}
