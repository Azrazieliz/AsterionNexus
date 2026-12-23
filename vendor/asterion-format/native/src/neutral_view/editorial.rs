//! Paired revision inspection over literal retained Unicode and actual unit
//! correspondence. No word alignment or semantic continuity is invented by
//! the viewer. Source and target selections retain their exact native paths.
use super::*;
use crate::operative::{Budget,text};
use sha2::{Digest as HashDigest,Sha256};

pub(crate) fn available(native:&Value)->bool{
    native["text"].is_string()&&native["structuralRevision"]["originalText"].is_string()&&
        native["structuralRevision"]["correspondence"].as_array().is_some_and(|rows|!rows.is_empty())
}
fn span(value:&Value)->Result<Option<(u64,u64)>>{
    if value.is_null(){return Ok(None);}
    let rows=value.as_array().filter(|rows|rows.len()==2).ok_or("E_TYPE: actual editorial Unicode interval")?;
    let(a,z)=(rows[0].as_u64().ok_or("E_TYPE: editorial interval start")?,rows[1].as_u64().ok_or("E_TYPE: editorial interval end")?);
    if a>z{return Err("E_RANGE: reversed editorial interval".into());}Ok(Some((a,z)))
}
fn sha(text:&str,b:&mut Budget<'_>)->Result<String>{
    b.charge((text.len()as u64).checked_mul(4).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: editorial literal hash")?,0)?;
    let mut digest=Sha256::new();for chunk in text.as_bytes().chunks(65536){b.check()?;digest.update(chunk);}Ok(format!("{:x}",digest.finalize()))
}
fn pane(full:&str,path:String,range:Option<(u64,u64)>,offset:u64,maximum:u64,b:&mut Budget<'_>)->Result<Value>{
    let Some((a,z))=range else{if offset!=0{return Err("E_RANGE: absent editorial side has no cursor".into());}return Ok(Value::Null)};
    let size=z-a;if offset>size{return Err("E_RANGE: editorial unit cursor".into());}
    let begin=a.checked_add(offset).ok_or("E_LIMIT: editorial page start")?;let end=begin.saturating_add(maximum).min(z);
    let literal=text::scalar_slice(full,begin,end,b)?;let extent=(literal.len()as u64).checked_mul(4).and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: paired literal text memory")?;
    if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact paired text page".into());}
    Ok(json!({"textPath":path,"sha256":sha(full,b)?,"start":begin,"end":end,"text":literal,"unitStart":a,"unitEnd":z,
        "offset":offset,"previousOffset":offset.saturating_sub(maximum),"nextOffset":if end<z{Some(end-a)}else{None},"offsetUnit":"unicode-scalar"}))
}
fn difference(left:&str,right:&str,a:u64,z:u64,b:&mut Budget<'_>)->Result<Value>{
    // Equal boundary runs are exact literal correspondences. The remaining
    // middle is explicitly unresolved; proportional or token-name matching
    // would invent an alignment for a substantively rewritten passage.
    b.charge((left.len()as u64).checked_add(right.len()as u64).and_then(|n|n.checked_mul(3)).ok_or("E_LIMIT: literal comparison work")?,0)?;
    let mut prefix=0u64;for(l,r)in left.chars().zip(right.chars()){if l!=r{break;}prefix+=1;}
    let ls=left.chars().count()as u64;let rs=right.chars().count()as u64;let mut suffix=0u64;
    for(l,r)in left.chars().rev().zip(right.chars().rev()).take(usize::try_from((ls-prefix).min(rs-prefix))?){if l!=r{break;}suffix+=1;}
    Ok(json!({"method":"exact equal prefix and suffix with an unresolved changed middle","source":[a+prefix,a+ls-suffix],
        "target":[z+prefix,z+rs-suffix],"equalPrefixScalars":prefix,"equalSuffixScalars":suffix,
        "minimalEditClaimed":false,"semanticEquivalenceClaimed":false}))
}

/// Called by both the native drawing surface and Android's selectable paired
/// text pane. Every returned byte comes from this retained record.
pub(crate) fn page_record(record:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let(root,native)=text::body(record);if !available(native){return Err("E_UNAVAILABLE: actual retained editorial correspondence".into());}
    let revision=&native["structuralRevision"];let source=&revision["source"];
    for field in ["namespace","revision","object"]{if source[field].as_str().is_none_or(str::is_empty){return Err("E_INTEGRITY: original editorial source identity".into());}}
    let left=revision["originalText"].as_str().ok_or("E_TYPE: retained original document")?;let right=native["text"].as_str().ok_or("E_TYPE: retained revised document")?;
    let rows=revision["correspondence"].as_array().ok_or("E_TYPE: actual editorial correspondence")?;
    let index=usize::try_from(q["unit"].as_u64().unwrap_or(0))?;let row=rows.get(index).ok_or("E_RANGE: actual editorial unit")?;
    let maximum=q["maximumCharacters"].as_u64().unwrap_or(2048);if maximum==0||maximum>65536{return Err("E_LIMIT: paired editorial page extent".into());}
    let mut ids=BTreeSet::new();let mut identity_bytes=0u64;for row in rows{b.charge(1,0)?;let id=row["unit"].as_str().ok_or("E_IDENTITY: actual editorial unit identity")?;
        identity_bytes=identity_bytes.checked_add(id.len()as u64+64).filter(|n|*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: actual editorial identity frontier")?;
        if !ids.insert(id){return Err("E_IDENTITY: duplicate actual editorial correspondence".into());}}
    let a=span(&row["source"])?;let z=span(&row["target"])?;
    let before=if let Some((a,z))=a{Some(text::scalar_slice(left,a,z,b)?)}else{None};
    let after=if let Some((a,z))=z{Some(text::scalar_slice(right,a,z,b)?)}else{None};
    match(row["kind"].as_str(),before,after){
        (Some("inserted"),None,Some(_))|(Some("deleted"),Some(_),None)=>{},
        (Some("unchanged-or-moved"),Some(before),Some(after))if before==after=>{},
        (Some("revised"),Some(before),Some(after))if before!=after=>{},
        _=>return Err("E_INTEGRITY: editorial relation differs from the actual source and target text".into()),
    }
    let changed=if let(Some(before),Some(after),Some((a,_)),Some((z,_)))=(before,after,a,z){difference(before,after,a,z,b)?}else{
        json!({"method":"actual inserted or deleted unit","source":row["source"],"target":row["target"],"minimalEditClaimed":false,"semanticEquivalenceClaimed":false})};
    let source_page=pane(left,format!("{root}/structuralRevision/originalText"),a,q["sourceOffset"].as_u64().unwrap_or(0),maximum,b)?;
    let source_bytes=crate::native_program::value_bytes(&source_page,b.limits.memory_bytes,0)?;let original=b.limits.memory_bytes;
    b.limits.memory_bytes=original.checked_sub(source_bytes).ok_or("E_RESOURCE_EXHAUSTED: retained source comparison page")?;
    let target_page=pane(right,format!("{root}/text"),z,q["targetOffset"].as_u64().unwrap_or(0),maximum,b);b.limits.memory_bytes=original;let target_page=target_page?;
    let start=q["structureAfter"].as_u64().unwrap_or((index/32*32)as u64);let start=usize::try_from(start)?;
    if start>=rows.len(){return Err("E_RANGE: exact editorial structure cursor".into());}
    let mut structure=Vec::new();for(i,row)in rows.iter().enumerate().skip(start).take(32){b.charge(1,0)?;
        structure.push(json!({"index":i,"unit":row["unit"],"kind":row["kind"],"source":row["source"],"target":row["target"]}));}
    let result=json!({"schema":"asterion.editorial-comparison/1","unit":index,"unitIdentity":row["unit"],"units":rows.len(),"kind":row["kind"],
        "sourceIdentity":source,"source":source_page,"target":target_page,"difference":changed,"maximumCharacters":maximum,
        "references":row["references"],"revisionHistory":row["revisionHistory"],"protected":revision["protected"],
        "structure":structure,"structureAfter":start,"structureNext":if start+32<rows.len(){Some(start+32)}else{None},
        "correspondenceScope":"retained structural unit and literal equal boundaries","independentEditorialAcceptance":"required"});
    let extent=crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?;
    if extent.checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: paired editorial response retention".into());}Ok(result)
}

pub(super) fn draw(s:&NativeSession,snapshot:&Value,card:&Value,f:&mut Frame,r:[f32;4],grant:&media::Grant<'_>,held:u64,c:&AtomicBool)->Result<()>{
    let id=card["id"].as_str().ok_or("E_TYPE: editorial object")?;let ui=Ui{session:s,grant,held,cancel:c};
    let mut open=action(snapshot,"nativeText");open["revision"]=snapshot["revision"].clone();open["object"]=json!(id);open["operation"]=json!("compare");open["open"]=json!(true);
    if r[3]<140.{return ui.button(f,[r[0],r[1],r[2],30.],"Compare retained original and revision",open,false);}
    let same=s.view_state["editorialObject"]==id;let unit=if same{s.view_state["editorialUnit"].as_u64().unwrap_or(0)}else{0};
    let q=json!({"unit":unit,"sourceOffset":if same{s.view_state["editorialSourceOffset"].as_u64().unwrap_or(0)}else{0},
        "targetOffset":if same{s.view_state["editorialTargetOffset"].as_u64().unwrap_or(0)}else{0},"maximumCharacters":512});
    let comparison=grant.with_budget(|b|page_record(object(snapshot,id)?,&q,b))?;let _retained=grant.hold(value_memory(&[&comparison])?)?;
    open["unit"]=json!(unit);ui.button(f,[r[0],r[1],r[2],28.],"Select and inspect paired passages",open,false)?;
    let mut top=r[1]+38.;ui.text(f,r[0],top+13.,12.,&format!("Passage {} / {} · {}",unit+1,comparison["units"],comparison["kind"].as_str().unwrap_or("")),ACCENT,r[2],Face::Sans)?;top+=24.;
    let width=(r[2]-16.)*0.5;let available=(r[1]+r[3]-top-42.).max(20.);
    for(side,title,x)in[("source","Original",r[0]),("target","Revision",r[0]+width+16.)]{
        let pane=&comparison[side];ui.text(f,x,top+12.,12.,title,MUTED,width,Face::Sans)?;
        let literal=if pane.is_null(){if side=="source"{"New passage"}else{"Removed passage"}}else{pane["text"].as_str().ok_or("E_TYPE: actual paired text")?};
        ui.paragraph(f,[x,top+22.,width,(available-22.).max(1.)],literal,14.,INK)?;
    }
    top=r[1]+r[3]-32.;for(next,title,x)in[(unit.checked_sub(1),"Previous passage",r[0]),((unit+1<comparison["units"].as_u64().unwrap_or(0)).then_some(unit+1),"Next passage",r[0]+width+16.)]{
        if let Some(next)=next{let mut q=action(snapshot,"viewEditorial");q["object"]=json!(id);q["unit"]=json!(next);ui.button(f,[x,top,width,28.],title,q,false)?;}}
    Ok(())
}
pub(super) fn request(_s:&NativeSession,snapshot:&Value,q:&Value,grant:&media::Grant<'_>,_held:u64,state:&mut Value,c:&AtomicBool)->Result<Value>{
    check(c)?;let id=q["object"].as_str().ok_or("E_TYPE: actual editorial object")?;let row=object(snapshot,id)?;
    let comparison=grant.with_budget(|b|page_record(row,q,b))?;
    state["editorialObject"]=json!(id);state["editorialUnit"]=comparison["unit"].clone();
    state["editorialSourceOffset"]=comparison["source"]["offset"].as_u64().map(|n|json!(n)).unwrap_or(json!(0));
    state["editorialTargetOffset"]=comparison["target"]["offset"].as_u64().map(|n|json!(n)).unwrap_or(json!(0));
    Ok(json!({"object":id,"revision":snapshot["revision"],"comparison":comparison}))
}

#[cfg(test)]mod future_editorial_comparison{
    use super::*;use crate::operative::Limits;
    fn record()->Value{json!({"payload":{"text":"新🦉e\u{301}。","structuralRevision":{"source":{"namespace":"owner","revision":"old-pin","object":"old-object"},
        "originalText":"旧🦉e\u{301}。消","correspondence":[{"unit":"retained-unit","source":[0,5],"target":[0,5],"kind":"revised","references":[]},
            {"unit":"removed-unit","source":[5,6],"target":null,"kind":"deleted","references":[]}]}}})}
    #[test]fn paired_pages_preserve_exact_scalar_offsets_and_literal_boundary_matches(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let value=page_record(&record(),&json!({"maximumCharacters":3}),&mut b).unwrap();
        assert_eq!(value["source"]["text"],"旧🦉e");assert_eq!(value["target"]["text"],"新🦉e");assert_eq!(value["source"]["end"],3);
        assert_eq!(value["difference"]["source"],json!([0,1]));assert_eq!(value["difference"]["equalSuffixScalars"],4);
        let next=page_record(&record(),&json!({"sourceOffset":3,"targetOffset":3}),&mut b).unwrap();assert_eq!(next["source"]["text"],"\u{301}。");
    }
    #[test]fn deleted_units_remain_inspectable_and_forged_unchanged_claims_fail(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let value=page_record(&record(),&json!({"unit":1}),&mut b).unwrap();
        assert_eq!(value["source"]["text"],"消");assert!(value["target"].is_null());
        let mut changed=record();changed["payload"]["structuralRevision"]["correspondence"][0]["kind"]=json!("unchanged-or-moved");
        assert!(page_record(&changed,&json!({}),&mut b).is_err());
    }
}
