//! Ordinary portable straight-alpha sheet calibration. This is a measured
//! surface compositing law, not a volumetric, refractive or scattering model.
use super::{hash,json,position,srgb_decode,srgb_encode,NativeAsset,NativeView,RenderBudget,Result,Value};
use crate::{native_geometry::{orientation_2d,orientation_3d,Point},owned_inference::Budget,owned_mechanics::interval::Range};
use std::{cell::Cell,cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};

fn mid(v:Range)->f64{v.low+(v.high-v.low)*0.5}
fn intersect(a:Range,z:Range)->Result<Range>{
    let out=Range::interval(a.low.max(z.low),a.high.min(z.high));
    if !a.defined||!z.defined||!out.defined{return Err("E_EVIDENCE: originals disagree with one portable sheet law".into());}
    Ok(out)
}
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: optical capture array".into())}
fn rgb(v:&Value)->Result<[f64;3]>{
    let row=rows(v)?;if row.len()!=3{return Err("E_SHAPE: calibrated optical channels".into());}
    let mut out=[0.;3];for(i,x)in row.iter().enumerate(){out[i]=x.as_f64().filter(|v|(0. ..=1.).contains(v)).ok_or("E_RANGE: normalized calibrated optical channel")?;}Ok(out)
}
fn byte_rgb(v:&Value)->Result<[u8;3]>{
    let row=rows(v)?;if row.len()!=3{return Err("E_SHAPE: measured backing display channels".into());}
    let mut out=[0;3];for(i,x)in row.iter().enumerate(){out[i]=u8::try_from(x.as_u64().ok_or("E_TYPE: measured backing byte")?)?;}Ok(out)
}
fn bytes(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b)))
        .ok_or_else(||"E_EVIDENCE: immutable optical original or calibration SHA-256".into())
}
struct Capture{original:String,calibration:String,fit:bool,back:[u8;3],y:[Range;3],size:[u32;2],pixel:[u32;2],view:NativeView}
fn pair(v:&Value)->Result<[u32;2]>{
    let row=rows(v)?;if row.len()!=2{return Err("E_SHAPE: calibration pixel or image dimensions".into());}Ok([
        u32::try_from(row[0].as_u64().ok_or("E_TYPE: calibration column")?)?,
        u32::try_from(row[1].as_u64().ok_or("E_TYPE: calibration row")?)?])
}
fn backing(c:&Capture,i:usize)->f64{f64::from(srgb_decode(f32::from(c.back[i])/255.))}
impl Capture{
    fn read(value:&Value,original:String,frame:&Value,shell:&Value)->Result<Self>{
        if value["schema"]!="asterion.calibrated-alpha-sheet-original/1"||value["frame"]!=*frame||value["component"]!=*shell||
            value["scope"]!="single-isolated-screen-composite-no-refraction-or-scattering"||value["unclipped"]!=true||
            !value["camera"].is_object(){return Err("E_EVIDENCE: explicit registered uniform backing and isolated sheet original".into());}
        let calibration=bytes(&value["calibrationSha256"])?.to_owned();
        let fit=match value["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,
            _=>return Err("E_EVIDENCE: explicit fit or independent held-out sheet original role".into())};
        let back=byte_rgb(&value["backingSrgb8"])?;
        let sample=rgb(&value["throughSheetLinearRgb"])?;
        let uncertainty=rgb(&value["throughSheetAbsoluteUncertainty"])?;
        let mut y=[Range::exact(0.);3];
        for k in 0..3{
            if !(0.<uncertainty[k]&&uncertainty[k]<=0.02){return Err("E_EVIDENCE: actual bounded nonzero calibrated sheet sample uncertainty".into());}
            let band=Range::exact(sample[k]).add(Range::interval(-uncertainty[k],uncertainty[k]));
            y[k]=intersect(band,Range::interval(0.,1.))?;
        }
        let size=pair(&value["extent"])?;let pixel=pair(&value["sheetPixel"])?;
        if size[0]==0||size[1]==0||u64::from(size[0])*u64::from(size[1])>65536||
            pixel[0]>=size[0]||pixel[1]>=size[1]{return Err("E_LIMIT: calibrated sheet raster aperture".into());}
        let view=NativeView::from_value(&json!({"mode":"surface","camera":value["camera"],"background":[back[0],back[1],back[2],255],
            "lighting":{"ambient":[0,0,0],"directional":[],"exposure":1,"toneMap":"linear"}}))?;
        Ok(Self{original,calibration,fit,back,y,size,pixel,view})
    }
}
fn render_bound(b:&Budget)->RenderBudget{
    let mut limits=RenderBudget::default();
    limits.decoded_bytes=limits.decoded_bytes.min(usize::try_from(b.max_bytes.saturating_sub(b.live_bytes)).unwrap_or(usize::MAX));
    limits.fragment_work=limits.fragment_work.min(b.max_work.saturating_sub(b.work));limits
}
fn exact_same_sheet(native:&NativeAsset,decoded:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let (a,z)=match (native.asset.instances.as_slice(),decoded.asset.instances.as_slice()){
        ([a],[z])=>(a,z),_=>return Err("E_SCOPE: calibrated single-sheet must render exactly one portable primitive".into())};
    b.charge(u64::try_from(a.geometry.positions.len())?.saturating_mul(48).saturating_add(256),c)?;
    if a.geometry.triangles!=z.geometry.triangles||a.geometry.positions.len()!=z.geometry.positions.len()||
        a.geometry.positions.iter().zip(&z.geometry.positions).any(|(a_point,z_point)|position(a.world,*a_point)!=position(z.world,*z_point)){
        return Err("E_INTEGRITY: reopened standard sheet changed actual world triangle coordinates".into());
    }
    let a=&native.asset.materials[a.material];let z=&decoded.asset.materials[z.material];
    if !(a.unlit&&z.unlit&&a.blend&&z.blend&&a.double_sided&&z.double_sided&&a.base==z.base){
        return Err("E_INTEGRITY: independent standard material differs from actual native thin alpha layer".into());
    }
    Ok(())
}
fn check_shape(part:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let source=rows(part.get("vertices").or_else(||part.get("positions")).ok_or("E_TYPE: thin sheet world coordinates")?)?;
    let topology=rows(part.get("triangles").or_else(||part.get("faces")).ok_or("E_TYPE: thin sheet indexed faces")?)?;
    if source.len()<3||topology.is_empty(){return Err("E_SHAPE: actual triangulated thin surface".into());}
    b.with_live_scope(|b|{
        let bytes=u64::try_from(source.len())?.checked_mul(32)
            .and_then(|n|n.checked_add((topology.len() as u64).checked_mul(128)?)).ok_or("E_LIMIT: planar sheet spatial validation")?;
        b.reserve(bytes)?;
        let mut points=Vec::<Point>::new();points.try_reserve_exact(source.len())?;
        for vertex in source{b.charge(16,c)?;points.push(super::vector3(vertex)?.map(f64::from));}
        let face=|row:&Value|->Result<[usize;3]>{
            let f=rows(row)?;if f.len()!=3{return Err("E_SHAPE: exact sheet triangle".into());}
            let mut idx=[0;3];for(k,v)in f.iter().enumerate(){idx[k]=usize::try_from(v.as_u64().ok_or("E_TYPE: sheet vertex index")?)?;
                if idx[k]>=points.len(){return Err("E_RANGE: actual sheet vertex".into());}}
            if idx[0]==idx[1]||idx[1]==idx[2]||idx[2]==idx[0]{return Err("E_GEOMETRY: degenerate repeated sheet vertex".into());}Ok(idx)
        };
        let first=face(&topology[0])?;
        let project=|i:usize,axis:usize|[points[i][(axis+1)%3],points[i][(axis+2)%3]];
        let orient=|indices:[usize;3],axis:usize,b:&mut Budget|
            orientation_2d(indices.map(|i|project(i,axis)),b,c);
        let mut axis=None;for a in 0..3{if orient(first,a,b)?!=Ordering::Equal{axis=Some(a);break;}}
        let axis=axis.ok_or("E_GEOMETRY: nondegenerate thin sheet plane")?;
        for p in &points{
            if orientation_3d([points[first[0]],points[first[1]],points[first[2]],*p],b,c)?!=Ordering::Equal{
                return Err("E_GEOMETRY: a measured sheet cannot blend separately stacked or nonplanar faces".into());
            }
        }
        let mut sweep=Vec::new();sweep.try_reserve_exact(topology.len())?;
        for row in topology{
            let ix=face(row)?;let winding=orient(ix,axis,b)?;
            if winding==Ordering::Equal{return Err("E_GEOMETRY: degenerate sheet face".into());}
            let v=ix.map(|i|project(i,axis));
            let lower=[v[0][0].min(v[1][0]).min(v[2][0]),v[0][1].min(v[1][1]).min(v[2][1])];
            let upper=[v[0][0].max(v[1][0]).max(v[2][0]),v[0][1].max(v[1][1]).max(v[2][1])];
            sweep.push((lower,upper,ix,winding));
        }
        b.charge((sweep.len() as u64).checked_mul(2+u64::from(sweep.len().max(1).ilog2())).ok_or("E_LIMIT: planar support sweep ordering")?,c)?;
        sweep.sort_unstable_by(|a,z|a.0[0].total_cmp(&z.0[0]));
        // A separating edge of either convex triangle excludes positive-area
        // overlap. This includes exact edge sharing without double opacity.
        let separates=|ix:[usize;3],winding:Ordering,other:[usize;3],b:&mut Budget|->Result<bool>{
            for edge in 0..3{
                let (p,q)=(ix[edge],ix[(edge+1)%3]);let mut outside=true;
                for v in other{if orient([p,q,v],axis,b)?==winding{outside=false;break;}}
                if outside{return Ok(true);}
            }Ok(false)
        };
        for (i,(low,high,ix,winding)) in sweep.iter().enumerate(){
            for (zlow,zhigh,zix,zwind) in &sweep[i+1..]{
                b.charge(1,c)?;
                if zlow[0]>=high[0]{break;}
                if zlow[1]>=high[1]||zhigh[1]<=low[1]{continue;}
                if !separates(*ix,*winding,*zix,b)?&&!separates(*zix,*zwind,*ix,b)?{
                    return Err("E_GEOMETRY: measured sheet has positive-area duplicate compositing support".into());
                }
            }
        }Ok(())
    })
}

