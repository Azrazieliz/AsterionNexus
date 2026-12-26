//! Exact consistency projection for newly decoded bind-world geometry.
//! A generated joint tree, quaternion direction and positive skin influence
//! ratios determine their redundant bind matrices/normalization uniquely.
//! Never invent an omitted joint, pivot, influence, axis or physical limit.
use crate::{owned_inference::Budget,owned_spatial_corpus_surface::rig::{identity,inverse,mul,reconstruct,Matrix},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

// The existing native surface/export precision is 1e-9 / 1e-5. This is
// arithmetic closure, not a learned quality score or a restriction on form.
const NATIVE_TOLERANCE:f64=1e-9;
const PORTABLE_TOLERANCE:f64=1e-5;
fn vector<const N:usize>(v:&Value)->Option<[f64;N]>{
    let rows=v.as_array().filter(|v|v.len()==N)?;let mut result=[0.;N];
    for (i,n) in rows.iter().enumerate(){result[i]=n.as_f64().filter(|v|v.is_finite())?;}Some(result)
}
fn matrix(v:&Value)->Option<Matrix>{let rows=v.as_array().filter(|v|v.len()==4)?;Some([vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?,vector(&rows[3])?])}
fn residual(w:Matrix,z:Matrix)->f64{
    let product=mul(w,z);let identity=identity();let mut result=0f64;
    for r in 0..4{for c in 0..4{let error=(product[r][c]-identity[r][c]).abs();if !error.is_finite(){return f64::INFINITY;}result=result.max(error);}}
    result
}
fn quantized(matrix:Matrix)->Option<Matrix>{let q=matrix.map(|row|row.map(|v|v as f32 as f64));q.iter().flatten().all(|v|v.is_finite()).then_some(q)}
fn conventional(t:[f64;3],q:[f64;4],s:[f64;3])->Option<Matrix>{
    // Same portable float conversion and normalized quaternion direction
    // used by owned_codec::native_joint_rest_rotation; compute the actual
    // conventional bind tree over the values GLB can retain.
    let t=t.map(|v|v as f32 as f64);let s=s.map(|v|v as f32 as f64);let mut q=q.map(|v|v as f32);
    let scale=q.iter().map(|v|v*v).sum::<f32>().sqrt();if !scale.is_finite()||scale==0.{return None;}
    for v in &mut q{*v/=scale;}if t.iter().chain(&s).any(|v|!v.is_finite())||s.contains(&0.){return None;}
    Some(reconstruct(t,q.map(f64::from),s))
}
#[derive(Default)]struct Plan{
    hard:u64,rotations:Vec<(usize,[f64;4])>,matrices:Vec<(usize,Matrix)>,replace_catalog:bool,
    weights:Vec<(usize,usize,Vec<usize>,Vec<f64>)>,weight_rows:u64,rotation_rows:u64,matrix_rows:u64,
    palette_rows:u64,skin_components:u64,max_bind:f64,max_native_after:f64,max_portable_after:f64,max_weight:f64,max_weight_after:f64,
    unresolved:Vec<&'static str>,
}
impl Plan{
    fn problem(&mut self,reason:&'static str){self.hard+=1;if !self.unresolved.contains(&reason){self.unresolved.push(reason);}}
    fn report(&self,applied:bool)->Value{json!({"schema":"asterion.e03-derived-rig-closure/1","hardDefects":self.hard,"skinComponents":self.skin_components,
        "skinRowsObserved":self.palette_rows,"normalizedQuaternionDirections":self.rotation_rows,"inverseBindRowsCorrectable":self.matrix_rows,
        "skinPartitionsCorrectable":self.weight_rows,"correctionsApplied":applied&&self.hard==0&&(self.rotation_rows+self.matrix_rows+self.weight_rows>0),
        "maximumOriginalBindResidual":self.max_bind.is_finite().then_some(self.max_bind),"maximumNativeBindResidualAfter":self.max_native_after.is_finite().then_some(self.max_native_after),
        "maximumPortableBindResidualAfter":self.max_portable_after.is_finite().then_some(self.max_portable_after),"maximumOriginalWeightPartitionError":self.max_weight,
        "maximumWeightPartitionErrorAfter":self.max_weight_after,"unresolved":self.unresolved,
        "closureEstablished":self.hard==0,"jointsInvented":false,"jointPivotsChanged":false,"relativePositiveInfluenceRatiosPreserved":true,"independentDeformationQualityVerified":false})}
}
fn inspect(asset:&Value,retain:bool,b:&mut Budget,c:&AtomicBool)->Result<Plan>{
    let mut plan=Plan::default();
    let Some(joints)=asset["joints"].as_array()else{plan.problem("jointCatalogMissing");return Ok(plan)};
    let parts=asset["components"].as_array().ok_or("E_TYPE: actual generated rig components")?;
    let n=joints.len();b.reserve((n as u64).checked_mul(2048).ok_or("E_LIMIT: generated joint closure workspace")?)?;
    let mut names=BTreeMap::new();let mut locals=vec![None;n];let mut parents=vec![None;n];let mut children=vec![Vec::<usize>::new();n];let mut roots=BTreeSet::new();
    for (i,joint) in joints.iter().enumerate(){b.charge(32,c)?;let Some(id)=joint["id"].as_str().filter(|v|!v.is_empty())else{plan.problem("jointIdentityMissing");continue};if names.insert(id,i).is_some(){plan.problem("repeatedJointIdentity");}}
    for (i,joint) in joints.iter().enumerate(){b.charge(128,c)?;
        let parent=match joint.get("parent"){Some(v)if v.is_null()=>None,Some(v)=>{
            let p=v.as_u64().and_then(|v|usize::try_from(v).ok()).or_else(||v.as_str().and_then(|v|names.get(v).copied()));
            match p.filter(|p|*p<n&&*p!=i){Some(p)=>Some(p),None=>{plan.problem("unresolvedJointParent");continue;}}
        },None=>{plan.problem("unresolvedJointParent");continue;}};
        parents[i]=parent;if let Some(p)=parent{children[p].push(i);}else{roots.insert(i);}
        let (Some(t),Some(q),Some(s))=(vector::<3>(&joint["translation"]),vector::<4>(&joint["rotation"]),vector::<3>(&joint["scale"]))else{plan.problem("unresolvedLocalJointTRS");continue;};
        let length=q.iter().fold(0f64,|sum,v|sum.hypot(*v));
        if !length.is_finite()||length==0.||s.iter().any(|v|*v<=0.){plan.problem("singularOrUnsupportedLocalJointTRS");continue;}
        let normalized=q.map(|v|v/length);let native=reconstruct(t,normalized,s);
        let corrected=(length-1.).abs()>NATIVE_TOLERANCE;
        let Some(portable)=conventional(t,if corrected{normalized}else{q},s)else{plan.problem("unrepresentablePortableJointTRS");continue;};
        locals[i]=Some((native,portable));
        if corrected{plan.rotation_rows+=1;if retain{plan.rotations.push((i,normalized));}}
    }
    let mut worlds=vec![None::<(Matrix,Matrix)>;n];let mut order=0usize;
    while let Some(i)=roots.pop_first(){b.charge(512,c)?;order+=1;
        if let Some((native,portable))=locals[i]{
            worlds[i]=if let Some(p)=parents[i]{worlds[p].map(|(a,z)|(mul(a,native),mul(z,portable)))}else{Some((native,portable))};
        }
        roots.extend(children[i].iter().copied());
    }
    if order!=n{plan.problem("cyclicOrIncompleteJointTree");}
    let catalog=asset["inverse_bind_matrices"].as_array().filter(|v|v.len()==n);
    plan.replace_catalog=catalog.is_none();
    for (i,world) in worlds.iter().enumerate(){b.charge(768,c)?;let Some((native,portable))=*world else{continue};
        let supplied=catalog.and_then(|rows|matrix(&rows[i]));
        let original_native=supplied.map_or(f64::INFINITY,|z|residual(native,z));
        let original_portable=supplied.and_then(quantized).map_or(f64::INFINITY,|z|residual(portable,z));
        plan.max_bind=plan.max_bind.max(original_native.max(original_portable));
        let derived=if original_native<=NATIVE_TOLERANCE&&original_portable<=PORTABLE_TOLERANCE{supplied.unwrap()}else{
            let Ok(inv)=inverse(native)else{plan.problem("unresolvedNativeInverseBind");continue;};
            let nerr=residual(native,inv);let perr=quantized(inv).map_or(f64::INFINITY,|z|residual(portable,z));
            if nerr>NATIVE_TOLERANCE||perr>PORTABLE_TOLERANCE{plan.problem("unrepresentablePortableInverseBind");continue;}
            plan.matrix_rows+=1;if retain{plan.matrices.push((i,inv));}inv
        };
        plan.max_native_after=plan.max_native_after.max(residual(native,derived));
        plan.max_portable_after=plan.max_portable_after.max(quantized(derived).map_or(f64::INFINITY,|z|residual(portable,z)));
    }
    if n==0&&catalog.is_none(){plan.matrix_rows=1;}
    // All nonzero support remains. A duplicate joint contribution is exact
    // algebraic redundancy, and normalization preserves the learned ratios.
    for (part_index,part) in parts.iter().enumerate(){
        let (Some(weights),Some(indices),Some(vertices))=(part["weights"].as_array(),part["joint_indices"].as_array(),part["vertices"].as_array())else{plan.problem("incompleteSkinCorrespondence");continue;};
        if weights.is_empty()&&indices.is_empty(){continue;}
        plan.skin_components+=1;
        if weights.len()!=vertices.len()||indices.len()!=vertices.len(){plan.problem("incompleteSkinCorrespondence");continue;}
        for (row,(weights,indices)) in weights.iter().zip(indices).enumerate(){
            b.charge(16,c)?;plan.palette_rows+=1;
            let (Some(weights),Some(indices))=(weights.as_array(),indices.as_array())else{plan.problem("invalidSkinPaletteRow");continue;};
            if weights.is_empty()||weights.len()!=indices.len(){plan.problem("invalidSkinPaletteRow");continue;}
            let scratch=(weights.len()as u64).checked_mul(96).ok_or("E_LIMIT: generated skin normalization row")?;b.reserve(scratch)?;
            let mut merged=BTreeMap::<usize,f64>::new();let mut invalid=false;
            for (w,j) in weights.iter().zip(indices){b.charge(12,c)?;
                let (Some(weight),Some(joint))=(w.as_f64().filter(|v|v.is_finite()&&*v>=0.),j.as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<n))else{invalid=true;break;};
                *merged.entry(joint).or_insert(0.)+=weight;
            }
            let sum=merged.values().sum::<f64>();
            if invalid||sum<=0.||!sum.is_finite(){plan.problem("unresolvedPositiveSkinSupport");b.release(scratch);continue;}
            let error=(sum-1.).abs();plan.max_weight=plan.max_weight.max(error);
            if error>NATIVE_TOLERANCE||merged.len()!=weights.len(){
                let ids=merged.iter().filter(|(_,w)|**w>0.).map(|(k,_)|*k).collect::<Vec<_>>();
                let mut normalized=ids.iter().map(|i|merged[i]/sum).collect::<Vec<_>>();
                let Some(largest)=(0..normalized.len()).max_by(|a,z|normalized[*a].total_cmp(&normalized[*z]))else{plan.problem("unresolvedPositiveSkinSupport");b.release(scratch);continue;};
                let other=normalized.iter().enumerate().filter(|(i,_)|*i!=largest).map(|(_,w)|*w).sum::<f64>();normalized[largest]=1.-other;
                if normalized.iter().any(|v|!v.is_finite()||*v<=0.||*v>1.){plan.problem("unrepresentableSkinRatio");b.release(scratch);continue;}
                plan.max_weight_after=plan.max_weight_after.max((normalized.iter().sum::<f64>()-1.).abs());
                plan.weight_rows+=1;if retain{b.reserve((ids.len()as u64).checked_mul(24).ok_or("E_LIMIT: retained generated skin closure rows")?)?;plan.weights.push((part_index,row,ids,normalized));}
            }else{plan.max_weight_after=plan.max_weight_after.max(error);}
            b.release(scratch);
        }
    }
    Ok(plan)
}
fn apply(asset:&mut Value,plan:&Plan){
    if plan.hard!=0{return;}
    for &(i,q) in &plan.rotations{asset["joints"][i]["rotation"]=json!(q);}
    if plan.replace_catalog{asset["inverse_bind_matrices"]=json!(vec![Value::Null;asset["joints"].as_array().unwrap().len()]);}
    for &(i,matrix) in &plan.matrices{asset["inverse_bind_matrices"][i]=json!(matrix);}
    for (part,row,indices,weights) in &plan.weights{asset["components"][*part]["joint_indices"][*row]=json!(indices);asset["components"][*part]["weights"][*row]=json!(weights);}
}
fn applies(asset:&Value)->bool{
    // Only the explicit generated native bind-world schema admits this
    // redundant-field proof. Retained/imported originals are not a repair path.
    asset["componentCoordinates"]=="bind-world"&&asset["skinConvention"]=="world-joint-times-inverse-bind"&&asset["matrixConvention"]=="row-major"
}
pub(super) fn diagnose(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if !applies(asset){return Ok(Value::Null);}
    b.with_live_scope(|b|Ok(inspect(asset,false,b,c)?.report(false)))
}
pub(super) fn repair(asset:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if !applies(asset){return Ok(Value::Null);}
    // Keep the temporary plan accounted while constructing corrected values.
    let report=b.with_live_scope(|b|{
        let plan=inspect(asset,true,b,c)?;let report=plan.report(true);
        apply(asset,&plan);Ok(report)
    })?;
    if report["correctionsApplied"]==true{
        let after=b.with_live_scope(|b|Ok(inspect(asset,false,b,c)?.report(false)))?;
        if after["hardDefects"]!=0||after["normalizedQuaternionDirections"]!=0||after["inverseBindRowsCorrectable"]!=0||after["skinPartitionsCorrectable"]!=0{
            return Err("E_INVARIANT: generated redundant rig fields did not close on independent reread".into());
        }
    }
    Ok(report)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn asset()->Value{
        let unit=identity();let q=2f64.sqrt()/2.;
        json!({"componentCoordinates":"bind-world","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "joints":[{"id":"tip","parent":1,"translation":[2.,0.,0.],"rotation":[0.,0.,q*1.5,q*1.5],"scale":[1.,1.,1.]},
                {"id":"root","parent":null,"translation":[1.,2.,3.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]}],
            "inverse_bind_matrices":[unit,unit],"components":[{"id":"cloth","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],
                "triangles":[[0,1,2]],"uv":[[0,0],[1,0],[0,1]],"material":0,
                "weights":[[0.2,0.2,0.1],[1.],[0.25,0.75]],"joint_indices":[[0,1,0],[0],[0,1]]}]})
    }
    #[test]fn corrects_only_redundant_generated_bind_and_positive_skin_ratios()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut source=asset();let original=source.clone();let before=diagnose(&source,&mut b,&c)?;
        assert_eq!(before["hardDefects"],0);assert_eq!(before["inverseBindRowsCorrectable"],2);assert_eq!(before["skinPartitionsCorrectable"],1);
        let fixed=repair(&mut source,&mut b,&c)?;
        assert_eq!(fixed["hardDefects"],0);assert!(fixed["maximumPortableBindResidualAfter"].as_f64().unwrap()<1e-5);
        assert_eq!(source["joints"][0]["translation"],original["joints"][0]["translation"]);
        assert_eq!(source["joints"][0]["parent"],original["joints"][0]["parent"]);
        assert_eq!(source["components"][0]["vertices"],original["components"][0]["vertices"]);
        assert_eq!(source["components"][0]["uv"],original["components"][0]["uv"]);
        assert_eq!(source["components"][0]["joint_indices"][0],json!([0,1]));
        assert!((source["components"][0]["weights"][0][0].as_f64().unwrap()-0.6).abs()<1e-12);
        assert!((source["components"][0]["weights"][0][1].as_f64().unwrap()-0.4).abs()<1e-12);
        assert_eq!(source["components"][0]["weights"][2],original["components"][0]["weights"][2]);
        // Independent expected deformation: tip rotates another 90 degrees
        // around its exact world pivot [3,2,3]. Origin goes to [5,-1,0];
        // the repaired 60/40 tip/root mixture becomes [3,-0.6,0].
        let root=reconstruct([1.,2.,3.],[0.,0.,0.,1.],[1.;3]);
        let tip=mul(root,reconstruct([2.,0.,0.],[0.,0.,1.,0.],[1.;3]));
        let tip_motion=mul(tip,matrix(&source["inverse_bind_matrices"][0]).unwrap());
        let root_motion=mul(root,matrix(&source["inverse_bind_matrices"][1]).unwrap());
        let wanted=[3.,-0.6,0.];
        for i in 0..3{let actual=0.6*tip_motion[i][3]+0.4*root_motion[i][3];assert!((actual-wanted[i]).abs()<1e-10);}
        let verified=diagnose(&source,&mut b,&c)?;assert_eq!(verified["hardDefects"],0);assert_eq!(verified["inverseBindRowsCorrectable"],0);assert_eq!(verified["skinPartitionsCorrectable"],0);assert_eq!(verified["normalizedQuaternionDirections"],0);
        let kept=source.clone();repair(&mut source,&mut b,&c)?;assert_eq!(source,kept);Ok(())
    }
    #[test]fn corrected_generated_surface_exports_actual_editable_bind_palette()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let mut source=asset();source["lengthUnit"]=json!("m");source["frame"]=json!("world");
        source["materials"]=json!([{"id":"cloth","base_color":[0.3,0.6,0.9,1.],"metallic":0.,"roughness":0.6}]);
        source["components"][0]["normals"]=json!([[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]]);
        assert_eq!(repair(&mut source,&mut b,&c)?["hardDefects"],0);
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let glb=crate::owned_codec::encode(&program,&json!({"media":source}),&mut b,&c)?;
        let reopened=crate::owned_codec::decode(&program,&json!({"bytes":glb["bytes"]}),&mut b,&c)?;
        let skin=&reopened["skins"][0];assert_eq!(skin["matrixLayout"],"column-major");
        let packed=skin["inverseBindMatrices"].as_array().unwrap();assert_eq!(packed.len(),2);
        let native=[mul(reconstruct([1.,2.,3.],[0.,0.,0.,1.],[1.;3]),reconstruct([2.,0.,0.],[0.,0.,2f64.sqrt()/2.,2f64.sqrt()/2.],[1.;3])),reconstruct([1.,2.,3.],[0.,0.,0.,1.],[1.;3])];
        for (i,row) in packed.iter().enumerate(){let row=row.as_array().unwrap();let inverse=std::array::from_fn(|r|std::array::from_fn(|c|row[c*4+r].as_f64().unwrap()));
            assert!(residual(native[i],inverse)<1e-5);}
        Ok(())
    }
    #[test]fn cannot_invent_missing_joint_or_zero_support()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut source=asset();source["joints"][1]["parent"]=json!(0);source["components"][0]["weights"][1]=json!([0.]);
        let original=source.clone();let got=repair(&mut source,&mut b,&c)?;
        assert!(got["hardDefects"].as_u64().unwrap()>=2);assert_eq!(got["correctionsApplied"],false);assert_eq!(source,original);Ok(())
    }
}
