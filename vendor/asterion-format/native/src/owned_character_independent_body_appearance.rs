//! Retain actual operational diffuse charts on exactly corresponding native
//! body triangles. New independent measured RGB-D first hits must verify the
//! original coefficients before they can be used on the assembled body.
use super::{body_rig::digest,count,key,size};
use super::super::{coverage_cell,digest_pin,hidden_texture::{check_chart_edges,collect,visit_registered,View},positive,texture::{self,indices,Sample},tuple,Point};
use super::super::super::texture_preview;
use crate::{owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Settings{vertices:usize,faces:usize,degree:usize,bindings:usize,minimum_checks:usize,cells:usize,
    minimum_samples:usize,compared_samples:usize,max_error:f64,complementary_views:bool}
impl Settings {
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.character-retained-body-appearance-policy/1"||value["captureSchema"]!="asterion.character-assembled-bare-body-appearance-check/1"{
            return Err("E_SCOPE: require an enrolled retained precise K01 body appearance field and separately measured originals".into());
        }
        let complementary_views=match value.get("independentCoverageMode"){
            None=>false,
            Some(mode) if mode=="whole-face-per-view"=>false,
            Some(mode) if mode=="each-cell-across-views"=>true,
            Some(_)=>return Err("E_SCOPE: signed independent body material coverage mode".into()),
        };
        let s=Self{vertices:size(&value["maximumSourceVertices"])?,faces:size(&value["maximumSourceFaces"])?,
            degree:size(&value["maximumDegree"])?,bindings:size(&value["maximumBindings"])?,minimum_checks:size(&value["minimumIndependentChecks"])?,
            cells:size(&value["coverageSubdivisions"])?,minimum_samples:size(&value["minimumSamplesPerCell"])?,
            compared_samples:size(&value["maximumComparedSamples"])?,max_error:positive(&value["maximumHeldoutChannelError"])?,complementary_views};
        if s.vertices>1048576||s.faces>1048576||s.degree>12||s.bindings>262144||s.minimum_checks>12
            ||!(2..=12).contains(&s.cells)||s.minimum_samples>16||s.compared_samples>4194304||s.max_error>1.{
            return Err("E_LIMIT: conservative actual body appearance source and verification extent".into());
        }
        Ok(s)
    }
}
struct Part<'a>{id:&'a str,vertex_base:usize,vertex_count:usize,face_base:usize,face_count:usize}
type Geometry= (Vec<Point>,Vec<[usize;3]>);
fn geometry(record:&Value,max_vertices:usize,max_faces:usize,b:&mut Budget,c:&AtomicBool)->Result<Geometry>{
    let vertices=record["vertices"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_vertices).ok_or("E_LIMIT: actual texture source vertex incidence")?;
    let triangles=record["triangles"].as_array().filter(|v|!v.is_empty()&&v.len()<=max_faces).ok_or("E_LIMIT: actual texture source triangles")?;
    b.reserve(u64::try_from(vertices.len())?.checked_mul(96).and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(96)?))
        .ok_or("E_LIMIT: exact retained texture source geometry")?)?;
    let vertices=vertices.iter().map(|p|{b.charge(32,c)?;tuple::<3>(p)}).collect::<Result<Vec<_>>>()?;
    let triangles=triangles.iter().map(|t|{
        b.charge(32,c)?;
        let rows=t.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: actual oriented texture triangle")?;
        let ids=[count(&rows[0])?,count(&rows[1])?,count(&rows[2])?];
        if ids.iter().any(|&i|i>=vertices.len())||ids[0]==ids[1]||ids[0]==ids[2]||ids[1]==ids[2]{
            return Err("E_INTEGRITY: actual exact owned surface vertex incidence".into());
        }
        Ok(ids)
    }).collect::<Result<Vec<_>>>()?;
    Ok((vertices,triangles))
}
fn body_geometry<'a>(body:&'a Value,max_vertices:usize,max_faces:usize,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Part<'a>>,Geometry)>{
    let rows=body["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual independent body source geometry")?;
    let mut vertices=Vec::new();let mut triangles=Vec::new();let mut parts=Vec::<Part<'_>>::new();
    let mut names=BTreeSet::new();
    for row in rows{
        b.charge(32,c)?;b.reserve(384)?;
        let name=key(&row["id"])?;
        if !names.insert(name){return Err("E_INTEGRITY: duplicate actual independent body component identity".into());}
        let (points,faces)=geometry(row,max_vertices.saturating_sub(vertices.len()),max_faces.saturating_sub(triangles.len()),b,c)?;
        let vb=vertices.len();let fb=triangles.len();
        parts.push(Part{id:name,vertex_base:vb,vertex_count:points.len(),face_base:fb,face_count:faces.len()});
        vertices.extend(points);triangles.extend(faces.into_iter().map(|face|face.map(|i|i+vb)));
    }
    Ok((parts,(vertices,triangles)))
}
fn insert<'a>(pins:&mut BTreeSet<&'a str>,value:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<()> {
    b.charge(32,c)?;
    let v=key(value)?;
    if !pins.contains(v){b.reserve(128)?;pins.insert(v);}
    Ok(())
}
fn referenced_captures<'a>(chart:&'a Value,field:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(rows)=chart["views"].as_array().filter(|v|!v.is_empty()&&v.len()<=64)else{return Ok(false);};
    let mut fit=false;let mut heldout=false;
    for row in rows{
        let root=key(&row["root"])?;
        insert(pins,&row["root"],b,c)?;
        let authority=&field["captureProvenance"][root];
        let work=row.get("sourceWork").or_else(||authority.get("sourceWork"));
        let original=row["actualOriginalAndCapturePins"].as_array();
        let fallback=authority["captureLineage"].as_array();
        let Some(work)=work else{return Ok(false);};
        insert(pins,work,b,c)?;
        if let Some(keys)=original.filter(|v|!v.is_empty()&&v.len()<=64){
            let mut original=false;
            for k in keys{
                original|=digest_pin(k).is_ok();
                insert(pins,k,b,c)?;
            }
            if !original{return Ok(false);}
        }else if let Some(keys)=fallback.filter(|v|!v.is_empty()&&v.len()<=64){
            digest_pin(&authority["sourceMediaSha256"])?;
            insert(pins,&authority["sourceMediaSha256"],b,c)?;
            for k in keys{insert(pins,k,b,c)?;}
        }else{return Ok(false);};
        fit|=row["partition"]=="fit";heldout|=row["partition"]=="heldout";
    }
    Ok(fit&&heldout)
}
#[derive(Default)]
struct Check{views:usize,max_error:f64,contradiction:Value,per_cell_views:Vec<u8>,minimum_cell_views:usize}
impl Check{
    fn add_coverage(&mut self,row:&PerView,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        if !row.contradiction.is_null(){return Ok(0);}
        let full=row.full==s.cells*s.cells;
        if full{self.views+=1;}
        if full||s.complementary_views&&row.full>0{self.max_error=self.max_error.max(row.max_error);}
        if !s.complementary_views||row.full==0{return Ok(0);}
        let size=2*s.cells*s.cells;
        let retained=if self.per_cell_views.is_empty(){
            // The accumulator survives the scoped per-capture workset.
            let bytes=u64::try_from(size)?.checked_add(128).ok_or("E_LIMIT: retained complementary-view cell counts")?;
            b.reserve(bytes)?;
            self.per_cell_views=vec![0;size];
            bytes
        }else{0};
        b.charge(u64::try_from(size)?.checked_mul(16).ok_or("E_LIMIT: actual independent coverage work")?,c)?;
        for (total,&count) in self.per_cell_views.iter_mut().zip(&row.cells){
            if count>=s.minimum_samples{
                *total=total.checked_add(1).ok_or("E_LIMIT: distinct independent cell observation count")?;
            }
        }
        let n=s.cells;
        let mut minimum=u8::MAX;
        // Only the n² admitted subtriangles count; boundary grid slots
        // encoded by coverage_cell but lying outside the simplex do not.
        for i in 0..n{for j in 0..n-i{
            let k=2*(i*n+j);
            minimum=minimum.min(self.per_cell_views[k]);
            if i+j+1<n{minimum=minimum.min(self.per_cell_views[k+1]);}
        }}
        self.minimum_cell_views=usize::from(minimum);
        Ok(retained)
    }
    fn qualifying_views(&self,s:&Settings)->usize{
        if s.complementary_views{self.minimum_cell_views}else{self.views}
    }
    fn qualifies(&self,s:&Settings)->bool{
        self.contradiction.is_null()&&self.qualifying_views(s)>=s.minimum_checks
    }
    fn coverage_record(&self,s:&Settings)->Value{
        json!({"mode":if s.complementary_views{"each-cell-across-views"}else{"whole-face-per-view"},
            "minimumIndependentChecks":s.minimum_checks,"qualifiedIndependentChecks":self.qualifying_views(s),
            "completeIndependentViews":self.views})
    }
}
struct Chart<'a>{
    source:usize,controls:Vec<Point>,status:&'a str,target_from_source:Option<[usize;3]>,
    source_weights:Option<[[[f64;2];3];3]>,restriction_error:f64,
    correspondence_distance:Option<f64>,
}
fn subset_weights(local:[Point;3],original:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<[[[f64;2];3];3]>>{
    let mut weights=[[[0.;2];3];3];let mut matched=false;
    for axis in 0..3{
        let project=|p:Point|[p[axis],p[(axis+1)%3]];
        let original_sign=crate::native_geometry::orientation_2d(original.map(project),b,c)?;
        if original_sign==std::cmp::Ordering::Equal{continue;}
        if crate::native_geometry::orientation_2d(local.map(project),b,c)?!=original_sign{return Ok(None);}
        matched=true;break;
    }
    if !matched{return Ok(None);}
    for (i,p) in local.into_iter().enumerate(){
        let Some(row)=crate::native_geometry::exact_triangle_weights(p,original,b,c)?else{return Ok(None);};
        weights[i]=row;
    }
    Ok(Some(weights))
}

#[derive(Clone,Copy)]
enum ChartDomain{
    Coincident,
    ExactSubtriangle,
    Bounded{weights:[[[f64;2];3];3],maximum_distance:f64},
}
fn bounded_correspondence(row:&Value,policy:&Value,target:[Point;3],original:[Point;3],
    b:&mut Budget,c:&AtomicBool)->Result<Option<ChartDomain>>{
    let root=key(&row["correspondenceEvidenceRoot"])?;
    let roots=policy["orientedMaterialCorrespondenceEvidence"].as_array().filter(|v|(1..=64).contains(&v.len()))
        .ok_or("E_SCOPE: independently enrolled original-to-current material correspondence evidence")?;
    let limit=positive(&policy["maximumOrientedMaterialCorrespondenceMetres"])?;
    b.charge(u64::try_from(roots.len())?.checked_mul(32).ok_or("E_LIMIT: material correspondence authority")?,c)?;
    if limit>0.1||!roots.iter().any(|r|r.as_str()==Some(root)){
        return Err("E_SCOPE: material edit cannot bind an unauthorized or unbounded original correspondence".into());
    }
    let mut weights=[[[0.;2];3];3];
    let mut chart=[[0.;2];3];
    let direct=row.get("sourceBarycentricAtTargetCorners");
    let reduced=row.get("sourceBarycentricUVAtTargetCorners");
    let selected=match (direct,reduced){
        (Some(input),None)=>input,(None,Some(input))=>input,
        _=>return Err("E_BINDING: exact source barycentric coordinates for all target corners, in one representation".into()),
    };
    let raw=selected.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: complete material correspondence corners")?;
    for (i,corner) in raw.iter().enumerate(){
        if direct.is_some(){
            let w=tuple::<3>(corner)?;
            if w.iter().any(|v|!(0. ..=1.).contains(v))||
                crate::native_geometry::exact_affine_enclosure(&w,&[1.;3],-1.,b,c)?!=[0.;2]{
                return Err("E_BINDING: signed oriented material correspondence leaves the original simplex".into());
            }
            weights[i]=w.map(|a|[a;2]);chart[i]=[w[1],w[2]];
        }else{
            // Two actual independent coordinates name a unique affine point
            // even when one minus their sum has no binary64 representation.
            let uv=tuple::<2>(corner)?;
            let w=crate::native_geometry::exact_affine_enclosure(&[-1.;2],&uv,1.,b,c)?;
            if uv.iter().any(|v|!(0. ..=1.).contains(v))||w[0]<0.{
                return Err("E_BINDING: signed oriented material correspondence leaves the original simplex".into());
            }
            weights[i]=[w,[uv[0];2],[uv[1];2]];chart[i]=uv;
        }
    }
    use std::cmp::Ordering;
    if crate::native_geometry::orientation_2d(chart,b,c)?!=Ordering::Greater{
        return Ok(None);
    }
    let mut same_front=false;
    for axis in 0..3{
        let project=|p:Point|[p[axis],p[(axis+1)%3]];
        let original_sign=crate::native_geometry::orientation_2d(original.map(project),b,c)?;
        if original_sign==Ordering::Equal{continue;}
        if crate::native_geometry::orientation_2d(target.map(project),b,c)?!=original_sign{return Ok(None);}
        same_front=true;break;
    }
    if !same_front{return Ok(None);}
    let mut maximum_distance=0f64;
    for (point,[u,v]) in target.into_iter().zip(chart){
        let mut squared=Range::exact(0.);
        for axis in 0..3{
            let [p,q,r]=original.map(|p|p[axis]);
            let [lo,hi]=crate::native_geometry::exact_affine_enclosure(&[-p,-p,q,r,-1.],&[u,v,u,v,point[axis]],p,b,c)?;
            squared=squared.add(Range::interval(lo,hi).square());
        }
        let distance=crate::owned_mechanics::interval::sqrt_range(squared,b,c)?;
        if !distance.defined||distance.high>limit{return Ok(None);}
        maximum_distance=maximum_distance.max(distance.high);
    }
    // Both maps are affine on the same triangle; convexity bounds every
    // interior displacement by the largest directed corner distance.
    Ok(Some(ChartDomain::Bounded{weights,maximum_distance}))
}

pub(super) fn restrict_controls(parent:&[Point],degree:usize,weights:[[[f64;2];3];3],b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<Point>,f64)>{
    // A degree-d simplex Bernstein control is the polar form evaluated
    // on d corners with the indicated multiplicities. De Casteljau
    // reduction with distinct arguments therefore reparameterizes the
    // whole original polynomial, rather than refitting pixel samples.
    let num=parent.len();
    let result=b.with_live_scope(|b|->Result<_>{
        b.reserve(u64::try_from(num)?.checked_mul(384).ok_or("E_LIMIT: directed retained texture subdivision workset")?)?;
        let seed=parent.iter().map(|p|p.map(Range::exact)).collect::<Vec<_>>();
        let mut current=seed.clone();let mut next=current.clone();
        let mut controls=Vec::new();controls.try_reserve_exact(num)?;
        let mut error=0f64;
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(u64::try_from(num)?.checked_mul(96).ok_or("E_LIMIT: retained chart blossom reset")?,c)?;
            current.copy_from_slice(&seed);
            let mut level=degree;
            for k in 0..3{
                let [a,z,u]=weights[k].map(|[lo,hi]|Range::interval(lo,hi));
                let times=[i,j,degree-i-j][k];
                for _ in 0..times{
                    for x in 0..level{for y in 0..level-x{
                        b.charge(128,c)?;
                        let p=current[indices(level,x+1,y)];let q=current[indices(level,x,y+1)];
                        let r=current[indices(level,x,y)];
                        next[indices(level-1,x,y)]=std::array::from_fn(|m|a.mul(p[m]).add(z.mul(q[m])).add(u.mul(r[m])));
                    }}
                    std::mem::swap(&mut next,&mut current);
                    level-=1;
                }
            }
            let mut color=[0.;3];
            for (rgb,bound) in color.iter_mut().zip(current[0]){
                let lo=bound.low.max(0.);let hi=bound.high.min(1.);
                if !bound.defined||lo>hi{return Err("E_NUMERIC: directed retained diffuse subdivision gamut".into());}
                *rgb=lo+(hi-lo)*0.5;
                let defect=Range::interval(lo,hi).sub(Range::exact(*rgb));
                if !defect.defined{return Err("E_NUMERIC: outward retained diffuse coefficient error".into());}
                error=error.max(defect.low.abs()).max(defect.high.abs());
            }
            controls.push(color);
        }}
        Ok((controls,error))
    })?;
    b.reserve(u64::try_from(num)?.checked_mul(96).ok_or("E_LIMIT: retained bounded diffuse child chart")?)?;
    Ok(result)
}

