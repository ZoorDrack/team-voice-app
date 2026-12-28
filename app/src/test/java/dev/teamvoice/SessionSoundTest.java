package dev.teamvoice;

import android.app.NotificationManager;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Looper;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;
import java.util.ArrayList;

import static dev.teamvoice.SoundEvent.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise VoiceService's actual state and button handlers with a single connected client. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = SessionSoundTest.LocalBridge.class, instrumentedPackages = "dev.teamvoice")
public class SessionSoundTest {
    @Implements(value = Bridge.class, isInAndroidSdk = false)
    public static class LocalBridge {
        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static boolean command(long handle, String json) { return true; }
    }

    private final ArrayList<MediaPlayer> players = new ArrayList<>();
    private VoiceService service;
    private EventPlayer sounds;
    private AudioManager audio;
    private SoundPack pack;

    @Before public void setup() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        audio = app.getSystemService(AudioManager.class);
        app.getSystemService(NotificationManager.class)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
        pack = new SoundPack(app);
        pack.prefs.edit().putBoolean(SessionEvents.ENABLED, false).apply();
        for (var event : new SoundEvent[]{CONNECTED, MIC_OFF, MIC_ON, DEAF, HEARING, AWAY, BACK, POKE}) {
            if (pack.asset(event) == null) {
                // Public builds have no bundled voice files. MediaPlayer is mocked in both builds.
                assertTrue(pack.clip(event).createNewFile());
                pack.prefs.edit().putString("cue.file." + event.name(), "custom").apply();
            }
        }
        ShadowMediaPlayer.setMediaInfoProvider(source -> new ShadowMediaPlayer.MediaInfo(500, 0));
        ShadowMediaPlayer.setCreateListener((mp, shadow) -> players.add(mp));
        service = new VoiceService();
        sounds = new EventPlayer(app, pack);
        ReflectionHelpers.setField(service, "alerts", new CallAlerts(app));
        ReflectionHelpers.setField(service, "sounds", sounds);
        service.audio = new AudioEngine(app, 0, error -> fail(error));
    }

    private void roster(boolean away) throws Exception {
        var state = new JSONObject("""
                {"type":"state","name":"Орбита","uid":"test","me":1,"room":7,"canTalk":true,
                 "channels":[],"clients":[{"id":1,"db":10,"name":"Саша","channel":7,
                 "deaf":false,"muted":false}]}
                """);
        state.getJSONArray("clients").getJSONObject(0).put("away", away);
        deliver(state);
    }

    private void deliver(JSONObject message) {
        ReflectionHelpers.callInstanceMethod(service, "event",
                ReflectionHelpers.ClassParameter.from(JSONObject.class, message));
    }

    private void expect(SoundEvent event) {
        var loop = shadowOf(Looper.getMainLooper());
        loop.idle();
        assertEquals(event.name(), 1, players.size());
        assertSame(event, ReflectionHelpers.getField(sounds, "current"));
        assertTrue(players.remove(0).isPlaying());
        loop.idleFor(Duration.ofSeconds(1));
        assertTrue(players.isEmpty());
    }

    private void soloSession() throws Exception {
        roster(false);
        expect(CONNECTED);
        roster(false);
        assertTrue(players.isEmpty());
        service.mute(true, false);
        expect(MIC_OFF);
        service.mute(false, false);
        expect(MIC_ON);
        service.mute(false, true);
        expect(DEAF);
        service.mute(false, false);
        expect(HEARING);
        service.away(service.sessionId, true, "");
        roster(true);
        expect(AWAY);
        service.away(service.sessionId, false, "");
        roster(false);
        expect(BACK);
    }

    @Test public void normalRinger() throws Exception {
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        soloSession();
    }

    @Test public void vibrateRinger() throws Exception {
        audio.setRingerMode(AudioManager.RINGER_MODE_VIBRATE);
        soloSession();
    }

    @Test public void silentRinger() throws Exception {
        audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        soloSession();
    }

    @Test public void mutedOutputStillConfirmsLocalActionsAndSuppressesIncomingSounds() throws Exception {
        roster(false);
        expect(CONNECTED);
        service.mute(false, true);
        expect(DEAF);
        var poke = new JSONObject().put("type", "message").put("poke", true)
                .put("from", "Анна").put("text", "Привет");
        deliver(poke);
        assertTrue(players.isEmpty());
        service.mute(true, true);
        expect(MIC_OFF);
        roster(true);
        expect(AWAY);
        roster(false);
        expect(BACK);
        service.mute(true, false);
        expect(HEARING);
        deliver(poke);
        expect(POKE);
    }

    @Test public void explicitSuppressionWorksAndDoesNotReplayMissedEvents() throws Exception {
        var notifications = RuntimeEnvironment.getApplication().getSystemService(NotificationManager.class);
        for (int filter : new int[]{NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                NotificationManager.INTERRUPTION_FILTER_ALARMS, NotificationManager.INTERRUPTION_FILTER_NONE}) {
            notifications.setInterruptionFilter(filter);
            assertNotNull(pack.muteReason());
            sounds.play(CONNECTED);
        }
        assertTrue(players.isEmpty());
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_UNKNOWN);
        roster(false);
        expect(CONNECTED);
        pack.enable(MIC_OFF, false);
        service.mute(true, false);
        pack.prefs.edit().putBoolean(SessionEvents.SOUND, false).apply();
        service.mute(false, false);
        pack.prefs.edit().putBoolean(SessionEvents.SOUND, true).putInt(SoundPack.VOLUME, 0).apply();
        roster(true);
        assertTrue(players.isEmpty());
        pack.prefs.edit().putInt(SoundPack.VOLUME, 50).apply();
        roster(false);
        expect(BACK);
    }
}
