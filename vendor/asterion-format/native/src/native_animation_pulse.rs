//! E04 performance from a selected timed E05/E06 stem. The host renders
//! those samples with the movie's exact trim, resampling, gain, fades and
//! rounding. This is a loudness response, not phoneme or emotion inference.
use super::*;
use sha2::Digest as _;

const SCHEMA:&str="e04.cue-energy/1";
const PEAK_SQUARE:u64=32768*32768;

pub(super) fn count(row:&Value)->Result<usize>{
    if let Some(p)=row.get("pulse"){
        Ok(p["power"].as_array().filter(|a|!a.is_empty()).ok_or("E_SHAPE: E04 cue window")?.len())
    }else{Ok(0)}
}

pub(super) fn integer(row:&Value,key:&str,min:u64,max:u64)->Result<u64>{
    row[key].as_u64().filter(|x|*x>=min&&*x<=max).ok_or_else(||"E_RANGE: E04 cue clock".into())
}

// For a displayed frame f consume exactly [ceil(f R/F),ceil((f+1)R/F)).
// Samples outside this cue are silent. Global origin never restarts at cuts.
pub(super) fn level(first:u64,rate:u64,fps:u64,power:u64,reference:u64)->Result<f64>{
    let begin=(first*rate).div_ceil(fps);
    let end=((first+1)*rate).div_ceil(fps);
    let full=(end-begin)*2*PEAK_SQUARE;
    if power>full{return Err("E_RANGE: E04 cue energy exceeds signed stereo frame".into())}
    if power==0{return Ok(0.)}
    Ok((libm::sqrt(power as f64/full as f64)*1000./reference as f64).min(1.))
}

pub(super) struct Pulse{
    offset:usize,levels:Vec<f64>,hinge:bool,amount:f64,record:Value,
}
impl Pulse{
    pub(super) fn read(q:&Value,row:&Value,duration:usize,b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(p)=row.get("pulse")else{return Ok(None)};
        if p["schema"]!=SCHEMA||p.as_object().is_none_or(|o|o.len()!=11){
            return Err("E_TYPE: E04 cue response".into())
        }
        let cue=operative::field(p,"cue")?;
        joints::identifier(cue)?;
        let source=operative::field(p,"source")?;
        if source.len()!=64||!source.bytes().all(|c|c.is_ascii_hexdigit()&&!c.is_ascii_uppercase()){
            return Err("E_BINDING: E04 cue digest".into())
        }
        let offset=integer(p,"offset",0,i32::MAX as u64)?;
        let origin=integer(p,"first",0,i32::MAX as u64)?;
        let fps=integer(p,"fps",1,65535)?;
        let rate=integer(p,"rate",8000,65535)?;
        let reference=integer(p,"reference",1,1000)?;
        let power=p["power"].as_array().ok_or("E_SHAPE: E04 cue power")?;
        if origin+duration as u64>i32::MAX as u64||q["offset"].as_u64()!=Some(offset)||
            power.len()!=positive(&q["count"])?||offset+power.len()as u64>duration as u64{
            return Err("E_CLOCK: E04 cue window was retimed".into())
        }
        let amount=p["amount"].as_i64().ok_or("E_TYPE: E04 cue amplitude")?;
        let hinge=match operative::field(p,"channel")?{
            "hinge" if row.get("joint").is_some()&&amount!=0&&(-180..=180).contains(&amount)=>true,
            "opacity" if (1..=100).contains(&amount)=>false,
            _=>return Err("E_RANGE: E04 cue needs a hinged turn or opacity response".into())
        };
        let mut levels=Vec::new();levels.try_reserve_exact(power.len())?;
        let mut active=0usize;
        let mut peak=0_f64;
        let mut digest=Sha256::new();
        for (i,value) in power.iter().enumerate(){
            b.check()?;b.charge(224,0)?;
            let sum=value.as_u64().ok_or("E_TYPE: E04 signed sample energy")?;
            let gain=level(origin+offset+i as u64,rate,fps,sum,reference)?;
            levels.push(gain);
            peak=peak.max(gain);
            active+=usize::from(sum>0);
            digest.update(sum.to_be_bytes());
        }
        let record=json!({"schema":SCHEMA,"cue":cue,"source":source,"offset":offset,"frames":power.len(),
            "activeFrames":active,"peak":peak,"powerSha256":format!("{:x}",digest.finalize())});
        Ok(Some(Self{offset:usize::try_from(offset)?,levels,hinge,amount:amount as f64,record}))
    }
    pub(super) fn apply(&self,frame:usize,values:&mut [f64;6])->Result<()>{
        let level=*frame.checked_sub(self.offset).and_then(|n|self.levels.get(n)).ok_or("E_CLOCK: E04 missing energy")?;
        if self.hinge{values[4]+=self.amount*level}
        else{values[5]*=1.-(1.-level)*self.amount/100.}
        Ok(())
    }
    pub(super) fn evidence(self)->Value{self.record}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn every_cue_uses_the_global_mix_clock(){
        // 8000 Hz at 3fps: 2667, 2667, then 2666 sample pairs.
        assert!(level(2,8000,3,2667*2*PEAK_SQUARE,1000).is_err());
        assert_eq!(level(1,8000,3,2667*2*PEAK_SQUARE,1000).unwrap(),1.);
        assert_eq!(level(2,8000,3,2666*2*PEAK_SQUARE/4,1000).unwrap(),0.5);
        assert_eq!(level(2,8000,3,0,1).unwrap(),0.);
    }
    #[test]
    fn pulse_changes_local_roll_or_opacity_only_within_the_observed_window(){
        let mut drive=Pulse{offset:11,levels:vec![0.,0.5,1.],hinge:true,amount:-30.,record:Value::Null};
        let mut v=[1.,2.,-0.2,0.5,10.,0.8];
        assert!(drive.apply(10,&mut v).is_err());
        drive.apply(12,&mut v).unwrap();
        assert_eq!(v,[1.,2.,-0.2,0.5,-5.,0.8]);
        drive.hinge=false;drive.amount=100.;
        drive.apply(12,&mut v).unwrap();
        assert_eq!(v[5],0.4);
        assert!(drive.apply(14,&mut v).is_err());
    }
}
