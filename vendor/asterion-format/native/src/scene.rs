//! Native scene projection. Hit regions contain the same actions used by the headless interface.
use crate::{
    profiles,
    session::{string, Session},
    Result,
};
use serde_json::{json, Value};
use std::sync::{atomic::AtomicBool, OnceLock};
use tiny_skia::{Color, FillRule, Paint, PathBuilder, Pixmap, Rect, Stroke, Transform};
type Rgb = [u8; 3];
const INK: Rgb = [222, 232, 231];
const MUTED: Rgb = [150, 172, 174];
const AQUA: Rgb = [111, 221, 197];
const TILE: Rgb = [32, 52, 59];
const BG: Rgb = [17, 31, 37];
const FONT: &[u8] = include_bytes!("../assets/Interface.ttf");
#[path = "scene_panels.rs"]
mod panels;
#[path = "scene_publication.rs"]
pub(crate) mod presentation;
#[path = "scene_workspace.rs"]
pub(crate) mod workspace;
#[path = "typography.rs"]
pub(crate) mod typography;
#[path = "desktop_prompt.rs"]
#[cfg(feature="desktop")]
pub mod desktop_prompt;
#[path = "desktop_author.rs"]
#[cfg(feature="desktop")]
pub mod desktop_author;
fn interface_font() -> &'static fontdue::Font {
    static FONT_CACHE: OnceLock<fontdue::Font> = OnceLock::new();
    FONT_CACHE.get_or_init(|| fontdue::Font::from_bytes(FONT, Default::default()).expect("bundled font"))
}
fn paint(c: Rgb) -> Paint<'static> {
    let mut p = Paint::default();
    p.set_color_rgba8(c[0], c[1], c[2], 255);
    p
}
pub struct Frame {
    pub pixels: Pixmap,
    pub hits: Vec<Hit>,
    pub semantics: Vec<AccessibleNode>,
    pub diagnostic: Option<String>,
}
#[derive(Clone)]
pub struct AccessibleNode {
    pub rect: [f32;4],
    pub role: &'static str,
    pub label: String,
    pub action: Option<Value>,
}
impl AccessibleNode {
    pub fn as_json(&self) -> Value {
        json!({"rect":self.rect.map(|n|n.round() as i32),"role":self.role,"label":self.label,"actionable":self.action.is_some()})
    }
}
pub struct Hit {
    pub rect: [f32; 4],
    pub action: Value,
}
pub fn gesture(hits: &[Hit], start: [f32; 2], end: [f32; 2]) -> Option<Value> {
    let hit = hits.iter().rev().find(|h| {
        let [x, y, w, v] = h.rect;
        start[0] >= x && start[0] < x + w && start[1] >= y && start[1] < y + v
    })?;
    if let Some(scale)=hit.action["inputScale"].as_array(){
        let x=scale.first()?.as_f64()?as f32;let y=scale.get(1)?.as_f64()?as f32;
        if !x.is_finite()||!y.is_finite()||x<=0.||y<=0.{return None;}
        let logical=hits.iter().map(|h|{let mut action=h.action.clone();action.as_object_mut()?.remove("inputScale");
            Some(Hit{rect:[h.rect[0]/x,h.rect[1]/y,h.rect[2]/x,h.rect[3]/y],action})}).collect::<Option<Vec<_>>>()?;
        return gesture(&logical,[start[0]/x,start[1]/y],[end[0]/x,end[1]/y]);
    }
    if (start[0]-end[0]).abs()>=5.{
        if let Some(pan)=hits.iter().rev().find(|h|h.action["method"]=="viewAtlasPan"&&start[0]>=h.rect[0]&&start[0]<h.rect[0]+h.rect[2]&&start[1]>=h.rect[1]&&start[1]<h.rect[1]+h.rect[3]){
            return Some(json!({"method":"viewScroll","expected":pan.action["expected"],"area":"atlasMenuScroll",
                "offset":(pan.action["offset"].as_f64()?+f64::from(start[0]-end[0])).clamp(0.,pan.action["max"].as_f64()?)}));
        }
    }
    if hit.action["method"]=="workspaceScrub"{
        let fraction=((end[0]-hit.rect[0])/hit.rect[2]).clamp(0.,1.);
        let tick=(fraction as f64*hit.action["duration"].as_u64()? as f64).round()as u64;
        return Some(json!({"method":"workspaceSeek","node":hit.action["node"],"expected":hit.action["expected"],"tick":tick}));
    }
    if hit.action["method"]=="mediaScrub"{
        let fraction=((end[0]-hit.rect[0])/hit.rect[2]).clamp(0.,1.);
        let duration=hit.action["durationMs"].as_u64()?;
        let milliseconds=((fraction as f64*duration as f64).floor()as u64).min(duration.saturating_sub(1));
        return Some(json!({"method":"mediaSeek","object":hit.action["object"],"expected":hit.action["expected"],"milliseconds":milliseconds}));
    }
    if hit.action["method"]=="imagePick"||(hit.action["method"]=="viewStudy"&&hit.action["operation"]=="point"){
        if (start[0]-end[0]).abs()+(start[1]-end[1]).abs()>=5.{
            if hit.action["pan"]==true&&hit.action["imageZoom"].as_f64().is_none_or(|zoom|zoom>1.01){
                return Some(json!({"method":"viewImage","object":hit.action["object"],"expected":hit.action["expected"],
                    "imagePanX":hit.action["imagePanX"].as_f64()?+f64::from(end[0]-start[0]),
                    "imagePanY":hit.action["imagePanY"].as_f64()?+f64::from(end[1]-start[1])}));
            }
            if let Some(pan)=hits.iter().rev().find(|h|h.action["method"]=="viewPan"&&start[0]>=h.rect[0]&&start[0]<h.rect[0]+h.rect[2]&&start[1]>=h.rect[1]&&start[1]<h.rect[1]+h.rect[3]){
                return Some(json!({"method":"viewScroll","expected":pan.action["expected"],"area":pan.action["area"],"offset":(pan.action["offset"].as_f64()?+f64::from(start[1]-end[1])).clamp(0.,pan.action["max"].as_f64().unwrap_or(0.))}));
            }return None;
        }
        let mut action=hit.action.clone();action["x"]=json!(end[0]);action["y"]=json!(end[1]);return Some(action);
    }
    if hit.action["method"]=="scenePick"{
        // Pixel selection uses the same depth-tested viewport, not a document
        // coordinate approximation or a rectangle around an entire mesh.
        if (start[0]-end[0]).abs()+(start[1]-end[1]).abs()>=5.{
            if hit.action["orbit"]==true{
                return Some(json!({"method":"viewOrbit","expected":hit.action["expected"],"yaw":hit.action["view"]["yaw"].as_f64()?+f64::from(end[0]-start[0])*0.01,
                    "pitch":(hit.action["view"]["pitch"].as_f64()?+f64::from(end[1]-start[1])*0.01).clamp(-1.55,1.55)}));
            }return None;
        }
        let mut action=hit.action.clone();
        action["x"]=json!((end[0]-hit.rect[0]).floor().clamp(0.,hit.rect[2]-1.)as u32);
        action["y"]=json!((end[1]-hit.rect[1]).floor().clamp(0.,hit.rect[3]-1.)as u32);
        return Some(action);
    }
    if (start[0] - end[0]).abs() + (start[1] - end[1]).abs() >= 5. {
        if let Some(pan)=hits.iter().rev().find(|h|h.action["method"]=="viewPan"&&start[0]>=h.rect[0]&&start[0]<h.rect[0]+h.rect[2]&&start[1]>=h.rect[1]&&start[1]<h.rect[1]+h.rect[3]){
            return Some(json!({"method":"viewScroll","expected":pan.action["expected"],"area":pan.action["area"],"offset":(pan.action["offset"].as_f64()?+f64::from(start[1]-end[1])).clamp(0.,pan.action["max"].as_f64().unwrap_or(0.))}));
        }
        if hit.action.get("inverse").is_none(){
            if let Some(pan)=hits.iter().find(|h|h.action["method"]=="workspacePan"&&start[0]>=h.rect[0]&&start[0]<h.rect[0]+h.rect[2]&&start[1]>=h.rect[1]&&start[1]<h.rect[1]+h.rect[3]){
                let offset=pan.action["offset"].as_i64()?;
                let max=pan.action["max"].as_i64()?;
                return Some(json!({"method":"workspaceScroll","expected":pan.action["expected"],"offset":(offset+(start[1]-end[1]).round() as i64).clamp(0,max)}));
            }
        }
        let inv = hit.action.get("inverse")?;
        let [x, y, w, h]: [f32; 4] = serde_json::from_value(inv["viewport"].clone()).ok()?;
        let [ew, eh]: [i32; 2] = serde_json::from_value(inv["extent"].clone()).ok()?;
        let point = [
            ((end[0] - x) / w * ew as f32).round() as i32,
            ((end[1] - y) / h * eh as f32).round() as i32,
        ];
        return Some(
            json!({"method":"vertex","id":hit.action["id"],"expected":inv["expected"],"index":inv["index"],"point":point}),
        );
    }
    if hit.action["method"]=="viewPan"||hit.action["method"]=="viewAtlasPan"{return Some(json!({"method":"viewState"}));}
    Some(hit.action.clone())
}
/// Magnify the exact topmost native representation from the presented frame.
/// An empty area, control strip or unrelated object never acquires the gesture.
pub fn zoom_gesture(hits:&[Hit],point:[f32;2],factor:f64,double_tap:bool)->Option<Value>{
    if !factor.is_finite()||factor<=0.{return None;}
    let hit=hits.iter().rev().find(|h|point[0]>=h.rect[0]&&point[0]<h.rect[0]+h.rect[2]&&point[1]>=h.rect[1]&&point[1]<h.rect[1]+h.rect[3])?;
    if hit.action["method"]=="scenePick"&&hit.action["orbit"]==true{
        let old=hit.action["view"]["zoom"].as_f64()?;
        let zoom=if double_tap{if old>1.01{1.}else{2.}}else{(old*factor).clamp(0.1,20.)};
        return Some(json!({"method":"viewOrbit","expected":hit.action["expected"],"zoom":zoom}));
    }
    if hit.action["method"]=="imagePick"&&hit.action["pan"]==true{
        let old=hit.action["imageZoom"].as_f64().unwrap_or(1.);
        let zoom=if double_tap{if old>1.01{1.}else{2.5}}else{(old*factor).clamp(0.1,20.)};
        let ratio=zoom/old;
        let scale=hit.action["inputScale"].as_array();
        let sx=scale.and_then(|v|v.first()).and_then(Value::as_f64).unwrap_or(1.);
        let sy=scale.and_then(|v|v.get(1)).and_then(Value::as_f64).unwrap_or(1.);
        if sx<=0.||sy<=0.{return None;}
        let anchor_x=f64::from(point[0]-hit.rect[0]-hit.rect[2]*0.5)/sx;
        let anchor_y=f64::from(point[1]-hit.rect[1]-hit.rect[3]*0.5)/sy;
        let pan_x=if zoom<=1.01{0.}else{hit.action["imagePanX"].as_f64().unwrap_or(0.)*ratio+anchor_x*(1.-ratio)};
        let pan_y=if zoom<=1.01{0.}else{hit.action["imagePanY"].as_f64().unwrap_or(0.)*ratio+anchor_y*(1.-ratio)};
        return Some(json!({"method":"viewImage","object":hit.action["object"],"expected":hit.action["expected"],
            "imageZoom":zoom,"imagePanX":pan_x,"imagePanY":pan_y}));
    }
    None
}

