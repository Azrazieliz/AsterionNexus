//! Deterministic rectangular assignment with exact dyadic dual arithmetic.
//! JSON integer costs and finite binary64 costs are kept exact during matching.
//! Only the returned display cost is rounded; certified directed bounds remain
//! available to a file-owned branch-and-bound policy.
use crate::{operative::Budget,Result};
use serde_json::Value;
use std::cmp::Ordering;

const WORDS:usize=35; // binary64 exponent range plus a machine-sized row sum
#[derive(Clone,Copy)]
struct Atom{mantissa:u64,exponent:i32}
fn signed_atom(value:&Value)->Result<(bool,Atom)>{
    let(negative,mut mantissa,mut exponent)=if let Some(value)=value.as_u64(){(false,value,0)}
    else if let Some(value)=value.as_i64(){(value<0,value.unsigned_abs(),0)}else{
        let value=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: exact numeric operand must be a finite JSON number")?;
        let bits=value.to_bits();let fraction=bits&((1u64<<52)-1);let field=((bits>>52)&2047)as i32;
        if field==0{(value.is_sign_negative(),fraction,-1074)}else{(value.is_sign_negative(),fraction|(1u64<<52),field-1023-52)}
    };
    if mantissa!=0{let zero=mantissa.trailing_zeros();mantissa>>=zero;exponent+=zero as i32;}else{exponent=0;}
    Ok((negative&&mantissa!=0,Atom{mantissa,exponent}))
}
fn atom(value:&Value)->Result<Option<Atom>>{
    if value.is_null(){return Ok(None);}
    let(negative,atom)=signed_atom(value)?;
    if negative{return Err("E_TYPE: assignment costs must be finite nonnegative numbers or null".into());}
    Ok(Some(atom))
}
#[derive(Clone,Copy)]
struct Wide{negative:bool,digits:[u64;WORDS]}
impl Wide{
    const ZERO:Self=Self{negative:false,digits:[0;WORDS]};
    fn from_atom(atom:Atom,origin:i32)->Result<Self>{let mut out=Self::ZERO;if atom.mantissa==0{return Ok(out);}
        let shift=usize::try_from(atom.exponent.checked_sub(origin).ok_or("E_NUMERIC: assignment dyadic scale")?)?;let(word,bit)=(shift/64,shift%64);
        if word>=WORDS{return Err("E_NUMERIC: assignment exact integer extent".into());}out.digits[word]=atom.mantissa<<bit;
        if bit!=0{let high=atom.mantissa>>(64-bit);if high!=0{if word+1>=WORDS{return Err("E_NUMERIC: assignment exact integer extent".into());}out.digits[word+1]=high;}}Ok(out)
    }
    fn magnitude_cmp(&self,other:&Self,words:usize)->Ordering{for k in(0..words).rev(){let order=self.digits[k].cmp(&other.digits[k]);if order!=Ordering::Equal{return order;}}Ordering::Equal}
    fn cmp(&self,other:&Self,words:usize)->Ordering{if self.negative!=other.negative{if self.negative{Ordering::Less}else{Ordering::Greater}}else{let order=self.magnitude_cmp(other,words);if self.negative{order.reverse()}else{order}}}
    fn zero(&self,words:usize)->bool{self.digits[..words].iter().all(|n|*n==0)}
    fn negate(mut self,words:usize)->Self{if !self.zero(words){self.negative=!self.negative;}self}
    fn add(self,other:Self,words:usize)->Result<Self>{
        let mut out=Self::ZERO;
        if self.negative==other.negative{out.negative=self.negative;let mut carry=0u128;for k in 0..words{let sum=u128::from(self.digits[k])+u128::from(other.digits[k])+carry;out.digits[k]=sum as u64;carry=sum>>64;}
            if carry!=0{return Err("E_NUMERIC: assignment exact arithmetic extent".into());}
        }else{
            let(larger,smaller)=if self.magnitude_cmp(&other,words)!=Ordering::Less{(self,other)}else{(other,self)};out.negative=larger.negative;let mut borrow=false;
            for k in 0..words{let(a,b1)=larger.digits[k].overflowing_sub(smaller.digits[k]);let(v,b2)=a.overflowing_sub(u64::from(borrow));out.digits[k]=v;borrow=b1||b2;}
            if borrow{return Err("E_INTERNAL: exact assignment subtraction".into());}
        }
        if out.zero(words){out.negative=false;}Ok(out)
    }
    fn sub(self,other:Self,words:usize)->Result<Self>{self.add(other.negate(words),words)}
    fn bit(&self,index:usize)->bool{index/64<WORDS&&self.digits[index/64]&(1u64<<(index%64))!=0}
    fn hex(&self,words:usize)->String{let mut out=String::new();for digit in self.digits[..words].iter().rev(){if out.is_empty(){if *digit!=0{out.push_str(&format!("{digit:x}"));}}else{out.push_str(&format!("{digit:016x}"));}}if out.is_empty(){out.push('0');}out}
    fn display(&self,origin:i32,words:usize)->Result<(f64,f64,f64)>{
        if self.negative{return Err("E_INTERNAL: negative nonnegative assignment total".into());}
        let Some(word)=(0..words).rev().find(|i|self.digits[*i]!=0)else{return Ok((0.,0.,0.))};
        let top=word*64+63-self.digits[word].leading_zeros()as usize;let power=i32::try_from(top)?.checked_add(origin).ok_or("E_NUMERIC: assignment total exponent")?;
        if power>1023{return Err("E_NUMERIC: assignment optimum is outside finite binary64 display range".into());}
        if power< -1022{
            let shift=u32::try_from(origin+1074)?;let bits=self.digits[0].checked_shl(shift).ok_or("E_NUMERIC: subnormal assignment extent")?;
            let value=f64::from_bits(bits);return Ok((value,value,value));
        }
        let mut mantissa=0u64;for k in 0..53{if top>=k&&self.bit(top-k){mantissa|=1u64<<(52-k);}}
        let shift=top.saturating_sub(52);let tail=(0..shift).any(|k|self.bit(k));let bits=((power+1023)as u64)<<52|(mantissa&((1u64<<52)-1));
        let lower=f64::from_bits(bits);let upper=if tail{f64::from_bits(bits+1)}else{lower};
        if !upper.is_finite(){return Err("E_NUMERIC: assignment optimum has no finite enclosing binary64 interval".into());}
        let round_up=shift!=0&&self.bit(shift-1)&&((0..shift-1).any(|k|self.bit(k))||mantissa&1!=0);
        Ok((if round_up{upper}else{lower},lower,upper))
    }
}
pub(crate) struct Requirements{pub memory:u64,pub work:u64,n:usize,m:usize,origin:i32,words:usize}
pub(crate) fn requirements(costs:&Value,b:&mut Budget<'_>)->Result<Requirements>{
    let rows=costs.as_array().ok_or("E_TYPE: rectangular assignment matrix")?;let n=rows.len();let m=rows.first().map_or(Ok(0),|row|row.as_array().map(Vec::len).ok_or("E_SHAPE: assignment row"))?;
    if n>m{return Err("E_INFEASIBLE: fewer assignment columns than rows".into());}
    let mut origin=i32::MAX;let mut highest=i32::MIN;
    for row in rows{b.check()?;let row=row.as_array().filter(|row|row.len()==m).ok_or("E_SHAPE: rectangular assignment matrix")?;
        for value in row{b.charge(1,0)?;if let Some(atom)=atom(value)?{if atom.mantissa!=0{origin=origin.min(atom.exponent);highest=highest.max(atom.exponent+63-atom.mantissa.leading_zeros()as i32);}}}}
    if origin==i32::MAX{origin=0;highest=0;}
    let extent=usize::try_from(highest-origin+1)?.checked_add((usize::BITS-n.max(1).leading_zeros())as usize).and_then(|n|n.checked_add(3)).ok_or("E_LIMIT: assignment potential extent")?;
    let words=extent.div_ceil(64).max(1);if words>WORDS{return Err("E_NUMERIC: exact assignment extent".into());}
    let cells=(n as u64).checked_mul(m as u64).ok_or("E_LIMIT: assignment matrix extent")?;
    let memory=cells.checked_mul(std::mem::size_of::<Option<Atom>>()as u64)
        .and_then(|v|v.checked_add(((n as u64)+1).checked_mul(std::mem::size_of::<Wide>()as u64)?))
        .and_then(|v|v.checked_add(((m as u64)+1).checked_mul((std::mem::size_of::<Wide>()+std::mem::size_of::<Option<Wide>>()+2*std::mem::size_of::<usize>()+1)as u64)?))
        .and_then(|v|v.checked_add((n as u64).checked_mul(std::mem::size_of::<usize>()as u64)?)).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: assignment memory")?;
    // Wide values are fixed arrays. Charge their copies/initialization as well
    // as active-word arithmetic, including when every cost is a small integer.
    let edge_work=(words as u64).checked_mul(24).and_then(|v|v.checked_add((WORDS as u64)*16)).ok_or("E_LIMIT: exact arithmetic work")?;
    let work=cells.checked_mul(n as u64).and_then(|v|v.checked_add(cells.checked_mul(2)?)).and_then(|v|v.checked_mul(edge_work)).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: assignment work")?;
    Ok(Requirements{memory,work,n,m,origin,words})
}
pub(crate) struct Assignment{pub columns:Vec<usize>,pub cost:f64,pub lower:f64,pub upper:f64,pub mantissa:String,pub exponent:i32}
pub(crate) fn solve(costs:&Value,r:&Requirements,b:&Budget<'_>)->Result<Assignment>{
    let(n,m,words)=(r.n,r.m,r.words);let rows=costs.as_array().ok_or("E_TYPE: assignment matrix")?;
    let mut cost=Vec::with_capacity(n.checked_mul(m).ok_or("E_LIMIT: assignment cells")?);
    for row in rows{b.check()?;for value in row.as_array().ok_or("E_SHAPE: assignment row")?{cost.push(atom(value)?);}}
    let mut u=vec![Wide::ZERO;n+1];let mut v=vec![Wide::ZERO;m+1];let mut p=vec![0usize;m+1];let mut way=vec![0usize;m+1];
    let mut minimum=vec![None::<Wide>;m+1];let mut used=vec![false;m+1];
    for i in 1..=n{b.check()?;p[0]=i;let mut j0=0;minimum.fill(None);used.fill(false);way.fill(0);
        loop{b.check()?;used[j0]=true;let i0=p[j0];let mut delta=None::<Wide>;let mut j1=0;
            for j in 1..=m{if j%1024==0{b.check()?;}if used[j]{continue;}
                if let Some(atom)=cost[(i0-1)*m+j-1]{let current=Wide::from_atom(atom,r.origin)?.sub(u[i0],words)?.sub(v[j],words)?;
                    if minimum[j].is_none_or(|old|current.cmp(&old,words)==Ordering::Less){minimum[j]=Some(current);way[j]=j0;}}
                if let Some(value)=minimum[j]{if delta.is_none_or(|old|value.cmp(&old,words)==Ordering::Less){delta=Some(value);j1=j;}}
            }
            let delta=delta.ok_or("E_INFEASIBLE: forbidden edges prevent a complete assignment")?;
            if delta.negative{return Err("E_INTERNAL: exact assignment dual lost feasibility".into());}
            for j in 0..=m{if used[j]{u[p[j]]=u[p[j]].add(delta,words)?;v[j]=v[j].sub(delta,words)?;}else if let Some(value)=minimum[j]{minimum[j]=Some(value.sub(delta,words)?);}}
            j0=j1;if p[j0]==0{break;}
        }
        loop{let previous=way[j0];p[j0]=p[previous];j0=previous;if j0==0{break;}}
    }
    let mut columns=vec![usize::MAX;n];for j in 1..=m{if p[j]!=0{columns[p[j]-1]=j-1;}}
    let mut total=Wide::ZERO;
    for i in 0..n{b.check()?;let selected=*columns.get(i).filter(|column|**column<m).ok_or("E_INTEGRITY: incomplete exact assignment")?;
        let atom=cost[i*m+selected].ok_or("E_INTEGRITY: assigned forbidden edge")?;let selected_cost=Wide::from_atom(atom,r.origin)?;total=total.add(selected_cost,words)?;
        if !selected_cost.sub(u[i+1],words)?.sub(v[selected+1],words)?.zero(words){return Err("E_INTEGRITY: exact assignment complementary slackness".into());}
        for j in 0..m{if j%1024==0{b.check()?;}if let Some(atom)=cost[i*m+j]{if Wide::from_atom(atom,r.origin)?.sub(u[i+1],words)?.sub(v[j+1],words)?.negative{return Err("E_INTEGRITY: exact assignment dual feasibility".into());}}}
    }
    for j in 1..=m{if p[j]==0&&!v[j].zero(words){return Err("E_INTEGRITY: unmatched assignment column potential".into());}}
    let(cost,lower,upper)=total.display(r.origin,words)?;
    Ok(Assignment{columns,cost,lower,upper,mantissa:total.hex(words),exponent:r.origin})
}

