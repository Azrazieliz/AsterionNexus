//! Transport externally signed region semantics only onto geometry which has
//! actually been seen in both original images. Unknown and conflicting
//! labels are kept distinct; no taxonomy, anatomy or appearance is inferred.
use super::{cap,finite_row,real,Budget,Camera,Sample,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

const UNKNOWN:&str="stereo-region-unobserved";
const AMBIGUOUS:&str="stereo-region-conflicted";
type V2=[f64;2];
fn sub(a:V2,z:V2)->V2{[a[0]-z[0],a[1]-z[1]]}
fn cross(a:V2,z:V2)->f64{a[0]*z[1]-a[1]*z[0]}
struct Outline{points:Vec<V2>,winding:f64}
impl Outline{
    fn new(v:&Value,extent:[u32;2],limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let row=v.as_array().filter(|v|v.len()>=3&&v.len()<=limit)
            .ok_or("E_EVIDENCE: actual signed original stereo region polygon")?;
        let mut points=Vec::with_capacity(row.len());
        let mut seen=BTreeSet::new();
        for entry in row{
            b.charge(96,c)?;
            let p=finite_row::<2>(entry)?;
            if p.into_iter().zip(extent).any(|(x,n)|x<0.||x>=f64::from(n))||
                !seen.insert(p.map(|x|if x==0.{0}else{x.to_bits()})){
                return Err("E_EVIDENCE: original semantic polygon leaves its authorized raster or repeats a vertex".into());
            }
            points.push(p);
        }
        let winding=cross(sub(points[1],points[0]),sub(points[2],points[1])).signum();
        // Testing every nonincident point against every edge establishes an
        // ordered convex support, not just same-sign neighboring turns.
        for i in 0..points.len(){
            let j=(i+1)%points.len();
            let d=sub(points[j],points[i]);
            for (k,&p) in points.iter().enumerate(){
                b.charge(32,c)?;
                if k!=i&&k!=j&&winding*cross(d,sub(p,points[i]))<=1.0e-8{
                    return Err("E_EVIDENCE: signed semantic source patch is not an oriented convex support".into());
                }
            }
        }
        Ok(Self{points,winding})
    }
    fn contains(&self,points:[V2;3],margin:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        for i in 0..self.points.len(){
            b.charge(90,c)?;
            let a=self.points[i];
            let d=sub(self.points[(i+1)%self.points.len()],a);
            let threshold=margin*d[0].hypot(d[1]);
            if points.into_iter().any(|p|self.winding*cross(d,sub(p,a))<=threshold){return Ok(false);}
        }
        Ok(true)
    }
}
struct Region{role:String,outlines:[Outline;2]}
pub(super) fn labels(original:&Value,policy:&Value,hashes:&[String;2],extents:[[u32;2];2],frame:&Value,
    points:&[Option<Sample>],faces:&[[usize;3]],camera:Camera,reciprocal_pixels:f64,independent_interior:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<String>,Value)>{
    if policy.is_null()||!independent_interior||original["schema"]!="asterion.stereo-observed-regions/1"||
        original["sourceSha256"]!=json!(hashes)||original["rasterExtents"]!=json!(extents)||original["frame"]!=*frame{
        return Err("E_EVIDENCE: actual independently interior-checked stereo source region enrollment and exact originals".into());
    }
    let limit=cap(policy,"maximumRegions")?;
    let count=cap(policy,"maximumVerticesPerPolygon")?;
    let margin=real(&policy["minimumInteriorPixels"])?;
    if limit>256||!(3..=128).contains(&count)||margin<reciprocal_pixels{
        return Err("E_LIMIT: signed stereo label count and interior uncertainty bounds".into());
    }
    let rows=original["regions"].as_array().filter(|r|!r.is_empty()&&r.len()<=limit)
        .ok_or("E_EVIDENCE: bounded nonempty signed original region roster")?;
    let (labels,report)=b.with_live_scope(|b|->Result<(Vec<String>,Value)>{
        let coordinates=rows.len().checked_mul(count).and_then(|n|n.checked_mul(128))
            .and_then(|n|n.checked_add(faces.len().checked_mul(384)?)).ok_or("E_LIMIT: stereo source semantic geometry workspace")?;
        b.reserve(u64::try_from(coordinates)?)?;
        let mut roster=Vec::with_capacity(rows.len());
        let mut ids=BTreeSet::new();
        for row in rows{
            b.charge(128,c)?;
            let id=row["region"].as_str().filter(|s|!s.is_empty()&&s.len()<=128&&*s!=UNKNOWN&&*s!=AMBIGUOUS)
                .ok_or("E_EVIDENCE: exact nonreserved signed observed surface role")?;
            if !ids.insert(id){return Err("E_EVIDENCE: duplicate observed surface role".into());}
            roster.push(Region{role:id.to_owned(),outlines:[Outline::new(&row["leftPolygon"],extents[0],count,b,c)?,
                Outline::new(&row["rightPolygon"],extents[1],count,b,c)?]});
        }
        let mut result=Vec::with_capacity(faces.len());
        let mut labelled=0usize;let mut ambiguous=0usize;
        for face in faces{
            b.charge(72,c)?;
            let [Some(a),Some(z),Some(q)]=face.map(|i|points.get(i).copied().flatten())
                else{return Err("E_INTEGRITY: actual stereo observed face point indices".into());};
            let [Some(i),Some(j),Some(k)]=[a,z,q].map(|p|p.support[0])
                else{result.push(UNKNOWN.to_owned());continue;};
            let left=[a,z,q].map(|sample|sample.left_pixel.map(f64::from));
            let original_right=[i,j,k].map(|sample|sample.pixel);
            let [Some(a),Some(z),Some(q)]=[a,z,q].map(|sample|camera.project(sample.position))
                else{result.push(UNKNOWN.to_owned());continue;};
            let right=[a,z,q];
            if right.into_iter().zip(original_right).any(|(x,y)|(x[0]-y[0]).hypot(x[1]-y[1])>reciprocal_pixels){
                result.push(UNKNOWN.to_owned());continue;
            }
            let mut selected=None;
            let mut conflict=false;
            for region in &roster{
                if region.outlines[0].contains(left,margin,b,c)?&&region.outlines[1].contains(right,margin,b,c)?{
                    if selected.replace(&region.role).is_some(){conflict=true;break;}
                }
            }
            result.push(if conflict{ambiguous+=1;AMBIGUOUS.to_owned()}
                else if let Some(selected)=selected{labelled+=1;selected.clone()}else{UNKNOWN.to_owned()});
        }
        Ok((result,json!({"authority":"signed-naming-on-actual-two-original-surface-correspondence",
            "sourceSha256":hashes,"semanticRegions":roster.len(),"observedLabels":labelled,
            "conflictingLabels":ambiguous,"unlabelledFaces":faces.len()-labelled-ambiguous,
            "canonicalFact":false,"computedLabelsDoNotProvideTaxonomyAuthority":true})))
    })?;
    b.reserve(u64::try_from(faces.len())?.checked_mul(384).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: actual retained stereo labels and signed-source receipt")?)?;
    Ok((labels,report))
}

#[cfg(test)]
mod future_observation_source{
    use super::*;
    #[test]
    fn entire_observed_triangle_must_fit_same_uncertainty_eroded_region(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let x=Outline::new(&json!([[1.,1.],[18.,1.],[18.,18.],[1.,18.]]),[20,20],8,&mut b,&cancel).unwrap();
        assert!(x.contains([[3.,3.],[6.,5.],[5.,7.]],1.,&mut b,&cancel).unwrap());
        assert!(!x.contains([[3.,3.],[6.,5.],[1.5,7.]],1.,&mut b,&cancel).unwrap());
        assert!(Outline::new(&json!([[1.,1.],[18.,18.],[1.,18.],[18.,1.]]),[20,20],8,&mut b,&cancel).is_err());
    }
}
