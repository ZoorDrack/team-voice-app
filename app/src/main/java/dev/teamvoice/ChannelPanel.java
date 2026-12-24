package dev.teamvoice;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static dev.teamvoice.Ui.*;

final class ChannelPanel {
    private final Ui ui;
    private final VoiceService service;
    private final TextView title, summary, destination, talk;
    private final ImageView mic, sound, cancel;
    private final ProgressBar level;
    private final ListView list;
    private final TreeAdapter adapter = new TreeAdapter();
    private final Set<Long> collapsed = new HashSet<>();
    private final Set<Integer> lastSpeakers = new HashSet<>();
    private long currentRoom;
    private int buttonColor;
    final LinearLayout body;

    @SuppressLint("ClickableViewAccessibility")
    ChannelPanel(Ui ui, VoiceService service, Runnable settings) {
        this.ui = ui;
        this.service = service;
        body = ui.line(true);
        LinearLayout top = ui.line(false);
        ui.pad(top, 18, 14);
        ImageView brand = ui.image(R.drawable.wave, MINT, 23);
        brand.setBackground(ui.box(GREEN, 14, 0));
        ui.pad(brand, 10, 10);
        top.addView(brand, ui.dp(46), ui.dp(46));
        ui.gap(top, 13);
        LinearLayout meta = ui.line(true);
        title = ui.oneLine("", 20, TEXT, true);
        summary = ui.oneLine("", 13, MINT, false);
        ui.add(meta, title, 0);
        ui.add(meta, summary, 0);
        ui.fill(top, meta);
        ui.gap(top, 8);
        top.addView(ui.action(R.drawable.tune, "Настройки звука", TEXT, v -> settings.run()),
                ui.dp(46), ui.dp(46));
        ui.add(body, top, 0);
        TextView label = ui.label("КАНАЛЫ");
        ui.pad(label, 20, 6);
        ui.add(body, label, 0);
        list = new ListView(ui.activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        ui.pad(list, 10, 2);
        list.setAdapter(adapter);
        ui.fill(body, list);

        LinearLayout dock = ui.line(true);
        dock.setBackgroundColor(PANEL);
        ui.pad(dock, 16, 10);
        LinearLayout row = ui.line(false);
        destination = ui.oneLine("", 15, TEXT, true);
        ui.fill(row, destination);
        cancel = ui.action(R.drawable.close, "Завершить шёпот", AMBER, v -> service.cancelWhisper());
        row.addView(cancel, ui.dp(40), ui.dp(40));
        ui.add(dock, row, 42);
        level = new ProgressBar(ui.activity, null, android.R.attr.progressBarStyleHorizontal);
        level.setMax(70);
        level.setContentDescription("Уровень микрофона");
        ui.add(dock, level, 10);
        ui.gap(dock, 8);
        talk = ui.button("", MINT, BG, v -> {
            if (service.muted || service.deaf) service.mute(false, false);
        });
        talk.setOnTouchListener((v, event) -> {
            if (service.muted || service.deaf || !pushMode()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    service.hold(true);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_UP:
                    service.hold(false);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (event.getX() < 0 || event.getX() > v.getWidth() ||
                            event.getY() < 0 || event.getY() > v.getHeight()) service.hold(false);
                    break;
            }
            return true;
        });
        ui.add(dock, talk, 0);
        ui.gap(dock, 12);
        LinearLayout controls = ui.line(false);
        mic = ui.action(R.drawable.mic, "Микрофон", TEXT, v -> service.mute(!service.muted, service.deaf));
        sound = ui.action(R.drawable.headset, "Наушники", TEXT, v -> service.mute(service.muted, !service.deaf));
        ImageView leave = ui.action(R.drawable.exit, "Отключиться", RED, v -> service.disconnect(""));
        leave.setBackground(ui.touch(0xff432736, 15));
        for (ImageView key : new ImageView[]{mic, sound, leave}) {
            if (key != mic) ui.gap(controls, 12);
            controls.addView(key, new LinearLayout.LayoutParams(0, ui.dp(48), 1));
        }
        ui.add(dock, controls, 0);
        ui.add(body, dock, 0);
    }

    private boolean pushMode() {
        return service.whisper != null || service.sound.mode == VoiceGate.PTT;
    }

    void refresh() {
        Rooms rooms = service.rooms;
        title.setText(rooms.server);
        summary.setText(ui.activity.getString(R.string.online, rooms.peers.size()));
        boolean moved = rooms.room != currentRoom;
        currentRoom = rooms.room;
        if (moved) {
            Rooms.Channel c = rooms.channels.get(currentRoom);
            Set<Long> seen = new HashSet<>();
            while (c != null && seen.add(c.id)) {
                collapsed.remove(c.id);
                c = rooms.channels.get(c.parent);
            }
        }
        int currentIndex = adapter.rebuild();
        if (moved && currentIndex >= 0) list.setSelection(Math.max(0, currentIndex - 1));
        Rooms.Channel room = rooms.channels.get(currentRoom);
        boolean whisper = service.whisper != null;
        destination.setText(whisper ? "Шёпот  ·  " + service.whisper.name :
                room == null ? "Вход в канал…" : room.name);
        destination.setTextColor(whisper ? AMBER : TEXT);
        cancel.setVisibility(whisper ? View.VISIBLE : View.GONE);
        mic.setImageDrawable(ui.icon(service.muted ? R.drawable.muted : R.drawable.mic, service.muted ? RED : TEXT, 24));
        mic.setContentDescription(service.muted ? "Включить микрофон" : "Выключить микрофон");
        sound.setImageDrawable(ui.icon(service.deaf ? R.drawable.deaf : R.drawable.headset, service.deaf ? RED : TEXT, 24));
        sound.setContentDescription(service.deaf ? "Включить звук" : "Выключить звук");
        meter();
    }

    void meter() {
        AudioEngine engine = service.audio;
        if (engine == null) return;
        Set<Integer> speaking = service.speakers;
        if (engine.sending) speaking.add(service.rooms.me);
        if (!speaking.equals(lastSpeakers)) {
            lastSpeakers.clear();
            lastSpeakers.addAll(speaking);
            adapter.notifyDataSetChanged();
        }
        boolean transmitting = engine.sending && engine.route.allowed;
        level.setProgress(service.muted || service.deaf ? 0 : Math.max(0, engine.level + 70));
        int color = service.whisper == null ? MINT : AMBER;
        String caption;
        if (service.deaf || service.muted) {
            color = TILE;
            caption = service.deaf ? "Включить звук и микрофон" : "Включить микрофон";
        } else if (!engine.route.allowed) {
            color = TILE;
            caption = service.rooms.canTalk ? "Нужен канал Opus" : "Нет права говорить";
        } else if (transmitting) {
            color = GREEN;
            caption = service.whisper == null ? "Вы говорите" : "Вы шепчете";
        } else if (pushMode()) {
            caption = service.whisper == null ? "Удерживайте, чтобы говорить" : "Удерживайте для шёпота";
        } else {
            color = TILE;
            caption = service.sound.mode == VoiceGate.VOICE ? "Активация голосом" : "Открытый микрофон";
        }
        if (buttonColor != color) {
            buttonColor = color;
            talk.setBackground(ui.touch(color, 15));
            talk.setTextColor(color == GREEN ? MINT : color == TILE ? TEXT : BG);
        }
        if (!caption.contentEquals(talk.getText())) talk.setText(caption);
    }

    private void join(Rooms.Channel c) {
        if (c.id == currentRoom) return;
        if (!c.locked) {
            service.move(c.id, "");
            return;
        }
        EditText password = ui.field("Пароль канала", R.drawable.lock, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout prompt = ui.line(true);
        ui.pad(prompt, 20, 12);
        ui.add(prompt, password, 0);
        ui.dialog(c.name, prompt, () -> service.move(c.id, password.getText().toString()), "Войти");
    }

    private void actions(Rooms.Peer peer) {
        String[] choices = {"Шепнуть", "Толкнуть", "Личное сообщение"};
        new AlertDialog.Builder(ui.activity).setTitle(peer.name).setItems(choices, (d, which) -> {
            if (which == 0) {
                service.whisperTo(peer);
                return;
            }
            boolean poke = which == 1;
            EditText text = ui.field(poke ? "Комментарий" : "Сообщение", R.drawable.person, 0);
            text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(poke ? 100 : 500)});
            LinearLayout prompt = ui.line(true);
            ui.pad(prompt, 20, 12);
            ui.add(prompt, text, 0);
            ui.dialog(choices[which] + " · " + peer.name, prompt, () -> {
                String message = text.getText().toString().trim();
                if (poke || !message.isEmpty()) service.message(peer, poke, message);
            }, "Отправить");
        }).show();
    }

