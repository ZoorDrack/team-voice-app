package dev.teamvoice;

import org.junit.Test;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.teamvoice.VoiceGate.*;
import static org.junit.Assert.*;

public class VoiceTest {
    @Test public void addressFormats() {
        assertEquals(9987, Endpoint.parse("example.org").port);
        assertEquals(12000, Endpoint.parse("10.0.0.1:12000").port);
        assertEquals("2001:db8::41", Endpoint.parse("[2001:db8::41]:9987").host);
        assertEquals("::1", Endpoint.parse("::1").host);
        for (String bad : new String[]{"", ":80", "abc:0", "abc:65536", "https://test", "a b", "a/b"}) {
            assertThrows(IllegalArgumentException.class, () -> Endpoint.parse(bad));
        }
    }

    @Test public void whisperNeverFallsBackToBroadcast() {
        VoiceGate gate = new VoiceGate();
        short[] pcm = new short[960];
        Arrays.fill(pcm, (short) 20000);
        for (int mode : new int[]{PTT, OPEN, VOICE}) {
            assertFalse(gate.accept(pcm, 1, mode, -40, true, true, false));
            assertTrue(gate.accept(pcm, 1, mode, -40, true, true, true));
            assertFalse(gate.accept(pcm, 1, mode, -40, false, true, true));
            assertFalse(gate.accept(pcm, 1, mode, -40, false, false, true));
        }
    }

    @Test public void activationHasTailAndClipsSafely() {
        VoiceGate gate = new VoiceGate();
        short[] pcm = new short[960];
        assertFalse(gate.accept(pcm, 1, VOICE, -40, true, false, false));
        Arrays.fill(pcm, (short) -30000);
        pcm[0] = 30000;
        assertTrue(gate.accept(pcm, 2, VOICE, -40, true, false, false));
        assertEquals(Short.MAX_VALUE, pcm[0]);
        assertEquals(Short.MIN_VALUE, pcm[1]);
        Arrays.fill(pcm, (short) 0);
        assertTrue(gate.accept(pcm, 1, VOICE, -40, true, false, false));
        for (int i = 0; i < 15; i++) gate.accept(pcm, 1, VOICE, -40, true, false, false);
        assertFalse(gate.accept(pcm, 1, VOICE, -40, true, false, false));
        assertFalse(gate.accept(pcm, 1, PTT, -40, true, false, false));
        assertTrue(gate.accept(pcm, 1, PTT, -40, true, false, true));
        assertTrue(gate.accept(pcm, 1, OPEN, -40, true, false, false));
    }

    @Test public void roomsFollowSiblingLinksAndNestClients() {
        Map<Long, Rooms.Channel> channels = new LinkedHashMap<>();
        channels.put(5L, new Rooms.Channel(5, 0, 40, "last", "OpusVoice", false));
        channels.put(3L, new Rooms.Channel(3, 40, 0, "sub", "OpusVoice", true));
        channels.put(40L, new Rooms.Channel(40, 0, 0, "first", "OpusVoice", false));
        List<Rooms.Row> rows = Rooms.ordered(channels);
        assertEquals(40, rows.get(0).channel.id);
        assertEquals(3, rows.get(1).channel.id);
        assertEquals(1, rows.get(1).depth);
        assertEquals(5, rows.get(2).channel.id);
    }

    @Test public void malformedOrderLinksCannotLoopOrHideRooms() {
        Map<Long, Rooms.Channel> channels = new LinkedHashMap<>();
        channels.put(2L, new Rooms.Channel(2, 0, 3, "", "", false));
        channels.put(3L, new Rooms.Channel(3, 0, 2, "", "", false));
        channels.put(4L, new Rooms.Channel(4, 4, 0, "", "", false));
        assertEquals(3, Rooms.ordered(channels).size());
    }
}
