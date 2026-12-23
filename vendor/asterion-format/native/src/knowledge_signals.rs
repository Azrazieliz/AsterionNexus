//! Native measurement of original audio packets and geometry, never cover
//! images, waveform previews, file names or metadata-based estimates.
use super::{Features, Result};
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::Path;

pub(super) fn mesh(path: &Path) -> Result<Features> {
    let mut lo = [f64::INFINITY; 3];
    let mut hi = [f64::NEG_INFINITY; 3];
    let mut vertices = 0u64;
    let mut faces = 0u64;
    let mut materials = [0.; 3];
    let mut point = |p: [f64; 3]| -> Result<()> {
        for i in 0..3 {
            if !p[i].is_finite() { return Err("Invalid mesh vertex".into()); }
            lo[i] = lo[i].min(p[i]);
            hi[i] = hi[i].max(p[i]);
        }
        vertices += 1;
        Ok(())
    };
    let mut input = BufReader::new(File::open(path)?);
    if input.fill_buf()?.starts_with(b"glTF") {
        let doc = gltf::Gltf::from_reader(input)?;
        let binary = doc.blob.as_deref().ok_or("Mesh has no embedded geometry")?;
        for mesh in doc.meshes() {
            for primitive in mesh.primitives() {
                let reader = primitive.reader(|buffer| (buffer.index() == 0).then_some(binary));
                let positions = reader.read_positions().ok_or("No mesh positions")?;
                let count = positions.len();
                for xyz in positions { point(xyz.map(f64::from))?; }
                let indices = if let Some(indices) = reader.read_indices() {
                    let mut n = 0;
                    for index in indices.into_u32() {
                        if index as usize >= count { return Err("Mesh index out of bounds".into()); }
                        n += 1;
                    }
                    n
                } else { count };
                let n = match primitive.mode() {
                    gltf::mesh::Mode::Triangles if indices % 3 == 0 => indices / 3,
                    gltf::mesh::Mode::TriangleFan | gltf::mesh::Mode::TriangleStrip =>
                        indices.saturating_sub(2),
                    _ => return Err("A triangle surface is required".into()),
                };
                faces += n as u64;
                let material = primitive.material();
                if material.index().is_some() {
                    let pbr = material.pbr_metallic_roughness();
                    materials[0] += n as f64;
                    materials[1] += n as f64 * f64::from(pbr.roughness_factor());
                    materials[2] += n as f64 * f64::from(pbr.metallic_factor());
                }
            }
        }
    } else {
        // OBJ geometry is streamed. Never access external mtllib resources.
        let mut largest = 0u64;
        let mut seen = 0u64;
        for line in input.lines() {
            let line = line?;
            let mut fields = line.split('#').next().unwrap_or("").split_whitespace();
            match fields.next() {
                Some("v") => {
                    let mut xyz = [0.; 3];
                    for coord in &mut xyz {
                        *coord = fields.next().ok_or("Truncated OBJ vertex")?.parse()?;
                    }
                    point(xyz)?;
                    seen += 1;
                }
                Some("f") => {
                    let mut n = 0;
                    for cell in fields {
                        let idx: i64 = cell.split('/').next().ok_or("Missing OBJ index")?.parse()?;
                        if idx == 0 || (idx < 0 && idx.unsigned_abs() > seen) {
                            return Err("Invalid OBJ relative index".into());
                        }
                        if idx > 0 { largest = largest.max(idx as u64); }
                        n += 1;
                    }
                    if n < 3 { return Err("Invalid OBJ face".into()); }
                    faces += n - 2;
                }
                _ => {}
            }
        }
        if largest > seen { return Err("Invalid OBJ index".into()); }
    }
    let h = hi[1]-lo[1];
    if h <= 0. || vertices < 3 || faces == 0 { return Err("No measurable surface".into()); }
    let mut result = Features::from([
        ("aspect".into(), (hi[0]-lo[0])/h),
        ("depthRatio".into(), (hi[2]-lo[2])/h),
        ("density".into(), faces as f64/vertices as f64),
    ]);
    if materials[0] > 0. {
        result.insert("roughness".into(), materials[1]/materials[0]);
        result.insert("metallic".into(), materials[2]/materials[0]);
    }
    Ok(result)
}

#[derive(Default)]
struct Acoustics {
    samples: u64,
    energy: f64,
    gradient: f64,
    previous: f64,
    envelope: Vec<f64>,
    frame_power: f64,
    frame_count: u32,
    block: Vec<f64>,
    downsample: f64,
    accumulated: u32,
    speech: u64,
    active: u64,
    pitch_sum: f64,
    beats: f64,
    beat_windows: u64,
    syllables: u64,
}

impl Acoustics {
    // All PCM frames enter energy, onset, and spectral-shape statistics.
    // Pitch autocorrelation uses box-filtered 40 ms windows around 4 kHz.
    fn push(&mut self, value: f64, rate: u32) -> Result<()> {
        if !value.is_finite() { return Err("Non-finite audio".into()); }
        self.energy += value*value;
        self.gradient += (value-self.previous).powi(2);
        self.previous = value;
        self.samples += 1;
        self.frame_power += value*value;
        self.frame_count += 1;
        if self.frame_count >= rate/100 {
            self.envelope.push((self.frame_power / f64::from(self.frame_count)).sqrt());
            self.frame_power = 0.;
            self.frame_count = 0;
            if self.envelope.len() >= 1200 { self.rhythm(rate); }
        }
        self.downsample += value;
        self.accumulated += 1;
        let step = (rate/4000).max(1);
        if self.accumulated >= step {
            self.block.push(self.downsample/f64::from(step));
            self.downsample = 0.;
            self.accumulated = 0;
            if self.block.len() >= (rate/step/25) as usize {
                self.fundamental(f64::from(rate)/f64::from(step));
            }
        }
        Ok(())
    }

