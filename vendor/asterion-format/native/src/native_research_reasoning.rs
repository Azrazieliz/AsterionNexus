//! Generic evidence-directed graph exploration and bounded preference update.
//! The calling E09 file owns semantic relation mappings, goal vocabulary and
//! search strategy. This primitive does not parse source language, access the
//! network, choose canonical IDs or confer owner authority.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use unicode_normalization::UnicodeNormalization;

const ROLES:[&str;21]=["title","alias","franchise","parent","sequel","prequel","adaptation","spinOff","continuity","roster","affiliation","classification","transformation","identity","portraitAttribution",
    "biography","personality","species","occupation","ability","relationship"];
const CHARACTER_FACTS:[&str;6]=["biography","personality","species","occupation","ability","relationship"];
fn label(v:&Value)->Option<&str>{v.as_str().filter(|s|!s.trim().is_empty()&&s.len()<=2048&&!s.chars().any(char::is_control))}
fn normalize(s:&str)->String{s.nfc().collect::<String>().to_lowercase().split_whitespace().collect::<Vec<_>>().join(" ")}
fn bounded(v:&Value,key:&str,max:u64)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|n|*n>0&&*n<=max).ok_or("E_RESOURCE: research policy extent")?)?)}
fn rows<'a>(v:&'a Value,max:usize)->Result<&'a [Value]>{
    v.as_array().filter(|r|r.len()<=max).map(Vec::as_slice).ok_or_else(||"E_RESOURCE: bounded research population".into())
}
fn digest(domain:&str,v:&Value,b:&mut Budget<'_>)->Result<String>{
    b.charge(super::value_bytes(v,b.limits.memory_bytes,0)?.div_ceil(8)+1,0)?;operative::digest(domain,v)
}
fn endpoint(v:&Value)->Option<&str>{
    match v["kind"].as_str()?{
        "pinned-correspondence"|"proposed-correspondence"=>label(&v["id"]),
        "local-source-mention"=>label(&v["anchor"]["literal"]),
        "exact-literal"|"pinned-typed-value"=>label(&v["value"]),
        _=>None,
    }
}
fn source_hash(a:&Value)->Option<&str>{
    a["source"]["original"]["sha256"].as_str().filter(|h|h.len()==64&&h.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))
}
fn identity(v:&Value)->Option<String>{
    if v["kind"]=="pinned-correspondence"{
        let owner=label(&v["namespace"])?;let id=label(&v["id"])?;
        // Keep ordinary IDs stable. Enclose separator-bearing pairs and
        // reserve the unpinned provisional prefix so they cannot coalesce.
        if owner.contains(':')||id.contains(':')||owner=="provisional"{
            Some(format!("pinned:{}:{owner}:{id}",owner.len()))
        }else{Some(format!("{owner}:{id}"))}
    }else{None}
}
fn same(a:&Value,c:&Value)->bool{
    if a["kind"]=="pinned-correspondence"||c["kind"]=="pinned-correspondence"{
        return matches!((identity(a),identity(c)),(Some(a),Some(c)) if a==c);
    }
    // A name match is only a provisional exploration anchor. It never
    // establishes co-reference or canonical admission.
    matches!((endpoint(a),endpoint(c)),(Some(a),Some(c)) if normalize(a)==normalize(c))
}
fn known_class(policy:&Value,value:&str)->Option<String>{
    let s=normalize(value);policy["classValues"].as_object()?.iter()
        .find(|(k,_)|normalize(k)==s).and_then(|(_,v)|v.as_str()).filter(|v|matches!(*v,"Major"|"Supporting"|"Minor")).map(str::to_owned)
}

