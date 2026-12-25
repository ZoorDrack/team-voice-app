//! Fetch only advertised avatars and icons. The filename comes from the authenticated
//! client's UID, never from a caller-supplied path. Throttle file-transfer requests.
use std::{
    collections::{HashMap, VecDeque},
    time::{Duration, Instant},
};
use tokio::io::AsyncReadExt;
use tsclientlib::{ChannelId, Connection, FileDownloadResult, FiletransferHandle};

#[derive(Default)]
pub struct Downloads {
    pub queue: VecDeque<String>,
    pub pending: HashMap<FiletransferHandle, (String, Instant)>,
}

pub fn key(c: &tsclientlib::data::Client) -> Option<String> {
    let uid = c.uid.as_ref()?;
    if !matches!(uid.0.len(), 20 | 32)
        || c.avatar_hash.is_empty()
        || c.avatar_hash == "0"
        || c.avatar_hash.len() > 128
    {
        return None;
    }
    Some(format!("{}-{}", uid.as_avatar(), c.avatar_hash))
}

impl Downloads {
    pub fn request(&mut self, name: String) {
        if self.queue.len() < 64
            && !self.queue.contains(&name)
            && !self.pending.values().any(|(s, _)| *s == name)
        {
            self.queue.push_back(name);
        }
    }

    pub fn start(&mut self, con: &mut Connection) {
        self.pending
            .retain(|_, (_, at)| at.elapsed() < Duration::from_secs(12));
        if self.pending.len() >= 2 {
            return;
        }
        let Some(name) = self.queue.pop_front() else {
            return;
        };
        let Some(path) = con.get_state().ok().and_then(|b| {
            if let Some(icon) = name.strip_prefix("icon:") {
                let id = icon.parse::<u32>().ok()?;
                if id == 0 {
                    return None;
                }
                let allowed = b
                    .channels
                    .values()
                    .any(|c| c.icon.is_some_and(|i| i.0 == id))
                    || b.clients.values().any(|c| c.icon.0 == id)
                    || b.server_groups.values().any(|g| g.icon.0 == id)
                    || b.channel_groups.values().any(|g| g.icon.0 == id);
                return allowed.then(|| format!("/icon_{id}"));
            }
            let uid = b
                .clients
                .values()
                .find(|c| key(c).as_ref() == Some(&name))?
                .uid
                .as_ref()?;
            Some(format!("/avatar_{}", uid.as_avatar()))
        }) else {
            return;
        };
        if let Ok(handle) = con.download_file(ChannelId(0), &path, None, None) {
            self.pending.insert(handle, (name, Instant::now()));
        }
    }
}

pub async fn read(name: String, mut file: FileDownloadResult) -> Option<(String, Vec<u8>)> {
    if !(1..=1024 * 1024).contains(&file.size) {
        return None;
    }
    let mut bytes = vec![0; file.size as usize];
    tokio::time::timeout(Duration::from_secs(10), file.stream.read_exact(&mut bytes))
        .await
        .ok()?
        .ok()?;
    Some((name, bytes))
}

pub struct Upload {
    pub handle: FiletransferHandle,
    pub data: Vec<u8>,
    pub hash: String,
    pub started: Instant,
}

impl Upload {
    pub fn begin(con: &mut Connection, data: &str, hash: String) -> Option<Self> {
        use base64::prelude::*;
        if hash.len() != 32 || !hash.bytes().all(|b| b.is_ascii_hexdigit()) || data.len() > 90000 {
            return None;
        }
        let bytes = BASE64_STANDARD.decode(data).ok()?;
        if bytes.is_empty() || bytes.len() > 65536 {
            return None;
        }
        let handle = con
            .upload_file(
                ChannelId(0),
                "/avatar",
                None,
                bytes.len() as u64,
                true,
                false,
            )
            .ok()?;
        Some(Self {
            handle,
            data: bytes,
            hash,
            started: Instant::now(),
        })
    }

    pub async fn write(self, mut file: tsclientlib::FileUploadResult) -> Option<String> {
        use tokio::io::AsyncWriteExt;
        // Never block the audio/event pump on the transfer socket.
        tokio::time::timeout(Duration::from_secs(12), async {
            file.stream.write_all(&self.data).await.ok()?;
            file.stream.shutdown().await.ok()?;
            // Wait for the server to finish saving the file before advertising its hash.
            let mut end = [0; 1];
            if file.stream.read(&mut end).await.ok()? != 0 {
                return None;
            }
            Some(self.hash)
        })
        .await
        .ok()?
    }
}
