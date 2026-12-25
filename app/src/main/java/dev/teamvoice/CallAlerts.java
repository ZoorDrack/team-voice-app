package dev.teamvoice;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.content.pm.PackageManager;
import android.os.Build;

/** Incoming events only. The ongoing voice service notification has its own channel and ID. */
final class CallAlerts {
    static final String SESSION = "dev.teamvoice.session", CHAT = "dev.teamvoice.chat";
    static final int ROOM = 11, SERVER = 12, POKE = 13, EVENT = 14;
    private static final String CHATS = "voice.chats", POKES = "voice.pokes";
    private static final String EVENTS = "voice.events";
    private final SharedPreferences prefs;
    private long nextTone;
    private final Context context;
    private final NotificationManager manager;

    CallAlerts(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE);
        manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHATS,
                "Сообщения комнаты и сервера", NotificationManager.IMPORTANCE_DEFAULT));
        var pokes = new NotificationChannel(POKES, "Толчки", NotificationManager.IMPORTANCE_HIGH);
        pokes.enableVibration(true);
        manager.createNotificationChannel(pokes);
        manager.createNotificationChannel(new NotificationChannel(EVENTS, "События подключения",
                NotificationManager.IMPORTANCE_LOW));
    }

    void roster(String session, Rooms previous, Rooms current, VoiceService.Listener listener, boolean deaf) {
        var change = SessionEvents.compare(previous, current, prefs);
        if (change != null) event(session, change, listener, deaf);
    }

    void connection(String session, String text, VoiceService.Listener listener, boolean deaf) {
        if (prefs.getBoolean(SessionEvents.ENABLED, true) && prefs.getBoolean(SessionEvents.SELF, true))
            event(session, new SessionEvents.Change(text, false), listener, deaf);
    }

    private void event(String session, SessionEvents.Change change, VoiceService.Listener listener, boolean deaf) {
        if (listener != null) listener.notice(change.text);
        else {
            if (!manager.areNotificationsEnabled() ||
                    manager.getNotificationChannel(EVENTS).getImportance() == NotificationManager.IMPORTANCE_NONE) return;
            post(session, -1, EVENT, "TeamVoice", change.text);
        }
        if (!deaf && prefs.getBoolean(SessionEvents.SOUND, true)) tone(change.entering);
    }

    private void tone(boolean up) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now < nextTone || context.getSystemService(AudioManager.class).getRingerMode()
                != AudioManager.RINGER_MODE_NORMAL || manager.getCurrentInterruptionFilter()
                != NotificationManager.INTERRUPTION_FILTER_ALL) return;
        nextTone = now + 800;
        try {
            var tone = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45);
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(tone::release, 500);
            tone.startTone(up ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_NACK, 180);
        } catch (RuntimeException ignored) {
            // Some devices do not provide tones during a communication session.
        }
    }

    void chat(String session, Rooms rooms, long channel, String author, String message) {
        if (rooms == null || channel != ChatLog.SERVER && channel != rooms.room) return;
        var room = rooms.channels.get(channel);
        boolean server = channel == ChatLog.SERVER;
        String name = server ? rooms.server : room == null ? "Комната" : room.name;
        post(session, channel, server ? SERVER : ROOM, author + " · " + name, message);
    }

    void poke(String session, String author, String message) {
        post(session, -1, POKE, "Вас толкнул " + author, message.isEmpty() ? "TeamSpeak" : message);
    }

    private void post(String session, long channel, int id, String title, String text) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return;
        if (!manager.areNotificationsEnabled()) return;
        boolean poke = id == POKE;
        Intent intent = new Intent(context, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(SESSION, session).putExtra(CHAT, channel);
        PendingIntent open = PendingIntent.getActivity(context, id, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        var notification = new Notification.Builder(context, poke ? POKES : id == EVENT ? EVENTS : CHATS)
                .setSmallIcon(poke ? R.drawable.bolt : id == EVENT ? R.drawable.wave : R.drawable.chat)
                .setCategory(id == EVENT ? Notification.CATEGORY_STATUS : Notification.CATEGORY_MESSAGE)
                .setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE).build();
        try { manager.notify(id, notification); }
        catch (SecurityException ignored) { /* Notification permission may change during a call. */ }
    }

    void read(long channel) { manager.cancel(channel == ChatLog.SERVER ? SERVER : ROOM); }

    void clear() {
        manager.cancel(ROOM);
        manager.cancel(SERVER);
        manager.cancel(POKE);
        manager.cancel(EVENT);
    }
}
