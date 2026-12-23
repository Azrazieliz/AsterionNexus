//! Typed, optional E07 passage selection inside the existing E04 producer.
//! Only the learned context head can create text features. Longer literals
//! are pooled in ordered bands using the actual direction as attention query;
//! the learned native-construction head still owns the structural channels.
//! This is an information-losing projection, never an assertion of fidelity.
use super::*;
use sha2::Digest as _;

fn hash(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)))
        .ok_or_else(||"E_TYPE: exact E07 source digest".into())
}

struct Passage<'a>{role:&'static str,index:usize,literal:&'a str,complete:bool}
fn passages<'a>(document:&'a Value,b:&mut Budget<'_>)->Result<Vec<Passage<'a>>>{
    if document["schema"]!="nexus.e04-writing/1"||document["profile"]!="E07"{
        return Err("E_TYPE: E07 writing reference".into())
    }
    for k in ["producer","revision","sha256","plan"]{hash(&document[k])?;}
    let current=positive(&document["section"])?;
    let count=positive(&document["count"])?;
    let rows=document["passages"].as_array().ok_or("E_TYPE: E07 literal sections")?;
    if current>count||count>i32::MAX as usize||rows.len()!=current.min(3){
        return Err("E_SHAPE: opening, preceding and selected writing passages".into())
    }
    let mut result=Vec::with_capacity(rows.len());
    for (i,row) in rows.iter().enumerate(){
        let (role,index)=if i+1==rows.len(){("beat",current)}else if i==0{("open",1)}else{("prev",current-1)};
        let literal=operative::field(row,"text")?;
        b.charge((literal.len()as u64).saturating_mul(8),0)?;b.check()?;
        if positive(&row["section"])?!=index||literal.trim().is_empty()||positive(&row["bytes"])?!=literal.len()||
            hash(&row["sha256"])?!=format!("{:x}",Sha256::digest(literal.as_bytes())){
            return Err("E_STALE: E07 literal, order or digest changed".into())
        }
        result.push(Passage{role,index,literal,complete:row["complete"].as_bool().ok_or("E_TYPE: E07 completion state")?});
    }
    Ok(result)
}

