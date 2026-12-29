//! Complete literal source course for an admitted fixed Artwork context
//! encoder. Every page is exact UTF-8 from the authored direction (or
//! selected signed Knowledge labels in the ordinary default route).
//! Never truncate, synthesize new labels, or extend learned dimensions.
use super::*;

pub(super) const SCHEMA:&str="asterion.artwork-complete-direction/1";
#[derive(Clone,Copy,Debug)]pub(super) struct Page{pub(super) start:usize,pub(super) end:usize,pub(super) tokens:usize,pub(super) bridge:bool}
impl Page{
    pub(super) fn wire(self,source:&str)->Value{
        json!({"startByte":self.start,"endByte":self.end,"tokenCount":self.tokens,"bridge":self.bridge,
            "literalSha256":global_reference::sha(source[self.start..self.end].as_bytes())})
    }
}
pub(super) fn available(program:&Value)->bool{
    let binding=&program["context_encode"];
    let Some(port)=binding["token_input"].as_str()else{return false};
    binding["textOnly"]==true&&program["tokenizer"]["pieces"].is_object()&&
        program["encoder"]["inputs"][port]["shape"].as_array().is_some_and(|v|v.len()==2&&v[0]==1&&v[1].as_u64().is_some_and(|n|n>=3))
}
/// Use exact acquired token boundaries first, then remeasure each emitted
/// substring with the same tokenizer. Substring BPE ranks need not equal
/// a restriction of the full text's merges. UTF-8 scalars are never split.
pub(super) fn pages(source:&str,program:&Value,b:&mut Budget<'_>)->Result<Vec<Page>>{
    let binding=&program["context_encode"];
    if !available(program){return Err("E_MODEL: actual acquired literal visual context required".into());}
    let port=operative::field(binding,"token_input")?;
    let capacity=program["encoder"]["inputs"][port]["shape"][1].as_u64().ok_or("E_MODEL: actual visual literal capacity")? as usize;
    page_ranges(source,&program["tokenizer"],capacity,b)
}
fn page_ranges(source:&str,tokenizer:&Value,capacity:usize,b:&mut Budget<'_>)->Result<Vec<Page>>{
    if capacity<3{return Err("E_MODEL: usable literal visual context capacity".into());}
    let cancel=b.cancellation();
    let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let outcome=(||->Result<Vec<Page>>{
        let full=crate::owned_decode::literal_observed_tokens(source.as_bytes(),tokenizer,&mut numeric,cancel)?;
        if full.len()<=capacity{return Ok(vec![Page{start:0,end:source.len(),tokens:full.len(),bridge:false}]);}
        let pieces=tokenizer["pieces"].as_object().ok_or("E_MODEL: actual visual literal token pieces")?;
        let body=full.get(1..full.len()-1).ok_or("E_MODEL: complete visual literal token frame")?;
        let extent=(body.len()as u64).checked_mul(96).ok_or("E_LIMIT: exact visual literal page metadata")?;
        numeric.reserve(extent)?;
        let mut offsets=Vec::with_capacity(body.len()+1);offsets.push(0usize);
        let mut position=0usize;
        for token in body{
            numeric.charge(1,cancel)?;
            let raw=pieces.get(&token.to_string()).and_then(Value::as_array).ok_or("E_MODEL: exact literal token byte extent")?;
            let end=position.checked_add(raw.len()).filter(|v|*v<=source.len()).ok_or("E_INTEGRITY: literal token coverage")?;
            if !raw.iter().zip(&source.as_bytes()[position..end]).all(|(a,z)|a.as_u64()==Some(u64::from(*z))){
                return Err("E_INTEGRITY: acquired literal token does not preserve exact source bytes".into())
            }
            position=end;offsets.push(position);
        }
        if position!=source.len(){return Err("E_INTEGRITY: complete literal token coverage".into())}
        let count=capacity-2;
        // Exact page ends prefer existing word/sentence boundaries at the
        // latest feasible point. The preference is only segmentation:
        // every byte is still represented even for an unbroken long word.
        let mut base=Vec::<(usize,usize,Page)>::new();let mut start=0usize;
        while start<body.len(){
            let maximum=(start.saturating_add(count)).min(body.len());
            let lower=start.saturating_add(count.saturating_mul(3)/4).min(maximum);
            let mut selected=None;
            let boundary=|i:usize|source.is_char_boundary(offsets[i])&&
                source[..offsets[i]].chars().next_back().is_some_and(|c|c.is_whitespace()||matches!(c,'.'|','|';'|':'|'!'|'?'));
            let natural=(lower.max(start+1)..=maximum).rev().filter(|&i|boundary(i));
            let others=(start+1..=maximum).rev().filter(|&i|source.is_char_boundary(offsets[i])&&!boundary(i));
            for end in natural.chain(others){
                numeric.charge(1,cancel)?;
                let text=&source[offsets[start]..offsets[end]];
                let tokens=crate::owned_decode::literal_observed_tokens(text.as_bytes(),tokenizer,&mut numeric,cancel)?.len();
                if tokens<=capacity{selected=Some((end,tokens));break;}
            }
            let (end,tokens)=selected.ok_or("E_RESOURCE_EXHAUSTED: visual context cannot hold one exact literal scalar")?;
            base.push((start,end,Page{start:offsets[start],end:offsets[end],tokens,bridge:false}));start=end;
        }
        // A genuine bridge across each disjoint source boundary carries
        // original contiguous wording, never a summary or hallucinated
        // relation. Both sides participate where the acquired window fits.
        let mut output=Vec::new();
        for i in 0..base.len(){
            output.push(base[i].2);
            if i+1==base.len(){break;}
            let junction=base[i].1;
            let mut left=junction.saturating_sub(count.div_ceil(2)).max(base[i].0);
            let mut right=(left.saturating_add(count)).min(base[i+1].1);
            while left<junction&&!source.is_char_boundary(offsets[left]){left+=1;}
            while right>junction&&!source.is_char_boundary(offsets[right]){right-=1;}
            while left<junction&&right>junction{
                numeric.charge(1,cancel)?;
                let text=&source[offsets[left]..offsets[right]];
                let tokens=crate::owned_decode::literal_observed_tokens(text.as_bytes(),tokenizer,&mut numeric,cancel)?.len();
                if tokens<=capacity{
                    output.push(Page{start:offsets[left],end:offsets[right],tokens,bridge:true});break
                }
                if junction-left>=right-junction{
                    left+=1;while left<junction&&!source.is_char_boundary(offsets[left]){left+=1;}
                }else{right-=1;while right>junction&&!source.is_char_boundary(offsets[right]){right-=1;}}
            }
        }
        Ok(output)
    })();
    b.record_observed(numeric.work,0,false)?;
    outcome
}