fn candidate<'a>(source:usize,chart:&'a Value,local:[Point;3],original:[Point;3],degree:usize,num:usize,
    domain:ChartDomain,grant:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<Option<Chart<'a>>>{
    let Some(status)=chart["state"].as_str().filter(|s|*s=="independently-supported-nonuniform-diffuse-chart")else{return Ok(None);};
    let permutation=local.map(|v|original.iter().position(|p|*p==v));
    let permutation=match permutation{
        [Some(a),Some(z),Some(u)] if [a,z,u]==[a,(a+1)%3,(a+2)%3]=>Some([a,z,u]),_=>None,
    };
    let permutation=if matches!(domain,ChartDomain::Bounded{..}){None}else{permutation};
    if permutation.is_none()&&matches!(domain,ChartDomain::Coincident){return Ok(None);}
    if !referenced_captures(chart,grant,pins,b,c)?{return Ok(None);}
    let entries=chart["controls"].as_array().filter(|v|v.len()==num).ok_or("E_INTEGRITY: exact native retained diffuse controls")?;
    b.reserve(u64::try_from(num)?.checked_mul(96).ok_or("E_LIMIT: actual metric-body texture coefficient transfer")?)?;
    let mut controls=Vec::new();controls.try_reserve_exact(num)?;
    let mapping=permutation.unwrap_or([0,1,2]);
    for i in 0..=degree{for j in 0..=degree-i{
        b.charge(24,c)?;
        let mut old=[0;3];for (new,n) in [i,j,degree-i-j].into_iter().enumerate(){old[mapping[new]]=n;}
        let rgb=tuple::<3>(&entries[indices(degree,old[0],old[1])])?;
        if rgb.iter().any(|k|!(0. ..=1.).contains(k)){return Err("E_INTEGRITY: actual retained normalized material chart gamut".into());}
        controls.push(rgb);
    }}
    let (source_weights,restriction_error,correspondence_distance)=if permutation.is_some(){(None,0.,None)}else{
        let (weights,distance)=match domain{
            ChartDomain::Bounded{weights,maximum_distance}=>(weights,Some(maximum_distance)),
            _=>{
                let Some(weights)=subset_weights(local,original,b,c)?else{return Ok(None);};
                (weights,None)
            }
        };
        let (restricted,error)=restrict_controls(&controls,degree,weights,b,c)?;
        controls=restricted;
        (Some(weights),error,distance)
    };
    Ok(Some(Chart{source,controls,status,target_from_source:permutation,source_weights,restriction_error,correspondence_distance}))
}
struct PerView {cells:Vec<usize>,full:usize,definite:usize,max_error:f64,contradiction:Value}
fn compare(view:&View<'_>,native:&Geometry,eligible:&[bool],charts:&[Option<Chart<'_>>],summary:&mut [Check],degree:usize,s:&Settings,
    policy:&Value,near:f64,bytes:&mut usize,samples:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut additional_evidence=0u64;
    let result=b.with_live_scope(|b|->Result<Value>{
        let cells=s.cells*s.cells;let num=(degree+1)*(degree+2)/2;
        b.reserve(u64::try_from(num)?.checked_mul(128).ok_or("E_LIMIT: independent de Casteljau reopened material workspace")?)?;
        let mut current=vec![[0.;3];num];let mut next=vec![[0.;3];num];
        let mut local=BTreeMap::<usize,PerView>::new();
        let mut receipt=visit_registered(view,policy,&native.0,&native.1,eligible,near,bytes,b,c,|face,pixel,observation:Sample,b,c|{
            *samples=samples.checked_sub(1).ok_or("E_LIMIT: actual independent body appearance ray work")?;
            let chart=charts[face].as_ref().ok_or("E_INTEGRITY: independently reread material face not present in the retained envelope")?;
            let color=texture_preview::evaluate(&chart.controls,degree,observation.weights,&mut current,&mut next,b,c)?;
            let raw=(0..3).fold(0f64,|m,k|m.max((color[k]-observation.rgb[k]).abs()));
            let allowance=view.uncertainty+degree as f64*observation.localization_error+(num*(degree+1))as f64*128.*f64::EPSILON;
            let allowance=super::super::Interval::exact(allowance).add(super::super::Interval::exact(chart.restriction_error)).hi;
            if !raw.is_finite()||!allowance.is_finite(){return Ok(());}
            let enclosed=super::super::Interval::exact(raw).add(super::super::Interval::exact(allowance));
            let lower=super::super::Interval::exact(raw).sub(super::super::Interval::exact(allowance)).lo;
            if !local.contains_key(&face){b.reserve(u64::try_from(cells)?.checked_mul(32).and_then(|v|v.checked_add(1024))
                .ok_or("E_LIMIT: actual independently covered triangle appearance cells")?)?;}
            let row=local.entry(face).or_insert_with(||PerView{cells:vec![0;2*cells],full:0,definite:0,max_error:0.,contradiction:Value::Null});
            if lower>s.max_error{
                if row.contradiction.is_null(){row.contradiction=json!({"pixel":pixel,"barycentric":observation.weights,
                    "measuredRgb":observation.rgb,"retainedRgb":color,"minimumAbsoluteChannelError":lower});}
            }else if enclosed.hi<=s.max_error{
                row.definite+=1;row.max_error=row.max_error.max(enclosed.hi);
                if let Some(k)=coverage_cell(observation.weights,observation.localization_error,s.cells){
                    if row.cells[k]<s.minimum_samples{
                        row.cells[k]+=1;if row.cells[k]==s.minimum_samples{row.full+=1;}
                    }
                }
            }
            Ok(())
        })?;
        let mut rows=Vec::new();
        for (face,row) in local{
            b.charge(32,c)?;b.reserve(2048)?;
            let data=&mut summary[face];
            let coverage_bytes=data.add_coverage(&row,s,b,c)?;
            additional_evidence=additional_evidence.checked_add(coverage_bytes).ok_or("E_LIMIT: retained complementary material coverage")?;
            if !row.contradiction.is_null()&&data.contradiction.is_null(){
                data.contradiction=json!({"capture":view.root,"first":row.contradiction});
                let retained=crate::native_program::value_bytes(&data.contradiction,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(retained)?;
                additional_evidence=additional_evidence.checked_add(retained).ok_or("E_LIMIT: retained independent body conflict evidence")?;
            }
            rows.push(json!({"face":face,"testedCoveredCells":row.full,"requiredCells":cells,
                "qualifiedActualRays":row.definite,"maximumConservativeResidual":row.max_error,"firstDefiniteMismatch":row.contradiction}));
        }
        // Retain original byte digests but not capability/lease metadata.
        if let Some(obj)=receipt.as_object_mut(){obj.remove("signedCapturePin");}
        receipt["faceVerification"]=Value::Array(rows);Ok(receipt)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained.checked_add(additional_evidence).ok_or("E_LIMIT: simultaneously retained independent body appearance comparisons")?)?;
    Ok(result)
}

pub(super) fn field_digest(field:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let bytes=crate::native_program::value_bytes(field,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;
        let shape=json!({"geometry":field["geometry"],"texture":field["texture"],"bindings":field["bindings"],
            "captureProvenance":field["captureProvenance"]});
        digest("K01-retained-body-diffuse-field/v1",&shape,b,c)
    })
}
#[derive(Clone,Copy)]
enum Surface{Unstitched,ExactSeam,LocalMeasuredAttachment}
impl Surface {
    fn read(policy:&Value)->Result<Self>{
        match policy.get("bodySurface"){
            None=>Ok(Self::Unstitched),
            Some(v) if v=="unstitched-independently-observed"=>Ok(Self::Unstitched),
            Some(v) if v=="exact-measured-seam"=>Ok(Self::ExactSeam),
            Some(v) if v=="local-measured-attachment"=>Ok(Self::LocalMeasuredAttachment),
            _=>Err("E_SCOPE: exact signed Character body appearance surface authority".into()),
        }
    }
    fn key(self)->&'static str{match self{Self::Unstitched=>"unstitched-independently-observed",Self::ExactSeam=>"exact-measured-seam",Self::LocalMeasuredAttachment=>"local-measured-attachment"}}
    fn mesh<'a>(self,composition:&'a Value)->Result<&'a Value>{
        match self{
            Self::Unstitched=>Ok(&composition["nativeBody"]),
            Self::LocalMeasuredAttachment=>Err("E_SCOPE: select the original independently attached body explicitly".into()),
            Self::ExactSeam=>{
                let seam=&composition["exactSeamJoinedBody"];
                let body=&seam["nativeBody"];
                let verified=seam["state"]=="independently-checked-exact-from-measured-body-seams";
                if (verified&&body.is_object())||(!verified&&body.is_null()){Ok(body)}
                else{Err("E_INTEGRITY: actual independently verified stitched body appearance geometry".into())}
            },
        }
    }
    fn provenance<'a>(self,composition:&'a Value)->&'a Value{
        match self{
            Self::Unstitched=>&composition["partSourceEvidence"],
            Self::ExactSeam=>&composition["exactSeamJoinedBody"]["sourceMaps"],
            Self::LocalMeasuredAttachment=>&Value::Null,
        }
    }
}

pub(super) fn apply_composed<'a>(composition:&Value,request:&'a Value,body_scope:&Value,membership:&Value,
    occupied:&BTreeSet<&'a str>,source_points:&[Point],source_faces:&[[usize;3]],texture:&Value,near:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let fit=request["fitIndependentBodyAppearance"]==true;
    let reopen=request["transferIndependentBodyAppearance"]==true;
    if !fit&&!reopen{return Ok(Value::Null);}
    let policy=&body_scope["retainedAppearance"];
    let surface=Surface::read(policy)?;
    if matches!(surface,Surface::ExactSeam)&&body_scope["exactSeamJoining"].is_null(){
        return Err("E_SCOPE: independently enroll the exact measured Character seam for the appearance operation".into());
    }
    let mut output=if matches!(surface,Surface::LocalMeasuredAttachment){
        if !fit&&!policy["produceFieldEvidenceRoot"].is_null(){
            return Err("E_SCOPE: use independent direct fit or exact retained appearance on a local attached Character patch".into());
        }
        let local=b.with_live_scope(|b|->Result<Value>{
            let body=super::attachment::selected_body(composition,policy,membership,b,c)?;
            if body.is_null(){
                return Ok(json!({"state":"unresolved-no-exact-selected-character-body-attachment-for-appearance",
                    "components":[],"preview":null,"retainedFieldCandidate":null,"canonicalMutation":false}));
            }
            if fit{fit_direct(&body,request,body_scope,membership,occupied,near,b,c)}
            else{transfer(&body,request,policy,membership,occupied,near,b,c)}
        })?;
        b.reserve(crate::native_program::value_bytes(&local,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        local
    }else{
        let body=surface.mesh(composition)?;
        if matches!(surface,Surface::ExactSeam)&&body.is_null(){
            b.reserve(1024)?;
            json!({"state":"unresolved-no-independently-verified-exact-seam-for-appearance","components":[],"preview":null,
                "retainedFieldCandidate":null,"canonicalMutation":false})
        }else if fit{fit_direct(body,request,body_scope,membership,occupied,near,b,c)?}
        else if policy["produceFieldEvidenceRoot"].is_null(){transfer(body,request,policy,membership,occupied,near,b,c)?}
        else{produce(composition,request,policy,membership,occupied,source_points,source_faces,texture,near,b,c)?}
    };
    b.reserve(384)?;
    output["bodySurface"]=json!(surface.key());
    output["unstitchedFallbackAutomaticallySubstituted"]=json!(false);
    Ok(output)
}

pub(super) fn transfer<'a>(body:&Value,request:&'a Value,policy:&Value,membership:&Value,occupied:&BTreeSet<&'a str>,
    near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    transfer_exact(body,request,&request["bodyAppearanceBinding"]["retainedField"],policy,membership,occupied,near,b,c)
}

