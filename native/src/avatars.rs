//! Fetch only advertised, visible avatars. The filename comes from the authenticated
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
        let Some(uid) = con.get_state().ok().and_then(|b| {
            b.clients
                .values()
                .find(|c| key(c).as_ref() == Some(&name))?
                .uid
                .as_ref()
                .map(|u| u.as_avatar())
        }) else {
            return;
        };
        if let Ok(handle) = con.download_file(ChannelId(0), &format!("/avatar_{uid}"), None, None) {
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
