//! The first study format stores one 24-bit JSON-safe word. Larger studies
//! use *all* equally ordered words, including a validated final partial word.
//! Positions address original SHA records, not observation counts or votes.
use super::*;

const WIDTH:usize=24;
pub(super) const LEGACY:&str="asterion.observed-associations/1";
pub(super) const EXTENDED:&str="asterion.observed-associations/2";

#[derive(Clone)]
pub(super) struct Mask(Vec<u32>);
impl Mask{
    pub(super) fn new(n:usize)->Self{Self(vec![0;n.div_ceil(WIDTH)])}
    pub(super) fn set(&mut self,i:usize){self.0[i/WIDTH]|=1<<(i%WIDTH);}
    pub(super) fn has(&self,i:usize)->bool{self.0[i/WIDTH]&(1<<(i%WIDTH))!=0}
    pub(super) fn union(&mut self,other:&Self){
        for (v,&add) in self.0.iter_mut().zip(&other.0){*v|=add;}
    }
    pub(super) fn overlap(&self,other:&Self)->bool{
        self.0.iter().zip(&other.0).any(|(&a,&z)|a&z!=0)
    }
    pub(super) fn count(&self)->u64{self.0.iter().map(|v|u64::from(v.count_ones())).sum()}
    pub(super) fn common(&self,other:&Self)->u64{
        self.0.iter().zip(&other.0).map(|(&a,&z)|u64::from((a&z).count_ones())).sum()
    }
    pub(super) fn intersection(&self,other:&Self)->Self{
        Self(self.0.iter().zip(&other.0).map(|(&a,&z)|a&z).collect())
    }
    pub(super) fn without(&self,other:&Self)->Self{
        Self(self.0.iter().zip(&other.0).map(|(&a,&z)|a&!z).collect())
    }
    pub(super) fn wire(&self)->Value{if self.0.len()==1{json!(self.0[0])}else{json!(self.0)}}
    pub(super) fn read(value:&Value,n:usize)->Result<Self>{
        if n==0{return Err("E_EVIDENCE: observation mask without sources".into())}
        let words=if n<=WIDTH{std::slice::from_ref(value)}else{
            value.as_array().filter(|a|a.len()==n.div_ceil(WIDTH)).ok_or("E_EVIDENCE: full observation mask required")?.as_slice()
        };
        let mut out=Self::new(n);
        for(i,part)in words.iter().enumerate(){
            let width=(n-i*WIDTH).min(WIDTH);
            out.0[i]=part.as_u64().filter(|v|*v<(1u64<<width)).ok_or("E_EVIDENCE: observation outside source roster")? as u32;
        }
        Ok(out)
    }
}

pub(super) fn schema(n:usize)->&'static str{if n<=WIDTH{LEGACY}else{EXTENDED}}
pub(super) fn blocks(n:usize)->u64{n.div_ceil(WIDTH)as u64}

