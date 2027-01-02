//! Reconstruct the exact bounded self-supervised full Writer studies from
//! actual observed Unicode source windows. The original is owned by the
//! host's signed Library acquisition; do not call these author revisions
//! or independently reviewed literary assertions.
use crate::{Result,operative::{self,Budget}};
use serde_json::{json,Value};
use sha2::{Digest as _,Sha256};
use std::collections::{BTreeMap,BTreeSet};
fn hash(value:&str)->String{format!("{:x}",Sha256::digest(value.as_bytes()))}
fn pin<'a>(v:&'a Value,key:&str)->Result<&'a str>{let x=operative::field(v,key)?;crate::neutral::identity::Digest::from_str(x)?;Ok(x)}
use std::str::FromStr;
fn clean(x:&str)->bool{!x.trim().is_empty()&&x.chars().all(|c|!c.is_control()&&!matches!(c,'\u{feff}'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}'|'\u{061c}'|'\u{200e}'|'\u{200f}'))}
fn offset(v:&Value,k:&str)->Result<u64>{v[k].as_u64().ok_or("E_EVIDENCE: source-derived Writing offset".into())}
const LEGACY:&str="nexus.writing-library-derived-course/1";
const NARRATIVE:&str="nexus.writing-library-derived-course/2";
const BOUNDARY:&str="Source-derived transition and masked span studies v2;";
const SCENE:&str="nexus.writing-library-derived-course/3";
const SCENE_BOUNDARY:&str="Source-derived cross-scene retention and masked span studies v3;";
const EXPANDED:&str="nexus.writing-library-derived-course/4";
const EXPANDED_BOUNDARY:&str="Source-derived exact full transition spans and masked studies v4;";
const EXPANDED_SCENE:&str="nexus.writing-library-derived-course/5";
const EXPANDED_SCENE_BOUNDARY:&str="Source-derived exact full cross-scene spans and masked studies v5;";
const CONTRAST:&str="nexus.writing-library-derived-course/6";
const CONTRAST_BOUNDARY:&str="Source-derived balanced exact span contrasts and masked studies v6;";
const CONTRAST_SCENE:&str="nexus.writing-library-derived-course/7";
const CONTRAST_SCENE_BOUNDARY:&str="Source-derived balanced exact cross-scene contrasts and masked studies v7;";
const ASSERTION:&str="nexus.writing-library-derived-course/8";
const ASSERTION_BOUNDARY:&str="Source-derived balanced explicit assertion and span contrasts v8;";
const ASSERTION_SCENE:&str="nexus.writing-library-derived-course/9";
const ASSERTION_SCENE_BOUNDARY:&str="Source-derived balanced explicit assertion and cross-scene contrasts v9;";
fn asserted(schema:Option<&str>)->bool{matches!(schema,Some(ASSERTION|ASSERTION_SCENE))}
const ENTAILMENT_ARGUMENT:&str="Judge the statement using only the explicitly shown observed complete spans.";
fn contrasted(schema:Option<&str>)->bool{matches!(schema,Some(CONTRAST|CONTRAST_SCENE))||asserted(schema)}
fn expanded(schema:Option<&str>)->bool{matches!(schema,Some(EXPANDED|EXPANDED_SCENE))||contrasted(schema)}
#[derive(Clone,Copy)]
struct Assertion<'a>{subject:&'a str,verb:&'a str,predicate:&'a str,negative:bool}
impl Assertion<'_>{fn literal(&self,negative:bool,subject:&str)->String{format!("{subject} {} {}{}.",self.verb,if negative{"not "}else{""},self.predicate)}}
const ASSERTION_SCOPE:&[&str]=&["if","unless","whether","suppose","perhaps","may","might","could","should","would","before","after","until","while","although","because","that","but","and","or","only","all","every","no","never","either","neither"];
const ASSERTION_PRONOUNS:&[&str]=&["i","you","he","she","it","we","they","this","that","these","those","someone","something","anyone","anything","everyone","everything","nobody","nothing","former","latter","same"];
fn assertion(source:&str)->Option<Assertion<'_>>{
    let body=source.strip_suffix('.')?;
    if source.len()<5||body!=body.trim()||body.contains("  ")||body.chars().any(|c|".,;:?!\"'“”‘’()[]{}<>\\/|\n\r\t".contains(c)){return None}
    if body.split(' ').any(|w|ASSERTION_SCOPE.contains(&w.to_ascii_lowercase().as_str())){return None}
    let mut matched=None;
    for operator in [" is "," are "," was "," were "]{for(at,_)in body.match_indices(operator){
        if matched.is_some(){return None}matched=Some((at,operator));
    }}
    let (at,operator)=matched?;let subject=&body[..at];let mut predicate=&body[at+operator.len()..];
    if subject.trim().is_empty()||predicate.trim().is_empty()||!subject.chars().any(|c|c.is_ascii_alphabetic())||
        subject.split(' ').any(|w|ASSERTION_PRONOUNS.contains(&w.to_ascii_lowercase().as_str())||w.eq_ignore_ascii_case("not")){return None}
    let negative=predicate.starts_with("not ");if negative{predicate=&predicate[4..];}
    if predicate.trim().is_empty()||predicate.split(' ').any(|w|w.eq_ignore_ascii_case("not")){return None}
    let result=Assertion{subject,verb:operator.trim(),predicate,negative};
    (result.literal(result.negative,result.subject)==source).then_some(result)
}
struct AssertionContrast{premise:String,entailed:String,contradicted:String,unknown:String}
impl AssertionContrast{fn fields(&self,label:usize)->[String;3]{
    [self.premise.clone(),[&self.entailed,&self.contradicted,&self.unknown][label].clone(),["entailed","contradicted","unknown"][label].to_owned()]
}}
fn assertion_groups(rows:&[Value],base:&[([Vec<String>;4],String,String)],b:&mut Budget<'_>)->Result<BTreeMap<usize,AssertionContrast>>{
    let mut pool:BTreeMap<&str,Vec<(&str,Assertion<'_>)>>=BTreeMap::new();let mut seen=BTreeSet::new();
    for row in rows{let root=operative::field(&row["source"],"originalSha256")?;
        for field in ["first","second"]{let source=operative::field(row,field)?;b.charge(source.len() as u64+1,0)?;
            if let Some(value)=assertion(source){if seen.insert((root,value.verb,value.subject.to_ascii_lowercase())){
                pool.entry(value.verb).or_default().push((root,value));
            }}
        }
    }
    let mut groups=BTreeMap::new();let mut roots=BTreeSet::new();
    for(i,(_,a,z))in base.iter().enumerate(){b.check()?;let root=operative::field(&rows[i]["source"],"originalSha256")?;
        for source in [a.as_str(),z.as_str()]{b.charge(source.len() as u64+1,0)?;let Some(value)=assertion(source)else{continue};
            let known=value.literal(value.negative,value.subject).to_ascii_lowercase();let known_subject=value.subject.to_ascii_lowercase();
            let mut other=None;
            for(candidate_root,candidate)in pool.get(value.verb).into_iter().flatten(){
                b.charge(candidate.subject.len() as u64+1,0)?;let subject=candidate.subject.to_ascii_lowercase();
                if root!=*candidate_root&&!known.contains(&subject)&&!subject.contains(&known_subject){other=Some(candidate.subject);break;}
            }
            let Some(other)=other else{continue};let shown_negative=groups.len()%2==1;let shown=value.literal(shown_negative,value.subject);
            let group=AssertionContrast{premise:format!("Assume only this source-bound assertion for the exercise: {shown}"),
                entailed:shown,contradicted:value.literal(!shown_negative,value.subject),unknown:value.literal(shown_negative,other)};
            groups.insert(i,group);roots.insert(root);break;
        }
    }
    if groups.len()<2||roots.len()<2{return Ok(BTreeMap::new());}Ok(groups)
}
fn cue(text:&str,tail:bool,full:bool)->&str{if full{text}else{clip(text,tail)}}
const SEPARATORS:&str=" .,!?:;()[]{}<>\"'\\/|\t\r\n—–…、。！？：；「」『』（）";
fn runs(text:&str)->Vec<&str>{text.split(|ch|SEPARATORS.contains(ch)).filter(|s|!s.is_empty()).collect()}
fn clip(text:&str,tail:bool)->&str{
    if text.len()<=16{return text;}
    if tail{
        let mut start=text.len()-16;while !text.is_char_boundary(start){start+=1;}&text[start..]
    }else{
        let mut end=16;while !text.is_char_boundary(end){end-=1;}&text[..end]
    }
}
fn terminal(text:&str)->&'static str{
    match text.chars().last(){Some('?'|'？')=>"question-mark",Some('!'|'！')=>"exclamation-mark",
        Some('.'|'。')=>"period",Some('…')=>"ellipsis",Some('"'|'”'|'」'|'』')=>"closing-quote",_=>"open-fragment"}
}
fn quote(text:&str)->String{
    let mut result=String::from("\"");
    for ch in text.chars(){if matches!(ch,'"'|'\\'){result.push('\\');}result.push(ch);}
    result.push('"');result
}
fn parser_prefix(text:&str)->String{
    format!("{{\"clauses\":[{{\"span\":{{\"start\":0,\"end\":{},\"text\":{}}},\"claims\":",text.chars().count(),quote(text))
}
fn damaged(text:&str,prior:&str,i:usize,full:bool)->String{
    let middle=text.char_indices().nth(text.chars().count()/2).map(|(i,_)|i).unwrap_or(text.len());
    let(a,z)=text.split_at(middle);
    let value=match i%3{0=>format!("{z}{a}"),1=>format!("{a}[gap]"),_=>format!("{}{z}",cue(prior,true,full))};
    if value==text||value.trim().is_empty(){format!("[gap]{text}")}else{value}
}
fn narrative_row(a:&str,z:&str,i:usize,role:&mut [Vec<String>;4],full:bool){
    let x=runs(a);let y=runs(z);let mut repeated=Vec::new();
    for token in &x{if y.contains(token)&&!repeated.contains(token){repeated.push(*token);}}
    // Prefer the first longest exact repeated run, as in the host.
    let mut best="";for token in &repeated{if token.len()>best.len(){best=token;}}
    let repeat_cue=cue(best,false,full);
    let first=cue(y.first().copied().unwrap_or(z),false,full);
    let last=cue(y.last().copied().unwrap_or(z),true,full);
    let previous=cue(x.last().copied().unwrap_or(a),true,full);
    let next_new=cue(y.iter().copied().find(|t|!x.contains(t)).unwrap_or(""),false,full);
    let new=y.iter().copied().filter(|t|!x.contains(t)).collect::<BTreeSet<_>>().len();
    let overlap=if repeated.is_empty(){"no exact shared runs".to_owned()}else{format!("repeat [{repeat_cue}]")};
    let lead=format!("Continue from [{a}]. Plan the next presentation.");
    let plan=format!("Transition [{previous}] to [{first}]; {overlap}; ending {}.",terminal(z));
    let revised=format!("Next [{first}] toward [{last}]; shared {}; new {new} [{next_new}]; {} scalars; {}.",repeated.len(),z.chars().count(),terminal(z));
    let premise=if i%3==2{format!("Observed complete span [{a}]; other complete spans and their locations are unspecified.")}
        else{format!("Observed complete earlier span [{a}], later span [{z}]; other complete spans are unspecified.")};
    let(statement,label)=match i%3{0=>(format!("Complete span [{a}] precedes complete span [{z}]."),"entailed"),
        1=>(format!("Complete span [{z}] precedes complete span [{a}]."),"contradicted"),
        _=>(format!("Complete span [{a}] precedes complete span [{z}]."),"unknown")};
    role[0].extend([lead.clone(),z.to_owned()]);
    role[1].extend([lead,plan,revised,parser_prefix(z)]);
    role[2].extend([premise,statement,label.to_owned()]);
    role[3].extend([damaged(z,a,i,full),z.to_owned(),format!("[{a}] then [{z}]")]);
}
fn scene_row(earlier:&str,a:&str,z:&str,i:usize,role:&mut [Vec<String>;4],full:bool){
    let lead=format!("Earlier [{earlier}]; later [{a}] [{z}]. Recover the earlier complete span.");
    let plan=format!("Select earlier [{}], not later [{}].",cue(earlier,false,full),cue(a,false,full));
    let revised=format!("Restore earlier span ending [{}]; retain later [{}] separately.",cue(earlier,true,full),cue(z,true,full));
    let premise=if i%3==2{format!("Observed complete earlier span [{earlier}]; later spans unspecified.")}
        else{format!("Observed complete earlier span [{earlier}], later span [{a}]; other complete spans are unspecified.")};
    let (statement,label)=match i%3{
        0=>(format!("Complete span [{earlier}] precedes complete span [{a}]."),"entailed"),
        1=>(format!("Complete span [{a}] precedes complete span [{earlier}]."),"contradicted"),
        _=>(format!("Complete span [{earlier}] precedes complete span [{a}]."),"unknown")};
    role[0].extend([lead.clone(),earlier.to_owned()]);
    role[1].extend([lead,plan,revised,parser_prefix(earlier)]);
    role[2].extend([premise,statement,label.to_owned()]);
    role[3].extend([format!("Earlier [{a}]"),earlier.to_owned(),format!("Earlier [{earlier}]; later [{a}] [{z}].")]);
}
pub(crate) fn selected(request:&Value)->bool{
    request["profile"]=="E07"&&matches!(request["proposal"]["architecture"]["source"]["libraryDerivedWriting"]["schema"].as_str(),Some(NARRATIVE|SCENE|EXPANDED|EXPANDED_SCENE|CONTRAST|CONTRAST_SCENE|ASSERTION|ASSERTION_SCENE))
}
pub(super) fn verify(proof:&Value,studies:&Value,b:&mut Budget<'_>)->Result<Value>{
    if proof.get("lexicalContextStudy").is_some()&&proof["lexicalContextStudy"]!="source-directional-context/1"{
        return Err("E_EVIDENCE: exact lexical context research marker".into())
    }
    let balance=contrasted(proof["schema"].as_str());let full=expanded(proof["schema"].as_str());let cross=proof["schema"]==SCENE||proof["schema"]==EXPANDED_SCENE||proof["schema"]==CONTRAST_SCENE||proof["schema"]==ASSERTION_SCENE;
    let narrative=proof["schema"]==NARRATIVE||proof["schema"]==EXPANDED||balance||cross;
    if !(narrative||proof["schema"]==LEGACY)||operative::field(proof,"account")?.parse::<crate::neutral::identity::NamespaceId>().is_err(){
        return Err("E_EVIDENCE: source-derived Writing course".into());
    }
    pin(proof,"approval")?;pin(&proof["foundation"],"checkpointSha256")?;
    let rows=proof["rows"].as_array().filter(|v|!v.is_empty()&&(!narrative||full||v.len()<=4)).ok_or("E_EVIDENCE: actual Writing source windows")?;
    let mut roots=BTreeSet::new();let mut projection=BTreeSet::new();
    let mut regions=BTreeMap::<String,(String,Vec<(u64,u64)>)>::new();let mut pairs=BTreeSet::new();
    let mut role:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
    let mut contrast_base:Vec<([Vec<String>;4],String,String)>=Vec::new();
    let mut cross_scenes=0usize;let mut held=0u64;
    for (i,row) in rows.iter().enumerate(){
        b.check()?;let source=&row["source"];let root=pin(source,"originalSha256")?;
        if !roots.insert(root.to_owned())&&!narrative{return Err("E_EVIDENCE: repeated original in derived Writing course".into());}
        let projection_sha=pin(source,"projectionSha256")?;
        projection.insert(projection_sha.to_owned());
        let left_raw=operative::field(row,"prefix")?;let right_raw=operative::field(row,"target")?;
        b.charge((left_raw.len()+right_raw.len())as u64,0)?;
        if hash(left_raw)!=pin(source,"prefixSha256")?||hash(right_raw)!=pin(source,"targetSha256")?{
            return Err("E_INTEGRITY: retained literal window digest".into());
        }
        let start=offset(source,"prefixStart")?;let mid=offset(source,"targetStart")?;let end=offset(source,"targetEnd")?;
        if mid.checked_sub(start)!=Some(left_raw.len()as u64)||end.checked_sub(mid)!=Some(right_raw.len()as u64){
            return Err("E_EVIDENCE: actual adjacent source window offsets".into());
        }
        let a=operative::field(row,"first")?;let z=operative::field(row,"second")?;
        for (name,actual,origin,literal) in [("first",left_raw,start,a),("second",right_raw,mid,z)]{
            let at=usize::try_from(offset(row,&format!("{name}Start"))?.checked_sub(origin).ok_or("E_EVIDENCE: source literal start")?)?;
            let until=usize::try_from(offset(row,&format!("{name}End"))?.checked_sub(origin).ok_or("E_EVIDENCE: source literal end")?)?;
            if !clean(literal)||actual.get(at..until)!=Some(literal){
                return Err("E_EVIDENCE: exact observed source literal".into());}
        }
        if a==z{return Err("E_EVIDENCE: distinct adjacent source spans".into());}
        if narrative{
            // Generated role documents and temporary exact comparisons
            // coexist with the request. Charge the actual span-derived
            // workspace before materialization; no fixed row-count ceiling.
            let addition=((a.len()+z.len())as u64).checked_mul(32).and_then(|n|n.checked_add(4096)).and_then(|n|n.checked_mul(if balance{3}else{1})).ok_or("E_LIMIT: Writer role evidence workspace")?;
            held=held.checked_add(addition).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: Writer role evidence workspace")?;
            b.charge(addition,0)?;
            if left_raw.len()>1022||right_raw.len()>254||(!full&&(a.len()>58||z.len()>58))||!pairs.insert((a,z)){
                return Err("E_EVIDENCE: distinct bounded exact source exercise".into())
            }
            let entry=regions.entry(root.to_owned()).or_insert_with(||(projection_sha.to_owned(),Vec::new()));
            if entry.0!=projection_sha||entry.1.iter().any(|&(from,until)|from<end&&mid<until){
                return Err("E_EVIDENCE: overlapping or changed source projection in narrative course".into());
            }
            entry.1.push((mid,end));
            let earlier=if cross{
                rows[..i].iter().filter(|old|{
                    let src=&old["source"];
                    src["originalSha256"]==source["originalSha256"]&&src["projectionSha256"]==source["projectionSha256"]&&
                        src["targetEnd"].as_u64().is_some_and(|until|until<start)&&old["second"]!=a&&old["second"]!=z
                }).min_by_key(|old|old["source"]["targetStart"].as_u64().unwrap_or(u64::MAX))
            }else{None};
            if balance{
                let mut local:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
                let (first,later)=if let Some(old)=earlier{
                    let prior=operative::field(old,"second")?;scene_row(prior,a,z,i,&mut local,full);cross_scenes+=1;(prior,a)
                }else{narrative_row(a,z,i,&mut local,full);(a,z)};
                contrast_base.push((local,first.to_owned(),later.to_owned()));
            }else if let Some(old)=earlier{scene_row(operative::field(old,"second")?,a,z,i,&mut role,full);cross_scenes+=1;}
            else{narrative_row(a,z,i,&mut role,full);}
            continue;
        }
        let length=z.chars().count();let bytes=z.len();
        let brief=format!("Continue after [{a}]; next span has {length} scalars.");
        let plan="Preserve source ordering and realize the next span.".to_owned();
        let revised=format!("Next span: {length} Unicode scalars; {bytes} UTF-8 bytes.");
        let premise=format!("Only these two exact spans are known in order: [{a}] then [{z}].");
        let (statement,label)=match i%3{
            0=>(format!("The first exact span is [{a}]."),"entailed"),
            1=>(format!("The first exact span is [{z}]."),"contradicted"),
            _=>(format!("The unseen next span after these two is [{a}]."),"unknown")
        };
        role[0].extend([brief.clone(),z.to_owned()]);
        role[1].extend([brief,plan,revised]);
        role[2].extend([premise,statement,label.to_owned()]);
        role[3].extend([format!("{z} [inserted extra text]"),z.to_owned(),format!("[{a}] then [{z}]")]);
    }
    let propositions=if asserted(proof["schema"].as_str()){
        let groups=assertion_groups(rows,&contrast_base,b)?;
        if groups.is_empty(){return Err("E_EVIDENCE: independently grounded explicit assertion contrasts unavailable".into())}groups
    }else{BTreeMap::new()};
    if balance {
        for round in 0..3{for(i,(base,a,z))in contrast_base.iter().enumerate(){
            b.check()?;
            let third=rows.iter().filter_map(|row|row["second"].as_str()).find(|value|*value!=a.as_str()&&*value!=z.as_str());
            let premise=format!("Observed complete earlier span [{a}], later span [{z}]; other complete spans are unspecified.");
            let(statement,label)=match(round+i)%3{
                0=>(format!("Complete span [{a}] precedes complete span [{z}]."),"entailed"),
                1=>(format!("Complete span [{z}] precedes complete span [{a}]."),"contradicted"),
                _=>(if let Some(third)=third{format!("Complete span [{a}] precedes complete span [{third}].")}
                    else{format!("Complete span [{z}] precedes a later occurrence of complete span [{a}].")},"unknown")};
            role[0].extend(base[0].iter().cloned());role[1].extend(base[1].iter().cloned());
            role[2].extend(propositions.get(&i).map(|p|p.fields((round+i)%3)).unwrap_or_else(||[premise,statement,label.to_owned()]));role[3].extend(base[3].iter().cloned());
        }}
    }
    for (i,name) in ["language","narrative","continuity","revision"].iter().enumerate(){
        if studies[*name].as_str()!=Some(role[i].join("\n").as_str()){
            return Err("E_INTEGRITY: derived Writing study diverged from exact source-grounded exercises".into());
        }
    }
    if narrative{
        if cross&&cross_scenes==0{return Err("E_EVIDENCE: missing separated earlier source region".into())}
        if role.iter().flatten().any(|line|!clean(line)||(!full&&line.len()>254)){return Err("E_EVIDENCE: narrative role exceeds exact byte-token field".into())}
        let mut result=json!({"originals":roots,"projections":projection,"authorRevision":false,"literaryTruth":false,
            "sourceRegions":rows.len(),"distinctSourceWorks":regions.len(),"partialParserSupervision":true,
            "unknownClaimsAndCommitmentMasked":true,"independentWorksEstablished":false});
        if cross{result["crossSceneRetentionExercises"]=json!(cross_scenes);}
        if balance{result["balancedEntailmentRecords"]=json!(rows.len()*3);result["judgeArgumentIndependentOfCreativePlan"]=json!(true);}
        if asserted(proof["schema"].as_str()){result["explicitAssertionContrastGroups"]=json!(propositions.len());result["counterfactualPremisesAreExercises"]=json!(true);}
        return Ok(result)
    }
    Ok(json!({"originals":roots,"projections":projection,"authorRevision":false,"literaryTruth":false}))
}

