//! Existing E04 camera, with one retained E03 rectified mesh or a direct
//! skinned rig. Triangle input is paged in original order. The host holds
//! only the current ordered depth window, never the whole decoded mesh.
use super::*;
use sha2::Digest as _;

#[path="native_animation_pivots.rs"]pub(crate) mod pivots;
#[path="native_animation_watch.rs"]pub(super) mod watch;
#[path="native_animation_texture.rs"]mod texture;
const FACE:usize=3*5*4;
fn digest(bytes:&[u8])->String{format!("{:x}",Sha256::digest(bytes))}
fn clock(q:&Value)->Result<String>{
    let legacy=digest(&serde_json::to_vec(&json!([
        q["from"],q["to"],q["interpolation"],q["duration"],q["offset"],q["count"]
    ]))?);
    if let Some(point)=q.get("watch"){
        return Ok(digest(&serde_json::to_vec(&json!(["keyed-surface/1",legacy,q["cameraKeys"],q["focus"],point]))?))
    }
    if q.get("cameraKeys").is_none()&&q.get("focus").is_none(){return Ok(legacy)}
    Ok(digest(&serde_json::to_vec(&json!(["keyed-staged/1",legacy,q["cameraKeys"],q["focus"]]))?))
}
pub(in super::super) fn reserve(q:&Value,w:usize,h:usize)->Result<u64>{
    let n=operative::field(q,"triangles")?.len();
    let (face,extra)=pivots::layout(&q["placement"])?;
    if n==0||n%(face*2)!=0{return Err("E_SHAPE: E03 triangle page".into())}
    let cue=q["shapeWindow"]["power"].as_array().map_or(0,Vec::len).checked_mul(192).ok_or("E_LIMIT: shape clock")?;
    let watch=if q.get("watch").is_some(){product(&[positive(&q["count"])?,192])?}else{0};
    let atlas=texture::reserve(w,h)?;
    Ok(u64::try_from(n.checked_add(65536).and_then(|v|v.checked_add(extra)).and_then(|v|v.checked_add(cue))
        .and_then(|v|v.checked_add(watch))
        .ok_or("E_LIMIT: surface page")?)?.checked_add(atlas).ok_or("E_LIMIT: surface atlas")?)
}

fn unpack(row:&Value,n:usize,b:&mut Budget<'_>)->Result<Vec<u8>>{
    b.charge(n as u64*20,0)?;
    let bytes=super::super::super::canvas::bytes(operative::field(row,"data")?,n)?;
    if digest(&bytes)!=operative::field(row,"sha256")?{return Err("E_INTEGRITY: E04 surface bytes".into())}
    Ok(bytes)
}
pub(super) fn depth(q:&Value,n:usize,b:&mut Budget<'_>)->Result<Option<Vec<u8>>>{
    let Some(stage)=q.get("surface") else{return Ok(None)};
    let total=positive(&stage["total"])?;
    if stage["camera"]!=clock(q)?||stage["consumed"]!=total{
        return Err("E_CLOCK: incomplete surface or changed shot".into())
    }
    if stage.get("supportPlaneChecked").is_some()&&
        (stage["supportPlaneChecked"]!=true||stage.get("anchorWorld").is_none()){
        return Err("E_INTEGRITY: E04 support plane missing its actual planted witness".into())
    }
    if stage.get("anchorWorld").is_some()||stage.get("anchorObserved").is_some(){
        let world=vecn::<3>(&stage["anchorWorld"])?;
        if stage["anchorObserved"]!=true||world[2]>0.{
            return Err("E_INTEGRITY: incomplete E04 planted-point witness".into())
        }
    }
    if let Some(v)=stage.get("skinPose"){
        let pose=v.as_str().ok_or("E_INTEGRITY: E04 posed surface")?;
        if pose.len()!=64||!pose.bytes().all(|v|v.is_ascii_hexdigit()){
            return Err("E_INTEGRITY: E04 posed surface witness".into())
        }
    }
    if let Some(v)=stage.get("weightDigest"){
        let hash=v.as_str().ok_or("E_INTEGRITY: E04 shape weight")?;
        if stage.get("skinPose").is_none()||hash.len()!=64||!hash.bytes().all(|ch|ch.is_ascii_hexdigit()&&!ch.is_ascii_uppercase()){
            return Err("E_INTEGRITY: E04 shape samples require a tied pose".into())
        }
    }
    if let Some(values)=stage.get("additionalWeightDigests"){
        let values=values.as_array().ok_or("E_INTEGRITY: independent E04 shape clocks")?;
        if stage.get("skinPose").is_none()||values.is_empty()||values.iter().any(|v|v.as_str().is_none_or(|hash|hash.len()!=64||!hash.bytes().all(|ch|ch.is_ascii_hexdigit()&&!ch.is_ascii_uppercase()))){
            return Err("E_INTEGRITY: independent E04 shape clock requires tied skin pose".into());
        }
    }
    let data=unpack(stage,n,b)?;
    for pixel in data.chunks_exact(8){
        let depth=f32::from_le_bytes(pixel[..4].try_into()?);
        if pixel[7]==0{
            if pixel.iter().any(|x|*x!=0){return Err("E_INTEGRITY: invalid empty depth pixel".into())}
        }else if pixel[7]!=255||!depth.is_finite()||depth>0.{
            return Err("E_GEOMETRY: invalid projected surface depth".into())
        }
    }
    Ok(Some(data))
}

