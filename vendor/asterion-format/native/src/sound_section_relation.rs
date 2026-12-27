//! Actual complete preceding section energy, retained causally, informs the
//! current native learned relation clause. No raw sample replay, score
//! transcription or generated future target information is used.
use super::{bits,number,Result,Value,json};
pub(super) const POLICY:&str="asterion.sound-actual-section-relation/1";
#[derive(Clone)]
struct Span{index:u64,start:u64,end:u64,frames:u64,power:f64}
impl Span{
    fn wire(&self)->Value{json!({"index":self.index,"start":self.start,"end":self.end,"frames":self.frames,"power":bits(self.power)})}
    fn read(v:&Value,channels:usize)->Result<Self>{
        let u=|k:&str|v[k].as_u64().ok_or("E_TYPE: actual Sound section clock");
        let s=Self{index:u("index")?,start:u("start")?,end:u("end")?,frames:u("frames")?,power:number(&v["power"])?};
        if v.as_object().is_none_or(|v|v.len()!=5)||s.end<=s.start||s.frames>s.end-s.start||s.power<0.||
            s.power>s.frames as f64*channels as f64+1e-8{return Err("E_EVIDENCE: exact actual Sound section moments".into())}
        Ok(s)
    }
    fn complete(&self)->bool{self.frames==self.end-self.start}
    fn rms(&self,channels:usize)->f64{(self.power/(self.frames as f64*channels as f64)).sqrt()}
}
#[derive(Clone)]
pub(super) struct Section{current:Span,previous:Option<Span>,channels:usize}
fn level(rms:f64)->usize{if rms<0.05{0}else if rms<0.2{1}else if rms<0.5{2}else{3}}
const LEVELS:[&str;4]=["very quiet","quiet","moderate level","high level"];
const RELATIONS:[&str;3]=["lower level than preceding","similar level to preceding","higher level than preceding"];
impl Section{
    pub(super) fn open(q:&Value,raw:Option<&Value>,position:u64,channels:usize)->Result<Option<Self>>{
        let Some(clock)=q.get("sectionClock")else{
            if raw.is_some(){return Err("E_SCOPE: actual Sound section route changed".into())}return Ok(None)
        };
        let u=|k:&str|clock[k].as_u64().ok_or("E_TYPE: authored Sound section clock");
        let (index,start,end)=(u("index")?,u("start")?,u("end")?);
        if clock["policy"]!=POLICY||clock.as_object().is_none_or(|v|v.len()!=4)||start>=end||position<start||position>=end||
            !(1..=2).contains(&channels){return Err("E_CLOCK: exact current Sound section".into())}
        let current=Span{index,start,end,frames:0,power:0.};
        let Some(raw)=raw else{
            if position!=0||start!=0||index!=0{return Err("E_CLOCK: initial actual Sound section".into())}
            return Ok(Some(Self{current,previous:None,channels}))
        };
        if raw["policy"]!=POLICY||raw.as_object().is_none_or(|v|v.len()!=3){return Err("E_INTEGRITY: exact Sound section state".into())}
        let old=Span::read(&raw["current"],channels)?;
        let previous=if raw["previous"].is_null(){None}else{Some(Span::read(&raw["previous"],channels)?)};
        if old.start.checked_add(old.frames)!=Some(position)||
            previous.as_ref().is_some_and(|p|!p.complete()||p.end!=old.start||p.index.checked_add(1)!=Some(old.index))||
            (old.index==0)!=previous.is_none(){return Err("E_CLOCK: retained actual Sound section continuity".into())}
        if (index,start,end)==(old.index,old.start,old.end){
            if old.complete(){return Err("E_CLOCK: completed Sound section cannot be extended".into())}
            return Ok(Some(Self{current:old,previous,channels}))
        }
        if !old.complete()||start!=old.end||index!=old.index.checked_add(1).ok_or("E_LIMIT: Sound section index")?{
            return Err("E_CLOCK: nonconsecutive actual Sound section".into())
        }
        Ok(Some(Self{current,previous:Some(old),channels}))
    }
    pub(super) fn append(&mut self,frame:&[f64])->Result<()>{
        if self.current.complete()||frame.len()!=self.channels{return Err("E_CLOCK: Sound delivery crossed section boundary".into())}
        for &x in frame{self.current.power+=x*x;}
        self.current.frames+=1;Ok(())
    }
    pub(super) fn wire(&self)->Value{
        json!({"policy":POLICY,"current":self.current.wire(),"previous":self.previous.as_ref().map(Span::wire)})
    }
    pub(super) fn boundary(&self)->bool{self.current.frames==0}
    pub(super) fn condition(&self,goal:&str,capacity:usize)->Result<(String,Option<Value>)>{
        let Some(previous)=&self.previous else{return Ok((goal.into(),None))};
        let mut fields=goal.split(", ").collect::<Vec<_>>();
        if fields.len()<4||fields[0]!="Sound"||!RELATIONS.contains(&fields[3]){return Ok((goal.into(),None))}
        let Some(target)=LEVELS.iter().position(|&l|l==fields[1])else{return Ok((goal.into(),None))};
        let observed=level(previous.rms(self.channels));
        // Compare categories, not a fabricated future target amplitude.
        let relation=RELATIONS[if target<observed{0}else if target>observed{2}else{1}];
        let old=fields[3];fields[3]=relation;
        let conditioned=fields.join(", ");
        if conditioned.len()+2>capacity{return Ok((goal.into(),None))}
        let receipt=if self.boundary(){Some(json!({"policy":POLICY,"section":self.current.index,
            "actualPriorSection":previous.index,"observedThrough":previous.end,"observedRms":previous.rms(self.channels),
            "observedLevel":LEVELS[observed],"intendedLevel":LEVELS[target],"plannedRelation":old,
            "conditionedRelation":relation,"changed":old!=relation,"usesFutureTarget":false}))}else{None};
        Ok((conditioned,receipt))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_complete_predecessor_changes_only_intended_relative_clause_and_resume_is_exact()->Result<()>{
        let clock=|index,start,end|json!({"sectionClock":{"policy":POLICY,"index":index,"start":start,"end":end}});
        let mut a=Section::open(&clock(0,0,4),None,0,2)?.unwrap();
        for _ in 0..4{a.append(&[0.7,0.7])?;}
        let b=Section::open(&clock(1,4,8),Some(&a.wire()),4,2)?.unwrap();
        let original="Sound, quiet, rising dynamics, higher level than preceding, frequent level rises";
        let (goal,evidence)=b.condition(original,128)?;
        assert_eq!(goal,"Sound, quiet, rising dynamics, lower level than preceding, frequent level rises");
        assert_eq!(evidence.unwrap()["observedLevel"],"high level");
        let mut b= b;b.append(&[0.1,0.2])?;
        let restored=Section::open(&clock(1,4,8),Some(&b.wire()),5,2)?.unwrap();
        assert_eq!(b.wire(),restored.wire());assert_eq!(restored.condition(original,128)?.0,goal);
        assert!(Section::open(&clock(2,5,9),Some(&b.wire()),5,2).is_err());Ok(())
    }
}
