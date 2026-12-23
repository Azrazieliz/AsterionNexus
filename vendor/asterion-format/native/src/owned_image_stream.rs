//! Bounded retained image tiles and a real streaming PNG encoder.
//! Pixels remain f32 until final conventional quantization. Every overlapping
//! tile participates in a measured linear-light, premultiplied-alpha partition
//! of unity. Disagreement is independently measured before output publication.
use crate::{operative::{Budget,tasks::{TaskReadBinding,TaskOutputWriter}},Result};
use serde_json::{json,Value};
use std::collections::VecDeque;
use crate::owned_video::image_color;
const CACHE:usize=65536;
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual image extent")?)?)}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite actual image scalar".into())}
fn mul(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: actual image byte extent".into())}
fn reserve(bytes:u64,b:&mut Budget<'_>)->Result<()>{b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(bytes).filter(|n|*n>=16<<20).ok_or("E_RESOURCE_EXHAUSTED: bounded image plus authenticated journal memory")?;Ok(())}
fn extent(v:&Value)->Result<[usize;2]>{let row=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual width/height")?;let result=[count(&row[0])?,count(&row[1])?];if result.contains(&0){return Err("E_TYPE: positive image extent".into());}Ok(result)}
fn word(bytes:&[u8],offset:usize)->Result<usize>{Ok(usize::try_from(u64::from_le_bytes(bytes.get(offset..offset+8).ok_or("E_INTEGRITY: actual tile header")?.try_into()?))?)}
pub(crate) fn retain(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    let media=&inputs["media"];
    if program["sampleFormat"]=="exact-source-and-candidate-rgba16"{return retain_edit(program,media,binding,namespace,revision,b);}
    let image=&media["pixels"];let shape=image["shape"].as_array().filter(|s|s.len()==4&&s[0]==1).ok_or("E_TYPE: actual NCHW image tile")?;
    let channels=count(&shape[1])?;let height=count(&shape[2])?;let width=count(&shape[3])?;let origin=media["origin"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact global tile origin")?;
    if !matches!(channels,3|4)||width==0||height==0||mul(width,height)?>count(&program["maximumTilePixels"])?{return Err("E_RESOURCE_EXHAUSTED: actual generated image tile extent".into());}
    let x=count(&origin[0])?;let y=count(&origin[1])?;let pixels=mul(width,height)?;let samples=mul(pixels,channels)?;let values=image["values"].as_array().filter(|v|v.len()==samples).ok_or("E_TYPE: complete actual image tile values")?;
    let wide=program["sampleFormat"]=="float64";if program.get("sampleFormat").is_some()&&!wide&&program["sampleFormat"]!="float32"{return Err("E_TYPE: actual retained pixel precision".into());}
    let scalar_bytes=if wide{8}else{4};let bytes=mul(mul(pixels,channels)?,scalar_bytes)?;let mut header=Vec::with_capacity(64);header.extend_from_slice(if wide{b"ASTILE02"}else{b"ASTILE01"});
    for value in [width,height,x,y,channels,bytes,0]{header.extend_from_slice(&(value as u64).to_le_bytes());}
    reserve(CACHE as u64,b)?;let mut writer=binding.output_writer(namespace,revision,b)?;writer.write(&header,b)?;let mut buffer=Vec::with_capacity(CACHE);
    for pixel in 0..pixels{b.charge(channels as u64+1,0)?;for channel in 0..channels{let value=scalar(&values[channel*pixels+pixel])?;let stored=value as f32;
        if !(-1.0..=1.0).contains(&value)||!wide&&(!stored.is_finite()||f64::from(stored)!=value){return Err("E_PRECISION: retained image tile must preserve every actual declared-precision sample".into());}
        if wide{buffer.extend_from_slice(&value.to_le_bytes());}else{buffer.extend_from_slice(&stored.to_le_bytes());}if buffer.len()==CACHE{writer.write(&buffer,b)?;buffer.clear();}}}
    if !buffer.is_empty(){writer.write(&buffer,b)?;}drop(buffer);b.limits.memory_bytes+=CACHE as u64;let reference=writer.finish(b)?;
    Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"application/vnd.asterion.image-tile","format":"asterion-image-tile"}))
}
/// Retain immutable source code values alongside the actual constructed
/// candidate. The final exporter applies the edit selection and checks
/// agreement of source samples across tile boundaries.
fn retain_edit(program:&Value,media:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    let base=&media["sourcePixels"];let shape=base["shape"].as_array().filter(|s|s.len()==4&&s[0]==1&&s[1]==4)
        .ok_or("E_TYPE: exact NCHW source RGBA tile")?;
    if base["sampleFormat"]!="uint16-expanded-rgba"{return Err("E_TYPE: original source code precision".into());}
    let height=count(&shape[2])?;let width=count(&shape[3])?;let pixels=mul(width,height)?;
    if pixels==0||pixels>count(&program["maximumTilePixels"])?{return Err("E_RESOURCE_EXHAUSTED: exact source tile extent".into());}
    let base_samples=mul(pixels,4)?;
    let base_values=base["values"].as_array().filter(|v|v.len()==base_samples).ok_or("E_TYPE: complete exact source RGBA tile")?;
    let origin=media["origin"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact source tile origin")?;
    let x=count(&origin[0])?;let y=count(&origin[1])?;
    let image=&media["pixels"];
    let candidate=if image.is_null(){None}else{
        let shape=image["shape"].as_array().filter(|s|s.len()==4&&s[0]==1&&s[2]==height&&s[3]==width).ok_or("E_TYPE: exact correction candidate extent")?;
        let channels=count(&shape[1])?;
        if !matches!(channels,3|4){return Err("E_TYPE: correction candidate channels".into());}
        let samples=mul(pixels,channels)?;
        Some((channels,image["values"].as_array().filter(|v|v.len()==samples).ok_or("E_TYPE: complete correction candidate")?))
    };
    // ASTILE04 adds the calibrated feature class to each original/candidate
    // pair. It is not a float mask rounded after composition. Ambiguous
    // samples and conflicting overlap classifications must block publication.
    let feature=match media.get("featureMode"){None=>false,Some(v)=>v.as_bool().ok_or("E_TYPE: actual feature correction mode")?};
    let probability=&media["featureProbability"];
    let probabilities=if feature&&!probability.is_null(){
        if probability["shape"]!=json!([1,1,height,width]){return Err("E_TYPE: acquired localization probability extent".into());}
        Some(probability["values"].as_array().filter(|v|v.len()==pixels).ok_or("E_TYPE: complete localization probabilities")?)
    }else{
        if !probability.is_null()||feature&&candidate.is_some(){return Err("E_TYPE: actual localization required for active feature tile".into());}
        None
    };
    let (low,high)=if feature{
        let policy=&program["editCalibration"];let low=scalar(&policy["protectedMaximum"])?;let high=scalar(&policy["editableMinimum"])?;
        let evidence=policy["evidenceRevision"].as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())).ok_or("E_TYPE: acquired feature calibration identity")?;
        if evidence.is_empty()||low<0.||high>1.||low>=high{return Err("E_TYPE: separate calibrated feature classes".into());}
        (low,high)
    }else{(0.,1.)};
    let channels=if feature{9}else{8};let bytes=mul(pixels,mul(channels,2)?)?;
    // V5 is the explicit correction layout plus an immutable candidate
    // presence flag. Untouched tiles carry original samples, not proposals.
    let mut header=if feature{b"ASTILE04".to_vec()}else{b"ASTILE05".to_vec()};
    let candidate_flag=if !feature&&candidate.is_some(){1}else{0};
    for value in [width,height,x,y,channels,bytes,candidate_flag]{header.extend_from_slice(&u64::try_from(value)?.to_le_bytes());}
    let buffer_size=CACHE+32;reserve(buffer_size as u64,b)?;let mut writer=binding.output_writer(namespace,revision,b)?;
    writer.write(&header,b)?;let mut buffer=Vec::with_capacity(buffer_size);
    for pixel in 0..pixels{
        b.charge(16,0)?;
        let mut original=[0u16;4];let mut proposed=[0u16;4];
        for channel in 0..4{
            original[channel]=u16::try_from(base_values[channel*pixels+pixel].as_u64().ok_or("E_TYPE: exact unsigned source sample")?)?;
            proposed[channel]=if let Some((channels,values))=candidate{
                if channel<channels{
                    let v=scalar(&values[channel*pixels+pixel])?;
                    if !(-1.0..=1.0).contains(&v){return Err("E_NUMERIC: actual correction sample domain".into());}
                    ((v+1.)*0.5*65535.).round() as u16
                }else{original[channel]}
            }else{original[channel]};
        }
        for value in original.into_iter().chain(proposed){buffer.extend_from_slice(&value.to_le_bytes());}
        if feature{
            let class=if let Some(values)=probabilities{
                let p=scalar(&values[pixel])?;
                if !(0. ..=1.).contains(&p){return Err("E_NUMERIC: acquired feature probability".into());}
                if p<=low{0u16}else if p>=high{1}else{2}
            }else{0u16};
            if class==1&&candidate.is_none(){return Err("E_INTEGRITY: editable feature has no actual correction candidate".into());}
            buffer.extend_from_slice(&class.to_le_bytes());
        }
        if buffer.len()>=CACHE{writer.write(&buffer,b)?;buffer.clear();}
    }
    if !buffer.is_empty(){writer.write(&buffer,b)?;}
    drop(buffer);b.limits.memory_bytes+=buffer_size as u64;let reference=writer.finish(b)?;
    Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"application/vnd.asterion.image-tile","format":"asterion-image-edit-tile"}))
}

