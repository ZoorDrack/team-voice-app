package dev.teamvoice;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Host-side JNI check. Only the initial datagram goes to a loopback socket. */
public class BridgeSmoke {
    public static void main(String[] args) throws Exception {
        String profile = Bridge.identity("");
        Matcher key = Pattern.compile("\"key\":\"([^\"]+)\"").matcher(profile);
        if (!key.find() || !profile.equals(Bridge.identity(key.group(1)))) {
            throw new AssertionError("Identity reload");
        }
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(8000);
            String config = """
                {"host":"127.0.0.1","port":%d,"identity":"%s","name":"Проверка",
                 "password":"","muted":false,"deaf":false}
                """.formatted(server.getLocalPort(), key.group(1));
            long handle = Bridge.open(config);
            if (handle == 0 || Bridge.open(config) != 0) throw new AssertionError("Duplicate open");
            try {
                DatagramPacket packet = new DatagramPacket(new byte[1500], 1500);
                server.receive(packet);
                if (packet.getLength() < 12) throw new AssertionError("No TeamSpeak handshake");
                if (Bridge.poll(handle).contains("closed")) throw new AssertionError("Early close");
                if (Bridge.avatar(handle, "missing") != null) throw new AssertionError("Unexpected avatar");
                if (!Bridge.play(handle, new short[1920])) throw new AssertionError("Playback");
                Bridge.capture(handle, new short[960], -1, 0);
                if (Bridge.command(handle, "{}")) throw new AssertionError("Invalid command");
                if (!Bridge.command(handle, "{\"action\":\"mute\",\"mic\":true,\"sound\":false}")) {
                    throw new AssertionError("Mute");
                }
            } finally {
                Bridge.close(handle);
            }
            long next = Bridge.open(config);
            if (next == 0 || handle == next || Bridge.poll(handle) != null) {
                throw new AssertionError("Stale callback");
            }
            Bridge.close(next);
        }
        System.out.println("JNI and local UDP handshake initiation OK");
    }
}