fn vecn<const N:usize>(row:&Value)->Result<[f64;N]>{
    let values=row.as_array().filter(|v|v.len()==N).ok_or("E_SHAPE: E04 metric motion channels")?;
    let mut out=[0.;N];
    for (x,v) in out.iter_mut().zip(values){*x=finite(v)?;}
    Ok(out)
}
fn dot(a:[f64;3],b:[f64;3])->f64{a[0]*b[0]+a[1]*b[1]+a[2]*b[2]}
fn turn(degrees:f64)->[f64;2]{let t=degrees.to_radians();[libm::cos(t),libm::sin(t)]}

struct Shot {
    pose:Option<pivots::Pose>,
    center:[f64;3],scale:f64,origin:[f64;3],pitch:[f64;2],yaw:[f64;2],roll:[f64;2],
    eye:[f64;3],right:[f64;3],down:[f64;3],forward:[f64;3],lens:f64,bank:[f64;2],support_plane:Option<f64>,
}
impl Shot{
    fn new(center:[f64;3],diagonal:f64,placement:[f64;7],camera:[f64;7])->Result<Self>{
        let [ox,oy,oz,span,pitch,yaw,roll]=placement;
        let [x,y,d,ax,ay,bank,field]=camera;
        if !diagonal.is_finite()||diagonal<=0.||span<=0.||oz+span/2.>0.||oz-span/2.<=-d{
            return Err("E_GEOMETRY: lit mesh must fit between the eye and backdrop".into())
        }
        let forward=unit([ax-x,ay-y,d])?;
        let right=unit(cross([0.,1.,0.],forward))?;
        let down=cross(forward,right);
        Ok(Self{center,scale:span/diagonal,origin:[ox,oy,oz],pose:None,
            pitch:turn(pitch),yaw:turn(yaw),roll:turn(roll),eye:[x,y,-d],
            right,down,forward,lens:libm::tan(field.to_radians()*0.5),bank:turn(bank),support_plane:None})
    }
    // From glTF (+Y up, -Z view) to shot (+Y down, +Z view).
    fn transform_local(&self,v:[f64;3])->[f64;3]{
        let x=(v[0]-self.center[0])*self.scale;
        let y=(self.center[1]-v[1])*self.scale;
        let z=(self.center[2]-v[2])*self.scale;
        let [c,s]=self.pitch;let (y,z)=(y*c-z*s,y*s+z*c);
        let [c,s]=self.yaw;let (x,z)=(x*c+z*s,z*c-x*s);
        let [c,s]=self.roll;let (x,y)=(x*c-y*s,x*s+y*c);
        [x,y,z]
    }
    fn point(&self,local:[f64;3])->[f64;3]{
        let v=self.transform_local(local);
        std::array::from_fn(|k|self.origin[k]+v[k])
    }
    fn pin(&mut self,local:[f64;3],world:[f64;3])->Result<()>{
        let v=self.transform_local(local);
        self.origin=std::array::from_fn(|k|world[k]-v[k]);
        let actual=self.point(local);
        for k in 0..3{
            let tolerance=f64::EPSILON*16.*world[k].abs().max(v[k].abs()).max(1.);
            if !actual[k].is_finite()||(actual[k]-world[k]).abs()>tolerance{
                return Err("E_GEOMETRY: E04 planted point did not survive the actual pose transform".into())
            }
        }
        Ok(())
    }
    // [camera right, camera down, forward, world depth, U, V]
    #[cfg(test)]
    fn vertex(&self,row:&[u8])->Result<[f64;6]>{self.posed_vertex(row,None)}
    fn posed_vertex(&self,row:&[u8],b:Option<&mut Budget<'_>>)->Result<[f64;6]>{
        if row.len()!=self.pose.as_ref().map_or(20,pivots::Pose::stride){
            return Err("E_SHAPE: E04 vertex stride".into())
        }
        let mut v=[0.;5];
        for (dst,word) in v.iter_mut().zip(row.chunks_exact(4)){
            *dst=f32::from_le_bytes(word.try_into()?)as f64;
            if !dst.is_finite(){return Err("E_NUMERIC: non-finite E03 vertex".into())}
        }
        if !(0.0..=1.0).contains(&v[3])||!(0.0..=1.0).contains(&v[4]){
            return Err("E_GEOMETRY: E03 UV".into())
        }
        let rest=[v[0],v[1],v[2]];
        let local=if let Some(pose)=&self.pose{
            pose.deform(rest,&row[20..],b.ok_or("E_LIMIT: E04 posed vertex work")?)?
        }else{rest};
        let point=self.point(local);
        // Y grows downward in shot space. For a piecewise planar triangle,
        // testing all three posed vertices tests the full observed triangle,
        // even if the camera won't see it. No contact is guessed on the
        // unobserved back or between sampled poses.
        if let Some(plane)=self.support_plane{
            let tolerance=16.*f64::EPSILON*point[1].abs().max(plane.abs()).max(1.);
            if point[1]>plane+tolerance{return Err("E_CONTACT: posed E04 surface crosses its support plane".into());}
        }
        let delta:[f64;3]=std::array::from_fn(|k|point[k]-self.eye[k]);
        if !point.iter().all(|x|x.is_finite())||point[2]<=self.eye[2]||point[2]>0.{
            return Err("E_GEOMETRY: surface falls outside the shot depth".into())
        }
        let (x,y)=(dot(delta,self.right),dot(delta,self.down));
        let [c,s]=self.bank;
        Ok([x*c+y*s,y*c-x*s,dot(delta,self.forward),point[2],v[3],v[4]])
    }

