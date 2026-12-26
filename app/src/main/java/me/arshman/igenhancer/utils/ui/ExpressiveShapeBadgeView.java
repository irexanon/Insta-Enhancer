package me.arshman.igenhancer.utils.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.CornerPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.widget.FrameLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.Nullable;

/**
 * Renders Hollowify's Material 3 Expressive geometric badge shapes:
 * - SHAPE_BLOB: 5-lobe organic scalloped badge (Hero Mascot container)
 * - SHAPE_HEXAGON: rounded 6-sided polygon badge (Target Status icon container)
 */
public class ExpressiveShapeBadgeView extends FrameLayout {

    public static final int SHAPE_BLOB = 0;
    public static final int SHAPE_HEXAGON = 1;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shapePath = new Path();
    private int shapeType = SHAPE_BLOB;

    public ExpressiveShapeBadgeView(Context context) {
        super(context);
        init();
    }

    public ExpressiveShapeBadgeView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public ExpressiveShapeBadgeView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        setWillNotDraw(false);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xFF0C0B10);
    }

    public void setShapeType(int shapeType) {
        this.shapeType = shapeType;
        rebuildPath(getWidth(), getHeight());
        invalidate();
    }

    public void setFillColor(@ColorInt int color) {
        fillPaint.setColor(color);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildPath(w, h);
    }

    private void rebuildPath(int w, int h) {
        shapePath.reset();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float minDim = Math.min(w, h);

        if (shapeType == SHAPE_HEXAGON) {
            fillPaint.setPathEffect(new CornerPathEffect(minDim * 0.14f));
            float radius = minDim * 0.48f;
            for (int i = 0; i < 6; i++) {
                double angle = (Math.PI / 3.0) * i - (Math.PI / 2.0);
                float x = cx + (float) (radius * Math.cos(angle));
                float y = cy + (float) (radius * Math.sin(angle));
                if (i == 0) shapePath.moveTo(x, y);
                else shapePath.lineTo(x, y);
            }
            shapePath.close();
        } else {
            fillPaint.setPathEffect(null);
            float baseRadius = minDim * 0.455f;
            float amplitude = baseRadius * 0.085f;
            int lobes = 5;
            int steps = 96;
            for (int i = 0; i <= steps; i++) {
                double angle = (2.0 * Math.PI * i / steps) - (Math.PI / 2.0);
                float r = baseRadius + (float) (amplitude * Math.cos(lobes * angle));
                float x = cx + (float) (r * Math.cos(angle));
                float y = cy + (float) (r * Math.sin(angle));
                if (i == 0) shapePath.moveTo(x, y);
                else shapePath.lineTo(x, y);
            }
            shapePath.close();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawPath(shapePath, fillPaint);
        super.onDraw(canvas);
    }
}
