//! Exact independently supported child domains of an otherwise unresolved
//! body/equipment facet. Incomplete single-role and mixed originals retain
//! their separately witnessed cells. This never completes or caps the parent.
use super::{all_subcells,count,tuple,FaceDecision,Pair,Point,Settings,BODY,EQUIPMENT};
use crate::{native_geometry::{exact_affine_enclosure,exact_barycentric_point},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[derive(Clone,Copy,Default)]
pub(super) struct CellWitness{pub observed:[bool;2],pub qualified:[[u16;2];2],pub contradicted:bool}
impl CellWitness{
    fn classify(self,s:&Settings,extra:[[usize;2];2])->Option<usize>{
        if self.contradicted||self.observed[BODY]&&self.observed[EQUIPMENT]{return None;}
        [BODY,EQUIPMENT].into_iter().find(|&role|
            self.qualified[role][0].count_ones()as usize+extra[role][0]>=s.min_fit&&
            self.qualified[role][1].count_ones()as usize+extra[role][1]>=s.min_check)
    }
}
// An observation that straddles a child boundary is never positive
// evidence for either child. It can, however, contradict a role
// assignment to any child it could have hit. Use a conservative
// enclosing prism in the parent chart rather than choose a side.
fn visit_possible_cells(weights:Point,uncertainty:f64,n:usize,mut visit:impl FnMut(usize),
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let scale=n as f64;
    let [u,v,_]=weights.map(|w|w*scale);
    let error=uncertainty*scale+scale*64.*f64::EPSILON;
    let sum=u+v;
    if !u.is_finite()||!v.is_finite()||!error.is_finite()||error<0.{return Err("E_EVIDENCE: finite original subfacet localization".into());}
    let span=|x:f64|{
        let lo=x-error;let hi=x+error;
        if lo>scale||hi<0.{None}else{
            Some(((lo.ceil()-1.).clamp(0.,scale-1.)as usize)..=(hi.floor().clamp(0.,scale-1.)as usize))
        }
    };
    let (Some(x),Some(y))=(span(u),span(v))else{return Ok(false);};
    let mut any=false;
    for i in x{for j in y.clone(){
        b.charge(48,c)?;
        if i+j>=n{continue;}
        let at=2*(i*n+j);let diagonal=(i+j+1)as f64;
        if sum-2.*error<=diagonal{visit(at);any=true;}
        if i+j+1<n&&sum+2.*error>=diagonal{visit(at+1);any=true;}
    }}
    Ok(any)
}
pub(super) fn guard_possible_opposite_cells(weights:Point,uncertainty:f64,n:usize,role:usize,cells:&mut [[bool;2]],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    visit_possible_cells(weights,uncertainty,n,|cell|cells[cell][role]=true,b,c)
}
pub(super) fn guard_possible_conflict_cells(weights:Point,uncertainty:f64,n:usize,cells:&mut [bool],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    visit_possible_cells(weights,uncertainty,n,|cell|cells[cell]=true,b,c)
}
fn corners(id:usize,n:usize)->[Point;3]{
    let i=(id/2)/n;let j=(id/2)%n;
    let lattice=if id%2==0{[[i,j],[i+1,j],[i,j+1]]}
        else{[[i+1,j+1],[i,j+1],[i+1,j]]};
    lattice.map(|[i,j]|[i as f64/n as f64,j as f64/n as f64,(n-i-j)as f64/n as f64])
}
fn measured_child(original:[Point;3],weights:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[Point;3]>>{
    let mut child=[[0.;3];3];
    for j in 0..3{
        for k in 0..3{
            let source=original.map(|p|p[k]);
            let [lo,hi]=exact_affine_enclosure(&source,&weights[j],0.,b,c)?;
            if lo!=hi{return Ok(None);}
            child[j][k]=lo;
        }
        if !exact_barycentric_point(child[j],original,weights[j],b,c)?{return Ok(None);}
    }
    if child[0]==child[1]||child[0]==child[2]||child[1]==child[2]{return Ok(None);}
    Ok(Some(child))
}

// Equal positions are not a weld authority. Two children can share a
// vertex only if they use exactly the same weighted original mesh IDs.
type VertexKey=[(usize,u8);3];
#[derive(Clone,Copy)]
struct ChildDomain{face:usize,cell:usize,role:usize,keys:[VertexKey;3],points:[Point;3]}
fn topology_keys(ids:[usize;3],weights:[Point;3],n:usize)->Result<[VertexKey;3]>{
    let mut result=[[(usize::MAX,0);3];3];
    for (out,row) in result.iter_mut().zip(weights){
        let mut total=0usize;
        for (i,w) in row.into_iter().enumerate(){
            let scaled=w*n as f64;
            if !scaled.is_finite()||scaled<0.||scaled>n as f64||scaled.fract()!=0.{
                return Err("E_BINDING: exact dyadic weight needed for source-based subfacet welding".into());
            }
            let weight=scaled as usize;
            if weight!=0{out[i]=(ids[i],u8::try_from(weight)?);}
            total+=weight;
        }
        if total!=n{return Err("E_BINDING: original subfacet vertex weights must sum exactly".into());}
        out.sort_unstable();
    }
    Ok(result)
}
fn group_children(children:&[ChildDomain],frame:&Value,owner:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(u64::try_from(children.len())?.checked_mul(2304).ok_or("E_LIMIT: connected native subfacet graph")?)?;
    let mut edges=BTreeMap::new();
    let mut adjacent=vec![[None;3];children.len()];
    for (i,child) in children.iter().enumerate(){for e in 0..3{
        b.charge(160,c)?;
        let a=child.keys[e];let z=child.keys[(e+1)%3];
        if a==z{return Err("E_BINDING: degenerate exact source subfacet edge".into());}
        let mut key=[a,z];key.sort_unstable();let forward=key[0]==a;
        match edges.entry(key){
            std::collections::btree_map::Entry::Vacant(entry)=>{entry.insert((i,e,forward,false));},
            std::collections::btree_map::Entry::Occupied(mut entry)=>{
                let (j,prior,prior_forward,closed)=entry.get_mut();
                if *closed||forward==*prior_forward{return Err("E_INTEGRITY: overlapping or inconsistently oriented original subfacets".into());}
                *closed=true;
                if child.role==children[*j].role{adjacent[i][e]=Some(*j);adjacent[*j][*prior]=Some(i);}
            },
        }
    }}
    let mut visited=vec![false;children.len()];let mut groups=Vec::new();
    for (seed,first) in children.iter().enumerate(){
        b.charge(32,c)?;
        if visited[seed]{continue;}
        let mut active=vec![seed];
        let mut domain=Vec::new();visited[seed]=true;
        while let Some(id)=active.pop(){
            b.charge(64,c)?;domain.push(id);
            for &peer in adjacent[id].iter().flatten(){
                if !visited[peer]{visited[peer]=true;active.push(peer);}
            }
        }
        b.charge(u64::try_from(domain.len())?.checked_mul(64).ok_or("E_LIMIT: native subfacet grouping work")?,c)?;
        domain.sort_unstable();
        let mut vertex_index=BTreeMap::new();let mut positions=Vec::new();let mut triangles=Vec::new();
        let mut source_faces=Vec::new();let mut source_cells=Vec::new();let mut source_vertices=Vec::new();let mut boundary=Vec::new();
        for &id in &domain{
            let child=&children[id];let mut indices=[0;3];
            b.reserve(1536)?;
            for j in 0..3{
                b.charge(96,c)?;
                let index=*vertex_index.entry(child.keys[j]).or_insert_with(||{
                    let next=positions.len();positions.push(child.points[j]);source_vertices.push(child.keys[j]);next
                });
                if positions[index]!=child.points[j]{
                    return Err("E_BINDING: same exact original subfacet vertex changed metric position".into());
                }
                indices[j]=index;
            }
            for e in 0..3{if adjacent[id][e].is_none(){
                boundary.push(json!({"edge":[indices[e],indices[(e+1)%3]],"sourceFace":child.face,"sourceSubcell":child.cell}));
            }}
            triangles.push(indices);source_faces.push(child.face);source_cells.push(child.cell);
        }
        let mut native=json!({"frame":frame,"units":"m","vertices":positions,"triangles":triangles,
            "sourceFaces":source_faces,"sourceSubcells":source_cells});
        if first.role==EQUIPMENT&&owner.as_str().is_some_and(|value|!value.is_empty()){
            b.reserve(u64::try_from(domain.len())?.checked_mul(512).ok_or("E_LIMIT: actual native subfacet ownership")?)?;
            native["faceOwnership"]=json!(vec![vec![owner];domain.len()]);
            let isolated=crate::owned_element::isolate(&native,owner,b,c)?;
            for field in ["vertices","triangles","sourceFaces","faceOwnership"]{
                if isolated[field]!=native[field]{return Err("E_BINDING: reopened connected measured subfacets changed original incidence".into());}
            }
            native=isolated;
            native["sourceSubcells"]=json!(source_cells);
        }
        native["weightedOriginalVertexKeys"]=json!(source_vertices.iter().map(|key|
            key.iter().filter(|(_,weight)|*weight!=0).copied().collect::<Vec<_>>()).collect::<Vec<_>>());
        groups.push(json!({"role":if first.role==BODY{"body"}else{"separable-equipment"},
            "nativeIndependentSurface":native,"actualWitnessedChildOrdinals":domain,"boundary":boundary,
            "sourceTopologyRebound":true,"capsAndUnobservedFacetsAdded":false}));
    }
    Ok(Value::Array(groups))
}

pub(super) fn construct(votes:&[FaceDecision],s:&Settings,pairs:&[Pair<'_>],vertices:&[Point],triangles:&[[usize;3]],
    policy:&Value,frame:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(maximum)=s.partial_subfacets else{return Ok(Value::Null)};
    let sources=|mask:u16,extra:Option<&BTreeSet<usize>>,heldout:bool,b:&mut Budget|->Result<Vec<Value>>{
        let mut values=Vec::new();
        let mut remaining=mask;
        let inline=std::iter::from_fn(move||{
            if remaining==0{return None;}
            let ordinal=remaining.trailing_zeros()as usize;
            remaining&=remaining-1;
            Some(ordinal)
        });
        for i in inline.chain(extra.into_iter().flatten().copied()){
            b.charge(16,c)?;
            let pair=pairs.get(i).ok_or("E_BINDING: native subfacet source left its signed original roster")?;
            if pair.heldout!=heldout{return Err("E_BINDING: native subfacet source was placed in the wrong evidence partition".into());}
            b.reserve(1024)?;
            values.push(json!({"root":pair.root,"bare":pair.record["bare"]["nativeDepth"]["sha256"],
                "equipped":pair.record["equipped"]["nativeDepth"]["sha256"]}));
        }
        Ok(values)
    };
    if votes.len()!=triangles.len(){return Err("E_BINDING: actual native mixed-facet source coverage".into());}
    let mut output=Vec::new();let mut topology=Vec::new();let mut mixed=0usize;let mut unresolved=0usize;
    let mut incomplete_single=0usize;let mut localized_negative=0usize;let mut withheld_negative=0usize;
    let mut contradicted_cells=0usize;
    for (face,vote) in votes.iter().enumerate(){
        b.charge(24,c)?;
        if !vote.observed[BODY]&&!vote.observed[EQUIPMENT]{continue;}
        // Do not duplicate a completely qualified parent. A partially
        // observed single-role facet is equally eligible for measured
        // children as a mixed facet, but no unobserved cell inherits its role.
        if super::classification(vote,s,vote.restricted_counts(s,b,c)?).0.is_some(){continue;}
        if vote.observed[BODY]&&vote.observed[EQUIPMENT]{mixed+=1;}else{incomplete_single+=1;}
        let ledger=vote.partial.as_ref().ok_or("E_BINDING: actual partial-facet subcell calibration")?;
        if vote.contradicted{
            if vote.unlocalized_conflict||!ledger.iter().any(|cell|cell.contradicted){
                withheld_negative+=1;unresolved+=s.cells*s.cells;continue;
            }
            localized_negative+=1;
        }
        let original=triangles[face].map(|i|vertices[i]);
        for index in all_subcells(s.cells){
            b.charge(32,c)?;
            let extra=|role:usize,partition:usize|vote.partial_extra.get(&(index,role,partition));
            let counts=[BODY,EQUIPMENT].map(|role|[0,1].map(|part|extra(role,part).map_or(0,BTreeSet::len)));
            if ledger[index].contradicted{contradicted_cells+=1;}
            let Some(role)=ledger[index].classify(s,counts) else{unresolved+=1;continue;};
            let weights=corners(index,s.cells);
            let Some(child)=measured_child(original,weights,b,c)?else{unresolved+=1;continue;};
            if output.len()>=maximum{return Err("E_LIMIT: additional independently measured Character subfacets exceed admission".into());}
            b.reserve(4096)?;
            topology.push(ChildDomain{face,cell:index,role,keys:topology_keys(triangles[face],weights,s.cells)?,points:child});
            let [fit,heldout]=ledger[index].qualified[role];
            let owner=&policy["existingEquipment"]["elementIdentity"];
            let mut native=json!({"frame":frame,"units":"m","vertices":child,"triangles":[[0,1,2]],
                "sourceFaces":[face]});
            if role==EQUIPMENT&&owner.as_str().is_some_and(|owner|!owner.is_empty()){
                native["faceOwnership"]=json!([[owner]]);
                let isolated=crate::owned_element::isolate(&native,owner,b,c)?;
                if isolated["vertices"]!=native["vertices"]||isolated["triangles"]!=native["triangles"]||
                    isolated["sourceFaces"]!=native["sourceFaces"]||isolated["faceOwnership"]!=native["faceOwnership"]{
                    return Err("E_BINDING: real native element isolation replaced the observed child".into());
                }
                native=isolated;
            }
            output.push(json!({"sourceFace":face,"subcellIndex":index,"parentBarycentricCorners":weights,
                "role":if role==BODY{"body"}else{"separable-equipment"},
                "fit":sources(fit,extra(role,0),false,b)?,"heldout":sources(heldout,extra(role,1),true,b)?,
                "nativeIndependentSurfacePatch":native}));
        }
    }
    let surfaces=group_children(&topology,frame,&policy["existingEquipment"]["elementIdentity"],b,c)?;
    b.reserve(1024)?;
    Ok(json!({"schema":"asterion.character-measured-mixed-facet-subregions/1","mixedSourceFaces":mixed,
        "partiallyObservedSingleRoleSourceFaces":incomplete_single,
        "localizedContradictorySourceFaces":localized_negative,
        "withheldUnlocalizedContradictorySourceFaces":withheld_negative,
        "contradictedSubcellsWithheld":contradicted_cells,
        "characterForm":policy["characterForm"],"registeredPoseSha256":policy["registeredPoseSha256"],
        "bareConfigurationSha256":policy["bareConfigurationSha256"],"equippedConfigurationSha256":policy["equippedConfigurationSha256"],
        "nativeConnectedSubregions":surfaces,"independentlyWitnessedSubcells":output,"unresolvedSubcells":unresolved,"parentFacetRemainsUnresolved":true,
        "doesNotDefineUnobservedBoundaries":true,"canonicalMutation":false}))
}

// Cross-chart adjacency is proved against the actual complementary whole
// region boundary. Keep a fractional segment and its original directed edge;
// the source vertex identities, not coincident displayed points, align them.
pub(super) fn bind_whole_region_edges(mixed:&mut Value,whole:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if mixed.is_null(){return Ok(());}
    let regions=whole.as_array().ok_or("E_BINDING: actual whole Character region collection")?;
    let groups=mixed["nativeConnectedSubregions"].as_array_mut().ok_or("E_BINDING: actual connected Character subregions")?;
    if groups.is_empty(){return Ok(());}
    let attached=b.with_live_scope(|b|->Result<Vec<Vec<Value>>>{
        let mut indexed=BTreeMap::new();
        for (region_index,region) in regions.iter().enumerate(){
            let originals=region["sourceVertexIndices"].as_array().ok_or("E_BINDING: whole Character original vertex table")?;
            let rows=region["surfaceBoundary"].as_array().ok_or("E_BINDING: whole Character native boundary edges")?;
            for (edge_index,row) in rows.iter().enumerate(){
                b.charge(48,c)?;
                if row["adjacentSourceFace"].is_null(){continue;}
                let parent=count(&row["adjacentSourceFace"])?;
                let edge=row["localEdge"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: oriented whole Character edge")?;
                let original=|index:&Value|->Result<usize>{
                    count(originals.get(count(index)?).ok_or("E_BINDING: whole Character boundary vertex table")?)
                };
                let directed=[original(&edge[0])?,original(&edge[1])?];
                let mut ordered=directed;ordered.sort_unstable();
                if ordered[0]==ordered[1]{return Err("E_BINDING: degenerate retained whole Character edge".into());}
                b.reserve(160)?;
                if indexed.insert((parent,ordered),(region_index,edge_index,directed)).is_some(){
                    return Err("E_BINDING: multiple whole Character boundaries claim one directed parent edge".into());
                }
            }
        }
        b.reserve(u64::try_from(groups.len())?.checked_mul(64).ok_or("E_LIMIT: bound mixed Character region array")?)?;
        let mut result=Vec::with_capacity(groups.len());
        for group in groups.iter(){
            let native=&group["nativeIndependentSurface"];
            let vertices=native["vertices"].as_array().ok_or("E_BINDING: measured mixed Character vertices")?;
            let keys=native["weightedOriginalVertexKeys"].as_array().filter(|rows|rows.len()==vertices.len())
                .ok_or("E_BINDING: exact weighted source vertices of mixed native Character region")?;
            let rows=group["boundary"].as_array().ok_or("E_BINDING: actual mixed Character region boundary")?;
            let mut links=Vec::new();let mut intervals=BTreeMap::<(usize,usize),Vec<[usize;2]>>::new();
            for (local,row) in rows.iter().enumerate(){
                b.charge(160,c)?;
                let edge=row["edge"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: mixed Character boundary edge")?;
                let parent=count(&row["sourceFace"])?;
                let read=|id:&Value|->Result<([(usize,usize);3],usize)>{
                    let rows=keys.get(count(id)?).and_then(Value::as_array).filter(|v|(1..=3).contains(&v.len()))
                        .ok_or("E_BINDING: exact source vertex key for measured mixed boundary")?;
                    let mut points=[(usize::MAX,0);3];let mut sum=0;
                    for (i,item) in rows.iter().enumerate(){
                        let pair=item.as_array().filter(|p|p.len()==2).ok_or("E_BINDING: retained weighted source vertex entry")?;
                        let index=count(&pair[0])?;let weight=count(&pair[1])?;
                        if weight==0||weight>n||i>0&&points[i-1].0>=index{
                            return Err("E_BINDING: ordered positive mixed Character boundary support".into());
                        }
                        points[i]=(index,weight);sum+=weight;
                    }
                    if sum!=n{return Err("E_BINDING: exact mixed Character source edge weights sum to one".into());}
                    Ok((points,rows.len()))
                };
                let [(a,ca),(z,cz)]=[read(&edge[0])?,read(&edge[1])?];
                let mut supports=[usize::MAX;6];let mut num=0;
                for (id,_) in a[..ca].iter().chain(&z[..cz]){
                    if !supports[..num].contains(id){supports[num]=*id;num+=1;}
                }
                if num!=2{continue;}
                let mut ids=[supports[0],supports[1]];ids.sort_unstable();
                let Some(&(region,edge_index,oriented))=indexed.get(&(parent,ids))else{continue;};
                if regions[region]["hypothesis"]!=group["role"]{continue;}
                let at=|weights:&[(usize,usize)]|weights.iter().find(|(id,_)|*id==oriented[1]).map_or(0,|(_,w)|*w);
                let [start,end]=[at(&a[..ca]),at(&z[..cz])];
                if start<=end{return Err("E_BINDING: one measured subfacet edge must oppose the same-role whole boundary orientation".into());}
                let whole_row=&regions[region]["surfaceBoundary"][edge_index];
                let whole_vertices=regions[region]["native"]["vertices"].as_array().ok_or("E_BINDING: actual neighboring Character region geometry")?;
                let point=|values:&[Value],index:&Value|->Result<Point>{
                    tuple(values.get(count(index)?).ok_or("E_BINDING: actual Character seam endpoint on the native surface")?)
                };
                let original=[point(whole_vertices,&whole_row["localEdge"][0])?,point(whole_vertices,&whole_row["localEdge"][1])?];
                let endpoints=[point(vertices,&edge[0])?,point(vertices,&edge[1])?];
                for (point,t) in endpoints.into_iter().zip([start,end]){
                    for axis in 0..3{
                        let [lo,hi]=exact_affine_enclosure(&[original[0][axis],original[1][axis]],
                            &[(n-t) as f64/n as f64,t as f64/n as f64],0.,b,c)?;
                        if lo!=hi||point[axis]!=lo{
                            return Err("E_BINDING: actual neighboring Character surface disagrees with its exact measured attachment".into());
                        }
                    }
                }
                b.reserve(1248)?;
                intervals.entry((region,edge_index)).or_default().push([end,start]);
                links.push(json!({"mixedBoundaryIndex":local,"sourceFace":parent,"wholeRegionIndex":region,
                    "wholeBoundaryIndex":edge_index,"wholeDirectedOriginalVertices":oriented,"wholeParameterNumerators":[start,end],
                    "wholeParameterDenominator":n}));
            }
            for spans in intervals.values_mut(){
                b.charge(u64::try_from(spans.len())?.checked_mul(64).ok_or("E_LIMIT: original shared edge intervals")?,c)?;
                spans.sort_unstable();
                if spans.windows(2).any(|v|v[0][1]>v[1][0]){
                    return Err("E_BINDING: original shared edge fractions overlap within one measured region".into());
                }
            }
            result.push(links);
        }
        Ok(result)
    })?;
    let mut previous=0usize;
    for (group,links) in groups.iter_mut().zip(attached){
        previous=previous.checked_add(links.len()).ok_or("E_LIMIT: actual mixed Character link count")?;
        let value=Value::Array(links);
        b.reserve(crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        group["exactSameRoleWholeBoundaryLinks"]=value;
    }
    mixed["exactSameRoleWholeBoundaryLinkCount"]=json!(previous);
    Ok(())
}

#[cfg(test)]
mod future_subfacet_fixtures{
    use super::*;
    #[test]
    fn native_child_is_an_exact_parent_region_and_mixed_support_is_not_fabricated(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let original=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        assert_eq!(measured_child(original,corners(0,2),&mut b,&c).unwrap(),
            Some([[0.,2.,0.],[0.,1.,0.],[1.,1.,0.]]));
        assert_eq!(measured_child(original,corners(1,2),&mut b,&c).unwrap(),
            Some([[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]]));
    }
    #[test]
    fn mixed_and_whole_body_boundary_uses_are_joinable_only_by_exact_matching_original_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let original=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let weights=corners(0,2);
        let child=ChildDomain{face:1,cell:0,role:BODY,keys:topology_keys([0,1,2],weights,2).unwrap(),
            points:measured_child(original,weights,&mut b,&c).unwrap().unwrap()};
        let groups=group_children(&[child],&json!("part"),&Value::Null,&mut b,&c).unwrap();
        let mut mixed=json!({"nativeConnectedSubregions":groups});
        let whole=json!([{"hypothesis":"body","sourceVertexIndices":[0,2,3],
            "surfaceBoundary":[{"localEdge":[0,1],"sourceFace":2,"adjacentSourceFace":1}],
            "native":{"vertices":[[0.,0.,0.],[0.,2.,0.],[-1.,1.,0.]],"triangles":[[0,1,2]]}}]);
        bind_whole_region_edges(&mut mixed,&whole,2,&mut b,&c).unwrap();
        let link=&mixed["nativeConnectedSubregions"][0]["exactSameRoleWholeBoundaryLinks"][0];
        assert_eq!(link["wholeDirectedOriginalVertices"],json!([0,2]));
        assert_eq!(link["wholeParameterNumerators"],json!([2,1]));
        let mut unrelated=whole.clone();unrelated[0]["sourceVertexIndices"][1]=json!(50);
        bind_whole_region_edges(&mut mixed,&unrelated,2,&mut b,&c).unwrap();
        assert_eq!(mixed["exactSameRoleWholeBoundaryLinkCount"],0);
        let mut false_endpoint=whole;
        false_endpoint[0]["native"]["vertices"][1][1]=json!(2.25);
        assert!(bind_whole_region_edges(&mut mixed,&false_endpoint,2,&mut b,&c).is_err());
    }

    #[test]
    fn shared_diagonal_uncertainty_vetoes_both_incident_claims_but_never_adds_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let mut cells=[[false;2];8];
        guard_possible_opposite_cells([0.25,0.25,0.5],0.001,2,EQUIPMENT,&mut cells,&mut b,&c).unwrap();
        assert!(cells[0][EQUIPMENT]&&cells[1][EQUIPMENT]);
        assert!(!cells[2][EQUIPMENT]&&!cells[4][EQUIPMENT]);
    }

    #[test]
    fn contradiction_footprint_vetoes_every_possible_cell_and_never_qualifies_a_role(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let mut negative=[false;8];
        assert!(guard_possible_conflict_cells([0.25,0.25,0.5],0.001,2,&mut negative,&mut b,&c).unwrap());
        assert!(negative[0]&&negative[1]);assert!(!negative[2]&&!negative[4]);
        let s=Settings{floor:1,min_fit:1,min_check:1,cells:2,band:1,shell_error:0.01,
            interval_width:0.01,same:0.01,differ:0.02,max_pixel_error:0.001,
            complementary_pairs:false,partial_subfacets:Some(4)};
        let mut witness=CellWitness{observed:[true,false],qualified:[[1,2],[0,0]],contradicted:false};
        assert_eq!(witness.classify(&s,[[0;2];2]),Some(BODY));
        witness.contradicted=true;
        assert_eq!(witness.classify(&s,[[0;2];2]),None);
        let mut face=FaceDecision::default();
        let mut vote=super::super::Votes::new(4,true);
        vote.counts[super::super::CONFLICT]=1;vote.unlocalized_conflict=true;
        face.admit_observed_rows(&s,&mut b,&c).unwrap();
        face.accumulate(&vote,&s,true,1,&mut b,&c).unwrap();
        assert!(face.contradicted&&face.unlocalized_conflict);
        assert!(super::super::classification(&face,&s,None).0.is_none());
    }
    #[test]
    fn connected_native_subfacets_weld_by_origin_only_and_do_not_bridge_separate_roles(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<24);
        let original=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let child=|cell,role,source:[usize;3],b:&mut Budget|{
            let weights=corners(cell,2);
            ChildDomain{face:0,cell,role,keys:topology_keys(source,weights,2).unwrap(),
                points:measured_child(original,weights,b,&c).unwrap().unwrap()}
        };
        let first=child(0,BODY,[0,1,2],&mut b);
        let second=child(1,BODY,[0,1,2],&mut b);
        let groups=group_children(&[first,second],&json!("part"),&Value::Null,&mut b,&c).unwrap();
        assert_eq!(groups.as_array().unwrap().len(),1);
        assert_eq!(groups[0]["nativeIndependentSurface"]["vertices"].as_array().unwrap().len(),4);
        assert_eq!(groups[0]["nativeIndependentSurface"]["triangles"].as_array().unwrap().len(),2);
        assert_eq!(groups[0]["boundary"].as_array().unwrap().len(),4);
        let overlap=child(0,BODY,[3,4,5],&mut b);
        let disparate=child(1,EQUIPMENT,[0,1,2],&mut b);
        let groups=group_children(&[first,overlap,disparate],&json!("part"),&json!("authorized-cloak"),&mut b,&c).unwrap();
        assert_eq!(groups.as_array().unwrap().len(),3);
        assert_eq!(groups[2]["nativeIndependentSurface"]["isolation"]["owner"],"authorized-cloak");
    }

}
