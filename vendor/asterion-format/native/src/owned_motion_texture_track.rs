//! Single-pass 2D original feature tracks from real texture, not marker or
//! per-frame candidate coordinates. A finite search can abstain on ambiguous
//! appearances; the retained anchor is never replaced with an inferred patch.
use super::*;
use crate::owned_inference::Budget as Numerical;
use std::sync::atomic::AtomicBool;

pub(crate) struct OriginalMotionTexture {
    policy:Value,
    anchor:Vec<f64>,
    seed:Option<Pixel>,
    automatic:Option<SeedSearch>,
    older:Option<Pose>,
    last:Option<Pose>,
    attempted:bool,
    missing:usize,
    maximum_gap:usize,
    workspace:u64,
    reservation:u64,
}

impl OriginalMotionTexture {
    pub(crate) fn admit(policy:&Value,max_pixels:usize,b:&mut Numerical,c:&AtomicBool)->Result<Self>{
        b.charge(96,c)?;
        let radius=count(&policy["patchRadius"])?;
        let maximum_gap=count(&policy["maximumReappearanceFrames"])?;
        let cells=radius.checked_mul(2).and_then(|n|n.checked_add(1))
            .and_then(|n|n.checked_mul(n)).filter(|n|radius>0&&*n<=max_pixels)
            .ok_or("E_LIMIT: original natural Motion patch extent")?;
        // Original patches coexist across active tracks. Temporary
        // comparisons are sequential and do not reserve one shared scratch
        // window per future track.
        let cells=u64::try_from(cells)?;
        let automatic=SeedSearch::admit(policy)?;
        let workspace=16384_u64.checked_add(automatic.map_or(0,|p|p.workspace))
            .ok_or("E_LIMIT: streamed original seed search workspace")?;
        let policy_bytes=crate::native_program::value_bytes(policy,b.max_bytes,0)?;
        let reservation=cells.checked_mul(24).and_then(|n|n.checked_add(policy_bytes))
            .and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: retained original texture and policy")?;
        b.charge(policy_bytes.div_ceil(16),c)?;
        b.reserve(reservation)?;
        Ok(Self{policy:policy.clone(),anchor:Vec::new(),seed:None,automatic,older:None,last:None,
            attempted:false,missing:0,maximum_gap,workspace,reservation})
    }

    pub(crate) fn release(self,b:&mut Numerical){
        let reserved=self.reservation;
        drop(self);
        b.release(reserved);
    }

    pub(crate) fn observe(&mut self,rgba:&image::RgbaImage,b:&mut Numerical,c:&AtomicBool)->Result<Option<[f64;2]>>{
        b.charge(1,c)?;
        b.with_live_scope(|b|{
            b.reserve(self.workspace)?;
            let mut local=Budget::new(crate::operative::Limits{work:b.max_work.saturating_sub(b.work),read_bytes:0,
                output_bytes:0,memory_bytes:self.workspace,branches:0,depth:16},c);
            let result=self.observe_borrowed(rgba,&mut local);
            b.work=b.work.checked_add(local.work).filter(|n|*n<=b.max_work)
                .ok_or("E_LIMIT: measured original appearance matching work")?;
            result
        })
    }

    fn observe_borrowed(&mut self,rgba:&image::RgbaImage,b:&mut Budget<'_>)->Result<Option<[f64;2]>>{
        let raster=Raster{values:RasterStorage::OriginalRgba(rgba),channels:4,frames:1,
            width:rgba.width().try_into()?,height:rgba.height().try_into()?};
        if !self.attempted{
            self.attempted=true;
            let alternatives=match self.automatic{
                Some(search)=>search.strongest(&raster,count(&self.policy["patchRadius"])?,b)?,
                None=>vec![pixel(&self.policy["firstFramePixel"])?],
            };
            for actual in alternatives{
                let t=Track::read_with_source_seed(&self.policy,raster.width,raster.height,Some(actual),b)?;
                let seed=Pose{center:t.seed,transform:t.affine[0]};
                let side=t.radius*2+1;
                self.anchor.clear();
                self.anchor.try_reserve_exact(product(&[3,side,side])?)?;
                let mut opaque=true;
                visit(t.radius,3,96,|ch,pos|{
                    let p=shifted(seed,pos,&t).ok_or("E_INTEGRITY: checked original texture seed")?;
                    if ch==0{
                        opaque&=raster.sample_lattice(3,0,p,t.subdivisions)?.low>=(2.*t.alpha-1.);
                    }
                    let s=raster.sample_lattice(ch,0,p,t.subdivisions)?;
                    if s.low!=s.high{return Err("E_INTEGRITY: actual original texture seed must be exact source pixels".into());}
                    self.anchor.push(s.low);
                    Ok(())
                },b)?;
                if opaque&&contrasting(&self.anchor,side,t.contrast)?{
                    // The initial feature is an actual RGB patch uniquely
                    // reopened in the signed local motion neighborhood.
                    if let MatchOutcome::Measured(chosen,_,_)=find_match(&raster,0,&t,&self.anchor,None,seed,b)?{
                        if chosen==seed{
                            self.seed=Some(actual);self.last=Some(seed);
                            return Ok(Some(centre(seed,t.subdivisions)));
                        }
                    }
                }
            }
            return Ok(None);
        }
        let Some(last)=self.last else{return Ok(None);};
        if self.missing>self.maximum_gap{return Ok(None);}
        let mut t=Track::read_with_source_seed(&self.policy,raster.width,raster.height,self.seed,b)?;
        let older=if self.missing==0{self.older}else{None};
        t.step=t.step.checked_mul(self.missing.saturating_add(1)).ok_or("E_LIMIT: actual texture reacquisition window")?;
        match find_match(&raster,0,&t,&self.anchor,older,last,b)?{
            MatchOutcome::Measured(found,_,_)=>{
                self.older=if self.missing==0{Some(last)}else{None};
                self.last=Some(found);
                self.missing=0;
                Ok(Some(centre(found,t.subdivisions)))
            }
            _=>{
                self.missing=self.missing.saturating_add(1);
                Ok(None)
            }
        }
    }
}

