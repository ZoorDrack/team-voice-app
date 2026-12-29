use crate::avatars;
use crate::banners::Banners;
use crate::voice::{Frame, Transmitter};
use base64::prelude::*;
use futures::StreamExt;
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::{
    sync::{mpsc, Notify},
    time,
};
use tsclientlib::{
    audio::AudioHandler, events::Event, prelude::M2BClientMoveExt, ChannelId, ClientId, Connection,
    DisconnectOptions, Identity, MessageTarget, OutCommandExt, StreamItem, TsError, Version,
};
use tsproto_packets::packets::{AudioData, Direction, Flags, OutCommand, PacketType};

#[derive(Deserialize)]
pub struct Login {
    #[serde(default)]
    levels: HashMap<String, u16>,
    #[serde(default)]
    blocks: HashMap<String, u8>,
    host: String,
    port: u16,
    name: String,
    password: String,
    identity: String,
    #[serde(default)]
    pin: String,
    #[serde(default)]
    channel: String,
    #[serde(default)]
    channel_password: String,
    muted: bool,
    deaf: bool,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "lowercase")]
pub enum Command {
    #[cfg(test)]
    #[serde(skip)]
    CreateTestChannel,
    Level {
        key: String,
        percent: u16,
    },
    Block {
        key: String,
        mask: u8,
    },
    Avatar {
        key: String,
    },
    Away {
        away: bool,
        text: String,
    },
    SetAvatar {
        data: String,
        hash: String,
    },
    #[serde(skip)]
    AnnounceAvatar {
        hash: String,
    },
    Move {
        channel: u64,
        password: String,
    },
    Mute {
        mic: bool,
        sound: bool,
    },
    Poke {
        id: u16,
        db: u64,
        text: String,
    },
    Chat {
        serial: u64,
        channel: u64,
        text: String,
    },
    Text {
        id: u16,
        db: u64,
        text: String,
    },
}

pub struct Session {
    pub commands: mpsc::Sender<Command>,
    pub frames: mpsc::Sender<Frame>,
    pub stop: Notify,
    pub audio: Mutex<AudioHandler<u16>>,
    pub events: Mutex<VecDeque<Value>>,
    avatars: Mutex<VecDeque<(String, Vec<u8>)>>,
}

pub fn identity_info(id: &Identity) -> Value {
    json!({"key":format!("{}V{}",id.counter(),id.key().to_ts()),
        "uid":id.key().to_pub().get_uid(),"level":id.level()})
}

fn describe(err: tsclientlib::Error) -> String {
    match err {
        tsclientlib::Error::ConnectTs(TsError::ServerInvalidPassword) => {
            "Неверный пароль сервера".into()
        }
        tsclientlib::Error::ConnectTs(TsError::ClientVersionOutdated) => {
            "Сервер требует более новую версию клиента. Проверьте поддержку TS3.".into()
        }
        tsclientlib::Error::ConnectFailed { ref errors, .. }
            if errors
                .iter()
                .any(|e| matches!(e, tsclientlib::Error::ServerUidMismatch(_))) =>
        {
            "Идентификатор сервера изменился. Сохранённый пароль не отправлен.".into()
        }
        tsclientlib::Error::ConnectFailed { .. } => {
            "Сервер не ответил. Проверьте адрес, UDP-порт и совместимость с клиентами TS3.".into()
        }
        _ => err.to_string(),
    }
}

