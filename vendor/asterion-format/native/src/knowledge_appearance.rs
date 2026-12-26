//! Region correspondence for already enrolled Characters. A region is a
//! measured appearance component, never an inferred anatomical label.
use crate::{operative::Budget,visual_transfer::Rgb,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Region{
    color:Rgb,
    centroid:[f64;2],
    variance:[f64;2],
    area:f64,
    border:f64,
}
#[derive(serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Graph{regions:Vec<Region>,contacts:Vec<[usize;2]>}
#[derive(serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Appearance{
    kind:String,identity:String,graph:Graph,stable:Vec<bool>,spread:Vec<f64>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    contrasts:Option<Vec<Contrast>>,
}
#[derive(serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Contrast{pair:[usize;2],centre:Rgb,radius:Rgb,support:usize,contacts:usize}

// Use only reciprocal correspondences to learn pairwise colour offsets.
// A common light shift cancels in the difference. Contact support is a
// separate measurement, never an anatomical label or a claim of identity.
fn contrasts(base:&Graph,stable:&[bool],views:&[Graph],maps:&[Vec<Option<usize>>],b:&mut Budget<'_>)->Result<Vec<Contrast>>{
    let mut result=Vec::new();
    for i in 0..stable.len(){for j in i+1..stable.len(){
        if !stable[i]||!stable[j]{continue}
        b.charge(views.len()as u64*512,0)?;
        let mut offsets=Vec::<Rgb>::new();let mut contacts=0usize;
        for (g,map) in views.iter().zip(maps){
            let (Some(a),Some(z))=(map[i],map[j])else{continue};
            offsets.push(std::array::from_fn(|c|g.regions[a].color[c]-g.regions[z].color[c]));
            contacts+=usize::from(g.contacts.contains(&[a.min(z),a.max(z)]));
        }
        let support=offsets.len();
        if support<2||support*2<=views.len(){continue}
        let mut centre=[0.;3];let mut radius=[0.;3];
        for c in 0..3{
            let mut values=offsets.iter().map(|x|x[c]).collect::<Vec<_>>();
            values.sort_by(f64::total_cmp);
            let canonical=base.regions[i].color[c]-base.regions[j].color[c];
            let median=(values[(support-1)/2]+values[support/2])*0.5;
            centre[c]=median;
            for x in &mut values{*x=(*x-median).abs();}
            values.sort_by(f64::total_cmp);
            radius[c]=values[3*support/4].max((canonical-median).abs()).max(1./255.);
        }
        if (0..3).any(|c|centre[c].abs()>radius[c]){
            result.push(Contrast{pair:[i,j],centre,radius,support,contacts});
        }
    }}
    Ok(result)
}
fn reciprocal(a:&Appearance,g:&Graph,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{
    let mut m=align(&a.graph,g,b)?;
    if a.contrasts.is_some(){
        let reverse=align(g,&a.graph,b)?;
        for (i,pair) in m.iter_mut().enumerate(){if pair.is_some_and(|j|reverse[j]!=Some(i)){*pair=None;}}
    }
    Ok(m)
}
fn dist(a:Rgb,b:Rgb)->f64{(0..3).map(|c|(a[c]-b[c]).powi(2)).sum::<f64>()}
fn closest(colors:&[Rgb],p:Rgb)->usize{
    (0..colors.len()).min_by(|&a,&b|dist(colors[a],p).total_cmp(&dist(colors[b],p))).unwrap_or_default()
}
fn graph(pixels:&[Rgb],w:usize,h:usize,b:&mut Budget<'_>)->Result<(Graph,Vec<usize>)>{
    if w<2||h<2||pixels.len()!=w*h{return Err("E_SHAPE: appearance grid".into())}
    let mut colors=vec![pixels[0]];
    let mut labels=vec![0;pixels.len()];
    for _ in 1..8{
        b.charge(pixels.len()as u64*260,0)?;
        let mut farthest=0.;let mut next=pixels[0];
        for &p in pixels{
            let d=dist(p,colors[closest(&colors,p)]);
            if d>farthest{farthest=d;next=p;}
        }
        if farthest<0.0025{break}
        colors.push(next);
    }
    for _ in 0..10{
        b.charge(pixels.len()as u64*320,0)?;
        let mut sums=vec![[0.;3];colors.len()];let mut counts=vec![0;colors.len()];
        let mut changed=false;
        for (i,&p) in pixels.iter().enumerate(){
            let j=closest(&colors,p);changed|=labels[i]!=j;labels[i]=j;
            for k in 0..3{sums[j][k]+=p[k];}counts[j]+=1;
        }
        for j in 0..colors.len(){if counts[j]>0{colors[j]=sums[j].map(|v|v/counts[j]as f64);}}
        if !changed{break}
    }
    let mut regions=colors.into_iter().map(|color|Region{color,centroid:[0.;2],variance:[0.;2],area:0.,border:0.}).collect::<Vec<_>>();
    let mut counts=[[0usize;8];8];
    for (i,&label) in labels.iter().enumerate(){
        let r=&mut regions[label];let(x,y)=(i%w,i/w);
        let point=[(x as f64+0.5)/w as f64,(y as f64+0.5)/h as f64];
        for k in 0..2{r.centroid[k]+=point[k];r.variance[k]+=point[k]*point[k];}
        r.area+=1.;
        if x==0||x+1==w||y==0||y+1==h{r.border+=1.;}
        for j in [if x>0{i-1}else{i},if y>0{i-w}else{i}]{
            let other=labels[j];if label!=other{counts[label.min(other)][label.max(other)]+=1;}
        }
    }
    let mut contacts=Vec::new();
    for (i,r) in regions.iter_mut().enumerate(){
        if r.area>0.{
            for k in 0..2{r.centroid[k]/=r.area;r.variance[k]=(r.variance[k]/r.area-r.centroid[k].powi(2)).max(0.);}
        }
        r.border/=(2*(w+h)-4)as f64;r.area/=pixels.len()as f64;
        for j in i+1..8{if counts[i][j]>=2{contacts.push([i,j]);}}
    }
    Ok((Graph{regions,contacts},labels))
}
// Minimum joint cost, with an explicit unmatched alternative for every
// canonical region. Exact subset DP is bounded by the eight-region domain.
fn align(a:&Graph,z:&Graph,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{
    b.charge(1_000_000,0)?;
    let size=1usize<<z.regions.len();
    let mut costs=vec![0.;size];let mut decisions=vec![vec![None;size];a.regions.len()];
    for (i,p) in a.regions.iter().enumerate().rev(){
        let mut next=vec![0.;size];
        for mask in 0..size{
            next[mask]=costs[mask]+0.18;
            for (j,q) in z.regions.iter().enumerate(){
                if mask&(1<<j)!=0||q.area==0.||p.area==0.{continue}
                let shape=(0..2).map(|k|(p.centroid[k]-q.centroid[k]).powi(2)+(p.variance[k]-q.variance[k]).abs()).sum::<f64>();
                let cost=costs[mask|(1<<j)]+dist(p.color,q.color)+0.25*shape+(p.area-q.area).powi(2);
                if cost<next[mask]{next[mask]=cost;decisions[i][mask]=Some(j);}
            }
        }
        costs=next;
    }
    let mut mask=0;let mut result=Vec::new();
    for choices in decisions{let j=choices[mask];if let Some(k)=j{mask|=1<<k;}result.push(j);}
    Ok(result)
}
pub(crate) fn construct(identity:&str,images:&[Vec<Rgb>],b:&mut Budget<'_>)->Result<(Value,Value)>{
    let (base,_)=graph(&images[0],32,32,b)?;
    let mut distances=vec![Vec::<f64>::new();base.regions.len()];
    let mut matched=Vec::new();let mut views=Vec::new();
    for pixels in &images[1..]{
        let (g,_)=graph(pixels,32,32,b)?;
        let mut ids=align(&base,&g,b)?;
        let reverse=align(&g,&base,b)?;
        for (i,pair) in ids.iter_mut().enumerate(){if pair.is_some_and(|j|reverse[j]!=Some(i)){*pair=None;}}
        for (i,item) in ids.iter().enumerate(){
            if let Some(j)=item{distances[i].push(libm::sqrt(dist(base.regions[i].color,g.regions[*j].color)));}
        }
        matched.push(ids);views.push(g);
    }
    let mut stable=Vec::new();let mut spread=Vec::new();
    for (i,d) in distances.iter_mut().enumerate(){
        d.sort_by(f64::total_cmp);
        let radius=d.get(d.len()/2).copied().unwrap_or(1.);
        let region=&base.regions[i];
        stable.push(d.len()>=2&&d.len()*2>images.len()-1&&region.area>0.004&&region.border<0.5&&radius<=0.2);
        spread.push(radius);
    }
    let supported=stable.iter().filter(|&&s|s).count();
    if supported<2{return Err("E_INCONCLUSIVE: fewer than two recurring non-background appearance regions".into())}
    let learned=contrasts(&base,&stable,&views,&matched,b)?;
    let study=json!({"appearance":{"contrasts":learned,"supported":supported,"regions":base.regions.len(),"contacts":base.contacts,
        "colorDistances":distances,"correspondence":matched,"unresolved":["anatomical labels","occluded surfaces","canonical variation"]},
        "independentQuality":"unevaluated"});
    Ok((serde_json::to_value(Appearance{kind:"CharacterRegions".into(),identity:identity.to_owned(),graph:base,stable,spread,contrasts:Some(learned)})?,study))
}
fn parse(row:&Value)->Result<Appearance>{
    let a:Appearance=serde_json::from_value(row["model"].clone())?;
    let n=a.graph.regions.len();
    if a.kind!="CharacterRegions"||!(2..=8).contains(&n)||a.identity.is_empty()||a.identity.len()>512||
        a.stable.len()!=n||a.spread.len()!=n||a.spread.iter().any(|s|!(0.0..=2.).contains(s))||
        a.graph.regions.iter().any(|r|r.color.iter().chain(&r.centroid).chain(&r.variance).chain([&r.area,&r.border]).any(|x|!(0.0..=1.0).contains(x)))||
        a.graph.contacts.len()>28||a.graph.contacts.iter().any(|&[i,j]|i>=j||j>=n){
        return Err("E_INTEGRITY: Character appearance graph".into())
    }
    if let Some(edges)=&a.contrasts{
        let mut seen=BTreeSet::new();
        if edges.len()>28||edges.iter().any(|e|{
            let [i,j]=e.pair;
            i>=j||j>=n||!a.stable[i]||!a.stable[j]||!seen.insert(e.pair)||e.support<2||e.contacts>e.support||
                e.centre.iter().any(|v|!(-1.0..=1.0).contains(v))||e.radius.iter().any(|v|!(0.0..=2.0).contains(v))
        }){return Err("E_INTEGRITY: Character contrast support".into())}
    }
    Ok(a)
}
fn grid(t:&Value,b:&mut Budget<'_>)->Result<(Graph,Vec<usize>,usize)>{
    let shape=t["shape"].as_array().filter(|s|s.len()==4&&s[0]==1&&matches!(s[1].as_u64(),Some(3|4))).ok_or("E_TYPE: NCHW Character observation")?;
    let dim=|i:usize|shape[i].as_u64().filter(|x|(2..=65536).contains(x)).ok_or("E_SHAPE: Character image");
    let (w,h)=(dim(3)?as usize,dim(2)?as usize);
    let n=w.checked_mul(h).filter(|n|*n<=1<<22&&(*n as u64)*64+262144<=b.limits.memory_bytes).ok_or("E_LIMIT: appearance image")?;
    let v=t["values"].as_array().filter(|v|v.len()==n*shape[1].as_u64().unwrap_or(0)as usize).ok_or("E_SHAPE: image samples")?;
    let mut pixels=Vec::with_capacity(n);
    for i in 0..n{
        let mut p=[0.;3];
        for c in 0..3{p[c]=(v[c*n+i].as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: image sample")?.clamp(-1.,1.)+1.)*0.5;}
        pixels.push(p);
    }
    let (g,l)=graph(&pixels,w,h,b)?;Ok((g,l,n))
}
pub(crate) fn constrain(source:&Value,target:&mut Value,row:&Value,b:&mut Budget<'_>)->Result<()>{
    let a=parse(row)?;
    let strength=row["strength"].as_f64().filter(|s|(0.0..=1.0).contains(s)).ok_or("E_RANGE: appearance strength")?;
    let (g,labels,n)=grid(source,b)?;
    let matches=reciprocal(&a,&g,b)?;
    let mut corrections=[[0.;3];8];
    let out=target["values"].as_array_mut().filter(|v|v.len()==n*3||v.len()==n*4).ok_or("E_SHAPE: appearance output")?;
    let mut counts=[0usize;8];
    for (i,&j) in labels.iter().enumerate(){
        if out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.){continue}
        counts[j]+=1;
        for c in 0..3{corrections[j][c]+=out[c*n+i].as_f64().ok_or("E_TYPE: visual output")?;}
    }
    let sums=corrections;
    let mut active=[false;8];
    for (i,j) in matches.iter().enumerate(){
        if let Some(j)=*j{
            if !a.stable[i]||counts[j]==0{continue}
            active[j]=true;
            for c in 0..3{
                let target=2.*a.graph.regions[i].color[c]-1.;
                let shift=target-corrections[j][c]/counts[j]as f64;
                let tolerance=2.*a.spread[i];
                corrections[j][c]=strength*shift.signum()*(shift.abs()-tolerance).max(0.);
            }
        }
    }
    // A simultaneous pair adjustment is invariant to edge order. Split
    // residuals inversely by visible pixel counts to conserve the pair's
    // mean before gamut clipping. Never recolour transparent samples.
    if let Some(edges)=&a.contrasts{
        let mut delta=[[0.;3];8];let mut degree=[0usize;8];
        for edge in edges{
            let [i,j]=edge.pair;
            let (Some(u),Some(v))=(matches[i],matches[j])else{continue};
            if !active[u]||!active[v]||edge.contacts==edge.support&&!g.contacts.contains(&[u.min(v),u.max(v)]){continue}
            b.charge(128,0)?;
            let (nu,nv)=(counts[u]as f64,counts[v]as f64);
            for c in 0..3{
                let diff=(sums[u][c]/nu+corrections[u][c])-(sums[v][c]/nv+corrections[v][c]);
                let err=2.*edge.centre[c]-diff;
                let shift=strength*err.signum()*(err.abs()-2.*edge.radius[c]).max(0.);
                delta[u][c]+=shift*nv/(nu+nv);delta[v][c]-=shift*nu/(nu+nv);
            }
            degree[u]+=1;degree[v]+=1;
        }
        let divisor=degree.into_iter().max().unwrap_or(0).max(1)as f64;
        for k in 0..8{for c in 0..3{corrections[k][c]+=delta[k][c]/divisor;}}
    }
    if !active.iter().any(|&x|x){return Err("E_INCONCLUSIVE: generated image has no compatible Character regions".into())}
    for (i,&j) in labels.iter().enumerate(){
        if !active[j]||(out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.)){continue}
        for c in 0..3{out[c*n+i]=json!((out[c*n+i].as_f64().ok_or("E_TYPE: image")?+corrections[j][c]).clamp(-1.,1.));}
    }
    Ok(())
}
// Canonical differences can direct the next observation. They do not prove
// that any property of a selected Character is visible in the query image.
// Compare only associated revisions from one K07 authority, never aliases.
fn distinctions(rows:&[Value],index:usize,b:&mut Budget<'_>)->Result<Value>{
    use crate::knowledge_native::taxonomy_range;
    let a=&rows[index]["taxonomy"];
    if a["association"]!="exact"{return Ok(Value::Null)}
    let Some(known)=a["supportedFamilies"].as_object()else{return Ok(Value::Null)};
    if known.len()>512{return Err("E_LIMIT: selected canonical families".into())}
    let mut alternatives=Vec::new();let mut free=b.limits.memory_bytes;
    for (j,row) in rows.iter().enumerate(){
        if j==index{continue}
        let z=&row["taxonomy"];
        if z["association"]!="exact"{continue}
        if ["namespace","revision","sha256"].iter().any(|k|a[*k]!=z[*k]||a[*k].as_str().is_none()){
            return Err("E_CONFLICT: incompatible canonical authorities".into())
        }
        let mut distinct=Vec::new();let mut shared=Vec::new();let mut unresolved=Vec::new();
        for (family,x) in known{
            b.charge(512,0)?;
            let y=&z["supportedFamilies"][family];
            if !y.is_object(){unresolved.push(family);continue}
            let terms=|r:&Value|->Result<BTreeSet<String>>{
                let Some(values)=r["values"].as_array()else{return Ok(BTreeSet::new())};
                if values.len()>256{return Err("E_LIMIT: bounded comparison terms".into())}
                values.iter().map(|v|v.as_str().filter(|s|s.len()<=128).map(str::to_owned)
                    .ok_or_else(||"E_TYPE: canonical term".into())).collect()
            };
            let u=terms(x)?;let v=terms(y)?;
            b.charge(1024*(u.len()+v.len()) as u64,0)?;
            let categorical=if !u.is_empty()&&!v.is_empty(){Some(u.is_disjoint(&v))}else{None};
            let numeric=match (taxonomy_range(&x["range"])?,taxonomy_range(&y["range"])?){
                (Some((lo,hi,unit,frame)),Some((a,b,other,system))) if unit==other&&frame==system=>Some(hi<a||b<lo),
                _=>None,
            };
            match (categorical,numeric){
                (Some(true),Some(false))|(Some(false),Some(true))|(None,None)=>unresolved.push(family),
                (Some(true),_)|(_,Some(true))=>distinct.push(family),
                _=>shared.push(family),
            }
        }
        let alternative=json!({"other":row["model"]["identity"],"check":distinct,"overlap":shared,
            "incomparable":unresolved,"excluded":false});
        let extent=crate::native_program::value_bytes(&alternative,free,0)?;
        free=free.checked_sub(extent+64).ok_or("E_RESOURCE_EXHAUSTED: retained canonical distinctions")?;
        alternatives.push(alternative);
    }
    Ok(Value::Array(alternatives))
}

pub(crate) fn compare(t:&Value,roster:&Value,b:&mut Budget<'_>)->Result<Value>{
    if roster.is_null(){return Ok(Value::Null)}
    let rows=roster.as_array().ok_or("E_TYPE: Character comparison roster")?;
    if rows.is_empty(){return Ok(Value::Null)}
    let extent=crate::native_program::value_bytes(roster,b.limits.memory_bytes,0)?;
    // Only the signed inputs and one model/working graph are resident
    // here. Account actual retained pairwise output separately instead of
    // multiplying every complete Character model by the roster length.
    let needed=extent.checked_mul(3)
        .and_then(|v|v.checked_add(512*1024)).ok_or("E_LIMIT: Character comparison workset")?;
    let free=b.limits.memory_bytes.checked_sub(needed).ok_or("E_RESOURCE_EXHAUSTED: comparison roster")?;
    b.charge(extent,0)?;
    b.with_memory_cap(free,|b|compare_roster(t,rows,b))
}
#[path="knowledge_region_geometry.rs"]mod region_geometry;
fn compare_roster(t:&Value,rows:&[Value],b:&mut Budget<'_>)->Result<Value>{
    let (graph,_,_)=grid(t,b)?;
    let mut ids=BTreeSet::new();let mut comparisons=Vec::new();let mut free=b.limits.memory_bytes;
    for (index,row) in rows.iter().enumerate(){
        let a=parse(row)?;
        if !ids.insert(a.identity.clone()){return Err("E_CONFLICT: repeated Character identity".into())}
        let mapping=reciprocal(&a,&graph,b)?;
        let mut retained=Vec::new();let mut missing=Vec::new();
        for (i,m) in mapping.iter().enumerate(){
            if !a.stable[i]{continue}
            if let Some(j)=*m{retained.push(json!({"region":i,"observed":j,
                "colorDistance":libm::sqrt(dist(a.graph.regions[i].color,graph.regions[j].color)),"observedSpread":a.spread[i]}));}
            else{missing.push(i);}
        }
        let mut conserved=0;let mut disrupted=0;
        for &[i,j] in &a.graph.contacts{
            if !a.stable[i]||!a.stable[j]{continue}
            if let (Some(u),Some(v))=(mapping[i],mapping[j]){
                if graph.contacts.contains(&[u.min(v),u.max(v)]){conserved+=1}else{disrupted+=1}
            }
        }
        let geometry=region_geometry::observe(&a,&graph,&mapping,b)?;
        let next=b.with_memory_cap(free,|b|distinctions(rows,index,b))?;
        let mut disagreements=0usize;let mut evaluated=0usize;
        for edge in a.contrasts.iter().flatten(){
            let [i,j]=edge.pair;
            let (Some(u),Some(v))=(mapping[i],mapping[j])else{continue};
            b.charge(128,0)?;evaluated+=1;
            if (0..3).any(|c|(graph.regions[u].color[c]-graph.regions[v].color[c]-edge.centre[c]).abs()>edge.radius[c]){
                disagreements+=1;
            }
        }
        let outside=retained.iter().filter(|r|r["colorDistance"].as_f64()>r["observedSpread"].as_f64()).count();
        let coverage=if retained.is_empty(){"no-correspondence"}else if disrupted>0||outside>0||disagreements>0{"appearance-disagreement"}
            else if !missing.is_empty(){"partial-correspondence"}else{"within-observed-variation"};
        comparisons.push(json!({"geometry":geometry,"nextObservations":next,"coverage":coverage,"outsideMedianSpread":outside,"candidate":a.identity,"revision":row["revision"],"namespace":row["namespace"],
            "sha256":row["sha256"],"taxonomy":row["taxonomy"],"regions":retained,"missing":missing,
            "preservedContacts":conserved,"disruptedContacts":disrupted,"status":"uncalibrated","identity":null}));
        if a.contrasts.is_some(){
            if let Some(last)=comparisons.last_mut(){
                last["contrastEvidence"]=json!({"observed":evaluated,"disagreeing":disagreements,
                    "unresolved":a.contrasts.as_ref().map(Vec::len).unwrap_or_default().saturating_sub(evaluated)});
            }
        }
        let bytes=crate::native_program::value_bytes(comparisons.last().ok_or("E_INTEGRITY: missing Character comparison")?,free,0)?;
        free=free.checked_sub(bytes+64).ok_or("E_RESOURCE_EXHAUSTED: retained Character comparisons")?;
    }
    Ok(json!({"comparisons":comparisons,"canonicalWrite":false,"requiresIndependentIdentification":true}))
}

// Original-scale evidence has a different support from the canonical
// illustration. Keep it separate, and never infer identity from texture.
fn fingerprint(row:&Value)->Result<Vec<f64>>{
    let n=|key:&str|row[key].as_u64().filter(|v|(4..=1048576).contains(v)).ok_or("E_SHAPE: Character survey");
    let (w,h)=(n("width")?,n("height")?);
    if row["schema"]!="asterion.raster-survey/1"||row["covered"]!=w*h{return Err("E_EVIDENCE: partial survey".into())}
    let _:crate::neutral::identity::Digest=crate::operative::field(row,"coverageDigest")?.parse()?;
    let cells:Vec<[f64;14]>=serde_json::from_value(row["cells"].clone())?;
    if cells.len()!=16||cells.iter().any(|c|c.iter().any(|v|!v.is_finite()||v.abs()>4.)||c[0]<=0.||
        [4,5,7,10,11,12,13].iter().any(|&i|c[i]<0.)){
        return Err("E_EVIDENCE: each region needs visible pixels".into())
    }
    let light=|i:usize|0.2126*cells[i][1]+0.7152*cells[i][2]+0.0722*cells[i][3];
    let mut v=Vec::new();
    for (i,c) in cells.iter().enumerate(){
        let dx=light(i+usize::from(i%4<3))-light(i-usize::from(i%4>0));
        let dy=light(i+4*usize::from(i<12))-light(i-4*usize::from(i>=4));
        let energy=c[10..].iter().sum::<f64>()+1e-8;
        v.extend([dx,dy,c[1]-c[2],c[3]-c[2],libm::sqrt(c[4]),libm::sqrt(c[5]),
            libm::sqrt(c[7]),(c[10]-c[11])/energy,(c[12]-c[13])/energy]);
    }
    Ok(v)
}
pub(crate) fn learn_regions(bank:&Value,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let rows=bank.as_array().filter(|v|!v.is_empty()).ok_or("E_LIMIT: Character views")?;
    let mut ids=BTreeSet::new();
    let mut groups=crate::visual_field::SurveyGroups::new(144);
    let mut distinct=Vec::new();
    for (index,row) in rows.iter().enumerate(){
        b.charge(8192,0)?;
        let digest:crate::neutral::identity::Digest=crate::operative::field(row,"sha256")?.parse()?;
        if !ids.insert(digest.to_string()){return Err("E_CONFLICT: repeated Character view".into())}
        let v=fingerprint(row)?;
        if groups.insert(v,b)?{distinct.push(index)}
    }
    let views=groups.into_values();
    let count=views.len();
    let mut intervals=Vec::new();
    let mut v=Vec::new();v.try_reserve_exact(count)?;
    let ranks=count as u64*u64::from(usize::BITS-count.leading_zeros());
    for i in 0..144{
        b.charge(ranks*3,0)?;
        v.clear();v.extend(views.iter().map(|x|x[i]));
        v.sort_unstable_by(f64::total_cmp);
        let trim=count/10;
        intervals.push([v[trim],v[count-1-trim]]);
    }
    drop(views);
    let chart=crate::visual_landmarks::recurring(rows,&distinct,b)?;
    Ok((json!({"schema":"asterion.character-survey/1","chart":chart,"distinct":count,"intervals":intervals,"sources":ids}),
        json!({"originals":rows.len(),"distinct":count,"redundant":rows.len()-count,"shapeLinks":chart["deformation"].as_array().map_or(0,Vec::len),"landmarks":chart["landmarks"].as_array().map_or(0,Vec::len),"canonicalWrite":false})))
}

#[path="knowledge_evidence_plan.rs"]mod evidence_plan;
pub(crate) fn regional_comparison(q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=compare(&q["media"],&q["roster"],b)?;
    let v=fingerprint(&q["survey"])?;
    let key=crate::operative::field(&q["survey"],"sha256")?;
    let _:crate::neutral::identity::Digest=key.parse()?;
    let rows=q["roster"].as_array().filter(|r|!r.is_empty()).ok_or("E_INCOMPLETE: regional roster")?;
    let ram=b.limits.memory_bytes;
    let input=crate::native_program::value_bytes(q,ram,0)?;
    let retained=crate::native_program::value_bytes(&result,ram,0)?;
    let interval_bytes=(rows.len()as u64).checked_mul(144*16+256).ok_or("E_LIMIT: regional intervals")?;
    let mut free=ram.checked_sub(input).and_then(|n|n.checked_sub(retained))
        .and_then(|n|n.checked_sub(interval_bytes)).ok_or("E_RESOURCE_EXHAUSTED: regional evidence")?;
    let mut ranges=Vec::<Option<Vec<[f64;2]>>>::new();
    for r in rows{
        let m=&r["regional"];
        if m.is_null(){ranges.push(None);continue}
        let intervals:Vec<[f64;2]>=serde_json::from_value(m["intervals"].clone())?;
        let sources=m["sources"].as_array().ok_or("E_EVIDENCE: sources")?;
        b.charge((sources.len()as u64).checked_mul(80).ok_or("E_LIMIT: regional source lookup")?,0)?;
        let count=m["distinct"].as_u64().filter(|n|*n>0&&*n<=sources.len()as u64).ok_or("E_EVIDENCE: distinct views")?;
        if m["schema"]!="asterion.character-survey/1"||intervals.len()!=144||
            intervals.iter().any(|[lo,hi]|lo>hi||*lo< -16.||*hi>16.){return Err("E_INTEGRITY: regional envelope".into())}
        ranges.push(if count<2||sources.iter().any(|s|s==key){None}else{Some(intervals)});
    }
    b.charge((rows.len()as u64).checked_mul(rows.len()as u64).and_then(|n|n.checked_mul(16384))
        .ok_or("E_LIMIT: regional contrast work")?,0)?;
    for (i,env) in ranges.iter().enumerate(){
        let out=&mut result["comparisons"][i];
        let Some(a)=env else{out["regionalStatus"]=json!("missing, reused or insufficient independent views");continue};
        out["alignment"]=b.with_memory_cap(free,|b|crate::visual_landmarks::correspondence(&rows[i]["regional"]["chart"],&q["survey"],b))?;
        let extent=crate::native_program::value_bytes(&out["alignment"],free,0)?;
        free=free.checked_sub(extent+256).ok_or("E_RESOURCE_EXHAUSTED: retained regional alignment")?;
        let mut tests=Vec::new();
        for (j,other) in ranges.iter().enumerate(){
            if i==j{continue}
            let Some(z)=other else{continue};
            let mut cells=Vec::new();
            for cell in 0..16{
                let mut supporting=Vec::new();let mut opposing=Vec::new();let mut neither=Vec::new();
                for k in 0..9{
                    let t=cell*9+k;
                    if a[t][0]<=z[t][1]&&z[t][0]<=a[t][1]{continue}
                    let name=["horizontal contrast","vertical contrast","red-green","blue-green","fine relief",
                        "broad relief","chroma edge","axial direction","diagonal direction"][k];
                    if (a[t][0]..=a[t][1]).contains(&v[t]){supporting.push(name)}
                    else if (z[t][0]..=z[t][1]).contains(&v[t]){opposing.push(name)}
                    else{neither.push(name)}
                }
                if !supporting.is_empty()||!opposing.is_empty()||!neither.is_empty(){
                    cells.push(json!({"cell":cell,"supports":supporting,"opposes":opposing,"outsideBoth":neither}));
                }
            }
            let contrast=json!({"alternative":rows[j]["model"]["identity"],"regions":cells});
            let extent=crate::native_program::value_bytes(&contrast,free,0)?;
            free=free.checked_sub(extent+64).ok_or("E_RESOURCE_EXHAUSTED: retained regional contrasts")?;
            tests.push(contrast);
        }
        let outside=(0..144).filter(|&t|!(a[t][0]..=a[t][1]).contains(&v[t])).count();
        out["regionalStatus"]=json!("uncalibrated");
        out["outsideRegionalIntervals"]=json!(outside);
        out["contrasts"]=json!(tests);
    }
    // Do not rank candidates by sums of incomparable evidence. Retain
    // alternatives unless direct pairwise region contrasts and independent
    // geometric and canonical supports all agree.
    let retained=crate::native_program::value_bytes(&result,ram,0)?;
    let mut available=ram.checked_sub(input).and_then(|n|n.checked_sub(retained))
        .and_then(|n|n.checked_sub(interval_bytes)).ok_or("E_RESOURCE_EXHAUSTED: regional evidence")?;
    for i in 0..rows.len(){
        let out=&mut result["comparisons"][i];
        let mut wins=0;let mut losses=0;
        if let Some(pairs)=out["contrasts"].as_array(){
            for pair in pairs{
                let mut pro=0;let mut con=0;
                for cell in pair["regions"].as_array().ok_or("E_TYPE: contrast regions")?{
                    let n=|key:&str|cell[key].as_array().map_or(0,Vec::len);
                    if n("supports")>=2&&n("opposes")==0{pro+=1;}
                    if n("opposes")>=2&&n("supports")==0{con+=1;}
                }
                if pro>=3&&con==0{wins+=1;}
                if con>=3&&pro==0{losses+=1;}
            }
        }
        let aligned=out["alignment"]["rigidPairs"].as_u64().unwrap_or(0)>=3;
        let clash=out["alignment"]["outside"].as_u64().unwrap_or(0)>0;
        let disputed=out["geometry"]["disagreements"].as_u64().unwrap_or(0)>0||
            out["geometry"]["reflected"].as_u64().unwrap_or(0)>0;
        let status=if ranges[i].is_none(){"unknown"}
            else if clash||losses>0{"conflicting"}
            else if disputed{"ambiguous"}
            else if rows.len()>1&&wins==rows.len()-1&&aligned&&out["coverage"]=="within-observed-variation"{
                "supported hypothesis"
            }else{"ambiguous"};
        // Include all alternatives, also those without sufficient views
        // or a usable canonical association. No identity score consumes it.
        // The coverage tables are transient. Count every emitted panel
        // against the same remaining workspace across all roster entries.
        let plan=b.with_memory_cap(available,|b|evidence_plan::plan(rows,i,out,b))?;
        let bytes=crate::native_program::value_bytes(&plan,available,0)?;
        available=available.checked_sub(bytes+2048).ok_or("E_RESOURCE_EXHAUSTED: regional review panels")?;
        out["inspection"]=plan;
        out["hypothesis"]=json!({"state":status,"favors":wins,"opposes":losses,"canonical":false});
    }
    result["original"]=json!(key);
    result["coverageDigest"]=q["survey"]["coverageDigest"].clone();
    result["revision"]=q["expected"].clone();
    b.output(&result)?;Ok(result)
}

// Matching here observes the actual visible result, independent of the
// constraint pass. Missing canonical contacts cannot be offset by color.
pub(crate) fn audit(pixels:&[Rgb],w:usize,h:usize,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let a=parse(row)?;
    let (observed,_)=graph(pixels,w,h,b)?;
    let mapping=align(&a.graph,&observed,b)?;
    let mut missing=0;let mut displacement=0f64;let mut chroma=0f64;
    let mut broken=0;
    for (i,&j) in mapping.iter().enumerate(){
        if !a.stable[i]{continue}
        let Some(j)=j else{missing+=1;continue};
        let r=&a.graph.regions[i];let s=&observed.regions[j];
        chroma=chroma.max((libm::sqrt(dist(r.color,s.color))-a.spread[i]).max(0.));
        for k in 0..2{
            displacement=displacement.max((r.centroid[k]-s.centroid[k]).abs());
        }
    }
    for &[i,j] in &a.graph.contacts{
        if a.stable[i]&&a.stable[j]&&!mapping[i].zip(mapping[j]).is_some_and(|(x,y)|
            observed.contacts.contains(&[x.min(y),x.max(y)])){broken+=1;}
    }
    let geometry=region_geometry::observe(&a,&observed,&mapping,b)?;
    Ok(json!({"geometry":geometry,"missingStableRegions":missing,"lostContacts":broken,
        "maxCenterDrift":displacement,"excessColorDistance":chroma}))
}

/// Compare regions across original projections without assigning body-part
/// names. Require reciprocal assignments and keep directional disagreements.
/// Re-evaluate the *fixed teaching* relations in an independent composition.
/// A different or unobserved region never turns into a negative vote merely
/// because the correspondence could not be established.
fn relation_state(g:&Graph,a:usize,z:usize,relation:&str)->Result<&'static str>{
    let (x,y)=(&g.regions[a],&g.regions[z]);
    if x.area<=0.||y.area<=0.{return Ok("unobserved")}
    let sign=|d:f64,t:f64|if d < -t {"supported"}else if d > t {"opposed"}else{"inconclusive"};
    let luma=|p:Rgb|0.2126*p[0]+0.7152*p[1]+0.0722*p[2];
    Ok(match relation{
        "left"|"above"=>{let axis=usize::from(relation=="above");sign(x.centroid[axis]-y.centroid[axis],
            libm::sqrt(x.variance[axis]+y.variance[axis]).max(1./32.))},
        "touching"=>if g.contacts.contains(&[a.min(z),a.max(z)]){"supported"}else{"opposed"},
        "darker"=>sign(luma(x.color)-luma(y.color),2./255.),
        "smaller"=>if y.area>1.25*x.area{"supported"}else if x.area>1.25*y.area{"opposed"}else{"inconclusive"},
        _=>return Err("E_TYPE: unknown projected scene relation".into()),
    })
}

pub(crate) fn spatial_observations(images:&[Vec<Rgb>],check:Option<&[Rgb]>,b:&mut Budget<'_>)->Result<Value>{
    let mut graphs=Vec::new();
    for image in images{graphs.push(graph(image,32,32,b)?.0);}
    let Some(base)=graphs.first()else{return Ok(Value::Null)};
    let mut maps=vec![(0..base.regions.len()).map(Some).collect::<Vec<_>>()];
    for other in graphs.iter().skip(1){
        let mut forward=align(base,other,b)?;
        let reverse=align(other,base,b)?;
        for (i,pair)in forward.iter_mut().enumerate(){
            if pair.is_some_and(|j|reverse[j]!=Some(i)){*pair=None;}
        }
        maps.push(forward);
    }
    let mut relations=Vec::new();
    for i in 0..base.regions.len(){for j in i+1..base.regions.len(){
        b.branch()?;
        let mut votes:[Vec<usize>;9]=std::array::from_fn(|_|Vec::new());
        for (k,(g,m)) in graphs.iter().zip(&maps).enumerate(){
            let (Some(a),Some(z))=(m[i],m[j])else{continue};
            let (x,y)=(&g.regions[a],&g.regions[z]);
            if x.area<=0.||y.area<=0.{continue}
            for axis in 0..2{
                let d=x.centroid[axis]-y.centroid[axis];
                let spread=libm::sqrt(x.variance[axis]+y.variance[axis]);
                if d.abs()>spread.max(1./32.){votes[2*axis+usize::from(d>0.)].push(k);}
            }
            if g.contacts.contains(&[a.min(z),a.max(z)]){votes[4].push(k);}
            // Code-value luma is an image measurement. It does not imply
            // relative depth, physical illumination or a material identity.
            let luma=|p:Rgb|0.2126*p[0]+0.7152*p[1]+0.0722*p[2];
            let diff=luma(x.color)-luma(y.color);
            if diff.abs()>2./255.{votes[5+usize::from(diff>0.)].push(k);}
            if x.area.max(y.area)>1.25*x.area.min(y.area){votes[7+usize::from(x.area>y.area)].push(k);}
        }
        for (r,indices) in votes.iter().enumerate(){
            if indices.len()<2{continue}
            let (first,second)=if matches!(r,1|3|6|8){(j,i)}else{(i,j)};
            let relation=["left","left","above","above","touching","darker","darker","smaller","smaller"][r];
            relations.push(json!({"from":first,"to":second,"examples":indices,
                "relation":relation,
                "opposingExamples":if r==4{Vec::<usize>::new()}else{votes[if r<4{r^1}else{5+((r-5)^1)}].clone()}}));
        }
    }}
    let independent=if let Some(pixels)=check{
        let (g,_)=graph(pixels,32,32,b)?;
        let mut matched=align(base,&g,b)?;let reverse=align(&g,base,b)?;
        for (i,pair)in matched.iter_mut().enumerate(){if pair.is_some_and(|j|reverse[j]!=Some(i)){*pair=None;}}
        let mut results=Vec::new();
        for row in &relations{
            b.branch()?;
            let a=row["from"].as_u64().ok_or("E_TYPE: relation source")? as usize;
            let z=row["to"].as_u64().ok_or("E_TYPE: relation target")? as usize;
            let relation=row["relation"].as_str().ok_or("E_TYPE: relation")?;
            let state=match(matched[a],matched[z]){
                (Some(a),Some(z))=>relation_state(&g,a,z,relation)?,_=>"unobserved",
            };
            results.push(json!({"from":a,"to":z,"relation":relation,"state":state}));
        }
        let count=|state:&str|results.iter().filter(|r|r["state"]==state).count();
        json!({"correspondence":matched,"supported":count("supported"),"opposed":count("opposed"),
            "inconclusive":count("inconclusive"),"unobserved":count("unobserved"),
            "relations":results,"teachingPatternUnchanged":true,
            "scope":"reciprocal image-region hypotheses; not semantic identities or causal facts"})
    }else{Value::Null};
    Ok(json!({"regions":base.regions,"correspondence":maps,"patterns":relations,"independentComparison":independent}))
}

#[cfg(test)]
mod scene_relation_tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;
    fn scene(invert:bool)->Vec<Rgb>{
        (0..32*32).map(|i|{
            let x=i%32;let y=i/32;
            let first=x>=3&&x<10&&y>=10&&y<18;
            let second=x>=21&&x<28&&y>=10&&y<18;
            if first {if invert{[0.8,0.1,0.1]}else{[0.05,0.1,0.85]}}
            else if second{if invert{[0.05,0.1,0.85]}else{[0.8,0.1,0.1]}}else{[0.45;3]}
        }).collect()
    }
    #[test]
    fn comparison_keeps_the_teaching_graph_and_real_independent_votes()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let teaching=vec![scene(false),scene(false)];
        let without=spatial_observations(&teaching,None,&mut b)?;
        let with=spatial_observations(&teaching,Some(&scene(true)),&mut b)?;
        assert_eq!(without["patterns"],with["patterns"]);
        assert_eq!(without["correspondence"],with["correspondence"]);
        assert_eq!(with["independentComparison"]["relations"].as_array().unwrap().len(),without["patterns"].as_array().unwrap().len());
        assert!(with["independentComparison"]["relations"].as_array().unwrap().iter().any(|r|r["state"]=="opposed"));
        Ok(())
    }
}
