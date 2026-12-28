package me.arshman.igenhancer.utils.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.Nullable;

import java.util.Arrays;

/**
 * Obsidian + Instagram Gradient surface card with rounded outline clip,
 * optional multi-stop diagonal gradient wash & border, and atmospheric accent orb.
 */
public class HollowifyOrbCardLayout extends LinearLayout {

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gradPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF cardRect = new RectF();
    private final RectF strokeRect = new RectF();

    private float cornerRadiusPx;
    private float strokeWidthPx;
    private float orbCenterXRatio = 0.90f;
    private float orbCenterYRatio = 0.50f;
    private float orbRadiusHeightRatio = 0.78f;
    private boolean hasStroke = false;

    @Nullable
    private int[] bgGradientColors;
    @Nullable
    private int[] strokeGradientColors;

    public HollowifyOrbCardLayout(Context context) {
        super(context);
        init(context);
    }

    public HollowifyOrbCardLayout(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public HollowifyOrbCardLayout(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setWillNotDraw(false);
        cornerRadiusPx = dp(context, 22f);
        strokeWidthPx = dp(context, 1f);

        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0xFF111116);

        gradPaint.setStyle(Paint.Style.FILL);

        orbPaint.setStyle(Paint.Style.FILL);
        orbPaint.setColor(0x22E1306C);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(strokeWidthPx);
        strokePaint.setColor(0x40E1306C);

        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadiusPx);
            }
        });
        setClipToOutline(true);
    }

    public void configureCard(
            @ColorInt int backgroundColor,
            @ColorInt int orbColor,
            @ColorInt int strokeColor,
            boolean showStroke,
            float orbXRatio,
            float orbYRatio,
            float orbRadiusRatio
    ) {
        configureGradientCard(backgroundColor, null, orbColor, strokeColor, null, showStroke, orbXRatio, orbYRatio, orbRadiusRatio);
    }

    public void configureGradientCard(
            @ColorInt int backgroundColor,
            @Nullable int[] gradientColors,
            @ColorInt int orbColor,
            @ColorInt int strokeColor,
            @Nullable int[] strokeGradColors,
            boolean showStroke,
            float orbXRatio,
            float orbYRatio,
            float orbRadiusRatio
    ) {
        if (bgPaint.getColor() == backgroundColor
                && Arrays.equals(this.bgGradientColors, gradientColors)
                && orbPaint.getColor() == orbColor
                && strokePaint.getColor() == strokeColor
                && Arrays.equals(this.strokeGradientColors, strokeGradColors)
                && hasStroke == showStroke
                && orbCenterXRatio == orbXRatio
                && orbCenterYRatio == orbYRatio
                && orbRadiusHeightRatio == orbRadiusRatio) {
            return;
        }
        bgPaint.setColor(backgroundColor);
        this.bgGradientColors = gradientColors != null ? gradientColors.clone() : null;
        orbPaint.setColor(orbColor);
        strokePaint.setColor(strokeColor);
        this.strokeGradientColors = strokeGradColors != null ? strokeGradColors.clone() : null;
        hasStroke = showStroke;
        orbCenterXRatio = orbXRatio;
        orbCenterYRatio = orbYRatio;
        orbRadiusHeightRatio = orbRadiusRatio;
        rebuildShaders(getWidth(), getHeight());
        invalidate();
    }

    private void rebuildShaders(int w, int h) {
        if (w <= 0 || h <= 0) {
            gradPaint.setShader(null);
            strokePaint.setShader(null);
            return;
        }
        if (bgGradientColors != null && bgGradientColors.length >= 2) {
            gradPaint.setShader(new LinearGradient(
                    0f, 0f, w, h,
                    bgGradientColors, null, Shader.TileMode.CLAMP
            ));
        } else {
            gradPaint.setShader(null);
        }
        if (hasStroke && strokeGradientColors != null && strokeGradientColors.length >= 2) {
            strokePaint.setShader(new LinearGradient(
                    0f, 0f, w, h,
                    strokeGradientColors, null, Shader.TileMode.CLAMP
            ));
        } else {
            strokePaint.setShader(null);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cardRect.set(0f, 0f, w, h);
        float half = strokeWidthPx / 2f;
        strokeRect.set(half, half, w - half, h - half);
        rebuildShaders(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, bgPaint);
        if (bgGradientColors != null && bgGradientColors.length >= 2) {
            canvas.drawRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, gradPaint);
        }

        float w = getWidth();
        float h = getHeight();
        if (w > 0 && h > 0) {
            canvas.drawCircle(
                    w * orbCenterXRatio,
                    h * orbCenterYRatio,
                    h * orbRadiusHeightRatio,
                    orbPaint
            );
        }

        if (hasStroke) {
            canvas.drawRoundRect(strokeRect, cornerRadiusPx, cornerRadiusPx, strokePaint);
        }
        super.onDraw(canvas);
    }

    private static float dp(Context context, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()
        );
    }
}