#[derive(Clone,Copy)]
struct Rect{x:usize,y:usize,w:usize,h:usize}
impl Rect{
    fn contains(self,x:usize,y:usize)->bool{x>=self.x&&y>=self.y&&x-self.x<self.w&&y-self.y<self.h}
    fn inward(self,x:usize,y:usize)->usize{
        let dx=x-self.x;let dy=y-self.y;dx.min(self.w-1-dx).min(dy.min(self.h-1-dy))
    }
}
#[derive(Clone,Copy)]
struct MaskRun{y:usize,x:usize,end:usize,weight:u16}
fn mask_runs(value:&Value,canvas:[usize;2],b:&mut Budget<'_>)->Result<Vec<MaskRun>>{
    if value.is_null(){return Ok(Vec::new());}
    let rows=value.as_array().ok_or("E_TYPE: actual native image mask runs")?;
    let mut out:Vec<MaskRun>=Vec::new();out.try_reserve_exact(rows.len())?;
    for row in rows{
        b.charge(1,0)?;
        let row=row.as_array().filter(|r|matches!(r.len(),3|4)).ok_or("E_TYPE: mask run [y,x,length,optional-uint16-coverage]")?;
        let y=count(&row[0])?;let x=count(&row[1])?;let length=count(&row[2])?;
        let end=x.checked_add(length).ok_or("E_LIMIT: image mask run")?;
        let weight=if row.len()==4{u16::try_from(count(&row[3])?)?}else{65535};
        if y>=canvas[1]||end>canvas[0]||length==0||weight==0||
            out.last().is_some_and(|p|y<p.y||y==p.y&&x<p.end){
            return Err("E_SCOPE: ordered disjoint nonempty native image mask runs".into());}
        out.push(MaskRun{y,x,end,weight});
    }
    Ok(out)
}
fn mask_at(runs:&[MaskRun],x:usize,y:usize)->u16{
    let at=runs.partition_point(|r|(r.y,r.x)<=(y,x));
    if at==0{return 0;}
    let r=runs[at-1];if r.y==y&&x<r.end{r.weight}else{0}
}
pub(crate) const LOCAL_GRADE:&str="asterion.local-raster-grade/1";

