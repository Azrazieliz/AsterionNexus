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
                          encode:impl FnMut(&str,&mut Budget<'_>)->Result<Vec<f64>>)->Result<Option<Value>>{
        self.compare_loaded(0,&mut crate::knowledge_relations::InlineWritten(std::slice::from_ref(document)),images,limit,b,encode)
    }
    pub(super) fn compare_loaded(&mut self,index:usize,source:&mut impl crate::knowledge_relations::WrittenReader,images:&[Study],limit:usize,b:&mut Budget<'_>,
                          mut encode:impl FnMut(&str,&mut Budget<'_>)->Result<Vec<f64>>)->Result<Option<Value>>{
        if images.len()<2{return Err("E_EVIDENCE: context affinity needs competing teaching images".into())}
        let mut totals=vec![Score::default();images.len()];
        let mut ranked=Vec::with_capacity(images.len());
        let mut measured=0u64;let mut decisive=0u64;let mut windows=0u64;
        let mut first=None;let mut last=[0u64;2];
        let mut digest=Sha256::new();digest.update(b"asterion.observed-context-utf8-ranges/1");
        // Preserve the exact same model-input windows regardless of
        // source fragment boundaries. Do not pick a new window boundary
        // merely because the reader's buffer ended. One suffix plus the
        // incoming bounded fragment is sufficient; source offsets remain
        // absolute, and a directive contributes no prose vote.
        let mut pending=String::new();let mut pending_offset=0u64;
        let scan=source.scan(index,b,&mut |_,offset,line,boundary,b|{
            b.charge(line.len()as u64+1,0)?;
            if boundary.kind.directive(){
                if !pending.trim().is_empty(){return Err("E_INVARIANT: exact prose/directive boundary".into())}
                pending.clear();return Ok(())
            }
            if pending.is_empty(){pending_offset=offset;}
            else if pending_offset.checked_add(pending.len()as u64)!=Some(offset){
                return Err("E_INTEGRITY: noncontiguous written context fragments".into())
            }
            pending.try_reserve(line.len())?;pending.push_str(line);
            let mut at=0;
            while at<pending.len()&&(boundary.line_end||pending.len()-at>limit){
                let bytes=window(&pending[at..],limit)?;
                let range=[pending_offset.checked_add(at as u64).ok_or("E_LIMIT: context offset")?,
                    pending_offset.checked_add(at as u64).and_then(|n|n.checked_add(bytes as u64)).ok_or("E_LIMIT: context extent")?];
                let part=&pending[at..at+bytes];at+=bytes;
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
            if at>0{pending.drain(..at);pending_offset=pending_offset.checked_add(at as u64).ok_or("E_LIMIT: context offset")?;}
            if boundary.line_end&&!pending.is_empty(){return Err("E_INVARIANT: incomplete context line".into())}
            Ok(())
        })?;
        if !pending.is_empty(){return Err("E_INVARIANT: incomplete written context source".into())}
        self.documents+=1;self.windows+=windows;self.bytes+=measured;self.excluded+=scan.bytes-measured;
        let Some(first)=first else{self.empty+=1;return Ok(None)};
        ranked.clear();
        for (i,score) in totals.iter().enumerate(){ranked.push((score.sum/measured as f64,i));}
        ranked.sort_by(|a,z|z.0.total_cmp(&a.0));
        let (best,index)=ranked[0];let (second,alternative)=ranked[1];
        let support=totals[index].favored;
        if best<=0.||best<=second||support<=decisive-support{
            self.unresolved+=1;return Ok(None)
        }
        let mut link=json!({"document":scan.root,"image":images[index].root,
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
    fn native_context_windows_do_not_change_at_fragment_boundaries()->Result<()>{
        let images=vec![image("left",vec![1.,0.]),image("right",vec![0.,1.])];
        let cancel=AtomicBool::new(false);
        let text=format!("{}\n@notes {}\nFinal witness.", "雪𐐀 alpha beta ".repeat(9000),"x ".repeat(40000));
        let request=json!({"sha256":format!("{:x}",Sha256::digest(text.as_bytes())),"text":text});
        let run=|memory_bytes|->Result<(Option<Value>,Vec<String>)>{
            let mut b=Budget::new(operative::Limits{memory_bytes,work:50_000_000,..Default::default()},&cancel);
            let mut survey=Survey::default();let mut observed=Vec::new();
            let link=survey.compare(&request,&images,513,&mut b,|part,_|{
                observed.push(hash(part.as_bytes()));Ok(vec![1.,0.])
            })?;
            Ok((link,observed))
        };
        let a=run(1<<20)?;let z=run(8<<20)?;
        assert_eq!(a,z);assert!(a.0.is_some()&&a.1.len()>100);
        Ok(())
    }
    #[test]
    fn later_text_and_partial_utf8_boundaries_matter_but_directives_do_not()->Result<()>{
        let images=vec![image("left",vec![1.,0.]),image("right",vec![0.,1.])];
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut survey=Survey::default();let mut seen=String::new();
        let text="@scene hidden left label\nleft\n星星星星星星星星星星";
        let link=survey.compare(&json!({"sha256":format!("{:x}",Sha256::digest(text.as_bytes())),"text":text}),&images,7,&mut b,|part,_|{
            seen.push_str(part);Ok(if part.starts_with("left"){vec![1.,0.]}else{vec![0.,1.]})
        })?.ok_or("expected complete comparison")?;
        assert_eq!(seen,"left\n星星星星星星星星星星");
        assert_eq!(link["image"],"right");assert_eq!(link["competingBytes"],5);
        assert_eq!(link["supportingBytes"],30);assert!(link["utf8Range"].is_null());
        let tie=survey.compare(&json!({"sha256":format!("{:x}",Sha256::digest(b"a\nb\n")),"text":"a\nb\n"}),&images,7,&mut b,
            |part,_|Ok(if part.starts_with('a'){vec![1.,0.]}else{vec![0.,1.]}))?;
        assert!(tie.is_none());assert_eq!(survey.coverage()["unresolved"],1);
        Ok(())
    }
}
