//! E08 ordinary observation. Every visible source sample contributes to the
//! descriptors. A label comes only from a named reference or an approved
//! correction. Appearance distances are retrieval evidence, not probabilities.
use crate::{owned_inference::Budget, owned_video::{self as raster, ImageByteSource}, Result};
use serde_json::Value;
use std::{
    collections::BTreeMap, fmt::Write,
    fs::File, io::{BufReader, Read, Seek, SeekFrom}, path::{Path, PathBuf},
    sync::atomic::AtomicBool,
};

struct Original {
    reader: BufReader<File>,
    position: usize,
    bytes: usize,
}

impl ImageByteSource for Original {
    fn len(&self) -> usize { self.bytes }

    fn read_at(&mut self, offset: usize, out: &mut [u8]) -> Result<()> {
        let end = offset.checked_add(out.len()).filter(|n| *n <= self.bytes)
            .ok_or("E_TRUNCATED: original range")?;
        if self.position != offset { self.reader.seek(SeekFrom::Start(offset as u64))?; }
        self.reader.read_exact(out)?;
        self.position = end;
        Ok(())
    }
}

const AXES: [&str; 7] = ["red", "green", "blue", "luma", "contrast", "saturation", "edge"];
const PRIOR: [f64; 7] = [0.5, 0.5, 0.5, 0.5, 0.22, 0.35, 0.08];
const REGIONS: usize = 6;

#[derive(Clone, Copy, Default)]
struct Cell {
    sum: [f64; 3],
    weight: f64,
}

struct Evidence {
    extent: [u32; 2],
    bytes: usize,
    digest: String,
    format: &'static str,
    coverage: f64,
    features: [f64; 7],
    chroma: [f64; 64],
    cells: [Cell; REGIONS * REGIONS],
    edge_weight: f64,
    luma_squared: f64,
}

