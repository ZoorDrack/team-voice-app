package dev.teamvoice;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

/** Incoming events only. The ongoing voice service notification has its own channel and ID. */
final class CallAlerts {
    static final String SESSION = "dev.teamvoice.session", CHAT = "dev.teamvoice.chat";
    static final int ROOM = 11, SERVER = 12, POKE = 13;
    private static final String CHATS = "voice.chats", POKES = "voice.pokes";
    private final Context context;
    private final NotificationManager manager;

    CallAlerts(Context context) {
        this.context = context;
        manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHATS,
                "Сообщения комнаты и сервера", NotificationManager.IMPORTANCE_DEFAULT));
        var pokes = new NotificationChannel(POKES, "Толчки", NotificationManager.IMPORTANCE_HIGH);
        pokes.enableVibration(true);
        manager.createNotificationChannel(pokes);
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
        var notification = new Notification.Builder(context, poke ? POKES : CHATS)
                .setSmallIcon(poke ? R.drawable.bolt : R.drawable.chat)
                .setCategory(Notification.CATEGORY_MESSAGE)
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
    }
}
