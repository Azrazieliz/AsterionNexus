//! Realize acquired phone-relative resonance trajectories on the generator's
//! own waveform. Positive real spectral gains preserve complex phase; no
//! excitation, copied audio, pitch shifting, time stretching or speaker
//! reconstruction. The independently measured candidate must improve the
//! same spectral law before it replaces the decoded waveform.
use crate::Result;
use serde_json::{json,Value};
#[path="voice_spectral_envelope.rs"]mod measurement;
pub(crate) const POLICY:&str="asterion.voice-acquired-spectral-realization/1";
pub(crate) const RESIDUAL_POLICY:&str="asterion.voice-own-wave-spectral-residual/1";
// Selected only on the disjoint construction/calibration speaker populations
// before sealed evaluation; this is a generic relaxed numerical update, not
// a fitted voice, reference waveform, or phonetic identity parameter bank.
const RESIDUAL_DAMPING:f64=1.5;
const START:usize=96;
const END:usize=128;
const CENTERS:[f64;8]=[125.,353.553390593,670.82039325,1161.89500386,1936.4916731,3162.27766017,5656.85424949,11313.70849898];
#[derive(Clone,Copy,Default)]struct Complex{re:f64,im:f64}
impl Complex{fn multiply(self,z:Self)->Self{Self{re:self.re*z.re-self.im*z.im,im:self.re*z.im+self.im*z.re}}fn power(self)->f64{self.re*self.re+self.im*self.im}}
struct Transform{size:usize,swaps:Vec<(usize,usize)>,roots:Vec<Complex>,window:Vec<f64>}
impl Transform{
    fn new(size:usize,charge:&dyn Fn(u64)->Result<()>)->Result<Self>{
        if size<4||!size.is_power_of_two(){return Err("E_SHAPE: Voice resonance transform".into())}
        let mut swaps=Vec::new();let mut reversed=0usize;
        for i in 1..size{charge(4)?;let mut bit=size>>1;while reversed&bit!=0{reversed^=bit;bit>>=1;}reversed^=bit;if i<reversed{swaps.push((i,reversed));}}
        let mut roots=Vec::with_capacity(size/2);let mut window=Vec::with_capacity(size);
        for i in 0..size{charge(24)?;let angle=std::f64::consts::TAU*i as f64/size as f64;if i<size/2{roots.push(Complex{re:libm::cos(angle),im:-libm::sin(angle)});}
            window.push(0.5-0.5*libm::cos(angle));}
        Ok(Self{size,swaps,roots,window})
    }
    fn fft(&self,x:&mut[Complex],inverse:bool,charge:&dyn Fn(u64)->Result<()>)->Result<()>{
        for &(a,z) in &self.swaps{x.swap(a,z);}charge(self.swaps.len()as u64*4)?;
        let mut length=2;loop{
            let half=length/2;let stride=self.size/length;
            for at in(0..self.size).step_by(length){charge(half as u64*18)?;for k in 0..half{
                let mut w=self.roots[k*stride];if inverse{w.im=-w.im;}
                let a=x[at+k];let z=x[at+k+half].multiply(w);
                x[at+k]=Complex{re:a.re+z.re,im:a.im+z.im};x[at+k+half]=Complex{re:a.re-z.re,im:a.im-z.im};
            }}
            if length==self.size{break}length*=2;
        }
        if inverse{let n=self.size as f64;for z in x{z.re/=n;z.im/=n;}charge(self.size as u64*4)?;}
        Ok(())
    }
}
#[derive(Clone)]struct Anchor{at:f64,gain:[f64;8]}
struct Segment{first:usize,end:usize,channel:usize,target:[Option<f64>;32],baseline:[Option<f64>;32]}
fn dimensions(request:&Value)->Result<(usize,usize,usize)>{
    let shape=&request["tensor"]["shape"];
    let channels=usize::try_from(shape[1].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Voice spectral channels")?)?;
    let frames=usize::try_from(shape[2].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: Voice spectral frames")?)?;
    if *shape!=json!([1,channels,frames]){return Err("E_SHAPE: Voice spectral tensor".into())}
    let rate=usize::try_from(request["sampleRate"].as_u64().filter(|n|*n>0&&*n<=u32::MAX as u64).ok_or("E_CLOCK: Voice spectral rate")?)?;
    Ok((channels,frames,rate))
}
fn transform_size(rate:usize)->Result<usize>{(rate/50).max(8).checked_next_power_of_two().ok_or_else(||"E_LIMIT: Voice spectral window".into())}
pub(crate) fn requirements(request:&Value)->Result<(u64,u64)>{
    if request["policy"]!=POLICY||(!request["residualPolicy"].is_null()&&request["residualPolicy"]!=RESIDUAL_POLICY){return Err("E_SCOPE: exact acquired Voice spectral realization".into())}
    let (channels,frames,rate)=dimensions(request)?;let n=transform_size(rate)?;let samples=channels.checked_mul(frames).ok_or("E_LIMIT: Voice spectral samples")? as u64;
    if request["tensor"]["values"].as_array().is_none_or(|v|v.len() as u64!=samples)||request["timeline"]["end"]!=frames{
        return Err("E_SHAPE: exact decoded Voice spectral support".into())
    }
    let segments=request["timeline"]["segments"].as_array().ok_or("E_CLOCK: Voice spectral segments")?.len() as u64;
    // PCM and output, source measurement buffers, complex transform plan,
    // overlap normalization and small per-quarter target law. Actual limits,
    // not an artificial duration cap.
    let memory=samples.saturating_mul(72).saturating_add(frames as u64*24)
        .saturating_add((n as u64).saturating_mul(64+channels as u64*32))
        .saturating_add(segments.saturating_mul(2048)).saturating_add(65536);
    let work=samples.saturating_mul(300+144*n.ilog2()as u64).saturating_add(segments*4096);
    Ok((memory,work))
}
pub(crate) fn residual_memory(request:&Value)->Result<u64>{let(channels,frames,_)=dimensions(request)?;
    let segments=request["timeline"]["segments"].as_array().ok_or("E_CLOCK: Voice spectral segments")?.len()as u64;
    (channels as u64).checked_mul(frames as u64).and_then(|n|n.checked_mul(8)).and_then(|n|n.checked_add(segments.checked_mul(4096)?)).and_then(|n|n.checked_add(65536)).ok_or_else(||"E_LIMIT: retained original and residual spectral candidate memory".into())
}
fn residual_receipt(proof:&mut Value,request:&Value,reason:&str,incumbent:Option<f64>){
    if request["residualPolicy"]==RESIDUAL_POLICY{
        proof["residualPolicy"]=json!(RESIDUAL_POLICY);proof["residualApplied"]=json!(incumbent.is_some());proof["residualReason"]=json!(reason);
        if let Some(value)=incumbent{proof["residualIncumbentError"]=json!(value);}
    }
}
pub(crate) fn fallback(request:&Value,why:&str)->Value{
    let mut proof=json!({"policy":POLICY,"applied":false,"reason":why,"sourceOwnDecodedWave":true,"stage":"own-decoded-before-knowledge","claimsIdentity":false,"claimsIntelligibility":false,"preservesExactClock":true});
    residual_receipt(&mut proof,request,"incumbent-not-admitted",None);json!({"audio":request["tensor"],"proof":proof})
}
fn projected(source:&[f64],rate:usize,memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<[Option<f64>;32]>{
    let peak=source.iter().map(|x|x.abs()).fold(1.,f64::max);
    if peak>1.{let scaled=source.iter().map(|x|x/peak).collect::<Vec<_>>();measurement::project(&scaled,rate as u32,memory,charge)}
    else{measurement::project(source,rate as u32,memory,charge)}
}
fn power(x:&[f64])->f64{x.iter().map(|x|x*x).sum::<f64>()}
fn rms(x:&[f64])->f64{libm::sqrt(power(x)/x.len().max(1)as f64)}
fn error(a:&[Option<f64>;32],target:&[Option<f64>;32])->(f64,usize){
    let mut e=0.;let mut n=0;for(x,z)in a.iter().zip(target){if let Some((x,z))=x.zip(*z){e+=(x-z).abs();n+=1;}}(e,n)
}
fn anchor_gain(actual:&[Option<f64>],desired:&[Option<f64>])->[f64;8]{
    let(mut a,mut z)=([0.;8],[0.;8]);let mut support=0;
    for i in 0..8{if let(Some(x),Some(y))=(actual[i],desired[i]){a[i]=x;z[i]=y;support+=1;}}
    let a_norm=libm::sqrt(power(&a));let z_norm=libm::sqrt(power(&z));
    if support<2||a_norm<=1e-10||z_norm<=1e-10{return [0.;8]}
    // Gain in log amplitude. Never create missing spectral support; bounded
    // trust-region refinement of the decoded signal, not a voice identity.
    std::array::from_fn(|i|if actual[i].is_some()&&desired[i].is_some()&&a[i]>1e-4{
        (libm::log((z[i]/z_norm).max(1e-4)/(a[i]/a_norm))).clamp(-std::f64::consts::LN_2,std::f64::consts::LN_2)
    }else{0.})
}
fn bin_gain(hz:f64,log:&[f64;8])->f64{
    if hz<=0.{return 1.}
    if hz<=CENTERS[0]{return libm::exp(log[0])}
    let i=CENTERS.partition_point(|v|*v<hz);
    if i>=8{return libm::exp(log[7])}
    let t=(libm::log(hz/CENTERS[i-1])/libm::log(CENTERS[i]/CENTERS[i-1])).clamp(0.,1.);
    libm::exp(log[i-1]*(1.-t)+log[i]*t)
}
fn at_gain(anchors:&[Anchor],at:f64)->[f64;8]{
    let index=anchors.partition_point(|a|a.at<at);
    if index==0{return anchors[0].gain}
    if index==anchors.len(){return anchors[index-1].gain}
    let (a,z)=(&anchors[index-1],&anchors[index]);
    let t=((at-a.at)/(z.at-a.at).max(1e-12)).clamp(0.,1.);let t=t*t*(3.-2.*t);
    std::array::from_fn(|i|a.gain[i]*(1.-t)+z.gain[i]*t)
}
fn render(raw:&[f64],channels:usize,frames:usize,rate:usize,anchors:&[Anchor],charge:&dyn Fn(u64)->Result<()>)->Result<Vec<f64>>{
    let count=channels.checked_mul(frames).ok_or("E_LIMIT: actual spectral render samples")?;
    let n=transform_size(rate)?;let hop=n/2;let plan=Transform::new(n,charge)?;
    let mut output=vec![0.;count];let mut norm=vec![0.;frames];let mut spectra=vec![vec![Complex::default();n];channels];
    // Windows centered even at first and last real samples; no added
    // playback frames. Normalized overlap-add makes identity gains exact.
    let mut center=0usize;
    loop{
        let log=at_gain(anchors,center.min(frames-1)as f64);
        let origin=center as i128-hop as i128;
        let mut before=0.;
        for(ch,spectrum)in spectra.iter_mut().enumerate(){
            for i in 0..n{let t=origin+i as i128;spectrum[i]=Complex{re:if t>=0&&t<frames as i128{raw[ch*frames+t as usize]*plan.window[i]}else{0.},im:0.};}
            charge(n as u64*8)?;plan.fft(spectrum,false,charge)?;
            before+=spectrum.iter().map(|x|x.power()).sum::<f64>();
        }
        let mut after=0.;let gains=(0..n).map(|i|bin_gain(i.min(n-i)as f64*rate as f64/n as f64,&log)).collect::<Vec<_>>();
        charge(n as u64*24)?;
        for spectrum in &mut spectra{for(i,x)in spectrum.iter_mut().enumerate(){let gain=gains[i];x.re*=gain;x.im*=gain;after+=x.power();}charge(n as u64*8)?;}
        let normalization=if before>1e-20&&after>1e-20{libm::sqrt(before/after)}else{1.};
        for(ch,spectrum)in spectra.iter_mut().enumerate(){
            plan.fft(spectrum,true,charge)?;
            for(i,x)in spectrum.iter().enumerate(){let t=origin+i as i128;if t<0||t>=frames as i128{continue}let at=t as usize;
                let w=plan.window[i];output[ch*frames+at]+=x.re*w*normalization;if ch==0{norm[at]+=w*w;}
            }charge(n as u64*8)?;
        }
        if center>=frames-1{break}center=center.saturating_add(hop);
    }
    for ch in 0..channels{for i in 0..frames{
        if norm[i]<=1e-15{return Err("E_INTEGRITY: incomplete spectral overlap support".into())}
        output[ch*frames+i]/=norm[i];if !output[ch*frames+i].is_finite(){return Err("E_NUMERIC: Voice spectral realization".into())}
    }}charge(count as u64*4)?;
    Ok(output)
}
#[cfg(test)]pub(crate) fn realize(request:&Value,memory:u64,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{realize_with_residual(request,memory,false,charge)}
pub(crate) fn realize_with_residual(request:&Value,memory:u64,refine:bool,charge:&dyn Fn(u64)->Result<()>)->Result<Value>{
    if request["policy"]!=POLICY||(!request["residualPolicy"].is_null()&&request["residualPolicy"]!=RESIDUAL_POLICY){return Err("E_SCOPE: exact acquired Voice spectral realization".into())}
    let(channels,frames,rate)=dimensions(request)?;let count=channels.checked_mul(frames).ok_or("E_LIMIT: Voice spectral samples")?;
    let values=request["tensor"]["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: decoded own Voice samples")?;
    let raw=values.iter().map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: decoded Voice sample")).collect::<std::result::Result<Vec<_>,_>>()?;
    charge(count as u64*8)?;
    let perf=&request["performance"]["acoustic"];let rows=usize::try_from(perf["shape"][1].as_u64().ok_or("E_MODEL: acquired Voice spectral rows")?)?;
    let width=usize::try_from(perf["shape"][2].as_u64().ok_or("E_MODEL: acquired Voice spectral width")?)?;
    if width<END||perf["shape"]!=json!([1,rows,width]){return Err("E_MODEL: acquired Voice spectral bank".into())}
    let targets=perf["values"].as_array().filter(|v|rows.checked_mul(width)==Some(v.len())).ok_or("E_SHAPE: actual acquired spectral target")?;
    let segments=request["timeline"]["segments"].as_array().filter(|v|!v.is_empty()&&v.len()<=rows).ok_or("E_CLOCK: actual Voice spectral timeline")?;
    let mut anchors=Vec::<Anchor>::new();let mut observed=Vec::<Segment>::new();let mut cursor=0usize;let mut supported=0usize;
    for(i,row)in segments.iter().enumerate(){
        let a=usize::try_from(row["start"].as_u64().ok_or("E_CLOCK: Voice spectral start")?)?;
        let z=usize::try_from(row["end"].as_u64().ok_or("E_CLOCK: Voice spectral end")?)?;
        if a!=cursor||z<=a||z>frames{return Err("E_CLOCK: exact Voice spectral interval".into())}cursor=z;
        let channel=(0..channels).max_by(|x,y|power(&raw[x*frames+a..x*frames+z]).total_cmp(&power(&raw[y*frames+a..y*frames+z]))).unwrap();
        charge((z-a)as u64*channels as u64*4)?;
        let baseline=projected(&raw[channel*frames+a..channel*frames+z],rate,memory,charge)?;
        let mut target=[None;32];
        for j in 0..32{if baseline[j].is_some(){target[j]=targets[i*width+START+j].as_f64().filter(|x|x.is_finite()&&(0.0..=1.).contains(x));}}
        supported+=target.iter().flatten().count();
        for q in 0..4{
            let left=a+(z-a)*q/4;let right=a+(z-a)*(q+1)/4;
            if right<=left{continue}
            let gain=anchor_gain(&baseline[q*8..q*8+8],&target[q*8..q*8+8]);
            anchors.push(Anchor{at:(left as f64+right as f64-1.)*0.5,gain});
        }
        observed.push(Segment{first:a,end:z,channel,target,baseline});
    }
    if cursor!=frames||request["timeline"]["end"]!=frames{return Err("E_CLOCK: complete Voice spectral clock".into())}
    if supported==0||anchors.is_empty()||anchors.iter().all(|a|a.gain.iter().all(|g|g.abs()<1e-6)){
        return Ok(fallback(request,"no-supported-acquired-tract-change"))
    }
    let mut output=render(&raw,channels,frames,rate,&anchors,charge)?;
    // Independent readback of actual candidate time-domain signal using
    // exactly the acquired observation law; no spectral-bin proxy acceptance.
    let(mut baseline_error,mut candidate_error,mut slots)=(0.,0.,0usize);let mut worst_regression=0f64;let mut worst_level=0f64;
    let collect_residual=refine&&request["residualPolicy"]==RESIDUAL_POLICY;let mut measured=Vec::new();
    for s in &observed{
        let source=&raw[s.channel*frames+s.first..s.channel*frames+s.end];
        let made=&output[s.channel*frames+s.first..s.channel*frames+s.end];
        let candidate=projected(made,rate,memory,charge)?;
        let(a,n)=error(&s.baseline,&s.target);let(z,m)=error(&candidate,&s.target);
        if collect_residual{measured.push(candidate);}
        if n!=m{return Ok(fallback(request,"candidate-observation-support-changed"))}
        if n>0{baseline_error+=a;candidate_error+=z;slots+=n;worst_regression=worst_regression.max((z-a)/n as f64);}
        let before=rms(source);let after=rms(made);
        if before>1e-5{worst_level=worst_level.max((after-before).abs()/before);}else if after>1e-4{return Ok(fallback(request,"quiet-articulation-level-changed"));}
    }
    let peak=output.iter().map(|x|x.abs()).fold(0.,f64::max);let old_peak=raw.iter().map(|x|x.abs()).fold(0.,f64::max);
    if slots==0||candidate_error+1e-8>=baseline_error||worst_regression>0.015||worst_level>0.15||peak>old_peak.max(1.){
        return Ok(fallback(request,"measured-tract-fit-not-improved-with-clock-and-level-preserved"))
    }
    let mut residual_before=None;let mut residual_reason="insufficient-actual-residual-resources";
    if collect_residual{
        // Fit a second bounded gain on the ACTUAL first rendered residual;
        // rerender the original decoded waveform, never stack generations.
        // All observed regions, including rare or quiet ones, must retain
        // their exact support and incumbent spectral error. No phase/clock
        // change, no fabricated excitation or identity model is introduced.
        let attempted=(||->Result<Option<(Vec<f64>,f64,f64,f64)>>{
            let mut next_anchors=anchors.clone();let mut at=0usize;
            for (s,made) in observed.iter().zip(&measured){for q in 0..4{
                let left=s.first+(s.end-s.first)*q/4;let right=s.first+(s.end-s.first)*(q+1)/4;if right<=left{continue}
                charge(128)?;let delta=anchor_gain(&made[q*8..q*8+8],&s.target[q*8..q*8+8]);
                let anchor=next_anchors.get_mut(at).ok_or("E_INTEGRITY: exact residual spectral quarter")?;
                for i in 0..8{anchor.gain[i]=(anchor.gain[i]+RESIDUAL_DAMPING*delta[i]).clamp(-std::f64::consts::LN_2,std::f64::consts::LN_2);}at+=1;
            }}
            if at!=next_anchors.len(){return Err("E_INTEGRITY: exact residual spectral anchor roster".into())}
            if next_anchors.iter().zip(&anchors).all(|(a,z)|a.gain.iter().zip(z.gain).all(|(x,y)|(x-y).abs()<1e-6)){return Ok(None)}
            let refined=render(&raw,channels,frames,rate,&next_anchors,charge)?;
            if refined.iter().map(|x|x.abs()).fold(0.,f64::max)>old_peak.max(1.){return Ok(None)}
            let(mut total,mut regression,mut level)=(0f64,0f64,0f64);let mut count=0usize;
            for (s,incumbent) in observed.iter().zip(&measured){let original=&raw[s.channel*frames+s.first..s.channel*frames+s.end];let made=&refined[s.channel*frames+s.first..s.channel*frames+s.end];
                let new=projected(made,rate,memory,charge)?;let(base,n)=error(&s.baseline,&s.target);let(old,o)=error(incumbent,&s.target);let(z,m)=error(&new,&s.target);
                if n!=m||o!=m||z>old+1e-10{return Ok(None)}
                if n>0{total+=z;count+=n;regression=regression.max((z-base)/n as f64);}
                let before=rms(original);let after=rms(made);if before>1e-5{level=level.max((after-before).abs()/before);}else if after>1e-4{return Ok(None)}
            }
            if count!=slots||total+1e-8>=candidate_error||regression>0.015||level>0.15{return Ok(None)}
            Ok(Some((refined,total,regression,level)))
        })();
        match attempted{
            Ok(Some((refined,total,regression,level)))=>{residual_before=Some(candidate_error/slots as f64);output=refined;candidate_error=total;worst_regression=regression;worst_level=level;residual_reason="measured-residual-improved-with-all-regions-retained";},
            Ok(None)=>residual_reason="incumbent-regional-fit-retained",
            Err(e) if e.to_string().contains("E_RESOURCE_EXHAUSTED")=>{}, // preserve admitted first pass under actual budget loss
            Err(e) if ["E_NUMERIC","E_EVIDENCE","E_RANGE","E_CAPACITY"].iter().any(|code|e.to_string().contains(code))=>{residual_reason="candidate-numerical-observation-unavailable-incumbent-retained";},
            Err(e)=>return Err(e),
        }
    }
    let mut audio=request["tensor"].clone();audio["values"]=json!(output);
    let mut proof=json!({"policy":POLICY,"applied":true,"frames":frames,"channels":channels,"observedSlots":slots,
        "baselineError":baseline_error/slots as f64,"candidateError":candidate_error/slots as f64,"worstPhoneSpectralRegression":worst_regression,
        "worstRelativePhoneLevelChange":worst_level,"sourceOwnDecodedWave":true,"stage":"own-decoded-before-knowledge","claimsIdentity":false,"claimsIntelligibility":false,"preservesExactClock":true});
    residual_receipt(&mut proof,request,residual_reason,residual_before);Ok(json!({"audio":audio,"proof":proof}))
}
pub(crate) fn verify(proof:&Value,frames:usize,channels:usize)->Result<()>{
    if proof["policy"]!=POLICY||proof["sourceOwnDecodedWave"]!=true||proof["stage"]!="own-decoded-before-knowledge"||
        proof["claimsIdentity"]!=false||proof["claimsIntelligibility"]!=false||proof["preservesExactClock"]!=true{
        return Err("E_INTEGRITY: actual Voice learned spectral realization".into())
    }
    if proof["applied"]==true{
        let before=proof["baselineError"].as_f64().filter(|x|x.is_finite()&&*x>0.).ok_or("E_EVIDENCE: original Voice spectral error")?;
        let after=proof["candidateError"].as_f64().filter(|x|x.is_finite()&&*x>=0.&&*x<before).ok_or("E_EVIDENCE: improved Voice spectral realization")?;
        let _=after;
        if proof["frames"]!=frames||proof["channels"]!=channels||proof["observedSlots"].as_u64().is_none_or(|x|x==0)||
            proof["worstPhoneSpectralRegression"].as_f64().is_none_or(|x|!x.is_finite()||!(0.0..=0.015).contains(&x))||
            proof["worstRelativePhoneLevelChange"].as_f64().is_none_or(|x|!x.is_finite()||!(0.0..=0.15).contains(&x)){
            return Err("E_INTEGRITY: acquired spectral correction changed actual clock or admitted comparison".into())
        }
    }else if proof["applied"]!=false||proof["reason"].as_str().is_none_or(|x|x.is_empty()){
        return Err("E_EVIDENCE: original Voice spectral correction admission".into())
    }
    if proof.get("residualPolicy").is_some(){
        if proof["residualPolicy"]!=RESIDUAL_POLICY||proof["residualApplied"].as_bool().is_none()||proof["residualReason"].as_str().is_none_or(|v|v.is_empty()){return Err("E_INTEGRITY: actual own-wave residual receipt".into())}
        if proof["residualApplied"]==true{
            let before=proof["residualIncumbentError"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_EVIDENCE: actual admitted incumbent residual error")?;
            if proof["applied"]!=true||proof["candidateError"].as_f64().is_none_or(|v|v>=before)||proof["baselineError"].as_f64().is_none_or(|v|v<=before){return Err("E_EVIDENCE: residual correction did not retain the admitted incumbent".into())}
        }else if proof.get("residualIncumbentError").is_some(){return Err("E_EVIDENCE: residual incumbent cannot be fabricated".into())}
    }Ok(())
}
fn c(value:Value)->Value{json!({"op":"const","value":value})}
fn v(name:&str)->Value{json!({"op":"var","name":name})}
pub(crate) fn bind(program:&mut Value,rate:u64)->Result<()>{
    let bindings=program["body"]["value"]["bindings"].as_array_mut().ok_or("E_MODEL: Voice spectral realization bindings")?;
    let at=bindings.iter().position(|r|r["name"]=="audio").ok_or("E_MODEL: actual decoded Voice audio")?;
    let dry=bindings[at]["value"].take();bindings[at]["value"]=json!({"op":"get","value":v("spectralRealization"),"path":"/audio"});
    let marker=json!({"op":"get","value":{"op":"input","path":""},"path":"/voiceSpectralRealizationPolicy","default":c(Value::Null)});
    let correct=json!({"op":"voice.realize-learned-spectrum","request":{"op":"record","fields":{
        "policy":c(json!(POLICY)),"tensor":dry.clone(),"performance":v("performance"),"timeline":v("timeline"),"sampleRate":c(json!(rate)),
        "residualPolicy":{"op":"get","value":{"op":"input","path":""},"path":"/voiceSpectralResidualPolicy","default":c(Value::Null)}
    }}});
    let default=json!({"op":"record","fields":{"audio":dry,"proof":c(Value::Null)}});
    bindings.insert(at,json!({"name":"spectralRealization","value":{"op":"if","condition":{"op":"compare","operator":"eq","args":[marker,c(json!(POLICY))]},"then":correct,"else":default}}));
    let fields=program.pointer_mut("/body/value/body/body/fields/objects/items/1/fields/payload/fields").and_then(Value::as_object_mut).ok_or("E_MODEL: Voice acquired spectral proof")?;
    fields.insert("spectralRealization".into(),json!({"op":"get","value":v("spectralRealization"),"path":"/proof"}));Ok(())
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn residual_uses_same_own_signal_and_preserves_admitted_incumbent_if_unavailable()->Result<()>{
    let rate=48000;let frames=12000;let clean=(0..frames).map(|i|[350.,710.,1190.,2010.,3210.,5590.,9000.].iter().enumerate().map(|(k,f)|0.04*libm::sin(std::f64::consts::TAU*f*i as f64/rate as f64+k as f64)).sum::<f64>()).collect::<Vec<_>>();
    let anchors=(0..4).map(|q|Anchor{at:(frames*q/4+frames*(q+1)/4-1)as f64*0.5,gain:[-0.65,-0.45,-0.25,0.,0.2,0.4,0.6,0.65]}).collect::<Vec<_>>();
    let distorted=render(&clean,1,frames,rate,&anchors,&|_|Ok(()))?;let projected=measurement::project(&clean,rate as u32,1<<20,&|_|Ok(()))?;
    let mut acoustic=vec![Value::Null;128];for(i,x)in projected.iter().enumerate(){acoustic[START+i]=json!(x);}
    let mut request=json!({"policy":POLICY,"tensor":{"shape":[1,1,frames],"values":distorted},"sampleRate":rate,"timeline":{"end":frames,"segments":[{"phone":1,"start":0,"end":frames}]},"performance":{"acoustic":{"shape":[1,1,128],"values":acoustic}}});
    let old=realize(&request,1<<26,&|_|Ok(()))?;assert_eq!(old["proof"]["applied"],true);request["residualPolicy"]=json!(RESIDUAL_POLICY);
    let no=realize_with_residual(&request,1<<26,false,&|_|Ok(()))?;assert_eq!(no["audio"],old["audio"]);assert_eq!(no["proof"]["residualApplied"],false);verify(&no["proof"],frames,1)?;
    let corrected=realize_with_residual(&request,1<<26,true,&|_|Ok(()))?;verify(&corrected["proof"],frames,1)?;
    assert_eq!(corrected["proof"]["residualApplied"],true);assert!(corrected["proof"]["candidateError"].as_f64().unwrap()<old["proof"]["candidateError"].as_f64().unwrap());
    assert_eq!(corrected["audio"]["shape"],request["tensor"]["shape"]);assert_eq!(corrected["proof"]["claimsIdentity"],false);Ok(())
 }
 #[test]fn actual_phase_coherent_spectral_realization_changes_own_signal_and_retains_only_improvement()->Result<()>{
    // Generic nonmusical two-component numerical source, not any person's
    // voice, notes, melody or external recording.
    let rate=16000;let frames=6400;let original=(0..frames).map(|i|0.20*libm::sin(std::f64::consts::TAU*700.*i as f64/rate as f64)+0.17*libm::sin(std::f64::consts::TAU*3200.*i as f64/rate as f64)).collect::<Vec<_>>();
    let desired=(0..frames).map(|i|0.27*libm::sin(std::f64::consts::TAU*700.*i as f64/rate as f64)+0.065*libm::sin(std::f64::consts::TAU*3200.*i as f64/rate as f64)).collect::<Vec<_>>();
    let projection=measurement::project(&desired,rate,1<<20,&|_|Ok(()))?;
    let mut acoustic=vec![Value::Null;128];for(i,x)in projection.iter().enumerate(){acoustic[START+i]=json!(x);}
    let request=json!({"policy":POLICY,"tensor":{"shape":[1,1,frames],"values":original},"sampleRate":rate,
        "timeline":{"end":frames,"segments":[{"phone":1,"start":0,"end":frames}]},"performance":{"acoustic":{"shape":[1,1,128],"values":acoustic}}});
    let result=realize(&request,1<<24,&|_|Ok(()))?;
    assert_eq!(result["proof"]["applied"],true);assert_eq!(result["audio"]["shape"],request["tensor"]["shape"]);
    assert_ne!(result["audio"]["values"],request["tensor"]["values"]);
    assert!(result["proof"]["candidateError"].as_f64().unwrap()<result["proof"]["baselineError"].as_f64().unwrap());
    Ok(())
 }
 #[test]fn changing_acquired_tract_moves_actual_resonance_while_preserving_stereo_phase()->Result<()>{
    let rate=16000;let frames=12800;let signal=|i:usize,low:f64,high:f64|{
        low*libm::sin(std::f64::consts::TAU*700.*i as f64/rate as f64)+high*libm::sin(std::f64::consts::TAU*3200.*i as f64/rate as f64)
    };
    let own=(0..frames).map(|i|signal(i,0.19,0.19)).collect::<Vec<_>>();
    let desired=(0..frames).map(|i|{let t=i as f64/(frames-1)as f64;signal(i,0.26-0.18*t,0.08+0.18*t)}).collect::<Vec<_>>();
    let target=measurement::project(&desired,rate,1<<20,&|_|Ok(()))?;let mut ac=vec![Value::Null;128];
    for(j,x)in target.iter().enumerate(){ac[START+j]=json!(x);}
    let stereo=own.iter().copied().chain(own.iter().map(|x|-0.5*x)).collect::<Vec<_>>();
    let request=json!({"policy":POLICY,"tensor":{"shape":[1,2,frames],"values":stereo},"sampleRate":rate,
        "timeline":{"end":frames,"segments":[{"phone":1,"start":0,"end":frames}]},"performance":{"acoustic":{"shape":[1,1,128],"values":ac}}});
    let result=realize(&request,1<<24,&|_|Ok(()))?;
    assert_eq!(result["proof"]["applied"],true);verify(&result["proof"],frames,2)?;
    let raw=result["audio"]["values"].as_array().unwrap();let a=raw[..frames].iter().map(|x|x.as_f64().unwrap()).collect::<Vec<_>>();
    let envelope=measurement::project(&a,rate,1<<20,&|_|Ok(()))?;
    assert!(envelope[2].unwrap()>envelope[26].unwrap());assert!(envelope[29].unwrap()>envelope[5].unwrap());
    assert!(raw[..frames].iter().zip(&raw[frames..]).all(|(a,z)|(a.as_f64().unwrap()*0.5+z.as_f64().unwrap()).abs()<1e-10));
    println!("actual spectral fit {} -> {}",result["proof"]["baselineError"],result["proof"]["candidateError"]);Ok(())
 }
 #[test]fn unsupported_acquired_targets_never_invent_audio_and_bind_preserves_old_path()->Result<()>{
    let request=json!({"policy":POLICY,"tensor":{"shape":[1,1,1024],"values":vec![0.;1024]},"sampleRate":16000,
        "timeline":{"end":1024,"segments":[{"phone":1,"start":0,"end":1024}]},"performance":{"acoustic":{"shape":[1,1,128],"values":vec![0.;128]}}});
    let result=realize(&request,1<<24,&|_|Ok(()))?;assert_eq!(result["audio"],request["tensor"]);assert_eq!(result["proof"]["applied"],false);
    let mut program:Value=serde_json::from_str::<Value>(include_str!("bootstrap_voice.json"))?["window"].clone();
    bind(&mut program,16000)?;
    let rows=program["body"]["value"]["bindings"].as_array().unwrap();let at=rows.iter().position(|r|r["name"]=="audio").unwrap();
    assert_eq!(rows[at-1]["value"]["then"]["op"],"voice.realize-learned-spectrum");
    assert_eq!(rows[at-1]["value"]["else"]["fields"]["audio"]["name"],"voice.crop");Ok(())
 }
}