    fn fundamental(&mut self, hz: f64) {
        let mut signal = std::mem::take(&mut self.block);
        let mean = signal.iter().sum::<f64>() / signal.len() as f64;
        for x in &mut signal { *x -= mean; }
        if signal.iter().map(|x|x*x).sum::<f64>() < 1e-5 { return; }
        self.active += 1;
        let mut pitch = 0.;
        let mut best = 0.60;
        for lag in (hz/550.).ceil() as usize..=(hz/65.).floor() as usize {
            let (mut cross, mut energy) = (0.,0.);
            for (&a,&b) in signal.iter().zip(signal.iter().skip(lag)) {
                cross += a*b;
                energy += a*a + b*b;
            }
            // Prefer a supported fundamental to a slightly higher-scoring
            // subharmonic an octave below it.
            let score = 2.*cross / energy.max(1e-12) - lag as f64*0.001;
            if score > best {
                best = score;
                pitch = hz / lag as f64;
            }
        }
        if pitch > 0. {
            self.speech += 1;
            self.pitch_sum += pitch;
        }
    }

    fn rhythm(&mut self, rate: u32) {
        let env = std::mem::take(&mut self.envelope);
        if env.len() < 3 { return; }
        let hz = f64::from(rate)/f64::from(rate/100);
        let floor = env.iter().sum::<f64>()/env.len() as f64 * 0.65;
        let mut last = None;
        for (i,w) in env.windows(3).enumerate() {
            if w[1] > floor && w[1] > w[0] && w[1] >= w[2]
                && last.map_or(true, |v| i-v >= 10) {
                last = Some(i);
                self.syllables += 1;
            }
        }
        if env.len() < 250 { return; }
        let attack: Vec<f64> = env.windows(2).map(|w| (w[1]-w[0]).max(0.)).collect();
        let mut best = 0.;
        let mut bpm = 0.;
        for lag in (hz*60./210.).ceil() as usize..=(hz*60./55.).floor() as usize {
            let score = attack.iter().zip(attack.iter().skip(lag))
                .map(|(a,b)|a*b).sum::<f64>() / (attack.len()-lag) as f64;
            if score > best {
                best = score;
                bpm = hz*60./lag as f64;
            }
        }
        if bpm > 0. {
            self.beats += bpm;
            self.beat_windows += 1;
        }
    }
}

pub(super) fn audio(path: &Path) -> Result<Features> {
    use symphonia::core::{
        audio::SampleBuffer, codecs::{DecoderOptions,CODEC_TYPE_NULL}, errors::Error,
        formats::FormatOptions, io::MediaSourceStream, meta::MetadataOptions, probe::Hint,
    };
    let source = MediaSourceStream::new(Box::new(File::open(path)?), Default::default());
    let mut format = symphonia::default::get_probe().format(
        &Hint::new(), source, &FormatOptions{ enable_gapless:true,..Default::default() },
        &MetadataOptions::default(),
    )?.format;
    let mut tracks = format.tracks().iter().filter(|t|t.codec_params.codec != CODEC_TYPE_NULL);
    let track = tracks.next().ok_or("No decodable audio track")?;
    if tracks.next().is_some() { return Err("Ambiguous audio tracks".into()); }
    let id = track.id;
    let mut decoder = symphonia::default::get_codecs().make(
        &track.codec_params, &DecoderOptions { verify:true, ..Default::default() },
    )?;
    let mut rate = 0;
    let mut meter = Acoustics::default();
    loop {
        let packet = match format.next_packet() {
            Ok(packet) => packet,
            Err(Error::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.into()),
        };
        if packet.track_id() != id { continue; }
        let pcm = decoder.decode(&packet)?;
        let spec = *pcm.spec();
        let channels = spec.channels.count();
        if (rate != 0 && rate != spec.rate) || spec.rate < 4000 || channels == 0 {
            return Err("Unsupported audio clock or unmeasurable channels".into());
        }
        rate = spec.rate;
        let mut interleaved = SampleBuffer::<f32>::new(pcm.capacity() as u64, spec);
        interleaved.copy_interleaved_ref(pcm);
        for values in interleaved.samples().chunks_exact(channels) {
            meter.push(values.iter().map(|&s| f64::from(s)).sum::<f64>()/channels as f64, rate)?;
        }
    }
    if decoder.finalize().verify_ok == Some(false) { return Err("Audio verification failed".into()); }
    if meter.samples == 0 || meter.energy <= 0. || meter.active == 0 {
        return Err("No measurable signal".into());
    }
    meter.rhythm(rate);
    let seconds = meter.samples as f64/f64::from(rate);
    let mut result = Features::from([
        ("rms".into(), (meter.energy/meter.samples as f64).sqrt().min(1.)),
        ("brightness".into(), (meter.gradient/(4.*meter.energy)).sqrt().min(1.)),
        ("voiced".into(), meter.speech as f64 / meter.active as f64),
    ]);
    if meter.speech > 0 {
        result.insert("pitch".into(), meter.pitch_sum / meter.speech as f64);
    }
    if meter.beat_windows > 0 {
        result.insert("bpm".into(), meter.beats/meter.beat_windows as f64);
    }
    if meter.syllables > 0 {
        result.insert("syllablesPerSecond".into(), meter.syllables as f64/seconds);
    }
    Ok(result)
}
