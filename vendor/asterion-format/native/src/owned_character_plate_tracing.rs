//! Reusable 2D boundary candidates from the independently measured native
//! raster span domain. Topology is derived, not named. Exact re-rasterization
//! verifies the resulting editable paths and keeps holes/islands distinct.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type XY=[usize;2];
type Span=[usize;2];
type Rows=BTreeMap<usize,Vec<Span>>;
#[derive(Clone,Copy)]struct Edge{a:XY,b:XY}
fn magnitude(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual native plate raster coordinate")?)?)}
fn limit(value:&Value,key:&str)->Result<usize>{
    let n=magnitude(&value[key])?;
    if n==0{Err("E_LIMIT: actual positive native plate vectorization grant".into())}else{Ok(n)}
}
fn spans(value:&Value,width:usize,height:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Rows,u128)>{
    let input=value.as_array().ok_or("E_TYPE: decoded native plate region spans")?;
    if input.len()>maximum{return Err("E_LIMIT: actual source region span count".into());}
    b.reserve(u64::try_from(input.len())?.checked_mul(192).ok_or("E_LIMIT: original plate region extent")?)?;
    let mut rows=Rows::new();let mut size=0u128;let mut previous=None;
    for item in input{
        b.charge(32,c)?;
        let item=item.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: exact measured native plate span")?;
        let y=magnitude(&item[0])?;let a=magnitude(&item[1])?;let z=magnitude(&item[2])?;
        if y>=height||a>=z||z>width||previous.is_some_and(|(py,pz)|py>y||py==y&&pz>a){
            return Err("E_INTEGRITY: ordered nonoverlapping measured raster spans".into());}
        let row=rows.entry(y).or_default();
        if let Some(last)=row.last_mut().filter(|v|v[1]==a){last[1]=z;}else{row.push([a,z]);}
        size=size.checked_add((z-a)as u128).ok_or("E_LIMIT: actual independently measured plate area")?;
        previous=Some((y,z));
    }
    Ok((rows,size))
}
fn direction(edge:Edge)->Result<usize>{
    let [x,y]=edge.a;let [u,v]=edge.b;
    if y==v&&u>x{Ok(0)}else if x==u&&v>y{Ok(1)}
    else if y==v&&u<x{Ok(2)}else if x==u&&v<y{Ok(3)}
    else{Err("E_GEOMETRY: positive-length directed plate grid boundary".into())}
}
fn add(a:XY,z:XY,edges:&mut Vec<Edge>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(8,c)?;
    if edges.len()>=maximum{return Err("E_LIMIT: actual plate vector boundary incidence".into());}
    b.reserve(64)?;edges.push(Edge{a,b:z});Ok(())
}
fn exposed(here:&[Span],there:&[Span],y:usize,top:bool,edges:&mut Vec<Edge>,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut other=0usize;
    for &[a,z] in here{
        b.charge(8,c)?;
        while other<there.len()&&there[other][1]<=a{b.charge(4,c)?;other+=1;}
        let mut i=other;let mut at=a;
        while i<there.len()&&there[i][0]<z{
            b.charge(8,c)?;
            let [from,to]=there[i];
            if from>at{
                if top{add([at,y],[from,y],edges,maximum,b,c)?;}
                else{add([from,y],[at,y],edges,maximum,b,c)?;}
            }
            at=at.max(to);
            if at>=z{break;}
            i+=1;
        }
        if at<z{
            if top{add([at,y],[z,y],edges,maximum,b,c)?;}
            else{add([z,y],[at,y],edges,maximum,b,c)?;}
        }
    }
    Ok(())
}
fn outline(rows:&Rows,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Edge>>{
    let mut edges=Vec::new();
    for (&y,spans) in rows{
        b.charge(16,c)?;
        for &[a,z] in spans{
            add([a,y+1],[a,y],&mut edges,maximum,b,c)?;
            add([z,y],[z,y+1],&mut edges,maximum,b,c)?;
        }
        let above=y.checked_sub(1).and_then(|line|rows.get(&line)).map_or(&[][..],Vec::as_slice);
        let below=rows.get(&(y+1)).map_or(&[][..],Vec::as_slice);
        exposed(spans,above,y,true,&mut edges,maximum,b,c)?;
        exposed(spans,below,y+1,false,&mut edges,maximum,b,c)?;
    }
    Ok(edges)
}

fn circuits(edges:&[Edge],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Vec<XY>>,usize)>{
    b.reserve(u64::try_from(edges.len())?.checked_mul(256).ok_or("E_LIMIT: plate boundary traversal and topology scratch")?)?;
    let mut adjacent=BTreeMap::<XY,Vec<usize>>::new();
    for (id,edge) in edges.iter().enumerate(){b.charge(16,c)?;adjacent.entry(edge.a).or_default().push(id);}
    if adjacent.values().any(|out|out.len()>2){return Err("E_GEOMETRY: ambiguous non-grid plate boundary valence".into());}
    let mut successors=vec![0usize;edges.len()];let mut used=vec![false;edges.len()];
    for (id,edge) in edges.iter().enumerate(){
        b.charge(16,c)?;
        let enter=direction(*edge)?;
        let out=adjacent.get(&edge.b).ok_or("E_GEOMETRY: unclosed measured plate boundary")?;
        let mut offered=None;
        for turn in [1,0,3]{for &next in out{
            if direction(edges[next])?==(enter+turn)%4{offered=Some(next);break;}
        }if offered.is_some(){break;}}
        let selected=offered.ok_or("E_GEOMETRY: boundary requires a non-geometric reversal")?;
        if used[selected]{return Err("E_GEOMETRY: nonbijective directed plate boundary ambiguity".into());}
        used[selected]=true;successors[id]=selected;
    }
    used.fill(false);
    let mut loops=Vec::new();
    for seed in 0..edges.len(){
        b.charge(4,c)?;
        if used[seed]{continue;}
        if loops.len()>=maximum{return Err("E_LIMIT: actual native independent outline count".into());}
        let mut points=Vec::new();let mut current=seed;let mut previous=None;
        loop{
            b.charge(16,c)?;
            if used[current]{return Err("E_INVARIANT: incomplete directed plate traversal".into());}
            used[current]=true;
            let edge=edges[current];let heading=direction(edge)?;
            if previous!=Some(heading){points.push(edge.a);}
            previous=Some(heading);current=successors[current];
            if current==seed{break;}
        }
        // Start on a genuine corner too, not the middle of a coalesced line.
        if direction(edges[seed]).ok()==previous&&points.len()>1{points.remove(0);}
        if points.len()<4{return Err("E_GEOMETRY: nonempty actual plate contour loop".into());}
        loops.push(points);
    }
    Ok((loops,adjacent.values().filter(|out|out.len()==2).count()))
}
fn area(points:&[XY],b:&mut Budget,c:&AtomicBool)->Result<i128>{
    let mut total=0i128;
    for i in 0..points.len(){
        b.charge(8,c)?;
        let [a,z]=points[i].map(|v|v as i128);let [u,v]=points[(i+1)%points.len()].map(|v|v as i128);
        let cross=a.checked_mul(v).and_then(|x|x.checked_sub(z.checked_mul(u)?)).ok_or("E_LIMIT: actual oriented plate area product")?;
        total=total.checked_add(cross).ok_or("E_LIMIT: actual oriented plate area accumulation")?;
    }
    Ok(total)
}
fn verify_scanlines(loops:&[Vec<XY>],rows:&Rows,height:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut events=BTreeMap::<usize,Vec<(usize,i64)>>::new();
    let mut levels=BTreeSet::from([0,height]);
    for points in loops{
        for i in 0..points.len(){
            let [x,y]=points[i];let [u,v]=points[(i+1)%points.len()];
            b.charge(16,c)?;
            if x!=u{if y!=v{return Ok(false);}continue;}
            if y==v{return Ok(false);}
            let(a,z,sign)=if v>y{(y,v,1i64)}else{(v,y,-1i64)};
            b.reserve(384)?;levels.insert(a);levels.insert(z);
            events.entry(a).or_default().push((x,sign));events.entry(z).or_default().push((x,-sign));
        }
    }
    for &y in rows.keys(){b.charge(8,c)?;b.reserve(128)?;levels.insert(y);levels.insert(y+1);}
    let mut crossings=BTreeMap::<usize,i64>::new();
    for y in levels{
        b.charge(8,c)?;
        if let Some(differences)=events.remove(&y){for (x,delta) in differences{
            b.charge(12,c)?;
            let same=crossings.get(&x).copied().unwrap_or(0).checked_add(delta).ok_or("E_LIMIT: actual scanline winding count")?;
            if same==0{crossings.remove(&x);}else{crossings.insert(x,same);}
        }}
        let mut previous=0i64;let mut begin=0usize;let mut matched=0usize;
        let expected=rows.get(&y).map_or(&[][..],Vec::as_slice);
        for (&x,&delta) in &crossings{
            b.charge(8,c)?;
            let next=previous.checked_add(delta).ok_or("E_LIMIT: actual exact nonzero plate winding")?;
            if previous==0&&next!=0{begin=x;}
            if previous!=0&&next==0{
                if expected.get(matched)!=Some(&[begin,x]){return Ok(false);}
                matched+=1;
            }
            previous=next;
        }
        // Every level is either a source row (its successor was explicitly
        // emitted) or the first row of a gap whose exact winding stays fixed.
        if previous!=0||matched!=expected.len(){return Ok(false);}
    }
    Ok(true)
}
#[derive(Default)]
pub(super) struct Totals{regions:usize,spans:usize,edges:usize,loops:usize}
fn vectorize(regions:&Value,policy:&Value,totals:&mut Totals,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let size=regions["extent"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual registered independent plate extent")?;
    let width=magnitude(&size[0])?;let height=magnitude(&size[1])?;
    if width==0||height==0||u32::try_from(width).is_err()||u32::try_from(height).is_err(){return Err("E_LIMIT: actual finite registered plate extent".into());}
    let records=regions["regions"].as_array().ok_or("E_TYPE: independent measured plate region observations")?;
    let max_regions=limit(policy,"maximumRegions")?;
    totals.regions=totals.regions.checked_add(records.len()).filter(|v|*v<=max_regions)
        .ok_or("E_LIMIT: aggregate native vector region count")?;
    let max_spans=limit(policy,"maximumSourceSpans")?;let max_edges=limit(policy,"maximumBoundaryEdges")?;
    let max_loops=limit(policy,"maximumLoops")?;
    let mut curves=Vec::new();
    for region in records{
        b.charge(16,c)?;
        let Some(input)=region["spans"].as_array().filter(|r|!r.is_empty())else{continue;};
        totals.spans=totals.spans.checked_add(input.len()).filter(|v|*v<=max_spans).ok_or("E_LIMIT: simultaneous registered region spans")?;
        let baseline=b.live_bytes;
        let(rows,pixels)=spans(&region["spans"],width,height,max_spans,b,c)?;
        let edges=outline(&rows,max_edges.checked_sub(totals.edges).ok_or("E_LIMIT: aggregate boundary allowance")?,b,c)?;
        totals.edges+=edges.len();
        let (loops,pinches)=circuits(&edges,max_loops.checked_sub(totals.loops).ok_or("E_LIMIT: aggregate boundary loops")?,b,c)?;
        totals.loops+=loops.len();
        let mut sum=0i128;let mut orientation=Vec::new();
        for points in &loops{
            let area=area(points,b,c)?;
            if area==0{return Err("E_GEOMETRY: actual plate vector loop has zero oriented area".into());}
            sum=sum.checked_add(area).ok_or("E_LIMIT: exact total outlined raster region area")?;
            orientation.push(area>0);
        }
        let expected=i128::try_from(pixels)?.checked_mul(2).ok_or("E_LIMIT: exact measured raster area comparison")?;
        let confirmed=sum==expected&&verify_scanlines(&loops,&rows,height,b,c)?;
        let retained=u64::try_from(loops.iter().map(Vec::len).sum::<usize>())?.checked_mul(512)
            .and_then(|v|v.checked_add(u64::try_from(loops.len()).ok()?.checked_mul(1024)?))
            .and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: actual retained editable plate path extent")?;
        if confirmed{b.reserve(retained)?;}else{b.reserve(2048)?;}
        let candidate=if confirmed{
            let paths=loops.iter().zip(orientation).map(|(points,positive)|{
                let mut commands=Vec::with_capacity(points.len()+1);
                commands.push(json!({"op":"move","point":points[0]}));
                for point in &points[1..]{commands.push(json!({"op":"line","point":point}));}
                commands.push(json!({"op":"close"}));
                json!({"winding":if positive{"outer-clockwise"}else{"hole-counterclockwise"},"commands":commands})
            }).collect::<Vec<_>>();
            json!({"region":region["region"],"localCandidate":region["localCandidate"],"semanticState":region["semanticState"].as_str().unwrap_or("source-seeded-candidate"),
                "source":regions["source"],"state":"verified-exact-editable-observed-region",
                "visibleRasterPixels":u64::try_from(pixels)?,"pinchedBoundaryVertices":pinches,"nativePaths":paths,
                "fillRule":"nonzero","occludedPixelsInferred":false})
        }else{json!({"state":"unresolved-independent-plate-fill-disagreement","source":regions["source"],
            "region":region["region"],"localCandidate":region["localCandidate"],"nativePaths":null})};
        drop(edges);drop(rows);drop(loops);
        b.live_bytes=baseline.checked_add(if confirmed{retained}else{2048}).ok_or("E_LIMIT: retained editable region candidates")?;
        curves.push(candidate);
    }
    b.reserve(1024)?;
    Ok(json!({"state":if curves.is_empty(){"unresolved-no-observed-raster-region"}else{"native-editable-region-candidates"},
        "source":regions["source"],"extent":regions["extent"],"curves":curves,
        "scope":"observed K01 2D projections only; independent pixel-cell boundary and exact nonzero scanline proof; no inferred color or canon",
        "canonicalMutation":false}))
}
pub(super) fn acquire(regions:&Value,policy:&Value,totals:&mut Totals,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if regions["schema"]!="asterion.character-visible-regions/1"||regions["encoding"]!="row-start-inclusive-end-exclusive"{
        b.reserve(512)?;return Ok(json!({"state":"unresolved-source-calibration","curves":[],"canonicalMutation":false}));
    }
    vectorize(regions,policy,totals,b,c)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_outline_preserves_a_hole_and_a_disconnected_island_without_assigning_a_semantic(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let source=json!({"schema":"asterion.character-visible-regions/1","encoding":"row-start-inclusive-end-exclusive",
            "source":"authority-pinned-registered-plate","extent":[5,3],"regions":[{"localCandidate":"appearance-component:0",
                "semanticState":"unassigned","spans":[[0,0,3],[0,4,5],[1,0,1],[1,2,3],[2,0,3]]}]});
        let policy=json!({"maximumRegions":8,"maximumSourceSpans":16,"maximumBoundaryEdges":64,"maximumLoops":8});
        let vector=acquire(&source,&policy,&mut Totals::default(),&mut b,&c).unwrap();
        let region=&vector["curves"][0];let paths=region["nativePaths"].as_array().unwrap();
        assert_eq!(region["state"],"verified-exact-editable-observed-region");
        assert_eq!(region["visibleRasterPixels"],9);
        assert!(region["region"].is_null());
        assert_eq!(region["semanticState"],"unassigned");
        assert_eq!(paths.iter().filter(|v|v["winding"]=="outer-clockwise").count(),2);
        assert_eq!(paths.iter().filter(|v|v["winding"]=="hole-counterclockwise").count(),1);
    }
    #[test]
    fn vertex_touch_does_not_merge_islands_and_independent_scan_rejects_lost_edges(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let (rows,_)=spans(&json!([[0,0,1],[1,1,2]]),2,2,4,&mut b,&c).unwrap();
        let edges=outline(&rows,16,&mut b,&c).unwrap();
        let (mut loops,pinches)=circuits(&edges,4,&mut b,&c).unwrap();
        assert_eq!(loops.len(),2);
        assert_eq!(pinches,1);
        assert!(verify_scanlines(&loops,&rows,2,&mut b,&c).unwrap());
        loops.pop();
        assert!(!verify_scanlines(&loops,&rows,2,&mut b,&c).unwrap());
    }
}
