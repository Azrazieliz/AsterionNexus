//! Source-native distributional lexical representation. A construction
//! original teaches only its observed tokens and directional neighbouring
//! contexts; no generated claims, labels, filenames or held truth enter this
//! learner. The resulting evidence supports contextual resemblance, never
//! authoritative identity, entailment or a canonical literary fact.
use crate::{Result,operative::Budget};
use serde::{Deserialize,Serialize};
use serde_json::{Value,json};
use sha2::{Digest,Sha256};
use std::{cell::RefCell,collections::{BTreeMap,BTreeSet,VecDeque}};

const SCHEMA:&str="asterion.writing-lexical-context/1";
const APERTURE:usize=2;
type Feature=(i8,u32);
fn sha(raw:&[u8])->String{format!("{:x}",Sha256::digest(raw))}
struct HashWriter(Sha256);
impl std::io::Write for HashWriter{fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{self.0.update(bytes);Ok(bytes.len())}fn flush(&mut self)->std::io::Result<()>{Ok(())}}
fn value_sha(value:&Value)->Result<String>{let mut writer=HashWriter(Sha256::new());serde_json::to_writer(&mut writer,value)?;Ok(format!("{:x}",writer.0.finalize()))}
fn record_workspace(record:&Value,b:&mut Budget<'_>)->Result<()> {
    // Account the parsed model's duplicate typed readback before allocating
    // it. Walk without cloning a whole JSON object or serialized byte blob.
    let mut stack=vec![record];let mut bytes=0u64;
    while let Some(value)=stack.pop(){b.charge(1,0)?;
        let addition=match value{Value::String(text)=>64u64.checked_add(text.len()as u64).ok_or("E_LIMIT: lexical record string")?,
            Value::Array(values)=>{stack.extend(values);64},Value::Object(values)=>{stack.extend(values.values());64u64.checked_add(values.keys().map(|k|k.len()as u64+64).sum::<u64>()).ok_or("E_LIMIT: lexical record object")?},_=>32};
        bytes=bytes.checked_add(addition).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: typed lexical readback workspace")?;
        if(stack.len()as u64).checked_mul(16).is_none_or(|n|n>b.limits.memory_bytes/8){return Err("E_RESOURCE_EXHAUSTED: lexical traversal workspace".into())}
    }Ok(())
}

fn count(n:u64,delta:u64)->Result<u64>{n.checked_add(delta).ok_or_else(||"E_LIMIT: lexical context evidence count".into())}
fn cjk(c:char)->bool{matches!(c,'\u{3400}'..='\u{4dbf}'|'\u{4e00}'..='\u{9fff}'|'\u{f900}'..='\u{faff}'|'\u{20000}'..='\u{323af}'|'\u{3040}'..='\u{30ff}')}
fn mark(c:char)->bool{matches!(c,'\u{0300}'..='\u{036f}'|'\u{1ab0}'..='\u{1aff}'|'\u{1dc0}'..='\u{1dff}'|'\u{20d0}'..='\u{20ff}'|'\u{fe20}'..='\u{fe2f}')}

