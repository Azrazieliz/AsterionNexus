//! Teacher-forced E03 geometry events from exact decoded GLB observations.
//! The event stream is the geometry head's own grammar, not JSON bytes or
//! an inferred rig. Unknown measurements stay masked; never invent anatomy.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::AtomicBool;

const START:i64=1; const END:i64=2; const PART:i64=8; const VERTEX:i64=9;
const FACE:i64=10; const MATERIAL:i64=11; const JOINT:i64=12; const SKIN:i64=13; const CLOSE:i64=14;
fn size(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().ok_or("E_TYPE: actual geometry teaching extent")?)?)}
fn index(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual geometry source index")?)?)}
fn n(v:&Value)->Result<f32>{let x=v.as_f64().filter(|x|x.is_finite()&&x.abs()<=f32::MAX as f64).ok_or("E_NUMERIC: original geometry supervision")?;Ok(x as f32)}
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_SHAPE: actual decoded geometry row".into())}
fn floats(v:&Value,w:usize)->Result<Vec<f32>>{let a=rows(v)?;if a.len()!=w{return Err("E_SHAPE: original geometry attribute width".into());}a.iter().map(n).collect()}
fn tensor(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32","values":values})}
fn integers(shape:&[usize],values:Vec<i64>)->Value{json!({"shape":shape,"dtype":"int64","values":values})}
fn field<'a>(patch:&'a Value,name:&str)->Result<&'a Vec<Value>>{rows(&patch["fields"][name]["values"])}
fn logit(v:f32)->Result<f32>{if !(0.0..=1.0).contains(&v){return Err("E_NUMERIC: actual GLB material factor".into());}let p=v.clamp(1.0e-6,1.0-1.0e-6);Ok((p/(1.0-p)).ln())}

struct Stream { cap:usize, tokens:Vec<i64>, targets:Vec<i64> }
impl Stream {
    fn new(cap:usize)->Self{Self{cap,tokens:vec![0;cap],targets:vec![-100;cap]}}
    fn event(&mut self,code:i64,pos:&mut usize)->Result<usize>{
        let i=*pos;if i>=self.cap{return Err("E_LIMIT: actual complete geometry event window exceeds signed token capacity".into());}
        self.tokens[i]=if i==0{START}else{self.targets[i-1]};self.targets[i]=code;*pos+=1;Ok(i)
    }
}
struct Head{w:usize,values:Vec<f32>,valid:Vec<f32>}
impl Head{
    fn new(t:usize,w:usize)->Self{Self{w,values:vec![0.;t*w],valid:vec![0.;t*w]}}
    fn observe(&mut self,event:usize,offset:usize,values:&[f32])->Result<()>{
        if offset.checked_add(values.len()).is_none_or(|n|n>self.w){return Err("E_SHAPE: geometry teaching head".into());}
        let at=event*self.w+offset;
        self.values[at..at+values.len()].copy_from_slice(values);
        self.valid[at..at+values.len()].fill(1.);Ok(())
    }
    fn put(self,name:&str,t:usize,fields:&mut serde_json::Map<String,Value>){
        fields.insert(name.into(),tensor(&[1,t,self.w],self.values));
        fields.insert(format!("{name}_valid"),tensor(&[1,t,self.w],self.valid));
    }
}

fn parent_map(nodes:&[Value])->Result<BTreeMap<usize,usize>>{
    let mut parents=BTreeMap::new();
    for (i,node) in nodes.iter().enumerate(){for child in rows(&node["children"])?{
        let child=index(child)?;
        if child>=nodes.len()||parents.insert(child,i).is_some(){return Err("E_TOPOLOGY: actual GLB node parent".into());}
    }}Ok(parents)
}

pub(crate) fn patch_policy(policy:&Value)->Result<Value>{
    let v=size(policy,"maximumVertices")?;let f=size(policy,"maximumFaces")?;
    let nodes=size(policy,"maximumNodes")?;let t=size(policy,"tokenCapacity")?;
    let j=size(policy,"jointCapacity")?;let brief=size(policy,"briefCapacity")?;
    if v<3||f==0||j==0||brief<2||t<7{return Err("E_LIMIT: actual geometry event tensor capacities".into());}
    let per_window=t.checked_sub(j.checked_add(4).ok_or("E_LIMIT: geometry event grammar")?)
        .ok_or("E_LIMIT: joint and event capacity")?/7;
    if per_window==0{return Err("E_LIMIT: one complete geometry face cannot fit signed event capacity".into());}
    Ok(json!({"maximumVertices":v,"maximumFaces":f.min(per_window),"maximumNodes":nodes,"maximumJoints":j}))
}

/// Partition capacity includes geometry events themselves, not just vertices
/// and triangles. A patch is a local component study, never the whole asset.
pub(crate) fn prepare(decoded:&Value,selection:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let v=size(policy,"maximumVertices")?;let t=size(policy,"tokenCapacity")?;
        let j=size(policy,"jointCapacity")?;let brief=size(policy,"briefCapacity")?;
        let patch_policy=patch_policy(policy)?;
        // Worst case: one skin event plus one vertex event per retained
        // vertex, face event per original triangle, material and three
        // structure events, plus at most j actual joint events.
        let width=(j as u64).checked_add(48).ok_or("E_LIMIT: geometry teacher width")?;
        b.reserve((t as u64).checked_mul(width).and_then(|n|n.checked_mul(36))
            .and_then(|n|n.checked_add((v as u64).checked_mul(96)?)).ok_or("E_LIMIT: geometry teacher workspace")?)?;
        let patch=super::owned_spatial_corpus_patch::extract(decoded,selection,&patch_policy,b,c)?;
        let positions=field(&patch,"positions")?;let normals=field(&patch,"normals")?;let uv=field(&patch,"texcoords")?;
        let pos_valid=field(&patch,"positionValid")?;let norm_valid=field(&patch,"normalValid")?;let uv_valid=field(&patch,"texcoordValid")?;
        let faces=field(&patch,"topology")?;let valid_faces=field(&patch,"faceValid")?;
        let actual_v=pos_valid.iter().filter(|x|x.as_f64()==Some(1.)).count();
        let actual_f=valid_faces.iter().filter(|x|x.as_f64()==Some(1.)).count();
        let node_no=index(&patch["source"]["node"])?;let part_no=index(&patch["source"]["primitive"])?;
        let nodes=rows(&decoded["nodes"])?;let node=nodes.get(node_no).ok_or("E_INTEGRITY: actual source node")?;
        let mesh=index(&node["mesh"])?;
        let part=rows(&decoded["parts"])?.iter().find(|p|p["mesh"].as_u64()==Some(mesh as u64)&&p["primitive"].as_u64()==Some(part_no as u64))
            .ok_or("E_INTEGRITY: actual selected source primitive")?;
        let mut stream=Stream::new(t);let mut cursor=0;
        let mut coords=Head::new(t,3);let mut normal=Head::new(t,3);let mut tex=Head::new(t,2);
        let mut material=Head::new(t,12);let mut joints=Head::new(t,16);let mut skin=Head::new(t,j);
        let mut vertex_target=vec![-100i64;t*3];let mut parent_target=vec![-100i64;t];
        let mut joint_bank=vec![0f32;j*3];
        let mut joint_order=Vec::new();let mut original_joint_order=Vec::new();
        let mut mapped_skin:Option<Vec<Vec<f32>>>=None;
        let mut compact_bind=None;
        if let Some(skin_no)=node["skin"].as_u64(){
            let source_skin=rows(&decoded["skins"])?.get(usize::try_from(skin_no)?).ok_or("E_INTEGRITY: actual source skin")?;
            original_joint_order=rows(&source_skin["joints"])?.iter().map(index).collect::<Result<_>>()?;
            if original_joint_order.len()>j&&selection["role"]=="rigged"{
                // This was formerly an entirely ineligible ordinary model.
                // Reuse the exact bind-surface compiler for a local palette;
                // never truncate a weight or fabricate the missing joints.
                let compact=crate::owned_spatial_corpus_surface::rig::prepare(decoded,&patch,j,b,c)?;
                joint_order=rows(&compact["receipt"]["originalJointNodeOrdinals"])?.iter().map(index).collect::<Result<Vec<_>>>()?;
                let catalogue=rows(&compact["joints"])?;
                if catalogue.is_empty()||catalogue.len()!=joint_order.len()||catalogue.len()>j{
                    return Err("E_INTEGRITY: actual compact original geometry event palette".into());
                }
                for (ordinal,source) in catalogue.iter().enumerate(){
                    let at=stream.event(JOINT,&mut cursor)?;
                    let position=floats(&source["translation"],3)?;
                    joint_bank[3*ordinal..3*ordinal+3].copy_from_slice(&position);
                    joints.observe(at,0,&position)?;
                    joints.observe(at,3,&floats(&source["rotation"],4)?)?;
                    let scale=floats(&source["scale"],3)?;
                    if scale.iter().all(|v|*v>0.){joints.observe(at,7,&scale.iter().map(|v|v.ln()).collect::<Vec<_>>())?;}
                    if let Some(parent)=source["parent"].as_u64(){
                        if parent>=ordinal as u64{return Err("E_INTEGRITY: actual compact original joint parent".into());}
                        parent_target[at]=parent as i64;joints.observe(at,15,&[-1.])?;
                    }else{joints.observe(at,15,&[1.])?;}
                }
                let ids=rows(&compact["joint_indices"])?;let weights=rows(&compact["weights"])?;
                if ids.len()!=actual_v||weights.len()!=actual_v{return Err("E_INTEGRITY: actual compact original vertex palette".into());}
                let mut mapped=Vec::new();
                for (ids,weights) in ids.iter().zip(weights){
                    let ids=rows(ids)?;let values=rows(weights)?;
                    if ids.len()!=values.len(){return Err("E_INTEGRITY: actual compact original joint weights".into());}
                    let mut data=vec![0f32;j];
                    for (id,w)in ids.iter().zip(values){
                        let k=index(id)?;if k>=joint_order.len(){return Err("E_INTEGRITY: actual compact event joint reference".into());}
                        data[k]=n(w)?;
                    }
                    mapped.push(data);
                }
                mapped_skin=Some(mapped);compact_bind=Some(compact["receipt"].clone());
            }else if !original_joint_order.is_empty()&&original_joint_order.len()<=j {
                let parents=parent_map(nodes)?;
                let set:BTreeSet<_>=original_joint_order.iter().copied().collect();
                if set.len()!=original_joint_order.len()||set.iter().any(|id|*id>=nodes.len()){
                    return Err("E_INTEGRITY: actual unique joint bank".into());
                }
                // Topological ordering preserves direct authored parent
                // identity. A skipped intermediary is retained in the source;
                // do not claim its local transform is a joint-relative TRS.
                let mut pending=set.clone();
                while !pending.is_empty(){
                    b.charge(pending.len() as u64,c)?;
                    let next=pending.iter().copied().find(|id|parents.get(id).is_none_or(|p|!pending.contains(p)))
                        .ok_or("E_TOPOLOGY: actual joint hierarchy")?;
                    pending.remove(&next);joint_order.push(next);
                }
                let multiple=part["jointSets"].as_object().ok_or("E_SHAPE: actual original skin index banks")?;
                let weights=part["weightSets"].as_object().ok_or("E_SHAPE: actual original skin weight banks")?;
                if !multiple.is_empty()&&multiple.keys().eq(weights.keys()){
                    let lookup:BTreeMap<_,_>=joint_order.iter().enumerate().map(|(i,id)|(*id,i)).collect();
                    let mut data=Vec::new();
                    for original in rows(&patch["source"]["originalVertexOrdinals"])? {
                        b.charge(joint_order.len() as u64+1,c)?;
                        let original=index(original)?;let mut row=vec![0f32;j];
                        for (set,indices) in multiple{
                            let ids=rows(indices)?.get(original).ok_or("E_SHAPE: original joint accessor extent")?;
                            let ws=rows(&weights[set])?.get(original).ok_or("E_SHAPE: original weight accessor extent")?;
                            let (ids,ws)=(rows(ids)?,rows(ws)?);
                            if ids.len()!=ws.len(){return Err("E_SHAPE: actual skin pairing".into());}
                            for (a,w) in ids.iter().zip(ws){let w=n(w)?;if w<0.||w>1.{return Err("E_NUMERIC: actual skin weight".into());}
                                let id=original_joint_order.get(index(a)?).ok_or("E_INTEGRITY: actual original joint index")?;
                                row[*lookup.get(id).ok_or("E_INTEGRITY: actual remapped joint index")?]+=w;
                            }
                        }
                        let sum: f32=row.iter().sum();if !(0.999..=1.001).contains(&sum){return Err("E_EVIDENCE: original skin weights do not establish normalized support".into());}
                        for w in &mut row{*w/=sum;}data.push(row);
                    }
                    mapped_skin=Some(data);
                }
                for (ordinal,id) in joint_order.iter().enumerate(){
                    let at=stream.event(JOINT,&mut cursor)?;
                    let source=&nodes[*id];let parent=parents.get(id);
                    let direct=parent.and_then(|id|joint_order.iter().position(|v|v==id));
                    let position=floats(&source["translation"],3)?;
                    joint_bank[3*ordinal..3*ordinal+3].copy_from_slice(&position);
                    if parent.is_none()||direct.is_some(){
                        joints.observe(at,0,&position)?;
                        joints.observe(at,3,&floats(&source["rotation"],4)?)?;
                        let scale=floats(&source["scale"],3)?;
                        if scale.iter().all(|v|*v>0.){joints.observe(at,7,&scale.iter().map(|v|v.ln()).collect::<Vec<_>>())?;}
                        joints.observe(at,15,&[if direct.is_some(){-1.}else{1.}])?;
                        if let Some(p)=direct{parent_target[at]=p as i64;}
                    }
                    // Ordinary GLB does not specify joint motion axes/limits.
                    // Leave 10..15 unobserved, rather than invent constraints.
                }
            }
        }
        let default_material=json!({});
        let material_row=if let Some(i)=part["material"].as_u64(){
            decoded["document"]["materials"].get(usize::try_from(i)?).ok_or("E_INTEGRITY: actual primitive material index")?
        }else{&default_material};
        {
            let at=stream.event(MATERIAL,&mut cursor)?;
            // The glTF default material is defined even without an explicit
            // material index. Native-only controls remain unobserved.
            let p=&material_row["pbrMetallicRoughness"];
            let color=if p["baseColorFactor"].is_null(){vec![1.;4]}else{floats(&p["baseColorFactor"],4)?};
            let metallic=if p["metallicFactor"].is_null(){1.}else{n(&p["metallicFactor"])?};
            let roughness=if p["roughnessFactor"].is_null(){1.}else{n(&p["roughnessFactor"])?};
            let actual=color.into_iter().chain([metallic,roughness]).map(logit).collect::<Result<Vec<_>>>()?;
            material.observe(at,0,&actual)?;
        }
        stream.event(PART,&mut cursor)?;
        for i in 0..actual_v{
            b.charge(32,c)?;
            let at=stream.event(VERTEX,&mut cursor)?;
            coords.observe(at,0,&positions[3*i..3*i+3].iter().map(n).collect::<Result<Vec<_>>>()?)?;
            if norm_valid[i].as_f64()==Some(1.){normal.observe(at,0,&normals[3*i..3*i+3].iter().map(n).collect::<Result<Vec<_>>>()?)?;}
            if uv_valid[i].as_f64()==Some(1.){tex.observe(at,0,&uv[2*i..2*i+2].iter().map(n).collect::<Result<Vec<_>>>()?)?;}
        }
        for i in 0..actual_f{
            b.charge(8,c)?;
            let at=stream.event(FACE,&mut cursor)?;
            for k in 0..3{let id=index(&faces[3*i+k])?;if id>=actual_v{return Err("E_INTEGRITY: original face pointer".into());}
                vertex_target[3*at+k]=id as i64;}
        }
        if let Some(weights)=mapped_skin{
            for row in weights{let pos=stream.event(SKIN,&mut cursor)?;skin.observe(pos,0,&row[..joint_order.len()])?;}
        }
        stream.event(CLOSE,&mut cursor)?;stream.event(END,&mut cursor)?;
        let mut brief_tokens=vec![0i64;brief];brief_tokens[0]=START;
        // Byte-level base vocabulary; the signed model may additionally use
        // learned merges. Unknown names produce no invented semantic brief.
        let label=node["name"].as_str().or_else(||decoded["document"]["meshes"].get(mesh).and_then(|v|v["name"].as_str())).unwrap_or("");
        let mut used=1usize;
        for ch in label.chars(){let mut utf=[0;4];let bytes=ch.encode_utf8(&mut utf).as_bytes();if used+bytes.len()>=brief{break;}
            for byte in bytes{brief_tokens[used]=8+*byte as i64;used+=1;}}
        brief_tokens[used]=END;
        let mut fields=serde_json::Map::new();
        fields.insert("brief_tokens".into(),integers(&[1,brief],brief_tokens));
        fields.insert("tokens".into(),integers(&[1,t],stream.tokens));
        fields.insert("targets".into(),integers(&[1,t],stream.targets));
        fields.insert("vertices".into(),tensor(&[1,v,3],positions.iter().map(n).collect::<Result<_>>()?));
        fields.insert("joints".into(),tensor(&[1,j,3],joint_bank));
        fields.insert("vertex_target".into(),integers(&[1,t,3],vertex_target));
        fields.insert("joint_parent_target".into(),integers(&[1,t],parent_target));
        for (name,head) in [("coordinates",coords),("normals",normal),("uv",tex),("material",material),("joint",joints),("skin_weights",skin)]{head.put(name,t,&mut fields);}
        let mut support=serde_json::Map::new();
        for (key,value) in &fields{if key.ends_with("_valid"){
            support.insert(key.clone(),json!(rows(&value["values"])?.iter().filter(|v|v.as_f64()==Some(1.)).count()));
        }}
        let mut result=json!({"fields":fields,"source":{"schema":"asterion.e03-original-geometry-events/1","patch":patch["source"],
            "eventGrammar":"asterion.geometry-events/1","originalJointOrder":original_joint_order,"eventJointOrder":joint_order,
            "eventCount":cursor,"observedSupport":support,"originalMaterialIndex":part["material"],"localComponentWindow":true,"materialTransform":"bounded-logit-of-actual-gltf-pbr-factors",
            "unknownAxisAndLimitsMasked":true,"sourceUnmodified":true,"claimsCanonicalTruth":false}});
        if let Some(bind)=compact_bind{result["source"]["compactRigBind"]=bind;}
        Ok(result)
    }).and_then(|out|{let bytes=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.reserve(bytes)?;Ok(out)})
}