// Each temporal node represents an actual section, not a generated caption.
// Labels are raw byte-token words in the existing spatial intake vocabulary.
// Edges are self, immediate chronological neighbours and opening ↔ active.
// Padding has a self edge and a zero valid mask, just as in construction.
fn graph(rows:&[Passage<'_>],document:&Value,window:usize,nodes:usize,tokens:usize,b:&mut Budget<'_>)->Result<Value>{
    let span=positive(&document["duration"])?;
    let start=usize::try_from(document["offset"].as_u64().ok_or("E_CLOCK: shot offset")?)?;
    if span>u32::MAX as usize||start>=span||rows.len()>nodes||tokens<4{
        return Err("E_SHAPE: shooting interval or signed E04 construction capacity".into())
    }
    let stop=start+window.min(span-start);
    let count=positive(&document["count"])?;
    let mut labels=vec![0u32;product(&[nodes,tokens])?];
    let mut fields=vec![0f32;product(&[nodes,16])?];
    let mut valid=vec![0u8;nodes];
    let mut edges=vec![0f32;product(&[nodes,nodes])?];
    for i in 0..nodes{
        b.check()?;b.charge((tokens as u64+nodes as u64)*24+256,0)?;
        let Some(row)=rows.get(i) else{edges[i*nodes+i]=1.;continue};
        valid[i]=1;
        for (j,byte) in row.role.bytes().enumerate(){labels[i*tokens+j]=u32::from(byte)+8;}
        let at=start as f32/span as f32;
        let until=stop as f32/span as f32;
        let bit=|x:bool|u8::from(x)as f32;
        fields[i*16..(i+1)*16].copy_from_slice(&[
            bit(row.role=="open"),bit(row.role=="prev"),bit(row.role=="beat"),bit(row.complete),
            row.index as f32/count as f32,bit(row.index==1),bit(row.index==count),
            (libm::log1p(count as f64)/32.)as f32,(libm::log1p(row.literal.len()as f64)/64.)as f32,
            (libm::log1p(span as f64)/32.)as f32,at,until,until-at,bit(start==0),bit(stop==span),
            bit(row.index+1==rows.last().ok_or("E_SHAPE: missing E07 beat")?.index)
        ]);
        let line=&mut edges[i*nodes..(i+1)*nodes];
        for (j,other) in rows.iter().enumerate(){
            if row.index.abs_diff(other.index)<=1||i.min(j)==0&&i.max(j)+1==rows.len(){line[j]=1.;}
        }
        let total:f32=line.iter().sum();
        for entry in &mut line[..rows.len()]{*entry/=total;}
    }
    Ok(json!({"labels":{"shape":[1,nodes,tokens],"values":labels},
        "fields":{"shape":[1,nodes,16],"values":fields},
        "adjacency":{"shape":[1,nodes,nodes],"values":edges},"valid":{"shape":[1,nodes],"values":valid}}))
}

struct Band{
    values:Vec<f64>,weight:f64,peak:f64,
}
impl Band{
    fn new(width:usize)->Self{Self{values:vec![0.;width],weight:0.,peak:f64::NEG_INFINITY}}
    fn push(&mut self,row:&[Value],query:Option<&[f64]>)->Result<()>{
        let mut score=0.;
        if let Some(direction)=query{
            for (v,q) in row.iter().zip(direction){score+=finite(v)?*q;}
            score/=libm::sqrt(row.len()as f64);
        }
        if !score.is_finite(){return Err("E_NUMERIC: E04 script attention".into())}
        let peak=self.peak.max(score);
        let old=libm::exp(self.peak-peak);let new=libm::exp(score-peak);
        self.weight=self.weight*old+new;
        for (dst,v) in self.values.iter_mut().zip(row){*dst=*dst*old+finite(v)?*new;}
        self.peak=peak;Ok(())
    }
}

// One complete UTF-8 scalar per boundary; every part reaches the owning
// encoder with its ordinary BOS/EOS delimiters. Never truncate to a prefix.
fn project(literal:&str,slots:usize,width:usize,capacity:usize,query:Option<&[f64]>,
    call:&impl Fn(&str,Value,&mut Budget<'_>)->Result<Value>,b:&mut Budget<'_>)->Result<(Vec<f32>,usize)>{
    let mut bands=(0..slots).map(|_|Band::new(width)).collect::<Vec<_>>();
    let mut offset=0usize;let mut blocks=0usize;
    while offset<literal.len(){
        b.check()?;
        let mut end=offset.saturating_add(capacity-2).min(literal.len());
        while !literal.is_char_boundary(end){end-=1;}
        if end==offset{return Err("E_SHAPE: E04 text grid cannot encode one scalar".into())}
        let text=call("context",json!({"text":&literal[offset..end]}),b)?;
        let count=positive(&text["tokenCount"])?;
        if !(3..=capacity).contains(&count)||text["context"]["shape"]!=json!([1,capacity,width])||
            text["mask"]["shape"]!=json!([1,1,1,capacity]){
            return Err("E_SHAPE: learned E04 text context".into())
        }
        let size=product(&[capacity,width])?;
        let encoded=text["context"]["values"].as_array().filter(|v|v.len()==size).ok_or("E_SHAPE: E04 sequence features")?;
        b.charge((size as u64).saturating_mul(40),0)?;
        for position in 1..count-1{
            let u=(offset as f64+(end-offset)as f64*(position as f64-0.5)/(count-2)as f64)/literal.len()as f64;
            let bin=((u*slots as f64)as usize).min(slots-1);
            bands[bin].push(&encoded[position*width..(position+1)*width],query)?;
        }
        offset=end;blocks+=1;
    }
    let mut values=Vec::new();
    for band in bands{
        if band.weight>0.{
            for value in band.values{
                let y=(value/band.weight)as f32;
                if !y.is_finite(){return Err("E_NUMERIC: E04 writing projection".into())}
                values.push(y)
            }
        }
    }
    if values.is_empty(){return Err("E_COVERAGE: empty E04 writing context".into())}
    Ok((values,blocks))
}

pub(super) fn workspace(nodes:usize,tokens:usize,capacity:usize,width:usize)->Result<u64>{
    let n=product(&[nodes,nodes.checked_add(tokens).and_then(|n|n.checked_add(17)).ok_or("E_LIMIT: E04 graph")?,192])?;
    let m=product(&[capacity,width,192])?;
    Ok(u64::try_from(n.checked_add(m).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: E04 script projection")?)?)
}

pub(super) fn context(document:&Value,prompt:&str,window:usize,capacity:usize,width:usize,
    nodes:usize,tokens:usize,call:&impl Fn(&str,Value,&mut Budget<'_>)->Result<Value>,
    b:&mut Budget<'_>)->Result<(Value,Value)>{
    let rows=passages(document,b)?;
    if capacity<rows.len()+1{return Err("E_SHAPE: insufficient E04 context for all script roles".into())}
    let reserved=capacity/(rows.len()+1);
    let (mut values,count)=project(prompt,reserved,width,capacity,None,call,b)?;
    let mut blocks=count;
    let mut query=vec![0.;width];
    for row in values.chunks_exact(width){
        for (dst,v) in query.iter_mut().zip(row){*dst+=f64::from(*v);}
    }
    for x in &mut query{*x/=(values.len()/width)as f64;}
    let mut bands=Vec::with_capacity(rows.len()+1);
    bands.push(values.len()/width);
    for (i,part) in rows.iter().enumerate(){
        let limit=if i+1==rows.len(){capacity-values.len()/width}else{reserved};
        let (encoded,n)=project(part.literal,limit,width,capacity,Some(&query),call,b)?;
        blocks=blocks.checked_add(n).ok_or("E_LIMIT: E07 sections")?;
        bands.push(encoded.len()/width);
        values.extend(encoded);
    }
    let used=values.len()/width;
    if used>capacity{return Err("E_LIMIT: E04 text bands".into())}
    let mut mask=vec![1f32;used];mask.resize(capacity,0.);
    values.resize(product(&[capacity,width])?,0.);
    let structure=graph(&rows,document,window,nodes,tokens,b)?;
    let typed=call("native-construction",structure,b)?;
    let fields=&typed["outputs"];
    if fields["context"]["shape"]!=json!([1,nodes,width])||fields["mask"]["shape"]!=json!([1,1,1,nodes]){
        return Err("E_SHAPE: signed E04 construction projection".into())
    }
    let elements=product(&[nodes,width])?;
    let context=fields["context"]["values"].as_array().filter(|v|v.len()==elements).ok_or("E_SHAPE: E04 graph context")?;
    let active=fields["mask"]["values"].as_array().filter(|v|v.len()==nodes).ok_or("E_SHAPE: E04 graph mask")?;
    for (i,v) in active.iter().enumerate(){
        let x=finite(v)?as f32;
        if x!=(if i<rows.len(){1.}else{0.}){return Err("E_SHAPE: E04 field activity".into())}
        mask.push(x);
    }
    for item in context{values.push(finite(item)?as f32);}
    let slots=capacity.checked_add(nodes).ok_or("E_LIMIT: E04 channels")?;
    let mut digest=Sha256::new();
    for x in values.iter().chain(mask.iter()){
        if !x.is_finite(){return Err("E_NUMERIC: E04 active script features".into())}
        digest.update(x.to_le_bytes());
    }
    let receipt=json!({"schema":"asterion.e04-writing-projection/1","source":document["sha256"],
        "section":document["section"],"sectionsUsed":rows.len(),"textWindows":blocks,"orderedBands":bands,
        "contextSha256":format!("{:x}",digest.finalize()),"qualityAccepted":false});
    let text=json!({"context":{"shape":[1,slots,width],"values":values},
        "mask":{"shape":[1,1,1,slots],"values":mask}});
    Ok((text,receipt))
}
