//! Exact editable native rig teacher from an original GLB bind accessor.
//! No current pose is confused with the bind pose, and no unavailable
//! joint axes/limits are invented. The active source's actual joint palette
//! and all required joint ancestors are retained, not an authored template.
use super::*;
pub(crate) type Matrix=[[f64;4];4];
pub(crate) fn identity()->Matrix{[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]}
pub(crate) fn mul(a:Matrix,z:Matrix)->Matrix{std::array::from_fn(|r|std::array::from_fn(|c|(0..4).map(|i|a[r][i]*z[i][c]).sum()))}
fn row(v:&Value)->Result<Matrix>{
    let src=rows(v)?;
    if src.len()!=16{return Err("E_EVIDENCE: original rig bind matrix extent not established".into());}
    let mut m=[[0.;4];4];for r in 0..4{for c in 0..4{m[r][c]=n(&src[c*4+r])?;}}
    if m[3]!=[0.,0.,0.,1.]{return Err("E_EVIDENCE: original rig bind matrix is not affine".into());}Ok(m)
}
pub(crate) fn inverse(m:Matrix)->Result<Matrix>{
    let mut a=m;let mut out=identity();
    for col in 0..4{
        let pivot=(col..4).max_by(|i,j|a[*i][col].abs().total_cmp(&a[*j][col].abs())).unwrap();
        let d=a[pivot][col];
        if !d.is_finite()||d==0.{return Err("E_EVIDENCE: original rig inverse bind is singular".into());}
        a.swap(pivot,col);out.swap(pivot,col);
        for k in 0..4{a[col][k]/=d;out[col][k]/=d;}
        for r in 0..4{if r!=col{
            let d=a[r][col];for k in 0..4{a[r][k]-=d*a[col][k];out[r][k]-=d*out[col][k];}
        }}
    }
    let product=mul(m,out);let expected=identity();
    if out.iter().flatten().any(|v|!v.is_finite())||
        (0..4).any(|i|(0..4).any(|j|(product[i][j]-expected[i][j]).abs()>2e-7)){
        return Err("E_EVIDENCE: original rig inverse bind precision unresolved".into());
    }
    Ok(out)
}
fn norm(v:[f64;3])->f64{v[0].hypot(v[1]).hypot(v[2])}
fn dot(a:[f64;3],z:[f64;3])->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn cross(a:[f64;3],z:[f64;3])->[f64;3]{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn trs(m:Matrix)->Result<([f64;3],[f64;4],[f64;3])>{
    let axes:[[f64;3];3]=std::array::from_fn(|c|std::array::from_fn(|r|m[r][c]));
    let scale=axes.map(norm);
    if scale.iter().any(|v|!v.is_finite()||*v<1e-8){return Err("E_EVIDENCE: original rig positive bind scale not established".into());}
    let axes:[[f64;3];3]=std::array::from_fn(|c|axes[c].map(|v|v/scale[c]));
    if dot(axes[0],axes[1]).abs()>2e-6||dot(axes[0],axes[2]).abs()>2e-6||dot(axes[1],axes[2]).abs()>2e-6||
        dot(axes[0],cross(axes[1],axes[2]))<=0.{
        return Err("E_EVIDENCE: original rig local bind has unresolved shear or reflection".into());
    }
    let r:[[f64;3];3]=std::array::from_fn(|i|std::array::from_fn(|j|axes[j][i]));
    let diagonal=[1.+r[0][0]-r[1][1]-r[2][2],1.-r[0][0]+r[1][1]-r[2][2],1.-r[0][0]-r[1][1]+r[2][2],1.+r[0][0]+r[1][1]+r[2][2]];
    let k=(0..4).max_by(|a,z|diagonal[*a].total_cmp(&diagonal[*z])).unwrap();
    let root=diagonal[k].max(0.).sqrt()*0.5;let d=4.*root;
    if root<=0.{return Err("E_EVIDENCE: original rig bind rotation unresolved".into());}
    let q=match k{
        0=>[root,(r[0][1]+r[1][0])/d,(r[0][2]+r[2][0])/d,(r[2][1]-r[1][2])/d],
        1=>[(r[0][1]+r[1][0])/d,root,(r[1][2]+r[2][1])/d,(r[0][2]-r[2][0])/d],
        2=>[(r[0][2]+r[2][0])/d,(r[1][2]+r[2][1])/d,root,(r[0][1]-r[1][0])/d],
        _=>[(r[2][1]-r[1][2])/d,(r[0][2]-r[2][0])/d,(r[1][0]-r[0][1])/d,root]
    };
    let length=q.iter().fold(0f64,|a,v|a.hypot(*v));
    Ok(([m[0][3],m[1][3],m[2][3]],q.map(|v|v/length),scale))
}
pub(crate) fn reconstruct(t:[f64;3],q:[f64;4],s:[f64;3])->Matrix{
    let [x,y,z,w]=q;
    let r=[[1.-2.*(y*y+z*z),2.*(x*y-z*w),2.*(x*z+y*w)],
        [2.*(x*y+z*w),1.-2.*(x*x+z*z),2.*(y*z-x*w)],
        [2.*(x*z-y*w),2.*(y*z+x*w),1.-2.*(x*x+y*y)]];
    let mut out=identity();for i in 0..3{for j in 0..3{out[i][j]=r[i][j]*s[j];}out[i][3]=t[i];}out
}
fn number(v:f64)->Result<Value>{
    let v=v as f32;
    if !v.is_finite(){return Err("E_EVIDENCE: original native rig exceeds binary32 representation".into());}
    // GLB matrices and weights are binary32. Use the shortest round-trip
    // decimal of that actual representable value in the sequence target.
    Ok(serde_json::from_str(&serde_json::to_string(&v)?)?)
}
fn compact<const N:usize>(v:[f64;N])->Result<Vec<Value>>{v.into_iter().map(number).collect()}
fn actual(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_EVIDENCE: original rig numeric data".into())}
pub(crate) fn prepare(decoded:&Value,patch:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let node=index(&patch["source"]["node"])?;let primitive=index(&patch["source"]["primitive"])?;
    let nodes=rows(&decoded["nodes"])?;let owner=&nodes[node];
    let mesh=index(&owner["mesh"])?;
    let skin=index(&owner["skin"])?;
    let skin=decoded["skins"].get(skin).ok_or("E_EVIDENCE: original skin definition absent")?;
    if skin["matrixLayout"]!="column-major"{return Err("E_EVIDENCE: original rig bind matrix layout not established".into());}
    let joints=rows(&skin["joints"])?.iter().map(index).collect::<Result<Vec<_>>>()?;
    let ib=skin["inverseBindMatrices"].as_array().filter(|r|r.len()==joints.len()).ok_or("E_EVIDENCE: original rig bind frame not established")?;
    let complete=joints.iter().copied().collect::<BTreeSet<_>>();
    if complete.len()!=joints.len()||joints.is_empty()||joints.iter().any(|v|*v>=nodes.len()){return Err("E_INTEGRITY: original actual joint roster".into());}
    let part=rows(&decoded["parts"])?.iter().find(|row|row["mesh"]==mesh&&row["primitive"]==primitive)
        .ok_or("E_INTEGRITY: actual rig surface primitive")?;
    let joint_sets=part["jointSets"].as_object().ok_or("E_EVIDENCE: original rig index accessors absent")?;
    let weight_sets=part["weightSets"].as_object().ok_or("E_EVIDENCE: original rig weight accessors absent")?;
    if joint_sets.is_empty()||!joint_sets.keys().eq(weight_sets.keys()){return Err("E_EVIDENCE: original rig palette accessors disagree".into());}
    let vertex_rows=rows(&patch["source"]["originalVertexOrdinals"])?.len();
    let scratch=(nodes.len()as u64).checked_mul(96).and_then(|n|n.checked_add((joints.len()as u64).checked_mul(320)?))
        .and_then(|n|n.checked_add((vertex_rows as u64).checked_mul(joint_sets.len()as u64)?.checked_mul(4*96)?))
        .ok_or("E_LIMIT: actual original rig palette workspace")?;
    b.reserve(scratch)?;
    let mut parents=BTreeMap::new();
    for (i,node) in nodes.iter().enumerate(){for child in rows(&node["children"])?{
        b.charge(4,c)?;let j=index(child)?;if j>=nodes.len()||parents.insert(j,i).is_some(){return Err("E_INTEGRITY: original rig source tree".into());}
    }}
    let mut used=BTreeSet::new();let mut weights=Vec::<BTreeMap<usize,f64>>::new();
    let ordinals=rows(&patch["source"]["originalVertexOrdinals"])?;
    let mut error=0f64;
    for ordinal in ordinals{
        let at=index(ordinal)?;let mut selected=BTreeMap::<usize,f64>::new();
        for (set,joint_rows) in joint_sets{
            let ids=rows(rows(joint_rows)?.get(at).ok_or("E_EVIDENCE: exact original skin index row")?)?;
            let values=rows(rows(&weight_sets[set])?.get(at).ok_or("E_EVIDENCE: exact original skin weight row")?)?;
            if ids.len()!=values.len(){return Err("E_EVIDENCE: original rig skin lanes differ".into());}
            for (id,w) in ids.iter().zip(values){
                b.charge(8,c)?;let weight=actual(w)?;
                if !(0. ..=1.).contains(&weight){return Err("E_EVIDENCE: original rig invalid skin weight".into());}
                if weight==0.{continue;}
                let source=*joints.get(index(id)?).ok_or("E_EVIDENCE: original rig skin index outside palette")?;
                *selected.entry(source).or_insert(0.)+=weight;used.insert(source);
            }
        }
        let sum=selected.values().sum::<f64>();error=error.max((sum-1.).abs());
        if (sum-1.).abs()>0.001{return Err("E_EVIDENCE: original skin weights do not establish normalized support".into());}
        for v in selected.values_mut(){*v/=sum;}
        weights.push(selected);
    }
    for source in used.clone(){
        let mut current=source;let mut visited=BTreeSet::new();
        while let Some(&parent)=parents.get(&current){
            b.charge(4,c)?;
            if !visited.insert(parent){return Err("E_INTEGRITY: original rig hierarchy cycle".into());}
            if complete.contains(&parent){used.insert(parent);if used.len()>maximum{return Err("E_EVIDENCE: actual original rig ancestor palette exceeds signed surface sequence".into());}}
            current=parent;
        }
    }
    if used.is_empty()||used.len()>maximum{return Err("E_EVIDENCE: actual original rig ancestor palette exceeds signed surface sequence".into());}
    let nearest=|source:usize|->Option<usize>{let mut current=source;while let Some(&p)=parents.get(&current){if used.contains(&p){return Some(p);}current=p;}None};
    let mut pending=used.clone();let mut order=Vec::new();
    while !pending.is_empty(){
        b.charge(pending.len()as u64,c)?;
        let next=pending.iter().copied().find(|id|nearest(*id).is_none_or(|parent|!pending.contains(&parent)))
            .ok_or("E_INTEGRITY: actual rig joint ancestor relation")?;
        pending.remove(&next);order.push(next);
    }
    let local:BTreeMap<_,_>=order.iter().enumerate().map(|(i,id)|(*id,i)).collect();
    let original:BTreeMap<_,_>=joints.iter().enumerate().map(|(i,id)|(*id,i)).collect();
    let mut catalog=Vec::new();let mut matrices=Vec::new();let mut worlds=Vec::new();let mut names=BTreeSet::new();let mut residual=0f64;
    for &source in &order{
        b.charge(1024,c)?;
        let inverse_bind=row(&ib[original[&source]])?;
        let source_bind=inverse(inverse_bind)?;
        let parent=nearest(source).map(|p|local[&p]);
        let local_matrix=if let Some(p)=parent{mul(row(&ib[original[&order[p]]])?,source_bind)}else{source_bind};
        let (translation,rotation,scale)=trs(local_matrix)?;
        let mut name=nodes[source]["name"].as_str().filter(|v|!v.is_empty()&&v.len()<=128).unwrap_or("").to_owned();
        if name.is_empty()||names.contains(&name){name=format!("joint-{}",local[&source]);}
        while !names.insert(name.clone()){name.push('_');}
        let local_reconstructed=reconstruct(translation.map(|v|v as f32 as f64),rotation.map(|v|v as f32 as f64),scale.map(|v|v as f32 as f64));
        let world=parent.map_or(local_reconstructed,|p|mul(worlds[p],local_reconstructed));
        let proof=mul(world,inverse_bind);
        for r in 0..4{for c in 0..4{residual=residual.max((proof[r][c]-identity()[r][c]).abs());}}
        worlds.push(world);
        catalog.push(json!({"id":name,"parent":parent,"translation":compact(translation)?,"rotation":compact(rotation)?,"scale":compact(scale)?}));
        matrices.push(inverse_bind.into_iter().map(compact).collect::<Result<Vec<_>>>()?);
    }
    if residual>1e-5{return Err("E_EVIDENCE: original rig native bind identity exceeds conventional render precision".into());}
    let mut indices=Vec::new();let mut palettes=Vec::new();
    for row in weights{
        let remapped=row.iter().map(|(id,w)|(local[id],*w)).collect::<BTreeMap<_,_>>();
        indices.push(remapped.keys().copied().collect::<Vec<_>>());
        let mut compact_weights=remapped.values().map(|v|number(*v)).collect::<Result<Vec<_>>>()?;
        let largest=(0..compact_weights.len()).max_by(|a,z|compact_weights[*a].as_f64().unwrap().total_cmp(&compact_weights[*z].as_f64().unwrap()))
            .ok_or("E_EVIDENCE: original rig nonempty actual palette")?;
        let others=compact_weights.iter().enumerate().filter(|(i,_)|*i!=largest).map(|(_,w)|w.as_f64().unwrap()).sum::<f64>();
        let corrected=1.-others;
        if !(0. ..=1.).contains(&corrected){return Err("E_EVIDENCE: original rig normalized native palette unresolved".into());}
        // Keep the native surface validator's exact partition of unity;
        // correct only the largest real influence's decimal rounding.
        compact_weights[largest]=json!(corrected);
        palettes.push(compact_weights);
    }
    Ok(json!({"joints":catalog,"inverse_bind_matrices":matrices,"joint_indices":indices,"weights":palettes,
        "receipt":{"schema":"asterion.e03-original-rig-bind-surface/1","originalJointNodeOrdinals":order,
            "originalSkinOrdinals":order.iter().map(|id|original[id]).collect::<Vec<_>>(),
            "observedSourceWeightPartitionError":error,"verifiedBindIdentityResidual":residual,
            "bindFrame":"native-model-world-rebased-from-original-bind-accessor","currentRenderedPoseClaimed":false,"axesAndLimitsUnobserved":true}}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn selected_original_skin_is_remapped_from_bind_not_the_current_pose()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let source=json!({"nodes":[{"index":0,"mesh":0,"skin":0,"children":[]},
            {"index":1,"name":"root","translation":[99,99,99],"children":[2]},
            {"index":2,"name":"intermediate","children":[3]},
            {"index":3,"name":"tip","translation":[-88,-88,-88],"children":[]}],
            "skins":[{"joints":[3,1],"matrixLayout":"column-major","inverseBindMatrices":[
                [1,0,0,0,0,1,0,0,0,0,1,0,-2,0,0,1],
                [1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1]]}],
            "parts":[{"mesh":0,"primitive":0,"jointSets":{"0":[[0,1,0,0],[1,0,0,0],[0,1,0,0]]},
                "weightSets":{"0":[[0.75,0.25,0,0],[1,0,0,0],[0.5,0.5,0,0]]}}]});
        let patch=json!({"source":{"node":0,"primitive":0,"originalVertexOrdinals":[0,1,2]}});
        let result=prepare(&source,&patch,8,&mut b,&cancel)?;
        assert_eq!(result["receipt"]["originalJointNodeOrdinals"],json!([1,3]));
        assert_eq!(result["joints"][0]["translation"],json!([0.,0.,0.]));
        assert_eq!(result["joints"][1]["translation"],json!([2.,0.,0.]));
        assert_eq!(result["joints"][1]["parent"],0);
        assert!(result["joints"][1].get("axis").is_none()&&result["joints"][1].get("limits").is_none());
        assert_eq!(result["joint_indices"],json!([[0,1],[0],[0,1]]));
        assert_eq!(result["weights"],json!([[0.25,0.75],[1.],[0.5,0.5]]));
        assert_eq!(result["receipt"]["verifiedBindIdentityResidual"],0.);
        assert_eq!(result["receipt"]["currentRenderedPoseClaimed"],false);
        Ok(())
    }
}
