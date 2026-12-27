//! Original-resolution same-region corner descriptors for E08. This is the
//! same luminance/64-bit local comparison as K01, taken while the exact
//! ordered region measurement already visits source pixels. Only 9 source
//! rows and the bounded current landmark representation are retained.
use crate::Result;
use serde_json::{json,Value};

const NONE:usize=usize::MAX;
#[derive(Clone,Copy)]
struct Sample{owner:usize,luma:f64,chroma:[f64;3]}
const EMPTY:Sample=Sample{owner:NONE,luma:0.,chroma:[0.;3]};
struct Corner{x:usize,y:usize,response:f64,bits:u64,stencil:Option<Box<[f64;81]>>}
pub(super) struct Collector{
    width:usize,height:usize,rows:Vec<Sample>,seen:usize,
    peaks:Vec<[Vec<Corner>;16]>,partial:Option<Vec<[Vec<Corner>;16]>>,chromatic:Option<Vec<[Vec<Corner>;16]>>,scaled:Option<Box<Collector>>,pub work:u64,valid:bool,polar:bool,work_cap:u64,
}
fn meter(work:&mut u64,cap:u64,valid:&mut bool,cost:u64)->bool{
    if let Some(next)=work.checked_add(cost).filter(|v|*v<=cap){*work=next;true}
    else{*valid=false;false}
}
impl Collector{
    pub fn memory(w:u64,regions:u64)->Option<u64>{
        w.checked_mul(9*std::mem::size_of::<Sample>()as u64)?
            .checked_add(regions.checked_mul(16*3*128+4096)?)
    }
    // Reserve all possible 9x9 valid-stencil comparisons and local
    // descriptor computations, before borrowing work from the source pass.
    // No original-size ceiling: the operation can be omitted at a real
    // insufficient grant without changing the existing measurements.
    pub fn reserve(w:u64,h:u64)->Option<u64>{w.checked_mul(h)?.checked_mul(1200)}
    pub fn minimum_work(w:u64,h:u64)->Option<u64>{w.checked_mul(h)?.checked_mul(12)}
    pub fn polar_reserve(w:u64,h:u64,regions:u64)->Option<u64>{
        w.checked_mul(h)?.checked_mul(180)?.checked_add(regions.checked_mul(48*2100)?)
    }
    pub fn polar_memory(regions:u64)->Option<u64>{regions.checked_mul(48*(81*8+64)+128)}
    pub fn partial_memory(regions:u64)->Option<u64>{regions.checked_mul(48*(81*8+64)+4096)}
    pub fn partial_reserve(w:u64,h:u64,regions:u64)->Option<u64>{w.checked_mul(h)?.checked_mul(300)?.checked_add(regions.checked_mul(48*2100)?)}
    pub fn chromatic_cost(w:u64,h:u64,regions:u64)->Option<(u64,u64,u64)>{
        Some((w.checked_mul(h)?.checked_mul(1116)?.checked_add(regions.checked_mul(48*2100)?)?,
            regions.checked_mul(48*(81*8+64)+4096)?,regions.checked_mul(48*4096+4096)?))
    }
    pub fn enable_chromatic(&mut self)->Result<()>{
        let mut rows=Vec::new();rows.try_reserve_exact(self.peaks.len())?;
        for _ in &self.peaks{rows.push(std::array::from_fn(|_|Vec::with_capacity(3)));}
        self.chromatic=Some(rows);Ok(())
    }
    /// Each additional native scale is admitted by actual work, memory
    /// and output grants, not by an authored image-size ceiling.
    pub fn scale_cost(w:u64,h:u64,regions:u64)->Option<(u64,u64,u64)>{
        let (u,v)=(w/2,h/2);if u<9||v<9{return None}
        let work=Self::reserve(u,v)?.checked_add(Self::polar_reserve(u,v,regions)?)?.checked_add(u.checked_mul(v)?.checked_mul(16)?)?;
        let memory=Self::memory(u,regions)?.checked_add(Self::polar_memory(regions)?)?;
        let result=regions.checked_mul(48*4096+4096)?;
        Some((work,memory,result))
    }
    pub fn add_scales(&mut self,levels:usize)->Result<()>{
        if levels==0{return Ok(())}
        let (w,h)=(self.width/2,self.height/2);
        let mut child=Self::new_with_budget(w,h,self.peaks.len(),true,u64::MAX)?;
        child.add_scales(levels-1)?;
        self.scaled=Some(Box::new(child));Ok(())
    }
    // Only final retained stencils are interpreted; temporary competing
    // corners never run a full angular computation. Exact original samples
    // fit in this bounded additional per-region scratch.
    pub fn finish_work(&self)->u64{
        if !self.valid||self.seen!=self.width*self.height{return 0;}
        self.peaks.iter().flat_map(|cells|cells.iter()).flatten()
            .filter(|corner|corner.stencil.is_some()).count()as u64*2100+self.partial.as_ref().map_or(0,|rows|rows.iter().flat_map(|cells|cells.iter()).map(|c|c.len()as u64).sum::<u64>()*2100)+self.scaled.as_ref().map_or(0,|c|c.finish_work())+self.chromatic.as_ref().map_or(0,|rows|rows.iter().flat_map(|cells|cells.iter()).map(|c|c.len()as u64).sum::<u64>()*2100)
    }
    pub fn new(w:usize,h:usize,regions:usize)->Result<Self>{Self::new_with_polar(w,h,regions,false)}
    pub fn new_with_polar(w:usize,h:usize,regions:usize,polar:bool)->Result<Self>{
        Self::new_with_budget(w,h,regions,polar,u64::MAX)
    }
    pub fn new_with_budget(w:usize,h:usize,regions:usize,polar:bool,work_cap:u64)->Result<Self>{
        Self::new_with_partial_budget(w,h,regions,polar,false,work_cap)
    }
    pub fn new_with_partial_budget(w:usize,h:usize,regions:usize,polar:bool,partial:bool,work_cap:u64)->Result<Self>{
        let mut rows=Vec::new();rows.try_reserve_exact(w.checked_mul(9).ok_or("E_LIMIT: source landmark rows")?)?;
        rows.resize(w*9,EMPTY);
        let mut peaks=Vec::new();peaks.try_reserve_exact(regions)?;
        for _ in 0..regions{peaks.push(std::array::from_fn(|_|Vec::with_capacity(3)));}
        let partial=if partial&&polar{let mut p=Vec::new();p.try_reserve_exact(regions)?;for _ in 0..regions{p.push(std::array::from_fn(|_|Vec::with_capacity(3)));}Some(p)}else{None};
        Ok(Self{width:w,height:h,rows,seen:0,peaks,partial,chromatic:None,scaled:None,work:0,valid:true,polar,work_cap})
    }
    fn sample(&self,x:usize,y:usize)->Sample{self.rows[(y%9)*self.width+x]}
    pub fn invalidate(&mut self){self.valid=false;}
    pub fn observe(&mut self,x:usize,y:usize,owner:usize,rgba:[u16;4])->Result<()>{
        let code=|v:u16|f64::from(((u32::from(v)+128)/257)as u8)/255.;
        let sample=if owner!=NONE&&code(rgba[3])>=0.99{
            let rgb=[code(rgba[0]),code(rgba[1]),code(rgba[2])];Sample{owner,luma:0.2126*rgb[0]+0.7152*rgb[1]+0.0722*rgb[2],chroma:if self.chromatic.is_some(){crate::visual_landmarks::chromatic::opponent(rgb)}else{[0.;3]}}
        }else{EMPTY};
        self.observe_sample(x,y,sample)
    }
    fn observe_sample(&mut self,x:usize,y:usize,sample:Sample)->Result<()>{
        if !self.valid{return Ok(());}
        if y.checked_mul(self.width).and_then(|n|n.checked_add(x))!=Some(self.seen){
            return Err("E_INTEGRITY: source landmark stream order".into());
        }
        self.seen+=1;if !meter(&mut self.work,self.work_cap,&mut self.valid,4+if self.chromatic.is_some(){12}else{0}){return Ok(());}
        self.rows[(y%9)*self.width+x]=sample;
        if self.scaled.is_some()&&x%2==1&&y%2==1{
            let support=[self.sample(x-1,y-1),self.sample(x,y-1),self.sample(x-1,y),sample];
            let owner=sample.owner;
            // Every coarse pixel has four exact, exclusively visible
            // originals from one subject. Mixed owners are missing, never blended.
            let down=if owner!=NONE&&support.iter().all(|v|v.owner==owner){
                Sample{owner,luma:support.iter().map(|v|v.luma).sum::<f64>()/4.,chroma:std::array::from_fn(|k|support.iter().map(|v|v.chroma[k]).sum::<f64>()/4.)}
            }else{EMPTY};
            let child=self.scaled.as_mut().unwrap();
            let prior=child.work;child.observe_sample(x/2,y/2,down)?;
            let cost=child.work-prior+16;
            if !meter(&mut self.work,self.work_cap,&mut self.valid,cost){return Ok(());}
        }
        if x+1!=self.width||y<8||self.width<9{return Ok(());}
        let cy=y-4;
        for cx in 4..self.width-4{
            if !meter(&mut self.work,self.work_cap,&mut self.valid,8){return Ok(());}
            let owner=self.sample(cx,cy).owner;if owner==NONE{continue;}
            if owner>=self.peaks.len(){return Err("E_INTEGRITY: source landmark region".into());}
            let rows=&self.rows;let width=self.width;
            let at=|dx:isize,dy:isize|rows[((cy as isize+dy)as usize%9)*width+(cx as isize+dx)as usize];
            if let Some(chromatic)=&mut self.chromatic{
                if !meter(&mut self.work,self.work_cap,&mut self.valid,1100){return Ok(())}
                let complete=(-4isize..=4).all(|dy|(-4isize..=4).all(|dx|at(dx,dy).owner==owner));
                if complete{
                    let response=crate::visual_landmarks::chromatic::response(|dx,dy|at(dx,dy).chroma);
                    let slot=4*(4*cy/self.height)+4*cx/self.width;let row=&mut chromatic[owner][slot];
                    if response>=0.0004&&(row.len()<3||row[2].response<response){
                        let stencil=crate::visual_landmarks::chromatic::stencil(|dx,dy|at(dx,dy).chroma);
                        let bits=crate::visual_landmarks::chromatic::brief(&stencil);
                        row.push(Corner{x:cx,y:cy,response,bits,stencil:Some(Box::new(stencil))});
                        row.sort_by(|a,b|b.response.total_cmp(&a.response).then_with(||(a.y,a.x).cmp(&(b.y,b.x))));row.truncate(3);
                    }
                }
            }
            if let Some(partial)=&mut self.partial{
                if !meter(&mut self.work,self.work_cap,&mut self.valid,300){return Ok(());}
                let complete=(-4isize..=4).all(|dy|(-4isize..=4).all(|dx|at(dx,dy).owner==owner));
                if !complete{
                    let mut a=0.;let mut z=0.;let mut cross=0.;let mut votes=0;
                    for dy in [-2isize,0,2]{for dx in [-2isize,0,2]{
                        let samples=[at(dx-1,dy),at(dx+1,dy),at(dx,dy-1),at(dx,dy+1)];
                        if samples.iter().any(|p|p.owner!=owner){continue}
                        let gx=samples[1].luma-samples[0].luma;let gy=samples[3].luma-samples[2].luma;
                        a+=gx*gx;z+=gy*gy;cross+=gx*gy;votes+=1;
                    }}
                    let response=(a*z-cross*cross)/(a+z+1e-12);
                    if votes>=3&&response>=0.0004{
                        let slot=4*(4*cy/self.height)+4*cx/self.width;let row=&mut partial[owner][slot];
                        if row.len()<3||row[2].response<response{
                            // NaN is internal missing support only; the wire carries only valid ordinal comparisons.
                            let stencil=Some(Box::new(std::array::from_fn(|i|{let p=at((i%9)as isize-4,(i/9)as isize-4);if p.owner==owner{p.luma}else{f64::NAN}})));
                            row.push(Corner{x:cx,y:cy,response,bits:0,stencil});
                            row.sort_by(|a,b|b.response.total_cmp(&a.response).then_with(||(a.y,a.x).cmp(&(b.y,b.x))));row.truncate(3);
                        }
                    }
                }
            }
            let mut a=0.;let mut z=0.;let mut cross=0.;
            for dy in [-2isize,0,2]{for dx in [-2isize,0,2]{
                let gx=at(dx+1,dy).luma-at(dx-1,dy).luma;
                let gy=at(dx,dy+1).luma-at(dx,dy-1).luma;
                a+=gx*gx;z+=gy*gy;cross+=gx*gy;
            }}
            if !meter(&mut self.work,self.work_cap,&mut self.valid,96){return Ok(());}
            let response=(a*z-cross*cross)/(a+z+1e-12);
            if response<0.0004{continue;}
            let slot=4*(4*cy/self.height)+4*cx/self.width;
            let row=&self.peaks[owner][slot];
            if row.len()==3&&row[2].response>=response{continue;}
            if !meter(&mut self.work,self.work_cap,&mut self.valid,81){return Ok(());}
            if (-4isize..=4).any(|dy|(-4isize..=4).any(|dx|at(dx,dy).owner!=owner)){continue;}
            let local=|n:usize|{
                let dx=(n%7)as isize-3;let dy=(n/7)as isize-3;
                4.*at(dx,dy).luma+at(dx-1,dy).luma+at(dx+1,dy).luma+at(dx,dy-1).luma+at(dx,dy+1).luma
            };
            let mut bits=0u64;let mut seq=0x9e3779b9u32;
            let mut location=||{seq^=seq<<13;seq^=seq>>17;seq^=seq<<5;seq as usize%49};
            if !meter(&mut self.work,self.work_cap,&mut self.valid,900){return Ok(());}
            for k in 0..64{let u=location();let mut v=location();if u==v{v=(v+24)%49;}if local(u)>local(v){bits|=1u64<<k;}}
            if !(10..=54).contains(&bits.count_ones()){continue;}
            let stencil=if self.polar{
                if !meter(&mut self.work,self.work_cap,&mut self.valid,162){return Ok(());}
                Some(Box::new(std::array::from_fn(|i|at((i%9)as isize-4,(i/9)as isize-4).luma)))
            }else{None};
            let row=&mut self.peaks[owner][slot];
            row.push(Corner{x:cx,y:cy,response,bits,stencil});
            row.sort_by(|a,b|b.response.total_cmp(&a.response).then_with(||(a.y,a.x).cmp(&(b.y,b.x))));
            row.truncate(3);
        }
        Ok(())
    }
    pub fn finish(self,source:&Value)->Result<Vec<Value>>{
        if !self.valid||self.seen!=self.width*self.height{return Err("E_INTEGRITY: incomplete source landmark visit".into());}
        let partial=self.partial;let chromatic=self.chromatic;let coarse=self.scaled.map(|c|c.finish(source)).transpose()?;
        Ok(self.peaks.into_iter().enumerate().map(|(region,cells)|json!({
            "schema":"asterion.e08-original-region-landmarks/1","state":"complete-exclusive-source-visit",
            "sourceSha256":source,"sha256":source,"region":region,"width":self.width,"height":self.height,
            "descriptor":"asterion.original-luma-brief64/1","completeOriginalCoverage":true,
            "landmarks":cells.into_iter().flatten().map(|c|{
                let mut row=json!([c.x,c.y,format!("{:016x}",c.bits),c.response]);
                if let Some(stencil)=c.stencil{
                    if let Some(polar)=crate::visual_landmarks::polar::signature(|dx,dy|stencil[((dy+4)*9+dx+4)as usize]){
                        row.as_array_mut().unwrap().push(polar.value());
                    }
                }row
            }).collect::<Vec<_>>(),
            "partialAngularLandmarks":partial.as_ref().map(|rows|rows[region].iter().flatten().filter_map(|c|{
                let stencil=c.stencil.as_ref()?;let p=crate::visual_landmarks::polar::signature(|dx,dy|stencil[((dy+4)*9+dx+4)as usize])?;
                Some(json!([c.x,c.y,p.value()]))
            }).collect::<Vec<_>>()).unwrap_or_default(),
            "chromaticLandmarks":chromatic.as_ref().map(|rows|rows[region].iter().flatten().filter_map(|c|{
                let stencil=c.stencil.as_ref()?;let p=crate::visual_landmarks::polar::signature(|dx,dy|stencil[((dy+4)*9+dx+4)as usize])?;
                Some(json!([c.x,c.y,format!("{:016x}",c.bits),c.response,p.value()]))
            }).collect::<Vec<_>>()).unwrap_or_default(),
            "scaledAngularLandmarks":coarse.as_ref().map(|rows|{
                let row=&rows[region];
                let current=json!({"scale":2,"width":row["width"],"height":row["height"],
                    "landmarks":row["landmarks"].as_array().into_iter().flatten().filter(|p|p[4].is_object()).map(|p|json!([p[0],p[1],p[4]])).collect::<Vec<_>>()});
                let mut result=vec![current];
                for level in row["scaledAngularLandmarks"].as_array().into_iter().flatten(){
                    let mut level=level.clone();level["scale"]=json!(level["scale"].as_u64().unwrap()*2);
                    result.push(level);
                }result
            }).unwrap_or_default(),
            "competingSupportExcluded":true,"identityClaim":false
        })).collect())
    }
}
/// Restore the optional same-region witness into the exact ordinary
/// measurement record consumed by the signed perceptual producer.
/// A missing optional grant emits no observation; a mismatched witness
/// must never be attached to a different region or source.
pub(super) fn attach(row:&mut Value,witness:Value,source:&Value,region:usize)->Result<()>{
    if witness["schema"]!="asterion.e08-original-region-landmarks/1"||
        witness["state"]!="complete-exclusive-source-visit"||witness["region"]!=json!(region)||
        witness["sourceSha256"]!=*source||witness["sha256"]!=*source||
        witness["completeOriginalCoverage"]!=true||witness["competingSupportExcluded"]!=true||
        witness["identityClaim"]!=false{return Err("E_INTEGRITY: exact measured source-region landmark binding".into());}
    row["appearanceLandmarks"]=witness;Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn no_cross_region_or_transparent_stencil_can_emit_landmarks(){
        let mut c=Collector::new(32,32,2).unwrap();
        for y in 0..32{for x in 0..32{
            let value=if ((x/3+y/5)%2)==0{65535}else{0};
            c.observe(x,y,usize::from(x>=16),[value,value,value,65535]).unwrap();
        }}
        let rows=c.finish(&json!("a".repeat(64))).unwrap();
        for (i,row) in rows.iter().enumerate(){
            let points=row["landmarks"].as_array().unwrap();assert!(!points.is_empty());
            for p in points{let x=p[0].as_u64().unwrap();assert!(if i==0{x+4<16}else{x>=20});}
        }
        let mut c=Collector::new(8,8,1).unwrap();
        for y in 0..8{for x in 0..8{c.observe(x,y,0,[0,0,0,0]).unwrap();}}
        assert!(c.finish(&json!("a".repeat(64))).unwrap()[0]["landmarks"].as_array().unwrap().is_empty());
    }
    #[test]fn angular_features_use_only_same_original_region_stencils_and_preserve_fixed_bits(){
        let mut old=Collector::new(32,32,1).unwrap();
        let mut extended=Collector::new_with_polar(32,32,1,true).unwrap();
        for y in 0..32{for x in 0..32{
            let value=if ((x/3+y/5)%2)==0{65535}else{0};
            old.observe(x,y,0,[value,value,value,65535]).unwrap();
            extended.observe(x,y,0,[value,value,value,65535]).unwrap();
        }}
        let a=old.finish(&json!("a".repeat(64))).unwrap();
        let z=extended.finish(&json!("a".repeat(64))).unwrap();
        let a=a[0]["landmarks"].as_array().unwrap();let z=z[0]["landmarks"].as_array().unwrap();
        assert_eq!(a.len(),z.len());
        assert!(z.iter().any(|row|row[4]["schema"]=="asterion.original-angular-rank/1"));
        for (x,y) in a.iter().zip(z){assert_eq!(x.as_array().unwrap(),&y.as_array().unwrap()[..4]);}
    }

    #[test]fn finished_witness_is_attached_to_the_actual_same_region_result_only(){
        let mut collector=Collector::new_with_polar(32,32,1,true).unwrap();
        for y in 0..32{for x in 0..32{
            let value=if ((x/3+y/5)%2)==0{65535}else{0};
            collector.observe(x,y,0,[value,value,value,65535]).unwrap();
        }}
        assert!(collector.finish_work()>0);
        let source=json!("a".repeat(64));let witness=collector.finish(&source).unwrap().remove(0);
        let mut row=json!({"region":0,"sourcePixelCount":1024});
        assert!(attach(&mut row,witness.clone(),&source,1).is_err());
        assert!(attach(&mut row,witness.clone(),&json!("b".repeat(64)),0).is_err());
        attach(&mut row,witness.clone(),&source,0).unwrap();
        assert_eq!(row["appearanceLandmarks"],witness);
        assert!(row["appearanceLandmarks"]["landmarks"].as_array().unwrap().iter().any(|v|v[4].is_object()));
    }

    #[test]fn chromatic_rank_recovers_source_structure_without_luminance_or_competing_pixels(){
        let capture=|permuted:bool,competitor:u16|{
            let mut c=Collector::new_with_budget(64,64,2,true,u64::MAX).unwrap();c.enable_chromatic().unwrap();
            for y in 0..64{for x in 0..64{
                let owner=usize::from(x>=32);
                // Red and green codes chosen for nearly equal measured luminance.
                let pattern=((x/3+y/5)%2)==0;
                let [r,g,b]=if owner==1{[competitor,competitor,competitor]}else if pattern{[65535,0,0]}else{[0,76*257,0]};
                c.observe(x,y,owner,if permuted{[b,r,g,65535]}else{[r,g,b,65535]}).unwrap();
            }}
            c.finish(&json!("a".repeat(64))).unwrap().remove(0)
        };
        let a=capture(false,0);let same=capture(false,65535);let changed=capture(true,0);
        assert!(a["landmarks"].as_array().unwrap().is_empty());
        assert!(!a["chromaticLandmarks"].as_array().unwrap().is_empty());
        assert_eq!(a["chromaticLandmarks"],same["chromaticLandmarks"]);
        // Floating reduction order is immaterial to actual descriptor rank.
        let ranks=|v:&Value|v["chromaticLandmarks"].as_array().unwrap().iter().map(|p|json!([p[0],p[1],p[4]])).collect::<Vec<_>>();
        assert_eq!(ranks(&a),ranks(&changed));
    }
    #[test]fn native_dyadic_source_coverage_recovers_identical_descriptors_at_larger_render_scale(){
        let capture=|scale:usize,levels:usize,competitor:u16|{
            let (w,h)=(64*scale,64*scale);
            let mut c=Collector::new_with_budget(w,h,2,true,u64::MAX).unwrap();
            c.add_scales(levels).unwrap();
            for y in 0..h{for x in 0..w{
                let (xx,yy)=(x/scale,y/scale);
                let owner=usize::from(xx>=32);
                let v=if owner==1{competitor}else{(((xx*53+yy*31+xx*yy*19)%113)*580)as u16};
                c.observe(x,y,owner,[v,v,v,65535]).unwrap();
            }}
            c.finish(&json!("a".repeat(64))).unwrap().remove(0)
        };
        let base=capture(1,0,0);let enlarged=capture(2,1,65535);
        let points=base["landmarks"].as_array().unwrap().iter().filter(|p|p[4].is_object()).map(|p|json!([p[0],p[1],p[4]])).collect::<Vec<_>>();
        let level=&enlarged["scaledAngularLandmarks"][0];
        assert!(!points.is_empty());assert_eq!(level["landmarks"],json!(points));
        assert_eq!(level["scale"],2);assert_eq!(level["width"],64);
        assert_eq!(capture(2,1,0)["scaledAngularLandmarks"],enlarged["scaledAngularLandmarks"]);
    }
    #[test]fn partial_angular_stencils_ignore_competing_pixels_and_preserve_old_witness(){
        let capture=|competitor:u16,partial:bool|{
            let mut c=Collector::new_with_partial_budget(64,64,2,true,partial,u64::MAX).unwrap();
            for y in 0..64{for x in 0..64{
                let value=if ((x/3+y/5)%2)==0{65535}else{0};
                let owner=usize::from(x>=32);
                let v=if owner==0{value}else{competitor};c.observe(x,y,owner,[v,v,v,65535]).unwrap();
            }}
            c.finish(&json!("a".repeat(64))).unwrap().remove(0)
        };
        let prior=capture(0,false);let a=capture(0,true);let z=capture(65535,true);
        assert_eq!(prior["landmarks"],a["landmarks"]);assert_eq!(a["landmarks"],z["landmarks"]);
        assert_eq!(a["partialAngularLandmarks"],z["partialAngularLandmarks"]);
        assert!(!a["partialAngularLandmarks"].as_array().unwrap().is_empty());
        assert!(a["partialAngularLandmarks"].as_array().unwrap().iter().all(|p|p[0].as_u64().unwrap()<32));
    }
    #[test]fn optional_work_cap_never_publishes_partial_original_or_overspends(){
        let mut c=Collector::new_with_budget(32,32,1,false,10_000).unwrap();
        for y in 0..32{for x in 0..32{
            let value=if ((x/3+y/5)%2)==0{65535}else{0};
            c.observe(x,y,0,[value,value,value,65535]).unwrap();
        }}
        assert!(c.work<=10_000);
        assert!(c.finish(&json!("a".repeat(64))).is_err());
    }

}