impl Evidence {
    fn read(path: &Path) -> Result<Self> {
        let file = File::open(path)?;
        let bytes = usize::try_from(file.metadata()?.len())?;
        let mut source = Original { reader: BufReader::with_capacity(128 << 10, file), position: 0, bytes };
        let mut signature = [0; 12];
        source.read_at(0, &mut signature)?;
        let format = match &signature {
            [137, 80, 78, 71, 13, 10, 26, 10, ..] => "PNG",
            [255, 216, 255, ..] => "JPEG",
            [82, 73, 70, 70, _, _, _, _, 87, 69, 66, 80] => "WebP",
            [73, 73, 42, 0, ..] | [77, 77, 0, 42, ..] => "TIFF",
            _ => return Err("E_TYPE: expected a complete still image".into()),
        };
        let cancelled = AtomicBool::new(false);
        let reservation = crate::host::begin_abi_admission()?;
        let available = reservation.memory_limit().min(crate::operative::Limits::default().memory_bytes);
        let mut budget = Budget::new(available, u64::MAX);
        budget.reserve(256 << 10)?;
        // Pixel count bounds coordinate arithmetic only. The decoder meters
        // live rows and individual tiles independently of canvas area.
        let max = usize::MAX / 16;
        let probe = match format {
            "PNG" => raster::probe_png_extent(&mut source, max, &mut budget, &cancelled)?,
            "JPEG" => raster::probe_jpeg_extent(&mut source, max, &mut budget, &cancelled)?,
            "WebP" => raster::probe_webp_extent(&mut source, max, &mut budget, &cancelled)?,
            _ => raster::probe_tiff_extent(&mut source, max, &mut budget, &cancelled)?,
        };
        let extent = probe.extent;
        let [w, h] = extent.map(|x| x as usize);
        let pixels = w.checked_mul(h).filter(|n| *n != 0 && *n <= max)
            .ok_or("E_LIMIT: invalid image extent")?;
        budget.reserve(u64::try_from(w)?.checked_mul(16).ok_or("E_LIMIT: image row size")?)?;
        let mut previous = Vec::new();
        previous.try_reserve_exact(w)?;
        previous.resize(w, [0.0, 0.0]);
        let mut left = [0.0, 0.0];
        let mut result = Self {
            extent, bytes, digest: probe.digest.clone(), format, coverage: 0.0,
            features: [0.0; 7], chroma: [0.0; 64], cells: [Cell::default(); REGIONS * REGIONS],
            edge_weight: 0.0, luma_squared: 0.0,
        };
        let mut seen: usize = 0;
        let mut collect = |x: usize, y: usize, code: [u16; 4], b: &mut Budget, stop: &AtomicBool| -> Result<()> {
            if x != seen % w || y != seen / w || seen >= pixels {
                return Err("E_INTEGRITY: missing or repeated original samples".into());
            }
            if x == 0 { b.charge(w as u64 * 64, stop)?; }
            seen += 1;
            let [r, g, blue, alpha] = code.map(|c| f64::from(c) / 65535.0);
            let luma = 0.2126 * r + 0.7152 * g + 0.0722 * blue;
            let peak = r.max(g).max(blue);
            let saturation = if peak == 0.0 { 0.0 } else { (peak - r.min(g).min(blue)) / peak };
            let cell = &mut result.cells[(y * REGIONS / h) * REGIONS + x * REGIONS / w];
            for (i, c) in [r, g, blue].into_iter().enumerate() {
                result.features[i] += alpha * c;
                cell.sum[i] += alpha * c;
            }
            cell.weight += alpha;
            result.chroma[((code[0] >> 14) * 16 + (code[1] >> 14) * 4 + (code[2] >> 14)) as usize] += alpha;
            result.features[3] += alpha * luma;
            result.luma_squared += alpha * luma * luma;
            result.features[5] += alpha * saturation;
            for [value, weight] in [previous[x], if x > 0 { left } else { [0.0; 2] }] {
                result.edge_weight += alpha.min(weight);
                result.features[6] += alpha.min(weight) * (value - luma).abs();
            }
            result.coverage += alpha;
            previous[x] = [luma, alpha];
            left = previous[x];
            Ok(())
        };
        let dims = extent.map(u64::from);
        let sha = &probe.digest;
        let ordered = match format {
            "PNG" => raster::visit_ordered_png_codes(&mut source, pixels, dims, sha, &mut budget, &cancelled, &mut collect)?,
            "JPEG" => raster::visit_ordered_jpeg_codes(&mut source, pixels, dims, sha, &mut budget, &cancelled, &mut collect)?,
            "WebP" => raster::visit_ordered_webp_codes(&mut source, pixels, dims, sha, &mut budget, &cancelled, &mut collect)?,
            _ => raster::visit_ordered_tiff_codes(&mut source, pixels, dims, sha, &mut budget, &cancelled, &mut collect)?,
        };
        if !ordered {
            // Adam7 or an EXIF rotation can change row ordering. Use exact
            // presentation-coordinate stripes, never a resized substitute.
            let rows = ((budget.max_bytes - budget.live_bytes) / 128 / w as u64).max(1) as usize;
            for y in (0..h).step_by(rows) {
                let height = rows.min(h - y);
                let origin = [0, y as u32];
                let size = [extent[0], height as u32];
                budget.with_live_scope(|b| {
                    let tile = match format {
                        "PNG" => raster::decode_png_exact_tile(&mut source, pixels, origin, size, b, &cancelled)?,
                        "JPEG" => raster::decode_jpeg_exact_tile(&mut source, pixels, origin, size, b, &cancelled)?,
                        "WebP" => raster::decode_webp_exact_tile(&mut source, pixels, origin, size, b, &cancelled)?,
                        _ => raster::decode_tiff_exact_tile(&mut source, pixels, origin, size, b, &cancelled)?,
                    };
                    if &tile.digest != sha || tile.extent != extent || tile.pixels.len() != w * height {
                        return Err("E_INTEGRITY: original changed during the scan".into());
                    }
                    for (i, code) in tile.pixels.into_iter().enumerate() {
                        collect(i % w, y + i / w, code, b, &cancelled)?;
                    }
                    Ok(())
                })?;
            }
        }
        if seen != pixels || source.reader.get_ref().metadata()?.len() != bytes as u64 {
            return Err("E_INTEGRITY: original coverage incomplete".into());
        }
        let visible = result.coverage;
        if visible > 0.0 {
            for x in &mut result.features[..6] { *x /= visible; }
            result.features[4] = (result.luma_squared / visible - result.features[3].powi(2)).max(0.0).sqrt();
            if result.edge_weight > 0.0 { result.features[6] /= result.edge_weight; }
            for x in &mut result.chroma { *x /= visible; }
            result.coverage /= pixels as f64;
        }
        Ok(result)
    }

    fn distance(&self, other: &[f64; 7], population: &[f64; 7]) -> f64 {
        // Reward features that distinguish this sample from its Library.
        let (mut sum, mut weight) = (0.0, 0.0);
        for i in 0..AXES.len() {
            let w = 1.0 + (self.features[i] - population[i]).abs();
            sum += w * (self.features[i] - other[i]).powi(2);
            weight += w;
        }
        (sum / weight).sqrt()
    }

    fn compare(&self, other: &Self, population: &[f64; 7]) -> f64 {
        let global = self.distance(&other.features, population);
        let hist = self.chroma.iter().zip(other.chroma).map(|(a, b)| (a - b).abs()).sum::<f64>() / 2.0;
        let (mut layout, mut count) = (0.0, 0.0);
        for (a, b) in self.cells.iter().zip(&other.cells) {
            if a.weight == 0.0 && b.weight == 0.0 { continue; }
            count += 1.0;
            if a.weight == 0.0 || b.weight == 0.0 { layout += 1.0; continue; }
            for i in 0..3 {
                layout += (a.sum[i] / a.weight - b.sum[i] / b.weight).abs() / 3.0;
            }
        }
        0.4 * global + 0.25 * hist + 0.35 * if count > 0.0 { layout / count } else { 1.0 }
    }
}

/// Training uses the identical oriented, alpha-weighted measurements as E08.
/// A fully transparent source has no observable colour supervision.
pub(crate) fn visual_features(path: &Path) -> Result<BTreeMap<String, f64>> {
    let source = Evidence::read(path)?;
    if source.coverage == 0.0 { return Err("E_EVIDENCE: transparent image".into()); }
    Ok(AXES.into_iter().map(str::to_owned).zip(source.features).collect())
}

