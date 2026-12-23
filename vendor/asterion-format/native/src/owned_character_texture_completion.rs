//! Candidate continuation of a real texture field across connected, partially
//! hidden same-feature charts. Only fitted neighbor edges establish boundary
//! colors; separately captured, retained checks can veto the entire result.
use super::{count,fill_basis,indices,positive,Collector,Rgb};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

type Point=[f64;3];
pub(super) struct Settings{
    max_faces:usize,max_nodes:usize,maximum_iterations:usize,minimum_edges:usize,
    tolerance:f64,seam_tolerance:f64,
}
impl Settings{
    pub(super) fn read(scope:&Value)->Result<Self>{
        let result=Self{max_faces:count(&scope["maximumInferredFaces"])?,
            max_nodes:count(&scope["maximumControlNodes"])?,
            maximum_iterations:count(&scope["maximumIterations"])?,
            minimum_edges:count(&scope["minimumFittedBoundaryEdges"])?,
            tolerance:positive(&scope["maximumHarmonicResidual"])?,
            seam_tolerance:positive(&scope["maximumBoundaryChannelDifference"])?};
        if result.tolerance>1.||result.seam_tolerance>1.{return Err("E_TYPE: bounded normalized texture continuity tolerance".into());}
        Ok(result)
    }
}
#[derive(Clone,Copy,PartialEq,Eq,PartialOrd,Ord)]
enum Control{
    Corner(usize),
    Edge([usize;2],usize),
    Face(usize,[usize;2]),
}
fn control(face:usize,tri:[usize;3],e:[usize;3],degree:usize)->Control{
    if let Some(i)=e.iter().position(|v|*v==degree){return Control::Corner(tri[i]);}
    if let Some(zero)=e.iter().position(|v|*v==0){
        let first=(zero+1)%3;let second=(zero+2)%3;
        return if tri[first]<tri[second]{Control::Edge([tri[first],tri[second]],e[first])}
            else{Control::Edge([tri[second],tri[first]],e[second])};
    }
    Control::Face(face,[e[0],e[1]])
}
fn position(key:Control,triangles:&[[usize;3]],vertices:&[Point],degree:usize)->Point{
    let (ids,c)=match key{
        Control::Corner(i)=>return vertices[i],
        Control::Edge([i,j],k)=>([i,j,j],[k,degree-k,0]),
        Control::Face(face,[i,j])=>(triangles[face],[i,j,degree-i-j]),
    };
    std::array::from_fn(|axis|(0..3).map(|i|vertices[ids[i]][axis]*(c[i]as f64/degree as f64)).sum())
}
#[derive(Clone,Copy)]
struct Boundary{sum:Rgb,lo:Rgb,hi:Rgb,n:usize}
impl Boundary{
    fn new()->Self{Self{sum:[0.;3],lo:[1.;3],hi:[0.;3],n:0}}
    fn add(&mut self,color:Rgb){
        for i in 0..3{
            self.sum[i]+=color[i];self.lo[i]=self.lo[i].min(color[i]);self.hi[i]=self.hi[i].max(color[i]);
        }
        self.n+=1;
    }
    fn value(self)->Rgb{self.sum.map(|v|v/self.n as f64)}
    fn disagreement(self)->f64{
        let color=self.value();(0..3).fold(0f64,|m,k|m.max(color[k]-self.lo[k]).max(self.hi[k]-color[k]))
    }
}
struct Node{neighbors:BTreeMap<usize,f64>,boundary:Boundary}
struct Region{nodes:Vec<Node>,face_controls:BTreeMap<usize,Vec<usize>>,boundary_edges:Vec<[usize;2]>}
type Adjacency=Vec<[Option<(usize,usize)>;3]>;
fn adjacency(triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Adjacency>{
    b.reserve(u64::try_from(triangles.len())?.checked_mul(768).ok_or("E_LIMIT: topology for apparent texture continuation")?)?;
    let mut neighbors=vec![[None;3];triangles.len()];
    let mut edges=BTreeMap::<[usize;2],(usize,usize)>::new();
    for (face,ids) in triangles.iter().enumerate(){for k in 0..3{
        b.charge(32,c)?;
        let mut edge=[ids[k],ids[(k+1)%3]];edge.sort_unstable();
        if let Some(&(first,which))=edges.get(&edge){
            if face==first||neighbors[first][which].is_some(){return Err("E_GEOMETRY: full texture surface edge incidence is not manifold".into());}
            neighbors[face][k]=Some((first,which));neighbors[first][which]=Some((face,k));
        }else{edges.insert(edge,(face,k));}
    }}
    Ok(neighbors)
}
fn keys(role:&Value)->Option<(&str,u64)>{
    Some((role["feature"].as_str()?,role["regionSeedFace"].as_u64()?))
}
fn eligible(chart:&Value)->bool{
    matches!(chart["state"].as_str(),Some("insufficient-independent-visible-texture-coverage"|"rank-deficient-texture-chart"))
}
fn fitted(chart:&Value)->bool{chart["state"]=="independently-supported-nonuniform-diffuse-chart"}
fn region(face_indices:&[usize],island:&BTreeSet<usize>,neighbors:&Adjacency,roles:&[Value],charts:&[Value],
    vertices:&[Point],triangles:&[[usize;3]],settings:&Settings,degree:usize,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Region>>{
    let mut index=BTreeMap::new();let mut nodes=Vec::<Node>::new();let mut positions=Vec::new();
    let mut face_controls=BTreeMap::new();let mut boundary_edges=Vec::new();
    for &face in face_indices{
        b.reserve(u64::try_from(n)?.checked_mul(16).and_then(|v|v.checked_add(192)).ok_or("E_LIMIT: local texture control incidence")?)?;
        let mut ids=Vec::with_capacity(n);
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(64,c)?;
            let key=control(face,triangles[face],[i,j,degree-i-j],degree);
            let id=if let Some(&known)=index.get(&key){known}else{
                if nodes.len()>=settings.max_nodes{return Err("E_LIMIT: actual connected texture control nodes".into());}
                b.reserve(384)?;let id=nodes.len();
                let p=position(key,triangles,vertices,degree);
                if p.iter().any(|v|!v.is_finite()){return Ok(None);}
                positions.push(p);nodes.push(Node{neighbors:BTreeMap::new(),boundary:Boundary::new()});
                index.insert(key,id);id
            };
            ids.push(id);
        }}
        face_controls.insert(face,ids);
    }
    for &face in face_indices{
        let local=&face_controls[&face];
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(32,c)?;
            let source=[i,j,degree-i-j];let a=local[indices(degree,i,j)];
            for from in 0..3{for to in 0..3{
                if from==to||source[from]==0{continue;}
                let mut next=source;next[from]-=1;next[to]+=1;
                let z=local[indices(degree,next[0],next[1])];
                if a>=z||nodes[a].neighbors.contains_key(&z){continue;}
                let p=positions[a];let q=positions[z];
                let distance=(p[0]-q[0]).hypot(p[1]-q[1]).hypot(p[2]-q[2]);
                let weight=1./distance;if !weight.is_finite()||weight<=0.{return Ok(None);}
                b.reserve(160)?;nodes[a].neighbors.insert(z,weight);nodes[z].neighbors.insert(a,weight);
            }}
        }}
        let role=keys(&roles[face]);
        for e in 0..3{
            b.charge(32,c)?;
            let Some((peer,_))=neighbors[face][e]else{continue;};
            if island.contains(&peer)||keys(&roles[peer])!=role||!fitted(&charts[peer]){continue;}
            let edge=[triangles[face][e],triangles[face][(e+1)%3]];
            let peer_corners=edge.map(|v|triangles[peer].iter().position(|w|*w==v));
            let [Some(a),Some(z)]=peer_corners else{return Err("E_INVARIANT: corresponding fitted texture edge".into());};
            let controls=charts[peer]["controls"].as_array().filter(|v|v.len()==n)
                .ok_or("E_INVARIANT: actual fitted neighbor controls")?;
            b.reserve(128)?;boundary_edges.push([face,peer]);
            for i in 0..=degree{
                b.charge(64,c)?;
                let mut here=[0;3];here[e]=i;here[(e+1)%3]=degree-i;
                let mut there=[0;3];there[a]=i;there[z]=degree-i;
                let row=&controls[indices(degree,there[0],there[1])];
                let color=super::super::tuple::<3>(row)?;
                if color.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_INVARIANT: already verified edge diffuse domain".into());}
                let at=local[indices(degree,here[0],here[1])];nodes[at].boundary.add(color);
            }
        }
    }
    if boundary_edges.len()<settings.minimum_edges{return Ok(None);}
    Ok(Some(Region{nodes,face_controls,boundary_edges}))
}

