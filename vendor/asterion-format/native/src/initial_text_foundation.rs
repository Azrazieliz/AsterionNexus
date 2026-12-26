//! Explicit fresh cross-profile numerical initialization for E07/E09.
//! No dependency is installed. Only the exact complete compatible intent
//! parameter book (with fresh target optimizer slots) is copied by
//! the existing authenticated private acquisition transport. All other
//! parameter books are independent, and transfer is not quality evidence.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

pub(super) const SCHEMA:&str="asterion.text-foundation-transfer/1";
const GRANT:&str="asterion.owner-text-foundation-grant/1";
fn arch(request:&Value)->&Value{&request["proposal"]["architecture"]}
pub(super) fn selected(request:&Value)->bool{request["authority"].get("textFoundationTransfer").is_some()||arch(request)["source"].get("textFoundationInitialization").is_some()}
fn pin(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))&&s.bytes().any(|c|c!=b'0'))}
fn pair(a:&Value,z:&Value)->bool{matches!((a.as_str(),z.as_str()),(Some("E07"),Some("E09"))|(Some("E09"),Some("E07")))}
fn full(q:&Value)->bool{arch(q)["source"]["purpose"]=="initial-owned-acquisition"&&q["profile"]==arch(q)["source"]["ownedArchitecture"]["profile"]&&matches!(q["profile"].as_str(),Some("E07"|"E09"))}
pub(super) fn authorize(request:&Value)->Result<()> {
    let grant=&request["authority"]["textFoundationTransfer"];
    if !full(request)||grant.as_object().is_none_or(|m|m.len()!=6)||grant["schema"]!=GRANT||
        !pair(&grant["sourceProfile"],&grant["targetProfile"])||grant["targetProfile"]!=request["profile"]||
        grant["job"].as_str().is_none_or(str::is_empty)||grant["job"]==request["job"]||!pin(&grant["requestSha256"])||!pin(&grant["checkpointSha256"])||
        arch(request)["source"]["textFoundationInitialization"]!=*grant||request["authority"].get("adapterFocus").is_some()||request["authority"].get("refinementFocus").is_some(){
        return Err("E_PERMISSION: separately owner-enrolled fresh cross-profile text foundation grant required".into())
    }
    let source=&arch(request)["source"];
    if ["componentWritingInitialization","componentWritingParent","componentCreatorParent","acousticInitialization","visualInitialization","nativeEvolution"].iter().any(|k|source.get(*k).is_some()){
        return Err("E_PERMISSION: competing inherited target origins".into())
    }Ok(())
}
fn name(k:&str)->bool{k.starts_with("parameter/intent.")}
fn roster(a:&Value)->Result<BTreeSet<String>>{
    let parameters=a["parameters"].as_object().ok_or("E_MODEL: actual text foundation parameter bank")?;
    let names=parameters.keys().filter(|n|name(n)).cloned().collect::<BTreeSet<_>>();
    if names.len()!=33||!names.contains("parameter/intent.tokens.weight"){return Err("E_INCOMPATIBLE: exact complete text foundation parameter roster".into())}
    Ok(names)
}
fn normalize_shape(value:&Value,n:u64)->Result<Value>{
    let a=value.as_array().ok_or("E_SHAPE: shared text foundation extent")?;
    let axis=match a.len(){2|3=>1,4=>3,_=>return Err("E_SHAPE: shared text foundation row layout".into())};
    if a[0]!=1||a[axis]!=n||a.len()==4&&(a[1]!=1||a[2]!=1){return Err("E_SHAPE: actual shared text foundation sequence axis".into())}
    let mut shape=value.clone();shape[axis]=json!("sequence");Ok(shape)
}
fn normalized_prefix(g:&Value,book:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let nodes=g["nodes"].as_array().ok_or("E_MODEL: text foundation graph nodes")?;
    let parameters=g["parameters"].as_object().ok_or("E_MODEL: text foundation graph parameter ports")?;
    let actual=parameters.keys().filter(|n|name(n)).cloned().collect::<BTreeSet<_>>();
    if &actual!=book||g["numerical_policy"]!="ordered-cpu-f64-accumulation-f32-storage/v1"||g["origin"]!="asterion-developed"{return Err("E_INCOMPATIBLE: actual shared semantic parameter incidence or numerical policy".into())}
    let start=nodes.iter().position(|row|row["op"]=="embedding"&&row["inputs"][1]=="parameter/intent.tokens.weight").ok_or("E_MODEL: actual foundation token embedding")?;
    let n=nodes[start]["shape"][1].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: foundation learned token extent")?;
    let input=nodes[start]["inputs"][0].as_str().ok_or("E_MODEL: actual foundation token edge")?;
    let extent=g["inputs"].get(input).map(|p|&p["shape"]).or_else(||nodes[..start].iter().find(|r|r["id"]==input).map(|r|&r["shape"]));
    if extent!=Some(&json!([1,n])){return Err("E_SHAPE: exact input token sequence layout".into())}
    // The independently recovered base is the four-layer absolute-position
    // encoder. Its final multiply applies the exact same input pad mask.
    let end=start.checked_add(63).filter(|v|*v<=nodes.len()).ok_or("E_MODEL: actual full text foundation prefix")?;
    let mut seen=BTreeMap::<String,usize>::new();let mut used=BTreeSet::new();let mut normalized=Vec::new();
    for (i,node) in nodes[start..end].iter().enumerate(){
        b.branch()?;let op=node["op"].as_str().ok_or("E_MODEL: actual shared text operator")?;
        if !matches!(op,"embedding"|"position_grid"|"add"|"not_equal"|"reshape"|"rms_norm"|"linear"|"attention"|"silu"|"mul"){return Err("E_INCOMPATIBLE: unsupported shared text operation".into())}
        let mut edges=Vec::new();for edge in node["inputs"].as_array().ok_or("E_MODEL: actual shared text operands")?{
            let edge=edge.as_str().ok_or("E_TYPE: exact text operand")?;
            if edge==input{edges.push(json!("tokens"));}
            else if book.contains(edge){used.insert(edge.to_owned());edges.push(json!(edge));}
            else if let Some(prior)=seen.get(edge){edges.push(json!(["node",prior]));}
            else{return Err("E_INCOMPATIBLE: foundation relies on foreign learned or contextual state".into())}
        }
        let mut attrs=node["attrs"].clone();
        if op=="position_grid"{if attrs["spatial"]!=json!([n]){return Err("E_SHAPE: nonidentical absolute one-dimensional positions".into())}attrs["spatial"]=json!(["sequence"]);}
        if matches!(op,"position_grid"|"reshape"){attrs["shape"]=normalize_shape(&attrs["shape"],n)?;}
        if op=="attention"&&attrs!=json!({"heads":8,"causal":false}){return Err("E_INCOMPATIBLE: actual shared attention semantics".into())}
        let id=node["id"].as_str().ok_or("E_MODEL: shared text node identity")?;
        if seen.insert(id.to_owned(),i).is_some(){return Err("E_CONFLICT: repeated text foundation node".into())}
        normalized.push(json!({"op":op,"inputs":edges,"attrs":attrs,"shape":normalize_shape(&node["shape"],n)?}));
    }
    if used!=*book||normalized.iter().filter(|r|r["op"]=="attention").count()!=4||normalized.last().is_none_or(|r|r["op"]!="mul")||
        nodes[..start].iter().chain(&nodes[end..]).any(|r|r["inputs"].as_array().is_some_and(|a|a.iter().any(|v|v.as_str().is_some_and(name)))){
        return Err("E_INCOMPATIBLE: independently complete shared learned foundation".into())
    }
    if g["entry"]=="intent"&&(start!=0||end!=nodes.len()||g["outputs"]["context"]!=nodes[end-1]["id"]){return Err("E_INCOMPATIBLE: actual serving encoder output path".into())}
    Ok(json!(normalized))
}
fn topology(q:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,Value)> {
    if !full(q){return Err("E_INCOMPATIBLE: full independent E07 or E09 acquisition required".into())}
    let a=arch(q);let book=roster(a)?;let spec=&a["source"]["ownedArchitecture"];
    let width=spec["context_width"].as_u64().filter(|w|matches!(w,512|768|1024)).ok_or("E_INCOMPATIBLE: exact learned text foundation width")?;
    let tokenizer=&a["source"]["ownedAssets"]["tokenizer"];
    if spec["vocabulary"]!=264||tokenizer["merges"]!=json!([])||a["parameters"]["parameter/intent.tokens.weight"]["shape"]!=json!([264,width]){
        return Err("E_INCOMPATIBLE: exact literal byte token identities required".into())
    }
    let graphs=a["programs"].as_object().ok_or("E_MODEL: actual text foundation graph roster")?;
    let mut common=None;let mut mirrors=BTreeSet::new();
    for (key,g) in graphs{
        b.branch()?;
        if !g["parameters"].as_object().is_some_and(|m|m.keys().any(|n|name(n))){continue}
        for param in &book{let edge=&g["parameters"][param];let canonical=&a["parameters"][param];
            if edge["shape"]!=canonical["shape"]||edge["dtype"]!=canonical["dtype"]||edge["owned_name"].as_str()!=param.strip_prefix("parameter/"){
                return Err("E_INTEGRITY: actual graph descriptor differs from canonical foundation book".into())}}
        let normalized=normalized_prefix(g,&book,b)?;
        if common.as_ref().is_some_and(|p|p!=&normalized){return Err("E_INCOMPATIBLE: actual training and serving foundation mirrors differ".into())}
        common=Some(normalized);mirrors.insert(key.as_str());
    }
    let required=if q["profile"]=="E07"{BTreeSet::from(["discourse-plan","discourse-revision","document-revision","duplex-semantic-parser","language-realization","request-encoder","semantic-entailment","semantic-repair"])}
        else{BTreeSet::from(["architecture-synthesis","native-construction","operator-induction","source-audio","source-geometry","source-image","source-text","source-video"])};
    if mirrors!=required{return Err("E_INCOMPATIBLE: complete independent acquired foundation consumers required".into())}
    let parameters=book.iter().map(|n|(n.clone(),a["parameters"][n].clone())).collect::<BTreeMap<_,_>>();
    Ok((book,json!({"width":width,"literalTokenizer":{"bos":1,"eos":2,"pad":0,"byteOffset":8,"merges":[]},"parameterBook":parameters,
        "normalizedPrefix":common.ok_or("E_MODEL: actual text foundation topology")?,"positionSemantics":"absolute-1d-sinusoid","numericalPolicy":"ordered-cpu-f64-accumulation-f32-storage/v1"})))
}
pub(super) fn transfer(source:&Value,target:&Value,parent_pin:&Value,b:&mut Budget<'_>)->Result<(Value,BTreeSet<String>,BTreeSet<String>)>{
    authorize(target)?;
    let grant=&target["authority"]["textFoundationTransfer"];
    if !pair(&source["profile"],&target["profile"])||grant["sourceProfile"]!=source["profile"]||grant["job"]!=source["job"]||
        ["job","requestSha256","checkpointSha256"].iter().any(|k|grant[*k]!=parent_pin[*k]){return Err("E_PERMISSION: exact signed cross-profile text foundation parent".into())}
    let (keys,a)=topology(source,b)?;let (target_keys,z)=topology(target,b)?;
    if keys!=target_keys||a!=z{return Err("E_INCOMPATIBLE: semantically different shared text representation".into())}
    let fresh=arch(target)["parameters"].as_object().unwrap().keys().filter(|n|!keys.contains(*n)).cloned().collect::<BTreeSet<_>>();
    let discarded=arch(source)["parameters"].as_object().unwrap().keys().filter(|n|!keys.contains(*n)).cloned().collect::<BTreeSet<_>>();
    if fresh.is_empty()||discarded.is_empty(){return Err("E_INCOMPATIBLE: independent target-specific learned architecture required".into())}
    let topology=operative::digest_metered("cross-profile-text-foundation-topology/1",&z,&mut |n|b.charge(n,0))?;
    Ok((json!({"schema":SCHEMA,"source":grant,"topologySha256":topology,"transferred":keys,"fresh":fresh,
        "newLearnedParameters":fresh.len(),"qualityEvaluated":false,"targetOptimizer":"fresh-target-moments/1","dependencyInstalled":false}),fresh,discarded))
}
// Signed continuation/finalization checks the exact target roster and pin;
// the metered parent admission reconstructs the full normalized topology on
// every actual advance (including resume), and the native signed checkpoint
// cannot replace that recorded receipt with another.
pub(super) fn check_record_roster(record:&Value,target:&Value)->Result<BTreeSet<String>>{
    authorize(target)?;let keys=roster(arch(target))?;
    let fresh=arch(target)["parameters"].as_object().unwrap().keys().filter(|n|!keys.contains(*n)).cloned().collect::<BTreeSet<_>>();
    if fresh.is_empty()||!pin(&record["topologySha256"])||record!=&json!({"schema":SCHEMA,"source":target["authority"]["textFoundationTransfer"],"topologySha256":record["topologySha256"],"transferred":keys,"fresh":fresh,
        "newLearnedParameters":fresh.len(),"qualityEvaluated":false,"targetOptimizer":"fresh-target-moments/1","dependencyInstalled":false}){return Err("E_INTEGRITY: exact cross-profile text foundation transfer roster".into())}Ok(fresh)
}
pub(super) fn check_record(record:&Value,target:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    authorize(target)?;let (keys,topology)=topology(target,b)?;let fresh=arch(target)["parameters"].as_object().unwrap().keys().filter(|n|!keys.contains(*n)).cloned().collect::<BTreeSet<_>>();
    let digest=operative::digest_metered("cross-profile-text-foundation-topology/1",&topology,&mut |n|b.charge(n,0))?;
    if record!=&json!({"schema":SCHEMA,"source":target["authority"]["textFoundationTransfer"],"topologySha256":digest,"transferred":keys,"fresh":fresh,
        "newLearnedParameters":fresh.len(),"qualityEvaluated":false,"targetOptimizer":"fresh-target-moments/1","dependencyInstalled":false}){return Err("E_INTEGRITY: exact cross-profile text foundation transfer receipt".into())}
    Ok(fresh)
}

