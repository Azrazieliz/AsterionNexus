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
    if gain==0.{return Ok(())}
    b.charge(source.len()as u64*1800,0)?;
    for (i,pixel) in target.iter_mut().enumerate(){
        if i%1024==0{b.check()?}
        if let Some(e)=edge(source,w,h,i){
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
