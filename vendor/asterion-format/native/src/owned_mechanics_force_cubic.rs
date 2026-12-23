//! Independent verification of the signed finite-support cyclic Catmull--Rom
//! basis used by Motion's real external-force tree.
use super::{args,include,lit,template_matches,Range,Value,Budget,Result};
use crate::operative::contracts::Rational;
use num_bigint::BigInt;
use serde_json::json;
use std::sync::atomic::AtomicBool;

const BINARY64_SCALE:usize=1074;
const MAX_EXACT_INTEGER:f64=4_503_599_627_370_496.;

fn integral(x:f64)->Result<i64>{
    if !x.is_finite()||x.abs()>=MAX_EXACT_INTEGER||x.fract()!=0.{
        return Err("E_CLOCK: representable exact cubic control ordinal".into());}
    Ok(x as i64)
}

fn rational(value:&Value)->Result<Rational>{
    let n=value["numerator"].as_i64().ok_or("E_CLOCK: signed cubic clock numerator")?;
    let d=value["denominator"].as_u64().ok_or("E_CLOCK: signed cubic clock denominator")?;
    let r=Rational::new(n,d)?;
    if r.numerator!=n||r.denominator!=d{return Err("E_CLOCK: unreduced cubic force clock".into());}
    Ok(r)
}

fn period(value:&Value)->Result<Rational>{
    let pair=value.as_array().filter(|v|v.len()==2).ok_or("E_CLOCK: owned cubic period extent")?;
    let r=Rational::new(pair[0].as_i64().ok_or("E_CLOCK: owned cubic period numerator")?,
        pair[1].as_u64().ok_or("E_CLOCK: owned cubic period denominator")?)?;
    if r.numerator<=0{return Err("E_CLOCK: positive owned cubic period".into());}
    Ok(r)
}

fn projected(r:Rational)->f64{r.numerator as f64/r.denominator as f64}
fn translated(r:Rational,offset:Rational,claim:Rational)->bool{
    let (a,b)=(BigInt::from(r.numerator),BigInt::from(r.denominator));
    let (c,d)=(BigInt::from(offset.numerator),BigInt::from(offset.denominator));
    (a*&d+c*&b)*BigInt::from(claim.denominator)==BigInt::from(claim.numerator)*b*d
}

// Exact dyadic arithmetic at the retained binary64 program constants. The
// three products below use no more than a fixed ~4300 bits, regardless of
// the number of Motion controls or source frames.
pub(in crate::owned_mechanics) fn scaled(x:f64)->BigInt{
    let bits=x.to_bits();let exp=(bits>>52)&2047;
    let fraction=bits&((1u64<<52)-1);
    let magnitude=if exp==0{BigInt::from(fraction)}else{BigInt::from(fraction|(1<<52))<<((exp-1)as usize)};
    if bits>>63==0{magnitude}else{-magnitude}
}

fn coordinate(rate:f64,phase:f64,t:f64,shift:f64)->BigInt{
    scaled(rate)*(scaled(t)+scaled(shift))+(scaled(phase)<<BINARY64_SCALE)
}
fn ordinal(i:i64)->BigInt{BigInt::from(i)<<(2*BINARY64_SCALE)}

fn support_join_jets_match()->bool{
    // Twice the literal radial polynomial in each piece; use exact integer
    // value/derivative checks. At the origin, the odd derivative is zero.
    let inner=[2,0,-5,3];let outer=[4,-8,5,-1];let zero=[0;4];
    let jet=|coefficient:[i64;4],r:i64|->(i64,i64){
        let [a,b,c,d]=coefficient;
        (a+r*(b+r*(c+r*d)),b+r*(2*c+r*3*d))
    };
    jet(inner,0).1==0&&jet(inner,1)==jet(outer,1)&&jet(outer,2)==jet(zero,2)
}

pub(super) struct Cubic<'a>{
    controls:&'a [Value], derivatives:&'a [Value], count:i64, first:i64, last:i64,
    rate:f64, phase:f64, shift:f64,
    pub complete_support:bool,
    pub exact_periodic_endpoint_phase:bool,
}

