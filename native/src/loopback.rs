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
    if std::env::var("TS_TEST_PASSWORD").is_ok_and(|password| !password.is_empty()) {
        let unauthenticated = Client::with_password("TeamVoiceGuest", "", "");
        unauthenticated
            .wait_for(|v| v["type"] == "closed" && v["text"] == "Неверный пароль сервера");
        println!("Server rejected connection without password");
    }
    let sender = Client::new("TeamVoiceA");
    let first = sender.wait_for(|v| v["type"] == "state");
    assert_eq!(first["canTalk"], true);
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
    for whisper in [false, true] {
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
            overheard = overheard.max(other.listen(from, false));
        }
        println!("Whisper={whisper}, receiver peak={received}, bystander peak={overheard}");
        assert!(received > 0.01);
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
        listener.wait_for(|v| v["type"] == "message" && v["text"] == "Тест" && v["poke"] == poke);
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
        listener
            .0
            .commands
            .try_send(Command::UploadTestAvatar)
            .unwrap();
        listener.wait_for(|v| v["type"] == "uploaded");
        std::thread::sleep(Duration::from_millis(400));
        listener
            .0
            .commands
            .try_send(Command::AnnounceTestAvatar)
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
        sender
            .0
            .commands
            .try_send(Command::Avatar { key: key.into() })
            .unwrap();
        sender.wait_for(|v| v["type"] == "avatar" && v["key"] == key);
        assert_eq!(sender.0.take_avatar(key).unwrap(), AVATAR);
        println!("Avatar received from TS6");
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
