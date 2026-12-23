//! Reusable authored periodic material factors evaluated on the native clip.
//! A harmonic law stays a harmonic law; only raster exports sample it.
use super::{keys,ratio,Property};
use crate::{owned_inference::Budget,owned_mechanics::interval::{self,Range},Result};
use serde_json::Value;
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

#[derive(Clone,Copy)]
struct Term{order:u32,sine:[f64;3],cosine:[f64;3]}
#[derive(Clone)]
pub(super) struct Law{
    period:[u128;2],seconds:f64,offset:[f64;3],terms:Vec<Term>,world_width:usize,
    maximum_magnitude:f64,
}
impl Law{
    pub(super) fn len(row:&Value)->Result<usize>{
        if !keys(row,&["component","material","property","interpolation","period","offset","terms"]){
            return Err("E_TYPE: exact native harmonic material law fields".into());
        }
        row["terms"].as_array().filter(|v|!v.is_empty()).map(Vec::len)
            .ok_or_else(||"E_EVIDENCE: actual nonempty owned harmonic material spectrum".into())
    }
    pub(super) fn retained_size(count:usize)->Result<usize>{
        count.checked_mul(160).and_then(|n|n.checked_add(256)).ok_or_else(||"E_LIMIT: actual harmonic material residency".into())
    }
    pub(super) fn resident(&self,memory:&mut super::super::RetainedScene)->Result<()>{
        memory.vec(&self.terms)
    }
    pub(super) fn read(row:&Value,property:Property,mut admit:impl FnMut(u64)->Result<()>)->Result<Self>{
        if !matches!(property,Property::Color|Property::Emissive|Property::Metallic|Property::Roughness|Property::Ior|
            Property::NormalMapScale|Property::OcclusionMapStrength|Property::VolumeDensity){
            return Err("E_SCOPE: harmonic material profile does not own visibility or atlas addressing".into());
        }
        let count=Self::len(row)?;
        let (n,d)=ratio(&row["period"])?;
        if n==0{return Err("E_CLOCK: positive exact harmonic material period".into());}
        let width=property.width();
        let vector=|value:&Value|->Result<[f64;3]>{
            let source=value.as_array().filter(|v|v.len()==width).ok_or("E_SHAPE: typed harmonic material coefficient")?;
            let mut out=[0.;3];
            for (i,key) in source.iter().enumerate(){
                out[i]=key.as_f64().filter(|v|v.is_finite()&&v.abs()<=f64::from(f32::MAX))
                    .ok_or("E_RANGE: finite actual harmonic material coefficient")?;
            }
            Ok(out)
        };
        let offset=vector(&row["offset"])?;
        let mut terms=Vec::new();terms.try_reserve_exact(count)?;
        let mut orders=BTreeSet::new();
        let mut radius=[Range::exact(0.);3];
        let source=row["terms"].as_array().ok_or("E_SHAPE: actual harmonic material source")?;
        for term in source{
            admit(192)?;
            if !keys(term,&["order","sin","cos"]){return Err("E_TYPE: complete native harmonic material term".into());}
            let order=u32::try_from(term["order"].as_u64().ok_or("E_TYPE: native harmonic order")?)?;
            if order==0||!orders.insert(order){return Err("E_SCOPE: distinct positive harmonic material orders".into());}
            let sine=vector(&term["sin"])?;let cosine=vector(&term["cos"])?;
            for k in 0..width{
                // Triangle bound over the entire phase, not only the
                // clock samples used by a particular export.
                radius[k]=radius[k].add(Range::exact(sine[k].abs())).add(Range::exact(cosine[k].abs()));
            }
            terms.push(Term{order,sine,cosine});
        }
        let levels=u64::from(usize::BITS-count.leading_zeros())+2;
        admit(u64::try_from(count)?.checked_mul(levels).and_then(|v|v.checked_mul(32)).ok_or("E_LIMIT: harmonic material sorting work")?)?;
        terms.sort_unstable_by_key(|term|term.order);
        let wide=f64::from(f32::MAX);
        let (min,max)=match property{Property::Emissive|Property::VolumeDensity=>(0.,wide),Property::Ior=>(1.,wide),Property::NormalMapScale=>(-wide,wide),_=>(0.,1.)};
        let mut maximum=0f64;
        for k in 0..width{
            let bound=Range::exact(offset[k]).add(Range::interval(-radius[k].high,radius[k].high));
            if !bound.defined||bound.low<min||bound.high>max{
                return Err("E_EVIDENCE: actual entire-interval harmonic material range exceeds its renderer field".into());
            }
            maximum=maximum.max(bound.low.abs().max(bound.high.abs()));
        }
        Ok(Self{period:[n,d],seconds:n as f64/d as f64,offset,terms,world_width:width,maximum_magnitude:maximum})
    }
    pub(super) fn closes(&self,duration:&Value)->Result<bool>{
        let (n,d)=ratio(duration)?;
        let divisor=d.checked_mul(self.period[0]).ok_or("E_LIMIT: exact harmonic material phase divisor")?;
        let dividend=n.checked_mul(self.period[1]).ok_or("E_LIMIT: exact harmonic material phase remainder")?;
        Ok(dividend%divisor==0)
    }
    pub(super) fn evaluate(&self,time:f64,terminal_phase_zero:bool,admit:&dyn Fn(u64)->Result<()>)->Result<[f64;3]>{
        let phase=if terminal_phase_zero{0.}else{time.rem_euclid(self.seconds)/self.seconds};
        let mut out=self.offset;
        for term in &self.terms{
            admit(128)?;
            let argument=std::f64::consts::TAU*f64::from(term.order)*phase;
            let (sine,cosine)=(libm::sin(argument),libm::cos(argument));
            for k in 0..self.world_width{out[k]+=term.sine[k]*sine+term.cosine[k]*cosine;}
        }
        if out.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual harmonic material evaluation".into());}
        Ok(out)
    }
    pub(super) fn second_derivative_bound(&self,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        // The periods are parsed from u64 source words. The adjacent
        // float interval encloses any nonrepresentable integer endpoint.
        let integer=|v:u128|{
            let x=v as f64;
            if x as u128==v{Range::exact(x)}else if (x as u128)<v{
                Range::interval(x,f64::from_bits(x.to_bits()+1))
            }else{Range::interval(f64::from_bits(x.to_bits()-1),x)}
        };
        let period=integer(self.period[0]).div(integer(self.period[1]));
        let tau=Range::interval(std::f64::consts::TAU,f64::from_bits(std::f64::consts::TAU.to_bits()+1));
        let base=tau.div(period);let mut total=[Range::exact(0.);3];
        for term in &self.terms{
            b.charge(96,c)?;
            let speed2=base.mul(Range::exact(f64::from(term.order))).square();
            for k in 0..self.world_width{
                let amplitude=Range::exact(term.sine[k].abs()).add(Range::exact(term.cosine[k].abs()));
                total[k]=total[k].add(amplitude.mul(speed2));
            }
        }
        if total.iter().any(|r|!r.defined){return Err("E_EVIDENCE: finite whole-cell harmonic curvature".into());}
        Ok(total.into_iter().map(|r|r.high).fold(0.,f64::max))
    }
    pub(super) fn independently_observe(&self,time:f64,terminal_phase_zero:bool,b:&mut Budget,c:&AtomicBool)->Result<([Range;3],f64)>{
        let exact_integer=|v:u128|{
            let shown=v as f64;
            match (shown as u128).cmp(&v){
                std::cmp::Ordering::Equal=>Range::exact(shown),
                std::cmp::Ordering::Less=>Range::interval(shown,f64::from_bits(shown.to_bits()+1)),
                std::cmp::Ordering::Greater=>Range::interval(f64::from_bits(shown.to_bits()-1),shown),
            }
        };
        let period=exact_integer(self.period[0]).div(exact_integer(self.period[1]));
        let phase=if terminal_phase_zero{Range::exact(0.)}else{
            // The chosen integral turn only selects an identity. Its
            // subtraction and the declared phase remain independently enclosed.
            let turn=libm::floor(time/self.seconds);
            if !turn.is_finite()||turn.abs()>4_503_599_627_370_496.{return Err("E_NUMERIC: independently bounded harmonic material clock".into());}
            Range::exact(time).div(period).sub(Range::exact(turn))
        };
        let tau=Range::interval(std::f64::consts::TAU,f64::from_bits(std::f64::consts::TAU.to_bits()+1));
        let mut values=self.offset.map(Range::exact);
        for term in &self.terms{
            b.charge(96,c)?;
            let angle=phase.mul(tau).mul(Range::exact(f64::from(term.order)));
            let sine=interval::sine_cosine(angle,false,b,c)?;
            let cosine=interval::sine_cosine(angle,true,b,c)?;
            for k in 0..self.world_width{
                values[k]=values[k].add(sine.mul(Range::exact(term.sine[k]))).add(cosine.mul(Range::exact(term.cosine[k])));
            }
        }
        if values.iter().any(|v|!v.defined){return Err("E_EVIDENCE: independent harmonic material evaluation unresolved".into());}
        Ok((values,self.maximum_magnitude))
    }
}