    private final class TreeAdapter extends BaseAdapter {
        private final List<Rooms.Row> rows = new ArrayList<>();
        private final List<Rooms.Peer> users = new ArrayList<>();

        int rebuild() {
            rows.clear();
            users.clear();
            int currentIndex = -1;
            int hiddenBelow = Integer.MAX_VALUE;
            for (Rooms.Row row : service.rooms.rows) {
                if (row.depth > hiddenBelow) continue;
                hiddenBelow = Integer.MAX_VALUE;
                if (row.channel.id == currentRoom) currentIndex = rows.size();
                rows.add(row);
                users.add(null);
                if (collapsed.contains(row.channel.id)) {
                    hiddenBelow = row.depth;
                } else {
                    for (Rooms.Peer user : row.channel.peers) {
                        rows.add(row);
                        users.add(user);
                    }
                }
            }
            notifyDataSetChanged();
            return currentIndex;
        }

        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return users.get(i) == null ? rows.get(i) : users.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View reusable, ViewGroup parent) {
            Rooms.Row row = rows.get(i);
            Rooms.Peer user = users.get(i);
            return user == null ? channelRow(row) : userRow(row, user);
        }

        private LinearLayout channelRow(Rooms.Row row) {
            Rooms.Channel c = row.channel;
            boolean here = currentRoom == c.id;
            LinearLayout view = ui.line(false);
            view.setPadding(ui.dp(12 * Math.min(row.depth, 6)), 0, ui.dp(12), 0);
            view.setBackground(ui.touch(here ? GREEN : BG, 12));
            ImageView expand = ui.image(collapsed.contains(c.id) ? R.drawable.next : R.drawable.down, SUB, 18);
            expand.setContentDescription(collapsed.contains(c.id) ? "Развернуть" : "Свернуть");
            ui.pad(expand, 12, 12);
            expand.setOnClickListener(v -> {
                if (!collapsed.remove(c.id)) collapsed.add(c.id);
                rebuild();
            });
            view.addView(expand, ui.dp(42), ui.dp(48));
            view.addView(ui.image(R.drawable.room, here ? MINT : SUB, 19), ui.dp(19), ui.dp(19));
            ui.gap(view, 9);
            ui.fill(view, ui.oneLine(c.name, 16, here ? MINT : TEXT, true));
            if (c.locked) view.addView(ui.image(R.drawable.lock, SUB, 16), ui.dp(16), ui.dp(16));
            ui.gap(view, 9);
            view.addView(ui.text(String.valueOf(c.peers.size()), 13, SUB, true));
            view.setOnClickListener(v -> join(c));
            return view;
        }

