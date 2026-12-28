package dev.teamvoice;

import android.content.Context;
import android.media.MediaPlayer;
import android.media.MediaMetadataRetriever;
import android.app.NotificationManager;
import android.media.AudioManager;
import android.os.Looper;
import org.robolectric.shadows.ShadowMediaPlayer;
import static org.robolectric.Shadows.shadowOf;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.EnumSet;

import static dev.teamvoice.SoundEvent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class SoundEventTest {
    private JSONObject state(int peer) throws Exception {
        var data = new JSONObject("""
                {"name":"Орбита","uid":"test","me":1,"room":7,"canTalk":true,
                "groups":[6,7],"channelGroup":3,"channels":[],"clients":[
                {"id":1,"name":"Саша","db":10,"channel":7,"away":false,"deaf":false,"muted":false}]}
                """);
        if (peer > 0) data.getJSONArray("clients").put(new JSONObject("""
                {"id":2,"name":"Анна","db":11,"away":false,"deaf":false,"muted":false}
                """).put("channel", peer));
        return data;
    }

    @Test public void initialRosterIsQuietAndTransitionsAreDistinct() throws Exception {
        Rooms empty = new Rooms(state(0)), here = new Rooms(state(7)), there = new Rooms(state(8));
        assertEquals(EnumSet.of(CONNECTED), changes(null, here));
        assertTrue(changes(here, here).isEmpty());
        assertEquals(EnumSet.of(ROOM_IN), changes(empty, here));
        assertEquals(EnumSet.of(ROOM_OUT), changes(here, empty));
        assertEquals(EnumSet.of(SERVER_IN), changes(empty, there));
        assertEquals(EnumSet.of(SERVER_OUT), changes(there, empty));
        assertEquals(EnumSet.of(MOVED_IN), changes(there, here));
        assertEquals(EnumSet.of(MOVED_OUT), changes(here, there));
        var moved = new Rooms(state(8).put("room", 8).put("channelGroup", 6));
        assertEquals(EnumSet.of(MOVED), changes(there, moved));
        var replaced = state(7);
        replaced.getJSONArray("clients").getJSONObject(1).put("db", 30);
        assertEquals(EnumSet.of(ROOM_OUT, ROOM_IN), changes(here, new Rooms(replaced)));
    }

    @Test public void simultaneousStatusAndPermissionChangesAreNotLost() throws Exception {
        Rooms here = new Rooms(state(7));
        var data = state(7).put("groups", new JSONArray("[7,9]")).put("channelGroup", 9);
        data.getJSONArray("clients").getJSONObject(0).put("away", true);
        data.getJSONArray("clients").getJSONObject(1).put("recording", true);
        Rooms recording = new Rooms(data);
        assertEquals(EnumSet.of(CONNECTED, RECORD_ACTIVE), changes(null, recording));
        assertEquals(EnumSet.of(AWAY, GROUP_ADDED, GROUP_REMOVED, GROUP_CHANGED, RECORD_START),
                changes(here, recording));
        assertEquals(EnumSet.of(BACK, GROUP_ADDED, GROUP_REMOVED, GROUP_CHANGED, RECORD_STOP),
                changes(recording, here));
        assertTrue(changes(here, new Rooms(state(7).put("groups", new JSONArray("[7,6]")))).isEmpty());
        var other = state(8);
        other.getJSONArray("clients").getJSONObject(1).put("recording", true);
        assertTrue(changes(new Rooms(state(8)), new Rooms(other)).isEmpty());
    }

    @Test public void assignmentsAndVolumeAreIndependentOfVisualAlerts() {
        Context app = RuntimeEnvironment.getApplication();
        SoundPack pack = new SoundPack(app);
        pack.prefs.edit().putBoolean(SessionEvents.ENABLED, false).apply();
        assertTrue(pack.master());
        assertTrue(pack.enabled(ROOM_IN));
        assertFalse(pack.enabled(SERVER_IN));
        pack.assign(ROOM_IN, POKE);
        pack.enable(POKE, false);
        assertTrue(pack.enabled(ROOM_IN));
        assertSame(POKE, new SoundPack(app).mapped(ROOM_IN));
        assertSame(ROOM_OUT, pack.mapped(ROOM_OUT));
        pack.assign(ROOM_IN, ROOM_IN);
        assertFalse(pack.changed(ROOM_IN));
        assertSame(ROOM_IN, pack.mapped(ROOM_IN));
    }

    @Test public void previewObeysVolumeAndLiveEventsRespectMuteAndOptionalRingerSync() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        SoundPack pack = new SoundPack(app);
        pack.prefs.edit().putInt(SoundPack.VOLUME, 37).apply();
        var audio = app.getSystemService(AudioManager.class);
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        app.getSystemService(NotificationManager.class)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
        var created = new java.util.ArrayList<MediaPlayer>();
        ShadowMediaPlayer.setMediaInfoProvider(source -> new ShadowMediaPlayer.MediaInfo(1200, 0));
        ShadowMediaPlayer.setCreateListener((mp, shadow) -> created.add(mp));
        if (pack.asset(CONNECTED) == null) {
            // Public builds have no desktop files. Use a mocked private recording in that case.
            assertTrue(pack.clip(CONNECTED).createNewFile());
            pack.prefs.edit().putString("cue.file.CONNECTED", "custom").apply();
        }
        EventPlayer player = new EventPlayer(app, pack);
        pack.enable(CONNECTED, false);
        player.play(CONNECTED);
        assertTrue(created.isEmpty());
        player.preview(CONNECTED);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, created.size());
        assertTrue(created.get(0).isPlaying());
        assertEquals(.37f, shadowOf(created.get(0)).getLeftVolume(), .001f);
        player.stop();
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(created.get(0)).getState());
        pack.enable(CONNECTED, true);
        pack.prefs.edit().putBoolean(SoundPack.IN_SILENT_MODE, false).apply();
        audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        player.play(CONNECTED);
        assertEquals(1, created.size());
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        player.play(CONNECTED);
        player.play(CONNECTED);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, created.size());
        assertTrue(created.get(1).isPlaying());
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2));
        assertEquals(ShadowMediaPlayer.State.END, shadowOf(created.get(1)).getState());
        pack.prefs.edit().putBoolean(SessionEvents.SOUND, false).apply();
        player.play(CONNECTED);
        assertEquals(2, created.size());
    }

    @Implements(MediaMetadataRetriever.class)
    public static class ClipMetadata extends org.robolectric.shadows.ShadowMediaMetadataRetriever {
        static int lengthMs;

        @Override @Implementation protected void setDataSource(String path) {
            addMetadata(path, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes");
            addMetadata(path, MediaMetadataRetriever.METADATA_KEY_DURATION, Integer.toString(lengthMs));
            super.setDataSource(path);
        }
    }

    @Test @Config(shadows = ClipMetadata.class)
    public void importedAudioSurvivesRejectedReplacementAndIsDeletedOnReset() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var pack = new SoundPack(app);
        var resolver = shadowOf(app.getContentResolver());
        var uri = android.net.Uri.parse("content://test/selected");
        byte[] bytes = {1, 2, 3};
        resolver.registerInputStream(uri, new ByteArrayInputStream(bytes));
        ClipMetadata.lengthMs = 10000;
        pack.importClip(POKE, uri);
        assertTrue(new SoundPack(app).custom(POKE));
        assertFalse(pack.custom(MOVED));
        resolver.registerInputStream(uri, new ByteArrayInputStream(new byte[]{4, 5}));
        ClipMetadata.lengthMs = 10001;
        assertThrows(IOException.class, () -> pack.importClip(POKE, uri));
        assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(pack.clip(POKE).toPath()));
        pack.assign(POKE, POKE);
        assertFalse(pack.changed(POKE));
        assertFalse(pack.clip(POKE).exists());
    }

    @Test public void boundsCheckFilesBeforeReplacingAnyAssignment() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        File file = File.createTempFile("cue", ".tmp", app.getCacheDir());
        try {
            SoundPack.copy(new ByteArrayInputStream(new byte[2400]), file);
            assertEquals(2400, file.length());
            assertThrows(IOException.class, () -> SoundPack.copy(new ByteArrayInputStream(new byte[0]), file));
            assertThrows(IOException.class, () -> SoundPack.copy(new ByteArrayInputStream(new byte[5*1024*1024+1]), file));
            var pack = new SoundPack(app);
            pack.assign(SENT, POKE);
            assertThrows(IOException.class, () -> pack.importClip(SENT, android.net.Uri.fromFile(file)));
            assertSame(POKE, pack.mapped(SENT));
        } finally { file.delete(); }
    }
}
