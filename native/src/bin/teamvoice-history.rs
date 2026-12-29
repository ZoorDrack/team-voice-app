//! Optional Linux companion. No listening socket, ServerQuery or audio capture.
use base64::prelude::*;
use futures::{future::join_all, StreamExt};
use serde::{Deserialize, Serialize};
use std::{
    collections::VecDeque,
    error::Error,
    fs::{self, DirBuilder, OpenOptions},
    io::Write,
    os::unix::fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt},
    path::{Path, PathBuf},
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::time;
use tsclientlib::{
    events::Event, ChannelId, ClientId, Connection, Identity, MessageTarget, OutCommandExt,
    StreamItem, UidBuf,
};

type Result<T> = std::result::Result<T, Box<dyn Error>>;
const COUNT: usize = 50;
const PREFIX: &str = "!tvh1";

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Config {
    server: String,
    #[serde(default)]
    server_uid: String,
    #[serde(default)]
    password: String,
    reader_uid: String,
    rooms: Vec<Room>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Room {
    id: u64,
    #[serde(default)]
    password: String,
}

#[derive(Serialize, Deserialize)]
struct Record {
    time: u64,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    uid: String,
    author: String,
    text: String,
    mine: bool,
}

#[derive(Serialize, Deserialize)]
struct Archive {
    server_uid: String,
    reader_uid: String,
    guid: String,
    server: VecDeque<Record>,
    room: VecDeque<Record>,
}

fn save(path: &Path, bytes: &[u8]) -> Result<()> {
    let tmp = path.with_extension("new");
    let mut file = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(&tmp)?;
    file.write_all(bytes)?;
    file.sync_all()?;
    fs::rename(tmp, path)?;
    Ok(())
}

fn identity(dir: &Path, id: u64) -> Result<Identity> {
    let file = dir.join(format!("{id}.identity"));
    if !file.try_exists()? {
        let key = Identity::create();
        save(
            &file,
            format!("{}V{}", key.counter(), key.key().to_ts()).as_bytes(),
        )?;
    }
    Ok(Identity::new_from_ts_str(&fs::read_to_string(file)?)?)
}

impl Archive {
    fn load(file: &Path, cfg: &Config, guid: String) -> Result<Self> {
        if !file.try_exists()? {
            return Ok(Self {
                server_uid: cfg.server_uid.clone(),
                reader_uid: cfg.reader_uid.clone(),
                guid,
                server: VecDeque::new(),
                room: VecDeque::new(),
            });
        }
        let old: Self = serde_json::from_slice(&fs::read(file)?)?;
        if old.server_uid != cfg.server_uid || old.reader_uid != cfg.reader_uid || old.guid != guid
        {
            return Err("server, reader or channel changed; use a separate data directory".into());
        }
        Ok(old)
    }

    fn append(&mut self, file: &Path, server: bool, row: Record) -> Result<()> {
        let log = if server {
            &mut self.server
        } else {
            &mut self.room
        };
        if log.len() == COUNT {
            log.pop_front();
        }
        log.push_back(row);
        save(file, &serde_json::to_vec(self)?)
    }
}

struct Reply {
    to: ClientId,
    channel: u64,
    packet: String,
}

fn request(message: &str, own_room: u64) -> Option<(&str, u64)> {
    let mut args = message.split_ascii_whitespace();
    if args.next()? != PREFIX {
        return None;
    }
    let token = args.next()?;
    let channel = args.next()?.parse().ok()?;
    if token.len() != 32
        || !token.bytes().all(|c| c.is_ascii_hexdigit())
        || args.next().is_some()
        || (channel != 0 && channel != own_room)
    {
        return None;
    }
    Some((token, channel))
}

fn replies(rows: &VecDeque<Record>, token: &str, to: ClientId, channel: u64) -> Result<Vec<Reply>> {
    let data = serde_json::to_vec(rows)?;
    let chunks = data.chunks(675);
    let total = chunks.len();
    if total > 128 {
        return Err("history exceeds packet limit".into());
    }
    Ok(chunks
        .enumerate()
        .map(|(index, part)| Reply {
            to,
            channel,
            packet: format!(
                "{PREFIX} {token} {index} {total} {}",
                BASE64_URL_SAFE_NO_PAD.encode(part)
            ),
        })
        .collect())
}

fn can_read(con: &Connection, client: ClientId, uid: &str, channel: u64) -> bool {
    con.get_state()
        .ok()
        .and_then(|book| book.clients.get(&client))
        .is_some_and(|peer| {
            peer.uid.as_deref().is_some_and(|id| id.to_string() == uid)
                && (channel == 0 || peer.channel.0 == channel)
        })
}

async fn run(cfg: &Config, dir: &Path, room: &Room, list: bool) -> Result<()> {
    let id = room.id;
    let archive_path = dir.join(format!("{id}.json"));
    let addr = tokio::net::lookup_host(&cfg.server)
        .await?
        .next()
        .ok_or("server address")?;
    let key = identity(dir, id)?;
    let mut opts = Connection::build(addr)
        .version(tsclientlib::Version::Linux_3_X_X)
        .name(format!("TV-History-{id}"))
        .identity(key)
        .input_muted(true)
        .output_muted(true);
    if !cfg.server_uid.is_empty() {
        opts = opts.server(UidBuf(BASE64_STANDARD.decode(&cfg.server_uid)?));
    }
    if !cfg.password.is_empty() {
        opts = opts.password(cfg.password.clone());
    }
    if !list {
        opts = opts.channel_id(ChannelId(id));
        if !room.password.is_empty() {
            opts = opts.channel_password(room.password.clone());
        }
    }
    let mut con = opts.connect()?;
    let mut archive: Option<Archive> = None;
    let mut subscribed = false;
    let mut pending = VecDeque::<Reply>::new();
    let mut pace = time::interval(Duration::from_millis(850));
    pace.set_missed_tick_behavior(time::MissedTickBehavior::Skip);
    loop {
        tokio::select! {
            _ = pace.tick(), if !pending.is_empty() => {
                let next = pending.pop_front().unwrap();
                if can_read(&con, next.to, &cfg.reader_uid, next.channel) {
                    let book = con.get_state()?;
                    book.clients[&next.to].send_textmessage(&next.packet).send_with_result(&mut con)?;
                }
            }
            result = async { con.events().next().await } => match result.ok_or("disconnected")?? {
                StreamItem::BookEvents(events) => {
                    if !subscribed {
                        con.get_state()?.server.set_subscribed(true).send_with_result(&mut con)?;
                        subscribed = true;
                    }
                    let book = con.get_state()?;
                    let Some(own) = book.clients.get(&book.own_client) else { continue };
                    if list {
                        println!("server_uid: {}", con.get_server_key()?.get_uid());
                        let mut rooms: Vec<_> = book.channels.values().collect();
                        rooms.sort_by_key(|c| c.id.0);
                        for c in rooms { println!("{}  {:?}", c.id.0, c.name); }
                        return Ok(());
                    }
                    if own.channel.0 != id {
                        return Err("not in the configured room; check its ID, password and permissions".into());
                    }
                    let guid = book.channels.get(&own.channel).ok_or("room unavailable")?
                        .guid.as_deref().unwrap_or_default().to_string();
                    if let Some(log) = &archive {
                        if log.guid != guid { return Err("room changed".into()); }
                    } else {
                        archive = Some(Archive::load(&archive_path, cfg, guid)?);
                        eprintln!("room {id} ready, bot UID: {}",own.uid.as_deref().ok_or("missing bot UID")?);
                    }
                    let log = archive.as_mut().unwrap();
                    for event in events {
                        let Event::Message {target, invoker, message} = event else { continue };
                        if invoker.id == book.own_client { continue; }
                        let reader = invoker.uid.as_deref().is_some_and(|uid| uid.to_string() == cfg.reader_uid);
                        match target {
                            MessageTarget::Server | MessageTarget::Channel => {
                                let server = matches!(target, MessageTarget::Server);
                                if server && id != cfg.rooms[0].id { continue; }
                                let uid = invoker.uid.as_deref().map(ToString::to_string)
                                    .or_else(|| book.clients.get(&invoker.id)
                                        .and_then(|c| c.uid.as_deref()).map(ToString::to_string))
                                    .unwrap_or_default();
                                log.append(&archive_path, server, Record {
                                    time: SystemTime::now().duration_since(UNIX_EPOCH)?.as_millis() as u64,
                                    uid, author: invoker.name, text: message, mine: reader,
                                })?;
                            }
                            MessageTarget::Client(to) if reader && to == book.own_client => {
                                let Some((token, channel)) = request(&message, id) else { continue };
                                if !can_read(&con, invoker.id, &cfg.reader_uid, channel) { continue; }
                                if channel == 0 && id != cfg.rooms[0].id { continue; }
                                let rows = if channel == 0 { &log.server } else { &log.room };
                                pending.retain(|r| r.channel != channel);
                                pending.extend(replies(rows, token, invoker.id, channel)?);
                            }
                            _ => {}
                        }
                    }
                }
                StreamItem::DisconnectedTemporarily(_) => return Err("connection lost".into()),
                StreamItem::MessageResult(_, Err(e)) => eprintln!("room {id}: {:?}", e.error),
                StreamItem::IdentityLevelIncreased => {
                    if let Some(key) = con.get_options().get_identity() {
                        save(&dir.join(format!("{id}.identity")), format!("{}V{}", key.counter(), key.key().to_ts()).as_bytes())?;
                    }
                }
                _ => {}
            }
        }
    }
}

#[tokio::main(flavor = "current_thread")]
async fn main() -> Result<()> {
    let args = std::env::args().skip(1).collect::<Vec<_>>();
    if args.len() < 2 || args.len() > 3 {
        return Err("usage: teamvoice-history CONFIG.json DATA_DIRECTORY [--list]".into());
    }
    let dir = PathBuf::from(&args[1]);
    DirBuilder::new().recursive(true).mode(0o700).create(&dir)?;
    if fs::metadata(&dir)?.permissions().mode() & 0o077 != 0 {
        return Err("data directory must be private (chmod 700)".into());
    }
    let cfg: Config = serde_json::from_slice(&fs::read(&args[0])?)?;
    let mut ids = std::collections::HashSet::new();
    if cfg.rooms.is_empty()
        || cfg.rooms.len() > 16
        || cfg.rooms.iter().any(|r| r.id == 0 || !ids.insert(r.id))
    {
        return Err("configure 1 to 16 unique positive channel IDs".into());
    }
    match args.get(2).map(String::as_str) {
        Some("--list") => return run(&cfg, &dir, &cfg.rooms[0], true).await,
        Some(_) => return Err("unknown option".into()),
        None => {}
    }
    for value in [&cfg.server_uid, &cfg.reader_uid] {
        if !matches!(BASE64_STANDARD.decode(value)?.len(), 20 | 32) {
            return Err("server_uid and reader_uid are required".into());
        }
    }
    let cfg = &cfg;
    let dir = &dir;
    join_all(
        cfg.rooms
            .iter()
            .enumerate()
            .map(|(index, room)| async move {
                time::sleep(Duration::from_secs(index as u64 * 4)).await;
                loop {
                    if let Err(e) = run(cfg, dir, room, false).await {
                        eprintln!("room {}: {e}; retrying in 30 s", room.id);
                    }
                    time::sleep(Duration::from_secs(30)).await;
                }
            }),
    )
    .await;
    Ok(())
}