    fn render(&self,face:&[u8],out:&mut [u8],tex:&texture::Texture<'_>,w:usize,h:usize,b:&mut Budget<'_>)->Result<()>{
        b.charge(2048,0)?;
        let stride=self.pose.as_ref().map_or(20,pivots::Pose::stride);
        if face.len()!=3*stride{return Err("E_SHAPE: E04 posed triangle".into())}
        let abc=[self.posed_vertex(&face[..stride],Some(&mut *b))?,
            self.posed_vertex(&face[stride..2*stride],Some(&mut *b))?,self.posed_vertex(&face[2*stride..],Some(&mut *b))?];
        // Clip in camera space before dividing. Unsupported back views are
        // transparent, never hole-filled with a reflected texture.
        let mut polygon=[[0.;6];4];let mut n=0;
        let near=(-self.eye[2]*1e-7).max(f64::MIN_POSITIVE);
        for k in 0..3{
            let a=abc[k];let z=abc[(k+1)%3];
            if a[2]>=near{polygon[n]=a;n+=1;}
            if (a[2]>=near)!=(z[2]>=near){
                let t=(near-a[2])/(z[2]-a[2]);
                polygon[n]=std::array::from_fn(|i|a[i]+t*(z[i]-a[i]));
                polygon[n][2]=near;n+=1;
            }
        }
        for v in &mut polygon[..n]{
            let k=h as f64*0.5/(v[2]*self.lens);
            v[0]=v[0]*k+w as f64*0.5-0.5;v[1]=v[1]*k+h as f64*0.5-0.5;
            if v.iter().any(|x|!x.is_finite()){return Err("E_GEOMETRY: mesh projection".into())}
        }
        for index in 2..n{
            let (a,m,r)=(polygon[0],polygon[index-1],polygon[index]);
            let (u,v)=(m[0]-a[0],m[1]-a[1]);let (s,t)=(r[0]-a[0],r[1]-a[1]);
            let area=u*t-v*s;
            // Stereo observations are open, one-sided patches; direct
            // skins were specifically observed as doubleSided materials.
            if !area.is_finite()||area.abs()<=1e-10||self.pose.is_none()&&area>0.{continue}
            let lo=a[0].min(m[0]).min(r[0]).ceil()as usize;
            let hi=(a[0].max(m[0]).max(r[0]).floor()as usize).min(w-1);
            if lo>hi{continue}
            let top=a[1].min(m[1]).min(r[1]).ceil()as usize;
            let bottom=(a[1].max(m[1]).max(r[1]).floor()as usize).min(h-1);
            for y in top..=bottom{
                b.charge((hi-lo+1)as u64*512,0)?;b.check()?;
                for x in lo..=hi{
                    let dx=x as f64-a[0];let dy=y as f64-a[1];
                    let i=(dx*t-dy*s)/area;let j=(u*dy-v*dx)/area;
                    if i< -1e-9||j< -1e-9||i+j>1.000000001{continue}
                    let weights=[(1.-i-j)/a[2],i/m[2],j/r[2]];
                    let sum=weights.iter().sum::<f64>();
                    if !sum.is_finite()||sum<=0.{continue}
                    let component=|k:usize|(weights[0]*a[k]+weights[1]*m[k]+weights[2]*r[k])/sum;
                    let z=component(3)as f32;
                    if !z.is_finite()||z>0.||(z as f64)<=self.eye[2]{continue}
                    let start=(y*w+x)*8;
                    let slot=&mut out[start..start+8];
                    if slot[7]!=0&&f32::from_le_bytes(slot[..4].try_into()?)<=z{continue}
                    let (u0,v0)=(component(4),component(5));
                    // Quotient rule for perspective-correct interpolation.
                    let derivative=|di:f64,dj:f64,k:usize,uv:f64|{
                        ((-di-dj)*(a[k]-uv)/a[2]+di*(m[k]-uv)/m[2]+dj*(r[k]-uv)/r[2])/sum
                    };
                    let (ix,jx)=(t/area,-v/area);let (iy,jy)=(-s/area,u/area);
                    let mut color=tex.sample(u0,v0,
                        [derivative(ix,jx,4,u0),derivative(ix,jx,5,v0)],
                        [derivative(iy,jy,4,u0),derivative(iy,jy,5,v0)]);
                    if self.pose.is_none()&&color[3]==0{continue;}
                    if let Some(pose)=&self.pose{
                        let Some(shaded)=pose.color(color,x,y)else{continue};
                        color=shaded;
                    }
                    slot[..4].copy_from_slice(&z.to_le_bytes());slot[4..7].copy_from_slice(&color[..3]);slot[7]=255;
                }
            }
        }
        Ok(())
    }
}

