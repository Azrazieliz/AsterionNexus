//! Compile enrolled fabric and ribbon-hair material from the original native
//! UV/rest mesh into the XPBD path used by E04. Contact and rendering retain
//! the same final-world vertex expressions; no cloth proxy is constructed.
use super::{bytes,copy,expression,held,real,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[path="owned_mechanics_deformable_body_rediscovery.rs"]pub(super) mod rediscovery;
#[path="owned_mechanics_deformable_terminal_friction.rs"]pub(super) mod terminal_friction;

type Vector=[f64;3];
type Terms=[Value;3];
type Key<'a>=(&'a str,usize);
struct Geometry<'a>{vertices:BTreeMap<Key<'a>,&'a Value>,faces:BTreeMap<Key<'a>,[usize;3]>}

fn rows<'a>(value:&'a Value,name:&'static str)->Result<&'a [Value]>{value.as_array().map(Vec::as_slice).ok_or_else(||name.into())}
fn identity<'a>(value:&'a Value,key:&str)->Result<&'a str>{value[key].as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_BINDING: actual deformable surface source identity".into())}
fn triple(value:&Value)->Result<&[Value]>{Ok(rows(value,"E_TYPE: actual three-component source row")?.get(..3)
    .filter(|_|value.as_array().is_some_and(|v|v.len()==3)).ok_or("E_SHAPE: actual three-component source row")?)}
fn finite<const N:usize>(value:&Value)->Result<[f64;N]>{
    let source=rows(value,"E_TYPE: actual deformable surface numeric row")?;
    if source.len()!=N{return Err("E_SHAPE: actual deformable surface numeric row".into());}
    let mut result=[0.;N];for (out,value) in result.iter_mut().zip(source){*out=real(value)?;}Ok(result)
}
impl<'a> Geometry<'a>{
    fn read(value:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if value["schema"]!="asterion.mechanical-collision-geometry/1"||value["frame"]!="world"||value["positionUnit"]!="m"{
            return Err("E_BINDING: original world metre surface required for material construction".into());
        }
        let raw=rows(&value["vertices"],"E_TYPE: actual material geometry vertices")?;
        let faces=rows(&value["triangles"],"E_TYPE: actual material geometry faces")?;
        b.reserve(bytes(raw.len().checked_add(faces.len()).ok_or("E_LIMIT: mechanical surface enrollment")?,192)?)?;
        let mut result=Self{vertices:BTreeMap::new(),faces:BTreeMap::new()};
        for row in raw{
            b.charge(96,c)?;
            let source=&row["source"];let key=(identity(source,"component")?,size(&source["vertex"])?);
            if result.vertices.insert(key,&row["position"]).is_some(){return Err("E_BINDING: unique original surface vertex identity".into());}
            triple(&row["position"])?;
        }
        for row in faces{
            b.charge(96,c)?;
            let source=&row["source"];let id=identity(source,"component")?;let key=(id,size(&source["triangle"])?);
            let mut corners=[0;3];for (out,v) in corners.iter_mut().zip(triple(&row["vertices"])?){
                let index=size(v)?;let point=raw.get(index).ok_or("E_BINDING: exact original collision triangle extent")?;
                if point["source"]["component"]!=id{return Err("E_BINDING: original triangle crosses component ownership".into());}
                *out=size(&point["source"]["vertex"])?;
            }
            if corners[0]==corners[1]||corners[0]==corners[2]||corners[1]==corners[2]||result.faces.insert(key,corners).is_some(){
                return Err("E_BINDING: nondegenerate unique original material face".into());
            }
        }
        Ok(result)
    }
    fn point(&self,id:&'a str,index:usize)->Result<&'a [Value]>{
        let &row=self.vertices.get(&(id,index)).ok_or("E_BINDING: absent original vertex for actual material equation")?;
        triple(row)
    }
}
fn sub(a:Vector,z:Vector)->Vector{std::array::from_fn(|i|a[i]-z[i])}
fn add(a:Vector,z:Vector)->Vector{std::array::from_fn(|i|a[i]+z[i])}
fn scale(a:Vector,s:f64)->Vector{a.map(|v|v*s)}
fn dot(a:Vector,z:Vector)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn cross(a:Vector,z:Vector)->Vector{std::array::from_fn(|i|{let j=(i+1)%3;let k=(i+2)%3;a[j]*z[k]-a[k]*z[j]})}
fn norm(a:Vector)->f64{libm::sqrt(dot(a,a))}
fn weight(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vector>{
    let w=finite(row)?;
    if w.iter().any(|v|*v<0.||*v>1.)||crate::native_geometry::exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{
        return Err("E_BINDING: exact authorized material attachment simplex".into());
    }
    Ok(w)
}

// Reserve charged copies and each owned syntax node before constructing
// expressions. The per-row arena is released only after retaining the
// complete constraint in the returned material roster.
struct Compile<'a>{b:&'a mut Budget,c:&'a AtomicBool}
impl Compile<'_>{
    fn term(&mut self,op:&str,args:Vec<Value>)->Result<Value>{self.b.charge(8,self.c)?;self.b.reserve(512)?;
        let mut node=serde_json::Map::new();node.insert("op".into(),Value::String(op.into()));
        node.insert("args".into(),Value::Array(args));Ok(Value::Object(node))}
    fn copy(&mut self,x:&Value)->Result<Value>{copy(x,self.b,self.c)}
    fn scalar(&mut self,v:f64)->Result<Value>{if !v.is_finite(){return Err("E_NUMERIC: finite measured rest metric".into());}
        self.b.reserve(128)?; Ok(json!({"op":"constant","value":v}))}
    fn diff(&mut self,a:&[Value],z:&[Value])->Result<Terms>{
        let mut v=Terms::default();for k in 0..3{let p=self.copy(&a[k])?;let q=self.copy(&z[k])?;v[k]=self.term("sub",vec![p,q])?;}Ok(v)
    }
    fn combine(&mut self,values:&[&[Value]],weights:&[f64])->Result<Terms>{
        let mut result=Terms::default();
        for axis in 0..3{
            let mut terms=Vec::new();terms.try_reserve_exact(weights.len())?;
            for (p,w) in values.iter().zip(weights){
                if *w==0.{continue;}
                let scale=self.scalar(*w)?;let x=self.copy(&p[axis])?;terms.push(self.term("mul",vec![scale,x])?);
            }
            result[axis]=if terms.is_empty(){self.scalar(0.)?}else{self.term("add",terms)?};
        }
        Ok(result)
    }
    fn dot(&mut self,a:&Terms,z:&Terms)->Result<Value>{
        let mut rows=Vec::new();rows.try_reserve_exact(3)?;
        for k in 0..3{let p=self.copy(&a[k])?;let q=self.copy(&z[k])?;rows.push(self.term("mul",vec![p,q])?);}
        self.term("add",rows)
    }
    fn cross(&mut self,a:&Terms,z:&Terms)->Result<Terms>{
        let mut result=Terms::default();
        for (i,row) in result.iter_mut().enumerate(){
            let j=(i+1)%3;let k=(i+2)%3;let p=self.copy(&a[j])?;let q=self.copy(&z[k])?;
            let first=self.term("mul",vec![p,q])?;let p=self.copy(&a[k])?;let q=self.copy(&z[j])?;
            let second=self.term("mul",vec![p,q])?;*row=self.term("sub",vec![first,second])?;
        }
        Ok(result)
    }
    fn normalize(&mut self,v:&Terms)->Result<Terms>{
        let square=self.dot(v,v)?;let norm=self.term("sqrt",vec![square])?;let mut output=Terms::default();
        for k in 0..3{let x=self.copy(&v[k])?;let d=self.copy(&norm)?;output[k]=self.term("div",vec![x,d])?;}
        Ok(output)
    }
    fn contact_anchor(&mut self,vertices:[&[Value];3],weights:Vector)->Result<Terms>{
        let mut result=Terms::default();
        for (axis,row) in result.iter_mut().enumerate(){
            let mut terms=Vec::new();terms.try_reserve_exact(3)?;
            for k in 0..3{
                // Retain every original weighted corner, including zero
                // weights, for the independent signed triangle rebinder.
                let w=self.scalar(weights[k])?;let q=self.copy(&vertices[k][axis])?;
                terms.push(self.term("mul",vec![w,q])?);
            }
            *row=self.term("add",terms)?;
        }
        Ok(result)
    }
    fn target(&mut self,expression:Value,target:f64)->Result<Value>{let target=self.scalar(target)?;self.term("sub",vec![expression,target])}
}

struct Material<'a>{component:&'a str,profile:usize,maximum:usize,tolerance:f64}
impl Material<'_>{
    fn push(&self,all:&mut Vec<Value>,local:String,unit:&str,compliance:f64,build:impl FnOnce(&mut Compile<'_>)->Result<Value>,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        if all.len()>=self.maximum{return Err("E_LIMIT: total actual material constraints exceed signed mechanics grant".into());}
        let row=b.with_live_scope(|b|{
            let expression=build(&mut Compile{b,c})?;
            b.reserve(1024)?;
            let mut row=json!({"id":format!("native-deformable:{}:{}",self.profile,local),"kind":"equal",
                "compliance":compliance,"unit":unit,"residualScale":1.,"continuousTolerance":self.tolerance,
                "nativeMaterialComponent":self.component});
            row.as_object_mut().ok_or("E_INVARIANT: actual material equation object")?.insert("expression".into(),expression);
            Ok(row)
        })?;
        let extent=held(&row,b,c)?;b.reserve(extent.checked_add(64).ok_or("E_LIMIT: actual retained material constraint")?)?;
        all.try_reserve(1)?;all.push(row);Ok(())
    }
}
fn nonnegative(profile:&Value,key:&str)->Result<f64>{let v=real(&profile[key])?;
    if v<0.{return Err("E_TYPE: nonnegative actual cloth compliance or tolerance".into());}Ok(v)}
