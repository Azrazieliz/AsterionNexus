//! E03 exports self-contained, editable glTF assets. Authored topology,
//! rigging and existing scene edits go through the native Files GLB codec.
//! Dense reliefs are packed directly so a full texture never becomes a
//! transient array of millions of JSON numbers.
use super::*;
use crate::{owned_codec, owned_inference::Budget};
use image::ImageEncoder;
use std::f32::consts::TAU;

pub(super) fn create(src: &Sources<'_>) -> Result<Vec<u8>> {
    let k = src.k;
    let cancel = AtomicBool::new(false);
    let mut budget = Budget::new(src.budget.decoded_bytes as u64, src.budget.fragment_work as u64 * 32);
    let surface = k.get("geometry").or_else(|| k.get("mesh").filter(|s| s.is_object() && s.get("index").is_none())).unwrap_or(k);
    if ["vertices","parts","components"].into_iter().any(|key| surface.get(key).is_some()) {
        let mut mesh = surface.clone();
        if mesh["vertices"].is_array() && mesh.get("material").is_none() && mesh.get("faceMaterials").is_none() {
            mesh["material"] = json!({
                "roughness":src.learned("roughness",0.58).clamp(0.,1.),
                "metallic":src.learned("metallic",0.).clamp(0.,1.)
            });
        }
        return Ok(owned_codec::glb(&mesh, &mut budget, &cancel)?.0);
    }
    if let Some(source) = k.get("mesh").filter(|s| s.is_number() || s.get("index").is_some()) {
        let edits = k["edits"].as_array().filter(|v| !v.is_empty())
            .ok_or("E_INPUT: an existing GLB needs Knowledge editing instructions")?;
        let request = json!({"schema":"asterion.e03-edit-original-glb/1","scene":k["scene"],"edits":edits});
        return owned_codec::revise_native_bytes(src.bytes(source)?, &request, &mut budget, &cancel);
    }

    let profile = surface.get("radiusProfile");
    let depth = surface.get("depthMap").or_else(|| k.get("depthMap"));
    let image = k.get("texture").or_else(|| k.get("image"));
    let default = json!(0);
    let image = image.or_else(|| (profile.is_none() && depth.is_none() && src.originals.len()==1).then_some(&default));
    let mut texture = image.map(|id| src.raster(id)).transpose()?;
    let height = number(surface, "heightMeters", 1., 1e-6, 1e6)? as f32;
    let shape = if let Some(rows) = profile {
        if depth.is_some() { return Err("E_CONFLICT: choose a rotational profile or a relief".into()); }
        let profile:Vec<[f32;2]> = serde_json::from_value(rows.clone())?;
        let detail = (src.learned("density",1.8).clamp(0.5,2.)*48.).round();
        let segments = surface.get("segments").map(|v| v.as_u64().ok_or("E_TYPE: integral radial segments"))
            .transpose()?.unwrap_or(detail as u64);
        Surface::revolve(&profile,usize::try_from(segments)?,src)?
    } else {
        let map = depth.map(|id| src.raster(id)).transpose()?;
        let field = map.as_ref().or(texture.as_ref())
            .ok_or("E_INPUT: E03 needs topology, a radial profile, a depth image or an editable model")?;
        Surface::relief(field,height,surface,src)?
    };
    if let Some(map) = &mut texture { picture::condition(src,map)?; }
    shape.pack(texture.as_ref(),surface,src,&mut budget,&cancel)
}

type Point = [f32;3];
struct Surface {
    positions:Vec<Point>,
    uv:Vec<[f32;2]>,
    triangles:Vec<[u32;3]>,
}

impl Surface {
    fn reserve(w:usize,h:usize,src:&Sources<'_>) -> Result<Self> {
        let n = w.checked_mul(h).filter(|&n| w>=2 && h>=2 && n<=src.budget.vertices)
            .ok_or("E_RESOURCE_EXHAUSTED: vertex budget for requested mesh")?;
        let count = (w-1)*(h-1)*2;
        if count>src.budget.triangles { return Err("E_RESOURCE_EXHAUSTED: triangle budget".into()); }
        Ok(Self{positions:Vec::with_capacity(n),uv:Vec::with_capacity(n),triangles:Vec::with_capacity(count)})
    }

