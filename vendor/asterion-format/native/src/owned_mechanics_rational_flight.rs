//! Exact sign-preserving source substitution for configuration-dependent
//! rational kinematics. Physical contact still needs the actual reopened
//! surface, momentum jump and complete swept-path proofs.
use super::*;

struct Fraction{num:RationalGap,den:RationalGap}
fn unit()->RationalGap{RationalGap::sparse([(0,BigInt::from(1u8))],BigInt::from(1u8))}
fn equal(a:&RationalGap,z:&RationalGap)->bool{a.denominator==z.denominator&&a.numerators==z.numerators}
fn one(a:&RationalGap)->bool{constant_polynomial(&a.numerators)&&a.numerators[0]==a.denominator}
fn zero(a:&RationalGap)->bool{a.numerators.iter().all(|v|v.sign()==Sign::NoSign)}
fn negate(a:&mut RationalGap){for v in &mut a.numerators{*v=-std::mem::take(v);}}
impl Fraction{
    fn polynomial(num:RationalGap)->Self{Self{num,den:unit()}}
    fn simplify(&mut self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if zero(&self.num){
            self.den=unit();return Ok(());
        }
        if equal(&self.num,&self.den){self.num=unit();self.den=unit();return Ok(());}
        if constant_polynomial(&self.den.numerators)&&!one(&self.den){
            self.num.divide(std::mem::replace(&mut self.den,unit()),b,c)?;
        }
        Ok(())
    }
    fn add(&mut self,rhs:Self,subtract:bool,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if zero(&rhs.num){return Ok(());}
        if zero(&self.num){
            *self=rhs;
            if subtract{negate(&mut self.num);}
            return Ok(());
        }
        if equal(&self.den,&rhs.den){
            self.num.add(rhs.num,subtract,b,c)?;
        }else{
            let mut other=rhs.num;
            other.multiply(self.den.clone(),degree,b,c)?;
            self.num.multiply(rhs.den.clone(),degree,b,c)?;
            self.den.multiply(rhs.den,degree,b,c)?;
            self.num.add(other,subtract,b,c)?;
        }
        self.simplify(b,c)
    }
    fn multiply(&mut self,rhs:Self,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if zero(&self.num)||zero(&rhs.num){
            *self=Self::polynomial(RationalGap::sparse([],BigInt::from(1u8)));
            return Ok(());
        }
        let cancel_left=equal(&self.num,&rhs.den);
        let cancel_right=equal(&rhs.num,&self.den);
        if cancel_left&&cancel_right{self.num=unit();self.den=unit();}
        else if cancel_left{self.num=rhs.num;}
        else if cancel_right{self.den=rhs.den;}
        else{
            self.num.multiply(rhs.num,degree,b,c)?;
            self.den.multiply(rhs.den,degree,b,c)?;
        }
        self.simplify(b,c)
    }
    fn memory(&self)->Result<u64>{
        self.num.retained_bytes()?.checked_add(self.den.retained_bytes()?)
            .ok_or_else(||"E_LIMIT: actual rational flight term extent".into())
    }
}
pub(super) struct Flight<'a>{
    pub preview:&'a Value,pub acceleration:&'a [f64],pub jerk:&'a [f64],
    pub clock:[&'a Value;2],pub origin:crate::operative::contracts::Rational,
    pub limits:[usize;2],pub partition:(usize,usize,usize),
}
impl Flight<'_>{
    fn term(&self,e:&Value,depth:usize,seen:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Fraction>{
        let result=b.with_live_scope(|b|{
            if e.is_number()||matches!(e["op"].as_str(),Some("constant"|"coordinate"|"time")){
                return Ok(Fraction::polynomial(rational_gap(e,self.preview,self.acceleration,self.jerk,
                    [2,6],Some(self.origin),self.limits,self.partition.2,depth,seen,b,c)?));
            }
            *seen=seen.checked_add(1).ok_or("E_LIMIT: authored rational flight nodes")?;
            if *seen>self.limits[1]||depth>self.limits[0]{return Err("E_LIMIT: admitted rational flight extent".into());}
            b.reserve(32768)?;b.charge(256,c)?;
            let args=e["args"].as_array().filter(|v|!v.is_empty()&&v.len()<=self.limits[1])
                .ok_or("E_SHAPE: actual rational flight operands")?;
            let mut left=self.term(&args[0],depth+1,seen,b,c)?;
            let op=e["op"].as_str().ok_or("E_TYPE: actual rational flight operation")?;
            match op{
                "neg" if args.len()==1=>negate(&mut left.num),
                "sqrt" if args.len()==1=>{left.num.sqrt(b,c)?;left.den.sqrt(b,c)?;left.simplify(b,c)?;},
                "sub"|"div" if args.len()==2=>b.with_live_scope(|b|{
                    let mut right=self.term(&args[1],depth+1,seen,b,c)?;
                    if op=="sub"{left.add(right,true,self.partition.2,b,c)}else{
                        // Prove the original denominator's actual sign
                        // before inversion, even if a later product would
                        // cancel it algebraically. Never erase a pole.
                        match strict_normalizer_sign(right.num.numerators.clone(),self.clock[0],self.clock[1],self.partition,b,c)?{
                            Sign::Plus=>{},
                            Sign::Minus=>{negate(&mut left.num);negate(&mut right.num);},
                            Sign::NoSign=>return Err("E_UNIDENTIFIED: actual rational source denominator vanishes".into()),
                        }
                        std::mem::swap(&mut right.num,&mut right.den);
                        left.multiply(right,self.partition.2,b,c)
                    }
                })?,
                "add"|"mul"=>for part in &args[1..]{
                    b.with_live_scope(|b|{
                        let right=self.term(part,depth+1,seen,b,c)?;
                        if op=="add"{left.add(right,false,self.partition.2,b,c)}else{left.multiply(right,self.partition.2,b,c)}
                    })?;
                },
                _=>return Err("E_SCOPE: original configuration path is not a bounded signed rational law".into()),
            }
            Ok(left)
        })?;
        b.reserve(result.memory()?)?;
        Ok(result)
    }
    pub(super) fn numerator(&self,expression:&Value,b:&mut Budget,c:&AtomicBool)->Result<Polynomial>{
        let value=b.with_live_scope(|b|{
            let mut seen=0;
            self.term(expression,0,&mut seen,b,c).map(|p|p.num)
        })?;
        b.reserve(value.retained_bytes()?)?;
        Ok(value.numerators)
    }
    pub(super) fn normalized_face(&self,radical:&Value,operands:[(&Value,&Value);3],offset:f64,b:&mut Budget,c:&AtomicBool)
        ->Result<Polynomial>{
        let value=b.with_live_scope(|b|->Result<RationalGap>{
            let mut visited=9usize;
            let area=self.term(radical,6,&mut visited,b,c)?;
            if strict_normalizer_sign(area.num.numerators.clone(),self.clock[0],self.clock[1],self.partition,b,c)?!=Sign::Plus {
                return Err("E_EVIDENCE: independently posed rational face area cannot vanish".into());
            }
            let mut oriented=Fraction::polynomial(RationalGap::sparse([],BigInt::from(1u8)));
            for (normal,displacement) in operands{
                b.with_live_scope(|b|{
                    let mut product=self.term(normal,5,&mut visited,b,c)?;
                    product.multiply(self.term(displacement,4,&mut visited,b,c)?,self.partition.2,b,c)?;
                    oriented.add(product,false,self.partition.2,b,c)
                })?;
            }
            if offset==0.{return Ok(oriented.num);}
            if strict_normalizer_sign(oriented.num.numerators.clone(),self.clock[0],self.clock[1],self.partition,b,c)?!=Sign::Plus{
                return Err("E_UNIDENTIFIED: actual thick rational gap lacks a positive hemisphere over the source flight".into());
            }
            let squared=Fraction{num:oriented.num.clone(),den:oriented.den.clone()};
            oriented.multiply(squared,self.partition.2,b,c)?;
            let weight=dyadic_scaled(offset);
            let mut correction=area;
            correction.multiply(Fraction::polynomial(RationalGap::sparse([(0,&weight*&weight)],
                BigInt::from(1u8)<<2148usize)),self.partition.2,b,c)?;
            oriented.add(correction,true,self.partition.2,b,c)?;
            Ok(oriented.num)
        })?;
        b.reserve(value.retained_bytes()?)?;
        Ok(value.numerators)
    }
}
