//! Bounded reciprocal comparison of already heldout-checked bare patches
//! against both original fitting views. No averaging, alignment or near weld.
use super::{count,inverse_camera,observe,positive,size,unproject,BareRays,ExactPatch,Face,FitCheck,Interval,Mesh,Pair,Point,RegionMap,Settings};
use crate::{native_geometry::orientation_2d,owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

pub(super) struct Limits{pub(super) patch_pairs:usize,vertex_pairs:usize,max:f64,allow_seam_rebind:bool}
impl Limits {
    pub(super) fn read(scope:&Value)->Result<Self>{
        let limits=Self{patch_pairs:size(&scope["maximumPatchPairs"])?,
            vertex_pairs:size(&scope["maximumVertexPairs"])?,max:positive(&scope["maximumMetricVertexDifferenceMetres"])?,
            allow_seam_rebind:match scope.get("allowBoundedSeamRebind"){
                None=>false,Some(v)=>v.as_bool().ok_or("E_SCOPE: signed bounded measured seam option")?,
            }};
        if limits.patch_pairs>65536||limits.vertex_pairs>4194304||limits.max>0.01{
            return Err("E_LIMIT: admitted reciprocal bare-body near support work and localization".into());
        }
        Ok(limits)
    }
}
pub(super) struct Context<'a,'p>{
    pub(super) limits:&'a Limits,pub(super) settings:&'a Settings,pub(super) pairs:&'a [Pair<'p>],
    pub(super) clouds:&'a [BareRays],pub(super) regions:&'a RegionMap,pub(super) near:f64,pub(super) band:usize,
}