fn rest_metric(p:[Vector;3],uv:[[f64;2];3])->Result<([f64;2],[f64;2],f64)>{
    let (a,z)=(sub(p[1],p[0]),sub(p[2],p[0]));
    let [u0,v0]=[uv[1][0]-uv[0][0],uv[1][1]-uv[0][1]];
    let [u1,v1]=[uv[2][0]-uv[0][0],uv[2][1]-uv[0][1]];
    let d=u0*v1-u1*v0;
    let bound=(u0*v1).abs()+(u1*v0).abs();
    if !d.is_finite()||d.abs()<=32.*f64::EPSILON*bound{return Err("E_GEOMETRY: nonsingular original fabric UV stencil".into());}
    let a_uv=[v1/d,-v0/d];let z_uv=[-u1/d,u0/d];
    let u=add(scale(a,a_uv[0]),scale(z,a_uv[1]));let v=add(scale(a,z_uv[0]),scale(z,z_uv[1]));
    let (lu,lv)=(norm(u),norm(v));
    if !(lu>0.&&lv>0.&&lu.is_finite()&&lv.is_finite())||norm(cross(a,z))<=0.{
        return Err("E_GEOMETRY: nondegenerate measured material rest metric".into());
    }
    Ok((a_uv.map(|x|x/lu),z_uv.map(|x|x/lv),dot(scale(u,1./lu),scale(v,1./lv))))
}
fn hinge(p:[Vector;4])->Result<(f64,f64)>{
    let e=sub(p[1],p[0]);let l=cross(e,sub(p[2],p[0]));let r=cross(sub(p[3],p[0]),e);
    let extent=norm(e);let y=dot(cross(l,r),scale(e,1./extent));let x=dot(l,r);let n=libm::hypot(x,y);
    if extent<=0.||!extent.is_finite()||!(n>0.&&n.is_finite()){return Err("E_GEOMETRY: nondegenerate measured oriented bending hinge".into());}
    Ok((x/n,y/n))
}