    fn relief(field:&RgbaImage,height:f32,spec:&Value,src:&Sources<'_>) -> Result<Self> {
        let ratio = field.width() as f64 / field.height() as f64;
        let shape_ratio = src.learned("aspect",ratio).clamp(0.001,1000.);
        let width = number(spec,"widthMeters",height as f64 * shape_ratio,1e-9,1e10)? as f32;
        let depth = number(spec,"depthMeters",height as f64 * src.learned("depthRatio",0.18).clamp(0.001,4.),1e-10,1e10)? as f32;
        let grid = number(spec,"resolution",128.*src.learned("density",1.8).clamp(0.5,2.),2.,src.budget.vertices as f64)?;
        let w = (grid*ratio.min(1.)).round().min(field.width() as f64).max(2.) as usize;
        let h = (grid/ratio.max(1.)).round().min(field.height() as f64).max(2.) as usize;
        let mut geo = Self::reserve(w,h,src)?;
        // Integrate all samples in each cell. The full texture is retained
        // separately at its own resolution regardless of tessellation.
        let mut sums = vec![(0f64,0u32); w*h];
        for (x,y,p) in field.enumerate_pixels() {
            let i = (y as usize*h/field.height() as usize)*w + x as usize*w/field.width() as usize;
            sums[i].0 += (0.2126*p[0] as f64+0.7152*p[1] as f64+0.0722*p[2] as f64)*p[3] as f64/(255.*255.);
            sums[i].1 += 1;
        }
        for y in 0..h {
            for x in 0..w {
                let (s,n) = sums[y*w+x];
                let u = x as f32/(w-1) as f32;
                let v = y as f32/(h-1) as f32;
                if n==0 { return Err("E_SHAPE: a relief needs at least two rows and columns".into()); }
                geo.positions.push([(u-0.5)*width,(0.5-v)*height,depth*(s/n as f64) as f32]);
                geo.uv.push([u,v]);
                if x+1<w && y+1<h {
                    let i = (y*w+x) as u32;
                    let j = i+w as u32;
                    geo.triangles.extend([[i,j,i+1],[i+1,j,j+1]]);
                }
            }
        }
        Ok(geo)
    }

    // Radius/height pairs are in metres, ordered from bottom to top.
    // Axis endpoints become fans, never coincident rings of zero-area faces.
    fn revolve(profile:&[[f32;2]],segments:usize,src:&Sources<'_>) -> Result<Self> {
        if segments<3 || profile.len()<2 || profile.iter().any(|[r,y]| !r.is_finite()||!y.is_finite()||*r<0.) ||
            profile.windows(2).any(|p| p[0]==p[1] || p[1][1]<p[0][1] || (p[0][0]==0. && p[1][0]==0.)) {
            return Err("E_SHAPE: invalid rotational profile".into());
        }
        let w = segments.checked_add(1).ok_or("E_LIMIT: radial segments")?;
        let mut geo = Self::reserve(w,profile.len(),src)?;
        let mut prior = 0u32;
        for (j,&[radius,y]) in profile.iter().enumerate() {
            let start = u32::try_from(geo.positions.len())?;
            let pole = radius==0.;
            for i in 0..(if pole {1} else {w}) {
                let u = i as f32 / segments as f32;
                let (sin,cos) = if i==segments {(0.,1.)} else {(TAU*u).sin_cos()};
                geo.positions.push([radius*cos,y,-radius*sin]);
                geo.uv.push([u,1.-j as f32/(profile.len()-1) as f32]);
            }
            if j>0 {
                let lower = profile[j-1][0]>0.;
                for i in 0..segments as u32 {
                    let a = if lower {prior+i} else {prior};
                    let b = if pole {start} else {start+i};
                    if lower {geo.triangles.push([a,a+1,b]);}
                    if !pole {geo.triangles.push([if lower {a+1} else {a},b+1,b]);}
                }
            }
            prior=start;
        }
        Ok(geo)
    }