/// Stream exact Unicode source without constructing a whole-book token list.
/// Apostrophe variants are lexical correspondences, not changes to originals;
/// unsegmented Han/kana remain eligible through observed scalar contexts.
fn scan<F>(literal:&str,mut emit:F)->Result<()> where F:FnMut(Option<String>)->Result<()> {
    let mut word=String::new();let mut chars=literal.chars().peekable();let mut previous_newline=false;
    fn flush<F>(word:&mut String,emit:&mut F)->Result<()> where F:FnMut(Option<String>)->Result<()>{
        if !word.is_empty(){emit(Some(std::mem::take(word)))?;}Ok(())
    }
    while let Some(c)=chars.next(){
        if cjk(c){flush(&mut word,&mut emit)?;emit(Some(c.to_string()))?;previous_newline=false;continue}
        if c.is_alphanumeric()||mark(c)&&!word.is_empty(){word.extend(c.to_lowercase());previous_newline=false;continue}
        if matches!(c,'\''|'’')&&!word.is_empty()&&chars.peek().is_some_and(|x|x.is_alphanumeric()&&!cjk(*x)){
            word.push('\'');previous_newline=false;continue
        }
        flush(&mut word,&mut emit)?;
        let newline=matches!(c,'\r'|'\n');
        if matches!(c,'.'|'?'|'!'|'。'|'？'|'！')||newline&&previous_newline{emit(None)?;}
        // CRLF is one physical line ending, not an artificial paragraph.
        if c=='\r'&&chars.peek()==Some(&'\n'){chars.next();}
        if newline{previous_newline=true;}else if !c.is_whitespace(){previous_newline=false;}
    }
    flush(&mut word,&mut emit)?;emit(None)
}
pub(crate) fn sentences(literal:&str)->Result<Vec<Vec<String>>>{
    let mut rows=Vec::new();let mut current=Vec::new();scan(literal,|event|{
        match event{Some(token)=>current.push(token),None=>if !current.is_empty(){rows.push(std::mem::take(&mut current));}}Ok(())
    })?;Ok(rows)
}
#[derive(Clone,Serialize,Deserialize)]
struct Source{sha256:String,tokens:u64}
#[derive(Clone,Serialize,Deserialize)]
struct Row{word:String,count:u64,contexts:Vec<(i8,u32,u64)>}
#[derive(Clone,Serialize,Deserialize)]
struct Record{schema:String,sources:Vec<Source>,rows:Vec<Row>,observed_tokens:u64,observed_edges:u64}
struct Accumulator{word:String,count:u64,contexts:BTreeMap<Feature,u64>}
/// Learner is incrementally reusable across exact construction originals;
/// a repeated source digest never adds evidence a second time. No prescribed
/// vocabulary size or batch count; memory and work grants govern admission.
pub(crate) struct Learner{index:BTreeMap<String,u32>,rows:Vec<Accumulator>,sources:Vec<Source>,seen:BTreeSet<String>,tokens:u64,edges:u64,held:u64,maximum:u64}
impl Learner{
    pub(crate) fn new(maximum:u64)->Result<Self>{if maximum==0{return Err("E_RESOURCE_EXHAUSTED: lexical foundation workspace".into())}Ok(Self{index:BTreeMap::new(),rows:Vec::new(),sources:Vec::new(),seen:BTreeSet::new(),tokens:0,edges:0,held:0,maximum})}
    fn reserve(&mut self,bytes:u64)->Result<()>{self.held=self.held.checked_add(bytes).filter(|n|*n<=self.maximum).ok_or("E_RESOURCE_EXHAUSTED: lexical foundation workspace")?;Ok(())}
    fn token(&mut self,word:String)->Result<u32>{
        if let Some(id)=self.index.get(&word){return Ok(*id)}
        let id=u32::try_from(self.rows.len())?;self.reserve((word.len()as u64).checked_mul(2).and_then(|n|n.checked_add(160)).ok_or("E_LIMIT: lexical token workspace")?)?;
        self.index.insert(word.clone(),id);self.rows.push(Accumulator{word,count:0,contexts:BTreeMap::new()});Ok(id)
    }
    fn edge(&mut self,token:u32,feature:Feature)->Result<()>{
        if !self.rows[token as usize].contexts.contains_key(&feature){self.reserve(80)?;}
        let value=self.rows[token as usize].contexts.entry(feature).or_insert(0);*value=count(*value,1)?;self.edges=count(self.edges,1)?;Ok(())
    }
    pub(crate) fn observe(&mut self,literal:&str,b:&mut Budget<'_>)->Result<bool>{
        b.check()?;if literal.trim().is_empty(){return Ok(false)}
        let digest=sha(literal.as_bytes());if self.seen.contains(&digest){return Ok(false)}
        self.reserve(192)?;b.charge(literal.len()as u64,0)?;
        let before=self.tokens;let mut earlier=VecDeque::<u32>::new();
        scan(literal,|event|{
            b.check()?;let Some(word)=event else{earlier.clear();return Ok(())};
            b.charge((word.len()+1+2*earlier.len())as u64,0)?;let id=self.token(word)?;
            self.rows[id as usize].count=count(self.rows[id as usize].count,1)?;self.tokens=count(self.tokens,1)?;
            for(distance,&previous)in earlier.iter().rev().enumerate(){let d=(distance+1)as i8;self.edge(previous,(d,id))?;self.edge(id,(-d,previous))?;}
            earlier.push_back(id);if earlier.len()>APERTURE{earlier.pop_front();}Ok(())
        })?;
        if self.tokens==before{return Ok(false)}
        self.seen.insert(digest.clone());self.sources.push(Source{sha256:digest,tokens:self.tokens-before});Ok(true)
    }
    /// Recover only a completely verified previous source checkpoint. If a
    /// later source was interrupted, resume from this exact retained state;
    /// its source identities prevent re-counting successful originals.
    pub(crate) fn resume(value:&Value,maximum:u64,b:&mut Budget<'_>)->Result<Self>{
        let Foundation{record,index,..}=Foundation::from_value(value,b)?;
        let mut learner=Self::new(maximum)?;learner.index=index;learner.tokens=record.observed_tokens;learner.edges=record.observed_edges;
        for source in record.sources{learner.reserve(192)?;learner.seen.insert(source.sha256.clone());learner.sources.push(source);}
        for row in record.rows{learner.reserve((row.word.len()as u64).checked_mul(2).and_then(|n|n.checked_add(160)).and_then(|n|n.checked_add((row.contexts.len()as u64).checked_mul(80)?)).ok_or("E_LIMIT: lexical recovery workspace")?)?;
            learner.rows.push(Accumulator{word:row.word,count:row.count,contexts:row.contexts.into_iter().map(|(d,id,n)|((d,id),n)).collect()});}
        Ok(learner)
    }
    pub(crate) fn finish(self,b:&mut Budget<'_>)->Result<Foundation>{
        let record=Record{schema:SCHEMA.into(),sources:self.sources,rows:self.rows.into_iter().map(|r|Row{word:r.word,count:r.count,contexts:r.contexts.into_iter().map(|((offset,id),n)|(offset,id,n)).collect()}).collect(),observed_tokens:self.tokens,observed_edges:self.edges};
        Foundation::verified(record,b)
    }
}
/// The signed record retains exact counts and construction roots, not
/// manufactured vectors. Positive pointwise mutual information is derived
/// from actual learned directional context frequency at read time.
struct ContextCache{rows:BTreeMap<u32,Vec<(Feature,f64)>>,bytes:u64,limit:u64,hits:u64}
pub(crate) struct Foundation{record:Record,index:BTreeMap<String,u32>,totals:BTreeMap<Feature,u64>,row_totals:Vec<u64>,cache:RefCell<ContextCache>}
impl Foundation{
    fn verified(record:Record,b:&mut Budget<'_>)->Result<Self>{
        if record.schema!=SCHEMA||record.sources.is_empty()||record.rows.is_empty(){return Err("E_EVIDENCE: lexical foundation source".into())}
        let mut sources=BTreeSet::new();let mut observed=0u64;for s in &record.sources{
            if s.sha256.len()!=64||!s.sha256.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c))||!sources.insert(s.sha256.clone())||s.tokens==0{return Err("E_EVIDENCE: exact lexical source root".into())}observed=count(observed,s.tokens)?;
        }
        let mut index=BTreeMap::new();let mut totals=BTreeMap::<Feature,u64>::new();let mut row_totals=Vec::new();let mut tokens=0;let mut edges=0;let mut held=0u64;
        for(i,row)in record.rows.iter().enumerate(){
            b.charge(row.contexts.len()as u64+1,0)?;
            held=held.checked_add((row.word.len()as u64).checked_mul(2).and_then(|x|x.checked_add(160)).and_then(|x|x.checked_add((row.contexts.len()as u64).checked_mul(80)?)).ok_or("E_LIMIT: lexical readback workspace")?).filter(|x|*x<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: lexical readback workspace")?;
            if row.word.is_empty()||row.count==0||index.insert(row.word.clone(),u32::try_from(i)?).is_some(){return Err("E_INTEGRITY: lexical token identity".into())}
            tokens=count(tokens,row.count)?;let mut prior=None;let mut local=0u64;
            for &(offset,id,n)in &row.contexts{
                let feature=(offset,id);if offset==0||offset.unsigned_abs()as usize>APERTURE||id as usize>=record.rows.len()||n==0||prior.is_some_and(|old|old>=feature){return Err("E_INTEGRITY: lexical context identity".into())}
                prior=Some(feature);local=count(local,n)?;let total=totals.entry(feature).or_insert(0);*total=count(*total,n)?;
            }
            edges=count(edges,local)?;row_totals.push(local);
        }
        // Each observed neighbouring pair generated two directional facts.
        // Readback rejects a unilateral synthetic context or altered count.
        for(i,row)in record.rows.iter().enumerate(){for &(d,id,n)in &row.contexts{
            b.charge(1,0)?;let inverse=&record.rows[id as usize].contexts;
            let at=inverse.binary_search_by_key(&(-d,u32::try_from(i)?),|(offset,token,_)|(*offset,*token)).map_err(|_|"E_INTEGRITY: missing reciprocal lexical evidence")?;
            if inverse[at].2!=n{return Err("E_INTEGRITY: reciprocal lexical count changed".into())}
        }}
        if tokens!=record.observed_tokens||observed!=tokens||edges!=record.observed_edges{return Err("E_INTEGRITY: lexical observed count closure".into())}
        // This is a transient exact arithmetic cache, independent of the
        // retained model and its evidence. Lend only actual remaining
        // verified working memory; if none fits, the original streaming
        // computation remains the authoritative equivalent path.
        let cache_limit=b.limits.memory_bytes.saturating_sub(held.saturating_mul(2))/4;
        Ok(Self{record,index,totals,row_totals,cache:RefCell::new(ContextCache{rows:BTreeMap::new(),bytes:0,limit:cache_limit,hits:0})})
    }
    pub(crate) fn from_value(value:&Value,b:&mut Budget<'_>)->Result<Self>{
        let record=value.get("record").ok_or("E_EVIDENCE: lexical representation record")?;
        record_workspace(record,b)?;
        if value["sha256"]!=value_sha(record)?{return Err("E_INTEGRITY: lexical model digest".into())}
        Self::verified(Record::deserialize(record)?,b)
    }
    pub(crate) fn value(&self)->Result<Value>{let record=serde_json::to_value(&self.record)?;Ok(json!({"record":record,"sha256":value_sha(&record)?,"canonicalWrite":false,"semanticCompetenceQualified":false}))}
    pub(crate) fn words(&self)->impl Iterator<Item=(&str,u64)> {self.record.rows.iter().map(|r|(r.word.as_str(),r.count))}
    pub(crate) fn source_count(&self)->usize{self.record.sources.len()}
    pub(crate) fn token_count(&self)->u64{self.record.observed_tokens}
    pub(crate) fn edge_count(&self)->u64{self.record.observed_edges}
    pub(crate) fn vocabulary(&self)->usize{self.record.rows.len()}
    fn weight(&self,id:u32,feature:Feature,n:u64)->f64{
        let row=self.row_totals[id as usize];let Some(&context)=self.totals.get(&feature)else{return 0.};
        if row==0||context==0||self.record.observed_edges==0{return 0.}
        // Discount singleton observations by their actual support rather
        // than treating a coincidental one-off context as semantic truth.
        let ratio=n as f64*self.record.observed_edges as f64/(row as f64*context as f64);
        ratio.ln().max(0.)*n as f64/(n as f64+1.)
    }
    pub(crate) fn count(&self,word:&str)->Option<u64>{self.index.get(word).map(|id|self.record.rows[*id as usize].count)}
    pub(crate) fn context_score(&self,word:&str,context:&[(i8,&str)],b:&mut Budget<'_>)->Result<Option<(f64,usize)>>{
        let Some(&id)=self.index.get(word)else{return Ok(None)};let row=&self.record.rows[id as usize];let mut score=0.;let mut matched=0;
        for &(offset,neighbour)in context{b.charge(1,0)?;let Some(&other)=self.index.get(neighbour)else{continue};
            if let Ok(at)=row.contexts.binary_search_by_key(&(offset,other),|(d,w,_)|(*d,*w)){
                let w=self.weight(id,(offset,other),row.contexts[at].2);if w>0.{matched+=1;score+=w;}
            }
        }Ok(Some((score,matched)))
    }
    /// A sparse real learned distribution, not a byte hash or fixed topic
    /// vocabulary. Unknown words remain explicitly uncovered.
    fn add_feature(out:&mut BTreeMap<Feature,f64>,feature:Feature,value:f64,b:&mut Budget<'_>)->Result<()>{
        if !out.contains_key(&feature)&&(out.len()as u64).checked_mul(96).is_none_or(|x|x>=b.limits.memory_bytes/4){return Err("E_RESOURCE_EXHAUSTED: lexical representation workspace".into())}
        *out.entry(feature).or_insert(0.)+=value;Ok(())
    }
    fn accumulate(&self,word:&str,out:&mut BTreeMap<Feature,f64>,b:&mut Budget<'_>)->Result<bool>{
        b.check()?;let Some(&id)=self.index.get(word)else{return Ok(false)};let row=&self.record.rows[id as usize];
        {
            let mut cache=self.cache.borrow_mut();
            if cache.rows.contains_key(&id){
                cache.hits=cache.hits.saturating_add(1);
                let values=cache.rows.get(&id).ok_or("E_INVARIANT: derived lexical cache row")?;
                b.charge(values.len()as u64+1,0)?;
                for &(feature,value)in values{Self::add_feature(out,feature,value,b)?;}return Ok(true)
            }
        }
        b.charge(row.contexts.len()as u64+1,0)?;let mut norm=0.;for &(d,w,n)in &row.contexts{let x=self.weight(id,(d,w),n);norm+=x*x;}
        if norm==0.{return Ok(false)}let scale=(1.+self.record.observed_tokens as f64/(1.+row.count as f64)).ln()/norm.sqrt();
        // Pre-admit only the actual maximum possible row allocation. On
        // allocation pressure or insufficient residual grant, stream values
        // without changing their order, arithmetic or returned identity.
        let maximum=(row.contexts.len()as u64).checked_mul(std::mem::size_of::<(Feature,f64)>()as u64).and_then(|n|n.checked_add(128));
        let mut candidate=if maximum.is_some_and(|n|{let cache=self.cache.borrow();n<=cache.limit.saturating_sub(cache.bytes)}){
            let mut values=Vec::new();if values.try_reserve_exact(row.contexts.len()).is_ok(){Some(values)}else{None}
        }else{None};
        for &(d,w,n)in &row.contexts{let value=self.weight(id,(d,w),n)*scale;if value>0.{
            let feature=(d,w);Self::add_feature(out,feature,value,b)?;
            if let Some(values)=candidate.as_mut(){values.push((feature,value));}
        }}
        if let Some(values)=candidate{
            let actual=(values.capacity()as u64).checked_mul(std::mem::size_of::<(Feature,f64)>()as u64).and_then(|n|n.checked_add(128));
            let mut cache=self.cache.borrow_mut();if let Some(bytes)=actual.filter(|n|*n<=cache.limit.saturating_sub(cache.bytes)){
                cache.bytes+=bytes;cache.rows.insert(id,values);
            }
        }
        Ok(true)
    }
    pub(crate) fn representation(&self,words:&[String],b:&mut Budget<'_>)->Result<(BTreeMap<Feature,f64>,usize)>{
        let mut out=BTreeMap::new();let mut covered=0;
        for word in words{if self.accumulate(word,&mut out,b)?{covered+=1;}}
        Ok((out,covered))
    }
    pub(crate) fn cosine(a:&BTreeMap<Feature,f64>,z:&BTreeMap<Feature,f64>)->Option<f64>{
        let aa=a.values().map(|x|x*x).sum::<f64>();let zz=z.values().map(|x|x*x).sum::<f64>();if aa<=0.||zz<=0.{return None}
        let dot=a.iter().filter_map(|(k,x)|z.get(k).map(|y|x*y)).sum::<f64>();Some((dot/(aa*zz).sqrt()).clamp(0.,1.))
    }
    /// Independent self-supervised masked token assessment. Distractors are
    /// drawn deterministically from the exact same learned unigram frequency;
    /// the baseline therefore ties, and no held label/gradient is applied.
    /// The caller separately proves original-work independence.
    pub(crate) fn assess_context(&self,literal:&str,b:&mut Budget<'_>)->Result<Value>{
        let digest=sha(literal.as_bytes());
        if self.record.sources.iter().any(|source|source.sha256==digest){return Err("E_EVIDENCE: construction source cannot be an independent lexical assessment".into())}
        let mut frequency=BTreeMap::<u64,Vec<&str>>::new();for row in &self.record.rows{frequency.entry(row.count).or_default().push(&row.word);}
        for words in frequency.values_mut(){words.sort_unstable();}
        struct Counts{tokens:u64,known:u64,pairs:u64,matches:u64,wins:u64,losses:u64,ties:u64}
        let mut counts=Counts{tokens:0,known:0,pairs:0,matches:0,wins:0,losses:0,ties:0};
        let mut sentence=Vec::<String>::new();let mut ordinal=0u64;let mut held=0u64;
        let mut evaluate=|words:&[String],ordinal:u64,b:&mut Budget<'_>|->Result<()>{
            for(j,word)in words.iter().enumerate(){b.check()?;counts.tokens=count(counts.tokens,1)?;
                let Some(n)=self.count(word)else{continue};counts.known=count(counts.known,1)?;
                let Some(group)=frequency.get(&n).filter(|v|v.len()>=2)else{continue};
                let known=group.binary_search(&word.as_str()).map_err(|_|"E_INTEGRITY: known lexical frequency index")?;
                // The seed identity is exact source SHA, source sentence
                // ordinal and token ordinal, never model scores or outcomes.
                let hash=Sha256::digest(format!("\"{digest}\":{ordinal}:{j}"));
                let seed=u64::from_le_bytes(hash[..8].try_into()?);let offset=(seed%(group.len()as u64-1))as usize+1;
                let other=group[(known+offset)%group.len()];let mut context=Vec::new();
                for d in [-2i8,-1,1,2]{let k=j as i64+d as i64;if k>=0{if let Some(token)=words.get(k as usize){if self.count(token).is_some(){context.push((d,token.as_str()));}}}}
                if context.is_empty(){continue}counts.pairs=count(counts.pairs,1)?;
                let (actual,coverage)=self.context_score(word,&context,b)?.ok_or("E_INVARIANT: known lexical target")?;
                let (negative,negative_coverage)=self.context_score(other,&context,b)?.ok_or("E_INVARIANT: known lexical comparison")?;
                if coverage+negative_coverage>0{counts.matches=count(counts.matches,1)?;}
                match actual.total_cmp(&negative){std::cmp::Ordering::Greater=>counts.wins=count(counts.wins,1)?,std::cmp::Ordering::Less=>counts.losses=count(counts.losses,1)?,_=>counts.ties=count(counts.ties,1)?}
            }Ok(())
        };
        scan(literal,|event|{
            match event{Some(word)=>{held=held.checked_add(word.len()as u64+64).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact lexical sentence assessment")?;sentence.push(word)},
                None=>if !sentence.is_empty(){evaluate(&sentence,ordinal,b)?;ordinal=count(ordinal,1)?;sentence.clear();held=0;}}
            Ok(())
        })?;
        let accuracy=if counts.pairs==0{Value::Null}else{json!((counts.wins as f64+0.5*counts.ties as f64)/counts.pairs as f64)};
        Ok(json!({"schema":"asterion.writing-lexical-context-assessment/1","literalSha256":digest,
            "totalLexicalTokens":counts.tokens,"knownHeldTokens":counts.known,"frequencyMatchedPairs":counts.pairs,"matchedContextPairs":counts.matches,
            "wins":counts.wins,"losses":counts.losses,"ties":counts.ties,"literalSourceSentences":ordinal,"baselinePairAccuracy":0.5,"halfTiePairAccuracy":accuracy,
            "complete":true,"canonicalWrite":false,"semanticCompetenceQualified":false}))
    }
    pub(crate) fn observation(&self,literal:&str,b:&mut Budget<'_>)->Result<Value>{
        let mut features=BTreeMap::new();let mut total=0u64;let mut covered=0u64;
        scan(literal,|event|{if let Some(word)=event{total=count(total,1)?;if self.accumulate(&word,&mut features,b)?{covered=count(covered,1)?;}}Ok(())})?;
        let rows=features.into_iter().map(|((offset,id),weight)|json!([offset,id,weight])).collect::<Vec<_>>();
        Ok(json!({"schema":"asterion.writing-lexical-observation/1","literalSha256":sha(literal.as_bytes()),
            "totalLexicalTokens":total,"coveredLexicalTokens":covered,"features":rows,
            "canonicalWrite":false,"semanticCompetenceQualified":false}))
    }
}