impl<'a> Cubic<'a>{
    pub fn bind(cubic:&'a Value,clock:&[Value],cells:&[Range],shift:f64,
        dimensions:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.charge(2048,c)?;
        let temporary=24_576;b.reserve(temporary)?;
        let result=(||->Result<_>{
            let controls=cubic["controls"].as_array().filter(|rows|rows.len()>=4)
                .ok_or("E_TYPE: actual cyclic force control extent")?;
            let count=integral(controls.len()as f64)?;
            let derivatives=cubic["derivatives"].as_array().filter(|v|v.len()==dimensions)
                .ok_or("E_TYPE: owned cyclic force derivative extent")?;
            for row in controls{
                b.charge(1,c)?;
                if row.as_array().map(Vec::len)!=Some(dimensions){
                    return Err("E_TYPE: actual coherent cyclic force control dimensions".into());}
            }
            let source_clock=&cubic["sourceClock"];
            let src_start=rational(&source_clock["start"])?;
            let src_end=rational(&source_clock["end"])?;
            let net_shift=rational(&cubic["rationalShift"])?;
            let global_start=rational(&clock[0])?;
            let global_end=rational(&clock[clock.len()-1])?;
            if projected(net_shift).to_bits()!=shift.to_bits()
                ||!translated(global_start,net_shift,src_start)||!translated(global_end,net_shift,src_end){
                return Err("E_INTEGRITY: exact signed cyclic force clock translation".into());
            }
            let (start,dt)=super::clock_projection(&source_clock["start"],&source_clock["end"])?;
            let end=start+dt;
            let rate=count as f64/projected(period(&cubic["period"])?);
            let phase=count as f64*super::real(&cubic["phase"])?;
            if !rate.is_finite()||rate<=0.||!phase.is_finite()||!end.is_finite(){
                return Err("E_CLOCK: finite owned cyclic force affine phase map".into());
            }
            // Independently enumerate the original generator's exact signed
            // control ordinal scope; its declared real clock is not trusted.
            let first=integral(libm::floor(start*rate+phase))?-1;
            let last=integral(libm::ceil(end*rate+phase))?+2;
            if last<=first||!support_join_jets_match(){
                return Err("E_INVARIANT: cyclic support must be nonempty and its actual cubic jets agree".into());
            }
            let lo=coordinate(rate,phase,cells[0].low,shift);
            let hi=coordinate(rate,phase,cells[cells.len()-1].high,shift);
            // The first and last *omitted* centers must remain at least
            // two coordinate cells from the verified real evaluation span.
            let complete_support=ordinal(first+1)<=lo&&ordinal(last-2)>=hi;
            let exact_start=coordinate(rate,phase,projected(global_start),shift);
            let exact_end=coordinate(rate,phase,projected(global_end),shift);
            let phase_span=exact_end-exact_start;
            let cycle=ordinal(count);
            let exact_periodic_endpoint_phase=phase_span>BigInt::from(0)&&phase_span%cycle==BigInt::from(0);
            Ok(Self{controls,derivatives,count,first,last,rate,phase,shift,complete_support,exact_periodic_endpoint_phase})
        })();
        b.release(temporary);result
    }

    fn coefficient(&self,i:i64,channel:usize)->Result<f64>{
        super::real(&self.controls[i.rem_euclid(self.count)as usize][channel])
    }

    pub fn match_program(&self,source:&Value,channel:usize,b:&mut Budget,c:&AtomicBool)->Result<()> {
        let terms=usize::try_from(self.last-self.first)?;
        let values=super::operands(source,"add",terms)?;
        let derivatives=super::operands(&self.derivatives[channel],"add",terms)?;
        let temporary=96_000;b.reserve(temporary)?;
        let result=(||->Result<()>{
            for (i,(value,derivative)) in (self.first..self.last).zip(values.iter().zip(derivatives)){
                b.charge(512,c)?;
                let coefficient=self.coefficient(i,channel)?;
                let sub=|a,z|args("sub",vec![a,z]);
                let bound=|op:&str,a:Value,z:Value|json!({"op":op,"args":[a,z],"tieDerivative":"left"});
                let sq=|x:Value|args("mul",vec![x.clone(),x]);
                let cube=|x:Value|args("mul",vec![x.clone(),x.clone(),x]);
                let distance=sub(args("add",vec![args("mul",vec![lit(self.rate),json!({"op":"time"})]),lit(self.phase)]),lit(i as f64));
                let radius=bound("min",bound("max",distance.clone(),args("neg",vec![distance.clone()])),lit(2.));
                let positive=bound("max",sub(radius.clone(),lit(1.)),lit(0.));
                let polynomial=sub(args("add",vec![lit(1.),
                    args("mul",vec![lit(-2.5),sq(radius.clone())]),args("mul",vec![lit(1.5),cube(radius.clone())])]),
                    args("add",vec![sq(positive.clone()),args("mul",vec![lit(2.),cube(positive.clone())])]));
                let gradient=args("mul",vec![distance,sub(args("add",vec![lit(-5.),args("mul",vec![lit(4.5),radius.clone()])]),
                    args("div",vec![args("add",vec![args("mul",vec![lit(2.),positive.clone()]),
                        args("mul",vec![lit(6.),sq(positive)])]),bound("max",radius,lit(1.))]))]);
                let same=template_matches(value,&args("mul",vec![lit(coefficient),polynomial]))?
                    &&template_matches(derivative,&args("mul",vec![lit(coefficient),lit(self.rate),gradient]))?;
                if !same{return Err("E_INTEGRITY: actual cyclic value or derivative differs from its owned polynomial".into());}
            }
            Ok(())
        })();
        b.release(temporary);result
    }

