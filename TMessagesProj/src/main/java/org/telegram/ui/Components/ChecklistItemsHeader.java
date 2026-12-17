package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Dictation.DictationController;
import org.telegram.ui.Dictation.DictationGlow;

final class ChecklistItemsHeader extends LinearLayout {
    ChecklistItemsHeader(Context context, Theme.ResourcesProvider resourcesProvider, OnClickListener onDictate) {
        super(context);
        boolean rtl = LocaleController.isRTL;
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
        setPadding(dp(rtl ? 12 : 21), dp(4), dp(rtl ? 21 : 12), 0);

        HeaderCell title = new HeaderCell(context, Theme.key_windowBackgroundWhiteBlueHeader, 0, 0, false, resourcesProvider);
        title.setText(getString(R.string.TodoItemsTitle));
        title.getTextView().setMaxLines(1);
        addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, rtl ? 8 : 0, 0, rtl ? 0 : 8, 0));

        DictateButton dictate = new DictateButton(context, resourcesProvider, rtl);
        dictate.setOnClickListener(onDictate);
        addView(dictate, rtl ? 0 : 1, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 48));
    }

    static boolean animationsEnabled() {
        return SharedConfig.animationsEnabled() && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
    }

    /** The voice field's moving blue / violet gradient, with a glint across the whole action. */
    private static final class DictateButton extends Button {
        private final Theme.ResourcesProvider theme;
        private final AiButtonDrawable icon;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();
        private final LinearGradient sheen = new LinearGradient(0, 0, 1, .32f,
            new int[]{0x00ffffff, 0x34ffffff, 0x00ffffff}, null, Shader.TileMode.CLAMP);
        private LinearGradient gradient;
        private int accent;
        private long started;

        DictateButton(Context context, Theme.ResourcesProvider theme, boolean rtl) {
            super(context, null, 0);
            this.theme = theme;
            setText(getString(R.string.ChecklistMicrophone));
            setContentDescription(getString(R.string.ChecklistDictate));
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
            setTypeface(AndroidUtilities.bold());
            setTextColor(Color.WHITE);
            setMaxLines(1);
            setEllipsize(TextUtils.TruncateAt.END);
            setGravity(Gravity.CENTER);
            icon = new AiButtonDrawable(context);
            icon.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            setCompoundDrawablesWithIntrinsicBounds(rtl ? null : icon, null, rtl ? icon : null, null);
            setCompoundDrawablePadding(dp(3));
            setPadding(dp(rtl ? 13 : 7), 0, dp(rtl ? 7 : 13), 0);
            if (animationsEnabled()) ScaleStateListAnimator.apply(this, .06f, 1.5f);
        }

        private int tone(int color) {
            return DictationController.readableTone(DictationGlow.hueTo(color, accent), Color.WHITE, false);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            started = SystemClock.uptimeMillis();
            if (animationsEnabled()) icon.animate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int color = Theme.getColor(Theme.key_chat_messagePanelSend, theme);
            if (gradient == null || color != accent) {
                accent = color;
                gradient = new LinearGradient(0, 0, 1, .2f,
                    new int[]{tone(0xff168cff), tone(0xff435eff), tone(0xff8e5bff)}, null, Shader.TileMode.MIRROR);
                fill.setShader(gradient);
            }
            // The attachment sheet can be non-focusable until the user opens a keyboard.
            boolean animate = isShown() && getWindowVisibility() == VISIBLE && animationsEnabled();
            float t = animate ? (SystemClock.uptimeMillis() - started) % 3600 / 3600f : 0f;
            float w = getWidth(), top = dp(7), bottom = getHeight() - top, r = (bottom - top) / 2f;
            matrix.setScale(w, w);
            matrix.postTranslate(-2 * (1 + .2f * .2f) * w * t, 0);
            gradient.setLocalMatrix(matrix);
            // Keep the 48 dp hit target around the luminous 34 dp pill.
            fill.setAlpha(42);
            canvas.drawRoundRect(0, top - dp(2), w, bottom + dp(2), r + dp(2), r + dp(2), fill);
            fill.setAlpha(isPressed() ? 200 : 255);
            canvas.drawRoundRect(0, top, w, bottom, r, r, fill);
            if (animate) {
                if (t < .45f) {
                    matrix.setScale(w * .55f, w * .55f);
                    matrix.postTranslate(w * (t * 4f - .65f), 0);
                    sheen.setLocalMatrix(matrix);
                    light.setShader(sheen);
                    canvas.drawRoundRect(0, top, w, bottom, r, r, light);
                }
                postInvalidateOnAnimation();
            }
            super.onDraw(canvas);
        }
    }
}