fn observe(asset:&NativeAsset,fit:&Capture,alpha:u8,b:&mut Budget,c:&AtomicBool)->Result<[u8;4]>{
    b.with_live_scope(|b|{
        let policy=render_bound(b);b.charge(policy.fragment_work,c)?;let mut spent=0;
        let raster=asset.render_observed(fit.size[0],fit.size[1],&fit.view,&policy,c,1,&mut spent);
        b.settle_admitted_work(policy.fragment_work,spent)?;let raster=raster?;
        b.reserve(raster.resident_bytes()?)?;
        let at=usize::try_from(fit.pixel[1]*fit.size[0]+fit.pixel[0])?;
        if !raster.depth()[at].is_finite()||raster.front_fragment_opacity()[at]!=alpha{
            return Err("E_SCOPE: independently measured pixel does not see the exact single sheet surface".into());
        }
        Ok(raster.rgba()[at*4..at*4+4].try_into()?)
    })
}

fn sheet_shape<'a>(asset:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<&'a Value>{
        let parts=rows(&asset["components"])?;
        let part=parts.first().ok_or("E_SHAPE: actual retained native pane")?;
        if parts.len()!=1||!asset["parts"].is_null()||asset["lengthUnit"]!="m"||!asset["frame"].is_string()||!asset["timeline"].is_null()||
            !asset["sourceGltf"].is_null()||!part["id"].is_string()||
            ["parentComponent","transform","nodeTransform","localTransform","translation","rotation","scale","colors","skin","joint_indices","weights","morphTargets","morph_targets","faceMaterials"]
                .iter().any(|key|part.get(*key).is_some_and(|v|!v.is_null()&&!v.as_array().is_some_and(Vec::is_empty))){
            return Err("E_SCOPE: single static known metric unlayered uncolored pane".into());
        }
        if !part["vertices"].is_array()||!part["triangles"].is_array()||
            part.get("faces").is_some_and(|f|f!=&part["triangles"])||
            part.get("positions").is_some_and(|f|f!=&part["vertices"]){
            return Err("E_BINDING: unambiguous editable-construction mesh channels are needed for standard export".into());
        }
        check_shape(part,b,c)?;
        Ok(part)
}
fn read_captures(asset:&Value,part:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Capture>>{
        let inputs=rows(originals)?;
        if !(3..=32).contains(&inputs.len()){return Err("E_LIMIT: bounded actual optical fit and holdout originals".into());}
        b.reserve(u64::try_from(inputs.len())?.checked_mul(4096).ok_or("E_LIMIT: calibrated sheet originals")?)?;
        let mut original_set=BTreeSet::new();let mut calibrations=BTreeSet::new();let mut captures=Vec::new();
        for raw in inputs{
            let capture=b.with_live_scope(|b|{
                if raw.pointer("/bytes/nativeBytes").is_none(){return Err("E_EVIDENCE: actual bytes of the signed original sheet calibration are required".into());}
                let (value,sha)=super::volume_acquisition::parse_original(raw,b,c)?;
                b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                if raw["sha256"]!=sha.as_str()||raw["resourcePin"]["sha256"]!=sha.as_str()||
                    ["namespace","revision","object"].iter().any(|key|raw["resourcePin"][*key].as_str().is_none_or(str::is_empty))||
                    raw["resourcePin"]["namespace"]!=raw["handle"]["namespace"]||
                    raw["resourcePin"]["revision"]!=raw["handle"]["revision"]||
                    raw["resourcePin"]["object"]!=raw["handle"]["object"]{
                    return Err("E_EVIDENCE: exact measured sheet source pins".into());
                }
                Capture::read(&value,sha,&asset["frame"],&part["id"])
            })?;
            if !original_set.insert(capture.original.clone())||!calibrations.insert(capture.calibration.clone()){
                return Err("E_EVIDENCE: independently acquired sheet original and calibration identity cannot repeat".into());
            }
            captures.push(capture);
        }
        Ok(captures)
}
fn fit_material(captures:&[Capture],b:&mut Budget,c:&AtomicBool)->Result<([f32;4],Range)>{
        let fit=captures.iter().filter(|v|v.fit).collect::<Vec<_>>();
        let heldout=captures.iter().filter(|v|!v.fit).collect::<Vec<_>>();
        if fit.len()<2||heldout.is_empty()||heldout.iter().any(|v|fit.iter().any(|w|w.back==v.back)){
            return Err("E_EVIDENCE: separate calibrated original backing required in the held-out cohort".into());
        }
        // B is independently calibrated in the standard sRGB display space,
        // then represented in linear light by the existing display transfer.
        // Simultaneously constrain the same scalar slope over every channel.
        let mut transmission=Range::interval(1./255.,254./255.);
        let mut pair_count=0u64;
        for (i,a) in fit.iter().enumerate(){for z in &fit[i+1..]{for k in 0..3{
            b.charge(32,c)?;
            let input=Range::exact(backing(z,k)).sub(Range::exact(backing(a,k)));
            if input.low.abs().min(input.high.abs())<0.1||input.low<=0.&&input.high>=0.{continue;}
            let slope=z.y[k].sub(a.y[k]).div(input);transmission=intersect(transmission,slope)?;
            pair_count+=1;
        }}}
        if pair_count==0||transmission.high-transmission.low>0.05{
            return Err("E_UNIDENTIFIED: originals do not resolve neutral sheet transmittance".into());
        }
        let alpha=((1.-mid(transmission))*255.).round() as u8;
        let slope=1.-f64::from(alpha)/255.;
        if !(1..=254).contains(&alpha)||slope<transmission.low||slope>transmission.high{
            return Err("E_UNIDENTIFIED: bounded renderer alpha cannot represent the calibrated coefficient".into());
        }
        let mut channels=[0f32;4];channels[3]=f32::from(alpha)/255.;
        for k in 0..3{
            let mut fg=Range::interval(0.,1.);
            for v in &fit{
                b.charge(32,c)?;
                fg=intersect(fg,v.y[k].sub(Range::exact(slope).mul(Range::exact(backing(v,k))))
                    .div(Range::exact(1.-slope)))?;
            }
            if fg.high-fg.low>0.12{return Err("E_UNIDENTIFIED: actual fit originals do not resolve sheet foreground".into());}
            let display=(srgb_encode(mid(fg) as f32)*255.).round().clamp(0.,255.);
            channels[k]=srgb_decode(display/255.);
        }
        Ok((channels,transmission))
}
fn observe_originals(native:&NativeAsset,independent:&NativeAsset,captures:&[Capture],alpha:u8,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
        b.reserve(u64::try_from(captures.len())?.checked_mul(1024).ok_or("E_LIMIT: retained optical observation rows")?)?;
        let mut observed=Vec::new();
        for original in captures{
            let a=observe(native,original,alpha,b,c)?;
            let z=observe(independent,original,alpha,b,c)?;
            if a!=z||a[3]!=255||a[..3].iter().enumerate().any(|(k,v)|{
                let value=f64::from(srgb_decode(f32::from(*v)/255.));value<original.y[k].low||value>original.y[k].high
            }){return Err("E_UNACCEPTED: actual native or reopened standard sheet pixels disagree with measured originals".into());}
            observed.push(json!({"originalSha256":original.original,"calibrationSha256":original.calibration,
                "partition":if original.fit{"fit"}else{"heldout"},"measuredPixel":original.pixel,"reopenedRgba":z}));
        }
        Ok(observed)
}

fn sheet_material(channels:[f32;4])->Value{
    json!({"id":"measured-portable-straight-alpha-sheet","base_color":channels,
        "metallic":0,"roughness":1,"unlit":true,"doubleSided":true,"alphaMode":"BLEND"})
}
fn sheet_boundary(asset:&NativeAsset,b:&mut Budget,c:&AtomicBool)->Result<String>{
    let shell=asset.asset.instances.first().filter(|_|asset.asset.instances.len()==1)
        .ok_or("E_BINDING: exact measured sheet world geometry")?;
    b.charge(u64::try_from(shell.geometry.positions.len())?.checked_add(u64::try_from(shell.geometry.triangles.len())?)
        .and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: independently decoded sheet boundary")?,c)?;
    super::volume_absorption::posed_boundary_digest(shell,c)
}
fn sheet_proof(asset:&Value,originals:&Value,sha:&Value,boundary:String,observed:Vec<Value>,channels:[f32;4],transmission:Range)->Value{
    json!({"state":"verified-structure","sourceSha256":sha,
        "frame":asset["frame"],"component":asset["components"][0]["id"],
        "actualWorldBoundarySha256":boundary,"retainedOriginals":originals,
        "sameWorldTriangles":true,"sameStandardUnlitBlend":true,"observedOriginals":observed,
        "heldoutUsedForFitting":false,"foregroundLinearRgba":channels,
        "compatibleTransmission":[transmission.low,transmission.high],
        "scope":"single thin nonrefracting straight-alpha sheet in observed original views; no bulk transport claimed"})
}

/// Refit from original immutable backing observations, reopen the actual
/// retained GLB bytes (not a fresh encoding) and re-observe both partitions
/// on the exact native editable sheet and the conventional artifact.
pub(crate) fn verify_saved(asset:&Value,raw:&[u8],proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let part=sheet_shape(asset,b,c)?;
        let source=bytes(&proof["sourceSha256"])?;
        b.charge(u64::try_from(raw.len())?.div_ceil(8)+1,c)?;
        if proof!=&asset["extras"]["asterionMeasuredPortableSheet"]||proof["state"]!="verified-structure"||
            hash(raw)!=source||proof["heldoutUsedForFitting"]!=false||
            proof["frame"]!=asset["frame"]||proof["component"]!=part["id"]{
            return Err("E_EVIDENCE: exact retained original sheet and actual conventional artifact identity".into());
        }
        let originals=&proof["retainedOriginals"];
        let captures=read_captures(asset,part,originals,b,c)?;
        let (channels,transmission)=fit_material(&captures,b,c)?;
        let alpha=(channels[3]*255.).round() as u8;
        let slot=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: retained measured sheet material slot")?)?;
        if rows(&asset["materials"])?.get(slot)!=Some(&sheet_material(channels)){
            return Err("E_BINDING: saved measured sheet differs from actual independent fit".into());
        }
        let native=b.with_live_scope(|b|{
            let policy=render_bound(b);b.charge(policy.fragment_work,c)?;let count=Cell::new(0);
            let scene=NativeAsset::from_mesh_resources_observed(asset,json!({}),&policy,&|_,_,_|Err("E_DEPENDENCY: measured pane cannot use unresolved texture".into()),c,&count);
            b.settle_admitted_work(policy.fragment_work,count.get())?;scene
        })?;
        b.reserve(native.resident_bytes()?)?;
        let decoded=b.with_live_scope(|b|{
            let policy=render_bound(b);b.charge(policy.fragment_work,c)?;let count=Cell::new(0);
            let scene=NativeAsset::load_observed(raw,&Value::Null,json!({}),&policy,c,&count);
            b.settle_admitted_work(policy.fragment_work,count.get())?;scene
        })?;
        b.reserve(decoded.resident_bytes()?)?;
        exact_same_sheet(&native,&decoded,b,c)?;
        let boundary=sheet_boundary(&native,b,c)?;
        if boundary!=bytes(&proof["actualWorldBoundarySha256"])?||sheet_boundary(&decoded,b,c)?!=boundary{
            return Err("E_BINDING: retained measured sheet world boundary changed".into());
        }
        let observed=observe_originals(&native,&decoded,&captures,alpha,b,c)?;
        let retained=crate::native_program::value_bytes(originals,b.max_bytes.saturating_sub(b.live_bytes),0)?
            .checked_add(8192).ok_or("E_LIMIT: actual independently replayed sheet evidence")?;
        b.reserve(retained)?;b.charge(retained.div_ceil(8)+1,c)?;
        let expected=sheet_proof(asset,originals,&proof["sourceSha256"],boundary.clone(),observed,channels,transmission);
        if expected!=*proof{
            return Err("E_EVIDENCE: original optical fit or independent native and GLB observation receipt changed".into());
        }
        let fit=captures.iter().filter(|v|v.fit).count();
        Ok(json!({"schema":"asterion.e03-native-saved-portable-sheet/1",
            "state":"reopened-native-and-conventional-original-radiance",
            "mechanism":"independent-original-backing-fit-and-actual-retained-glb-replay",
            "sourceSha256":source,"actualWorldBoundarySha256":boundary,
            "fitOriginalsReopened":fit,"heldoutOriginalsReopened":captures.len()-fit,
            "heldoutUsedForFitting":false,"conventionalExportAvailable":true}))
    })
}

