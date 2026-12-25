//! ReSpeak's channel book omits the banner fields. Observe the already
//! reassembled commands, without retaining unrelated packet contents.
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tsclientlib::Connection;
use tsproto::connection::Event;
use tsproto_packets::commands::{CommandItem, CommandParser};

#[derive(Default)]
pub struct Banners {
    pub urls: HashMap<u64, String>,
    pub changed: bool,
}

impl Banners {
    pub fn attach(con: &mut Connection) -> Result<Arc<Mutex<Self>>, String> {
        let state = Arc::new(Mutex::new(Self::default()));
        let copy = state.clone();
        con.get_tsproto_client_mut()
            .map_err(|e| e.to_string())?
            .event_listeners
            .push(Box::new(move |event| {
                if let Event::ReceivePacket(packet) = event {
                    if packet.header().packet_type().is_command() {
                        copy.lock().unwrap().apply(packet.content());
                    }
                }
            }));
        Ok(state)
    }

    fn apply(&mut self, data: &[u8]) {
        let (name, args) = CommandParser::new(data);
        if !matches!(
            name,
            b"channellist"
                | b"notifychannelcreated"
                | b"notifychanneledited"
                | b"notifychanneldeleted"
        ) {
            return;
        }

        let mut id = None;
        let mut banner = None;
        for item in args.chain([CommandItem::NextCommand]) {
            match item {
                CommandItem::Argument(a) => match a.name() {
                    b"cid" => id = a.value().get_str().ok().and_then(|s| s.parse().ok()),
                    b"channel_banner_gfx_url" => {
                        banner = a
                            .value()
                            .get_str()
                            .ok()
                            .filter(|s| s.len() <= 4096)
                            .map(|s| s.into_owned());
                    }
                    _ => {}
                },
                CommandItem::NextCommand => {
                    let url = banner.take();
                    let Some(cid) = id.take() else { continue };
                    if name == b"notifychanneldeleted" || url.as_deref() == Some("") {
                        self.changed |= self.urls.remove(&cid).is_some();
                    } else if let Some(url) = url {
                        self.urls.insert(cid, url);
                        self.changed = true;
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn separate_channels_unescape_update_and_clear() {
        let mut b = Banners::default();
        b.apply(br"channellist cid=4 channel_banner_gfx_url=https:\/\/test.org\/x|cid=5|cid=7 channel_banner_gfx_url=https:\/\/test.org\/y");
        assert_eq!(b.urls[&4], "https://test.org/x");
        assert!(!b.urls.contains_key(&5));
        b.apply(b"notifychanneledited cid=4 channel_name=Changed");
        assert_eq!(b.urls[&4], "https://test.org/x");
        b.apply(b"notifychanneledited cid=7 channel_banner_gfx_url=https://test.org/updated");
        assert_eq!(b.urls[&7], "https://test.org/updated");
        b.apply(b"notifychanneledited cid=7 channel_banner_gfx_url");
        b.apply(b"notifychanneldeleted cid=4");
        assert!(b.urls.is_empty());
    }
}
