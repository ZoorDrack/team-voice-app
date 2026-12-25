package dev.teamvoice;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;

/** Keeps the last row reachable while scrolled content passes behind the floating controls. */
@android.annotation.SuppressLint("ViewConstructor")
final class DockLayout extends FrameLayout {
    private final Ui ui;
    private final ListView tree;
    private final ChatPanel chat;
    private final LinearLayout controls;
    private final Paint tint = new Paint();
    private final Paint mask = new Paint();
    private final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final LinearLayout overlay;
    private int inset;
    private int gradientHeight;
    private Bitmap sample;
    private GpuBlur gpu;
    private final android.view.ViewTreeObserver.OnScrollChangedListener onScroll = this::invalidate;

    DockLayout(Ui ui, ListView tree, ChatPanel chat, LinearLayout controls) {
        super(ui.activity);
        this.ui = ui;
        this.tree = tree;
        this.chat = chat;
        this.controls = controls;
        tree.setClipToPadding(false);
        addView(tree);
        addView(chat.body);
        overlay = ui.line(true);
        chat.attachComposer(overlay);
        ui.add(overlay, controls, 0);
        overlay.setClickable(true);
        addView(overlay, new LayoutParams(-1, -2, Gravity.BOTTOM));
        mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // Scrolling can update only the list's display list. Refresh the sampled strip too.
        getViewTreeObserver().addOnScrollChangedListener(onScroll);
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnScrollChangedListener(onScroll);
        gpu = null;
        sample = null;
        super.onDetachedFromWindow();
    }

    void navigationInset(int bottom) {
        if (inset == bottom) return;
        inset = bottom;
        controls.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), bottom + ui.dp(8));
    }

    @Override protected void onMeasure(int width, int height) {
        measureChild(overlay, width, height);
        int bottom = overlay.getMeasuredHeight();
        if (chat.open()) chat.bottomInset(bottom);
        else if (tree.getPaddingBottom() != bottom)
            tree.setPadding(ui.dp(12), 0, ui.dp(12), bottom);
        super.onMeasure(width, height);
    }

    @Override protected boolean drawChild(Canvas canvas, View child, long time) {
        if (child == overlay && getWidth() > 0 && getHeight() > 0) {
            View content = chat.open() ? chat.body : tree;
            int y = Math.max(0, child.getTop() - ui.dp(22));
            int h = getHeight() - y;
            if (h > 0) backdrop(canvas, content, y, h);
        }
        return super.drawChild(canvas, child, time);
    }

    private void backdrop(Canvas canvas, View content, int y, int h) {
        // Keep the blur under the island. Below it the actual list should remain
        // visible through the system navigation buttons, with just a dark tint.
        int dockHeight = Math.max(1, h - inset);
        if (gradientHeight != dockHeight) {
            gradientHeight = dockHeight;
            tint.setShader(new LinearGradient(0, 0, 0, dockHeight, new int[]{
                    0x002b3449, 0x482b3449, 0x931c293e, Ui.NAV_SHADE},
                    new float[]{0f, .22f, .65f, 1f}, Shader.TileMode.CLAMP));
            float ramp = Math.min(.45f, (float) ui.dp(42) / dockHeight);
            mask.setShader(new LinearGradient(0, 0, 0, dockHeight,
                    new int[]{0x00ffffff, 0xffffffff, 0xffffffff, 0x00ffffff},
                    new float[]{0f, ramp, 1f - ramp * .7f, 1f}, Shader.TileMode.CLAMP));
        }
        int base = canvas.save();
        int w = getWidth();
        canvas.translate(0, y);
        canvas.clipRect(0, 0, w, h);
        int layer = canvas.saveLayer(0, 0, w, dockHeight, null);
        canvas.clipRect(0, 0, w, dockHeight);
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated()) {
            if (gpu == null) gpu = new GpuBlur();
            gpu.draw(canvas, content, w, dockHeight, y, ui.dp(5));
        } else {
            // Software and pre-Android 12: downsample just the lower strip, then filter it back up.
            int step = Math.max(2, ui.dp(5));
            int sw = Math.max(1, w / step), sh = Math.max(1, dockHeight / step);
            if (sample == null || sample.getWidth() != sw || sample.getHeight() != sh)
                sample = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            sample.eraseColor(Ui.BG);
            Canvas scaled = new Canvas(sample);
            scaled.scale((float)sw / w, (float)sh / dockHeight);
            scaled.translate(0, -y);
            content.draw(scaled);
            canvas.drawBitmap(sample, null, new android.graphics.Rect(0, 0, w, dockHeight), filter);
        }
        canvas.drawRect(0, 0, w, dockHeight, mask);
        canvas.restoreToCount(layer);
        canvas.drawRect(0, 0, w, h, tint);
        canvas.restoreToCount(base);
    }

    private static final class GpuBlur {
        private RenderNode node;

        void draw(Canvas canvas, View content, int w, int h, int top, int radius) {
            if (Build.VERSION.SDK_INT < 31) return;
            if (node == null) {
                node = new RenderNode("TeamVoice controls backdrop");
                node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP));
            }
            node.setPosition(0, 0, w, h);
            Canvas lower = node.beginRecording();
            lower.drawColor(Ui.BG);
            lower.translate(0, -top);
            try { content.draw(lower); } finally { node.endRecording(); }
            canvas.drawRenderNode(node);
        }
    }
}