#[cfg(test)]mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn actual(asset:&str,profile:&str,job:&str)->Result<Value>{
        let root=std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../app/src/main/assets/asterion");
        let mut template:Value=serde_json::from_slice(&std::fs::read(root.join(asset))?)?;
        template["architecture"]["source"]["ownedAssets"]=json!({"tokenizer":{"merges":[]}});
        Ok(json!({"job":job,"profile":profile,"proposal":template,"authority":{}}))
    }
    fn grant(source:&Value,target:&mut Value)->Value{
        let pin=json!({"job":source["job"],"requestSha256":"a".repeat(64),"checkpointSha256":"b".repeat(64)});
        let value=json!({"schema":GRANT,"sourceProfile":source["profile"],"targetProfile":target["profile"],"job":pin["job"],"requestSha256":pin["requestSha256"],"checkpointSha256":pin["checkpointSha256"]});
        target["authority"]["textFoundationTransfer"]=value.clone();target["proposal"]["architecture"]["source"]["textFoundationInitialization"]=value;pin
    }
    #[test]fn exact_actual_text_foundation_pairs_and_adverse_attention_tokenizer()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:100_000_000,memory_bytes:128<<20,branches:100_000,..operative::Limits::default()},&cancel);
        for (writing,creator)in [("writing-graphs-v4.json","creator-graphs-v6.json"),("writing-graphs-v5.json","creator-graphs-v7.json"),("writing-graphs-v6.json","creator-graphs-v8.json"),("writing-graphs-v6.json","creator-graphs-v9.json"),("writing-graphs-v7.json","creator-graphs-v10.json")]{
            let a=actual(writing,"E07","writing")?;let mut z=actual(creator,"E09","creator")?;let pin=grant(&a,&mut z);
            let (record,fresh,discarded)=transfer(&a,&z,&pin,&mut b)?;
            assert_eq!(record["transferred"].as_array().unwrap().len(),33);assert!(!fresh.is_empty()&&!discarded.is_empty());
            assert_eq!(check_record(&record,&z,&mut b)?,fresh);assert_eq!(check_record_roster(&record,&z)?,fresh);
            let mut bad=z.clone();bad["proposal"]["architecture"]["source"]["ownedAssets"]["tokenizer"]["merges"]=json!([[8,9]]);assert!(transfer(&a,&bad,&pin,&mut b).is_err());
            let graph=&mut z["proposal"]["architecture"]["programs"]["source-text"];let row=graph["nodes"].as_array_mut().unwrap().iter_mut().find(|r|r["op"]=="attention").unwrap();row["attrs"]["heads"]=json!(4);assert!(transfer(&a,&z,&pin,&mut b).is_err());
            let mut inverse=actual(writing,"E07","target-writing")?;let source=actual(creator,"E09","source-creator")?;let inverse_pin=grant(&source,&mut inverse);
            assert!(transfer(&source,&inverse,&inverse_pin,&mut b).is_ok());
        }Ok(())
    }
}
