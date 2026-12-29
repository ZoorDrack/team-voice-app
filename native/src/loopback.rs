//! Optional test against a locally running, disposable TeamSpeak server.
pub const AVATAR: &[u8] = &[
    137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 4, 0,
    0, 0, 181, 28, 12, 2, 0, 0, 0, 11, 73, 68, 65, 84, 120, 218, 99, 100, 248, 15, 0, 1, 5, 1, 1,
    39, 24, 227, 102, 0, 0, 0, 0, 73, 69, 78, 68, 174, 66, 96, 130,
];
use crate::session::{identity_info, Command, Session};
use crate::voice::{Frame, SAMPLES};
use serde_json::{json, Value};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tsclientlib::Identity;

struct Client(Arc<Session>);

impl Drop for Client {
    fn drop(&mut self) {
        self.0.stop.notify_one();
    }
}

impl Client {
    fn new(name: &str) -> Self {
        Self::with_password(
            name,
            &std::env::var("TS_TEST_PASSWORD").unwrap_or_default(),
            "",
        )
    }

    fn with_password(name: &str, password: &str, pin: &str) -> Self {
        Self::at_channel(name, password, pin, "")
    }

    fn at_channel(name: &str, password: &str, pin: &str, channel: &str) -> Self {
        let id = identity_info(&Identity::create());
        Self(Session::start(
            serde_json::from_value(json!({
                "host":"127.0.0.1", "port":19987, "identity":id["key"], "name":name,
                "password":password,"pin":pin,
                "muted":!channel.is_empty(), "deaf":false,"channel":channel,"channel_password":"test-room"
            }))
            .unwrap(),
        ))
    }

