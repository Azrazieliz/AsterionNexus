//! Protected selection of *actual retained* Identification alternatives.
//! This is an independent semantic comparison, never a new inference,
//! fabricated merged result, canonical promotion or mutation of evidence.
use super::*;

fn reading<'a>(native:&'a Value,index:usize)->Result<&'a Value>{
    native["interpretations"].as_array().and_then(|rows|rows.get(index)).ok_or_else(||"E_REFERENT: exact retained interpretation".into())
}
fn subject_index(reading:&Value,identity:&str)->Result<usize>{
    let rows=reading["subjects"].as_array().ok_or("E_INTEGRITY: actual region observations")?;
    let mut matched=rows.iter().enumerate().filter(|(_,row)|row["identity"]==identity);
    let index=matched.next().ok_or("E_REFERENT: actual observed subject")?.0;
    if matched.next().is_some(){return Err("E_INTEGRITY: ambiguous subject identity".into());}Ok(index)
}
fn decision_index(reading:&Value,identity:&str)->Result<usize>{
    let rows=reading["identifications"].as_array().ok_or("E_INTEGRITY: actual region decisions")?;
    let mut matched=rows.iter().enumerate().filter(|(_,row)|row["subject"]==identity);
    let index=matched.next().ok_or("E_REFERENT: actual observed-subject decision")?.0;
    if matched.next().is_some(){return Err("E_INTEGRITY: ambiguous identity decision".into());}Ok(index)
}
fn eq(a:&Value,z:&Value,b:&mut Budget<'_>)->Result<bool>{
    let bytes=crate::native_program::value_bytes(a,b.limits.memory_bytes,0)?
        .checked_add(crate::native_program::value_bytes(z,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: exact recognition evidence comparison")?;
    b.charge(bytes.div_ceil(16)+1,0)?;b.check()?;Ok(a==z)
}
struct Scope<'a>{kind:&'a str,subject:&'a str,family:Option<&'a str>}
struct Witness{changed:u64,protected:u64,mirrors:u64}
#[derive(Clone)]
struct Page<'a>{path:String,descriptor:&'a Value,logical:String}
type PageMap<'a>=BTreeMap<&'a str,Page<'a>>;

