package me.arshman.igenhancer.utils.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.Nullable;

/**
 * Hollowify-style Material 3 Expressive surface card with a 28dp rounded clip,
 * optional 1dp translucent stroke, and an atmospheric translucent accent orb
 * drawn behind the content (matching Hollowify HomeRootSection.kt drawBehind).
 */
public class HollowifyOrbCardLayout extends LinearLayout {

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        bgPaint.setColor(0xFF4F378A);

        orbPaint.setStyle(Paint.Style.FILL);
        orbPaint.setColor(0x24CFBCFF);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(strokeWidthPx);
        strokePaint.setColor(0x3DCFBCFF);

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
        if (bgPaint.getColor() == backgroundColor
                && orbPaint.getColor() == orbColor
                && strokePaint.getColor() == strokeColor
                && hasStroke == showStroke
                && orbCenterXRatio == orbXRatio
                && orbCenterYRatio == orbYRatio
                && orbRadiusHeightRatio == orbRadiusRatio) {
            return;
        }
        bgPaint.setColor(backgroundColor);
        orbPaint.setColor(orbColor);
        strokePaint.setColor(strokeColor);
        hasStroke = showStroke;
        orbCenterXRatio = orbXRatio;
        orbCenterYRatio = orbYRatio;
        orbRadiusHeightRatio = orbRadiusRatio;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        cardRect.set(0f, 0f, w, h);
        float half = strokeWidthPx / 2f;
        strokeRect.set(half, half, w - half, h - half);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRoundRect(cardRect, cornerRadiusPx, cornerRadiusPx, bgPaint);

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