// Bind the newly selected source curriculum BEFORE numerical acquisition,
// not only at package lowering. Old signed courses retain their previous
// interpretation. The extra parser target is intentionally incomplete.
pub(crate) fn admit(request:&Value,b:&mut Budget<'_>)->Result<()>{
    if request["profile"]!="E07"{return Ok(())}
    let source=&request["proposal"]["architecture"]["source"];
    let study=&source["ownedAssets"]["initialWriting"];
    let boundary=study["declaredBoundaries"][0].as_str().unwrap_or("");
    let schema=source["libraryDerivedWriting"]["schema"].as_str();
    if selected(request)!=(boundary.starts_with(BOUNDARY)||boundary.starts_with(SCENE_BOUNDARY)||boundary.starts_with(EXPANDED_BOUNDARY)||boundary.starts_with(EXPANDED_SCENE_BOUNDARY)||boundary.starts_with(CONTRAST_BOUNDARY)||boundary.starts_with(CONTRAST_SCENE_BOUNDARY)||boundary.starts_with(ASSERTION_BOUNDARY)||boundary.starts_with(ASSERTION_SCENE_BOUNDARY))||
        (schema==Some(NARRATIVE)&&!boundary.starts_with(BOUNDARY))||(schema==Some(SCENE)&&!boundary.starts_with(SCENE_BOUNDARY))||
        (schema==Some(EXPANDED)&&!boundary.starts_with(EXPANDED_BOUNDARY))||(schema==Some(EXPANDED_SCENE)&&!boundary.starts_with(EXPANDED_SCENE_BOUNDARY))||
        (schema==Some(CONTRAST)&&!boundary.starts_with(CONTRAST_BOUNDARY))||(schema==Some(CONTRAST_SCENE)&&!boundary.starts_with(CONTRAST_SCENE_BOUNDARY))||
        (schema==Some(ASSERTION)&&!boundary.starts_with(ASSERTION_BOUNDARY))||(schema==Some(ASSERTION_SCENE)&&!boundary.starts_with(ASSERTION_SCENE_BOUNDARY)){
        return Err("E_EVIDENCE: exact narrative study protocol".into())
    }
    if selected(request){
        verify(&source["libraryDerivedWriting"],&study["studies"],b)?;
        let records=record_count(request)?;
        let samples=request["samples"].as_array().ok_or("E_EVIDENCE: narrative role samples")?;
        if samples.len()!=records*7{return Err("E_EVIDENCE: every narrative record has its actual seven roles".into())}
        for(i,sample)in samples.iter().enumerate(){
            if sample["stage"]!=format!("stage-{}",i/records){return Err("E_EVIDENCE: exact narrative sample ordinal".into())}
            if sample.get("fields").is_some(){check_sample(request,i%records,sample,b)?;}
        }
    }
    Ok(())
}
pub(crate) fn record_count(request:&Value)->Result<usize>{
    let proof=&request["proposal"]["architecture"]["source"]["libraryDerivedWriting"];
    let rows=proof["rows"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact narrative source records")?.len();
    rows.checked_mul(if contrasted(proof["schema"].as_str()){3}else{1}).ok_or("E_LIMIT: exact narrative sample roster".into())
}
fn check_field(value:&Value,expected:&[i64],target:bool,extent:usize,b:&mut Budget<'_>)->Result<()>{
    if value["shape"]!=json!([1,extent])||value["dtype"]!=(if target{"f32le"}else{"int32"})||expected.len()>extent{
        return Err("E_INTEGRITY: exact narrative teacher tensor".into())
    }
    let rows=value["values"].as_array().filter(|v|v.len()==extent).ok_or("E_EVIDENCE: exact narrative tensor values")?;
    b.charge(rows.len()as u64,0)?;
    for(i,row)in rows.iter().enumerate(){if row.as_i64()!=Some(expected.get(i).copied().unwrap_or(if target{-100}else{0})){
        return Err("E_EVIDENCE: narrative tensor differs from exact observed exercise".into())
    }}
    Ok(())
}
fn token_bytes(text:&str)->Vec<i64>{text.bytes().map(|v|v as i64+8).collect()}
pub(crate) fn check_sample(request:&Value,ordinal:usize,sample:&Value,b:&mut Budget<'_>)->Result<()> {
    if !selected(request){return Ok(())}
    let studies=&request["proposal"]["architecture"]["source"]["ownedAssets"]["initialWriting"]["studies"];
    let schema=request["proposal"]["architecture"]["source"]["libraryDerivedWriting"]["schema"].as_str();
    let full=expanded(schema);let balance=contrasted(schema);
    let extent=if full{
        request["proposal"]["architecture"]["programs"]["discourse-plan"]["inputs"]["brief_tokens"]["shape"][1].as_u64()
            .filter(|n|*n>=256&&*n%128==0).and_then(|n|usize::try_from(n).ok()).ok_or("E_SHAPE: exact expanded Writer teaching extent")?
    }else{256};
    let field=|name:&str,width:usize,index:usize|->Result<&str>{
        operative::field(studies,name)?.split('\n').nth(ordinal.checked_mul(width).and_then(|n|n.checked_add(index)).ok_or("E_LIMIT: exact narrative record index")?)
            .ok_or_else(||"E_EVIDENCE: exact narrative role field".into())
    };
    let brief=field("narrative",4,0)?;let plan=field("narrative",4,1)?;let revised=field("narrative",4,2)?;
    let language=field("language",2,1)?;let stage=operative::field(sample,"stage")?;
    let (answer,inputs,partial)=match stage{
        "stage-0"=>(plan,vec![("brief_tokens",brief)],false),
        "stage-1"=>(revised,vec![("brief_tokens",brief),("prior_plan",plan)],false),
        "stage-2"=>(language,vec![("brief_tokens",field("language",2,0)?),("plan_tokens",revised)],false),
        "stage-3"=>(field("revision",3,1)?,vec![("brief_tokens",brief),("source_text",field("revision",3,0)?)],false),
        "stage-4"=>(field("revision",3,2)?,vec![("brief_tokens",brief),("source_text",field("revision",3,1)?),("conflict",field("continuity",3,0)?)],false),
        "stage-5"=>(field("narrative",4,3)?,vec![("source_text",language)],true),
        "stage-6"=>(field("continuity",3,2)?,vec![("brief_tokens",field("continuity",3,0)?),("plan_tokens",if balance{ENTAILMENT_ARGUMENT}else{revised}),("statement_tokens",field("continuity",3,1)?)],false),
        _=>return Err("E_EVIDENCE: actual narrative role".into())
    };
    let fields=sample["fields"].as_object().ok_or("E_EVIDENCE: actual narrative teacher fields")?;
    if fields.len()!=inputs.len()+(if stage=="stage-6"{1}else{2}){return Err("E_EVIDENCE: exact narrative teacher fields".into())}
    for (name,text) in inputs{
        let mut tokens=vec![1];tokens.extend(token_bytes(text));tokens.push(2);
        check_field(&sample["fields"][name],&tokens,false,extent,b)?;
    }
    if stage=="stage-6"{
        let label=["entailed","contradicted","unknown"].iter().position(|v|*v==answer).ok_or("E_EVIDENCE: actual narrative literal observation label")?;
        if sample["fields"]["truth"]!=json!({"shape":[1],"dtype":"f32le","values":[label]}){
            return Err("E_EVIDENCE: narrative comparison label changed".into())
        }
    }else{
        let mut target=token_bytes(answer);let mut tokens=vec![1];tokens.extend(&target);
        if !partial{target.push(2)}
        check_field(&sample["fields"]["tokens"],&tokens,false,extent,b)?;
        check_field(&sample["fields"]["targets"],&target,true,extent,b)?;
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn independently_sourced_assertion_polarity_reconstructs_and_rejects_forged_truth()->Result<()>{
        let earlier="The room is luxuriously and artistically furnished.";
        let a="The sound of a piano is heard in the adjoining room.";
        let z="The Garden is a mute Gospel.";let later="The Garden is a perpetual Gala.";
        fn row(a:&str,z:&str)->Value{
            let prefix=format!("{a} ");let mid=prefix.len()as u64;let end=mid+z.len()as u64;let root=hash(&format!("{prefix}{z}"));
            json!({"source":{"originalSha256":root,"projectionSha256":root,"prefixStart":0,"targetStart":mid,"targetEnd":end,
                "prefixSha256":hash(&prefix),"targetSha256":hash(z)},"prefix":prefix,"target":z,"first":a,"second":z,
                "firstStart":0,"firstEnd":a.len(),"secondStart":mid,"secondEnd":end})
        }
        let proof=json!({"schema":ASSERTION,"account":"11111111-1111-4111-8111-111111111111","approval":"a".repeat(64),
            "foundation":{"checkpointSha256":"b".repeat(64)},"rows":[row(earlier,a),row(z,later)]});
        let expected=[
            [a,"The sound of a piano is not heard in the adjoining room.","The Garden is heard in the adjoining room."],
            ["The Garden is not a mute Gospel.",z,"The sound of a piano is not a mute Gospel."]];
        let mut roles:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
        let mut originals:Vec<[Vec<String>;4]>=Vec::new();
        for(i,(first,second))in [(earlier,a),(z,later)].into_iter().enumerate(){
            let mut fields=std::array::from_fn(|_|Vec::new());narrative_row(first,second,i,&mut fields,true);originals.push(fields);
        }
        for round in 0..3{for i in 0..2{let label=(round+i)%3;
            roles[0].extend(originals[i][0].iter().cloned());roles[1].extend(originals[i][1].iter().cloned());roles[3].extend(originals[i][3].iter().cloned());
            roles[2].extend([format!("Assume only this source-bound assertion for the exercise: {}",expected[i][0]),expected[i][label].to_owned(),["entailed","contradicted","unknown"][label].to_owned()]);
        }}
        let mut studies=json!({});for(i,name)in ["language","narrative","continuity","revision"].iter().enumerate(){studies[*name]=json!(roles[i].join("\n"));}
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,read_bytes:10_000_000,memory_bytes:16<<20,output_bytes:10_000_000,depth:64,branches:100000},&cancel);
        let qualified=verify(&proof,&studies,&mut b)?;assert_eq!(qualified["explicitAssertionContrastGroups"],2);assert_eq!(qualified["counterfactualPremisesAreExercises"],true);
        let mut request=json!({"profile":"E07","proposal":{"architecture":{}},"samples":[]});
        let arch=&mut request["proposal"]["architecture"];
        arch["source"]=json!({"libraryDerivedWriting":proof,"ownedAssets":{"initialWriting":{"studies":studies,"declaredBoundaries":[ASSERTION_BOUNDARY]}}});
        arch["programs"]=json!({"discourse-plan":{"inputs":{"brief_tokens":{"shape":[1,256]}}}});
        let field=|literal:&str|{let mut bytes=vec![1];bytes.extend(token_bytes(literal));bytes.push(2);bytes.resize(256,0);json!({"shape":[1,256],"dtype":"int32","values":bytes})};
        let sample=json!({"stage":"stage-6","fields":{"brief_tokens":field(&roles[2][0]),"plan_tokens":field(ENTAILMENT_ARGUMENT),"statement_tokens":field(&roles[2][1]),"truth":{"shape":[1],"dtype":"f32le","values":[0]}}});
        let samples=request["samples"].as_array_mut().ok_or("test samples")?;
        for stage in 0..7{for ordinal in 0..6{if stage==6&&ordinal==0{samples.push(sample.clone());}else{samples.push(json!({"stage":format!("stage-{stage}")}));}}}
        assert_eq!(record_count(&request)?,6);admit(&request,&mut b)?;
        let mut wrong=sample;wrong["fields"]["statement_tokens"]=field(expected[0][1]);assert!(check_sample(&request,0,&wrong,&mut b).is_err());
        let mut forged=studies;forged["continuity"]=json!(roles[2].join("\n").replacen("entailed","unknown",1));
        assert!(verify(&proof,&forged,&mut b).is_err());
        assert!(assertion("The valve is open and hot.").is_none());Ok(())
    }
    #[test]
    fn balanced_source_pair_reconstructs_all_claims_without_plan_leakage()->Result<()>{
        let a="Le lac était calme.";let z="風が水面を渡った。";
        let mid=a.len()as u64;let end=mid+z.len()as u64;let root=hash(&format!("{a}{z}"));
        let row=json!({"source":{"originalSha256":root,"projectionSha256":root,"prefixStart":0,"targetStart":mid,"targetEnd":end,
            "prefixSha256":hash(a),"targetSha256":hash(z)},"prefix":a,"target":z,"first":a,"second":z,"firstStart":0,"firstEnd":mid,"secondStart":mid,"secondEnd":end});
        let proof=json!({"schema":CONTRAST,"account":"11111111-1111-4111-8111-111111111111","approval":"a".repeat(64),
            "foundation":{"checkpointSha256":"b".repeat(64)},"rows":[row]});
        let mut base:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());narrative_row(a,z,0,&mut base,true);
        let mut roles:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
        let premise=format!("Observed complete earlier span [{a}], later span [{z}]; other complete spans are unspecified.");
        for (claim,label) in [(format!("Complete span [{a}] precedes complete span [{z}]."),"entailed"),
            (format!("Complete span [{z}] precedes complete span [{a}]."),"contradicted"),
            (format!("Complete span [{z}] precedes a later occurrence of complete span [{a}]."),"unknown")]{
            for i in [0,1,3]{roles[i].extend(base[i].iter().cloned());}
            roles[2].extend([premise.clone(),claim,label.to_owned()]);
        }
        let studies=json!({"language":roles[0].join("\n"),"narrative":roles[1].join("\n"),"continuity":roles[2].join("\n"),"revision":roles[3].join("\n")});
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:1<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        let verified=verify(&proof,&studies,&mut b)?;assert_eq!(verified["balancedEntailmentRecords"],3);assert_eq!(verified["judgeArgumentIndependentOfCreativePlan"],true);
        let request=json!({"profile":"E07","proposal":{"architecture":{"source":{"libraryDerivedWriting":proof,"ownedAssets":{"initialWriting":{"studies":studies}}},"programs":{"discourse-plan":{"inputs":{"brief_tokens":{"shape":[1,256]}}}}}}});
        assert_eq!(record_count(&request)?,3);
        let field=|literal:&str|{let mut bytes=vec![1];bytes.extend(token_bytes(literal));bytes.push(2);bytes.resize(256,0);json!({"shape":[1,256],"dtype":"int32","values":bytes})};
        let mut sample=json!({"stage":"stage-6","fields":{"brief_tokens":field(&roles[2][6]),"plan_tokens":field(ENTAILMENT_ARGUMENT),"statement_tokens":field(&roles[2][7]),"truth":{"shape":[1],"dtype":"f32le","values":[2]}}});
        check_sample(&request,2,&sample,&mut b)?;
        sample["fields"]["plan_tokens"]=field(&base[1][2]);assert!(check_sample(&request,2,&sample,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn source_bound_unicode_course_requires_actual_span_and_reversible_answer()->Result<()>{
        let a="Le lac était calme.";let z="風が水面を渡った。";
        let mid=a.len()as u64;let end=mid+z.len()as u64;
        let row=json!({"source":{"originalSha256":hash(&format!("{a}{z}")),"projectionSha256":hash(&format!("{a}{z}")),
            "prefixStart":0,"targetStart":mid,"targetEnd":end,"prefixSha256":hash(a),"targetSha256":hash(z),"endOfWork":true},
            "prefix":a,"target":z,"first":a,"second":z,"firstStart":0,"firstEnd":mid,"secondStart":mid,"secondEnd":end});
        let proof=json!({"schema":"nexus.writing-library-derived-course/1","account":"11111111-1111-4111-8111-111111111111",
            "approval":"a".repeat(64),"foundation":{"checkpointSha256":"b".repeat(64)},"rows":[row]});
        let n=z.chars().count();let bytes=z.len();let brief=format!("Continue after [{a}]; next span has {n} scalars.");
        let studies=json!({"language":format!("{brief}\n{z}"),
            "narrative":format!("{brief}\nPreserve source ordering and realize the next span.\nNext span: {n} Unicode scalars; {bytes} UTF-8 bytes."),
            "continuity":format!("Only these two exact spans are known in order: [{a}] then [{z}].\nThe first exact span is [{a}].\nentailed"),
            "revision":format!("{z} [inserted extra text]\n{z}\n[{a}] then [{z}]")});
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:1<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        assert_eq!(verify(&proof,&studies,&mut b)?["originals"],json!([hash(&format!("{a}{z}"))]));
        let mut changed=proof.clone();changed["rows"][0]["secondStart"]=json!(0);
        assert!(verify(&changed,&studies,&mut b).is_err());
        let mut changed=studies.clone();changed["continuity"]=json!("invented label");
        assert!(verify(&proof,&changed,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn cross_scene_retention_requires_same_exact_separated_original_and_masks_unknown_claims()->Result<()>{
        let root=hash("neutral source identity");
        let row=|a:&str,z:&str,start:u64|{
            let mid=start+a.len()as u64;let end=mid+z.len()as u64;
            json!({"source":{"originalSha256":root,"projectionSha256":root,"prefixStart":start,"targetStart":mid,"targetEnd":end,
                "prefixSha256":hash(a),"targetSha256":hash(z),"endOfWork":false},
                "prefix":a,"target":z,"first":a,"second":z,"firstStart":start,"firstEnd":mid,"secondStart":mid,"secondEnd":end})
        };
        let(a,z)=("A lamp stood nearby.","手紙を隠した。");
        let(v,w)=("The visitor arrived.","The door remained open.");
        let rows=json!([row(a,z,0),row(v,w,600)]);
        let proof=json!({"schema":SCENE,"account":"11111111-1111-4111-8111-111111111111",
            "approval":"a".repeat(64),"foundation":{"checkpointSha256":"b".repeat(64)},"rows":rows});
        let mut roles:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
        narrative_row(a,z,0,&mut roles,false);scene_row(z,v,w,1,&mut roles,false);
        let studies=json!({"language":roles[0].join("\n"),"narrative":roles[1].join("\n"),"continuity":roles[2].join("\n"),"revision":roles[3].join("\n")});
        assert_eq!(roles[0][3],z);assert_eq!(roles[1][7],parser_prefix(z));assert_eq!(roles[2][5],"contradicted");
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:1<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        let verified=verify(&proof,&studies,&mut b)?;
        assert_eq!(verified["crossSceneRetentionExercises"],1);
        let mut invalid=proof;invalid["rows"][1]["source"]["originalSha256"]=json!("f".repeat(64));
        assert!(verify(&invalid,&studies,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn ordinary_narrative_regions_feed_exact_masked_parser_and_distinct_transition_targets()->Result<()>{
        let original="The gate fell. The river rose? 雪の鍵。風が吹いた！";
        let root=hash(original);
        let row=|a:&str,z:&str,start:u64|{
            let mid=start+a.len()as u64;let end=mid+z.len()as u64;
            json!({"source":{"originalSha256":root,"projectionSha256":root,"prefixStart":start,"targetStart":mid,"targetEnd":end,
                "prefixSha256":hash(a),"targetSha256":hash(z),"endOfWork":false},
                "prefix":a,"target":z,"first":a,"second":z,"firstStart":start,"firstEnd":mid,"secondStart":mid,"secondEnd":end})
        };
        let(a,z)=("The gate fell. ","The river rose? ");let(v,w)=("雪の鍵。","風が吹いた！");
        let rows=json!([row(a,z,0),row(v,w,(a.len()+z.len())as u64)]);
        let proof=json!({"schema":NARRATIVE,"account":"11111111-1111-4111-8111-111111111111",
            "approval":"a".repeat(64),"foundation":{"checkpointSha256":"b".repeat(64)},"rows":rows});
        let mut roles:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
        narrative_row(a,z,0,&mut roles,false);narrative_row(v,w,1,&mut roles,false);
        let studies=json!({"language":roles[0].join("\n"),"narrative":roles[1].join("\n"),"continuity":roles[2].join("\n"),"revision":roles[3].join("\n")});
        assert_ne!(roles[1][1],roles[1][5]);
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,memory_bytes:1<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        let verified=verify(&proof,&studies,&mut b)?;
        assert_eq!(verified["sourceRegions"],2);assert_eq!(verified["distinctSourceWorks"],1);
        let request=json!({"profile":"E07","proposal":{"architecture":{"source":{"libraryDerivedWriting":proof,
            "ownedAssets":{"initialWriting":{"studies":studies}}}}}});
        let prefix=&roles[1][3];
        assert!(prefix.ends_with("\"claims\":"));assert!(!prefix.contains("\"negative\""));
        let tensor=|mut values:Vec<i64>,target:bool|{
            values.resize(256,if target{-100}else{0});json!({"shape":[1,256],"dtype":if target{"f32le"}else{"int32"},"values":values})
        };
        let mut literal=vec![1];literal.extend(token_bytes(z));literal.push(2);
        let target=token_bytes(prefix);let mut tokens=vec![1];tokens.extend(&target);
        let sample=json!({"stage":"stage-5","fields":{"source_text":tensor(literal,false),"tokens":tensor(tokens,false),"targets":tensor(target.clone(),true)}});
        check_sample(&request,0,&sample,&mut b)?;
        let mut changed=sample.clone();changed["fields"]["targets"]["values"][target.len()]=json!(2);
        assert!(check_sample(&request,0,&changed,&mut b).is_err());
        let mut duplicate=proof.clone();duplicate["rows"][1]=duplicate["rows"][0].clone();
        assert!(verify(&duplicate,&studies,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn expanded_actual_source_spans_retain_more_than_four_records_and_256_tokens()->Result<()>{
        let flag=std::sync::atomic::AtomicBool::new(false);
        let limits=crate::operative::Limits{work:64<<20,read_bytes:2<<20,output_bytes:2<<20,memory_bytes:32<<20,branches:1024,depth:32};
        let mut b=Budget::new(limits,&flag);
        let mut rows=Vec::new();let mut roles:[Vec<String>;4]=std::array::from_fn(|_|Vec::new());
        for i in 0..6{
            let a=format!("{} transition-{i}.","PriorObservedLongRun".repeat(20));
            let z=format!("{} result-{i}.","後続".repeat(30));
            let root=hash(&format!("{a}{z}"));
            let mid=a.len()as u64;let end=mid+z.len()as u64;
            rows.push(json!({"source":{"originalSha256":root,"projectionSha256":root,"prefixStart":0,
                "targetStart":mid,"targetEnd":end,"prefixSha256":hash(&a),"targetSha256":hash(&z),"endOfWork":true},
                "prefix":a,"target":z,"first":a,"second":z,"firstStart":0,"firstEnd":mid,"secondStart":mid,"secondEnd":end}));
            narrative_row(&a,&z,i,&mut roles,true);
        }
        let proof=json!({"schema":EXPANDED,"account":"11111111-1111-4111-8111-111111111111",
            "approval":"a".repeat(64),"foundation":{"checkpointSha256":"b".repeat(64)},"rows":rows});
        let studies=json!({"language":roles[0].join("\n"),"narrative":roles[1].join("\n"),"continuity":roles[2].join("\n"),"revision":roles[3].join("\n")});
        assert_eq!(verify(&proof,&studies,&mut b)?["sourceRegions"],6);
        assert!(roles.iter().flatten().any(|field|field.len()>254));
        let extent=roles.iter().flatten().map(|field|field.len()+2).max().unwrap().div_ceil(128)*128;
        let request=json!({"profile":"E07","proposal":{"architecture":{"source":{"libraryDerivedWriting":proof,
            "ownedAssets":{"initialWriting":{"studies":studies}}},"programs":{"discourse-plan":{"inputs":{"brief_tokens":{"shape":[1,extent]}}}}}}});
        let mut literal=vec![1];literal.extend(token_bytes(&roles[0][1]));literal.push(2);
        let answer=token_bytes(&roles[1][3]);let mut tokens=vec![1];tokens.extend(&answer);
        let tensor=|mut values:Vec<i64>,target:bool|{
            values.resize(extent,if target{-100}else{0});json!({"shape":[1,extent],"dtype":if target{"f32le"}else{"int32"},"values":values})
        };
        let sample=json!({"stage":"stage-5","fields":{"source_text":tensor(literal,false),"tokens":tensor(tokens,false),"targets":tensor(answer.clone(),true)}});
        check_sample(&request,0,&sample,&mut b)?;
        let mut changed=sample.clone();changed["fields"]["targets"]["values"][answer.len()]=json!(2);
        assert!(check_sample(&request,0,&changed,&mut b).is_err());
        let mut old=request["proposal"]["architecture"]["source"]["libraryDerivedWriting"].clone();old["schema"]=json!(NARRATIVE);
        assert!(verify(&old,&request["proposal"]["architecture"]["source"]["ownedAssets"]["initialWriting"]["studies"],&mut b).is_err());
        Ok(())
    }

}