// Interior keys use the rendered sample clock, not page-local fractions.
// Unkeyed sources continue through the exact historical interpolation.
struct SurfaceTrack<'a>{
    middle:&'a [Value],start:[f64;7],end:[f64;7],last:usize,ease:bool,
}
impl<'a> SurfaceTrack<'a>{
    fn new(row:&'a Value,total:usize,b:&mut Budget<'_>)->Result<Self>{
        let last=total.checked_sub(1).ok_or("E_CLOCK: empty E04 shot")?;
        let mut previous=0usize;
        let middle=match row.get("keys"){
            None=>&[][..],
            Some(value)=>value.as_array().ok_or("E_TYPE: E04 object keyframes")?.as_slice(),
        };
        if middle.len()>=total{return Err("E_CLOCK: too many E04 object keys for the shot clock".into());}
        for key in middle{
            b.charge(24,0)?;b.check()?;
            let frame=Self::frame(key)?;
            if key.as_object().is_none_or(|v|v.len()!=2||!v.contains_key("pose"))||frame<=previous||frame>=last{
                return Err("E_CLOCK: E04 object keys must occupy distinct interior samples in order".into())
            }
            vecn::<7>(&key["pose"])?;
            previous=frame;
        }
        let start=vecn::<7>(&row["from"])?;let end=vecn::<7>(&row["to"])?;
        if total==1&&start!=end{return Err("E_CLOCK: mesh motion requires multiple frames".into());}
        let ease=row["ease"].as_bool().ok_or("E_TYPE: E03 easing")?;
        Ok(Self{middle,start,end,last,ease})
    }
    fn frame(key:&Value)->Result<usize>{
        let n=key["frame"].as_u64().ok_or("E_TYPE: exact E04 object keyframe")?;
        Ok(usize::try_from(n)?)
    }
    fn at(&self,frame:usize)->Result<[f64;7]>{
        if frame>self.last{return Err("E_CLOCK: E04 object frame outside shot".into());}
        let mut l=0;let mut r=self.middle.len();
        while l<r{
            let m=l+(r-l)/2;
            if Self::frame(&self.middle[m])?>frame{r=m;}else{l=m+1;}
        }
        let (first,a)=if l==0{(0,self.start)}else{
            let key=&self.middle[l-1];(Self::frame(key)?,vecn::<7>(&key["pose"])?)
        };
        let (last,z)=if l==self.middle.len(){(self.last,self.end)}else{
            let key=&self.middle[l];(Self::frame(key)?,vecn::<7>(&key["pose"])?)
        };
        let t=(frame-first)as f64/(last-first).max(1)as f64;
        let v=if self.ease{t*t*(3.-2.*t)}else{t};
        Ok(std::array::from_fn(|k|a[k]*(1.-v)+z[k]*v))
    }
}

