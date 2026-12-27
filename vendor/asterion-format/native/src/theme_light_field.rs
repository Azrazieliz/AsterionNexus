//! Source-grounded artistic illumination relationships in one actual
//! generated parent projection. Not a physical light or material estimator:
//! a K03 authored display ratio remains distinct from spectral transport.
use super::*;
pub(crate) const LIGHT_FIELD:&str="asterion.artwork-theme-relative-light-field/1";
#[derive(Clone,Copy,Default)]struct Light {mass:f64,sum:f64}
impl Light{fn mean(self)->Option<f64>{(self.mass>0.&&self.sum>0.).then(||self.sum/self.mass)}}
fn contains(r:[f64;4],x:f64,y:f64)->bool{x>=r[0]&&x<r[2]&&y>=r[1]&&y<r[3]}
fn smooth_weight(r:[f64;4],x:f64,y:f64)->f64{
    if !contains(r,x,y){return 0.}
    let t=(2.*((x-r[0]).min(r[2]-x)/(r[2]-r[0])).min((y-r[1]).min(r[3]-y)/(r[3]-r[1]))).clamp(0.,1.);
    t*t*(3.-2.*t)
}
fn measurements(plan:&Projection,raw:&[u8],u:usize,fit:[usize;4],active:&BTreeSet<usize>,b:&mut Budget<'_>)->Result<Vec<Light>>{
    let[left,top,fw,fh]=fit;let mut stats=vec![Light::default();plan.regions.len()];
    // Exactly the same authored image-plane support and visible display
    // luminance convention as ordinary Theme raster review.
    for &i in active{
        let [a,z,c,d]=plan.regions[i].bounds;
        let(x0,y0,x1,y1)=((a*fw as f64).floor()as usize,(z*fh as f64).floor()as usize,(c*fw as f64).ceil()as usize,(d*fh as f64).ceil()as usize);
        for y in y0..y1.min(fh){b.charge((x1-x0)as u64*24,0)?;for x in x0..x1.min(fw){
            let at=((top+y)*u+left+x)*4;if raw[at+3]<128{continue}
            let light=(0.2126*raw[at]as f64+0.7152*raw[at+1]as f64+0.0722*raw[at+2]as f64)/255.;
            stats[i].mass+=1.;stats[i].sum+=light;
        }}
    }
    Ok(stats)
}
fn violation(ratio:f64,range:[f64;2])->f64{
    if ratio<range[0]{libm::log(range[0]/ratio)}else if ratio>range[1]{libm::log(ratio/range[1])}else{0.}
}
/// Difference constraints are solved simultaneously as a shortest-path
/// feasibility problem with an implicit zero-cost super-source. The only
/// iteration bound is the graph's mathematical vertex count. A negative
/// cycle means the authored light demands conflict; no partial edit.
fn shifts(n:usize,edges:&[(usize,usize,f64)],stats:&[Light],b:&mut Budget<'_>)->Result<Option<Vec<f64>>>{
    let mut shifts=vec![0f64;n];let mut stable=false;
    for _ in 0..n{
        let mut changed=false;
        for &(a,z,d) in edges{b.charge(8,0)?;let next=shifts[a]+d;
            if !next.is_finite(){return Ok(None)}
            if next<shifts[z]-1e-12{shifts[z]=next;changed=true;}
        }
        if !changed{stable=true;break}
    }
    if !stable||edges.iter().any(|&(a,z,d)|shifts[z]-shifts[a]>d+1e-10){return Ok(None)}
    // Preserve the actual visible-support-weighted log exposure centre for each
    // connected authored relationship component. Unrelated scene regions
    // cannot vote on each other's lighting or receive a hidden global lift.
    let mut connected=vec![Vec::<usize>::new();n];
    for &(a,z,_) in edges{connected[a].push(z);connected[z].push(a);}
    let mut seen=vec![false;n];
    for i in 0..n{
        if seen[i]||connected[i].is_empty(){continue}
        let mut group=vec![i];seen[i]=true;let mut at=0;
        while at<group.len(){let a=group[at];at+=1;for &z in &connected[a]{b.charge(1,0)?;if !seen[z]{seen[z]=true;group.push(z);}}}
        let mass=group.iter().map(|&i|stats[i].mass).sum::<f64>();
        if mass<=0.||!mass.is_finite(){return Ok(None)}
        let centre=group.iter().map(|&i|shifts[i]*stats[i].mass).sum::<f64>()/mass;
        if !centre.is_finite(){return Ok(None)}
        for i in group{shifts[i]-=centre;}
    }
    Ok(Some(shifts))
}
pub(crate) fn correction(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,v:usize,fit:[usize;4],b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    admit(construction,b)?;let Some(plan)=projection(construction,knowledge)else{return Ok(None)};
    let[left,top,fw,fh]=fit;
    if [u,v,fw,fh].contains(&0)||left.checked_add(fw).is_none_or(|x|x>u)||top.checked_add(fh).is_none_or(|y|y>v)||
        u.checked_mul(v).and_then(|n|n.checked_mul(4))!=Some(raw.len()){return Err("E_SHAPE: exact whole illumination support".into())}
    // Image-plane observations are explicitly authored illumination
    // apertures. No inferred object/material ownership from a swatch.
    let eligible=plan.relations.iter().filter(|r|r.kind=="light-ratio"&&r.strength>0.&&r.range[1]>0.&&plan.regions[r.from].plane&&plan.regions[r.to].plane).collect::<Vec<_>>();
    let active=eligible.iter().flat_map(|r|[r.from,r.to]).collect::<BTreeSet<_>>();
    if active.is_empty(){return Ok(None)}
    let before=measurements(&plan,raw,u,fit,&active,b)?;
    let eligible_count=eligible.len();let mut relations=Vec::new();let mut edges=Vec::new();let mut wanted=false;
    for r in eligible{
        b.charge(64,0)?;let Some(a)=before[r.from].mean()else{continue};let Some(z)=before[r.to].mean()else{continue};
        let ratio=a/z;if !ratio.is_finite()||ratio<=0.{continue}
        let high=libm::log(r.range[1]/ratio);if !high.is_finite(){continue}
        // The owner's strength softens only the violated boundary:
        // already satisfied relationships keep their actual authored interval.
        edges.push((r.to,r.from,if high<0.{high*r.strength}else{high}));
        if r.range[0]>0.{let low=libm::log(r.range[0]/ratio);if !low.is_finite(){return Ok(None)}
            edges.push((r.from,r.to,-if low>0.{low*r.strength}else{low}));}
        let error=violation(ratio,r.range);wanted|=error>0.;relations.push((r,ratio,error));
    }
    if !wanted{return Ok(None)}
    let unresolved=eligible_count-relations.len();
    let Some(shift)=shifts(plan.regions.len(),&edges,&before,b)?else{return Ok(None)};
    let mut output=raw.to_vec();let mut changed=0u64;
    for y in 0..fh{b.charge((fw as u64).checked_mul(active.len()as u64*32+24).ok_or("E_LIMIT: actual global exposure source")?,0)?;for x in 0..fw{
        let at=((top+y)*u+left+x)*4;if raw[at+3]==0{continue}
        let(px,py)=((x as f64+0.5)/fw as f64,(y as f64+0.5)/fh as f64);
        let(mut sum,mut mass)=(0.,0.);
        for &i in &active{let weight=smooth_weight(plan.regions[i].bounds,px,py);sum+=weight*shift[i];mass+=weight;}
        if mass==0.||sum==0.{continue}
        // A single display RGB scale preserves channel ratios (before
        // code quantization), and the actual gamut admits a common gain.
        // Quiet edges fade continuously into exactly unchanged exterior.
        let gain=libm::exp(sum/mass.max(1.));
        let maximum=raw[at..at+3].iter().copied().max().unwrap_or(0)as f64;
        if maximum==0.{continue}
        let gain=gain.min(255./maximum);if !gain.is_finite(){return Ok(None)}
        for k in 0..3{output[at+k]=(raw[at+k]as f64*gain).round().clamp(0.,255.)as u8;}
        if output[at..at+3]!=raw[at..at+3]{changed+=1;}
    }}
    if changed==0{return Ok(None)}
    let after=measurements(&plan,&output,u,fit,&active,b)?;
    let mut witnesses=Vec::new();let mut improved=false;
    for (r,original,error) in relations{
        let Some(a)=after[r.from].mean()else{return Ok(None)};let Some(z)=after[r.to].mean()else{return Ok(None)};
        let ratio=a/z;if !ratio.is_finite()||ratio<=0.{return Ok(None)}
        let next=violation(ratio,r.range);
        // Real quantized source output, not predicted log potentials,
        // decides whether this optional source hypothesis is admissible.
        if next>error+1e-12{return Ok(None)}improved|=next<error-1e-12;
        witnesses.push(json!({"id":r.id,"from":plan.regions[r.from].id,"to":plan.regions[r.to].id,"authoredRange":r.range,"strength":r.strength,
            "beforeRatio":original,"afterRatio":ratio,"beforeResidual":error,"afterResidual":next}));
    }
    if !improved{return Ok(None)}
    Ok(Some((output,json!({"schema":LIGHT_FIELD,"source":plan.authority,"relations":witnesses,"unresolvedImagePlaneRelations":unresolved,"changedProjectionPixels":changed,
        "simultaneousDifferenceConstraints":true,"actualDisplayRatiosObserved":true,"rawSourcePixelsPasted":false,
        "physicalRadianceEstablished":false,"artisticAcceptance":"unreviewed"}))))
}