#[derive(Clone,Copy)]
struct SurfaceBounds{lo:Vector,hi:Vector}
impl SurfaceBounds{
    fn triangle(p:[Vector;3])->Self{Self{lo:std::array::from_fn(|i|p.iter().map(|q|q[i]).fold(f64::INFINITY,f64::min)),
        hi:std::array::from_fn(|i|p.iter().map(|q|q[i]).fold(f64::NEG_INFINITY,f64::max))}}
    fn overlaps(self,z:Self,reach:f64)->bool{(0..3).all(|i|
        super::interval::Range::exact(self.lo[i]).sub(super::interval::Range::exact(reach)).low<=z.hi[i]&&
        super::interval::Range::exact(self.hi[i]).add(super::interval::Range::exact(reach)).high>=z.lo[i])}
}
fn rest_contact_seat(point:Vector,body:[Vector;3],max_distance:f64,minimum_distance:f64,projection_tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,Vector)>>{
    b.charge(96,c)?;
    let u=sub(body[1],body[0]);let v=sub(body[2],body[0]);let rel=sub(point,body[0]);
    let normal=cross(u,v);let length=norm(normal);
    let extent=dot(normal,normal);
    if length<=0.||!length.is_finite()||extent<=0.||!extent.is_finite(){return Ok(None);}
    let distance=dot(rel,normal)/length;
    if !(minimum_distance<=distance&&distance<=max_distance){return Ok(None);}
    let uv=dot(u,v);let alpha=(dot(rel,u)*dot(v,v)-dot(rel,v)*uv)/extent;
    let beta=(dot(rel,v)*dot(u,u)-dot(rel,u)*uv)/extent;
    if !alpha.is_finite()||!beta.is_finite()||alpha<=0.||beta<=0.||alpha+beta>=1.{return Ok(None);}
    // The projected foot is only a calibrated candidate. Retain a true
    // dyadic interior material point with exact partition of unity, and
    // check its independent measured discrepancy from that projected foot.
    let scale_factor=(1u64<<40) as f64;
    let a=(alpha*scale_factor).round()/scale_factor;
    let z=(beta*scale_factor).round()/scale_factor;
    let row=[(scale_factor-(a*scale_factor+z*scale_factor))/scale_factor,a,z];
    if row.iter().any(|w|!(0.<*w&&*w<1.))||
        crate::native_geometry::exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{
        return Ok(None);
    }
    let metric_residual=norm(add(scale(u,a-alpha),scale(v,z-beta)));
    let reopened=add(add(scale(body[0],row[0]),scale(body[1],row[1])),scale(body[2],row[2]));
    let foot=sub(point,scale(normal,distance/length));
    if metric_residual>projection_tolerance||!(norm(sub(reopened,foot))<=projection_tolerance){return Ok(None);}
    Ok(Some((distance,row)))
}
#[allow(clippy::too_many_arguments)]
fn compile_contact(active:&Value,id:&str,cloth_face:usize,cloth:[&[Value];3],body:&str,body_face:usize,terms:[&[Value];3],
    corner:usize,weights:Vector,offset:f64,residual:f64,key:&str,nomination:Value,friction_policy:Option<&Value>,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        b.reserve(8192)?;
        let mut build=Compile{b,c};
        let mut first_weights=[0.;3];first_weights[corner]=1.;
        let x=build.contact_anchor(cloth,first_weights)?;let z=build.contact_anchor(terms,weights)?;
        let delta=build.diff(&x,&z)?;
        let e=build.diff(terms[1],terms[0])?;let f=build.diff(terms[2],terms[0])?;
        let area=build.cross(&e,&f)?;let normal=build.normalize(&area)?;
        let u=build.normalize(&e)?;let v=build.cross(&normal,&u)?;
        let tangent_a=build.dot(&u,&delta)?;let tangent_z=build.dot(&v,&delta)?;
        let plane=build.dot(&normal,&delta)?;let constant=build.scalar(-offset)?;
        let normal_offset=build.copy(&constant)?;
        let expression=build.term("add",vec![plane,constant])?;
        let geometry_binding=json!({"frame":"world","units":"m","normal":"oriented-second-face",
            "first":{"component":id,"triangle":cloth_face},"second":{"component":body,"triangle":body_face},
            "anchors":{"first":{"component":id,"triangle":cloth_face,"barycentric":first_weights},
                "second":{"component":body,"triangle":body_face,"barycentric":weights}}});
        let mut friction=json!({"coefficient":0.,"unit":"m","basis":"orthonormal-material-displacement",
            "compliance":0.,"residualScale":1.,"multiplierScale":1.,"frame":"native-original-body-face-material",
            "geometryBinding":geometry_binding});
        if let Some(policy)=friction_policy{
            let frame=build.copy(policy)?;
            friction["coefficient"]=json!(real(&policy["coefficient"])?);
            friction["frame"]=frame;
        }
        let f=friction.as_object_mut().ok_or("E_INVARIANT: actual induced material frame record")?;
        f.insert("normalOffset".into(),normal_offset);
        f.insert("normalVector".into(),Value::Array(Vec::from(normal)));
        f.insert("relativeDisplacement".into(),Value::Array(Vec::from(delta)));
        f.insert("basisVectors".into(),Value::Array(vec![Value::Array(Vec::from(u)),Value::Array(Vec::from(v))]));
        f.insert("expressions".into(),Value::Array(vec![tangent_a,tangent_z]));
        let mut row=json!({"id":key,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
            "continuousTolerance":residual,"nativeMaterialComponent":id,
            "nativeBodyContactNomination":nomination});
        let r=row.as_object_mut().ok_or("E_INVARIANT: actual induced contact row")?;
        r.insert("friction".into(),friction);r.insert("expression".into(),expression);
        if !super::friction::independently_admits_boundary(&row,active,build.b,c)?{
            return Err("E_BINDING: native induced row did not rebind exact original collision geometry".into());
        }
        Ok(row)
    })
}

