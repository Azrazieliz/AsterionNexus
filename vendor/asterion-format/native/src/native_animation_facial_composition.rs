//! Preserve an authored continuous expression law while composing independent
//! speech on the same editable morph roster. glTF permits only one weight
//! channel per node in a clip. Union-of-knots Hermite subdivision retains the
//! original polynomial, rather than sampling or overriding non-mouth weights.
use super::*;
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(super) enum Curve { Linear, Cubic }
impl Curve {
    fn factor(self)->usize{if self==Self::Cubic{3}else{1}}
}
fn valid(t:&Track,curve:Curve)->bool{
    t.width>0&&!t.times.is_empty()&&t.times.iter().all(|v|v.is_finite()&&*v>=0.)&&
    t.times.windows(2).all(|w|w[0]<w[1])&&t.values.iter().all(|v|v.is_finite())&&
    t.times.len().checked_mul(t.width).and_then(|v|v.checked_mul(curve.factor()))==Some(t.values.len())
}
fn at(t:&Track,curve:Curve,key:usize,weight:usize,slot:usize)->f64{
    f64::from(t.values[(key*curve.factor()+if curve==Curve::Cubic{slot}else{0})*t.width+weight])
}
/// Exact value and one-sided derivative, including the endpoint hold law.
fn value_slope(t:&Track,curve:Curve,k:usize,time:f64,incoming:bool)->(f64,f64){
    let n=t.times.len();
    let upper=t.times.partition_point(|&x|f64::from(x)<time||(!incoming&&f64::from(x)==time));
    if upper==0{return(at(t,curve,0,k,1),0.)}
    if upper>=n{return(at(t,curve,n-1,k,1),0.)}
    let i=upper-1;let dt=f64::from(t.times[upper])-f64::from(t.times[i]);
    let u=(time-f64::from(t.times[i]))/dt;let a=at(t,curve,i,k,1);let z=at(t,curve,upper,k,1);
    if curve==Curve::Linear{return(a+(z-a)*u,(z-a)/dt)}
    let m=at(t,curve,i,k,2);let q=at(t,curve,upper,k,0);
    // Evaluate the source cubic and its derivative in the original clock.
    let u2=u*u;let u3=u2*u;
    let v=(2.*u3-3.*u2+1.)*a+(u3-2.*u2+u)*dt*m+(-2.*u3+3.*u2)*z+(u3-u2)*dt*q;
    let d=((6.*u2-6.*u)*a+(-6.*u2+6.*u)*z)/dt+(3.*u2-4.*u+1.)*m+(3.*u2-2.*u)*q;
    (v,d)
}
/// Hold the existing sampled speech values up to the frame immediately
/// before each observed change, then interpolate one frame. Every waveform
/// clock sample stays unchanged, without injecting a discontinuity into the
/// independent continuously interpolated body expression.
fn speech_curve(s:&Track,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Track>{
    if fps==0||!valid(s,Curve::Linear){return Err("E_CLOCK: actual observed speech weights".into())}
    let capacity=s.times.len().checked_mul(2).ok_or("E_LIMIT: speech transition knots")?;
    b.reserve((capacity as u64).checked_mul((s.width as u64+1)*4).ok_or("E_LIMIT: speech transition samples")?)?;
    let extent=capacity.checked_mul(s.width).ok_or("E_LIMIT: actual speech transition extent")?;
    let mut t=Track{node:s.node,path:"weights",times:Vec::with_capacity(capacity),values:Vec::with_capacity(extent),width:s.width};
    for i in 0..s.times.len(){
        b.charge((s.width as u64+1)*16,c)?;
        let current=&s.values[i*s.width..(i+1)*s.width];
        if i>0{
            let previous=&s.values[(i-1)*s.width..i*s.width];
            if current!=previous{
                let frame=(f64::from(s.times[i])*fps as f64).round()as usize;
                if frame>0{
                    let hold=portable_frame_clock(frame-1,fps)?;
                    if hold>*t.times.last().unwrap()&&hold<s.times[i]{
                        t.times.push(hold);t.values.extend_from_slice(previous);
                    }
                }
            }
        }
        t.times.push(s.times[i]);t.values.extend_from_slice(current);
    }
    Ok(t)
}
pub(super) struct Composition {
    pub track:Track,
    source:Track,
    source_curve:Curve,
    speech:Track,
    mouth:BTreeSet<usize>,
}
impl Composition{
    /// Independent qualification through the complete original law and the
    /// serialized receiving law. Both are degree <=3 on each union interval;
    /// four distinct points identify the whole polynomial, not just its keys.
    pub(super) fn verify(&self,actual:&Track,b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        if actual.node!=self.track.node||actual.width!=self.track.width||actual.times!=self.track.times||!valid(actual,Curve::Cubic){return Ok(false)}
        for w in actual.times.windows(2){
            for k in 0..actual.width{
                b.charge(96,c)?;
                let (source,curve)=if self.mouth.contains(&k){(&self.speech,Curve::Linear)}else{(&self.source,self.source_curve)};
                let a=f64::from(w[0]);let z=f64::from(w[1]);
                // Bound roundoff by actual source knot and tangent magnitude,
                // not a tolerance derived from a larger unrelated channel.
                let av=value_slope(source,curve,k,a,false);let zv=value_slope(source,curve,k,z,true);
                let scale=av.0.abs().max(zv.0.abs()).max(av.1.abs()*(z-a)).max(zv.1.abs()*(z-a)).max(1e-12);
                for u in [0.,1./3.,2./3.,1.]{
                    let time=a+(z-a)*u;
                    let want=value_slope(source,curve,k,time,false).0;
                    let got=value_slope(actual,Curve::Cubic,k,time,false).0;
                    if !got.is_finite()||(want-got).abs()>32.*f64::from(f32::EPSILON)*scale{return Ok(false)}
                }
            }
        }
        Ok(true)
    }
}
pub(super) fn compose(source:Track,speech:&Track,curve:Curve,mouth:&BTreeSet<usize>,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Composition>>{
    if source.node!=speech.node||source.width!=speech.width||!valid(&source,curve)||!valid(speech,Curve::Linear)||
        source.times.last()>speech.times.last()||mouth.is_empty()||mouth.iter().any(|&i|i>=source.width)||
        source.values.chunks_exact(source.width).any(|v|mouth.iter().any(|i|v[*i]!=0.)){
        // All original mouth values AND cubic tangents must be zero. A
        // competing authored expression is not an independent channel.
        return Ok(None)
    }
    let speech=speech_curve(speech,fps,b,c)?;
    let count=source.times.len().checked_add(speech.times.len()).ok_or("E_LIMIT: complete expression clock")?;
    b.reserve((count as u64).checked_mul((speech.width as u64*3+1)*4).ok_or("E_LIMIT: actual continuous facial composition")?)?;
    let mut times=source.times.clone();times.extend_from_slice(&speech.times);times.sort_by(f32::total_cmp);times.dedup();
    if times.len()<2{return Ok(None)}
    let mut joint=Track{node:speech.node,path:"weights",times,values:Vec::new(),width:speech.width};
    for &time in &joint.times{
        for slot in 0..3{
            for k in 0..joint.width{
                b.charge(48,c)?;
                let (t,mode)=if mouth.contains(&k){(&speech,Curve::Linear)}else{(&source,curve)};
                let (value,slope)=value_slope(t,mode,k,f64::from(time),slot==0);
                let v=if slot==1{value}else{slope};let n=v as f32;
                if !n.is_finite(){return Ok(None)}
                joint.values.push(n);
            }
        }
    }
    let result=Composition{track:joint,source,source_curve:curve,speech,mouth:mouth.clone()};
    if result.verify(&result.track,b,c)?{Ok(Some(result))}else{Ok(None)}
}
#[cfg(test)]mod tests{
    use super::*;
    fn track(times:Vec<f32>,values:Vec<f32>)->Track{Track{node:7,path:"weights",times,values,width:2}}
    #[test]fn arbitrary_continuous_expression_and_speech_clocks_remain_independent()->Result<()>{
        let cancel=AtomicBool::new(false);
        for case in 0..120{
            let mut b=Numeric::new(1<<24,1<<28);
            let t=0.15+case as f32*0.004;
            let source=track(vec![0.,t,1.],vec![0.,-0.1,0.,0.2,0.,0.7,
                0.,-0.9,0.,0.5+case as f32/1000.,0.,1.4,0.,-0.5,0.,0.1,0.,0.3]);
            let speech=track(vec![0.,0.25,0.75,1.],vec![0.,0.,0.9,0.,0.2,0.,0.,0.]);
            let result=compose(source.clone(),&speech,Curve::Cubic,&BTreeSet::from([0]),4,&mut b,&cancel)?.ok_or("E_TEST: complete arbitrary cubic expression")?;
            for i in 0..=80{
                let time=i as f64/80.;
                let want=value_slope(&source,Curve::Cubic,1,time,false).0;
                let got=value_slope(&result.track,Curve::Cubic,1,time,false).0;
                assert!((want-got).abs()<2e-6);
            }
            for (index,time)in speech.times.iter().enumerate(){assert!((value_slope(&result.track,Curve::Cubic,0,f64::from(*time),false).0-f64::from(speech.values[index*2])).abs()<1e-7);}
            let mut defective=result.track.clone();defective.values[3]+=0.04;
            assert!(!result.verify(&defective,&mut b,&cancel)?);
            let mut contradictory=source;contradictory.values[0]=0.5; // a mouth tangent, despite zero original keys
            assert!(compose(contradictory,&speech,Curve::Cubic,&BTreeSet::from([0]),4,&mut b,&cancel)?.is_none());
        }Ok(())
    }
    #[test]fn linear_source_hold_after_unaligned_end_is_exact()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<24);
        let source=track(vec![0.1,0.37,0.81],vec![0.,0.2,0.,0.8,0.,0.1]);
        let speech=track(vec![0.,0.5,1.],vec![0.,0.,0.7,0.,0.1,0.]);
        let result=compose(source.clone(),&speech,Curve::Linear,&BTreeSet::from([0]),8,&mut b,&c)?.ok_or("E_TEST: linear expression")?;
        assert!(result.track.times.contains(&0.375)&&result.track.times.contains(&0.875));
        for n in 0..101{let t=n as f64/100.;
            assert!((value_slope(&result.track,Curve::Cubic,1,t,false).0-value_slope(&source,Curve::Linear,1,t,false).0).abs()<2e-6);}
        Ok(())
    }
}