pub(super) fn mesh(proof:&ExactPatch<'_>,patch:&Value,pair:&Pair<'_>,cloud:&BareRays,regions:&RegionMap,settings:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Mesh>>{
    let Some(rows)=patch["actualSourceVertexRays"].as_array().filter(|v|v.len()==proof.positions.len())else{return Ok(None);};
    b.reserve(u64::try_from(rows.len())?.checked_mul(192)
        .and_then(|v|v.checked_add(u64::try_from(proof.oriented.len()).ok()?.checked_mul(192)?))
        .ok_or("E_LIMIT: exact regional near support reopened native patch")?)?;
    let Some(inverse)=inverse_camera(&pair.matrix)else{return Ok(None);};
    let mut vertices=Vec::new();let mut index=BTreeMap::new();
    for (&position,row) in proof.positions.iter().zip(rows){
        b.charge(96,c)?;
        let pixel=count(&row["pixelIndex"])?;
        let uncertainty=positive(&row["worldCoordinateL1UncertaintyMetres"])?;
        let Some(ray)=cloud.get(&pixel)else{return Ok(None);};
        let depth=super::super::tuple::<2>(&row["bareFirstHitAxialMetres"])?;
        b.charge(regions.lookup_work(),c)?;
        if depth!=ray.bare||regions.resolve(ray)!=Some(proof.region)||
            row.get("equippedSourceFace").is_some_and(|v|v.as_u64()!=u64::try_from(ray.source_face).ok())||
            row.get("equippedSourceSubcell").is_some_and(|v|*v!=json!(ray.source_subcell)){
            return Ok(None);
        }
        let Some(expected)=unproject(pair,&inverse,pixel,depth,settings.max_vertex_error)else{return Ok(None);};
        if expected.xyz!=position.map(f64::from_bits)||expected.uncertainty!=uncertainty{return Ok(None);}
        index.insert(position,vertices.len());
        vertices.push(expected);
    }
    let mut faces=Vec::new();
    for tri in &proof.oriented{
        b.charge(48,c)?;
        faces.push(Face{vertices:tri.map(|p|index[&p]),region:proof.region,complete_fit_cell_depth_bound:0.,complete_fit_rays:0});
    }
    Ok(Some(Mesh{vertices,faces}))
}

enum Map {Absent,Exhausted,Exact(Vec<usize>,f64)}
fn l1(a:Point,z:Point)->Interval{
    (0..3).fold(Interval::exact(0.),|sum,k|{
        let diff=Interval::exact(a[k]).sub(Interval::exact(z[k]));
        sum.add(Interval::enclosing(if diff.lo<=0.&&diff.hi>=0.{0.}else{diff.lo.abs().min(diff.hi.abs())},diff.lo.abs().max(diff.hi.abs())))
    })
}
// The exact L1 acceptance can only hold within the signed one-axis
// maximum. An outward slab skips distant vertices without nominating a
// nearest point or dropping any possibly ambiguous alternative.
struct NearVertexIndex{axis:usize,entries:Vec<(f64,usize)>}
impl NearVertexIndex{
    fn build(mesh:&Mesh,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
        let count=mesh.vertices.len();
        b.reserve(u64::try_from(count)?.checked_mul(48).ok_or("E_LIMIT: actual reciprocal Character vertex index")?)?;
        for v in &mesh.vertices{
            b.charge(48,c)?;
            if v.xyz.iter().any(|v|!v.is_finite()){return Err("E_BINDING: actual finite measured Character original vertex".into());}
            for axis in 0..3{lo[axis]=lo[axis].min(v.xyz[axis]);hi[axis]=hi[axis].max(v.xyz[axis]);}
        }
        let axis=(1..3).fold(0,|best,axis|if hi[axis]-lo[axis]>hi[best]-lo[best]{axis}else{best});
        let levels=u64::from(usize::BITS-count.leading_zeros());
        b.charge(u64::try_from(count)?.checked_mul(levels+2).and_then(|n|n.checked_mul(24))
            .ok_or("E_LIMIT: observed reciprocal vertex index ordering work")?,c)?;
        let mut entries=Vec::new();entries.try_reserve_exact(count)?;
        entries.extend(mesh.vertices.iter().enumerate().map(|(i,v)|(v.xyz[axis],i)));
        entries.sort_unstable_by(|a,z|a.0.total_cmp(&z.0).then_with(||a.1.cmp(&z.1)));
        Ok(Self{axis,entries})
    }
    fn candidates(&self,point:Point,limit:f64,b:&mut Budget,c:&AtomicBool)->Result<&[(f64,usize)]>{
        let charged=u64::from(usize::BITS-self.entries.len().leading_zeros())*32+32;
        b.charge(charged,c)?;
        let x=Interval::exact(point[self.axis]);
        let delta=Interval::exact(limit);
        let lo=x.sub(delta).lo;let hi=x.add(delta).hi;
        if lo.is_nan()||hi.is_nan()||lo>hi{return Err("E_NUMERIC: actual independently outward reciprocal vertex slab".into());}
        let begin=self.entries.partition_point(|(value,_)|*value<lo);
        let end=self.entries.partition_point(|(value,_)|*value<=hi);
        Ok(&self.entries[begin..end])
    }
}

fn matching(a:&Mesh,z:&Mesh,limits:&Limits,comparisons:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Map>{
    if a.vertices.len()!=z.vertices.len()||a.faces.len()!=z.faces.len(){return Ok(Map::Absent);}
    b.reserve(u64::try_from(a.vertices.len())?.checked_mul(128).ok_or("E_LIMIT: reciprocal uncertainty correspondence")?)?;
    let index=NearVertexIndex::build(z,b,c)?;
    let mut map=Vec::new();let mut used=BTreeSet::new();let mut largest=0f64;
    for x in &a.vertices{
        let mut candidate=None;
        for &(_,i) in index.candidates(x.xyz,limits.max,b,c)?{
            let y=&z.vertices[i];
            if *comparisons==limits.vertex_pairs{return Ok(Map::Exhausted);}
            *comparisons+=1;b.charge(48,c)?;
            let bound=Interval::exact(x.uncertainty).add(Interval::exact(y.uncertainty));
            let distance=l1(x.xyz,y.xyz);
            if distance.lo>bound.hi.min(limits.max){continue;}
            if distance.hi>bound.lo.min(limits.max)||candidate.is_some(){return Ok(Map::Absent);}
            candidate=Some((i,distance.hi));
        }
        let Some((i,distance))=candidate else{return Ok(Map::Absent);};
        if !used.insert(i){return Ok(Map::Absent);}
        largest=largest.max(distance);map.push(i);
    }
    Ok(Map::Exact(map,largest))
}
fn oriented_incidence(a:&Mesh,z:&Mesh,map:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Value>>>{
    let rotation=|ids:[usize;3]|{
        let k=if ids[0]<=ids[1]&&ids[0]<=ids[2]{0}else if ids[1]<=ids[2]{1}else{2};
        [ids[k],ids[(k+1)%3],ids[(k+2)%3]]
    };
    b.reserve(u64::try_from(a.faces.len())?.checked_mul(384).ok_or("E_LIMIT: reciprocal face orientation and matching incidence")?)?;
    let mut target=BTreeMap::new();let mut faces=Vec::new();let mut used=BTreeSet::new();
    for (f,face) in z.faces.iter().enumerate(){
        b.charge(48,c)?;
        if target.insert(rotation(face.vertices),f).is_some(){return Ok(None);}
    }
    for source in &a.faces{
        b.charge(48,c)?;
        let mapped=source.vertices.map(|id|map[id]);
        let Some(&j)=target.get(&rotation(mapped))else{return Ok(None);};
        if !used.insert(j){return Ok(None);}
        let target=z.faces[j].vertices;
        let Some(k)=target.iter().position(|v|*v==mapped[0])else{return Ok(None);};
        let source_points=source.vertices.map(|i|a.vertices[i].xyz);
        let target_points=mapped.map(|i|z.vertices[i].xyz);
        let mut established=false;
        for axis in 0..3{
            let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
            let first=orientation_2d(source_points.map(project),b,c)?;
            let second=orientation_2d(target_points.map(project),b,c)?;
            if first!=Ordering::Equal&&second!=Ordering::Equal{
                if first!=second{return Ok(None);}
                established=true;
            }
        }
        if !established{return Ok(None);}
        faces.push(json!({"representativeFace":j,"representativeCornerRotation":k}));
    }
    Ok(Some(faces))
}

pub(super) enum Proof {Unsupported,Exhausted,Verified(Value)}
pub(super) fn compare(representative:&ExactPatch<'_>,representative_value:&Value,source:&ExactPatch<'_>,source_value:&Value,
    context:&Context<'_,'_>,vertex_checks:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Proof>{
    let result=b.with_live_scope(|b|->Result<Proof>{
        if representative.region!=source.region||representative.frame!=source.frame||representative.root==source.root||representative.media==source.media
            ||representative.positions==source.positions||representative.positions.len()!=source.positions.len()
            ||representative.oriented.len()!=source.oriented.len(){return Ok(Proof::Unsupported);}
        let find=|root:&str,media:&str|context.pairs.iter().position(|pair|!pair.heldout&&pair.root==root
            &&pair.record["bare"]["nativeDepth"]["sha256"]==media);
        let (Some(a),Some(z))=(find(representative.root,representative.media),find(source.root,source.media))else{return Ok(Proof::Unsupported);};
        let Some(rep)=mesh(representative,representative_value,&context.pairs[a],&context.clouds[a],context.regions,context.settings,b,c)?else{return Ok(Proof::Unsupported);};
        let Some(alt)=mesh(source,source_value,&context.pairs[z],&context.clouds[z],context.regions,context.settings,b,c)?else{return Ok(Proof::Unsupported);};
        let (map,largest)=match matching(&alt,&rep,context.limits,vertex_checks,b,c)?{
            Map::Exact(v,d)=>(v,d),Map::Absent=>return Ok(Proof::Unsupported),Map::Exhausted=>return Ok(Proof::Exhausted)
        };
        let Some(faces)=oriented_incidence(&alt,&rep,&map,b,c)?else{return Ok(Proof::Unsupported);};
        let mut receipts=Vec::new();
        for (actual,measurement) in [(&rep,z),(&alt,a)]{
            b.reserve(u64::try_from(actual.faces.len())?.checked_mul(128).ok_or("E_LIMIT: independent reciprocal surface ray comparison")?)?;
            let incidence=actual.faces.iter().map(|face|face.vertices).collect::<Vec<_>>();
            let mut counts=(0..actual.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
            let receipt=observe(actual,&incidence,&context.pairs[measurement],&context.clouds[measurement],context.regions,&mut counts,
                context.settings,context.near,context.band,true,b,c)?;
            if count(&receipt["supportedFaces"]).ok()!=Some(actual.faces.len())||receipt["contradictedFaces"]!=0{
                return Ok(Proof::Unsupported);
            }
            receipts.push(receipt);
        }
        Ok(Proof::Verified(json!({"sourceVertexToRepresentativeVertex":map,"sourceFaceToRepresentativeFace":faces,
            "maximumVertexL1DifferenceUpperMetres":largest,"reciprocalMeasuredFirstHitVerification":receipts,
            "allActualFacesIndependentlyChecked":true,"refitOrAveragingPerformed":false})))
    })?;
    if let Proof::Verified(v)=&result{
        let bytes=crate::native_program::value_bytes(v,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;
    }
    Ok(result)
}

/// Scoped near support for a proper subdomain. Compare complete original
/// candidate surfaces in the opposite captures (including any native
/// occluding faces). Only faces with four distributed support cells in
/// both directions may stand in for another observed overlap face.
pub(super) fn partial(rep:&ExactPatch<'_>,rep_value:&Value,alt:&ExactPatch<'_>,alt_value:&Value,
    context:&Context<'_,'_>,checks:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Proof>{
    let answer=b.with_live_scope(|b|->Result<Proof>{
        if rep.frame!=alt.frame||rep.region!=alt.region||rep.root==alt.root||rep.media==alt.media{
            return Ok(Proof::Unsupported);
        }
        let find=|p:&ExactPatch<'_>|context.pairs.iter().position(|r|!r.heldout&&r.root==p.root&&r.record["bare"]["nativeDepth"]["sha256"]==p.media);
        let (Some(a),Some(z))=(find(rep),find(alt))else{return Ok(Proof::Unsupported)};
        let Some(first)=mesh(rep,rep_value,&context.pairs[a],&context.clouds[a],context.regions,context.settings,b,c)?else{return Ok(Proof::Unsupported)};
        let Some(mut second)=mesh(alt,alt_value,&context.pairs[z],&context.clouds[z],context.regions,context.settings,b,c)?else{return Ok(Proof::Unsupported)};
        b.reserve(u64::try_from(first.vertices.len()+second.vertices.len())?.checked_mul(128).ok_or("E_LIMIT: reciprocal partial measured incidence")?)?;
        let index=NearVertexIndex::build(&first,b,c)?;
        let mut match_vertex=Vec::new();let mut used=BTreeSet::new();
        for source in &second.vertices{
            let mut related=None;
            for &(_,target) in index.candidates(source.xyz,context.limits.max,b,c)?{
                let chosen=&first.vertices[target];
                if *checks==context.limits.vertex_pairs{return Ok(Proof::Exhausted);}
                *checks+=1;b.charge(48,c)?;
                let bound=Interval::exact(source.uncertainty).add(Interval::exact(chosen.uncertainty));
                let distance=l1(source.xyz,chosen.xyz);
                if distance.lo>bound.hi.min(context.limits.max){continue;}
                if related.is_some()||distance.hi>bound.lo.min(context.limits.max){return Ok(Proof::Unsupported);}
                related=Some(target);
            }
            if related.is_some_and(|p|!used.insert(p)){return Ok(Proof::Unsupported);}
            match_vertex.push(related);
        }
        let canonical=|v:[usize;3]|{
            let i=if v[0]<=v[1]&&v[0]<=v[2]{0}else if v[1]<=v[2]{1}else{2};
            [v[i],v[(i+1)%3],v[(i+2)%3]]
        };
        let mut lookup=BTreeMap::new();
        for (i,face) in first.faces.iter().enumerate(){b.charge(32,c)?;b.reserve(128)?;lookup.insert(canonical(face.vertices),i);}
        let mut shared=Vec::new();
        let mut near=false;
        for (source,face) in second.faces.iter().enumerate(){
            b.charge(32,c)?;
            let [Some(x),Some(y),Some(z)]=face.vertices.map(|v|match_vertex[v])else{continue};
            let indices=[x,y,z];
            let Some(&target)=lookup.get(&canonical(indices))else{
                if lookup.contains_key(&canonical([x,z,y])){return Ok(Proof::Unsupported);}
                continue;
            };
            let desired=first.faces[target].vertices;
            let rotation=(0..3).find(|&i|indices==[desired[i],desired[(i+1)%3],desired[(i+2)%3]])
                .ok_or("E_INTEGRITY: actual oriented partial near face")?;
            near|=(0..3).any(|k|second.vertices[face.vertices[k]].xyz!=first.vertices[indices[k]].xyz);
            b.reserve(512)?;
            shared.push((target,source,rotation));
        }
        if !near||shared.is_empty()||shared.len()==second.faces.len(){return Ok(Proof::Unsupported);}
        let mut scenes=Vec::new();
        for (reconstructed,view,side) in [(&first,z,0),(&second,a,1)]{
            b.reserve(u64::try_from(reconstructed.faces.len())?.checked_mul(128).ok_or("E_LIMIT: partial cross-view ray coverage")?)?;
            let incidence=reconstructed.faces.iter().map(|f|f.vertices).collect::<Vec<_>>();
            let mut counts=(0..reconstructed.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
            let evidence=observe(reconstructed,&incidence,&context.pairs[view],&context.clouds[view],context.regions,&mut counts,
                context.settings,context.near,context.band,true,b,c)?;
            if shared.iter().any(|&(p,q,_)|{
                let count=&counts[if side==0{p}else{q}];
                count.contradicted||count.fit_count<context.settings.min_fit_pixels
            }){return Ok(Proof::Unsupported);}
            scenes.push(evidence);
        }
        let mut rebound=Value::Null;
        if context.limits.allow_seam_rebind{
            let selected=shared.iter().map(|(_,source,_)|*source).collect::<BTreeSet<_>>();
            let overlapping=shared.iter().flat_map(|(_,source,_)|second.faces[*source].vertices).collect::<BTreeSet<_>>();
            let mut changed=BTreeMap::new();
            let mut affected=Vec::new();
            for (index,face) in second.faces.iter().enumerate(){
                b.charge(36,c)?;
                if selected.contains(&index){continue;}
                let mut moves=false;
                for vertex in face.vertices{
                    if !overlapping.contains(&vertex){continue;}
                    let Some(primary)=match_vertex[vertex]else{return Ok(Proof::Unsupported)};
                    let a=second.vertices[vertex].xyz;let z=first.vertices[primary].xyz;
                    if a!=z{b.reserve(192)?;changed.insert(vertex,(primary,a,z));moves=true;}
                }
                if moves{b.reserve(64)?;affected.push(index);}
            }
            if !changed.is_empty(){
                // Use an actual measured coordinate from the retained chart,
                // and re-observe every incident face on each chart in its
                // own fit image and previously untouched held-out images.
                for (&id,&(_,_,point)) in &changed{second.vertices[id].xyz=point;}
                b.reserve(u64::try_from(first.vertices.len().checked_add(second.vertices.len()).ok_or("E_LIMIT: measured seam vertex domain")?)?
                    .checked_mul(192).and_then(|v|v.checked_add(u64::try_from(first.faces.len()).ok()?.checked_mul(192)?))
                    .ok_or("E_LIMIT: simultaneously retained joined seam vertices and faces")?)?;
                let mut joined=Mesh{vertices:first.vertices.clone(),faces:first.faces.clone()};
                let offset=joined.vertices.len();
                joined.vertices.extend_from_slice(&second.vertices);
                let mut output=BTreeMap::new();
                for (i,face) in second.faces.iter().enumerate(){
                    if selected.contains(&i){continue;}
                    b.charge(16,c)?;b.reserve(128)?;
                    let mut face=*face;
                    face.vertices=face.vertices.map(|k|k+offset);
                    output.insert(i,joined.faces.len());joined.faces.push(face);
                }
                b.reserve(u64::try_from(joined.faces.len())?.checked_mul(320).ok_or("E_LIMIT: both incident original seam coverage ledgers")?)?;
                let incidence=joined.faces.iter().map(|face|face.vertices).collect::<Vec<_>>();
                let mut alternate=(0..joined.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
                let mut primary=(0..joined.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
                let mut withheld=(0..joined.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
                b.reserve(u64::try_from(changed.len())?.checked_mul(72).ok_or("E_LIMIT: measured primary incidence set")?)?;
                let moved_onto=changed.values().map(|(i,_,_)|*i).collect::<BTreeSet<_>>();
                let mut affected_primary=Vec::new();
                for (i,face) in first.faces.iter().enumerate(){
                    b.charge(24,c)?;
                    if face.vertices.iter().any(|v|moved_onto.contains(v)){b.reserve(24)?;affected_primary.push(i);}
                }
                if affected_primary.is_empty()||context.pairs[a].heldout||context.pairs[z].heldout||a==z{return Ok(Proof::Unsupported);}
                let primary_original=observe(&joined,&incidence,&context.pairs[a],&context.clouds[a],context.regions,&mut primary,
                    context.settings,context.near,context.band,true,b,c)?;
                let donor_original=observe(&joined,&incidence,&context.pairs[z],&context.clouds[z],context.regions,&mut alternate,
                    context.settings,context.near,context.band,true,b,c)?;
                let mut actual=vec![donor_original];
                for (pair,cloud) in context.pairs.iter().zip(context.clouds){
                    b.charge(32,c)?;
                    if !pair.heldout{continue;}
                    actual.push(observe(&joined,&incidence,pair,cloud,context.regions,&mut withheld,context.settings,context.near,context.band,true,b,c)?);
                }
                let rejects=|i:usize,fit:&[FitCheck]|fit[i].contradicted||withheld[i].contradicted||fit[i].fit_count<context.settings.min_fit_pixels||
                    withheld[i].heldout_pairs<context.settings.min_check_pairs;
                if affected.iter().any(|&face|rejects(output[&face],&alternate))||
                    affected_primary.iter().any(|&face|rejects(face,&primary)){
                    return Ok(Proof::Unsupported);
                }
                let vertices=changed.into_iter().map(|(alternate,(primary,before,after))|
                    json!({"alternateVertex":alternate,"primaryVertex":primary,"originalAlternatePointMeters":before,
                        "actualRetainedPrimaryPointMeters":after})).collect::<Vec<_>>();
                b.reserve(u64::try_from(affected.len())?.checked_mul(1024).ok_or("E_LIMIT: retained corrected seam face evidence")?)?;
                let record=|index:usize,original:&[FitCheck]|json!({"actualOriginalFitComparisons":original[index].fit_count,
                    "independentHeldoutPairs":withheld[index].heldout_pairs,"maximumFitResidualMeters":original[index].max_fit,
                    "maximumHeldoutResidualMeters":withheld[index].max_check});
                let faces=affected.into_iter().map(|face|{
                    let mut row=record(output[&face],&alternate);row["alternateFace"]=json!(face);row
                }).collect::<Vec<_>>();
                b.reserve(u64::try_from(affected_primary.len())?.checked_mul(1024).ok_or("E_LIMIT: actual incident retained primary seam evidence")?)?;
                let primary_faces=affected_primary.into_iter().map(|index|{
                    let mut row=record(index,&primary);row["primaryFace"]=json!(index);row
                }).collect::<Vec<_>>();
                rebound=json!({"vertices":vertices,"affectedOriginalFaces":faces,"newlyObservedOriginalViews":actual,
                    "bothIncidentOriginalsReobserved":true,"affectedPrimaryFaces":primary_faces,"newlyObservedPrimaryOriginalView":primary_original,
                    "unchangedAlternativeOriginalPreserved":true,"fitAndHeldOutNeverAveraged":true});
            }
        }
        let faces=shared.iter().map(|(a,z,r)|json!({"primaryFace":a,"alternateFace":z,"primaryCornerRotation":r})).collect::<Vec<_>>();
        Ok(Proof::Verified(json!({"pairs":faces,"sourceAlternateVertexToPrimaryVertex":match_vertex,
            "maximumAdmittedVertexDifferenceMetres":context.limits.max,"reciprocalOriginalViews":scenes,
            "everyMatchedFaceVerifiedInBothOriginals":true,"seamRebinding":rebound})))
    })?;
    if let Proof::Verified(value)=&answer{
        b.reserve(crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    }
    Ok(answer)
}

/// Independently compare actual accepted correspondence maps in a clique.
/// Chaining individually close alternatives without this check could shift
/// a material point through a succession of ambiguous joins.
pub(super) fn consistent_clique(group:&[usize],proofs:&BTreeMap<(usize,usize),Value>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let root=group[0];
    fn vertices(p:&Value)->Option<&[Value]>{p["sourceVertexToRepresentativeVertex"].as_array().map(Vec::as_slice)}
    fn faces(p:&Value)->Option<&[Value]>{p["sourceFaceToRepresentativeFace"].as_array().map(Vec::as_slice)}
    for (i,&first) in group[1..].iter().enumerate(){
        let Some(one)=proofs.get(&(root,first))else{return Ok(false)};
        for &second in &group[i+2..]{
            b.charge(32,c)?;
            let (Some(two),Some(edge))=(proofs.get(&(root,second)),proofs.get(&(first,second)))else{return Ok(false)};
            let (Some(a),Some(z),Some(pair))=(vertices(one),vertices(two),vertices(edge))else{return Ok(false)};
            if z.len()!=pair.len()||a.len()!=z.len(){return Ok(false);}
            for (direct,through) in z.iter().zip(pair){
                b.charge(16,c)?;
                if a.get(count(through)?)!=Some(direct){return Ok(false);}
            }
            let (Some(a),Some(z),Some(pair))=(faces(one),faces(two),faces(edge))else{return Ok(false)};
            if z.len()!=pair.len()||a.len()!=z.len(){return Ok(false);}
            for (direct,through) in z.iter().zip(pair){
                b.charge(32,c)?;
                let Some(representative)=a.get(count(&through["representativeFace"])?)else{return Ok(false)};
                let first=count(&through["representativeCornerRotation"])?;
                let second=count(&representative["representativeCornerRotation"])?;
                let actual=count(&direct["representativeCornerRotation"])?;
                if first>=3||second>=3||actual!=(first+second)%3||
                    direct["representativeFace"]!=representative["representativeFace"]{
                    return Ok(false);
                }
            }
        }
    }
    Ok(true)
}

#[cfg(test)]
mod tests{
    use super::*;
    use super::super::{exact_patch,select_disjoint_observed};
    use super::super::super::BareRay;

    fn observed_patch(pair:&Pair<'_>,cloud:&BareRays) -> Value{
        let inverse=inverse_camera(&pair.matrix).unwrap();
        let pixels=[8+8*pair.width,8+40*pair.width,40+8*pair.width];
        let vertices=pixels.map(|pixel|unproject(pair,&inverse,pixel,cloud[&pixel].bare,0.01).unwrap());
        json!({"geometry":{"vertices":vertices.map(|v|v.xyz),"triangles":[[0,1,2]],"frame":"metric-reference","units":"m","closed":false},
            "sourceFitPair":pair.root,"sourceFitBareSha256":pair.record["bare"]["nativeDepth"]["sha256"],"priorEquippedRegionSeedFace":5,
            "actualSourceVertexRays":vertices.map(|v|json!({"pixelIndex":v.pixel,"bareFirstHitAxialMetres":v.depth,"worldCoordinateL1UncertaintyMetres":v.uncertainty})),
            "actualFaceEvidence":[{"fitRayComparisons":20,"independentHeldoutPairs":1}]})
    }
    #[test]
    fn unchanged_nonidentical_topology_replays_in_both_independent_original_depth_views(){
        let records=[json!({"bare":{"nativeDepth":{"sha256":"a".repeat(64),"sourceRoot":"raw-first"}}}),
            json!({"bare":{"nativeDepth":{"sha256":"b".repeat(64),"sourceRoot":"raw-second"}}})];
        let pairs=[
            Pair{record:&records[0],root:"fit-first",width:48,height:48,matrix:[[40.,0.,4.,0.],[0.,40.,4.,0.],[0.,0.,1.,0.]],radius:0.001,heldout:false},
            Pair{record:&records[1],root:"fit-second",width:48,height:48,matrix:[[40.,0.,4.,0.0002],[0.,40.,4.,0.],[0.,0.,1.,0.]],radius:0.001,heldout:false}];
        let clouds=|disagree:bool|std::array::from_fn::<_,2,_>(|view|{
            let depth=if view==0{[0.9997,1.0003]}else{[0.99975,1.00035]};
            (0..48*48).map(|p|{
                let inside=p%48>=12&&p%48<35&&p/48>=12&&p/48<35;
                (p,BareRay{source_face:0,source_subcell:None,bare:if disagree&&view==1&&inside{[0.989,0.99]}else{depth}})
            }).collect::<BareRays>()
        });
        let s=Settings{primary:"fit-first".into(),alternates:vec!["fit-second".into()],near_support:None,exact_partial_support:false,exact_planar_overlay_steps:0,exact_planar_projection_tolerance:0.,
            supplemental_checks:32,supplemental_triangles:32,supplemental_gap:0.0001,stride:4,max_rays:4000,max_vertices:128,max_faces:128,
            max_pairs:256,min_fit_pixels:2,min_check_pixels:1,min_check_pairs:1,max_span:0.01,max_edge:1.,max_vertex_error:0.01,max_disagreement:0.002};
        let limits=Limits{patch_pairs:8,vertex_pairs:64,max:0.002,allow_seam_rebind:false};
        let mut b=Budget::new(1<<27,1<<25);let c=AtomicBool::new(false);
        for disagree in [false,true]{
            let sources=clouds(disagree);
            let one=observed_patch(&pairs[0],&sources[0]);let second=observed_patch(&pairs[1],&sources[1]);
            assert_ne!(one["geometry"]["vertices"],second["geometry"]["vertices"]);
            let a=exact_patch(&one,&mut b,&c).unwrap().unwrap();let z=exact_patch(&second,&mut b,&c).unwrap().unwrap();
            let region_map=RegionMap{whole:vec![Some(5)],partial:BTreeMap::new(),partial_groups:BTreeMap::new()};
            let context=Context{limits:&limits,settings:&s,pairs:&pairs,clouds:&sources,regions:&region_map,near:0.001,band:8};
            let mut work=0;
            let evidence=compare(&a,&one,&z,&second,&context,&mut work,&mut b,&c).unwrap();
            let resolved=select_disjoint_observed(&json!([one]),&[json!({"sourceFitPair":"fit-second","sourceFitBareSha256":"b".repeat(64),
                "patches":[second]})],32,0,0.001,Some(&context),&mut b,&c).unwrap();
            if disagree{
                assert!(matches!(evidence,Proof::Unsupported));
                assert_eq!(resolved["crossVerifiedNearSupportReconciliations"],json!([]));
                assert_eq!(resolved["overlappingAlternatives"].as_array().unwrap().len(),1);
            }
            else{
                let Proof::Verified(result)=evidence else{panic!("fully measured reciprocal surface should verify");};
                assert_eq!(result["sourceVertexToRepresentativeVertex"],json!([0,1,2]));
                assert_eq!(result["reciprocalMeasuredFirstHitVerification"].as_array().unwrap().len(),2);
                assert_eq!(result["reciprocalMeasuredFirstHitVerification"][0]["requiredFourFaceSubcells"],true);
                assert_eq!(resolved["crossVerifiedNearSupportReconciliations"].as_array().unwrap().len(),1);
                assert!(resolved["patches"].as_array().unwrap().is_empty());
            }
        }
    }
    #[test]
    fn outward_slabs_avoid_exhausting_exact_near_pairs_without_discarding_ambiguous_candidates(){
        let p=|y|super::super::Backprojected{xyz:[0.,y,1.],uncertainty:0.0006,pixel:0,depth:[1.,1.]};
        let a=Mesh{vertices:(0..512).map(|i|p(i as f64/16.)).collect(),faces:vec![]};
        let mut z=Mesh{vertices:(0..512).rev().map(|i|p(i as f64/16.+1e-5)).collect(),faces:vec![]};
        let limits=Limits{patch_pairs:8,vertex_pairs:512,max:0.002,allow_seam_rebind:false};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);let mut work=0;
        let Map::Exact(map,_)=matching(&a,&z,&limits,&mut work,&mut b,&c).unwrap()else{panic!("measured bijection");};
        assert_eq!(map,(0..512).rev().collect::<Vec<_>>());
        assert_eq!(work,512);
        z.vertices[510].xyz[1]=0.0003;
        work=0;
        assert!(matches!(matching(&a,&z,&limits,&mut work,&mut b,&c).unwrap(),Map::Absent));
    }

    #[test]
    fn near_vertex_candidates_require_unique_uncertainty_bijection_instead_of_a_nearest_guess(){
        let p=|x|super::super::Backprojected{xyz:[x,0.,1.],uncertainty:0.0006,pixel:0,depth:[1.,1.]};
        let a=Mesh{vertices:vec![p(0.),p(0.0004)],faces:vec![]};
        let z=Mesh{vertices:vec![p(0.0001),p(0.0003)],faces:vec![]};
        let limits=Limits{patch_pairs:8,vertex_pairs:8,max:0.002,allow_seam_rebind:false};
        let mut work=0;
        assert!(matches!(matching(&a,&z,&limits,&mut work,&mut Budget::new(1<<20,1<<20),&AtomicBool::new(false)).unwrap(),Map::Absent));
    }
    #[test]
    fn reciprocal_groups_require_complete_pair_proofs_and_commuting_material_maps(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let witness=|vertices:[usize;3],rotation:usize|json!({"sourceVertexToRepresentativeVertex":vertices,
            "sourceFaceToRepresentativeFace":[{"representativeFace":0,"representativeCornerRotation":rotation}]});
        let group=[0,1,2];
        let mut edges=BTreeMap::from([((0,1),witness([1,2,0],1)),((1,2),witness([1,2,0],1))]);
        assert!(!consistent_clique(&group,&edges,&mut b,&c).unwrap());
        edges.insert((0,2),witness([2,0,1],2));
        assert!(consistent_clique(&group,&edges,&mut b,&c).unwrap());
        edges.insert((0,2),witness([2,0,1],1));
        assert!(!consistent_clique(&group,&edges,&mut b,&c).unwrap());
        edges.insert((0,2),witness([1,2,0],2));
        assert!(!consistent_clique(&group,&edges,&mut b,&c).unwrap());
    }

}