    fn normals(&self) -> Result<Vec<Point>> {
        let mut normals = vec![[0f32;3]; self.positions.len()];
        for &[a,b,c] in &self.triangles {
            let p = self.positions[a as usize];
            let sub = |i:u32| -> Point { std::array::from_fn(|k| self.positions[i as usize][k]-p[k]) };
            let (u,v) = (sub(b),sub(c));
            let n = [u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]];
            for point in [a,b,c] {
                for k in 0..3 { normals[point as usize][k] += n[k]; }
            }
        }
        for n in &mut normals {
            let len = n[0].hypot(n[1]).hypot(n[2]);
            if !len.is_finite()||len==0. {return Err("E_SHAPE: undefined surface normal".into());}
            for c in n {*c/=len;}
        }
        Ok(normals)
    }

    fn pack(self,texture:Option<&RgbaImage>,spec:&Value,src:&Sources<'_>,b:&mut Budget,c:&AtomicBool) -> Result<Vec<u8>> {
        let n = self.positions.len();
        let count = self.triangles.len()*3;
        let mut bytes=Vec::with_capacity(32*n+4*count);
        let mut min=[f32::MAX;3];
        let mut max=[f32::MIN;3];
        for p in &self.positions {
            for k in 0..3 {
                min[k]=min[k].min(p[k]);
                max[k]=max[k].max(p[k]);
                bytes.extend_from_slice(&p[k].to_le_bytes());
            }
        }
        for f in self.normals()?.into_iter().flatten().chain(self.uv.into_iter().flatten()) {
            bytes.extend_from_slice(&f.to_le_bytes());
        }
        for i in self.triangles.into_iter().flatten() {bytes.extend_from_slice(&i.to_le_bytes());}
        let roughness=number(spec,"roughness",src.learned("roughness",0.58),0.,1.)?;
        let metallic=number(spec,"metallic",src.learned("metallic",0.),0.,1.)?;
        let base:[f32;4]=spec.get("baseColor").map(|value|serde_json::from_value(value.clone())).transpose()?.unwrap_or([1.;4]);
        if base.iter().any(|x| !(0.0..=1.0).contains(x)) {return Err("E_RANGE: base color".into());}
        let name=src.k["title"].as_str().unwrap_or("Surface");
        let mut doc=json!({
            "asset":{"version":"2.0","generator":"Asterion E03"},"scene":0,"scenes":[{"nodes":[0]}],
            "nodes":[{"mesh":0,"name":name}],"meshes":[{"name":name,"primitives":[{
                "attributes":{"POSITION":0,"NORMAL":1,"TEXCOORD_0":2},"indices":3,"material":0}]}],
            "materials":[{"doubleSided":true,"pbrMetallicRoughness":{
                "baseColorFactor":base,"roughnessFactor":roughness,"metallicFactor":metallic}}],
            "bufferViews":[
                {"buffer":0,"byteOffset":0,"byteLength":12*n,"target":34962},
                {"buffer":0,"byteOffset":12*n,"byteLength":12*n,"target":34962},
                {"buffer":0,"byteOffset":24*n,"byteLength":8*n,"target":34962},
                {"buffer":0,"byteOffset":32*n,"byteLength":4*count,"target":34963}],
            "accessors":[
                {"bufferView":0,"componentType":5126,"count":n,"type":"VEC3","min":min,"max":max},
                {"bufferView":1,"componentType":5126,"count":n,"type":"VEC3"},
                {"bufferView":2,"componentType":5126,"count":n,"type":"VEC2"},
                {"bufferView":3,"componentType":5125,"count":count,"type":"SCALAR"}]
        });
        if let Some(image)=texture {
            let start=bytes.len();
            image::codecs::png::PngEncoder::new(&mut bytes).write_image(
                image.as_raw(),image.width(),image.height(),image::ExtendedColorType::Rgba8)?;
            let end=bytes.len();
            doc["bufferViews"].as_array_mut().ok_or("E_INTERNAL: GLB buffers")?.push(
                json!({"buffer":0,"byteOffset":start,"byteLength":end-start}));
            doc["images"]=json!([{"bufferView":4,"mimeType":"image/png"}]);
            doc["textures"]=json!([{"source":0}]);
            doc["materials"][0]["pbrMetallicRoughness"]["baseColorTexture"]=json!({"index":0});
        }
        if base[3]<1. || texture.is_some_and(|image|image.pixels().any(|p|p[3]<255)) {
            doc["materials"][0]["alphaMode"]=json!("BLEND");
        }
        doc["buffers"]=json!([{"byteLength":bytes.len()}]);
        while bytes.len()%4!=0 {bytes.push(0);}
        b.reserve(bytes.capacity() as u64)?;
        owned_codec::pack_glb(&doc,&bytes,b,c)
    }
}