fn transfer_exact<'a>(body:&Value,request:&'a Value,retained_field:&'a Value,policy:&Value,membership:&Value,occupied:&BTreeSet<&'a str>,
    near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        let s=Settings::read(policy)?;
        if body.is_null(){return Ok(json!({"state":"unresolved-no-independently-assembled-body","components":[],"preview":null,"canonicalMutation":false}));}
        let bundle=&request["bodyAppearanceBinding"];let old_texture=&retained_field["texture"];
        let producing=!policy["produceFieldEvidenceRoot"].is_null();
        let wanted_field=if producing{&retained_field["retainedFieldDigest"]}else{&policy["retainedFieldDigest"]};
        let wanted_geometry=if producing&&policy["bodyGeometryDigest"].is_null(){&retained_field["bodyGeometryDigest"]}else{&policy["bodyGeometryDigest"]};
        if retained_field["schema"]!="asterion.character-retained-body-diffuse-field/1"||retained_field["evidenceRoot"]!=policy["retainedFieldRoot"]
            ||retained_field["frame"]!=request["frame"]||retained_field["characterForm"]!=membership["characterForm"]
            ||retained_field["registeredStateSha256"]!=membership["registeredPoseSha256"]
            ||retained_field["bareConfigurationSha256"]!=membership["bareConfigurationSha256"]||retained_field["component"]!=request["component"]
            ||old_texture["schema"]!="asterion.character-depth-diffuse-texture-field/1"||old_texture["colorSpace"]!="linear-srgb"
            ||retained_field["calibrationSha256"]!=policy["calibrationSha256"]||&retained_field["retainedFieldDigest"]!=wanted_field
            ||&retained_field["bodyGeometryDigest"]!=wanted_geometry
            ||retained_field["surfaceScope"]!="exact-registered-bare-body-diffuse"{
            return Err("E_SCOPE: retained K01 body material must bind exact Character form, bare configuration, registered pose and compatible diffuse calibration".into());
        }
        let body_digest=super::body_rig::body_geometry_digest(body,b,c)?;
        if body_digest!=digest_pin(wanted_geometry)?||field_digest(retained_field,b,c)?!=digest_pin(wanted_field)?{
            return Err("E_INTEGRITY: exact retained field, matching incidence and assembled native body bytes must agree with their pins".into());
        }
        let old=geometry(&retained_field["geometry"],s.vertices,s.faces,b,c)?;
        let (parts,native)=body_geometry(body,s.vertices,s.faces,b,c)?;
        let degree=size(&old_texture["degree"])?;
        if degree>s.degree{return Err("E_LIMIT: actual supported retained native chart degree".into());}
        let num=(degree+1)*(degree+2)/2;
        let old_charts=old_texture["charts"].as_array().filter(|v|v.len()==old.1.len()).ok_or("E_INTEGRITY: actual retained material incidence")?;
        let exponent=old_texture["controlExponents"].as_array().filter(|v|v.len()==num).ok_or("E_INTEGRITY: actual retained material Bernstein basis")?;
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(16,c)?;
            if exponent[indices(degree,i,j)]!=json!([i,j,degree-i-j]){
                return Err("E_INTEGRITY: independently reopened texture must keep actual ordered triangle basis".into());
            }
        }}
        b.reserve(u64::try_from(occupied.len())?.checked_mul(128).ok_or("E_LIMIT: exact known body and prior texture source lineage registry")?)?;
        let mut source_pins=occupied.iter().copied().collect::<BTreeSet<_>>();
        insert(&mut source_pins,&retained_field["evidenceRoot"],b,c)?;
        if let Some(pins)=retained_field.pointer("/captureProvenance/previousBareBodyVerificationPins"){
            for pin in pins.as_array().filter(|v|!v.is_empty()&&v.len()<=1024).ok_or("E_EVIDENCE: exact bounded earlier bare-body verification provenance")?{
                insert(&mut source_pins,pin,b,c)?;
            }
        }

        let mut charts=(0..native.1.len()).map(|_|None).collect::<Vec<_>>();
        let mut claimed=BTreeSet::new();let mut rejected=Vec::new();
        let mut used_correspondence=BTreeSet::new();
        let bindings=retained_field["bindings"].as_array().filter(|v|!v.is_empty()&&v.len()<=s.bindings)
            .ok_or("E_EVIDENCE: exact admitted portion of retained body surface appearance")?;
        b.reserve(u64::try_from(native.1.len())?.checked_mul(128).ok_or("E_LIMIT: face-level actual retained body appearance domain")?)?;
        let targets=parts.iter().map(|part|(part.id,part)).collect::<BTreeMap<_,_>>();
        for row in bindings{
            b.charge(32,c)?;b.reserve(384)?;
            let part=*targets.get(key(&row["targetComponent"])?).ok_or("E_SCOPE: actual retained target component")?;
            let face=count(&row["targetTriangle"])?;let source=count(&row["sourceTriangle"])?;
            let source_chart=old_charts.get(source).filter(|r|r["face"]==json!(source)).ok_or("E_SCOPE: exact retained source field triangle")?;
            if face>=part.face_count||!claimed.insert(part.face_base+face){
                return Err("E_SCOPE: explicit unambiguous single retained appearance binding per actual body triangle".into());
            }
            let target=part.face_base+face;
            let source_tri=old.1[source].map(|i|old.0[i]);
            let target_tri=native.1[target].map(|i|native.0[i]);
            let domain=match row.get("sourceDomain"){
                None=>Some(ChartDomain::Coincident),
                Some(domain) if domain=="exact-oriented-measured-subtriangle"=>Some(ChartDomain::ExactSubtriangle),
                Some(domain) if domain=="bounded-oriented-measured-correspondence"=>{
                    if producing{return Err("E_SCOPE: metric correspondence reopens a prior admitted appearance field only".into());}
                    let result=bounded_correspondence(row,policy,target_tri,source_tri,b,c)?;
                    insert(&mut used_correspondence,&row["correspondenceEvidenceRoot"],b,c)?;
                    result
                },
                Some(_)=>return Err("E_BINDING: actual retained diffuse source chart domain".into()),
            };
            if let Some(domain)=domain{
                charts[target]=candidate(source,source_chart,target_tri,source_tri,degree,num,domain,retained_field,&mut source_pins,b,c)?;
            }
            if charts[target].is_none(){
                rejected.push(json!({"component":part.id,"triangle":face,"sourceTriangle":source,
                    "state":"unresolved-oriented-metric-incidence-or-independent-retained-chart-evidence"}));
            }
        }
        for root in used_correspondence{
            b.charge(32,c)?;
            if source_pins.contains(root){return Err("E_SCOPE: correspondence cannot reuse original fit, heldout, or geometry source evidence".into());}
            b.reserve(128)?;
            source_pins.insert(root);
        }
        let eligible=charts.iter().map(Option::is_some).collect::<Vec<_>>();
        if !eligible.iter().any(|v|*v){
            return Ok(json!({"state":"unresolved-no-applicable-retained-measured-body-field","components":[],"preview":null,
                "unresolvedMappings":rejected,"canonicalMutation":false}));
        }
        let records=bundle["captures"].as_array().filter(|v|(s.minimum_checks..=12).contains(&v.len()))
            .ok_or("E_EVIDENCE: separately authorized actual original body RGB-D comparison views")?;
        if policy["capturePins"].as_object().is_none_or(|v|v.len()!=records.len()){
            return Err("E_EVIDENCE: no substituted or omitted body appearance verification captures".into());
        }
        let mut pixels=size(&policy["maximumAggregatePixels"])?;
        let mut bytes=size(&policy["maximumAggregateEncodedBytes"])?;
        let mut samples=s.compared_samples;
        let mut summary=(0..native.1.len()).map(|_|Check::default()).collect::<Vec<_>>();
        let mut witnesses=Vec::new();
        for v in records{
            if v["partition"]!="heldout"||v["bareConfigurationSha256"]!=membership["bareConfigurationSha256"]
                ||v["captureSurfaceScope"]!="observed-opaque-bare-body-first-hit"{
                return Err("E_SCOPE: only separate actual registered bare-body first-hit RGB-D captures can verify the retained field".into());
            }
            let view=View::admit(v,request,policy,policy,&mut source_pins,&mut pixels,b,c)?;
            witnesses.push(compare(&view,&native,&eligible,&charts,&mut summary,degree,&s,policy,near,&mut bytes,&mut samples,b,c)?);
        }
        let mut outputs=Vec::new();let mut previews=Vec::new();let mut supported=0usize;
        let preview_scope=&policy["preview"];
        let preview_level=if request["independentBodyTexturePreviewSubdivisions"].is_null(){None}else{
            if preview_scope.is_null(){return Err("E_SCOPE: independent body registered appearance preview not authorized".into());}
            let level=size(&request["independentBodyTexturePreviewSubdivisions"])?;
            if level>size(&preview_scope["maximumSubdivisions"])?{return Err("E_LIMIT: actual enrolled independent body preview resolution".into());}
            Some(level)
        };
        let mut preview_faces=if preview_level.is_some(){size(&preview_scope["maximumTriangles"])?}else{0};
        let mut preview_points=if preview_level.is_some(){size(&preview_scope["maximumVertices"])?}else{0};
        for part in &parts{
            let mut part_charts=Vec::new();let mut local_triangles=Vec::new();let mut part_supported=0usize;
            b.reserve(u64::try_from(part.face_count)?.checked_mul(1536).ok_or("E_LIMIT: retained editable body material and heldout receipts")?)?;
            for face in 0..part.face_count{
                b.charge(24,c)?;
                let global=part.face_base+face;let check=&summary[global];
                let chart=charts[global].as_ref();
                let qualified=check.qualifies(&s)&&chart.is_some();
                part_supported+=usize::from(qualified);
                if let Some(chart)=chart.filter(|_|qualified){
                    b.reserve(u64::try_from(num)?.checked_mul(256).ok_or("E_LIMIT: qualified retained diffuse body coefficients")?)?;
                    part_charts.push(json!({"face":face,"state":chart.status,"controls":chart.controls,"retainedSourceTriangle":chart.source,
                        "targetCornerToOriginalCorner":chart.target_from_source,"sourceBarycentricEnclosures":chart.source_weights,
                        "maximumSubtriangleCoefficientError":chart.restriction_error,
                        "maximumMaterialCorrespondenceMetres":chart.correspondence_distance,
                        "independentNewHeldoutViews":check.views,"independentCoverage":check.coverage_record(&s),"maximumVerifiedResidual":check.max_error,"refitPerformed":false}));
                }else{part_charts.push(json!({"face":face,"controls":null,"state":if !check.contradiction.is_null()
                        {"unresolved-heldout-body-appearance-disagreement"}else if chart.is_none(){"unresolved-no-exact-retained-chart"}
                        else{"unresolved-insufficient-independent-body-appearance-coverage"},
                        "independentNewHeldoutViews":check.views,"independentCoverage":check.coverage_record(&s),"firstDefiniteMismatch":check.contradiction}));}
                local_triangles.push(native.1[global].map(|i|i-part.vertex_base));
            }
            let mut field=json!({"schema":"asterion.character-depth-diffuse-texture-field/1","component":part.id,"colorSpace":"linear-srgb",
                "degree":degree,"controlExponents":exponent,"charts":part_charts,"independentlyVerifiedTransferredFaces":part_supported});
            if !policy["maximumSharedEdgeChannelDifference"].is_null(){
                let proof=b.with_live_scope(|b|check_chart_edges(&field,&local_triangles,policy,b,c))?;
                let held=crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(held)?;
                field["independentSharedEdgeObservation"]=proof;
            }
            if let Some(level)=preview_level{
                let face_count=level.checked_mul(level).and_then(|n|part_supported.checked_mul(n)).ok_or("E_LIMIT: complete body preview triangle extent")?;
                let point_count=level.checked_add(1).and_then(|n|n.checked_mul(level.checked_add(2)?)).and_then(|n|part_supported.checked_mul(n/2))
                    .ok_or("E_LIMIT: complete body preview vertex extent")?;
                if face_count>preview_faces||point_count>preview_points{
                    b.reserve(512)?;previews.push(json!({"component":part.id,"state":"unavailable-body-preview-aggregate-geometry-grant","nativeMesh":null}));
                }else{
                    let mut value=texture_preview::build(&field,&native.0[part.vertex_base..part.vertex_base+part.vertex_count],&local_triangles,part.id,
                        level,preview_scope,b,c)?;
                    if value["state"]=="available-derived-unlit-texture-view"{
                        preview_faces-=face_count;preview_points-=point_count;
                    }
                    value["component"]=json!(part.id);
                    previews.push(value);
                }
            }
            supported+=part_supported;outputs.push(field);
        }
        let mut result=json!({"schema":"asterion.character-independent-body-diffuse-appearance/1",
            "state":if supported>0{"independently-verified-retained-body-diffuse-surface"}else{"unresolved-no-body-retained-field-passed-independent-checks"},
            "frame":request["frame"],"registeredPoseSha256":membership["registeredPoseSha256"],
            "bareConfigurationSha256":membership["bareConfigurationSha256"],"bodyGeometryDigest":wanted_geometry,
            "retainedFieldDigest":wanted_field,"actualRetainedFieldRoot":retained_field["evidenceRoot"],
            "calibrationSha256":policy["calibrationSha256"],"supportedBodyFaces":supported,
            "unresolvedMappings":rejected,"refitPerformed":false,"roughnessAndDirectionalReflectionInferred":false,
            "unverifiedSurfaceAppearanceFilled":false,"canonicalMutation":false});
        result["components"]=Value::Array(outputs);result["independentOriginalObservations"]=Value::Array(witnesses);
        result["preview"]=if request["independentBodyTexturePreviewSubdivisions"].is_null(){Value::Null}else{Value::Array(previews)};
        Ok(result)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

fn select_shape_fields(texture:&Value,geometry:Value,charts:Vec<Value>,bindings:Vec<Value>,capture_provenance:Value)->Value{
    json!({"geometry":geometry,"texture":{"schema":texture["schema"],"colorSpace":texture["colorSpace"],
        "degree":texture["degree"],"calibrationSha256":texture["calibrationSha256"],"controlExponents":texture["controlExponents"],
        "charts":charts},"bindings":bindings,"captureProvenance":capture_provenance})
}

/// A first production candidate never relies on a stub/imported "fitted field".
/// It links exact visible-shared-body incidence from this reconstruction to
/// already observed shell charts, then requires new bare-body original rays.
pub(super) fn produce<'a>(composition:&Value,request:&'a Value,policy:&Value,membership:&Value,occupied:&BTreeSet<&'a str>,
    source_points:&[Point],source_faces:&[[usize;3]],texture:&Value,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let s=Settings::read(policy)?;
        let surface=Surface::read(policy)?;
        let body=surface.mesh(composition)?;
        if !request["bodyAppearanceBinding"]["retainedField"].is_null()
            ||policy["produceFieldEvidenceRoot"]!=policy["retainedFieldRoot"]||policy["produceFieldEvidenceRoot"].is_null()
            ||request["inferTexture"]!=true{
            return Err("E_SCOPE: authorize either newly produced independently heldout bare-body material or an exact retained signed material, never both".into());
        }
        if body.is_null()||texture.is_null(){return Ok(json!({"state":"unresolved-no-independent-body-or-fitted-evidence","retainedFieldCandidate":null}));}
        if texture["schema"]!="asterion.character-depth-diffuse-texture-field/1"||texture["colorSpace"]!="linear-srgb"
            ||texture["calibrationSha256"]!=policy["calibrationSha256"]{
            return Err("E_SCOPE: actual newly fitted shell texture and bare-body check must share the same signed linear diffuse calibration".into());
        }
        let source_charts=texture["charts"].as_array().filter(|v|v.len()==source_faces.len())
            .ok_or("E_INTEGRITY: native texture chart incidence of actual shell")?;
        let (parts,geometry)=body_geometry(body,s.vertices,s.faces,b,c)?;
        let receipts=surface.provenance(composition).as_array().filter(|rows|rows.len()==parts.len())
            .ok_or("E_INTEGRITY: exact assembled body geometric source partition")?;
        let mut points=Vec::new();let mut faces=Vec::new();let mut charts=Vec::new();let mut bindings=Vec::new();
        let mut corners=BTreeMap::<usize,usize>::new();
        for (part,receipt) in parts.iter().zip(receipts){
            b.charge(32,c)?;
            if receipt["component"]!=part.id{return Err("E_INTEGRITY: actual independently assembled body part provenance".into());}
            let origins=match surface{
                Surface::Unstitched=>{
                    if receipt["sourceKind"]!="visible-shared-body"&&receipt["sourceKind"]!="visible-measured-region-body"{continue;}
                    &receipt["sourceFaceIndices"]
                },
                Surface::ExactSeam=>&receipt["faceSources"],
                Surface::LocalMeasuredAttachment=>return Err("E_SCOPE: direct fit or exact retained field required for painted local Character attachments".into()),
            }.as_array().filter(|v|v.len()==part.face_count)
                .ok_or("E_INTEGRITY: exact source shell face for each retained body face")?;
            for (target,origin) in origins.iter().enumerate(){
                b.charge(48,c)?;
                let (origin,subdivided)=match surface{
                    Surface::Unstitched=>(count(origin)?,receipt["sourceKind"]=="visible-measured-region-body"),
                    Surface::LocalMeasuredAttachment=>return Err("E_SCOPE: original fitted local attachment appearance authority".into()),
                    Surface::ExactSeam=>{
                        if origin["sourceKind"]!="visible-shared-body"&&origin["sourceKind"]!="visible-measured-region-body"{continue;}
                        (count(&origin["sourceFace"])?,origin["originalFaceExactlySubdivided"]==true||origin["sourceKind"]=="visible-measured-region-body")
                    },
                };
                let source_tri=*source_faces.get(origin).ok_or("E_INTEGRITY: exact source shell binding")?;
                let src=source_points.get(source_tri[0]).zip(source_points.get(source_tri[1])).zip(source_points.get(source_tri[2]))
                    .map(|((a,z),u)|[*a,*z,*u]).ok_or("E_INTEGRITY: source shell triangle incidence")?;
                let observed=geometry.1[part.face_base+target].map(|i|geometry.0[i]);
                let matched=if subdivided{subset_weights(observed,src,b,c)?.is_some()}
                    else{(0..3).any(|k|observed==[src[k],src[(k+1)%3],src[(k+2)%3]])};
                if !matched{
                    return Err("E_INTEGRITY: preserved body triangles must retain exact measured shell incidence and winding".into());
                }
                let chart=&source_charts[origin];
                if chart["face"]!=json!(origin)||chart["state"]!="independently-supported-nonuniform-diffuse-chart"{continue;}
                if charts.len()>=s.bindings||faces.len()>=s.faces{return Err("E_LIMIT: admitted retained body appearance chart bindings".into());}
                let bytes=crate::native_program::value_bytes(chart,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes.checked_add(1536).ok_or("E_LIMIT: retained body fitted chart and provenance")?)?;
                b.charge(bytes.div_ceil(16)+1,c)?;
                let mut local=[0;3];
                for (i,key) in source_tri.into_iter().enumerate(){
                    if let Some(&v)=corners.get(&key){local[i]=v;continue;}
                    if points.len()>=s.vertices{return Err("E_LIMIT: admitted retained body appearance source vertices".into());}
                    local[i]=points.len();corners.insert(key,local[i]);points.push(src[i]);
                }
                let mut chart=chart.clone();
                chart["face"]=json!(charts.len());chart["originalShellFace"]=json!(origin);
                let mut binding=json!({"targetComponent":part.id,"targetTriangle":target,"sourceTriangle":charts.len()});
                if subdivided{binding["sourceDomain"]=json!("exact-oriented-measured-subtriangle");}
                bindings.push(binding);
                charts.push(chart);faces.push(local);
            }
        }
        if charts.is_empty(){
            return Ok(json!({"state":"unresolved-no-observed-native-chart-exactly-binds-independent-body",
                "retainedFieldCandidate":null,"canonicalMutation":false}));
        }
        let mut field=select_shape_fields(texture,json!({"vertices":points,"triangles":faces}),charts,bindings,Value::Null);
        field["schema"]=json!("asterion.character-retained-body-diffuse-field/1");
        field["evidenceRoot"]=policy["produceFieldEvidenceRoot"].clone();
        field["frame"]=request["frame"].clone();field["component"]=request["component"].clone();
        field["characterForm"]=membership["characterForm"].clone();field["registeredStateSha256"]=membership["registeredPoseSha256"].clone();
        field["bareConfigurationSha256"]=membership["bareConfigurationSha256"].clone();
        field["surfaceScope"]=json!("exact-registered-bare-body-diffuse");
        field["calibrationSha256"]=policy["calibrationSha256"].clone();
        field["bodyGeometryDigest"]=json!(super::body_rig::body_geometry_digest(body,b,c)?);
        field["retainedFieldDigest"]=json!(field_digest(&field,b,c)?);
        let mut checked=transfer_exact(body,request,&field,policy,membership,occupied,near,b,c)?;
        if checked["supportedBodyFaces"].as_u64().unwrap_or(0)==0{
            checked["retainedFieldCandidate"]=Value::Null;
            return Ok(checked);
        }
        let verified_parts=checked["components"].as_array().ok_or("E_INTEGRITY: native verified body material components")?;
        let mut accepted=BTreeSet::new();
        for part in verified_parts{
            for chart in part["charts"].as_array().ok_or("E_INTEGRITY: qualified actual body surface chart")?{
                b.charge(16,c)?;
                if !chart["controls"].is_null(){
                    b.reserve(128)?;accepted.insert(count(&chart["retainedSourceTriangle"])?);
                }
            }
        }
        let bindings=field["bindings"].as_array_mut().ok_or("E_INTEGRITY: actual retained body field bindings")?;
        bindings.retain(|row|row["sourceTriangle"].as_u64().and_then(|v|usize::try_from(v).ok()).is_some_and(|v|accepted.contains(&v)));
        // A contradictory/unseen coefficient is never included in the
        // witness. Preserve source numbering for diagnostics and replay.
        for (i,chart) in field["texture"]["charts"].as_array_mut().ok_or("E_INTEGRITY: actual retained body certificate charts")?.iter_mut().enumerate(){
            b.charge(16,c)?;
            if !accepted.contains(&i){*chart=json!({"face":i,"state":"unresolved-not-qualified-on-bare-body","controls":null});}
        }
        let mut previous=BTreeSet::new();
        for cap in request["bodyAppearanceBinding"]["captures"].as_array().ok_or("E_INTEGRITY: previously verified actual bare body captures")?{
            for pin in [&cap["evidenceRoot"],&cap["sourceWork"],&cap["nativeColor"]["sourceRoot"],&cap["nativeColor"]["sha256"],
                &cap["nativeDepth"]["sourceRoot"],&cap["nativeDepth"]["sha256"]].into_iter().chain(
                    cap["captureLineage"].as_array().ok_or("E_INTEGRITY: signed previous bare body source lineage")?){
                insert(&mut previous,pin,b,c)?;
            }
        }
        field["captureProvenance"]=json!({"previousBareBodyVerificationPins":previous,"kind":"prior-independent-bare-body-first-hit-checks"});
        field["retainedFieldDigest"]=json!(field_digest(&field,b,c)?);
        checked["retainedFieldDigest"]=field["retainedFieldDigest"].clone();
        checked["retainedFieldCandidate"]=json!({"payload":field,
            "state":"candidate-requires-existing-authorized-signed-publication","published":false,
            "noRefit":true,"canonicalMutation":false});
        Ok(checked)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

