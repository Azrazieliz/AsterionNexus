//! Ordinary Knowledge production. All source references are ordinals into
//! the already verified snapshot set. Knowledge never supplies a local path.
use crate::{scene_asset::{NativeAsset, RenderBudget}, Result};
use image::{DynamicImage, ImageDecoder, ImageReader, RgbaImage};
use serde_json::{json, Value};
use std::{
    fs::File,
    io::{BufReader, Write},
    path::{Path, PathBuf},
    sync::atomic::AtomicBool,
};

mod geometry;
mod picture;
mod movie;
mod soundtrack;

pub(crate) fn run(
    tool: &str,
    knowledge: &Value,
    originals: &[PathBuf],
    output: &Path,
    edition: &Value,
) -> Result<String> {
    let source = Sources { k: knowledge, originals, edition, budget: RenderBudget::default() };
    match tool {
        "E01" => picture::create(&source, true, output),
        "E02" => picture::create(&source, false, output),
        "E03" => {
            let bytes = geometry::create(&source)?;
            // Reject invalid accessors, unresolved texture URIs, unsupported
            // optical state and empty scenes before publishing any result.
            source.asset(&bytes)?;
            let mut file = File::create_new(output.join("asset.glb"))?;
            file.write_all(&bytes)?;
            file.sync_all()?;
            Ok("asset.glb".into())
        }
        "E04" => movie::create(&source, output),
        _ => Err("E_TYPE: unknown visual Executable".into()),
    }
}

struct Sources<'a> {
    k: &'a Value,
    originals: &'a [PathBuf],
    edition: &'a Value,
    budget: RenderBudget,
}

impl Sources<'_> {
    fn original(&self, value: &Value) -> Result<&Path> {
        let n = value.get("index").unwrap_or(value).as_u64()
            .ok_or("E_BINDING: an exact original index is required")?;
        self.originals.get(usize::try_from(n)?).map(PathBuf::as_path)
            .ok_or_else(|| "E_MISSING: Knowledge original is unavailable".into())
    }

    fn raster(&self, value: &Value) -> Result<RgbaImage> {
        let path = self.original(value)?;
        let mut reader = ImageReader::new(BufReader::new(File::open(path)?)).with_guessed_format()?;
        let mut limits = image::Limits::default();
        limits.max_alloc = Some(self.budget.decoded_bytes as u64);
        reader.limits(limits);
        let mut decoder = reader.into_decoder()?;
        let (w,h) = decoder.dimensions();
        self.pixels(w,h)?;
        let orientation = decoder.orientation()?;
        let mut image = DynamicImage::from_decoder(decoder)?;
        image.apply_orientation(orientation);
        Ok(image.into_rgba8())
    }

    fn pixels(&self, w:u32, h:u32) -> Result<usize> {
        let n = (w as usize).checked_mul(h as usize).filter(|n| *n > 0)
            .ok_or("E_SHAPE: empty or overflowing image")?;
        if n > self.budget.decoded_bytes / 4 {
            return Err("E_RESOURCE_EXHAUSTED: image needs more memory at original resolution".into());
        }
        Ok(n)
    }

    fn bytes(&self, value:&Value) -> Result<Vec<u8>> {
        let path = self.original(value)?;
        if path.metadata()?.len() > self.budget.resource_bytes as u64 {
            return Err("E_RESOURCE_EXHAUSTED: scene exceeds the native rendering grant".into());
        }
        Ok(std::fs::read(path)?)
    }

    fn asset(&self, bytes: &[u8]) -> Result<NativeAsset> {
        let mut descriptor = json!({});
        if let Some(scene) = self.k.get("scene").filter(|s| s.is_u64()) {
            descriptor["scene"] = scene.clone();
        }
        NativeAsset::load(bytes, &descriptor, json!({}), &self.budget, &AtomicBool::new(false))
    }

    fn learned(&self, key:&str, fallback:f64) -> f64 {
        self.edition.get(key).and_then(Value::as_f64).filter(|n| n.is_finite()).unwrap_or(fallback)
    }
}

fn number(k:&Value, key:&str, fallback:f64, lo:f64, hi:f64) -> Result<f64> {
    let n = match k.get(key) {
        Some(value) => value.as_f64().ok_or_else(|| format!("E_TYPE: numeric {key} required"))?,
        None => fallback,
    };
    if !n.is_finite() || !(lo..=hi).contains(&n) {
        return Err(format!("E_RANGE: {key} outside supported range").into());
    }
    Ok(n)
}