// No free-form filter names or arbitrary coefficients from the host. The
// signed exporter and its ordinary producer must both enroll this operator.
pub(crate) fn local_grade(value:&Value)->Result<[f64;4]>{
    if value["schema"]!=LOCAL_GRADE||value.as_object().is_none_or(|fields|fields.len()!=5){
        return Err("E_TYPE: expected one exact local raster adjustment".into());
    }
    let amount=|name:&str,lo:i64|->Result<f64>{
        let n=value[name].as_i64().filter(|n|(lo..=100).contains(n))
            .ok_or("E_RANGE: bounded integer local adjustment")?;
        Ok(n as f64/100.)
    };
    Ok([amount("paintPercent",1)?,2.0_f64.powf(amount("gain",-100)?),
        1.+amount("contrast",-100)?,1.+amount("saturation",-100)?])
}

// Apply the grade once after all overlapping generated tiles agree, before
// mask/feather compositing. Never grade the retained raw or its protected
// samples. Untagged pixels stay in code space, not invented linear light.
fn grade_paint(color:&mut [f64;4],coverage:&mut f64,grade:[f64;4],managed:bool){
    let [strength,gain,contrast,saturation]=grade;
    *coverage*=strength;
    let a=color[3];
    if a<=0.||gain==1.&&contrast==1.&&saturation==1.{return;}
    let pivot=if managed{0.18}else{0.5};
    let rgb=[color[0]/a,color[1]/a,color[2]/a];
    let neutral=0.2126*rgb[0]+0.7152*rgb[1]+0.0722*rgb[2];
    for i in 0..3{
        let channel=neutral+(rgb[i]-neutral)*saturation;
        color[i]=(pivot+(channel*gain-pivot)*contrast).clamp(0.,1.)*a;
    }
}

struct EditSelection{regions:Vec<Rect>,protected:Vec<Rect>,mask:Vec<MaskRun>,protected_mask:Vec<MaskRun>,
    feather:usize,source_depth:usize,srgb_intent:Option<u8>,profile:Option<(Vec<u8>,image_color::ColorTransform)>,png_color:Option<(image_color::PngColor,image_color::ColorTransform)>,feature:bool,preserve_source_alpha:bool,reserved:u64}
