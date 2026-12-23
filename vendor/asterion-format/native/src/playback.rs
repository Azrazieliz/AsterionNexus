//! The native audio queue is the transport clock when the selected representation has sound.
use crate::{session::Session, Result};
use sdl2::audio::{AudioQueue, AudioSpecDesired};
pub struct Playback {
    queue: AudioQueue<i16>,
    _sdl: sdl2::Sdl,
    submitted: u64,
    rate: u32,
    channels: u8,
    length: u32,
}
impl Playback {
    pub fn start(session: &Session) -> Result<Option<Self>> {
        let info = session.audio(0, 0)?;
        if info.is_null() {
            return Ok(None);
        }
        let rate = u32::try_from(info["sampleRate"].as_u64().ok_or("E_TYPE")?)?;
        let channels = u8::try_from(info["channels"].as_u64().ok_or("E_TYPE")?)?;
        let length = u32::try_from(info["lengthFrames"].as_u64().ok_or("E_TYPE")?)?;
        if length == 0 {
            return Err("E_MEDIA: empty audio".into());
        }
        let sdl = sdl2::init()?;
        let audio = sdl.audio()?;
        let queue = audio.open_queue(
            None,
            &AudioSpecDesired {
                freq: Some(rate as i32),
                channels: Some(channels),
                samples: Some(512),
            },
        )?;
        let start = u64::from(session.tick) * u64::from(rate) / 20 % u64::from(length);
        let mut transport = Self {
            queue,
            _sdl: sdl,
            submitted: start,
            rate,
            channels,
            length,
        };
        transport.pump(session)?;
        transport.queue.resume();
        Ok(Some(transport))
    }
    pub fn pump(&mut self, session: &Session) -> Result<u32> {
        let bytes_per_frame = u32::from(self.channels) * 2;
        let backlog = self.queue.size() / bytes_per_frame;
        let played = self.submitted.saturating_sub(u64::from(backlog));
        if backlog < self.rate / 5 {
            let start = (self.submitted % u64::from(self.length)) as u32;
            let n = (self.length - start).min((self.rate / 4).clamp(1, 32768));
            let block = session.audio(start, n)?;
            let samples: Vec<i16> = serde_json::from_value(block["samples"].clone())?;
            if samples.len() != n as usize * self.channels as usize {
                return Err("E_INTEGRITY: short audio track".into());
            }
            self.queue.queue_audio(&samples)?;
            self.submitted += u64::from(n);
        }
        Ok(((played % u64::from(self.length)) * 20 / u64::from(self.rate)) as u32)
    }
}