#[allow(clippy::too_many_arguments)]
fn induced_contacts<'a>(active:&Value,live:&Geometry<'a>,rest:&Geometry<'a>,measured:&[Vector],material:&'a Value,
    profile:usize,id:&'a str,policy:&Value,maximum:usize,all:&mut Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let Some(source)=super::optional(material,"contactInduction")else{return Ok(0);};
    if source["schema"]!="asterion.native-rest-enrolled-body-contact/1"||policy["allowNativeBodyContactInduction"]!=true{
        return Err("E_SCOPE: original independently admitted garment/body contact induction is not enabled".into());
    }
    let bodies=rows(&source["bodyComponents"],"E_TYPE: actual reviewed physical body component scopes")?;
    let mut nominated=BTreeSet::new();
    let max_pairs=size(&source["maximumExaminedPairs"])?;
    let max_rows=size(&source["maximumContacts"])?;
    let reach=real(&source["searchDistanceMetres"])?;
    let tolerance=real(&source["maximumProjectionMismatchMetres"])?;
    let residual=nonnegative(source,"continuousGapToleranceMetres")?;
    let material_friction=terminal_friction::read_policy(source,policy,b,c)?;
    if bodies.is_empty()||max_pairs==0||max_rows==0||max_rows>maximum||reach<=0.||tolerance<=0.||tolerance>=reach{
        return Err("E_SCOPE: bounded physical candidate distances, surface pairs and normal laws".into());
    }
    let mut result=0usize;let mut examined=0usize;
    let empty=expression::State{coordinates:&[],velocity:&[],time:None};
    let cloth_radius=real(&active["surfacePhysics"][id]["thickness"])?;
    if cloth_radius<0.{return Err("E_TYPE: actual cloth physical radius".into());}
    for actual in bodies{
        b.charge(16,c)?;b.reserve(128)?;
        let body=actual.as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual specifically authorized body component")?;
        if body==id||!nominated.insert(body){return Err("E_SCOPE: unique body component outside the clothing's own surface".into());}
        let radius=real(&active["surfacePhysics"][body]["thickness"])?;
        let offset=cloth_radius+radius;
        if radius<0.||!offset.is_finite(){return Err("E_NUMERIC: valid combined original physical contact radii".into());}
        let maximum_distance=offset+reach;
        if !maximum_distance.is_finite(){return Err("E_NUMERIC: valid cloth-body enclosure reach".into());}
        let start=live.faces.range((body,0)..=(body,usize::MAX));
        if start.clone().next().is_none(){return Err("E_BINDING: actual original scoped body does not contain faces".into());}
        for (&(_,body_face),&support_indices) in start{
            b.charge(64,c)?;
            if rest.faces.get(&(body,body_face))!=Some(&support_indices){return Err("E_BINDING: actual body rest contact incidence differs from live source".into());}
            let mut original=[[0.;3];3];
            for (p,index) in original.iter_mut().zip(support_indices){
                let row=rest.point(body,index)?;
                for k in 0..3{p[k]=expression::scalar(&row[k],empty,policy,b,c)?;}
            }
            let support=SurfaceBounds::triangle(original);
            let terms=[live.point(body,support_indices[0])?,live.point(body,support_indices[1])?,live.point(body,support_indices[2])?];
            for (&(_,cloth_face),&garment_indices) in live.faces.range((id,0)..=(id,usize::MAX)){
                b.charge(192,c)?;
                examined+=1;
                if examined>max_pairs{return Err("E_LIMIT: exhaustively nominated actual garment/body face roster exceeds signed bound".into());}
                let garment=garment_indices.map(|i|measured[i]);
                if !support.overlaps(SurfaceBounds::triangle(garment),maximum_distance){continue;}
                let mut lowest=None;
                for (vertex,x) in garment.into_iter().enumerate(){
                    if let Some((distance,weights))=rest_contact_seat(x,original,maximum_distance,offset,tolerance,b,c)?{
                        if lowest.is_none_or(|(best,_,_)|distance<best){lowest=Some((distance,vertex,weights));}
                    }
                }
                let Some((distance,corner,weights))=lowest else{continue;};
                // One normal constraint per original pair; no individual
                // pressure allocation is inferred from this rest nomination.
                if result>=max_rows||all.len()>=maximum{
                    return Err("E_LIMIT: actual induced normal-law roster exceeds signed solver grant".into());
                }
                let cloth=[live.point(id,garment_indices[0])?,live.point(id,garment_indices[1])?,live.point(id,garment_indices[2])?];
                let key=format!("native-deformable:{profile}:body-contact:{result}");
                let row=compile_contact(active,id,cloth_face,cloth,body,body_face,terms,corner,weights,offset,residual,
                    &key,json!({"restFrontDistanceMetres":distance,"independentSweptVerificationRequired":true,
                        "dynamicFirstImpactOrLoadedPressureAsserted":false}),material_friction,b,c)?;
                let retained=held(&row,b,c)?;b.reserve(retained.checked_add(64).ok_or("E_LIMIT: actual induced garment contact retention")?)?;
                all.try_reserve(1)?;all.push(row);result+=1;
            }
        }
    }
    b.release(bytes(nominated.len(),128)?);Ok(result)
}

