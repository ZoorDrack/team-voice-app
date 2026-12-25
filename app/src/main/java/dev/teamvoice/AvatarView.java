package dev.teamvoice;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;

import static dev.teamvoice.Ui.*;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with a bound participant.
final class AvatarView extends View implements Artwork.Target {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final boolean away, speaking;
    private final android.graphics.drawable.Drawable muted;
    private final String initial;
    private final int color;
    private final float scale;
    private Shader photo;

    AvatarView(Ui ui, VoiceService service, Rooms.Peer peer, boolean speaking, int color) {
        super(ui.activity);
        this.color = color;
        this.speaking = speaking;
        scale = ui.density;
        away = peer.away;
        muted = peer.muted || (service.rooms != null && peer.id == service.rooms.me && service.muted)
                ? ui.icon(R.drawable.muted, TEXT, 14) : null;
        if (muted != null) setContentDescription("Микрофон выключен");
        initial = peer.name.isEmpty() ? "?" : peer.name.substring(0, peer.name.offsetByCodePoints(0, 1));
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (away) setContentDescription(peer.awayText.trim().isEmpty() ? "Отошёл" : "Отошёл · " + peer.awayText);
        ui.artwork.avatar(service, peer.avatar, this);
    }

    @Override public void setImage(Bitmap image) {
        photo = new BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix matrix = new Matrix();
        matrix.setScale(32f / image.getWidth(), 32f / image.getHeight());
        photo.setLocalMatrix(matrix);
        invalidate();
    }

    boolean hasImage() { return photo != null; }

    @Override protected void onDraw(Canvas canvas) {
        int base = canvas.save();
        canvas.scale(scale, scale);
        paint.setColor(speaking ? ACTIVE : PANEL);
        paint.setShader(photo);
        canvas.drawCircle(16, 16, 16, paint);
        paint.setShader(null);
        if (photo == null) {
            paint.setColor(color);
            paint.setTextSize(14);
            canvas.drawText(initial, 16, 16 - (paint.ascent() + paint.descent()) / 2, paint);
        }
        if (speaking) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(color);
            paint.setStrokeWidth(1);
            canvas.drawCircle(16, 16, 15.5f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        if (away || muted != null) {
            if (away) {
                paint.setColor(0x70091122);
                canvas.drawCircle(16, 16, 16, paint);
            }
            paint.setColor(BG);
            canvas.drawCircle(28, 24.5f, 11.5f, paint);
            paint.setColor(0xff141e33);
            canvas.drawCircle(28, 24.5f, 10.5f, paint);
            if (away) {
                paint.setTextSize(8);
                paint.setColor(TEXT);
                canvas.drawText("AFK", 28, 24.5f - (paint.ascent() + paint.descent()) / 2, paint);
            } else {
                muted.setBounds(21, 17, 35, 31);
                muted.draw(canvas);
            }
        }
        canvas.restoreToCount(base);
    }
}
