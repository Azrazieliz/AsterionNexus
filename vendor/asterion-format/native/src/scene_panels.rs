//! Package-authored projections share the same semantic objects, events, and normalized viewport.
use super::*;
use crate::executor::Environment;
pub(super) fn board(
    s: &Session,
    f: &mut Frame,
    v: &Value,
    r: [f32; 4],
    cancel: &AtomicBool,
) -> Result<()> {
    let env = s.env()?;
    for p in v["panels"]
        .as_array()
        .filter(|a| a.len() <= 64)
        .ok_or("E_LIMIT: board panels")?
    {
        let [a, b, c, d]: [u32; 4] = serde_json::from_value(p["bounds"].clone())?;
        if c == 0
            || d == 0
            || u64::from(a) + u64::from(c) > 1000
            || u64::from(b) + u64::from(d) > 1000
        {
            return Err("E_TYPE: panel bounds".into());
        }
        let panel = [
            r[0] + r[2] * a as f32 / 1000.,
            r[1] + r[3] * b as f32 / 1000.,
            r[2] * c as f32 / 1000.,
            r[3] * d as f32 / 1000.,
        ];
        // Clip each projection to its own viewport. A missing specialist leaves other panels usable.
        let (w, h) = (panel[2].ceil() as u32, panel[3].ceil() as u32);
        let mut tile = Frame {
            pixels: Pixmap::new(w, h).ok_or("E_LIMIT")?,
            hits: vec![],
            semantics: vec![],
            diagnostic: None,
        };
        tile.pixels.fill(Color::from_rgba8(25, 45, 51, 255));
        if let Err(e) = project_panel(s, &mut tile, &env, p, cancel) {
            tile.paragraph(7., 20., panel[2] - 14., &e.to_string());
        }
        f.pixels.draw_pixmap(
            panel[0] as i32,
            panel[1] as i32,
            tile.pixels.as_ref(),
            &tiny_skia::PixmapPaint::default(),
            Transform::identity(),
            None,
        );
        for mut node in tile.semantics {
            node.rect[0]+=panel[0];node.rect[1]+=panel[1];
            if f.semantics.len()<1024{f.semantics.push(node);}
        }
        for mut hit in tile.hits {
            hit.rect[0] += panel[0];
            hit.rect[1] += panel[1];
            f.hits.push(hit)
        }
    }
    Ok(())
}
fn project_panel(
    s: &Session,
    f: &mut Frame,
    env: &Environment,
    p: &Value,
    cancel: &AtomicBool,
) -> Result<()> {
    let w = f.pixels.width() as f32;
    let h = f.pixels.height() as f32;
    let mode = string(p, "projection")?;
    let addr = string(p, "source")?;
    let (owner, id) = addr.split_once('/').ok_or("E_SCOPE")?;
    let o = env.resolve(env.root_id(), addr)?;
    let link = |f: &mut Frame, r, label: &str, target: &str| {
        if let Some((pkg, k)) = target.split_once('/') {
            if pkg == s.manifest["id"] {
                f.button(r, label, json!({"method":"select","id":k}));
                return;
            }
        }
        f.text(r[0], r[1] + 18., 13., label, MUTED, r[2]);
    };
    if mode == "relations" {
        link(f, [6., 6., (w - 12.).max(1.), 29.], id, addr);
        let refs = o["refs"].as_array().ok_or("E_TYPE")?;
        for (i, edge) in refs.iter().take(32).enumerate() {
            let y = 51. + i as f32 * 47.;
            if y + 28. > h {
                break;
            }
            f.path(&[[15., 34.], [15., y + 14.], [38., y + 14.]], MUTED, false);
            let target = string(edge, "target")?;
            let label = target.strip_prefix(&format!("{owner}/")).unwrap_or(target);
            f.text(37., y - 3., 12., string(edge, "relation")?, MUTED, w - 44.);
            link(f, [36., y, (w - 42.).max(1.), 28.], label, target);
        }
        return Ok(());
    }
    if mode == "operation" && !s.active {
        f.button(
            [6., 6., (w - 12.).max(1.), 32.],
            "Run projection",
            json!({"method":"activate"}),
        );
        return Ok(());
    }
    let mut data = if mode == "operation" {
        let mut args = p.get("arguments").cloned().unwrap_or(json!({}));
        if let Some(k) = p["clock"].as_str() {
            args[k] = json!(s.tick)
        }
        env.run_with(addr, &args, 0, s.wasm, cancel)?["result"].clone()
    } else {
        o["value"].clone()
    };
    if let Some(path) = p.get("path") {
        for k in path.as_array().ok_or("E_TYPE: binding path")? {
            data = if let Some(k) = k.as_str() {
                data.get(k)
            } else {
                data.get(k.as_u64().ok_or("E_TYPE")? as usize)
            }
            .ok_or("E_DEFINITION: binding")?
            .clone();
        }
    }
    let kind = if mode == "operation" {
        string(p, "resultProjection")?
    } else {
        mode
    };
    match kind {
        "text" => {
            f.paragraph(8., 23., w - 16., &scalar(&data));
        }
        "series" => {
            let numbers = data
                .as_array()
                .filter(|a| !a.is_empty() && a.len() <= 65536)
                .ok_or("E_TYPE: samples")?;
            let mut pts = vec![];
            for (i, v) in numbers.iter().enumerate() {
                pts.push([i as f32, v.as_i64().ok_or("E_TYPE: samples")? as f32]);
            }
            let b = bounds(&pts);
            for p in &mut pts {
                p[0] = 8. + (w - 16.) * p[0] / b[2].max(1.);
                p[1] = h - 8. - (h - 16.) * (p[1] - b[1]) / (b[3] - b[1]).max(1.);
            }
            f.path(&pts, AQUA, false);
        }
        "surface" => display_mesh(f, &data, [0., 0., w, h], s.yaw)?,
        "raster" => {
            let resource = string(&data, "resource")?;
            if data["mime"] != "image/png" {
                return Err("E_CAPABILITY: raster codec".into());
            }
            let (pkg, rev, m) = env.snapshot(owner)?;
            let n = m["resources"][resource]["size"]
                .as_u64()
                .filter(|n| *n <= 16 << 20 && *n >= 24)
                .ok_or("E_LIMIT: image")?;
            let mut hdr = vec![];
            pkg.range(rev, resource, 0, 24, &mut hdr)?;
            let width = u32::from_be_bytes(hdr[16..20].try_into()?);
            let height = u32::from_be_bytes(hdr[20..24].try_into()?);
            if &hdr[..8] != b"\x89PNG\r\n\x1a\n"
                || &hdr[12..16] != b"IHDR"
                || width
                    .checked_mul(height)
                    .is_none_or(|v| v == 0 || v > 4_194_304)
            {
                return Err("E_LIMIT: raster dimensions".into());
            }
            let mut raw = vec![];
            pkg.range(rev, resource, 0, n, &mut raw)?;
            let image = Pixmap::decode_png(&raw)?;
            let scale = (w / width as f32).min(h / height as f32);
            f.pixels.draw_pixmap(
                0,
                0,
                image.as_ref(),
                &tiny_skia::PixmapPaint::default(),
                Transform::from_scale(scale, scale),
                None,
            );
        }
        _ => return Err(format!("E_CAPABILITY: panel {mode}").into()),
    }
    Ok(())
}
