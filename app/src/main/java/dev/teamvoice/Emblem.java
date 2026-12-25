package dev.teamvoice;

import android.graphics.Bitmap;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;

import static dev.teamvoice.Ui.*;

@android.annotation.SuppressLint("ViewConstructor")
final class Emblem extends ImageView implements Artwork.Target {
    private Emblem(Ui ui, String name) {
        super(ui.activity);
        setScaleType(ScaleType.FIT_CENTER);
        setContentDescription(name);
        setTooltipText(name);
        setVisibility(GONE);
    }

    @Override public void setImage(Bitmap bitmap) {
        setImageBitmap(bitmap);
        setVisibility(VISIBLE);
    }

    static View badge(Ui ui, String uuid) {
        var view = new Emblem(ui, "Значок TeamSpeak");
        ui.artwork.badge(uuid, view);
        return view;
    }

    static View icon(Ui ui, VoiceService service, long id, String label) {
        // These built-in TS role icons have no downloadable server file.
        String role = switch ((int) id) {
            case 100 -> "C";
            case 200 -> "O";
            case 300 -> "S";
            case 500 -> "Q";
            case 600 -> "V";
            default -> "";
        };
        if (!role.isEmpty()) {
            int color = switch ((int) id) {
                case 100 -> 0xff316eb6;
                case 200 -> 0xff8e64c4;
                case 300, 500 -> 0xffb13e57;
                default -> 0xff21866e;
            };
            var mark = ui.centeredTitle(role, 11);
            mark.setGravity(Gravity.CENTER);
            mark.setBackground(ui.box(color, 6, 0x60ffffff));
            mark.setContentDescription(label);
            mark.setTooltipText(label);
            return mark;
        }
        var view = new Emblem(ui, label);
        ui.artwork.avatar(service, "icon:" + id, view);
        return view;
    }
}
