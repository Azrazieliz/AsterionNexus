//! Re-express a measured rigid leaf hinge in its native in-file rig.
//! The existing held-out poses are changed only by coordinate conjugacy;
//! actual old and new world-space skin transforms must still agree.
use super::*;

fn unit(v:Point)->Result<Point>{
    let d=norm(v);if !d.is_finite()||d==0.{return Err("E_EVIDENCE: finite nonzero measured hinge axis".into());}
    Ok(scale(v,1./d))
}
fn unit_quaternion(q:Quat)->Result<Quat>{
    let length=q.iter().fold(0f64,|sum,&v|sum.hypot(v));
    if !length.is_finite()||length==0.{return Err("E_RIG: observed hinge quaternion needs a valid orientation".into());}
    Ok(q.map(|v|v/length))
}
fn linear(m:M4)->M3{std::array::from_fn(|i|std::array::from_fn(|j|m[i][j]))}
fn origin(m:M4)->Point{[m[0][3],m[1][3],m[2][3]]}
fn uniform(joint:&Value)->Result<f64>{
    let s=vector::<3>(&joint["scale"])?;
    if s[0]<=0.||s[0]!=s[1]||s[0]!=s[2]{
        return Err("E_SCOPE: measured rigid hinge rebind cannot absorb nonuniform leaf scale into an axis".into());
    }
    Ok(s[0])
}
fn compare(a:M4,z:M4,p:&Policy)->Result<()>{
    if (0..4).any(|i|(0..4).any(|j|{
        !a[i][j].is_finite()||!z[i][j].is_finite()||(a[i][j]-z[i][j]).abs()>p.matrix_tolerance
    })){return Err("E_EVIDENCE: a held-out world-space skin transform changed after the measured hinge rebind".into());}
    Ok(())
}

