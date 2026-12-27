//! Teach the ordinary E03 surface decoder from source-grounded natural
//! instructions, including lessons with no reference raster at all.
//! Coordinate and material facts are measured from the *exact target*,
//! not captions inferred about unknown or unselected geometry.
use super::*;
use crate::owned_inference::Budget;
const MARKER:&str="actual-authored-and-measured-surface-brief/7";

#[derive(Clone,Copy)]
struct Bounds { lo:[f64;3], hi:[f64;3] }
fn bounds(part:&Value,b:&mut Budget,c:&AtomicBool)->Result<Bounds>{
    let points=part["vertices"].as_array().filter(|r|!r.is_empty()).ok_or("E_SHAPE: actual brief surface points")?;
    let mut x=Bounds{lo:[f64::INFINITY;3],hi:[f64::NEG_INFINITY;3]};
    for p in points{
        b.charge(8,c)?;
        for a in 0..3{
            let v=p[a].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: actual brief surface coordinate")?;
            x.lo[a]=x.lo[a].min(v);x.hi[a]=x.hi[a].max(v);
        }
    }
    Ok(x)
}
fn plain(v:&Value,capacity:usize)->Option<String>{
    let s=v.as_str()?;
    if s.len()>capacity{return None;}
    // Keep authored name/description intact (apart from display whitespace).
    // Never cut a word or interpret an arbitrary metadata field as a name.
    let s=s.split_whitespace().collect::<Vec<_>>().join(" ");
    (!s.is_empty()).then_some(s)
}
fn add_unique(clauses:&mut Vec<String>,v:String){if !clauses.contains(&v){clauses.push(v);}}
fn color(v:&Value)->Option<&'static str>{
    // Only describe the explicitly observed base-color factor. Texture
    // appearance is not inferred from this parameter.
    let [r,g,b]=[v[0].as_f64()?,v[1].as_f64()?,v[2].as_f64()?];
    if [r,g,b].iter().any(|v|!v.is_finite()||!(0.0..=1.0).contains(v)){return None;}
    let max=r.max(g).max(b);let min=r.min(g).min(b);
    if max<=0.15{return Some("black");}
    if max-min<=0.10{return Some(if min>0.85{"white"} else {"gray"});}
    if r>g*1.35&&r>b*1.35{return Some("red");}
    if g>r*1.35&&g>b*1.35{return Some("green");}
    if b>r*1.35&&b>g*1.35{return Some("blue");}
    if r>0.5&&g>0.5&&b<r.min(g)*0.55{return Some("yellow");}
    None
}
fn describe(decoded:&Value,original:&Value,visit:u64,capacity:usize,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let source=&original["source"];let target=&source["surfaceJson"];
    let parts=target["components"].as_array().filter(|r|!r.is_empty()).ok_or("E_SHAPE: source brief target components")?;
    let assembly=&source["actualOriginalAssembly"];
    let whole=assembly["wholeOriginalStaticGeometryCovered"]==true;
    let scope=if whole{"complete assembly"}else if parts.len()>1{"surface assembly section"}else{"surface section"};
    let mut authored=Vec::new();let mut measured=Vec::new();
    let count=u64::try_from(parts.len())?;
    let scratch=count.checked_mul(count).and_then(|n|n.checked_mul(256))
        .and_then(|n|n.checked_add(count.checked_add(8)?.checked_mul((capacity as u64).checked_add(512)?)?))
        .ok_or("E_LIMIT: actual source brief workspace")?;
    b.reserve(scratch)?;
    let patch=|i:usize|if parts.len()>1{&assembly["componentPatches"][i]["source"]}else{&source["patch"]};
    let label=|i:usize|->Option<String>{
        let p=patch(i);let node=usize::try_from(p["node"].as_u64()?).ok()?;
        plain(&decoded["nodes"][node]["name"],capacity).or_else(||plain(&decoded["document"]["nodes"][node]["name"],capacity))
            .or_else(||{let m=usize::try_from(decoded["document"]["nodes"][node]["mesh"].as_u64()?).ok()?;plain(&decoded["document"]["meshes"][m]["name"],capacity)})
    };
    // Scene/global descriptions may describe unrelated content on a
    // partial target. Retain them only for the exact complete assembly.
    if whole{
        let doc=&decoded["document"];let scene=usize::try_from(doc["scene"].as_u64().unwrap_or(0))?;
        for x in [&doc["scenes"][scene]["name"],&doc["scenes"][scene]["extras"]["title"],
            &doc["scenes"][scene]["extras"]["description"],&doc["asset"]["extras"]["title"],&doc["asset"]["extras"]["description"]]{
            if let Some(v)=plain(x,capacity){add_unique(&mut authored,format!("{}.",v.trim_end_matches('.')));}
        }
    }
    let labels:Vec<_>=(0..parts.len()).map(label).collect();
    for (i,name) in labels.iter().enumerate(){
        if let Some(name)=name{add_unique(&mut authored,if parts.len()==1{format!("{}.",name.trim_end_matches('.'))}else{format!("Part {}: {}.",i+1,name.trim_end_matches('.'))});}
    }
    let mut boxes=Vec::with_capacity(parts.len());
    for p in parts{boxes.push(bounds(p,b,c)?);}
    let mut extent=boxes[0];for r in &boxes{for a in 0..3{extent.lo[a]=extent.lo[a].min(r.lo[a]);extent.hi[a]=extent.hi[a].max(r.hi[a]);}}
    let dimensions=std::array::from_fn::<_,3,_>(|a|extent.hi[a]-extent.lo[a]);let large=dimensions.iter().copied().fold(0.,f64::max);
    if large.is_finite()&&large>0.{
        let axes=["wide","tall","deep"];
        let mut ratios=vec![0,1,2];ratios.sort_by(|&a,&z|dimensions[z].total_cmp(&dimensions[a]).then(a.cmp(&z)));
        if dimensions[ratios[1]]*1.5<dimensions[ratios[0]]{measured.push(format!("Predominantly {}.",axes[ratios[0]]));}
        if dimensions[ratios[2]]*4.<large{measured.push(format!("Thin along {} axis.",["width","height","depth"][ratios[2]]));}
        measured.push(format!("Size {:.3} x {:.3} x {:.3} m.",dimensions[0],dimensions[1],dimensions[2]));
    }
    if parts.len()>1{measured.push(format!("{} editable parts.",parts.len()));}
    // Describe only actual axis-separated components; never infer
    // attachment, occlusion, contact, semantic function or object class.
    for i in 0..parts.len(){for j in i+1..parts.len(){
        b.charge(6,c)?;
        for a in 0..3{
            let orientation=if boxes[i].hi[a]<boxes[j].lo[a]{Some((i,j))}else if boxes[j].hi[a]<boxes[i].lo[a]{Some((j,i))}else{None};
            if let Some((lo,hi))=orientation{
                let relation=["left of","below","lower-Z than"][a];
                measured.push(format!("Part {} {} part {}.",lo+1,relation,hi+1));
            }
        }
    }}
    let requirements=target["surfaceConstruction"]["components"].as_array().ok_or("E_SHAPE: source brief topology")?;
    if requirements.iter().all(|r|r["boundaryLoops"].as_u64()==Some(0)){measured.push("Closed surfaces.".into());}
    else if requirements.iter().any(|r|r["boundaryLoops"].as_u64().is_some_and(|x|x>0)){measured.push("Open boundaries.".into());}
    if target["joints"].as_array().is_some_and(|x|!x.is_empty()) {measured.push("Editable skeletal rig.".into());}
    if parts.iter().any(|x|x["morphTargets"].as_array().is_some_and(|v|!v.is_empty())){measured.push("Editable morph shapes.".into());}
    for (i,p) in parts.iter().enumerate(){
        let Some(material)=p["material"].as_u64().and_then(|j|target["materials"].get(j as usize))else{continue;};
        let prefix=if parts.len()==1{"Surface".into()}else{format!("Part {}",i+1)};
        if let Some(v)=color(&material["base_color"]){measured.push(format!("{prefix} {v} base color."));}
        if let Some(v)=material["metallic"].as_f64(){if v>=0.85{measured.push(format!("{prefix} metallic."));}else if v<=0.15{measured.push(format!("{prefix} nonmetallic."));}}
        if let Some(v)=material["roughness"].as_f64(){if v>=0.85{measured.push(format!("{prefix} rough."));}else if v<=0.15{measured.push(format!("{prefix} smooth finish."));}}
    }
    let header=match visit%3{0=>format!("Create an editable {scope}."),1=>format!("Model a {scope}."),_=>format!("Build a {scope}.")};
    let mut text=header;let mut used=Vec::new();
    if text.len()+2>capacity{return Err("E_LIMIT: exact source brief header exceeds signed context".into());}
    // Each visit rotates real geometric clauses independently of raster
    // dropout; fit complete clauses within the existing byte tokenizer.
    // Authored and measured content both have a chance even at short contexts.
    if !measured.is_empty(){let count=measured.len();measured.rotate_left((visit as usize)%count);}
    let mut candidates=Vec::new();
    let (mut a,mut m)=(authored.iter(),measured.iter());
    loop{
        let x=a.next();let y=m.next();if x.is_none()&&y.is_none(){break;}
        if visit%2==0{if let Some(x)=x{candidates.push(("authored",x));}if let Some(y)=y{candidates.push(("measured",y));}}
        else{if let Some(y)=y{candidates.push(("measured",y));}if let Some(x)=x{candidates.push(("authored",x));}}
    }
    for (kind,s) in candidates{
        if text.len().checked_add(s.len()+3).is_some_and(|n|n<=capacity){
            text.push(' ');text.push_str(s);used.push(json!({"kind":kind,"clause":s}));
        }
    }
    let mut tokens=vec![0i64;capacity];tokens[0]=1;for(i,v)in text.bytes().enumerate(){tokens[i+1]=8+i64::from(v);}tokens[text.len()+1]=2;
    b.charge(capacity as u64,c)?;
    let result=(json!({"shape":[1,capacity],"dtype":"int64","values":tokens}),json!({"schema":MARKER,"instruction":text,
        "clauses":used,"scope":scope,"actualTargetDerived":true,"inferredObjectIdentity":false,"exactByteTokenizer":true}));
    b.release(scratch);Ok(result)
}
pub(super) fn apply(decoded:&Value,selection:&Value,original:&Value,fields:&mut Value,receipt:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if selection.get("sourceBriefCurriculum").is_none(){return Ok(());}
    if selection["sourceBriefCurriculum"]!=MARKER{return Err("E_TYPE: signed E03 source brief curriculum".into());}
    let cap=usize::try_from(fields["brief_tokens"]["shape"][1].as_u64().ok_or("E_SHAPE: signed source brief capacity")?)?;
    let visit=selection["window"].as_u64().ok_or("E_TYPE: signed source brief visit")?;
    let (replacement,witness)=describe(decoded,original,visit,cap,b,c)?;
    fields["brief_tokens"]=replacement;
    receipt["sourceBrief"]=witness;
    Ok(())
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_source_free_prompt_teaches_real_scope_relationships_and_materials()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(8<<20,1_000_000);
        let decoded=json!({"nodes":[{"name":"Étui"},{"name":"Couvercle"}],"document":{"scene":0,"scenes":[{"name":"Ensemble"}],"asset":{"extras":{"description":"Original box"}}}});
        let original=json!({"source":{"actualOriginalAssembly":{"wholeOriginalStaticGeometryCovered":true,"componentPatches":[{"source":{"node":0}},{"source":{"node":1}}]},
          "surfaceJson":{"components":[{"vertices":[[0.,0.,0.],[2.,0.,0.],[0.,0.,1.]],"material":0},{"vertices":[[0.,3.,0.],[2.,3.,0.],[0.,3.,1.]],"material":1}],
           "materials":[{"base_color":[1.,0.,0.,1.],"metallic":0.,"roughness":1.},{"base_color":[0.,0.,1.,1.],"metallic":1.,"roughness":0.}],
           "joints":[],"surfaceConstruction":{"components":[{"boundaryLoops":1},{"boundaryLoops":1}]}}}});
        let (tokens,receipt)=describe(&decoded,&original,0,512,&mut b,&c)?;
        let text=receipt["instruction"].as_str().unwrap();assert!(text.contains("Étui")&&text.contains("Couvercle")&&text.contains("Part 1 below part 2")&&text.contains("red base color")&&text.contains("Original box"));
        let v=tokens["values"].as_array().unwrap();assert_eq!(v[0],1);assert_eq!(v[text.len()+1],2);
        assert_eq!(v[1..1+text.len()].iter().map(|v|(v.as_i64().unwrap()-8)as u8).collect::<Vec<_>>(),text.as_bytes());
        let mut partial=original.clone();partial["source"]["actualOriginalAssembly"]["wholeOriginalStaticGeometryCovered"]=json!(false);
        let (_,receipt)=describe(&decoded,&partial,3,128,&mut b,&c)?;
        let text=receipt["instruction"].as_str().unwrap();assert!(!text.contains("Original box")&&!text.contains("Ensemble")&&text.contains("section"));
        assert!(text.len()+2<=128);
        Ok(())
    }
}
