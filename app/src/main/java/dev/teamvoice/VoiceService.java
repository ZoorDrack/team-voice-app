package dev.teamvoice;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VoiceService extends Service {
    interface Listener {
        void refresh();
        void meter();
        void notice(String text);
        boolean reading(long channel);
    }

    final class Local extends Binder {
        VoiceService service() { return VoiceService.this; }
    }

    private static final String CALLS = "voice.calls";
    private static final String LEAVE = "dev.teamvoice.LEAVE";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService storage = Executors.newSingleThreadExecutor();
    private final ArrayDeque<String> missed = new ArrayDeque<>();
    private IdentityStore identities;
    private JSONObject identity;
    private PasswordStore passwords;
    private PasswordStore.Entry pendingServer, pendingRoom, pendingStart;
    private ServerBook book;
    private ServerBook.Profile profile;
    private PowerManager.WakeLock wake;
    private long handle;
    String sessionId = java.util.UUID.randomUUID().toString();
    private boolean held;
    private Listener listener;
    private CallAlerts alerts;
    private EventPlayer sounds;
    private String notificationText = "";
    private final Runnable renewWake = new Runnable() {
        @Override public void run() {
            if (!active()) return;
            wake.acquire(15 * 60_000L);
            main.postDelayed(this, 10 * 60_000L);
        }
    };
    private final Runnable timeout = () -> disconnect("Истекло время ожидания сервера");

    String status = "";
    String identityLabel = "Подготовка идентификатора…";
    boolean identityBusy = true;
    boolean muted, deaf;
    SoundSettings sound;
    Rooms rooms;
    Rooms.Peer whisper;
    AudioEngine audio;
    final ChatLog chats = new ChatLog();
    private final HistorySync sync = new HistorySync(chats);
    private ChatStore chatStore;
    private BlockList blocks;
    private boolean historyError;
    final ConnectionStatus network = new ConnectionStatus();
    final Set<Integer> speakers = new HashSet<>();

    @Override public void onCreate() {
        super.onCreate();
        sound = new SoundSettings(getSharedPreferences("voice", MODE_PRIVATE));
        alerts = new CallAlerts(this);
        sounds = new EventPlayer(this, new SoundPack(this));
        identities = new IdentityStore(this);
        passwords = new PasswordStore(this);
        chatStore = new ChatStore(this);
        blocks = new BlockList(this);
        book = new ServerBook(getSharedPreferences("voice", MODE_PRIVATE));
        loadIdentity(null, null);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CALLS,
                "Голосовая связь", NotificationManager.IMPORTANCE_LOW));
        wake = getSystemService(PowerManager.class).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "TeamVoice:voice");
        wake.setReferenceCounted(false);
    }

    void loadIdentity(android.net.Uri uri, String pasted) {
        boolean importing = uri != null || pasted != null;
        if (active() || importing && identityBusy) return;
        identityBusy = true;
        storage.execute(() -> {
            try {
                JSONObject value;
                if (!importing) value = identities.load();
                else if (pasted != null) value = identities.readExport(new java.io.ByteArrayInputStream(
                        pasted.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                else try (InputStream in = getContentResolver().openInputStream(uri)) {
                    value = identities.readExport(in);
                }
                main.post(() -> {
                    setIdentity(value);
                    identityBusy = false;
                    if (importing) notice("Идентификатор импортирован");
                    refresh();
                });
            } catch (Exception e) {
                main.post(() -> {
                    identityBusy = false;
                    if (identity == null) identityLabel = "Идентификатор недоступен";
                    notice(!importing ? "Ошибка хранилища Android" : "Не удалось прочитать экспорт TeamSpeak");
                    refresh();
                });
            }
        });
    }

    private void setIdentity(JSONObject value) {
        identity = value;
        identityLabel = "Уровень " + value.optInt("level") + "  ·  " + value.optString("uid");
    }

    @Override public IBinder onBind(Intent intent) { return new Local(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && LEAVE.equals(intent.getAction())) disconnect("");
        if (!active()) stopSelf(startId);
        return START_NOT_STICKY;
    }

    void listen(Listener target) {
        listener = target;
        if (target == null) {
            network.dismiss();
            hold(false);
        } else {
            refresh();
            while (!missed.isEmpty()) target.notice(missed.removeFirst());
        }
    }

    boolean active() { return handle != 0; }
    boolean ready() { return !identityBusy && identity != null; }

    void connect(Login login) {
        if (active() || !ready() || !Legal.accepted(this) || !login.matches()) return;
        sessionId = java.util.UUID.randomUUID().toString();
        alerts.clear();
        sounds.stop();
        profile = login.profile;
        historyError = false;
        Endpoint endpoint = Endpoint.parse(profile.address);
        pendingServer = login.server.remember ? login.server : null;
        pendingStart = login.channel.remember ? login.channel : null;
        muted = profile.muted;
        deaf = false;
        held = false;
        status = "Подключение…";
        try {
            Intent keepAlive = new Intent(this, VoiceService.class);
            startForegroundService(keepAlive);
            startForeground(1, notification(status));
            handle = Bridge.open(json("host", endpoint.host, "port", endpoint.port, "name", profile.nick,
                    "channel", profile.channel, "channel_password", login.channel.password,
                    "password", login.server.password, "pin", login.pin(), "identity", identity.optString("key"),
                    "muted", muted, "deaf", deaf, "levels", new ParticipantAudio(this).levels(),
                    "blocks", blocks.audio()).toString());
            if (!active()) throw new IllegalStateException();
            renewWake.run();
            main.postDelayed(timeout, 35000);
            main.post(poll);
            refresh();
        } catch (RuntimeException e) {
            disconnect("Не удалось запустить голосовую службу. Проверьте разрешения.");
        }
    }

    private Notification notification(String text) {
        notificationText = text;
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 1, new Intent(this, MainActivity.class), flags);
        PendingIntent leave = PendingIntent.getService(this, 2,
                new Intent(this, VoiceService.class).setAction(LEAVE), flags);
        return new Notification.Builder(this, CALLS).setSmallIcon(R.drawable.wave)
                .setContentTitle("TeamVoice").setContentText(text).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "Отключиться", leave).build()).build();
    }

    private void refresh() {
        if (active()) {
            String text = rooms == null ? status : rooms.server + " · " +
                    (muted || deaf ? "Микрофон выключен" : whisper != null ? "Шёпот" :
                    sound.mode == VoiceGate.PTT ? "По кнопке" :
                    sound.mode == VoiceGate.VOICE ? "Активация голосом" : "Открытый микрофон");
            if (!notificationText.equals(text)) {
                getSystemService(NotificationManager.class).notify(1, notification(text));
            }
        }
        if (listener != null) listener.refresh();
    }

    private void notice(String text) {
        if (listener != null) listener.notice(text);
        else {
            if (missed.size() >= 12) missed.removeFirst();
            missed.addLast(text);
        }
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!active()) return;
            try {
                JSONArray events = new JSONArray(Bridge.poll(handle));
                for (int i = 0; active() && i < events.length(); i++) event(events.getJSONObject(i));
            } catch (JSONException e) {
                disconnect("Ошибка данных сервера");
            }
            if (active()) {
                sync.tick();
                if (listener != null) listener.meter();
                main.postDelayed(this, 100);
            }
        }
    };

    private void cue(SoundEvent event) {
        if (sounds != null && (!deaf || event.confirmsLocalStatus())) sounds.play(event);
    }

    private void event(JSONObject event) throws JSONException {
        switch (event.getString("type")) {
            case "state":
                main.removeCallbacks(timeout);
                Rooms updated = new Rooms(event);
                if (rooms == null || rooms.room != updated.room) held = false;
                if (profile != null) {
                    book.remember(profile, updated);
                    if (rooms == null && !profile.channel.isEmpty() && !updated.inChannel(profile.channel)) {
                        muted = true;
                        Bridge.command(handle, json("action", "mute", "mic", true, "sound", deaf).toString());
                        notice("Исходный канал недоступен. Микрофон выключен.");
                    }
                }
                if (pendingStart != null) {
                    savePassword(pendingStart, updated.uid);
                    pendingStart = null;
                }
                if (pendingServer != null) {
                    savePassword(pendingServer, updated.uid);
                    pendingServer = null;
                }
                if (pendingRoom != null && (rooms == null || rooms.room != updated.room)) {
                    Rooms.Channel joined = updated.channels.get(updated.room);
                    if (joined != null && pendingRoom.scope.equals(updated.scope(joined))) {
                        savePassword(pendingRoom, updated.uid);
                    }
                    pendingRoom = null;
                }
                if (rooms != null && rooms.room > 0 && rooms.room != updated.room) {
                    alerts.read(rooms.room);
                    sync.cancel(chats.conversation(rooms.room));
                }
                Rooms previous = rooms;
                rooms = updated;
                if (blocks != null && (previous == null || !previous.uid.equals(rooms.uid)))
                    chats.filter(blocks.messageIds(rooms.uid));
                if (profile != null) {
                    bindHistory(ChatLog.SERVER);
                    if (rooms.room > 0) bindHistory(rooms.room);
                }
                if (whisper != null) {
                    Rooms.Peer peer = rooms.peers.get(whisper.id);
                    if (peer == null || peer.db != whisper.db) {
                        cancelWhisper();
                        notice("Собеседник вышел. Микрофон выключен.");
                    } else whisper = peer;
                }
                if (audio == null) {
                    long generation = handle;
                    audio = new AudioEngine(this, handle, error -> main.post(() -> {
                        if (generation == handle) disconnect(error);
                    }));
                    try { audio.start(sound); }
                    catch (RuntimeException e) {
                        disconnect("Аудиоустройство занято или недоступно");
                        return;
                    }
                }
                updateRoute();
                alerts.roster(sessionId, previous, rooms, listener);
                for (var eventSound : SoundEvent.changes(previous, rooms)) cue(eventSound);
                refresh();
                break;
            case "avatar":
                if (rooms != null) {
                    String key = event.getString("key");
                    Artwork.receivedAvatar(getApplicationContext(), rooms.uid, key, Bridge.avatar(handle, key));
                }
                break;
            case "stats":
                if (rooms != null) network.accept(event);
                break;
            case "retry":
                alerts.clear();
                sessionId = java.util.UUID.randomUUID().toString();
                if (rooms != null) Artwork.cancelAvatars(rooms.uid);
                sync.reset();
                chats.clear();
                network.reset();
                pendingRoom = null;
                if (whisper != null) cancelWhisper();
                held = false;
                rooms = null;
                updateRoute();
                status = "Восстановление соединения…";
                alerts.connection(sessionId, "Связь потеряна. Переподключение…", listener);
                sounds.stop();
                cue(SoundEvent.LOST);
                main.postDelayed(timeout, 45000);
                refresh();
                break;
            case "speakers":
                boolean whispering = speakers.stream().anyMatch(id -> id < 0);
                speakers.clear();
                JSONArray ids = event.getJSONArray("ids");
                for (int i = 0; i < ids.length(); i++) {
                    int id = ids.getInt(i);
                    if (!blockedSpeaker(id)) speakers.add(id);
                }
                if (!whispering && speakers.stream().anyMatch(id -> id < 0)) cue(SoundEvent.WHISPER);
                break;
            case "closed":
                disconnect(event.getString("text"));
                break;
            case "level":
                status = "Повышение уровня до " + event.getInt("level") + "…";
                main.removeCallbacks(timeout);
                main.postDelayed(timeout, 180000);
                refresh();
                break;
            case "identity":
                JSONObject value = event.getJSONObject("identity");
                setIdentity(value);
                storage.execute(() -> {
                    try { identities.save(value); }
                    catch (Exception e) { main.post(() -> notice("Не удалось сохранить новый уровень")); }
                });
                break;
            case "chat":
                if (blockedEvent(event, BlockList.MESSAGES)) break;
                long channel = event.getLong("channel");
                String author = event.getString("from");
                String message = event.getString("text");
                chats.receive(channel, author, message, sender(event));
                if (rooms != null && (channel == ChatLog.SERVER || channel == rooms.room))
                    cue(channel == ChatLog.SERVER ? SoundEvent.SERVER_MESSAGE : SoundEvent.ROOM_MESSAGE);
                if (listener == null || !listener.reading(channel))
                    alerts.chat(sessionId, rooms, channel, author, message);
                break;
            case "chatResult":
                chats.result(event.getLong("serial"), event.getString("error"), false);
                if (event.getString("error").isEmpty()) cue(SoundEvent.SENT);
                break;
            case "privateSent":
                cue(SoundEvent.SENT);
                break;
            case "message":
                if (blockedEvent(event, event.getBoolean("poke") ? BlockList.POKES : BlockList.MESSAGES)) break;
                if (!event.getBoolean("poke") && sync.accept(rooms, event.optString("uid"), event.getString("text")))
                    break;
                cue(event.getBoolean("poke") ? SoundEvent.POKE : SoundEvent.PRIVATE_MESSAGE);
                if (event.getBoolean("poke"))
                    alerts.poke(sessionId, event.getString("from"), event.getString("text"));
                notice((event.getBoolean("poke") ? "Вас толкнул " : "") +
                        event.getString("from") + "  ·  " + event.getString("text"));
                break;
            case "notice":
                pendingRoom = null;
                notice(event.getString("text"));
                break;
        }
    }

    private static JSONObject json(Object... items) {
        JSONObject result = new JSONObject();
        try {
            for (int i = 0; i < items.length; i += 2) result.put((String) items[i], items[i + 1]);
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
        return result;
    }

    BlockList blocks(Context context) {
        if (blocks == null) blocks = new BlockList(context);
        return blocks;
    }

    private static String sender(JSONObject event) {
        return event.isNull("uid") ? "" : event.optString("uid");
    }

    private boolean blockedEvent(JSONObject event, int kind) {
        String server = event.optString("server", rooms == null ? "" : rooms.uid);
        return blocks != null && blocks.blocked(server, sender(event), kind);
    }

    private boolean blockedSpeaker(int id) {
        if (blocks == null || rooms == null) return false;
        var peer = rooms.peers.get(Math.abs(id));
        int kind = id < 0 ? BlockList.WHISPER : BlockList.VOICE;
        return peer != null && (blocks.mask(ParticipantAudio.key(rooms, peer)) & kind) != 0;
    }

    boolean changeBlock(BlockList.Entry entry, int mask) {
        int old = blocks.mask(entry.key);
        // The native mixer has its own queue. Commit the UI change only once it accepts the rule.
        if (active() && ((old ^ mask) & BlockList.AUDIO) != 0 &&
                !Bridge.command(handle, json("action", "block", "key", entry.key,
                        "mask", mask & BlockList.AUDIO).toString())) return false;
        blocks.save(entry, mask);
        if (rooms != null) {
            chats.filter(blocks.messageIds(rooms.uid));
            speakers.removeIf(this::blockedSpeaker);
            if (listener != null) listener.refresh();
        }
        return true;
    }

    private void send(JSONObject cmd) {
        if (rooms == null || !Bridge.command(handle, cmd.toString())) notice("Команда не отправлена");
    }

    private void savePassword(PasswordStore.Entry entry, String serverUid) {
        passwords.save(entry, serverUid, () -> notice("Не удалось сохранить пароль"));
    }

    void move(long channel, PasswordStore.Entry entry) {
        if (rooms == null) return;
        Rooms.Channel target = rooms.channels.get(channel);
        if (target == null || (entry != null && !entry.scope.equals(rooms.scope(target)))) return;
        hold(false);
        pendingRoom = entry != null && entry.remember ? entry : null;
        if (!Bridge.command(handle, json("action", "move", "channel", channel,
                "password", entry == null ? "" : entry.password).toString())) {
            pendingRoom = null;
            notice("Команда не отправлена");
        }
    }

    boolean requestAvatar(String name) {
        return active() && rooms != null &&
                Bridge.command(handle, json("action", "avatar", "key", name).toString());
    }

    private void bindHistory(long channel) {
        String scope = ChatStore.scope(profile.key(), identity.optString("uid"), rooms, channel);
        chatStore.bind(chats, channel, scope, () -> {
            if (listener != null && rooms != null) listener.meter();
        }, () -> {
            if (!historyError) notice("Не удалось открыть или сохранить локальную историю чата");
            historyError = true;
        });
    }

    void read(long channel) {
        if (alerts != null) alerts.read(channel);
    }

    void history(ChatLog.Conversation chat) {
        if (active() && rooms != null) sync.start(rooms, chat, (peer, text) -> message(peer, false, text));
    }

    boolean configureHistory(ChatLog.Conversation chat, String bot) {
        if (!active() || rooms == null || chat.scope == null || chat != chats.conversation(chat.channel)
                || (chat.channel != 0 && chat.channel != rooms.room)) return false;
        sync.cancel(chat);
        chatStore.setBot(chat.scope, bot);
        chat.bot = bot;
        history(chat);
        return true;
    }

    boolean chat(long channel, String text) {
        if (rooms == null || !active() || (channel != ChatLog.SERVER && rooms.room != channel)
                || ChatLog.validate(text) != null) return false;
        long serial = chats.outgoing(channel, text);
        if (!Bridge.command(handle, json("action", "chat", "serial", serial, "channel", channel,
                "text", text).toString())) {
            chats.result(serial, "Команда не отправлена", false);
        } else {
            main.postDelayed(() -> chats.result(serial, "Сервер не подтвердил отправку", true), 15000);
        }
        return true;
    }

    void message(Rooms.Peer peer, boolean poke, String text) {
        send(json("action", poke ? "poke" : "text", "id", peer.id, "db", peer.db, "text", text));
    }

    void away(String session, boolean away, String text) {
        if (rooms == null || !sessionId.equals(session)) return;
        hold(false);
        send(json("action", "away", "away", away, "text", away ? text.trim() : ""));
    }

    void uploadAvatar(String session, android.net.Uri uri) {
        if (rooms == null || !sessionId.equals(session)) return;
        notice("Загрузка аватара…");
        storage.execute(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                byte[] jpeg = Artwork.profileImage(input);
                // TeamSpeak's client_flag_avatar is the hex MD5 of the exact uploaded bytes.
                byte[] digest = java.security.MessageDigest.getInstance("MD5").digest(jpeg);
                String hash = String.format(java.util.Locale.ROOT, "%032x", new java.math.BigInteger(1, digest));
                String data = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP);
                main.post(() -> {
                    if (rooms != null && sessionId.equals(session))
                        send(json("action", "setavatar", "hash", hash, "data", data));
                });
            } catch (Exception e) {
                main.post(() -> notice("Не удалось подготовить аватар. Выберите изображение до 20 МБ."));
            }
        });
    }

    boolean adjustLevel(String session, String key, int percent) {
        if (rooms == null || !sessionId.equals(session)) return false;
        if (active() && !Bridge.command(handle, json("action", "level", "key", key, "percent", percent).toString())) {
            notice("Не удалось изменить громкость. Повторите ещё раз.");
            return false;
        }
        return true;
    }

    void applySettings() {
        held = false;
        sound = new SoundSettings(getSharedPreferences("voice", MODE_PRIVATE));
        if (audio != null) audio.configure(sound);
        updateRoute();
        refresh();
    }

    void hold(boolean down) {
        held = down;
        updateRoute();
        if (listener != null) listener.meter();
    }

    void mute(boolean mic, boolean soundOff) {
        held = false;
        boolean changedOutput = deaf != soundOff, changedMic = muted != mic;
        muted = mic;
        deaf = soundOff;
        if (changedOutput) {
            if (sounds != null) sounds.stop();
            cue(deaf ? SoundEvent.DEAF : SoundEvent.HEARING);
        } else if (changedMic) cue(muted ? SoundEvent.MIC_OFF : SoundEvent.MIC_ON);
        updateRoute();
        send(json("action", "mute", "mic", muted, "sound", deaf));
        refresh();
    }

    void whisperTo(Rooms.Peer peer) {
        if (rooms == null || peer.db == 0 || rooms.peers.get(peer.id) == null ||
                rooms.peers.get(peer.id).db != peer.db) {
            notice("Участник недоступен");
            return;
        }
        held = false;
        whisper = peer;
        updateRoute();
        refresh();
    }

    void cancelWhisper() {
        whisper = null;
        // Never resume an open microphone automatically after a private conversation.
        mute(true, deaf);
    }

    private void updateRoute() {
        if (audio == null) return;
        Rooms.Channel channel = rooms == null ? null : rooms.channels.get(rooms.room);
        boolean enabled = !muted && !deaf && rooms != null && rooms.canTalk &&
                (whisper != null || (channel != null && channel.supported()));
        audio.route = new AudioEngine.Route(whisper == null ? 0 : whisper.id,
                whisper != null ? whisper.db : rooms == null ? 0 : rooms.room, enabled, deaf, held);
    }

    void disconnect(String reason) {
        alerts.clear();
        main.removeCallbacks(renewWake);
        main.removeCallbacks(poll);
        main.removeCallbacks(timeout);
        if (audio != null) {
            audio.stop();
            audio = null;
        }
        if (active()) Bridge.close(handle);
        sounds.stop();
        if (rooms != null || !reason.isEmpty()) {
            String message = reason.isEmpty() ? "Отключено от «" + rooms.server + "»" : reason;
            alerts.connection(sessionId, message, listener);
            cue(rooms == null ? SoundEvent.FAILED :
                    reason.isEmpty() ? SoundEvent.DISCONNECTED : SoundEvent.LOST);
        }
        if (rooms != null) Artwork.cancelAvatars(rooms.uid);
        sync.reset();
        chats.clear();
        network.reset();
        profile = null;
        pendingServer = pendingRoom = pendingStart = null;
        handle = 0;
        rooms = null;
        whisper = null;
        speakers.clear();
        status = reason;
        if (wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        refresh();
    }

    @Override public void onDestroy() {
        listener = null;
        if (active()) disconnect("");
        storage.shutdown();
        super.onDestroy();
    }
}
