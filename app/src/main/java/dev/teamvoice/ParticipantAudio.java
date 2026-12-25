package dev.teamvoice;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.HashMap;

/** Local preferences follow the participant's identity across reconnects and nickname changes. */
final class ParticipantAudio {
    private final SharedPreferences prefs;

    ParticipantAudio(Context context) {
        prefs = context.getSharedPreferences("participantAudio", Context.MODE_PRIVATE);
    }

    static String key(Rooms state, Rooms.Peer peer) {
        String uid = peer.uid;
        if (uid.isEmpty() || uid.equals("null")) uid = "db-" + peer.db;
        return state.uid + ":" + uid;
    }

    int percent(String key) { return prefs.getInt("volume:" + key, 100); }
    boolean muted(String key) { return prefs.getBoolean("muted:" + key, false); }
    int effective(String key) { return muted(key) ? 0 : percent(key); }

    void save(String key, int percent, boolean muted) {
        var edit = prefs.edit();
        if (percent == 100) edit.remove("volume:" + key);
        else edit.putInt("volume:" + key, Math.max(0, Math.min(200, percent)));
        if (muted) edit.putBoolean("muted:" + key, true);
        else edit.remove("muted:" + key);
        edit.apply();
    }

    JSONObject levels() {
        var entries = new HashMap<String, Integer>();
        for (String item : prefs.getAll().keySet()) {
            String key = item.substring(item.indexOf(':') + 1);
            entries.put(key, effective(key));
        }
        return new JSONObject(entries);
    }
}