/// Operate on the exact independently checked E09 metric reconstruction
/// before a separately admitted K01 package or manual enrollment can exist.
pub(super) fn fit_creator_metric_appearance(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let scope=&candidate["scope"];let representation=&candidate["representation"];
        let grant=&policy["retainedAppearance"];
        let topology=&representation["topology"];
        let open=matches!(candidate["state"].as_str(),Some("retained-independently-observed-open-metric-surface"));
        let topology_admitted=if open{
            topology["closedVertexLinkTopology"]==false&&topology["boundaryLoops"].as_u64().is_some_and(|n|n>0)&&
                representation["reconstructionEvidence"]["schema"]=="asterion.open-depth-sheet-kept-observations/1"
        }else{candidate["state"]=="retained-supported-metric-surface"&&topology["boundaryLoops"]==0};
        if !topology_admitted||candidate["canonicalMutation"]!=false||
            representation["units"]!="m"||representation["frame"]!=scope["frame"]||
            scope["canonicalForm"]!=grant["characterForm"]||scope["registeredPose"]!=grant["registeredStateSha256"]||
            scope["registeredConfigurationSha256"]!=grant["bareConfigurationSha256"]||
            scope["component"]!=grant["component"]||request["component"]!=scope["component"]||request["frame"]!=scope["frame"]{
            return Err("E_SCOPE: Creator material must use the exact metric candidate pose, bare Character, frame and component".into());
        }
        let _=digest_pin(&candidate["source"]["candidateDigest"])?;
        let mut occupied=BTreeSet::new();
        super::metric_original_pins(candidate,&mut occupied,b,c)?;
        if let Some(bank)=request.get("disjointFromRigCaptures").filter(|row|!row.is_null()){
            if bank["rig"].is_null(){return Err("E_EVIDENCE: exact Creator rig source evidence to exclude from material".into());}
            let poses=bank["poses"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact Creator rig pose evidence to exclude from material")?;
            for record in std::iter::once(&bank["rig"]).chain(poses){
                capture_pins(record,&mut occupied,b,c)?;
            }
        }
        let bytes=crate::native_program::value_bytes(representation,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let source_size=crate::native_program::value_bytes(request,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes.checked_add(source_size).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: exact Creator metric and original material inputs")?)?;
        let body=json!({"frame":scope["frame"],"units":"m","characterForm":scope["canonicalForm"],
            "registeredPoseSha256":scope["registeredPose"],"bareConfigurationSha256":scope["registeredConfigurationSha256"],
            "components":[{"id":scope["component"],"vertices":representation["vertices"],"triangles":representation["triangles"]}]});
        let mut own=request.clone();
        own["fitIndependentBodyAppearance"]=json!(true);
        let scope_membership=json!({"characterForm":scope["canonicalForm"],"registeredPoseSha256":scope["registeredPose"],
            "bareConfigurationSha256":scope["registeredConfigurationSha256"]});
        let expected=digest_pin(&candidate["rigBindingGeometryDigest"])?;
        if super::body_rig::body_geometry_digest(&body,b,c)?!=expected{
            return Err("E_INTEGRITY: Creator appearance does not use unchanged qualified metric geometry".into());
        }
        let field=fit_direct(&body,&own,policy,&scope_membership,&occupied,positive(&policy["minimumDepth"])?,b,c)?;
        let output=json!({"schema":"asterion.creator-character-metric-material/1","scope":scope,
            "geometrySource":candidate["source"],"bindingGeometryDigest":expected,"material":field,
            "requiresSeparateAcceptance":true,"canonicalMutation":false});
        Ok(output)
    })?;
    let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;Ok(result)
}

/// Acquire a body-native diffuse field directly from independently admitted
/// bare-state originals. The measured sculpted geometry is never refitted;
/// equipment-hidden parts can receive observed material without shell donors.
pub(super) fn fit_direct<'a>(body:&Value,request:&'a Value,body_scope:&Value,membership:&Value,
    occupied:&BTreeSet<&'a str>,near:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let policy=&body_scope["retainedAppearance"];
    let result=b.with_live_scope(|b|->Result<Value>{
        const CAPTURE:&str="asterion.character-assembled-bare-body-appearance-check/1";
        if policy["schema"]!="asterion.character-direct-measured-bare-body-appearance-policy/1"||policy["captureSchema"]!=CAPTURE
            ||policy["characterForm"]!=membership["characterForm"]||policy["bareConfigurationSha256"]!=membership["bareConfigurationSha256"]
            ||policy["registeredStateSha256"]!=membership["registeredPoseSha256"]||policy["component"]!=request["component"]
            ||request["transferIndependentBodyAppearance"]==true||!request["bodyAppearanceBinding"]["retainedField"].is_null(){
            return Err("E_SCOPE: separately authorized direct measured opaque bare Character appearance fit".into());
        }
        let root=key(&policy["fitFieldEvidenceRoot"])?;
        let calibration=digest_pin(&policy["calibrationSha256"])?;
        if body.is_null(){return Ok(json!({"state":"unresolved-no-independently-assembled-body","retainedFieldCandidate":null,"canonicalMutation":false}));}
        if occupied.contains(root)||body["characterForm"]!=policy["characterForm"]||body["frame"]!=request["frame"]
            ||body["registeredPoseSha256"]!=policy["registeredStateSha256"]||body["bareConfigurationSha256"]!=policy["bareConfigurationSha256"]
            ||body["units"]!="m"{
            return Err("E_SCOPE: independent bare appearance belongs to this exact unchanged native body and fit target identity".into());
        }
        let maximum_vertices=size(&body_scope["maximumSourceVertices"])?;
        let maximum_faces=size(&body_scope["maximumSourceFaces"])?;
        if maximum_vertices>524288||maximum_faces>1048576||!(2..=6).contains(&size(&policy["texture"]["degree"])?)
            ||size(&policy["texture"]["maximumControlPoints"])?>28||size(&policy["texture"]["maximumSamples"])?>2_000_000{
            return Err("E_LIMIT: conservative actual bare body diffuse geometry and spatial chart grants".into());
        }
        let (parts,(vertices,triangles))=body_geometry(body,maximum_vertices,maximum_faces,b,c)?;
        let body_digest=super::body_rig::body_geometry_digest(body,b,c)?;
        let captures=request["bodyAppearanceBinding"]["captures"].as_array().filter(|v|(3..=24).contains(&v.len()))
            .ok_or("E_EVIDENCE: actual prescribed fit and independent heldout bare-state originals")?;
        if policy["capturePins"].as_object().is_none_or(|v|v.len()!=captures.len()){
            return Err("E_EVIDENCE: no substituted or omitted authorized bare-state originals".into());
        }
        let footprint=u64::try_from(occupied.len())?.checked_mul(128).and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(32)?))
            .ok_or("E_LIMIT: actual independent body source lineage and eligible surface")?;
        b.reserve(footprint)?;
        let mut sources=occupied.iter().copied().collect::<BTreeSet<_>>();
        let mut pixels=size(&policy["maximumAggregatePixels"])?;
        let mut encoded=size(&policy["maximumAggregateEncodedBytes"])?;
        if pixels>67_108_864||encoded>128<<20{return Err("E_LIMIT: total actual direct bare body RGB-D resources".into());}
        let mut fit=0usize;let mut heldout=0usize;
        let mut views=Vec::new();
        let mut retained_original_pins=BTreeSet::new();
        for observation in captures{
            b.charge(32,c)?;b.reserve(512)?;
            if observation["bareConfigurationSha256"]!=policy["bareConfigurationSha256"]
                ||observation["captureSurfaceScope"]!="observed-opaque-bare-body-first-hit"
                ||observation["evidenceRoot"]==root||observation["nativeColor"]["sourceRoot"]==root||observation["nativeDepth"]["sourceRoot"]==root{
                return Err("E_SCOPE: exactly authorized original bare-state full first-hit color and depth, not equipment-state donor appearance".into());
            }
            let view=View::admit(observation,request,policy,policy,&mut sources,&mut pixels,b,c)?;
            if view.heldout{heldout+=1;}else{fit+=1;}
            for value in [&observation["evidenceRoot"],&observation["sourceWork"],&observation["nativeColor"]["sourceRoot"],
                &observation["nativeColor"]["sha256"],&observation["nativeDepth"]["sourceRoot"],&observation["nativeDepth"]["sha256"]]
                .into_iter().chain(observation["captureLineage"].as_array().ok_or("E_INTEGRITY: exact measured source appearance lineage")?){
                if key(value)?==root{return Err("E_SCOPE: retained field must have a different identity from all enrolled captures".into());}
                insert(&mut retained_original_pins,value,b,c)?;
            }
            views.push(view);
        }
        if retained_original_pins.len()>1024{
            return Err("E_LIMIT: actual previous fit and heldout originals in the reusable bare-body field".into());
        }
        if fit<size(&policy["texture"]["minimumFitViews"])?||heldout<size(&policy["texture"]["minimumHeldoutViews"])?{
            return Err("E_EVIDENCE: at least two actual fitting views and distinct withheld color observations under the configured grant".into());
        }
        let mut collector=texture::Collector::new(texture::Settings::read(&policy["texture"])?,triangles.len(),b)?;
        let eligible=vec![true;triangles.len()];
        let mut observations=Vec::new();
        for view in &views{
            let (_,mut receipt)=collect(view,policy,&vertices,&triangles,&eligible,near,&mut encoded,&mut collector,b,c)?;
            if let Some(record)=receipt.as_object_mut(){record.remove("signedCapturePin");}
            b.reserve(256)?;observations.push(receipt);
        }
        let mut texture=collector.finish(false,&Value::Null,&vertices,&triangles,b,c)?;
        texture["calibrationSha256"]=json!(calibration);
        let edge_status=check_chart_edges(&texture,&triangles,policy,b,c)?;
        let charts=texture["charts"].as_array().ok_or("E_INTEGRITY: actual independently heldout bare-body chart incidence")?;
        let mut bindings=Vec::new();
        for part in &parts{
            for local in 0..part.face_count{
                b.charge(24,c)?;
                let global=part.face_base+local;
                if charts[global]["state"]=="independently-supported-nonuniform-diffuse-chart"{
                    b.reserve(512)?;
                    bindings.push(json!({"targetComponent":part.id,"targetTriangle":local,"sourceTriangle":global}));
                }
            }
        }
        if bindings.is_empty(){
            b.reserve(1024)?;
            let mut unresolved=json!({"state":"unresolved-no-direct-bare-body-appearance-repeated-on-independent-originals",
                "retainedFieldCandidate":null,"canonicalMutation":false});
            unresolved["sourceObservations"]=Value::Array(observations);return Ok(unresolved);
        }
        let supported=bindings.len();
        let preview=if request["independentBodyTexturePreviewSubdivisions"].is_null(){Value::Null}else{
            let scope=&policy["preview"];
            if scope.is_null(){return Err("E_SCOPE: independent direct body chart preview not authorized".into());}
            let level=size(&request["independentBodyTexturePreviewSubdivisions"])?;
            texture_preview::build(&texture,&vertices,&triangles,key(&request["component"])?,level,scope,b,c)?
        };
        let extent=u64::try_from(vertices.len())?.checked_mul(320).and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(320)?))
            .ok_or("E_LIMIT: retained measured body material geometric support")?;
        b.reserve(extent)?;
        let mut field=json!({"schema":"asterion.character-retained-body-diffuse-field/1","evidenceRoot":root,"frame":body["frame"],
            "characterForm":membership["characterForm"],"component":request["component"],"registeredStateSha256":policy["registeredStateSha256"],
            "bareConfigurationSha256":policy["bareConfigurationSha256"],"surfaceScope":"exact-registered-bare-body-diffuse",
            "calibrationSha256":calibration,"bodyGeometryDigest":body_digest,"geometry":{"vertices":vertices,"triangles":triangles},
            "captureProvenance":{"previousBareBodyVerificationPins":retained_original_pins,
                "kind":"prior-independent-bare-body-fit-and-heldout-first-hit-checks"}});
        field["texture"]=texture;
        field["bindings"]=Value::Array(bindings);
        field["retainedFieldDigest"]=json!(field_digest(&field,b,c)?);
        b.reserve(2048)?;
        let mut candidate=json!({"state":"candidate-requires-existing-authorized-signed-publication","published":false});
        candidate["payload"]=field;
        let mut output=json!({"schema":"asterion.character-independent-body-diffuse-appearance/1","state":"directly-acquired-independent-bare-body-diffuse",
            "supportedBodyFaces":supported,"actualPriorEquippedShellChartUsed":false,"existingBodyGeometryRefitted":false,
            "roughnessAndDirectionalReflectionInferred":false,"unverifiedSurfaceAppearanceFilled":false,"canonicalMutation":false});
        output["sourceObservations"]=Value::Array(observations);output["nativeChartEdgeObservations"]=edge_status;
        output["preview"]=preview;output["retainedFieldCandidate"]=candidate;
        Ok(output)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

/// Add actual original identity lanes without visiting raw raster bytes or
/// treating arbitrary material values as capture identifiers.
fn capture_pins<'a>(record:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if record.is_null(){return Ok(());}
    for field in ["evidence","evidenceRoot","sourceWork","sourceMediaSha256"]{
        if let Some(v)=record.get(field).filter(|v|!v.is_null()){insert(pins,v,b,c)?;}
    }
    if let Some(lineage)=record.get("captureLineage").filter(|v|!v.is_null()){
        if let Some(rows)=lineage.as_array(){
            for row in rows{insert(pins,row,b,c)?;}
        }else{insert(pins,lineage,b,c)?;}
    }
    for role in ["nativeColor","nativeDepth","nativeMask"]{
        for field in ["sourceRoot","sha256"]{
            if let Some(v)=record[role].get(field).filter(|v|!v.is_null()){insert(pins,v,b,c)?;}
        }
    }
    Ok(())
}
fn prior_attached_pins<'a>(request:&'a Value,grant:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<&'a str>>{
    let attached=&request["retainedBodyAttachment"];
    let mut pins=BTreeSet::new();
    let original=attached["candidate"]["originalCapturePins"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: original measured body candidate must retain its actual source capture authority for independent material acquisition")?;
    for row in original{insert(&mut pins,row,b,c)?;}
    insert(&mut pins,&grant["evidenceRoot"],b,c)?;
    let collar=&attached["registrationCollar"];
    let rig=&attached["rigPoseReadback"];
    let prior=attached["priorHiddenCompletions"].as_array().into_iter().flatten()
        .flat_map(|v|v["retainedCompletionScope"]["sourceCaptureAuthority"].as_array().into_iter().flatten());
    for record in request["vertices"].as_array().into_iter().flatten()
        .chain(request["textureCaptures"].as_array().into_iter().flatten()).chain(prior)
        .chain(super::independent_body::alternate_pose_originals(&attached["poseObservation"]))
        .chain([&request["occlusionCapture"],&request["shapeReference"],&collar["fit"],&collar["heldout"],&rig["fit"],&rig["heldout"],&rig["sweep"]]){
        capture_pins(record,&mut pins,b,c)?;
    }
    for record in std::iter::once(&rig["carriedEquipment"])
        .chain(rig["carriedEquipmentRoster"].as_array().into_iter().flatten()){
        for role in ["local","fit","heldout","sweep"]{capture_pins(&record[role],&mut pins,b,c)?;}
    }
    Ok(pins)
}
pub(super) fn fit_editable_rest(assembled:&Value,request:&Value,grant:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let p=&grant["editableBody"]["restAppearance"];
        let scope=&request["retainedBodyAttachment"]["editableRestAppearance"];
        let body=&assembled["nativeBody"];
        if p["schema"]!="asterion.character-direct-measured-bare-body-appearance-policy/1"||scope.is_null()||
            !scope["retainedField"].is_null(){
            return Err("E_SCOPE: actual separate editable-body rest diffuse fit with withheld same-state originals".into());
        }
        let occupied=prior_attached_pins(request,grant,b,c)?;
        let n=crate::native_program::value_bytes(scope,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let policy_bytes=crate::native_program::value_bytes(p,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(n.checked_add(policy_bytes).and_then(|v|v.checked_add(4096))
            .ok_or("E_LIMIT: real editable body RGB-D acquisition workset")?)?;
        let body_scope=json!({"maximumSourceVertices":grant["geometry"]["maximumSourceVertices"],
            "maximumSourceFaces":grant["geometry"]["maximumSourceFaces"],"retainedAppearance":p});
        let bound=json!({"frame":request["frame"],"component":request["component"],"fitIndependentBodyAppearance":true,
            "bodyAppearanceBinding":scope});
        let mut result=fit_direct(body,&bound,&body_scope,grant,&occupied,positive(&p["minimumAxialDepthMetres"])?,b,c)?;
        if let Some(field)=result.pointer_mut("/retainedFieldCandidate/payload"){
            let body_digest=super::body_rig::body_geometry_digest(body,b,c)?;
            if field["bodyGeometryDigest"]!=body_digest{return Err("E_INTEGRITY: editable appearance moved fitted anatomy".into());}
            field["captureProvenance"]["attachedSourceCorrespondenceDigest"]=
                json!(super::independent_body::editable_attachment_digest(assembled,b,c)?);
            field["retainedFieldDigest"]=json!(field_digest(field,b,c)?);
        }
        Ok(result)
    })
}

