package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.BulletSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Chronometer;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.checklist.ChecklistEmojiModel;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Dictation.DictationController;
import org.telegram.ui.Dictation.DictationGlow;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.util.List;

/** A compact voice composer. Keep the two actions reachable while the transcript or review scrolls. */
final class ChecklistDictationView extends LinearLayout {
    enum Mode { EDIT, LISTENING, BUSY, REVIEW }

    final ChecklistVoiceField field;
    final CheckBoxCell keepNumbers;
    final ImageButton mic, emoji, close;
    final ButtonWithCounterView add;
    private final TextView title, message, preview;
    private final Chronometer timer;
    private final Meter meter;
    private final ScrollView scroll;
    private final int foreground, secondary, accent, red, buttonColor;
    private Mode mode;
    Runnable onReviewEdited;

    ChecklistDictationView(Context context, Theme.ResourcesProvider theme) {
        super(context);
        setOrientation(VERTICAL);
        setFocusableInTouchMode(true);
        setLayoutDirection(LocaleController.isRTL ? LAYOUT_DIRECTION_RTL : LAYOUT_DIRECTION_LTR);
        int background = Theme.getColor(Theme.key_dialogBackground, theme);
        foreground = Theme.getColor(Theme.key_dialogTextBlack, theme);
        secondary = ColorUtils.blendARGB(background, foreground, .66f);
        accent = DictationController.readableTone(Theme.getColor(Theme.key_chat_messagePanelSend, theme),
            background, DictationGlow.isDark(background));
        red = Theme.getColor(Theme.key_text_RedRegular, theme);
        buttonColor = DictationController.readableTone(Theme.getColor(Theme.key_featuredStickers_addButton, theme),
            Color.WHITE, false);

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBaselineAligned(false);
        addView(header, LayoutHelper.createLinear(-1, 48, 10, 4, 10, 0));
        LinearLayout status = new LinearLayout(context);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(10), 0, dp(10), 0);
        status.setBaselineAligned(false);
        header.addView(status, LayoutHelper.createLinear(0, -1, 1f));
        meter = new Meter(context, accent);
        status.addView(meter, LayoutHelper.createLinear(23, 24));
        title = label(18, foreground);
        title.setTypeface(AndroidUtilities.bold());
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        status.addView(title, LayoutHelper.createLinear(0, -2, 1f));
        timer = new Chronometer(context);
        timer.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        timer.setTextColor(secondary);
        timer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        status.addView(timer, LayoutHelper.createLinear(-2, -2, 4, 0, 0, 0));
        emoji = new ImageButton(context, null, 0) {
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                info.setClassName(android.widget.ToggleButton.class.getName());
                info.setCheckable(true);
                info.setChecked(isSelected());
            }
        };
        emoji.setContentDescription(getString(R.string.ChecklistAutoEmoji));
        if (Build.VERSION.SDK_INT >= 26) emoji.setTooltipText(emoji.getContentDescription());
        emoji.setImageResource(R.drawable.input_smile);
        setAutoEmoji(true);
        header.addView(emoji, LayoutHelper.createLinear(48, 48));
        close = new ImageButton(context, null, 0);
        close.setContentDescription(getString(R.string.Cancel));
        close.setImageResource(R.drawable.msg_close);
        close.setColorFilter(secondary, PorterDuff.Mode.SRC_IN);
        close.setBackground(new InsetDrawable(Theme.createSimpleSelectorRoundRectDrawable(dp(15),
            Theme.multAlpha(foreground, .07f), Theme.multAlpha(foreground, .12f)), dp(9)));
        header.addView(close, LayoutHelper.createLinear(48, 48));

        scroll = new ScrollView(context) {
            @Override
            protected void onMeasure(int width, int height) {
                int limit = MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED ? dp(348)
                    : Math.min(dp(348), MeasureSpec.getSize(height));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(10));
        addView(scroll, LayoutHelper.createLinear(-1, -2, 1f));
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        content.setClipChildren(false);
        scroll.addView(content, LayoutHelper.createScroll(-1, -2, Gravity.TOP));
        message = label(14, secondary);
        message.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(message, LayoutHelper.createLinear(-1, -2, 20, 0, 20, 2));
        field = new ChecklistVoiceField(context, theme);
        content.addView(field, LayoutHelper.createLinear(-1, -2));
        preview = label(16, foreground);
        preview.setLineSpacing(dp(4), 1f);
        content.addView(preview, LayoutHelper.createLinear(-1, -2, 22, 4, 22, 6));
        keepNumbers = new CheckBoxCell(context, CheckBoxCell.TYPE_CHECK_BOX_DEFAULT, theme);
        keepNumbers.setText(getString(R.string.ChecklistKeepNumbers), "", false, false);
        content.addView(keepNumbers, LayoutHelper.createLinear(-1, -2));

        LinearLayout actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setBaselineAligned(false);
        addView(actions, LayoutHelper.createLinear(-1, 48, 11, 6, 11, 14));
        mic = new ImageButton(context, null, 0);
        mic.setScaleType(ImageView.ScaleType.CENTER);
        actions.addView(mic, LayoutHelper.createLinear(48, 48, 5, 0, 5, 0));
        add = new ButtonWithCounterView(context, theme).setRound();
        add.setText(getString(R.string.ChecklistInsert));
        actions.addView(add, LayoutHelper.createLinear(0, 48, 1f, 5, 0, 5, 0));
        field.text.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (mode == Mode.REVIEW) {
                    if (onReviewEdited != null) onReviewEdited.run();
                    setMode(Mode.EDIT, R.string.ChecklistDictationHint);
                }
                updateAdd();
            }
        });
        setMode(Mode.EDIT, R.string.ChecklistDictationHint);
    }

    void setAutoEmoji(boolean enabled) {
        int color = enabled ? accent : secondary;
        emoji.setSelected(enabled);
        emoji.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        emoji.setBackground(new InsetDrawable(Theme.createSimpleSelectorRoundRectDrawable(dp(16),
            enabled ? Theme.multAlpha(accent, .14f) : Color.TRANSPARENT, Theme.multAlpha(color, .22f)), dp(8)));
    }

    private TextView label(int size, int color) {
        TextView view = new TextView(getContext());
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        view.setTextColor(color);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return view;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        // Let the halo fade out past the scroll bounds, never the text or the review.
        boolean clip = mode != Mode.LISTENING || scroll.getChildAt(0).getHeight() > scroll.getHeight();
        setClipChildren(clip);
        scroll.setClipChildren(clip);
    }

    void setMode(Mode mode, int info) {
        boolean listening = mode == Mode.LISTENING;
        boolean busy = mode == Mode.BUSY;
        if (this.mode != mode) {
            this.mode = mode;
            field.setMode(listening, !listening && !busy);
            field.text.setMaxLines(mode == Mode.REVIEW ? 3 : 6);
            title.setText(getString(listening ? R.string.ChecklistListening : busy ? R.string.ChecklistFinishing
                : mode == Mode.REVIEW ? R.string.ChecklistReview : R.string.ChecklistTranscript));
            title.setPaddingRelative(listening ? dp(9) : 0, 0, 0, 0);
            meter.setVisibility(listening ? VISIBLE : GONE);
            timer.setVisibility(listening ? VISIBLE : GONE);
            if (listening) {
                timer.setBase(SystemClock.elapsedRealtime());
                timer.start();
            } else {
                timer.stop();
                meter.reset();
            }
            int color = listening ? red : accent;
            mic.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(24),
                Theme.multAlpha(color, .13f), Theme.multAlpha(color, .2f)));
            mic.setContentDescription(getString(listening ? R.string.Stop : R.string.ChecklistMicrophone));
            if (listening) {
                GradientDrawable stop = new GradientDrawable();
                stop.setCornerRadius(dp(4));
                stop.setSize(dp(18), dp(18));
                stop.setColor(red);
                mic.setImageDrawable(stop);
            } else {
                mic.setImageResource(R.drawable.input_mic);
            }
            mic.setColorFilter(color, PorterDuff.Mode.SRC_IN);
            mic.setEnabled(!busy);
            mic.setAlpha(busy ? .45f : 1f);
            emoji.setEnabled(!busy);
            add.setLoading(busy);
            updateAdd();
            if (mode != Mode.REVIEW) {
                preview.setVisibility(GONE);
                keepNumbers.setVisibility(GONE);
            }
            scroll.scrollTo(0, 0);
        }
        message.setVisibility(info == 0 ? GONE : VISIBLE);
        message.setText(info == 0 ? "" : getString(info));
        message.setTextColor(info == R.string.ChecklistDictationHint ? secondary : foreground);
    }

    private void updateAdd() {
        boolean enabled = mode != Mode.BUSY && TextUtils.getTrimmedLength(field.text.getText()) > 0;
        if (enabled == add.isEnabled()) return;
        add.setColor(enabled ? buttonColor : Theme.multAlpha(foreground, .075f));
        add.setTextColor(enabled ? Color.WHITE : foreground);
        add.setEnabled(enabled);
    }

    void onLevel(float level) {
        if (mode != Mode.LISTENING) return;
        field.setLevel(level);
        meter.push(level);
    }

    void review(List<String> items, int warning, boolean numbered) {
        setMode(Mode.REVIEW, warning);
        updateAdd();
        SpannableStringBuilder lines = new SpannableStringBuilder();
        for (String item : items) {
            if (lines.length() > 0) lines.append('\n');
            int start = lines.length();
            lines.append(item);
            int space = item.indexOf(' ');
            if (space <= 0 || !ChecklistEmojiModel.isMarker(item.substring(0, space))) {
                lines.setSpan(new BulletSpan(dp(10), accent), start, lines.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        preview.setText(Emoji.replaceEmoji(lines, preview.getPaint().getFontMetricsInt(), false));
        preview.setVisibility(VISIBLE);
        keepNumbers.setVisibility(numbered ? VISIBLE : GONE);
    }

    @Override
    protected void onDetachedFromWindow() {
        timer.stop();
        super.onDetachedFromWindow();
    }

    /** The last five real microphone samples. Silence leaves five small dots. */
    private static final class Meter extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] samples = new float[5];

        Meter(Context context, int color) {
            super(context);
            paint.setColor(color);
        }

        void reset() {
            java.util.Arrays.fill(samples, 0);
            invalidate();
        }

        void push(float level) {
            if (!ChecklistItemsHeader.animationsEnabled()) return;
            System.arraycopy(samples, 1, samples, 0, samples.length - 1);
            samples[samples.length - 1] = Math.min(1, Math.max(0, level));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float mid = getHeight() / 2f, r = AndroidUtilities.dpf2(1.5f);
            for (int i = 0; i < samples.length; i++) {
                float x = i * (getWidth() - 2 * r) / (samples.length - 1);
                float h = r + samples[i] * dp(9);
                canvas.drawRoundRect(x, mid - h, x + 2 * r, mid + h, r, r, paint);
            }
        }
    }
}
