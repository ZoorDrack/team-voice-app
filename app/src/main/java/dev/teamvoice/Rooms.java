package dev.teamvoice;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Rooms {
    static final class Channel {
        final long id, parent, order, icon;
        final String name, codec, banner, guid;
        final boolean locked;
        final List<Peer> peers = new ArrayList<>();

        Channel(long id, long parent, long order, String name, String codec, boolean locked) {
            this(id, parent, order, name, codec, locked, "", "", 0);
        }

        Channel(long id, long parent, long order, String name, String codec, boolean locked,
                String banner, String guid, long icon) {
            this.icon = icon;
            this.banner = banner;
            this.guid = guid;
            this.id = id;
            this.parent = parent;
            this.order = order;
            this.name = name;
            this.codec = codec;
            this.locked = locked;
        }

        boolean supported() { return "OpusVoice".equals(codec) || "OpusMusic".equals(codec); }
    }

    static final class Peer {
        final int id;
        final long db, channel;
        final String name, avatar, awayText, uid;
        final boolean muted, deaf, away, recording;
        final Map<Long,String> icons = new LinkedHashMap<>();
        final List<String> badges = new ArrayList<>();

        Peer(JSONObject p) throws JSONException {
            id = p.getInt("id");
            db = p.getLong("db");
            uid = p.optString("uid", "");
            channel = p.getLong("channel");
            name = p.getString("name");
            muted = p.getBoolean("muted");
            deaf = p.getBoolean("deaf");
            away = p.getBoolean("away");
            recording = p.optBoolean("recording");
            awayText = p.optString("awayText");
            avatar = p.optString("avatar");
            JSONArray list = p.optJSONArray("icons");
            if (list != null) for (int i = 0; i < list.length(); i++) {
                var entry = list.getJSONObject(i);
                long icon = entry.optLong("id");
                if (icon > 0) icons.put(icon, entry.optString("name"));
            }
            var matches = BadgeCatalog.UUID.matcher(p.optString("badges"));
            while (matches.find() && badges.size() < 3) {
                String uuid = matches.group().toLowerCase(java.util.Locale.ROOT);
                if (!badges.contains(uuid)) badges.add(uuid);
            }
        }
    }

    final String server, uid, banner;
    final int me;
    final long room, channelGroup;
    final Set<Long> groups = new HashSet<>();
    final boolean canTalk;
    final Map<Long, Channel> channels = new LinkedHashMap<>();
    final Map<Integer, Peer> peers = new HashMap<>();
    final List<Row> rows;

    Rooms(JSONObject json) throws JSONException {
        server = json.getString("name");
        uid = json.optString("uid");
        banner = json.optString("banner");
        me = json.getInt("me");
        room = json.getLong("room");
        canTalk = json.getBoolean("canTalk");
        channelGroup = json.optLong("channelGroup");
        var assigned = json.optJSONArray("groups");
        if (assigned != null) for (int i = 0; i < assigned.length(); i++) groups.add(assigned.getLong(i));
        JSONArray list = json.getJSONArray("channels");
        for (int i = 0; i < list.length(); i++) {
            JSONObject c = list.getJSONObject(i);
            long id = c.getLong("id");
            channels.put(id, new Channel(id, c.getLong("parent"), c.getLong("order"),
                    c.getString("name"), c.getString("codec"), c.getBoolean("locked"),
                    c.optString("banner"), c.optString("guid"), c.optLong("icon")));
        }
        JSONArray users = json.getJSONArray("clients");
        for (int i = 0; i < users.length(); i++) {
            Peer peer = new Peer(users.getJSONObject(i));
            peers.put(peer.id, peer);
            Channel channel = channels.get(peer.channel);
            if (channel != null) channel.peers.add(peer);
        }
        for (Channel channel : channels.values()) {
            channel.peers.sort(Comparator.comparing(p -> p.name, String.CASE_INSENSITIVE_ORDER));
        }
        rows = ordered(channels);
    }

    static final class Row {
        final Channel channel;
        final int depth;
        Row(Channel c, int depth) { this.channel = c; this.depth = depth; }
    }

    String path(Channel c) {
        String name = c.name;
        Set<Long> seen = new HashSet<>();
        seen.add(c.id);
        while ((c = channels.get(c.parent)) != null && seen.add(c.id) && seen.size() <= 32) {
            name = c.name + "/" + name;
        }
        return name;
    }

    boolean inChannel(String target) {
        Channel c = channels.get(room);
        return ("/" + room).equals(target) || (c != null && (path(c).equalsIgnoreCase(target)
                || ("/" + path(c)).equalsIgnoreCase(target)));
    }

    String scope(Channel c) {
        return "channel:" + uid + ":" + (c.guid.isEmpty() ? "id:" + c.id : "guid:" + c.guid);
    }

    // TeamSpeak's channel_order points to the preceding sibling, not a numeric rank.
    static List<Row> ordered(Map<Long, Channel> all) {
        Map<Long, List<Channel>> children = new HashMap<>();
        for (Channel c : all.values()) {
            long parent = all.containsKey(c.parent) ? c.parent : 0;
            children.computeIfAbsent(parent, k -> new ArrayList<>()).add(c);
        }
        for (List<Channel> group : children.values()) {
            group.sort(Comparator.comparingLong(c -> c.id));
            Map<Long, Channel> after = new HashMap<>();
            for (Channel c : group) after.putIfAbsent(c.order, c);
            List<Channel> chain = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            Channel current = after.get(0L);
            for (Channel fallback : group) {
                while (current != null && seen.add(current.id)) {
                    chain.add(current);
                    current = after.get(current.id);
                }
                if (!seen.contains(fallback.id)) {
                    chain.add(fallback);
                    seen.add(fallback.id);
                    current = after.get(fallback.id);
                }
            }
            group.clear();
            group.addAll(chain);
        }
        ArrayDeque<Row> pending = new ArrayDeque<>();
        List<Row> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        pending.push(new Row(null, -1));
        while (!pending.isEmpty()) {
            Row row = pending.pop();
            if (row.channel != null) {
                if (!seen.add(row.channel.id)) continue;
                result.add(row);
            }
            List<Channel> sub = children.get(row.channel == null ? 0L : row.channel.id);
            if (sub != null) {
                for (int i = sub.size() - 1; i >= 0; i--) pending.push(new Row(sub.get(i), row.depth + 1));
            }
        }
        // Keep partial snapshots and malformed parent cycles visible.
        for (Channel c : all.values()) if (!seen.contains(c.id)) result.add(new Row(c, 0));
        return result;
    }
}
