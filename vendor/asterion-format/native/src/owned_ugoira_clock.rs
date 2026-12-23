//! Exact source-duration accounting for a millisecond-only archival format.
//! The source rational clock is never overwritten by conventional rounding.
use crate::Result;
use serde_json::{json,Value};

fn gcd(mut a:u128,mut b:u128)->u128{
    while b!=0{(a,b)=(b,a%b);}a
}

pub(crate) struct Clock{
    balanced:bool,
    exact_per_frame:bool,
    n:u128,
    d:u128,
    published:u64,
}
impl Clock{
    pub(crate) fn new(program:&Value)->Result<Self>{
        let balanced=match program.get("ugoiraClock"){
            None=>false,
            Some(v) if v=="exact"=>false,
            Some(v) if v=="exact-total-nearest-millisecond"=>true,
            _=>return Err("E_SCOPE: signed Ugoira source-to-conventional clock law".into()),
        };
        Ok(Self{balanced,exact_per_frame:true,n:0,d:1,published:0})
    }

    pub(crate) fn delay(&mut self,duration:&Value)->Result<u64>{
        let (n,d)=crate::owned_codec::rational(duration)?;
        let n=u128::from(n)*1000;
        let d=u128::from(d);
        let integral=n%d==0;
        if !self.balanced&&!integral{return Err("E_RANGE: Ugoira requires exact integer millisecond frame delays".into());}
        self.exact_per_frame&=integral;
        let step_gcd=gcd(n,d);
        let (n,d)=(n/step_gcd,d/step_gcd);
        let shared=gcd(self.d,d);
        let (a,z)=(d/shared,self.d/shared);
        let numerator=self.n.checked_mul(a).and_then(|v|v.checked_add(n.checked_mul(z)?))
            .ok_or("E_LIMIT: exact accumulated Ugoira source-clock numerator")?;
        let denominator=self.d.checked_mul(a).ok_or("E_LIMIT: exact accumulated Ugoira source-clock denominator")?;
        let reduced=gcd(numerator,denominator);
        (self.n,self.d)=(numerator/reduced,denominator/reduced);
        let base=self.n/self.d;
        let remainder=self.n%self.d;
        let roundup=match remainder.cmp(&(self.d-remainder)){
            std::cmp::Ordering::Greater=>true,
            std::cmp::Ordering::Equal=>base%2==1,
            std::cmp::Ordering::Less=>false,
        };
        let prefix=u64::try_from(base.checked_add(u128::from(roundup)).ok_or("E_LIMIT: Ugoira millisecond prefix")?)?;
        let delay=prefix.checked_sub(self.published).filter(|v|*v>0)
            .ok_or("E_RANGE: Ugoira must retain a positive duration for every original frame")?;
        self.published=prefix;
        Ok(delay)
    }

    pub(crate) fn exact_per_frame(&self)->bool{self.exact_per_frame}

    pub(crate) fn finish(&self)->Result<Value>{
        if self.d!=1||self.n!=u128::from(self.published)||self.published==0{
            return Err("E_RANGE: Ugoira requires the exact total source duration in milliseconds".into());
        }
        Ok(json!({"timingMode":if self.balanced{"exact-total-nearest-millisecond"}else{"exact"},
            "exactSourceTotalMilliseconds":self.published,"exactPerFrameDelay":self.exact_per_frame,
            "maximumSourceBoundaryDeviationMilliseconds":{"numerator":u8::from(!self.exact_per_frame),
                "denominator":if self.exact_per_frame{1}else{2}}}))
    }
}

#[cfg(test)]
mod future_source_clock_cases{
    use super::*;
    #[test]
    fn d10_balanced_conventional_clock_has_exact_total_and_protected_frame_order()->Result<()>{
        let one=json!({"numerator":1,"denominator":30});
        assert!(Clock::new(&Value::Null)?.delay(&one).is_err());
        let program=json!({"ugoiraClock":"exact-total-nearest-millisecond"});
        let mut actual=Clock::new(&program)?;
        let delays=(0..180).map(|_|actual.delay(&one)).collect::<Result<Vec<_>>>()?;
        let mut prefix=0i64;
        for (i,delay) in delays.into_iter().enumerate(){
            assert!(delay==33||delay==34);
            prefix+=i64::try_from(delay)?;
            // Independent integer oracle: every prefix differs from
            // its source expression k * 100 / 3 ms by no more than .5 ms.
            assert!((prefix*3-(i64::try_from(i)?+1)*100).abs()*2<=3);
        }
        assert_eq!(actual.finish()?["exactSourceTotalMilliseconds"],6000);
        let mut nonrepresentable=Clock::new(&program)?;
        assert_eq!(nonrepresentable.delay(&one)?,33);
        assert!(nonrepresentable.finish().is_err());
        assert!(Clock::new(&program)?.delay(&json!({"numerator":1,"denominator":3000})).is_err());
        Ok(())
    }
}