/// Generic exact reduction over the numbers supplied by a file. No semantic
/// factor, matching policy, tolerance or incumbent rule is supplied by the host.
pub(crate) struct SumRequirements{pub memory:u64,pub work:u64,origin:i32,words:usize}
pub(crate) fn sum_requirements(left:&Value,right:Option<&Value>,b:&mut Budget<'_>)->Result<SumRequirements>{
    let mut origin=i32::MAX;let mut highest=i32::MIN;let mut count=0u64;
    for array in std::iter::once(left).chain(right){
        let values=array.as_array().ok_or("E_TYPE: exact sum requires a numeric array")?;
        count=count.checked_add(values.len()as u64).ok_or("E_LIMIT: exact sum operand count")?;
        for value in values{b.charge(1,0)?;let(_,atom)=signed_atom(value)?;
            if atom.mantissa!=0{origin=origin.min(atom.exponent);highest=highest.max(atom.exponent+63-atom.mantissa.leading_zeros()as i32);}}
    }
    if origin==i32::MAX{origin=0;highest=0;}
    let extent=usize::try_from(highest-origin+1)?.checked_add((u64::BITS-count.max(1).leading_zeros())as usize)
        .and_then(|n|n.checked_add(2)).ok_or("E_LIMIT: exact sum integer extent")?;
    let words=extent.div_ceil(64).max(1);if words>WORDS{return Err("E_NUMERIC: exact sum integer extent".into());}
    let per_value=(WORDS as u64).checked_mul(8).and_then(|n|n.checked_add((words as u64).checked_mul(8)?)).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: exact sum work")?;
    let work=count.checked_mul(per_value).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: exact sum work")?;
    let memory=(std::mem::size_of::<Wide>()as u64).checked_mul(16).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: exact sum memory")?;
    Ok(SumRequirements{memory,work,origin,words})
}
fn sum(values:&Value,r:&SumRequirements,b:&Budget<'_>)->Result<Wide>{
    b.check()?;let mut total=Wide::ZERO;
    for(index,value)in values.as_array().ok_or("E_TYPE: exact sum numeric array")?.iter().enumerate(){
        if index%1024==0{b.check()?;}let(negative,atom)=signed_atom(value)?;
        let value=Wide::from_atom(atom,r.origin)?;total=total.add(if negative{value.negate(r.words)}else{value},r.words)?;
    }
    b.check()?;Ok(total)
}
pub(crate) struct Sum{pub value:f64,pub lower:f64,pub upper:f64,pub negative:bool,pub mantissa:String,pub exponent:i32}
pub(crate) fn sum_display(values:&Value,r:&SumRequirements,b:&Budget<'_>)->Result<Sum>{
    let total=sum(values,r,b)?;let magnitude=if total.negative{total.negate(r.words)}else{total};
    let(value,lower,upper)=magnitude.display(r.origin,r.words)?;
    let(value,lower,upper)=if total.negative{(-value,-upper,-lower)}else{(value,lower,upper)};
    Ok(Sum{value,lower,upper,negative:total.negative,mantissa:total.hex(r.words),exponent:r.origin})
}
/// A short binary64 reduction with the same exact display rounding as
/// numeric.sum. Native callers admit this fixed stack scratch and work.
pub(crate) fn sum_three_display(values:[f64;3])->Result<f64>{
    let mut atoms=[(false,Atom{mantissa:0,exponent:0});3];
    let mut origin=i32::MAX;
    let mut highest=i32::MIN;
    for (atom,value) in atoms.iter_mut().zip(values){
        *atom=signed_atom(&Value::from(value))?;
        let n=atom.1;
        if n.mantissa!=0{
            origin=origin.min(n.exponent);
            highest=highest.max(n.exponent+63-n.mantissa.leading_zeros()as i32);
        }
    }
    if origin==i32::MAX{return Ok(0.);}
    let words=(usize::try_from(highest-origin+1)?+4).div_ceil(64).max(1);
    if words>WORDS{return Err("E_NUMERIC: exact binary64 triple extent".into());}
    let mut accum=Wide::ZERO;
    for(negative,atom) in atoms{
        let term=Wide::from_atom(atom,origin)?;
        accum=accum.add(if negative{term.negate(words)}else{term},words)?;
    }
    let magnitude=if accum.negative{accum.negate(words)}else{accum};
    let (value,_,_)=magnitude.display(origin,words)?;
    Ok(if accum.negative{-value}else{value})
}
pub(crate) fn compare_sums(left:&Value,right:&Value,r:&SumRequirements,b:&Budget<'_>)->Result<i32>{
    // Comparison never rounds through binary64 and remains available even if
    // a mathematically finite sum exceeds the binary64 display range.
    Ok(match sum(left,r,b)?.cmp(&sum(right,r,b)?,r.words){Ordering::Less=>-1,Ordering::Equal=>0,Ordering::Greater=>1})
}