fn retained_controls<'a>(row:&'a Value,source:usize,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Chart<'a>>>{
    if row["controls"].is_null(){return Ok(None);}
    let status=row["state"].as_str().filter(|v|*v=="independently-supported-nonuniform-diffuse-chart")
        .ok_or("E_BINDING: actual independently supported rest material state")?;
    let n=(degree+1)*(degree+2)/2;
    let values=row["controls"].as_array().filter(|v|v.len()==n).ok_or("E_INTEGRITY: actual complete rest diffuse polynomial")?;
    b.reserve(u64::try_from(n)?.checked_mul(96).ok_or("E_LIMIT: retained rest diffuse chart controls")?)?;
    let mut controls=Vec::new();controls.try_reserve_exact(n)?;
    for v in values{
        b.charge(32,c)?;
        let rgb=tuple::<3>(v)?;
        if rgb.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_INTEGRITY: retained calibrated rest diffuse control gamut".into());}
        controls.push(rgb);
    }
    let restriction_error=match row.get("maximumSubtriangleCoefficientError"){
        Some(v) if !v.is_null()=>v.as_f64().filter(|v|v.is_finite()&&*v>=0.)
            .ok_or("E_BINDING: actual retained child chart restriction error")?,
        _=>0.,
    };
    let correspondence_distance=match row.get("maximumMaterialCorrespondenceMetres"){
        Some(v) if !v.is_null()=>Some(v.as_f64().filter(|v|v.is_finite()&&*v>=0.)
            .ok_or("E_BINDING: actual retained metric material correspondence bound")?),
        _=>None,
    };
    Ok(Some(Chart{source,controls,status,target_from_source:None,source_weights:None,restriction_error,correspondence_distance}))
}
fn same_face_domains(rest:&[Part<'_>],posed:&[Part<'_>],a:&Geometry,z:&Geometry,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if rest.len()!=posed.len()||a.0.len()!=z.0.len()||a.1.len()!=z.1.len(){
        return Err("E_BINDING: actual native pose and rest must preserve full material incidence".into());
    }
    for (a,z) in rest.iter().zip(posed){
        b.charge(64,c)?;
        if a.id!=z.id||a.vertex_base!=z.vertex_base||a.vertex_count!=z.vertex_count||
            a.face_base!=z.face_base||a.face_count!=z.face_count{
            return Err("E_BINDING: actual native material component identities changed after pose".into());
        }
    }
    for (a,z) in a.1.iter().zip(&z.1){
        b.charge(24,c)?;
        if a!=z{return Err("E_BINDING: native rig changed an oriented material face".into());}
    }
    Ok(())
}