pub(super) fn page(q:&Value,w:usize,h:usize,total:usize,offset:usize,count:usize,
        optics:&mut motion::Path,mut result:Value,b:&mut Budget<'_>)->Result<Value>{
    let first=usize::try_from(q["firstTriangle"].as_u64().ok_or("E_RANGE: first triangle")?)?;
    let total_faces=positive(&q["totalTriangles"])?;
    let page=operative::field(q,"triangles")?;
    let n=page.len()/2;
    let (face,_)=pivots::layout(&q["placement"])?;
    if page.is_empty()||page.len()%(face*2)!=0{return Err("E_SHAPE: E04 surface stride".into())}
    let stride=face/3;
    let stop=first.checked_add(n/face).filter(|&n|n<=total_faces).ok_or("E_RANGE: E03 triangle cursor")?;
    b.charge(n as u64*20,0)?;b.check()?;
    let bytes=super::super::super::canvas::bytes(page,n)?;
    let page_digest=digest(&bytes);
    if page_digest!=operative::field(q,"pageSha256")?{return Err("E_INTEGRITY: E03 page mismatch".into())}
    let width=product(&[w,h,4])?;
    let tex=unpack(&q["texture"],width,b)?;
    let atlas=texture::Texture::new(&tex,w,h,b)?;
    let center=vecn::<3>(&q["placement"]["center"])?;
    let diagonal=finite(&q["placement"]["diagonal"])?;
    let track=SurfaceTrack::new(&q["placement"],total,b)?;
    let rig=q["placement"].get("skin").map(|row|pivots::Rig::read(row,total,b)).transpose()?;
    let drive=pivots::shape_clock::Window::read(q,&q["placement"]["skin"],offset,count,total,b)?;
    let speech=q["placement"]["skin"]["morph"].get("speech");
    let speech_window=q.get("speechWindow");
    if let Some(binding)=speech{
        let window=speech_window.ok_or("E_BINDING: exact E04 mapped speech window")?;
        if drive.is_some()||binding["schema"]!="e04.speech-shape/1"||window["schema"]!="e04.speech-shape-window/1"||
            window["cue"]!=binding["cue"]||window["source"]!=binding["source"]||window["offset"]!=offset||window["count"]!=count{
            return Err("E_BINDING: E04 mapped pronunciation clock".into());
        }
    }else if speech_window.is_some(){return Err("E_BINDING: unexpected E04 speech window".into());}
    let mut chain=if drive.is_some(){Some(pivots::shape_clock::Chain::new(&q["shapeWindow"])?)}else if let Some(window)=speech_window{
        Some(pivots::shape_clock::Chain::new(window)?)
    }else{None};
    let additional=q["placement"]["skin"].get("additionalMorphs").map(|v|v.as_array().ok_or("E_TYPE: actual independent E04 shape roster")).transpose()?;
    let mapped=additional.into_iter().flatten().enumerate().filter_map(|(i,shape)|shape.get("speech").map(|speech|(i,speech))).collect::<Vec<_>>();
    let mut additional_chains=Vec::new();
    if mapped.is_empty(){
        if q.get("additionalSpeechWindows").is_some(){return Err("E_BINDING: unexpected independent E04 speech windows".into());}
    }else{
        let windows=q["additionalSpeechWindows"].as_array().ok_or("E_BINDING: exact independent E04 speech windows")?;
        if windows.len()!=mapped.len(){return Err("E_BINDING: independent E04 speech roster changed".into());}
        for ((index,binding),window) in mapped.into_iter().zip(windows){
            if binding["schema"]!="e04.speech-shape/1"||window["schema"]!="e04.speech-shape-window/1"||window["shape"]!=index||
                window["cue"]!=binding["cue"]||window["source"]!=binding["source"]||window["offset"]!=offset||window["count"]!=count{
                return Err("E_BINDING: independent mapped E04 pronunciation clock".into());
            }
            additional_chains.push((index,pivots::shape_clock::Chain::new(window)?));
        }
    }
    let mut anchor_weights=Vec::new();
    let anchor=q["placement"].get("anchor").map(|row|->Result<([f64;3],[f64;3])>{
        if row.as_object().is_none_or(|v|v.len()!=2+usize::from(rig.is_some()))||row["vertex"].as_u64().is_none(){
            return Err("E_TYPE: exact E03 planted point".into())
        }
        let local=vecn::<3>(&row["local"])?;
        for &v in &local{
            if (v as f32)as f64!=v{return Err("E_INTEGRITY: planted point is not an exact GLB vertex scalar".into());}
        }
        let opening=Shot::new(center,diagonal,track.at(0)?,optics.opening())?;
        let world=if let Some(rig)=&rig{
            anchor_weights=super::super::super::canvas::bytes(operative::field(row,"weights")?,stride-20)?;
            opening.point(rig.at(0,drive.as_ref(),b)?.deform(local,&anchor_weights,b)?)
        }else{opening.point(local)};
        if !world.iter().all(|v|v.is_finite())||world[2]<=opening.eye[2]||world[2]>0.{
            return Err("E_GEOMETRY: planted point falls outside the shot depth".into())
        }
        Ok((local,world))
    }).transpose()?;
    let check_support=match q["placement"].get("checkSupport"){
        None=>false,Some(Value::Bool(true)) if anchor.is_some()=>true,
        _=>return Err("E_PERMISSION: E04 support requires the actual planted-point scope".into())
    };
    let camera=clock(q)?;
    let mesh=operative::field(q,"meshSha256")?;
    if mesh.len()!=64||!mesh.bytes().all(|v|v.is_ascii_hexdigit()){return Err("E_TYPE: E03 identity".into())}
    let mut geometry=digest(&serde_json::to_vec(&json!(["perspective-material-footprint/1",mesh,q["placement"],q["texture"]["sha256"]]))?);
    if drive.is_some(){geometry=digest(&serde_json::to_vec(&json!([geometry,q["shapeWindow"]]))?);}
    if let Some(window)=speech_window{geometry=digest(&serde_json::to_vec(&json!([geometry,window]))?);}
    if let Some(windows)=q.get("additionalSpeechWindows"){geometry=digest(&serde_json::to_vec(&json!([geometry,windows]))?);}
    let mut evidence=Sha256::new();
    if rig.is_some(){
        evidence.update(b"e04.pivot-pose-observation/1");
        evidence.update(geometry.as_bytes());
        evidence.update(camera.as_bytes());
    }
    let extent=product(&[width,count,2])?;
    let mut observed=false;
    let mut buffer=if first==0{
        if q.get("previousSurface").is_some(){return Err("E_CLOCK: unexpected E03 previous page".into())}
        vec![0;extent]
    }else{
        let before=&q["previousSurface"];
        if before["consumed"]!=first||before["total"]!=total_faces||before["camera"]!=camera||before["geometry"]!=geometry{
            return Err("E_STALE: E03 motion continuation".into())
        }
        if check_support&&before["supportPlaneChecked"]!=true{
            return Err("E_INTEGRITY: E04 support check cannot inherit unchecked prior triangle pages".into())
        }
        if let Some((_local,world))=anchor{
            if vecn::<3>(&before["anchorWorld"])?!=world{return Err("E_CLOCK: E04 planted point changed between pages".into());}
            observed=before["anchorObserved"].as_bool().ok_or("E_INTEGRITY: missing carried planted-point witness")?;
        }
        unpack(before,extent,b)?
    };
    if let Some((local,_world))=anchor{
        if !observed{for (index,vertex) in bytes.chunks_exact(stride).enumerate(){
            if index%256==0{b.check()?;}
            b.charge(4,0)?;
            let coordinate=|axis:usize|->Result<f64>{
                Ok(f32::from_le_bytes(vertex[axis*4..axis*4+4].try_into()?)as f64)
            };
            if coordinate(0)?==local[0]&&coordinate(1)?==local[1]&&coordinate(2)?==local[2]&&vertex[20..]==anchor_weights[..]{
                observed=true;break
            }
        }}
        if !observed&&stop==total_faces{return Err("E_INTEGRITY: no projected triangle uses the exact planted point".into());}
    }
    let mut follow=watch::Follow::open(q,&bytes,stride,count,first,b)?;
    for (frame,sample) in buffer.chunks_exact_mut(width*2).enumerate(){
        if optics.custom(){b.charge(2048,0)?;}
        let optical=optics.at(offset+frame,b)?;
        let mut shot=Shot::new(center,diagonal,track.at(offset+frame)?,optical)?;
        if let Some(rig)=&rig{
            let pose=rig.at(offset+frame,drive.as_ref(),b)?;
            if let Some(chain)=&mut chain{chain.append(offset+frame,&pose,b)?;}
            for (index,chain) in &mut additional_chains{chain.append_weight(offset+frame,pose.additional_weight(*index)?,b)?;}
            pose.witness(offset+frame,&mut evidence,b)?;
            shot.pose=Some(pose);
        }
        if let Some((local,world))=anchor{
            let point=if let Some(pose)=&shot.pose{pose.deform(local,&anchor_weights,b)?}else{local};
            shot.pin(point,world)?;
            if check_support{shot.support_plane=Some(world[1]);}
        }
        if let Some(observer)=&mut follow{observer.position(&mut shot,optical,b)?;}
        for (k,face) in bytes.chunks_exact(face).enumerate(){
            if k%64==0{b.check()?;}
            shot.render(face,sample,&atlas,w,h,b)?;
        }
    }
    b.charge(buffer.len()as u64*16,0)?;
    result["meshSha256"]=json!(mesh);result["pageSha256"]=json!(page_digest);
    result["surface"]=json!({"camera":camera,"geometry":geometry,"consumed":stop,"total":total_faces,
        "sha256":digest(&buffer),"data":encode(&buffer)});
    if rig.is_some(){
        let witness=format!("{:x}",evidence.finalize());
        if first!=0&&q["previousSurface"]["skinPose"]!=witness{
            return Err("E_INTEGRITY: E04 skin pose changed between pages".into())
        }
        result["surface"]["skinPose"]=json!(witness);
    }
    if let Some(track)=follow{
        result["surface"]["tracking"]=track.finish(q,first,stop==total_faces,b)?;
    }
    if let Some(chain)=chain{
        let end=chain.finish();
        if first!=0&&q["previousSurface"]["weightDigest"]!=end{
            return Err("E_INTEGRITY: cue-driven weights changed between triangle pages".into())
        }
        result["surface"]["weightDigest"]=json!(end);
    }
    if !additional_chains.is_empty(){
        let digests=json!(additional_chains.into_iter().map(|(_,chain)|chain.finish()).collect::<Vec<_>>());
        if first!=0&&q["previousSurface"]["additionalWeightDigests"]!=digests{return Err("E_INTEGRITY: independent actor weight clocks changed between triangle pages".into());}
        result["surface"]["additionalWeightDigests"]=digests;
    }
    if let Some((_local,world))=anchor{
        result["surface"]["anchorObserved"]=json!(observed);
        result["surface"]["anchorWorld"]=json!(world);
        if check_support{result["surface"]["supportPlaneChecked"]=json!(true);}
    }
    b.output(&result)?;Ok(result)
}