    fn wait_for(&self, check: impl Fn(&Value) -> bool) -> Value {
        let start = Instant::now();
        loop {
            let next = self.0.events.lock().unwrap().pop_front();
            if let Some(event) = next {
                if check(&event) {
                    return event;
                }
                match event["type"].as_str() {
                    Some("closed" | "notice") => panic!("Server response: {}", event["text"]),
                    Some("identity") => continue,
                    _ => {}
                }
            }
            assert!(
                start.elapsed() < Duration::from_secs(18),
                "No matching server event"
            );
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    fn chat(&self, serial: u64, channel: u64, text: &str) -> String {
        self.0
            .commands
            .try_send(Command::Chat {
                serial,
                channel,
                text: text.to_string(),
            })
            .unwrap();
        let reply = self.wait_for(|v| {
            assert_ne!(v["type"], "chat", "echo inserted as a second message");
            v["type"] == "chatResult" && v["serial"] == serial
        });
        reply["error"].as_str().unwrap().into()
    }

    fn listen(&self, from: u16, whisper: bool) -> f32 {
        let mut output = [0.0; SAMPLES * 2];
        let mut audio = self.0.audio.lock().unwrap();
        audio.fill_buffer(&mut output);
        if let Some(queue) = audio.get_queues().get(&from) {
            assert_eq!(queue.is_whispering(), whisper);
        }
        output.into_iter().fold(0f32, |peak, v| peak.max(v.abs()))
    }
}

#[test]
#[ignore = "needs a local TeamSpeak test server on 127.0.0.1:19987"]
fn ts6_loopback() {
    #[cfg(unix)]
    if let Some(bin) = std::env::var_os("TS_HISTORY_BIN") {
        let sender = Client::new("TeamVoiceA");
        let state = sender.wait_for(|v| v["type"] == "state");
        let outsider = Client::new("TeamVoiceC");
        outsider.wait_for(|v| v["type"] == "state");
        history_roundtrip(
            bin,
            &sender,
            &outsider,
            state["uid"].as_str().unwrap(),
            state["room"].as_u64().unwrap(),
        );
        return;
    }
    if std::env::var("TS_TEST_PASSWORD").is_ok_and(|password| !password.is_empty()) {
        let unauthenticated = Client::with_password("TeamVoiceGuest", "", "");
        unauthenticated
            .wait_for(|v| v["type"] == "closed" && v["text"] == "Неверный пароль сервера");
        println!("Server rejected connection without password");
    }
    let sender = Client::new("TeamVoiceA");
    let first = sender.wait_for(|v| v["type"] == "state");
    assert_eq!(first["canTalk"], true);
    assert!(first["groups"].is_array() && first["channelGroup"].is_number());
    assert!(first["clients"][0]["recording"].is_boolean());
    println!(
        "Connected; channels: {}",
        first["channels"].as_array().unwrap().len()
    );
    if std::env::var_os("TS_TEST_BANNERS").is_some() {
        assert_eq!(first["banner"], "https://example.org/server.jpg");
        assert!(first["channels"]
            .as_array()
            .unwrap()
            .iter()
            .any(|channel| channel["banner"] == "https://example.org/room.jpg"));
        println!("Server and channel banners received");
    }
    if let Ok(icon) = std::env::var("TS_TEST_ICON") {
        let id = icon.parse::<u32>().unwrap();
        assert!(
            first["channels"]
                .as_array()
                .unwrap()
                .iter()
                .any(|c| c["icon"] == id),
            "Channel icon not advertised: {}",
            first["channels"]
        );
        let key = format!("icon:{id}");
        sender
            .0
            .commands
            .try_send(Command::Avatar { key: key.clone() })
            .unwrap();
        sender.wait_for(|v| v["type"] == "avatar" && v["key"] == key);
        assert_eq!(sender.0.take_avatar(&key).unwrap(), AVATAR);
        println!("Channel icon received from TS6");
    }
    if std::env::var_os("TS_TEST_GROUP").is_some() {
        let visible = |v: &Value| {
            v["type"] == "state"
                && v["clients"].as_array().unwrap().iter().any(|c| {
                    c["icons"]
                        .as_array()
                        .unwrap()
                        .iter()
                        .any(|i| i["id"] == 300 && i["name"] == "Guest")
                })
        };
        if !visible(&first) {
            sender.wait_for(visible);
        }
        println!("Server group icon received from TS6");
    }
    let pin = first["uid"].as_str().unwrap();
    assert!(!pin.is_empty());
    let mismatch = Client::with_password("TeamVoiceCheck", "not-sent", "AA==");
    mismatch.wait_for(|v| {
        v["type"] == "closed"
            && v["text"]
                .as_str()
                .unwrap_or_default()
                .contains("не отправлен")
    });
    let listener = Client::with_password(
        "TeamVoiceB",
        &std::env::var("TS_TEST_PASSWORD").unwrap_or_default(),
        pin,
    );
    let second = listener.wait_for(|v| v["type"] == "state");
    let other = Client::new("TeamVoiceC");
    let third = other.wait_for(|v| v["type"] == "state");
    assert_eq!(first["room"], second["room"]);
    assert_eq!(first["room"], third["room"]);
    let state =
        sender.wait_for(|v| v["type"] == "state" && v["clients"].as_array().unwrap().len() >= 3);
    let recipient = state["clients"]
        .as_array()
        .unwrap()
        .iter()
        .find(|v| v["id"] == second["me"])
        .unwrap();
    let db = recipient["db"].as_u64().unwrap();
    let id = recipient["id"].as_u64().unwrap() as u16;
    let from = first["me"].as_u64().unwrap() as u16;
    let room = first["room"].as_u64().unwrap();
    println!("Participants visible");
    let source = state["clients"]
        .as_array()
        .unwrap()
        .iter()
        .find(|c| c["id"] == from)
        .unwrap();
    let key = format!("{}:{}", pin, source["uid"].as_str().unwrap());
    for (whisper, percent, mask) in [
        (false, 100, 0),
        (false, 40, 0),
        (false, 0, 0),
        (true, 0, 0),
        (true, 100, 0),
        (true, 100, 2),
        (false, 40, 2),
        (false, 100, 1),
        (true, 100, 1),
        (true, 100, 3),
        (false, 100, 3),
        (false, 100, 0),
    ] {
        let blocked = mask & (if whisper { 2 } else { 1 }) != 0;
        listener
            .0
            .commands
            .try_send(Command::Block {
                key: key.clone(),
                mask,
            })
            .unwrap();
        listener
            .0
            .commands
            .try_send(Command::Level {
                key: key.clone(),
                percent,
            })
            .unwrap();
        std::thread::sleep(Duration::from_millis(100));
        let mut received = 0f32;
        let mut overheard = 0f32;
        for index in 0..50 {
            if index <= 25 {
                let mut pcm = [0; SAMPLES];
                pcm[120] = 16000;
                let target = if index == 25 {
                    -1
                } else if whisper {
                    i32::from(id)
                } else {
                    0
                };
                sender
                    .0
                    .frames
                    .try_send(Frame {
                        pcm,
                        target,
                        context: if whisper { db } else { room },
                        captured: Instant::now(),
                    })
                    .unwrap();
            }
            std::thread::sleep(Duration::from_millis(20));
            received = received.max(listener.listen(from, whisper));
            if blocked {
                assert!(!listener
                    .0
                    .audio
                    .lock()
                    .unwrap()
                    .get_queues()
                    .contains_key(&from));
            }
            overheard = overheard.max(other.listen(from, false));
        }
        println!("Whisper={whisper}, block={mask}, volume={percent}, receiver peak={received}, bystander peak={overheard}");
        if percent == 0 || blocked {
            assert_eq!(received, 0.0);
        } else {
            assert!(received > 0.01);
        }
        if percent == 40 {
            assert!((received / overheard - 0.4).abs() < 0.05);
        }
        assert_eq!(overheard > 0.01, !whisper);
    }
    for poke in [false, true] {
        let text = "Тест".to_string();
        let cmd = if poke {
            Command::Poke { id, db, text }
        } else {
            Command::Text { id, db, text }
        };
        sender.0.commands.try_send(cmd).unwrap();
        let message = listener
            .wait_for(|v| v["type"] == "message" && v["text"] == "Тест" && v["poke"] == poke);
        assert_eq!(message["uid"], source["uid"]);
        assert_eq!(message["server"], pin);
        if !poke {
            sender.wait_for(|v| v["type"] == "privateSent");
        }
        println!("Message received, poke={poke}");
    }
    for mic in [true, false] {
        sender
            .0
            .commands
            .try_send(Command::Mute { mic, sound: false })
            .unwrap();
        sender.wait_for(|v| v["type"] == "state" && v["canTalk"] == !mic);
    }

    listener
        .0
        .commands
        .try_send(Command::CreateTestChannel)
        .unwrap();
    let moved = listener.wait_for(|v| v["type"] == "state" && v["room"] != room);
    let channel = moved["room"].as_u64().unwrap();
    sender.wait_for(|v| {
        v["type"] == "state"
            && v["channels"]
                .as_array()
                .unwrap()
                .iter()
                .any(|c| c["id"] == channel && c["locked"] == true)
    });
    if std::env::var_os("TS_TEST_CHAT").is_some() {
        let local = "Сбор в комнате | /01 🎧";
        let global = "Сервер · Всем привет!";
        assert!(sender.chat(1, room, local).is_empty());
        other.wait_for(|v| {
            v["type"] == "chat"
                && v["uid"] == source["uid"]
                && v["server"] == pin
                && v["channel"] == room
                && v["text"] == local
                && v["from"] == "TeamVoiceA"
        });
        assert_eq!(
            sender.chat(2, channel, "wrong target"),
            "Комната изменилась"
        );
        let denied = other.chat(3, 0, "denied");
        println!("Guest server chat result: {denied}");
        assert_eq!(denied, "Нет прав на отправку в этот чат");
        let accepted = sender.chat(4, 0, global);
        assert!(accepted.is_empty(), "Server message failed: {accepted}");
        listener.wait_for(|v| {
            if v["type"] == "chat" {
                assert_eq!(v["text"], global, "Channel message escaped its room");
                return v["channel"] == 0 && v["from"] == "TeamVoiceA";
            }
            false
        });
        other.wait_for(|v| v["type"] == "chat" && v["channel"] == 0 && v["text"] == global);
        println!("Room isolation, stale room rejection and server chat across rooms OK");
    }
    for pass in ["wrong", "test-room"] {
        sender
            .0
            .commands
            .try_send(Command::Move {
                channel,
                password: pass.to_string(),
            })
            .unwrap();
        if pass == "wrong" {
            sender.wait_for(|v| v["type"] == "notice" && v["text"] == "Неверный пароль канала");
        } else {
            sender.wait_for(|v| v["type"] == "state" && v["room"] == channel);
        }
    }
    println!("Private channel rejected invalid password and accepted correct password");
    let sample = sender
        .wait_for(|v| v["type"] == "stats" && v["idle"].is_number() && v["outgoing"].is_number());
    println!("Connection info: {sample}");
    if std::env::var_os("TS_TEST_AVATAR").is_some() {
        use base64::prelude::*;
        listener
            .0
            .commands
            .try_send(Command::Away {
                away: true,
                text: "На обеде".into(),
            })
            .unwrap();
        sender.wait_for(|v| {
            v["type"] == "state"
                && v["clients"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|c| c["id"] == id && c["awayText"] == "На обеде")
        });
        listener
            .0
            .commands
            .try_send(Command::SetAvatar {
                hash: "e44e7ecfec99356632c13cd3eaa3e250".into(),
                data: BASE64_STANDARD.encode(AVATAR),
            })
            .unwrap();
        let change =
            sender.wait_for(|v| {
                v["type"] == "state"
                    && v["clients"].as_array().unwrap().iter().any(|c| {
                        c["id"] == id && c["avatar"].as_str().is_some_and(|s| !s.is_empty())
                    })
            });
        assert!(change["clients"]
            .as_array()
            .unwrap()
            .iter()
            .any(|c| c["id"] == id && c["away"] == true));
        let key = change["clients"]
            .as_array()
            .unwrap()
            .iter()
            .find(|c| c["id"] == id)
            .unwrap()["avatar"]
            .as_str()
            .unwrap();
        listener.wait_for(|v| {
            v["type"] == "state"
                && v["clients"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|c| c["id"] == id && c["avatar"] == key && c["away"] == true)
        });
        sender
            .0
            .commands
            .try_send(Command::Avatar { key: key.into() })
            .unwrap();
        sender.wait_for(|v| v["type"] == "avatar" && v["key"] == key);
        assert_eq!(sender.0.take_avatar(key).unwrap(), AVATAR);
        listener
            .0
            .commands
            .try_send(Command::Away {
                away: false,
                text: String::new(),
            })
            .unwrap();
        sender.wait_for(|v| {
            v["type"] == "state"
                && v["clients"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .any(|c| c["id"] == id && c["away"] == false)
        });
        println!("Avatar received from TS6 and away status cleared");
    }
    // Allow time between joins on a small loopback server.
    std::thread::sleep(Duration::from_secs(12));
    let start = Client::at_channel(
        "TeamVoiceD",
        &std::env::var("TS_TEST_PASSWORD").unwrap_or_default(),
        pin,
        "TeamVoice test",
    );
    let entry = start.wait_for(|v| v["type"] == "state" && v["room"] == channel);
    assert_eq!(entry["canTalk"], false);
    println!("Entered preferred channel muted");
}

#[cfg(unix)]
fn history_roundtrip(
    bin: std::ffi::OsString,
    sender: &Client,
    outsider: &Client,
    pin: &str,
    room: u64,
) {
    use base64::prelude::*;
    use std::{fs, os::unix::fs::DirBuilderExt, process};
    struct Bot(process::Child, std::path::PathBuf);
    impl Drop for Bot {
        fn drop(&mut self) {
            let _ = self.0.kill();
            let _ = self.0.wait();
            let _ = fs::remove_dir_all(&self.1);
        }
    }
    let id = identity_info(&Identity::create());
    let password = std::env::var("TS_TEST_PASSWORD").unwrap_or_default();
    let connect = || {
        Client(Session::start(
            serde_json::from_value(json!({
                "host":"127.0.0.1", "port":19987, "identity":id["key"], "name":"TV-Reader",
                "password":password,"pin":pin,"muted":true,"deaf":true
            }))
            .unwrap(),
        ))
    };
    // TS6 assigns a server-side UID, distinct from the local identity fingerprint.
    let first = connect();
    let state = first.wait_for(|v| v["type"] == "state");
    let uid = state["clients"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["id"] == state["me"])
        .unwrap()["uid"]
        .clone();
    drop(first);
    sender.wait_for(|v| {
        v["type"] == "state"
            && v["clients"]
                .as_array()
                .unwrap()
                .iter()
                .all(|p| p["uid"] != uid)
    });
    let dir = std::env::temp_dir().join(format!("tv-history-{}", process::id()));
    fs::DirBuilder::new().mode(0o700).create(&dir).unwrap();
    let config = dir.join("config.json");
    fs::write(
        &config,
        json!({"server":"127.0.0.1:19987","server_uid":pin,"password":password,
        "reader_uid":uid,"rooms":[{"id":room}]})
        .to_string(),
    )
    .unwrap();
    let mut start = process::Command::new(&bin);
    start.arg(&config).arg(&dir);
    let _bot = Bot(start.spawn().unwrap(), dir.clone());
    let name = format!("TV-History-{room}");
    println!("Awaiting archive client");
    let joined = sender.wait_for(|v| {
        v["type"] == "state"
            && v["clients"]
                .as_array()
                .unwrap()
                .iter()
                .any(|p| p["name"] == name)
    });
    let bot = joined["clients"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["name"] == name)
        .unwrap();
    assert!(bot["uid"].as_str().is_some_and(|s| s.len() > 20));
    let request = |client: &Client, channel: u64| {
        client
            .0
            .commands
            .try_send(Command::Text {
                id: bot["id"].as_u64().unwrap() as u16,
                db: bot["db"].as_u64().unwrap(),
                text: format!("!tvh1 00112233445566778899aabbccddeeff {channel}"),
            })
            .unwrap();
    };
    println!("Sending archive fixtures");
    let text = "До входа 🎧 ".repeat(36);
    assert!(sender.chat(5, room, &text).is_empty());
    assert!(sender.chat(6, 0, "На сервере до входа").is_empty());
    request(outsider, room);
    // Avoid a burst of reconnects from one IP on the test server.
    std::thread::sleep(Duration::from_secs(18));
    let reader = connect();
    reader.wait_for(|v| {
        assert_ne!(v["type"], "chat");
        v["type"] == "state"
    });
    for (scope, expected) in [(room, text.as_str()), (0, "На сервере до входа")] {
        if scope == 0 {
            reader
                .0
                .commands
                .try_send(Command::CreateTestChannel)
                .unwrap();
            reader.wait_for(|v| v["type"] == "state" && v["room"] != room);
            // Same allowed UID, but it no longer has access to the first room.
            request(&reader, room);
        }
        println!("Requesting scope {scope}");
        request(&reader, scope);
        let mut buf = Vec::new();
        for i in 0..128 {
            let event = reader.wait_for(|v| v["type"] == "message" && v["uid"] == bot["uid"]);
            let pieces = event["text"]
                .as_str()
                .unwrap()
                .split_ascii_whitespace()
                .collect::<Vec<_>>();
            assert_eq!(pieces[0], "!tvh1");
            assert_eq!(pieces[2].parse::<u32>().unwrap(), i);
            buf.extend(BASE64_URL_SAFE_NO_PAD.decode(pieces[4]).unwrap());
            if i + 1 == pieces[3].parse::<u32>().unwrap() {
                break;
            }
        }
        let rows: Vec<Value> = serde_json::from_slice(&buf).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0]["text"], expected);
        assert_eq!(rows[0]["author"], "TeamVoiceA");
        let author = joined["clients"]
            .as_array()
            .unwrap()
            .iter()
            .find(|peer| peer["id"] == joined["me"])
            .unwrap();
        assert!(author["uid"].is_string());
        assert_eq!(rows[0]["uid"], author["uid"]);
        assert_eq!(rows[0]["mine"], false);
    }
    assert!(!outsider
        .0
        .events
        .lock()
        .unwrap()
        .iter()
        .any(|v| v["type"] == "message" && v["uid"] == bot["uid"]));
    println!("Late reader received room history only in that room, server history across rooms. Stranger denied.");
}