/// Account for the indexed lexical frontier before collecting it. Records
/// with the same normalized prose cannot create another independent vote by
/// changing punctuation or adding a machine declaration. A directive-only
/// document contributes to its own typed mechanism but never suggests prose.
pub(super) fn index(originals:&[Value],brief:&str,b:&mut Budget<'_>)->Result<(Vec<String>,Vec<(String,Vec<usize>)>,Vec<Vec<usize>>)>{
    let mut roots=BTreeSet::new();let mut documents=BTreeSet::new();
    let mut postings=BTreeMap::<String,Vec<usize>>::new();
    let mut hashes=Vec::new();
    let mut held=(originals.len() as u64).checked_mul(768).ok_or("E_LIMIT: observation root count")?;
    for (i,row) in originals.iter().enumerate(){
        let text=row["text"].as_str().filter(|s|!s.trim().is_empty()).ok_or("E_TYPE: written original")?;
        let length=text.len()as u64;
        b.charge(length.checked_mul(128).ok_or("E_LIMIT: lexical scan work")?,0)?;
        if held.checked_add(length.checked_mul(96).ok_or("E_LIMIT: written observation")?).is_none_or(|n|n>b.limits.memory_bytes/8){
            return Err("E_RESOURCE_EXHAUSTED: lexical observation and vocabulary workspace".into());
        }
        let root=format!("{:x}",Sha256::digest(text.as_bytes()));
        let words=text.lines().filter(|line|!line.trim_start().starts_with('@')).flat_map(terms).collect::<BTreeSet<_>>();
        let mut fingerprint=Sha256::new();
        let fallback=if words.is_empty(){Some(terms(text))}else{None};
        fingerprint.update([u8::from(fallback.is_some())]);
        for term in fallback.as_ref().unwrap_or(&words){
            fingerprint.update((term.len()as u64).to_le_bytes());fingerprint.update(term.as_bytes());
        }
        if root!=row["sha256"]||!roots.insert(root.clone())||!documents.insert(fingerprint.finalize()){
            return Err("E_EVIDENCE: repeated, equivalent or altered written observations".into())
        }
        hashes.push(root);
        for term in words{
            held=held.checked_add(if postings.contains_key(&term){32}else{384})
                .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: written observation index")?;
            postings.entry(term).or_default().push(i);
        }
    }
    let focus_bytes=(brief.len() as u64).checked_mul(96).ok_or("E_LIMIT: observation brief workspace")?;
    if held.checked_add(focus_bytes).is_none_or(|m|m>b.limits.memory_bytes/8){
        return Err("E_RESOURCE_EXHAUSTED: lexical priority vocabulary".into())
    }
    b.charge(focus_bytes,0)?;
    let focus=terms(brief);
    let mut vocabulary=postings.into_iter().filter(|(_,ids)|ids.len()>=2&&ids.len()<originals.len()).collect::<Vec<_>>();
    let total=vocabulary.len();
    b.charge((total as u64).checked_mul(u64::from(usize::BITS-total.max(1).leading_zeros())*128)
        .ok_or("E_LIMIT: lexical priority work")?,0)?;
    vocabulary.sort_unstable_by(|(a,x),(z,y)|focus.contains(z).cmp(&focus.contains(a))
        .then_with(||y.len().cmp(&x.len())).then_with(||a.cmp(z)));
    // Keep complete observed postings, not a frequency-selected subset
    // dictated by a cubic dense search estimate. A reciprocal sparse index
    // lets the solver visit only pairs/triples that actually co-occurred.
    let indexed=vocabulary.iter().try_fold(0u64,|n,(_,ids)|n.checked_add(ids.len()as u64).ok_or("E_LIMIT: sparse observation postings"))?;
    let reciprocal=indexed.checked_mul(24).and_then(|n|n.checked_add((originals.len()as u64).checked_mul(96)?))
        .and_then(|n|n.checked_add((total as u64).checked_mul(1024)?)).ok_or("E_LIMIT: sparse observation workspace")?;
    if held.checked_add(reciprocal).is_none_or(|n|n>b.limits.memory_bytes/4){
        return Err("E_RESOURCE_EXHAUSTED: complete sparse observation workspace".into());
    }
    b.charge(indexed.checked_mul(64).ok_or("E_LIMIT: reciprocal observation work")?,0)?;
    let mut document_terms=vec![Vec::<usize>::new();originals.len()];
    for (term,(_,ids)) in vocabulary.iter().enumerate(){
        for &id in ids{document_terms[id].push(term);}
    }
    Ok((hashes,vocabulary,document_terms))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn word_ranges_are_exact_and_wrong_shapes_never_alias(){
        assert!(Mask::read(&json!(0),0).is_err());
        let mut bits=Mask::new(73);
        for i in [0,23,24,47,48,72]{bits.set(i)}
        let wire=bits.wire();
        assert_eq!(wire,json!([8388609,8388609,1,1]));
        assert_eq!(Mask::read(&wire,73).unwrap().count(),6);
        assert!(Mask::read(&json!([8388609,8388609,1,2]),73).is_err());
        assert!(Mask::read(&json!([8388609,8388609,1]),73).is_err());
        assert!(Mask::read(&json!(1),73).is_err());
        assert!(Mask::read(&json!([1]),24).is_err());
        assert_eq!(Mask::read(&json!(8388609),24).unwrap().count(),2);
    }
}
