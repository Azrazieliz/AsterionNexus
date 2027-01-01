//! The exact owned Theme may expose image-plane observations in its solved
//! native scene. Use those actual bounds, visual anchors and relationships in
//! ordinary Artwork review and refinement; never infer a swatch or a semantic
//! role from a title. These are raster witnesses, not proof of artistic quality.
use super::{Budget,Result,Value,json};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
const SCHEMA:&str="asterion.theme-raster-observation/1";
#[path="theme_light_field.rs"] mod light_field;
pub(super) use light_field::{correction as light_correction,LIGHT_FIELD};
#[path="theme_axis_layout.rs"] mod axis_layout;
pub(super) use axis_layout::{correction as axis_correction,AXIS_LAYOUT};
#[path="theme_regional_style.rs"]mod regional_style;
pub(super) use regional_style::{correction as style_correction,STYLE_FIELD};
type Rgb=[f64;3];
#[derive(Clone)]struct Region{id:String,identity:Option<String>,bounds:[f64;4],swatch:Option<Rgb>,tolerance:f64,geometry_tolerance:f64,plane:bool}
#[derive(Clone)]struct Relation{id:String,kind:String,from:usize,to:usize,at:Option<usize>,range:[f64;2],strength:f64,preferred:Option<f64>,source_interval:Option<[f64;2]>}
struct Projection{regions:Vec<Region>,relations:Vec<Relation>,authority:Value}
fn bounds(value:&Value)->Option<[f64;4]>{
    let rows=value.as_array().filter(|v|v.len()==4)?;let mut result=[0.;4];
    for (out,v) in result.iter_mut().zip(rows){*out=v.as_f64().filter(|n|n.is_finite()&&(0.0..=1.0).contains(n))?;}
    (result[0]<result[2]&&result[1]<result[3]).then_some(result)
}
fn rgb(value:&Value)->Option<Rgb>{
    let text=value.as_str().map(|v|v.strip_prefix('#').unwrap_or(v))?.as_bytes();
    if text.len()!=6||!text.iter().all(u8::is_ascii_hexdigit){return None;}
    let text=std::str::from_utf8(text).ok()?;let mut out=[0.;3];
    for c in 0..3{out[c]=u8::from_str_radix(&text[c*2..c*2+2],16).ok()?as f64/255.;}Some(out)
}
fn scalar(row:&Value,key:&str,default:f64)->Option<f64>{
    if row[key].is_null(){Some(default)}else{row[key].as_f64().filter(|v|v.is_finite())}
}
fn projection(construction:&Value,knowledge:&Value)->Option<Projection>{
    let authority=&construction["themeAuthority"];let source=&construction["themeRasterSource"];
    if authority["profile"]!="K03"||["namespace","revision","sha256","version","constructionDigest"].iter().any(|key|authority[*key].as_str().is_none_or(str::is_empty))||source["schema"]!=SCHEMA{return None;}
    for key in ["revision","sha256","manifestChunk","constructionDigest","projectionSha256"]{
        let digest=authority[key].as_str()?;if digest.len()!=64||!digest.bytes().all(|v|v.is_ascii_digit()||(b'a'..=b'f').contains(&v)){return None;}
    }
    let wire=construction["themeRasterWire"].as_str()?;
    if format!("{:x}",Sha256::digest(wire.as_bytes()))!=authority["projectionSha256"].as_str()?||
        serde_json::from_str::<Value>(wire).ok().as_ref()!=Some(source){return None;}
    if knowledge.as_array().is_some_and(|rows|rows.iter().any(|row|row["profile"]=="K03"&&
        ["namespace","revision","sha256","manifestChunk"].iter().any(|key|row[*key]!=authority[*key]))){return None;}
    let actual=&construction["scene"]["artworkObservation"];
    let style=construction["styleAuthority"].is_object()||construction["styleRules"].is_object()||
        knowledge.as_array().is_some_and(|v|v.iter().any(|r|r["profile"]=="K04"&&r["strength"].as_f64().is_some_and(|n|n>0.)));
    // The solved Theme declaration is the source of all geometry and
    // relations; a Style may provide different observation colors, never
    // overwrite the original authored layout or meaning.
    if !style&&actual!=source{return None;}
    let styled_anchors=if actual["schema"]==SCHEMA&&actual["relations"]==source["relations"]{
        let same=actual["regions"].as_array().zip(source["regions"].as_array()).is_some_and(|(a,z)|a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|
            ["id","characterIdentity","bounds","scope","geometryTolerance"].iter().all(|key|a[*key]==z[*key])));
        same.then_some(&actual["regions"])
    }else{None};
    let numeric_style=knowledge.as_array().is_some_and(|v|v.iter().any(|r|r["model"]["kind"]=="Tone"&&r["strength"].as_f64().is_some_and(|n|n>0.)));
    let mut regions=Vec::new();let mut ids=BTreeMap::<String,usize>::new();
    for (index,row) in source["regions"].as_array()?.iter().enumerate(){
        let id=row["id"].as_str().filter(|v|!v.is_empty())?.to_owned();
        if ids.insert(id.clone(),regions.len()).is_some(){return None;}
        let scope=row["scope"].as_str().unwrap_or("visible-region");
        if !matches!(scope,"visible-region"|"image-plane"){return None;}
        let tolerance=scalar(row,"colorTolerance",0.28)?;let geometry_tolerance=scalar(row,"geometryTolerance",0.)?;
        if !(0.0..=libm::sqrt(3.)).contains(&tolerance)||!(0.0..=1.).contains(&geometry_tolerance){return None;}
        let anchor=if !style||row["swatchInvariant"]==true{rgb(&row["swatch"])}else if !numeric_style{
            // An independently applied native style may expose its actual
            // transformed visual anchor. The geometry/relations must match.
            styled_anchors.and_then(|rows|rows.get(index)).filter(|other|other["swatch"]!=row["swatch"]).and_then(|r|rgb(&r["swatch"]))
        }else{None};
        regions.push(Region{id,identity:row["characterIdentity"].as_str().filter(|v|!v.is_empty()).map(str::to_owned),bounds:bounds(&row["bounds"])?,swatch:anchor,tolerance,geometry_tolerance,plane:scope=="image-plane"});
    }
    let mut relations=Vec::new();let mut unique=BTreeSet::new();
    for row in source["relations"].as_array()?{
        let id=row["id"].as_str().filter(|v|!v.is_empty())?.to_owned();if !unique.insert(id.clone()){return None;}
        let kind=row["kind"].as_str()?.to_owned();let from=*ids.get(row["from"].as_str()?)?;let to=*ids.get(row["to"].as_str()?)?;
        if from==to{return None;}
        let at=if matches!(kind.as_str(),"interpolate-x"|"interpolate-y"){
            let target=*ids.get(row["at"].as_str()?)?;if target==from||target==to{return None}Some(target)
        }else{None};
        if kind=="larger-aperture"&&row["areaMetric"]!="projected-aperture-area"{return None;}
        let range=if kind=="light-ratio"{
            let range=row["ratio"].as_array().filter(|r|r.len()==2)?;
            let a=range[0].as_f64().filter(|v|v.is_finite()&&*v>=0.)?;let z=range[1].as_f64().filter(|v|v.is_finite()&&*v>=a)?;[a,z]
        }else if at.is_some(){
            let offset=row["maximumOffset"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v))?;
            let fraction=row["fraction"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v))?;[offset,fraction]
        }else if matches!(kind.as_str(),"align-x"|"align-y"|"mirror-x"|"mirror-y"){
            let offset=row["maximumOffset"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v))?;
            let axis=if matches!(kind.as_str(),"mirror-x"|"mirror-y"){
                row["axisPosition"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.).contains(v))?
            }else{0.};[offset,axis]
        }else{let default=if matches!(kind.as_str(),"focus"|"larger"|"larger-aperture"){1.}else{0.};let x=scalar(row,"minimum",default)?;if x<0.{return None;}[x,0.]};
        let strength=scalar(row,"strength",1.)?;if !(0.0..=1.).contains(&strength){return None;}
        let preferred=if row.get("learnedPreferredRatio").is_some(){
            if kind!="light-ratio"||!regions[from].plane||!regions[to].plane{return None;}
            Some(row["learnedPreferredRatio"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v>=range[0]&&*v<=range[1])?)
        }else{None};
        let source_interval=if let Some(interval)=row.get("sourceSpatialInterval"){
            if row["sourceEvidence"]!="conditionally-supported-independent-original-layout"||regions[from].plane||regions[to].plane{return None}
            let v=interval.as_array().filter(|v|v.len()==2)?;let lo=v[0].as_f64()?;let hi=v[1].as_f64()?;
            if hi<=lo||!hi.is_finite()||lo!=range[0]||
                !(matches!(kind.as_str(),"left"|"above")&&row["sourceSpatialMetric"]=="projected-aperture-center-separation"&&hi<=1.||
                    kind=="larger-aperture"&&row["sourceSpatialMetric"]=="projected-aperture-area-ratio"&&lo>1.){return None}
            Some([lo,hi])
        }else{None};
        relations.push(Relation{id,kind,from,to,at,range,strength,preferred,source_interval});
    }
    Some(Projection{regions,relations,authority:authority.clone()})
}
fn admit(construction:&Value,b:&mut Budget<'_>)->Result<()> {
    if let Some(projection)=construction.get("themeRasterSource"){
        let extent=crate::native_program::value_bytes(projection,b.limits.memory_bytes,0)?.checked_add(construction["themeRasterWire"].as_str().map_or(0,|v|v.len()as u64)).ok_or("E_LIMIT: Theme projection wire")?;
        let rows=projection["regions"].as_array().map_or(0,Vec::len).checked_add(projection["relations"].as_array().map_or(0,Vec::len))
            .ok_or("E_LIMIT: Theme raster observation roster")? as u64;
        if extent.checked_mul(3).and_then(|v|v.checked_add(rows.checked_mul(512)?)).is_none_or(|v|v>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: exact Theme observation declaration".into());
        }
        b.charge(extent.saturating_add(rows.saturating_mul(128)),0)?;
    }Ok(())
}
/// A visible overlap may only use an actual signed K03 region that binds
/// the exact K01 identity and exposes a colour anchor valid in the chosen
/// K04 style. No binding is inferred from region names or owner order.
pub(super) struct SubjectSwatch{pub identity:String,pub bounds:[f64;4],pub color:Rgb,pub tolerance2:f64}
pub(super) fn subject_swatches(construction:&Value,knowledge:&Value,b:&mut Budget<'_>)->Result<Vec<SubjectSwatch>>{
    admit(construction,b)?;
    let Some(plan)=projection(construction,knowledge)else{return Ok(Vec::new());};
    Ok(plan.regions.into_iter().filter_map(|row|{
        if row.plane{return None;}
        Some(SubjectSwatch{identity:row.identity?,bounds:row.bounds,color:row.swatch?,tolerance2:row.tolerance*row.tolerance})
    }).collect())
}
/// Focus is an authored direction of fine-detail allocation. It does not
/// establish physical sharpness, visual identity, or artistic acceptance.
/// Use a joint hierarchy rather than independently adding contradictory
/// circular boosts for every pair.
#[derive(Clone,Debug)]
pub(super) struct FocusField{regions:Vec<([f64;4],f64)>}
impl FocusField{
    pub(super) fn len(&self)->usize{self.regions.len()}
    pub(super) fn bias(&self,x:f64,y:f64)->f64{
        let mut numerator=0.;let mut mass=0.;
        for &(r,gain) in &self.regions{
            // Use the actual authored aspect ratio. Fine-detail influence
            // follows a long narrow form rather than bleeding into an equal
            // area circular patch. The field is continuous across tiles.
            let dx=2.*(x-(r[0]+r[2])*0.5)/(r[2]-r[0]);
            let dy=2.*(y-(r[1]+r[3])*0.5)/(r[3]-r[1]);
            let weight=1./(1.+dx*dx+dy*dy);numerator+=weight*gain;mass+=weight;
        }
        numerator/mass.max(1.)
    }
}
fn focus_hierarchy(plan:&Projection,b:&mut Budget<'_>)->Result<FocusField>{
    let count=plan.regions.len();
    let memory=(count as u64).checked_mul(768).and_then(|n|n.checked_add((plan.relations.len()as u64).checked_mul(160)?))
        .ok_or("E_LIMIT: authored focus hierarchy workspace")?;
    if memory>b.limits.memory_bytes{return Ok(FocusField{regions:Vec::new()})}
    let mut edges=BTreeMap::<(usize,usize),f64>::new();
    for relation in &plan.relations{
        b.charge(32,0)?;
        if relation.kind!="focus"||relation.strength<=0.||relation.range[0]<=0.{continue}
        // A directional focus with minimum 1 still allocates more fine
        // detail to the focus role; stronger exact ratios increase the
        // requested contrast smoothly. This is a guidance target, never a
        // claim that raster edge energy already meets the authored ratio.
        let contrast=libm::log1p(relation.range[0])*relation.strength;
        if !contrast.is_finite(){continue}
        edges.entry((relation.to,relation.from)).and_modify(|old|*old=old.max(contrast)).or_insert(contrast);
    }
    if edges.is_empty(){return Ok(FocusField{regions:Vec::new()})}
    let mut forward=vec![Vec::<usize>::new();count];let mut reverse=forward.clone();
    for &(a,z) in edges.keys(){forward[a].push(z);reverse[z].push(a);}
    // Strongly connected authored roles have no strict feasible hierarchy.
    // Collapse them into one equally weighted group rather than making the
    // result depend on relation order or silently inventing a winner.
    let mut seen=vec![false;count];let mut order=Vec::with_capacity(count);
    for start in 0..count{
        if seen[start]{continue}
        seen[start]=true;let mut stack=vec![(start,0usize)];
        while let Some((node,cursor))=stack.last_mut(){
            b.charge(8,0)?;
            if *cursor==forward[*node].len(){order.push(*node);stack.pop();continue}
            let next=forward[*node][*cursor];*cursor+=1;
            if !seen[next]{seen[next]=true;stack.push((next,0));}
        }
    }
    let mut group=vec![usize::MAX;count];let mut groups=0usize;
    for &start in order.iter().rev(){
        if group[start]!=usize::MAX{continue}
        group[start]=groups;let mut stack=vec![start];
        while let Some(node)=stack.pop(){for &next in &reverse[node]{
            b.charge(8,0)?;if group[next]==usize::MAX{group[next]=groups;stack.push(next);}
        }}groups+=1;
    }
    let mut dag=BTreeMap::<(usize,usize),f64>::new();
    for ((a,z),w) in edges{let(a,z)=(group[a],group[z]);if a!=z{dag.entry((a,z)).and_modify(|old|*old=old.max(w)).or_insert(w);}}
    let mut outgoing=vec![Vec::<(usize,f64)>::new();groups];let mut incident=vec![Vec::<usize>::new();groups];let mut incoming=vec![0usize;groups];
    for ((a,z),w) in dag{outgoing[a].push((z,w));incoming[z]+=1;incident[a].push(z);incident[z].push(a);}
    let mut pending=(0..groups).filter(|&i|incoming[i]==0).collect::<BTreeSet<_>>();let mut score=vec![0f64;groups];
    while let Some(a)=pending.pop_first(){for &(z,w) in &outgoing[a]{b.charge(16,0)?;
        score[z]=score[z].max(score[a]+w);incoming[z]-=1;if incoming[z]==0{pending.insert(z);}
    }}
    let mut mass=vec![0.;groups];
    for(i,r)in plan.regions.iter().enumerate(){mass[group[i]]+=(r.bounds[2]-r.bounds[0])*(r.bounds[3]-r.bounds[1]);}
    let mut gain=vec![0f64;groups];let mut used=vec![false;groups];
    for i in 0..groups{
        if used[i]||incident[i].is_empty(){continue}
        let mut connected=vec![i];used[i]=true;let mut cursor=0;
        while cursor<connected.len(){let a=connected[cursor];cursor+=1;for &z in &incident[a]{b.charge(8,0)?;if !used[z]{used[z]=true;connected.push(z);}}}
        let low=connected.iter().map(|&n|score[n]).fold(f64::INFINITY,f64::min);
        let high=connected.iter().map(|&n|score[n]).fold(f64::NEG_INFINITY,f64::max);
        let span=high-low;if span<=1e-12||!span.is_finite(){continue}
        // Fit the requested ordering to the existing producer's actual
        // detail-gain interval, keeping spatially weighted mean near the
        // incumbent 0.5. No new acceptance threshold or resolution cap.
        let factor=(libm::log(0.74/0.24)/span).min(1.);
        let weights=connected.iter().map(|&n|mass[n]).sum::<f64>();
        let mean=connected.iter().map(|&n|mass[n]*libm::exp((score[n]-high)*factor)).sum::<f64>()/weights;
        let upper=0.74;let lower=0.24/libm::exp(-span*factor);
        let scale=(0.5/mean).clamp(lower.min(upper),upper);
        for n in connected{gain[n]=scale*libm::exp((score[n]-high)*factor)-0.5;}
    }
    Ok(FocusField{regions:plan.regions.iter().enumerate().filter_map(|(i,r)|{
        let g=gain[group[i]];(g.abs()>1e-12).then_some((r.bounds,g))
    }).collect()})
}
pub(super) fn focus(construction:&Value,knowledge:&Value,b:&mut Budget<'_>)->Result<FocusField>{
    admit(construction,b)?;let Some(plan)=projection(construction,knowledge)else{return Ok(FocusField{regions:Vec::new()})};
    focus_hierarchy(&plan,b)
}
#[derive(Clone,Default)]struct Moment{n:usize,bounds:[usize;4],luma:f64,edge:f64,center:[f64;2]}
impl Moment{
    fn add(&mut self,i:usize,p:Rgb,edge:f64,w:usize){let x=i%w;let y=i/w;
        if self.n==0{self.bounds=[x,y,x+1,y+1];}else{self.bounds[0]=self.bounds[0].min(x);self.bounds[1]=self.bounds[1].min(y);self.bounds[2]=self.bounds[2].max(x+1);self.bounds[3]=self.bounds[3].max(y+1);}
        self.n+=1;self.luma+=0.2126*p[0]+0.7152*p[1]+0.0722*p[2];self.edge+=edge;self.center[0]+=x as f64+0.5;self.center[1]+=y as f64+0.5;
    }
    fn normalized(&self,w:usize,h:usize)->[f64;4]{[self.bounds[0]as f64/w as f64,self.bounds[1]as f64/h as f64,self.bounds[2]as f64/w as f64,self.bounds[3]as f64/h as f64]}
    fn center(&self,w:usize,h:usize)->[f64;2]{[self.center[0]/self.n as f64/w as f64,self.center[1]/self.n as f64/h as f64]}
    fn aperture_area(&self,total:usize)->f64{
        // The independently observed connected component's bounding area,
        // not the signed requested bounds and not its occupied-pixel count.
        (self.bounds[2]-self.bounds[0])as f64*(self.bounds[3]-self.bounds[1])as f64/total as f64
    }
    fn luma(&self)->f64{self.luma/self.n as f64}
    fn detail(&self)->f64{self.edge/self.n as f64}
}
fn key(id:&str)->String{id.replace('~',"~0").replace('/',"~1")}
fn dist(x:Rgb,y:Rgb)->f64{(0..3).map(|c|(x[c]-y[c]).powi(2)).sum::<f64>()}
fn neighbours(i:usize,w:usize,n:usize)->[usize;4]{[if i%w>0{i-1}else{i},if i%w+1<w{i+1}else{i},if i>=w{i-w}else{i},if i+w<n{i+w}else{i}]}
/// Locate independently attributable connected visible support using
/// the actual signed K03/K04 swatch semantics. Every color rival remains
/// in the comparison, so another subject cannot be absorbed by lighting.
fn visible_ownership(plan:&Projection,pixels:&[Rgb],rgba:&[u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<(Vec<usize>,Vec<bool>,Vec<Vec<usize>>)>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: Theme visible support extent")?;
    if pixels.len()!=n||rgba.len()!=n.checked_mul(4).ok_or("E_LIMIT: Theme visible support bytes")?{return Err("E_SHAPE: Theme visible support raster".into());}
    let unbound=plan.regions.len();let mut labels=vec![unbound;n];
    let anchors=plan.regions.iter().enumerate().filter_map(|(i,r)|if r.plane{None}else{r.swatch.map(|c|(i,c,r.tolerance*r.tolerance))}).collect::<Vec<_>>();
    b.charge((n as u64).checked_mul(anchors.len()as u64*40+24).ok_or("E_LIMIT: Theme observable region work")?,0)?;
    for (i,p) in pixels.iter().enumerate(){
        if i%1024==0{b.check()?;}if rgba[4*i+3]<128{continue;}
        let mut best=None::<(usize,f64)>;let mut runner=f64::INFINITY;
        for &(index,color,tolerance) in &anchors{let d=dist(*p,color);if d>tolerance{continue;}
            if best.is_none_or(|(_,old)|d<old){runner=best.map_or(runner,|(_,n)|n);best=Some((index,d));}else{runner=runner.min(d);}}
        if let Some((index,d))=best{if runner-d>1e-12{labels[i]=index;}}
    }
    let mut visited=vec![false;n];let mut owner=vec![unbound;n];let mut max_parts=vec![Vec::<usize>::new();unbound];let mut second=vec![0usize;unbound];
    for i in 0..n{let label=labels[i];if label==unbound||visited[i]{continue;}let mut queue=vec![i];visited[i]=true;let mut pos=0;
        while pos<queue.len(){if pos%1024==0{b.check()?;}for j in neighbours(queue[pos],w,n){if !visited[j]&&labels[j]==label{visited[j]=true;queue.push(j);}}pos+=1;}
        if queue.len()>max_parts[label].len(){std::mem::swap(&mut queue,&mut max_parts[label]);}second[label]=second[label].max(queue.len());
    }
    let mut ambiguous=vec![false;unbound];
    for index in 0..unbound{
        let part=&max_parts[index];ambiguous[index]=!part.is_empty()&&second[index]*2>=part.len();
        if !ambiguous[index]{for &i in part{owner[i]=index;}}
    }
    Ok((owner,ambiguous,max_parts))
}
pub(super) fn observe(construction:&Value,knowledge:&Value,pixels:&[Rgb],edge:&[f64],rgba:&[u8],w:usize,h:usize,
    errors:&mut BTreeMap<String,f64>,b:&mut Budget<'_>)->Result<Value>{
    admit(construction,b)?;let supplied=construction["themeRasterSource"].is_object();let Some(plan)=projection(construction,knowledge)else{
        return Ok(if supplied{json!({"state":"unresolved-authored-projection","qualityAccepted":false})}else{Value::Null});
    };
    let n=w.checked_mul(h).ok_or("E_LIMIT: Theme observation extent")?;
    if pixels.len()!=n||edge.len()!=n||rgba.len()!=n.checked_mul(4).ok_or("E_LIMIT: Theme RGBA extent")?{return Err("E_SHAPE: Theme original raster observation".into());}
    let unbound=plan.regions.len();let (owner,ambiguous,max_parts)=visible_ownership(&plan,pixels,rgba,w,h,b)?;
    let mut moments=vec![Moment::default();unbound];let mut plane_luma=vec![0f64;unbound];let mut observations=Vec::new();
    for (index,region) in plan.regions.iter().enumerate(){
        if region.plane{
            let [x,y,z,t]=region.bounds;let [left,top,right,bottom]=[(x*w as f64).floor()as usize,(y*h as f64).floor()as usize,(z*w as f64).ceil()as usize,(t*h as f64).ceil()as usize];
            for yy in top..bottom.min(h){b.charge((right-left)as u64*40,0)?;for xx in left..right.min(w){let i=yy*w+xx;if rgba[4*i+3]>=128{moments[index].add(i,pixels[i],edge[i],w);plane_luma[index]+=(0.2126*rgba[4*i]as f64+0.7152*rgba[4*i+1]as f64+0.0722*rgba[4*i+2]as f64)/255.;}}}
        }else if region.swatch.is_some(){
            if !ambiguous[index]{for &i in &max_parts[index]{moments[index].add(i,pixels[i],edge[i],w);}}
            // Color attribution only when the actual visual anchor is
            // meaningful in this selected style. Missing support stays an
            // explicit observation frontier, not a successful match.
            errors.insert(format!("relation/theme/region-coverage/{}",key(&region.id)),if moments[index].n==0{1.}else{0.});
            if moments[index].n>0{let actual=moments[index].normalized(w,h);
                let residual=(0..4).map(|k|(actual[k]-region.bounds[k]).abs()).fold(0.,f64::max);
                errors.insert(format!("shape/theme/{}",key(&region.id)),(residual-region.geometry_tolerance).max(0.));}
        }
        let m=&moments[index];observations.push(json!({"id":region.id,"scope":if region.plane{"authored-image-plane"}else{"independently-located-visible-region"},
            "state":if ambiguous[index]{"ambiguous"}else if m.n>0{"observed"}else if region.swatch.is_none()&&!region.plane{"no-style-compatible-anchor"}else{"unobserved"},
            "pixels":m.n,"bounds":if m.n>0{json!(m.normalized(w,h))}else{Value::Null},
            "luminance":if m.n>0{json!(m.luma())}else{Value::Null},"edgeEnergy":if m.n>0{json!(m.detail())}else{Value::Null}}));
    }
    let mut contacts=BTreeSet::new();for (i,&label) in owner.iter().enumerate(){if label==unbound{continue;}for j in neighbours(i,w,n){if owner[j]!=unbound&&owner[j]!=label{contacts.insert((label,owner[j]));}}}
    let mut relationships=Vec::new();for relation in &plan.relations{
        b.charge(128,0)?;let a=&moments[relation.from];let z=&moments[relation.to];let visible=!plan.regions[relation.from].plane&&!plan.regions[relation.to].plane&&relation.at.is_none_or(|i|!plan.regions[i].plane);
        let eligible=matches!(relation.kind.as_str(),"focus"|"light-ratio")||visible&&matches!(relation.kind.as_str(),"left"|"above"|"separate-x"|"separate-y"|"larger"|"larger-aperture"|"touch"|"inside-bounds"|"align-x"|"align-y"|"mirror-x"|"mirror-y"|"interpolate-x"|"interpolate-y");
        let anchored=[relation.from,relation.to].into_iter().chain(relation.at).all(|i|plan.regions[i].plane||plan.regions[i].swatch.is_some());
        let residual=if !eligible||!anchored||a.n==0||z.n==0{None}else if let Some([lo,hi])=relation.source_interval{
            if relation.kind=="larger-aperture"{let x=a.aperture_area(n);let y=z.aperture_area(n);Some((lo*y-x).max(x-hi*y).clamp(0.,1.))}
            else{let axis=usize::from(relation.kind=="above");let gap=centre(z.normalized(w,h))[axis]-centre(a.normalized(w,h))[axis];
                Some((lo-gap).max(gap-hi).max(0.))}
        }else{match relation.kind.as_str(){
            "left"=>Some((a.center(w,h)[0]+relation.range[0]-z.center(w,h)[0]).max(0.)),
            "above"=>Some((a.center(w,h)[1]+relation.range[0]-z.center(w,h)[1]).max(0.)),
            "separate-x"|"separate-y"=>{
                let k=if relation.kind=="separate-x"{0}else{1};
                // Measure actual independently attributable visible
                // boundaries, not the requested center placement or a
                // hypothetical physical gap.
                Some((a.normalized(w,h)[k+2]+relation.range[0]-z.normalized(w,h)[k]).max(0.))
            },
            "interpolate-x"|"interpolate-y"=>{
                let k=if relation.kind=="interpolate-x"{0}else{1};
                let target=&moments[relation.at.unwrap()];
                if target.n==0{None}else{
                    let ca=centre(a.normalized(w,h))[k];let cz=centre(z.normalized(w,h))[k];
                    let ct=centre(target.normalized(w,h))[k];let f=relation.range[1];
                    Some(((ct-((1.-f)*ca+f*cz)).abs()-relation.range[0]).max(0.))
                }
            },
            "align-x"|"align-y"|"mirror-x"|"mirror-y"=>{
                let kind=relation.kind.as_str();
                let k=if matches!(kind,"align-x"|"mirror-x"){0}else{1};
                let ca=centre(a.normalized(w,h))[k];let cz=centre(z.normalized(w,h))[k];
                let delta=if matches!(kind,"mirror-x"|"mirror-y"){(ca+cz-2.*relation.range[1]).abs()}else{(ca-cz).abs()};
                Some((delta-relation.range[0]).max(0.))
            },
            "larger"=>Some((relation.range[0]*(z.n as f64/n as f64)-a.n as f64/n as f64).clamp(0.,1.)),
            "larger-aperture"=>Some((relation.range[0]*z.aperture_area(n)-a.aperture_area(n)).clamp(0.,1.)),
            "touch"=>Some(if contacts.contains(&(relation.from,relation.to)){0.}else{1.}),
            "inside-bounds"=>{let [x,y,u,v]=a.normalized(w,h);let [l,t,r,d]=z.normalized(w,h);Some((l-x).max(t-y).max(u-r).max(v-d).max(0.))},
            "focus"=>Some((relation.range[0]*z.detail()-a.detail()).max(0.)),
            "light-ratio"=>{let u=a.luma();let v=z.luma();if u.max(v)<=1e-12{None}else{Some(((relation.range[0]*v-u).max(u-relation.range[1]*v).max(0.)/u.max(v)).min(1.))}},
            _=>None,
        }};
        if eligible&&anchored{errors.insert(format!("relation/theme/{}/unresolved",key(&relation.id)),if residual.is_some(){0.}else{1.});}
        if let Some(value)=residual{errors.insert(format!("relation/theme/{}",key(&relation.id)),value*relation.strength);}
        let mut witness=json!({"id":relation.id,"kind":relation.kind,"from":plan.regions[relation.from].id,"to":plan.regions[relation.to].id,
            "state":if residual.is_some(){"measured"}else{"unresolved"},"rasterResidual":residual});
        if let Some(target)=relation.preferred{
            let x=if a.n>0{plane_luma[relation.from]/a.n as f64}else{0.};let y=if z.n>0{plane_luma[relation.to]/z.n as f64}else{0.};
            let measured=(x>0.&&y>0.).then(||libm::log((x/y)/target).abs());
            errors.insert(format!("relation/theme/{}/learned-light-target/unresolved",key(&relation.id)),if measured.is_some(){0.}else{1.});
            if let Some(residual)=measured{errors.insert(format!("relation/theme/{}/learned-light-target",key(&relation.id)),residual*relation.strength);}
            witness["learnedPreferredRatio"]=json!(target);witness["learnedTargetResidual"]=json!(measured);
        }
        if let Some(interval)=relation.source_interval{witness["sourceSpatialInterval"]=json!(interval);
            if residual.is_some()&&relation.kind!="larger-aperture"{let axis=usize::from(relation.kind=="above");
                witness["actualApertureCenterSeparation"]=json!(centre(z.normalized(w,h))[axis]-centre(a.normalized(w,h))[axis]);}}
        if relation.kind=="larger-aperture"{
            witness["areaMetric"]=json!("projected-aperture-area");
            if residual.is_some(){witness["actualNormalizedApertureAreas"]=json!([a.aperture_area(n),z.aperture_area(n)]);}
        }
        if let Some(at)=relation.at{witness["at"]=json!(plan.regions[at].id);}
        relationships.push(witness);
    }
    Ok(json!({"schema":SCHEMA,"source":plan.authority,"regions":observations,"relations":relationships,
        "scope":"actual-raster-observation; not identity, physical radiance or artistic certification","qualityAccepted":false}))
}

pub(super) const REGISTRATION:&str="asterion.artwork-observed-scene-similarity/1";
#[derive(Clone,Copy)]struct Anchor{actual:[f64;4],target:[f64;4],tolerance:f64}
fn centre(r:[f64;4])->[f64;2]{[(r[0]+r[2])*0.5,(r[1]+r[3])*0.5]}
fn similarity(anchors:&[Anchor],excluded:Option<usize>,resolution:[usize;2])->Option<[f64;3]>{
    let points=anchors.iter().enumerate().filter(|(i,_)|Some(*i)!=excluded).map(|(_,a)| (centre(a.actual),centre(a.target))).collect::<Vec<_>>();
    if points.len()<2{return None}let n=points.len()as f64;
    let mut x=[0.;2];let mut y=[0.;2];
    for(a,z)in &points{for k in 0..2{x[k]+=a[k]/n;y[k]+=z[k]/n;}}
    let unit=[resolution[0]as f64,resolution[1]as f64];
    let(mut numerator,mut denominator)=(0.,0.);
    for(a,z)in &points{for k in 0..2{let u=(a[k]-x[k])*unit[k];numerator+=u*(z[k]-y[k])*unit[k];denominator+=u*u;}}
    // A resolvable projection must have separated independent observations.
    if denominator<1.{return None}
    let scale=numerator/denominator;let shift=[y[0]-scale*x[0],y[1]-scale*x[1]];
    (scale.is_finite()&&scale>0.&&shift.iter().all(|v|v.is_finite())).then_some([scale,shift[0],shift[1]])
}
fn transformed(r:[f64;4],t:[f64;3])->[f64;4]{[r[0]*t[0]+t[1],r[1]*t[0]+t[2],r[2]*t[0]+t[1],r[3]*t[0]+t[2]]}
fn residual(a:Anchor,t:[f64;3],quantum:f64)->f64{
    let z=transformed(a.actual,t);((0..4).map(|k|(z[k]-a.target[k]).abs()).fold(0.,f64::max)-a.tolerance-quantum).max(0.)
}
/// Independently omitted anchors must agree with a single nonreflecting
/// global camera-like correction. A local pose discrepancy is not grounds
/// to reposition a Character, nor can one anchor authorize the transform.
fn supported_similarity(anchors:&[Anchor],resolution:[usize;2],b:&mut Budget<'_>)->Result<Option<[f64;3]>>{
    if anchors.len()<3||resolution.contains(&0){return Ok(None)}
    b.charge((anchors.len()as u64).checked_mul(anchors.len()as u64).and_then(|n|n.checked_mul(64)).ok_or("E_LIMIT: actual scene anchor registration")?,0)?;
    let quantum=1./resolution[0].min(resolution[1])as f64;
    for (i,a) in anchors.iter().enumerate(){
        b.check()?;let Some(held)=similarity(anchors,Some(i),resolution)else{return Ok(None)};
        let r=centre(transformed(a.actual,held));let target=centre(a.target);
        if (r[0]-target[0]).abs().max((r[1]-target[1]).abs())>a.tolerance+quantum{return Ok(None)}
    }
    let Some(t)=similarity(anchors,None,resolution)else{return Ok(None)};
    let mut improved=false;
    for &a in anchors{
        let r=transformed(a.actual,t);
        if r.iter().any(|v|!(-quantum..=1.+quantum).contains(v)){return Ok(None)}
        let old=residual(a,[1.,0.,0.],quantum);let new=residual(a,t,quantum);
        if new>old+1e-12{return Ok(None)}improved|=old-new>quantum;
    }
    Ok(improved.then_some(t))
}
/// Reproject the prior *generated* whole scene only as a learned source
/// hypothesis. No raw pixels are returned as the new production result.
pub(super) fn register_projection(construction:&Value,knowledge:&Value,raw:&[u8],u:usize,v:usize,fit:[usize;4],b:&mut Budget<'_>)->Result<Option<(Vec<u8>,Value)>>{
    admit(construction,b)?;let Some(plan)=projection(construction,knowledge)else{return Ok(None)};
    let [left,top,fw,fh]=fit;
    let n=fw.checked_mul(fh).ok_or("E_LIMIT: actual scene observation area")?;
    if [u,v,fw,fh].contains(&0)||left.checked_add(fw).is_none_or(|x|x>u)||top.checked_add(fh).is_none_or(|y|y>v)||
        u.checked_mul(v).and_then(|a|a.checked_mul(4))!=Some(raw.len()){return Err("E_SHAPE: actual registered scene source".into())}
    let mut cropped=Vec::with_capacity(n*4);
    for y in top..top+fh{b.check()?;cropped.extend_from_slice(&raw[(y*u+left)*4..(y*u+left+fw)*4]);}
    let pixels=cropped.chunks_exact(4).map(|r|[r[0]as f64/255.,r[1]as f64/255.,r[2]as f64/255.]).collect::<Vec<_>>();
    let mut errors=BTreeMap::new();let observed=observe(construction,knowledge,&pixels,&vec![0.;n],&cropped,fw,fh,&mut errors,b)?;
    let mut anchors=Vec::new();let mut evidence=Vec::new();
    for (source,row) in plan.regions.iter().zip(observed["regions"].as_array().into_iter().flatten()){
        if source.plane||source.swatch.is_none()||row["state"]!="observed"||row["id"]!=source.id{continue}
        let Some(actual)=bounds(&row["bounds"])else{continue};
        anchors.push(Anchor{actual,target:source.bounds,tolerance:source.geometry_tolerance});
        evidence.push(json!({"id":source.id,"actual":actual,"authored":source.bounds,"tolerance":source.geometry_tolerance,"observedPixels":row["pixels"]}));
    }
    let Some(t)=supported_similarity(&anchors,[fw,fh],b)?else{return Ok(None)};
    let mut output=vec![0u8;raw.len()];
    for y in 0..fh{b.charge(fw as u64*64,0)?;for x in 0..fw{
        let a=((x as f64+0.5)/fw as f64-t[1])/t[0];let z=((y as f64+0.5)/fh as f64-t[2])/t[0];
        if !(0.0..1.).contains(&a)||!(0.0..1.).contains(&z){continue}
        let px=(a*fw as f64-0.5).clamp(0.,fw as f64-1.);let py=(z*fh as f64-0.5).clamp(0.,fh as f64-1.);
        let (ix,iy)=(px.floor()as usize,py.floor()as usize);let(dx,dy)=(px-ix as f64,py-iy as f64);
        let(mut alpha,mut rgb)=(0.,[0.;3]);
        for (xx,wx) in [(ix,1.-dx),((ix+1).min(fw-1),dx)]{for (yy,wy) in [(iy,1.-dy),((iy+1).min(fh-1),dy)]{
            let at=(yy*fw+xx)*4;let mass=wx*wy*cropped[at+3]as f64;alpha+=mass;for k in 0..3{rgb[k]+=mass*cropped[at+k]as f64;}
        }}
        let at=((top+y)*u+left+x)*4;output[at+3]=alpha.round().clamp(0.,255.)as u8;
        if output[at+3]>0{for k in 0..3{output[at+k]=(rgb[k]/alpha).round().clamp(0.,255.)as u8;}}
    }}
    if output==raw{return Ok(None)}
    Ok(Some((output,json!({"schema":REGISTRATION,"source":plan.authority,"transform":t,"anchors":evidence,"heldOutEveryAnchor":true,
        "positiveUniformScale":true,"rawSourcePixelsPasted":false,"artisticAcceptance":"unreviewed"}))))
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn construction()->Value{
        let projection=json!({"schema":SCHEMA,"regions":[
            {"id":"lantern","bounds":[0.0,0.0,0.5,1.0],"swatch":"ff0000","swatchInvariant":true},
            {"id":"water","bounds":[0.5,0.0,1.0,1.0],"swatch":"0000ff","swatchInvariant":true},
            {"id":"lit-bank","bounds":[0.,0.,0.5,1.],"scope":"image-plane"},
            {"id":"reflected-water","bounds":[0.5,0.,1.,1.],"scope":"image-plane"}],
            "relations":[{"id":"staging","kind":"left","from":"lantern","to":"water","minimum":0.25},
                {"id":"attention","kind":"focus","from":"lantern","to":"water"},
                {"id":"reflection","kind":"light-ratio","from":"lit-bank","to":"reflected-water","ratio":[2.0,4.0]}]});
        let wire=serde_json::to_string(&projection).unwrap();
        json!({"themeAuthority":{"profile":"K03","namespace":"signed-theme","revision":"a".repeat(64),"sha256":"b".repeat(64),"manifestChunk":"c".repeat(64),"version":"reflective-night","constructionDigest":"d".repeat(64),
                "projectionSha256":format!("{:x}",Sha256::digest(wire.as_bytes()))},
            "scene":{"artworkObservation":projection},"themeRasterSource":projection,"themeRasterWire":wire})
    }
    fn raster(swapped:bool)->(Vec<Rgb>,Vec<f64>,Vec<u8>){let mut p=Vec::new();let mut edge=Vec::new();let mut bytes=Vec::new();
        for i in 0..64{let left=(i%8)<4;let red=left!=swapped;let color=if red{[1.,0.,0.]}else{[0.,0.,1.]};
            p.push(color);edge.push(if red{0.6}else{0.2});bytes.extend(if red{[255,0,0,255]}else{[0,0,255,255]});} (p,edge,bytes)}
    #[test]fn observed_scene_registration_moves_actual_source_only_with_independently_predictive_anchors()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut c=construction();let mut raw=vec![0u8;32*32*4];let mut regions=Vec::new();
        for (id,x,y,color,swatch) in [("A",2,2,[255,0,0,255],"ff0000"),("B",10,14,[0,255,0,255],"00ff00"),("C",20,6,[0,0,255,255],"0000ff")]{
            for yy in y..y+4{for xx in x..x+4{let at=(yy*32+xx)*4;raw[at..at+4].copy_from_slice(&color);}}
            regions.push(json!({"id":id,"bounds":[(x+4)as f64/32.,(y+4)as f64/32.,(x+8)as f64/32.,(y+8)as f64/32.],"swatch":swatch,"colorTolerance":0.01}));
        }
        let bind=|c:&mut Value|->Result<()>{
            c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();
            let wire=serde_json::to_string(&c["themeRasterSource"])?;
            c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);Ok(())
        };
        c["themeRasterSource"]=json!({"schema":SCHEMA,"regions":regions,"relations":[]});bind(&mut c)?;
        let (registered,proof)=register_projection(&c,&Value::Null,&raw,32,32,[0,0,32,32],&mut b)?.unwrap();
        let t=proof["transform"].as_array().unwrap();assert!((t[0].as_f64().unwrap()-1.).abs()<1e-12);
        assert!((t[1].as_f64().unwrap()-0.125).abs()<1e-12);assert!((t[2].as_f64().unwrap()-0.125).abs()<1e-12);
        assert_eq!(&registered[(6*32+6)*4..(6*32+6)*4+4],&[255,0,0,255]);
        assert_eq!(&registered[(2*32+2)*4..(2*32+2)*4+4],&[0,0,0,0]);
        assert_eq!(proof["heldOutEveryAnchor"],true);
        c["themeRasterSource"]["regions"][2]["bounds"]=json!([0.3,0.3,0.425,0.425]);bind(&mut c)?;
        assert!(register_projection(&c,&Value::Null,&raw,32,32,[0,0,32,32],&mut b)?.is_none());
        Ok(())
    }
    #[test]fn independently_observed_relative_scene_placement_changes_raster_geometry_without_deforming_subject_apertures()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut c=construction();let(w,h)=(32,32);let mut raw=vec![0u8;w*h*4];let mut regions=Vec::new();
        for (id,x,destination,color,swatch) in [("A",8,4,[255,0,0,255],"ff0000"),("B",18,22,[0,255,0,255],"00ff00")]{
            for y in 10..14{for ix in x..x+4{let at=(y*w+ix)*4;raw[at..at+4].copy_from_slice(&color);}}
            regions.push(json!({"id":id,"bounds":[destination as f64/w as f64,10./h as f64,(destination+4)as f64/w as f64,14./h as f64],"swatch":swatch,"colorTolerance":0.01}));
        }
        c["themeRasterSource"]=json!({"schema":SCHEMA,"regions":regions,"relations":[{"id":"separation","kind":"left","from":"A","to":"B","minimum":0.5}]});
        c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();let wire=serde_json::to_string(&c["themeRasterSource"])?;
        c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);
        assert!(register_projection(&c,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.is_none());
        let(output,proof)=axis_correction(&c,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.unwrap();
        assert_eq!(proof["schema"],AXIS_LAYOUT);assert_eq!(proof["rigidObservedApertures"],true);
        assert_eq!(&output[(11*w+5)*4..(11*w+5)*4+4],&[255,0,0,255]);
        assert_eq!(&output[(11*w+23)*4..(11*w+23)*4+4],&[0,255,0,255]);
        let rel=proof["actualGeometry"].as_array().unwrap().iter().find(|r|r["key"]=="relation/theme/separation").unwrap();
        assert!(rel["before"].as_f64().unwrap()>0.);assert_eq!(rel["after"],0.);
        Ok(())
    }
    #[test]fn authored_negative_space_changes_actual_visible_boundary_separation()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut c=construction();let(w,h)=(32,32);let mut raw=vec![0u8;w*h*4];let mut regions=Vec::new();
        for (id,x,destination,color,swatch) in [("A",8,4,[255,0,0,255],"ff0000"),("B",18,22,[0,255,0,255],"00ff00")]{
            for y in 10..14{for ix in x..x+4{let at=(y*w+ix)*4;raw[at..at+4].copy_from_slice(&color);}}
            regions.push(json!({"id":id,"bounds":[destination as f64/w as f64,10./h as f64,(destination+4)as f64/w as f64,14./h as f64],"swatch":swatch,"colorTolerance":0.01}));
        }
        c["themeRasterSource"]=json!({"schema":SCHEMA,"regions":regions,"relations":[{"id":"separation","kind":"separate-x","from":"A","to":"B","minimum":0.35}]});
        c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();let wire=serde_json::to_string(&c["themeRasterSource"])?;
        c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);
        assert!(register_projection(&c,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.is_none());
        let(output,proof)=axis_correction(&c,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.unwrap();
        assert_eq!(proof["schema"],AXIS_LAYOUT);assert_eq!(proof["rigidObservedApertures"],true);
        assert_eq!(&output[(11*w+5)*4..(11*w+5)*4+4],&[255,0,0,255]);
        assert_eq!(&output[(11*w+23)*4..(11*w+23)*4+4],&[0,255,0,255]);
        let rel=proof["actualGeometry"].as_array().unwrap().iter().find(|r|r["key"]=="relation/theme/separation").unwrap();
        assert!(rel["before"].as_f64().unwrap()>0.);assert_eq!(rel["after"],0.);
        Ok(())
    }
    #[test]fn actual_character_visible_light_relations_do_not_modify_unrelated_support()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut source=construction();let(w,h)=(24,16);let mut raw=Vec::new();
        for y in 0..h{for x in 0..w{
            let rgba=if (3..9).contains(&x)&&(4..12).contains(&y){[100,0,0,255]}
                else if (14..20).contains(&x)&&(4..12).contains(&y){[0,100,0,255]}else{[40,40,40,255]};
            raw.extend(rgba);
        }}
        source["themeRasterSource"]=json!({"schema":SCHEMA,"regions":[
            {"id":"foreground","bounds":[0.125,0.25,0.375,0.75],"swatch":"640000","colorTolerance":0.13},
            {"id":"counterpart","bounds":[14./24.,0.25,20./24.,0.75],"swatch":"006400","colorTolerance":0.13}],
            "relations":[{"id":"accent","kind":"light-ratio","from":"foreground","to":"counterpart","ratio":[0.42,0.52]}]});
        source["scene"]["artworkObservation"]=source["themeRasterSource"].clone();
        let wire=serde_json::to_string(&source["themeRasterSource"])?;
        source["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));source["themeRasterWire"]=json!(wire);
        let (after,witness)=light_correction(&source,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.unwrap();
        assert_eq!(witness["independentlyAttributedVisibleSupport"],true);
        let row=&witness["relations"][0];
        assert!(row["afterResidual"].as_f64().unwrap()<row["beforeResidual"].as_f64().unwrap());
        for y in 0..h{for x in 0..w{
            let i=(y*w+x)*4;
            assert_eq!(after[i+3],raw[i+3]);
            if !((3..9).contains(&x)||(14..20).contains(&x))||!(4..12).contains(&y){assert_eq!(&after[i..i+4],&raw[i..i+4]);}
        }}
        Ok(())
    }
    #[test]fn authored_display_light_graph_changes_actual_source_without_replacing_scene_or_alpha()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut source=construction();let(w,h)=(32,16);let mut raw=Vec::new();
        for _ in 0..w*h{raw.extend([80u8,80,80,255]);}
        let (adjusted,proof)=light_correction(&source,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.unwrap();
        let row=&proof["relations"][0];assert_eq!(row["beforeRatio"],1.);
        assert!(row["afterRatio"].as_f64().unwrap()>1.&&row["afterResidual"].as_f64().unwrap()<row["beforeResidual"].as_f64().unwrap());
        assert_eq!(proof["physicalRadianceEstablished"],false);
        for pixel in adjusted.chunks_exact(4){assert_eq!(pixel[0],pixel[1]);assert_eq!(pixel[1],pixel[2]);assert_eq!(pixel[3],255);}
        let original=adjusted.clone();assert_ne!(original,raw);
        // The same observed source cannot satisfy mutually contradictory
        // authored relationships. Do not emit an order-dependent partial.
        source["themeRasterSource"]["relations"].as_array_mut().unwrap().push(json!({"id":"contradiction","kind":"light-ratio","from":"reflected-water","to":"lit-bank","ratio":[2.,4.]}));
        source["scene"]["artworkObservation"]=source["themeRasterSource"].clone();
        let wire=serde_json::to_string(&source["themeRasterSource"])?;
        source["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));source["themeRasterWire"]=json!(wire);
        assert!(light_correction(&source,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.is_none());
        Ok(())
    }
    #[test]fn measured_light_preference_can_improve_inside_unmodified_authored_range()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut source=construction();let(w,h)=(32,16);let mut raw=Vec::new();for _ in 0..w*h{raw.extend([80u8,80,80,255]);}
        source["themeRasterSource"]=json!({"schema":SCHEMA,"regions":[
            {"id":"lit","bounds":[0.,0.,0.5,1.],"scope":"image-plane"},{"id":"water","bounds":[0.5,0.,1.,1.],"scope":"image-plane"}],
            "relations":[{"id":"light","kind":"light-ratio","from":"lit","to":"water","ratio":[0.5,4.0],"learnedPreferredRatio":2.0}]});
        source["scene"]["artworkObservation"]=source["themeRasterSource"].clone();let wire=serde_json::to_string(&source["themeRasterSource"])?;
        source["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));source["themeRasterWire"]=json!(wire);
        let (after,proof)=light_correction(&source,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.unwrap();
        assert_eq!(proof["allObservedThemeInvariantsNonRegression"],true);let row=&proof["relations"][0];
        assert_eq!(row["authoredRange"],json!([0.5,4.0]));assert_eq!(row["beforeResidual"],0.0);assert_eq!(row["afterResidual"],0.0);
        assert!(row["afterPreferenceResidual"].as_f64().unwrap()<row["beforePreferenceResidual"].as_f64().unwrap());
        assert_ne!(after,raw);Ok(())
    }
    #[test]fn overlap_swatch_requires_exact_identity_binding_and_style_valid_anchor()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let mut c=construction();
        c["themeRasterSource"]["regions"][0]["characterIdentity"]=json!("CH1");
        c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();
        let wire=serde_json::to_string(&c["themeRasterSource"])?;
        c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);
        let swatches=subject_swatches(&c,&Value::Null,&mut b)?;
        assert_eq!(swatches.len(),1);assert_eq!(swatches[0].identity,"CH1");
        c["styleAuthority"]=json!({"profile":"K04"});
        c["themeRasterSource"]["regions"][0]["swatchInvariant"]=json!(false);
        c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();
        let wire=serde_json::to_string(&c["themeRasterSource"])?;
        c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);
        assert!(subject_swatches(&c,&Value::Null,&mut b)?.is_empty());
        // A style cannot silently assign another Character to a signed region.
        c["scene"]["artworkObservation"]["regions"][0]["swatch"]=json!("ee3333");
        c["scene"]["artworkObservation"]["regions"][0]["characterIdentity"]=json!("CH2");
        assert!(subject_swatches(&c,&Value::Null,&mut b)?.is_empty());
        Ok(())
    }
    #[test]fn exact_theme_geometry_and_reflected_luminance_change_actual_raster_selection()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let c=construction();
        let (p,e,r)=raster(false);let mut errors=BTreeMap::new();let observed=observe(&c,&Value::Null,&p,&e,&r,8,8,&mut errors,&mut b)?;
        assert_eq!(errors["relation/theme/staging"],0.);assert_eq!(errors["relation/theme/reflection"],0.);assert_eq!(errors["shape/theme/lantern"],0.);
        assert_eq!(observed["qualityAccepted"],false);
        let (p,e,r)=raster(true);let mut reversed=BTreeMap::new();observe(&c,&Value::Null,&p,&e,&r,8,8,&mut reversed,&mut b)?;
        assert!(reversed["relation/theme/staging"]>0.);assert!(reversed["relation/theme/reflection"]>0.);assert!(reversed["shape/theme/lantern"]>0.);
        let focus=focus(&c,&Value::Null,&mut b)?;assert_eq!(focus.len(),2);assert!(focus.bias(0.25,0.5)>0.&&focus.bias(0.75,0.5)<0.);
        Ok(())
    }
    #[test]fn reference_aperture_area_and_authored_occupied_area_distinguish_hollow_subjects()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut c=construction();let(w,h)=(32,32);let mut raw=vec![0u8;w*h*4];
        // A connected broad hollow silhouette occupies fewer pixels than
        // the compact filled subject, while its observed aperture is larger.
        for y in 2..16{for x in 2..16{
            if y==2||y==15||x==2||x==15{raw[(y*w+x)*4..(y*w+x)*4+4].copy_from_slice(&[255,0,0,255]);}
        }}
        for y in 20..28{for x in 20..28{raw[(y*w+x)*4..(y*w+x)*4+4].copy_from_slice(&[0,0,255,255]);}}
        let source=json!({"schema":SCHEMA,"regions":[
            {"id":"outline","bounds":[2./32.,2./32.,16./32.,16./32.],"swatch":"ff0000","swatchInvariant":true},
            {"id":"solid","bounds":[20./32.,20./32.,28./32.,28./32.],"swatch":"0000ff","swatchInvariant":true}],
            "relations":[
                {"id":"reference-extent","kind":"larger-aperture","areaMetric":"projected-aperture-area","from":"outline","to":"solid","minimum":2.},
                {"id":"authored-fill","kind":"larger","from":"outline","to":"solid","minimum":1.}]});
        let wire=serde_json::to_string(&source)?;
        c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
        c["themeRasterSource"]=source.clone();c["scene"]["artworkObservation"]=source;c["themeRasterWire"]=json!(wire);
        let pixels=raw.chunks_exact(4).map(|p|[p[0]as f64/255.,p[1]as f64/255.,p[2]as f64/255.]).collect::<Vec<_>>();
        let mut errors=BTreeMap::new();
        let observed=observe(&c,&Value::Null,&pixels,&vec![0.;w*h],&raw,w,h,&mut errors,&mut b)?;
        assert_eq!(observed["regions"][0]["pixels"],52);assert_eq!(observed["regions"][1]["pixels"],64);
        assert_eq!(errors["relation/theme/reference-extent"],0.);
        assert!(errors["relation/theme/authored-fill"]>0.);
        assert_eq!(observed["relations"][0]["actualNormalizedApertureAreas"],json!([196./1024.,64./1024.]));
        Ok(())
    }
    #[test]fn independent_isotropic_scene_sizes_recover_actual_relative_area_without_stretching()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);let mut c=construction();
        let source=json!({"schema":SCHEMA,"regions":[
            {"id":"a","bounds":[0.1,0.1,0.3,0.3],"swatch":"ff0000","swatchInvariant":true},
            {"id":"z","bounds":[0.65,0.65,0.75,0.75],"swatch":"0000ff","swatchInvariant":true}],
            "relations":[{"id":"size","kind":"larger","from":"a","to":"z","minimum":2.}]});
        let wire=serde_json::to_string(&source)?;c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
        c["themeRasterSource"]=source.clone();c["scene"]["artworkObservation"]=source;c["themeRasterWire"]=json!(wire);
        let (w,h)=(40,40);let mut raw=vec![0u8;w*h*4];
        for(y0,y1,x0,x1,color)in [(4,8,4,8,[255,0,0,255]),(24,32,24,32,[0,0,255,255])]{for y in y0..y1{for x in x0..x1{raw[(y*w+x)*4..(y*w+x)*4+4].copy_from_slice(&color);}}}
        let (output,proof)=axis_correction(&c,&Value::Null,&raw,w,h,[0,0,w,h],&mut b)?.expect("independent isotropic area recovery");
        assert_eq!(proof["rigidObservedApertures"],false);assert_eq!(proof["isotropicObservedApertures"],true);
        let scale=proof["anchors"].as_array().unwrap().iter().map(|a|a["isotropicScale"].as_f64().unwrap()).collect::<Vec<_>>();
        assert!((scale[0]-2.).abs()<1e-10&&(scale[1]-0.5).abs()<1e-10);
        let relation=proof["actualGeometry"].as_array().unwrap().iter().find(|r|r["key"]=="relation/theme/size").unwrap();
        assert!(relation["after"].as_f64().unwrap()<relation["before"].as_f64().unwrap());assert_ne!(raw,output);
        for axis in ["horizontalKnots","verticalKnots"]{assert!(proof[axis].as_array().unwrap().windows(2).all(|pair|pair[0][0].as_f64().unwrap()<pair[1][0].as_f64().unwrap()&&pair[0][1].as_f64().unwrap()<pair[1][1].as_f64().unwrap()));}
        Ok(())
    }
    #[test]fn authored_focus_ratios_compose_as_a_hierarchy_and_follow_region_aspect()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let mut c=construction();
        let source=json!({"schema":SCHEMA,"regions":[
            {"id":"a","bounds":[0.10,0.1,0.20,0.9]},
            {"id":"b","bounds":[0.45,0.1,0.55,0.9]},
            {"id":"c","bounds":[0.80,0.1,0.90,0.9]}],
            "relations":[{"id":"first","kind":"focus","from":"a","to":"b","minimum":0.5},
                {"id":"second","kind":"focus","from":"b","to":"c","minimum":0.5}]});
        let set=|c:&mut Value,source:&Value|{
            let wire=serde_json::to_string(source).unwrap();
            c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
            c["themeRasterSource"]=source.clone();c["scene"]["artworkObservation"]=source.clone();c["themeRasterWire"]=json!(wire);
        };
        set(&mut c,&source);let low=focus(&c,&Value::Null,&mut b)?;
        let a=low.bias(0.15,0.5);let m=low.bias(0.5,0.5);let z=low.bias(0.85,0.5);
        assert!(a>m&&m>z);
        // The field is the actual multiplier applied to the learned high
        // frequency residual; not merely a relationship score.
        let produced=|field:&FocusField,x,y|128.+30.*(0.5+field.bias(x,y)).clamp(0.24,0.74);
        assert!(produced(&low,0.15,0.5)>produced(&low,0.85,0.5));
        assert!(low.bias(0.15,0.75)>low.bias(0.40,0.5));
        let mut high=source.clone();high["relations"][0]["minimum"]=json!(3.);
        set(&mut c,&high);let strong=focus(&c,&Value::Null,&mut b)?;
        assert!(strong.bias(0.15,0.5)-strong.bias(0.5,0.5)>a-m);
        let mut repeated=source.clone();let mut row=source["relations"][0].clone();row["id"]=json!("duplicate");
        repeated["relations"].as_array_mut().unwrap().push(row);
        set(&mut c,&repeated);let same=focus(&c,&Value::Null,&mut b)?;
        assert_eq!(same.bias(0.15,0.5),a);
        let mut cycle=source.clone();cycle["relations"].as_array_mut().unwrap().push(json!({"id":"cycle","kind":"focus","from":"c","to":"a","minimum":1.}));
        set(&mut c,&cycle);let equal=focus(&c,&Value::Null,&mut b)?;
        assert_eq!(equal.len(),0);assert_eq!(equal.bias(0.15,0.5),0.);
        Ok(())
    }
    #[test]fn exact_authored_symmetry_is_measured_from_observed_raster_regions()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let mut c=construction();
        let mut source=c["themeRasterSource"].clone();
        source["relations"]=json!([{"id":"symmetry","kind":"mirror-x","from":"lantern","to":"water","axisPosition":0.5,"maximumOffset":0.0},
            {"id":"aligned","kind":"align-y","from":"lantern","to":"water","maximumOffset":0.0}]);
        let set=|c:&mut Value,source:&Value|{
            let wire=serde_json::to_string(source).unwrap();c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
            c["scene"]["artworkObservation"]=source.clone();c["themeRasterSource"]=source.clone();c["themeRasterWire"]=json!(wire);
        };
        set(&mut c,&source);
        let(p,e,r)=raster(false);let mut errors=BTreeMap::new();observe(&c,&Value::Null,&p,&e,&r,8,8,&mut errors,&mut b)?;
        assert_eq!(errors["relation/theme/symmetry"],0.);assert_eq!(errors["relation/theme/aligned"],0.);
        source["relations"][0]["axisPosition"]=json!(0.4);set(&mut c,&source);
        let mut errors=BTreeMap::new();observe(&c,&Value::Null,&p,&e,&r,8,8,&mut errors,&mut b)?;
        assert!((errors["relation/theme/symmetry"]-0.2).abs()<1e-8);Ok(())
    }
    #[test]fn real_raster_can_observe_three_distinct_fractional_placement_anchors()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let mut c=construction();
        let mut source=json!({"schema":SCHEMA,"regions":[{"id":"A","bounds":[0.15,0.1,0.25,0.9],"swatch":"ff0000","swatchInvariant":true},
            {"id":"Z","bounds":[0.75,0.1,0.85,0.9],"swatch":"0000ff","swatchInvariant":true},
            {"id":"T","bounds":[0.3,0.1,0.4,0.9],"swatch":"00ff00","swatchInvariant":true}],
            "relations":[{"id":"placement","kind":"interpolate-x","from":"A","to":"Z","at":"T","fraction":0.25,"maximumOffset":0.0}]});
        let set=|c:&mut Value,source:&Value|{
            let wire=serde_json::to_string(source).unwrap();c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));
            c["scene"]["artworkObservation"]=source.clone();c["themeRasterSource"]=source.clone();c["themeRasterWire"]=json!(wire);
        };
        let mut raw=vec![0u8;20*10*4];for y in 1..9{
            for(x0,color)in [(3,[255,0,0,255]),(15,[0,0,255,255]),(6,[0,255,0,255])]{
                for x in x0..x0+2{raw[(y*20+x)*4..(y*20+x)*4+4].copy_from_slice(&color);}
            }
        }
        let p=raw.chunks_exact(4).map(|r|[r[0]as f64/255.,r[1]as f64/255.,r[2]as f64/255.]).collect::<Vec<_>>();
        set(&mut c,&source);let mut errors=BTreeMap::new();
        let observed=observe(&c,&Value::Null,&p,&vec![0.;200],&raw,20,10,&mut errors,&mut b)?;
        assert!(errors["relation/theme/placement"]<1e-9);assert_eq!(observed["relations"][0]["at"],"T");
        source["relations"][0]["fraction"]=json!(0.5);set(&mut c,&source);let mut errors=BTreeMap::new();
        observe(&c,&Value::Null,&p,&vec![0.;200],&raw,20,10,&mut errors,&mut b)?;
        assert!((errors["relation/theme/placement"]-0.15).abs()<1e-8);Ok(())
    }
    #[test]fn stale_projection_or_unknown_style_anchor_never_creates_observed_geometry()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let mut c=construction();
        c["scene"]["artworkObservation"]["regions"][0]["bounds"]=json!([0.2,0.,0.5,1.]);
        assert_eq!(focus(&c,&Value::Null,&mut b)?.len(),0);
        let (p,e,r)=raster(false);let mut errors=BTreeMap::new();
        assert_eq!(observe(&c,&Value::Null,&p,&e,&r,8,8,&mut errors,&mut b)?["state"],"unresolved-authored-projection");assert!(errors.is_empty());
        let mut c=construction();c["styleAuthority"]=json!({"profile":"K04"});
        c["themeRasterSource"]["regions"][0]["swatchInvariant"]=json!(false);c["scene"]["artworkObservation"]=c["themeRasterSource"].clone();
        let wire=serde_json::to_string(&c["themeRasterSource"]).unwrap();c["themeAuthority"]["projectionSha256"]=json!(format!("{:x}",Sha256::digest(wire.as_bytes())));c["themeRasterWire"]=json!(wire);
        let mut errors=BTreeMap::new();let observed=observe(&c,&Value::Null,&p,&e,&r,8,8,&mut errors,&mut b)?;
        assert_eq!(observed["regions"][0]["state"],"no-style-compatible-anchor");assert!(!errors.contains_key("shape/theme/lantern"));
        assert_eq!(errors["relation/theme/reflection"],0.);
        Ok(())
    }
}