fn page_index<'a>(reading:&'a Value,index:usize,b:&mut Budget<'_>)->Result<PageMap<'a>>{
    let mut pages=PageMap::new();
    // Keep references only; resource identifiers are never used as a claim
    // of equivalence. Logical keys bind the actual subject and page ordinal.
    fn insert<'a>(pages:&mut PageMap<'a>,descriptor:&'a Value,path:String,logical:String,
        index:usize,ordinal:usize,kind:&str,b:&mut Budget<'_>)->Result<()>{
        b.charge(1,0)?;
        let resource=operative::field(descriptor,"resource")?;
        if descriptor["kind"]!=kind||descriptor["selection"]["reading"]!=index as u64||
            descriptor["selection"]["ordinal"]!=ordinal as u64||descriptor["mime"]!="application/json"||
            !descriptor["scope"].is_string()||!descriptor["sha256"].as_str().is_some_and(|s|s.len()==64)||
            !descriptor["contentDigest"].as_str().is_some_and(|s|s.len()==64)||pages.contains_key(resource){
            return Err("E_INTEGRITY: exact unique recognition evidence page index".into());
        }
        pages.insert(resource,Page{path,descriptor,logical});Ok(())
    }
    for (i,decision) in reading["identifications"].as_array().into_iter().flatten().enumerate(){
        let subject=operative::field(decision,"subject")?;
        for(j,descriptor)in decision["candidatePages"].as_array().into_iter().flatten().enumerate(){
            if descriptor["selection"]["subject"]!=subject{return Err("E_INTEGRITY: candidate page subject".into());}
            insert(&mut pages,descriptor,format!("/interpretations/{index}/identifications/{i}/candidatePages/{j}"),format!("candidate/{subject}/{j}"),index,j,"candidate-comparisons",b)?;
        }
    }
    for(j,descriptor)in reading["partitions"]["alternativePages"].as_array().into_iter().flatten().enumerate(){
        insert(&mut pages,descriptor,format!("/interpretations/{index}/partitions/alternativePages/{j}"),format!("partition/{j}"),index,j,"subject-partitions",b)?;
    }
    Ok(pages)
}
// Strip ONLY transport fields of an exact known page descriptor or its
// ranked-candidate locator. The contents of every such page are compared
// separately, from independently hash-checked retained bytes.
fn normalize_pages(value:&Value,pages:&PageMap<'_>,b:&mut Budget<'_>,depth:u8)->Result<Value>{
    b.charge(1,0)?;if depth>64{return Err("E_LIMIT: recognition evidence normalization depth".into());}
    match value{
        Value::Array(rows)=>Ok(Value::Array(rows.iter().map(|row|normalize_pages(row,pages,b,depth+1)).collect::<Result<Vec<_>>>()?)),
        Value::Object(fields)=>{
            if let Some(page)=value["resource"].as_str().and_then(|id|pages.get(id)){
                if value==page.descriptor{
                    let mut selection=value["selection"].clone();selection["reading"]=json!(0);
                    return Ok(json!({"verifiedLogicalPage":page.logical,"kind":value["kind"],"selection":selection,"mime":value["mime"]}));
                }
                if fields.len()==3&&value["field"]=="candidates"&&value["row"].as_u64().is_some_and(|row|row<page.descriptor["selection"]["count"].as_u64().unwrap_or(0)){
                    return Ok(json!({"verifiedLogicalPage":page.logical,"row":value["row"],"field":"candidates"}));
                }
            }
            let mut out=serde_json::Map::new();
            for(k,v)in fields{out.insert(k.clone(),normalize_pages(v,pages,b,depth+1)?);}Ok(Value::Object(out))
        }
        _=>Ok(value.clone())
    }
}

