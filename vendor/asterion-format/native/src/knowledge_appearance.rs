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
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Graph{regions:Vec<Region>,contacts:Vec<[usize;2]>}
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Appearance{
    kind:String,identity:String,graph:Graph,stable:Vec<bool>,spread:Vec<f64>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    contrasts:Option<Vec<Contrast>>,
}
#[derive(Clone,serde::Serialize,serde::Deserialize)]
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
const UNOBSERVED:usize=usize::MAX;
fn graph(pixels:&[Rgb],w:usize,h:usize,b:&mut Budget<'_>)->Result<(Graph,Vec<usize>)>{
    graph_masked(pixels,w,h,None,b)
}
// A partial view keeps exact coordinates in the complete subject frame.
// Masked pixels are unobserved, not a black/background cluster. They
// contribute neither colour, mass nor contact to the measured graph.
fn graph_masked(pixels:&[Rgb],w:usize,h:usize,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<(Graph,Vec<usize>)>{
    if w<2||h<2||w.checked_mul(h)!=Some(pixels.len())||visible.is_some_and(|v|v.len()!=pixels.len()){return Err("E_SHAPE: appearance grid".into())}
    let observed=|i:usize|visible.is_none_or(|v|v[i]);
    let first=(0..pixels.len()).find(|&i|observed(i)).ok_or("E_INCONCLUSIVE: no visible Character support")?;
    let mut colors=vec![pixels[first]];
    let mut labels=vec![0;pixels.len()];
    if visible.is_some(){for(i,label)in labels.iter_mut().enumerate(){if !observed(i){*label=UNOBSERVED;}}}
    for _ in 1..8{
        b.charge(pixels.len()as u64*260,0)?;
        let mut farthest=0.;let mut next=pixels[first];
        for (i,&p) in pixels.iter().enumerate(){
            if !observed(i){continue;}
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
            if !observed(i){continue;}
            let j=closest(&colors,p);changed|=labels[i]!=j;labels[i]=j;
            for k in 0..3{sums[j][k]+=p[k];}counts[j]+=1;
        }
        for j in 0..colors.len(){if counts[j]>0{colors[j]=sums[j].map(|v|v/counts[j]as f64);}}
        if !changed{break}
    }
    let mut regions=colors.into_iter().map(|color|Region{color,centroid:[0.;2],variance:[0.;2],area:0.,border:0.}).collect::<Vec<_>>();
    let mut counts=[[0usize;8];8];
    for (i,&label) in labels.iter().enumerate(){
        if label==UNOBSERVED{continue;}
        let r=&mut regions[label];let(x,y)=(i%w,i/w);
        let point=[(x as f64+0.5)/w as f64,(y as f64+0.5)/h as f64];
        for k in 0..2{r.centroid[k]+=point[k];r.variance[k]+=point[k]*point[k];}
        r.area+=1.;
        if x==0||x+1==w||y==0||y+1==h{r.border+=1.;}
        for j in [if x>0{i-1}else{i},if y>0{i-w}else{i}]{
            let other=labels[j];if other!=UNOBSERVED&&label!=other{counts[label.min(other)][label.max(other)]+=1;}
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
fn align(a:&Graph,z:&Graph,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{align_weighted(a,z,1.,b)}
fn align_weighted(a:&Graph,z:&Graph,color_weight:f64,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{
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
                let cost=costs[mask|(1<<j)]+color_weight*dist(p.color,q.color)+0.25*shape+(p.area-q.area).powi(2);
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
    grid_masked(t,None,b)
}
fn grid_masked(t:&Value,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<(Graph,Vec<usize>,usize)>{
    let shape=t["shape"].as_array().filter(|s|s.len()==4&&s[0]==1&&matches!(s[1].as_u64(),Some(3|4))).ok_or("E_TYPE: NCHW Character observation")?;
    let dim=|i:usize|shape[i].as_u64().filter(|x|*x>=2).and_then(|v|usize::try_from(v).ok()).ok_or("E_SHAPE: Character image");
    let (w,h)=(dim(3)?,dim(2)?);
    let n=w.checked_mul(h).filter(|n|(*n as u64).checked_mul(64).and_then(|v|v.checked_add(262144)).is_some_and(|v|v<=b.limits.memory_bytes))
        .ok_or("E_RESOURCE_EXHAUSTED: appearance image workset")?;
    let v=t["values"].as_array().filter(|v|n.checked_mul(shape[1].as_u64().unwrap_or(0)as usize)==Some(v.len())).ok_or("E_SHAPE: image samples")?;
    let mut pixels=Vec::with_capacity(n);
    for i in 0..n{
        let mut p=[0.;3];
        for c in 0..3{p[c]=(v[c*n+i].as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: image sample")?.clamp(-1.,1.)+1.)*0.5;}
        pixels.push(p);
    }
    let (g,l)=graph_masked(&pixels,w,h,visible,b)?;Ok((g,l,n))
}
pub(crate) fn constrain(source:&Value,target:&mut Value,row:&Value,b:&mut Budget<'_>)->Result<()>{
    constrain_masked(source,target,row,None,b)
}
fn constrain_masked(source:&Value,target:&mut Value,row:&Value,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<()>{
    let a=parse(row)?;
    let strength=row["strength"].as_f64().filter(|s|(0.0..=1.0).contains(s)).ok_or("E_RANGE: appearance strength")?;
    let (g,labels,n)=grid_masked(source,visible,b)?;
    let matches=reciprocal(&a,&g,b)?;
    let mut corrections=[[0.;3];8];
    let out=target["values"].as_array_mut().filter(|v|v.len()==n*3||v.len()==n*4).ok_or("E_SHAPE: appearance output")?;
    let mut counts=[0usize;8];
    for (i,&j) in labels.iter().enumerate(){
        if j==UNOBSERVED||out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.){continue}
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
        if j==UNOBSERVED||!active[j]||(out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.)){continue}
        for c in 0..3{out[c*n+i]=json!((out[c*n+i].as_f64().ok_or("E_TYPE: image")?+corrections[j][c]).clamp(-1.,1.));}
    }
    Ok(())
}
// The K01 graph owns observed Character appearance; the K04 Tone owns the
// rendering palette. Absolute unstyled RGB is not a valid post-style
// identity criterion. Use the exact monotone law to retain only supported
// channel-ordering relationships, and never reverse an arbitrary authored
// style whose numeric mapping is not known.
#[derive(Clone,Copy)]
enum StyleScope<'a>{Unstyled,Numeric(&'a Value),Typed}
fn style_scope<'a>(knowledge:&'a Value,construction:&Value)->Result<StyleScope<'a>>{
    let mut numeric=None;
    if let Some(rows)=knowledge.as_array(){for row in rows{
        if row["profile"]!="K04"&&row["model"]["kind"]!="Tone"{continue;}
        if row["model"]["kind"]!="Tone"{continue;}
        let strength=row["strength"].as_f64().filter(|v|(0.0..=1.0).contains(v)).ok_or("E_RANGE: exact K04 style mix")?;
        if strength>0.{if numeric.replace(row).is_some(){return Err("E_CONFLICT: more than one K04 palette".into());}}
    }}
    if let Some(row)=numeric{
        let authority=&construction["styleAuthority"];
        if authority.is_object()&&["profile","namespace","revision","sha256","manifestChunk"].iter().any(|key|authority[*key]!=row[*key]){
            return Err("E_STALE: Character correction requires the exact selected K04 authority".into());
        }
        return Ok(StyleScope::Numeric(row));
    }
    if construction["styleAuthority"].is_object()||construction["styleRules"].is_object()||construction["styleStudy"].is_string(){return Ok(StyleScope::Typed);}
    Ok(StyleScope::Unstyled)
}
fn projected_palette(a:&Appearance,row:&Value,b:&mut Budget<'_>)->Result<Appearance>{
    let transfer:crate::visual_transfer::Transfer=serde_json::from_value(row["model"].clone())?;
    transfer.validate()?;
    if transfer.profile()!="K04"{return Err("E_SCOPE: exact K04 palette transfer".into());}
    let strength=row["strength"].as_f64().filter(|v|(0.0..=1.0).contains(v)).ok_or("E_RANGE: K04 style mix")?;
    let mut projected=a.clone();
    let area=a.graph.regions.iter().map(|r|r.area).sum::<f64>();
    if area<=0.{return Err("E_EVIDENCE: actual Character region area".into());}
    // Mid-ranks are the same CDF convention as the production Tone.
    // Reference-region areas are its measured distribution, not an
    // invented scene histogram. The projected palette is used only for
    // matching and for determining which strict relative orders survive.
    for (i,p) in a.graph.regions.iter().enumerate(){
        b.charge(a.graph.regions.len()as u64*256,0)?;
        let bin=|v:f64|(v*255.).round() as usize;
        let rank:Rgb=std::array::from_fn(|c|a.graph.regions.iter().map(|r|r.area*if bin(r.color[c])<bin(p.color[c]){1.}else if bin(r.color[c])==bin(p.color[c]){0.5}else{0.}).sum::<f64>()/area);
        let transformed=transfer.predict(p.color,p.centroid[0],p.centroid[1],rank);
        projected.graph.regions[i].color=std::array::from_fn(|c|(p.color[c]+strength*(transformed[c]-p.color[c])).clamp(0.,1.));
    }
    Ok(projected)
}
fn style_mapping(a:&Appearance,g:&Graph,color_weight:f64,b:&mut Budget<'_>)->Result<Vec<Option<usize>>>{
    let mut map=align_weighted(&a.graph,g,color_weight,b)?;let reverse=align_weighted(g,&a.graph,color_weight,b)?;
    for (i,m) in map.iter_mut().enumerate(){if m.is_some_and(|j|reverse[j]!=Some(i)){*m=None;}}
    Ok(map)
}
fn styled_correspondence(projected:&Appearance,observed:&Graph,b:&mut Budget<'_>)->Result<(Vec<Option<usize>>,Value,bool)>{
    let color=style_mapping(projected,observed,1.,b)?;
    let measured=region_geometry::observe_weighted(projected,observed,&color,1.,b)?;
    let geometry=style_mapping(projected,observed,0.,b)?;
    if geometry==color{return Ok((color,measured,false));}
    let alternative=region_geometry::observe_weighted(projected,observed,&geometry,0.,b)?;
    let count=|v:&Value,key:&str|v[key].as_u64().unwrap_or(0);
    // Do not ignore a style/attribute disagreement because a new colour
    // match happens to exist. Only independent leave-one-region geometry
    // can select the colour-free alternative, and it cannot authorize
    // replacing the unusual appearance with canonical colours.
    if count(&alternative,"direct")>count(&measured,"direct")&&
        count(&alternative,"reflected")<=count(&measured,"reflected")&&
        count(&alternative,"disagreements")<=count(&measured,"disagreements"){
        Ok((geometry,alternative,true))
    }else{Ok((color,measured,false))}
}
fn retained_order(a:&Appearance,projected:&Appearance,edge:&Contrast,c:usize)->Option<f64>{
    let [i,j]=edge.pair;
    let observed=edge.centre[c];
    if observed.abs()<=edge.radius[c]{return None;}
    let original=a.graph.regions[i].color[c]-a.graph.regions[j].color[c];
    let styled=projected.graph.regions[i].color[c]-projected.graph.regions[j].color[c];
    // A non-strict monotone style may deliberately collapse two tones.
    // Do not create a contrast the selected style actually removes.
    (original.signum()==observed.signum()&&styled.abs()>1e-12&&styled.signum()==observed.signum()).then_some(observed.signum())
}
fn relative_measure(a:&Appearance,projected:&Appearance,observed:&Graph,mapping:&[Option<usize>],b:&mut Budget<'_>)->Result<(usize,f64)>{
    let mut tested=0;let mut loss=0_f64;
    for edge in a.contrasts.iter().flatten(){
        let [i,j]=edge.pair;let (Some(u),Some(v))=(mapping[i],mapping[j])else{continue;};
        if edge.contacts==edge.support&&!observed.contacts.contains(&[u.min(v),u.max(v)]){continue;}
        for c in 0..3{b.charge(32,0)?;if let Some(sign)=retained_order(a,projected,edge,c){
            tested+=1;loss=loss.max((-sign*(observed.regions[u].color[c]-observed.regions[v].color[c])).max(0.));
        }}
    }
    Ok((tested,loss))
}
/// Final regional reconciliation operates on already styled pixels. Unlike
/// the original K01 constraint it cannot replace the Style's absolute
/// palette. A proved channel order may be restored with the smallest local
/// mean-preserving change; actual independent raster review decides whether
/// the proposal improves the production.
pub(crate) fn constrain_context(source:&Value,target:&mut Value,row:&Value,knowledge:&Value,construction:&Value,b:&mut Budget<'_>)->Result<Value>{
    constrain_context_masked(source,target,row,knowledge,construction,None,b)
}
pub(crate) fn constrain_context_masked(source:&Value,target:&mut Value,row:&Value,knowledge:&Value,construction:&Value,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<Value>{
    let scope=style_scope(knowledge,construction)?;
    let StyleScope::Numeric(style)=scope else{
        return match scope{StyleScope::Unstyled=>{constrain_masked(source,target,row,visible,b)?;Ok(json!({"scope":"unstyled-appearance"}))},
            _=>Ok(json!({"scope":"typed-style-preserved","relativeColorEvidenceAvailable":false,"colorCorrectionPerformed":false}))};
    };
    let a=parse(row)?;let projected=projected_palette(&a,style,b)?;
    let (observed,labels,n)=grid_masked(source,visible,b)?;let (mapping,geometry,variation)=styled_correspondence(&projected,&observed,b)?;
    if variation{return Ok(json!({"scope":"geometry-supported-palette-variation","geometry":geometry,"relativeColorEvidenceAvailable":false,
        "colorCorrectionPerformed":false,"absoluteCanonicalRecolor":false,"canonicalIdentityEstablished":false}));}
    let out=target["values"].as_array_mut().filter(|v|v.len()==n*3||v.len()==n*4).ok_or("E_SHAPE: styled Character target")?;
    let mut sums=[[0.;3];8];let mut counts=[0usize;8];
    for (i,&j) in labels.iter().enumerate(){
        if i%2048==0{b.check()?;}
        if j==UNOBSERVED||out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.){continue;}
        counts[j]+=1;for c in 0..3{sums[j][c]+=out[c*n+i].as_f64().ok_or("E_TYPE: styled Character output")?;}
    }
    let strength=row["strength"].as_f64().filter(|v|(0.0..=1.0).contains(v)).ok_or("E_RANGE: Character strength")?;
    let mut corrections=[[0.;3];8];let mut degree=[[0usize;3];8];let mut tested=0;let mut changed=0;
    for edge in a.contrasts.iter().flatten(){
        let [i,j]=edge.pair;let (Some(u),Some(v))=(mapping[i],mapping[j])else{continue;};
        if counts[u]==0||counts[v]==0||edge.contacts==edge.support&&!observed.contacts.contains(&[u.min(v),u.max(v)]){continue;}
        let (nu,nv)=(counts[u]as f64,counts[v]as f64);
        for c in 0..3{b.charge(64,0)?;if let Some(sign)=retained_order(&a,&projected,edge,c){
            tested+=1;let current=sums[u][c]/nu-sums[v][c]/nv;
            if sign*current>=0.{continue;}
            // Tie is enough: strict magnitudes belong to the style and
            // lighting, never to the unstyled canonical RGB.
            let shift=-strength*current;corrections[u][c]+=shift*nv/(nu+nv);corrections[v][c]-=shift*nu/(nu+nv);
            degree[u][c]+=1;degree[v][c]+=1;changed+=1;
        }}
    }
    let divisor:[f64;3]=std::array::from_fn(|c|degree.iter().map(|n|n[c]).max().unwrap_or(0).max(1)as f64);
    for (i,&j) in labels.iter().enumerate(){
        if i%2048==0{b.check()?;}
        if j==UNOBSERVED||out.len()==4*n&&out[3*n+i].as_f64()==Some(-1.){continue;}
        for c in 0..3{if degree[j][c]>0{
            let delta=corrections[j][c]/divisor[c];
            out[c*n+i]=json!((out[c*n+i].as_f64().ok_or("E_TYPE: styled Character pixel")?+delta).clamp(-1.,1.));
        }}
    }
    Ok(json!({"scope":"exact-K04-relative-color-order","relativeColorEvidenceAvailable":tested>0,"testedOrders":tested,
        "correctedOrders":changed,"absoluteCanonicalRecolor":false,"canonicalIdentityEstablished":false}))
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
        json!({"originals":rows.len(),"distinct":count,"redundant":rows.len()-count,"shapeLinks":chart["deformation"].as_array().map_or(0,Vec::len),"landmarks":chart["landmarks"].as_array().map_or(0,Vec::len),
            "atlasCharts":chart["atlas"]["charts"].as_array().map_or(0,Vec::len),"atlasAssessment":chart["atlas"]["assessment"],
            "affineViewCharts":chart["affineAtlas"]["charts"].as_array().map_or(0,Vec::len),"affineViewAssessment":chart["affineAtlas"]["assessment"],"articulatedViewCharts":chart["articulatedAtlas"]["charts"].as_array().map_or(0,Vec::len),
            "articulatedViewAssessment":chart["articulatedAtlas"]["assessment"],"angularViewCharts":chart["polarAtlas"]["charts"].as_array().map_or(0,Vec::len),
            "angularViewAssessment":chart["polarAtlas"]["assessment"],"canonicalWrite":false})))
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
        out["alignment"]=b.with_memory_cap(free,|b|crate::visual_landmarks::rigid_correspondence(&rows[i]["regional"]["chart"],&q["survey"],b))?;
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
    // Complete ordinary rigid/contrast inspection first. A wider geometric
    // family must not consume the work or byte allowance of already supported
    // evidence. Lend only the residual scope after reserving base output.
    let (_,mut output)=crate::native_program::canonical_extent(&result,ram,0)?;
    let limit=b.limits.work;
    let mut supporting=0usize;
    for (i,row) in rows.iter().enumerate(){
        if ranges[i].is_none()||row["regional"]["chart"].get("affineAtlas").is_none(){continue;}
        b.check()?;
        let reserve=output.div_ceil(64).saturating_add(64);
        if reserve>limit.saturating_sub(b.work){break;}
        b.limits.work=limit-reserve;
        let evidence=b.with_memory_cap(available,|b|crate::visual_landmarks::affine_evidence(&row["regional"]["chart"],&q["survey"],b));
        b.limits.work=limit;
        let Some(evidence)=evidence?else{continue;};
        let Ok(bytes)=crate::native_program::value_bytes(&evidence,available,0)else{continue;};
        let Ok((_,extent))=crate::native_program::canonical_extent(&evidence,available,0)else{continue;};
        let extended=output.saturating_add(extent).saturating_add(128);
        if extended>b.limits.output_bytes.saturating_sub(b.output_bytes)||extended.div_ceil(64)>limit.saturating_sub(b.work){continue;}
        let Some(next)=available.checked_sub(bytes.saturating_add(128))else{continue;};available=next;
        output=extended;
        if evidence["state"]=="positive-geometric-witness"{supporting+=1;}
        result["comparisons"][i]["alignment"]["affineEvidence"]=evidence;
    }
    // Multiple hypotheses may share a plausible projected pattern. Neither
    // a sole nor a shared positive-only geometry is an acceptance threshold.
    if supporting>0&&available>=256&&output.saturating_add(256)<=b.limits.output_bytes.saturating_sub(b.output_bytes)&&
        output.saturating_add(256).div_ceil(64)<=limit.saturating_sub(b.work){
        result["affineViewAlternatives"]=json!({"supported":supporting,"identityAssigned":false,"canonicalWrite":false});
        available=available.saturating_sub(256);output=output.saturating_add(256);
    }
    let alternatives:[(&str,&str,fn(&Value,&Value,&mut Budget<'_>)->Result<Option<Value>>);6]=[
        ("articulatedAtlas","articulatedEvidence",crate::visual_landmarks::articulated_evidence),
        ("polarAtlas","angularEvidence",crate::visual_landmarks::angular_evidence),
        ("registeredAtlas","registeredLocalEvidence",crate::visual_landmarks::registered_evidence),
        ("registeredAngularAtlas","registeredAngularEvidence",crate::visual_landmarks::registered_angular_evidence),
        ("chromaticAtlas","chromaticEvidence",crate::visual_landmarks::chromatic_evidence),
        ("curvedAngularAtlas","curvedAngularEvidence",crate::visual_landmarks::curved_evidence)];
    for (atlas,field,query) in alternatives{for (i,row) in rows.iter().enumerate(){
        if ranges[i].is_none()||row["regional"]["chart"].get(atlas).is_none(){continue;}
        b.check()?;
        let reserve=output.div_ceil(64).saturating_add(64);
        if reserve>limit.saturating_sub(b.work){break;}
        b.limits.work=limit-reserve;
        let evidence=b.with_memory_cap(available,|b|query(&row["regional"]["chart"],&q["survey"],b));
        b.limits.work=limit;
        let Some(evidence)=evidence?else{continue;};
        let Ok(bytes)=crate::native_program::value_bytes(&evidence,available,0)else{continue;};
        let Ok((_,extent))=crate::native_program::canonical_extent(&evidence,available,0)else{continue;};
        let extended=output.saturating_add(extent).saturating_add(128);
        if extended>b.limits.output_bytes.saturating_sub(b.output_bytes)||extended.div_ceil(64)>limit.saturating_sub(b.work){continue;}
        let Some(next)=available.checked_sub(bytes.saturating_add(128))else{continue;};available=next;output=extended;
        result["comparisons"][i]["alignment"][field]=evidence;
    }}
    b.output(&result)?;Ok(result)
}

// Matching here observes the actual visible result, independent of the
// constraint pass. Missing canonical contacts cannot be offset by color.
pub(crate) fn audit(pixels:&[Rgb],w:usize,h:usize,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    audit_context(pixels,w,h,row,&Value::Null,&Value::Null,b)
}
pub(crate) fn audit_context(pixels:&[Rgb],w:usize,h:usize,row:&Value,knowledge:&Value,construction:&Value,b:&mut Budget<'_>)->Result<Value>{
    audit_context_masked(pixels,w,h,row,knowledge,construction,None,b)
}
pub(crate) fn audit_context_masked(pixels:&[Rgb],w:usize,h:usize,row:&Value,knowledge:&Value,construction:&Value,visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<Value>{
    let a=parse(row)?;
    let scope=style_scope(knowledge,construction)?;
    let projected=if let StyleScope::Numeric(style)=scope{Some(projected_palette(&a,style,b)?)}else{None};
    let model=projected.as_ref().unwrap_or(&a);
    let (observed,_)=graph_masked(pixels,w,h,visible,b)?;
    let color_weight=if matches!(scope,StyleScope::Typed){0.}else{1.};
    let (mapping,style_geometry,variation)=if matches!(scope,StyleScope::Numeric(_)){
        let (mapping,geometry,variation)=styled_correspondence(model,&observed,b)?;(mapping,Some(geometry),variation)
    }else{(if matches!(scope,StyleScope::Unstyled){align(&a.graph,&observed,b)?}else{style_mapping(model,&observed,color_weight,b)?},None,false)};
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
    let geometry=if let Some(row)=style_geometry{row}else{region_geometry::observe_weighted(model,&observed,&mapping,color_weight,b)?};
    let (color_scope,color_residual,tested,expected)=match scope{
        StyleScope::Unstyled=>("absolute-observed-appearance",json!(chroma),0,0),
        StyleScope::Typed=>("typed-style-geometry-only",Value::Null,0,0),
        StyleScope::Numeric(_) if variation=>("geometry-supported-palette-variation",Value::Null,0,0),
        StyleScope::Numeric(_)=>{let (n,residual)=relative_measure(&a,model,&observed,&mapping,b)?;
            let expected=a.contrasts.iter().flatten().map(|edge|(0..3).filter(|&c|retained_order(&a,model,edge,c).is_some()).count()).sum::<usize>();
            ("exact-K04-relative-color-order",if n>0{json!(residual)}else{Value::Null},n,expected)}
    };
    Ok(json!({"geometry":geometry,"missingStableRegions":missing,"lostContacts":broken,
        "maxCenterDrift":displacement,"excessColorDistance":color_residual,"colorEvidenceScope":color_scope,
        "relativeColorOrdersObserved":tested,"relativeColorOrdersExpected":expected,"absoluteColorCompared":matches!(scope,StyleScope::Unstyled),
        "observationScope":if visible.is_some(){"partially-visible-subject"}else{"complete-bounded-subject"},
        "visibleSamples":visible.map_or(pixels.len(),|v|v.iter().filter(|x|**x).count()),
        "unobservedSamples":visible.map_or(0,|v|v.iter().filter(|x|!**x).count())}))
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
    fn tensor(pixels:&[Rgb])->Value{
        json!({"shape":[1,3,32,32],"values":(0..3).flat_map(|c|pixels.iter().map(move|p|2.*p[c]-1.)).collect::<Vec<_>>()})
    }
    fn pixels(t:&Value)->Vec<Rgb>{let values=t["values"].as_array().unwrap();let n=32*32;
        (0..n).map(|i|std::array::from_fn(|c|(values[c*n+i].as_f64().unwrap()+1.)*0.5)).collect()}
    #[test]
    fn occluded_pixels_never_enter_observed_character_geometry_or_style_correction()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let reference=scene(false);let (model,_)=construct("CH1",&[reference.clone(),reference.clone(),reference.clone()],&mut b)?;
        let character=json!({"model":model,"profile":"K01","strength":1.});
        let visible=(0..1024).map(|i|i%32<16).collect::<Vec<_>>();
        let mut hidden=reference.clone();for(i,p)in hidden.iter_mut().enumerate(){if !visible[i]{*p=[0.99,0.01,0.95];}}
        let (a,labels)=graph_masked(&reference,32,32,Some(&visible),&mut b)?;
        let (z,other_labels)=graph_masked(&hidden,32,32,Some(&visible),&mut b)?;
        assert_eq!(serde_json::to_value(a)?,serde_json::to_value(z)?);assert_eq!(labels,other_labels);
        assert!(labels.iter().enumerate().all(|(i,&label)|(label==UNOBSERVED)==!visible[i]));
        let audit_a=audit_context_masked(&reference,32,32,&character,&Value::Null,&Value::Null,Some(&visible),&mut b)?;
        let audit_z=audit_context_masked(&hidden,32,32,&character,&Value::Null,&Value::Null,Some(&visible),&mut b)?;
        assert_eq!(audit_a,audit_z);assert_eq!(audit_a["visibleSamples"],512);
        let source=tensor(&hidden);let mut proposed=source.clone();
        let _=constrain_context_masked(&source,&mut proposed,&character,&Value::Null,&Value::Null,Some(&visible),&mut b)?;
        for c in 0..3{for i in 0..1024{if !visible[i]{assert_eq!(source["values"][c*1024+i],proposed["values"][c*1024+i]);}}}
        Ok(())
    }
    #[test]
    fn selected_style_palette_is_not_replaced_by_unstyled_character_colors()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let reference=scene(false);let (model,_)=construct("CH1",&[reference.clone(),reference.clone(),reference.clone()],&mut b)?;
        let character=json!({"model":model,"profile":"K01","strength":1.});
        let tone=json!({"model":{"kind":"Tone","quantiles":[[0.0,0.2,0.6],[0.02,0.3,0.65],[0.04,0.4,0.7],[0.06,0.5,0.75],[0.08,0.6,0.8]]},"profile":"K04","strength":1.});
        let source=tensor(&reference);
        let mut conditioned=source.clone();constrain(&source,&mut conditioned,&character,&mut b)?;
        let expected=crate::visual_transfer::apply(conditioned,&json!([tone]),&mut b)?;
        let actual=crate::visual_transfer::apply(source.clone(),&json!([character,tone]),&mut b)?;
        assert_eq!(actual,expected);
        let mut corrected=actual.clone();let cooperation=constrain_context(&actual,&mut corrected,&character,&json!([tone]),&Value::Null,&mut b)?;
        assert_eq!(cooperation["absoluteCanonicalRecolor"],false);assert_eq!(corrected,actual);
        let unstyled=audit(&pixels(&actual),32,32,&character,&mut b)?;
        let observed=audit_context(&pixels(&actual),32,32,&character,&json!([tone]),&Value::Null,&mut b)?;
        assert_eq!(observed["absoluteColorCompared"],false);
        assert!(unstyled["excessColorDistance"].as_f64().unwrap()>0.);
        assert!(observed["excessColorDistance"].as_f64().unwrap_or(0.)<=1e-12);
        Ok(())
    }
    #[test]
    fn unknown_typed_style_preserves_rendered_palette_without_fabricated_color_evidence()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        let reference=scene(false);let (model,_)=construct("CH1",&[reference.clone(),reference.clone(),reference],&mut b)?;
        let row=json!({"model":model,"strength":1.});let actual=tensor(&scene(true));let mut proposed=actual.clone();
        let construction=json!({"styleAuthority":{"profile":"K04","namespace":"signed-style","revision":"kept"}});
        let cooperation=constrain_context(&actual,&mut proposed,&row,&json!([]),&construction,&mut b)?;
        assert_eq!(cooperation["colorCorrectionPerformed"],false);assert_eq!(actual,proposed);
        let measured=audit_context(&pixels(&actual),32,32,&row,&json!([]),&construction,&mut b)?;
        assert!(measured["excessColorDistance"].is_null());assert_eq!(measured["colorEvidenceScope"],"typed-style-geometry-only");
        Ok(())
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

#[cfg(test)]
mod affine_regional_tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn survey(source:char,affine:bool)->Value{
        let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,
            0x3333333333333333,0x00ff00ff00ff00ff,0x5555aaaa5555aaaa];
        let positions=[[20,20],[80,20],[20,80],[80,80],[50,45],[100,65]];
        let cell=[1.,0.4,0.5,0.6,0.1,0.1,0.,0.1,0.,0.,0.1,0.1,0.1,0.1];
        json!({"schema":"asterion.raster-survey/1","sha256":source.to_string().repeat(64),"coverageDigest":"a".repeat(64),
            "width":400,"height":400,"covered":160000,"cells":vec![cell;16],
            "landmarks":positions.iter().zip(descriptors).map(|(p,descriptor)|{
                let [x,y]=p.map(|n|n as f64);
                let (u,v)=if affine{(1.6*x+1.1*y+20.,0.1*x+0.45*y+40.)}else{(x,y)};
                json!([u.round()as u64,v.round()as u64,format!("{descriptor:016x}"),1.])
            }).collect::<Vec<_>>()})
    }
    #[test]fn ordinary_regional_comparison_retains_affine_witness_without_changing_identity_or_rigid_evidence(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        let images=vec![(0..1024).map(|i|{
            let x=i%32;let y=i/32;
            if (5..10).contains(&x)&&(8..21).contains(&y){[0.8,0.2,0.2]}
            else if (14..19).contains(&x)&&(8..21).contains(&y){[0.2,0.8,0.2]}
            else{[0.45;3]}
        }).collect::<Vec<_>>();3];
        let (model,_)=construct("fixture-character",&images,&mut b).unwrap();
        let pixels=(0..3).flat_map(|c|images[0].iter().map(move|p|p[c]*2.-1.)).collect::<Vec<_>>();
        let rows=vec![survey('1',false),survey('2',false),survey('3',false),survey('4',true)];
        let chart=crate::visual_landmarks::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        let mut baseline=chart.clone();baseline.as_object_mut().unwrap().remove("affineAtlas");
        let original=survey('5',true);
        let make=|chart:Value|json!({"media":{"shape":[1,3,32,32],"values":pixels},"survey":original,
            "roster":[{"model":model,"regional":{"schema":"asterion.character-survey/1","chart":chart,"distinct":4,
                "intervals":vec![[-2.,2.];144],"sources":rows.iter().map(|r|&r["sha256"]).collect::<Vec<_>>()}}]});
        let before=regional_comparison(&make(baseline),&mut b).unwrap();
        let after=regional_comparison(&make(chart),&mut b).unwrap();
        assert_eq!(after["comparisons"][0]["alignment"]["aligned"],before["comparisons"][0]["alignment"]["aligned"]);
        assert_eq!(after["comparisons"][0]["hypothesis"],before["comparisons"][0]["hypothesis"]);
        assert_eq!(after["comparisons"][0]["identity"],Value::Null);
        assert_eq!(after["comparisons"][0]["alignment"]["affineEvidence"]["aligned"].as_array().unwrap().len(),6);
        assert_eq!(after["affineViewAlternatives"]["supported"],1);
    }
    #[test]fn ordinary_regional_comparison_resolves_registered_repeated_details_but_not_identity(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let images=vec![(0..1024).map(|i|{
            let x=i%32;let y=i/32;
            if (5..10).contains(&x)&&(8..21).contains(&y){[0.8,0.2,0.2]}
            else if (14..19).contains(&x)&&(8..21).contains(&y){[0.2,0.8,0.2]}
            else{[0.45;3]}
        }).collect::<Vec<_>>();3];
        let (model,_)=construct("fixture-character",&images,&mut b).unwrap();
        let pixels=(0..3).flat_map(|c|images[0].iter().map(move|p|p[c]*2.-1.)).collect::<Vec<_>>();
        let source=|id:char,affine:bool|{
            let mut row=survey(id,affine);
            for i in 3..6{row["landmarks"][i][2]=json!("3333333333333333");}
            row
        };
        let rows=vec![source('1',false),source('2',false),source('3',false),source('4',true)];
        let chart=crate::visual_landmarks::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        assert_eq!(chart["registeredAtlas"]["assessment"]["newlySupportedOriginals"],1);
        let mut baseline=chart.clone();baseline.as_object_mut().unwrap().remove("registeredAtlas");
        let make=|chart:Value|json!({"media":{"shape":[1,3,32,32],"values":pixels},"survey":source('5',true),
            "roster":[{"model":model,"regional":{"schema":"asterion.character-survey/1","chart":chart,"distinct":4,
                "intervals":vec![[-2.,2.];144],"sources":rows.iter().map(|r|&r["sha256"]).collect::<Vec<_>>()}}]});
        let before=regional_comparison(&make(baseline),&mut b).unwrap();
        let after=regional_comparison(&make(chart),&mut b).unwrap();
        let candidate=&after["comparisons"][0];
        assert_eq!(candidate["alignment"]["aligned"],before["comparisons"][0]["alignment"]["aligned"]);
        assert_eq!(candidate["hypothesis"],before["comparisons"][0]["hypothesis"]);
        assert_eq!(candidate["identity"],Value::Null);
        assert_eq!(candidate["alignment"]["registeredLocalEvidence"]["registeredAdditionalMatches"],3);
    }
    #[test]fn ordinary_regional_comparison_retains_new_articulated_support_without_modifying_old_hypothesis(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let images=vec![(0..1024).map(|i|{
            let x=i%32;let y=i/32;
            if (5..10).contains(&x)&&(8..21).contains(&y){[0.8,0.2,0.2]}
            else if (14..19).contains(&x)&&(8..21).contains(&y){[0.2,0.8,0.2]}
            else{[0.45;3]}
        }).collect::<Vec<_>>();3];
        let (model,_)=construct("fixture-character",&images,&mut b).unwrap();
        let pixels=(0..3).flat_map(|c|images[0].iter().map(move|p|p[c]*2.-1.)).collect::<Vec<_>>();
        let source=|id:char,mode:u8|{
            let mut row=survey(id,false);row["width"]=json!(600);row["height"]=json!(600);row["covered"]=json!(360000);
            let positions:[[f64;2];8]=[[100.,80.],[100.,140.],[40.,60.],[30.,130.],[65.,180.],[160.,60.],[175.,130.],[145.,180.]];
            let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,0x3333333333333333,
                0x00ff00ff00ff00ff,0x5555aaaa5555aaaa,0x9696969696969696,0x6969696969696969];
            row["landmarks"]=json!(positions.iter().zip(descriptors).enumerate().map(|(i,(point,code))|{
                let [x,y]=*point;let (scale,shear)=match mode{1=>(1.8,0.8),2=>(0.6,-1.2),3=>(1.4,1.5),4=>(2.0,-0.6),_=>(1.,0.)};
                let (u,v)=if i>=5{(100.+scale*(x-100.),y+shear*(x-100.)+100.)}else{(x,y+100.)};
                json!([u.round()as u64,v.round()as u64,format!("{code:016x}"),1.])
            }).collect::<Vec<_>>());row
        };
        let rows=vec![source('1',0),source('2',1),source('3',2),source('4',3)];
        let chart=crate::visual_landmarks::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        let mut baseline=chart.clone();baseline.as_object_mut().unwrap().remove("articulatedAtlas");
        let make=|chart:Value|json!({"media":{"shape":[1,3,32,32],"values":pixels},"survey":source('5',4),
            "roster":[{"model":model,"regional":{"schema":"asterion.character-survey/1","chart":chart,"distinct":4,
                "intervals":vec![[-2.,2.];144],"sources":rows.iter().map(|r|&r["sha256"]).collect::<Vec<_>>()}}]});
        let before=regional_comparison(&make(baseline),&mut b).unwrap();
        let after=regional_comparison(&make(chart),&mut b).unwrap();
        let candidate=&after["comparisons"][0];
        assert_eq!(candidate["alignment"]["aligned"],before["comparisons"][0]["alignment"]["aligned"]);
        assert_eq!(candidate["hypothesis"],before["comparisons"][0]["hypothesis"]);
        assert_eq!(candidate["identity"],Value::Null);
        assert_eq!(candidate["alignment"]["articulatedEvidence"]["aligned"].as_array().unwrap().len(),8);
    }

}

#[path="knowledge_character_variation.rs"]mod character_variation;
pub(crate) fn preserve_confirmed_variation(incumbent:&Value,candidate:&mut Value,b:&mut Budget<'_>)->Result<bool>{
    character_variation::preserve_variation(incumbent,candidate,b)
}
pub(crate) fn evaluate_confirmed_variation(incumbent:&Value,candidate:&Value,previous:&Value,input:&Value,authority:&str,revision:&str,source_sha:&str,b:&mut Budget<'_>)->Result<Value>{
    character_variation::evaluate(incumbent,candidate,previous,input,authority,revision,source_sha,b)
}