/// Opt-in only for an already independently checked Library source proof.
/// The caller verifies every exact target window and source root against the
/// signed acquisition before invoking this function. Do not feed generated
/// role prompts, parser predictions, or the held evaluation population.
pub(crate) fn retain_verified_study(proof:&Value,maximum:u64,b:&mut Budget<'_>)->Result<Value>{
    if proof["lexicalContextStudy"]!="source-directional-context/1"{return Err("E_PERMISSION: explicit lexical source study required".into())}
    let rows=proof["rows"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact lexical source windows")?;
    let mut bytes=0u64;let mut roots=BTreeSet::new();for row in rows{
        let target=operative_text(row,"target")?;bytes=count(bytes,target.len()as u64)?;
        let source=operative_text(&row["source"],"originalSha256")?;roots.insert(source.to_owned());
    }
    let required=bytes.checked_mul(32).and_then(|n|n.checked_add((rows.len()as u64).checked_mul(128)?)).ok_or("E_LIMIT: lexical source work estimate")?;
    if maximum==0||required>b.limits.work.saturating_sub(b.work)/4{
        return Ok(json!({"schema":"asterion.writing-lexical-source-study/1","state":"deferred","reason":"available native study resources","canonicalWrite":false,"independentSemanticQualification":false}));
    }
    let mut learner=Learner::new(maximum)?;
    for row in rows{
        // These are exact complete original target spans, not repeated
        // generated aligned examples or overlapping source prefix slots.
        if let Err(failure)=learner.observe(operative_text(row,"target")?,b){
            b.check()?;
            if failure.to_string().contains("E_RESOURCE_EXHAUSTED: lexical foundation workspace"){
                return Ok(json!({"schema":"asterion.writing-lexical-source-study/1","state":"deferred","reason":"available native lexical workspace","canonicalWrite":false,"independentSemanticQualification":false}));
            }return Err(failure)
        }
    }
    if learner.tokens==0||learner.edges==0{return Ok(json!({"schema":"asterion.writing-lexical-source-study/1","state":"unavailable","reason":"no observed lexical context","canonicalWrite":false,"independentSemanticQualification":false}));}
    let foundation=learner.finish(b)?;
    Ok(json!({"schema":"asterion.writing-lexical-source-study/1","state":"candidate","sourceProofSha256":value_sha(proof)?,
        "sourceOriginalRoots":roots,"exactTargetWindows":rows.len(),"studiedDistinctLiteralSpans":foundation.source_count(),
        "observedTokens":foundation.token_count(),"observedDirectionalEdges":foundation.edge_count(),"vocabulary":foundation.vocabulary(),
        "model":foundation.value()?,"canonicalWrite":false,"independentSemanticQualification":false}))
}
fn operative_text<'a>(row:&'a Value,name:&str)->Result<&'a str>{row[name].as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_EVIDENCE: exact source literal".into())}

