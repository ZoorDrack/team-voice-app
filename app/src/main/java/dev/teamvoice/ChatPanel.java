package dev.teamvoice;

import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

import static dev.teamvoice.Ui.*;

/** A sibling of the room tree, sharing the microphone and push-to-talk controls. */
final class ChatPanel {
    private static final int TREE = 0, ROOM = 1, SERVER = 2;
    private static final String[] LABELS = {"Каналы", "Комната", "Сервер"};

    final LinearLayout tabs, body;
    private final Ui ui;
    private final LinearLayout composer, empty;
    private final ChatLog log;
    private final BiPredicate<Long, String> submit;
    private final Consumer<Boolean> visibility;
    private final LinearLayout[] buttons = new LinearLayout[3];
    private final TextView[] badges = new TextView[3];
    private final TextView heading, audience, unread, historyStatus;
    private final ImageView archive;
    private Consumer<ChatLog.Conversation> historyAction;
    private final EditText input;
    private final ImageView send;
    private final ListView list;
    private final Messages adapter = new Messages();
    private final DateFormat clock;
    private Rooms rooms;
    private ChatLog.Conversation current;
    private int tab, revision = -1, rendered = -1;
    private boolean restoring;

    ChatPanel(Ui ui, ChatLog log, BiPredicate<Long, String> submit, Consumer<Boolean> visibility) {
        this.ui = ui;
        this.log = log;
        this.submit = submit;
        this.visibility = visibility;
        clock = android.text.format.DateFormat.getTimeFormat(ui.activity);
        tabs = ui.line(false);
        tabs.setBaselineAligned(false);
        tabs.setBackground(ui.box(PANEL, 13, 0));
        ui.pad(tabs, 3, 3);
        for (int i = 0; i < buttons.length; i++) {
            int target = i;
            LinearLayout button = ui.line(false);
            button.setGravity(Gravity.CENTER);
            button.setBaselineAligned(false);
            button.setContentDescription(LABELS[i]);
            button.setOnClickListener(v -> select(target));
            button.setFocusable(true);
            button.setMinimumHeight(ui.dp(39));
            TextView label = ui.text(LABELS[i], 13, TEXT, true);
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            button.addView(label, new LinearLayout.LayoutParams(0, -1, 1));
            label.setGravity(Gravity.CENTER);
            TextView badge = ui.text("", 11, TEXT, true);
            badge.setGravity(Gravity.CENTER);
            badge.setBackground(ui.box(BLUE, 11, 0));
            badge.setMinWidth(ui.dp(20));
            ui.pad(badge, 4, 0);
            LinearLayout.LayoutParams count = new LinearLayout.LayoutParams(-2, ui.dp(20));
            count.setMarginEnd(ui.dp(3));
            button.addView(badge, count);
            badge.setVisibility(View.GONE);
            buttons[i] = button;
            badges[i] = badge;
            tabs.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
        }
        styleTabs();

        body = ui.line(true);
        body.setVisibility(View.GONE);
        body.setFocusableInTouchMode(true);
        LinearLayout info = ui.line(false);
        ui.pad(info, 16, 3);
        info.addView(ui.image(R.drawable.chat, ACCENT, 22), ui.dp(22), ui.dp(22));
        ui.gap(info, 10);
        LinearLayout titles = ui.line(true);
        heading = ui.oneLine("", 17, TEXT, true);
        audience = ui.oneLine("", 12, SUB, false);
        ui.add(titles, heading, 0);
        ui.add(titles, audience, 0);
        ui.fill(info, titles);
        unread = ui.text("", 13, ACCENT, true);
        unread.setBackground(ui.touch(PANEL, 12));
        ui.pad(unread, 12, 8);
        unread.setOnClickListener(v -> bottom());
        unread.setVisibility(View.GONE);
        info.addView(unread);
        ui.gap(info, 6);
        archive = ui.action(R.drawable.history, "История чата", ACCENT, v -> {
            if (current != null && historyAction != null) historyAction.accept(current);
        });
        archive.setBackground(ui.touch(PANEL, 13));
        info.addView(archive, ui.dp(44), ui.dp(44));
        ui.add(body, info, 0);
        historyStatus = ui.text("", 13, SUB, false);
        historyStatus.setGravity(Gravity.CENTER);
        ui.pad(historyStatus, 18, 5);
        historyStatus.setVisibility(View.GONE);
        ui.add(body, historyStatus, 0);

        FrameLayout timeline = new FrameLayout(ui.activity);
        list = new ListView(ui.activity);
        list.setSelector(android.R.color.transparent);
        list.setDivider(null);
        list.setStackFromBottom(true);
        list.setTranscriptMode(AbsListView.TRANSCRIPT_MODE_NORMAL);
        ui.pad(list, 14, 8);
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {}
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {
                if (current != null && visible > 0 && first + visible == total && !list.canScrollVertically(1)) {
                    markRead();
                }
            }
        });
        timeline.addView(list);
        empty = ui.line(true);
        empty.setGravity(Gravity.CENTER);
        empty.addView(ui.image(R.drawable.chat, SUB, 32), ui.dp(32), ui.dp(32));
        ui.gap(empty, 10);
        ui.add(empty, ui.centeredTitle("Пока нет сообщений", 17), 0);
        ui.gap(empty, 5);
        TextView hint = ui.text("Здесь появятся сообщения этого чата.", 13, SUB, false);
        ui.pad(hint, 26, 0);
        hint.setGravity(Gravity.CENTER);
        ui.add(empty, hint, 0);
        timeline.addView(empty);
        list.setEmptyView(empty);
        ui.fill(body, timeline);

        composer = ui.line(false);
        ui.pad(composer, 14, 8);
        input = ui.field("Сообщение", R.drawable.chat, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setCompoundDrawables(null, null, null, null);
        input.setSingleLine(false);
        input.setMaxLines(3);
        input.setMinHeight(ui.dp(48));
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4096)});
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setOnEditorActionListener((v, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && !event.isShiftPressed();
            if (action != EditorInfo.IME_ACTION_SEND && !enter) return false;
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) post();
            return true;
        });
        ui.fill(composer, input);
        ui.gap(composer, 9);
        send = ui.action(R.drawable.send, "Отправить", TEXT, v -> post());
        send.setBackground(ui.touch(BLUE, 15));
        composer.addView(send, ui.dp(48), ui.dp(48));
        ui.add(body, composer, 0);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (!restoring && current != null) current.draft = s.toString();
                enableSend();
            }
        });
    }

    void attachComposer(LinearLayout overlay) {
        body.removeView(composer);
        ui.add(overlay, composer, 0);
        composer.setVisibility(View.GONE);
        list.setClipToPadding(false);
    }

    void bottomInset(int bottom) {
        int pad = bottom + ui.dp(8);
        if (list.getPaddingBottom() != pad) list.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), pad);
        if (empty.getPaddingBottom() != bottom) empty.setPadding(0, 0, 0, bottom);
    }

    boolean open() { return tab != TREE; }
    ChatLog.Conversation current() { return current; }
    void onHistory(Consumer<ChatLog.Conversation> action) { historyAction = action; }

    void bind(Rooms state) {
        rooms = state;
        if (open() && (tab == ROOM && current.channel != state.room
                || current != log.conversation(current.channel))) close();
        buttons[ROOM].setEnabled(rooms.room > 0);
        buttons[ROOM].setAlpha(rooms.room > 0 ? 1f : .45f);
        title();
        revision = -1;
        refresh();
    }

    void showChat(long channel) {
        if (rooms == null) return;
        if (channel == ChatLog.SERVER) select(SERVER);
        else if (channel == rooms.room && channel > 0) select(ROOM);
    }

    boolean close() {
        if (!open()) return false;
        select(TREE);
        return true;
    }

    private void styleTabs() {
        for (int i = 0; i < buttons.length; i++) {
            buttons[i].setSelected(i == tab);
            buttons[i].setBackground(ui.touch(i == tab ? BLUE : PANEL, 10));
        }
    }

    private void select(int next) {
        if (next == tab || rooms == null || (next == ROOM && rooms.room <= 0)) return;
        tab = next;
        current = open() ? log.conversation(tab == SERVER ? ChatLog.SERVER : rooms.room) : null;
        styleTabs();
        if (!open()) {
            input.clearFocus();
            ui.activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        body.setVisibility(open() ? View.VISIBLE : View.GONE);
        composer.setVisibility(open() ? View.VISIBLE : View.GONE);
        visibility.accept(open());
        restoring = true;
        input.setError(null);
        input.setText(open() ? current.draft : "");
        input.setSelection(input.length());
        restoring = false;
        enableSend();
        title();
        rendered = -1;
        revision = -1;
        refresh();
        if (open()) bottom();
        else adapter.notifyDataSetChanged();
    }

    private void title() {
        if (!open()) return;
        Rooms.Channel channel = rooms.channels.get(rooms.room);
        heading.setText(tab == SERVER ? rooms.server : channel != null ? channel.name : "Комната");
        audience.setText(tab == SERVER ? "Видят все на сервере" : "Только участники комнаты");
        input.setHint(tab == SERVER ? "Сообщение серверу" : "Сообщение в комнату");
        input.setContentDescription(input.getHint());
    }

    private void enableSend() {
        boolean enabled = current != null && !input.getText().toString().trim().isEmpty();
        send.setEnabled(enabled);
        send.setAlpha(enabled ? 1f : .45f);
    }

    private void post() {
        if (current == null) return;
        String text = input.getText().toString().trim();
        String error = ChatLog.validate(text);
        if (error != null) {
            input.setError(error);
            return;
        }
        if (!submit.test(current.channel, text)) {
            input.setError("Проверьте подключение и комнату");
            return;
        }
        input.setText("");
        refresh();
        bottom();
    }

    void refresh() {
        if (rooms == null || revision == log.revision) return;
        revision = log.revision;
        if (open()) {
            historyStatus.setText(current.status);
            historyStatus.setVisibility(current.status.isEmpty() ? View.GONE : View.VISIBLE);
            archive.setImageTintList(android.content.res.ColorStateList.valueOf(current.synced ? 0xff46e5a1 : ACCENT));
        }
        if (open() && rendered != current.revision) {
            boolean scroll = !list.canScrollVertically(1);
            rendered = current.revision;
            adapter.visible.clear();
            for (var message : current.messages) if (!log.hidden(message)) adapter.visible.add(message);
            adapter.notifyDataSetChanged();
            if (scroll) bottom();
        }
        updateCounters();
    }

    private void bottom() {
        if (current == null) return;
        if (adapter.getCount() > 0) list.setSelection(adapter.getCount() - 1);
        markRead();
    }

    private void markRead() {
        if (current.unread == 0) return;
        current.markRead();
        updateCounters();
    }

    private void updateCounters() {
        badge(ROOM, rooms.room <= 0 ? 0 : log.conversation(rooms.room).unread);
        badge(SERVER, log.conversation(ChatLog.SERVER).unread);
        unread.setVisibility(open() && current.unread != 0 ? View.VISIBLE : View.GONE);
        if (open()) unread.setText(ui.activity.getString(R.string.chat_new, current.unread));
    }

    private void badge(int index, int count) {
        badges[index].setVisibility(count > 0 && index != tab ? View.VISIBLE : View.GONE);
        badges[index].setText(count > 99 ? "99+" : String.valueOf(count));
    }

    private void restore(ChatLog.Message message) {
        if (current == null || !current.messages.contains(message)) return;
        if (input.length() != 0) {
            Toast.makeText(ui.activity, "В поле уже есть черновик", Toast.LENGTH_SHORT).show();
            return;
        }
        input.setText(message.text);
        input.setSelection(input.length());
        input.requestFocus();
    }

    private final class Messages extends BaseAdapter {
        final java.util.List<ChatLog.Message> visible = new java.util.ArrayList<>();
        @Override public int getCount() { return current == null ? 0 : visible.size(); }
        @Override public ChatLog.Message getItem(int i) { return visible.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override public View getView(int i, View convert, ViewGroup parent) {
            ChatLog.Message m = getItem(i);
            LinearLayout line = ui.line(true);
            line.setGravity(m.mine() ? Gravity.END : Gravity.START);
            int indent = ui.dp(42);
            line.setPadding(m.mine() ? indent : 0, ui.dp(4), m.mine() ? 0 : indent, ui.dp(4));
            LinearLayout bubble = ui.line(true);
            ui.pad(bubble, 13, 9);
            bubble.setBackground(ui.box(m.mine() ? ACTIVE : PANEL, 14, m.failed() ? RED : 0));
            TextView name = ui.oneLine(m.author, 13, ACCENT, true);
            bubble.addView(name, -2, -2);
            ui.gap(bubble, 3);
            TextView text = ui.text(m.text, 16, TEXT, false);
            text.setTextIsSelectable(true);
            bubble.addView(text, -2, -2);
            String time = clock.format(new Date(m.time));
            if (!android.text.format.DateUtils.isToday(m.time))
                time = android.text.format.DateFormat.getDateFormat(ui.activity).format(new Date(m.time)) + "  " + time;
            if (m.mine() && !m.failed()) time += m.error == null ? "  ·  Отправка…" : "  ✓";
            TextView meta = ui.text(time, 11, SUB, false);
            meta.setGravity(Gravity.END);
            LinearLayout.LayoutParams stamp = new LinearLayout.LayoutParams(-2, -2);
            stamp.gravity = Gravity.END;
            bubble.addView(meta, stamp);
            if (m.failed()) {
                TextView retry = ui.text(ui.activity.getString(R.string.chat_error, m.error), 13, RED, false);
                retry.setOnClickListener(v -> restore(m));
                retry.setMinHeight(ui.dp(38));
                bubble.addView(retry, -2, -2);
            }
            line.addView(bubble, -2, -2);
            return line;
        }
    }
}