#[derive(Clone)]
struct Edge<'a>{role:&'a str,left:&'a Value,right:&'a Value,left_label:&'a str,right_label:&'a str,claim:&'a Value,source:&'a str,contested:bool}
fn original_label<'a>(claim:&'a Value,side:&str)->Option<&'a str>{
    let value=&claim[side];
    if value["kind"]!="pinned-correspondence"{return endpoint(value);}
    // Identity keys are opaque and are not aliases or human-readable names.
    // Only use the spelling recovered by E07 from this exact source window.
    let anchor=&claim[if side=="subject"{"subjectMention"}else{"objectMention"}];
    let span=&claim["source"]["original"];
    let spelling=label(&anchor["literal"])?;
    let start=anchor["startScalar"].as_u64()?;let end=anchor["endScalar"].as_u64()?;
    if identity(value).is_none()||anchor["sha256"]!=span["sha256"]||start<span["startScalar"].as_u64()?||
        end>span["endScalar"].as_u64()?||end.checked_sub(start)?!=spelling.chars().count()as u64{return None;}
    Some(spelling)
}
fn edge_scope<'a>(policy:&'a Value,claims:&'a [Value],comparisons:&[Value],b:&mut Budget<'_>)->Result<Vec<Edge<'a>>>{
    let properties=policy["relations"].as_object().ok_or("E_TYPE: owned research relation vocabulary")?;
    let mut contested=BTreeSet::new();
    for pair in comparisons{
        b.charge(1,0)?;
        if matches!(pair["kind"].as_str(),Some("potential-source-contradiction"|"contradictory-source-assertions")){
            for side in ["left","right"]{contested.insert(digest("research-claim-anchor",&pair[side]["anchor"],b)?);}
        }
    }
    let mut out=Vec::new();
    for claim in claims{
        b.branch()?;
        if claim["origin"]!="parser-observation-not-world-fact"||claim["eligible"]!=true||
            claim["assertion"]["commitment"]!="asserted"{continue;}
        let Some(p)=claim["predicate"]["property"].as_str()else{continue;};
        let Some(rule)=properties.get(p)else{continue;};
        let role=operative::field(rule,"role")?;
        if !ROLES.contains(&role){return Err("E_TYPE: unknown owned research semantic role".into());}
        let (a,z)=match rule["direction"].as_str(){Some("forward")=>("subject","object"),Some("reverse")=>("object","subject"),_=>return Err("E_TYPE: owned relation orientation".into())};
        let (left,right)=(&claim[a],&claim[z]);
        let Some(source)=source_hash(claim)else{return Err("E_EVIDENCE: attributed assertion has no exact original source pin".into());};
        let (Some(left_label),Some(right_label))=(original_label(claim,a),original_label(claim,z))else{continue;};
        let anchor=digest("research-claim-anchor",&claim["anchor"],b)?;
        let conflict=contested.contains(&anchor)||claim["assertion"]["polarity"]!="positive";
        out.push(Edge{role,left,right,left_label,right_label,claim,source,contested:conflict});
    }
    Ok(out)
}
fn graph_evidence(edge:&Edge<'_>)->Value{
    let mut evidence=json!({"role":edge.role,"sourceSha256":edge.source,"anchor":edge.claim["anchor"],"subject":edge.left,"object":edge.right,
        "contested":edge.contested,"sourceAssertion":edge.claim["assertion"],"lineage":edge.claim["lineageEvidence"]});
    if edge.left["kind"]=="pinned-correspondence"{evidence["subjectLabel"]=json!(edge.left_label);}
    if edge.right["kind"]=="pinned-correspondence"{evidence["objectLabel"]=json!(edge.right_label);}
    evidence
}
// A portrait association requires an actual E07 asserted relation with
// a literal content digest or an exact acquired original locator. A title,
// search snippet, filename or approximate name match cannot supply it.
fn exact_digest(value:&str)->bool{
    value.len()==64&&value.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))
}
// Independently authored region annotations may pin a native mask digest
// in the same actual original reference. Never infer the region from the
// order of names, search thumbnails or the candidate's own comparison.
fn portrait_reference<'a>(edge:&Edge<'a>)->Option<(&'a str,Option<&'a str>)>{
    if edge.role!="portraitAttribution"||edge.contested||edge.claim["lineageEvidence"]["status"]!="pinned"{return None;}
    if !matches!(edge.right["kind"].as_str(),Some("exact-literal"|"pinned-typed-value")){return None;}
    let value=label(&edge.right["value"])?;
    let (locator,mask)=if let Some((locator,mask))=value.rsplit_once("#asterion-mask="){
        if !exact_digest(mask){return None;}(locator,Some(mask))
    }else{(value,None)};
    if exact_digest(locator)||locator.starts_with("https://")||locator.starts_with("http://"){Some((locator,mask))}else{None}
}
fn attributed_portrait_hit(references:&BTreeSet<&str>,locator:&str,hit:&Value)->bool{
    if references.contains(locator){return true;}
    let pin=&hit["originalPin"];
    // Only the exact digest already declared by the ordinary pinned source
    // formats can prioritize a digest-based attribution. The capture still
    // validates this pin against the actual signed source rights and bytes.
    let digest=match (pin["contract"].as_str(),pin["sourceKind"].as_str()){
        (Some("asterion.nexus-corpus/1"),Some("NEXUS"))=>pin["originalSha256"].as_str(),
        (Some("asterion.web-original/1"),Some("HTTPS-PINNED"))=>pin["remoteSha256"].as_str(),
        _=>None,
    };
    digest.is_some_and(|value|exact_digest(value)&&references.contains(value))
}
fn eligible_portrait_hit(attributed:bool,tried_anywhere:bool,tried_for_goal:bool)->bool{
    !tried_for_goal&&(!tried_anywhere||attributed)
}
fn same_attributed_identity(member:&Edge<'_>,portrait:&Edge<'_>)->bool{
    // Cross-source co-reference is established only by an exact pinned
    // identity. Unpinned references must bind the same original mention.
    if let (Some(a),Some(b))=(identity(member.right),identity(portrait.left)){return a==b;}
    member.source==portrait.source&&member.right["kind"]=="local-source-mention"&&
        portrait.left["kind"]=="local-source-mention"&&member.right["anchor"].is_object()&&member.right["anchor"]==portrait.left["anchor"]
}
/// Series attribution uses the same exact identity discipline as Character
/// attribution. Display-title coincidence is not a shared series endpoint.
fn same_series_endpoint(member:&Edge<'_>,claim:&Edge<'_>,right:bool)->bool{
    let value=if right{claim.right}else{claim.left};
    if let (Some(a),Some(b))=(identity(member.left),identity(value)){return a==b;}
    member.source==claim.source&&member.left["kind"]=="local-source-mention"&&
        value["kind"]=="local-source-mention"&&member.left["anchor"].is_object()&&member.left["anchor"]==value["anchor"]
}
fn series_endpoint_key(value:&Value,source:&str,b:&mut Budget<'_>)->Result<Option<String>>{
    if let Some(pin)=identity(value){return Ok(Some(format!("pinned:{pin}")));}
    if value["kind"]=="local-source-mention"&&value["anchor"].is_object(){
        return Ok(Some(format!("original:{}",digest("research-local-series-endpoint",&json!({
            "source":source,"anchor":value["anchor"]
        }),b)?)));
    }
    Ok(None)
}
// Honor a Character name only as a research objective. A roster member
// needs an asserted series membership plus that exact spelling or an alias
// linked by the same pinned identity or original mention, not a title hit.
#[derive(Clone,Copy,Debug,Eq,PartialEq)]
enum SubjectMatch{Whole,Compound}
fn wanted_label_fragments(wanted:&str)->BTreeSet<&str>{
    let mut parts=BTreeSet::from([wanted]);
    for (boundary,_) in wanted.match_indices(' '){
        parts.insert(&wanted[..boundary]);parts.insert(&wanted[boundary+1..]);
    }
    parts
}
fn requested_member(member:&Edge<'_>,aliases:&[&Edge<'_>],wanted:&str,b:&mut Budget<'_>)->Result<Option<SubjectMatch>>{
    if member.contested||member.role!="roster"{return Ok(None);}
    let member_name=normalize(member.right_label);
    if member_name==wanted{return Ok(Some(SubjectMatch::Whole));}
    let mut names=BTreeSet::from([member_name]);
    for alias in aliases{
        b.branch()?;
        if !alias.contested&&alias.role=="alias"&&same_attributed_identity(member,alias){
            let name=normalize(alias.right_label);
            if name==wanted{return Ok(Some(SubjectMatch::Whole));}
            names.insert(name);
        }
    }
    for (boundary,_) in wanted.match_indices(' '){
        b.branch()?;
        // Never shorten a label or use an arbitrary subset of its tokens.
        let left=&wanted[..boundary];let right=&wanted[boundary+1..];
        if left!=right&&names.contains(left)&&names.contains(right){return Ok(Some(SubjectMatch::Compound));}
    }
    Ok(None)
}
// A typed series is a filter, not evidence. Match it against the roster
// source's series label, or against an independently attributed title for
// that same series endpoint. A same-name title on another node is not enough.
fn requested_subject_series(member:&Edge<'_>,titles:&[&Edge<'_>],wanted:&str,b:&mut Budget<'_>)->Result<bool>{
    if normalize(member.left_label)==wanted{return Ok(true);}
    for title in titles{
        b.branch()?;
        if same_series_endpoint(member,title,false){return Ok(true);}
    }
    Ok(false)
}
fn grounded_subject_key(member:&Edge<'_>,b:&mut Budget<'_>)->Result<String>{
    if let Some(exact)=identity(member.right){return Ok(format!("pinned:{exact}"));}
    // Only the same original mention establishes unpinned co-reference.
    // For weaker endpoint kinds, retain the exact statement occurrence too.
    let local=member.right["kind"]=="local-source-mention"&&member.right["anchor"].is_object();
    let occurrence=if local{&member.right["anchor"]}else{&member.claim["anchor"]};
    digest("research-exact-subject-mention",&json!({"source":member.source,"kind":member.right["kind"],
        "occurrence":occurrence,"endpoint":if local{Value::Null}else{member.right.clone()}}),b)
}
fn roster_group_key(member:&Edge<'_>,subject:bool,b:&mut Budget<'_>)->Result<String>{
    // Preserve all existing pinned identities/keys. Unpinned same-spelling
    // members are distinct until E07 provides an actual common identity pin.
    let member_key=match identity(member.right){Some(pin)=>pin,None=>format!("provisional:{}",grounded_subject_key(member,b)?)};
    if !subject{return Ok(member_key);}
    let series=if let Some(pin)=identity(member.left){pin}else{
        let local=member.left["kind"]=="local-source-mention"&&member.left["anchor"].is_object();
        let occurrence=if local{&member.left["anchor"]}else{&member.claim["anchor"]};
        format!("provisional:{}",digest("research-exact-series-mention",&json!({
            "source":member.source,"kind":member.left["kind"],"occurrence":occurrence,
            "endpoint":if local{Value::Null}else{member.left.clone()}
        }),b)?)
    };
    digest("research-subject-member-scope",&json!({"series":series,"member":member_key}),b)
}
fn unambiguous_subject_members(matches:&[(usize,SubjectMatch,String)])->BTreeSet<usize>{
    let unique=matches.iter().map(|(_,_,key)|key.as_str()).collect::<BTreeSet<_>>().len()==1;
    // Keep an exact whole-name result as a provisional candidate for owner
    // review. A compound reading has no automatic effect when ambiguous.
    matches.iter().filter_map(|(index,kind,_)|(*kind==SubjectMatch::Whole||unique).then_some(*index)).collect()
}
fn add_goal(goals:&mut Vec<Value>,seen:&mut BTreeSet<String>,subject:&str,role:&str,kind:&str,policy:&Value,b:&mut Budget<'_>)->Result<()>{
    add_scoped_goal(goals,seen,subject,role,kind,None,policy,b)
}
fn add_scoped_goal(goals:&mut Vec<Value>,seen:&mut BTreeSet<String>,subject:&str,role:&str,kind:&str,candidate:Option<&str>,policy:&Value,b:&mut Budget<'_>)->Result<()>{
    let phrases=policy["queryPhrases"].as_object().ok_or("E_TYPE: owned research query vocabulary")?;
    let phrase=label(phrases.get(role).ok_or("E_INCOMPLETE: no owned search strategy for required relation")?).ok_or("E_TYPE: owned search phrase")?;
    let mut identity=json!({"subject":normalize(subject),"role":role,"kind":kind});
    if let Some(candidate)=candidate{
        if role!="portrait"||kind!="image"||!exact_digest(candidate){return Err("E_TYPE: exact provisional Character portrait goal".into());}
        identity["candidateKey"]=json!(candidate);
    }
    let key=digest("research-goal",&identity,b)?;
    if seen.insert(key.clone()){
        let mut goal=json!({"key":key,"subject":subject,"role":role,"kind":kind,"query":format!("{subject} {phrase}")});
        if let Some(candidate)=candidate{goal["candidateKey"]=json!(candidate);}
        goals.push(goal);
    }
    Ok(())
}
// A single identifying portrait is not reconstruction coverage. Search for
// independently authored evidence of other aspects of the same Character.
// These are retrieval objectives, never claims about the source's actual view.
fn add_subject_reference_goal(goals:&mut Vec<Value>,seen:&mut BTreeSet<String>,subject:&str,candidate:&str,purpose:&str,b:&mut Budget<'_>)->Result<()>{
    if !exact_digest(candidate){return Err("E_TYPE: exact Character reference objective".into());}
    let identity=json!({"subject":normalize(subject),"role":"portrait","kind":"image","candidateKey":candidate,"referencePurpose":purpose});
    let key=digest("research-goal",&identity,b)?;
    if seen.insert(key.clone()){
        goals.push(json!({"key":key,"subject":subject,"role":"portrait","kind":"image",
            "candidateKey":candidate,"referencePurpose":purpose,"query":format!("{subject} {purpose}")}));
    }
    Ok(())
}
fn features(candidate:&Value)->Vec<String>{
    let mut keys=BTreeSet::from(["global".to_owned()]);
    for (field,role) in [("classification","classification"),("continuity","continuity"),("affiliations","affiliation"),("franchise","franchise")]{
        if let Some(s)=label(&candidate[field]){keys.insert(format!("{role}:{}",normalize(s)));}
        if let Some(values)=candidate[field].as_array(){for s in values.iter().filter_map(label){keys.insert(format!("{role}:{}",normalize(s)));}}
    }
    keys.into_iter().collect()
}
fn preference(candidate:&Value,model:&Value)->Value{
    let mut positive=0.0;let mut negative=0.0;let mut total=0u64;let mut used=Vec::new();
    for f in features(candidate){
        if let Some(row)=model["counts"].get(&f){
            let p=row["include"].as_u64().unwrap_or(0);let n=row["exclude"].as_u64().unwrap_or(0);
            let weight=if f=="global"{0.25}else{1.0};
            positive+=weight*p as f64;negative+=weight*n as f64;total=total.max(p.saturating_add(n));used.push(f);
        }
    }
    let score=(1.0+positive)/(2.0+positive+negative);
    json!({"probability":score,"support":total,"features":used,"suggestion":if total<4{"undecided"}else if score>=0.7{"include"}else if score<=0.3{"exclude"}else{"undecided"},
        "ownerAuthorized":false,"model":"smoothed-observed-owner-decisions"})
}
fn learn(policy:&Value,input:&Value,b:&mut Budget<'_>)->Result<Value>{
    let max=bounded(policy,"maximumPreferenceFeatures",65536)?;
    let previous=input["preferences"]["counts"].as_object().ok_or("E_TYPE: actual prior preference counts")?;
    if previous.len()>max{return Err("E_RESOURCE: preference feature capacity".into());}
    let mut counts=previous.clone();
    let submission=&input["submission"];
    let rows=rows(&submission["decisions"],bounded(policy,"maximumCandidates",4096)?)?;
    let mut seen=BTreeSet::new();
    for row in rows{
        b.branch()?;
        let key=operative::field(row,"key")?;
        if !seen.insert(key){return Err("E_EVIDENCE: duplicate decision in owner submission".into());}
        let decision=match row["decision"].as_str(){Some("include")=>"include",Some("exclude")=>"exclude",Some("undecided")=>continue,_=>return Err("E_TYPE: owner selection state".into())};
        for feature in features(&row["candidate"]){
            b.charge(1,0)?;
            if counts.len()>=max&&!counts.contains_key(&feature){continue;} // existing features keep their historical counts
            let counter=counts.entry(feature).or_insert_with(||json!({"include":0,"exclude":0}));
            let n=counter[decision].as_u64().ok_or("E_INTEGRITY: preference count")?;
            counter[decision]=json!(n.checked_add(1).ok_or("E_LIMIT: owner preference count")?);
        }
    }
    Ok(json!({"schema":"asterion.research-preferences/1","counts":counts,
        "submission":submission["digest"],"ownerAuthorityChanged":false,"canonicalWrite":false}))
}

