//! Optional fresh E01/E02 encoder reuse. No source pixels, decoder, style,
//! flow, optimizer, semantic claims or runtime dependency cross profiles.
use super::*;
use std::collections::{BTreeMap,BTreeSet};

pub(super) const KEY:&str="visualFoundationTransfer";
pub(super) const GRANT:&str="asterion.owner-visual-foundation-grant/1";
pub(super) const RECEIPT:&str="asterion.visual-foundation-transfer/1";
const ROOT:&str="parameter/codec.encoder.";

fn pin(v:&Value)->bool{v.as_str().is_some_and(|s|Digest::from_str(s).is_ok()&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
pub(super) fn grant<'a>(request:&Value,configuration:&'a Value)->Result<Option<&'a Value>>{
    let Some(g)=configuration.get(KEY)else{
        if request.get(KEY).is_some(){return Err("E_PERMISSION: separately owner-enrolled visual foundation".into());}return Ok(None)
    };
    if request.get(KEY)!=Some(g)||g["schema"]!=GRANT||g.as_object().is_none_or(|m|m.len()!=11)||
        !matches!((g["sourceProfile"].as_str(),g["targetProfile"].as_str()),(Some("E01"),Some("E02"))|(Some("E02"),Some("E01")))||
        g["targetProfile"]!=request["derivative"]||request["mode"]!="original"||request.get("incrementalParent").is_some()||
        g["sourceTargetNamespace"]==request["namespace"]||g["holdoutPolicy"]!="persistent-related-work-partitions/1"||
        !["sourceRevision","requestDigest","acceptedCandidateSha256","acceptedCodec"].iter().all(|k|pin(&g[*k]))||
        g["job"].as_str().is_none_or(|s|s.is_empty()||s.len()>128||!s.bytes().all(|b|b.is_ascii_alphanumeric()||matches!(b,b'-'|b'_'))) {
        return Err("E_PERMISSION: exact fresh independent accepted visual encoder donor".into())
    }
    NamespaceId::from_str(operative::field(g,"sourceNamespace")?)?;
    NamespaceId::from_str(operative::field(g,"sourceTargetNamespace")?)?;
    Ok(Some(g))
}
/// Extract the actual connected source-encode cut, excluding decoder and
/// teacher tails. Match full numerical topology, channels, grid, padding,
/// operation order and canonical input/parameter incidences, not just shape.
fn detached(proposal:&Value)->Result<Value>{
    let a=&proposal["architecture"];let profile=operative::field(a,"profile")?;
    let role=match profile{"E01"=>"image-flow","E02"=>"realistic-image-flow",_=>return Err("E_INCOMPATIBLE: image executable profile".into())};
    let codec=&a["programs"]["codec"];let flow=&a["programs"][role];
    crate::owned_artwork_flow::encoder(codec,&flow["inputs"]["state"]["shape"])
}
fn topology(proposal:&Value,b:&mut Budget<'_>)->Result<(BTreeSet<String>,Value)>{
    let d=detached(proposal)?;let a=&proposal["architecture"];
    let book=d["parameters"].as_object().ok_or("E_MODEL: actual detached visual encoder")?;
    let declared=a["parameters"].as_object().ok_or("E_MODEL: exact visual parameter catalog")?;
    let names=book.keys().cloned().collect::<BTreeSet<_>>();
    if d["numerical_policy"]!="ordered-cpu-f64-accumulation-f32-storage/v1"||d["origin"]!="asterion-developed"||
        names.is_empty()||names!=declared.keys().filter(|n|n.starts_with(ROOT)).cloned().collect(){
        return Err("E_INCOMPATIBLE: complete independent visual encoder parameter roster".into())
    }
    let mut descriptors=BTreeMap::new();let mut uses=BTreeSet::new();
    for(name,wire)in book{
        b.branch()?;let actual=&declared[name];
        if wire["dtype"]!="f32le"||wire["dtype"]!=actual["dtype"]||wire["shape"]!=actual["shape"]||
            wire["owned_name"].as_str()!=name.strip_prefix("parameter/")||wire["trainable"]==false||actual["trainable"]==false{
            return Err("E_INCOMPATIBLE: actual shared visual trainable numerical descriptors".into())
        }
        let dimensions=crate::owned_inference::integers(&actual["shape"])?;
        crate::owned_inference::extent(&dimensions)?;
        descriptors.insert(name.clone(),json!({"dtype":"f32le","shape":dimensions}));
    }
    let rows=d["nodes"].as_array().ok_or("E_MODEL: actual detached visual encoder nodes")?;
    for row in rows{b.branch()?;for wire in row["inputs"].as_array().ok_or("E_MODEL: actual encoder wires")?{
        if let Some(name)=wire.as_str().filter(|n|n.starts_with(ROOT)){uses.insert(name.to_owned());}
    }}
    if uses!=names{return Err("E_INCOMPATIBLE: entire learned visual encoder must be computationally used".into())}
    Ok((names,json!({"inputs":d["inputs"],"outputs":d["outputs"],"nodes":rows,"parameters":descriptors,"numericalPolicy":d["numerical_policy"],
        "origin":d["origin"]})))
}
pub(super) fn compatible(source:&Value,target:&Value,b:&mut Budget<'_>)->Result<Option<(BTreeSet<String>,String)>>{
    let (a,x)=topology(source,b)?;let (z,y)=topology(target,b)?;
    if a!=z||x!=y{return Ok(None)}
    Ok(Some((a,operative::digest_metered("exact-image-encoder-transfer-topology/1",&x,&mut |n|b.charge(n,0))?)))
}
pub(super) fn donor_checkpoint(source:&Value,grant:&Value,names:&BTreeSet<String>,b:&mut Budget<'_>)->Result<Value>{
    let checkpoint=&source["acquisitionCheckpoint"];let actual=&source["candidate"]["architectureAcquisition"];
    if source["schema"]!="asterion.native-corpus-acquisition/1"||source["phase"]!="complete"||source["owner"]!=grant["sourceNamespace"]||
        source["baseline"]!=grant["sourceRevision"]||source["id"]!=grant["job"]||source["requestDigest"]!=grant["requestDigest"]||
        source["request"]["derivative"]!=grant["sourceProfile"]||source["request"]["namespace"]!=grant["sourceTargetNamespace"]||
        source["candidate"]["portableClosure"]!=true||source["candidate"]["namespace"]!=grant["sourceTargetNamespace"]||
        actual["nativeSteps"]!=checkpoint["step"]||actual["actualCompilerReceipt"].as_object().is_none()||
        checkpoint["sourceRevision"]!=grant["sourceRevision"]||checkpoint["step"].as_u64().is_none_or(|n|n==0)||
        source["acquisition"]["result"]["complete"]!=true{
        return Err("E_EVIDENCE: exact complete signed visual donor checkpoint".into())
    }
    let proposal=super::corpus_acquisition::effective_proposal(source);
    // Compare the actual acquired codec identity against the encoder
    // reopened from the accepted signed independent serving edition.
    let mut encoder=detached(proposal)?;
    for (name,row) in encoder["parameters"].as_object_mut().ok_or("E_MODEL: actual acquired donor encoder")?{
        row["acquisitionKey"]=json!(name);
    }
    let digest=crate::owned_artwork_corpus::subject_localizer::checkpoint_codec(&encoder,checkpoint,b)?;
    if grant["acceptedCodec"]!=digest{return Err("E_INTEGRITY: donor numerical encoder differs from accepted serving edition".into())}
    let mut tensors=serde_json::Map::new();
    for name in names{
        b.branch()?;let row=&checkpoint["parameters"][name];
        if row["acquisition"]["updates"].as_u64().is_none_or(|n|n==0)||row["acquisition"]["evidence"].as_array().is_none_or(Vec::is_empty)||
            row["acquisition"]["objectives"].as_array().is_none_or(Vec::is_empty)||row["tensor"]["dtype"]!="f32le"||
            row["tensor"]["shape"]!=proposal["architecture"]["parameters"][name]["shape"]||!pin(&row["tensor"]["sha256"]){
            return Err("E_EVIDENCE: actual acquired donor encoder master required".into())
        }
        tensors.insert(name.clone(),row["tensor"].clone());
    }
    Ok(Value::Object(tensors))
}
/// Copy or hardlink only authenticated immutable W bytes, with no inherited
/// Adam state. The target Work exclusively owns all its paths. Streaming
/// physical copies still use the resource grant and immutable span checks.
pub(super) fn copy_master(source:&Path,target:&super::learning_cycle::Work,tensor:&Value,footprint:&mut u64,b:&mut Budget<'_>)->Result<()> {
    let root=&target.root;let mut block=[0u8;65536];
    for reference in tensor["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: learned encoder span roster")?{
        b.branch()?;let from=super::acquisition_storage::span_path(source,reference)?;let to=super::acquisition_storage::span_path(root,reference)?;
        let n=reference["bytes"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: fixed donor span bytes")?;
        let actual=std::fs::symlink_metadata(&from)?;
        if !actual.file_type().is_file()||actual.len()!=n{return Err("E_INTEGRITY: visual donor span changed".into())}
        if to.exists(){let info=std::fs::symlink_metadata(&to)?;if !info.file_type().is_file()||info.len()!=n{return Err("E_INTEGRITY: visual target span changed".into())}continue;}
        *footprint=footprint.checked_add(n).filter(|v|*v<=target.storage).ok_or("E_RESOURCE_EXHAUSTED: exact target visual master storage")?;
        if super::acquisition_storage::shareable_span(&from,n)?&&std::fs::hard_link(&from,&to).is_ok(){continue}
        #[cfg(target_os="android")]
        {let free=fs2::available_space(root)?;if n>free.saturating_sub((64u64<<20).max(free/20)){return Err("E_RESOURCE_EXHAUSTED: phone recovery reserve during visual master transfer".into())}}
        let stage=root.join(format!("acquisition-stage-{}",operative::field(reference,"sha256")?));
        if stage.exists(){if !std::fs::symlink_metadata(&stage)?.file_type().is_file(){return Err("E_PERMISSION: encoder staging type".into())}std::fs::remove_file(&stage)?;}
        let result=(||->Result<()>{
            b.output_bytes=b.output_bytes.checked_add(n).filter(|v|*v<=b.limits.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: visual master transfer write allowance")?;
            let mut input=std::fs::File::open(&from)?;let mut output=std::fs::OpenOptions::new().create_new(true).write(true).open(&stage)?;
            let mut remain=n;let mut written=0usize;
            while remain>0{let take=usize::try_from(remain.min(block.len()as u64))?;b.charge(take as u64*2,take as u64)?;
                input.read_exact(&mut block[..take])?;super::acquisition_storage::append_fresh_pages(&mut output,&block[..take],&mut written)?;remain-=take as u64;}
            super::acquisition_storage::finish_private_span_copy(&output,n,written)?;drop(output);std::fs::rename(&stage,&to)?;Ok(())
        })();
        if result.is_err(){let _=std::fs::remove_file(&stage);}result?;
    }
    // The target's ordinary persist_seed independently verifies each exact
    // master and ordered span before publishing any signed prefix.
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn real_artwork_and_realistic_encoder_books_match_but_not_their_decoders()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100_000_000,..Default::default()},&cancel);
        let artwork=crate::owned_artwork_corpus::growth::seed_fixture("E01")?;
        let realistic=crate::owned_artwork_corpus::growth::seed_fixture("E02")?;
        let (names,_)=compatible(&artwork,&realistic,&mut b)?.expect("exact same actual source encoder book");
        let sum=names.iter().map(|name|crate::owned_inference::integers(&artwork["architecture"]["parameters"][name]["shape"])
            .and_then(|shape|crate::owned_inference::extent(&shape))).collect::<Result<Vec<_>>>()?.into_iter().sum::<usize>();
        assert_eq!(names.len(),42);assert_eq!(sum,6_446_800);
        assert!(names.iter().all(|n|n.starts_with(ROOT)&&!n.contains("decoder")));
        let mut changed=realistic.clone();
        let nodes=changed["architecture"]["programs"]["codec"]["nodes"].as_array_mut().unwrap();
        let first=nodes.iter_mut().find(|r|r["op"]=="conv").unwrap();
        first["attrs"]["padding"]=json!([0,0]);
        assert!(compatible(&artwork,&changed,&mut b)?.is_none());
        Ok(())
    }
}