pub(crate) fn assemble<'a>(scene:&'a Value,active:&'a Value,rest:&'a Value,profiles:&'a Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=size(&policy["maximumConstraints"])?;
    let source=rows(profiles,"E_TYPE: actual native fabric material enrollment")?;
    if source.is_empty()||maximum==0||
        scene["lengthUnit"]!="m"||rest["sourceBindings"].as_array().is_none_or(|v|!v.is_empty()){
        return Err("E_BINDING: actual unbound metre rest source and bounded acquired materials".into());
    }
    let output=b.with_live_scope(|b|{
        let live=Geometry::read(active,b,c)?;let rest=Geometry::read(rest,b,c)?;
        let components=rows(&scene["components"],"E_TYPE: actual native scene components")?;
        let source_bindings=rows(&active["sourceBindings"],"E_TYPE: exact final-world material coordinate bindings")?;
        let mut enrolled=BTreeSet::new();let mut result=Vec::new();let mut observations=Vec::new();let mut dynamic=Vec::new();
        b.reserve(bytes(source.len(),768)?)?;
        for (profile,material) in source.iter().enumerate(){
            b.charge(96,c)?;
            if material["schema"]!="asterion.native-attached-deformable-surface/1"||
                !matches!(material["materialKind"].as_str(),Some("fabric"|"hair-ribbon")){
                return Err("E_TYPE: actual fabric or ribbon-hair attachment material".into());
            }
            let id=identity(material,"component")?;
            if !enrolled.insert(id)||active["surfacePhysics"][id]["domain"]!="surface"{
                return Err("E_SCOPE: one physical deformable enrollment per actual surface".into());
            }
            let info=rows(&material["parameterEvidence"],"E_TYPE: actual material calibration references")?;
            if info.is_empty()||info.iter().any(|v|v.as_str().is_none_or(str::is_empty)){
                return Err("E_UNIDENTIFIED: material/attachment parameters require their own provenance".into());
            }
            let mut matching=None;
            for object in components{
                b.charge(4,c)?;
                if object["id"]==id&&matching.replace(object).is_some(){return Err("E_BINDING: unique native cloth component".into());}
            }
            let object=matching.ok_or("E_BINDING: actual enrolled deformable component")?;
            let points=rows(&object["vertices"],"E_TYPE: actual cloth vertex roster")?;
            let faces=rows(&object["triangles"],"E_TYPE: actual cloth incidence")?;
            let uv=rows(&object["uv"],"E_UNIDENTIFIED: actual cloth material UV chart")?;
            if points.is_empty()||points.len()!=uv.len()||faces.is_empty(){return Err("E_BINDING: complete actual material chart and triangle roster".into());}
            let minimum=faces.len().checked_mul(3).ok_or("E_LIMIT: actual triangle material equations")?;
            if minimum>maximum.saturating_sub(result.len()){return Err("E_LIMIT: actual triangle material rows exceed signed grant".into());}
            let start=result.len();
            let patch_base=b.live_bytes;
            // Keep the measured rest positions only while authoring this
            // profile. Force and rendering use the actual active vertices.
            let (mut measured,mut uv_points)=(Vec::new(),Vec::new());
            b.reserve(bytes(points.len(),128)?.checked_add(bytes(faces.len(),512)?).ok_or("E_LIMIT: actual material topology")?)?;
            measured.try_reserve_exact(points.len())?;uv_points.try_reserve_exact(points.len())?;
            let empty=expression::State{coordinates:&[],velocity:&[],time:None};
            let rest_position=|id:&'a str,index:usize,b:&mut Budget|->Result<Vector>{
                let v=rest.point(id,index)?;
                let mut p=[0.;3];for k in 0..3{p[k]=expression::scalar(&v[k],empty,policy,b,c)?;}Ok(p)
            };
            for (vertex,chart) in uv.iter().enumerate(){
                b.charge(24,c)?;
                let world=live.point(id,vertex)?;
                for (axis,term) in world.iter().enumerate(){
                    if term["op"]!="coordinate"{return Err("E_BINDING: deformable material needs every actual final-world mechanical degree of freedom".into());}
                    let binding=source_bindings.get(size(&term["index"])?).ok_or("E_BINDING: enrolled actual cloth coordinate")?;
                    if binding["kind"]!="component"||binding["id"]!=id||size(&binding["vertex"])?!=vertex||
                        size(&binding["axis"])?!=axis||binding["frame"]!="world"||binding["unit"]!="m"{
                        return Err("E_BINDING: material equation cannot redirect an actual world cloth vertex".into());
                    }
                }
                measured.push(rest_position(id,vertex,b)?);uv_points.push(finite(chart)?);
            }
            let mut hinges=BTreeMap::<[usize;2],(usize,Option<usize>,bool)>::new();let mut used=BTreeSet::new();
            let strain_law=Material{component:id,profile,maximum,tolerance:nonnegative(material,"strainTolerance")?};
            let compliances=["warpCompliance","weftCompliance","shearCompliance"]
                .map(|field|nonnegative(material,field));let [w,z,s]=compliances;let compliance=[w?,z?,s?];
            for (face,row) in faces.iter().enumerate(){
                b.charge(96,c)?;
                let mut indices=[0;3];for (out,index) in indices.iter_mut().zip(triple(row)?){*out=size(index)?;}
                if indices.iter().any(|&v|v>=measured.len())||
                    live.faces.get(&(id,face))!=Some(&indices)||rest.faces.get(&(id,face))!=Some(&indices){
                    return Err("E_BINDING: material, collision and rest mesh incidence disagree".into());
                }
                used.extend(indices);
                let [a,z,q]=indices;
                let (u,v,rest_shear)=rest_metric(indices.map(|i|measured[i]),indices.map(|i|uv_points[i]))?;
                let positions=[live.point(id,a)?,live.point(id,z)?,live.point(id,q)?];
                // Apply the material Jacobian to exact edge differences
                // rather than adding weighted absolute world coordinates.
                for (i,(key,left,right,target)) in [
                    ("warp",u,u,1.),("weft",v,v,1.),("shear",u,v,rest_shear)].into_iter().enumerate(){
                    strain_law.push(&mut result,format!("face:{face}:{key}"),"unit",compliance[i],|out|{
                        let e=out.diff(positions[1],positions[0])?;let d=out.diff(positions[2],positions[0])?;
                        let u=out.combine(&[&e,&d],&left)?;let v=out.combine(&[&e,&d],&right)?;
                        let value=out.dot(&u,&v)?;out.target(value,target)
                    },b,c)?;
                }
                for (a,z,q) in [(a,z,q),(z,q,a),(q,a,z)]{
                    let key=[a.min(z),a.max(z)];let direction=a<z;
                    match hinges.get_mut(&key){
                        None=>{hinges.insert(key,(q,None,direction));},
                        Some((_,other,first_direction)) if other.is_none()&&*first_direction!=direction=>{*other=Some(q);},
                        _=>return Err("E_GEOMETRY: consistent oriented manifold edge needed for actual fabric bending".into()),
                    }
                }
            }
            if used.len()!=measured.len(){return Err("E_BINDING: unenrolled deformable material vertex incidence".into());}
            let bend=Material{component:id,profile,maximum,tolerance:nonnegative(material,"bendToleranceRadians")?};
            let k=nonnegative(material,"bendCompliance")?;
            let mut bend_count=0usize;
            for ([a,z],(one,two,forward)) in hinges{
                let Some(two)=two else{continue;};
                if one==two{return Err("E_GEOMETRY: two distinct original hinge incident faces".into());}
                let [a,z]=if forward{[a,z]}else{[z,a]};
                let (rest_cos,rest_sin)=hinge([a,z,one,two].map(|i|measured[i]))?;
                let (first,last,p,q)=(live.point(id,a)?,live.point(id,z)?,live.point(id,one)?,live.point(id,two)?);
                bend.push(&mut result,format!("edge:{}:{}:bend",a.min(z),a.max(z)),"rad",k,|out|{
                    let e=out.diff(last,first)?;let d=out.diff(p,first)?;let f=out.diff(q,first)?;
                    let l=out.cross(&e,&d)?;let r=out.cross(&f,&e)?;
                    let axis=out.normalize(&e)?;let cross=out.cross(&l,&r)?;
                    let y=out.dot(&cross,&axis)?;let x=out.dot(&l,&r)?;
                    let cy=out.scalar(rest_cos)?;let sy=out.scalar(rest_sin)?;let y1=out.copy(&y)?;let x1=out.copy(&x)?;
                    let y1=out.term("mul",vec![y1,cy])?;let x1=out.term("mul",vec![x1,sy])?;
                    let numerator=out.term("sub",vec![y1,x1])?;
                    let cx=out.scalar(rest_cos)?;let sx=out.scalar(rest_sin)?;
                    let x2=out.term("mul",vec![x,cx])?;let y2=out.term("mul",vec![y,sx])?;
                    let denominator=out.term("add",vec![x2,y2])?;
                    out.term("atan2",vec![numerator,denominator])
                },b,c)?;
                bend_count+=1;
            }
            let pins=rows(&material["attachments"],"E_TYPE: actual garment-to-body attachment roster")?;
            if pins.is_empty(){return Err("E_BINDING: enrolled garment/hair must bind at least one actual body anchor".into());}
            let pin=Material{component:id,profile,maximum,tolerance:nonnegative(material,"attachmentToleranceMetres")?};
            let tolerance=nonnegative(material,"maximumRestAttachmentMismatchMetres")?;
            let mut unique=BTreeSet::new();
            for attachment in pins{
                b.charge(96,c)?;b.reserve(96)?;
                let vertex=size(&attachment["vertex"])?;let target=&attachment["support"];let body=identity(target,"component")?;
                let face=size(&target["triangle"])?;
                let clearance=real(&attachment["normalClearanceMetres"])?;
                if !unique.insert(vertex)||body==id||!active["surfacePhysics"][body].is_object()||vertex>=points.len()||clearance<0.{
                    return Err("E_BINDING: attachment needs one actual independent body face and enrolled driven vertex".into());
                }
                let cloth_radius=real(&active["surfacePhysics"][id]["thickness"])?;
                let body_radius=real(&active["surfacePhysics"][body]["thickness"])?;
                if cloth_radius<0.||body_radius<0.||clearance<=cloth_radius+body_radius{
                    return Err("E_SCOPE: material stand-off must exceed both actual collision radii, never exempt body collision".into());
                }
                let w=weight(&target["barycentric"],b,c)?;
                let indices=*live.faces.get(&(body,face)).ok_or("E_BINDING: original body attachment face")?;
                if rest.faces.get(&(body,face))!=Some(&indices){return Err("E_BINDING: body attachment source topology changed".into());}
                let [a,z,q]=indices;
                let r=[rest_position(body,a,b)?,rest_position(body,z,b)?,rest_position(body,q,b)?];
                let n=cross(sub(r[1],r[0]),sub(r[2],r[0]));let extent=norm(n);
                let from=add(add(scale(r[0],w[0]),scale(r[1],w[1])),scale(r[2],w[2]));
                let original=add(from,scale(n,clearance/extent));
                let error=norm(sub(original,measured[vertex]));
                if !(extent>0.&&extent.is_finite()&&error<=tolerance){
                    return Err("E_UNIDENTIFIED: original body/garment baseline contradicts enrolled calibrated attachment".into());
                }
                let support=[live.point(body,a)?,live.point(body,z)?,live.point(body,q)?];
                let child=live.point(id,vertex)?;
                for axis in 0..3{
                    pin.push(&mut result,format!("vertex:{vertex}:attachment:{axis}"),"m",0.,|out|{
                        let point=out.combine(&support,&w)?;
                        let p=out.diff(support[1],support[0])?;let q=out.diff(support[2],support[0])?;
                        let normal=out.cross(&p,&q)?;let normal=out.normalize(&normal)?;
                        let clearance=out.scalar(clearance)?;let n=out.copy(&normal[axis])?;
                        let delta=out.term("mul",vec![clearance,n])?;let p=out.copy(&point[axis])?;
                        let limit=out.term("add",vec![p,delta])?;let x=out.copy(&child[axis])?;
                        out.term("sub",vec![x,limit])
                    },b,c)?;
                }
            }
            terminal_friction::read_policy(&material["contactInduction"],policy,b,c)?;
            let rediscover=material["contactInduction"]["rediscoverEachStep"]==true;
            let induced=if rediscover{
                if policy["allowNativeBodyContactInduction"]!=true||policy["allowNativeBodyContactRediscovery"]!=true{
                    return Err("E_SCOPE: original moving garment-body rediscovery requires signed nonperiodic mechanics and collision authority".into());
                }
                let induction=copy(&material["contactInduction"],b,c)?;
                b.reserve(512)?;
                let mut row=json!({"component":id,"materialProfileIndex":profile});
                row.as_object_mut().ok_or("E_INVARIANT: actual material contact history source")?.insert("contactInduction".into(),induction);
                dynamic.push(row);
                0
            }else{induced_contacts(active,&live,&rest,&measured,material,profile,id,policy,maximum,&mut result,b,c)?};
            let evidence=copy(&material["parameterEvidence"],b,c)?;
            let mut observation=json!({"component":id,"materialKind":material["materialKind"],"originalFaces":faces.len(),
                "orientedBendingHinges":bend_count,"bodyAttachments":pins.len(),"inducedOriginalBodyContactLaws":induced,
                "movingBodyContactRediscoveryEnrolled":rediscover,"actualConstraints":result.len()-start,
                "usesActualRenderedWorldVertices":true,"collisionExemption":false,"independentCollisionCoverageRequired":true});
            observation.as_object_mut().ok_or("E_INVARIANT: actual material observation object")?.insert("parameterEvidence".into(),evidence);
            observations.push(observation);
            // All retained constraint/receipt values remain charged during
            // assembly. Revoke only the local mesh populations, not results.
            drop(measured);drop(uv_points);drop(unique);drop(used);
            let scratch=bytes(points.len(),128)?.checked_add(bytes(faces.len(),512)?)
                .and_then(|v|v.checked_add(bytes(pins.len(),96).ok()?)).ok_or("E_LIMIT: actual material scratch release")?;
            if b.live_bytes.saturating_sub(patch_base)<scratch{return Err("E_INVARIANT: actual material live accounting".into());}
            b.release(scratch);
        }
        let mut out=serde_json::Map::new();out.insert("schema".into(),json!("asterion.native-attached-material-constraints/1"));
        out.insert("constraints".into(),Value::Array(result));out.insert("components".into(),Value::Array(observations));
        let mut swept=json!({"schema":"asterion.native-swept-garment-body-contact-sources/1","maximumConstraints":maximum});
        swept.as_object_mut().ok_or("E_INVARIANT: actual swept deformable contact source")?.insert("profiles".into(),Value::Array(dynamic));
        out.insert("sweptBodyContacts".into(),swept);
        Ok(Value::Object(out))
    })?;
    let retained=held(&output,b,c)?;b.reserve(retained)?;Ok(output)
}

