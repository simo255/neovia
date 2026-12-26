package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Full-page artwork and a single pre-baked cinema vignette with no hard seam. */
final class CinemaBackdrop extends FrameLayout {
    static final int BASE_COLOR = 0xFF0B0E13;
    private static final int MASK_W = 240;
    private static final int MASK_H = 135;

    private final ImageView artwork;
    private final Bitmap shadeMask;

    CinemaBackdrop(Context context, ImageView artwork) {
        super(context);
        this.artwork = artwork;
        setBackgroundColor(BASE_COLOR);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        artwork.setAlpha(1f);
        artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(artwork, new LayoutParams(1, 1, Gravity.TOP | Gravity.END));

        shadeMask = bakeShadeMask();
        View shade = new View(context) {
            private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            private final Rect dst = new Rect();
            @Override protected void onDraw(Canvas canvas) {
                dst.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(shadeMask, null, dst, paint);
            }
        };
        addView(shade, new LayoutParams(-1, -1));
    }

    /** Pre-bakes smooth horizontal and vertical cinema vignettes into one small GPU-sampled texture. */
    private static Bitmap bakeShadeMask() {
        Bitmap bmp = Bitmap.createBitmap(MASK_W, MASK_H, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint paint = new Paint();
        // Horizontal: solid deep charcoal behind the text column, silky fade revealing the artwork on the right.
        paint.setShader(new LinearGradient(0, 0, MASK_W, 0,
                new int[]{0xFF0B0E13, 0xFF0B0E13, 0xD80B0E13, 0x700B0E13, 0x180B0E13},
                new float[]{0f, 0.24f, 0.44f, 0.68f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, MASK_W, MASK_H, paint);
        // Vertical: soft scrim at top for clock/tabs, clear hero sweet spot, smooth melt to solid base behind posters.
        paint.setShader(new LinearGradient(0, 0, 0, MASK_H,
                new int[]{0xA80B0E13, 0x380B0E13, 0x000B0E13, 0x800B0E13, 0xF00B0E13, 0xFF0B0E13},
                new float[]{0f, 0.16f, 0.34f, 0.56f, 0.72f, 0.86f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, MASK_W, MASK_H, paint);
        return bmp;
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        LayoutParams params = (LayoutParams) artwork.getLayoutParams();
        int targetW = Math.max(1, width * 82 / 100);
        int targetH = Math.max(1, height);
        if (params.width != targetW || params.height != targetH) {
            params.width = targetW;
            params.height = targetH;
            artwork.setLayoutParams(params);
        }
    }
}
