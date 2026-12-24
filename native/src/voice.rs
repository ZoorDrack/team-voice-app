use audiopus::{coder::Encoder, Application, Bitrate, Channels, SampleRate};
use std::time::{Duration, Instant};
use tsclientlib::{Codec, Connection};
use tsproto_packets::packets::{AudioData, CodecType, OutAudio, OutPacket};

pub const SAMPLES: usize = 960;

pub struct Frame {
    pub pcm: [i16; SAMPLES],
    // -1 closes a burst, 0 speaks to the room, positive values identify a whisper recipient.
    pub target: i32,
    // Channel id or persistent client database id. Session ids can be reused.
    pub context: u64,
    pub captured: Instant,
}

#[derive(Clone, Copy, PartialEq, Debug)]
struct Route {
    target: u16,
    context: u64,
    codec: CodecType,
}

impl Route {
    fn for_frame(con: &Connection, frame: &Frame) -> Option<Self> {
        if !con.can_send_audio() || frame.captured.elapsed() > Duration::from_millis(120) {
            return None;
        }
        let book = con.get_state().ok()?;
        let target = u16::try_from(frame.target).ok()?;
        let context = frame.context;
        let codec = if target != 0 {
            let recipient = book.clients.get(&tsclientlib::ClientId(target))?;
            if context == 0 || recipient.database_id.0 != context || recipient.id == book.own_client
            {
                return None;
            }
            CodecType::OpusVoice
        } else {
            let own = book.clients.get(&book.own_client)?;
            if own.channel.0 != context {
                return None;
            }
            match book.channels.get(&own.channel)?.codec {
                Codec::OpusVoice => CodecType::OpusVoice,
                Codec::OpusMusic => CodecType::OpusMusic,
                _ => return None,
            }
        };
        Some(Self {
            target,
            context,
            codec,
        })
    }

    fn packet(self, data: &[u8]) -> OutPacket {
        // tsproto assigns the sequence number when it sends the packet.
        if self.target == 0 {
            OutAudio::new(&AudioData::C2S {
                id: 0,
                codec: self.codec,
                data,
            })
        } else {
            OutAudio::new(&AudioData::C2SWhisper {
                id: 0,
                codec: self.codec,
                channels: vec![],
                clients: vec![self.target],
                data,
            })
        }
    }
}

#[derive(Default)]
pub struct Transmitter {
    current: Option<(Route, Encoder)>,
}

fn encoder() -> audiopus::Result<Encoder> {
    let mut enc = Encoder::new(SampleRate::Hz48000, Channels::Mono, Application::Voip)?;
    enc.set_bitrate(Bitrate::BitsPerSecond(32000))?;
    Ok(enc)
}

impl Transmitter {
    pub fn send(&mut self, con: &mut Connection, frame: Frame) -> Result<(), String> {
        let route = Route::for_frame(con, &frame);
        if self.current.as_ref().map(|v| v.0) != route {
            // End the previous burst and discard its codec history before switching audience.
            if let Some((previous, _)) = self.current.take() {
                if con.get_state().is_ok() {
                    con.send_audio(previous.packet(&[]))
                        .map_err(|e| e.to_string())?;
                }
            }
            if let Some(next) = route {
                self.current = Some((next, encoder().map_err(|e| e.to_string())?));
            }
        }
        if let Some((dest, enc)) = &self.current {
            let mut output = [0; 400];
            let len = enc
                .encode(&frame.pcm, &mut output)
                .map_err(|e| e.to_string())?;
            con.send_audio(dest.packet(&output[..len]))
                .map_err(|e| e.to_string())?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tsclientlib::audio::AudioHandler;
    use tsproto_packets::packets::{Direction, InAudioBuf};

    #[test]
    fn whisper_has_only_the_selected_client_including_on_end() {
        let route = Route {
            target: 45,
            context: 333,
            codec: CodecType::OpusVoice,
        };
        for bytes in [&[1u8, 2, 3][..], &[]] {
            let packet =
                InAudioBuf::try_new(Direction::C2S, route.packet(bytes).into_vec()).unwrap();
            assert_eq!(
                packet.data().data(),
                &AudioData::C2SWhisper {
                    id: 0,
                    codec: CodecType::OpusVoice,
                    channels: vec![],
                    clients: vec![45],
                    data: bytes,
                }
            );
        }
    }

    #[test]
    fn opus_round_trip_through_receive_queue() {
        let mut rx = AudioHandler::<u16>::new();
        let enc = encoder().unwrap();
        let mut output = [0; 400];
        let mut peak = 0f32;
        for id in 0..20 {
            let mut pcm = [0; SAMPLES];
            pcm[250] = 14000;
            let len = enc.encode(&pcm, &mut output).unwrap();
            let packet = OutAudio::new(&AudioData::S2C {
                id,
                from: 12,
                codec: CodecType::OpusVoice,
                data: &output[..len],
            });
            rx.handle_packet(
                12,
                InAudioBuf::try_new(Direction::S2C, packet.into_vec()).unwrap(),
            )
            .unwrap();
            let mut stereo = [0.0; SAMPLES * 2];
            rx.fill_buffer(&mut stereo);
            peak = stereo.iter().fold(peak, |v, s| v.max(s.abs()));
        }
        assert!(peak > 0.01);
    }
}