// Cross-original comparison over actual E08 subject-region features and
// calibrated visible family observations. Same-image duplicate calibration
// cannot be reused as cross-image identity calibration.
fn portrait_comparison(policy:&Value,input:&Value,b:&mut Budget<'_>)->Result<Value>{
    let left=&input["left"];let right=&input["right"];
    let mut result=json!({"schema":"asterion.portrait-comparison/1","leftSource":left["originalSha256"],"rightSource":right["originalSha256"],
        "producer":left["producer"],"taxonomyRevision":left["taxonomyRevision"],"leftReceipt":left["receipt"],"rightReceipt":right["receipt"],
        "leftRegion":left["region"],"rightRegion":right["region"],"leftMaskDigest":left["maskDigest"],"rightMaskDigest":right["maskDigest"],
        "state":"unresolved","features":null,"probability":null,"calibration":null,"canonicalWrite":false,"identityVerified":false});
    if left["schema"]!="asterion.research-portrait-observation/1"||right["schema"]!=left["schema"]||
        left["state"]!="single-grounded-subject"||right["state"]!=left["state"]||left["producer"]!=right["producer"]||
        left["taxonomyRevision"]!=right["taxonomyRevision"]||left["originalSha256"]==right["originalSha256"]||
        left["producer"].is_null()||left["taxonomyRevision"].is_null(){return Ok(result);}
    let a=rows(&left["feature"],65536)?;let c=rows(&right["feature"],65536)?;
    if a.is_empty()||a.len()!=c.len(){return Ok(result);}
    let mut dot=0.0;let mut norm_a=0.0;let mut norm_c=0.0;
    for (x,y) in a.iter().zip(c){
        b.charge(1,0)?;
        let x=super::numeric(x)?;let y=super::numeric(y)?;
        dot+=x*y;norm_a+=x*x;norm_c+=y*y;
    }
    if !dot.is_finite()||!norm_a.is_finite()||!norm_c.is_finite()||norm_a<=0.0||norm_c<=0.0{return Ok(result);}
    let cosine=(dot/(libm::sqrt(norm_a)*libm::sqrt(norm_c))).clamp(-1.0,1.0);
    if !cosine.is_finite(){return Ok(result);}
    let a=left["visibleFamilies"].as_object().ok_or("E_EVIDENCE: actual visible family observations")?;
    let c=right["visibleFamilies"].as_object().ok_or("E_EVIDENCE: actual visible family observations")?;
    if a.len()>4096||c.len()>4096{return Err("E_RESOURCE: portrait comparable families".into());}
    let mut common=0usize;let mut agreement=0.0;let mut comparisons=Vec::new();
    for (family,x) in a{
        b.charge(1,0)?;
        let Some(y)=c.get(family)else{continue;};
        if x["calibration"]!=y["calibration"]||x["calibration"].is_null(){continue;}
        let terms=|v:&Value|->Result<BTreeSet<String>>{
            rows(&v["values"],4096)?.iter().map(|value|label(value).map(str::to_owned).ok_or_else(||"E_EVIDENCE: observed canonical family term".into())).collect()
        };
        let xs=terms(x)?;let ys=terms(y)?;if xs.is_empty()||ys.is_empty(){continue;}
        b.charge((xs.len()+ys.len())as u64,0)?;
        let shared=xs.intersection(&ys).count();let total=xs.union(&ys).count();
        let similarity=shared as f64/total as f64;
        common+=1;agreement+=similarity;
        comparisons.push(json!({"family":family,"left":xs,"right":ys,"jaccard":similarity,"calibration":x["calibration"]}));
    }
    if common==0{return Ok(result);}
    let coverage=common as f64/(a.len()+c.len()-common)as f64;
    let features=[cosine,agreement/common as f64,coverage];
    result["features"]=json!({"featureCosine":features[0],"meanFamilyJaccard":features[1],"sharedFamilyFraction":features[2]});
    result["commonFamilies"]=json!(common);result["familyComparisons"]=json!(comparisons);
    result["state"]=json!("measured-not-calibrated");
    let Some(cal)=policy.get("portraitCalibration").filter(|v|!v.is_null())else{return Ok(result);};
    if cal["schema"]!="asterion.portrait-reference-calibration/1"||cal["comparisonSchema"]!=result["schema"]||
        cal["independent"]!=true||cal["producer"]!=left["producer"]||cal["taxonomyRevision"]!=left["taxonomyRevision"]||
        cal["evidence"].as_array().is_none_or(Vec::is_empty){return Ok(result);}
    let minimum=cal["minimumCommonFamilies"].as_u64().filter(|n|*n>0).ok_or("E_EVIDENCE: acquired portrait common-family support policy")?;
    if (common as u64)<minimum{return Ok(result);}
    let coeff=rows(&cal["logistic_coefficients"],4)?;
    if coeff.len()!=4{return Err("E_TYPE: exact cross-original portrait coefficient shape".into());}
    let mut logit=super::numeric(&coeff[0])?;
    for (i,x) in features.iter().enumerate(){logit+=super::numeric(&coeff[i+1])?*x;}
    let positive=super::numeric(&cal["minimum_same_probability"])?;let negative=super::numeric(&cal["maximum_distinct_probability"])?;
    if !logit.is_finite()||negative<0.0||positive>1.0||positive<=negative{return Err("E_EVIDENCE: invalid acquired portrait discrimination domain".into());}
    let probability=1.0/(1.0+libm::exp(-logit.clamp(-700.0,700.0)));
    result["calibration"]=json!({"revision":cal["revision"],"producer":cal["producer"],"evidence":cal["evidence"],"independentEvaluation":cal["independentEvaluation"],
        "minimumReferenceWorks":cal["minimumReferenceWorks"]});
    result["probability"]=json!(probability);result["state"]=json!(if probability>=positive{"same-under-calibrated-scope"}else if probability<=negative{"distinct-under-calibrated-scope"}else{"ambiguous"});
    Ok(result)
}

// The ordinary E09 caller derives these hints from its signed journal and
// rechecks the exact selected hit before any effect. Earlier callers without
// a remaining grant projection retain their previous planning behaviour.
fn original_fits(hit:&Value,remaining:Option<u64>)->bool{
    match (remaining,hit["originalPin"]["originalBytes"].as_u64()){
        (Some(room),Some(bytes))=>bytes<=room,
        _=>true,
    }
}
// Distinct source identities may share a name before any CH exists.
// Bind the exact overlapping proposal keys for explicit owner review;
// a spelling or alias alone must neither merge nor authorize them.
fn mark_roster_overlaps(candidates:&mut [Value],b:&mut Budget<'_>)->Result<()>{
    let mut names=BTreeMap::<String,BTreeSet<String>>::new();
    let mut retained=0u64;
    for row in candidates.iter(){
        let key=operative::field(row,"key")?;
        for value in std::iter::once(&row["name"]).chain(rows(&row["aliases"],4096)?.iter()){
            let name=crate::canonical_series::normalize(value.as_str().ok_or("E_TYPE: actual provisional name")?)?;
            let size=u64::try_from(name.len()+key.len()+768)?;
            retained=retained.checked_add(size).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: provisional name overlap index")?;
            b.charge(size.div_ceil(16)+1,0)?;
            names.entry(name).or_default().insert(key.to_owned());
        }
    }
    let mut overlaps=BTreeMap::<String,BTreeSet<String>>::new();
    for(name,keys)in names{
        if keys.len()<2{continue;}
        let group=digest("research-provisional-name-group",&json!({"name":name,"keys":keys}),b)?;
        for key in keys{overlaps.entry(key).or_default().insert(group.clone());}
    }
    for row in candidates{
        if let Some(groups)=overlaps.get(operative::field(row,"key")?){
            row["rosterNameOverlap"]=json!(digest("research-provisional-name-overlap",&json!(groups),b)?);
        }
    }
    Ok(())
}

