//! Original form diversity uses the acquired conditional lexical
//! distribution. No reference notes, waveform or score are reconstructed.
use crate::Result;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
pub(super) const POLICY:&str="asterion.sound-seeded-acquired-goal/1";
pub(super) struct Draw<'a>{seed:&'a str,section:usize}
impl<'a> Draw<'a>{
    pub(super) fn open(q:&'a Value,section:usize)->Result<Option<Self>>{
        let Some(row)=q.get("goalSampling")else{return Ok(None)};
        let seed=row["seed"].as_str().filter(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))).ok_or("E_TYPE: exact original goal seed")?;
        if row.as_object().is_none_or(|v|v.len()!=3)||row["policy"]!=POLICY||row["section"]!=section as u64{
            return Err("E_INTEGRITY: original goal draw section identity".into());
        }
        Ok(Some(Self{seed,section}))
    }
    pub(super) fn receipt(&self)->Value{json!({"policy":POLICY,"seed":self.seed,"section":self.section})}
    pub(super) fn choose(&self,prefix:&str,options:&[&str],candidates:&[(usize,f64)],termination:bool)->Result<(usize,Value)>{
        if candidates.is_empty()||options.len()!=candidates.len()||candidates.iter().enumerate().any(|(i,(n,v))|i!=*n||!v.is_finite()){
            return Err("E_NUMERIC: acquired original goal distribution".into())
        }
        let high=candidates.iter().map(|(_,v)|*v).fold(f64::NEG_INFINITY,f64::max);
        let mut mass=candidates.iter().map(|(_,v)|libm::exp(*v-high)).collect::<Vec<_>>();
        // The grammar considers EOS and newline the same valid end of
        // current section. Their combined probability competes with comma.
        if termination{
            if options!=["","\n",","]{return Err("E_INTEGRITY: original goal termination grammar".into());}
            mass[0]+=mass[1];mass[1]=0.;
        }
        let total=mass.iter().sum::<f64>();
        let mut digest=Sha256::new();digest.update(POLICY.as_bytes());digest.update(self.seed.as_bytes());
        digest.update((self.section as u64).to_le_bytes());
        digest.update((prefix.len()as u64).to_le_bytes());digest.update(prefix.as_bytes());
        for option in options{digest.update((option.len()as u64).to_le_bytes());digest.update(option.as_bytes());}
        let bytes=digest.finalize();let draw=u64::from_le_bytes(bytes[..8].try_into()?)>>11;
        let fraction=draw as f64/(1u64<<53)as f64;
        let point=fraction*total;let mut cumulative=0.;
        let selected=mass.iter().enumerate().filter(|(_,n)|**n>0.).find_map(|(i,n)|{cumulative+=n;(point<cumulative).then_some(i)})
            .or_else(||mass.iter().rposition(|n|*n>0.)).ok_or("E_NUMERIC: acquired original goal mass")?;
        Ok((selected,json!({"policy":POLICY,"drawBits":format!("{draw:014x}"),"selectedConditionalMass":mass[selected]/total,
            "branchCount":mass.iter().filter(|n|**n>0.).count(),"terminationCombined":termination})))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn same_seed_is_exact_and_different_seed_can_change_original_form()->Result<()>{
        let logits=[(0,0.),(1,0.),(2,-0.4)];let opts=["rising","falling","steady"];
        let mut seen=std::collections::BTreeSet::new();
        for seed in 0..64{let seed=format!("{seed:064x}");let row=json!({"goalSampling":{"policy":POLICY,"seed":seed,"section":2}});
            let draw=Draw::open(&row,2)?.unwrap();let chosen=draw.choose("original, ",&opts,&logits,false)?;
            assert_eq!(chosen,draw.choose("original, ",&opts,&logits,false)?);seen.insert(chosen.0);
            assert!(chosen.1["selectedConditionalMass"].as_f64().unwrap()>0.);
            assert!(Draw::open(&row,3).is_err());
        }
        assert_eq!(seen.len(),3);Ok(())
    }
    #[test]fn termination_combines_end_events_and_impossible_tail_is_not_drawn()->Result<()>{
        let row=json!({"goalSampling":{"policy":POLICY,"seed":"0".repeat(64),"section":0}});
        let draw=Draw::open(&row,0)?.unwrap();
        let (chosen,proof)=draw.choose("original goal",&["","\n",","],&[(0,0.),(1,0.),(2,-10000.)],true)?;
        assert_eq!(chosen,0);assert_eq!(proof["selectedConditionalMass"],1.);assert_eq!(proof["branchCount"],1);Ok(())
    }
}
