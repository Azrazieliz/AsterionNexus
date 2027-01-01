//! Conditional K04 material appearance enacted on an independently authored
//! K03 role aperture. Fit-only learned intervals were supported by a withheld
//! original; they are neither a copied palette nor universal obligations.
use super::*;
pub(crate) const STYLE_FIELD:&str="asterion.artwork-k04-regional-appearance/1";
const METRICS:[&str;4]=["relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen"];
#[derive(Clone)]struct Law{region:usize,role:Value,ranges:[Option<[f64;2]>;4],fit:Value,held:Value}
fn valid_digest(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||(b'a'..=b'f').contains(&x)))}
fn laws(construction:&Value,knowledge:&Value,plan:&Projection,b:&mut Budget<'_>)->Result<Vec<Law>>{
    let source=&construction["styleReferenceAppearanceEvidence"];let authority=&construction["styleReferenceAuthority"];
    let keys=["profile","namespace","revision","sha256","manifestChunk"];
    let Some(wire)=construction["styleReferenceWire"].as_str()else{return Ok(vec![])};
    if authority["profile"]!="K04"||keys.iter().any(|k|authority[k].is_null()||authority[k]!=source["authority"][k])||
        ["revision","sha256","manifestChunk","evidenceSha256"].iter().any(|k|!valid_digest(&authority[k]))||
        authority["evidenceSha256"]!=format!("{:x}",Sha256::digest(wire.as_bytes()))||serde_json::from_str::<Value>(wire).ok().as_ref()!=Some(source)||
        construction["styleAuthority"].is_object()&&keys.iter().any(|k|construction["styleAuthority"][k]!=authority[k])||
        knowledge.as_array().is_some_and(|rows|rows.iter().any(|row|row["profile"]=="K04"&&keys.iter().any(|k|row[k]!=authority[k])))||source["identityEstablished"]!=false||source["qualityAccepted"]!=false{return Ok(vec![])}
    let Some(fit)=source["fitOriginals"].as_array()else{return Ok(vec![])};let held=&source["withheldOriginal"];
    if !valid_digest(held)||fit.len()<2||fit.contains(held)||fit.iter().any(|v|!valid_digest(v)){return Ok(vec![])}
    let fit_set=fit.iter().filter_map(Value::as_str).collect::<BTreeSet<_>>();if fit_set.len()!=fit.len(){return Ok(vec![])}
    let rows=&construction["themeRasterSource"]["regions"];let mut out=Vec::new();
    for (i,region) in plan.regions.iter().enumerate(){b.check()?;
        let role=&rows[i]["styleRegion"];if role.is_null()||rows[i]["swatchInvariant"]==true||!region.plane&&region.swatch.is_none(){continue}
        let matches=source["roleConditionedRelativeAppearance"].as_array().into_iter().flatten().filter(|row|row["acquiredRolePath"]==role["rolePath"]&&row["acquiredRegionLabel"]==role["regionLabel"]).collect::<Vec<_>>();
        if matches.len()!=1||role["rolePath"].as_str().is_none_or(|s|!s.starts_with('/'))||role["regionLabel"].as_str().is_none_or(str::is_empty){continue}
        let row=matches[0];let Some(roots)=row["fitOriginals"].as_array()else{continue};let root_set=roots.iter().filter_map(Value::as_str).collect::<BTreeSet<_>>();
        if roots.len()<2||root_set.len()!=roots.len()||!root_set.is_subset(&fit_set)||row["withheldOriginal"]!=*held{continue}
        let mut ranges=[None;4];for(j,metric)in METRICS.iter().enumerate(){b.charge(16,0)?;
            let found=row["conditionalRelativeAppearance"].as_array().into_iter().flatten().filter(|m|m["metric"]==*metric).collect::<Vec<_>>();if found.len()!=1{continue}
            let m=found[0];let Some([lo,hi])=m["fitRange"].as_array().filter(|v|v.len()==2).and_then(|v|Some([v[0].as_f64()?,v[1].as_f64()?]))else{continue};
            let(Some(median),Some(withheld))=(m["fitMedian"].as_f64(),m["heldMeasured"].as_f64())else{continue};
            let scale=if j<2{1.}else{2.};if !(-scale..=scale).contains(&lo)||!(-scale..=scale).contains(&hi)||!(lo..=hi).contains(&median)||
                !(lo..=hi).contains(&withheld)||m["heldDirectionAgrees"]!=true{continue}
            ranges[j]=Some([lo,hi]);
        }
        if ranges.iter().any(Option::is_some){out.push(Law{region:i,role:role.clone(),ranges,fit:row["fitOriginals"].clone(),held:held.clone()});}
    }Ok(out)
}
fn luma(p:Rgb)->f64{0.2126*p[0]+0.7152*p[1]+0.0722*p[2]}
// Precisely the original encoded-raster survey's 8-bit integer luminance.
fn style_luma(p:Rgb)->f64{let c=p.map(|x|(255.*x).round()as u32);((54*c[0]+183*c[1]+19*c[2]+128)>>8)as f64/255.}
#[derive(Clone,Copy,Default)]struct Cell{n:u64,l:f64,l2:f64,rg:f64,bg:f64}
impl Cell{fn add(&mut self,p:Rgb){let light=style_luma(p);self.n+=1;self.l+=light;self.l2+=light*light;self.rg+=p[0]-p[1];self.bg+=p[2]-p[1];}
fn stats(self)->[f64;4]{let n=self.n as f64;let m=self.l/n;[m,libm::sqrt((self.l2/n-m*m).max(0.)),self.rg/n,self.bg/n]}}
fn grid(n:usize,k:usize)->usize{((n as u128*k as u128).div_ceil(16))as usize}
fn cell_bounds(w:usize,h:usize,i:usize)->[usize;4]{[grid(w,i%16),grid(h,i/16),grid(w,i%16+1),grid(h,i/16+1)]}
fn aperture(bounds:[f64;4],r:[usize;4],w:usize,h:usize)->(bool,bool){let a=[r[0]as f64/w as f64,r[1]as f64/h as f64,r[2]as f64/w as f64,r[3]as f64/h as f64];
    (bounds[0]<=a[0]&&bounds[1]<=a[1]&&bounds[2]>=a[2]&&bounds[3]>=a[3],a[2]<=bounds[0]||a[3]<=bounds[1]||a[0]>=bounds[2]||a[1]>=bounds[3])}
