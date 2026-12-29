package dev.teamvoice;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static dev.teamvoice.Ui.*;

final class ChannelPanel {
    private final Ui ui;
    private final VoiceService service;
    private final ParticipantAudio levels;
    private final BlockList blocks;
    private final Consumer<String> pickPhoto;
    private final ServerCard serverCard;
    private final TextView destination, talk, whisperHint;
    private final ImageView mic, sound, cancel;
    private final FrameLayout profile;
    private int micState;
    private final ListView list;
    private final DockLayout surface;
    private final ChatPanel chat;
    private final LinearLayout destinationRow, recipient;
    private final View tabGap;
    private final TreeAdapter adapter = new TreeAdapter();
    private final Set<Long> expanded = new HashSet<>();
    private final Set<Long> parents = new HashSet<>();
    private Set<Integer> lastSpeakers = new HashSet<>();
    private long currentRoom;
    private int buttonColor, revision = -1;
    final LinearLayout body;

    @SuppressLint("ClickableViewAccessibility")
    ChannelPanel(Ui ui, VoiceService service, Runnable settings, Consumer<String> pickPhoto) {
        this.ui = ui;
        this.service = service;
        levels = new ParticipantAudio(ui.activity);
        blocks = service.blocks(ui.activity);
        this.pickPhoto = pickPhoto;
        body = ui.line(true);
        LinearLayout top = ui.line(false);
        ui.pad(top, 11, 5);
        top.setBackgroundColor(PANEL);
        ui.brand(top);
        ui.gap(top, 6);
        mic = ui.action(R.drawable.mic, "Микрофон", TEXT, v -> service.mute(!service.muted, service.deaf));
        sound = ui.action(R.drawable.headset, "Наушники", TEXT, v -> service.mute(service.muted, !service.deaf));
        ImageView leave = ui.action(R.drawable.exit, "Отключиться", RED, v -> service.disconnect(""));
        leave.setBackground(ui.touch(0xff432736, 15));
        top.addView(leave, ui.dp(46), ui.dp(46));
        ui.add(body, top, 0);

        LinearLayout header = ui.line(true);
        ui.pad(header, 12, 12);
        serverCard = new ServerCard(ui, null);
        serverCard.action(R.drawable.signal, "Статус подключения", 0xff46e5a1, v -> service.network.show(ui));
        ui.gap(serverCard.body, 4);
        serverCard.body.setOnClickListener(v -> service.network.show(ui));
        serverCard.action(R.drawable.photo, "Фон сервера", TEXT, v -> editServer());
        serverCard.body.setOnLongClickListener(v -> { editServer(); return true; });
        chat = new ChatPanel(ui, service.chats, service::chat, this::toggleChat);
        chat.onHistory(current -> HistoryDialog.show(ui, service, current));
        ui.add(header, chat.tabs, 45);
        tabGap = new View(ui.activity);
        ui.add(header, tabGap, 10);
        ui.add(header, serverCard.body, 0);
        ui.add(body, header, 0);
        list = new ListView(ui.activity);
        list.setDivider(null);
        list.setSelector(android.R.color.transparent);
        ui.pad(list, 12, 0);
        list.setAdapter(adapter);

        LinearLayout dock = ui.line(true);

        ui.pad(dock, 16, 8);
        LinearLayout row = destinationRow = ui.line(false);
        destination = ui.oneLine("", 15, TEXT, true);
        recipient = ui.line(true);
        ui.add(recipient, destination, 0);
        whisperHint = ui.oneLine("Удерживайте для шёпота", 13, TEXT, false);
        ui.add(recipient, whisperHint, 0);
        ui.fill(row, recipient);
        ui.gap(row, 6);
        cancel = ui.action(R.drawable.close, "Завершить шёпот", AMBER, v -> service.cancelWhisper());
        row.addView(cancel, ui.dp(40), ui.dp(40));
        row.setMinimumHeight(ui.dp(42));
        row.setPadding(0, 0, 0, ui.dp(6));
        ui.add(dock, row, 0);
        talk = ui.button("", BLUE, TEXT, v -> {
            if (service.muted || service.deaf) service.mute(false, false);
        });
        View.OnTouchListener hold = (v, event) -> {
            if (service.muted || service.deaf) return false;
            if (v == recipient && (service.whisper == null || pushMode())) return false;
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
        };
        talk.setOnTouchListener(hold);
        recipient.setOnTouchListener(hold);
        talk.setTextSize(15);
        talk.setMinHeight(ui.dp(62));
        LinearLayout.LayoutParams talkSize = new LinearLayout.LayoutParams(-1, -2);
        talkSize.setMargins(0, ui.dp(8), 0, ui.dp(6));
        dock.addView(talk, talkSize);
        LinearLayout island = ui.line(false);
        island.setContentDescription("Управление голосом");
        var shell = ui.box(PANEL, 36, 0x384f678a);
        shell.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.TL_BR);
        shell.setColors(new int[]{0xf3232f45, 0xfa172238});
        island.setBackground(shell);
        island.setElevation(ui.dp(3));
        island.setBaselineAligned(false);
        ui.pad(island, 5, 7);
        slot(island, ui.action(R.drawable.room, "Устройства звука", TEXT,
                v -> DeviceSheet.show(ui, service.audio, service::applySettings)));
        slot(island, mic);
        slot(island, sound);
        slot(island, ui.action(R.drawable.tune, "Настройки звука", TEXT, v -> settings.run()));
        profile = new FrameLayout(ui.activity);
        profile.setContentDescription("Профиль");
        profile.setOnClickListener(v -> showProfile());
        profile.setFocusable(true);
        slot(island, profile);
        ui.add(dock, island, 62);
        surface = new DockLayout(ui, list, chat, dock);
        ui.fill(body, surface);
    }

    private void slot(LinearLayout island, View action) {
        FrameLayout cell = new FrameLayout(ui.activity);
        action.setBackground(ui.touch(TILE, 24));
        cell.addView(action, new FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.CENTER));
        ui.fill(island, cell);
    }

    private void showProfile() {
        if (service.rooms == null) return;
        Rooms.Peer me = service.rooms.peers.get(service.rooms.me);
        if (me == null) return;
        String session = service.sessionId;
        LinearLayout page = ui.line(true);
        ui.pad(page, 20, 12);
        var heading = ui.line(false);
        var avatar = new AvatarView(ui, service, me, false, TEXT);
        avatar.setPivotX(0);
        avatar.setPivotY(0);
        avatar.setScaleX(1.75f);
        avatar.setScaleY(1.75f);
        heading.addView(avatar, ui.dp(70), ui.dp(64));
        var details = ui.line(true);
        ui.add(details, ui.oneLine(me.name, 19, TEXT, true), 0);
        ui.gap(details, 4);
        ui.add(details, ui.oneLine(service.rooms.server, 14, SUB, false), 0);
        ui.fill(heading, details);
        ui.add(page, heading, 0);
        ui.gap(page, 12);
        var photo = ui.button("Загрузить аватар на сервер", TILE, TEXT, null);
        ui.add(page, photo, 0);
        ui.gap(page, 20);
        ui.add(page, ui.label("СТАТУС"), 24);
        var away = new android.widget.Switch(ui.activity);
        away.setTextColor(TEXT);
        away.setTextSize(16);
        away.setContentDescription("Статус «Отошёл»");
        ui.add(page, away, 52);
        EditText text = ui.field("Причина отсутствия", R.drawable.chat, 0);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        text.setText(me.awayText);
        ui.add(page, text, 0);
        away.setOnCheckedChangeListener((button, checked) -> {
            away.setText(checked ? "Отошёл" : "В сети");
            text.setVisibility(checked ? View.VISIBLE : View.GONE);
        });
        away.setText("В сети");
        text.setVisibility(View.GONE);
        away.setChecked(me.away);
        var dialog = ui.dialog("Профиль", page,
                () -> service.away(session, away.isChecked(), text.getText().toString()), "Сохранить");
        photo.setOnClickListener(v -> {
            dialog.dismiss();
            pickPhoto.accept("avatar:" + session);
        });
    }

    void navigationInset(int bottom) { surface.navigationInset(bottom); }

    boolean closeChat() { return chat.close(); }
    void showChat(long channel) { chat.showChat(channel); }
    boolean reading(long channel) { return chat.open() && chat.current().channel == channel; }
    void clearVisibleAlert() {
        if (chat.open()) service.read(chat.current().channel);
    }

    private void toggleChat(boolean open) {
        service.hold(false);
        if (open) {
            clearVisibleAlert();
            service.history(chat.current());
        }
        serverCard.body.setVisibility(open ? View.GONE : View.VISIBLE);
        tabGap.setVisibility(open ? View.GONE : View.VISIBLE);
        list.setVisibility(open ? View.GONE : View.VISIBLE);
        updateDock();
    }

    private boolean pushMode() {
        return service.sound.mode == VoiceGate.PTT;
    }

    private String talkRestriction() {
        Rooms.Peer me = service.rooms.peers.get(service.rooms.me);
        if (me != null && me.away) return "Вы отошли";
        return service.rooms.canTalk ? "Нужен канал Opus" : "Нет права говорить";
    }

    private void updateDock() {
        Rooms rooms = service.rooms;
        if (rooms == null) return;
        Rooms.Channel room = rooms.channels.get(rooms.room);
        boolean whisper = service.whisper != null;
        // Whisper always requires a deliberate press, even with voice activation.
        boolean restricted = !whisper && !pushMode() && !service.muted && !service.deaf
                && (!rooms.canTalk || (room != null && !room.supported()));
        talk.setVisibility(pushMode() ? View.VISIBLE : View.GONE);
        boolean holdRecipient = whisper && !pushMode();
        whisperHint.setVisibility(holdRecipient ? View.VISIBLE : View.GONE);
        recipient.setBackground(holdRecipient ? ui.touch(PANEL, 18) : null);
        ui.pad(recipient, holdRecipient ? 16 : 0, holdRecipient ? 9 : 0);
        destinationRow.setVisibility(whisper || restricted ? View.VISIBLE : View.GONE);
        String text = room == null ? "Вход в канал…" : room.name;
        if (whisper) text = "Шёпот  ·  " + service.whisper.name;
        else if (restricted) text = talkRestriction() + "  ·  " + text;
        destination.setText(text);
        destination.setTextColor(whisper || restricted ? AMBER : TEXT);
        cancel.setVisibility(whisper ? View.VISIBLE : View.GONE);
    }

    void refresh() {
        Rooms rooms = service.rooms;
        chat.bind(rooms);
        serverCard.connected(rooms);
        updateSummary();
        boolean moved = rooms.room != currentRoom;
        expanded.retainAll(rooms.channels.keySet());
        currentRoom = rooms.room;
        if (moved) {
            expanded.add(currentRoom);
            // Show the path to nested rooms without unfolding the parents' participant lists.
            parents.clear();
            Rooms.Channel c = rooms.channels.get(currentRoom);
            while (c != null && c.parent != 0 && parents.add(c.parent)) c = rooms.channels.get(c.parent);
        }
        int currentIndex = adapter.rebuild();
        if (moved && currentIndex >= 0) list.setSelection(Math.max(0, currentIndex - 1));
        updateDock();
        Rooms.Peer me = rooms.peers.get(rooms.me);
        profile.removeAllViews();
        if (me != null) {
            var avatar = new AvatarView(ui, service, me, false, TEXT);
            var position = new FrameLayout.LayoutParams(ui.dp(40), ui.dp(36));
            position.setMargins(ui.dp(8), ui.dp(8), 0, 0);
            profile.addView(avatar, position);
        }
        sound.setBackground(ui.touch(service.deaf ? 0xff532e40 : TILE, 24));
        sound.setImageDrawable(ui.icon(service.deaf ? R.drawable.deaf : R.drawable.headset, service.deaf ? RED : TEXT, 24));
        sound.setContentDescription(service.deaf ? "Включить звук" : "Выключить звук");
        mic.setContentDescription(service.muted ? "Включить микрофон" : "Выключить микрофон");
        meter();
    }

    private void updateSummary() {
        revision = service.network.revision;
        String text = ui.activity.getString(R.string.online, service.rooms.peers.size());
        if (!"—".equals(service.network.ping())) text += "  ·  " + service.network.ping();
        serverCard.summary.setText(text);
    }

    void meter() {
        chat.refresh();
        if (service.rooms != null && revision != service.network.revision) updateSummary();
        AudioEngine engine = service.audio;
        if (engine == null) return;
        Set<Integer> speaking = service.speakers;
        if (engine.sending) {
            speaking = new HashSet<>(speaking);
            speaking.add(service.rooms.me);
        }
        if (!speaking.equals(lastSpeakers)) {
            Set<Integer> before = lastSpeakers;
            lastSpeakers = new HashSet<>(speaking);
            adapter.updateSpeakers(before);
        }
        int state = service.muted || service.deaf ? 1 :
                engine.route.allowed && engine.speechDetected() ? 2 : 3;
        if (state != micState) {
            micState = state;
            mic.setImageDrawable(ui.icon(state == 1 ? R.drawable.muted : R.drawable.mic,
                    state == 1 ? RED : state == 2 ? PANEL : TEXT, 24));
            mic.setBackground(ui.touch(state == 1 ? 0xff532e40 : state == 2 ? 0xff46e5a1 : TILE, 24));
            mic.setActivated(state == 2);
        }
        if (whisperHint.isShown()) {
            String hint = service.deaf || service.muted ? "Включите звук и микрофон"
                    : !engine.route.allowed ? talkRestriction()
                    : engine.sending ? "Вы шепчете" : "Удерживайте для шёпота";
            if (!hint.contentEquals(whisperHint.getText())) whisperHint.setText(hint);
        }
        if (talk.getVisibility() == View.GONE) return;
        int color = service.whisper == null ? BLUE : AMBER;
        String caption;
        if (service.deaf || service.muted) {
            color = TILE;
            caption = service.deaf ? "Включить звук и микрофон" : "Включить микрофон";
        } else if (!engine.route.allowed) {
            color = TILE;
            caption = talkRestriction();
        } else if (engine.sending) {
            color = ACTIVE;
            caption = service.whisper == null ? "Вы говорите" : "Вы шепчете";
        } else {
            caption = service.whisper == null ? "Удерживайте, чтобы говорить" : "Удерживайте для шёпота";
        }
        if (buttonColor != color) {
            buttonColor = color;
            talk.setBackground(ui.touch(color, 36));
            talk.setTextColor(color == AMBER ? PANEL : color == ACTIVE ? ACCENT : TEXT);
        }
        if (!caption.contentEquals(talk.getText())) talk.setText(caption);
    }

    private void editServer() {
        if (service.rooms != null) editBanner(Artwork.serverScope(service.rooms.uid), service.rooms.server);
    }

    private void editBanner(String scope, String name) {
        LinearLayout choices = ui.line(true);
        ui.pad(choices, 18, 10);
        AlertDialog dialog = ui.alert().setTitle(name)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сбросить фон", (d, w) -> {
                    ui.artwork.reset(scope);
                    if (service.rooms != null) refresh();
                }).create();
        android.widget.ScrollView scroll = new android.widget.ScrollView(ui.activity);
        scroll.addView(choices);
        dialog.setView(scroll);
        ui.add(choices, ui.text("Фон на этом устройстве", 14, SUB, false), 34);
        ui.add(choices, ui.button("Выбрать изображение", BLUE, TEXT, v -> {
            dialog.dismiss();
            pickPhoto.accept(scope);
        }), 0);
        dialog.show();
    }

    private void join(Rooms.Channel c) {
        if (c.id == currentRoom) return;
        if (!c.locked) {
            service.move(c.id, null);
            return;
        }
        LinearLayout prompt = ui.line(true);
        ui.pad(prompt, 20, 12);
        PasswordField password = new PasswordField(ui, prompt, "Пароль канала");
        AlertDialog dialog = ui.dialog(c.name, prompt, () -> service.move(c.id, password.take()), "Войти");
        password.onReady = () -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(password.ready());
        password.bind(service.rooms.scope(c));
    }

    private void actions(Rooms.Peer peer) {
        String session = service.sessionId;
        String key = ParticipantAudio.key(service.rooms, peer);
        LinearLayout body = ui.line(true);
        ui.pad(body, 20, 12);
        var value = ui.text("", 16, TEXT, true);
        var slider = new android.widget.SeekBar(ui.activity);
        slider.setMax(200);
        slider.setContentDescription("Громкость участника");
        slider.setProgress(levels.percent(key));
        var mute = new android.widget.Switch(ui.activity);
        mute.setText("Заглушить для меня");
        mute.setTextColor(TEXT);
        mute.setTextSize(16);
        mute.setChecked(levels.muted(key));
        Runnable apply = () -> {
            int volume = slider.getProgress();
            if (service.adjustLevel(session, key, mute.isChecked() ? 0 : volume)) {
                levels.save(key, volume, mute.isChecked());
                adapter.notifyDataSetChanged();
            }
        };
        Runnable update = () -> {
            value.setText(ui.activity.getString(R.string.setting_value, "Громкость", slider.getProgress(), "%"));
            slider.setEnabled(!mute.isChecked());
        };
        update.run();
        slider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) { apply.run(); }
            @Override public void onProgressChanged(android.widget.SeekBar bar, int n, boolean user) {
                update.run();
                if (user && !bar.isPressed()) apply.run();
            }
        });
        mute.setOnCheckedChangeListener((button, checked) -> { update.run(); apply.run(); });
        ui.add(body, value, 30);
        ui.add(body, slider, 44);
        ui.add(body, mute, 48);
        ui.add(body, ui.button("Сбросить до 100%", PANEL, ACCENT, v -> {
            slider.setProgress(100);
            if (mute.isChecked()) mute.setChecked(false);
            else apply.run();
        }), 0);
        ui.gap(body, 16);
        var scroll = new android.widget.ScrollView(ui.activity);
        scroll.addView(body);
        var dialog = ui.alert().setTitle(peer.name).setView(scroll)
                .setPositiveButton("Готово", null).create();
        var entry = BlockList.Entry.from(service.rooms, peer);
        if (entry != null) {
            String caption = blocks.mask(key) == 0 ? "Добавить в чёрный список" : "Изменить блокировку";
            ui.add(body, ui.button(caption, 0xff432736, RED, v -> {
                dialog.dismiss();
                BlockDialog.edit(ui, service, entry, adapter::notifyDataSetChanged);
            }), 0);
            ui.gap(body, 6);
        }
        for (String action : new String[]{"Шепнуть", "Толкнуть", "Личное сообщение"}) {
            ui.add(body, ui.button(action, TILE, TEXT, v -> {
                dialog.dismiss();
                if (!session.equals(service.sessionId)) return;
                if (action.equals("Шепнуть")) service.whisperTo(peer);
                else compose(peer, action, session);
            }), 0);
            ui.gap(body, 6);
        }
        dialog.show();
    }

    private void compose(Rooms.Peer peer, String action, String session) {
        boolean poke = action.equals("Толкнуть");
        EditText text = ui.field(poke ? "Комментарий" : "Сообщение", R.drawable.person, 0);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(poke ? 100 : 500)});
        LinearLayout prompt = ui.line(true);
        ui.pad(prompt, 20, 12);
        ui.add(prompt, text, 0);
        ui.dialog(action + " · " + peer.name, prompt, () -> {
            String message = text.getText().toString().trim();
            if (session.equals(service.sessionId) && (poke || !message.isEmpty()))
                service.message(peer, poke, message);
        }, "Отправить");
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
                if (!expanded.contains(row.channel.id)) {
                    if (!parents.contains(row.channel.id)) hiddenBelow = row.depth;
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
            LinearLayout wrap = ui.line(true);
            wrap.setPadding(ui.dp(14 * Math.min(row.depth, 5)), ui.dp(3), 0, ui.dp(4));
            LinearLayout view = ui.line(false);
            String scope = service.rooms.scope(c);
            view.setBackground(ui.artwork.forRoom(scope, c.banner, here, 11));
            view.setForeground(ui.touch(0, 11));
            view.setPadding(ui.dp(9), 0, 0, 0);
            if (c.icon != 0) {
                View image = Emblem.icon(ui, service, c.icon, "Иконка канала «" + c.name + "»");
                view.addView(image, ui.dp(23), ui.dp(23));
                ui.gap(view, 8);
            } else ui.gap(view, 5);
            TextView label = ui.oneLine(c.name, 15, TEXT, true);
            ui.shadow(label);
            ui.fill(view, label);
            if (c.locked) view.addView(ui.image(R.drawable.lock, TEXT, 16), ui.dp(16), ui.dp(16));
            if (!c.peers.isEmpty()) {
                ui.gap(view, 6);
                TextView total = ui.text(String.valueOf(c.peers.size()), 13, TEXT, true);
                total.setGravity(Gravity.CENTER);
                total.setBackground(ui.box(0x99111b2f, 9, 0));
                ui.pad(total, 6, 1);
                view.addView(total);
            }
            ImageView expand = ui.image(!expanded.contains(c.id) ? R.drawable.next : R.drawable.down, TEXT, 18);
            expand.setContentDescription(!expanded.contains(c.id) ? "Развернуть" : "Свернуть");
            ui.pad(expand, 12, 12);
            expand.setOnClickListener(v -> {
                if (!expanded.remove(c.id)) expanded.add(c.id);
                else parents.remove(c.id);
                rebuild();
            });
            view.addView(expand, ui.dp(42), ui.dp(46));
            view.setOnClickListener(v -> join(c));
            view.setOnLongClickListener(v -> {
                editBanner(scope, c.name);
                return true;
            });
            ui.add(wrap, view, 46);
            return wrap;
        }

        // Don't reload banners or interrupt a long press as people start and stop talking.
        void updateSpeakers(Set<Integer> before) {
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                if (!(child.getTag() instanceof Rooms.Peer peer)) continue;
                if (before.contains(peer.id) != lastSpeakers.contains(peer.id)
                        || before.contains(-peer.id) != lastSpeakers.contains(-peer.id)) {
                    fillUser((LinearLayout) child, peer);
                }
            }
        }

        private LinearLayout userRow(Rooms.Row row, Rooms.Peer peer) {
            LinearLayout view = ui.line(false);
            view.setTag(peer);
            view.setBackground(ui.touch(peer.id == service.rooms.me ? 0x504575ac : BG, 12));
            view.setPadding(ui.dp(16 + 14 * Math.min(row.depth, 5)), ui.dp(6), ui.dp(14), ui.dp(6));
            if (peer.id != service.rooms.me) view.setOnClickListener(v -> actions(peer));
            else view.setOnClickListener(v -> showProfile());
            fillUser(view, peer);
            return view;
        }

        private void emblem(LinearLayout strip, View view) {
            var size = new LinearLayout.LayoutParams(ui.dp(18), ui.dp(18));
            size.setMarginStart(ui.dp(4));
            strip.addView(view, size);
        }

        private void fillUser(LinearLayout view, Rooms.Peer peer) {
            view.removeAllViews();
            boolean speaking = lastSpeakers.contains(peer.id);
            boolean whispering = lastSpeakers.contains(-peer.id);
            int color = whispering ? AMBER : speaking ? ACCENT : SUB;
            view.addView(new AvatarView(ui, service, peer, speaking || whispering, color), ui.dp(40), ui.dp(36));
            ui.gap(view, 7);
            String label = peer.name + (peer.id == service.rooms.me ? "  ·  Вы" : "");
            ui.fill(view, ui.oneLine(label, 15, speaking || whispering ? color : peer.id == service.rooms.me ? ACCENT : TEXT, false));
            if (whispering) view.addView(ui.text("Шёпот", 12, AMBER, true));
            if (!peer.badges.isEmpty() || !peer.icons.isEmpty()) {
                // Scroll longer group lists without pushing the nickname off a narrow screen.
                var strip = new android.widget.HorizontalScrollView(ui.activity);
                strip.setHorizontalScrollBarEnabled(false);
                var badges = ui.line(false);
                strip.addView(badges);
                for (String id : peer.badges) emblem(badges, Emblem.badge(ui, id));
                peer.icons.forEach((id, name) -> emblem(badges, Emblem.icon(ui, service, id, name)));
                int limit = Math.max(50, Math.min(140, ui.activity.getResources().getConfiguration().screenWidthDp / 3));
                view.addView(strip, ui.dp(Math.min(limit, badges.getChildCount() * 22)), ui.dp(20));
            }
            if (peer.id != service.rooms.me) {
                String key = ParticipantAudio.key(service.rooms, peer);
                int mask = blocks.mask(key);
                if (mask != 0) {
                    ui.gap(view, 5);
                    var block = ui.image(R.drawable.block, RED, 17);
                    block.setContentDescription("Чёрный список. " + BlockDialog.summary(mask));
                    view.addView(block, ui.dp(17), ui.dp(17));
                }
                int level = levels.effective(key);
                if (level != 100) {
                    var mark = ui.text(level == 0 ? "Без звука" : level + "%", 12, level == 0 ? RED : SUB, true);
                    ui.pad(mark, 4, 2);
                    mark.setBackground(ui.box(PANEL, 7, 0));
                    view.addView(mark);
                }
            }
            if (peer.deaf) {
                ui.gap(view, 6);
                view.addView(ui.image(R.drawable.deaf, RED, 17), ui.dp(17), ui.dp(17));
            }
        }
    }
}
