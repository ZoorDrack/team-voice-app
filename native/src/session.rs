use crate::banners::Banners;
use crate::voice::{Frame, Transmitter};
use base64::prelude::*;
use futures::StreamExt;
use serde::Deserialize;
use serde_json::{json, Value};
use std::{
    collections::VecDeque,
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
    host: String,
    port: u16,
    name: String,
    password: String,
    identity: String,
    #[serde(default)]
    pin: String,
    muted: bool,
    deaf: bool,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "lowercase")]
pub enum Command {
    #[cfg(test)]
    #[serde(skip)]
    CreateTestChannel,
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

fn issue(con: &mut Connection, cmd: Command) -> Result<(), String> {
    let book = con.get_state().map_err(describe)?;
    let missing = "Участник уже вышел";
    let packet = match cmd {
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
    packet.send_with_result(con).map_err(describe)?;
    Ok(())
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
                "guid":c.guid.as_deref().unwrap_or_default(),
                "locked":c.has_password.unwrap_or(false), "codec": format!("{:?}",c.codec)
            })
        })
        .collect();
    let clients: Vec<_> = book.clients.values().map(|c| json!({
        "id":c.id.0, "channel":c.channel.0, "name":c.name, "db":c.database_id.0,
        "muted":c.input_muted || !c.input_hardware_enabled,
        "deaf":c.output_muted || !c.output_hardware_enabled, "away": c.away_message.is_some()
    })).collect();
    Some(json!({"type":"state","name":book.server.name,
        "uid":con.get_server_key().ok()?.get_uid(), "banner":book.server.hostbanner_gfx_url, "me":own.id.0, "room":own.channel.0,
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
        let mut con = options.connect().map_err(describe)?;
        let mut tx = Transmitter::default();
        let mut banners: Option<Arc<Mutex<Banners>>> = None;
        let mut dirty = false;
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
                    if let Some(ref banners) = banners {
                        let mut images = banners.lock().unwrap();
                        if dirty || images.changed {
                            if let Some(state) = snapshot(&con, &images) {
                                self.emit(state);
                                dirty = false;
                                images.changed = false;
                            }
                        }
                    }
                }
                Some(cmd) = commands.recv() => {
                    if let Err(error) = issue(&mut con, cmd) {
                        self.emit(json!({"type":"notice","text":error}));
                    }
                }
                Some(frame) = frames.recv() => tx.send(&mut con, frame)?,
                event = async { con.events().next().await } => match event.ok_or("Сервер закрыл соединение")?.map_err(describe)? {
                    StreamItem::BookEvents(events) => {
                        dirty = true;
                        if banners.is_none() {
                            banners = Some(Banners::attach(&mut con)?);
                            con.get_state().map_err(describe)?.server.set_subscribed(true)
                                .send_with_result(&mut con).map_err(describe)?;
                        }
                        for event in events {
                            if let Event::Message { target, invoker, message } = event {
                                self.emit(json!({"type":"message","from":invoker.name,
                                    "poke":matches!(target, MessageTarget::Poke(_)), "text":message}));
                            }
                        }
                    }
                    StreamItem::Audio(packet) if con.can_receive_audio() => {
                        let from = match packet.data().data() {
                            AudioData::S2C { from, .. } | AudioData::S2CWhisper { from, .. } => *from,
                            _ => continue,
                        };
                        let mut audio = self.audio.lock().unwrap();
                        if audio.get_queues().len() < 64 || audio.get_queues().contains_key(&from) {
                            let _ = audio.handle_packet(from, packet);
                        }
                    }
                    StreamItem::DisconnectedTemporarily(_) => {
                        tx = Transmitter::default();
                        self.audio.lock().unwrap().reset();
                        banners = None;
                        dirty = false;
                        self.emit(json!({"type":"retry"}));
                    }
                    StreamItem::MessageResult(_, Err(error)) => {
                        let text = if error.error == TsError::ChannelInvalidPassword {
                            "Неверный пароль канала".to_string()
                        } else { error.to_string() };
                        self.emit(json!({"type":"notice","text":text}));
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