pub(super) fn reason(policy:&Value,input:&Value,b:&mut Budget<'_>)->Result<Value>{
    if input["operation"]=="comparePortrait"{return portrait_comparison(policy,input,b);}
    let maximum_claims=bounded(policy,"maximumClaims",32768)?;
    let maximum_candidates=bounded(policy,"maximumCandidates",4096)?;
    let maximum_goals=bounded(policy,"maximumGoals",32768)?;
    let maximum_hits=bounded(policy,"maximumHits",4096)?;
    let live=super::value_bytes(input,b.limits.memory_bytes,0)?.checked_add(super::value_bytes(policy,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: research evidence extent")?;
    // The result may retain several role-specific views of each claim; a
    // conservative working-set admission prevents unbounded graph projection.
    let workspace=live.checked_mul(12).and_then(|n|n.checked_add((maximum_candidates as u64)*16384)).and_then(|n|n.checked_add(2<<20)).ok_or("E_LIMIT: research workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: bounded research graph and evidence views".into());}
    b.charge(live.div_ceil(8)+1,0)?;
    if input["operation"]=="learn"{return learn(policy,input,b);}
    if input["operation"]!="plan"{return Err("E_TYPE: research reasoning operation".into());}
    let objective=&input["objective"];
    let reference=label(&objective["reference"]).ok_or("E_TYPE: exact research reference")?;
    let subject=objective["mode"]=="character-subject";
    let wanted=if subject{normalize(reference)}else{String::new()};
    let series_hint=if subject{label(&objective["seriesHint"])}else{None};
    let wanted_series=series_hint.map(normalize);
    let subject_query=series_hint.map(|hint|format!("{reference} {hint}"));
    let evidence=&input["reconciliation"];
    let empty=Vec::new();
    let (claims,comparisons)=if evidence.is_null(){(empty.as_slice(),empty.as_slice())}else{
        if evidence["schema"]!="asterion.factual-reconciliation/1"||evidence["authorityChanged"]!=false||evidence["externalTruthAsserted"]!=false{
            return Err("E_EVIDENCE: only attributed native WP06 source reconciliation is admissible".into());
        }
        (rows(&evidence["assertions"],maximum_claims)?,rows(&evidence["compared"],maximum_claims.saturating_mul(16))?)
    };
    let edges=edge_scope(policy,claims,comparisons,b)?;
    let mut roots=Vec::new();
    let matching_members=if subject{
        let fragments=wanted_label_fragments(&wanted);
        let aliases=edges.iter().filter(|e|!e.contested&&e.role=="alias"&&fragments.contains(normalize(e.right_label).as_str()))
            .collect::<Vec<_>>();
        let titles=edges.iter().filter(|e|!e.contested&&matches!(e.role,"title"|"alias")&&
            wanted_series.as_ref().is_some_and(|wanted|normalize(e.right_label)==*wanted)).collect::<Vec<_>>();
        let mut matches=Vec::new();
        for (index,e) in edges.iter().enumerate(){
            b.branch()?;
            if let Some(kind)=requested_member(e,&aliases,&wanted,b)?{
                if let Some(wanted)=&wanted_series{
                    if !requested_subject_series(e,&titles,wanted,b)?{continue;}
                }
                matches.push((index,kind,grounded_subject_key(e,b)?));
            }
        }
        let members=unambiguous_subject_members(&matches);
        for index in &members{roots.push(edges[*index].left);}
        members
    }else{
        for e in &edges{
            b.charge(1,0)?;
            if !e.contested&&matches!(e.role,"title"|"alias")&&normalize(e.right_label)==normalize(reference){roots.push(e.left);}
            if !e.contested&&e.role=="roster"&&normalize(e.left_label)==normalize(reference){roots.push(e.left);}
        }
        BTreeSet::new()
    };
    // A pinned canonical selector is an identity constraint, not a title
    // resemblance. An explicit source assertion can propose a match only.
    let matches_root=|v:&Value,name:&str|(!subject&&normalize(name)==normalize(reference))||roots.iter().any(|r|same(r,v));
    let mut exact_series=BTreeSet::new();
    let mut title_only=BTreeSet::new();
    if subject{
        for index in &matching_members{
            b.branch()?;
            let member=&edges[*index];
            if let Some(key)=series_endpoint_key(member.left,member.source,b)?{exact_series.insert(key);}
            if identity(member.left).is_none(){
                if let Some(name)=endpoint(member.left){title_only.insert(normalize(name));}
            }
        }
    }
    let mut series=BTreeMap::<String,Value>::new();
    let mut names=if subject{BTreeSet::new()}else{BTreeSet::from([reference.to_owned()])};
    let mut related=BTreeMap::<String,Value>::new();let mut roster=BTreeMap::<String,Vec<&Edge<'_>>>::new();
    let mut unresolved=Vec::new();
    for (index,e) in edges.iter().enumerate(){
        b.branch()?;
        let name_only=|value:&Value|identity(value).is_none()&&endpoint(value).is_some_and(|label|title_only.contains(&normalize(label)));
        // A selected roster assertion is itself a witness. Other statements
        // only become facts about that series through an exact source mention
        // or a shared pinned series ID. A title alone remains unresolved.
        let left_bound=if subject{
            matching_members.contains(&index)||series_endpoint_key(e.left,e.source,b)?.is_some_and(|key|exact_series.contains(&key))
        }else{matches_root(e.left,e.left_label)};
        let right_bound=if subject{
            series_endpoint_key(e.right,e.source,b)?.is_some_and(|key|exact_series.contains(&key))
        }else{matches_root(e.right,e.right_label)};
        if subject&&!left_bound&&!right_bound&&(name_only(e.left)||name_only(e.right))&&
            matches!(e.role,"title"|"alias"|"franchise"|"parent"|"sequel"|"prequel"|"adaptation"|"spinOff"|"continuity"){
            let mut item=graph_evidence(e);item["seriesBinding"]=json!("unresolved-title-only");unresolved.push(item);
            continue;
        }
        if left_bound{
            if e.contested{unresolved.push(graph_evidence(e));continue;}
            if matches!(e.role,"title"|"alias"){names.insert(e.right_label.to_owned());}
            if e.role=="roster"{
                if subject{
                    if !matching_members.contains(&index){continue;}
                    names.insert(e.left_label.to_owned());
                }
                let key=roster_group_key(e,subject,b)?;
                roster.entry(key).or_default().push(e);
            }else if matches!(e.role,"franchise"|"parent"|"sequel"|"prequel"|"adaptation"|"spinOff"|"continuity"){
                let item=graph_evidence(e);let key=digest("research-series-relation",&item,b)?;related.insert(key,item);
            }
            let item=graph_evidence(e);series.insert(digest("research-series-assertion",&item,b)?,item);
        }else if right_bound&&matches!(e.role,"parent"|"sequel"|"prequel"|"adaptation"|"spinOff"|"franchise"){
            // Preserve explicit reverse relationships without assuming that
            // all entries with similar titles are the same series.
            let item=graph_evidence(e);
            if e.contested{unresolved.push(item);}else{related.insert(digest("research-series-relation",&item,b)?,item);}
        }
    }
    if roster.len()>maximum_candidates{return Err("E_RESOURCE_EXHAUSTED: roster candidate population exceeds admitted batch".into());}
    let mut candidates=Vec::new();let mut goals=Vec::new();let mut seen_goals=BTreeSet::new();
    if subject{
        for role in ["roster","alias","identity","portraitAttribution"]{
            if policy["queryPhrases"].get(role).is_some(){
                add_goal(&mut goals,&mut seen_goals,subject_query.as_deref().unwrap_or(reference),role,"text",policy,b)?;
            }
        }
    }else{
        for role in ["title","alias","franchise","parent","sequel","prequel","adaptation","spinOff","continuity","roster"]{
            if !series.values().any(|e|e["role"]==role)||unresolved.iter().any(|e|e["role"]==role){
                add_goal(&mut goals,&mut seen_goals,reference,role,"text",policy,b)?;
            }
        }
    }
    let preferences=&input["preferences"];
    let catalog=&input["canonicalMatches"];
    let exclusions=&input["priorExclusions"];
    for (group,members) in roster{
        b.branch()?;
        let name=members[0].right_label;
        let query_subject=if subject{format!("{} {name}",members[0].left_label)}else{format!("{reference} {name}")};
        let key=digest("research-provisional-character",&json!({"series":objective["seriesScope"],"member":group}),b)?;
        let mut aliases=BTreeSet::new();let mut affiliations=BTreeSet::new();let mut continuities=BTreeSet::new();let mut classes=BTreeSet::new();
        let mut portrait_attributions=Vec::new();let mut portrait_conflicts=Vec::new();
        let mut evidence=members.iter().map(|e|graph_evidence(e)).collect::<Vec<_>>();
        let mut source_pins=members.iter().map(|e|e.source.to_owned()).collect::<BTreeSet<_>>();
        let mut lineages=BTreeSet::new();let mut pinned_ids=BTreeSet::new();let mut conflicts=Vec::new();let mut transforms=Vec::new();let mut unbound_claims=Vec::new();
        let mut identity_facts=Vec::new();
        for m in &members{
            if let Some(id)=identity(m.right){
                pinned_ids.insert(id);
                if normalize(m.right_label)!=normalize(name){aliases.insert(m.right_label.to_owned());}
            }
            if m.claim["lineageEvidence"]["status"]=="pinned"{
                if let Some(lineage)=label(&m.claim["lineageEvidence"]["evidence"]["lineage"]){lineages.insert(lineage.to_owned());}
            }
        }
        for e in &edges{
            b.charge(1,0)?;
            if !members.iter().any(|m|same(m.right,e.left)){continue;}
            if e.role=="portraitAttribution"{
                if !members.iter().any(|m|same_attributed_identity(m,e)){
                    // A different same-spelling character's attribution is
                    // not evidence for or against this exact identity. Keep
                    // it available as uncertainty rather than poisoning the
                    // independently verified portrait comparison.
                    let mut row=graph_evidence(e);
                    row["identityBinding"]=json!("unresolved-name-only");
                    unbound_claims.push(row);
                }else if e.contested{
                    // A genuinely bound contradictory mention must remain
                    // unresolved; never promote an image over that dispute.
                    portrait_conflicts.push(graph_evidence(e));
                }else{
                    if let Some((reference,mask))=portrait_reference(e){
                        let mut row=graph_evidence(e);row["exactReference"]=json!(reference);row["exactMaskDigest"]=json!(mask);
                        if e.claim["source"]["source"].is_object(){
                            row["textSource"]=e.claim["source"]["source"].clone();
                        }
                        row["identityBinding"]=json!(if identity(e.left).is_some(){"pinned-correspondence"}else{"exact-original-mention"});
                        portrait_attributions.push(row);
                    }
                }
                continue;
            }
            if !matches!(e.role,"alias"|"affiliation"|"classification"|"continuity"|"transformation"|"identity")&&!CHARACTER_FACTS.contains(&e.role){continue;}
            // Names discover candidate relations, but do not establish which
            // person owns them. Preserve unmatched claims for further study
            // instead of silently turning another character's alias, series
            // membership or transformation into this Character's metadata.
            if !members.iter().any(|m|same_attributed_identity(m,e)){
                let mut row=graph_evidence(e);
                row["identityBinding"]=json!("unresolved-name-only");
                unbound_claims.push(row);
                continue;
            }
            if e.contested{conflicts.push(graph_evidence(e));continue;}
            {let value=e.right_label;match e.role{
                "alias"=>{aliases.insert(value.to_owned());},"affiliation"=>{affiliations.insert(value.to_owned());},"continuity"=>{continuities.insert(value.to_owned());},
                "classification"=>{if let Some(class)=known_class(policy,value){classes.insert(class);}},
                "transformation"|"identity"=>transforms.push(graph_evidence(e)),
                role if CHARACTER_FACTS.contains(&role)=>identity_facts.push(graph_evidence(e)),_=>{}
            }}
            source_pins.insert(e.source.to_owned());evidence.push(graph_evidence(e));
        }
        for (role,missing) in [("alias",aliases.is_empty()),("affiliation",affiliations.is_empty()),("classification",classes.len()!=1),
            ("continuity",continuities.is_empty()),("transformation",transforms.is_empty()),("identity",pinned_ids.len()!=1)]{
            if missing||conflicts.iter().any(|r|r["role"]==role){add_goal(&mut goals,&mut seen_goals,&query_subject,role,"text",policy,b)?;}
        }
        // The signed E09 policy decides which additional text predicates
        // exist. Old policies retain their existing behavior. New identities
        // can acquire independently attributed narrative facts, not merely
        // visual references or a name string.
        for role in CHARACTER_FACTS{
            if policy["queryPhrases"].get(role).is_some()&&
                policy["relations"].as_object().is_some_and(|relations|relations.values().any(|rule|rule["role"]==role))&&
                (!identity_facts.iter().any(|fact|fact["role"]==role)||conflicts.iter().any(|fact|fact["role"]==role)){
                add_goal(&mut goals,&mut seen_goals,&query_subject,role,"text",policy,b)?;
            }
        }
        if (portrait_attributions.is_empty()||!portrait_conflicts.is_empty())&&policy["queryPhrases"].get("portraitAttribution").is_some(){
            add_goal(&mut goals,&mut seen_goals,&query_subject,"portraitAttribution","text",policy,b)?;
        }
        add_scoped_goal(&mut goals,&mut seen_goals,&query_subject,"portrait","image",Some(&key),policy,b)?;
        let existing=catalog.get(&key).cloned().unwrap_or(json!({"state":"not-yet-resolved","entries":[]}));
        let identity_confidence=if pinned_ids.len()==1&&conflicts.is_empty()&&lineages.len()>=2{"supported-independent-pins"}else if source_pins.len()>1&&conflicts.is_empty(){"provisional-cross-source"}else{"unresolved"};
        let portraits=input["portraits"].get(&key).cloned().unwrap_or(json!([]));
        // Host adds only native observation receipts; visual confidence never
        // follows from successful transport or a claimed search result label.
        let visual=if portraits.as_array().is_some_and(|p|p.iter().any(|r|r["identityVerified"]==true&&r["nativeIdentityWitness"].is_object())){"identity-verified-native-observation"}else{"unverified"};
        let mut previously_excluded=false;let mut possible_exclusion=false;
        if let Some(history)=exclusions.as_object(){
            for(old_key,old)in history{
                b.charge(1,0)?;
                if old_key==&key{previously_excluded=true;continue;}
                let prior=old.get("candidate").unwrap_or(old);
                let same_series=old["seriesScope"]==objective["seriesScope"]||old["seriesReference"].as_str().is_some_and(|r|normalize(r)==normalize(reference));
                let same_pin=prior["identityAlternatives"].as_array().is_some_and(|ids|ids.len()==1&&ids[0].as_str().is_some_and(|id|pinned_ids.contains(id)));
                let same_anchor=prior["evidence"].as_array().is_some_and(|prior_rows|prior_rows.iter().any(|a|evidence.iter().any(|e|a["role"]=="roster"&&e["role"]=="roster"&&a["sourceSha256"]==e["sourceSha256"]&&a["anchor"]==e["anchor"])));
                if same_pin{previously_excluded=true;}
                // An older spelling-only group may have contained several
                // identities. Its exclusion must never be carried onto just
                // one of the now-separated original mentions automatically.
                else if same_anchor{possible_exclusion=true;}
                else if same_series&&(prior["name"].as_str().is_some_and(|n|normalize(n)==normalize(name)||aliases.iter().any(|a|normalize(a)==normalize(n)))||
                    prior["aliases"].as_array().is_some_and(|rows|rows.iter().any(|a|a.as_str().is_some_and(|n|normalize(n)==normalize(name)||aliases.iter().any(|a|normalize(a)==normalize(n)))))){
                    possible_exclusion=true;
                }
            }
        }
        let mut candidate=json!({"key":key,"name":name,"aliases":aliases,"affiliations":affiliations,"classification":if classes.len()==1{json!(classes.first())}else{Value::Null},
            "classificationAlternatives":classes,"continuity":continuities,"franchise":objective["seriesScope"],"transformations":transforms,"identityConfidence":identity_confidence,
            "identityAlternatives":pinned_ids,"identityGrouping":"exact-pins-or-original-mentions/1","visualConfidence":visual,"portraits":portraits,"canonicalMatches":existing,
            "portraitAttributions":portrait_attributions,"portraitAttributionConflicts":portrait_conflicts,
            "evidence":evidence,"identityFacts":identity_facts,"sourcePins":source_pins,"independentLineages":lineages,"unresolved":conflicts,"unboundIdentityEvidence":unbound_claims,"previouslyExcluded":previously_excluded,"possiblePriorExclusion":possible_exclusion,
            "decision":"undecided","ownerAuthorized":false});
        candidate["recommendation"]=if previously_excluded{json!({"suggestion":"exclude","reason":"prior-owner-exclusion","ownerAuthorized":false})}else if possible_exclusion{json!({"suggestion":"undecided","reason":"possible-prior-owner-exclusion-review-required","ownerAuthorized":false})}else{preference(&candidate,preferences)};
        candidates.push(candidate);
    }
    mark_roster_overlaps(&mut candidates,b)?;
    if subject{
        // Add diversity goals after the required identity/factual goals.
        // A search result is not coverage; the existing identity and source
        // verification still determine which originals can be used.
        let primary=goals.iter().filter(|goal|goal["role"]=="portrait"&&goal["kind"]=="image")
            .filter_map(|goal|Some((goal["subject"].as_str()?.to_owned(),goal["candidateKey"].as_str()?.to_owned())))
            .collect::<Vec<_>>();
        for purpose in ["official full body character design","character reference different viewing angles","canonical outfits and equipment reference"]{
            for (name,key) in &primary{
                b.branch()?;
                if goals.len()<maximum_goals{add_subject_reference_goal(&mut goals,&mut seen_goals,name,key,purpose,b)?;}
            }
        }
    }
    candidates.sort_by(|a,b|{
        let p=|v:&Value|v["recommendation"]["probability"].as_f64().unwrap_or(0.0);
        p(b).total_cmp(&p(a)).then(a["key"].as_str().cmp(&b["key"].as_str()))
    });
    if goals.len()>maximum_goals{return Err("E_RESOURCE_EXHAUSTED: unresolved research goals exceed admitted frontier".into());}
    // Goals, search pages and actions are distinct resource frontiers. A
    // single goal can legitimately span many provider pages. Index retained
    // state once rather than repeatedly scanning all previous acquisitions.
    let history=rows(&input["history"],16384)?;
    let discoveries=rows(&input["discoveries"],16384)?;
    let acquired=rows(&input["acquired"],4096)?;
    let mut attempts=BTreeMap::<&str,usize>::new();
    let mut tried=BTreeSet::<&str>::new();
    let portrait_goals=goals.iter().filter(|goal|goal["role"]=="portrait"&&goal["kind"]=="image")
        .filter_map(|goal|Some((goal["key"].as_str()?,goal["candidateKey"].as_str()?))).collect::<BTreeMap<_,_>>();
    let mut portrait_tried=BTreeMap::<String,BTreeSet<&str>>::new();
    let mut continued=BTreeSet::<(&str,&str)>::new();
    let mut pages=BTreeMap::<&str,Vec<&Value>>::new();
    let mut reuse=BTreeMap::<&str,usize>::new();
    for row in history{
        b.branch()?;
        if let Some(goal)=row["goal"].as_str(){
            *attempts.entry(goal).or_default()+=1;
            if row["kind"]=="discover"{if let Some(previous)=row["previousDiscoveryPin"].as_str(){continued.insert((goal,previous));}}
        }
        if row["kind"]=="acquire"||row["kind"]=="reuse-image"{if let Some(locator)=row["locator"].as_str(){
            tried.insert(locator);
            if let Some(candidate)=row["goal"].as_str().and_then(|goal|portrait_goals.get(goal)){
                portrait_tried.entry((*candidate).to_owned()).or_default().insert(locator);
            }
        }}
    }
    for row in acquired{
        b.branch()?;
        if let Some(locator)=row["locator"].as_str(){
            tried.insert(locator);
            if let Some(candidate)=row["goal"].as_str().and_then(|goal|portrait_goals.get(goal)){
                portrait_tried.entry((*candidate).to_owned()).or_default().insert(locator);
            }
        }
        if let Some(group)=row["sourceGroup"].as_str(){*reuse.entry(group).or_default()+=1;}
    }
    for row in discoveries{
        b.branch()?;
        if let Some(goal)=row["goal"].as_str(){pages.entry(goal).or_default().push(row);}
    }
    drop(portrait_goals);
    let mut next=Value::Null;
    let mut blocked=Value::Null;
    let room=input["remainingOriginalBytes"].as_u64();
    // Search metadata only guides retrieval, never contributes a source claim.
    goals.sort_by_key(|goal|attempts.get(goal["key"].as_str().unwrap_or("")).copied().unwrap_or(0));
    'goals:for goal in &goals{
        b.branch()?;
        let key=goal["key"].as_str().unwrap_or("");
        let text_blocked=goal["kind"]=="text"&&input["textWindowsAvailable"]==false;
        if let Some(retained)=pages.get(key){
            let result=*retained.last().ok_or("E_INTEGRITY: empty indexed discovery frontier")?;
            let subject=normalize(goal["subject"].as_str().unwrap_or(""));
            let subject_tokens=subject.split_whitespace().collect::<Vec<_>>();
            let exact_refs=candidates.iter().filter(|candidate|
                goal["role"]=="portrait"&&goal["kind"]=="image"&&goal["candidateKey"].is_string()&&goal["candidateKey"]==candidate["key"])
                .flat_map(|candidate|candidate["portraitAttributions"].as_array().into_iter().flatten())
                .filter_map(|row|row["exactReference"].as_str()).collect::<BTreeSet<_>>();
            let mut best:Option<((bool,usize,std::cmp::Reverse<usize>,std::cmp::Reverse<&str>),&Value,&Value)>=None;
            // Earlier pages remain eligible when subsequent text evidence
            // identifies an exact portrait, or when all pages have been read.
            for page in retained{
                b.branch()?;
                for hit in rows(&page["hits"],maximum_hits)?{
                    b.charge(1,0)?;
                    let Some(locator)=label(&hit["locator"])else{continue;};
                    let attributed=attributed_portrait_hit(&exact_refs,locator,hit);
                    // An exact separately attributed group original may answer
                    // two Character identities. Never retry it for the same
                    // candidate under another reference purpose, or repeat
                    // a generic hit merely because its name appears.
                    if !eligible_portrait_hit(attributed,tried.contains(locator),goal["candidateKey"].as_str().and_then(|candidate|portrait_tried.get(candidate)).is_some_and(|locators|locators.contains(locator))){continue;}
                    if text_blocked||!original_fits(hit,room){
                        if blocked.is_null(){
                            blocked=json!({"kind":"acquire","goal":goal["key"],"media":goal["kind"],"locator":hit["locator"],"discoveryPin":page["pin"],"hit":hit["id"]});
                        }
                        continue;
                    }
                    let metadata=normalize(&format!("{} {}",hit["title"].as_str().unwrap_or(""),hit["snippet"].as_str().unwrap_or("")));
                    let relevance=subject_tokens.iter().filter(|token|metadata.contains(**token)).count();
                    let group=hit["sourceGroup"].as_str().unwrap_or("");
                    let rank=(attributed,relevance,std::cmp::Reverse(reuse.get(group).copied().unwrap_or(0)),std::cmp::Reverse(locator));
                    if best.as_ref().is_none_or(|(current,_,_)|rank>*current){best=Some((rank,hit,*page));}
                }
            }
            let can_continue=!result["continuation"].is_null()&&!continued.contains(&(key,result["pin"].as_str().unwrap_or("")));
            // Do not spend scarce original-byte grants on a metadata-unrelated
            // hit before inspecting remaining pages. At exhaustion a source
            // without descriptive metadata remains a legitimate candidate.
            if let Some((rank,hit,page))=best{
                if rank.0||rank.1>0||!can_continue{
                    next=json!({"kind":"acquire","goal":goal["key"],"media":goal["kind"],"locator":hit["locator"],"discoveryPin":page["pin"],"hit":hit["id"]});
                    break 'goals;
                }
            }
            if can_continue{
                next=json!({"kind":"discover","goal":goal["key"],"media":goal["kind"],"query":goal["query"],"locale":objective["locale"],
                    "continuation":result["continuation"],"previousDiscoveryPin":result["pin"]});
                if text_blocked{
                    if blocked.is_null(){blocked=next;}
                    next=Value::Null;continue;
                }
                break 'goals;
            }
        }else if attempts.get(key).copied().unwrap_or(0)==0{
            next=json!({"kind":"discover","goal":goal["key"],"media":goal["kind"],"query":goal["query"],"locale":objective["locale"]});
            if text_blocked{
                if blocked.is_null(){blocked=next;}
                next=Value::Null;continue;
            }
            break 'goals;
        }
    }
    // Keep an exact blocked action for the host's bounded review stop,
    // never report false EOF when the remaining grant is insufficient.
    if next.is_null(){next=blocked;}
    let series_matches=catalog.get("series").cloned().unwrap_or(json!({"state":"not-yet-resolved","entries":[]}));
    let related_matches=catalog.get("relatedSeries").cloned().unwrap_or(json!({"state":"not-yet-resolved","entries":[]}));
    let placement=json!({"names":names,"canonicalMatches":series_matches,"relatedCanonicalMatches":related_matches,"relations":related.into_values().collect::<Vec<_>>(),
        "state":"proposed-not-canonical","requiresOwnerResolution":true});
    if next["media"]=="image"{
        let selected=goals.iter().find(|goal|goal["key"]==next["goal"]).and_then(|goal|goal["candidateKey"].as_str())
            .ok_or("E_INTEGRITY: actual portrait transport goal must bind one candidate")?;
        next["candidateKey"]=json!(selected);
    }
    let result=json!({"schema":"asterion.native-research-plan/1","placement":placement,"candidates":candidates,"goals":goals,"next":next,
        "sourceAssertions":series.into_values().collect::<Vec<_>>(),"unresolved":unresolved,
        "inferredConclusions":evidence["inferredConclusions"],"canonicalWrite":false,"ownerAuthorized":false});
    super::value_bytes(&result,b.limits.memory_bytes,0)?;Ok(result)
}

