//! Native nonfolding scene-space placement hypothesis from independently
//! observed K03 regions. Each known region is translated rigidly or as an
//! isotropic similarity; intervening space is resampled without folding. No semantic segmentation,
//! copied final output, or fabricated visual identity.
use super::{admit,projection,observe,bounds,centre,key,Budget,Result,Value,json,BTreeMap};
pub(crate) const AXIS_LAYOUT:&str="asterion.artwork-observed-scene-axis-layout/1";
#[derive(Clone,Copy)]struct Aperture{actual:[f64;4],target:[f64;4]}
#[derive(Clone)]struct Map{knots:Vec<[f64;2]>}
impl Map{
    #[cfg(test)]
    fn solve(anchors:&[Aperture],axis:usize)->Option<Self>{Self::solve_scaled(anchors,axis,&vec![1.;anchors.len()])}
    fn solve_scaled(anchors:&[Aperture],axis:usize,scales:&[f64])->Option<Self>{
        if scales.len()!=anchors.len(){return None}
        let mut knots=vec![[0.,0.],[1.,1.]];
        for (a,&scale) in anchors.iter().zip(scales){
            if !scale.is_finite()||scale<=0.{return None}
            let x=centre(a.actual)[axis];let z=centre(a.target)[axis];
            for k in [axis,axis+2]{knots.push([a.actual[k],z+(a.actual[k]-x)*scale]);}
        }
        knots.sort_by(|a,z|a[0].total_cmp(&z[0]));
        let mut distinct:Vec<[f64;2]>=Vec::new();
        for k in knots{
            if k.iter().any(|v|!v.is_finite()||*v< -1e-12||*v>1.+1e-12){return None}
            if let Some(last)=distinct.last(){
                if (last[0]-k[0]).abs()<=1e-12{if (last[1]-k[1]).abs()>1e-12{return None}continue}
                if k[1]-last[1]<=1e-12{return None}
            }
            distinct.push(k);
        }
        // No intervening knot may distort an independently observed
        // aperture. Both axes use the same positive scale, so local shapes
        // change only by an isotropic similarity, never by shearing.
        for (a,&scale) in anchors.iter().zip(scales){
            let x=centre(a.actual)[axis];let z=centre(a.target)[axis];
            if distinct.iter().any(|k|k[0]>=a.actual[axis]-1e-12&&k[0]<=a.actual[axis+2]+1e-12&&(k[1]-z-(k[0]-x)*scale).abs()>1e-12){return None}
        }
        Some(Self{knots:distinct})
    }
    fn inverse(&self,z:f64)->Option<f64>{
        let span=self.knots.windows(2).find(|a|z>=a[0][1]&&z<=a[1][1])?;
        let ratio=(z-span[0][1])/(span[1][1]-span[0][1]);
        Some(span[0][0]+ratio*(span[1][0]-span[0][0]))
    }
}
fn measure(construction:&Value,knowledge:&Value,raw:&[u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<(Value,BTreeMap<String,f64>)>{
    let pixels=raw.chunks_exact(4).map(|r|[r[0]as f64/255.,r[1]as f64/255.,r[2]as f64/255.]).collect::<Vec<_>>();
    let mut errors=BTreeMap::new();let observed=observe(construction,knowledge,&pixels,&vec![0.;w*h],raw,w,h,&mut errors,b)?;
    Ok((observed,errors))
}
pub(crate) fn correction(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,v:usize,fit:[usize;4],b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    admit(construction,b)?;let Some(plan)=projection(construction,knowledge)else{return Ok(None)};
    let [left,top,w,h]=fit;let n=w.checked_mul(h).ok_or("E_LIMIT: actual axis-layout observation")?;
    if [u,v,w,h].contains(&0)||left.checked_add(w).is_none_or(|x|x>u)||top.checked_add(h).is_none_or(|y|y>v)||u.checked_mul(v).and_then(|x|x.checked_mul(4))!=Some(raw.len()){
        return Err("E_SHAPE: actual observed scene axis-layout raster".into());
    }
    let mut cropped=Vec::with_capacity(n*4);
    for y in top..top+h{b.check()?;cropped.extend_from_slice(&raw[(y*u+left)*4..(y*u+left+w)*4]);}
    let (before,errors)=measure(construction,knowledge,&cropped,w,h,b)?;
    let mut anchors=Vec::new();let mut indices=Vec::new();
    for (index,(source,row)) in plan.regions.iter().zip(before["regions"].as_array().into_iter().flatten()).enumerate(){
        if source.plane||source.swatch.is_none()||row["state"]!="observed"||row["id"]!=source.id{continue}
        let Some(actual)=bounds(&row["bounds"])else{continue};
        anchors.push(Aperture{actual,target:source.bounds});indices.push(index);
    }
    if anchors.len()<2{return Ok(None)}
    b.charge((anchors.len()as u64).checked_mul(anchors.len()as u64).and_then(|v|v.checked_mul(64)).ok_or("E_LIMIT: actual axis-layout constraints")?,0)?;
    let rigid=vec![1.;anchors.len()];
    let mut primary=render(construction,knowledge,raw,u,fit,&cropped,&plan,&indices,&anchors,&rigid,&errors,b)?;
    // If the exact target would fold/interleave or its actual observations
    // regress, try an independently source-supported relative translation
    // before giving up. It is not a new layout imposed on the Theme.
    if primary.is_none(){
        let estimated=(n as u64).saturating_mul((plan.regions.len()as u64).saturating_mul(120).saturating_add(512))
            .saturating_add((w+h)as u64*(anchors.len()as u64*16+32));
        if estimated<=b.limits.work.saturating_sub(b.work){if let Some(relative)=relative_anchors(&plan,&indices,&anchors,b)?{
            match render(construction,knowledge,raw,u,fit,&cropped,&plan,&indices,&relative,&rigid,&errors,b){
                Ok(Some((raster,mut witness)))=>{witness["sourceRelativeIntervalCandidate"]=json!(true);witness["sourceRelativeTargetApertures"]=json!(relative.iter().map(|r|r.target).collect::<Vec<_>>());primary=Some((raster,witness));},
                Ok(None)=>{},Err(e)if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>{b.check()?;},Err(e)=>return Err(e)
            }
        }}
    }
    let quantum=1./w.min(h)as f64;
    let mut scaled=Vec::with_capacity(anchors.len());
    let mut changed=false;
    for a in &anchors{
        let actual=[a.actual[2]-a.actual[0],a.actual[3]-a.actual[1]];let target=[a.target[2]-a.target[0],a.target[3]-a.target[1]];
        let denominator=actual[0]*actual[0]+actual[1]*actual[1];
        let factor=(actual[0]*target[0]+actual[1]*target[1])/denominator;
        // A requested anisotropic shape change is not an independently
        // supported resize. Keep that observed object rigid instead.
        let eligible=factor.is_finite()&&factor>0.&&(0..2).all(|k|(actual[k]*factor-target[k]).abs()<=quantum);
        let factor=if eligible&&actual.iter().any(|v|(v*(factor-1.)).abs()>quantum){factor}else{1.};
        changed|=factor!=1.;scaled.push(factor);
    }
    if !changed{return Ok(primary)}
    // Reuse the same measured parent. Lend the optional hypothesis only
    // remaining actual resource after the retained original candidate.
    let work=(n as u64).saturating_mul((plan.regions.len()as u64).saturating_mul(120).saturating_add(512))
        .saturating_add((w+h)as u64*(anchors.len()as u64*16+32));
    let extra=(n as u64).saturating_mul(112).saturating_add(raw.len()as u64);
    if work>b.limits.work.saturating_sub(b.work)||extra.saturating_add(primary.as_ref().map_or(0,|v|v.0.len()as u64))>b.limits.memory_bytes{return Ok(primary)}
    let alternative=match render(construction,knowledge,raw,u,fit,&cropped,&plan,&indices,&anchors,&scaled,&errors,b){
        Ok(value)=>value,
        Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>{b.check()?;return Ok(primary)}
        Err(e)=>return Err(e),
    };
    if let Some(candidate)=alternative{
        if let Some(prior)=primary.as_ref(){
            let rows=candidate.1["actualGeometry"].as_array().ok_or("E_INTEGRITY: scaled scene geometry receipt")?;
            let old=prior.1["actualGeometry"].as_array().ok_or("E_INTEGRITY: rigid scene geometry receipt")?;
            let old=old.iter().filter_map(|r|Some((r["key"].as_str()?,r["after"].as_f64()?))).collect::<BTreeMap<_,_>>();
            let mut improved=false;
            if rows.iter().all(|r|{
                let Some((key,value))=r["key"].as_str().zip(r["after"].as_f64())else{return false};
                let Some(&before)=old.get(key)else{return false};improved|=before-value>quantum;
                value<=before+1e-12
            })&&rows.len()==old.len()&&improved{return Ok(Some(candidate))}
            return Ok(primary)
        }
        return Ok(Some(candidate))
    }
    Ok(primary)
}
/// A held-confirmed interval supplies an alternative to moving objects
/// directly to the single authored centre. Keep the actual arrangement
/// wherever possible, while progressing toward the authored scene. The
/// only candidate movement is translation along each actual-to-authored
/// segment, and every constraint is remeasured after rendering.
fn relative_anchors(plan:&super::Projection,indices:&[usize],anchors:&[Aperture],b:&mut Budget<'_>)->Result<Option<Vec<Aperture>>>{
    let mut ranges=[[0.0f64,1.0];2];let mut used=false;
    for relation in &plan.relations{b.charge((indices.len()as u64).saturating_mul(2).saturating_add(32),0)?;
        let Some([lo,hi])=relation.source_interval else{continue};
        if !matches!(relation.kind.as_str(),"left"|"above"){continue}
        let (Some(a),Some(z))=(indices.iter().position(|i|*i==relation.from),indices.iter().position(|i|*i==relation.to))else{continue};
        let axis=usize::from(relation.kind=="above");let start=centre(anchors[z].actual)[axis]-centre(anchors[a].actual)[axis];
        let end=centre(anchors[z].target)[axis]-centre(anchors[a].target)[axis];let slope=end-start;
        if slope.abs()<1e-12{if !(lo..=hi).contains(&start){return Ok(None)}continue}
        let x=(lo-start)/slope;let y=(hi-start)/slope;
        ranges[axis][0]=ranges[axis][0].max(x.min(y));ranges[axis][1]=ranges[axis][1].min(x.max(y));
        if ranges[axis][0]>ranges[axis][1]+1e-12{return Ok(None)}used=true;
    }
    if !used{return Ok(None)}
    // Reach inside the feasible interval instead of landing on a
    // quantization-sensitive edge; unconstrained axes use the existing
    // authored target. The actual warp must still pass all shape/relations.
    let fraction=std::array::from_fn::<f64,2,_>(|k|if ranges[k]==[0.,1.]{1.}else{(ranges[k][0]+ranges[k][1])*0.5});
    if fraction.iter().any(|q|!q.is_finite()||!(0. ..=1.).contains(q))||fraction==[1.,1.]{return Ok(None)}
    let mut out=anchors.to_vec();for ap in &mut out{let a=centre(ap.actual);let z=centre(ap.target);
        for k in 0..2{let shift=(z[k]-a[k])*fraction[k];ap.target[k]=ap.actual[k]+shift;ap.target[k+2]=ap.actual[k+2]+shift;}}
    Ok(Some(out))
}
fn render(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,fit:[usize;4],cropped:&[u8],plan:&super::Projection,
    indices:&[usize],anchors:&[Aperture],scales:&[f64],errors:&BTreeMap<String,f64>,b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    let [left,top,w,h]=fit;let n=w*h;
    let Some(horizontal)=Map::solve_scaled(anchors,0,scales)else{return Ok(None)};
    let Some(vertical)=Map::solve_scaled(anchors,1,scales)else{return Ok(None)};
    if horizontal.knots.iter().chain(&vertical.knots).all(|k|(k[0]-k[1]).abs()<1e-12){return Ok(None)}
    // Inverse maps are separable and computed once per actual sensor row
    // and column, then reused across all color channels and pixels.
    let xs=(0..w).map(|x|horizontal.inverse((x as f64+0.5)/w as f64).ok_or("E_INVARIANT: actual inverse scene coordinate").map(|p|(p*w as f64-0.5).clamp(0.,w as f64-1.))).collect::<std::result::Result<Vec<_>,_>>()?;
    let ys=(0..h).map(|y|vertical.inverse((y as f64+0.5)/h as f64).ok_or("E_INVARIANT: actual inverse scene coordinate").map(|p|(p*h as f64-0.5).clamp(0.,h as f64-1.))).collect::<std::result::Result<Vec<_>,_>>()?;
    b.charge(((w+h)as u64).checked_mul((horizontal.knots.len()+vertical.knots.len())as u64*8).ok_or("E_LIMIT: actual inverse scene coordinates")?,0)?;
    let mut output=raw.to_vec();let mut corrected=vec![0u8;n*4];
    for (y,&py) in ys.iter().enumerate(){b.charge(w as u64*64,0)?;for (x,&px) in xs.iter().enumerate(){
        let(ix,iy)=(px.floor()as usize,py.floor()as usize);let(dx,dy)=(px-ix as f64,py-iy as f64);
        let(mut alpha,mut rgb)=(0.,[0.;3]);
        for (xx,wx) in [(ix,1.-dx),((ix+1).min(w-1),dx)]{for (yy,wy) in [(iy,1.-dy),((iy+1).min(h-1),dy)]{
            let at=(yy*w+xx)*4;let a=wx*wy*cropped[at+3]as f64;alpha+=a;for k in 0..3{rgb[k]+=a*cropped[at+k]as f64;}
        }}
        let at=(y*w+x)*4;corrected[at+3]=alpha.round().clamp(0.,255.)as u8;
        if corrected[at+3]>0{for k in 0..3{corrected[at+k]=(rgb[k]/alpha).round().clamp(0.,255.)as u8;}}
        let dst=((y+top)*u+x+left)*4;output[dst..dst+4].copy_from_slice(&corrected[at..at+4]);
    }}
    if output==raw{return Ok(None)}
    let (after,next)=measure(construction,knowledge,&corrected,w,h,b)?;
    let mut verified=Vec::new();let mut improved=false;let quantum=1./w.min(h)as f64;
    let geometry=plan.relations.iter().filter(|r|matches!(r.kind.as_str(),"left"|"above"|"separate-x"|"separate-y"|"larger"|"larger-aperture"|"touch"|"inside-bounds"|"align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y"))
        .map(|r|format!("relation/theme/{}",key(&r.id))).collect::<Vec<_>>();
    // Actual source reobservation, not the predicted coordinates, decides
    // whether the source hypothesis is useful. All prior geometry/coverage
    // observations must remain nonregressive, including other subjects.
    for (id,&old) in errors{
        let relevant=id.starts_with("shape/theme/")||id.starts_with("relation/theme/region-coverage/")||geometry.iter().any(|g|id==g||id==&format!("{g}/unresolved"));
        if !relevant{continue}
        let Some(&new)=next.get(id)else{return Ok(None)};
        if new>old+1e-12{return Ok(None)}improved|=old-new>quantum;
        verified.push(json!({"key":id,"before":old,"after":new}));
    }
    if !improved{return Ok(None)}
    let mut witnesses=Vec::new();
    for ((&i,a),&scale) in indices.iter().zip(anchors).zip(scales){
        let row=&after["regions"][i];if row["state"]!="observed"||row["id"]!=plan.regions[i].id{return Ok(None)}
        let Some(actual)=bounds(&row["bounds"])else{return Ok(None)};
        // Actual reobserved extents must agree with the proposed isotropic
        // similarity, within one source projection cell. No shape-changing
        // correction is justified from this appearance witness.
        for axis in 0..2{let before_extent=a.actual[axis+2]-a.actual[axis];let after_extent=actual[axis+2]-actual[axis];
            if (before_extent*scale-after_extent).abs()>quantum+1e-12{return Ok(None)}
        }
        witnesses.push(json!({"id":plan.regions[i].id,"actual":a.actual,"authored":plan.regions[i].bounds,"observedAfter":actual,
            "translation":[centre(a.target)[0]-centre(a.actual)[0],centre(a.target)[1]-centre(a.actual)[1]],"isotropicScale":scale,"observedPixels":row["pixels"]}));
    }
    Ok(Some((output,json!({"schema":AXIS_LAYOUT,"source":plan.authority,"anchors":witnesses,
        "horizontalKnots":horizontal.knots,"verticalKnots":vertical.knots,"actualGeometry":verified,
        "nonfolding":true,"rigidObservedApertures":scales.iter().all(|v|*v==1.),"isotropicObservedApertures":true,"rawSourcePixelsPasted":false,"artisticAcceptance":"unreviewed"}))))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn independent_axis_placement_keeps_every_observed_extent_and_rejects_incompatible_interleaving(){
        let a=Aperture{actual:[0.1,0.1,0.2,0.2],target:[0.2,0.1,0.3,0.2]};
        let z=Aperture{actual:[0.5,0.5,0.6,0.6],target:[0.4,0.5,0.5,0.6]};
        let m=Map::solve(&[a,z],0).unwrap();assert!((m.inverse(0.25).unwrap()-0.15).abs()<1e-12);assert!((m.inverse(0.45).unwrap()-0.55).abs()<1e-12);
        let incompatible=Aperture{actual:[0.15,0.3,0.25,0.4],target:[0.12,0.3,0.22,0.4]};
        assert!(Map::solve(&[a,incompatible],0).is_none());
        assert!(Map::solve_scaled(&[a,incompatible],0,&[2.,0.5]).is_none());
        let m=Map::solve_scaled(&[a,z],0,&[0.5,1.5]).unwrap();
        assert!((m.inverse(0.225).unwrap()-0.1).abs()<1e-12);

    }
}