impl Frame {
    pub(crate) fn semantic(&mut self,rect:[f32;4],role:&'static str,label:&str,action:Option<Value>){
        if self.semantics.len()<1024 && rect[2]>0. && rect[3]>0. && !label.is_empty(){
            self.semantics.push(AccessibleNode{rect,role,label:label.chars().take(2048).collect(),action});
        }
    }
    pub fn hit(&self, x: f32, y: f32) -> Option<Value> {
        self.hits
            .iter()
            .rev()
            .find(|h| {
                let [a, b, w, v] = h.rect;
                x >= a && x < a + w && y >= b && y < b + v
            })
            .map(|h| h.action.clone())
    }
    pub(crate) fn rect(&mut self, r: [f32; 4], color: Rgb) {
        // Axis-aligned interface geometry and hairline rules are pixel-aligned.
        // Fractional one-pixel AA rectangles hit a tiny-skia 0.11.4 scanner
        // assertion on narrow scientific layouts. Keep AA for arbitrary paths.
        if r.iter().any(|v|!v.is_finite())||r[2]<=0.||r[3]<=0.{return;}
        let (w,h)=(self.pixels.width() as f32,self.pixels.height() as f32);
        let x=r[0].round().clamp(0.,w);let y=r[1].round().clamp(0.,h);
        let right=(r[0]+r[2]).round().clamp(0.,w);
        let bottom=(r[1]+r[3]).round().clamp(0.,h);
        if let Some(v)=Rect::from_xywh(x,y,right-x,bottom-y){
            let mut ink=paint(color);ink.anti_alias=false;
            self.pixels.fill_rect(v,&ink,Transform::identity(),None);
        }
    }
    pub(crate) fn path(&mut self, points: &[[f32; 2]], color: Rgb, fill: bool) {
        let mut b = PathBuilder::new();
        if let Some(first) = points.first() {
            b.move_to(first[0], first[1]);
            for p in &points[1..] {
                b.line_to(p[0], p[1]);
            }
            if fill {
                b.close();
            }
            if let Some(path) = b.finish() {
                if fill {
                    self.pixels.fill_path(
                        &path,
                        &paint(color),
                        FillRule::Winding,
                        Transform::identity(),
                        None,
                    )
                } else {
                    let stroke = Stroke {
                        width: 2.4,
                        ..Default::default()
                    };
                    self.pixels.stroke_path(
                        &path,
                        &paint(color),
                        &stroke,
                        Transform::identity(),
                        None,
                    )
                }
            }
        }
    }
    pub(crate) fn text(&mut self, x: f32, baseline: f32, size: f32, t: &str, c: Rgb, max: f32) {
        let font = interface_font();
        let mut dx = x;
        let w = self.pixels.width() as i32;
        let h = self.pixels.height() as i32;
        let dst = self.pixels.data_mut();
        for ch in t.chars().take(360) {
            let m = font.metrics(ch, size);
            if dx + m.advance_width > x + max {
                break;
            }
            if dx >= w as f32 || baseline - size > h as f32 {
                break;
            }
            let (_, a) = font.rasterize(ch, size);
            let y = baseline as i32 - m.height as i32 - m.ymin;
            for (i, &alpha) in a.iter().enumerate() {
                if alpha == 0 {
                    continue;
                }
                let xx = dx as i32 + m.xmin + (i % m.width) as i32;
                let yy = y + (i / m.width) as i32;
                if xx < 0 || yy < 0 || xx >= w || yy >= h {
                    continue;
                }
                let idx = 4 * (yy * w + xx) as usize;
                for k in 0..3 {
                    dst[idx + k] = ((dst[idx + k] as u32 * (255 - alpha as u32)
                        + c[k] as u32 * alpha as u32)
                        / 255) as u8;
                }
            }
            dx += m.advance_width;
        }
    }
    pub(crate) fn button(&mut self, r: [f32; 4], label: &str, action: Value) {
        self.rect(r, TILE);
        self.text(r[0] + 10., r[1] + r[3] * 0.64, 15., label, AQUA, r[2] - 16.);
        self.semantic(r,"button",label,Some(action.clone()));
        self.hits.push(Hit { rect: r, action })
    }
    pub(crate) fn paragraph(&mut self, x: f32, mut y: f32, width: f32, text: &str) -> f32 {
        let mut line = String::new();
        let n = (width / 8.2).max(10.) as usize;
        for word in text.split_whitespace().take(800) {
            if !line.is_empty() && line.chars().count() + word.chars().count() + 1 > n {
                self.text(x, y, 15., &line, INK, width);
                y += 22.;
                line.clear();
            }
            if !line.is_empty() {
                line.push(' ')
            }
            line.extend(word.chars().take(360));
        }
        self.text(x, y, 15., &line, INK, width);
        y + 26.
    }
}
fn scalar(v: &Value) -> String {
    v.as_str()
        .map(str::to_owned)
        .unwrap_or_else(|| v.to_string())
}
fn bounds(input: &[[f32; 2]]) -> [f32; 4] {
    let mut b = [
        f32::INFINITY,
        f32::INFINITY,
        f32::NEG_INFINITY,
        f32::NEG_INFINITY,
    ];
    for p in input {
        b[0] = b[0].min(p[0]);
        b[1] = b[1].min(p[1]);
        b[2] = b[2].max(p[0]);
        b[3] = b[3].max(p[1]);
    }
    b
}
fn display_mesh(f: &mut Frame, m: &Value, r: [f32; 4], yaw: f32) -> Result<()> {
    let raw = m["vertices"]
        .as_array()
        .filter(|v| v.len() <= 100000)
        .ok_or("E_LIMIT: mesh vertices")?;
    let faces = m["faces"]
        .as_array()
        .filter(|v| v.len() <= 200000)
        .ok_or("E_LIMIT: mesh faces")?;
    let mut points = vec![];
    let mut depths = vec![];
    for p in raw {
        let [x, y, z]: [i32; 3] = serde_json::from_value(p.clone())?;
        let (x, y, z) = (x as f32, y as f32, z as f32);
        let d = x * yaw.sin() + z * yaw.cos();
        points.push([x * yaw.cos() - z * yaw.sin(), -y * 0.92 + d * 0.22]);
        depths.push(d * 0.92 + y * 0.22);
    }
    let b = bounds(&points);
    let scale = (r[2] / (b[2] - b[0]).max(1.)).min(r[3] / (b[3] - b[1]).max(1.)) * 0.88;
    for p in &mut points {
        p[0] = r[0] + r[2] * 0.5 + (p[0] - (b[0] + b[2]) * 0.5) * scale;
        p[1] = r[1] + r[3] * 0.5 + (p[1] - (b[1] + b[3]) * 0.5) * scale;
    }
    let mut tris = vec![];
    for (i, face) in faces.iter().enumerate() {
        let idx: [usize; 3] = serde_json::from_value(face.clone())?;
        if idx.iter().any(|k| *k >= points.len()) {
            return Err("E_INDEX: face".into());
        }
        tris.push((idx.iter().map(|k| depths[*k]).sum::<f32>(), idx, i));
    }
    tris.sort_by(|a, b| a.0.total_cmp(&b.0));
    let colors = [[81, 173, 158], [226, 178, 116], [116, 150, 192]];
    for (_, idx, i) in tris {
        let p = idx.map(|k| points[k]);
        let area =
            (p[1][0] - p[0][0]) * (p[2][1] - p[0][1]) - (p[1][1] - p[0][1]) * (p[2][0] - p[0][0]);
        let color = colors[m["materials"][i].as_u64().unwrap_or(0) as usize % 3].map(|v| {
            if area > 0. {
                v
            } else {
                (v as f32 * 0.65) as u8
            }
        });
        f.path(&p, color, true);
    }
    Ok(())
}
pub fn render(s: &Session, w: u32, h: u32, cancel: &AtomicBool) -> Result<Frame> {
    if w < 260 || h < 200 || w.checked_mul(h).is_none_or(|n| n > 4_194_304) {
        return Err("E_LIMIT: viewport".into());
    }
    if s.reading {
        if !s.contents_open{
            match workspace::current(s){
                Ok(Some(v))=>return workspace::render(s,&v,w,h,cancel),
                Ok(None)=>{},
                Err(e)=>{
                    // A representation may be unsupported on this host. Keep
                    // the package open, including its ordinary Inspect action.
                    let mut frame=presentation::render(s,w,h,cancel)?;
                    frame.diagnostic=Some(e.to_string());return Ok(frame);
                }
            }
        }
        return presentation::render(s,w,h,cancel);
    }
    let mut f = Frame {
        pixels: Pixmap::new(w, h).ok_or("E_LIMIT")?,
        hits: vec![],
        semantics: vec![],
        diagnostic: None,
    };
    f.pixels.fill(Color::from_rgba8(BG[0], BG[1], BG[2], 255));
    let (w, h) = (w as f32, h as f32);
    let nav = (w * 0.24).clamp(94., 215.);
    f.rect([0., 0., nav, h], [22, 40, 47]);
    let owner = string(&s.manifest, "id")?;
    f.text(12., 32., 19., owner, INK, nav - 19.);
    f.text(
        12.,
        54.,
        12.,
        string(&s.manifest, "profile")?,
        MUTED,
        nav - 20.,
    );
    let mut y = 72.;
    let entries = s.manifest["objects"]
        .as_object()
        .ok_or("E_SCHEMA")?
        .keys()
        .map(|k| (k, false))
        .chain(
            s.manifest["embedded"]
                .as_object()
                .ok_or("E_SCHEMA")?
                .keys()
                .map(|k| (k, true)),
        );
    for (k, embed) in entries.skip(s.scroll) {
        if y + 32. > h - 50. {
            break;
        }
        let r = [7., y, nav - 14., 31.];
        if k == &s.selected && !embed {
            f.rect(r, TILE)
        }
        f.text(
            15.,
            y + 21.,
            14.,
            k,
            if k == &s.selected || embed { AQUA } else { INK },
            nav - 25.,
        );
        f.hits.push(Hit {
            rect: r,
            action: if embed {
                json!({"method":"embedded","id":k})
            } else {
                json!({"method":"select","id":k})
            },
        });
        y += 33.;
    }
    f.button(
        [7., h - 40., nav - 14., 31.],
        "Package root",
        json!({"method":"root"}),
    );
    let x = nav + 20.;
    let width = w - x - 17.;
    if width > 140. {
        f.button([w - 112., 8., 95., 26.], "Read view", json!({"method":"presentation","mode":"read"}));
    }
    if s.selected.is_empty() {
        f.text(x, 62., 21., "Empty package", INK, width);
        return Ok(f);
    }
    let o = s.package.object(&s.revision, &s.selected)?;
    let v = &o["value"];
    f.text(
        x,
        34.,
        13.,
        o["type"].as_str().unwrap_or("object"),
        AQUA,
        width,
    );
    f.text(
        x,
        70.,
        26.,
        v["title"].as_str().unwrap_or(&s.selected),
        INK,
        width,
    );
    let mut y = 88.;
    if let Some(d) = v["description"].as_str() {
        y = f.paragraph(x, y + 15., width, d) + 9.
    }
    let content = project(s, &mut f, &o, [x, y, width, (h - y - 61.).max(60.)], cancel);
    if let Err(e) = content {
        let msg = e.to_string();
        f.paragraph(x, y + 22., width, &msg);
        f.diagnostic = Some(msg)
    }
    f.text(
        x,
        h - 12.,
        12.,
        &format!(
            "{owner}/{}    ·    {}",
            s.selected,
            s.revision.chars().take(12).collect::<String>()
        ),
        MUTED,
        width,
    );
    Ok(f)
}
fn project(s: &Session, f: &mut Frame, o: &Value, r: [f32; 4], cancel: &AtomicBool) -> Result<()> {
    let [x, mut y, w, h] = r;
    let v = &o["value"];
    let kind = v["kind"].as_str().unwrap_or("");
    if o["type"] != "core:representation" {
        let info = serde_json::to_string_pretty(o)?;
        for l in info.lines().take((h / 19.) as usize) {
            f.text(x, y + 18., 14., l, INK, w);
            y += 19.
        }
        return Ok(());
    }
    if kind == "publication" {
        f.paragraph(x,y+18.,w,"This publication has a dedicated reading view.");
        return Ok(());
    }
    if kind == "board" {
        return panels::board(s, f, v, r, cancel);
    }
    if kind == "page" {
        for b in v["blocks"]
            .as_array()
            .ok_or("E_TYPE: page blocks")?
            .iter()
            .take(256)
        {
            if y > r[1] + h {
                break;
            }
            match b["kind"].as_str() {
                Some("paragraph") => y = f.paragraph(x, y + 18., w, string(b, "text")?),
                Some("heading") => {
                    let level = b["level"].as_u64().unwrap_or(1).clamp(1, 3);
                    let size = 25. - 3. * level as f32;
                    f.text(x, y + size + 4., size, string(b, "text")?, AQUA, w);
                    y += size + 15.;
                }
                Some("bullet") => {
                    f.text(x, y + 18., 16., "•", AQUA, 16.);
                    y = f.paragraph(x + 19., y + 18., (w - 19.).max(1.), string(b, "text")?);
                }
                Some("divider") => {
                    f.rect([x, y + 9., w, 1.], MUTED);
                    y += 22.;
                }
                Some("object") => {
                    let (p, id) = string(b, "target")?.split_once('/').ok_or("E_SCOPE")?;
                    if s.manifest["id"] != p {
                        return Err("E_SCOPE: external page link".into());
                    }
                    f.button(
                        [x, y, w, 34.],
                        string(b, "label")?,
                        json!({"method":"select","id":id}),
                    );
                    y += 42.;
                }
                _ => return Err("E_CAPABILITY: page block".into()),
            }
        }
        return Ok(());
    }
    if kind == "layers" {
        let ext: [i32; 2] = serde_json::from_value(v["extent"].clone())?;
        if ext.iter().any(|a| *a <= 0) {
            return Err("E_TYPE: layer extent".into());
        }
        let env = s.env()?;
        for layer in v["layers"].as_array().ok_or("E_TYPE")?.iter().take(256) {
            let address = layer.as_str().ok_or("E_TYPE")?;
            let shape = env.resolve(env.root_id(), address)?;
            if shape["type"] != "geometry:polyline" {
                return Err("E_CAPABILITY: vector layer".into());
            }
            let mut points = vec![];
            for p in shape["value"]["points"]
                .as_array()
                .filter(|v| v.len() <= 65536)
                .ok_or("E_LIMIT")?
            {
                let [a, b]: [i32; 2] = serde_json::from_value(p.clone())?;
                points.push([
                    x + w * a as f32 / ext[0] as f32,
                    y + h * b as f32 / ext[1] as f32,
                ]);
            }
            f.path(
                &points,
                if shape["authority"] == "editable" {
                    AQUA
                } else {
                    MUTED
                },
                false,
            );
            for (index, p) in points.iter().take(2048).enumerate() {
                f.rect([p[0] - 3., p[1] - 3., 6., 6.], INK);
                if let Some((owner, id)) = address.split_once('/') {
                    if s.manifest["id"] == owner {
                        f.hits.push(Hit {
                            rect: [p[0] - 8., p[1] - 8., 16., 16.],
                            action: if shape["authority"]=="editable"&&s.writable{
                              json!({"method":"select","id":id,"inverse":{"index":index,"extent":ext,"viewport":[x,y,w,h],"expected":s.revision}})
                            }else{json!({"method":"select","id":id})},
                        })
                    }
                }
            }
        }
        return Ok(());
    }
    if kind == "clip" {
        let env = s.env()?;
        let address = string(v, "source")?;
        let (owner, _) = address.split_once('/').ok_or("E_SCOPE")?;
        let obj = env.resolve(env.root_id(), address)?;
        if obj["type"] != "media:clip" {
            return Err("E_TYPE: clip".into());
        }
        let (p, rev, _) = env.snapshot(owner)?;
        let d = &obj["value"];
        let duration = d["durationMs"]
            .as_u64()
            .filter(|x| *x > 0)
            .ok_or("E_TYPE: duration")?;
        let ms = u64::from(s.tick) * 50 % duration;
        let foot = f.pixels.height() as f32 - 55.;
        f.button(
            [x, foot, 80., 31.],
            if s.playing { "Pause" } else { "Play" },
            json!({"method":"toggle"}),
        );
        f.text(
            x + 95.,
            foot + 21.,
            14.,
            &format!("{ms} ms"),
            MUTED,
            w - 100.,
        );
        if !s.active {
            return Ok(());
        }
        let pix = crate::media::video(p, rev, &d["video"], ms, cancel)?;
        let scale = (w / pix.width() as f32).min(h / pix.height() as f32);
        let t = Transform::from_scale(scale, scale)
            .post_translate(x + (w - pix.width() as f32 * scale) / 2., y);
        f.pixels.draw_pixmap(
            0,
            0,
            pix.as_ref(),
            &tiny_skia::PixmapPaint::default(),
            t,
            None,
        );
        return Ok(());
    }
    if kind == "media" {
        if v["items"]
            .as_array()
            .is_some_and(|a| a.iter().any(|i| i["mime"] == "audio/wav"))
        {
            f.button(
                [x, f.pixels.height() as f32 - 55., 98., 31.],
                if s.playing { "Pause" } else { "Play audio" },
                json!({"method":"toggle"}),
            );
        }
        for item in v["items"].as_array().ok_or("E_TYPE")?.iter().take(32) {
            f.text(
                x,
                y + 20.,
                15.,
                &format!("{}   {}", string(item, "resource")?, string(item, "mime")?),
                INK,
                w,
            );
            y += 27.;
        }
        return Ok(());
    }
    if !["table", "curve", "rig", "mesh", "lattice"].contains(&kind) {
        return Err(format!("E_CAPABILITY: representation {kind}").into());
    }
    let timeline = kind == "rig" || kind == "curve" || kind == "lattice";
    let bottom = f.pixels.height() as f32 - 55.;
    if timeline {
        f.button(
            [x, bottom, 69., 31.],
            if s.playing { "Pause" } else { "Play" },
            json!({"method":"toggle"}),
        );
        f.button(
            [x + 76., bottom, 62., 31.],
            "Step",
            json!({"method":"tick","tick":s.tick.wrapping_add(1)%period(v)}),
        );
        f.text(
            x + 150.,
            bottom + 21.,
            14.,
            &format!("Frame {}", s.tick % period(v)),
            MUTED,
            (w - 150.).max(0.),
        );
    }
    let direct_table = kind == "table" && v.get("source").is_some() && v.get("entry").is_none();
    if !s.active && !direct_table {
        f.button(
            [x, y, w.min(210.), 37.],
            "Activate representation",
            json!({"method":"activate"}),
        );
        return Ok(());
    }
    let env = s.env()?;
    let tick = s.tick % period(v);
    let mut input = s.inputs.clone();
    if let Some(k) = v["timeline"]["name"].as_str() {
        input[k] = json!(tick)
    }
    let data = match kind {
        "table" if direct_table => {
            let obj = env.resolve(env.root_id(), string(v, "source")?)?;
            if !obj["value"].is_array() {
                return Err("E_TYPE: table source must be a record list".into());
            }
            obj["value"].clone()
        }
        "rig" => profiles::pose(&env, string(v, "rig")?, tick)?,
        "lattice" => profiles::simulate(&env, string(v, "system")?, tick)?,
        _ => env.run_with(string(v, "entry")?, &input, 0, s.wasm, cancel)?["result"].clone(),
    };
    let mut controls = vec![];
    if let Some(k) = v["parameter"].as_str() {
        controls.push((k, -1_000_000, 1_000_000))
    }
    if let Some(a) = v["controls"].as_array() {
        for c in a.iter().take(8) {
            controls.push((
                string(c, "name")?,
                c["min"].as_i64().ok_or("E_TYPE")?,
                c["max"].as_i64().ok_or("E_TYPE")?,
            ))
        }
    }
    for (k, lo, hi) in controls {
        let n = input[k].as_i64().ok_or("E_TYPE")?;
        f.text(x, y + 20., 14., &format!("{k}  {n}"), INK, w - 100.);
        for (i, d) in [-1i64, 1].iter().enumerate() {
            let value = n.saturating_add(*d);
            if value >= lo && value <= hi {
                f.button(
                    [x + w - 82. + 42. * i as f32, y, 38., 27.],
                    if i == 0 { "−" } else { "+" },
                    json!({"method":"parameter","name":k,"value":value}),
                );
            }
        }
        y += 34.;
    }
    let h = (r[1] + r[3] - y).max(5.);
    match kind {
        "table" => {
            let rows = data.as_array().ok_or("E_TYPE: table rows")?;
            if let Some(keys) = rows.first().and_then(Value::as_object) {
                let cols = keys.keys().take(12).collect::<Vec<_>>();
                let col = w / cols.len().max(1) as f32;
                for (i, k) in cols.iter().enumerate() {
                    f.text(x + col * i as f32, y + 20., 14., k, AQUA, col - 4.);
                }
                y += 34.;
                for row in rows.iter().take((h / 30.) as usize) {
                    for (i, k) in cols.iter().enumerate() {
                        f.text(
                            x + col * i as f32,
                            y + 18.,
                            16.,
                            &scalar(&row[*k]),
                            INK,
                            col - 4.,
                        )
                    }
                    y += 29.;
                }
            } else {
                f.text(x, y + 20., 16., "0 rows", INK, w)
            }
        }
        "curve" => {
            let a = data
                .as_array()
                .filter(|a| a.len() <= 65536)
                .ok_or("E_LIMIT: curve")?;
            let mut pts = vec![];
            let mut peak = 1f32;
            for (i, n) in a.iter().enumerate() {
                let n = n.as_i64().ok_or("E_TYPE: curve sample")? as f32;
                peak = peak.max(n.abs());
                pts.push([
                    x + i as f32 * w / (a.len().saturating_sub(1)).max(1) as f32,
                    n,
                ]);
            }
            for i in 0..5 {
                f.rect([x, y + h * i as f32 / 4., w, 1.], TILE)
            }
            for p in &mut pts {
                p[1] = y + h * (0.5 - 0.44 * p[1] / peak);
            }
            f.path(&pts, AQUA, false);
        }
        "rig" | "mesh" => display_mesh(f, &data, [x, y, w, h], s.yaw)?,
        "lattice" => {
            let a = data["history"].as_array().ok_or("E_TYPE")?;
            for (i, row) in a.iter().enumerate() {
                let row = row.as_array().ok_or("E_TYPE")?;
                for (j, v) in row.iter().enumerate() {
                    if *v == 1 {
                        let size = (w / row.len() as f32).min(h / (a.len() as f32).max(1.));
                        f.rect([x + j as f32 * size, y + i as f32 * size, size, size], AQUA)
                    }
                }
            }
        }
        _ => unreachable!(),
    }
    Ok(())
}
pub fn period(v: &Value) -> u32 {
    v["timeline"]["max"]
        .as_u64()
        .or_else(|| v["maxTicks"].as_u64())
        .unwrap_or(63)
        .min(65535) as u32
        + 1
}

#[cfg(test)]
mod rectangle_tests {
    use super::*;
    #[test]
    fn fractional_thin_rectangles_are_clipped_and_pixel_aligned(){
        let mut f=Frame{pixels:Pixmap::new(390,844).unwrap(),hits:vec![],semantics:vec![],diagnostic:None};
        for x in [0.125,17.375,55.25,389.75,-0.5]{
            for y in [0.3,210.77,800.25,843.7]{
                f.rect([x,y,1.,128.],INK);
                f.rect([x,y,220.,1.],AQUA);
            }
        }
        f.rect([f32::NAN,0.,1.,1.],INK);
        assert!(f.pixels.data().iter().any(|n|*n!=0));
    }
}