fn issue(con: &mut Connection, cmd: Command) -> Result<tsclientlib::MessageHandle, String> {
    let book = con.get_state().map_err(describe)?;
    let missing = "Участник уже вышел";
    let packet = match cmd {
        Command::Level { .. } | Command::Block { .. } | Command::Avatar { .. } => unreachable!(),
        Command::SetAvatar { .. } => unreachable!(),
        Command::Away { away, text } => {
            let mut p = OutCommand::new(
                Direction::C2S,
                Flags::empty(),
                PacketType::Command,
                "clientupdate",
            );
            p.write_arg("client_away", &u8::from(away));
            p.write_arg(
                "client_away_message",
                &if away { text.as_str() } else { "" },
            );
            p
        }
        Command::AnnounceAvatar { hash } => {
            let mut p = OutCommand::new(
                Direction::C2S,
                Flags::empty(),
                PacketType::Command,
                "clientupdate",
            );
            p.write_arg("client_flag_avatar", &hash.as_str());
            p
        }
        #[cfg(test)]
        Command::CreateTestChannel => book.server.add_channel(
            tsclientlib::data::ChannelOptions::new("TeamVoice test")
                .password("test-room")
                .channel_type(tsclientlib::ChannelType::Temporary),
        ),
        Command::Move { channel, password } => {
            let mut part = book
                .clients
                .get(&book.own_client)
                .ok_or(missing)?
                .client_move(ChannelId(channel));
            if !password.is_empty() {
                part = part.set_password(&password);
            }
            tsclientlib::messages::c2s::OutClientMoveMessage::new(&mut std::iter::once(part))
        }
        Command::Mute { mic, sound } => {
            let mut packet = OutCommand::new(
                Direction::C2S,
                Flags::empty(),
                PacketType::Command,
                "clientupdate",
            );
            packet.write_arg("client_input_muted", &u8::from(mic));
            packet.write_arg("client_output_muted", &u8::from(sound));
            packet
        }
        Command::Chat { channel, text, .. } => {
            if text.trim().is_empty() || text.len() > 1024 || text.contains('\0') {
                return Err("Проверьте текст сообщения (до 1024 байт)".into());
            }
            // TS sends channel text to the current room, never to an arbitrary ID.
            let target = if channel == 0 {
                MessageTarget::Server
            } else if book
                .clients
                .get(&book.own_client)
                .is_some_and(|c| c.channel.0 == channel)
            {
                MessageTarget::Channel
            } else {
                return Err("Комната изменилась".into());
            };
            book.send_message(target, &text)
        }
        Command::Poke { id, db, ref text } | Command::Text { id, db, ref text } => {
            let peer = book
                .clients
                .get(&ClientId(id))
                .filter(|p| p.database_id.0 == db)
                .ok_or(missing)?;
            if matches!(cmd, Command::Poke { .. }) {
                peer.poke(text)
            } else {
                peer.send_textmessage(text)
            }
        }
    };
    packet.send_with_result(con).map_err(describe)
}

#[derive(Clone, Copy)]
struct Mix {
    volume: f32,
    blocked: u8,
}

impl Mix {
    // See BlockList.VOICE and BlockList.WHISPER. Text is filtered in VoiceService.
    fn blocks(self, whisper: bool) -> bool {
        self.blocked & (if whisper { 2 } else { 1 }) != 0
    }
}

fn peer_uid(client: &tsclientlib::data::Client) -> String {
    client
        .uid
        .as_deref()
        .map(ToString::to_string)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| format!("db-{}", client.database_id.0))
}

// A client number lasts only until disconnect. Rebind the mix to the actual
// server and identity when the roster changes, including after a reconnect.
fn local_mix(
    con: &Connection,
    levels: &HashMap<String, u16>,
    blocks: &HashMap<String, u8>,
) -> HashMap<u16, Mix> {
    let mut gains = HashMap::new();
    if levels.is_empty() && blocks.is_empty() {
        return gains;
    }
    if let (Ok(book), Ok(server)) = (con.get_state(), con.get_server_key()) {
        let prefix = server.get_uid();
        for client in book.clients.values() {
            let key = format!("{prefix}:{}", peer_uid(client));
            let percent = levels.get(&key).copied().unwrap_or(100);
            let blocked = blocks.get(&key).copied().unwrap_or(0);
            if percent != 100 || blocked != 0 {
                gains.insert(
                    client.id.0,
                    Mix {
                        volume: f32::from(percent.min(200)) / 100.,
                        blocked,
                    },
                );
            }
        }
    }
    gains
}