        private LinearLayout userRow(Rooms.Row row, Rooms.Peer peer) {
            boolean speaking = lastSpeakers.contains(peer.id);
            boolean whispering = lastSpeakers.contains(-peer.id);
            int color = whispering ? AMBER : speaking ? MINT : SUB;
            LinearLayout view = ui.line(false);
            view.setBackground(ui.touch(BG, 12));
            view.setPadding(ui.dp(44 + 12 * Math.min(row.depth, 6)), ui.dp(7), ui.dp(14), ui.dp(7));
            String initial = peer.name.isEmpty() ? "?" : peer.name.substring(0, peer.name.offsetByCodePoints(0, 1));
            TextView avatar = ui.text(initial, 14, color, true);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(ui.box(speaking ? GREEN : TILE, 16, speaking || whispering ? color : 0));
            view.addView(avatar, ui.dp(30), ui.dp(30));
            ui.gap(view, 10);
            String label = peer.name + (peer.id == service.rooms.me ? "  ·  Вы" : peer.away ? "  ·  Отошёл" : "");
            ui.fill(view, ui.oneLine(label, 15, speaking || whispering ? color : TEXT, false));
            if (whispering) view.addView(ui.text("Шёпот", 12, AMBER, true));
            if (speaking || whispering || peer.muted || peer.deaf) {
                int icon = speaking || whispering ? R.drawable.wave : peer.deaf ? R.drawable.deaf : R.drawable.muted;
                ui.gap(view, 6);
                view.addView(ui.image(icon, color, 17), ui.dp(17), ui.dp(17));
            }
            if (peer.id != service.rooms.me) view.setOnClickListener(v -> actions(peer));
            return view;
        }
    }
}
