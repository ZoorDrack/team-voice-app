package dev.teamvoice;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CallAlertsTest {
    private Rooms state(int otherRoom) throws Exception {
        var state = new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":7,"canTalk":true,
                "channels":[],"clients":[]}
                """);
        if (otherRoom > 0) state.getJSONArray("clients").put(new JSONObject("""
                {"name":"Ирина","id":2,"db":12,"muted":false,"deaf":false,"away":false}
                """).put("channel", otherRoom));
        return new Rooms(state);
    }

    @Test public void connectionEventsDoNotReplayRosterAndCanBeDisabled() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var prefs = app.getSharedPreferences("voice", 0);
        prefs.edit().putBoolean(SessionEvents.SOUND, false).apply();
        var empty = state(0);
        var here = state(7);
        var elsewhere = state(8);
        assertTrue(SessionEvents.compare(null, here, prefs).text.contains("Орбита"));
        assertNull(SessionEvents.compare(here, here, prefs));
        assertTrue(SessionEvents.compare(empty, here, prefs).entering);
        assertFalse(SessionEvents.compare(here, empty, prefs).entering);
        assertTrue(SessionEvents.compare(elsewhere, here, prefs).entering);
        assertFalse(SessionEvents.compare(here, elsewhere, prefs).entering);
        prefs.edit().putBoolean(SessionEvents.MEMBERS, false).apply();
        assertNull(SessionEvents.compare(here, empty, prefs));
        assertNotNull(SessionEvents.compare(elsewhere, here, prefs));
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        var events = new CallAlerts(app);
        var manager = shadowOf(app.getSystemService(NotificationManager.class));
        events.roster("id", elsewhere, here, null);
        assertNotNull(manager.getNotification(CallAlerts.EVENT));
        events.clear();
        prefs.edit().putBoolean(SessionEvents.ENABLED, false).apply();
        events.roster("id", elsewhere, here, null);
        events.connection("id", "Связь потеряна", null);
        assertNull(manager.getNotification(CallAlerts.EVENT));
    }

    @Test public void activeRoomServerAndPokeHaveIndependentPrivateNotifications() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var manager = app.getSystemService(NotificationManager.class);
        var notifications = shadowOf(manager);
        var alerts = new CallAlerts(app);
        var rooms = new Rooms(new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":7,"canTalk":true,
                "channels":[{"id":7,"name":"Лобби","parent":0,"order":0,"codec":"OpusVoice","locked":false}],
                "clients":[]}
                """));
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        alerts.poke("session", "Аня", "Приём");
        assertEquals(0, notifications.size());
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        alerts.chat("session", rooms, 8, "Аня", "Другая комната");
        assertEquals(0, notifications.size());
        alerts.chat("session", rooms, 7, "Аня", "Привет");
        alerts.chat("session", rooms, 0, "Саша", "Объявление");
        alerts.poke("session", "Саша", "Здесь?");
        assertEquals(3, notifications.size());
        var room = notifications.getNotification(CallAlerts.ROOM);
        assertEquals(Notification.VISIBILITY_PRIVATE, room.visibility);
        assertEquals(Notification.GROUP_ALERT_SUMMARY, room.getGroupAlertBehavior());
        assertEquals("Аня · Лобби", room.extras.getString(Notification.EXTRA_TITLE));
        Intent target = shadowOf(room.contentIntent).getSavedIntent();
        assertEquals("session", target.getStringExtra(CallAlerts.SESSION));
        assertEquals(7, target.getLongExtra(CallAlerts.CHAT, -1));
        assertEquals(0, shadowOf(notifications.getNotification(CallAlerts.SERVER).contentIntent)
                .getSavedIntent().getLongExtra(CallAlerts.CHAT, -1));
        var poke = notifications.getNotification(CallAlerts.POKE);
        assertNotEquals(poke.getChannelId(), room.getChannelId());
        assertEquals(NotificationManager.IMPORTANCE_HIGH,
                manager.getNotificationChannel(poke.getChannelId()).getImportance());
        alerts.read(7);
        assertEquals(2, notifications.size());
        alerts.clear();
        assertEquals(0, notifications.size());
    }
}
