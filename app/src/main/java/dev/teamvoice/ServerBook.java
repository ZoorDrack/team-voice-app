package dev.teamvoice;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One bookmark per canonical endpoint. Secrets always live in PasswordStore. */
final class ServerBook {
    static final class Profile {
        String title = "", address = "", nick = "", channel = "", server = "", uid = "", bannerId = "";
        boolean auto, muted, prompt, promptRoom;

        String key() { return Endpoint.parse(address).scope(); }
        String label() { return !title.isEmpty() ? title : server.isEmpty() ? address : server; }
        String roomKey() { return roomKey(key(), channel); }
        static String roomKey(String key, String channel) {
            return key.isEmpty() || channel.isEmpty() ? "" : "start:" + key + "/" + channel;
        }

        Profile() {}
        Profile(JSONObject data) {
            title = data.optString("title");
            address = data.optString("address");
            nick = data.optString("nick");
            channel = data.optString("channel");
            server = data.optString("server");
            uid = data.optString("uid");
            bannerId = data.optString("bannerId");
            auto = data.optBoolean("auto");
            muted = data.optBoolean("muted");
            prompt = data.optBoolean("prompt");
            promptRoom = data.optBoolean("promptRoom");
        }

        JSONObject json() {
            try {
                return new JSONObject().put("title",title).put("address",address).put("nick",nick)
                        .put("channel",channel).put("server",server).put("uid",uid).put("bannerId",bannerId).put("auto",auto)
                        .put("muted",muted).put("prompt",prompt).put("promptRoom",promptRoom);
            } catch (JSONException impossible) { throw new AssertionError(impossible); }
        }
    }

    private final SharedPreferences prefs;
    ServerBook(SharedPreferences prefs) {
        this.prefs = prefs;
        if (!prefs.contains("servers")) {
            Profile old = new Profile();
            old.address = prefs.getString("address", "");
            old.nick = prefs.getString("name", "");
            try {
                old.key();
                save(null, old);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    List<Profile> all() {
        List<Profile> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString("servers", "[]"));
            for (int i = 0; i < array.length(); i++) {
                Profile profile = new Profile(array.getJSONObject(i));
                profile.key();
                result.add(profile);
            }
        } catch (JSONException | IllegalArgumentException ignored) {}
        return result;
    }

    Profile find(String key) {
        for (Profile p : all()) if (p.key().equals(key)) return p;
        return null;
    }

    void save(Profile before, Profile after) {
        String oldKey = before == null ? "" : before.key();
        boolean inserted = false;
        JSONArray array = new JSONArray();
        for (Profile p : all()) {
            if (p.key().equals(oldKey)) {
                if (after != null) array.put(after.json());
                inserted = true;
            } else {
                if (after != null && p.key().equals(after.key())) throw new IllegalArgumentException();
                if (after != null && after.auto) p.auto = false;
                array.put(p.json());
            }
        }
        if (!inserted && after != null) array.put(after.json());
        var edit = prefs.edit().putString("servers", array.toString()).remove("address").remove("name");
        if (before != null && (after == null || !oldKey.equals(after.key()))) edit.remove("rooms:" + oldKey);
        edit.apply();
    }

    void remember(Profile profile, Rooms rooms) {
        Profile p = find(profile.key());
        if (p == null) return;
        // Keep the cache reference only. A banner URL can contain a private access token.
        String bannerId = Artwork.isHttps(rooms.banner) ? ImageCache.id(rooms.banner) : "";
        if (!rooms.uid.equals(p.uid) || !rooms.server.equals(p.server) || !bannerId.equals(p.bannerId)) {
            p.uid = rooms.uid;
            p.server = rooms.server;
            p.bannerId = bannerId;
            save(p, p);
        }
        JSONArray paths = new JSONArray();
        for (Rooms.Row row : rooms.rows) paths.put(rooms.path(row.channel));
        String key = "rooms:" + p.key();
        String value = paths.toString();
        if (!value.equals(prefs.getString(key, ""))) prefs.edit().putString(key, value).apply();
    }

    String[] paths(String endpoint) {
        try {
            JSONArray paths = new JSONArray(prefs.getString("rooms:" + endpoint, "[]"));
            String[] result = new String[paths.length()];
            for (int i = 0; i < result.length; i++) result[i] = paths.optString(i);
            return result;
        } catch (JSONException e) { return new String[0]; }
    }
}