pub(super) fn bind(asset:&Value,requirements:&Value,proof:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let result=b.with_live_scope(|b|->Result<Value>{
        if proof["schema"]!="asterion.native-static-radial-interface-observation/1"||asset["lengthUnit"]!="m"{
            return Err("E_SCOPE: actual world-metre measured radial interface receipt".into());
        }
        let p=Policy::read(policy)?;
        let rows=array(&proof["interfaces"])?;
        let source_size=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let requirement_size=crate::native_program::value_bytes(requirements,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(source_size.checked_add(requirement_size).ok_or("E_LIMIT: actual hinge rebind read work")?,c)?;
        b.reserve(source_size.checked_add(requirement_size).and_then(|n|n.checked_mul(3)).and_then(|n|n.checked_add(8192))
            .ok_or("E_LIMIT: simultaneously retained hinge geometry and original pose bank")?)?;
        let mut output=asset.clone();let mut requirement_output=requirements.clone();
        let base=array(&asset["joints"])?;
        let old_bind=worlds(base,base,&p,b,c)?;
        let mut joints=base.clone();let mut measured=BTreeMap::<usize,Value>::new();
        let mut reports=Vec::new();let components=array(&asset["components"])?;
        if components.len()>p.components{return Err("E_LIMIT: actual radial hinge component population".into());}
        for row in rows{
            let scope=&row["bindHinge"];
            if scope.is_null(){continue;}
            if row["axisObservation"].is_null(){return Err("E_EVIDENCE: a rig hinge requires a genuinely reconstructed native radial axis".into());}
            if row["axisObservation"]["schema"]=="asterion.original-depth-bearing-axis/1"{
                return Err("E_EVIDENCE: measured depth bearings require the original pinned raster recovery path, not a caller axis assertion".into());
            }
            let label=scope["joint"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact measured hinge joint identity")?;
            let mut selected=None;
            for (i,joint) in base.iter().enumerate(){
                b.charge(16,c)?;
                if joint["id"]==label&&selected.replace(i).is_some(){return Err("E_BINDING: ambiguous measured hinge joint identity".into());}
            }
            let j=selected.ok_or("E_BINDING: measured hinge joint absent from the editable rig")?;
            for joint in base{
                b.charge(16,c)?;
                if joint["parent"].as_u64()==Some(u64::try_from(j)?){
                    return Err("E_SCOPE: measured hinge rebind needs a leaf; descendants cannot be silently reparented".into());
                }
            }
            if measured.contains_key(&j){return Err("E_BINDING: duplicate measured authority for native hinge".into());}
            uniform(&joints[j])?;
            let mut saw_pin=false;let mut saw_bore=false;
            for part in components{
                b.charge(24,c)?;
                let is_pin=part["id"]==row["innerComponent"];let is_bore=part["id"]==row["outerComponent"];
                saw_pin|=is_pin;saw_bore|=is_bore;
                let indices=array(&part["joint_indices"])?;
                let weights=array(&part["weights"])?;
                if indices.len()!=weights.len()||is_pin&&indices.len()!=array(&part["vertices"])?.len(){
                    return Err("E_BINDING: complete rigid pin hinge skin support".into());
                }
                for (ids,weights) in indices.iter().zip(weights){
                    let ids=array(ids)?;let weights=array(weights)?;
                    if ids.len()!=weights.len()||ids.len()>p.influences{
                        return Err("E_BINDING: exact admitted hinge skin influence incidence".into());
                    }
                    b.charge(16+u64::try_from(ids.len())?.saturating_mul(16),c)?;
                    let mut influence=0f64;
                    for (id,weight) in ids.iter().zip(weights){
                        let w=number(weight)?;
                        if count(id)?==j{influence+=w;}else if is_pin&&w!=0.{
                            return Err("E_EVIDENCE: the pin has non-hinge deformation authority".into());
                        }
                    }
                    if is_pin&&influence!=1.||!is_pin&&influence!=0.{
                        return Err("E_EVIDENCE: measured hinge must move only the original enrolled rigid pin".into());
                    }
                }
            }
            if !saw_pin||!saw_bore{return Err("E_BINDING: original radial hinge components were lost".into());}
            let local_axis=match scope["localAxis"].as_str(){
                Some("x")=>[1.,0.,0.],Some("y")=>[0.,1.,0.],Some("z")=>[0.,0.,1.],
                _=>return Err("E_BINDING: exact native hinge coordinate axis selection".into()),
            };
            let line=vector::<3>(&row["axisOriginMetres"])?;
            let direction=unit(vector::<3>(&row["axisDirection"])?)?;
            let prior_world=origin(old_bind[j]);
            let nearest=add(line,scale(direction,dot(sub(prior_world,line),direction)));
            let shift=norm(sub(prior_world,nearest));
            if !shift.is_finite()||shift>positive(&scope["maximumPivotShiftMetres"])?{
                return Err("E_EVIDENCE: measured radial hinge would move beyond the enrolled pivot scope".into());
            }
            let parent_inverse=if base[j]["parent"].is_null(){identity4()}
                else{inverse_affine(old_bind[count(&base[j]["parent"])?],&p)?};
            let target=unit(transform(linear(parent_inverse),direction))?;
            let root=quaternion(&base[j]["rotation"],p.quaternion_tolerance)?;
            let before=unit(transform(rotation(root),local_axis))?;
            let correction=cross(before,target);
            let d=1.+dot(before,target).clamp(-1.,1.);
            if d<=p.inverse_tolerance{return Err("E_UNIDENTIFIED: antipodal hinge rotation needs an independently authored roll choice".into());}
            let align=unit_quaternion([correction[0],correction[1],correction[2],d])?;
            let new=unit_quaternion(qmul(align,root))?;
            joints[j]["translation"]=json!(affine(parent_inverse,nearest));
            joints[j]["rotation"]=json!(new);
            b.reserve(8192)?;
            let receipt=json!({"joint":label,"nativeJoint":j,"pin":row["innerComponent"],"bore":row["outerComponent"],
                "localAxis":local_axis,"worldAxis":direction,"actualMeasuredAxisOriginMetres":line,
                "previousPivotMetres":prior_world,"alignedPivotMetres":nearest,"pivotShiftMetres":shift,
                "independentlyReexpressedHeldoutPoses":true,"jointEnvelopeEmpiricallyQualified":false});
            measured.insert(j,receipt.clone());reports.push(receipt);
        }
        if measured.is_empty(){return Err("E_SCOPE: no actual native radial hinge binding requested".into());}
        let bind=worlds(&joints,&joints,&p,b,c)?;
        let original=array(&asset["inverse_bind_matrices"])?;
        if original.len()!=base.len(){return Err("E_BINDING: actual original hinge inverse bind palette".into());}
        let mut old_inverse=Vec::new();let mut inverses=Vec::new();let mut inverse_records=original.clone();
        b.reserve(u64::try_from(original.len())?.checked_mul(1536).ok_or("E_LIMIT: retained original and reexpressed hinge inverses")?)?;
        for (i,(row,matrix)) in original.iter().zip(&old_bind).enumerate(){
            b.charge(192,c)?;
            let previous=read_matrix(row,&p)?;
            compare(m4(*matrix,previous),identity4(),&p)?;
            old_inverse.push(previous);
            if measured.contains_key(&i){
                let new=inverse_affine(bind[i],&p)?;
                inverse_records[i]=json!(new);inverses.push(new);
            }else{
                compare(bind[i],*matrix,&p)?;
                inverses.push(previous);
            }
        }
        for (&j,row) in &measured{
            b.charge(192,c)?;
            let achieved=unit(transform(linear(bind[j]),vector::<3>(&row["localAxis"])?))?;
            let direction=vector::<3>(&row["worldAxis"])?;
            let line=vector::<3>(&row["actualMeasuredAxisOriginMetres"])?;
            let off=norm(cross(sub(origin(bind[j]),line),direction));
            if off>p.matrix_tolerance||norm(sub(achieved,direction))>p.matrix_tolerance{
                return Err("E_EVIDENCE: actual solved hinge frame does not bind to its measured native line".into());
            }
        }
        let poses=requirement_output["poses"].as_array_mut().filter(|v|!v.is_empty()&&v.len()<=p.poses)
            .ok_or("E_EVIDENCE: actual independent held-out hinge pose bank")?;
        for pose in poses.iter_mut(){
            let locals=pose["joints"].as_array_mut().filter(|v|v.len()==base.len()).ok_or("E_BINDING: complete original hinge pose")?;
            b.with_live_scope(|b|{
                b.reserve(u64::try_from(base.len())?.checked_mul(384).ok_or("E_LIMIT: original and transformed hinge pose residency")?)?;
                let before=worlds(base,locals,&p,b,c)?;
                for &j in measured.keys(){
                    b.charge(192,c)?;
                    let old_scale=uniform(&base[j])?;let pose_scale=uniform(&locals[j])?;
                    let qr=quaternion(&base[j]["rotation"],p.quaternion_tolerance)?;
                    let qp=quaternion(&locals[j]["rotation"],p.quaternion_tolerance)?;
                    let qn=quaternion(&joints[j]["rotation"],p.quaternion_tolerance)?;
                    let relative=unit_quaternion(qmul(qp,conjugate(qr)))?;
                    let shift=sub(vector::<3>(&joints[j]["translation"])?,vector::<3>(&base[j]["translation"])?);
                    let moved=add(vector::<3>(&locals[j]["translation"])?,scale(transform(rotation(relative),shift),pose_scale/old_scale));
                    locals[j]["translation"]=json!(moved);
                    locals[j]["rotation"]=json!(unit_quaternion(qmul(relative,qn))?);
                }
                let after=worlds(&joints,locals,&p,b,c)?;
                for i in 0..base.len(){
                    b.charge(192,c)?;
                    compare(m4(before[i],old_inverse[i]),m4(after[i],inverses[i]),&p)?;
                }
                Ok(())
            })?;
        }
        output["joints"]=json!(joints);output["inverse_bind_matrices"]=Value::Array(inverse_records);
        Ok(json!({"asset":output,"rigRequirements":requirement_output,"hinges":reports,"state":"measured-native-hinges-bound"}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod future_hinge_source_fixtures{
    use super::*;
    #[test]
    fn actual_measured_hinge_rebases_heldout_pose_without_moving_another_rig_or_bore(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let metric=json!({"maximumVertices":8,"maximumFaces":8,"maximumJoints":4,"maximumInfluences":4,"maximumComponents":4,
            "maximumPoses":8,"maximumIterations":8,"maximumPairChecks":32,"maximumPolarIterations":32,
            "minimumEdgeLength":1e-10,"minimumDoubleArea":1e-12,"minimumScale":1e-8,"maximumScale":8.,
            "weightTolerance":1e-9,"quaternionTolerance":1e-9,"matrixTolerance":1e-9,"inverseTolerance":1e-10,
            "polarTolerance":1e-12,"solverTolerance":1e-8,"minimumEdgeRatio":0.1,"maximumEdgeRatio":10.,
            "minimumAreaRatio":0.1,"maximumAreaRatio":10.,"maximumDualLinearDifference":0.});
        let root=json!({"id":"plate","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[2.,1.,1.]});
        let leaf=json!({"id":"hinge","parent":0,"translation":[0.1,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let mut posed=leaf.clone();posed["rotation"]=json!([0.,0.,std::f64::consts::FRAC_1_SQRT_2,std::f64::consts::FRAC_1_SQRT_2]);
        posed["translation"]=json!([0.3,0.,0.1]);posed["scale"]=json!([2.,2.,2.]);
        let original=json!({"lengthUnit":"m","joints":[root,leaf],"inverse_bind_matrices":[
            [[0.5,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]],
            [[0.5,0.,0.,-0.1],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]],
            "components":[{"id":"bore","vertices":[[0.,0.,0.]],"joint_indices":[],"weights":[]},
                {"id":"pin","vertices":[[0.,0.,0.]],"joint_indices":[[1]],"weights":[[1.]]}]});
        let bank=json!({"poses":[{"joints":[root,posed],"independent":true,"partition":"heldout","evidence":["frozen-source"]}]});
        let measured=json!({"schema":"asterion.native-static-radial-interface-observation/1",
            "interfaces":[{"axisObservation":{"source":"retained labelled native edge incidence"},"axisDirection":[0.,0.,1.],
                "axisOriginMetres":[0.,0.,0.],"innerComponent":"pin","outerComponent":"bore",
                "bindHinge":{"joint":"hinge","localAxis":"x","maximumPivotShiftMetres":0.25}}]});
        let updated=bind(&original,&bank,&measured,&metric,&mut b,&c).unwrap();
        assert_eq!(updated["asset"]["joints"][0],root);
        assert_eq!(updated["asset"]["joints"][1]["translation"],json!([0.,0.,0.]));
        assert_eq!(updated["asset"]["components"],original["components"]);
        assert_eq!(updated["asset"]["inverse_bind_matrices"][0],original["inverse_bind_matrices"][0]);
        assert_eq!(updated["rigRequirements"]["poses"][0]["evidence"],bank["poses"][0]["evidence"]);
        let mut mixed=original;
        mixed["components"][0]["joint_indices"]=json!([[1]]);
        mixed["components"][0]["weights"]=json!([[1.]]);
        assert!(bind(&mixed,&bank,&measured,&metric,&mut b,&c).unwrap_err().to_string().contains("move only"));
    }
}