    pub fn bounds(&self,t:Range,channel:usize,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
        let rate=Range::exact(self.rate);
        let x=rate.mul(t.add(Range::exact(self.shift))).add(Range::exact(self.phase));
        let unknown=Range::interval(f64::INFINITY,0.);
        if !x.defined||x.low.abs()>=MAX_EXACT_INTEGER||x.high.abs()>=MAX_EXACT_INTEGER{
            return Ok((unknown,unknown));
        }
        let left=self.first.max(integral(libm::floor(x.low))?-1);
        let right=self.last.min(integral(libm::ceil(x.high))?+2);
        let mut value=Range::exact(0.);let mut slope=Range::exact(0.);
        for i in left..right{
            b.charge(60,c)?;
            let d=x.sub(Range::exact(i as f64));
            let (kernel,gradient)=radial(d);
            let a=Range::exact(self.coefficient(i,channel)?);
            value=value.add(a.mul(kernel));slope=slope.add(a.mul(gradient));
        }
        Ok((value,rate.mul(slope)))
    }
}

fn radial(d:Range)->(Range,Range){
    let unknown=Range::interval(f64::INFINITY,0.);
    if !d.defined{return (unknown,unknown);}
    let mut result=None;let one=Range::exact(1.);
    for sign in [1.,-1.]{
        let r=if sign>0.{d}else{d.neg()};
        if r.high<0.{continue;}
        let (low,high)=(r.low.max(0.),r.high);
        if high>=2.{include(&mut result,(Range::exact(0.),Range::exact(0.)));}
        if low<=1.{
            let u=Range::interval(low,high.min(1.));
            // P0=(1-u)^3+3u(1-u)^2+u²(1-u)/2.
            let v=one.sub(u);let v2=v.mul(v);let u2=u.mul(u);
            let kernel=v2.mul(v).add(Range::exact(3.).mul(u).mul(v2)).add(Range::exact(0.5).mul(u2).mul(v));
            let rate=u.mul(Range::exact(-5.).add(Range::exact(4.5).mul(u)));
            include(&mut result,(kernel,Range::exact(sign).mul(rate)));
        }
        if high>=1.&&low<=2.{
            let u=Range::interval(low.max(1.),high.min(2.)).sub(one);let v=one.sub(u);
            // P1=-u(1-u)^2/2, in the independently shifted outer basis.
            let kernel=Range::exact(-0.5).mul(u).mul(v).mul(v);
            let rate=Range::exact(-0.5*sign).mul(v).mul(one.sub(Range::exact(3.).mul(u)));
            include(&mut result,(kernel,rate));
        }
    }
    result.unwrap_or((unknown,unknown))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn clock(n:i64,d:u64)->Value{json!({"numerator":n,"denominator":d})}
    fn law(start:Value,end:Value)->Value{
        json!({"controls":[[3.],[-2.],[1.],[4.]],"period":[4,1],"phase":0.,
            "derivatives":[[]],"rationalShift":clock(1,4),"sourceClock":{"start":start,"end":end}})
    }
    #[test]fn phase_translation_and_wrap_are_exact_and_nearby_closure_is_not_exact(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let global=[clock(0,1),clock(4,1)];let cells=[Range::interval(0.,4.)];
        let raw=law(clock(1,4),clock(17,4));
        let proof=Cubic::bind(&raw,&global,&cells,0.25,1,&mut b,&c).unwrap();
        assert!(proof.complete_support&&proof.exact_periodic_endpoint_phase);
        let bad=law(clock(1,4),clock(9,2));
        assert!(Cubic::bind(&bad,&global,&cells,0.25,1,&mut b,&c).is_err());
        let near_end=4097f64/1024.;
        let global=[clock(0,1),clock(4097,1024)];let cells=[Range::interval(0.,near_end)];
        let raw=law(clock(1,4),clock(4353,1024));
        let proof=Cubic::bind(&raw,&global,&cells,0.25,1,&mut b,&c).unwrap();
        assert!(proof.complete_support&&!proof.exact_periodic_endpoint_phase);
    }
    #[test]fn independently_enclosed_catmull_joins_include_neighbor_control_velocities(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let global=[clock(0,1),clock(4,1)];let cells=[Range::interval(0.,4.)];
        let raw=law(clock(1,4),clock(17,4));
        let proof=Cubic::bind(&raw,&global,&cells,0.25,1,&mut b,&c).unwrap();
        // Knot 4 wraps to control 0. Its tangent is (control 1 - control 3)/2.
        for cell in [Range::interval(3.75-1e-6,3.75),Range::interval(3.75,3.75+1e-6)]{
            let (f,df)=proof.bounds(cell,0,&mut b,&c).unwrap();
            assert!(f.low<=3.&&3.<=f.high&&df.low<=-3.&&-3.<=df.high);
            assert!((f.high-f.low)<1e-3&&(df.high-df.low)<1e-3);
        }
        let source=json!({"op":"add","args":vec![lit(0.);usize::try_from(proof.last-proof.first).unwrap()]});
        assert!(proof.match_program(&source,0,&mut b,&c).is_err());
    }
}