#[cfg(test)]
mod future_research_exact_shared_portrait{
    use super::*;
    #[test]fn subject_names_only_admit_grounded_roster_members_or_bound_aliases(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let series=json!({"kind":"exact-literal","value":"Test Series"});
        let person=json!({"kind":"local-source-mention","anchor":{"literal":"The Knight","startScalar":10}});
        let same_label_wrong_anchor=json!({"kind":"local-source-mention","anchor":{"literal":"The Knight","startScalar":99}});
        let wanted=json!({"kind":"exact-literal","value":"Knight Alias"});
        let claim=json!({});
        let member=Edge{role:"roster",left:&series,right:&person,left_label:"Test Series",right_label:"The Knight",
            claim:&claim,source:"first work",contested:false};
        let alias=Edge{role:"alias",left:&person,right:&wanted,left_label:"The Knight",right_label:"Knight Alias",
            claim:&claim,source:"first work",contested:false};
        let unrelated=Edge{left:&same_label_wrong_anchor,..alias.clone()};
        let other_work=Edge{source:"different work",..alias.clone()};
        assert_eq!(requested_member(&member,&[],"the knight",&mut b).unwrap(),Some(SubjectMatch::Whole));
        assert_eq!(requested_member(&member,&[&alias],"knight alias",&mut b).unwrap(),Some(SubjectMatch::Whole));
        assert!(requested_member(&member,&[&unrelated],"knight alias",&mut b).unwrap().is_none());
        assert!(requested_member(&member,&[&other_work],"knight alias",&mut b).unwrap().is_none());
        assert!(requested_member(&Edge{contested:true,..member.clone()},&[&alias],"knight alias",&mut b).unwrap().is_none());
        assert!(requested_member(&Edge{role:"title",..member},&[&alias],"knight alias",&mut b).unwrap().is_none());
    }
    #[test]fn exact_roster_groups_keep_same_series_namesakes_separate_and_preserve_pinned_keys()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let series=json!({"kind":"pinned-correspondence","namespace":"SE","id":"same-series"});
        let one=json!({"kind":"local-source-mention","anchor":{"literal":"Alex","startScalar":10,"endScalar":14}});
        let two=json!({"kind":"local-source-mention","anchor":{"literal":"Alex","startScalar":50,"endScalar":54}});
        let pin=json!({"kind":"pinned-correspondence","namespace":"CH","id":"alex"});
        let claim=json!({"anchor":{"startScalar":5,"endScalar":20}});
        let first=Edge{role:"roster",left:&series,right:&one,left_label:"Series",right_label:"Alex",claim:&claim,source:"first work",contested:false};
        let second=Edge{right:&two,..first.clone()};
        let independent=Edge{source:"another work",..first.clone()};
        for direct in [false,true]{
            let a=roster_group_key(&first,direct,&mut b)?;
            assert_eq!(a,roster_group_key(&first,direct,&mut b)?);
            assert_ne!(a,roster_group_key(&second,direct,&mut b)?);
            assert_ne!(a,roster_group_key(&independent,direct,&mut b)?);
            let pinned=Edge{right:&pin,..first.clone()};
            let repeated=Edge{source:"another work",..pinned.clone()};
            let old=if direct{digest("research-subject-member-scope",&json!({"series":"SE:same-series","member":"CH:alex"}),&mut b)?}else{"CH:alex".to_owned()};
            assert_eq!(roster_group_key(&pinned,direct,&mut b)?,old);
            assert_eq!(roster_group_key(&repeated,direct,&mut b)?,old);
        }
        Ok(())
    }
    #[test]fn namesake_plan_reopens_only_exact_evidence_and_legacy_exclusion_is_uncertain()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:64<<20,work:64_000_000,..Default::default()},&cancel);
        let hash="ab".repeat(32);
        let person=|position|json!({"kind":"local-source-mention","anchor":{"literal":"Alex","startScalar":position,"endScalar":position+4}});
        let series=json!({"kind":"exact-literal","value":"Series"});
        let literal=|name|json!({"kind":"exact-literal","value":name});
        let assertion=|property:&str,from:&Value,to:&Value,position:u64|json!({"origin":"parser-observation-not-world-fact","eligible":true,
            "assertion":{"commitment":"asserted","polarity":"positive"},"predicate":{"property":property},"subject":from,"object":to,
            "source":{"original":{"sha256":hash}},"anchor":{"sha256":hash,"startScalar":position,"endScalar":position+4}});
        let one=person(10);let two=person(50);
        let policy=json!({"maximumClaims":64,"maximumCandidates":16,"maximumGoals":64,"maximumHits":16,"classValues":{},
            "relations":{"member":{"role":"roster","direction":"forward"},"name":{"role":"alias","direction":"forward"}},
            "queryPhrases":{"roster":"roster","alias":"alias","identity":"identity","affiliation":"affiliation","classification":"classification",
                "continuity":"continuity","transformation":"transformation","portraitAttribution":"reference","portrait":"portrait"}});
        let mut input=json!({"operation":"plan","objective":{"mode":"character-subject","reference":"Alex","seriesHint":"Series","seriesScope":"scope","locale":"en"},
            "reconciliation":{"schema":"asterion.factual-reconciliation/1","authorityChanged":false,"externalTruthAsserted":false,"compared":[],"assertions":[
                assertion("member",&series,&one,10),assertion("member",&series,&two,50),
                assertion("name",&one,&literal("Scout"),15),assertion("name",&two,&literal("Archivist"),55)]},
            "history":[],"acquired":[],"discoveries":[],"canonicalMatches":{},"portraits":{},"priorExclusions":{},"preferences":{"counts":{}}});
        let first=reason(&policy,&input,&mut b)?;
        let candidates=first["candidates"].as_array().ok_or("E_INTEGRITY: fixture candidates")?;
        assert_eq!(candidates.len(),2);
        let a=candidates.iter().find(|r|r["aliases"]==json!(["Scout"])).ok_or("E_INTEGRITY: retained Scout")?.clone();
        let z=candidates.iter().find(|r|r["aliases"]==json!(["Archivist"])).ok_or("E_INTEGRITY: retained Archivist")?.clone();
        assert_ne!(a["key"],z["key"]);assert!(a["rosterNameOverlap"].is_string());assert!(z["rosterNameOverlap"].is_string());
        let a_key=a["key"].as_str().unwrap();let z_key=z["key"].as_str().unwrap();
        input["portraits"][a_key]=json!([{"receipt":"exact-portrait-a"}]);
        let historical=vec![a["evidence"][0].clone(),z["evidence"][0].clone()];
        input["priorExclusions"]["old-name-group"]=json!({"seriesScope":"scope","candidate":{"name":"Alex","identityAlternatives":[],"evidence":historical}});
        // Serializing and reopening the exact retained inputs must keep the
        // two keys, the portrait receipt and the old ambiguous decision apart.
        let reopened:Value=serde_json::from_str(&serde_json::to_string(&input)?)?;
        let next=reason(&policy,&reopened,&mut b)?;
        let rows=next["candidates"].as_array().unwrap();
        let a=rows.iter().find(|r|r["key"]==a_key).unwrap();let z=rows.iter().find(|r|r["key"]==z_key).unwrap();
        assert_eq!(a["portraits"][0]["receipt"],"exact-portrait-a");assert_eq!(z["portraits"],json!([]));
        for row in [a,z]{assert_eq!(row["previouslyExcluded"],false);assert_eq!(row["possiblePriorExclusion"],true);}
        Ok(())
    }
    #[test]fn relation_binding_never_confuses_unpinned_names_across_sources(){
        let source_member=json!({"kind":"local-source-mention","anchor":{"literal":"Hero","startScalar":10,"endScalar":14}});
        let other_mention=json!({"kind":"local-source-mention","anchor":{"literal":"Hero","startScalar":40,"endScalar":44}});
        let series=json!({"kind":"exact-literal","value":"Series A"});
        let alias=json!({"kind":"exact-literal","value":"Other Hero"});
        let claim=json!({});
        let member=Edge{role:"roster",left:&series,right:&source_member,left_label:"Series A",right_label:"Hero",claim:&claim,source:"work A",contested:false};
        let relation=Edge{role:"alias",left:&source_member,right:&alias,left_label:"Hero",right_label:"Other Hero",claim:&claim,source:"work A",contested:false};
        assert!(same_attributed_identity(&member,&relation));
        let unrelated=Edge{left:&other_mention,..relation.clone()};
        assert!(same(member.right,unrelated.left));
        assert!(!same_attributed_identity(&member,&unrelated));
        assert!(!same_attributed_identity(&member,&Edge{source:"work B",..relation.clone()}));
        let pin=json!({"kind":"pinned-correspondence","namespace":"CH","id":"hero-a"});
        let other_pin=json!({"kind":"pinned-correspondence","namespace":"CH","id":"hero-b"});
        let pinned=Edge{right:&pin,..member.clone()};
        assert!(same_attributed_identity(&pinned,&Edge{left:&pin,source:"work B",..relation.clone()}));
        assert!(!same_attributed_identity(&pinned,&Edge{left:&other_pin,..relation}));
    }
    #[test]fn series_identity_does_not_merge_shared_titles_or_attach_unbound_relations()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let series_a=json!({"kind":"local-source-mention","anchor":{"literal":"Horizon","startScalar":10}});
        let series_b=json!({"kind":"local-source-mention","anchor":{"literal":"Horizon","startScalar":50}});
        let character=json!({"kind":"pinned-correspondence","namespace":"CH","id":"hero"});
        let target=json!({"kind":"exact-literal","value":"Other Work"});
        let claim=json!({"anchor":{"startScalar":0}});
        let one=Edge{role:"roster",left:&series_a,right:&character,left_label:"Horizon",right_label:"Hero",claim:&claim,source:"work A",contested:false};
        let two=Edge{left:&series_b,..one.clone()};
        let relation=Edge{role:"sequel",left:&series_b,right:&target,left_label:"Horizon",right_label:"Other Work",..one.clone()};
        assert_ne!(roster_group_key(&one,true,&mut b)?,roster_group_key(&two,true,&mut b)?);
        assert!(!same_series_endpoint(&one,&relation,false));
        let exact=Edge{left:&series_a,..relation.clone()};
        assert!(same_series_endpoint(&one,&exact,false));
        assert!(!same_series_endpoint(&one,&Edge{source:"work B",..exact},false));
        assert_ne!(series_endpoint_key(&series_a,"work A",&mut b)?,series_endpoint_key(&series_b,"work A",&mut b)?);
        assert_ne!(series_endpoint_key(&series_a,"work A",&mut b)?,series_endpoint_key(&series_a,"work B",&mut b)?);
        let pin=json!({"kind":"pinned-correspondence","namespace":"SE","id":"horizon"});
        assert_eq!(series_endpoint_key(&pin,"work A",&mut b)?,series_endpoint_key(&pin,"work B",&mut b)?);
        Ok(())
    }
    #[test]fn subject_plan_keeps_same_title_source_assertions_out_of_exact_placement()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:64<<20,work:64_000_000,..Default::default()},&cancel);
        let hash="ab".repeat(32);
        let original=|literal:&str,position:u64|json!({"kind":"local-source-mention","anchor":{"literal":literal,"startScalar":position}});
        let literal=|value:&str|json!({"kind":"exact-literal","value":value});
        let assertion=|property:&str,from:&Value,to:&Value,position:u64|json!({
            "origin":"parser-observation-not-world-fact","eligible":true,
            "assertion":{"commitment":"asserted","polarity":"positive"},"predicate":{"property":property},"subject":from,"object":to,
            "source":{"original":{"sha256":hash}},"anchor":{"sha256":hash,"startScalar":position,"endScalar":position+4}
        });
        let series=original("Horizon",10);let unrelated=original("Horizon",80);
        let policy=json!({"maximumClaims":64,"maximumCandidates":16,"maximumGoals":64,"maximumHits":16,"classValues":{},
            "relations":{"member":{"role":"roster","direction":"forward"},"name":{"role":"alias","direction":"forward"},
                "sequel":{"role":"sequel","direction":"forward"},"bio":{"role":"biography","direction":"forward"},
                "ability":{"role":"ability","direction":"forward"}},
            "queryPhrases":{"roster":"roster","alias":"alias","identity":"identity","affiliation":"affiliation","classification":"classification",
                "continuity":"continuity","transformation":"transformation","portraitAttribution":"reference","portrait":"portrait",
                "biography":"biography","ability":"ability"}});
        let input=json!({"operation":"plan","objective":{"mode":"character-subject","reference":"Alex","seriesHint":"Horizon","seriesScope":"scope","locale":"en"},
            "reconciliation":{"schema":"asterion.factual-reconciliation/1","authorityChanged":false,"externalTruthAsserted":false,"compared":[],"assertions":[
                assertion("member",&series,&original("Alex",30),20),
                assertion("name",&unrelated,&literal("Unrelated Alias"),100),
                assertion("sequel",&unrelated,&literal("Unrelated Sequel"),120),
                assertion("name",&series,&literal("Grounded Alias"),140),
                assertion("sequel",&series,&literal("Grounded Sequel"),160),
                assertion("bio",&original("Alex",30),&literal("Grounded biography"),180),
                assertion("bio",&original("Alex",90),&literal("Different namesake biography"),200)
            ]},"history":[],"acquired":[],"discoveries":[],"canonicalMatches":{},"portraits":{},"priorExclusions":{},"preferences":{"counts":{}}});
        let result=reason(&policy,&input,&mut b)?;
        assert_eq!(result["candidates"].as_array().unwrap().len(),1);
        assert_eq!(result["placement"]["names"],json!(["Grounded Alias","Horizon"]));
        let relationships=result["placement"]["relations"].as_array().unwrap();
        assert_eq!(relationships.len(),1);
        assert_eq!(relationships[0]["object"]["value"],"Grounded Sequel");
        let unresolved=result["unresolved"].as_array().unwrap();
        assert_eq!(unresolved.iter().filter(|row|row["seriesBinding"]=="unresolved-title-only").count(),2);
        let candidate=&result["candidates"][0];
        assert_eq!(candidate["identityFacts"].as_array().unwrap().len(),1);
        assert_eq!(candidate["identityFacts"][0]["object"]["value"],"Grounded biography");
        assert!(candidate["unboundIdentityEvidence"].as_array().unwrap().iter().any(|row|row["object"]["value"]=="Different namesake biography"));
        let goals=result["goals"].as_array().unwrap();
        assert!(goals.iter().any(|row|row["role"]=="ability"&&row["kind"]=="text"));
        assert!(!goals.iter().any(|row|row["role"]=="biography"&&row["kind"]=="text"));
        Ok(())
    }
    #[test]fn subject_alias_pairs_require_whole_attributed_labels_and_one_identity(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let series=json!({"kind":"exact-literal","value":"Test Series"});
        let person=json!({"kind":"local-source-mention","anchor":{"literal":"Artoria Pendragon","startScalar":10}});
        let unrelated=json!({"kind":"local-source-mention","anchor":{"literal":"Other Character","startScalar":99}});
        let role=json!({"kind":"exact-literal","value":"Saber"});
        let short=json!({"kind":"exact-literal","value":"Artoria"});
        let claim=json!({});
        let member=Edge{role:"roster",left:&series,right:&person,left_label:"Test Series",right_label:"Artoria Pendragon",
            claim:&claim,source:"first work",contested:false};
        let saber=Edge{role:"alias",left:&person,right:&role,left_label:"Artoria Pendragon",right_label:"Saber",
            claim:&claim,source:"first work",contested:false};
        let artoria=Edge{right:&short,right_label:"Artoria",..saber.clone()};
        let wrong=Edge{left:&unrelated,..artoria.clone()};
        assert!(requested_member(&member,&[&saber],"artoria saber",&mut b).unwrap().is_none());
        assert!(requested_member(&member,&[&saber,&wrong],"artoria saber",&mut b).unwrap().is_none());
        assert_eq!(requested_member(&member,&[&saber,&artoria],"artoria saber",&mut b).unwrap(),Some(SubjectMatch::Compound));
        assert_eq!(requested_member(&member,&[&saber],"artoria pendragon saber",&mut b).unwrap(),Some(SubjectMatch::Compound));
        let one=(0,SubjectMatch::Compound,"same pinned reference".to_owned());
        let same=(1,SubjectMatch::Compound,"same pinned reference".to_owned());
        let distinct=(2,SubjectMatch::Compound,"another pinned reference".to_owned());
        let exact=(3,SubjectMatch::Whole,"another pinned reference".to_owned());
        assert_eq!(unambiguous_subject_members(&[one.clone(),same]),BTreeSet::from([0,1]));
        assert!(unambiguous_subject_members(&[one.clone(),distinct]).is_empty());
        assert_eq!(unambiguous_subject_members(&[one,exact]),BTreeSet::from([3]));
    }
    #[test]fn provisional_overlap_is_normalized_and_rebound_when_a_peer_changes(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let mut roster=vec![json!({"key":"first","name":"One","aliases":["Same Name"]}),
            json!({"key":"second","name":"  same   NAME","aliases":[]}),json!({"key":"third","name":"Other","aliases":["Other"]})];
        mark_roster_overlaps(&mut roster,&mut b).unwrap();
        let original=roster[0]["rosterNameOverlap"].clone();
        assert!(original.is_string());assert_eq!(original,roster[1]["rosterNameOverlap"]);
        assert!(roster[2]["rosterNameOverlap"].is_null());
        roster[1]["key"]=json!("replacement");
        mark_roster_overlaps(&mut roster,&mut b).unwrap();
        assert_ne!(original,roster[0]["rosterNameOverlap"]);
    }
    #[test]fn selection_filters_only_known_unaffordable_originals(){
        let hit=json!({"originalPin":{"originalBytes":12}});
        assert!(original_fits(&hit,None));
        assert!(original_fits(&hit,Some(12)));
        assert!(!original_fits(&hit,Some(11)));
        assert!(original_fits(&json!({"locator":"other-authorized-transport"}),Some(11)));
    }
    #[test]fn pinned_entity_id_is_neither_a_display_name_nor_a_name_match(){
        let sha="cd".repeat(32);
        let mut claim=json!({"source":{"original":{"sha256":sha,"startScalar":100,"endScalar":150}},
            "object":{"kind":"pinned-correspondence","namespace":"work:A","id":"01"},
            "objectMention":{"sha256":sha,"startScalar":108,"endScalar":111,"literal":"Zoë"}});
        assert_eq!(original_label(&claim,"object"),Some("Zoë"));
        let id=&claim["object"];
        assert!(!same(id,&json!({"kind":"pinned-correspondence","namespace":"work","id":"A:01"})));
        assert!(!same(id,&json!({"kind":"local-source-mention","anchor":{"literal":"01"}})));
        assert!(same(id,id));
        claim["objectMention"]["sha256"]=json!("ab".repeat(32));
        assert_eq!(original_label(&claim,"object"),None);
        claim["objectMention"]["sha256"]=json!(sha);
        claim["objectMention"]["endScalar"]=json!(112);
        assert_eq!(original_label(&claim,"object"),None);
    }
    #[test]fn subject_reference_goals_preserve_candidate_and_have_distinct_search_objectives(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{memory_bytes:1<<20,work:1<<20,..Default::default()},&cancel);
        let mut goals=Vec::new();let mut seen=BTreeSet::new();let candidate="9".repeat(64);
        add_subject_reference_goal(&mut goals,&mut seen,"Series Knight",&candidate,"full body design",&mut b).unwrap();
        add_subject_reference_goal(&mut goals,&mut seen,"Series Knight",&candidate,"viewing angles",&mut b).unwrap();
        add_subject_reference_goal(&mut goals,&mut seen,"Series Knight",&candidate,"full body design",&mut b).unwrap();
        assert_eq!(goals.len(),2);assert_ne!(goals[0]["key"],goals[1]["key"]);
        assert!(goals.iter().all(|goal|goal["candidateKey"]==candidate&&goal["subject"]=="Series Knight"&&goal["role"]=="portrait"));
        assert_ne!(goals[0]["query"],goals[1]["query"]);
    }
    #[test]fn second_candidate_can_select_only_an_exact_separately_attributed_group_original(){
        let digest="7".repeat(64);
        let references=BTreeSet::from([digest.as_str()]);
        let locator="nexus://exact-group-original";
        let exact=json!({"originalPin":{"contract":"asterion.nexus-corpus/1","sourceKind":"NEXUS",
            "originalSha256":digest}});
        let attributed=attributed_portrait_hit(&references,locator,&exact);
        assert!(attributed);
        assert!(eligible_portrait_hit(attributed,true,false));
        assert!(!eligible_portrait_hit(attributed,true,true));
        let metadata_only=json!({"title":digest,"originalPin":{"originalSha256":digest}});
        assert!(!attributed_portrait_hit(&references,locator,&metadata_only));
        assert!(!eligible_portrait_hit(false,true,false));
    }
}