#[cfg(test)]
mod future_workflow {
    use super::*;
    pub(super) fn fixture()->(Value,Value,Value,Value,Value,Value){
        let body=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let cloth=[[0.25,0.25,0.125],[0.75,0.25,0.125],[0.25,0.75,0.125],[0.75,0.75,0.125]];
        let scene=json!({"lengthUnit":"m","components":[
            {"id":"shirt","vertices":cloth,"triangles":[[0,1,2],[1,3,2]],"uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]]},
            {"id":"torso","vertices":body,"triangles":[[0,1,2]]}]});
        let mut bindings=Vec::new();let mut vertices=Vec::new();let mut reference=Vec::new();
        let mut coordinates=Vec::new();let mut velocity=Vec::new();
        let q=|i:usize|json!({"op":"coordinate","index":i});
        for (i,p) in cloth.into_iter().enumerate(){
            let (mut curr,mut original)=(Vec::new(),Vec::new());
            for (axis,value) in p.into_iter().enumerate(){
                curr.push(q(bindings.len()));original.push(json!(value));
                bindings.push(json!({"kind":"component","id":"shirt","vertex":i,"axis":axis,"frame":"world","unit":"m"}));
                coordinates.push(value);velocity.push(if axis==0{0.03125}else{0.});
            }
            vertices.push(json!({"id":i,"source":{"component":"shirt","vertex":i},"position":curr}));
            reference.push(json!({"id":i,"source":{"component":"shirt","vertex":i},"position":original}));
        }
        let joint=bindings.len();
        bindings.push(json!({"kind":"joint","id":"spine","path":"translation","axis":0,"frame":"local","unit":"m"}));
        coordinates.push(0.);velocity.push(0.03125);
        for (i,p) in body.into_iter().enumerate(){
            let position=[json!({"op":"add","args":[p[0],q(joint)]}),json!(p[1]),json!(p[2])];
            vertices.push(json!({"id":cloth.len()+i,"source":{"component":"torso","vertex":i},"position":position}));
            reference.push(json!({"id":cloth.len()+i,"source":{"component":"torso","vertex":i},"position":p}));
        }
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "sourceBindings":bindings,"vertices":vertices,"surfacePhysics":{"shirt":{"domain":"surface","thickness":0.},
                "torso":{"domain":"surface","thickness":0.02}},
            "triangles":[
                {"id":0,"source":{"component":"shirt","triangle":0},"vertices":[0,1,2],"thickness":0.},
                {"id":1,"source":{"component":"shirt","triangle":1},"vertices":[1,3,2],"thickness":0.},
                {"id":2,"source":{"component":"torso","triangle":0},"vertices":[4,5,6],"thickness":0.02}]});
        let mut rest=geometry.clone();rest["vertices"]=json!(reference);rest["sourceBindings"]=json!([]);
        let materials=json!([{"schema":"asterion.native-attached-deformable-surface/1","materialKind":"fabric","component":"shirt",
            "warpCompliance":0.002,"weftCompliance":0.001,"shearCompliance":0.004,"bendCompliance":0.01,
            "strainTolerance":1e-4,"bendToleranceRadians":1e-4,"attachmentToleranceMetres":0.01,
            "maximumRestAttachmentMismatchMetres":1e-8,"parameterEvidence":["fixture-source-mechanical-calibration"],
            "attachments":[{"vertex":0,"support":{"component":"torso","triangle":0,"barycentric":[0.75,0.125,0.125]},"normalClearanceMetres":0.125}]}]);
        let time=|numerator,denominator|json!({"numerator":numerator,"denominator":denominator});
        let mut mass=vec![1.;bindings.len()];mass[joint]=0.;
        let mut forces=vec![0.;bindings.len()];forces[joint-1]=-0.01;
        let inputs=json!({"state":{"coordinates":coordinates,"velocity":velocity},"time":0.,"dt":0.125,"damping":0.,
            "inverseMass":{"diagonal":mass},"forces":forces,"coordinateUnits":vec!["m";bindings.len()],
            "trajectory":{"interpolation":"linear"},"collisionGeometry":geometry,
            "clock":{"start":time(0,1),"end":time(1,8),"units":"s"}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumConstraints":32,"maximumIterations":64,
            "residualTolerance":1e-8,"warmStart":false,"forceSolve":{"maximumForceIterationsPerStage":1},
            "continuous":{"maximumIntervals":64,"maximumDepth":8,"minimumParameterWidth":0.001,"scaledTolerance":1e-8},
            "collision":{"maximumVertices":8,"maximumTriangles":4,"maximumPairs":8,"maximumCoverageCells":16,
                "leafTriangles":2,"maximumIntervals":16,"maximumDepth":6,"minimumParameterWidth":0.001}});
        (scene,geometry,rest,materials,program,inputs)
    }

    #[test]
    fn original_uv_hinges_and_attachment_drive_native_strain_pose_and_swept_collision()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (scene,geometry,rest,materials,mut program,mut inputs)=fixture();
        let compiled=assemble(&scene,&geometry,&rest,&materials,&program,&mut b,&cancel)?;
        assert_eq!(compiled["components"][0]["orientedBendingHinges"],1);
        assert_eq!(compiled["components"][0]["actualConstraints"],10);
        assert_eq!(compiled["components"][0]["collisionExemption"],false);
        inputs["constraints"]=compiled["constraints"].clone();
        let direct=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"];
        assert_eq!(proof["geometry"]["state"],"proved");
        assert_eq!(proof["geometry"]["coverageComplete"],true);
        let coordinates=&direct["state"]["coordinates"];
        assert!(coordinates[11].as_f64().unwrap()<0.125);
        assert_eq!(coordinates[0].as_f64().unwrap(),0.25+coordinates[12].as_f64().unwrap());
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);
        assert_eq!(staged["solution"]["state"],direct["state"]);
        let mut forged=geometry.clone();
        forged["vertices"][1]["position"][0]=json!({"op":"coordinate","index":0});
        assert!(assemble(&scene,&forged,&rest,&materials,&program,&mut b,&cancel).is_err());
        let mut unresolved=materials.clone();unresolved[0]["attachments"][0]["normalClearanceMetres"]=json!(0.01);
        assert!(assemble(&scene,&geometry,&rest,&unresolved,&program,&mut b,&cancel).is_err());
        Ok(())
    }
    #[test]
    fn original_body_contact_induction_binds_real_finite_faces_and_enters_the_shared_verified_solver()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (scene,geometry,rest,mut materials,mut program,mut inputs)=fixture();
        materials[0]["contactInduction"]=json!({"schema":"asterion.native-rest-enrolled-body-contact/1",
            "bodyComponents":["torso"],"maximumExaminedPairs":2,"maximumContacts":2,"searchDistanceMetres":0.2,
            "maximumProjectionMismatchMetres":1e-8,"continuousGapToleranceMetres":1e-7});
        program["allowNativeBodyContactInduction"]=json!(true);
        program["collision"]["allowBoundSurfaceContact"]=json!(true);
        program["frictionSolve"]=json!({"basisTolerance":0.08,"pivotTolerance":1e-10,"maximumIterations":32,"multiplierTolerance":1e-9});
        let compiled=assemble(&scene,&geometry,&rest,&materials,&program,&mut b,&cancel)?;
        assert_eq!(compiled["components"][0]["inducedOriginalBodyContactLaws"],2);
        let rows=compiled["constraints"].as_array().unwrap();
        let contacts=&rows[rows.len()-2..];
        for (i,law) in contacts.iter().enumerate(){
            assert_eq!(law["kind"],"nonnegative");
            assert_eq!(law["friction"]["geometryBinding"]["first"]["triangle"],i);
            assert_eq!(law["friction"]["geometryBinding"]["second"]["component"],"torso");
            assert_eq!(law["friction"]["normalOffset"]["value"],-0.02);
            assert!(super::super::friction::independently_admits_boundary(law,&geometry,&mut b,&cancel)?);
            let mut damaged=law.clone();
            damaged["friction"]["geometryBinding"]["anchors"]["second"]["barycentric"]=json!([1.,0.,0.]);
            assert!(super::super::friction::independently_admits_boundary(&damaged,&geometry,&mut b,&cancel).is_err());
        }
        let mut budget_cut=materials.clone();budget_cut[0]["contactInduction"]["maximumExaminedPairs"]=json!(1);
        assert!(assemble(&scene,&geometry,&rest,&budget_cut,&program,&mut b,&cancel).is_err());
        inputs["constraints"]=compiled["constraints"].clone();
        let direct=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let retained=&direct["continuousVerification"];
        assert_eq!(retained["geometry"]["state"],"proved");
        assert!(retained["constraints"].as_array().unwrap().iter().filter(|row|
            contacts.iter().any(|constraint|constraint["id"]==row["id"])).all(|row|row["state"]=="proved"));
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*retained);
        let mut crossings=inputs.clone();
        // A body penetrated before the step cannot be accepted just because
        // XPBD later pushes its nominated corner to the allowed side.
        crossings["state"]["coordinates"][11]=json!(-0.03125);
        crossings["state"]["velocity"][11]=json!(0.125);
        let coordinates=super::super::vector(&crossings["state"]["coordinates"],13,&mut b)?;
        let velocities=super::super::vector(&crossings["state"]["velocity"],13,&mut b)?;
        let target=super::super::vector(&direct["state"]["coordinates"],13,&mut b)?;
        let actual=super::super::continuous::verify(&program,&crossings,&coordinates,&velocities,&target,&velocities,&mut b,&cancel)?;
        assert_ne!(actual["geometry"]["state"],"proved");
        Ok(())
    }

}