/// Ordinary acquisition uses the exact same literal segmentation as
/// serving. A signed context width only bounds one window, not the set of
/// source observations that can eventually enter the acquired graph.
pub(crate) fn selected_training_page(source:&str,tokenizer:&Value,capacity:usize,visit:u64,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let rows=page_ranges(source,tokenizer,capacity,b)?;
    if rows.is_empty(){return Err("E_INTEGRITY: no exact literal acquisition pages".into())}
    let index=(visit%rows.len()as u64)as usize;let page=rows[index];
    let actual=&source[page.start..page.end];
    let stop=b.cancellation();
    let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let tokens=crate::owned_decode::literal_observed_tokens(actual.as_bytes(),tokenizer,&mut numeric,stop);
    b.record_observed(numeric.work,0,false)?;
    let mut tokens=tokens?;
    if tokens.len()!=page.tokens||tokens.len()>capacity{return Err("E_INTEGRITY: exact literal acquisition page token extent".into())}
    tokens.resize(capacity,0);
    Ok((json!({"shape":[1,capacity],"dtype":"int32","values":tokens}),
        json!({"page":page.wire(source),"selectedPage":index,"pages":rows.len()})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn literal_pages_preserve_exact_unicode_and_cover_ordered_source()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&c);
        let pieces=(0..=255u8).map(|v|((8+v as usize).to_string(),json!([v]))).collect::<serde_json::Map<_,_>>();
        let program=json!({"context_encode":{"textOnly":true,"token_input":"tokens"},"encoder":{"inputs":{"tokens":{"shape":[1,12]}}},
            "tokenizer":{"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]}});
        let source="月の光 — mirrored glass; distant blue. A long word";
        let result=pages(source,&program,&mut b)?;
        let mut rebuilt=String::new();
        for page in &result{
            assert!(source.is_char_boundary(page.start)&&source.is_char_boundary(page.end)&&page.tokens<=12);
            if !page.bridge{rebuilt.push_str(&source[page.start..page.end]);}
        }
        assert_eq!(rebuilt,source);assert!(result.iter().any(|v|v.bridge));Ok(())
    }
}