fn solve(region:&Region,settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<Rgb>,f64,f64)>>{
    let mut max_seam=0f64;let mut total=Boundary::new();
    for node in &region.nodes{
        b.charge(32,c)?;
        if node.neighbors.is_empty(){return Ok(None);}
        if node.boundary.n>0{max_seam=max_seam.max(node.boundary.disagreement());total.add(node.boundary.value());}
    }
    if total.n==0||max_seam>settings.seam_tolerance{return Ok(None);}
    // Verify covered connectedness rather than assuming every emitted
    // control alias is attached to known boundary color.
    b.reserve(u64::try_from(region.nodes.len())?.checked_mul(128).ok_or("E_LIMIT: texture continuation solve workspace")?)?;
    let mut seen=vec![false;region.nodes.len()];let mut queue=Vec::new();
    for (id,node) in region.nodes.iter().enumerate(){
        if node.boundary.n>0{seen[id]=true;queue.push(id);}
    }
    while let Some(id)=queue.pop(){for &i in region.nodes[id].neighbors.keys(){
        b.charge(1,c)?;if !seen[i]{seen[i]=true;queue.push(i);}
    }}
    if seen.iter().any(|v|!*v){return Ok(None);}
    let mut values=region.nodes.iter().map(|n|if n.boundary.n>0{n.boundary.value()}else{total.value()}).collect::<Vec<_>>();
    let operator=|node:&Node,values:&[Rgb],b:&mut Budget|->Result<Option<Rgb>>{
        b.charge(u64::try_from(node.neighbors.len())?.checked_mul(32).ok_or("E_LIMIT: actual texture control adjacency work")?,c)?;
        let sum=node.neighbors.values().copied().sum::<f64>();
        if !sum.is_finite()||sum<=0.{return Ok(None);}
        let result=std::array::from_fn::<_,3,_>(|k|node.neighbors.iter().map(|(&id,weight)|values[id][k]*(*weight/sum)).sum::<f64>());
        if result.iter().any(|v|!v.is_finite()||*v<0.||*v>1.){return Ok(None);}
        Ok(Some(result))
    };
    for _ in 0..settings.maximum_iterations{
        for (i,node) in region.nodes.iter().enumerate(){
            if node.boundary.n>0{continue;}
            let Some(value)=operator(node,&values,b)?else{return Ok(None);};values[i]=value;
        }
        let mut residual=0f64;
        for (i,node) in region.nodes.iter().enumerate(){
            if node.boundary.n>0{continue;}
            let Some(checked)=operator(node,&values,b)?else{return Ok(None);};
            for (j,&expected) in checked.iter().enumerate(){residual=residual.max((expected-values[i][j]).abs());}
        }
        if residual<=settings.tolerance{return Ok(Some((values,residual,max_seam)));}
    }
    Ok(None)
}
fn verify_face(collector:&Collector<'_>,face:usize,controls:&[Rgb],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let rows=&collector.faces[face];
    b.reserve(u64::try_from(rows.len())?.checked_mul(256).and_then(|v|v.checked_add(u64::try_from(controls.len()).ok()?.checked_mul(64)?))
        .ok_or("E_LIMIT: actual continued texture observation workspace")?)?;
    let check=rows.iter().filter(|r|collector.views[r.capture].heldout).collect::<Vec<_>>();
    let independent=collector.independent(&check,b,c)?;
    if independent.len()<collector.settings.min_check{return Ok(None);}
    let mut basis=vec![0.;controls.len()];let mut old=vec![0.;controls.len()];
    let mut maximum_fit=0f64;let mut maximum_check=0f64;
    let degree=collector.settings.degree;
    for row in rows{
        let view=&collector.views[row.capture];let maximum=if view.heldout{&mut maximum_check}else{&mut maximum_fit};
        for sample in &row.pixels{
            fill_basis(degree,sample.weights,&mut basis,&mut old,b,c)?;
            b.charge(u64::try_from(controls.len())?.checked_mul(12).ok_or("E_LIMIT: continued texture color observation")?,c)?;
            let projected:Rgb=std::array::from_fn(|k|basis.iter().zip(controls).map(|(basis,control)|basis*control[k]).sum());
            let error=(0..3).fold(0f64,|worst,k|worst.max((projected[k]-sample.rgb[k]).abs()))
                +view.uncertainty+degree as f64*sample.localization_error+controls.len()as f64*(degree as f64+1.)*128.*f64::EPSILON;
            if !error.is_finite(){return Ok(None);}
            *maximum=maximum.max(error);
        }
    }
    if maximum_fit>collector.settings.fit_limit||maximum_check>collector.settings.check_limit{return Ok(None);}
    b.reserve(u64::try_from(independent.len())?.checked_mul(384).and_then(|v|v.checked_add(512))
        .ok_or("E_LIMIT: retained continued texture observation")?)?;
    Ok(Some(json!({"maximumFitChannelResidualWithUncertainty":maximum_fit,"maximumHeldoutChannelResidualWithUncertainty":maximum_check,
        "heldoutIndependentViews":independent.len(),"heldout":independent.iter().map(|row|
            json!({"root":collector.views[row.capture].root,"visibleTexels":row.pixels.len()})).collect::<Vec<_>>()})))
}
pub(super) fn apply(collector:&Collector<'_>,charts:&mut [Value],semantics:&Value,vertices:&[Point],triangles:&[[usize;3]],
    settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(roles)=semantics["faceAssignments"].as_array().filter(|r|r.len()==charts.len())else{
        return Ok(json!({"state":"unresolved-no-independent-semantic-scope","inferredFaces":0}));
    };
    let neighbors=adjacency(triangles,b,c)?;
    let mut checked=vec![false;charts.len()];let mut completed=0usize;let mut assessed=0usize;let mut attempted=0usize;
    let mut summaries=Vec::new();
    for seed in 0..charts.len(){
        b.charge(16,c)?;
        let Some(role)=keys(&roles[seed]).filter(|_|!checked[seed]&&eligible(&charts[seed]))else{continue;};
        let baseline=b.live_bytes;
        let mut island=BTreeSet::new();let mut pending=Vec::new();let mut faces=Vec::new();
        b.reserve(256)?;island.insert(seed);pending.push(seed);checked[seed]=true;
        while let Some(face)=pending.pop(){
            b.charge(32,c)?;faces.push(face);
            for (peer,_) in neighbors[face].iter().copied().flatten(){
                if checked[peer]||keys(&roles[peer])!=Some(role)||!eligible(&charts[peer]){continue;}
                b.reserve(256)?;island.insert(peer);pending.push(peer);checked[peer]=true;
            }
        }
        attempted=attempted.checked_add(faces.len()).ok_or("E_LIMIT: actual requested connected texture continuation faces")?;
        if attempted>settings.max_faces{return Err("E_LIMIT: aggregate inferred texture face allowance".into());}
        assessed+=1;let component_faces=faces.len();
        let mut candidate=Vec::new();let mut summary=Value::Null;
        let geometry=region(&faces,&island,&neighbors,roles,charts,vertices,triangles,settings,
            collector.settings.degree,collector.settings.controls,b,c)?;
        if let Some(geometry)=geometry{
            if let Some((solved,residual,seam))=solve(&geometry,settings,b,c)?{
                for &face in &faces{
                    let ids=&geometry.face_controls[&face];
                    b.reserve(u64::try_from(ids.len())?.checked_mul(256).and_then(|v|v.checked_add(4096))
                        .ok_or("E_LIMIT: provisional continued texture charts")?)?;
                    let controls=ids.iter().map(|&id|solved[id]).collect::<Vec<_>>();
                    let Some(observed)=verify_face(collector,face,&controls,b,c)?else{break;};
                    candidate.push((face,json!({"face":face,"state":"independently-checked-inferred-diffuse-texture-from-verified-boundaries",
                        "controls":controls,"appearanceAuthority":"inferred; never an observed canonical texture","continuation":{
                            "layer":semantics["layer"],"feature":role.0,"nativeRegionSeedFace":role.1,"continuationSeedFace":seed,
                            "independentColorObservation":observed}})));
                }
                if candidate.len()==component_faces{
                    b.reserve(u64::try_from(component_faces)?.checked_mul(96).and_then(|v|
                        v.checked_add(u64::try_from(geometry.boundary_edges.len()).ok()?.checked_mul(192)?))
                        .and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: actual connected texture receipt")?)?;
                    summary=json!({"continuationSeedFace":seed,"nativeRegionSeedFace":role.1,"feature":role.0,
                        "faces":faces,"maximumHarmonicResidual":residual,"maximumBoundaryChannelDifference":seam,
                        "fittedBoundaryEdges":geometry.boundary_edges});
                }
            }
        }
        drop(faces);drop(island);
        // No partial component adoption; no subsequent island treats newly
        // inferred color as a measured or independently fitted boundary.
        if candidate.len()!=component_faces{
            drop(candidate);drop(summary);b.live_bytes=baseline;continue;
        }
        let summary_bytes=crate::native_program::value_bytes(&summary,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let bytes=candidate.iter().try_fold(summary_bytes.checked_add(96).ok_or("E_LIMIT: texture region retention")?,|acc,(_,chart)|->Result<u64>{
            let size=crate::native_program::value_bytes(chart,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            Ok(acc.checked_add(size).ok_or("E_LIMIT: complete continued texture chart extent")?)
        })?;
        b.live_bytes=baseline;b.reserve(bytes)?;
        completed=completed.checked_add(candidate.len()).ok_or("E_LIMIT: verified continuation result count")?;
        for (face,chart) in candidate{charts[face]=chart;}
        summaries.push(summary);

    }
    drop(neighbors);drop(checked);
    b.release(u64::try_from(triangles.len())?.checked_mul(768).ok_or("E_LIMIT: texture topology workspace release")?);
    Ok(json!({"state":if completed>0{"independently-checked-inferred-charts"}else{"unresolved-no-evidence-supported-continuation"},
        "eligibleFaces":attempted,"connectedRegionsAssessed":assessed,"inferredFaces":completed,"regions":summaries,"canonicalMutation":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use super::super::{Capture,FaceView,Sample,Settings as TextureSettings};

    #[test]
    fn connected_gap_uses_measured_edge_charts_and_requires_every_independent_face_check(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let texture_settings=TextureSettings::read(&json!({"degree":3,"maximumSamples":64,"maximumControlPoints":10,
            "minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,
            "minimumRelativePivot":1e-8,"maximumFitChannelError":0.03,"maximumHeldoutChannelError":0.03})).unwrap();
        let checked=Settings::read(&json!({"maximumInferredFaces":2,"maximumControlNodes":32,"maximumIterations":256,
            "minimumFittedBoundaryEdges":3,"maximumHarmonicResidual":1e-9,"maximumBoundaryChannelDifference":1e-9})).unwrap();
        let vertices=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let triangles=[[0,2,1],[0,1,3],[1,2,3],[2,0,3]];
        let rgb=[0.35,0.5,0.75];
        let samples=[[0.8,0.1,0.1],[0.1,0.8,0.1],[0.1,0.1,0.8]].into_iter().enumerate().map(|(i,weights)|
            Sample{rgb,weights,coverage:(1<<i),localization_error:1e-12}).collect::<Vec<_>>();
        let mut collector=Collector::new(texture_settings,4,&mut b).unwrap();
        collector.views.push(Capture{root:"independent-check",work:"observed-outside-fit",pins:vec!["capture-new"],heldout:true,uncertainty:0.002});
        collector.faces[0].push(FaceView{capture:0,pixels:samples.clone(),supports_whole_chart:true});
        collector.faces[1].push(FaceView{capture:0,pixels:samples.clone(),supports_whole_chart:true});
        let state=json!({"faceAssignments":(0..4).map(|face|json!({"face":face,"feature":"character:approved-coat","regionSeedFace":0}))
            .collect::<Vec<_>>(),"layer":"enrolled-material-region"});
        let missing=json!({"state":"insufficient-independent-visible-texture-coverage","controls":null});
        let fitted=json!({"state":"independently-supported-nonuniform-diffuse-chart","controls":vec![rgb;10]});
        let mut charts=vec![missing.clone(),missing.clone(),fitted.clone(),fitted.clone()];
        let result=apply(&collector,&mut charts,&state,&vertices,&triangles,&checked,&mut b,&c).unwrap();
        assert_eq!(result["inferredFaces"],2);
        for chart in &charts[..2]{
            assert_eq!(chart["state"],"independently-checked-inferred-diffuse-texture-from-verified-boundaries");
            assert!(chart["controls"].as_array().unwrap().iter().all(|color|
                (color[0].as_f64().unwrap()-0.35).abs()<1e-10));
        }
        collector.faces[1][0].pixels[0].rgb=[0.9,0.5,0.75];
        let mut charts=vec![missing.clone(),missing,fitted.clone(),fitted];
        let result=apply(&collector,&mut charts,&state,&vertices,&triangles,&checked,&mut b,&c).unwrap();
        assert_eq!(result["inferredFaces"],0);
        assert!(charts[0]["controls"].is_null()&&charts[1]["controls"].is_null());
        // A trusted owner feature constraint is necessary: no cross-feature
        // cloth color spills into a different surface role.
        let mut state=state;
        state["faceAssignments"][2]["feature"]=json!("character:distinct-material");
        assert_eq!(apply(&collector,&mut charts,&state,&vertices,&triangles,&checked,&mut b,&c).unwrap()["inferredFaces"],0);
    }
}
