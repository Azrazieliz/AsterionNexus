//! Calibrated harmonic phrase resemblance on actual fixed-width spectra.
//! Neither a matching pitch-class contour nor a clear result proves authorship.
use super::{amount,fft,Complex,Value,json,Result,AtomicBool,Budget};
use super::music_fingerprint::{FingerprintTrace,Geometry,Replay};

struct Scratch { fft:Vec<Complex>, clock:usize, work:Budget, cancel:AtomicBool }
impl Scratch{
    fn new(window:usize,rate:usize)->Self{
        Self{fft:vec![Complex::default();window],clock:rate,work:Budget::new(0,u64::MAX),cancel:AtomicBool::new(false)}
    }

    fn feature(&mut self,source:&mut impl FingerprintTrace,channel:usize,start:usize,
        floor:f64)->Result<Option<[f64;12]>>{
        let n=self.fft.len();
        let work=(n as u64).checked_mul(34+8*u64::from(n.trailing_zeros())).ok_or("E_LIMIT: harmonic observation work")?;
        source.charge(work)?;
        for i in 0..n{
            let window=0.5-0.5*libm::cos(std::f64::consts::TAU*i as f64/n as f64);
            self.fft[i]=Complex{real:source.sample(channel,start+i)?*window,imaginary:0.};
        }
        self.work.work=0;
        fft(&mut self.fft,false,&mut self.work,&self.cancel)?;
        let magnitude=|z:Complex|z.real*z.real+z.imaginary*z.imaginary;
        let mut class=[0.;12];
        for k in 2..n/2{
            let a=magnitude(self.fft[k-1]);let peak=magnitude(self.fft[k]);let b=magnitude(self.fft[k+1]);
            if peak<=a||peak<b||!peak.is_finite(){continue;}
            let parabolic=(0.5*(a-b)/(a-2.*peak+b)).clamp(-0.5,0.5);
            let hz=(k as f64+parabolic)*self.clock as f64/n as f64;
            if !(55. ..=4500.).contains(&hz){continue;}
            let semitones=69.+12.*libm::log2(hz/440.);
            let pitch=semitones.round();
            class[(pitch as i32).rem_euclid(12)as usize]+=peak.sqrt()*(1.-2.*(pitch-semitones).abs()).max(0.);
        }
        let mass=class.iter().sum::<f64>();
        if !mass.is_finite(){return Err("E_NUMERIC: finite harmonic mass".into());}
        if mass/n as f64 <= floor{return Ok(None);}
        for value in &mut class{*value/=mass;}
        Ok(Some(class))
    }
}

fn extent(geometry:Geometry)->Result<u64>{
    if geometry.window<128||!geometry.window.is_power_of_two() {
        return Err("E_TYPE: harmonic comparison requires an admitted radix-two spectral window".into());
    }
    amount(geometry.window,std::mem::size_of::<Complex>())
}

pub(super) fn observe(source:&mut impl FingerprintTrace,channels:usize,frames:usize,
    geometry:Geometry,floor:f64)->Result<Value>{
    let bytes=extent(geometry)?;
    source.reserve(bytes)?;
    let result=(||->Result<Value>{
        let kept=channels.checked_mul(frames).ok_or("E_LIMIT: retained harmonic reference extent")?;
        source.reserve(amount(kept,640)?)?;
        let mut scratch=Scratch::new(geometry.window,geometry.rate);
        let mut result=Vec::with_capacity(channels);
        for channel in 0..channels{
            let mut rows=Vec::with_capacity(frames);
            for frame in 0..frames { rows.push(scratch.feature(source,channel,frame*geometry.hop,floor)?); }
            result.push(rows);
        }
        Ok(json!({"schema":"asterion.native-harmonic-fingerprint/1","channels":result}))
    })();
    source.release(bytes);
    result
}

#[derive(Clone,Copy,Default)]
struct Run { count:usize, transitions:usize }