fn centre(pose:Pose,subdivisions:usize)->[f64;2]{
    pose.center.map(|n|n as f64/subdivisions as f64+0.5)
}
#[derive(Clone,Copy)]
struct SeedSearch { rectangle:[usize;4], maximum:usize, alternatives:usize, workspace:u64 }
impl SeedSearch {
    fn admit(config:&Value)->Result<Option<Self>>{
        let explicit=!config["firstFramePixel"].is_null();
        let regional=!config["seedRegion"].is_null();
        if explicit==regional{return Err("E_EVIDENCE: one signed exact seed or one original texture search region".into());}
        if explicit{return Ok(None);}
        let region=config["seedRegion"].as_array().filter(|v|v.len()==4).ok_or("E_TYPE: signed original texture rectangle")?;
        let rectangle=[count(&region[0])?,count(&region[1])?,count(&region[2])?,count(&region[3])?];
        let policy=&config["automaticSeed"];
        let maximum=count(&policy["maximumCenters"])?;
        let alternatives=count(&policy["maximumAlternatives"])?;
        if alternatives==0||alternatives>maximum{return Err("E_LIMIT: original bounded discriminative seed proposals".into());}
        let workspace=u64::try_from(alternatives)?.checked_mul(96).ok_or("E_LIMIT: seed shortlist residency")?;
        Ok(Some(Self{rectangle,maximum,alternatives,workspace}))
    }

    fn strongest(self,raster:&Raster<'_>,radius:usize,b:&mut Budget<'_>)->Result<Vec<Pixel>>{
        let [x0,y0,x1,y1]=self.rectangle;
        let width=x1.checked_sub(x0).filter(|n|*n>2*radius).ok_or("E_RANGE: original texture seed region width")?;
        let height=y1.checked_sub(y0).filter(|n|*n>2*radius).ok_or("E_RANGE: original texture seed region height")?;
        if x1>raster.width||y1>raster.height||
            (width-2*radius).checked_mul(height-2*radius).is_none_or(|n|n>self.maximum){
            return Err("E_LIMIT: signed automatic original texture seed extent".into());
        }
        let mut entries:Vec<(f64,Pixel)>=Vec::new();
        entries.try_reserve_exact(self.alternatives)?;
        for y in y0+radius..y1-radius{for x in x0+radius..x1-radius{
            // A true 2D local feature has retained gradient information
            // in two directions. An isolated stripe cannot anchor motion
            // along the stripe (the aperture ambiguity).
            let mut xx=0.;
            let mut yy=0.;
            let mut xy=0.;
            for ch in 0..3{for v in y-radius..y+radius{for u in x-radius..x+radius{
                b.charge(96,0)?;
                let p=raster.sample(ch,0,[u,v])?;
                let dx=raster.sample(ch,0,[u+1,v])?-p;
                let dy=raster.sample(ch,0,[u,v+1])?-p;
                xx+=dx*dx;yy+=dy*dy;xy+=dx*dy;
            }}}
            let distinguished=0.5*((xx+yy)-(xx-yy).hypot(2.*xy));
            if !distinguished.is_finite()||distinguished<=0.{continue;}
            if entries.len()<self.alternatives{entries.push((distinguished,[x,y]));}
            else{
                b.charge(u64::try_from(entries.len())?.saturating_mul(16),0)?;
                let (i,&(weak,_))=entries.iter().enumerate().min_by(|(_,a),(_,z)|a.0.total_cmp(&z.0))
                    .ok_or("E_INTEGRITY: exact bounded seed shortlist")?;
                if distinguished>weak{entries[i]=(distinguished,[x,y]);}
            }
        }}
        b.charge(u64::try_from(entries.len())?.saturating_mul(64),0)?;
        entries.sort_unstable_by(|a,z|z.0.total_cmp(&a.0).then_with(||a.1.cmp(&z.1)));
        Ok(entries.into_iter().map(|(_,p)|p).collect())
    }
}