pub(crate) fn acquire(asset:&Value,originals:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|{
        let part=sheet_shape(asset,b,c)?;
        let slot=usize::try_from(part["material"].as_u64().ok_or("E_BINDING: measured pane material")?)?;
        if rows(&asset["materials"])?.get(slot).is_none_or(|v|v["id"]!="unmeasured-diagnostic-surface"){
            return Err("E_AUTHORITY: a measured sheet cannot overwrite an authored material law".into());
        }
        let captures=read_captures(asset,part,originals,b,c)?;
        let (channels,transmission)=fit_material(&captures,b,c)?;
        let alpha=(channels[3]*255.).round() as u8;
        let size=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(size.checked_add(8192).ok_or("E_LIMIT: retained measured sheet representation")?)?;
        let mut result=asset.clone();
        let materials=result["materials"].as_array_mut().ok_or("E_TYPE: native pane materials")?;
        let slot=materials.len();
        materials.push(sheet_material(channels));
        result["components"][0]["material"]=json!(slot);
        let native=b.with_live_scope(|b|{
            let policy=render_bound(b);b.charge(policy.fragment_work,c)?;let count=Cell::new(0);
            let scene=NativeAsset::from_mesh_resources_observed(&result,json!({}),&policy,&|_,_,_|Err("E_DEPENDENCY: measured pane cannot use unresolved texture".into()),c,&count);
            b.settle_admitted_work(policy.fragment_work,count.get())?;scene
        })?;
        b.reserve(native.resident_bytes()?)?;
        let encoded=b.with_live_scope(|b|{
            let clone=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(clone)?;
            crate::owned_codec::encode(&json!({"schema":"asterion.codec/1","format":"glb","input":"media"}),&json!({"media":result}),b,c)
        })?;
        b.reserve(crate::native_program::value_bytes(&encoded,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        let independent=b.with_live_scope(|b|{
            let raw=crate::owned_codec::checked_source_bytes(&encoded,b,c)?;
            if encoded["sha256"]!=hash(&raw).as_str(){return Err("E_INTEGRITY: actual emitted sheet GLB digest".into());}
            let p=render_bound(b);b.charge(p.fragment_work,c)?;let count=Cell::new(0);
            let scene=NativeAsset::load_observed(&raw,&Value::Null,json!({}),&p,c,&count);
            b.settle_admitted_work(p.fragment_work,count.get())?;scene
        })?;
        b.reserve(independent.resident_bytes()?)?;
        exact_same_sheet(&native,&independent,b,c)?;
        let observed=observe_originals(&native,&independent,&captures,alpha,b,c)?;
        let boundary=sheet_boundary(&native,b,c)?;
        let retained=crate::native_program::value_bytes(originals,b.max_bytes.saturating_sub(b.live_bytes),0)?
            .checked_mul(3).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: retained actual sheet originals")?;
        b.reserve(retained)?;b.charge(retained.div_ceil(8)+1,c)?;
        let export=sheet_proof(&result,originals,&encoded["sha256"],boundary,observed,channels,transmission);
        result["extras"]["asterionMeasuredPortableSheet"]=export.clone();
        Ok(json!({"asset":result,"encoded":encoded,"exportVerification":export}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(result)
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn fits_pinned_original_backing_and_reopens_actual_standard_alpha_over_disjoint_backing()->Result<()>{
        let c=AtomicBool::new(false);
        let mut budget=Budget::new(96<<20,200_000_000);
        let asset=json!({"frame":"world","lengthUnit":"m","materials":[{"id":"unmeasured-diagnostic-surface",
            "base_color":[0.5,0.5,0.5,1],"metallic":0,"roughness":1}],"components":[{"id":"pane","material":0,
            "vertices":[[-1,-1,0],[1,-1,0],[1,1,0],[-1,1,0]],"triangles":[[0,1,2],[0,2,3]]}]});
        let camera=json!({"projection":"orthographic","position":[0,0,4],"target":[0,0,0],"up":[0,1,0],
            "height":3,"near":0.1,"far":10});
        let original=|i,back:[u8;3],corrupt:bool|->Result<Value>{
            let fg=[96u8,128,176];
            let measured=std::array::from_fn::<_,3,_>(|k|{
                let a=128./255.;let linear=|v|f64::from(srgb_decode(f32::from(v)/255.));
                a*linear(fg[k])+(1.-a)*linear(back[k])+if corrupt&&k==0{0.12}else{0.}
            });
            let raw=serde_json::to_vec(&json!({"schema":"asterion.calibrated-alpha-sheet-original/1","frame":"world","component":"pane",
                "scope":"single-isolated-screen-composite-no-refraction-or-scattering","unclipped":true,
                "partition":if i<3{"fit"}else{"heldout"},"calibrationSha256":format!("{i:064x}"),"camera":camera,
                "backingSrgb8":back,"throughSheetLinearRgb":measured,"throughSheetAbsoluteUncertainty":[0.008,0.008,0.008],
                "extent":[24,24],"sheetPixel":[12,10]}))?;
            let digest=hash(&raw);let pin=json!({"namespace":"meter","revision":"fixed","object":format!("sample-{i}"),"sha256":digest});
            Ok(json!({"handle":pin,"resourcePin":pin,"sha256":digest,"bytes":{"nativeBytes":raw}}))
        };
        let fit=[original(1,[0,0,0],false)?,original(2,[255,255,255],false)?];
        let held=original(3,[180,75,215],false)?;
        let result=acquire(&asset,&json!([fit[0],fit[1],held]),&mut budget,&c)?;
        let proof=&result["exportVerification"];
        assert_eq!(proof["state"],"verified-structure");
        assert_eq!(proof["observedOriginals"][2]["partition"],"heldout");
        assert_eq!(proof["sourceSha256"],result["encoded"]["sha256"]);
        assert_eq!(proof["heldoutUsedForFitting"],false);
        let mut replay_budget=Budget::new(96<<20,200_000_000);
        let raw=crate::owned_codec::checked_source_bytes(&result["encoded"],&mut replay_budget,&c)?;
        let replay=verify_saved(&result["asset"],&raw,proof,&mut replay_budget,&c)?;
        assert_eq!(replay["fitOriginalsReopened"],2);
        assert_eq!(replay["heldoutOriginalsReopened"],1);
        assert_eq!(replay["conventionalExportAvailable"],true);
        let mut altered=result["asset"].clone();
        altered["extras"]["asterionMeasuredPortableSheet"]["retainedOriginals"][2]["bytes"]["nativeBytes"][0]=json!(0);
        let mut replay_budget=Budget::new(96<<20,200_000_000);
        assert!(verify_saved(&altered,&raw,&altered["extras"]["asterionMeasuredPortableSheet"],&mut replay_budget,&c).is_err());
        let mut altered=result["asset"].clone();
        altered["components"][0]["vertices"][0][0]=json!(-1.125);
        let mut replay_budget=Budget::new(96<<20,200_000_000);
        assert!(verify_saved(&altered,&raw,proof,&mut replay_budget,&c).is_err());
        let mut changed_bytes=raw.clone();changed_bytes[0]^=1;
        let mut replay_budget=Budget::new(96<<20,200_000_000);
        assert!(verify_saved(&result["asset"],&changed_bytes,proof,&mut replay_budget,&c).is_err());
        let mut budget=Budget::new(96<<20,200_000_000);
        assert!(acquire(&asset,&json!([fit[0],fit[1],original(3,[180,75,215],true)?]),&mut budget,&c).is_err());
        let mut duplicate=asset.clone();duplicate["components"][0]["triangles"][1]=json!([0,1,2]);
        let mut budget=Budget::new(96<<20,200_000_000);
        assert!(acquire(&duplicate,&json!([fit[0],fit[1],held]),&mut budget,&c).is_err());
        Ok(())
    }
}