fn icons(book: &tsclientlib::data::Connection, client: &tsclientlib::data::Client) -> Vec<Value> {
    let mut icons = Vec::new();
    let mut seen = std::collections::HashSet::new();
    let mut add = |id: u32, name: &str| {
        if id != 0 && seen.insert(id) {
            icons.push(json!({"id": id, "name": name}));
        }
    };
    add(client.icon.0, "Значок участника");
    let mut groups: Vec<_> = client
        .server_groups
        .iter()
        .filter_map(|id| book.server_groups.get(id))
        .collect();
    groups.sort_by_key(|g| (g.sort_id, g.id.0));
    for g in groups {
        add(g.icon.0, &g.name);
    }
    if let Some(g) = book.channel_groups.get(&client.channel_group) {
        add(g.icon.0, &g.name);
    }
    icons
}

fn snapshot(con: &Connection, banners: &Banners) -> Option<Value> {
    let book = con.get_state().ok()?;
    let own = book.clients.get(&book.own_client)?;
    let channels: Vec<_> = book
        .channels
        .values()
        .map(|c| {
            json!({
                "id":c.id.0, "parent":c.parent.0, "order":c.order.0, "name":c.name,
                "banner": banners.urls.get(&c.id.0).map(String::as_str).unwrap_or_default(),
                "guid":c.guid.as_deref().unwrap_or_default(), "icon":c.icon.map(|i| i.0).unwrap_or_default(),
                "locked":c.has_password.unwrap_or(false), "codec": format!("{:?}",c.codec)
            })
        })
        .collect();
    let mut groups: Vec<_> = own.server_groups.iter().map(|g| g.0).collect();
    groups.sort_unstable();
    let clients: Vec<_> = book.clients.values().map(|c| json!({
        "id":c.id.0, "channel":c.channel.0, "name":c.name, "db":c.database_id.0,
        "uid":c.uid.as_deref().map(ToString::to_string),
        "recording":c.is_recording, "muted":c.input_muted || !c.input_hardware_enabled,
        "deaf":c.output_muted || !c.output_hardware_enabled, "away": c.away_message.is_some(), "awayText":c.away_message.as_deref().unwrap_or_default(),
        "avatar":avatars::key(c).unwrap_or_default(), "icons":icons(book,c), "badges":c.badges
    })).collect();
    Some(json!({"type":"state","name":book.server.name,
        "uid":con.get_server_key().ok()?.get_uid(), "banner":book.server.hostbanner_gfx_url, "me":own.id.0, "room":own.channel.0,
        "groups": groups, "channelGroup":own.channel_group.0,
        "canTalk": con.can_send_audio(), "channels":channels, "clients":clients}))
}

