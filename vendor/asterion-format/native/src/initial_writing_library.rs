//! Exact approved ordinary E07 Library continuation graphs. Each row is a
//! canonical serde_json SHA256 of the actual shipped graph/catalog/source,
//! not a declared size or an untrusted filename. All seven native Writer
//! editions can acquire adjacent original UTF-8 and transfer exact masters.
use super::*;
const BOUNDARIES:&str="db92c39b70b8861d2f9352dd33f5ba349c22ac380e2a804b31813a6dc863c89d";
// graph, parameters, limits, ownedArchitecture, parameterNames
const APPROVED:[(&str,&str,&str,&str,&str);7]=[
("40d9baf6679ba91ffbe0e7663abf3a543b05f2b762abd2dfdc0f08542fd91ffa","78fcd8dd8f982f7e2953f31ec5b6136f0b8b79844eeae7388ced86bc297cddf4","640446c1bc513a619e21375d0b51797af911b5754212f5116c4dd9945830308f","dbe0ba1174d3700bf3d46d3fd7478721e62d64d2aae50541e899811b100c5295","5400d3147d4aeafed2d6b92016775a5e3753975ddd330078ade109bc96a9e092"),
("a9ea62177f511ffc59a125f2df024d3f56f63e1b913bf3ad2be0abaf856b6add","820da326b09320d020f9724cc2c2ac537a2b69a7d416e18c98a06e952ab1de12","475cc055c2e1278593771b4904f1057a88848efd2ddaf9a36369ec9d93f6ada3","446c85fc59b0571f860340d92eca66eee8a2f2d68b85d1cc94f7b572c3a0ba83","193d37ddb514d538b1b2559351fe029c7d61e423b28d0edf89369cd534dfae38"),
("a57d6efc15403816a919d24fc09bca71558f6a584bc0823c29efba2e07579eb4","9a208d944fcb306bf2a0bf4c9ccf4797e4170655a3f60ef70098f820d713e3b9","153b5432173823864964bd8ea301b8e1651c104b2334f2fd95c7c84b374acc02","97e77df00e53c4fe3590f2d93ba0408f31086983a04ed92ef92843759929d612","77981425e22f6dd02b23804cf710b28be5f52fb814b247db7c4e51227a4d47f2"),
("9eae7a4bef34ecd076adfab5176dda590bad5ba4d08cf5d1f2350bb90595bc6a","628b6f5f6895e25ef205e20b8bc98f7487745d3b2ca3510126a0cc4ea9e78e91","67aa51bde07f4813a1667b94d3dc6439d4fc2cb30a7703c5dd2ff43ab6821a44","5598cd4ea42369dd0868572c549e8ee9916cd7cc60c324a6bfe504ab33ff2661","70b56d8236de63ea4a7e2dce358c617bfda9c289cb23ebe4e0e2a710d44cc016"),
("4fe45a0e6c2d9cbe1185fcd889a793001625a7626503a94d9b08b307564d835f","cf4dc38698256fe519bec84f79545b4fceb457f9fe27ba0d836f232d468466bc","e3f8fbee809ad035073304b44feea193ae94a06d1dd735a178c9539570218736","dc94b40a35a1a52578b5f1781618e27e6067f4c94166c87de4a56cd2c09bf5d5","c3ca3a30594535b22ace43f1b1af6846b29d6f359e235131603dfd46ac6e5c0b"),
("4528b590ae8f250e1d4bb6933362dfbf52dcb258117fdef9c797a9f141354172","f872c37f4f3b8e101e4feadf7623e634eac5e37e44d86c7d411b0bbcfe18cd70","8772b4136e039d7ebd6230b231b30e94303aff92fa9767b4705fdfb34d31c49b","1a01ec4b2ad955d80ae48770a1d3407aeb902975645fc4d075c4467b345cbcba","be3203f5cdabbcd6c43f05038169c70ec844d865e62fe0a0f4976bcbbff3e05a"),
("09d8bd73bedb8fb6755c0041fd9ae829af50ee435290d21d2b9d9f917d26a0d9","6e7eba3bf34e9c93a478d6505ef7c6c0c0516a63b2a6601a260cffbfef77a76f","a08def89c1f780e246d77b5630bc6ba773113e815735abe1134f66d5f4e5d925","9bce37c48e4b561150519121a8344ed7bcbaeb1fd100112ad24b61093de0d420","30fe3ad01f81ea1986ac2ec09057303ca7bcb6147c427c4507f1e64c4c9e882f")
];
fn digest(v:&Value)->Result<String>{Ok(format!("{:x}",Sha256::digest(serde_json::to_vec(v)?)))}
pub(super) fn topology(arch:&Value)->Result<usize>{
    let source=&arch["source"];
    if arch["programs"].as_object().is_none_or(|m|m.len()!=1)||digest(&arch["boundaries"])?!=BOUNDARIES{return Err("E_MODEL: exact Writing continuation boundaries".into())}
    let g=digest(&arch["programs"]["writing.library-continuation"])?;
    let Some((i,(_,parameters,limits,owned,names)))=APPROVED.iter().enumerate().find(|(_,r)|r.0==g)else{return Err("E_MODEL: approved native Writing continuation graph".into())};
    let actual_parameters=digest(&arch["parameters"])?;
    // The checked-in v7 shared parameter catalog is independently reproduced
    // byte-for-byte by export_nexus_writing_library.py and is an exact subset
    // of the full v7 target. Preserve the previously admitted signed catalog
    // as well; neither pin admits an arbitrary same-size replacement.
    let exact_parameters=actual_parameters==*parameters||
        (i==6&&actual_parameters=="fe8280c192e4cc8fa5466001c6fd8186ea7e1fbb7ea8566c7ae9f1732e91c43d");
    if !exact_parameters||digest(&arch["limits"])?!=*limits||
        digest(&source["ownedArchitecture"])?!=*owned||digest(&source["parameterNames"])?!=*names{
        return Err("E_MODEL: exact approved Writing continuation parameter/architecture roster".into())
    }
    Ok([50,148,260,372,484,596,652][i])
}
fn tokens<'a>(field:&'a Value,extent:usize,dtype:&str)->Result<&'a Vec<Value>>{
    if field["shape"]!=json!([1,extent])||field["dtype"]!=dtype{return Err("E_EVIDENCE: exact Writing tensor extent".into())}
    field["values"].as_array().filter(|v|v.len()==extent).ok_or_else(||"E_EVIDENCE: exact Writing tensor values".into())
}
fn decode(values:&[Value],n:usize,opening:bool)->Result<Vec<u8>>{
    let skip=usize::from(opening);
    if opening&&values.first().and_then(Value::as_i64)!=Some(1){return Err("E_EVIDENCE: Writing start token".into())}
    if n.checked_add(skip).is_none_or(|end|end>values.len()){return Err("E_EVIDENCE: Writing byte extent".into())}
    let mut bytes=Vec::with_capacity(n);
    for token in &values[skip..skip+n]{
        bytes.push(token.as_i64().filter(|i|(8..=263).contains(i)).map(|i|(i-8)as u8).ok_or("E_EVIDENCE: Writing byte token")?);
    }
    if values[skip+n..].iter().any(|v|v.as_i64()!=Some(0))||std::str::from_utf8(&bytes).is_err(){return Err("E_EVIDENCE: Writing UTF-8 or padding changed".into())}
    Ok(bytes)
}
pub(super) fn literals(windows:&[Value],samples:&[Value])->Result<()>{
    let mut previous=None::<(u64,u64,Vec<u8>)>;
    let mut projection=None;
    for(i,(row,sample))in windows.iter().zip(samples).enumerate(){
        let prefix=row["prefixStart"].as_u64().ok_or("E_EVIDENCE: exact Writing prefix start")?;
        let start=row["targetStart"].as_u64().ok_or("E_EVIDENCE: exact Writing target start")?;
        let end=row["targetEnd"].as_u64().ok_or("E_EVIDENCE: exact Writing target end")?;
        let opening=i==0&&prefix==0&&start==0&&row["openingOfWork"]==true;
        if (!(prefix<start)&&!opening)||(!opening&&row.get("openingOfWork").is_some())||start>=end{
            return Err("E_EVIDENCE: Writing source span ordering".into())
        }
        let plen=usize::try_from(start-prefix)?;let tlen=usize::try_from(end-start)?;
        let end_of_work=row["endOfWork"].as_bool().ok_or("E_EVIDENCE: exact Writing end-of-work state")?;
        if end_of_work&&i+1!=windows.len(){return Err("E_EVIDENCE: Writing terminal source followed by another window".into())}
        if projection.is_some_and(|p|p!=&row["projectionSha256"]){return Err("E_EVIDENCE: Writing original projection changed".into())}
        projection=Some(&row["projectionSha256"]);
        let f=&sample["fields"];
        let mut p=decode(tokens(&f["brief_tokens"],1024,"int32")?,plen,prefix==0)?;
        let t=decode(tokens(&f["tokens"],256,"int32")?,tlen,true)?;
        if row["prefixSha256"].as_str()!=Some(format!("{:x}",Sha256::digest(&p)).as_str())||row["targetSha256"].as_str()!=Some(format!("{:x}",Sha256::digest(&t)).as_str()){
            return Err("E_EVIDENCE: actual Writing tensor bytes differ from retained source span digests".into())
        }
        let target=tokens(&f["targets"],256,"f32le")?;
        for (i,v) in target.iter().enumerate(){
            let expected=if i<tlen{t[i]as i64+8}else if i==tlen&&end_of_work{2}else{-100};
            if v.as_i64()!=Some(expected){return Err("E_EVIDENCE: actual Writing teacher differs from exact literal target".into())}
        }
        if let Some((prior_start,prior_end,prior))=&previous{
            let a=prefix.max(*prior_start);let z=start.min(*prior_end);
            if *prior_end!=start||z<=a||p[(a-prefix)as usize..(z-prefix)as usize]!=prior[(a-prior_start)as usize..(z-prior_start)as usize]{
                return Err("E_EVIDENCE: Writing adjacent original spans are inconsistent".into())
            }
        }
        p.extend(t);previous=Some((prefix,end,p));
    }
    Ok(())
}
pub(super) fn transferred_count(source:&Value)->Result<usize>{
    let owned=&source["ownedArchitecture"];
    let wanted=digest(owned)?;
    APPROVED.iter().position(|r|r.3==wanted).map(|i|[50,148,260,372,484,596,652][i])
        .ok_or_else(||"E_MODEL: actual approved Writing base architecture".into())
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn all_actual_library_profiles_and_full_target_parameter_rosters_match()->Result<()>{
        let root=std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion");
        for (i,count) in [50,148,260,372,484,596,652].into_iter().enumerate(){
            let v=i+1;
            let source:Value=serde_json::from_slice(&std::fs::read(root.join(format!("writing-library-graphs-v{v}.json")))?)?;
            let full:Value=serde_json::from_slice(&std::fs::read(root.join(format!("writing-graphs-v{v}.json")))?)?;
            let architecture=&source["architecture"];
            assert_eq!(topology(architecture)?,count);assert_eq!(transferred_count(&full["architecture"]["source"])?,count);
            let target=full["architecture"]["parameters"].as_object().unwrap();
            assert!(architecture["parameters"].as_object().unwrap().iter().all(|(k,v)|target.get(k)==Some(v)));
            let mut changed=architecture.clone();changed["source"]["ownedArchitecture"]["depth"]=json!(99);
            assert!(topology(&changed).is_err());
            let mut changed=architecture.clone();
            let parameter=changed["parameters"].as_object_mut().unwrap().values_mut().next().unwrap();
            parameter["trainable"]=json!(!parameter["trainable"].as_bool().unwrap());
            assert!(topology(&changed).is_err());
        }Ok(())
    }
    #[test]fn actual_unicode_teacher_matches_retained_ranges_and_overlapping_original_bytes()->Result<()>{
        let hash=|v:&str|format!("{:x}",Sha256::digest(v.as_bytes()));
        let tensor=|s:&str,n:usize,bos:bool,teacher:bool,end:bool|{
            let mut values=Vec::<i64>::new();if bos{values.push(1)}values.extend(s.as_bytes().iter().map(|v|*v as i64+8));
            if teacher&&end{values.push(2)}values.resize(n,if teacher{-100}else{0});
            json!({"shape":[1,n],"dtype":if teacher{"f32le"}else{"int32"},"values":values})
        };
        let row=|p:&str,t:&str,end:bool|json!({"prefixStart":0,"targetStart":p.len(),"targetEnd":p.len()+t.len(),"projectionSha256":"a".repeat(64),
            "prefixSha256":hash(p),"targetSha256":hash(t),"endOfWork":end});
        let sample=|p:&str,t:&str,end:bool|json!({"fields":{"brief_tokens":tensor(p,1024,true,false,false),"tokens":tensor(t,256,true,false,false),
            "targets":tensor(t,256,false,true,end)}});
        let mut opening=row("","雪",false);opening["openingOfWork"]=json!(true);
        literals(&[opening.clone(),row("雪","岩",true)],&[sample("","雪",false),sample("雪","岩",true)])?;
        literals(&[json!({"prefixStart":0,"targetStart":0,"targetEnd":1,"projectionSha256":"a".repeat(64),
            "prefixSha256":hash(""),"targetSha256":hash("a"),"endOfWork":true,"openingOfWork":true})],&[sample("","a",true)])?;
        opening.as_object_mut().unwrap().remove("openingOfWork");
        assert!(literals(&[opening],&[sample("","雪",false)]).is_err());
        let windows=vec![row("雪","岩",false),row("雪岩","gate",true)];
        let mut samples=vec![sample("雪","岩",false),sample("雪岩","gate",true)];
        literals(&windows,&samples)?;
        samples[1]["fields"]["targets"]["values"][0]=json!(9);assert!(literals(&windows,&samples).is_err());
        assert!(literals(&[row("雪","岩",false),row("雪海","gate",true)],&[sample("雪","岩",false),sample("雪海","gate",true)]).is_err());Ok(())
    }
}