#[cfg(test)]
mod tests{
    use super::*;
    fn scene(rigged:bool)->Value{
        let m=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]);
        let mut scene=json!({"sourceSha256":"a".repeat(64),"document":{"scene":0,"scenes":[{"nodes":[0]}],
            "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.25,0.5,0.75,1.],"metallicFactor":0.,"roughnessFactor":0.5}}]},
            "nodes":[{"index":0,"name":"surface","matrixLayout":"column-major","mesh":0,"children":[],"matrix":m}],
            "parts":[{"mesh":0,"primitive":0,"mode":"Triangles","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[1.,1.,0.]],
                "indices":[0,1,2,1,3,2],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],
                "uv":[[0.,0.],[1.,0.],[0.,1.],[1.,1.]],"morphTargets":[],"material":0}]});
        if rigged{
            scene["nodes"][0]["skin"]=json!(0);scene["nodes"][0]["children"]=json!([1]);
            scene["nodes"].as_array_mut().unwrap().extend([
                json!({"index":1,"matrixLayout":"column-major","matrix":m,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"children":[2]}),
                json!({"index":2,"matrixLayout":"column-major","matrix":m,"translation":[0.,1.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"children":[]})]);
            scene["skins"]=json!([{"joints":[2,1]}]);
            scene["parts"][0]["jointSets"]=json!({"0":[[0,1,0,0],[1,0,0,0],[0,1,0,0],[1,0,0,0]]});
            scene["parts"][0]["weightSets"]=json!({"0":[[0.75,0.25,0.,0.],[0.8,0.2,0.,0.],[0.5,0.5,0.,0.],[0.5,0.5,0.,0.]]});
        }scene
    }
    fn select(i:u64)->Value{json!({"schema":"asterion.original-spatial-patch-auto/1","window":i})}
    fn policy()->Value{json!({"maximumVertices":3,"maximumFaces":2,"maximumNodes":16,"tokenCapacity":32,"jointCapacity":4,"briefCapacity":16})}
    fn get<'a>(v:&'a Value,k:&str)->&'a Value{&v["fields"][k]["values"]}
    #[test]fn role_windows_do_not_rotate_into_another_training_role(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let rig=scene(true);let flat=scene(false);
        let mut selection=select(0);selection["role"]=json!("rigged");
        assert!(prepare(&flat,&selection,&policy(),&mut b,&c).is_err());
        let first=prepare(&rig,&selection,&policy(),&mut b,&c).unwrap();
        assert_eq!(first["source"]["patch"]["automaticWindow"]["curriculumRole"],"rigged");
        selection["window"]=json!(19);let again=prepare(&rig,&selection,&policy(),&mut b,&c).unwrap();
        assert_eq!(again["source"]["patch"]["automaticWindow"]["count"],2);
        selection["role"]=json!("static-uv");assert!(prepare(&rig,&selection,&policy(),&mut b,&c).is_err());
        assert!(prepare(&flat,&selection,&policy(),&mut b,&c).is_ok());
    }
    #[test]fn exact_teacher_events_and_original_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let source=scene(false);
        let a=prepare(&source,&select(0),&policy(),&mut b,&c).unwrap();
        let z=prepare(&source,&select(1),&policy(),&mut b,&c).unwrap();
        assert_eq!(&get(&a,"targets").as_array().unwrap()[..8],&[json!(MATERIAL),json!(PART),json!(VERTEX),json!(VERTEX),json!(VERTEX),json!(FACE),json!(CLOSE),json!(END)]);
        assert_eq!(&get(&a,"tokens").as_array().unwrap()[..8],&[json!(START),json!(MATERIAL),json!(PART),json!(VERTEX),json!(VERTEX),json!(VERTEX),json!(FACE),json!(CLOSE)]);
        assert_eq!(&get(&a,"vertex_target").as_array().unwrap()[15..18],&[json!(0),json!(1),json!(2)]);
        assert_eq!(a["source"]["observedSupport"]["skin_weights_valid"],0);
        assert_eq!(a["source"]["observedSupport"]["uv_valid"],6);
        assert_ne!(get(&a,"vertices"),get(&z,"vertices"));
        assert_eq!(source,scene(false));
        assert_eq!(a["source"]["patch"]["automaticWindow"]["count"],2);
    }
    #[test]fn oversized_original_rig_teaches_exact_local_ancestors_and_all_positive_weights(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let mut source=scene(true);
        let matrix=source["nodes"][0]["matrix"].clone();
        source["nodes"][0]["children"]=json!([1,3,4,5]);
        for i in 3..6{source["nodes"].as_array_mut().unwrap().push(json!({
            "index":i,"matrixLayout":"column-major","matrix":matrix,"translation":[0.,0.,0.],
            "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"children":[]
        }));}
        let identity=json!([1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.]);
        let child=json!([1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.,-1.,0.,1.]);
        source["skins"][0]=json!({"joints":[2,1,3,4,5],"matrixLayout":"column-major",
            "inverseBindMatrices":[child,identity.clone(),identity.clone(),identity.clone(),identity]});
        let mut selection=select(0);selection["role"]=json!("rigged");
        let a=prepare(&source,&selection,&policy(),&mut b,&c).unwrap();
        assert_eq!(a["source"]["originalJointOrder"],json!([2,1,3,4,5]));
        assert_eq!(a["source"]["eventJointOrder"],json!([1,2]));
        assert_eq!(a["source"]["compactRigBind"]["originalJointNodeOrdinals"],json!([1,2]));
        assert_eq!(a["source"]["compactRigBind"]["currentRenderedPoseClaimed"],false);
        assert_eq!(get(&a,"joint_parent_target")[1],0);
        let events=get(&a,"targets").as_array().unwrap();let at=events.iter().position(|v|v==SKIN).unwrap();
        assert_eq!(&get(&a,"skin_weights").as_array().unwrap()[4*at..4*at+2],&[json!(0.25),json!(0.75)]);
        assert_eq!(a["source"]["patch"]["automaticWindow"]["count"],2);
    }
    #[test]fn rig_parent_and_weights_are_remapped_without_invented_limits(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<29);
        let a=prepare(&scene(true),&select(0),&policy(),&mut b,&c).unwrap();
        assert_eq!(a["source"]["eventJointOrder"],json!([1,2]));
        // First joint parent is a mesh node, not an authored joint parent;
        // it must not be assigned a fictitious local joint constraint.
        assert_eq!(get(&a,"joint_parent_target")[0],-100);
        assert_eq!(get(&a,"joint_parent_target")[1],0);
        for event in [0,1]{for i in 10..15{assert_eq!(get(&a,"joint_valid")[16*event+i],0.);}}
        let weights=get(&a,"skin_weights").as_array().unwrap();
        let events=get(&a,"targets").as_array().unwrap();
        let at=events.iter().position(|v|v==SKIN).unwrap();
        assert_eq!(&weights[4*at..4*at+2],&[json!(0.25),json!(0.75)]);
        assert_eq!(a["source"]["observedSupport"]["skin_weights_valid"],6);
    }
}