fn label(row: &Value) -> Option<String> {
    row.as_str().or_else(|| row["label"].as_str()).or_else(|| row["name"].as_str())
        .map(str::trim).filter(|s| !s.is_empty()).map(|s| s.replace(['\n','\r'], " "))
}

pub(super) fn observe(knowledge: &Value, sources: &[PathBuf], edition: &Value) -> Result<String> {
    let image = Evidence::read(sources.first().ok_or("E08 needs the original image attached to Knowledge.")?)?;
    if let Some(expected) = knowledge["sourceSha256"].as_str() {
        if expected != image.digest { return Err("E_INTEGRITY: different Knowledge original".into()); }
    }
    let population = std::array::from_fn(|i| edition[AXES[i]].as_f64().unwrap_or(PRIOR[i]));
    let mut report = String::from("# Identification\n\n");
    writeln!(report, "{} · {} × {} · {} bytes  ", image.format, image.extent[0], image.extent[1], image.bytes)?;
    writeln!(report, "SHA-256 `{}`\n", image.digest)?;
    let references = knowledge["references"].as_array();
    let mut exact = BTreeMap::<String, &str>::new();
    if let Some(name) = label(&edition["identities"][&image.digest]) {
        exact.insert(name, "approved correction for these exact bytes");
    }
    if let Some(rows) = references {
        for row in rows {
            if row["sha256"].as_str() == Some(image.digest.as_str()) {
                if let Some(name) = label(row) { exact.insert(name, "exact Knowledge reference"); }
            }
        }
    }
    let mut candidates = Vec::new();
    for (i, path) in sources.iter().enumerate().skip(1) {
        let other = Evidence::read(path)?;
        let reference = references.and_then(|rows| rows.iter().find(|r| r["sha256"].as_str() == Some(other.digest.as_str())
            || r["original"].as_u64() == Some(i as u64))
            .or_else(|| rows.get(i - 1).filter(|r| r.get("original").is_none() && r.get("sha256").is_none())));
        if reference.and_then(|r| r["sha256"].as_str()).is_some_and(|s| s != other.digest.as_str()) {
            return Err("E_INTEGRITY: different Knowledge reference".into());
        }
        let name = reference.and_then(label).unwrap_or_else(|| format!("Reference {i}"));
        if other.digest == image.digest {
            exact.insert(name, "matching original and reference bytes");
        } else if other.coverage > 0.0 && image.coverage > 0.0 {
            candidates.push((image.compare(&other, &population), name, format!("reference `{}`", other.digest)));
        }
    }
    if let Some(classes) = edition["classes"].as_object().filter(|_| image.coverage > 0.0) {
        for (name, row) in classes {
            if !AXES.iter().all(|key| row[*key].is_number()) { continue; }
            let point = std::array::from_fn(|i| row[AXES[i]].as_f64().unwrap_or(PRIOR[i]));
            candidates.push((image.distance(&point, &population), name.replace(['\n','\r'], " "),
                "learned class centre".to_owned()));
        }
    }
    candidates.sort_by(|a, b| a.0.total_cmp(&b.0).then_with(|| a.1.cmp(&b.1)));
    if !exact.is_empty() {
        if exact.len() > 1 { writeln!(report, "Conflicting labels refer to the same original. Review required.\n")?; }
        for (name, reason) in exact { writeln!(report, "- {name} ({reason})")?; }
        writeln!(report, "\nThe match establishes file identity only.")?;
    } else if let Some((best, name, _)) = candidates.first() {
        let margin = candidates.iter().find(|(_, other, _)| other != name).map(|(next, _, _)| next - best);
        writeln!(report, "Nearest appearance **{name}**. Identity remains unconfirmed.")?;
        if let Some(gap) = margin { writeln!(report, "Distance to the next distinct label differs by {gap:.4}.")?; }
        else { writeln!(report, "No competing label for comparison.")?; }
    } else {
        writeln!(report, "Unknown. No matching approved label or comparable visible reference.")?;
    }
    if !candidates.is_empty() {
        writeln!(report, "\n## Comparison evidence\n\nLower distance indicates a closer appearance. These values have no calibrated probability.\n")?;
        for (distance, name, evidence) in candidates {
            writeln!(report, "- {name} · {distance:.4} · {evidence}")?;
        }
    }
    writeln!(report, "\n## Full-resolution evidence\n\n{} samples, {:.1}% alpha coverage.",
        u64::from(image.extent[0]) * u64::from(image.extent[1]), image.coverage * 100.0)?;
    if image.coverage > 0.0 {
        for (i, value) in image.features.iter().enumerate() {
            write!(report, "\n- {} {:.4}", AXES[i], value)?;
            if edition[AXES[i]].is_number() { write!(report, " · Library difference {:+.4}", value - population[i])?; }
        }
        writeln!(report, "\n\nMeasurements use decoded source colours. Lighting, framing and similar colours can produce false matches.")?;
    }
    Ok(report)
}