impl EditSelection{
    fn parse(value:&Value,canvas:[usize;2],bitdepth:usize,b:&mut Budget<'_>)->Result<Self>{
        if value["schema"]!="asterion.image-region-correction/1"{return Err("E_TYPE: explicit native image region correction".into());}
        let rects=|v:&Value,b:&mut Budget<'_>|->Result<Vec<Rect>>{
            let rows=v.as_array().ok_or("E_TYPE: native image selection rectangles")?;
            b.charge(u64::try_from(rows.len())?,0)?;
            let mut out=Vec::new();out.try_reserve_exact(rows.len())?;
            for row in rows{
                let values=row.as_array().filter(|v|v.len()==4).ok_or("E_TYPE: selection rectangle [x,y,width,height]")?;
                let r=Rect{x:count(&values[0])?,y:count(&values[1])?,w:count(&values[2])?,h:count(&values[3])?};
                if r.w==0||r.h==0||r.x.checked_add(r.w).is_none_or(|n|n>canvas[0])||r.y.checked_add(r.h).is_none_or(|n|n>canvas[1]){
                    return Err("E_SCOPE: native image selection outside source canvas".into());
                }
                out.push(r);
            }
            Ok(out)
        };
        let feature=match value.get("localization").and_then(Value::as_str){
            None|Some("explicit")=>false,Some("acquired-feature")=>true,
            _=>return Err("E_TYPE: actual native correction localization mode".into())};
        let preserve_source_alpha=match value.get("preserveSourceAlpha"){
            None=>false,Some(flag)=>flag.as_bool().ok_or("E_TYPE: preserveSourceAlpha must be boolean")?};
        let count_arrays=["regions","protected","maskRuns","protectedRuns"].iter().try_fold(0usize,|n,k|{
            n.checked_add(value[*k].as_array().map_or(0,Vec::len)).ok_or("E_LIMIT: actual selection rows")
        })?;
        let reserved=u64::try_from(mul(count_arrays,std::mem::size_of::<Rect>().max(std::mem::size_of::<MaskRun>()))?)?;
        reserve(reserved,b)?;
        let regions=rects(&value["regions"],b)?;let protected=rects(&value["protected"],b)?;
        let mask=mask_runs(&value["maskRuns"],canvas,b)?;let protected_mask=mask_runs(&value["protectedRuns"],canvas,b)?;
        if regions.is_empty()&&mask.is_empty()&&!feature{return Err("E_SCOPE: at least one selected correction region or mask required".into());}
        let feather=count(&value["featherPixels"])?;
        let source_depth=count(&value["sourceBitDepth"])?;
        if !matches!(source_depth,1|2|4|8|16)||source_depth>bitdepth||value["otherColorMetadata"]!=false{
            return Err("E_UNSUPPORTED: exact correction needs supported original color metadata and no sample precision reduction".into());
        }
        let srgb_intent=if value["srgbIntent"].is_null(){None}else{
            let n=u8::try_from(count(&value["srgbIntent"])?)?;
            if n>3{return Err("E_TYPE: source sRGB rendering intent".into());}Some(n)
        };
        let mut reserved=reserved;
        let profile=if value["iccProfile"].is_null(){None}else{
            if srgb_intent.is_some(){return Err("E_CONFLICT: exact correction cannot substitute competing color authority".into());}
            reserve(image_color::PROFILE_WORKSPACE,b)?;
            reserved=reserved.checked_add(image_color::PROFILE_WORKSPACE).ok_or("E_LIMIT: exact correction profile reservation")?;
            let raw=image_color::descriptor_bytes(&value["iccProfile"])?;
            b.charge(u64::try_from(raw.len())?.checked_mul(64).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: correction ICC initialization")?,0)?;
            let transform=image_color::ColorTransform::new(&raw)?;
            Some((raw,transform))
        };
        let png_color=if value["pngColor"].is_null(){None}else{
            if profile.is_some()||srgb_intent.is_some(){return Err("E_CONFLICT: exact correction original PNG color authority".into());}
            let color=image_color::PngColor::from_descriptor(&value["pngColor"])?;
            b.charge(4096,0)?;Some((color,image_color::ColorTransform::new_png(color)?))
        };
        Ok(Self{regions,protected,mask,protected_mask,feather,source_depth,srgb_intent,profile,png_color,feature,preserve_source_alpha,reserved})
    }
    fn coverage(&self,x:usize,y:usize,b:&mut Budget<'_>)->Result<f64>{
        b.charge(u64::try_from(self.regions.len().checked_add(self.protected.len()).ok_or("E_LIMIT: selection work")?)?,0)?;
        let mask_work=(self.mask.len().max(1).ilog2()+self.protected_mask.len().max(1).ilog2()+2)as u64;
        b.charge(mask_work,0)?;
        if self.protected.iter().any(|r|r.contains(x,y))||mask_at(&self.protected_mask,x,y)>0{return Ok(0.);}
        let mut coverage=if self.feature&&self.regions.is_empty()&&self.mask.is_empty(){1.}else{f64::from(mask_at(&self.mask,x,y))/65535.};
        for r in &self.regions{if r.contains(x,y){
            let v=if self.feather==0{1.}else{((r.inward(x,y)as f64+0.5)/self.feather as f64).min(1.)};
            coverage=coverage.max(v);
        }}
        Ok(coverage)
    }
}
struct Tile{id:String,x:usize,y:usize,width:usize,height:usize,channels:usize,scalar_bytes:usize,bytes:usize,
    explicit_candidate:Option<bool>}
