package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Device-local rules. Names are display labels only. The first two bits also go to the mixer. */
final class BlockList {
    static final int VOICE = 1, WHISPER = 2, MESSAGES = 4, POKES = 8;
    static final int AUDIO = VOICE | WHISPER, ALL = AUDIO | MESSAGES | POKES;
    private final SharedPreferences prefs;

    static final class Entry {
        final String key, server, name;

        Entry(String key, String server, String name) {
            this.key = key;
            this.server = server;
            this.name = name;
        }

        static Entry from(Rooms rooms, Rooms.Peer peer) {
            if (peer.id == rooms.me || rooms.uid.isEmpty() || rooms.uid.equals("null")
                    || (peer.db <= 0 && (peer.uid.isEmpty() || peer.uid.equals("null")))) return null;
            return new Entry(ParticipantAudio.key(rooms, peer), rooms.server, peer.name);
        }
    }

    BlockList(Context context) {
        prefs = context.getSharedPreferences("blockedUsers", Context.MODE_PRIVATE);
    }

    int mask(String key) { return prefs.getInt("mask:" + key, 0); }

    boolean blocked(String server, String uid, int kind) {
        return !uid.isEmpty() && (mask(server + ":" + uid) & kind) != 0;
    }

    void save(Entry entry, int mask) {
        var edit = prefs.edit();
        if (mask == 0) {
            edit.remove("mask:" + entry.key).remove("server:" + entry.key).remove("name:" + entry.key);
        } else {
            edit.putInt("mask:" + entry.key, mask).putString("server:" + entry.key, entry.server)
                    .putString("name:" + entry.key, entry.name);
        }
        edit.apply();
    }

    List<Entry> entries() {
        var list = new ArrayList<Entry>();
        for (String item : prefs.getAll().keySet()) if (item.startsWith("mask:")) {
            String key = item.substring(5);
            list.add(new Entry(key, prefs.getString("server:" + key, ""), prefs.getString("name:" + key, "")));
        }
        list.sort(Comparator.comparing((Entry e) -> e.server, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e -> e.name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    JSONObject audio() {
        var rules = new HashMap<String, Integer>();
        for (Entry entry : entries()) {
            int mask = mask(entry.key) & AUDIO;
            if (mask != 0) rules.put(entry.key, mask);
        }
        return new JSONObject(rules);
    }

    Set<String> messageIds(String server) {
        var ids = new HashSet<String>();
        String prefix = "mask:" + server + ":";
        for (var item : prefs.getAll().entrySet()) {
            if (item.getKey().startsWith(prefix) && ((int) item.getValue() & MESSAGES) != 0)
                ids.add(item.getKey().substring(prefix.length()));
        }
        return ids;
    }
}
