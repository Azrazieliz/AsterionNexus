//! Outward interval evaluation of real expressions over exact binary64
//! literals. Transcendentals use enclosing series, not an assumed libm ULP
//! guarantee. A nonfinite bound or unresolved domain stays explicitly unknown.
use super::{bytes,real,size,Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy,Debug)]pub(crate) struct Range{pub low:f64,pub high:f64,pub defined:bool}
fn down(v:f64)->f64{if v.is_nan(){return f64::NEG_INFINITY;}if v==f64::NEG_INFINITY{return v;}if v==0.{return -f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()-1}else{v.to_bits()+1})}
fn up(v:f64)->f64{if v.is_nan(){return f64::INFINITY;}if v==f64::INFINITY{return v;}if v==0.{return f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()+1}else{v.to_bits()-1})}
// The rounded operation is used only as a candidate. TwoSum provides
// the exact addition residual; multiplication/division compare finite
// binary64 dyadics as integer products, including subnormal results.
// A genuinely exact endpoint is not widened across a strict zero gate.
fn rounding_bounds(value:f64,relation:std::cmp::Ordering)->(f64,f64){
    use std::cmp::Ordering::*;
    match relation{Less=>(down(value),value),Equal=>(value,value),Greater=>(value,up(value))}
}
fn add_point_bounds(a:f64,z:f64)->Option<(f64,f64)>{
    let value=a+z;
    if !value.is_finite(){return None;}
    let vz=value-a;
    let va=value-vz;
    let ea=a-va;
    let ez=z-vz;
    let residual=ea+ez;
    // Keep the conservative previous enclosure if an intermediate
    // overflows; never claim an exact residual in that situation.
    if ![vz,va,ea,ez,residual].iter().all(|v|v.is_finite()){
        return Some((down(value),up(value)));
    }
    Some(rounding_bounds(value,residual.partial_cmp(&0.)?))
}
fn compare_unsigned_product(a:f64,z:f64,p:f64)->std::cmp::Ordering{
    let (a,ae)=positive_dyadic(a.abs());
    let (z,ze)=positive_dyadic(z.abs());
    let (p,pe)=positive_dyadic(p.abs());
    let product=a*z;
    if product==0||p==0{return product.cmp(&p);}
    let ab=128-product.leading_zeros();
    let pb=128-p.leading_zeros();
    match (ae+ze+ab as i32).cmp(&(pe+pb as i32)){
        std::cmp::Ordering::Equal=>{
            let width=ab.max(pb);
            (product<<(width-ab)).cmp(&(p<<(width-pb)))
        },
        order=>order,
    }
}
fn mul_point_bounds(a:f64,z:f64)->Option<(f64,f64)>{
    let value=a*z;
    if !value.is_finite(){return None;}
    let order=compare_unsigned_product(a,z,value);
    Some(rounding_bounds(value,if (a<0.)!=(z<0.){order.reverse()}else{order}))
}
fn div_point_bounds(a:f64,z:f64)->Option<(f64,f64)>{
    if z==0.{return None;}
    let value=a/z;
    if !value.is_finite(){return None;}
    // For positive magnitudes, q*z < a means the exact quotient is
    // above q. Reverse the comparison for a negative result.
    let order=compare_unsigned_product(value,z,a).reverse();
    Some(rounding_bounds(value,if (a<0.)!=(z<0.){order.reverse()}else{order}))
}
fn endpoint_hull(a:Range,z:Range,op:fn(f64,f64)->Option<(f64,f64)>)->Range{
    let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;
    for x in [a.low,a.high]{for y in [z.low,z.high]{
        let Some((l,h))=op(x,y)else{return Range::unknown();};
        low=low.min(l);high=high.max(h);
    }}
    Range::interval(low,high)
}
impl Range{
    pub fn exact(v:f64)->Self{Self{low:v,high:v,defined:v.is_finite()}}
    pub fn interval(low:f64,high:f64)->Self{Self{low,high,defined:low.is_finite()&&high.is_finite()&&low<=high}}
    fn unknown()->Self{Self{low:f64::NEG_INFINITY,high:f64::INFINITY,defined:false}}
    pub fn add(self,z:Self)->Self{if !self.defined||!z.defined{return Self::unknown();}if z.low==0.&&z.high==0.{return self;}if self.low==0.&&self.high==0.{return z;}
        let Some((low,_))=add_point_bounds(self.low,z.low)else{return Self::unknown();};
        let Some((_,high))=add_point_bounds(self.high,z.high)else{return Self::unknown();};
        Self::interval(low,high)}
    pub fn neg(self)->Self{Self{low:-self.high,high:-self.low,defined:self.defined}}
    pub fn sub(self,z:Self)->Self{self.add(z.neg())}
    pub fn mul(self,z:Self)->Self{if !self.defined||!z.defined{return Self::unknown();}if (self.low==0.&&self.high==0.)||(z.low==0.&&z.high==0.){return Self::exact(0.);}if z.low==1.&&z.high==1.{return self;}if self.low==1.&&self.high==1.{return z;}
        endpoint_hull(self,z,mul_point_bounds)}
    pub fn div(self,z:Self)->Self{if !self.defined||!z.defined||z.low<=0.&&z.high>=0.{return Self::unknown();}
        endpoint_hull(self,z,div_point_bounds)}
    pub(crate) fn square(self)->Self{if !self.defined{return Self::unknown();}
        let minimum=if self.low<=0.&&self.high>=0.{0.}else{self.low.abs().min(self.high.abs())};
        let maximum=self.low.abs().max(self.high.abs());
        let Some((low,_))=mul_point_bounds(minimum,minimum)else{return Self::unknown();};
        let Some((_,high))=mul_point_bounds(maximum,maximum)else{return Self::unknown();};
        Self::interval(low.max(0.),high)}
    fn power(self,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{let mut result=Self::exact(1.);for _ in 0..n{b.charge(1,c)?;result=result.mul(self);}Ok(result)}
    fn min(self,z:Self)->Self{if !self.defined||!z.defined{Self::unknown()}else{Self::interval(self.low.min(z.low),self.high.min(z.high))}}
    pub(super) fn max(self,z:Self)->Self{if !self.defined||!z.defined{Self::unknown()}else{Self::interval(self.low.max(z.low),self.high.max(z.high))}}
}
/// Compare one clipped actual scalar/vector glTF Hermite cell with an affine
/// fitted candidate over the same rational clock.  Directed de Casteljau
/// bounds the polynomial difference, not just its endpoint locators.
pub(crate) fn bound_motion_curve(request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use serde_json::json;
    fn unsigned(n:u64)->Range{
        let high=(n>>32) as u32;let low=n as u32;
        Range::exact(f64::from(high)*4294967296.).add(Range::exact(f64::from(low)))
    }
    fn scalar(v:&Value)->Result<Range>{
        if let Some(n)=v.as_u64(){return Ok(unsigned(n));}
        if let Some(n)=v.as_i64(){return Ok(unsigned(n.unsigned_abs()).neg());}
        Ok(Range::exact(v.as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: finite actual Motion control")?))
    }
    fn rational(v:&Value)->Result<Range>{
        let n=v["numerator"].as_u64().ok_or("E_CLOCK: nonnegative exact local Motion duration")?;
        let d=v["denominator"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: positive exact Motion denominator")?;
        Ok(unsigned(n).div(unsigned(d)))
    }
    fn blend(x:Range,y:Range,t:Range)->Range{
        if t.defined&&t.low==0.&&t.high==0.{return x;}
        if t.defined&&t.low==1.&&t.high==1.{return y;}
        x.mul(Range::exact(1.).sub(t)).add(y.mul(t))
    }
    fn cubic(v:[Range;4],t:Range)->Range{
        let a=blend(v[0],v[1],t);let m=blend(v[1],v[2],t);let z=blend(v[2],v[3],t);
        blend(blend(a,m,t),blend(m,z,t),t)
    }
    fn slope(v:[Range;4],t:Range)->Range{
        let a=v[1].sub(v[0]);let m=v[2].sub(v[1]);let z=v[3].sub(v[2]);
        // This is one third of the normalized-time derivative, already
        // the scaled tangent needed to restrict a cubic Bezier interval.
        blend(blend(a,m,t),blend(m,z,t),t)
    }
    fn progress(offset:Range,duration:Range)->Result<Range>{
        let t=offset.div(duration);
        if !t.defined||t.low>1.||t.high<0.{return Err("E_CLOCK: exact Motion window escapes its source support".into());}
        Ok(Range::interval(t.low.max(0.),t.high.min(1.)))
    }
    b.reserve(1024)?;b.charge(512,c)?;
    let names=["sourceFirst","sourceLast","sourceOutgoing","sourceIncoming","candidateFirst","candidateLast"];
    let rows=names.map(|name|request[name].as_array().map(Vec::as_slice));
    let [Some(a),Some(z),Some(out),Some(inc),Some(first),Some(last)]=rows else{
        return Err("E_TYPE: actual complete native cubic and affine Motion controls".into());
    };
    if a.is_empty()||[z,out,inc,first,last].iter().any(|row|row.len()!=a.len()){
        return Err("E_SHAPE: commensurable native Motion control lanes".into());
    }
    let source=rational(&request["sourceDuration"])?;let candidate=rational(&request["candidateDuration"])?;
    let from_source=rational(&request["sourceOffset"])?;let from_candidate=rational(&request["candidateOffset"])?;
    let window=rational(&request["window"])?;
    if [source,candidate,window].iter().any(|v|!v.defined||v.low<=0.){
        return Err("E_CLOCK: positive actual native Motion source, candidate and window durations".into());
    }
    let lo=progress(from_source,source)?;let hi=progress(from_source.add(window),source)?;
    let plo=progress(from_candidate,candidate)?;let phi=progress(from_candidate.add(window),candidate)?;
    let width=progress(window,source)?;let third=Range::exact(1.).div(Range::exact(3.));
    let tangent_clock=source.mul(third);
    let source_sigma=scalar(&request["sourceSigma"])?;let candidate_sigma=scalar(&request["candidateSigma"])?;
    if source_sigma.low<=0.||candidate_sigma.low<=0.{return Err("E_RANGE: positive native Motion uncertainties".into());}
    let mut bound=0f64;
    for i in 0..a.len(){
        b.charge(4096,c)?;
        let p=scalar(&a[i])?;let q=scalar(&z[i])?;
        let chart=[p,p.add(tangent_clock.mul(scalar(&out[i])?)),
            q.sub(tangent_clock.mul(scalar(&inc[i])?)),q];
        let s0=cubic(chart,lo);let s3=cubic(chart,hi);
        let source_controls=[s0,s0.add(width.mul(slope(chart,lo))),
            s3.sub(width.mul(slope(chart,hi))),s3];
        let p0=blend(scalar(&first[i])?,scalar(&last[i])?,plo);
        let p3=blend(scalar(&first[i])?,scalar(&last[i])?,phi);
        let delta=p3.sub(p0).mul(third);
        let predicted=[p0,p0.add(delta),p3.sub(delta),p3];
        for (u,v) in source_controls.into_iter().zip(predicted){
            let d=u.sub(v);
            if !d.defined{return Err("E_RANGE: unresolved directed native Motion difference".into());}
            bound=bound.max(d.low.abs().max(d.high.abs()));
        }
    }
    let raw=Range::exact(bound).div(source_sigma);
    let selection=Range::exact(bound).div(Range::interval(source_sigma.low.max(candidate_sigma.low),
        source_sigma.high.max(candidate_sigma.high)));
    if !raw.defined||!selection.defined{return Err("E_RANGE: unresolved independent Motion score".into());}
    Ok(json!({"maximumSourceNormalizedError":raw.high,"maximumNormalizedError":selection.high}))
}

/// Directed Schur pivots for an interval enclosure of a symmetric matrix.
/// Positive lower bounds certify the actual matrix for all entries in the
/// supplied envelope, rather than merely the nominal rounded candidate.
pub(crate) fn positive_definite_enclosure(matrix:&mut [Range],n:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if n==0||matrix.len()!=n.checked_mul(n).ok_or("E_LIMIT: directed matrix order")?{
        return Err("E_TYPE: complete actual square directed matrix".into());
    }
    for k in 0..n{
        b.charge(32,c)?;
        let d=matrix[k*n+k];
        if !d.defined||d.low<=0.{return Ok(false);}
        for i in k+1..n{for j in k+1..=i{
            b.charge(96,c)?;
            let corrected=matrix[i*n+j].sub(matrix[i*n+k].mul(matrix[j*n+k]).div(d));
            if !corrected.defined{return Ok(false);}
            matrix[i*n+j]=corrected;matrix[j*n+i]=corrected;
        }}
    }
    Ok(true)
}

/// The rounded integer casts are not themselves exact clock values.
fn integer_enclosure(value:i128)->Range{
    let shown=value as f64;
    match (shown as i128).cmp(&value){
        std::cmp::Ordering::Equal=>Range::exact(shown),
        std::cmp::Ordering::Greater=>Range::interval(down(shown),shown),
        std::cmp::Ordering::Less=>Range::interval(shown,up(shown)),
    }
}
pub(crate) fn rational_clock_key(clock:crate::operative::contracts::Rational)->Range{
    let numerator=integer_enclosure(i128::from(clock.numerator));
    let denominator=integer_enclosure(i128::from(clock.denominator));
    if clock.numerator==0||clock.denominator==1{return numerator;}
    if clock.denominator.is_power_of_two()&&numerator.low==numerator.high{
        // The signed source clock fits i64/u64 and the power-of-two
        // quotient is well within binary64's normal exponent domain.
        return Range::exact(numerator.low/denominator.low);
    }
    numerator.div(denominator)
}
fn pi()->Range{Range::interval(f64::from_bits(0x4009_21fb_5444_2d18),f64::from_bits(0x4009_21fb_5444_2d19))}
fn reciprocal_factorial(n:usize,b:&mut Budget,c:&AtomicBool)->Result<Range>{let mut result=Range::exact(1.);for k in 2..=n{b.charge(1,c)?;result=result.div(Range::exact(k as f64));}Ok(result)}
pub(crate) fn sine_cosine(value:Range,cosine:bool,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !value.defined{return Ok(Range::unknown());}
    let half_pi=pi().mul(Range::exact(0.5));let middle=value.low*0.5+value.high*0.5;
    let quotient=libm::round(middle/f64::from_bits(0x3ff9_21fb_5444_2d18));
    // The integer selects a valid identity only; it is not itself a claimed
    // accurate range reduction. All multiplication by pi remains enclosed.
    if !quotient.is_finite()||quotient.abs()>4_503_599_627_370_496.{return Ok(Range::interval(-1.,1.));}
    let reduced=value.sub(half_pi.mul(Range::exact(quotient)));let radius=reduced.low.abs().max(reduced.high.abs());
    if !reduced.defined||radius>1.6{return Ok(Range::interval(-1.,1.));}
    let quadrant=(quotient as i64).rem_euclid(4);let use_cos=if cosine{quadrant%2==0}else{quadrant%2!=0};
    let sign=if cosine{if quadrant==1||quadrant==2{-1.}else{1.}}else if quadrant==2||quadrant==3{-1.}else{1.};
    let square=reduced.square();let mut term=if use_cos{Range::exact(1.)}else{reduced};let mut sum=term;
    for k in 1..=24{b.charge(5,c)?;let n=if use_cos{2*k}else{2*k+1};term=term.mul(square).neg().div(Range::exact((n*(n-1))as f64));sum=sum.add(term);}
    let degree=if use_cos{48}else{49};let error=Range::exact(radius).power(degree+1,b,c)?.mul(reciprocal_factorial(degree+1,b,c)?).high;
    let result=sum.add(Range::interval(-error,error)).mul(Range::exact(sign));
    Ok(if result.defined{Range::interval(result.low.max(-1.),result.high.min(1.))}else{Range::interval(-1.,1.)})
}
fn logarithm_point(x:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if x<=0.||!x.is_finite(){return Ok(Range::unknown());}
    let (normalized,offset)=if x<f64::MIN_POSITIVE{(x*4_503_599_627_370_496.,-52i32)}else{(x,0)};
    let bits=normalized.to_bits();let exponent=((bits>>52)&0x7ff)as i32-1023+offset;let mantissa=f64::from_bits((bits&0x000f_ffff_ffff_ffff)|0x3ff0_0000_0000_0000);
    let series=|v:Range,b:&mut Budget|->Result<Range>{let y=v.sub(Range::exact(1.)).div(v.add(Range::exact(1.)));let square=y.square();let mut term=y;let mut sum=term;
        for k in 1..64{b.charge(4,c)?;term=term.mul(square);sum=sum.add(term.div(Range::exact((2*k+1)as f64)));}
        let tail=term.mul(square).div(Range::exact(129.)).div(Range::exact(1.).sub(square));Ok(sum.add(Range::interval(0.,tail.high)).mul(Range::exact(2.)))};
    Ok(series(Range::exact(mantissa),b)?.add(series(Range::exact(2.),b)?.mul(Range::exact(exponent as f64))))
}
fn exponential_point(x:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.is_finite(){return Ok(Range::unknown());}
    let log_two=logarithm_point(2.,b,c)?;
    if x<=Range::exact(-1074.).mul(log_two).low{return Ok(Range::interval(0.,f64::from_bits(1)));}
    let k=libm::floor(x/0.6931471805599453);if k>1023.||k< -1075.{return Ok(Range::unknown());}
    let reduced=Range::exact(x).sub(log_two.mul(Range::exact(k)));let radius=reduced.low.abs().max(reduced.high.abs());if !reduced.defined||radius>1.{return Ok(Range::unknown());}
    let mut term=Range::exact(1.);let mut sum=term;for n in 1..=32{b.charge(4,c)?;term=term.mul(reduced).div(Range::exact(n as f64));sum=sum.add(term);}
    // For |r|<=1, e^|r|<3, giving a real Taylor remainder bound.
    let error=Range::exact(radius).power(33,b,c)?.mul(reciprocal_factorial(33,b,c)?).mul(Range::exact(3.)).high;
    let factor=if k>=-1022.{Range::exact(f64::from_bits(((k as i64+1023)as u64)<<52))}else if k>=-1074.{Range::exact(f64::from_bits(1u64<<((k as i64+1074)as u32)))}else{Range::interval(0.,f64::from_bits(1))};
    let result=sum.add(Range::interval(-error,error)).mul(factor);Ok(if result.defined{Range::interval(result.low.max(0.),result.high)}else{result})
}
// Exact comparisons of positive binary64 dyadics, including subnormal
// operands. A 53-bit significand squared fits in u128. Compare the top
// binary exponent first, then align significands without overflow.
fn positive_dyadic(v:f64)->(u128,i32){
    let bits=v.to_bits();
    let exponent=((bits>>52)&0x7ff)as i32;
    let fraction=bits&((1u64<<52)-1);
    if exponent==0{(u128::from(fraction),-1074)}
    else{(u128::from(fraction|(1u64<<52)),exponent-1023-52)}
}
fn compare_square(candidate:f64,x:f64)->std::cmp::Ordering{
    use std::cmp::Ordering;
    if candidate==0.{return if x==0.{Ordering::Equal}else{Ordering::Less};}
    if x==0.{return Ordering::Greater;}
    let (a,ae)=positive_dyadic(candidate);
    let (z,ze)=positive_dyadic(x);
    let squared=a*a;
    let ab=128-squared.leading_zeros();
    let zb=128-z.leading_zeros();
    match (2*ae+ab as i32).cmp(&(ze+zb as i32)){
        Ordering::Equal=>{
            let width=ab.max(zb);
            (squared<<(width-ab)).cmp(&(z<<(width-zb)))
        },
        order=>order,
    }
}
fn square_root_point(x:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    use std::cmp::Ordering;
    if x<0.||!x.is_finite(){return Ok(Range::unknown());}
    if x==0.{return Ok(Range::exact(0.));}
    // For x>0, 0 <= sqrt(x) <= max(1,x). Positive finite IEEE-754
    // encodings are ordered as integers. Exact dyadic comparisons maintain
    // the bracket even when candidate^2 would underflow or overflow as f64.
    let mut low=0u64;let mut high=if x>=1.{x.to_bits()}else{1f64.to_bits()};
    for _ in 0..64{
        b.charge(4,c)?;
        if high-low<=1{break;}
        let middle=low+(high-low)/2;
        match compare_square(f64::from_bits(middle),x){
            Ordering::Less=>low=middle,
            Ordering::Greater=>high=middle,
            Ordering::Equal=>return Ok(Range::exact(f64::from_bits(middle))),
        }
    }
    let lower=f64::from_bits(low);let upper=f64::from_bits(high);
    b.charge(8,c)?;
    if compare_square(lower,x)==Ordering::Equal{return Ok(Range::exact(lower));}
    if compare_square(upper,x)==Ordering::Equal{return Ok(Range::exact(upper));}
    if compare_square(lower,x)==Ordering::Less&&compare_square(upper,x)==Ordering::Greater{
        Ok(Range::interval(lower,upper))
    }else{Ok(Range::unknown())}
}

#[cfg(test)]
mod wp04_directed_sqrt_regressions{
    use super::*;
    use std::cmp::Ordering;
    #[test]
    fn exact_directed_arithmetic_keeps_closed_boundaries_and_inexact_underflow_separate(){
        let point=|x|Range::exact(x);
        let same=|r:Range,x:f64|assert!(r.defined&&r.low==x&&r.high==x);
        same(point(0.75).sub(point(0.75)),0.);
        same(point(f64::MAX).add(point(-f64::MAX)),0.);
        same(point(0.125).mul(point(-8.)),-1.);
        same(point(0.75).div(point(0.25)),3.);
        same(point(0.5).square(),0.25);
        let tiny=f64::from_bits(1);
        let positive=point(tiny).mul(point(0.5));
        assert!(positive.defined&&positive.low==0.&&positive.high==tiny);
        let negative=point(-tiny).div(point(2.));
        assert!(negative.defined&&negative.low==-tiny&&negative.high==0.);
        let sum=point(1.).add(point(tiny));
        assert!(sum.defined&&sum.low==1.&&sum.high==up(1.));
        let quotient=point(1.).div(point(3.));
        assert!(quotient.defined&&quotient.low<quotient.high);
        assert!(compare_unsigned_product(quotient.low,3.,1.).is_lt());
        assert!(compare_unsigned_product(quotient.high,3.,1.).is_gt());
        let product=Range::interval(-2.,3.).mul(Range::interval(-4.,5.));
        assert!(product.defined&&product.low==-12.&&product.high==15.);
        assert!(!point(f64::MAX).mul(point(2.)).defined);
        assert!(!point(1.).div(Range::interval(-1.,1.)).defined);
    }
    #[test]
    fn exact_square_root_enclosure_covers_subnormal_residuals_and_extreme_scales()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        for x in [f64::from_bits(1),f64::from_bits(2),f64::from_bits(3),f64::MIN_POSITIVE,
            1e-300,1e-40,0.25,1.,2.,4.,1e300,f64::MAX]{
            let value=square_root_point(x,&mut budget,&cancel)?;
            assert!(value.defined,"finite nonnegative input {x}");
            assert!(compare_square(value.low,x)!=Ordering::Greater);
            assert!(compare_square(value.high,x)!=Ordering::Less);
            assert!(value.high.to_bits()-value.low.to_bits()<=1);
            let host=x.sqrt();
            assert!(value.low<=host&&host<=value.high);
        }
        let tiny=square_root_point(f64::from_bits(1),&mut budget,&cancel)?;
        // 2^-1074 is the exact square of 2^-537.
        let exact=f64::from_bits((486u64)<<52);
        assert_eq!((tiny.low,tiny.high),(exact,exact));
        assert_eq!(square_root_point(4.,&mut budget,&cancel)?.low,2.);
        assert!(!square_root_point(-1.,&mut budget,&cancel)?.defined);
        Ok(())
    }
}
fn arctangent_point(x:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.is_finite(){return Ok(Range::unknown());}let negative=x<0.;let mut value=Range::exact(x.abs());let reciprocal=value.low>1.;if reciprocal{value=Range::exact(1.).div(value);}
    let shifted=value.high>0.5;if shifted{value=value.sub(Range::exact(1.)).div(value.add(Range::exact(1.)));}
    let square=value.square();let mut term=value;let mut sum=term;for k in 1..48{b.charge(4,c)?;term=term.mul(square).neg();sum=sum.add(term.div(Range::exact((2*k+1)as f64)));}
    let error=Range::exact(value.low.abs().max(value.high.abs())).power(97,b,c)?.div(Range::exact(97.)).high;let mut result=sum.add(Range::interval(-error,error));
    if shifted{result=result.add(pi().mul(Range::exact(0.25)));}if reciprocal{result=pi().mul(Range::exact(0.5)).sub(result);}if negative{result=result.neg();}Ok(result)
}
fn angle_point(y:f64,x:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if x==0.{return Ok(if y>0.{pi().mul(Range::exact(0.5))}else if y<0.{pi().mul(Range::exact(-0.5))}else{Range::unknown()});}
    let ratio=Range::exact(y).div(Range::exact(x));if !ratio.defined{return Ok(Range::unknown());}
    let low=arctangent_point(ratio.low,b,c)?;let high=arctangent_point(ratio.high,b,c)?;let angle=Range::interval(low.low,high.high);
    Ok(if x>0.{angle}else if y>=0.{angle.add(pi())}else{angle.sub(pi())})
}
fn squared_angle(value:Range,cosine:bool,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !value.defined||value.low<0.{return Ok(Range::unknown());}
    if value.low==0.&&value.high==0.{return Ok(Range::exact(1.));}
    if value.high<=1.{
        // The entire functions are alternating series in s. On [0,1] the
        // term magnitudes decrease, so the first omitted term bounds the
        // real remainder. Every arithmetic step and coefficient is enclosed.
        let mut term=Range::exact(1.);let mut sum=term;
        for k in 1..=24usize{b.charge(5,c)?;let n=2*k;let denominator=if cosine{n*(n-1)}else{n*(n+1)};
            term=term.mul(value).neg().div(Range::exact(denominator as f64));sum=sum.add(term);}
        let n=50usize;let denominator=if cosine{n*(n-1)}else{n*(n+1)};
        b.charge(5,c)?;let omitted=term.mul(value).neg().div(Range::exact(denominator as f64));
        if !omitted.defined{return Ok(Range::unknown());}
        let error=omitted.low.abs().max(omitted.high.abs());let result=sum.add(Range::interval(-error,error));
        return Ok(if result.defined{Range::interval(result.low.max(-1.),result.high.min(1.))}else{Range::interval(-1.,1.)});
    }
    let low=square_root_point(value.low,b,c)?;let high=square_root_point(value.high,b,c)?;
    if !low.defined||!high.defined{return Ok(Range::interval(-1.,1.));}
    let angle=Range::interval(low.low,high.high);
    if cosine{return sine_cosine(angle,true,b,c);}
    if angle.low<=0.{return Ok(Range::interval(-1.,1.));}
    let result=sine_cosine(angle,false,b,c)?.div(angle);
    Ok(if result.defined{Range::interval(result.low.max(-1.),result.high.min(1.))}else{Range::interval(-1.,1.)})
}
fn unary(op:&str,value:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !value.defined{return Ok(Range::unknown());}Ok(match op{
        "sin"=>sine_cosine(value,false,b,c)?,"cos"=>sine_cosine(value,true,b,c)?,
        "sinc-sqrt"=>squared_angle(value,false,b,c)?,"cos-sqrt"=>squared_angle(value,true,b,c)?,
        "sqrt"=>{let low=square_root_point(value.low,b,c)?;let high=square_root_point(value.high,b,c)?;if low.defined&&high.defined{Range::interval(low.low,high.high)}else{Range::unknown()}},
        "log"=>{let low=logarithm_point(value.low,b,c)?;let high=logarithm_point(value.high,b,c)?;if low.defined&&high.defined{Range::interval(low.low,high.high)}else{Range::unknown()}},
        "exp"=>{let low=exponential_point(value.low,b,c)?;let high=exponential_point(value.high,b,c)?;if low.defined&&high.defined{Range::interval(low.low,high.high)}else{Range::unknown()}},
        "neg"=>value.neg(),_=>return Err("E_UNSUPPORTED: actual interval unary expression".into()),
    })
}

pub(crate) fn sqrt_range(value:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{unary("sqrt",value,b,c)}
pub(crate) fn exp_range(value:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{unary("exp",value,b,c)}
pub(crate) fn log_range(value:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{unary("log",value,b,c)}
pub(crate) fn rotation_increment_enclosure(value:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<[Range;4]>{
    let half=value.map(|x|x.mul(Range::exact(0.5)));
    let square=half.into_iter().fold(Range::exact(0.),|a,x|a.add(x.square()));
    let (sin,cos)=(squared_angle(square,false,b,c)?,squared_angle(square,true,b,c)?);
    Ok([half[0].mul(sin),half[1].mul(sin),half[2].mul(sin),cos])
}

pub(crate) fn atan2_range(y:Range,x:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.defined||!y.defined||x.low<=0.&&x.high>=0.&&y.low<=0.&&y.high>=0.{return Ok(Range::unknown());}
    if x.low<0.&&y.low<=0.&&y.high>=0.{return Ok(Range::interval(-pi().high,pi().high));}
    let mut low=f64::INFINITY;let mut high=f64::NEG_INFINITY;let mut valid=true;
    for yy in[y.low,y.high]{for xx in[x.low,x.high]{
        let value=angle_point(yy,xx,b,c)?;valid&=value.defined;low=low.min(value.low);high=high.max(value.high);
    }}
    Ok(if valid{Range::interval(low,high)}else{Range::unknown()})
}
pub(super) struct State<'a>{pub coordinate:&'a dyn Fn(usize)->Result<Range>,pub velocity:&'a dyn Fn(usize)->Result<Range>,pub time:Option<Range>}
// Recognize exact real identities of the original expression, only after
// every participating operand has been independently evaluated and defined.
// This retains poles, invalid domains and the signed source expression.
fn exact_product_identity(a:&Value,z:&Value,subtract:bool)->Option<f64>{
    fn signed(v:&Value)->(&Value,bool){
        if v["op"]=="neg" {if let Some(row)=v["args"].as_array().filter(|v|v.len()==1){return (&row[0],true);}}
        (v,false)
    }
    fn factors(v:&Value)->Option<(&Value,&Value,bool)>{
        let(v,outer)=signed(v);
        if v["op"]!="mul"{return None;}
        let args=v["args"].as_array().filter(|v|v.len()==2)?;
        let(x,sx)=signed(&args[0]);let(y,sy)=signed(&args[1]);
        Some((x,y,outer^sx^sy))
    }
    let(x,y,sa)=factors(a)?;let(p,q,sb)=factors(z)?;let sb=sb^subtract;
    if sa!=sb&&((x==p&&y==q)||(x==q&&y==p)){return Some(0.);}
    if sa==sb&&x==y&&p==q&&
       ((x["op"]=="sin"&&p["op"]=="cos")||(x["op"]=="cos"&&p["op"]=="sin"))&&
       x["args"].as_array().is_some_and(|v|v.len()==1)&&x["args"]==p["args"]{
        return Some(if sa{-1.}else{1.});
    }
    None
}
pub(super) fn evaluate(e:&Value,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    fn walk(e:&Value,state:&State<'_>,depth:usize,nodes:&mut usize,max_depth:usize,max_nodes:usize,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        let preceding_nodes=*nodes;
        b.charge(1,c)?;*nodes=nodes.checked_add(1).ok_or("E_LIMIT: interval expression extent")?;if depth>max_depth||*nodes>max_nodes{return Err("E_BUDGET: actual interval expression extent".into());}
        if e.is_number(){return Ok(Range::exact(real(e)?));}let op=e["op"].as_str().ok_or("E_TYPE: actual interval expression opcode")?;
        match op{"constant"=>return Ok(Range::exact(real(&e["value"])?)),"coordinate"=>{b.charge(144,c)?;return (state.coordinate)(size(&e["index"])?);},
            "velocity"=>{b.charge(144,c)?;return (state.velocity)(size(&e["index"])?);},"time"=>return state.time.ok_or_else(||"E_TYPE: continuous expression requires its actual source time".into()),_=>{}}
        let source=e["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual interval operands")?;
        b.reserve(bytes(source.len(),std::mem::size_of::<Range>())?)?;
        let mut values=Vec::new();values.try_reserve_exact(source.len())?;
        let mut first_operand_nodes=0;
        for (index,child) in source.iter().enumerate(){
            let child_start=*nodes;
            values.push(walk(child,state,depth+1,nodes,max_depth,max_nodes,b,c)?);
            if index==0{first_operand_nodes=*nodes-child_start;}
        }
        let one=||->Result<Range>{if values.len()!=1{Err("E_TYPE: interval unary arity".into())}else{Ok(values[0])}};
        let two=||->Result<(Range,Range)>{if values.len()!=2{Err("E_TYPE: interval binary arity".into())}else{Ok((values[0],values[1]))}};
        // A structural identity inspects only this operation's operands.
        // Charging the full enclosing traversal prefix here repeatedly
        // charges unrelated older siblings and exhausts linear wide laws.
        let comparison_extent=u64::try_from(*nodes-preceding_nodes)?;
        let result=match op{
            "add"=>{
                let mut live=source.iter().zip(&values).filter(|(_,r)|!r.defined||r.low!=0.||r.high!=0.);
                let identity=match (live.next(),live.next(),live.next()){
                    (Some((a,x)),Some((z,y)),None) if x.defined&&y.defined=>{
                        b.charge(comparison_extent,c)?;exact_product_identity(a,z,false)
                    },_=>None,
                };
                if let Some(value)=identity{Range::exact(value)}else{
                    let mut result=Range::exact(0.);for value in &values{b.charge(1,c)?;result=result.add(*value);}result
                }
            },
            "mul"=>{if values.len()==2{b.charge(comparison_extent,c)?;}
                if values.len()==2&&source[0]==source[1]&&values[0].defined{values[0].square()}
                else{let mut result=Range::exact(1.);for value in &values{b.charge(1,c)?;result=result.mul(*value);}result}},
            "sub"=>{
                let(a,z)=two()?;b.charge(comparison_extent,c)?;
                if a.defined&&z.defined{
                    if source[0]==source[1]{Range::exact(0.)}
                    else if let Some(value)=exact_product_identity(&source[0],&source[1],true){Range::exact(value)}
                    else{a.sub(z)}
                }else{a.sub(z)}
            },
            "div"=>{
                let(a,z)=two()?;
                if a.defined&&z.defined&&(z.low>0.||z.high<0.){
                    b.charge(comparison_extent,c)?;
                    if source[0]==source[1]{Range::exact(1.)}
                    else if z.low>0.&&(a.low>0.||a.high<0.)&&source[1]["op"]=="sqrt"{
                        let radicand=source[1]["args"].as_array().filter(|v|v.len()==1).map(|v|&v[0]);
                        let mut matches=0usize;let mut valid=true;
                        if let Some(r)=radicand{
                            let terms=if r["op"]=="add"{r["args"].as_array().map(Vec::as_slice)}else{Some(std::slice::from_ref(r))};
                            if let Some(terms)=terms{for term in terms{
                                // At most two factor comparisons, each
                                // bounded by the numerator's own tree.
                                let term_checks=u64::try_from(first_operand_nodes)?.checked_mul(2)
                                    .and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: normalized operand comparison work")?;
                                b.charge(term_checks,c)?;
                                if term["op"]=="mul"&&term["args"].as_array().is_some_and(|v|v.len()==2&&v[0]==source[0]&&v[1]==source[0]){
                                    matches+=1;
                                }else{
                                    let mut recheck=0;let bound=walk(term,state,depth+1,&mut recheck,max_depth,max_nodes,b,c)?;
                                    valid&=bound.defined&&bound.low==0.&&bound.high==0.;
                                }
                            }}else{valid=false;}
                        }else{valid=false;}
                        if valid&&matches==1{Range::exact(if a.low>0.{1.}else{-1.})}else{a.div(z)}
                    }else{a.div(z)}
                }else{a.div(z)}
            },"min"=>{let(a,z)=two()?;a.min(z)},"max"=>{let(a,z)=two()?;a.max(z)},
            "atan2"=>{let(y,x)=two()?;atan2_range(y,x,b,c)?},
            "neg"|"sqrt"|"sin"|"cos"|"exp"|"log"|"sinc-sqrt"|"cos-sqrt"=>unary(op,one()?,b,c)?,
            _=>return Err("E_UNSUPPORTED: actual interval expression opcode".into()),
        };let amount=bytes(values.capacity(),std::mem::size_of::<Range>())?;drop(values);b.release(amount);Ok(result)
    }
    let mut nodes=0;walk(e,state,0,&mut nodes,size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?,b,c)
}

#[cfg(test)]
mod comparison_budget_fixtures{
    use super::*;
    use serde_json::json;

    #[test]
    fn unrelated_siblings_are_not_charged_again_for_local_interval_identities()->Result<()>{
        let cancel=AtomicBool::new(false);
        let no_coordinates=|_|->Result<Range>{unreachable!()};
        let state=State{coordinate:&no_coordinates,velocity:&no_coordinates,time:Some(Range::interval(0.,1.))};
        let zero=json!({"op":"constant","value":0.});
        let time=json!({"op":"time"});
        let identity=json!({"op":"sub","args":[time,time]});
        let expression=json!({"op":"add","args":vec![zero;96].into_iter().chain(vec![identity;96]).collect::<Vec<_>>()});
        let mut program=json!({"maximumExpressionDepth":3,"maximumExpressionNodes":512});
        let result=evaluate(&expression,&state,&program,&mut Budget::new(1<<20,2048),&cancel)?;
        assert!(result.defined&&result.low==0.&&result.high==0.);
        program["maximumExpressionNodes"]=json!(128);
        assert!(matches!(evaluate(&expression,&state,&program,&mut Budget::new(1<<20,2048),&cancel),
            Err(error) if error.to_string()=="E_BUDGET: actual interval expression extent"));
        Ok(())
    }
}

#[path="owned_mechanics_second_derivative.rs"]mod second;
pub(super) use second::evaluate_with_second;
fn sinc_squared_rate(x:Range,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if !x.defined||x.low<0.||x.high>16.{return Ok(Range::unknown());}
    // d sinc(sqrt(s))/ds = sum (-1)^k k s^(k-1)/(2k+1)!.
    // On this domain terms decrease after k=24. The first omitted
    // term bounds the tail of the actual alternating real series.
    let mut term=Range::exact(-1.).div(Range::exact(6.));let mut total=term;
    for k in 1..=24usize{
        b.charge(16,c)?;
        let n=2*k+2;
        let coefficient=Range::exact((k+1)as f64).div(Range::exact((k*n*(n+1))as f64));
        term=term.mul(x).mul(coefficient).neg();
        if k<24{total=total.add(term);}
    }
    if !term.defined{return Ok(Range::unknown());}
    let remainder=term.low.abs().max(term.high.abs());
    Ok(total.add(Range::interval(-remainder,remainder)))
}

// Native time-directional AD with independent outward enclosures. Existing
// pure value observation remains authoritative on branches that do not
// require a derivative; unsupported/singular derivatives stay undefined.
pub(super) fn evaluate_with_rate(e:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
    evaluate_direction(e,state,acceleration,None,program,b,c)
}
/// Partial derivative of the same directed expression, with the
/// independent time and all other coordinates and velocities held fixed.
pub(super) fn evaluate_with_coordinate_partial(e:&Value,state:&State<'_>,coordinate:usize,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
    evaluate_direction(e,state,&|_|Ok(Range::exact(0.)),Some(coordinate),program,b,c)
}
fn evaluate_direction(e:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,seed:Option<usize>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
    fn walk(e:&Value,state:&State<'_>,acceleration:&dyn Fn(usize)->Result<Range>,seed:Option<usize>,depth:usize,nodes:&mut usize,
        limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
        b.charge(8,c)?;
        *nodes=nodes.checked_add(1).ok_or("E_LIMIT: actual derivative source size")?;
        if depth>limits[0]||*nodes>limits[1]{return Err("E_BUDGET: actual derivative expression extent".into());}
        let zero=Range::exact(0.);
        if e.is_number(){return Ok((Range::exact(real(e)?),zero));}
        let op=e["op"].as_str().ok_or("E_TYPE: actual derivative opcode")?;
        match op{
            "constant"=>return Ok((Range::exact(real(&e["value"])?),zero)),
            "coordinate"=>{b.charge(288,c)?;let i=size(&e["index"])?;
                let rate=if let Some(seed)=seed{Range::exact(f64::from(u8::from(seed==i)))}else{(state.velocity)(i)?};
                return Ok(((state.coordinate)(i)?,rate));}
            "velocity"=>{b.charge(288,c)?;let i=size(&e["index"])?;return Ok(((state.velocity)(i)?,if seed.is_some(){zero}else{acceleration(i)?}));}
            "time"=>return Ok((state.time.ok_or("E_TYPE: actual time-dependent derivative needs its exact clock")?,if seed.is_some(){zero}else{Range::exact(1.)})),
            _=>{}
        }
        let source=e["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual derivative operands")?;
        let storage=bytes(source.len(),std::mem::size_of::<(Range,Range)>()+32)?;
        b.reserve(storage)?;
        let result=(||->Result<_>{
            let mut rows=Vec::new();rows.try_reserve_exact(source.len())?;
            for child in source{rows.push(walk(child,state,acceleration,seed,depth+1,nodes,limits,b,c)?);}
            let one=||->Result<(Range,Range)>{if let [value]=rows.as_slice(){Ok(*value)}else{Err("E_TYPE: actual unary derivative arity".into())}};
            let two=||->Result<((Range,Range),(Range,Range))>{if let [a,z]=rows.as_slice(){Ok((*a,*z))}else{Err("E_TYPE: actual binary derivative arity".into())}};
            Ok(match op{
                "add"=>rows.iter().copied().fold((zero,zero),|(x,dx),(z,dz)|(x.add(z),dx.add(dz))),
                "mul"=>{
                    if rows.len()==2{b.charge(u64::try_from(*nodes)?,c)?;}
                    if rows.len()==2&&source[0]==source[1]{
                        let(v,rate)=rows[0];(v.square(),v.mul(rate).mul(Range::exact(2.)))
                    }else{
                        rows.iter().copied().fold((Range::exact(1.),zero),|(x,dx),(z,dz)|(x.mul(z),dx.mul(z).add(x.mul(dz))))
                    }
                }
                "sub"=>{let((a,da),(z,dz))=two()?;(a.sub(z),da.sub(dz))}
                "div"=>{let((a,da),(z,dz))=two()?;(a.div(z),da.mul(z).sub(a.mul(dz)).div(z.square()))}
                "min"|"max"=>{
                    let((a,da),(z,dz))=two()?;
                    let order=if a.defined&&z.defined&&a.high<z.low{Some(true)}
                        else if a.defined&&z.defined&&z.high<a.low{Some(false)}else{None};
                    let rate=order.map_or_else(Range::unknown,|first|if first==(op=="min"){da}else{dz});
                    (if op=="min"{a.min(z)}else{a.max(z)},rate)
                }
                "atan2"=>{
                    let((y,dy),(x,dx))=two()?;let value=atan2_range(y,x,b,c)?;
                    let rate=if !value.defined||x.low<=0.&&y.low<=0.&&y.high>=0.{Range::unknown()}
                        else{x.mul(dy).sub(y.mul(dx)).div(x.square().add(y.square()))};
                    (value,rate)
                }
                _=>{
                    let(v,rate)=one()?;
                    let value=unary(op,v,b,c)?;
                    let one=Range::exact(1.);
                    let factor=match op{
                        "neg"=>Range::exact(-1.),
                        "sqrt"=>one.div(value.mul(Range::exact(2.))),
                        "sin"=>unary("cos",v,b,c)?,
                        "cos"=>unary("sin",v,b,c)?.neg(),
                        "exp"=>value,
                        "log"=>one.div(v),
                        "cos-sqrt"=>squared_angle(v,false,b,c)?.mul(Range::exact(-0.5)),
                        "sinc-sqrt"=>sinc_squared_rate(v,b,c)?,
                        _=>Range::unknown(),
                    };
                    (value,factor.mul(rate))
                }
            })
        })();
        b.release(storage);result
    }
    let mut nodes=0;
    walk(e,state,acceleration,seed,0,&mut nodes,[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?],b,c)
}

#[cfg(test)]
mod exact_frame_dependency_regressions{
    use super::*;
    use serde_json::json;
    #[test]
    fn exact_positive_normalization_and_rotating_frame_preserve_domain_checks(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<22);
        let state=State{coordinate:&|_|Ok(Range::interval(1.,2.)),velocity:&|_|Ok(Range::exact(0.)),time:Some(Range::interval(0.,1.))};
        let p=json!({"maximumExpressionNodes":512,"maximumExpressionDepth":32});
        let q=json!({"op":"coordinate","index":0});
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let sq=|v:&Value|e("mul",vec![v.clone(),v.clone()]);
        let norm=e("div",vec![q.clone(),e("sqrt",vec![e("add",vec![json!(0.),sq(&q),json!(0.)])])]);
        let result=evaluate(&norm,&state,&p,&mut b,&c).unwrap();
        assert_eq!((result.low,result.high),(1.,1.));
        let sin=e("sin",vec![json!({"op":"time"})]);let cos=e("cos",vec![json!({"op":"time"})]);
        let gram=e("add",vec![sq(&sin),sq(&cos),json!(0.)]);
        let result=evaluate(&gram,&state,&p,&mut b,&c).unwrap();
        assert_eq!((result.low,result.high),(1.,1.));
        let det=e("sub",vec![sq(&cos),e("mul",vec![sin.clone(),e("neg",vec![sin.clone()])])]);
        let result=evaluate(&det,&state,&p,&mut b,&c).unwrap();
        assert_eq!((result.low,result.high),(1.,1.));
        let crossing=State{coordinate:&|_|Ok(Range::interval(-1.,1.)),velocity:&|_|Ok(Range::exact(0.)),time:None};
        assert!(!evaluate(&norm,&crossing,&p,&mut b,&c).unwrap().defined);
    }
}