struct Cached{tile:usize,start:usize,bytes:Vec<u8>}
struct Source<'a>{binding:&'a TaskReadBinding,tiles:Vec<Tile>,cache:VecDeque<Cached>,slots:usize,columns:usize,rows:usize,stride:[usize;2],extent:[usize;2],overlap:usize,reserved:u64}
impl<'a> Source<'a>{
    fn read(value:&Value,program:&Value,binding:&'a TaskReadBinding,b:&mut Budget<'_>)->Result<Self>{let image=extent(&value["extent"])?;let tile=extent(&value["tileExtent"])?;let overlap=count(&value["overlap"])?;
        if overlap==0||overlap>=tile[0]||overlap>=tile[1]||mul(image[0],image[1])?>count(&program["maximumPixels"])?||mul(tile[0],tile[1])?>count(&program["maximumTilePixels"])?{return Err("E_RESOURCE_EXHAUSTED: actual tile/output extent or overlap".into());}
        let stride=[tile[0]-overlap,tile[1]-overlap];let columns=image[0].saturating_sub(overlap).div_ceil(stride[0]).max(1);let height=image[1].saturating_sub(overlap).div_ceil(stride[1]).max(1);
        let rows=value["tiles"].as_array().ok_or("E_TYPE: actual retained image tile manifest")?;if rows.len()!=mul(columns,height)?||rows.len()>count(&program["maximumTiles"])?{return Err("E_SCOPE: complete exact row-major image tile coverage".into());}
        let slots=count(&program["cacheBlocks"])?;if slots==0{return Err("E_RESOURCE_EXHAUSTED: actual image tile cache".into());}
        let reserved=mul(slots,CACHE+32)?.checked_add(mul(rows.len(),512)?).and_then(|n|n.checked_add(2<<20)).ok_or("E_LIMIT: actual tile cache and descriptor working memory")? as u64;reserve(reserved,b)?;
        let mut tiles=Vec::with_capacity(rows.len());for(i,row)in rows.iter().enumerate(){b.charge(1,0)?;let handle=&row["retained"];let actual=binding.actual_handle(handle)?;
            if actual.media_type!="application/vnd.asterion.image-tile"{return Err("E_TYPE: retained artifact is not an exact native image tile".into());}
            let id=crate::operative::field(handle,"artifact")?;let header=binding.read(id,0,64,b)?;
            let flag=word(&header,56)?;
            let(scalar_bytes,paired_channels,explicit_candidate)=match header.get(..8){
                Some(v)if v==b"ASTILE01"=>(4,None,None),Some(v)if v==b"ASTILE02"=>(8,None,None),
                Some(v)if v==b"ASTILE03"=>(2,Some(8),None),Some(v)if v==b"ASTILE04"=>(2,Some(9),None),
                Some(v)if v==b"ASTILE05"&&flag<=1=>(2,Some(8),Some(flag==1)),
                _=>return Err("E_INTEGRITY: actual retained image tile format".into())};
            let width=word(&header,8)?;let h=word(&header,16)?;let x=word(&header,24)?;let y=word(&header,32)?;let channels=word(&header,40)?;let data=word(&header,48)?;
            let expected_bytes=data.checked_add(64).ok_or("E_LIMIT: actual retained image byte extent")?;
            if [width,h]!=tile||x!=mul(i%columns,stride[0])?||y!=mul(i/columns,stride[1])?||!(if let Some(expected)=paired_channels{channels==expected}else{matches!(channels,3|4)})||(explicit_candidate.is_none()&&flag!=0)||data!=mul(mul(width,h)?,mul(channels,scalar_bytes)?)?||actual.bytes!=expected_bytes as u64{
                return Err("E_INTEGRITY: actual generated tile header differs from the complete native layout".into());}
            tiles.push(Tile{id:id.into(),x,y,width,height:h,channels,scalar_bytes,bytes:expected_bytes,explicit_candidate});
        }Ok(Self{binding,tiles,cache:VecDeque::with_capacity(slots),slots,columns,rows:height,stride,extent:image,overlap,reserved})
    }
    fn sample(&mut self,tile:usize,x:usize,y:usize,b:&mut Budget<'_>)->Result<[f64;4]>{let row=&self.tiles[tile];let offset=64+((y-row.y)*row.width+x-row.x)*row.channels*row.scalar_bytes;let start=64+(offset-64)/CACHE*CACHE;
        let old=self.cache.iter().position(|v|v.tile==tile&&v.start==start);let entry=if let Some(i)=old{self.cache.remove(i).ok_or("E_INTERNAL: actual tile cache")?}else{
            Cached{tile,start,bytes:self.binding.read(&row.id,start as u64,(start+CACHE+32).min(row.bytes)as u64,b)?}};
        let mut result=[0.,0.,0.,1.];for(channel,value)in result.iter_mut().enumerate().take(row.channels){let at=offset-entry.start+channel*row.scalar_bytes;
            let actual=if row.scalar_bytes==8{f64::from_le_bytes(entry.bytes.get(at..at+8).ok_or("E_INTEGRITY: actual f64 tile channel bytes")?.try_into()?)}else{f64::from(f32::from_le_bytes(entry.bytes.get(at..at+4).ok_or("E_INTEGRITY: actual f32 tile channel bytes")?.try_into()?))};
            if !actual.is_finite()||!(-1.0..=1.0).contains(&actual){return Err("E_NUMERIC: actual retained tile sample domain".into());}*value=(actual+1.)*0.5;}
        if self.cache.len()==self.slots{self.cache.pop_back();}self.cache.push_front(entry);Ok(result)
    }
    fn edit_sample(&mut self,tile:usize,x:usize,y:usize,b:&mut Budget<'_>)->Result<([u16;4],[u16;4],Option<u16>)>{
        let row=&self.tiles[tile];if row.scalar_bytes!=2||!matches!(row.channels,8|9){return Err("E_TYPE: paired exact source and correction tile required".into());}
        let offset=64+((y-row.y)*row.width+x-row.x)*row.channels*2;let start=64+(offset-64)/CACHE*CACHE;
        let old=self.cache.iter().position(|v|v.tile==tile&&v.start==start);
        let entry=if let Some(i)=old{self.cache.remove(i).ok_or("E_INTERNAL: actual edit tile cache")?}else{
            Cached{tile,start,bytes:self.binding.read(&row.id,start as u64,(start+CACHE+32).min(row.bytes)as u64,b)?}};
        let mut values=[0u16;9];for(i,value)in values.iter_mut().enumerate().take(row.channels){
            let at=offset-entry.start+i*2;
            *value=u16::from_le_bytes(entry.bytes.get(at..at+2).ok_or("E_INTEGRITY: exact correction sample bytes")?.try_into()?);
        }
        if self.cache.len()==self.slots{self.cache.pop_back();}self.cache.push_front(entry);
        let class=if row.channels==9{Some(values[8])}else{None};
        if class.is_some_and(|v|v>2){return Err("E_INTEGRITY: actual retained feature classification".into());}
        Ok((values[..4].try_into()?,values[4..8].try_into()?,class))
    }
    fn contributors(&self,x:usize,y:usize)->Vec<(usize,f64)>{let cx=(x/self.stride[0]).min(self.columns-1);let cy=(y/self.stride[1]).min(self.rows-1);let mut out=Vec::new();
        let nx=self.overlap.div_ceil(self.stride[0])+1;let ny=self.overlap.div_ceil(self.stride[1])+1;
        for row in cy.saturating_sub(ny)..=cy{for column in cx.saturating_sub(nx)..=cx{let i=row*self.columns+column;let t=&self.tiles[i];if x<t.x||y<t.y||x>=t.x+t.width||y>=t.y+t.height{continue;}
            let axis=|p:usize,start:usize,width:usize,total:usize|{let local=p-start;let mut w=1f64;if start>0&&local<self.overlap{w*= (local as f64+0.5)/self.overlap as f64;}
                if start+width<total&&local>=width-self.overlap{w*= (width as f64-local as f64-0.5)/self.overlap as f64;}w};
            out.push((i,axis(x,t.x,t.width,self.extent[0])*axis(y,t.y,t.height,self.extent[1])));}}
        out
    }
}
fn linear(v:f64)->f64{if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}}
fn srgb(v:f64)->f64{if v<=0.0031308{12.92*v}else{1.055*v.powf(1./2.4)-0.055}}
fn crc(kind:&[u8;4],bytes:&[u8])->u32{let mut crc=!0u32;for &byte in kind.iter().chain(bytes){crc^=u32::from(byte);for _ in 0..8{crc=(crc>>1)^(0xedb88320u32&0u32.wrapping_sub(crc&1));}}!crc}
fn chunk(kind:&[u8;4],bytes:&[u8],writer:&mut TaskOutputWriter,b:&mut Budget<'_>)->Result<()>{b.charge(bytes.len()as u64*8+32,0)?;writer.write(&u32::try_from(bytes.len())?.to_be_bytes(),b)?;writer.write(kind,b)?;writer.write(bytes,b)?;writer.write(&crc(kind,bytes).to_be_bytes(),b)}
fn compress(compressor:&mut flate2::Compress,input:&[u8],finish:bool,writer:&mut TaskOutputWriter,b:&mut Budget<'_>)->Result<()>{let mut offset=0;let mut buffer=[0u8;CACHE];
    loop{let before_in=compressor.total_in();let before_out=compressor.total_out();b.charge((input.len()-offset)as u64+1,0)?;
        let status=compressor.compress(&input[offset..],&mut buffer,if finish{flate2::FlushCompress::Finish}else{flate2::FlushCompress::None})?;
        let read=usize::try_from(compressor.total_in()-before_in)?;let written=usize::try_from(compressor.total_out()-before_out)?;offset+=read;
        if written>0{chunk(b"IDAT",&buffer[..written],writer,b)?;}if status==flate2::Status::StreamEnd{return Ok(());}if !finish&&offset==input.len(){return Ok(());}
        if read==0&&written==0{return Err("E_CODEC: actual streaming PNG deflate made no progress".into());}
    }
}
pub(crate) fn encode(program:&Value,inputs:&Value,binding:&TaskReadBinding,namespace:&str,revision:&str,b:&mut Budget<'_>)->Result<Value>{
    let value=&inputs["media"];if value["schema"]!="asterion.image-tiles/1"||program["format"]!="png"||program["layout"]!="image-tiles"{return Err("E_TYPE: actual complete native image tile export".into());}
    let grade=if let Some(row)=value["edit"].get("localGrade"){
        if program["localGrade"]!=LOCAL_GRADE{return Err("E_SCOPE: local adjustment not enrolled in this exporter".into());}
        b.charge(256,0)?;
        Some(local_grade(row)?)
    }else{None};
    let generated_bitdepth=count(&program["bitDepth"])?;
    if !matches!(generated_bitdepth,8|16){return Err("E_TYPE: actual PNG precision".into());}
    let preserve=match program.get("preserveExactSourceBitDepth"){
        None=>false,Some(flag)=>flag.as_bool().ok_or("E_TYPE: exact correction precision capability")?};
    let bitdepth=if preserve&&!value["edit"].is_null()&&count(&value["edit"]["sourceBitDepth"])?==16{16}else{generated_bitdepth};
    let mut source=Source::read(value,program,binding,b)?;
    let edit=if value["edit"].is_null(){None}else{Some(EditSelection::parse(&value["edit"],source.extent,bitdepth,b)?)};
    if source.tiles.iter().any(|t|(t.scalar_bytes==2)!=edit.is_some()||
        edit.as_ref().is_some_and(|e|t.channels!=if e.feature{9}else{8})){
        return Err("E_TYPE: generation, explicit correction and feature correction tile layouts cannot mix".into());}
    // Earlier artifacts remain readable, but cannot claim the new proof.
    let explicit_incidence_checked=edit.as_ref().is_some_and(|e|!e.feature)
        &&source.tiles.iter().all(|tile|tile.explicit_candidate.is_some());
    let tolerance=scalar(&program["maximumOverlapRms"])?;let maximum=scalar(&program["maximumOverlapAbsolute"])?;if tolerance<0.||maximum<0.{return Err("E_TYPE: actual overlap quality tolerance".into());}
    let mut writer=binding.output_writer(namespace,revision,b)?;writer.write(b"\x89PNG\r\n\x1a\n",b)?;let mut header=Vec::new();header.extend_from_slice(&u32::try_from(source.extent[0])?.to_be_bytes());header.extend_from_slice(&u32::try_from(source.extent[1])?.to_be_bytes());header.extend_from_slice(&[bitdepth as u8,6,0,0,0]);chunk(b"IHDR",&header,&mut writer,b)?;
    // A correction must not silently relabel an untagged original as sRGB.
    if let Some(edit)=&edit{
        if let Some((raw,_))=&edit.profile{
            b.charge(u64::try_from(raw.len())?.checked_mul(32).ok_or("E_LIMIT: exact source ICC compression work")?,0)?;
            let profile=image_color::png_chunk_data(raw)?;
            chunk(b"iCCP",&profile,&mut writer,b)?;
        }else if let Some((color,_))=&edit.png_color{let(gamma,chrm)=color.chunks();chunk(b"gAMA",&gamma,&mut writer,b)?;chunk(b"cHRM",&chrm,&mut writer,b)?;}
        else if let Some(intent)=edit.srgb_intent{chunk(b"sRGB",&[intent],&mut writer,b)?;}
    }
    else{chunk(b"sRGB",&[0],&mut writer,b)?;}
    let compression=count(&program["compressionLevel"])?;if compression>9{return Err("E_TYPE: actual PNG zlib compression level".into());}
    let mut compressor=flate2::Compress::new(flate2::Compression::new(compression as u32),true);let mut buffer=Vec::with_capacity(CACHE);let mut error=0.;let mut compared=0u64;let mut max_error=0f64;let mut preserved=0u64;let mut corrected=0u64;
    let mut affected=0u64;let mut alpha_changed=0u64;let mut hidden_rgb_changed=0u64;
    for y in 0..source.extent[1]{buffer.push(0);for x in 0..source.extent[0]{let contributors=source.contributors(x,y);b.charge(contributors.len()as u64*64+1,0)?;
        if contributors.is_empty(){return Err("E_INTEGRITY: actual output pixel has no owned generated tile".into());}let mut values=Vec::new();let mut total=0.;let mut color=[0.;4];
        let mut exact=None;let mut coverage=1.;let mut original=None;
        if let Some(edit)=&edit{
            coverage=edit.coverage(x,y,b)?;let mut classification=None;
            for(tile,w)in contributors{
                let(base,proposed,class)=source.edit_sample(tile,x,y,b)?;
                if original.is_some_and(|p|p!=base){return Err("E_INTEGRITY: exact original samples disagree across correction tiles".into());}
                original=Some(base);
                let candidate_needed=coverage>0.&&!(edit.preserve_source_alpha&&base[3]==0);
                if candidate_needed&&edit.feature{
                    let class=class.ok_or("E_INTEGRITY: actual calibrated feature class missing")?;
                    if class==2{return Err("E_UNACCEPTED: ambiguous acquired feature correspondence requires resolved selection".into());}
                    if classification.is_some_and(|prior|prior!=class){return Err("E_UNACCEPTED: overlapping native feature classifications disagree".into());}
                    classification=Some(class);
                }
                if candidate_needed&&(!edit.feature||classification==Some(1)){
                    if source.tiles[tile].explicit_candidate==Some(false){
                        return Err("E_INCOMPLETE: selected original pixel has no actual retained correction candidate in a contributing tile".into());
                    }
                    let mut rgba=proposed.map(|n|f64::from(n)/65535.);
                    if edit.preserve_source_alpha{rgba[3]=f64::from(base[3])/65535.;}
                    if edit.srgb_intent.is_some()||edit.profile.is_some()||edit.png_color.is_some(){for i in 0..3{rgba[i]=linear(rgba[i]);}}
                    for i in 0..3{rgba[i]*=rgba[3];}
                    for i in 0..4{color[i]+=rgba[i]*w;}total+=w;values.push(rgba);
                }
            }
            if (edit.feature&&classification==Some(0))||
                (edit.preserve_source_alpha&&original.is_some_and(|base|base[3]==0)){coverage=0.;}
            if coverage==0.{
                exact=original;preserved=preserved.checked_add(1).ok_or("E_LIMIT: protected source pixel count")?;
            }else{corrected=corrected.checked_add(1).ok_or("E_LIMIT: selected source pixel count")?;}
        }else{
            for(tile,w)in contributors{let mut rgba=source.sample(tile,x,y,b)?;for i in 0..3{rgba[i]=linear(rgba[i])*rgba[3];}for i in 0..4{color[i]+=rgba[i]*w;}total+=w;values.push(rgba);}
        }
        if exact.is_none(){for v in &mut color{*v/=total;}}if values.len()>1{for rgba in &values{for i in 0..4{let delta=(rgba[i]-color[i]).abs();max_error=max_error.max(delta);error+=delta*delta;compared=compared.checked_add(1).ok_or("E_LIMIT: actual overlap measurements")?;}}}
        if let(Some(edit),Some(base))=(&edit,original){
            if let Some(settings)=grade.filter(|_|exact.is_none()){
                b.charge(40,0)?;
                grade_paint(&mut color,&mut coverage,settings,
                    edit.profile.is_some()||edit.png_color.is_some()||edit.srgb_intent.is_some());
            }
            if exact.is_none()&&coverage<1.{
                let mut rgba=base.map(|n|f64::from(n)/65535.);
                if let Some(transform)=edit.profile.as_ref().map(|(_,t)|t).or_else(||edit.png_color.as_ref().map(|(_,t)|t)){
                    b.charge(1024,0)?;
                    let rgb=transform.linear([rgba[0],rgba[1],rgba[2]])?;
                    rgba[..3].copy_from_slice(&rgb);
                }else if edit.srgb_intent.is_some(){for i in 0..3{rgba[i]=linear(rgba[i]);}}
                for i in 0..3{rgba[i]*=rgba[3];}
                for i in 0..4{color[i]=color[i]*coverage+rgba[i]*(1.-coverage);}
            }
        }
        let mut encoded_rgb=[0.;3];
        if exact.is_none()&&color[3]>0.{
            let linear_rgb=[color[0]/color[3],color[1]/color[3],color[2]/color[3]];
            encoded_rgb=if let Some(transform)=edit.as_ref().and_then(|e|e.profile.as_ref().map(|(_,t)|t).or_else(||e.png_color.as_ref().map(|(_,t)|t))){
                b.charge(1024,0)?;
                transform.source(linear_rgb)?
            }else if edit.as_ref().is_some_and(|e|e.srgb_intent.is_none()){
                linear_rgb
            }else{linear_rgb.map(|v|srgb(v.clamp(0.,1.)))};
        }
        let mut changed=false;let mut changed_hidden_rgb=false;
        for i in 0..4{
            let preserve_code=exact.map(|base|base[i]).or_else(||{
                if i==3&&edit.as_ref().is_some_and(|selection|selection.preserve_source_alpha){original.map(|base|base[3])}
                else{None}
            });
            let sample=if let Some(code)=preserve_code{
                // Source alpha is written as an exact code when requested.
                // All protected RGBA, including hidden RGB, stays exact.
                if bitdepth==8{
                    if code%257!=0{return Err("E_PRECISION: protected original source sample cannot be represented exactly".into());}
                    code/257
                }else{code}
            }else{
                let actual=if i==3{color[i]}else{encoded_rgb[i]};
                let limit=if bitdepth==8{255.}else{65535.};(actual.clamp(0.,1.)*limit).round()as u16
            };
            if let Some(base)=original{
                let expanded=if bitdepth==8{sample*257}else{sample};
                if expanded!=base[i]{
                    changed=true;
                    if i==3{alpha_changed=alpha_changed.checked_add(1).ok_or("E_LIMIT: actual changed alpha pixels")?;}
                    else if base[3]==0{changed_hidden_rgb=true;}
                }
            }
            if bitdepth==8{buffer.push(sample as u8);}else{buffer.extend_from_slice(&sample.to_be_bytes());}
            if buffer.len()>=CACHE-8{compress(&mut compressor,&buffer,false,&mut writer,b)?;buffer.clear();}}
        if changed{affected=affected.checked_add(1).ok_or("E_LIMIT: actual changed RGBA pixels")?;}
        if changed_hidden_rgb{hidden_rgb_changed=hidden_rgb_changed.checked_add(1).ok_or("E_LIMIT: actual changed hidden RGB pixels")?;}
    }}if !buffer.is_empty(){compress(&mut compressor,&buffer,false,&mut writer,b)?;}compress(&mut compressor,&[],true,&mut writer,b)?;
    let rms=if compared>0{(error/compared as f64).sqrt()}else{0.};if !rms.is_finite()||rms>tolerance||max_error>maximum{return Err("E_UNACCEPTED: actual independently generated tile overlap exceeds the acquired image fidelity contract".into());}
    if edit.is_some()&&corrected==0{return Err("E_SCOPE: correction selection contains no unprotected pixels".into());}
    chunk(b"IEND",&[],&mut writer,b)?;let extent=source.extent;
    let reserved=source.reserved.checked_add(edit.as_ref().map_or(0,|e|e.reserved)).ok_or("E_LIMIT: image stream memory settlement")?;
    let blend=if edit.as_ref().is_some_and(|e|e.profile.is_some()){"ICC-managed-extended-linear-srgb-premultiplied-alpha-partition-of-unity"}else if edit.as_ref().is_some_and(|e|e.png_color.is_some()){"PNG-color-managed-extended-linear-srgb-premultiplied-alpha-partition-of-unity"}else if edit.as_ref().is_some_and(|e|e.srgb_intent.is_none()){"untagged-source-code-value-premultiplied-alpha-partition-of-unity"}else{"linear-srgb-premultiplied-alpha-partition-of-unity"};
    let mut edit_metadata=edit.as_ref().map(|e|json!({"sourceBitDepth":e.source_depth,"srgbIntent":e.srgb_intent,
        "iccProfileSha256":e.profile.as_ref().map(|(raw,_)|{use sha2::{Digest,Sha256};format!("{:x}",Sha256::digest(raw))}),
        "pngColorSha256":e.png_color.as_ref().map(|(v,_)|v.digest()),
        "localization":if e.feature{"acquired-feature"}else{"explicit"},"overlapFeatureClassificationChecked":e.feature,
        "explicitCandidateIncidenceChecked":explicit_incidence_checked,
        "sourcePrecisionRaisedAboveOrdinaryOutput":bitdepth>generated_bitdepth,
        "protectedOrUnaffectedPixels":preserved,"selectedPixels":corrected,"protectedSourceCodesWrittenDirectly":true,
        "preserveSourceAlphaRequested":e.preserve_source_alpha,"changedRgbaPixels":affected,"changedAlphaPixels":alpha_changed,
        "changedHiddenRgbPixels":hidden_rgb_changed,"measurementScope":"actual-written-sample-codes",
        "overlappingSourceCodesCheckedExactly":true,"independentOriginalComparison":"pending"}));
    if let Some(metadata)=edit_metadata.as_mut().filter(|_|grade.is_some()){
        metadata["localGrade"]=value["edit"]["localGrade"].clone();
        metadata["gradeScope"]=json!("generated-paint-before-protected-compositing");
    }
    drop(source);drop(edit);drop(buffer);drop(compressor);
    b.limits.memory_bytes=b.limits.memory_bytes.checked_add(reserved).ok_or("E_LIMIT: restored image stream memory grant")?;
    let reference=writer.finish(b)?;
    Ok(json!({"bytes":reference,"sha256":reference["sha256"],"mime":"image/png","format":"png","metadata":{"extent":extent,"bitDepth":bitdepth,
        "overlapRms":rms,"maximumOverlapDifference":max_error,"comparedChannels":compared,"blend":blend,"completePixelCoverage":true,
        "exactCorrection":edit_metadata,"independentIdentityAndArtisticAcceptance":"pending"}}))
}

#[cfg(test)]
#[path="owned_image_stream_tests.rs"]
mod future_native_image_regressions;