#[cfg(test)]
mod tests{
    use super::*;use std::sync::atomic::AtomicBool;
    fn budget(c:&AtomicBool)->Budget<'_>{Budget::new(crate::operative::Limits{work:10_000_000,read_bytes:10_000_000,output_bytes:10_000_000,memory_bytes:16<<20,branches:100000,depth:64},c)}
    #[test]
    fn exact_recovery_duplicate_source_and_reciprocal_evidence()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=budget(&stop);let a="The vessel crossed the river. The vessel reached the harbor.";let z="A ship crossed the river. A ship reached the harbor.";
        let mut first=Learner::new(1<<20)?;assert!(first.observe(a,&mut b)?);let retained=first.finish(&mut b)?.value()?;
        let mut resumed=Learner::resume(&retained,1<<20,&mut b)?;assert!(!resumed.observe(a,&mut b)?);assert!(resumed.observe(z,&mut b)?);let resumed=resumed.finish(&mut b)?;
        let mut direct=Learner::new(1<<20)?;direct.observe(a,&mut b)?;direct.observe(z,&mut b)?;assert_eq!(direct.finish(&mut b)?.value()?,resumed.value()?);
        assert_eq!(resumed.source_count(),2);let report=resumed.observation("A ship reached a harbor.",&mut b)?;assert_eq!(report["canonicalWrite"],false);assert!(report["features"].as_array().is_some_and(|x|!x.is_empty()));
        let mut changed=resumed.value()?;changed["record"]["rows"][0]["contexts"][0][2]=json!(1000);let digest=value_sha(&changed["record"])?;changed["sha256"]=json!(digest);assert!(Foundation::from_value(&changed,&mut b).is_err());
        Ok(())
    }
    #[test]
    fn resource_admitted_exact_row_cache_and_real_low_grant_streaming_are_bit_identical()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=budget(&stop);let mut learner=Learner::new(1<<20)?;
        learner.observe("A vessel crossed a river. A vessel reached a harbor. A ship crossed a river.",&mut b)?;
        let model=learner.finish(&mut b)?;
        let held=model.record.rows.iter().map(|row|160+2*row.word.len()as u64+80*row.contexts.len()as u64).sum::<u64>();
        let mut low=Budget::new(crate::operative::Limits{work:10_000_000,read_bytes:10_000_000,output_bytes:10_000_000,memory_bytes:held,branches:100000,depth:64},&stop);
        let streaming=Foundation::verified(model.record.clone(),&mut low)?;
        assert_eq!(streaming.cache.borrow().limit,0);assert!(model.cache.borrow().limit>0);
        let words=vec!["vessel".to_owned(),"river".to_owned(),"vessel".to_owned()];
        let (first,coverage)=model.representation(&words,&mut b)?;let (second,again)=model.representation(&words,&mut b)?;
        let (fallback,other)=streaming.representation(&words,&mut b)?;
        let bits=|rows:&BTreeMap<Feature,f64>|rows.iter().map(|(key,value)|(*key,value.to_bits())).collect::<Vec<_>>();
        assert_eq!(coverage,again);assert_eq!(coverage,other);assert_eq!(bits(&first),bits(&second));assert_eq!(bits(&first),bits(&fallback));
        assert!(model.cache.borrow().hits>0&&model.cache.borrow().bytes<=model.cache.borrow().limit);assert!(streaming.cache.borrow().rows.is_empty());
        assert_eq!(model.value()?,streaming.value()?);Ok(())
    }
    #[test]
    fn verified_source_study_stays_candidate_only_and_unknown_uncovered()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=budget(&stop);
        let proof=json!({"lexicalContextStudy":"source-directional-context/1","rows":[{"source":{"originalSha256":"a".repeat(64)},"target":"A bird perched on a branch."},{"source":{"originalSha256":"b".repeat(64)},"target":"A bird rested on a branch."}]});
        let study=retain_verified_study(&proof,1<<20,&mut b)?;assert_eq!(study["state"],"candidate");assert_eq!(study["independentSemanticQualification"],false);assert_eq!(study["studiedDistinctLiteralSpans"],2);
        let model=Foundation::from_value(&study["model"],&mut b)?;assert_eq!(model.context_score("unknownword",&[(1,"bird")],&mut b)?,None);
        let unavailable=retain_verified_study(&proof,0,&mut b)?;assert_eq!(unavailable["state"],"deferred");
        assert_eq!(sentences("風が止んだ。扉が閉じた。")?.len(),2);Ok(())
    }
}