#[cfg(test)]
mod planted_tests{
    use super::*;
    #[test]
    fn an_actual_point_stays_fixed_during_rotation_and_scale(){
        let center=[0.,0.,0.];
        let actual_vertex=[0.1,-0.15,-0.2];
        let view=[0.,0.,2.,0.,0.,0.,55.];
        let opening=Shot::new(center,1.,[0.,0.,-0.9,0.5,0.,0.,0.],view).unwrap();
        let anchor=opening.point(actual_vertex);
        let mut closing=Shot::new(center,1.,[0.7,-0.2,-0.9,0.65,25.,35.,-40.],view).unwrap();
        assert_ne!(anchor,closing.point(actual_vertex));
        closing.pin(actual_vertex,anchor).unwrap();
        for (value,expected) in closing.point(actual_vertex).into_iter().zip(anchor){
            assert!((value-expected).abs()<1e-12);
        }
        assert_ne!(opening.point([0.2,0.1,-0.3]),closing.point([0.2,0.1,-0.3]));
    }
    #[test]
    fn the_actual_vertex_cannot_cross_an_opt_in_support_plane(){
        let mut shot=Shot::new([0.,0.,0.],1.,[0.,0.,-0.5,0.5,0.,0.,0.],
            [0.,0.,2.,0.,0.,0.,55.]).unwrap();
        let witness=[0.,-0.2,0.];
        shot.support_plane=Some(shot.point(witness)[1]);
        let encode=|y:f32|{
            [0f32,y,0.,0.,0.].into_iter().flat_map(f32::to_le_bytes).collect::<Vec<_>>()
        };
        assert!(shot.vertex(&encode(-0.1)).is_ok());
        assert!(shot.vertex(&encode(-0.4)).is_err());
    }

}
