//! Independently observe exact original finite-area pressure apertures before
//! binding their listed vertices to the shared rigid opening coordinate.
use super::*;
use std::cmp::Ordering;
struct Point{yz:[f64;2],key:[u64;2],axis_slot:usize}
#[derive(Clone,Copy)]
struct OrientedEdge{from:usize,to:usize,two_sided:bool}
type BoundaryPiece=[u64;2];

fn key(v:f64)->u64{
    let bits=if v==0.{0}else{v.to_bits()};
    // Ordered identity for exact finite binary64 values, including negatives.
    if bits>>63==0{bits|(1<<63)}else{!bits}
}
pub(super) fn rectangular(component:&str,axis:usize,normal:f64,low:[f64;3],high:[f64;3],
    bindings:&[Value],positions:&[f64],geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let tangent=[(axis+1)%3,(axis+2)%3];
    let sides=tangent.map(|k|[key(low[k]),key(high[k])]);
    let result=b.with_live_scope(|b|{
        let mut by_source=BTreeMap::new();let mut at_position=BTreeSet::new();let mut slots=BTreeSet::new();
        let originals=array(&geometry["vertices"])?;
        for (catalog,vertex) in originals.iter().enumerate(){
            b.charge(65,c)?;
            if vertex["source"]["component"]!=component{continue;}
            let local=size(&vertex["source"]["vertex"])?;
            if vertex["id"]["component"]!=component||size(&vertex["id"]["vertex"])?!=local{
                return Err("E_BINDING: exact original pressure panel vertex index".into());
            }
            let coordinates=array(&vertex["position"])?;
            if coordinates.len()!=3{return Err("E_BINDING: direct original pressure aperture XYZ extent".into());}
            let mut xyz=[0.;3];let mut axis_slot=0usize;
            b.reserve(416)?;
            for (k,x) in xyz.iter_mut().enumerate(){
                let lane=size(&coordinates[k]["index"])?;
                let binding=bindings.get(lane).ok_or("E_BINDING: pressure aperture coordinate lane")?;
                if coordinates[k]["op"]!="coordinate"||binding["kind"]!="component"||binding["id"]!=component||
                    size(&binding["vertex"])?!=local||size(&binding["axis"])?!=k||
                    binding["unit"]!="m"||binding["frame"]!="world"||!slots.insert(lane){
                    return Err("E_BINDING: pressure aperture coordinate is not an exclusive original world vertex".into());
                }
                *x=*positions.get(lane).ok_or("E_BINDING: actual pressure aperture original coordinate")?;
                if k==axis{axis_slot=lane;}
            }
            let yz=tangent.map(|a|xyz[a]);
            let k=yz.map(key);
            if xyz[axis]!=normal||(0..2).any(|d|k[d]<sides[d][0]||k[d]>sides[d][1])||!at_position.insert(k){
                return Err("E_EVIDENCE: pressure aperture must be a bounded original plane with genuine shared incidence, not welded duplicates".into());
            }
            by_source.insert(catalog,Point{yz,key:k,axis_slot});
        }
        let mut binding_count=0usize;
        for lane in bindings{
            b.charge(16,c)?;
            if lane["id"]==component{binding_count+=1;}
        }
        if by_source.len()<4||slots.len()!=binding_count{
            return Err("E_BINDING: complete original pressure aperture coordinate incidence".into());
        }

        let mut edges=BTreeMap::<[usize;2],OrientedEdge>::new();
        let mut exercised=BTreeSet::new();let mut face_names=BTreeSet::new();let mut orientation=None;
        for triangle in array(&geometry["triangles"])?{
            b.charge(59,c)?;
            if triangle["source"]["component"]!=component{continue;}
            let ids=array(&triangle["vertices"])?;
            let name=size(&triangle["source"]["triangle"])?;
            b.reserve(640)?;
            if ids.len()!=3||triangle["id"]["component"]!=component||size(&triangle["id"]["triangle"])?!=name||
                !face_names.insert(name){
                return Err("E_EVIDENCE: original pressure aperture needs unique source facets".into());
            }
            let ids=[size(&ids[0])?,size(&ids[1])?,size(&ids[2])?];
            let original=ids.map(|i|by_source.get(&i));
            let [Some(a),Some(d),Some(z)]=original else{
                return Err("E_BINDING: pressure facet substituted one original vertex".into());
            };
            let winding=crate::native_geometry::orientation_2d([a.yz,d.yz,z.yz],b,c)?;
            if winding==Ordering::Equal||orientation.is_some_and(|r|r!=winding){
                return Err("E_EVIDENCE: degenerate or folded original pressure-facet orientation".into());
            }
            orientation=Some(winding);exercised.extend(ids);
            for i in 0..3{
                b.charge(70,c)?;
                let from=ids[i];let to=ids[(i+1)%3];let sorted=[from.min(to),from.max(to)];
                if let Some(edge)=edges.get_mut(&sorted){
                    if edge.two_sided||edge.from!=to||edge.to!=from{
                        return Err("E_EVIDENCE: pressure aperture original internal edges need exactly two reciprocal faces".into());
                    }
                    edge.two_sided=true;
                }else{edges.insert(sorted,OrientedEdge{from,to,two_sided:false});}
            }
        }
        if orientation.is_none()||exercised.len()!=by_source.len(){
            return Err("E_BINDING: all original pressure aperture vertices must participate in observed facets".into());
        }
        let mut perimeter:[Vec<BoundaryPiece>;4]=std::array::from_fn(|_|Vec::new());
        for edge in edges.values(){
            b.charge(70,c)?;
            if edge.two_sided{continue;}
            let a=by_source[&edge.from].key;
            let z=by_source[&edge.to].key;
            let mut observed=false;
            for fixed in 0..2{for endpoint in 0..2{
                if a[fixed]==sides[fixed][endpoint]&&z[fixed]==a[fixed]{
                    let i=1-fixed;let forward=a[i]<z[i];
                    // The outer boundary's orientation matches each signed
                    // face, not merely unoriented endpoint/area totals.
                    let forward_ccw=(fixed==0&&endpoint==1)||(fixed==1&&endpoint==0);
                    if forward!=(forward_ccw==(orientation==Some(Ordering::Greater)))||a[i]==z[i]||observed{
                        return Err("E_EVIDENCE: original pressure perimeter winding or degeneracy".into());
                    }
                    perimeter[fixed*2+endpoint].push([a[i].min(z[i]),a[i].max(z[i])]);
                    observed=true;
                }
            }}
            if !observed{return Err("E_EVIDENCE: original pressure aperture has an internal opening, split seam or overlap".into());}
        }
        for (i,pieces) in perimeter.iter_mut().enumerate(){
            let extent=u64::try_from(pieces.len())?;
            b.charge(extent.checked_mul(24*(1+u64::from(u64::BITS-extent.leading_zeros()))).ok_or("E_LIMIT: pressure perimeter ordering")?,c)?;
            pieces.sort_unstable();
            let [least,greatest]=sides[1-i/2];let mut previous=least;
            for &interval in pieces.iter(){
                if interval[0]!=previous{return Err("E_EVIDENCE: pressure aperture perimeter has a gap or overlapping interval".into());}
                previous=interval[1];
            }
            if previous!=greatest{return Err("E_EVIDENCE: complete independently observed rectangular pressure perimeter".into());}
        }
        // Chain boundary is one oriented rectangle; all input triangles
        // have the same strictly positive projected orientation after a
        // global reversal. The planar winding/multiplicity is therefore one
        // almost everywhere inside, zero outside. Positive overlap and
        // compensating holes cannot masquerade as complete pressure area.
        b.reserve(bytes(by_source.len(),8)?)?;
        Ok(by_source.into_values().map(|p|p.axis_slot).collect::<Vec<_>>())
    })?;
    b.reserve(bytes(result.len(),8)?)?;
    Ok(result)
}
