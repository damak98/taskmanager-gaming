package local.taskman;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class UiKit {
    static final int BG = 0xFF0D1114;
    static final int SURFACE = 0xFF151B20;
    static final int SURFACE_RAISED = 0xFF1E272F;
    static final int SURFACE_PRESSED = 0xFF28333D;
    static final int SURFACE_GAMING = 0xFF241C11;
    static final int SURFACE_GAMING_PRESSED = 0xFF332616;
    static final int BORDER_SUBTLE = 0xFF2B353E;
    static final int BORDER_CONTROL = 0xFF6E8090;
    static final int TEXT_PRIMARY = 0xFFEEF3F6;
    static final int TEXT_SECONDARY = 0xFF9DB0BE;
    static final int AMBER = 0xFFF7B03B;
    static final int RED = 0xFFF47078;

    static final Typeface SANS = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface SANS_BOLD = Typeface.create("sans-serif-medium", Typeface.BOLD);
    static final Typeface MONO = Typeface.MONOSPACE;
    static final Typeface MONO_BOLD = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);

    private UiKit() {
    }

    static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable roundRect(Context ctx, int fillColor, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0) {
            gd.setStroke(Math.max(1, dp(ctx, strokeDp)), strokeColor);
        }
        return gd;
    }

    static RippleDrawable keycapBg(Context ctx, int fill, int border, int pressedFill, int radiusDp) {
        StateListDrawable states = new StateListDrawable();
        states.addState(
            new int[]{android.R.attr.state_focused},
            roundRect(ctx, pressedFill, AMBER, 2, radiusDp)
        );
        states.addState(
            new int[]{android.R.attr.state_pressed},
            roundRect(ctx, pressedFill, border, 1, radiusDp)
        );
        states.addState(
            new int[]{-android.R.attr.state_enabled},
            roundRect(ctx, SURFACE, BORDER_SUBTLE, 1, radiusDp)
        );
        states.addState(
            new int[0],
            roundRect(ctx, fill, border, 1, radiusDp)
        );
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), states, null);
    }

    static TextView label(Context ctx, String text, int sp, int color, Typeface typeface) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(2, sp);
        tv.setTextColor(color);
        tv.setTypeface(typeface);
        return tv;
    }

    static TextView keycapButton(Context ctx, String text, int sp, int textColor, int fill, int border, int pressedFill, int radiusDp) {
        TextView tv = label(ctx, text, sp, textColor, SANS_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(ctx, 44));
        tv.setMinWidth(dp(ctx, 44));
        tv.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        tv.setBackground(keycapBg(ctx, fill, border, pressedFill, radiusDp));
        tv.setFocusable(true);
        tv.setClickable(true);
        return tv;
    }

    static final class GamingSwitch extends FrameLayout {
        private final FrameLayout track;
        private final View thumb;
        private final int thumbSize;
        private final int trackPad;

        GamingSwitch(Context ctx) {
            super(ctx);
            int width = dp(ctx, 64);
            int height = dp(ctx, 44);
            setMinimumWidth(width);
            setMinimumHeight(height);
            setFocusable(true);
            setClickable(true);

            StateListDrawable focusRing = new StateListDrawable();
            focusRing.addState(new int[]{android.R.attr.state_focused}, roundRect(ctx, 0x00000000, AMBER, 2, 12));
            focusRing.addState(new int[0], roundRect(ctx, 0x00000000, 0x00000000, 0, 12));
            setBackground(focusRing);

            this.track = new FrameLayout(ctx);
            FrameLayout.LayoutParams trackLp = new FrameLayout.LayoutParams(dp(ctx, 56), dp(ctx, 30));
            trackLp.gravity = Gravity.CENTER;
            addView(this.track, trackLp);

            this.thumbSize = dp(ctx, 22);
            this.trackPad = dp(ctx, 4);
            this.thumb = new View(ctx);
            FrameLayout.LayoutParams thumbLp = new FrameLayout.LayoutParams(this.thumbSize, this.thumbSize);
            thumbLp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
            thumbLp.leftMargin = this.trackPad;
            thumbLp.rightMargin = this.trackPad;
            this.track.addView(this.thumb, thumbLp);

            setState(false, false);
        }

        void setState(boolean on, boolean pending) {
            Context ctx = getContext();
            if (on) {
                this.track.setBackground(roundRect(ctx, AMBER, AMBER, 1, 15));
                this.thumb.setBackground(roundRect(ctx, BG, BG, 0, 11));
            } else if (pending) {
                this.track.setBackground(roundRect(ctx, SURFACE_GAMING, AMBER, 2, 15));
                this.thumb.setBackground(roundRect(ctx, AMBER, AMBER, 0, 11));
            } else {
                this.track.setBackground(roundRect(ctx, SURFACE_RAISED, BORDER_CONTROL, 1, 15));
                this.thumb.setBackground(roundRect(ctx, TEXT_PRIMARY, TEXT_PRIMARY, 0, 11));
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) this.thumb.getLayoutParams();
            lp.gravity = Gravity.CENTER_VERTICAL | (on ? Gravity.END : Gravity.START);
            this.thumb.setLayoutParams(lp);
            setContentDescription(on
                ? "Gaming Mode switch, ON, tap to turn off and restore frozen apps"
                : (pending
                    ? "Gaming Mode switch, restore pending, tap to restore frozen apps"
                    : "Gaming Mode switch, OFF, tap to enable Gaming Mode"));
        }
    }

    static final class RamMeter extends FrameLayout {
        private final View fillView;
        private int percent = 0;

        RamMeter(Context ctx) {
            super(ctx);
            setBackground(roundRect(ctx, SURFACE_RAISED, BORDER_SUBTLE, 1, 3));
            this.fillView = new View(ctx);
            addView(this.fillView, new FrameLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT));
        }

        void setUsage(int percent, boolean highlight) {
            this.percent = Math.max(0, Math.min(100, percent));
            int color = highlight ? AMBER : TEXT_SECONDARY;
            this.fillView.setBackground(roundRect(getContext(), color, color, 0, 3));
            post(this::applyWidth);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            applyWidth();
        }

        private void applyWidth() {
            int w = getWidth();
            if (w > 0) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) this.fillView.getLayoutParams();
                lp.width = this.percent == 0 ? 0 : Math.max(dp(getContext(), 4), Math.round((w * this.percent) / 100.0f));
                this.fillView.setLayoutParams(lp);
            }
        }
    }
}