pub(super) fn matches(source:&mut impl FingerprintTrace,candidate_channel:usize,candidate_samples:usize,
    reference:&[Value], geometry:Geometry,floor:f64, policy:&Value, replay:Replay)->Result<Vec<Value>>{
    let number=super::number;let size=super::size;
    let minimum=size(&policy["minimumWindows"])?;
    let transitions=size(&policy["minimumTransitions"])?;
    let threshold=number(&policy["minimumSimilarity"])?;
    let shifts=policy["pitchClassShifts"].as_array().filter(|v|!v.is_empty()&&v.len()<=12)
        .ok_or("E_TYPE: calibrated pitch-class shift hypotheses")?;
    let mut enrolled=[false;12];
    for shift in shifts{
        let k=size(shift)?;
        if k>=12||enrolled[k]{return Err("E_TYPE: unique calibrated pitch-class shifts within one octave".into());}
        enrolled[k]=true;
    }
    if minimum<5||transitions<2||transitions>=minimum||minimum>reference.len()||!(0.8..=1.).contains(&threshold){
        return Err("E_TYPE: calibrated minimum changing harmonic comparison span".into());
    }
    if candidate_samples<geometry.window{return Ok(Vec::new());}
    let bytes=extent(geometry)?.checked_add(amount(reference.len(),std::mem::size_of::<Run>()*12+128)?)
        .ok_or("E_LIMIT: harmonic comparison memory")?;
    source.reserve(bytes)?;
    let result=(||->Result<Vec<Value>>{
        let mut scratch=Scratch::new(geometry.window,geometry.rate);
        let mut original=Vec::<Option<([f64;12],usize)>>::with_capacity(reference.len());
        for frame in reference{
            source.charge(32)?;
            if frame.is_null(){original.push(None);continue;}
            let cells=frame.as_array().filter(|a|a.len()==12).ok_or("E_TYPE: retained actual harmonic feature")?;
            let mut vector=[0.;12];
            for (dst,cell) in vector.iter_mut().zip(cells){
                *dst=number(cell)?;
                if *dst<0. {return Err("E_RANGE: nonnegative actual harmonic feature".into());}
            }
            if (vector.iter().sum::<f64>()-1.).abs()>1e-8{return Err("E_INTEGRITY: normalized harmonic feature".into());}
            original.push(Some((vector,peak(&vector))));
        }
        let frames=(replay.virtual_samples(candidate_samples-geometry.window+1)?-1)/geometry.hop+1;
        let mut rolling=vec![[Run::default();12];original.len()];
        let mut reports=[None;12];
        let mut prior=None;
        for i in 0..frames {
            let (start,_)=replay.coordinate(i*geometry.hop)?;
            let next=scratch.feature(source,candidate_channel,start,floor)?;
            source.charge(original.len()as u64*24)?;
            let Some(chroma)=next else{rolling.fill([Run::default();12]);prior=None;continue;};
            let dominant=peak(&chroma);
            for j in (0..original.len()).rev(){
                let Some((track,note))=original[j]else{rolling[j]=[Run::default();12];continue;};
                for shift in 0..12 {
                    if !enrolled[shift]{continue;}
                    source.charge(70)?;
                    let previous=if j==0{Run::default()}else{rolling[j-1][shift]};
                    let correlation=track.iter().enumerate().map(|(k,level)|(level*chroma[(k+shift)%12]).sqrt()).sum::<f64>();
                    let run=if correlation<threshold{Run::default()}else{
                        let movement=previous.count>0&&prior.is_some_and(|p|p!=dominant)&&
                            original[j-1].is_some_and(|(_,earlier)|earlier!=note);
                        Run{count:previous.count+1,transitions:previous.transitions+usize::from(movement)}
                    };
                    rolling[j][shift]=run;
                    if run.count>=minimum&&run.transitions>=transitions&&reports[shift].is_none_or(|(count,_,_,_)|run.count>count){
                        reports[shift]=Some((run.count,i+1-run.count,j+1-run.count,run.transitions));
                    }
                }
            }
            prior=Some(dominant);
        }
        let mut output=Vec::new();
        for (shift,report) in reports.into_iter().enumerate(){
            if let Some((windows,candidate,original,changes))=report{
                source.reserve(1024)?;
                let (candidate_start,_)=replay.coordinate(candidate*geometry.hop)?;
                let (candidate_last,_)=replay.coordinate((candidate+windows-1)*geometry.hop)?;
                output.push(json!({"pitchClassShift":shift,"consecutiveWindows":windows,"changingNotes":changes,
                    "firstSourceSample":original*geometry.hop,"firstCandidateSample":candidate_start,
                    "candidateReadSpanSamples":candidate_last-candidate_start+geometry.window,
                    "minimumSimilarity":threshold,"scope":"pitch-class-contour-resemblance-not-timbre-or-arrangement-proof"}));
            }
        }
        Ok(output)
    })();
    source.release(bytes);
    result
}

fn peak(chroma:&[f64;12])->usize{
    (0..12).max_by(|a,b|chroma[*a].total_cmp(&chroma[*b]).then_with(||b.cmp(a))).unwrap_or(0)
}