fn unchanged(a:&Value,z:&Value,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    if !eq(a,z,b)?{return Err("E_SCOPE: a protected native field differs; the retained alternative cannot be admitted as a scoped correction".into());}
    w.protected=w.protected.checked_add(1).ok_or("E_LIMIT: protected comparison count")?;Ok(())
}
fn selected_value(a:&Value,z:&Value,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    if !eq(a,z,b)?{w.changed=w.changed.checked_add(1).ok_or("E_LIMIT: changed native field count")?;}Ok(())
}
fn compare_subject(a:&Value,z:&Value,scope:&Scope<'_>,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    let old=a.as_object().ok_or("E_INTEGRITY: observed subject record")?;
    let new=z.as_object().ok_or("E_INTEGRITY: retained alternative subject record")?;
    if old.len()!=new.len()||old.keys().any(|key|!new.contains_key(key))||a["identity"]!=scope.subject||z["identity"]!=scope.subject||
        a["canonical_write"]!=false||z["canonical_write"]!=false||!a["region"].is_u64()||a["region"]!=z["region"]||!a["source"].is_object(){
        return Err("E_SCOPE: selected observation must retain the exact region and source identity".into());
    }
    for (key,value) in old{
        b.charge(1,0)?;
        if scope.kind=="region"&&matches!(key.as_str(),"nodes"|"relations"|"observations"|"knownness"|"reviewedConceptProposals"){
            selected_value(value,&new[key],b,w)?;
        }else if scope.kind=="attribute"&&key=="observations"{
            let family=scope.family.ok_or("E_TYPE: actual observation family")?;
            let old=value.as_object().ok_or("E_INTEGRITY: native observations")?;
            let new=new[key].as_object().ok_or("E_INTEGRITY: actual alternative observations")?;
            if old.len()!=new.len()||old.keys().any(|name|!new.contains_key(name))||!old.contains_key(family){return Err("E_SCOPE: exact retained observation families".into());}
            for(name,value)in old{
                if name==family{
                    let other=&new[name];
                    if value["family"]!=family||other["family"]!=family{return Err("E_INTEGRITY: selected observation family".into());}
                    let a=value.as_object().ok_or("E_INTEGRITY: original family fields")?;
                    let z=other.as_object().ok_or("E_INTEGRITY: corrected family fields")?;
                    if a.keys().ne(z.keys()){return Err("E_SCOPE: observation family field set changed".into());}
                    for(field,prior)in a{
                        if matches!(field.as_str(),"values"|"status"|"visibility"|"applicability"|"probability"|"conflicts"|"resolutionState"){
                            selected_value(prior,&z[field],b,w)?;
                        }else if field=="support"{
                            let a=prior.as_object().ok_or("E_INTEGRITY: actual attribute support")?;
                            let z=z[field].as_object().ok_or("E_INTEGRITY: corrected attribute support")?;
                            if a.keys().ne(z.keys()){return Err("E_SCOPE: support field set changed".into());}
                            for(k,v)in a{if k=="probability"{selected_value(v,&z[k],b,w)?;}else{unchanged(v,&z[k],b,w)?;}}
                        }else{unchanged(prior,&z[field],b,w)?;}
                    }
                }else{unchanged(value,&new[name],b,w)?;}
            }
        }else{unchanged(value,&new[key],b,w)?;}
    }
    w.mirrors+=1;Ok(())
}
// Selected-subject comparison scores are derived evidence. Their values
// may change; canonical candidate identity and Character pins may not.
fn compare_candidates(a:&Value,z:&Value,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    let old=a.as_array().ok_or("E_INTEGRITY: original actual candidates")?;
    let new=z.as_array().ok_or("E_INTEGRITY: actual candidate comparison")?;
    if old.len()!=new.len(){return Err("E_SCOPE: candidate coverage changed".into());}
    for (left,right) in old.iter().zip(new){
        b.charge(1,0)?;
        let l=left.as_object().ok_or("E_INTEGRITY: actual candidate record")?;
        let r=right.as_object().ok_or("E_INTEGRITY: actual candidate record")?;
        if l.keys().ne(r.keys())||!left["identity"].is_string()||left["identity"]!=right["identity"]||left["character"]!=right["character"]{
            return Err("E_SCOPE: canonical candidate authority changed".into());
        }
        for(k,v)in l{
            if matches!(k.as_str(),"graph"|"probability"|"measuredQuantityCount"|"projection"|"status"|"alternateViewEvidence"){
                // Authenticated producer-derived evidence, never a new
                // canonical candidate. Do not count as primary correction.
                eq(v,&r[k],b)?;
            }else{unchanged(v,&r[k],b,w)?;}
        }
    }Ok(())
}
fn compare_trace(a:&Value,z:&Value,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    let old=a.as_array().ok_or("E_INTEGRITY: actual canonical page trace")?;
    let new=z.as_array().ok_or("E_INTEGRITY: actual canonical page trace")?;
    if old.len()!=new.len(){return Err("E_SCOPE: canonical trace coverage changed".into());}
    for(l,r)in old.iter().zip(new){
        let lm=l.as_object().ok_or("E_INTEGRITY: original canonical trace")?;
        let rm=r.as_object().ok_or("E_INTEGRITY: corrected canonical trace")?;
        if lm.keys().ne(rm.keys())||!l["page"].is_array(){return Err("E_SCOPE: actual canonical trace fields changed".into());}
        for(k,v)in lm{
            if k=="comparison"{
                let lc=v.as_object().ok_or("E_INTEGRITY: actual comparison trace")?;
                let rc=rm[k].as_object().ok_or("E_INTEGRITY: actual comparison trace")?;
                if lc.keys().ne(rc.keys()){return Err("E_SCOPE: comparison trace field coverage changed".into());}
                for(field,value)in lc{
                    if field=="candidates"{compare_candidates(value,&rc[field],b,w)?;}
                    else{unchanged(value,&rc[field],b,w)?;}
                }
            }else{unchanged(v,&rm[k],b,w)?;}
        }
    }Ok(())
}
fn compare_decision(a:&Value,z:&Value,scope:&Scope<'_>,b:&mut Budget<'_>,w:&mut Witness)->Result<()>{
    if a["subject"]!=z["subject"]||a["canonical_write"]!=false||z["canonical_write"]!=false{return Err("E_SCOPE: exact noncanonical observed-subject decision".into());}
    let old=a.as_object().ok_or("E_INTEGRITY: actual original decision")?;
    let new=z.as_object().ok_or("E_INTEGRITY: actual alternative decision")?;
    if old.keys().ne(new.keys()){return Err("E_SCOPE: decision field set changed".into());}
    for(key,value)in old{
        if scope.kind=="hypothesis"&&matches!(key.as_str(),"identity"|"status"|"complete"){
            selected_value(value,&new[key],b,w)?;
        }else if scope.kind=="region"&&matches!(key.as_str(),"identity"|"status"|"complete"|"classificationComplete"|"characterization"){
            selected_value(value,&new[key],b,w)?;
        }else if key=="candidates"{
            compare_candidates(value,&new[key],b,w)?;
        }else if key=="trace"{
            compare_trace(value,&new[key],b,w)?;
        }else if key=="rankSummary"{
            let l=value.as_object().ok_or("E_INTEGRITY: actual original rank summary")?;
            let r=new[key].as_object().ok_or("E_INTEGRITY: actual corrected rank summary")?;
            if l.keys().ne(r.keys()){return Err("E_SCOPE: ranking field coverage changed".into());}
            for(k,v)in l{
                if matches!(k.as_str(),"best"|"runner"|"scored"|"missing"|"alternateViewCount"|"alternateViewReview"|"reviewedViewCount"|"reviewedViewReview"){eq(v,&r[k],b)?;}
                else{unchanged(v,&r[k],b,w)?;}
            }
        }else if key=="alternateViewReview"{
            // The selected subject's review ordering is a derived witness
            // of actual compared candidates, not a protected canonical
            // identity field or a second semantic correction.
            eq(value,&new[key],b)?;
        }else if key=="missing_comparison_knowledge"{
            // Exact coverage and canonical candidate set are checked in
            // the candidate pages; this field is the selected decision's
            // derived unavailable-comparison summary.
            eq(value,&new[key],b)?;
        }else{
            unchanged(value,&new[key],b,w)?;
        }
    }
    w.mirrors+=1;Ok(())
}
// Traverse actual subject/decision projections, including verified page
// contents. Only the exact selected subject can change semantic fields.
fn compare_projection(a:&Value,z:&Value,scope:&Scope<'_>,kind:&str,b:&mut Budget<'_>,w:&mut Witness,depth:u8)->Result<()>{
    if depth>16{return Err("E_LIMIT: recognition projection nesting".into());}b.charge(1,0)?;
    if kind=="subjects"&&a["identity"]==scope.subject&&z["identity"]==scope.subject&&matches!(scope.kind,"attribute"|"region"){
        return compare_subject(a,z,scope,b,w);
    }
    if kind=="identifications"&&a["subject"]==scope.subject&&z["subject"]==scope.subject&&matches!(scope.kind,"hypothesis"|"attribute"|"region"){
        return compare_decision(a,z,scope,b,w);
    }
    // A partition group's decision is a derived mirror of its member
    // decisions. Compare each actual member before accepting any derived
    // identity/status change; unrelated members are still protected.
    if kind=="identifications"&&a["members"].is_array()&&z["members"].is_array()&&
        a["members"].as_array().is_some_and(|rows|rows.iter().any(|row|row["subject"]==scope.subject))&&
        matches!(scope.kind,"hypothesis"|"region"){
        let old=a.as_object().ok_or("E_INTEGRITY: partition decision")?;
        let new=z.as_object().ok_or("E_INTEGRITY: alternative partition decision")?;
        if old.keys().ne(new.keys())||a["subject"]!=z["subject"]||a["canonical_write"]!=false||z["canonical_write"]!=false{
            return Err("E_SCOPE: partition authority changed".into());
        }
        for(k,v)in old{
            if k=="members"{compare_projection(v,&new[k],scope,"identifications",b,w,depth+1)?;}
            else if matches!(k.as_str(),"identity"|"status"){selected_value(v,&new[k],b,w)?;}
            else{unchanged(v,&new[k],b,w)?;}
        }return Ok(());
    }
    match (a,z){
        (Value::Array(old),Value::Array(new))=>{
            if old.len()!=new.len(){return Err("E_SCOPE: retained semantic projection cardinality changed".into());}
            for(left,right)in old.iter().zip(new){compare_projection(left,right,scope,kind,b,w,depth+1)?;}Ok(())
        }
        (Value::Object(old),Value::Object(new))=>{
            if old.len()!=new.len()||old.keys().any(|key|!new.contains_key(key)){return Err("E_SCOPE: protected native projection fields changed".into());}
            for(key,value)in old{
                if key=="members"&&matches!(kind,"subjects"|"identifications"){compare_projection(value,&new[key],scope,kind,b,w,depth+1)?;}
                else if key=="subjects"||key=="identifications"||key=="partitions"||key=="alternatives"{
                    compare_projection(value,&new[key],scope,key,b,w,depth+1)?;
                }else{unchanged(value,&new[key],b,w)?;}
            }Ok(())
        }
        _=>unchanged(a,z,b,w)
    }
}
fn compare_reading(a:&Value,z:&Value,scope:&Scope<'_>,b:&mut Budget<'_>)->Result<Witness>{
    // The raw proposal is separately retained, not changed or spliced by
    // this selector. It is not a semantic field of the chosen reading.
    let old=a.as_object().ok_or("E_TYPE: actual reading")?;
    let new=z.as_object().ok_or("E_TYPE: actual alternative reading")?;
    if old.len()!=new.len()||old.keys().any(|key|!new.contains_key(key)){return Err("E_SCOPE: actual reading field set changed".into());}
    let mut w=Witness{changed:0,protected:0,mirrors:0};
    let i=subject_index(a,scope.subject)?;let j=subject_index(z,scope.subject)?;
    if i!=j{return Err("E_SCOPE: selected subject correspondence changed".into());}
    if scope.kind=="hypothesis"{decision_index(a,scope.subject)?;decision_index(z,scope.subject)?;}
    for(key,value)in old{
        b.charge(1,0)?;
        if key=="proposal"{continue;}
        if matches!(key.as_str(),"subjects"|"identifications"|"partitions"){
            compare_projection(value,&new[key],scope,key,b,&mut w,0)?;
        }else{unchanged(value,&new[key],b,&mut w)?;}
    }
    if w.changed==0||w.mirrors==0{return Err("E_SCOPE: no actual selected semantic correction; metadata-only differences do not qualify".into());}Ok(w)
}
fn selected_summary(reading:&Value,scope:&Scope<'_>)->Result<Value>{
    let i=subject_index(reading,scope.subject)?;
    let subject=&reading["subjects"][i];
    Ok(match scope.kind{
        "hypothesis"=>{let decision=&reading["identifications"][decision_index(reading,scope.subject)?];json!({"subject":decision["subject"],"identity":decision["identity"],"status":decision["status"],"complete":decision["complete"]})},
        "attribute"=>{let family=scope.family.ok_or("E_TYPE: observation family")?;let value=subject["observations"].get(family).ok_or("E_REFERENT: actual observation family")?;
            json!({"family":family,"values":value["values"],"status":value["status"],"visibility":value["visibility"],"applicability":value["applicability"]})},
        "region"=>json!({"subject":subject["identity"],"region":subject["region"],"observationFamilies":subject["observations"].as_object().map(|map|map.keys().collect::<Vec<_>>()),"nodes":subject["nodes"].as_object().map(|map|map.len()),"relations":subject["relations"].as_object().map(|map|map.len())}),
        _=>return Err("E_TYPE: exact recognition correction scope".into())
    })
}
impl NativeSession{
    fn recognition_scope<'a>(&'a self,id:&str,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<&'a Value>{
        let row=self.generated.get(id).ok_or("E_REFERENT: actual retained Identification output")?;
        let native=&row["payload"];
        if native["role"]!="executable.results"||native["canonical_write"]!=false||!native["interpretations"].is_array()||
            !native["source"].is_object()||!native["pixels"].is_object()||!native["masks"].is_array()||!native["measurements"].is_object()||
            native["traversalComplete"]==false{
            return Err("E_SCOPE: complete retained noncanonical Identification evidence required".into());
        }
        let construction=operative::field(native,"construction")?;
        let original=self.generated.get(construction).ok_or("E_INTEGRITY: actual owned Identification construction")?;
        if original["type"]!="owned:E08-construction"{return Err("E_TYPE: retained Identification construction".into());}
        for (identity,record) in [(id,native),(construction,&original["payload"])]{
            self.retained_output_right(identity,record,"local")?;self.check_output_retention(&record["consumption"],"local",cancel)?;
        }
        // Verify the exact producer-retained semantic copies, not a UI-supplied result.
        for key in ["source","pixels","masks","measurements","observations","interpretations","calibrations","ownedOperations","taxonomy"]{
            if !eq(&native[key],&original["payload"][key],b)?{return Err("E_INTEGRITY: actual recognition output differs from owned construction".into());}
        }
        Ok(native)
    }
    pub(super) fn recognition_reinspection_scope(&self,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        let fields=q.as_object().ok_or("E_TYPE: selected recognition scope")?;
        if fields.keys().any(|key|!matches!(key.as_str(),"object"|"reading"|"subject"|"kind"|"family"|"sourceTask")){
            return Err("E_TYPE: explicit retained recognition selection".into());
        }
        let object=operative::field(q,"object")?;
        let native=self.recognition_scope(object,b,cancel)?;
        let index=usize::try_from(q["reading"].as_u64().ok_or("E_TYPE: selected actual reading")?)?;
        let selected=reading(native,index)?;
        let kind=operative::field(q,"kind")?;
        if !matches!(kind,"attribute"|"hypothesis"|"region"){return Err("E_TYPE: selected recognition scope kind".into());}
        let family=if kind=="attribute"{Some(operative::field(q,"family")?)}else{
            if !q["family"].is_null(){return Err("E_SCOPE: observation family belongs to an attribute selection".into());}None
        };
        let scope=Scope{kind,subject:operative::field(q,"subject")?,family};
        selected_summary(selected,&scope)?;
        let witness=&q["sourceTask"];
        if witness.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"task"|"checkpoint"|"stage"|"recoveredActualBytes"|"newExecution")))||
            !witness["checkpoint"].is_string()||!witness["stage"].is_u64()||!witness["task"].is_string()||
            witness["recoveredActualBytes"]!=true||witness["newExecution"]!=false{
            return Err("E_INTEGRITY: exact completed Identification checkpoint required".into());
        }
        let result=json!({"object":object,"reading":index,"subject":scope.subject,"kind":kind,"family":family,
            "sourceTask":witness,"source":native["source"],"construction":native["construction"]});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn recognition_correction(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        self.recognition_compare(q,b,&cancel)
    }
    pub(super) fn recognition_compare(&self,q:&Value,b:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        if self.output_only||self.foreign_request(q)||q["hostView"]==true||q["outputView"]==true||
            self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(8))||
            q["namespace"]!=self.source.namespace()||q["revision"]!=self.source.revision(){
            return Err("E_PERMISSION: open exact local Identification producer".into());
        }
        let id=operative::field(q,"object")?;let index=usize::try_from(q["reading"].as_u64().unwrap_or(0))?;
        let source=self.recognition_scope(id,b,cancel)?;
        let current=reading(source,index)?;
        if q["operation"]=="prepare"{
            let rows=current["subjects"].as_array().ok_or("E_INTEGRITY: actual observed subjects")?;
            let after=usize::try_from(q["after"].as_u64().unwrap_or(0))?;
            let limit=usize::try_from(q["limit"].as_u64().unwrap_or(24))?;
            if after>rows.len()||!(1..=64).contains(&limit){return Err("E_RANGE: bounded retained subject page".into());}
            let mut list=Vec::new();
            for row in rows.iter().skip(after).take(limit){
                b.charge(1,0)?;let subject=operative::field(row,"identity")?;
                let fields=row["observations"].as_object().ok_or("E_INTEGRITY: actual observation families")?;
                let families=fields.keys().collect::<Vec<_>>();
                let offer=json!({"subject":subject,"region":row["region"],"families":families,"hasDecision":decision_index(current,subject).is_ok()});
                b.output(&offer)?;list.push(offer);
            }
            let end=after.saturating_add(limit).min(rows.len());
            let response=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"object":id,"reading":index,
                "readingCount":source["interpretations"].as_array().ok_or("E_INTEGRITY: actual retained readings")?.len(),
                "subjects":list,"next":if end<rows.len(){Some(end)}else{None},"scope":"actual-retained-alternative-selection"});
            b.output(&response)?;return Ok(response);
        }
        if q["operation"]!="compare"{return Err("E_OPERATION: protected retained recognition selection".into());}
        let other_id=operative::field(q,"alternativeObject")?;
        let other_index=usize::try_from(q["alternativeReading"].as_u64().ok_or("E_TYPE: exact alternative reading")?)?;
        if id==other_id&&index==other_index{return Err("E_SCOPE: choose a different actual retained alternative".into());}
        let alternate=self.recognition_scope(other_id,b,cancel)?;
        let selected=reading(alternate,other_index)?;
        for key in ["source","pixels","masks","measurements","observations","taxonomy","ownedDefault","calibrations","ownedOperations","consumption"]{
            if !eq(&source[key],&alternate[key],b)?{return Err("E_SCOPE: original evidence, acquisition, calibration or producer authority changed".into());}
        }
        let kind=operative::field(q,"kind")?;
        if !matches!(kind,"attribute"|"hypothesis"|"region"){return Err("E_TYPE: actual scoped observation, hypothesis or region".into());}
        let family=if kind=="attribute"{Some(operative::field(q,"family")?)}else{None};
        let scope=Scope{kind,subject:operative::field(q,"subject")?,family};
        let left_pages=page_index(current,index,b)?;let right_pages=page_index(selected,other_index,b)?;
        let left_keys:BTreeSet<_>=left_pages.values().map(|page|page.logical.as_str()).collect();
        let right_keys:BTreeSet<_>=right_pages.values().map(|page|page.logical.as_str()).collect();
        if left_keys!=right_keys||left_keys.len()!=left_pages.len()||right_keys.len()!=right_pages.len(){
            return Err("E_SCOPE: actual recognition page coverage changed".into());
        }
        let bytes=crate::native_program::value_bytes(current,b.limits.memory_bytes,0)?
            .checked_add(crate::native_program::value_bytes(selected,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: recognition comparison working set")?;
        let _memory=self.reserve_external(bytes.checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: recognition comparison allocation")?)?;
        let left=normalize_pages(current,&left_pages,b,0)?;let right=normalize_pages(selected,&right_pages,b,0)?;
        let mut proof=compare_reading(&left,&right,&scope,b)?;
        drop(left);drop(right);drop(_memory);
        let by_logical:BTreeMap<_,_>=right_pages.values().map(|page|(page.logical.as_str(),page)).collect();
        let mut checked_pages=0u64;
        for page in left_pages.values(){
            b.charge(1,0)?;b.check()?;
            let counterpart=by_logical.get(page.logical.as_str()).ok_or("E_INTEGRITY: actual corresponding evidence page")?;
            for descriptor in [page.descriptor,counterpart.descriptor]{
                let resource=operative::field(descriptor,"resource")?;
                let info=self.resource_info_bounded(resource,b)?;
                if !self.artifacts.contains_key(resource)||info["sha256"]!=descriptor["sha256"]||info["mime"]!=descriptor["mime"]{
                    return Err("E_INTEGRITY: actual retained recognition page artifact".into());
                }
                self.retained_output_right(resource,&info,"local")?;self.check_output_retention(&info["consumption"],"local",cancel)?;
            }
            crate::neutral_view::compare_recognition_pages(self,source,&page.path,alternate,&counterpart.path,b,|a,z,b|{
                let a=normalize_pages(&a["content"],&left_pages,b,0)?;
                let z=normalize_pages(&z["content"],&right_pages,b,0)?;
                // Candidate identities and comparison evidence remain
                // protected. Partition pages may contain the selected
                // observation/decision as an actual derived mirror.
                if page.descriptor["kind"]=="subject-partitions"{
                    compare_projection(&a,&z,&scope,"partitions",b,&mut proof,0)
                }else if page.descriptor["selection"]["subject"]==scope.subject{
                    let left=a.as_object().ok_or("E_INTEGRITY: actual selected candidate page")?;
                    let right=z.as_object().ok_or("E_INTEGRITY: actual selected candidate page")?;
                    if left.keys().ne(right.keys()){return Err("E_SCOPE: candidate evidence page fields changed".into());}
                    for(k,v)in left{
                        if k=="candidates"{compare_candidates(v,&right[k],b,&mut proof)?;}
                        else if k=="trace"{compare_trace(v,&right[k],b,&mut proof)?;}
                        else{unchanged(v,&right[k],b,&mut proof)?;}
                    }Ok(())
                }else{unchanged(&a,&z,b,&mut proof)}
            })?;
            checked_pages=checked_pages.checked_add(1).ok_or("E_LIMIT: recognition page verification count")?;
        }
        let subject=subject_index(selected,scope.subject)?;
        let path=match kind{
            "hypothesis"=>format!("/interpretations/{other_index}/identifications/{}",decision_index(selected,scope.subject)?),
            "attribute"=>format!("/interpretations/{other_index}/subjects/{subject}/observations/{}",family.unwrap_or("").replace('~',"~0").replace('/',"~1")),
            _=>format!("/interpretations/{other_index}/subjects/{subject}")
        };
        let response=json!({"schema":"asterion.retained-recognition-correction/1","namespace":self.source.namespace(),"revision":self.source.revision(),
            "object":id,"reading":index,"alternativeObject":other_id,"alternativeReading":other_index,
            "subject":scope.subject,"kind":kind,"family":family,"before":selected_summary(current,&scope)?,"after":selected_summary(selected,&scope)?,
            "selection":{"namespace":self.source.namespace(),"revision":self.source.revision(),"object":other_id,"nativePath":path},
            "verification":{"actualSemanticChanges":proof.changed,"protectedFieldsCompared":proof.protected,"selectedProjectionsCompared":proof.mirrors,
                "sourceEvidence":"exact","unselectedSemanticFields":"exact","rawProposals":"separately-retained","canonicalPublication":false,
                "verifiedActualEvidencePages":checked_pages,"pageTransportIdentityIsNotSemanticEquality":true,
                "newInference":false,"independentAcceptance":"pending"}});
        b.output(&response)?;Ok(response)
    }
}
