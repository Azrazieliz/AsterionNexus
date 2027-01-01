//! Learn an independent Art Style's edge-transition profile from actual
//! reference pixels. It is not a semantic line label or an anatomy detector.
//! Measurements are taken normal to the local contour, not along screen axes.
//! Each work contributes one distribution; the reserved comparison work
//! decides which observed profiles generalize. Unobserved bins do not invent
//! an edge, contour, or stroke.
use crate::{operative::Budget,visual_transfer::Rgb,Result};
use serde_json::{json,Value};

const BINS:usize=8;
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct ContourGrammar{
    bins:[Option<Band>;BINS],
}
#[derive(Clone,Copy,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Band{spread:f64,dispersion:f64,works:usize}

impl ContourGrammar{
    pub(super) fn check(&self)->bool{
        self.bins.iter().flatten().all(|b|(0.0..=1.0).contains(&b.spread)
            &&(0.0..=1.0).contains(&b.dispersion)&&b.works>=2)
    }
}
fn light(v:Rgb)->f64{v[0]*0.2126+v[1]*0.7152+v[2]*0.0722}
fn sample(image:&[Rgb],w:usize,h:usize,x:f64,y:f64)->Rgb{
    let x=x.clamp(0.,(w-1)as f64);let y=y.clamp(0.,(h-1)as f64);
    let (a,b)=(x.floor()as usize,y.floor()as usize);
    let (u,v)=(x-a as f64,y-b as f64);
    let p=[image[b*w+a],image[b*w+(a+1).min(w-1)],image[(b+1).min(h-1)*w+a],image[(b+1).min(h-1)*w+(a+1).min(w-1)]];
    std::array::from_fn(|c|(1.-v)*((1.-u)*p[0][c]+u*p[1][c])+v*((1.-u)*p[2][c]+u*p[3][c]))
}
struct Edge{bin:usize,spread:f64,center:Rgb,neighbours:Rgb,peak:bool}
fn edge(image:&[Rgb],w:usize,h:usize,i:usize)->Option<Edge>{
    let x=(i%w)as f64;let y=(i/w)as f64;
    let d=(w.min(h)as f64/64.).max(1.);
    if x<2.*d||y<2.*d||x+2.*d>=(w-1)as f64||y+2.*d>=(h-1)as f64{return None}
    let dx=light(sample(image,w,h,x+d,y))-light(sample(image,w,h,x-d,y));
    let dy=light(sample(image,w,h,x,y+d))-light(sample(image,w,h,x,y-d));
    let norm=dx.hypot(dy);
    if norm<4./255.{return None}
    let (nx,ny)=(dx/norm,dy/norm);
    let at=|q:f64|sample(image,w,h,x+q*d*nx,y+q*d*ny);
    let values=[at(-1.5),at(-0.5),at(0.5),at(1.5)];
    let diff=[light(values[1])-light(values[0]),light(values[2])-light(values[1]),light(values[3])-light(values[2])];
    // An oscillation or differently directed neighbouring edge has no
    // supported single-contour transition. Do not smooth that texture.
    if diff[1]<=2./255.||diff[0]< -2./255.||diff[2]< -2./255.{return None}
    let mass=diff.iter().map(|x|x.max(0.)).sum::<f64>();
    if mass<6./255.{return None}
    let spread=(diff[0].max(0.)+diff[2].max(0.))/mass;
    let direction=if dx.abs()>2.*dy.abs(){0}else if dy.abs()>2.*dx.abs(){1}else if dx*dy>0.{2}else{3};
    let (a,z)=(at(-1.),at(1.));
    Some(Edge{bin:direction+4*usize::from(mass>=0.25),spread,center:image[i],
        neighbours:std::array::from_fn(|c|(a[c]+z[c])*0.5),peak:diff[1]+1./255.>=diff[0].max(diff[2])})
}
fn median(values:&mut [f64])->f64{
    values.sort_by(f64::total_cmp);let n=values.len();(values[n/2]+values[(n-1)/2])*0.5
}
fn distribution(image:&[Rgb],side:usize,b:&mut Budget<'_>)->Result<[Option<f64>;BINS]>{
    b.charge(image.len()as u64*1800,0)?;
    let mut groups:[Vec<f64>;BINS]=std::array::from_fn(|_|Vec::new());
    for i in 0..image.len(){if i%1024==0{b.check()?}
        if let Some(e)=edge(image,side,side,i){if e.peak{groups[e.bin].push(e.spread);}}
    }
    Ok(groups.map(|mut v|if v.len()>=4{Some(median(&mut v))}else{None}))
}
pub(super) fn fit(images:&[Vec<Rgb>],side:usize,b:&mut Budget<'_>)->Result<(Option<ContourGrammar>,Value)>{
    let (check,teaching)=images.split_last().ok_or("E_INCOMPLETE: contour comparison")?;
    let extent=side.checked_mul(side).ok_or("E_LIMIT: contour extent")?;
    if side<8||images.iter().any(|r|r.len()!=extent){return Err("E_SHAPE: contour study grid".into())}
    let samples=teaching.iter().map(|v|distribution(v,side,b)).collect::<Result<Vec<_>>>()?;
    let independent=distribution(check,side,b)?;
    let mut bins=[None;BINS];let mut report=Vec::new();
    for i in 0..BINS{
        let mut values=samples.iter().filter_map(|row|row[i]).collect::<Vec<_>>();
        let works=values.len();
        if works<2{report.push(json!({"bin":i,"works":works,"state":"unobserved"}));continue}
        let center=median(&mut values);
        for x in &mut values{*x=(*x-center).abs();}
        let dispersion=median(&mut values);
        let observed=independent[i];
        let supported=observed.is_some_and(|v|(v-center).abs()<=3.*dispersion.max(1./32.));
        if supported{bins[i]=Some(Band{spread:center,dispersion,works});}
        report.push(json!({"bin":i,"works":works,"spread":center,"dispersion":dispersion,"independentSpread":observed,
            "state":if supported{"supported"}else if observed.is_some(){"contradicted"}else{"unobserved-comparison"}}));
    }
    let law=ContourGrammar{bins};
    Ok((law.bins.iter().any(Option::is_some).then_some(law),json!({"groups":report,"unit":"relative normal-gradient spread",
        "scope":"observed luminance contours; independent artistic quality unqualified"})))
}
/// Unknown new coverage doesn't refute a previously acquired contour. Keep
/// its prior signed fit only on actually unobserved bins; a measured
/// contradiction must remain visible and may not reactivate the old law.
pub(super) fn reconcile(next:&mut Option<ContourGrammar>,prior:&Option<ContourGrammar>,report:&mut Value){
    let Some(prior)=prior else{return};
    let mut result=next.clone().unwrap_or(ContourGrammar{bins:[None;BINS]});
    for i in 0..BINS{
        if result.bins[i].is_none() && prior.bins[i].is_some() &&
            matches!(report["groups"][i]["state"].as_str(),Some("unobserved"|"unobserved-comparison")){
            result.bins[i]=prior.bins[i];
            report["groups"][i]["previousFitRetained"]=json!(true);
        }
    }
    *next=result.bins.iter().any(Option::is_some).then_some(result);
}
pub(super) fn render(grammar:&ContourGrammar,source:&[Rgb],target:&mut[Rgb],w:usize,h:usize,gain:f64,b:&mut Budget<'_>)->Result<()>{
    render_visible(grammar,source,target,w,h,None,gain,b)
}
pub(super) fn render_visible(grammar:&ContourGrammar,source:&[Rgb],target:&mut[Rgb],w:usize,h:usize,visible:Option<&[bool]>,gain:f64,b:&mut Budget<'_>)->Result<()>{
    if gain==0.{return Ok(())}
    b.charge(source.len()as u64*1800,0)?;
    for (i,pixel) in target.iter_mut().enumerate(){
        if i%1024==0{b.check()?}
        let observed=if let Some(mask)=visible{
            let (x,y)=((i%w)as f64,(i/w)as f64);let d=(w.min(h)as f64/64.).max(1.);
            if x<2.*d||y<2.*d||x+2.*d>=(w-1)as f64||y+2.*d>=(h-1)as f64{None}
            else{native_edge(|x,y|visible_bilinear(x,y,|a,z|{
                if a>=w||z>=h||!mask[z*w+a]{None}else{Some(source[z*w+a])}
            }),x,y,d)}
        }else{edge(source,w,h,i)};
        if let Some(e)=observed{
            if let Some(band)=grammar.bins[e.bin]{
                // Use the fitted relative spread as a directional
                // sharpening/smoothing residual of the actual contour.
                // No flat area or unobserved contour class is modified.
                let confidence=1./(1.+8.*band.dispersion);
                let amount=(2.*(e.spread-band.spread)).clamp(-0.65,0.65)*confidence*gain;
                for c in 0..3{pixel[c]=(pixel[c]+amount*(e.center[c]-e.neighbours[c])).clamp(0.,1.);}
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;
    fn stripe(soft:bool)->Vec<Rgb>{
        (0..64*64).map(|i|{
            let x=(i%64)as f64;
            let v=if soft{let t=((x-29.)/5.).clamp(0.,1.);t*t*(3.-2.*t)}else{if x>=32.{1.}else{0.}};
            [v;3]
        }).collect()
    }
    #[test]
    fn unobserved_revision_keeps_prior_fit_but_contradiction_does_not(){
        let mut bins=[None;BINS];
        bins[0]=Some(Band{spread:0.2,dispersion:0.03,works:3});
        bins[1]=bins[0];
        let prior=Some(ContourGrammar{bins});
        let mut next=None;
        let mut report=json!({"groups":[{"state":"unobserved"},{"state":"contradicted"}]});
        reconcile(&mut next,&prior,&mut report);
        let next=next.unwrap();
        assert!(next.bins[0].is_some());
        assert!(next.bins[1].is_none());
        assert_eq!(report["groups"][0]["previousFitRetained"],true);
    }
    #[test]
    fn learns_reference_contour_and_preserves_a_flat_area()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let crisp=stripe(false);let soft=stripe(true);
        let (law,report)=fit(&[crisp.clone(),crisp.clone(),crisp.clone()],64,&mut b)?;
        let law=law.ok_or("fixture contour unavailable")?;assert!(law.check());
        assert!(report["groups"].as_array().unwrap().iter().any(|r|r["state"]=="supported"));
        let mut target=soft.clone();
        render(&law,&soft,&mut target,64,64,1.,&mut b)?;
        assert_ne!(target,soft,"the independently fitted contour law must affect an actual transition");
        let before=distribution(&soft,64,&mut b)?;
        let after=distribution(&target,64,&mut b)?;
        assert!((0..BINS).any(|i|match(law.bins[i],before[i],after[i]){
            (Some(law),Some(a),Some(z))=>(z-law.spread).abs()<(a-law.spread).abs(),_=>false,
        }),"the measured transition approaches the learned profile");
        // A flat frame has no contour to manufacture.
        let flat=vec![[0.4;3];64*64];let mut untouched=flat.clone();
        render(&law,&flat,&mut untouched,64,64,1.,&mut b)?;assert_eq!(flat,untouched);
        assert!(target.iter().flatten().all(|x|(0.0..=1.0).contains(x)));
        let (_,disagreement)=fit(&[crisp.clone(),crisp,soft],64,&mut b)?;
        assert!(disagreement["groups"].as_array().unwrap().iter().any(|r|r["state"]=="contradicted"||r["state"]=="unobserved-comparison"));
        Ok(())
    }
}

// Full-original contour distributions are distinct from legacy 64-cell
// overview grammar. Each radius is in actual source pixels, and one core
// owns each sample regardless of the original window partition.
const NATIVE_SCHEMA:&str="asterion.native-contour-histogram/1";
const QUANTA:usize=32;
const RADII:[usize;2]=[1,2];
type Histogram=[[[u64;QUANTA];BINS];2];
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct NativeContour{bins:[[Option<Band>;BINS];2]}
impl NativeContour{
    pub(crate) fn check(&self)->bool{
        self.bins.iter().flatten().flatten().all(|b|(0.0..=1.0).contains(&b.spread)&&(0.0..=1.0).contains(&b.dispersion)&&b.works>=2)
    }
}
fn native_edge(sample:impl Fn(f64,f64)->Option<Rgb>,x:f64,y:f64,d:f64)->Option<Edge>{
    let dx=light(sample(x+d,y)?)-light(sample(x-d,y)?);
    let dy=light(sample(x,y+d)?)-light(sample(x,y-d)?);
    let norm=dx.hypot(dy);if norm<4./255.{return None}
    let(nx,ny)=(dx/norm,dy/norm);let at=|q:f64|sample(x+q*d*nx,y+q*d*ny);
    let values=[at(-1.5)?,at(-0.5)?,at(0.5)?,at(1.5)?];
    let diff=[light(values[1])-light(values[0]),light(values[2])-light(values[1]),light(values[3])-light(values[2])];
    if diff[1]<=2./255.||diff[0]< -2./255.||diff[2]< -2./255.{return None}
    let mass=diff.iter().map(|x|x.max(0.)).sum::<f64>();if mass<6./255.{return None}
    let direction=if dx.abs()>2.*dy.abs(){0}else if dy.abs()>2.*dx.abs(){1}else if dx*dy>0.{2}else{3};
    let (a,z)=(at(-1.)?,at(1.)?);
    Some(Edge{bin:direction+4*usize::from(mass>=0.25),spread:(diff[0].max(0.)+diff[2].max(0.))/mass,
        center:sample(x,y)?,neighbours:std::array::from_fn(|c|(a[c]+z[c])*0.5),peak:diff[1]+1./255.>=diff[0].max(diff[2])})
}
fn visible_bilinear(x:f64,y:f64,pixel:impl Fn(usize,usize)->Option<Rgb>)->Option<Rgb>{
    if !x.is_finite()||!y.is_finite()||x<0.||y<0.{return None}
    let(a,z)=(x.floor()as usize,y.floor()as usize);let(u,v)=(x-a as f64,y-z as f64);
    let mut result=[0.;3];
    for(xx,wx)in[(a,1.-u),(a+1,u)]{for(yy,wy)in[(z,1.-v),(z+1,v)]{
        let mass=wx*wy;if mass==0.{continue}
        let color=pixel(xx,yy)?;for c in 0..3{result[c]+=mass*color[c];}
    }}
    Some(result)
}
pub(crate) fn original_window(pixels:&[[f64;5]],stride:usize,origin:[usize;2],core:[usize;4],extent:[usize;2],b:&mut Budget<'_>)->Result<Option<Value>>{
    let[x,y,w,h]=core;let[width,height]=extent;
    let work=(w as u64).saturating_mul(h as u64).saturating_mul(3600);
    if work>b.limits.work.saturating_sub(b.work){return Ok(None)}
    let mut histogram:Histogram=[[[0;QUANTA];BINS];2];
    let sample=|x:f64,y:f64|visible_bilinear(x,y,|a,z|{
        if a>=width||z>=height||a<origin[0]||z<origin[1]||a-origin[0]>=stride{return None}
        let p=pixels.get((z-origin[1])*stride+a-origin[0])?;
        (p[4]>=0.99).then_some([p[0],p[1],p[2]])
    });
    for j in y..y+h{b.charge(w as u64*3600,0)?;for i in x..x+w{
        for(k,radius)in RADII.into_iter().enumerate(){
            if i<2*radius||j<2*radius||i+2*radius>=width||j+2*radius>=height{continue}
            if let Some(e)=native_edge(sample,i as f64,j as f64,radius as f64){
                if e.peak{let k0=(e.spread*QUANTA as f64).floor().clamp(0.,(QUANTA-1)as f64)as usize;histogram[k][e.bin][k0]+=1;}
            }
        }
    }}
    Ok(Some(json!({"schema":NATIVE_SCHEMA,"radiiPixels":RADII,"counts":histogram})))
}
fn original_distribution(row:&Value,b:&mut Budget<'_>)->Result<Option<[[Option<f64>;BINS];2]>>{
    let Some(value)=row.get("nativeContourHistogram")else{return Ok(None)};
    if value["schema"]!=NATIVE_SCHEMA||value["radiiPixels"]!=json!(RADII){return Err("E_TYPE: actual original contour histogram".into())}
    let counts:Histogram=serde_json::from_value(value["counts"].clone())?;
    let extent=row["width"].as_u64().zip(row["height"].as_u64()).and_then(|(w,h)|w.checked_mul(h)).ok_or("E_SHAPE: contour original extent")?;
    b.charge(4096,0)?;
    let mut result=[[None;BINS];2];
    for (s,groups) in counts.iter().enumerate(){
        let mass=groups.iter().flatten().try_fold(0u64,|sum,&v|sum.checked_add(v)).ok_or("E_LIMIT: contour histogram count")?;
        if mass>extent{return Err("E_INTEGRITY: contour histogram exceeds original coverage".into())}
        for(bin,counts)in groups.iter().enumerate(){
            let mass=counts.iter().sum::<u64>();if mass<4{continue}
            let quantile=|rank:u64|{let mut at=0u64;for(i,&n)in counts.iter().enumerate(){at+=n;if rank<at{return (i as f64+0.5)/QUANTA as f64}}1.};
            result[s][bin]=Some(0.5*(quantile((mass-1)/2)+quantile(mass/2)));
        }
    }
    Ok(Some(result))
}
pub(crate) fn fit_original(rows:&[Value],indices:&[usize],old:Option<NativeContour>,b:&mut Budget<'_>)->Result<(Option<NativeContour>,Value)>{
    if old.as_ref().is_some_and(|v|!v.check()){return Err("E_INTEGRITY: retained original contour grammar".into())}
    let mut observed=Vec::new();
    for &i in indices{observed.push(original_distribution(rows.get(i).ok_or("E_SCOPE: original contour index")?,b)?);}
    let Some((held,fit))=observed.split_last()else{return Ok((old,Value::Null))};
    let mut result=old.unwrap_or(NativeContour{bins:[[None;BINS];2]});let mut report=Vec::new();
    for radius in 0..2{for bin in 0..BINS{
        let mut values=fit.iter().filter_map(|v|v.as_ref().and_then(|row|row[radius][bin])).collect::<Vec<_>>();
        let works=values.len();let reference=held.as_ref().and_then(|row|row[radius][bin]);
        let state=if works<2||reference.is_none(){"unobserved-prior-preserved"}else{
            let spread=median(&mut values);for v in &mut values{*v=(*v-spread).abs();}
            let dispersion=median(&mut values);let actual=reference.unwrap();
            if (actual-spread).abs()<=3.*dispersion.max(1./QUANTA as f64){
                // An independently observed incumbent remains if the new
                // distribution predicts its held source less accurately.
                if result.bins[radius][bin].is_none_or(|prior|(prior.spread-actual).abs()>=(spread-actual).abs()){
                    result.bins[radius][bin]=Some(Band{spread,dispersion,works});"held-supported"
                }else{"prior-better-held"}
            }else{
                if result.bins[radius][bin].is_some_and(|prior|(prior.spread-actual).abs()>3.*prior.dispersion.max(1./QUANTA as f64)){
                    result.bins[radius][bin]=None;
                }"measured-contradiction"
            }
        };
        report.push(json!({"radiusPixels":RADII[radius],"bin":bin,"fitOriginals":works,"state":state,"heldSpread":reference}));
    }}
    Ok((result.bins.iter().flatten().any(Option::is_some).then_some(result),json!({"groups":report,"sourcePixelRadii":RADII,"sourcePixelsReplayed":false})))
}
pub(super) const ORIGINAL_RENDER_WORK:u64=12600;
fn rendered_distribution(source:&[Rgb],w:usize,h:usize,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<[[Option<f64>;BINS];2]>{
    b.charge(source.len()as u64*3600,0)?;
    let mut counts:Histogram=[[[0;QUANTA];BINS];2];
    let sample=|x,y|visible_bilinear(x,y,|a,z|{
        if a>=w||z>=h{return None}let i=z*w+a;
        if visible.is_some_and(|mask|!mask[i]){return None}Some(source[i])
    });
    for i in 0..source.len(){
        if i%1024==0{b.check()?}
        if visible.is_some_and(|mask|!mask[i]){continue}
        let(x,y)=(i%w,i/w);
        for(k,radius)in RADII.into_iter().enumerate(){
            if x<2*radius||y<2*radius||x+2*radius>=w||y+2*radius>=h{continue}
            if let Some(e)=native_edge(sample,x as f64,y as f64,radius as f64){
                if e.peak{counts[k][e.bin][(e.spread*QUANTA as f64).floor().clamp(0.,(QUANTA-1)as f64)as usize]+=1;}
            }
        }
    }
    Ok(counts.map(|groups|groups.map(|values|{
        let n=values.iter().sum::<u64>();if n<4{return None}
        let quantile=|rank:u64|{let mut at=0;for(i,&count)in values.iter().enumerate(){at+=count;if rank<at{return (i as f64+0.5)/QUANTA as f64}}1.};
        Some(0.5*(quantile((n-1)/2)+quantile(n/2)))
    })))
}
pub(super) fn render_original(grammar:&NativeContour,legacy:Option<&ContourGrammar>,source:&[Rgb],target:&mut[Rgb],w:usize,h:usize,
    visible:Option<&[bool]>,gain:f64,b:&mut Budget<'_>)->Result<()>{
    if gain==0.{return Ok(())}
    let work=(source.len()as u64).saturating_mul(ORIGINAL_RENDER_WORK);
    let memory=(source.len()as u64).saturating_mul(24);
    if work>b.limits.work.saturating_sub(b.work)||memory>b.limits.memory_bytes/4{
        return if let Some(old)=legacy{render_visible(old,source,target,w,h,visible,gain,b)}else{Ok(())}
    }
    let before=rendered_distribution(target,w,h,visible,b)?;
    let mut candidate=target.to_vec();
    render_proposal(grammar,legacy,source,&mut candidate,w,h,visible,gain,b)?;
    let after=rendered_distribution(&candidate,w,h,visible,b)?;
    let mut better=false;let mut safe=true;let(mut total_before,mut total_after)=(0.,0.);
    for s in 0..2{for j in 0..BINS{
        let (Some(target),Some(old))=(grammar.bins[s][j],before[s][j])else{continue};
        let Some(next)=after[s][j]else{safe=false;continue};
        let a=(old-target.spread).abs();let z=(next-target.spread).abs();
        // Quantized source statistics are not proof of sub-bin improvement.
        safe&=z<=a+1./QUANTA as f64;
        total_before+=a;total_after+=z;better|=z+1e-12<a;
    }}
    if safe&&better&&total_after+1e-12<total_before{target.copy_from_slice(&candidate);Ok(())}
    else if let Some(old)=legacy{render_visible(old,source,target,w,h,visible,gain,b)}else{Ok(())}
}
fn render_proposal(grammar:&NativeContour,legacy:Option<&ContourGrammar>,source:&[Rgb],target:&mut[Rgb],w:usize,h:usize,
    visible:Option<&[bool]>,gain:f64,b:&mut Budget<'_>)->Result<()>{
    if gain==0.{return Ok(())}
    b.charge(source.len()as u64*5400,0)?;
    let sample=|x,y|visible_bilinear(x,y,|a,z|{
        if a>=w||z>=h{return None}let i=z*w+a;
        if visible.is_some_and(|mask|!mask[i]){return None}Some(source[i])
    });
    for (i,pixel) in target.iter_mut().enumerate(){
        if i%1024==0{b.check()?}
        if visible.is_some_and(|mask|!mask[i]){continue}
        let(x,y)=(i%w,i/w);let mut delta=[0.;3];let mut mass=0.;
        for(k,radius)in RADII.into_iter().enumerate(){
            if x<2*radius||y<2*radius||x+2*radius>=w||y+2*radius>=h{continue}
            let Some(e)=native_edge(sample,x as f64,y as f64,radius as f64)else{continue};
            let Some(band)=grammar.bins[k][e.bin]else{continue};
            let confidence=1./(1.+8.*band.dispersion);
            let amount=(2.*(e.spread-band.spread)).clamp(-0.65,0.65)*confidence*gain;
            for c in 0..3{delta[c]+=amount*(e.center[c]-e.neighbours[c]);}mass+=1.;
        }
        if mass==0.{
            // The old overview grammar stays usable when original detail
            // is unsupported, with the same actual visibility requirement.
            let d=(w.min(h)as f64/64.).max(1.);
            if let Some(e)=native_edge(sample,x as f64,y as f64,d){
                if let Some(band)=legacy.and_then(|v|v.bins[e.bin]){
                    let amount=(2.*(e.spread-band.spread)).clamp(-0.65,0.65)*gain/(1.+8.*band.dispersion);
                    for c in 0..3{delta[c]+=amount*(e.center[c]-e.neighbours[c]);}mass=1.;
                }
            }
        }
        if mass>0.{for c in 0..3{pixel[c]=(pixel[c]+delta[c]/mass).clamp(0.,1.);}}
    }
    Ok(())
}

#[cfg(test)]
mod native_tests{
    use super::*;use crate::operative::Limits;use std::sync::atomic::AtomicBool;
    fn original(w:usize,h:usize,shift:usize,soft:bool)->Vec<[f64;5]>{
        (0..w*h).map(|i|{
            let x=((i%w+shift)%16)as f64;
            let v=if soft{let t=if x<8.{((x-2.)/4.).clamp(0.,1.)}else{((14.-x)/4.).clamp(0.,1.)};t*t*(3.-2.*t)}
                else{if (4.0..12.0).contains(&x){1.}else{0.}};
            [v,v,v,v,1.]
        }).collect()
    }
    fn row(pixels:&[[f64;5]],w:usize,h:usize,b:&mut Budget<'_>)->Value{
        json!({"width":w,"height":h,"nativeContourHistogram":original_window(pixels,w,[0,0],[0,0,w,h],[w,h],b).unwrap().unwrap()})
    }
    #[test]fn actual_native_contour_distribution_is_invariant_to_original_window_partition(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits{work:200_000_000,..Default::default()},&c);
        let(w,h)=(63,47);let original=original(w,h,3,false);
        let full:Histogram=serde_json::from_value(row(&original,w,h,&mut b)["nativeContourHistogram"]["counts"].clone()).unwrap();
        let mut combined:Histogram=[[[0;QUANTA];BINS];2];
        for y in (0..h).step_by(13){for x in (0..w).step_by(17){
            let(cw,ch)=(17.min(w-x),13.min(h-y));let left=x.saturating_sub(4);let top=y.saturating_sub(4);
            let right=(x+cw+4).min(w);let bottom=(y+ch+4).min(h);
            let mut tile=Vec::new();for j in top..bottom{tile.extend_from_slice(&original[j*w+left..j*w+right]);}
            let measured=original_window(&tile,right-left,[left,top],[x,y,cw,ch],[w,h],&mut b).unwrap().unwrap();
            let part:Histogram=serde_json::from_value(measured["counts"].clone()).unwrap();
            for s in 0..2{for i in 0..BINS{for k in 0..QUANTA{combined[s][i][k]+=part[s][i][k];}}}
        }}
        assert_eq!(combined,full);assert!(full.iter().flatten().flatten().any(|&n|n>0));
    }
    #[test]fn independent_original_contour_grammar_controls_new_detail_without_using_hidden_rgb(){
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits{work:200_000_000,..Default::default()},&c);
        let(w,h)=(64,48);
        let rows=[1,3,5].map(|shift|row(&original(w,h,shift,false),w,h,&mut b));
        let (model,_)=fit_original(&rows,&[0,1,2],None,&mut b).unwrap();
        let model=model.expect("held original contour support");
        let novel=original(w,h,7,true);let source=novel.iter().map(|p|[p[0],p[1],p[2]]).collect::<Vec<_>>();
        let mut rendered=source.clone();
        render_original(&model,None,&source,&mut rendered,w,h,None,1.,&mut b).unwrap();
        assert_ne!(rendered,source);
        let before=original_distribution(&row(&novel,w,h,&mut b),&mut b).unwrap().unwrap();
        let wet=rendered.iter().map(|p|[p[0],p[1],p[2],light(*p),1.]).collect::<Vec<_>>();
        let after=original_distribution(&row(&wet,w,h,&mut b),&mut b).unwrap().unwrap();
        let error=|sample:[[Option<f64>;BINS];2]|(0..2).flat_map(|s|(0..BINS).map(move|j|(s,j))).filter_map(|(s,j)|Some((sample[s][j]?-model.bins[s][j]?.spread).abs())).sum::<f64>();
        assert!(error(after)<error(before),"{} -> {}",error(before),error(after));
        let ramp=(0..w*h).map(|i|{let x=((i%w+7)%16)as f64;let t=if x<8.{((x-2.)/4.).clamp(0.,1.)}else{((14.-x)/4.).clamp(0.,1.)};[t;3]}).collect::<Vec<_>>();
        let mut withheld=ramp.clone();render_original(&model,None,&ramp,&mut withheld,w,h,None,1.,&mut b).unwrap();
        assert_eq!(withheld,ramp,"a measurable worse contour candidate must not alter the incumbent");

        let visible=(0..w*h).map(|i|i%w>=5&&i%w+5<w).collect::<Vec<_>>();
        let masked=|hidden:f64|source.iter().enumerate().map(|(i,p)|if visible[i]{*p}else{[hidden,0.,1.-hidden]}).collect::<Vec<_>>();
        let a=masked(0.);let z=masked(1.);let mut x=a.clone();let mut y=z.clone();
        // Each masked observation is a distinct invocation of the same
        // learned law. Give both the identical actual work grant and verify
        // that neither comparison silently deferred for lack of budget.
        let mut bx=Budget::new(Limits{work:200_000_000,..Default::default()},&c);
        let mut by=Budget::new(Limits{work:200_000_000,..Default::default()},&c);
        render_original(&model,None,&a,&mut x,w,h,Some(&visible),1.,&mut bx).unwrap();
        render_original(&model,None,&z,&mut y,w,h,Some(&visible),1.,&mut by).unwrap();
        assert_eq!(bx.work,source.len() as u64*ORIGINAL_RENDER_WORK);
        assert_eq!(by.work,bx.work);
        assert!(visible.iter().enumerate().all(|(i,v)|if *v{x[i]==y[i]}else{x[i]==a[i]&&y[i]==z[i]}));
    }
}
