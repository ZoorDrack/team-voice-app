package dev.teamvoice;

import android.content.res.ColorStateList;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static dev.teamvoice.Ui.*;

/** Common header for a saved server and the live channel tree. */
final class ServerCard {
    private static final int CORNER = 13;
    private final Ui ui;
    final LinearLayout body;
    private final TextView title;
    final TextView summary;

    ServerCard(Ui ui, ServerBook.Profile bookmark) {
        this.ui = ui;
        body = ui.line(false);
        body.setMinimumHeight(ui.dp(78));
        ui.pad(body, 12, 9);
        body.addView(emblem(bookmark != null && bookmark.auto), ui.dp(44), ui.dp(44));
        ui.gap(body, 12);
        LinearLayout meta = ui.line(true);
        title = line("", 19, TEXT, true);
        summary = line("", 13, TEXT, false);
        ui.add(meta, title, 0);
        if (bookmark != null && !bookmark.address.equals(bookmark.label())) {
            ui.gap(meta, 2);
            ui.add(meta, line(bookmark.address, 13, 0xffd0dbee, false), 0);
            ui.gap(meta, 2);
        } else ui.gap(meta, 3);
        ui.add(meta, summary, 0);
        ui.fill(body, meta);
        ui.gap(body, 4);
        if (bookmark != null) showBookmark(bookmark);
    }

    private TextView line(String text, int size, int color, boolean bold) {
        var view = ui.oneLine(text, size, color, bold);
        view.setIncludeFontPadding(false);
        ui.shadow(view);
        return view;
    }

    private FrameLayout emblem(boolean auto) {
        var frame = new FrameLayout(ui.activity);
        var logo = new ImageView(ui.activity);
        logo.setImageResource(R.drawable.layers);
        frame.addView(logo, ui.dp(44), ui.dp(44));
        if (auto) {
            body.setClipChildren(false);
            frame.setClipChildren(false);
            var bolt = ui.image(R.drawable.bolt, 0xff50e6ac, 16);
            bolt.setContentDescription("Автоподключение");
            bolt.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            bolt.setBackground(ui.box(0xff101c30, 11, 0));
            ui.pad(bolt, 3, 3);
            bolt.setTranslationX(ui.dp(3));
            bolt.setTranslationY(ui.dp(3));
            frame.addView(bolt, new FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.BOTTOM | Gravity.END));
        }
        return frame;
    }

    private void showBookmark(ServerBook.Profile p) {
        body.setBackground(ui.artwork.forBookmark(p, CORNER));
        body.setForeground(new RippleDrawable(ColorStateList.valueOf(0x29ffffff), null,
                ui.box(TEXT, CORNER, 0)));
        title.setText(p.label());
        summary.setText(p.channel.isEmpty() ? p.nick
                : ui.activity.getString(R.string.bookmark_channel, p.nick, p.channel));
        if (p.muted) {
            summary.setCompoundDrawables(ui.icon(R.drawable.muted, RED, 15), null, null, null);
            summary.setCompoundDrawablePadding(ui.dp(5));
        }
        body.setContentDescription("Подключиться к " + p.label()
                + (p.label().equals(p.address) ? "" : ", " + p.address) + ", " + p.nick
                + (p.channel.isEmpty() ? "" : ", " + p.channel)
                + (p.muted ? ", микрофон выключен" : "")
                + (p.auto ? ", автоподключение" : ""));
    }

    void connected(Rooms rooms) {
        body.setBackground(ui.artwork.forRoom(Artwork.serverScope(rooms.uid), rooms.banner, false, CORNER));
        title.setText(rooms.server);
    }

    void action(int icon, String label, int color, View.OnClickListener click) {
        var button = ui.action(icon, label, color, click);
        button.setBackground(ui.touch(0x80111d33, 12));
        body.addView(button, ui.dp(44), ui.dp(44));
    }
}
