//! Asterion-owned calibrated RGB-D to editable 2D UV texture fitting.
//! Stream actual first-hit samples into exact chart/texel domains rather
//! than inheriting one photograph or forcing detail into the vertex count.
use super::{array,count,finite,positive,vector,Budget,Bvh,Capture,Point,Policy,Result,Sample,SceneFace,Value};
use crate::owned_mechanics::interval::Range;
use serde_json::json;
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};
const UNALLOCATED:u32=u32::MAX;
const MIXED:u32=u32::MAX-1;

pub(super) struct Settings{
    pub width:usize,pub height:usize,pub max_pairs:usize,pub min_views:usize,pub min_texels:usize,
    pub min_heldout:usize,pub minimum_coverage:f64,pub maximum_error:f64,
}
impl Settings {
    pub(super) fn read(record:&Value)->Result<Self>{
        if record["schema"]!="asterion.e03-original-rgbd-uv-atlas-fit/1"{
            return Err("E_AUTHORITY: exact signed original UV atlas profile".into());
        }
        let s=Self{width:count(&record["width"])?,height:count(&record["height"])?,max_pairs:count(&record["maximumChartTexelPairs"])?,
            min_views:count(&record["minimumFitViewsPerTexel"])?,min_texels:count(&record["minimumSupportedTexels"])?,
            min_heldout:count(&record["minimumHeldoutMatchedPixelsPerView"])?,
            minimum_coverage:positive(&record["minimumQualifiedAtlasCoverage"])?,maximum_error:positive(&record["maximumHeldoutAbsoluteLinearRgbError"])?};
        if s.width==0||s.height==0||s.min_texels==0||s.min_views<2||s.min_heldout==0||s.max_pairs==0||s.minimum_coverage>1.||
            s.maximum_error>1.||s.width>u32::MAX as usize||s.height>u32::MAX as usize||
            s.width.checked_mul(s.height).is_none_or(|n|n<s.min_texels){
            return Err("E_AUTHORITY: bounded actual atlas and independent multiple-original evidence thresholds".into());
        }
        Ok(s)
    }
}
pub(super) struct Domain{
    pub width:usize,pub height:usize,uv:Vec<[f64;2]>,face_chart:Vec<u32>,pub chart_ids:Vec<u32>,
}
fn cell(value:f64,size:usize)->usize{
    ((value.clamp(0.,1.)*size as f64).floor()as usize).min(size-1)
}
fn side(a:[f64;2],z:[f64;2],q:[Range;2])->Range{
    let [x,y]=a.map(Range::exact);
    Range::exact(z[0]).sub(x).mul(q[1].sub(y)).sub(Range::exact(z[1]).sub(y).mul(q[0].sub(x)))
}
fn outside(triangle:[[f64;2];3],direction:Ordering,cols:[Range;2],rows:[Range;2])->bool{
    (0..3).any(|i|cols.into_iter().all(|x|rows.into_iter().all(|y|{
        let s=side(triangle[i],triangle[(i+1)%3],[x,y]);
        s.defined&&if direction.is_gt(){s.high<0.}else{s.low>0.}
    })))
}
impl Domain{
    pub(super) fn build(uv:&Value,faces:&Value,charts:&Value,settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let vertices=array(uv)?;let faces=array(faces)?;let charts=array(charts)?;
        let n=settings.width.checked_mul(settings.height).ok_or("E_LIMIT: actual texture domain")?;
        let memory=u64::try_from(n)?.checked_mul(4).and_then(|v|v.checked_add(u64::try_from(vertices.len()).ok()?.checked_mul(32)?))
            .and_then(|v|v.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(4)?)).ok_or("E_LIMIT: calibrated UV indexing working set")?;
        b.reserve(memory)?;
        let uv=vertices.iter().map(|value|->Result<[f64;2]>{
            b.charge(32,c)?;
            let coordinate=vector::<2>(value)?.map(|v|f64::from(v as f32));
            if coordinate.iter().any(|v|!(0. ..=1.).contains(v)){
                return Err("E_UV: genuine calibrated nearest atlas needs actual normalized conventional UVs".into());
            }
            Ok(coordinate)
        }).collect::<Result<Vec<_>>>()?;
        let mut face_chart=Vec::new();face_chart.try_reserve_exact(faces.len())?;
        for (index,chart) in charts.iter().enumerate(){
            b.charge(32,c)?;
            let id=chart.get("connectedChart").map(count).transpose()?.unwrap_or(index);
            if id>index{return Err("E_UV: actual retained chart group cannot anticipate an unobserved earlier chart".into());}
            let id=u32::try_from(id)?;let first=count(&chart["firstFace"])?;let count=count(&chart["faceCount"])?;
            if id>=MIXED||first!=face_chart.len()||count==0||first.checked_add(count).is_none_or(|v|v>faces.len()){
                return Err("E_UV: complete actual ordered editable atlas chart-to-face incidence".into());
            }
            face_chart.resize(first+count,id);
        }
        if face_chart.len()!=faces.len()||faces.is_empty(){return Err("E_UV: every actual triangle must belong to a measured atlas chart".into());}
        let mut chart_ids=Vec::new();chart_ids.try_reserve_exact(n)?;chart_ids.resize(n,UNALLOCATED);
        let mut pairs=0usize;
        for (i,triangle) in faces.iter().enumerate(){
            b.charge(96,c)?;
            let row=array(triangle)?;
            if row.len()!=3{return Err("E_UV: calibrated original triangle-to-texel footprint requires three ordered vertices".into());}
            let indices=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            if indices.iter().any(|v|*v>=uv.len()){return Err("E_UV: original editable UV vertex incidence".into());}
            let triangle=indices.map(|v|uv[v]);
            let direction=crate::native_geometry::orientation_2d(triangle,b,c)?;
            if direction.is_eq(){return Err("E_UV: zero-area actual conventional atlas face cannot own captured texture".into());}
            let bounds=|d,size|[cell(triangle.iter().map(|v|v[d]).fold(1.,f64::min),size),
                cell(triangle.iter().map(|v|v[d]).fold(0.,f64::max),size)];
            let [x0,x1]=bounds(0,settings.width);let [y0,y1]=bounds(1,settings.height);
            for y in y0..=y1{for x in x0..=x1{
                pairs=pairs.checked_add(1).filter(|v|*v<=settings.max_pairs).ok_or("E_LIMIT: actual calibrated UV triangle and texel incidence checks")?;
                b.charge(352,c)?;
                let edge=|i,size|Range::exact(i as f64).div(Range::exact(size as f64));
                if outside(triangle,direction,[edge(x,settings.width),edge(x+1,settings.width)],
                    [edge(y,settings.height),edge(y+1,settings.height)]){continue;}
                let found=&mut chart_ids[y*settings.width+x];
                if *found==UNALLOCATED{*found=face_chart[i];}
                else if *found!=face_chart[i]{*found=MIXED;}
            }}
        }
        // An imported UV chart can fold or lie to the chart metadata even
        // after chart-local screen coordinates look nondegenerate. Before any
        // color fusion, compare actual UV faces with exact incidence rather
        // than trusting chart ownership alone.
        let uv_faces=faces.iter().map(|row|{
            b.charge(16,c)?;let row=array(row)?;Ok([count(&row[0])?,count(&row[1])?,count(&row[2])?])
        }).collect::<Result<Vec<_>>>()?;
        let hierarchy=crate::native_geometry::Bvh::build(uv_faces.len(),8,|i|Ok(uv_faces[i].map(|v|[uv[v][0],uv[v][1],0.])),b,c)?;
        let intersections=hierarchy.surface_intersections(&uv_faces,settings.max_pairs,1,b,c);
        b.release(hierarchy.resident_bytes());drop(hierarchy);
        if !intersections?.1.is_empty(){
            return Err("E_UV: actual overlapping calibrated conventional atlas would conflate distinct original surfaces".into());
        }
        Ok(Self{width:settings.width,height:settings.height,uv,face_chart,chart_ids})
    }
    pub(super) fn chart_for_face(&self,face:usize)->Option<u32>{self.face_chart.get(face).copied()}
    pub(super) fn chart_for_sample(&self,sample:&Sample,face:usize)->Option<u32>{
        self.tap(sample,face).and_then(|tap|self.chart_ids.get(tap).copied())
    }
    pub(super) fn chart_scalar(&self,index:usize,values:&std::collections::BTreeMap<u32,u8>)->Result<u8>{
        match self.chart_ids.get(index).copied(){
            Some(UNALLOCATED)=>Ok(255),
            Some(MIXED)=>Err("E_UV: representable spatial gloss needs no mixed-chart nearest texel".into()),
            Some(id)=>values.get(&id).copied().ok_or_else(||"E_BINDING: no calibrated roughness for actual chart texel".into()),
            None=>Err("E_UV: exact calibrated roughness atlas extent".into())
        }
    }
    pub(super) fn has_single_chart(&self,index:usize)->bool{
        self.chart_ids.get(index).is_some_and(|id|*id< MIXED)
    }
    pub(super) fn tap(&self,sample:&Sample,face:usize)->Option<usize>{
        let point=|axis|sample.indices.into_iter().zip(sample.hit.barycentric_bounds).fold(Range::exact(0.),|sum,(index,w)|
            sum.add(Range::exact(self.uv[index][axis]).mul(Range::interval(w[0],w[1]))));
        let tap=|coord:Range,size|->Option<usize>{
            if !coord.defined{return None;}
            // The product and renderer's varying are binary32. A texel
            // witnessed only by a rounding-boundary assumption is not proof.
            let error=4.*f64::from(f32::EPSILON)*(coord.low.abs().max(coord.high.abs())+1.);
            let low=cell(coord.low-error,size);let high=cell(coord.high+error,size);
            (low==high).then_some(low)
        };
        let index=tap(point(1),self.height)?*self.width+tap(point(0),self.width)?;
        (self.chart_ids[index]==*self.face_chart.get(face)?).then_some(index)
    }
}
#[derive(Clone,Copy,Default)]
struct Coeff{rhs:Point,denominator:Point,last:Option<usize>,views:usize}
pub(super) struct Atlas{pub domain:Domain,pub pixels:Vec<u8>,pub support:Vec<bool>}
impl Atlas{
    pub(super) fn color(&self,sample:&Sample,face:usize)->Option<Point>{
        let tap=self.domain.tap(sample,face)?;
        if !self.support[tap]{return None;}
        Some(std::array::from_fn(|i|srgb_decode(self.pixels[tap*4+i])))
    }
    pub(super) fn texture(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.reserve(u64::try_from(self.pixels.len())?.checked_mul(40).ok_or("E_LIMIT: retained editable UV byte texture")?)?;
        b.charge(u64::try_from(self.pixels.len())?,c)?;
        Ok(json!({"shape":[self.domain.height,self.domain.width,4],"values":self.pixels,"texCoord":0,
            "sampler":{"min":"nearest","mag":"nearest","wrapS":"clamp","wrapT":"clamp"}}))
    }
}
fn srgb_encode(v:f64)->u8{
    let v=v.clamp(0.,1.);
    let value=if v<=0.0031308{v*12.92}else{1.055*v.powf(1./2.4)-0.055};
    (value*255.).round()as u8
}
pub(super) fn srgb_decode(v:u8)->f64{
    let v=f64::from(v)/255.;
    if v<=0.04045{v/12.92}else{((v+0.055)/1.055).powf(2.4)}
}
pub(super) fn support_ranges(support:&[bool],b:&mut Budget,c:&AtomicBool)->Result<Vec<[usize;2]>>{
    let mut result=Vec::new();let mut start=None;
    for (i,&sample) in support.iter().enumerate(){
        b.charge(8,c)?;
        if sample&&start.is_none(){start=Some(i);}
        if !sample{if let Some(first)=start.take(){b.reserve(128)?;result.push([first,i]);}}
    }
    if let Some(first)=start{b.reserve(128)?;result.push([first,support.len()]);}
    Ok(result)
}
pub(super) fn original_error(sample:&Sample,value:Point,relightable:bool)->Result<(f64,f64)>{
    let mut maximum=0f64;let mut sigma=0f64;
    for k in 0..3{
        let error=finite((value[k]*sample.gain[k]-sample.color[k]).abs())?;
        maximum=maximum.max(error);
        if relightable{
            let uncertainty=sample.radiance_error[k]+value[k]*sample.gain_error[k];
            sigma=sigma.max(finite(error/uncertainty)?);
        }
    }
    Ok((maximum,sigma))
}
pub(super) fn fit(mesh:&Value,owner:usize,captures:&[Capture<'_>],relightable:bool,maximum_normalized:Option<f64>,
    face_base:usize,faces:&[SceneFace],tree:&Bvh,p:&Policy,settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<(Atlas,Value)>{
    let domain=Domain::build(&mesh["uv"],&mesh["triangles"],&mesh["uvCharts"],settings,b,c)?;
    let count=domain.chart_ids.len();
    let output_bytes=u64::try_from(count)?.checked_mul(5).ok_or("E_LIMIT: retained actual atlas byte pixels and certainty")?;
    b.reserve(output_bytes)?;
    let (atlas,fit_ids)=b.with_live_scope(|b|{
        b.reserve(u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: calibrated atlas least-square texel workset")?)?;
        let mut fit_ids=BTreeSet::new();let mut unique=BTreeSet::new();let mut accum=vec![Coeff::default();count];
        for (i,capture) in captures.iter().enumerate().filter(|(_,capture)|capture.gloss.is_none()){
            b.reserve(128)?;b.charge(16,c)?;
            let digest=super::super::digest(capture.digest)?;
            if !unique.insert(digest){return Err("E_EVIDENCE: duplicate raw original does not add actual atlas support or held-out coverage".into());}
            if capture.heldout{continue;}
            let mut used=0usize;
            capture.observe(faces,owner,tree,p,b,c,|s,b|{
                b.charge(128,c)?;
                let local=s.hit.index.checked_sub(face_base).ok_or("E_INVARIANT: original UV face index")?;
                let Some(tap)=domain.tap(&s,local)else{return Ok(());};
                used=used.checked_add(1).ok_or("E_LIMIT: exact captured atlas observations")?;
                let cell=&mut accum[tap];
                if cell.last!=Some(i){cell.last=Some(i);cell.views=cell.views.checked_add(1).ok_or("E_LIMIT: source views per UV texel")?;}
                for k in 0..3{
                    cell.rhs[k]=finite(cell.rhs[k]+s.gain[k]*s.color[k])?;
                    cell.denominator[k]=finite(cell.denominator[k]+s.gain[k]*s.gain[k])?;
                }
                Ok(())
            })?;
            if used>0{fit_ids.insert(digest);}
        }
        if fit_ids.len()<settings.min_views{return Err("E_EVIDENCE: original measured atlas requires separate simultaneous fitted originals".into());}
        let n=count.checked_mul(4).ok_or("E_LIMIT: exact UV RGBA output extent")?;
        let mut pixels=Vec::new();pixels.try_reserve_exact(n)?;
        let mut support=Vec::new();support.try_reserve_exact(count)?;
        for cell in accum{
            b.charge(64,c)?;
            let known=cell.views>=settings.min_views&&cell.denominator.iter().all(|n|*n>0.);
            let rgb=if known{std::array::from_fn(|k|srgb_encode(cell.rhs[k]/cell.denominator[k]))}else{[srgb_encode(0.5);3]};
            pixels.extend(rgb);pixels.push(255);support.push(known);
        }
        Ok((Atlas{domain,pixels,support},fit_ids))
    })?;
    b.reserve(u64::try_from(fit_ids.len())?.checked_mul(96).ok_or("E_LIMIT: actual retained atlas original references")?)?;
    let allocated=atlas.domain.chart_ids.iter().filter(|&&id|id!=UNALLOCATED).count();
    let known=atlas.support.iter().filter(|&&value|value).count();
    let mixed=atlas.domain.chart_ids.iter().filter(|&&id|id==MIXED).count();
    b.charge(u64::try_from(count)?.checked_mul(3).ok_or("E_LIMIT: actual atlas authority totals")?,c)?;
    if known<settings.min_texels||(known as f64)<(allocated as f64)*settings.minimum_coverage{
        return Err("E_EVIDENCE: retained original union does not cover the signed minimum actual editable UV atlas area".into());
    }
    let mut heldout=Vec::new();
    for capture in captures.iter().filter(|capture|capture.gloss.is_none()&&capture.heldout){
        let mut samples=0;let mut maximum=0f64;let mut sigma=0f64;
        capture.observe(faces,owner,tree,p,b,c,|s,b|{
            b.charge(140,c)?;
            let local=s.hit.index.checked_sub(face_base).ok_or("E_INVARIANT: actual held-out UV face")?;
            if let Some(point)=atlas.color(&s,local){
                let (error,norm)=original_error(&s,point,relightable)?;
                samples+=1;maximum=maximum.max(error);sigma=sigma.max(norm);
            }
            Ok(())
        })?;
        if samples<settings.min_heldout||maximum>settings.maximum_error||relightable&&maximum_normalized.is_none_or(|maximum|sigma>maximum){
            return Err("E_UNACCEPTED: measurable original held-out RGB-D does not confirm the reconstructed texture texel values".into());
        }
        b.reserve(768)?;
        heldout.push(json!({"originalSha256":capture.digest,"actualIndependentTexelSamples":samples,"maximumAbsoluteLinearRgbError":maximum,
            "maximumRadianceResidualSigma":relightable.then_some(sigma)}));
    }
    if heldout.is_empty(){return Err("E_EVIDENCE: actual calibrated texture requires a separate original held-out partition".into());}
    let report=json!({"schema":"asterion.e03-original-fused-uv-texture/1","width":atlas.domain.width,"height":atlas.domain.height,
        "colorSpace":"srgb8-ordinary-base-color-texture","qualifiedTexels":known,"allocatedChartTexels":allocated,"crossChartAmbiguousTexels":mixed,
        "measuredSupportRanges":support_ranges(&atlas.support,b,c)?,"unverifiedTexels":"diagnostic neutral; neither observed nor inferred canonical appearance",
        "originalFitSha256":fit_ids,"heldoutViews":heldout,"heldoutUsedForFitting":false,"relightable":relightable,
        "fitMethod":"registered-visible-depth-barycentric-texel-unit-lamp-least-squares","scope":"actual standard nearest clamped UV texels; camera and lighting outside original strata remain unqualified"});
    Ok((atlas,report))
}