fn cell_stats(raw:&[u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<Vec<Cell>>{
    let mut out=vec![Cell::default();256];for(i,cell)in out.iter_mut().enumerate(){let [x,y,z,t]=cell_bounds(w,h,i);
        for yy in y..t{b.charge((z-x)as u64*24,0)?;for xx in x..z{let p=&raw[(yy*w+xx)*4..][..4];if p[3]!=255{continue}cell.add([p[0]as f64/255.,p[1]as f64/255.,p[2]as f64/255.]);}}
    }Ok(out)
}
fn observe_role(region:&Region,cells:&[Cell],w:usize,h:usize)->Option<[f64;4]>{let mut sums=[[0.;4];2];let mut counts=[0u64;2];
    for(i,&c)in cells.iter().enumerate(){let r=cell_bounds(w,h,i);let(a,z)=aperture(region.bounds,r,w,h);if !a&&!z{continue}let count=(r[2]-r[0])*(r[3]-r[1]);if count==0{continue}if c.n!=count as u64{return None}let k=usize::from(z);counts[k]+=c.n;let x=c.stats();for j in 0..4{sums[k][j]+=x[j]*c.n as f64;}}
    if counts.contains(&0){return None}Some(std::array::from_fn(|j|sums[0][j]/counts[0]as f64-sums[1][j]/counts[1]as f64))}
fn inside(region:&Region,cells:&[Cell],w:usize,h:usize)->Option<[f64;4]>{
    let mut total=0u64;let mut sums=[0.;4];for(i,&c)in cells.iter().enumerate(){let r=cell_bounds(w,h,i);
        if !aperture(region.bounds,r,w,h).0{continue}let n=(r[2]-r[0])*(r[3]-r[1]);if n==0{continue}
        if c.n!=n as u64{return None}let stats=c.stats();total+=c.n;for j in 0..4{sums[j]+=stats[j]*c.n as f64;}}
    (total>0).then(||sums.map(|x|x/total as f64))
}
struct PairLaw{a:usize,z:usize,ranges:[Option<[f64;2]>;4],before:[f64;4],fit:Value,held:Value}
fn pairs(construction:&Value,plan:&Projection,laws:&[Law],offsets:&[Option<([f64;4],[f64;4])>],cells:&[Cell],w:usize,h:usize,b:&mut Budget<'_>)->Result<Vec<PairLaw>>{
    // Existing unary laws have already verified exact signed K04 authority,
    // independent held source, K03 roles, and actual visible ownership.
    let source=&construction["styleReferenceAppearanceEvidence"];let held=&source["withheldOriginal"];
    let mut out=Vec::new();let mut seen=BTreeSet::new();
    for row in source["pairedRoleRelativeAppearance"].as_array().into_iter().flatten(){b.charge(32,0)?;
        let find=|role:&Value|{let mut choices=laws.iter().enumerate().filter(|(i,l)|offsets[*i].is_some()&&l.role["rolePath"]==role["rolePath"]&&l.role["regionLabel"]==role["regionLabel"]);
            let i=choices.next()?.0;if choices.next().is_some(){None}else{Some(i)}};
        let(Some(a),Some(z))=(find(&row["leftRole"]),find(&row["rightRole"]))else{continue};if a==z||!seen.insert((a.min(z),a.max(z))){continue}
        let ra=&plan.regions[laws[a].region];let rz=&plan.regions[laws[z].region];let x=ra.bounds;let y=rz.bounds;
        if !(x[2]<=y[0]||y[2]<=x[0]||x[3]<=y[1]||y[3]<=x[1]){continue}
        let Some(roots)=row["fitOriginals"].as_array()else{continue};
        if roots.len()<2||roots.iter().any(|r|!valid_digest(r)||!source["fitOriginals"].as_array().is_some_and(|s|s.contains(r)))||
            roots.iter().filter_map(Value::as_str).collect::<BTreeSet<_>>().len()!=roots.len()||row["withheldOriginal"]!=*held{continue}
        let(Some(first),Some(second))=(inside(ra,cells,w,h),inside(rz,cells,w,h))else{continue};
        let before=std::array::from_fn(|j|first[j]-second[j]);let mut ranges=[None;4];
        for(j,metric)in METRICS.iter().enumerate(){let mut matches=row["conditionalRelativeAppearance"].as_array().into_iter().flatten().filter(|m|m["metric"]==*metric);
            let Some(m)=matches.next()else{continue};if matches.next().is_some(){continue}
            let Some(r)=m["fitRange"].as_array().filter(|v|v.len()==2)else{continue};
            let(Some(lo),Some(hi),Some(mid),Some(hv))=(r[0].as_f64(),r[1].as_f64(),m["fitMedian"].as_f64(),m["heldMeasured"].as_f64())else{continue};
            let scale=if j<2{1.}else{2.};if !(-scale..=scale).contains(&lo)||!(-scale..=scale).contains(&hi)||
                !(lo..=hi).contains(&mid)||!(lo..=hi).contains(&hv)||!(lo>0.||hi<0.)||m["heldDirectionAgrees"]!=true{continue}
            ranges[j]=Some([lo,hi]);}
        if ranges.iter().any(Option::is_some){out.push(PairLaw{a,z,ranges,before,fit:row["fitOriginals"].clone(),held:held.clone()});}
    }Ok(out)
}
fn deviation(v:f64,r:[f64;2])->f64{(r[0]-v).max(v-r[1]).max(0.)}
fn sample_raster(crop:&[u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<(Vec<Rgb>,Vec<f64>)>{let pixels=crop.chunks_exact(4).map(|r|[r[0]as f64/255.,r[1]as f64/255.,r[2]as f64/255.]).collect::<Vec<_>>();
    let mut edge=vec![0.;pixels.len()];for y in 0..h{b.charge(w as u64*24,0)?;for x in 0..w{let i=y*w+x;if crop[4*i+3]<128{continue}let l=luma(pixels[i]);let right=if x+1<w&&crop[4*(i+1)+3]>=128{(l-luma(pixels[i+1])).abs()}else{0.};let down=if y+1<h&&crop[4*(i+w)+3]>=128{(l-luma(pixels[i+w])).abs()}else{0.};edge[i]=right+down;}}
    Ok((pixels,edge))}
pub(crate) fn correction(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,v:usize,fit:[usize;4],b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    if construction["styleReferenceAppearanceEvidence"]["pairedRoleRelativeAppearance"].is_array(){
        let limit=b.limits.work;b.limits.work=b.work.saturating_add(limit.saturating_sub(b.work)/2);
        let attempt=correction_inner(construction,knowledge,raw,u,v,fit,true,b);b.limits.work=limit;
        match attempt{Ok(Some(result))=>return Ok(Some(result)),Ok(None)=>{},Err(e)if e.to_string().starts_with("E_RESOURCE_EXHAUSTED")=>{b.check()?;},Err(e)=>return Err(e)}
    }
    correction_inner(construction,knowledge,raw,u,v,fit,false,b)
}
fn correction_inner(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,v:usize,fit:[usize;4],pairwise:bool,b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    admit(construction,b)?;let Some(plan)=projection(construction,knowledge)else{return Ok(None)};let laws=laws(construction,knowledge,&plan,b)?;if laws.is_empty(){return Ok(None)}
    let[left,top,w,h]=fit;let n=w.checked_mul(h).ok_or("E_LIMIT: acquired regional Style screen")?;
    if [u,v,w,h].contains(&0)||left.checked_add(w).is_none_or(|a|a>u)||top.checked_add(h).is_none_or(|a|a>v)||u.checked_mul(v).and_then(|a|a.checked_mul(4))!=Some(raw.len()){return Err("E_SHAPE: exact acquired regional Style support".into())}
    if (n as u64).saturating_mul(192).saturating_add(raw.len()as u64)>b.limits.memory_bytes{return Ok(None)}
    let mut crop=Vec::with_capacity(n*4);for y in top..top+h{b.check()?;crop.extend_from_slice(&raw[(y*u+left)*4..(y*u+left+w)*4]);}
    let (pixels,edge)=sample_raster(&crop,w,h,b)?;let (owner,_,_)=visible_ownership(&plan,&pixels,&crop,w,h,b)?;
    let cells=cell_stats(&crop,w,h,b)?;let mut old_errors=BTreeMap::new();observe(construction,knowledge,&pixels,&edge,&crop,w,h,&mut old_errors,b)?;
    let mut offsets=Vec::new();for law in &laws{let region=&plan.regions[law.region];let Some(before)=observe_role(region,&cells,w,h)else{offsets.push(None);continue};
        // A role aperture must be actually observed, not a bounding box
        // accidentally applied to a competing Character. Image-plane laws
        // remain explicit and cannot repaint independently attributed objects.
        let mut active=0u64;let mut conflict=false;for i in 0..256{let r=cell_bounds(w,h,i);if !aperture(region.bounds,r,w,h).0{continue}
            for yy in r[1]..r[3]{b.charge((r[2]-r[0])as u64,0)?;for xx in r[0]..r[2]{let k=yy*w+xx;if crop[4*k+3]!=255{continue}active+=1;let wanted=if region.plane{plan.regions.len()}else{law.region};if owner[k]!=wanted{conflict=true;}}}}
        if active==0||conflict{offsets.push(None);continue}
        let desired=std::array::from_fn::<f64,4,_>(|j|law.ranges[j].map_or(0.,|[lo,hi]|before[j].clamp(lo,hi)-before[j]));
        offsets.push(Some((before,desired)));
    }
    let paired=if pairwise{pairs(construction,&plan,&laws,&offsets,&cells,w,h,b)?}else{vec![]};
    if pairwise&&paired.is_empty(){return Ok(None)}
    if pairwise{
        // Solve simultaneous relative constraints before touching the raster.
        // Anchor each region in its independent scene-relative law. Jacobi's
        // strictly diagonally dominant regularized system converges; stop at
        // sub-8-bit precision, otherwise ordinary operation budget applies.
        let prior=offsets.clone();let mut next=offsets.clone();
        loop{b.charge((paired.len() as u64).saturating_mul(32).saturating_add(laws.len()as u64*16),0)?;
            let mut weight=vec![[1.;4];laws.len()];
            for i in 0..laws.len(){next[i]=prior[i];}
            for p in &paired{for(j,r)in p.ranges.iter().enumerate(){let Some([lo,hi])=r else{continue};
                let delta=p.before[j].clamp(*lo,*hi)-p.before[j];let a=offsets[p.a].unwrap().1[j];let z=offsets[p.z].unwrap().1[j];
                next[p.a].as_mut().unwrap().1[j]+=z+delta;next[p.z].as_mut().unwrap().1[j]+=a-delta;weight[p.a][j]+=1.;weight[p.z][j]+=1.;
            }}
            let mut change=0f64;for i in 0..laws.len(){if let Some((_,v))=next[i].as_mut(){for j in 0..4{v[j]/=weight[i][j];change=change.max((v[j]-offsets[i].unwrap().1[j]).abs());}}}
            std::mem::swap(&mut offsets,&mut next);if change<0.5/255.{break}
        }
    }
    let mut output=crop.clone();let mut changed=0u64;
    for i in 0..256{let r=cell_bounds(w,h,i);let c=cells[i];if c.n==0{continue}let mean=c.stats();
        for y in r[1]..r[3]{b.charge((r[2]-r[0])as u64*(laws.len()as u64*16+40),0)?;for x in r[0]..r[2]{let k=y*w+x;if crop[4*k+3]!=255{continue}
            let mut selected=None;for(l,law)in laws.iter().enumerate(){if offsets[l].is_some()&&aperture(plan.regions[law.region].bounds,r,w,h).0{if selected.is_some(){selected=None;break}selected=Some(l);}}
            let Some(l)=selected else{continue};let(_,desired)=offsets[l].unwrap();let region=&plan.regions[laws[l].region];
            let px=(x as f64+0.5)/w as f64;let py=(y as f64+0.5)/h as f64;let width=region.bounds[2]-region.bounds[0];let height=region.bounds[3]-region.bounds[1];
            let t=(2.*((px-region.bounds[0]).min(region.bounds[2]-px)/width).min((py-region.bounds[1]).min(region.bounds[3]-py)/height)).clamp(0.,1.);let gain=t*t*(3.-2.*t);
            let local=if mean[1]>1e-12{desired[1]*(style_luma(pixels[k])-mean[0])/mean[1]}else{0.};
            let green=desired[0]+local-(54./256.)*desired[2]-(19./256.)*desired[3];let shift=[green+desired[2],green,green+desired[3]];
            // Keep a jointly feasible RGB step; do not clamp channels
            // independently and thereby invent a new chromatic relation.
            let mut mass=gain;for j in 0..3{if shift[j]>0.{mass=mass.min((1.-pixels[k][j])/shift[j]);}else if shift[j]<0.{mass=mass.min(-pixels[k][j]/shift[j]);}}
            if mass<=0.||!mass.is_finite(){continue}for j in 0..3{output[4*k+j]=((pixels[k][j]+mass*shift[j])*255.).round().clamp(0.,255.)as u8;}
            if output[4*k..4*k+3]!=crop[4*k..4*k+3]{changed+=1;}
        }}
    }
    if changed==0{return Ok(None)}let (new_pixels,new_edge)=sample_raster(&output,w,h,b)?;let (after_owner,_,_)=visible_ownership(&plan,&new_pixels,&output,w,h,b)?;
    if owner!=after_owner{return Ok(None)}let mut new_errors=BTreeMap::new();observe(construction,knowledge,&new_pixels,&new_edge,&output,w,h,&mut new_errors,b)?;
    if old_errors.iter().any(|(key,value)|new_errors.get(key).is_none_or(|new|*new>*value+1e-12)){return Ok(None)}
    let actual=cell_stats(&output,w,h,b)?;let mut evidence=Vec::new();let mut improved=false;
    for (i,law)in laws.iter().enumerate(){let Some((before,_))=offsets[i]else{continue};let Some(after)=observe_role(&plan.regions[law.region],&actual,w,h)else{return Ok(None)};
        for(j,range)in law.ranges.iter().enumerate(){let Some(range)=range else{continue};let old=deviation(before[j],*range);let new=deviation(after[j],*range);if new>old+1e-12{return Ok(None)}improved|=new<old-1e-12;
            evidence.push(json!({"region":plan.regions[law.region].id,"role":law.role,"metric":METRICS[j],"fitRange":range,"fitOriginals":law.fit,"heldOriginal":law.held,"before":before[j],"after":after[j],"beforeResidual":old,"afterResidual":new}));}
    }
    let mut pair_evidence=Vec::new();let mut pair_improved=false;
    for p in &paired{let(Some(a),Some(z))=(inside(&plan.regions[laws[p.a].region],&actual,w,h),inside(&plan.regions[laws[p.z].region],&actual,w,h))else{return Ok(None)};
        for(j,r)in p.ranges.iter().enumerate(){let Some(range)=r else{continue};let before=p.before[j];let after=a[j]-z[j];let old=deviation(before,*range);let new=deviation(after,*range);
            if new>old+1e-12{return Ok(None)}pair_improved|=new<old-1e-12;
            pair_evidence.push(json!({"leftRole":laws[p.a].role,"rightRole":laws[p.z].role,"metric":METRICS[j],"fitRange":range,"fitOriginals":p.fit,"heldOriginal":p.held,"before":before,"after":after,"beforeResidual":old,"afterResidual":new}));}}
    if pairwise&&!pair_improved||!pairwise&&!improved{return Ok(None)}let mut raster=raw.to_vec();for y in 0..h{raster[((top+y)*u+left)*4..((top+y)*u+left+w)*4].copy_from_slice(&output[y*w*4..(y+1)*w*4]);}
    let mut proof=json!({"schema":STYLE_FIELD,"source":construction["styleReferenceAuthority"],"themeSource":plan.authority,"relations":evidence,"changedProjectionPixels":changed,"actualRegionalMeasurements":true,"authoredThemeNoRegression":true,"visibleOwnershipUnchanged":true,"alphaUnchanged":true,"rawSourcePixelsPasted":false,"artisticAcceptance":"unreviewed"});if pairwise{proof["pairedRelations"]=json!(pair_evidence);}Ok(Some((raster,proof)))
}
#[cfg(test)]mod tests{use super::*;
fn construction()->Value{
    let role=json!({"rolePath":"/materials/*/regionLabel","regionLabel":"silk"});
    let projection=json!({"schema":SCHEMA,"regions":[{"id":"fabric","bounds":[0.,0.,0.5,1.],"scope":"image-plane","styleRegion":role},{"id":"surrounding","bounds":[0.5,0.,1.,1.],"scope":"image-plane"}],"relations":[]});
    let theme_wire=serde_json::to_string(&projection).unwrap();let style=json!({"profile":"K04","namespace":"signed-style","revision":"1".repeat(64),"sha256":"2".repeat(64),"manifestChunk":"3".repeat(64)});
    let evidence=json!({"authority":style,"fitOriginals":["a".repeat(64),"b".repeat(64)],"withheldOriginal":"c".repeat(64),"identityEstablished":false,"qualityAccepted":false,
        "roleConditionedRelativeAppearance":[{"acquiredRegionLabel":"silk","acquiredRolePath":"/materials/*/regionLabel","fitOriginals":["a".repeat(64),"b".repeat(64)],"withheldOriginal":"c".repeat(64),
            "conditionalRelativeAppearance":[{"metric":"relativeLuminance","fitRange":[0.15,0.3],"fitMedian":0.2,"heldMeasured":0.24,"heldDirectionAgrees":true},
            {"metric":"relativeRedGreen","fitRange":[0.08,0.18],"fitMedian":0.1,"heldMeasured":0.12,"heldDirectionAgrees":true}]}]});
    let style_wire=serde_json::to_string(&evidence).unwrap();let mut authority=style.clone();authority["evidenceSha256"]=json!(format!("{:x}",Sha256::digest(style_wire.as_bytes())));
    json!({"themeAuthority":{"profile":"K03","namespace":"signed-theme","revision":"4".repeat(64),"sha256":"5".repeat(64),"manifestChunk":"6".repeat(64),"version":"scene","constructionDigest":"7".repeat(64),"projectionSha256":format!("{:x}",Sha256::digest(theme_wire.as_bytes()))},"themeRasterSource":projection,"themeRasterWire":theme_wire,"scene":{"artworkObservation":projection},"styleAuthority":style,"styleReferenceAppearanceEvidence":evidence,"styleReferenceAuthority":authority,"styleReferenceWire":style_wire})
}
fn reseal(c:&mut Value){let theme=c["themeRasterSource"].clone();let wire=serde_json::to_string(&theme).unwrap();c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);c["scene"]["artworkObservation"]=theme;}
#[test]fn held_regional_law_changes_actual_material_but_not_exterior_or_alpha()->Result<()>{
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
    let w=64;let h=64;let raw=[100,100,100,255].repeat(w*h);let c=construction();let (changed,proof)=correction(&c,&json!([]),&raw,w,h,[0,0,w,h],&mut b)?.expect("supported conditional regional candidate");
    assert_eq!(proof["schema"],STYLE_FIELD);assert_eq!(proof["alphaUnchanged"],true);assert!(proof["changedProjectionPixels"].as_u64().unwrap()>100);
    for y in 0..h{for x in 0..w{let p=(y*w+x)*4;assert_eq!(raw[p+3],changed[p+3]);if x>=w/2{assert_eq!(&raw[p..p+4],&changed[p..p+4]);}}}
    let rows=proof["relations"].as_array().unwrap();assert!(rows.iter().all(|r|r["afterResidual"].as_f64().unwrap()<r["beforeResidual"].as_f64().unwrap()));
    let mut transparent=raw.clone();transparent[3]=0;assert!(correction(&c,&json!([]),&transparent,w,h,[0,0,w,h],&mut b)?.is_none());
    let mut wrong=c.clone();wrong["styleReferenceAuthority"]["revision"]=json!("8".repeat(64));assert!(correction(&wrong,&json!([]),&raw,w,h,[0,0,w,h],&mut b)?.is_none());
    let mut unbound=c.clone();unbound["themeRasterSource"]["regions"][0]["styleRegion"]["regionLabel"]=json!("stone");reseal(&mut unbound);assert!(correction(&unbound,&json!([]),&raw,w,h,[0,0,w,h],&mut b)?.is_none());
    let mut conflict=c;conflict["themeRasterSource"]["relations"]=json!([{"id":"equal-light","kind":"light-ratio","from":"fabric","to":"surrounding","ratio":[1.,1.]}]);reseal(&mut conflict);
    assert!(correction(&conflict,&json!([]),&raw,w,h,[0,0,w,h],&mut b)?.is_none());Ok(())
}}