/// Replay real independently acquired rest materials on the actual emitted
/// skin pose. The geometry is never refitted from these RGB-D originals.
/// Fit/check partitioning remains independent across rest and posed views,
/// and source correspondence retains every measured/inferred face's own
/// authority. Partial coverage is not promoted to whole-body material proof.
// Reusable renderer body on the exact retained joint hierarchy. The
// coefficients have already passed the independent posed first-hit check;
// the scene uses their rest-face addresses, never fits paint to the pose.
fn composed_renderer(rig:&Value,fields:&Value,geometry:&str,source_authority:&str,field_digest:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        if rig["units"]!="m"||rig["space"]!="rig-bind-world"||rig["matrixConvention"]!="row-major"||
            super::body_rig::body_geometry_digest(rig,b,c)?!=geometry{
            return Err("E_BINDING: renderer must reuse the exact verified original native rig".into());
        }
        let components=rig["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual rig parts")?;
        let fields=fields.as_array().filter(|v|v.len()==components.len()).ok_or("E_BINDING: complete posed material part roster")?;
        let joint_count=rig["joints"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual retained rig hierarchy")?.len();
        if rig["inverse_bind_matrices"].as_array().is_none_or(|v|v.len()!=joint_count){
            return Err("E_BINDING: complete original inverse bind matrices".into());
        }
        let scene_bytes=crate::native_program::value_bytes(rig,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(scene_bytes.checked_mul(2).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: reusable composed rig scene")?)?;
        let catalog=json!({"joints":rig["joints"],"inverse_bind_matrices":rig["inverse_bind_matrices"],"matrixConvention":rig["matrixConvention"]});
        let catalog_digest=super::body_rig::digest("K01-measured-body-rig-catalog/v1",&catalog,b,c)?;
        let mut scene=rig.clone();let mut materials=vec![json!({"baseColor":[0.5,0.5,0.5,1.]})];
        let mut supported=0usize;let mut total=0usize;let mut provenance=Vec::new();
        for (part_index,(part,field)) in components.iter().zip(fields).enumerate(){
            let vertices=part["vertices"].as_array().ok_or("E_BINDING: actual retained vertices")?;
            let faces=part["triangles"].as_array().ok_or("E_BINDING: actual retained triangles")?;
            if part["joint_indices"].as_array().is_none_or(|v|v.len()!=vertices.len())||
                part["weights"].as_array().is_none_or(|v|v.len()!=vertices.len()){
                return Err("E_BINDING: exact retained influence roster must cover every original part".into());
            }
            if field["component"]!=part["id"]||field["colorSpace"]!="linear-srgb"{
                return Err("E_BINDING: renderer material cannot target another rig component or color space".into());
            }
            let degree=size(&field["degree"])?;
            if !(1..=12).contains(&degree){return Err("E_LIMIT: actual triangular diffuse field degree".into());}
            let rows=field["charts"].as_array().filter(|v|v.len()==faces.len()).ok_or("E_BINDING: material face incidence")?;
            total=total.checked_add(faces.len()).ok_or("E_LIMIT: composed renderer face count")?;
            b.reserve(u64::try_from(faces.len())?.checked_mul(192).ok_or("E_LIMIT: complete renderer face assignments")?)?;
            let mut indices=Vec::with_capacity(faces.len());
            for (face,row) in rows.iter().enumerate(){
                b.charge(96,c)?;
                if row["face"]!=json!(face){return Err("E_BINDING: actual oriented material face address changed".into());}
                if row["controls"].is_null(){indices.push(0);continue;}
                let coverage=&row["independentCoverage"];
                let checks=coverage["qualifiedIndependentChecks"].as_u64().unwrap_or(0);
                let required=coverage["minimumIndependentChecks"].as_u64().unwrap_or(0);
                if row["state"]!="independently-reobserved-retained-material-on-actual-native-pose"||
                    !matches!(coverage["mode"].as_str(),Some("whole-face-per-view"|"each-cell-across-views"))||
                    coverage["completeIndependentViews"]!=row["independentNewHeldoutViews"]||
                    required==0||checks<required||row["refitPerformed"]!=false{
                    return Err("E_EVIDENCE: renderer cannot convert an unverified chart into retained material".into());
                }
                let controls=row["controls"].as_array().filter(|v|v.len()==(degree+1)*(degree+2)/2)
                    .ok_or("E_BINDING: complete actual triangular material control bank")?;
                for color in controls{
                    b.charge(32,c)?;
                    if tuple::<3>(color)?.iter().any(|v|!(0. ..=1.).contains(v)){
                        return Err("E_EVIDENCE: actual calibrated diffuse control gamut".into());
                    }
                }
                let bytes=crate::native_program::value_bytes(&row["controls"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes.checked_add(1024).ok_or("E_LIMIT: operative native renderer material")?)?;
                indices.push(materials.len());
                materials.push(json!({"nativeDiffuseReflectance":{"schema":"asterion.native-triangular-bernstein-diffuse/1",
                    "degree":degree,"controlsLinearRGB":row["controls"]}}));
                provenance.push(json!({"component":part["id"],"face":face,"originalChart":row["retainedRestSourceTriangle"],
                    "sourceAuthority":row["sourceAuthority"],"maximumMaterialCorrespondenceMetres":row["maximumMaterialCorrespondenceMetres"]}));
                supported=supported.checked_add(1).ok_or("E_LIMIT: supported composed material faces")?;
            }
            scene["components"][part_index]["material"]=json!(0);
            scene["components"][part_index]["faceMaterials"]=json!(indices);
        }
        if supported==0{return Ok(Value::Null);}
        scene["materials"]=Value::Array(materials);
        Ok(json!({"schema":"asterion.character-composed-rig-and-diffuse-binding/1",
            "state":"native-composed-rig-and-diffuse-operate-on-the-same-attached-body",
            "nativeRiggedAppearanceBody":scene,"bindingGeometryDigest":geometry,"actualRigCatalogDigest":catalog_digest,
            "attachmentCorrespondenceDigest":source_authority,"restMaterialFieldDigest":field_digest,
            "supportedNativeFaces":supported,"unresolvedNativeFaces":total-supported,"chartedNativeFaces":provenance,
            "unknownAppearanceUsesNeutralDiagnosticOnly":true,"nativeGeometryAndSkinWeightsAltered":false,
            "wholeCharacterCoverageCertified":false,"heldoutUsedForFitting":false,"receiverTrainingRequired":false,
            "canonicalMutation":false}))
    })
}

pub(super) fn verify_attached(assembled:&Value,request:&Value,grant:&Value,source_authority:&str,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        let policy=&grant["materialReplay"];
        let scope=&request["retainedBodyAttachment"]["materialReplay"];
        let rest_policy=&policy["rest"];let pose_policy=&policy["heldoutPose"];
        let rest=&assembled["nativeBody"];
        let rig_proof=&assembled["combinedRigPoseVerification"];
        if policy["schema"]!="asterion.character-attached-body-material-replay-policy/1"||
            rest_policy["registeredStateSha256"]!=grant["registeredPoseSha256"]||
            rest_policy["calibrationSha256"]!=pose_policy["calibrationSha256"]||
            [rest_policy,pose_policy].into_iter().any(|p|p["characterForm"]!=grant["characterForm"]||
                p["component"]!=grant["component"]||p["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]){
            return Err("E_SCOPE: actual composed rest and separately calibrated pose material authority".into());
        }
        let _=digest_pin(&json!(source_authority))?;
        let geometry=super::body_rig::body_geometry_digest(rest,b,c)?;
        if rig_proof["state"]!="retained-combined-rig-replayed-and-independently-measured"{
            return Ok(json!({"state":"unresolved-no-independently-verified-combined-rig-pose","nativeRestMaterial":null,
                "nativePosedMaterial":null,"combinedMaterialAndRigVerified":false,"canonicalMutation":false}));
        }
        let posed=&rig_proof["nativePosedBody"];
        if rig_proof["originalRestGeometryDigest"]!=geometry||rig_proof["originalAttachmentCorrespondenceDigest"]!=source_authority||
            rig_proof["registeredPoseSha256"]!=pose_policy["registeredStateSha256"]||
            posed["frame"]!=rest["frame"]||posed["units"]!="m"||posed["space"]!="world"||posed["deformation"]!="final"{
            return Err("E_BINDING: material replay must use the exact independently reopened actual heldout posed geometry".into());
        }
        let s=Settings::read(pose_policy)?;
        let near=positive(&policy["minimumAxialDepthMetres"])?;
        let mut occupied=prior_attached_pins(request,grant,b,c)?;
        let rest_bundle=&scope["rest"];
        let pose_bundle=&scope["heldoutPose"];
        if !pose_bundle["retainedField"].is_null(){return Err("E_SCOPE: posed comparison cannot substitute a second fitted field".into());}
        let input_bytes=crate::native_program::value_bytes(rest_bundle,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(input_bytes.checked_add(4096).ok_or("E_LIMIT: exact enrolled material acquisition request")?)?;
        let mut rest_request=json!({"frame":request["frame"],"component":request["component"],
            "bodyAppearanceBinding":rest_bundle,"independentBodyTexturePreviewSubdivisions":request["attachedBodyMaterialPreviewSubdivisions"]});
        let direct=rest_policy["schema"]=="asterion.character-direct-measured-bare-body-appearance-policy/1";
        let mut rest_result=if direct{
            rest_request["fitIndependentBodyAppearance"]=json!(true);
            let limits=&grant["geometry"];
            let body_scope=json!({"maximumSourceVertices":limits["maximumSourceVertices"],
                "maximumSourceFaces":limits["maximumSourceFaces"],"retainedAppearance":rest_policy});
            fit_direct(rest,&rest_request,&body_scope,grant,&occupied,near,b,c)?
        }else{
            let field=&rest_bundle["retainedField"];
            if field["captureProvenance"]["attachedSourceCorrespondenceDigest"]!=source_authority||
                field["bodyGeometryDigest"]!=geometry{
                return Err("E_BINDING: retained composed-body material must bind exact original measured/inferred attachment authority".into());
            }
            rest_request["transferIndependentBodyAppearance"]=json!(true);
            transfer(rest,&rest_request,rest_policy,grant,&occupied,near,b,c)?
        };
        // Add original source partitions from both rest acquisition and a
        // previously retained field before any independent posed observation.
        for record in rest_bundle["captures"].as_array().ok_or("E_EVIDENCE: actual enrolled rest appearance originals")?{
            capture_pins(record,&mut occupied,b,c)?;
        }
        if let Some(roots)=rest_policy["orientedMaterialCorrespondenceEvidence"].as_array(){
            for root in roots{insert(&mut occupied,root,b,c)?;}
        }
        if direct{
            insert(&mut occupied,&rest_policy["fitFieldEvidenceRoot"],b,c)?;
        }else{
            let field=&rest_bundle["retainedField"];
            insert(&mut occupied,&field["evidenceRoot"],b,c)?;
            if let Some(rows)=field.pointer("/captureProvenance/previousBareBodyVerificationPins").and_then(Value::as_array){
                for pin in rows{insert(&mut occupied,pin,b,c)?;}
            }
            for chart in field["texture"]["charts"].as_array().into_iter().flatten(){
                if chart["controls"].is_null(){continue;}
                let _=referenced_captures(chart,field,&mut occupied,b,c)?;
            }
        }
        let (rest_parts,rest_geometry)=body_geometry(rest,s.vertices,s.faces,b,c)?;
        let (pose_parts,posed_geometry)=body_geometry(posed,s.vertices,s.faces,b,c)?;
        same_face_domains(&rest_parts,&pose_parts,&rest_geometry,&posed_geometry,b,c)?;
        let pose_geometry=super::body_rig::body_geometry_digest(posed,b,c)?;
        let face_count=rest_geometry.1.len();
        if count(&rest_result["supportedBodyFaces"]).unwrap_or(0)==0{
            return Ok(json!({"state":"unresolved-no-independent-rest-material","nativeRestMaterial":rest_result,
                "nativePosedMaterial":null,"combinedMaterialAndRigVerified":false,"canonicalMutation":false}));
        }
        if direct{
            let field=&mut rest_result["retainedFieldCandidate"]["payload"];
            if field["bodyGeometryDigest"]!=geometry{return Err("E_INTEGRITY: direct rest field changed geometry authority".into());}
            b.reserve(1024)?;
            field["captureProvenance"]["attachedSourceCorrespondenceDigest"]=json!(source_authority);
            field["captureProvenance"]["geometryAuthority"]=json!("mixed-measured-and-inferred-native-source-charts");
            field["retainedFieldDigest"]=json!(field_digest(field,b,c)?);
        }
        let field=if direct{&rest_result["retainedFieldCandidate"]["payload"]}else{&rest_bundle["retainedField"]};
        let degree=size(&field["texture"]["degree"])?;
        if degree>s.degree{return Err("E_LIMIT: actual composed material polynomial degree exceeds the independent pose grant".into());}
        let num=(degree+1)*(degree+2)/2;
        let exponents=field["texture"]["controlExponents"].as_array().filter(|v|v.len()==num)
            .ok_or("E_INTEGRITY: actual retained diffuse control basis")?;
        for i in 0..=degree{for j in 0..=degree-i{
            b.charge(16,c)?;
            if exponents[indices(degree,i,j)]!=json!([i,j,degree-i-j]){
                return Err("E_INTEGRITY: actual retained diffuse ordered Bernstein basis".into());
            }
        }}
        b.reserve(u64::try_from(face_count)?.checked_mul(256).ok_or("E_LIMIT: actual rest and posed material chart bank")?)?;
        let mut charts=(0..face_count).map(|_|None).collect::<Vec<_>>();
        if direct{
            let rows=field["texture"]["charts"].as_array().filter(|v|v.len()==face_count)
                .ok_or("E_INTEGRITY: complete direct rest native chart incidence")?;
            for binding in field["bindings"].as_array().ok_or("E_INTEGRITY: actual supported rest face bindings")?{
                let target=key(&binding["targetComponent"])?;
                let part=rest_parts.iter().find(|p|p.id==target).ok_or("E_INTEGRITY: actual direct rest material part")?;
                let local=count(&binding["targetTriangle"])?;let source=count(&binding["sourceTriangle"])?;
                if local>=part.face_count||source!=part.face_base+local||charts[source].is_some()||rows[source]["face"]!=json!(source){
                    return Err("E_INTEGRITY: exact direct rest material face provenance".into());
                }
                charts[source]=retained_controls(&rows[source],source,degree,b,c)?;
            }
        }else{
            let fields=rest_result["components"].as_array().filter(|v|v.len()==rest_parts.len())
                .ok_or("E_INTEGRITY: actual reopened rest material part roster")?;
            for (part,field) in rest_parts.iter().zip(fields){
                if field["component"]!=part.id||size(&field["degree"])?!=degree||field["controlExponents"]!=json!(exponents){
                    return Err("E_BINDING: actual reopened rest field part or basis mismatch".into());
                }
                let rows=field["charts"].as_array().filter(|v|v.len()==part.face_count)
                    .ok_or("E_INTEGRITY: exact rest material chart count")?;
                for (i,row) in rows.iter().enumerate(){
                    if row["face"]!=json!(i){return Err("E_INTEGRITY: actual rest material face identity".into());}
                    if !row["controls"].is_null(){
                        charts[part.face_base+i]=retained_controls(row,count(&row["retainedSourceTriangle"])?,degree,b,c)?;
                    }
                }
            }
        }
        let rest_count=charts.iter().filter(|v|v.is_some()).count();
        if rest_count!=count(&rest_result["supportedBodyFaces"])?||rest_count>s.bindings{
            return Err("E_BINDING: independently supported actual rest face count and posed verification grant".into());
        }
        let records=pose_bundle["captures"].as_array().filter(|v|(s.minimum_checks..=12).contains(&v.len()))
            .ok_or("E_EVIDENCE: independent original posed RGB-D comparison views")?;
        if pose_policy["capturePins"].as_object().is_none_or(|v|v.len()!=records.len()){
            return Err("E_EVIDENCE: complete separately enrolled posed original roster".into());
        }
        let eligible=charts.iter().map(Option::is_some).collect::<Vec<_>>();
        let mut summary=(0..face_count).map(|_|Check::default()).collect::<Vec<_>>();
        let mut pixels=size(&pose_policy["maximumAggregatePixels"])?;
        let mut bytes=size(&pose_policy["maximumAggregateEncodedBytes"])?;
        let mut samples=s.compared_samples;
        let mut witnesses=Vec::new();
        for record in records{
            if record["partition"]!="heldout"||record["bareConfigurationSha256"]!=grant["bareConfigurationSha256"]||
                record["captureSurfaceScope"]!="observed-opaque-bare-body-first-hit"{
                return Err("E_SCOPE: actual independently acquired posed bare-body first-hit originals".into());
            }
            let view=View::admit(record,request,pose_policy,pose_policy,&mut occupied,&mut pixels,b,c)?;
            witnesses.push(compare(&view,&posed_geometry,&eligible,&charts,&mut summary,degree,&s,pose_policy,near,&mut bytes,&mut samples,b,c)?);
        }
        let maps=assembled["sourceMaps"].as_array().filter(|v|v.len()==rest_parts.len())
            .ok_or("E_BINDING: complete actual assembled material face source ownership")?;
        let mut output=Vec::new();let mut qualified=0usize;
        for (part,map) in rest_parts.iter().zip(maps){
            let provenance=map["faceSources"].as_array().filter(|v|v.len()==part.face_count&&map["component"]==part.id)
                .ok_or("E_BINDING: exact actual posed material source incidence")?;
            let mut rows=Vec::new();
            for local in 0..part.face_count{
                b.charge(64,c)?;
                let i=part.face_base+local;let check=&summary[i];
                let supported=check.qualifies(&s)&&charts[i].is_some();
                let mut row=json!({"face":local,"state":if supported{"independently-reobserved-retained-material-on-actual-native-pose"}
                    else if !check.contradiction.is_null(){"unresolved-posed-material-disagreement"}
                    else if charts[i].is_none(){"unresolved-no-independent-rest-material"}
                    else{"unresolved-insufficient-independent-posed-material-coverage"},
                    "sourceAuthority":provenance[local],"independentNewHeldoutViews":check.views,"independentCoverage":check.coverage_record(&s),
                    "maximumVerifiedChannelResidual":check.max_error,"firstDefiniteMismatch":check.contradiction,
                    "controls":null,"refitPerformed":false});
                if let Some(chart)=charts[i].as_ref().filter(|_|supported){
                    row["controls"]=json!(chart.controls);
                    row["maximumSubtriangleCoefficientError"]=json!(chart.restriction_error);
                    row["maximumMaterialCorrespondenceMetres"]=json!(chart.correspondence_distance);
                    row["retainedRestSourceTriangle"]=json!(chart.source);
                    qualified=qualified.checked_add(1).ok_or("E_LIMIT: qualified posed material faces")?;
                }
                let row_bytes=crate::native_program::value_bytes(&row,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(row_bytes.checked_add(64).ok_or("E_LIMIT: actual posed material face receipt")?)?;
                rows.push(row);
            }
            output.push(json!({"component":part.id,"schema":"asterion.character-depth-diffuse-texture-field/1",
                "degree":degree,"controlExponents":exponents,"colorSpace":"linear-srgb","charts":rows}));
        }
        let complete=qualified==face_count&&face_count!=0;
        let field_digest_value=field["retainedFieldDigest"].clone();
        let original_rig=rig_proof.get("nativeRiggedBody").unwrap_or(&request["retainedBodyAttachment"]["rigPoseReadback"]["fit"]["nativeRiggedBody"]);
        if super::body_rig::body_geometry_digest(original_rig,b,c)?!=geometry{
            return Err("E_INTEGRITY: retained reusable rig no longer binds actual material rest geometry".into());
        }
        let mut copied=4096u64;
        for value in [original_rig,field,posed,&assembled["sourceMaps"],&rest_result]{
            let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            copied=copied.checked_add(bytes).ok_or("E_LIMIT: reusable combined native rig and materials")?;
        }
        b.reserve(copied)?;
        let mut qualified_rest=Vec::new();
        for part in &rest_parts{
            let faces=(0..part.face_count).filter(|i|eligible[part.face_base+i]).collect::<Vec<_>>();
            qualified_rest.push(json!({"component":part.id,"faces":faces}));
        }
        let mut native=json!({"schema":"asterion.character-composed-material-skin-binding/1",
            "restGeometryDigest":geometry,"attachmentCorrespondenceDigest":source_authority,
            "restMaterialFieldDigest":field_digest_value,"poseGeometryDigest":pose_geometry,
            "registeredHeldoutPoseSha256":rig_proof["registeredPoseSha256"],
            "nativeRiggedBody":original_rig,"retainedRestMaterial":field,"restQualifiedFaceDomains":qualified_rest,"nativePosedBody":posed,
            "sourceMaps":maps,"posedMaterialComponents":output,
            "materialCoordinates":"original-oriented-face-barycentric",
            "materialAndGeometryAuthoritySeparate":true,"receiverTrainingRequired":false,
            "inferredGeometryPromotedToCanon":false,"futurePoseOrDirectionalReflectanceCertified":false,"canonicalMutation":false});
        let renderer=composed_renderer(original_rig,&native["posedMaterialComponents"],&geometry,source_authority,
            &native["restMaterialFieldDigest"],b,c)?;
        b.reserve(crate::native_program::value_bytes(&renderer,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        native["nativeRendererBinding"]=renderer;
        native["independentPosedMaterialObservations"]=Value::Array(witnesses);
        Ok(json!({"schema":"asterion.character-independently-observed-composed-body-material-rig/1",
            "state":if complete{"all-retained-rest-diffuse-faces-independently-reobserved-on-actual-native-pose"}
                else{"partial-or-unresolved-composed-body-material-coverage"},
            "actualBodyFaces":face_count,"supportedRestFaces":rest_count,"independentlyReobservedPosedFaces":qualified,
            "nativeRestMaterial":rest_result,"nativePosedMaterial":native,
            "combinedMaterialAndRigVerified":complete,"heldoutUsedForFitting":false,
            "materialOrGeometryRefittedForHeldoutPose":false,"canonicalMutation":false}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    use image::ImageEncoder;
    use sha2::{Digest,Sha256};

    fn png(codes:impl IntoIterator<Item=u16>,w:u32,h:u32,kind:image::ExtendedColorType)->Vec<u8>{
        let bytes=codes.into_iter().flat_map(u16::to_ne_bytes).collect::<Vec<_>>();
        let mut result=Vec::new();
        image::codecs::png::PngEncoder::new(&mut result).write_image(&bytes,w,h,kind).unwrap();
        result
    }
    fn digest_fixture(domain:&str,v:&Value)->String{
        digest(domain,v,&mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap()
    }
    fn fixture(disagree:bool,reversed:bool,foreground:bool)->(Value,Value,Value,Value){
        fixture_at(disagree,reversed,foreground,0)
    }
    fn fixture_at(disagree:bool,reversed:bool,foreground:bool,salt:u16)->(Value,Value,Value,Value){
        let matching=[[0.,0.,1.],[0.,1.,1.],[1.,0.,1.]];
        let unknown=[[1.5,0.,1.],[1.5,1.,1.],[2.5,0.,1.]];
        let body=json!({"frame":"world","units":"m","components":[
            {"id":"actual-matched-body","vertices":matching,"triangles":[[0,1,2]]},
            {"id":"other-unmeasured-body","vertices":unknown,"triangles":[[0,1,2]]}]});
        let body_sha=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        let calibration="a".repeat(64);let pose="b".repeat(64);let bare="e".repeat(64);let root=format!("new-independent-body-capture-{salt}");
        let original_order=if reversed{[matching[2],matching[1],matching[0]]}else{[matching[2],matching[0],matching[1]]};
        let field=json!({"geometry":{"vertices":original_order,"triangles":[[0,1,2]]},
            "texture":{"schema":"asterion.character-depth-diffuse-texture-field/1","colorSpace":"linear-srgb","degree":1,
                "controlExponents":[[0,0,1],[0,1,0],[1,0,0]],"charts":[{"face":0,"state":"independently-supported-nonuniform-diffuse-chart",
                    "controls":[[0.2,0.4,0.4],[0.2,0.3,0.4],[0.4,0.3,0.4]],
                    "views":[{"partition":"fit","root":"prior-actual-source-fit","sourceWork":"prior-actual-fit-work",
                        "actualOriginalAndCapturePins":["c".repeat(64),"prior-fit-lineage"]},
                        {"partition":"heldout","root":"prior-actual-source-holdout","sourceWork":"prior-actual-holdout-work",
                        "actualOriginalAndCapturePins":["d".repeat(64),"prior-holdout-lineage"]}]}]},
            "bindings":[{"targetComponent":"actual-matched-body","targetTriangle":0,"sourceTriangle":0}],"captureProvenance":null});
        let field_sha=digest_fixture("K01-retained-body-diffuse-field/v1",&field);
        let mut signed=field;
        signed["schema"]=json!("asterion.character-retained-body-diffuse-field/1");
        signed["evidenceRoot"]=json!("retained-body-appearance");
        signed["frame"]=json!("world");signed["characterForm"]=json!("measured-character");signed["component"]=json!("assembled-body");
        signed["registeredStateSha256"]=json!(pose);signed["bareConfigurationSha256"]=json!(bare);
        signed["surfaceScope"]=json!("exact-registered-bare-body-diffuse");signed["calibrationSha256"]=json!(calibration);
        signed["bodyGeometryDigest"]=json!(body_sha);signed["retainedFieldDigest"]=json!(field_sha);

        let [w,h]=[88u32,48u32];
        let f=38.;let shift=3.+f64::from(salt);
        let codes=(0..h).flat_map(|y|(0..w).flat_map(move|x|{
            let x=(f64::from(x)+0.5-shift)/f;let y=(f64::from(y)+0.5-shift)/f;
            [0.2+0.2*x+if disagree{0.12}else{0.},0.3+0.1*y,0.4]
                .map(|v|(v.clamp(0.,1.)*65535.).round()as u16)
        }));
        let color=png(codes,w,h,image::ExtendedColorType::Rgb16);
        let depth=png(std::iter::repeat_n(if foreground{8000u16}else{10000u16+salt},(w*h)as usize),w,h,image::ExtendedColorType::L16);
        let sha=|bytes:&[u8]|format!("{:x}",Sha256::digest(bytes));
        let color_sha=sha(&color);let depth_sha=sha(&depth);

        let capture=json!({"schema":"asterion.character-assembled-bare-body-appearance-check/1","evidenceRoot":root,
            "partition":"heldout","frame":"world","component":"assembled-body","characterForm":"measured-character",
            "registeredStateSha256":pose,"bareConfigurationSha256":bare,"captureSurfaceScope":"observed-opaque-bare-body-first-hit",
            "pixelConvention":"top-left-pixel-cell","units":"m","extent":[w,h],"camera":[[f,0.,shift,0.],[0.,f,shift,0.],[0.,0.,1.,0.]],
            "captureLineage":[format!("new-body-capture-lineage-{salt}")],"sourceWork":format!("new-independent-body-capture-work-{salt}"),"pixelLocalizationError":0.001,
            "nativeColor":{"schema":"asterion.character-calibrated-original-diffuse-rgb16/1","captureRoot":root,"frame":"world",
                "component":"assembled-body","extent":[w,h],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "encoding":"u16-linear-srgb-diffuse-reflectance","calibrationSha256":calibration,"maximumChannelError":0.00002,
                "sourceRoot":format!("new-body-color-original-{salt}"),"encodedBytes":color.len(),"sha256":color_sha},
            "nativeDepth":{"schema":"asterion.character-calibrated-original-depth/1","captureRoot":root,"frame":"world",
                "component":"assembled-body","extent":[w,h],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "kind":"first-visible-axial-depth-rounded","units":"m","sourceRoot":format!("new-body-depth-original-{salt}"),"encodedBytes":depth.len(),
                "sha256":depth_sha,"metresPerCode":0.0001,"offsetMetres":0.,"maximumAbsoluteErrorMetres":0.0001,"invalidCodes":[0]},
            "nativeColorInput":{"nativeBytes":color},"nativeDepthInput":{"nativeBytes":depth}});
        let pin=|name:&str|json!({"sourceRoot":capture[name]["sourceRoot"],"encodedBytes":capture[name]["encodedBytes"],"sha256":capture[name]["sha256"]});
        let policy=json!({"schema":"asterion.character-retained-body-appearance-policy/1","retainedFieldRoot":"retained-body-appearance",
            "captureSchema":"asterion.character-assembled-bare-body-appearance-check/1","characterForm":"measured-character","component":"assembled-body",
            "registeredStateSha256":pose,"bareConfigurationSha256":bare,"bodyGeometryDigest":body_sha,"retainedFieldDigest":field_sha,
            "calibrationSha256":calibration,"maximumSourceVertices":32,"maximumSourceFaces":32,"maximumDegree":4,"maximumBindings":4,
            "maximumPixelsPerView":10000,"maximumAggregatePixels":10000,"maximumAggregateEncodedBytes":1048576,
            "maximumComparedSamples":10000,"minimumIndependentChecks":1,"coverageSubdivisions":3,"minimumSamplesPerCell":2,
            "maximumRegistrationErrorMetres":0.001,"maximumDepthIntervalMetres":0.001,"maximumPixelLocalizationError":0.01,
            "maximumCalibratedChannelUncertainty":0.0001,"maximumHeldoutChannelError":0.002,
            "capturePins":{(root):{"partition":"heldout","color":pin("nativeColor"),"depth":pin("nativeDepth")}},
            "preview":{"maximumSubdivisions":8,"maximumVertices":256,"maximumTriangles":256,"maximumLinearColorError":0.05,
                "maximumCoordinateErrorMetres":0.00001}});
        let request=json!({"frame":"world","component":"assembled-body","independentBodyTexturePreviewSubdivisions":4,
            "bodyAppearanceBinding":{"retainedField":signed,"captures":[capture]}});
        let membership=json!({"characterForm":"measured-character","registeredPoseSha256":pose,"bareConfigurationSha256":bare});
        (body,request,policy,membership)
    }
    #[test]
    fn enrolled_exact_seam_appearance_reopens_actual_bound_field_and_never_substitutes_unstitched_body(){
        let (body,mut request,mut policy,membership)=fixture(false,false,false);
        policy["bodySurface"]=json!("exact-measured-seam");
        request["transferIndependentBodyAppearance"]=json!(true);
        let grant=json!({"retainedAppearance":policy,"exactSeamJoining":{"maximumSeamEdges":8}});
        let mut composition=json!({"nativeBody":body,"exactSeamJoinedBody":{
            "state":"independently-checked-exact-from-measured-body-seams","nativeBody":body}});
        composition["nativeBody"]["components"][0]["id"]=json!("unstitched-other-mesh");
        let invoke=|composition:&Value|apply_composed(composition,&request,&grant,&membership,&BTreeSet::new(),&[],&[],
            &Value::Null,0.01,&mut Budget::new(1<<28,1<<27),&AtomicBool::new(false));
        let output=invoke(&composition).unwrap();
        assert_eq!(output["bodySurface"],"exact-measured-seam");
        assert_eq!(output["supportedBodyFaces"],1);
        composition["exactSeamJoinedBody"]["nativeBody"]["components"][0]["id"]=json!("changed-stitched-surface");
        assert!(invoke(&composition).unwrap_err().to_string().contains("assembled native body bytes"));
        composition["exactSeamJoinedBody"]=Value::Null;
        let unresolved=invoke(&composition).unwrap();
        assert_eq!(unresolved["state"],"unresolved-no-independently-verified-exact-seam-for-appearance");
        assert_eq!(unresolved["unstitchedFallbackAutomaticallySubstituted"],false);
    }

    #[test]
    fn retained_material_reopens_with_exact_rational_body_authority_not_only_display_vertices(){
        let (mut body,mut request,mut policy,membership)=fixture(false,false,false);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let part=&mut body["components"][0];
        let exact=part["vertices"].as_array().unwrap().iter().map(|raw|{
            crate::native_geometry::RationalVertex::from_binary64(tuple::<3>(raw).unwrap(),&mut b,&c)
                .unwrap().wire(&mut b,&c).unwrap()
        }).collect::<Vec<_>>();
        part["sourceAuthority"]=json!({"rationalRefinement":{"schema":"asterion.character-exact-rational-chart-refinement/1",
            "exactVertices":exact,"maximumPortableProjectionErrorMetres":0.,"completeDirectedShellProof":true}});
        let digest=super::super::body_rig::body_geometry_digest(&body,&mut b,&c).unwrap();
        policy["bodyGeometryDigest"]=json!(digest);
        request["bodyAppearanceBinding"]["retainedField"]["bodyGeometryDigest"]=json!(digest);
        assert_eq!(run(&body,&request,&policy,&membership).unwrap()["supportedBodyFaces"],1);
        body["components"][0]["sourceAuthority"]["rationalRefinement"]["exactVertices"][0]["denominator"]=json!("3");
        assert!(run(&body,&request,&policy,&membership).unwrap_err().to_string().contains("assembled native body bytes"));
    }

    #[test]
    fn actual_body_chart_production_roundtrips_with_a_new_bare_rgbd_original_without_refit(){
        let (body,mut request,mut program_policy,membership)=fixture(false,false,false);
        let source=request["bodyAppearanceBinding"]["retainedField"].take();
        let geometry=source["geometry"]["vertices"].as_array().unwrap().iter()
            .map(|v|tuple::<3>(v).unwrap()).collect::<Vec<_>>();
        let mut texture=source["texture"].clone();texture["calibrationSha256"]=program_policy["calibrationSha256"].clone();
        program_policy["produceFieldEvidenceRoot"]=program_policy["retainedFieldRoot"].clone();
        program_policy["retainedFieldDigest"]=Value::Null;
        program_policy["bodyGeometryDigest"]=Value::Null;
        request["inferTexture"]=json!(true);
        let composition=json!({"nativeBody":body,"partSourceEvidence":[
            {"component":"actual-matched-body","sourceKind":"visible-shared-body","sourceFaceIndices":[0]},
            {"component":"other-unmeasured-body","sourceKind":"measured-bare-counterpart","sourceFaceIndices":[0]}]});
        let first=produce(&composition,&request,&program_policy,&membership,&BTreeSet::new(),&geometry,&[[0,1,2]],&texture,
            0.01,&mut Budget::new(1<<28,1<<27),&AtomicBool::new(false)).unwrap();
        let envelope=&first["retainedFieldCandidate"];
        assert_eq!(envelope["published"],false);
        let payload=&envelope["payload"];
        assert_eq!(payload["schema"],"asterion.character-retained-body-diffuse-field/1");
        assert_eq!(payload["bindings"].as_array().unwrap().len(),1);
        assert_eq!(payload["texture"]["charts"][0]["controls"],source["texture"]["charts"][0]["controls"]);
        let (_,mut second,mut read_grant,_)=fixture_at(false,false,false,1);
        read_grant["retainedFieldDigest"]=payload["retainedFieldDigest"].clone();
        read_grant["bodyGeometryDigest"]=payload["bodyGeometryDigest"].clone();
        second["bodyAppearanceBinding"]["retainedField"]=payload.clone();
        let second_result=run(&composition["nativeBody"],&second,&read_grant,&membership).unwrap();
        assert_eq!(second_result["supportedBodyFaces"],1);
        assert_eq!(first["components"][0]["charts"][0]["controls"],second_result["components"][0]["charts"][0]["controls"]);
        read_grant["capturePins"]=program_policy["capturePins"].clone();
        second["bodyAppearanceBinding"]["captures"]=request["bodyAppearanceBinding"]["captures"].clone();
        assert!(run(&composition["nativeBody"],&second,&read_grant,&membership).unwrap_err().to_string().contains("must be independent"));
    }
    #[test]
    fn bare_material_disagreement_cannot_generate_a_retained_candidate_payload(){
        let (body,mut request,mut policy,membership)=fixture(true,false,false);
        let source=request["bodyAppearanceBinding"]["retainedField"].take();
        let points=source["geometry"]["vertices"].as_array().unwrap().iter().map(|v|tuple::<3>(v).unwrap()).collect::<Vec<_>>();
        let mut texture=source["texture"].clone();texture["calibrationSha256"]=policy["calibrationSha256"].clone();
        policy["produceFieldEvidenceRoot"]=policy["retainedFieldRoot"].clone();request["inferTexture"]=json!(true);
        let composition=json!({"nativeBody":body,"partSourceEvidence":[
            {"component":"actual-matched-body","sourceKind":"visible-shared-body","sourceFaceIndices":[0]},
            {"component":"other-unmeasured-body","sourceKind":"measured-bare-counterpart","sourceFaceIndices":[0]}]});
        let outcome=produce(&composition,&request,&policy,&membership,&BTreeSet::new(),&points,&[[0,1,2]],&texture,0.01,
            &mut Budget::new(1<<28,1<<27),&AtomicBool::new(false)).unwrap();
        assert!(outcome["retainedFieldCandidate"].is_null());
        assert_eq!(outcome["supportedBodyFaces"],0);
    }
    fn directly_observed_fixture(disagreement:bool)->(Value,Value,Value,Value){
        let (mut body,mut request,read,membership)=fixture_at(false,false,false,0);
        body["characterForm"]=membership["characterForm"].clone();
        body["registeredPoseSha256"]=membership["registeredPoseSha256"].clone();
        body["bareConfigurationSha256"]=membership["bareConfigurationSha256"].clone();
        let mut policy=read;
        policy["schema"]=json!("asterion.character-direct-measured-bare-body-appearance-policy/1");
        policy["fitFieldEvidenceRoot"]=json!("retained-body-appearance");
        policy["maximumAggregatePixels"]=json!(30_000);
        policy["maximumAggregateEncodedBytes"]=json!(3_145_728);
        policy["maximumSharedEdgeChannelDifference"]=json!(0.01);
        policy["texture"]=json!({"degree":2,"maximumControlPoints":6,"maximumSamples":30_000,
            "minimumFitViews":2,"minimumHeldoutViews":1,"minimumPixelsPerFacePerView":12,
            "minimumRelativePivot":1e-8,"maximumFitChannelError":0.008,"maximumHeldoutChannelError":0.008});
        let mut captures=Vec::new();let mut pins=serde_json::Map::new();
        for index in 0..3{
            let (_,mut input,source,_)=fixture_at(disagreement&&index==2,false,false,index);
            let mut capture=input["bodyAppearanceBinding"]["captures"][0].take();
            let root=capture["evidenceRoot"].as_str().unwrap().to_string();
            let mut pin=source["capturePins"][root.as_str()].clone();
            let partition=if index==2{"heldout"}else{"fit"};
            capture["partition"]=json!(partition);pin["partition"]=json!(partition);
            pins.insert(root,pin);captures.push(capture);
        }
        policy["capturePins"]=Value::Object(pins);
        request["fitIndependentBodyAppearance"]=json!(true);
        request["independentBodyTexturePreviewSubdivisions"]=Value::Null;
        request["bodyAppearanceBinding"]=json!({"retainedField":null,"captures":captures});
        (body,request,json!({"maximumSourceVertices":32,"maximumSourceFaces":32,"retainedAppearance":policy}),membership)
    }
    fn complementary_original(index:u16,disagree:bool)->(String,Value,Value){
        let (_,mut input,source,_)=fixture_at(disagree,false,false,index);
        let mut capture=input["bodyAppearanceBinding"]["captures"][0].take();
        let root=capture["evidenceRoot"].as_str().unwrap().to_string();
        let mut pin=source["capturePins"][root.as_str()].clone();
        let [w,h]=[88u32,48u32];
        let f=38.;let shift=3.+f64::from(index);
        let codes=(0..h).flat_map(|y|(0..w).map(move|x|{
            let x=(f64::from(x)+0.5-shift)/f;
            let y=(f64::from(y)+0.5-shift)/f;
            if x>=0.&&y>=0.&&x+y<=1.&&coverage_cell([1.-x-y,y,x],0.001,3)
                .is_some_and(|cell|(cell%2) as u16==index%2){10000+index}else{0}
        }));
        let depth=png(codes,w,h,image::ExtendedColorType::L16);
        let sha=format!("{:x}",Sha256::digest(&depth));
        capture["nativeDepth"]["encodedBytes"]=json!(depth.len());
        capture["nativeDepth"]["sha256"]=json!(sha);
        capture["nativeDepthInput"]["nativeBytes"]=json!(depth);
        pin["depth"]["encodedBytes"]=capture["nativeDepth"]["encodedBytes"].clone();
        pin["depth"]["sha256"]=capture["nativeDepth"]["sha256"].clone();
        (root,capture,pin)
    }
    #[test]
    fn complementary_originals_cover_each_cell_without_claiming_any_whole_face_view(){
        let (body,mut request,mut policy,membership)=fixture(false,false,false);
        policy["maximumAggregatePixels"]=json!(20_000);
        policy["maximumAggregateEncodedBytes"]=json!(3_145_728);
        policy["maximumComparedSamples"]=json!(20_000);
        let mut captures=Vec::new();let mut pins=serde_json::Map::new();
        for index in 0u16..2{
            let (root,capture,pin)=complementary_original(index,false);
            pins.insert(root,pin);captures.push(capture);
        }
        request["bodyAppearanceBinding"]["captures"]=Value::Array(captures);
        policy["capturePins"]=Value::Object(pins);
        let whole=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(whole["supportedBodyFaces"],0);
        policy["independentCoverageMode"]=json!("each-cell-across-views");
        let complementary=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(complementary["supportedBodyFaces"],1);
        let chart=&complementary["components"][0]["charts"][0];
        assert_eq!(chart["independentNewHeldoutViews"],0);
        assert_eq!(chart["independentCoverage"]["qualifiedIndependentChecks"],1);
        policy["minimumIndependentChecks"]=json!(2);
        let insufficient=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(insufficient["supportedBodyFaces"],0);
        let mut policy_duplicate=policy.clone();
        policy_duplicate["minimumIndependentChecks"]=json!(1);
        let duplicate=request["bodyAppearanceBinding"]["captures"][0].clone();
        request["bodyAppearanceBinding"]["captures"][1]=duplicate;
        assert!(run(&body,&request,&policy_duplicate,&membership).is_err());
    }
    #[test]
    fn directly_fitted_complementary_coverage_keeps_fit_and_heldout_color_separate(){
        for disagree in [false,true]{
            let (body,mut request,mut scope,membership)=directly_observed_fixture(false);
            let policy=&mut scope["retainedAppearance"];
            policy["maximumAggregatePixels"]=json!(40_000);
            policy["maximumAggregateEncodedBytes"]=json!(8_388_608);
            policy["texture"]["maximumSamples"]=json!(60_000);
            let mut captures=Vec::new();let mut pins=serde_json::Map::new();
            for index in 0u16..6{
                let (root,mut capture,mut pin)=complementary_original(index,disagree&&index==5);
                let partition=if index<4{"fit"}else{"heldout"};
                capture["partition"]=json!(partition);pin["partition"]=json!(partition);
                pins.insert(root,pin);captures.push(capture);
            }
            policy["capturePins"]=Value::Object(pins);
            request["bodyAppearanceBinding"]["captures"]=Value::Array(captures);
            let compute=|scope:&Value|fit_direct(&body,&request,scope,&membership,&BTreeSet::new(),0.01,
                &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false)).unwrap();
            let whole=compute(&scope);
            assert!(whole["retainedFieldCandidate"].is_null());
            scope["retainedAppearance"]["texture"]["complementaryIndependentCoverage"]=
                json!({"coverageSubdivisions":3,"minimumSamplesPerCell":2});
            let complementary=compute(&scope);
            if disagree{assert!(complementary["retainedFieldCandidate"].is_null());continue;}
            let chart=&complementary["retainedFieldCandidate"]["payload"]["texture"]["charts"][0];
            assert_eq!(chart["independentCoverage"]["minimumIndependentFitChecks"],2);
            assert_eq!(chart["independentCoverage"]["minimumIndependentHeldoutChecks"],1);
            assert!(chart["views"].as_array().unwrap().iter().all(|row|row["supportsWholeChart"]==false));
        }
    }
    #[test]
    fn creator_metric_material_reuses_exact_geometry_and_never_its_original_source(){
        let (body,request,mut policy,membership)=directly_observed_fixture(false);
        let original=&body["components"][0];
        let capture=|kind:&str|json!({"sourceGroup":format!("metric-{kind}"),"sha256":format!("original-{kind}"),
            "capture":{"sourceWork":format!("work-{kind}"),"captureLineage":[format!("lineage-{kind}")] }});
        let mut candidate=json!({"state":"retained-supported-metric-surface","canonicalMutation":false,
            "scope":{"canonicalForm":membership["characterForm"],"frame":request["frame"],
                "registeredPose":membership["registeredPoseSha256"],"registeredConfigurationSha256":membership["bareConfigurationSha256"],
                "component":request["component"]},
            "source":{"candidateDigest":"a".repeat(64)},
            "representation":{"frame":request["frame"],"units":"m","topology":{"boundaryLoops":0},
                "vertices":original["vertices"],"triangles":original["triangles"]},
            "constructiveEvidence":[capture("fit")],"validationEvidence":[capture("holdout")]});
        let metric_body=json!({"frame":request["frame"],"units":"m","components":[{"id":request["component"],
            "vertices":original["vertices"],"triangles":original["triangles"]}]});
        candidate["rigBindingGeometryDigest"]=json!(digest_fixture("K01-measured-body-bind-geometry/v1",&metric_body));
        policy["minimumDepth"]=json!(0.01);
        let run=|candidate:&Value|fit_creator_metric_appearance(candidate,&request,&policy,
            &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false));
        let result=run(&candidate).unwrap();
        assert_eq!(result["bindingGeometryDigest"],candidate["rigBindingGeometryDigest"]);
        assert_eq!(result["canonicalMutation"],false);
        assert!(result["material"]["retainedFieldCandidate"].is_object());
        let mut forged=candidate.clone();forged["rigBindingGeometryDigest"]=json!("b".repeat(64));
        assert!(run(&forged).is_err());
        candidate["constructiveEvidence"][0]["sha256"]=request["bodyAppearanceBinding"]["captures"][0]["nativeColor"]["sha256"].clone();
        assert!(run(&candidate).is_err());
    }
    #[test]
    fn direct_bare_body_pigment_uses_actual_rgbd_and_independent_heldout_not_an_equipped_chart(){
        let (body,request,scope,membership)=directly_observed_fixture(false);
        let source=fit_direct(&body,&request,&scope,&membership,&BTreeSet::new(),0.01,
            &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false)).unwrap();
        assert_eq!(source["state"],"directly-acquired-independent-bare-body-diffuse");
        assert_eq!(source["actualPriorEquippedShellChartUsed"],false);
        assert!(source["supportedBodyFaces"].as_u64().unwrap()>=1);
        let candidate=&source["retainedFieldCandidate"]["payload"];
        assert_eq!(candidate["texture"]["charts"][0]["state"],"independently-supported-nonuniform-diffuse-chart");
        assert_eq!(candidate["texture"]["charts"][0]["fitIndependentViews"],2);
        assert_eq!(candidate["texture"]["charts"][0]["heldoutIndependentViews"],1);
        let (_,mut fresh_input,mut fresh_policy,_)=fixture_at(false,false,false,3);
        fresh_input["independentBodyTexturePreviewSubdivisions"]=Value::Null;
        fresh_input["bodyAppearanceBinding"]["retainedField"]=candidate.clone();
        fresh_policy["bodyGeometryDigest"]=candidate["bodyGeometryDigest"].clone();
        fresh_policy["retainedFieldDigest"]=candidate["retainedFieldDigest"].clone();
        let reopened=run(&body,&fresh_input,&fresh_policy,&membership).unwrap();
        assert_eq!(reopened["state"],"independently-verified-retained-body-diffuse-surface");
    }
    #[test]
    fn editable_rest_material_fits_actual_separate_originals_without_a_rig()->Result<()>{
        let (body,mut request,scope,mut grant)=directly_observed_fixture(false);
        let mut policy=scope["retainedAppearance"].clone();
        policy["minimumAxialDepthMetres"]=json!(0.01);
        grant["evidenceRoot"]=json!("retained-original-body");
        grant["geometry"]=json!({"maximumSourceVertices":32,"maximumSourceFaces":32});
        grant["editableBody"]=json!({"restAppearance":policy});
        let originals=request["bodyAppearanceBinding"].take();
        let geometry_source="a".repeat(64);let inference_source="b".repeat(64);
        request["retainedBodyAttachment"]=json!({"candidate":{"originalCapturePins":["measured-geometry-original"]},
            "editableRestAppearance":originals});
        let body=json!({"nativeBody":body,"retainedMeasuredBodySource":{"candidateDigest":geometry_source},
            "inferredPatchSource":{"sourceChartDigest":inference_source},"sourceMaps":[]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let actual=fit_editable_rest(&body,&request,&grant,&mut b,&c)?;
        let field=&actual["retainedFieldCandidate"]["payload"];
        assert_eq!(field["captureProvenance"]["attachedSourceCorrespondenceDigest"],
            super::super::independent_body::editable_attachment_digest(&body,&mut b,&c)?);
        assert!(actual["supportedBodyFaces"].as_u64().unwrap_or(0)>0);
        assert!(request["retainedBodyAttachment"]["rigPoseReadback"].is_null());
        let overlap=request["retainedBodyAttachment"]["editableRestAppearance"]["captures"][0]["nativeDepth"]["sha256"].clone();
        request["retainedBodyAttachment"]["candidate"]["originalCapturePins"]=json!([overlap]);
        assert!(fit_editable_rest(&body,&request,&grant,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn contradictory_heldout_bare_original_never_publishes_any_claimed_direct_appearance(){
        let (body,request,scope,membership)=directly_observed_fixture(true);
        let result=fit_direct(&body,&request,&scope,&membership,&BTreeSet::new(),0.01,
            &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"unresolved-no-direct-bare-body-appearance-repeated-on-independent-originals");
        assert!(result["retainedFieldCandidate"].is_null());
        assert_eq!(result["canonicalMutation"],false);
    }
    fn run(body:&Value,request:&Value,policy:&Value,membership:&Value)->Result<Value>{
        transfer(body,request,policy,membership,&BTreeSet::new(),0.01,&mut Budget::new(1<<28,1<<27),&AtomicBool::new(false))
    }
    #[test]
    fn actual_shared_chart_edge_includes_directed_reparameterization_error(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let faces=[[0,1,2],[1,0,3]];
        let mut field=json!({"degree":1,"charts":[
            {"controls":[[0.5,0.5,0.5],[0.2,0.2,0.2],[0.3,0.3,0.3]],"maximumSubtriangleCoefficientError":0.001},
            {"controls":[[0.7,0.7,0.7],[0.3,0.3,0.3],[0.2,0.2,0.2]],"maximumSubtriangleCoefficientError":0.001}]});
        let policy=json!({"maximumSharedEdgeChannelDifference":0.003});
        let checked=check_chart_edges(&field,&faces,&policy,&mut b,&c).unwrap();
        assert_eq!(checked["edges"][0]["state"],"bounded-continuous-chart-edge");
        assert!(checked["edges"][0]["maximumLinearChannelDifferenceUpperBound"].as_f64().unwrap()>=0.002);
        field["charts"][1]["controls"][1]=json!([0.303,0.3,0.3]);
        let unresolved=check_chart_edges(&field,&faces,&policy,&mut b,&c).unwrap();
        assert_eq!(unresolved["edges"][0]["state"],"unresolved-edge-continuity-keep-distinct-charts");
        assert_eq!(unresolved["synthesizedSeamColors"],false);
    }

    #[test]
    fn exact_child_chart_restriction_matches_independent_quadratic_evaluation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=[[0.,0.,1.],[3.,0.,1.],[0.,3.,1.]];
        let child=[[0.,0.,1.],[2.,0.,1.],[0.,1.,1.]];
        let weights=subset_weights(child,source,&mut b,&c).unwrap().unwrap();
        assert!(weights[1][0][0]<weights[1][0][1]); // actual 1/3, not assumed dyadic
        let mut reversed=child;reversed.swap(0,1);
        assert!(subset_weights(reversed,source,&mut b,&c).unwrap().is_none());
        let mut outside=child;outside[1][0]=4.;
        assert!(subset_weights(outside,source,&mut b,&c).unwrap().is_none());
        let palette=[[0.06,0.12,0.21],[0.22,0.17,0.13],[0.5,0.39,0.29],
            [0.8,0.42,0.46],[0.18,0.22,0.91],[0.02,0.68,0.62]];
        let (restricted,error)=restrict_controls(&palette,2,weights,&mut b,&c).unwrap();
        assert!(error<1e-12);
        let polynomial=|controls:&[Point], [a,z,u]:Point|{
            let coefficients=[u*u,2.*u*z,z*z,2.*a*u,2.*a*z,a*a];
            std::array::from_fn::<_,3,_>(|k|coefficients.iter().zip(controls).map(|(choose,p)|choose*p[k]).sum::<f64>())
        };
        let observed=polynomial(&restricted,[0.25,0.375,0.375]);
        let original=polynomial(&palette,[0.625,0.25,0.125]);
        for (x,z) in observed.into_iter().zip(original){assert!((x-z).abs()<=error+1e-14);}
    }

    #[test]
    fn signed_child_chart_needs_new_original_views_and_explicit_subtriangle_authority(){
        let (mut body,mut request,mut policy,membership)=fixture(false,false,false);
        body["components"][0]["vertices"][2]=json!([0.75,0.,1.]);
        let shape=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        policy["bodyGeometryDigest"]=json!(shape);
        let c=AtomicBool::new(false);
        let repin=|request:&mut Value,policy:&mut Value|{
            let field=&mut request["bodyAppearanceBinding"]["retainedField"];
            let pin=field_digest(field,&mut Budget::new(1<<25,1<<25),&c).unwrap();
            field["retainedFieldDigest"]=json!(pin);
            policy["retainedFieldDigest"]=json!(pin);
        };
        request["bodyAppearanceBinding"]["retainedField"]["bodyGeometryDigest"]=json!(shape);
        repin(&mut request,&mut policy);
        let denied=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(denied["state"],"unresolved-no-applicable-retained-measured-body-field");
        request["bodyAppearanceBinding"]["retainedField"]["bindings"][0]["sourceDomain"]=json!("exact-oriented-measured-subtriangle");
        repin(&mut request,&mut policy);
        let qualified=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(qualified["supportedBodyFaces"],1);
        let chart=&qualified["components"][0]["charts"][0];
        assert!(!chart["sourceBarycentricEnclosures"].is_null());
        assert_eq!(chart["independentNewHeldoutViews"],1);
        assert_eq!(qualified["refitPerformed"],false);
    }

    #[test]
    fn material_coordinates_enclose_the_unrounded_complement_of_two_independent_components(){
        let original=[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]];
        let target=[[0.1,0.2,1.0001],[0.59,0.2,1.0001],[0.1,0.69,1.0001]];
        let policy=json!({"orientedMaterialCorrespondenceEvidence":["distinct-enrolled-metric-map"],
            "maximumOrientedMaterialCorrespondenceMetres":0.001});
        let mut row=json!({"correspondenceEvidenceRoot":"distinct-enrolled-metric-map",
            "sourceBarycentricUVAtTargetCorners":[[0.1,0.2],[0.59,0.2],[0.1,0.69]]});
        let mut b=Budget::new(1<<24,1<<24);let c=AtomicBool::new(false);
        let Some(ChartDomain::Bounded{weights,maximum_distance})=bounded_correspondence(&row,&policy,target,original,&mut b,&c).unwrap()else{panic!("actual oriented relative metric map");};
        assert!(weights[0][0][0]<=0.7&&weights[0][0][1]>=0.7);
        assert!(maximum_distance>=0.0000999&&maximum_distance<0.000101);
        row["sourceBarycentricUVAtTargetCorners"][1]=json!([0.91,0.2]);
        assert!(bounded_correspondence(&row,&policy,target,original,&mut b,&c).is_err());
    }
    #[test]
    fn bounded_noncoincident_material_map_needs_authorized_orientation_and_new_rgbd(){
        let (mut body,mut request,mut policy,membership)=fixture(false,false,false);
        for vertex in body["components"][0]["vertices"].as_array_mut().unwrap(){
            vertex[2]=json!(1.00025);
        }
        let shape=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        policy["bodyGeometryDigest"]=json!(shape);
        policy["orientedMaterialCorrespondenceEvidence"]=json!(["separate-directed-rest-attachment"]);
        policy["maximumOrientedMaterialCorrespondenceMetres"]=json!(0.0004);
        let c=AtomicBool::new(false);
        let rebind=|request:&mut Value,policy:&mut Value,mapping:Value|{
            let field=&mut request["bodyAppearanceBinding"]["retainedField"];
            field["bodyGeometryDigest"]=json!(shape);
            field["bindings"][0]["sourceDomain"]=json!("bounded-oriented-measured-correspondence");
            field["bindings"][0]["correspondenceEvidenceRoot"]=json!("separate-directed-rest-attachment");
            field["bindings"][0]["sourceBarycentricAtTargetCorners"]=mapping;
            let pin=field_digest(field,&mut Budget::new(1<<25,1<<25),&c).unwrap();
            field["retainedFieldDigest"]=json!(pin);
            policy["retainedFieldDigest"]=json!(pin);
        };
        let correct=json!([[0.,1.,0.],[0.,0.,1.],[1.,0.,0.]]);
        rebind(&mut request,&mut policy,correct.clone());
        let qualified=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(qualified["supportedBodyFaces"],1);
        let chart=&qualified["components"][0]["charts"][0];
        let bound=chart["maximumMaterialCorrespondenceMetres"].as_f64().unwrap();
        assert!((0.00024..0.00026).contains(&bound));
        assert_eq!(chart["refitPerformed"],false);
        policy["maximumOrientedMaterialCorrespondenceMetres"]=json!(0.0001);
        assert!(run(&body,&request,&policy,&membership).unwrap()["components"].as_array().unwrap().is_empty());
        policy["maximumOrientedMaterialCorrespondenceMetres"]=json!(0.0004);
        rebind(&mut request,&mut policy,json!([[0.,0.,1.],[0.,1.,0.],[1.,0.,0.]]));
        assert_eq!(run(&body,&request,&policy,&membership).unwrap()["state"],
            "unresolved-no-applicable-retained-measured-body-field");
        rebind(&mut request,&mut policy,correct);
        policy["orientedMaterialCorrespondenceEvidence"]=json!(["unrelated-rest-source"]);
        assert!(run(&body,&request,&policy,&membership).is_err());
    }
    #[test]
    fn exact_cyclic_body_reuse_permutes_coefficients_without_refitting_and_reopens_a_native_preview(){
        let (body,request,policy,membership)=fixture(false,false,false);
        let outcome=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(outcome["state"],"independently-verified-retained-body-diffuse-surface");
        assert_eq!(outcome["supportedBodyFaces"],1);
        let chart=&outcome["components"][0]["charts"][0];
        assert_eq!(chart["controls"],json!([[0.4,0.3,0.4],[0.2,0.4,0.4],[0.2,0.3,0.4]]));
        assert_eq!(chart["targetCornerToOriginalCorner"],json!([1,2,0]));
        assert_eq!(chart["independentNewHeldoutViews"],1);
        assert!(outcome["components"][1]["charts"][0]["controls"].is_null());
        assert_eq!(outcome["preview"][0]["state"],"available-derived-unlit-texture-view");
        assert!(outcome["preview"][1]["nativeMesh"].is_null());
        assert_eq!(outcome["refitPerformed"],false);
        assert_eq!(outcome["canonicalMutation"],false);
    }
    #[test]
    fn disagreement_occlusion_or_reversed_surface_never_installs_a_color_field(){
        for (disagree,reversed,foreground) in [(true,false,false),(false,true,false),(false,false,true)]{
            let (body,request,policy,membership)=fixture(disagree,reversed,foreground);
            let result=run(&body,&request,&policy,&membership).unwrap();
            assert!(result["components"].as_array().unwrap().iter().all(|p|p["charts"][0]["controls"].is_null()));
            assert_eq!(body["components"][0]["triangles"],json!([[0,1,2]]));
        }
    }
    #[test]
    fn previous_fit_capture_cannot_be_authorized_as_a_fresh_heldout_body_view(){
        let (body,mut request,policy,membership)=fixture(false,false,false);
        request["bodyAppearanceBinding"]["captures"][0]["captureLineage"]=json!(["prior-fit-lineage"]);
        assert!(run(&body,&request,&policy,&membership).unwrap_err().to_string().contains("must be independent"));
    }
    fn attached_material_fixture(disagree:bool,direct:bool)->(Value,Value,Value,String){
        let (body,mut request,rest_policy,membership)=if direct{
            let (body,request,scope,membership)=directly_observed_fixture(false);
            (body,request,scope["retainedAppearance"].clone(),membership)
        }else{fixture(false,false,false)};
        let source="6".repeat(64);
        let mut rest_policy=rest_policy;
        if !direct{
            let field=&mut request["bodyAppearanceBinding"]["retainedField"];
            field["captureProvenance"]=json!({"attachedSourceCorrespondenceDigest":source});
            let digest=field_digest(field,&mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap();
            field["retainedFieldDigest"]=json!(digest);
            rest_policy["retainedFieldDigest"]=json!(digest);
        }
        let (_,mut pose_request,mut pose_policy,_)=fixture_at(disagree,false,false,4);
        let pose="9".repeat(64);
        pose_policy["registeredStateSha256"]=json!(pose);
        let original=&mut pose_request["bodyAppearanceBinding"]["captures"][0];
        original["registeredStateSha256"]=json!(pose);
        original["camera"][0][3]=json!(-38.*0.25);
        let mut posed=body.clone();
        posed["space"]=json!("world");posed["deformation"]=json!("final");
        for part in posed["components"].as_array_mut().unwrap(){
            for vertex in part["vertices"].as_array_mut().unwrap(){
                vertex[0]=json!(vertex[0].as_f64().unwrap()+0.25);
            }
        }
        let geometry=super::super::body_rig::body_geometry_digest(&body,&mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap();
        rest_policy["bodyGeometryDigest"]=json!(geometry);
        let assembled=json!({"nativeBody":body,"sourceMaps":[
            {"component":"actual-matched-body","faceSources":[{"sourceKind":"retained-measured-body","sourceFace":0}]},
            {"component":"other-unmeasured-body","faceSources":[{"sourceKind":"inferred-hidden-patch","sourceFace":0}]}],
            "combinedRigPoseVerification":{"state":"retained-combined-rig-replayed-and-independently-measured",
                "originalRestGeometryDigest":geometry,"originalAttachmentCorrespondenceDigest":source,
                "registeredPoseSha256":pose,"nativePosedBody":posed}});
        let mut rig=body.clone();
        rig["space"]=json!("rig-bind-world");rig["matrixConvention"]=json!("row-major");
        rig["characterForm"]=membership["characterForm"].clone();rig["restPoseSha256"]=membership["registeredPoseSha256"].clone();
        rig["joints"]=json!([{"id":"root","translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}]);
        rig["inverse_bind_matrices"]=json!([[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]]);
        for part in rig["components"].as_array_mut().unwrap(){
            let n=part["vertices"].as_array().unwrap().len();
            part["joint_indices"]=json!(vec![vec![0];n]);part["weights"]=json!(vec![vec![1.];n]);
        }
        let rest=request["bodyAppearanceBinding"].take();
        let heldout=pose_request["bodyAppearanceBinding"]["captures"].take();
        request["retainedBodyAttachment"]=json!({"candidate":{"originalCapturePins":["original-measured-body-capture"]},
            "rigPoseReadback":{"fit":{"nativeRiggedBody":rig}},
            "materialReplay":{"rest":rest,"heldoutPose":{"retainedField":null,"captures":heldout}}});
        let grant=json!({"characterForm":membership["characterForm"],"component":"assembled-body",
            "registeredPoseSha256":membership["registeredPoseSha256"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
            "evidenceRoot":"original-retained-composite-body","geometry":{"maximumSourceVertices":32,"maximumSourceFaces":32},
            "materialReplay":{"schema":"asterion.character-attached-body-material-replay-policy/1","minimumAxialDepthMetres":0.01,
                "rest":rest_policy,"heldoutPose":pose_policy}});
        (assembled,request,grant,source)
    }

    #[test]
    fn retained_diffuse_reopens_on_actual_distinct_posed_geometry_without_promoting_unknown_faces(){
        let (assembled,request,grant,source)=attached_material_fixture(false,false);
        let run=|a:&Value,r:&Value,g:&Value|verify_attached(a,r,g,&source,&mut Budget::new(1<<29,1<<29),&AtomicBool::new(false));
        let result=run(&assembled,&request,&grant).unwrap();
        assert_eq!(result["supportedRestFaces"],1);
        assert_eq!(result["independentlyReobservedPosedFaces"],1);
        assert_eq!(result["combinedMaterialAndRigVerified"],false);
        let binding=&result["nativePosedMaterial"];
        assert_eq!(binding["restQualifiedFaceDomains"][0]["faces"],json!([0]));
        assert!(binding["posedMaterialComponents"][0]["charts"][0]["controls"].is_array());
        assert!(binding["posedMaterialComponents"][1]["charts"][0]["controls"].is_null());
        assert_eq!(binding["inferredGeometryPromotedToCanon"],false);
        let mut alias=request.clone();
        alias["retainedBodyAttachment"]["materialReplay"]["heldoutPose"]["captures"][0]["captureLineage"]=json!(["new-body-capture-lineage-0"]);
        assert!(run(&assembled,&alias,&grant).is_err());
        let mut wrong_pose=assembled.clone();
        wrong_pose["combinedRigPoseVerification"]["registeredPoseSha256"]=json!("7".repeat(64));
        assert!(run(&wrong_pose,&request,&grant).is_err());
        let mut wrong_face=assembled.clone();
        wrong_face["combinedRigPoseVerification"]["nativePosedBody"]["components"][0]["triangles"][0]=json!([0,2,1]);
        assert!(run(&wrong_face,&request,&grant).is_err());
    }

    #[test]
    fn actual_posed_rgbd_contradiction_cannot_be_refitted_away(){
        let (a,r,g,s)=attached_material_fixture(true,false);
        let result=verify_attached(&a,&r,&g,&s,&mut Budget::new(1<<29,1<<29),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["supportedRestFaces"],1);
        assert_eq!(result["independentlyReobservedPosedFaces"],0);
        assert_eq!(result["nativePosedMaterial"]["posedMaterialComponents"][0]["charts"][0]["state"],"unresolved-posed-material-disagreement");
        assert_eq!(result["materialOrGeometryRefittedForHeldoutPose"],false);
    }

    #[test]
    fn new_composed_rest_fit_has_reusable_bound_authority_and_independent_posed_replay(){
        let (a,r,g,s)=attached_material_fixture(false,true);
        let result=verify_attached(&a,&r,&g,&s,&mut Budget::new(1<<29,1<<29),&AtomicBool::new(false)).unwrap();
        assert!(result["independentlyReobservedPosedFaces"].as_u64().unwrap()>=1);
        let field=&result["nativeRestMaterial"]["retainedFieldCandidate"]["payload"];
        assert_eq!(field["captureProvenance"]["attachedSourceCorrespondenceDigest"],s);
        assert_eq!(field["retainedFieldDigest"],field_digest(field,&mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap());
        assert_eq!(result["heldoutUsedForFitting"],false);
    }

}