impl Session {
    pub fn start(login: Login) -> Arc<Self> {
        let (commands, rx) = mpsc::channel(32);
        let (frames, pcm) = mpsc::channel(4);
        let session = Arc::new(Self {
            commands,
            frames,
            stop: Notify::new(),
            audio: Mutex::new(AudioHandler::new()),
            events: Mutex::new(VecDeque::new()),
            avatars: Mutex::new(VecDeque::new()),
        });
        let worker = session.clone();
        std::thread::spawn(move || {
            let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                let runtime = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                    .map_err(|e| e.to_string())?;
                runtime.block_on(worker.run(login, rx, pcm))
            }));
            let reason = match result {
                Ok(Ok(())) => "Соединение закрыто".to_string(),
                Ok(Err(e)) => e,
                Err(_) => "Ошибка обработки данных TeamSpeak".to_string(),
            };
            worker.emit(json!({"type":"closed","text":reason}));
        });
        session
    }

    pub fn take_avatar(&self, name: &str) -> Option<Vec<u8>> {
        let mut ready = self.avatars.lock().ok()?;
        let i = ready.iter().position(|(key, _)| key == name)?;
        Some(ready.remove(i)?.1)
    }

    fn command_result(&self, serial: Option<u64>, error: Option<String>) {
        if let Some(serial) = serial {
            self.emit(
                json!({"type":"chatResult", "serial":serial, "error":error.unwrap_or_default()}),
            );
        } else if let Some(text) = error {
            self.emit(json!({"type":"notice","text":text}));
        }
    }

    fn emit(&self, value: Value) {
        let mut queue = self.events.lock().unwrap();
        if queue.len() >= 64 {
            queue.pop_front();
        }
        queue.push_back(value);
    }

    async fn run(
        &self,
        login: Login,
        mut commands: mpsc::Receiver<Command>,
        mut frames: mpsc::Receiver<Frame>,
    ) -> Result<(), String> {
        let identity =
            Identity::new_from_ts_str(&login.identity).map_err(|_| "Ошибка идентификатора")?;
        // Use Android's DNS resolver, including the current VPN and private DNS settings.
        let mut addresses = tokio::select! {
            _ = self.stop.notified() => return Ok(()),
            result = tokio::net::lookup_host((login.host.as_str(), login.port)) =>
                result.map_err(|_| "Не удалось найти сервер по этому адресу")?,
        };
        let address = addresses.next().ok_or("Не удалось определить IP сервера")?;
        let mut options = Connection::build(address)
            .identity(identity)
            .name(login.name)
            .version(Version::Android_3_X_X)
            .input_muted(login.muted)
            .output_muted(login.deaf);
        if !login.pin.is_empty() {
            let bytes = BASE64_STANDARD
                .decode(&login.pin)
                .map_err(|_| "Ошибка сохранённого адреса")?;
            options = options.server(tsclientlib::UidBuf(bytes));
        }
        if !login.password.is_empty() {
            options = options.password(login.password);
        }
        if !login.channel.is_empty() {
            options = options.channel(login.channel);
            if !login.channel_password.is_empty() {
                options = options.channel_password(login.channel_password);
            }
        }
        let mut con = options.connect().map_err(describe)?;
        let mut levels = login.levels;
        let mut blocks = login.blocks;
        let mut gains = HashMap::new();
        let rebind =
            |levels: &HashMap<String, u16>, blocks: &HashMap<String, u8>, con: &Connection| {
                let gains = local_mix(con, levels, blocks);
                self.audio
                    .lock()
                    .unwrap()
                    .get_mut_queues()
                    .retain(|id, queue| {
                        let mix = gains.get(id);
                        queue.volume = mix.map_or(1., |m| m.volume);
                        !mix.is_some_and(|m| m.blocks(queue.is_whispering()))
                    });
                gains
            };
        let mut tx = Transmitter::default();
        let mut banners: Option<Arc<Mutex<Banners>>> = None;
        let mut dirty = false;
        let mut last_state = None;
        let mut downloads = avatars::Downloads::default();
        let mut upload: Option<avatars::Upload> = None;
        let mut writes = futures::stream::FuturesUnordered::new();
        let upload_error = "Не удалось загрузить аватар. Проверьте права на сервере.";
        let mut files = futures::stream::FuturesUnordered::new();
        let mut transfer = time::interval(Duration::from_millis(850));
        transfer.set_missed_tick_behavior(time::MissedTickBehavior::Skip);
        let mut requests = std::collections::HashMap::new();
        let mut last_info = None;
        let mut refresh = time::interval(Duration::from_millis(90));
        refresh.set_missed_tick_behavior(time::MissedTickBehavior::Skip);
        loop {
            tokio::select! {
                _ = self.stop.notified() => {
                    if con.disconnect(DisconnectOptions::new()).is_ok() {
                        let _ = time::timeout(Duration::from_secs(1), async {
                            while let Some(Ok(_)) = con.events().next().await {}
                        }).await;
                    }
                    return Ok(());
                }
                _ = refresh.tick(), if banners.is_some() => {
                    if upload.as_ref().is_some_and(|u| u.started.elapsed() > Duration::from_secs(15)) {
                        upload = None;
                        self.command_result(None, Some(upload_error.into()));
                    }
                    if let Some(ref banners) = banners {
                        let mut images = banners.lock().unwrap();
                        if dirty || images.changed {
                            if let Some(state) = snapshot(&con, &images) {
                                // Connection-info replies update bookkeeping too. Do not
                                // replace the room list when only metrics have changed.
                                if last_state.as_ref() != Some(&state) {
                                    last_state = Some(state.clone());
                                    self.emit(state);
                                }
                                dirty = false;
                                images.changed = false;
                            }
                        }
                    }
                }
                _ = transfer.tick(), if !downloads.queue.is_empty() && files.len() < 2 => downloads.start(&mut con),
                Some(done) = files.next(), if !files.is_empty() => {
                    if let Some((key, bytes)) = done {
                        let mut ready = self.avatars.lock().unwrap();
                        if ready.len() >= 4 { ready.pop_front(); }
                        self.emit(json!({"type":"avatar","key":key}));
                        ready.push_back((key,bytes));
                    }
                }
                Some(done) = writes.next(), if !writes.is_empty() => {
                    if let Some(hash) = done {
                        match issue(&mut con, Command::AnnounceAvatar { hash }) {
                            Ok(h) => { requests.insert(h, (None, false)); },
                            Err(error) => self.command_result(None, Some(error)),
                        }
                    } else { self.command_result(None, Some(upload_error.into())); }
                }
                Some(cmd) = commands.recv() => {
                    match cmd {
                        Command::Level { key, percent } => {
                            if percent == 100 { levels.remove(&key); } else { levels.insert(key, percent); }
                            gains = rebind(&levels, &blocks, &con);
                        }
                        Command::Block { key, mask } => {
                            if mask == 0 { blocks.remove(&key); } else { blocks.insert(key, mask); }
                            gains = rebind(&levels, &blocks, &con);
                        }
                        Command::Avatar { key } => downloads.request(key),
                        Command::SetAvatar { data, hash } => {
                            if upload.is_some() || !writes.is_empty() {
                                self.command_result(None, Some("Аватар ещё загружается".into()));
                            } else {
                                upload = avatars::Upload::begin(&mut con, &data, hash);
                                if upload.is_none() { self.command_result(None, Some(upload_error.into())); }
                            }
                        }
                        _ => {
                            let token = match &cmd {
                                Command::Chat { serial, .. } => Some(*serial),
                                _ => None,
                            };
                            // TeamVoice History uses private control messages. Keep those silent.
                            let personal = matches!(&cmd, Command::Text { text, .. } if !text.starts_with("!tvh1 "));
                            match issue(&mut con, cmd) {
                                Ok(h) => { requests.insert(h, (token, personal)); },
                                Err(error) => self.command_result(token, Some(error)),
                            }
                        }
                    }
                }
                Some(frame) = frames.recv() => tx.send(&mut con, frame)?,
                event = async { con.events().next().await } => match event.ok_or("Сервер закрыл соединение")?.map_err(describe)? {
                    StreamItem::BookEvents(events) => {
                        dirty = true;
                        if !levels.is_empty() || !blocks.is_empty() { gains = rebind(&levels, &blocks, &con); }
                        if banners.is_none() {
                            banners = Some(Banners::attach(&mut con)?);
                            con.get_state().map_err(describe)?.server.set_subscribed(true)
                                .send_with_result(&mut con).map_err(describe)?;
                        }
                        for event in events {
                            if let Event::Message { target, invoker, message } = event {
                                let book = con.get_state().map_err(describe)?;
                                if invoker.id == book.own_client { continue; }
                                // The roster snapshot may arrive later than the message.
                                let uid = invoker.uid.as_deref().map(ToString::to_string)
                                    .filter(|id| !id.is_empty())
                                    .or_else(|| book.clients.get(&invoker.id).map(peer_uid));
                                let server = con.get_server_key().map_err(describe)?.get_uid();
                                match target {
                                    MessageTarget::Server | MessageTarget::Channel => {
                                        let channel = match target {
                                            MessageTarget::Server => 0,
                                            _ => {
                                                let Some(own) = book.clients.get(&book.own_client) else { continue };
                                                if own.channel.0 == 0 { continue; }
                                                own.channel.0
                                            }
                                        };
                                        self.emit(json!({"type":"chat","channel":channel, "from":invoker.name,
                                            "uid":uid,"server":server,"text":message}));
                                    }
                                    MessageTarget::Client(_) | MessageTarget::Poke(_) => {
                                        self.emit(json!({"type":"message","from":invoker.name,
                                            "uid":uid,"server":server,
                                            "poke":matches!(target, MessageTarget::Poke(_)), "text":message}));
                                    }
                                }
                            }
                        }
                    }
                    StreamItem::Audio(packet) if con.can_receive_audio() => {
                        let (from, whisper) = match packet.data().data() {
                            AudioData::S2C { from, .. } => (*from, false),
                            AudioData::S2CWhisper { from, .. } => (*from, true),
                            _ => continue,
                        };
                        let mix = gains.get(&from);
                        if mix.is_some_and(|m| m.blocks(whisper)) { continue; }
                        let mut audio = self.audio.lock().unwrap();
                        if audio.get_queues().len() < 64 || audio.get_queues().contains_key(&from) {
                            if let Ok(Some(id)) = audio.handle_packet(from, packet) {
                                if let Some(q) = audio.get_mut_queues().get_mut(&id) {
                                    q.volume = mix.map_or(1., |m| m.volume);
                                }
                            }
                        }
                    }
                    StreamItem::NetworkStatsUpdated => {
                        if let Some(value) = stats(&mut con, &mut last_info) {
                            self.emit(value);
                        }
                    }
                    StreamItem::FileDownload(handle, file) => {
                        if let Some((key, _)) = downloads.pending.remove(&handle) {
                            files.push(avatars::read(key, file));
                        }
                    }
                    StreamItem::FileUpload(handle, file)
                        if upload.as_ref().is_some_and(|u| u.handle == handle) => {
                        writes.push(upload.take().unwrap().write(file));
                    }
                    StreamItem::FiletransferFailed(handle, _error) => {
                        if upload.as_ref().is_some_and(|u| u.handle == handle) {
                            upload = None;
                            self.command_result(None, Some(upload_error.into()));
                        }
                        downloads.pending.remove(&handle);
                        #[cfg(test)]
                        eprintln!("Test transfer: {_error}");
                    }
                    StreamItem::DisconnectedTemporarily(_) => {
                        last_info = None;
                        last_state = None;
                        requests.clear();
                        files.clear();
                        upload = None;
                        writes.clear();
                        downloads = avatars::Downloads::default();
                        tx = Transmitter::default();
                        gains.clear();
                        self.audio.lock().unwrap().reset();
                        banners = None;
                        dirty = false;
                        self.emit(json!({"type":"retry"}));
                    }
                    StreamItem::MessageResult(h, result) => {
                        if let Some((token, personal)) = requests.remove(&h) {
                            if personal && result.is_ok() {
                                self.emit(json!({"type":"privateSent"}));
                            }
                            let error = result.err().map(|error| match error.error {
                                TsError::ChannelInvalidPassword => "Неверный пароль канала".to_string(),
                                TsError::PermissionsClientInsufficient if token.is_some() =>
                                    "Нет прав на отправку в этот чат".to_string(),
                                TsError::ClientIsFlooding => "Слишком частые запросы. Повторите позже".to_string(),
                                _ => error.to_string(),
                            });
                            self.command_result(token, error);
                        }
                    }
                    StreamItem::AudioChange(_) => dirty = true,
                    StreamItem::IdentityLevelIncreasing(level) =>
                        self.emit(json!({"type":"level","level":level})),
                    StreamItem::IdentityLevelIncreased => {
                        if let Some(id) = con.get_options().get_identity() {
                            self.emit(json!({"type":"identity","identity":identity_info(id)}));
                        }
                    }
                    _ => {}
                }
            }
        }
    }
}

fn stats(con: &mut Connection, last_info: &mut Option<time::Instant>) -> Option<Value> {
    let book = con.get_state().ok()?;
    let me = book.own_client;
    let data = book.clients.get(&me)?.connection_data.as_ref();
    let net = con.get_network_stats().ok()?;
    let value = json!({
        "type":"stats", "ping":net.rtt.as_secs_f64()*1000.0,
        "deviation":net.rtt_dev.as_secs_f64()*1000.0, "incoming":net.get_packetloss_s2c_total()*100.0,
        "outgoing":data.map(|d| d.client_to_server_packetloss_total*100.0),
        "idle":data.map(|d| d.idle_time.whole_seconds()),
    });
    if last_info.is_none_or(|t| t.elapsed() >= Duration::from_secs(5)) {
        use tsclientlib::messages::c2s::{
            OutClientConnectionInfoRequestMessage as Get,
            OutClientConnectionInfoRequestPart as Part,
        };
        let _ = Get::new(&mut std::iter::once(Part { client_id: me })).send(con);
        *last_info = Some(time::Instant::now());
    }
    Some(value)
}
