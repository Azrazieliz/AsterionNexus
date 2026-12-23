//! Measure complete written observations against the teaching projections.
//! The acquired E09 context head processes every eligible UTF-8 window.
//! A document votes once, not once per line. Directives remain typed evidence
//! elsewhere and cannot vote as prose. No reserved comparison enters here.
use super::*;

fn window(text:&str,limit:usize)->Result<usize>{
    let mut end=limit.min(text.len());
    while !text.is_char_boundary(end){end-=1;}
    if end==0{return Err("E_CAPACITY: no complete UTF-8 scalar fits the context window".into())}
    if end<text.len(){
        if let Some((i,ch))=text[..end].char_indices().rev().find(|&(i,c)|i>=end/2&&c.is_whitespace()){
            end=i+ch.len_utf8();
        }
    }
    Ok(end)
}

#[derive(Clone,Default)]
struct Score{sum:f64,correction:f64,favored:u64}
impl Score{
    fn add(&mut self,value:f64){
        let residual=value-self.correction;
        let next=self.sum+residual;
        self.correction=(next-self.sum)-residual;
        self.sum=next;
    }
}

#[derive(Default)]
pub(super) struct Survey{
    documents:u64,windows:u64,bytes:u64,excluded:u64,unresolved:u64,empty:u64,retained:u64,
}
impl Survey{
    pub(super) fn coverage(&self)->Value{
        json!({"schema":"asterion.observed-context-survey/1","documents":self.documents,
            "measuredWindows":self.windows,"observedUtf8Bytes":self.bytes,"excludedUtf8Bytes":self.excluded,
            "excluded":"blank fragments and @ directives","unresolved":self.unresolved,"noProse":self.empty,
            "identityVerified":false,"wholeDocumentJointContext":false})
    }
    pub(super) fn compare(&mut self,document:&Value,images:&[Study],limit:usize,b:&mut Budget<'_>,
                          mut encode:impl FnMut(&str,&mut Budget<'_>)->Result<Vec<f64>>)->Result<Option<Value>>{
        let text=nonempty(document,"text")?;
        if images.len()<2{return Err("E_EVIDENCE: context affinity needs competing teaching images".into())}
        let mut totals=vec![Score::default();images.len()];
        let mut ranked=Vec::with_capacity(images.len());
        let mut start=0usize;let mut measured=0u64;let mut decisive=0u64;let mut windows=0u64;
        let mut first=None;let mut last=[0usize;2];
        let mut digest=Sha256::new();digest.update(b"asterion.observed-context-utf8-ranges/1");
        for line in text.split_inclusive('\n'){
            let offset=start;start+=line.len();
            b.charge(line.len()as u64+1,0)?;
            if line.trim().is_empty()||line.trim_start().starts_with('@'){continue}
            let mut at=0;
            while at<line.len(){
                let bytes=window(&line[at..],limit)?;
                let range=[offset+at,offset+at+bytes];
                let part=&line[at..at+bytes];at+=bytes;
                b.charge(bytes as u64*4+256,0)?;
                if part.trim().is_empty(){continue}
                let feature=encode(part,b)?;
                ranked.clear();
                for (i,image) in images.iter().enumerate(){
                    b.charge(feature.len()as u64*4+64,0)?;
                    let score=similarity(&feature,&image.feature)?;
                    if !score.is_finite(){return Err("E_NUMERIC: nonfinite document affinity".into())}
                    totals[i].add(score*bytes as f64);
                    ranked.push((score,i));
                }
                ranked.sort_by(|a,z|z.0.total_cmp(&a.0));
                if ranked[0].0>0.&&ranked[0].0>ranked[1].0{
                    totals[ranked[0].1].favored+=bytes as u64;
                    decisive+=bytes as u64;
                }
                digest.update((range[0]as u64).to_le_bytes());digest.update((range[1]as u64).to_le_bytes());
                digest.update(part.as_bytes());
                first.get_or_insert(range);last=range;windows+=1;measured+=bytes as u64;
            }
        }
        self.documents+=1;self.windows+=windows;self.bytes+=measured;self.excluded+=text.len()as u64-measured;
        let Some(first)=first else{self.empty+=1;return Ok(None)};
        ranked.clear();
        for (i,score) in totals.iter().enumerate(){ranked.push((score.sum/measured as f64,i));}
        ranked.sort_by(|a,z|z.0.total_cmp(&a.0));
        let (best,index)=ranked[0];let (second,alternative)=ranked[1];
        let support=totals[index].favored;
        if best<=0.||best<=second||support<=decisive-support{
            self.unresolved+=1;return Ok(None)
        }
        let mut link=json!({"document":document["sha256"],"image":images[index].root,
            "alternative":images[alternative].root,"cosine":best,"margin":best-second,
            "identityVerified":false,"measuredWindows":windows,"observedUtf8Bytes":measured,
            "supportingBytes":support,"competingBytes":decisive-support,"unresolvedBytes":measured-decisive,
            "firstRange":first,"lastRange":last,"utf8RangesSha256":format!("{:x}",digest.finalize())});
        if windows==1{link["utf8Range"]=json!(first);}
        let size=crate::native_program::value_bytes(&link,b.limits.memory_bytes,0)?;
        self.retained=self.retained.checked_add(size).filter(|n|*n<=b.limits.memory_bytes/64)
            .ok_or("E_RESOURCE_EXHAUSTED: retained cross-modal observations")?;
        Ok(Some(link))
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn image(root:&str,v:Vec<f64>)->Study{
        Study{raw:vec![],pixels:vec![],root:root.into(),feature:v,alignment:0.}
    }
    #[test]
    fn later_text_and_partial_utf8_boundaries_matter_but_directives_do_not()->Result<()>{
        let images=vec![image("left",vec![1.,0.]),image("right",vec![0.,1.])];
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut survey=Survey::default();let mut seen=String::new();
        let text="@scene hidden left label\nleft\n星星星星星星星星星星";
        let link=survey.compare(&json!({"sha256":"document","text":text}),&images,7,&mut b,|part,_|{
            seen.push_str(part);Ok(if part.starts_with("left"){vec![1.,0.]}else{vec![0.,1.]})
        })?.ok_or("expected complete comparison")?;
        assert_eq!(seen,"left\n星星星星星星星星星星");
        assert_eq!(link["image"],"right");assert_eq!(link["competingBytes"],5);
        assert_eq!(link["supportingBytes"],30);assert!(link["utf8Range"].is_null());
        let tie=survey.compare(&json!({"sha256":"other","text":"a\nb\n"}),&images,7,&mut b,
            |part,_|Ok(if part.starts_with('a'){vec![1.,0.]}else{vec![0.,1.]}))?;
        assert!(tie.is_none());assert_eq!(survey.coverage()["unresolved"],1);
        Ok(())
    }
}
