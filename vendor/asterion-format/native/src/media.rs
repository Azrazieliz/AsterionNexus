//! Verified packet ranges allow native decoding without reading the whole source container.
use crate::{session::string, Package, Result};
use serde_json::{json, Value};
use std::io::{self, BufReader, Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, Ordering};
pub struct Resource<'a> {
    package: &'a Package,
    revision: &'a str,
    id: &'a str,
    pos: u64,
    size: u64,
}
impl Read for Resource<'_> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = (self.size.saturating_sub(self.pos)).min(buf.len() as u64) as usize;
        if n > 0 {
            self.package
                .range(
                    self.revision,
                    self.id,
                    self.pos,
                    self.pos + n as u64,
                    &mut &mut buf[..n],
                )
                .map_err(|e| io::Error::other(e.to_string()))?;
            self.pos += n as u64
        }
        Ok(n)
    }
}
impl Seek for Resource<'_> {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        let p = match to {
            SeekFrom::Start(n) => n as i128,
            SeekFrom::Current(n) => self.pos as i128 + n as i128,
            SeekFrom::End(n) => self.size as i128 + n as i128,
        };
        self.pos = p.try_into().map_err(|_| io::Error::other("E_RANGE"))?;
        Ok(self.pos)
    }
}
pub fn pcm(p: &Package, rev: &str, id: &str, start: u32, frames: u32) -> Result<Value> {
    let size = p.manifest(rev)?["resources"][id]["size"]
        .as_u64()
        .ok_or("E_DEP: audio resource")?;
    let mut wav = hound::WavReader::new(BufReader::with_capacity(
        65536,
        Resource {
            package: p,
            revision: rev,
            id,
            pos: 0,
            size,
        },
    ))?;
    let spec = wav.spec();
    if spec.bits_per_sample != 16
        || spec.sample_format != hound::SampleFormat::Int
        || spec.channels == 0
        || spec.channels > 8
        || spec.sample_rate == 0
        || spec.sample_rate > 384000
    {
        return Err("E_CAPABILITY: PCM16 decoder".into());
    }
    if frames > 32768 || start > wav.duration() {
        return Err("E_RANGE: audio window".into());
    }
    wav.seek(start)?;
    let samples = wav
        .samples::<i16>()
        .take((frames as usize) * spec.channels as usize)
        .collect::<std::result::Result<Vec<_>, _>>()?;
    Ok(
        json!({"lengthFrames":wav.duration(),"sampleRate":spec.sample_rate,"channels":spec.channels,"frames":samples.len()/spec.channels as usize,"start":start,"samples":samples}),
    )
}
pub fn video(
    p: &Package,
    rev: &str,
    descriptor: &Value,
    ms: u64,
    cancel: &AtomicBool,
) -> Result<tiny_skia::Pixmap> {
    if descriptor["codec"] != "vp8" {
        return Err("E_CAPABILITY: video codec".into());
    }
    let frames = descriptor["packets"]
        .as_array()
        .filter(|a| !a.is_empty() && a.len() <= 100000)
        .ok_or("E_LIMIT: video index")?;
    let mut last_time = None;
    let mut key = None;
    let mut end = 0;
    for (i, f) in frames.iter().enumerate() {
        let time = f["ms"].as_u64().ok_or("E_TYPE: timestamp")?;
        if last_time.is_some_and(|t| t >= time) || i == 0 && time != 0 {
            return Err("E_INDEX: packet order".into());
        }
        last_time = Some(time);
        if time <= ms {
            end = i;
            if f["key"] == true {
                key = Some(i)
            }
        }
    }
    let key = key.ok_or("E_INDEX: keyframe")?;
    if end - key > 120 {
        return Err("E_LIMIT: seek decode horizon".into());
    }
    let mut decoder = vp8_decoder::Decoder::new();
    decoder.set_max_pixels(2_073_600);
    let resource = string(descriptor, "resource")?;
    let mut total = 0;
    let mut decoded_pixels = 0u64;
    for (i, packet) in frames[key..=end].iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err("E_CANCELLED".into());
        }
        let offset = packet["offset"].as_u64().ok_or("E_INDEX")?;
        let size = packet["size"]
            .as_u64()
            .filter(|s| *s <= 4 << 20)
            .ok_or("E_LIMIT: video packet")?;
        total += size;
        if total > 16 << 20 {
            return Err("E_LIMIT: video decode window".into());
        }
        let mut raw = vec![];
        p.range(
            rev,
            resource,
            offset,
            offset.checked_add(size).ok_or("E_RANGE")?,
            &mut raw,
        )?;
        if i == 0 && raw.first().is_none_or(|b| b & 1 != 0) {
            return Err("E_INDEX: keyframe".into());
        }
        if let Some(pic) = decoder
            .decode(&raw)
            .map_err(|e| format!("E_MEDIA: {e:?}"))?
        {
            decoded_pixels += u64::from(pic.width) * u64::from(pic.height);
            if decoded_pixels > 32_000_000 {
                return Err("E_LIMIT: decoded pixels".into());
            }
            if key + i == end {
                let mut out = tiny_skia::Pixmap::new(pic.width, pic.height).ok_or("E_LIMIT")?;
                let width = pic.width as usize;
                for (i, dst) in out.data_mut().chunks_exact_mut(4).enumerate() {
                    let row = i / width;
                    let col = i % width;
                    let l = 298 * (i32::from(pic.y[row * pic.y_stride + col]) - 16);
                    let k = (row / 2) * pic.uv_stride + col / 2;
                    let u = i32::from(pic.u[k]) - 128;
                    let v = i32::from(pic.v[k]) - 128;
                    for (c, n) in [l + 409 * v, l - 100 * u - 208 * v, l + 516 * u]
                        .iter()
                        .enumerate()
                    {
                        dst[c] = ((n + 128) / 256).clamp(0, 255) as u8
                    }
                    dst[3] = 255;
                }
                return Ok(out);
            }
        }
    }
    Err("E_MEDIA: no displayed frame".into())
}
