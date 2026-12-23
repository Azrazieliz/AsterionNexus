//! Homogeneous rational vertices and exact metric planes for bounded
//! constructive geometry. Intermediate non-dyadic crossings retain
//! integer coordinates until an explicitly qualified presentation.
use super::{exponent,Arithmetic,Budget,Point,Triangle,Result,EXACT_SCRATCH};
use num_bigint::{BigInt,Sign};
use serde_json::{json,Value};
use std::{cmp::Ordering,sync::atomic::AtomicBool};
#[derive(Clone,PartialEq,Eq,PartialOrd,Ord)]
pub(crate) struct RationalVertex{numerators:[BigInt;3],denominator:BigInt}
#[derive(Clone,PartialEq,Eq,PartialOrd,Ord)]
pub(crate) struct RationalPlane{normal:[BigInt;3],offset:BigInt}
fn abs(value:&BigInt)->BigInt{if value.sign()==Sign::Minus{-value}else{value.clone()}}
fn order(value:&BigInt)->Ordering{match value.sign(){
    Sign::Minus=>Ordering::Less,Sign::Plus=>Ordering::Greater,Sign::NoSign=>Ordering::Equal,
}}
fn gcd(first:&BigInt,second:&BigInt,a:&mut Arithmetic<'_>)->Result<BigInt>{
    let mut x=abs(first);let mut z=abs(second);
    while z.sign()!=Sign::NoSign{
        a.work(x.bits().div_ceil(32).max(1).checked_mul(z.bits().div_ceil(32).max(1))
            .and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: exact rational vertex reduction work")?)?;
        let rem=x%&z;x=z;z=rem;
    }
    Ok(x)
}
fn reduced(mut values:[BigInt;3],mut scalar:BigInt,a:&mut Arithmetic<'_>)->Result<([BigInt;3],BigInt)>{
    let mut common=abs(&scalar);
    for value in &values{
        common=gcd(&common,value,a)?;
        if common==BigInt::from(1u8){break;}
    }
    if common==BigInt::from(1u8){return Ok((values,scalar));}
    if common.sign()==Sign::NoSign{return Err("E_NUMERIC: zero homogeneous actual geometry authority".into());}
    for v in values.iter_mut().chain([&mut scalar]){
        a.work(v.bits().div_ceil(32).max(1).checked_mul(common.bits().div_ceil(32).max(1))
            .and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: rational geometry normalization")?)?;
        *v/= &common;
    }
    Ok((values,scalar))
}
fn work<T>(b:&mut Budget,c:&AtomicBool,f:impl FnOnce(&mut Arithmetic<'_>)->Result<T>)->Result<T>{
    b.reserve(EXACT_SCRATCH)?;
    let result=f(&mut Arithmetic{budget:b,cancel:c});
    b.release(EXACT_SCRATCH);result
}
/// Independent exact dyadic mass, centre and body inertia of positive
/// material mass sites. Verify the total and centre algebraically, then
/// retain a directed physical mass tensor without rounding its products.
pub(crate) fn exact_calibrated_mass_tensor(sites:&[(Point,f64)],centre:Point,total:f64,
    b:&mut Budget,c:&AtomicBool)->Result<[[[f64;2];3];3]>{
    if sites.is_empty()||!total.is_finite()||total<=0.||centre.iter().any(|v|!v.is_finite())||
        sites.iter().any(|(p,m)|!m.is_finite()||*m<=0.||p.iter().any(|v|!v.is_finite())){
        return Err("E_TYPE: finite positive original material mass sites and reference centre".into());
    }
    work(b,c,|m|{
        let pe=exponent(sites.iter().flat_map(|(p,_)|p.iter().copied()).chain(centre).chain([1.]));
        let me=exponent(sites.iter().map(|(_,m)|*m).chain([total,1.]));
        let centre=m.vector(centre,pe)?;
        let mut count=BigInt::from(0u8);
        let mut first=std::array::from_fn::<_,3,_>(|_|BigInt::from(0u8));
        let mut second=std::array::from_fn::<_,3,_>(|_|std::array::from_fn::<_,3,_>(|_|BigInt::from(0u8)));
        for &(p,w) in sites{
            m.work(96)?;
            let w=m.scaled(w,me)?;count=m.add(&count,&w)?;
            let p=m.vector(p,pe)?;
            let arm=[m.sub(&p[0],&centre[0])?,m.sub(&p[1],&centre[1])?,m.sub(&p[2],&centre[2])?];
            let weighted=[m.mul(&w,&arm[0])?,m.mul(&w,&arm[1])?,m.mul(&w,&arm[2])?];
            for i in 0..3{
                first[i]=m.add(&first[i],&weighted[i])?;
                for j in i..3{
                    let amount=m.mul(&weighted[i],&arm[j])?;
                    second[i][j]=m.add(&second[i][j],&amount)?;
                }
            }
        }
        if count!=m.scaled(total,me)?||first.iter().any(|v|v.sign()!=Sign::NoSign){
            return Err("E_EVIDENCE: original exact material mass or centre of mass does not match signed body".into());
        }
        let exponent=pe.checked_mul(2).and_then(|i|i.checked_add(me)).ok_or("E_LIMIT: exact original calibrated tensor scale")?;
        let denominator=m.shift(&BigInt::from(1u8),exponent.unsigned_abs()as usize)?;
        let mut tensor=[[[0.;2];3];3];
        for i in 0..3{
            let diagonal=m.add(&second[(i+1)%3][(i+1)%3],&second[(i+2)%3][(i+2)%3])?;
            tensor[i][i]=m.display(&diagonal,&denominator)?.bounds();
            for j in i+1..3{
                let opposite=m.sub(&BigInt::from(0u8),&second[i][j])?;
                tensor[i][j]=m.display(&opposite,&denominator)?.bounds();
                tensor[j][i]=tensor[i][j];
            }
        }
        Ok(tensor)
    })
}
/// Twice the oriented projected area with an actual homogeneous
/// denominator. All input coordinates remain exact rationals.
fn projected_det(row:[&RationalVertex;3],axis:usize,m:&mut Arithmetic<'_>)->Result<(BigInt,BigInt)>{
    let (i,j)=((axis+1)%3,(axis+2)%3);
    let [x,y,z]=row;
    let det=|x:&RationalVertex,y:&RationalVertex,m:&mut Arithmetic<'_>|->Result<BigInt>{
        let one=m.mul(&x.numerators[i],&y.numerators[j])?;
        let two=m.mul(&x.numerators[j],&y.numerators[i])?;
        m.sub(&one,&two)
    };
    let xy=det(x,y,m)?;let yz=det(y,z,m)?;let zx=det(z,x,m)?;
    let a=m.mul(&xy,&z.denominator)?;let t=m.mul(&yz,&x.denominator)?;let u=m.mul(&zx,&y.denominator)?;
    let sum=m.add(&a,&t)?;let numerator=m.add(&sum,&u)?;
    let denominator=m.mul(&x.denominator,&y.denominator)?;
    Ok((numerator,m.mul(&denominator,&z.denominator)?))
}
impl RationalVertex{
    fn with(values:[BigInt;3],denominator:BigInt,a:&mut Arithmetic<'_>)->Result<Self>{
        if denominator.sign()!=Sign::Plus{return Err("E_NUMERIC: positive exact spatial vertex denominator".into());}
        let (numerators,denominator)=reduced(values,denominator,a)?;
        Ok(Self{numerators,denominator})
    }
    pub(crate) fn from_binary64(point:Point,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if point.into_iter().any(|v|!v.is_finite()){return Err("E_TYPE: finite original rational geometry point".into());}
        work(b,c,|a|{
            let e=exponent(point.into_iter().chain([1.]));
            Self::with(a.vector(point,e)?,a.shift(&BigInt::from(1u8),e.unsigned_abs()as usize)?,a)
        })
    }
    /// Rigid right-handed axial rotation through exact stereographic
    /// parameter u = tan(theta/2). The homogeneous coordinates preserve
    /// unit-circle rigidity and topology; no rounded vertex decides a
    /// pressure-bearing cell or contact side.
    pub(crate) fn yaw_binary64(point:Point,pivot:Point,axis:usize,u:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if axis>=3||!u.is_finite()||point.iter().chain(&pivot).any(|x|!x.is_finite()){
            return Err("E_TYPE: finite original rigid yaw coordinate, pivot and parameter".into());
        }
        if u==0.{return Self::from_binary64(point,b,c);}
        work(b,c,|m|{
            let pe=exponent(point.into_iter().chain(pivot).chain([1.]));
            let pu=exponent([u,1.].into_iter());
            let p=m.vector(point,pe)?;let o=m.vector(pivot,pe)?;
            let q=m.scaled(u,pu)?;let one=m.scaled(1.,pu)?;
            let one2=m.mul(&one,&one)?;let u2=m.mul(&q,&q)?;
            let scale=m.add(&one2,&u2)?;let co=m.sub(&one2,&u2)?;
            let s=m.mul(&q,&one)?;let si=m.add(&s,&s)?;
            let (i,j)=((axis+1)%3,(axis+2)%3);
            let d=m.sub(&p[i],&o[i])?;let k=m.sub(&p[j],&o[j])?;
            let a=m.mul(&co,&d)?;let z=m.mul(&si,&k)?;let i_rot=m.sub(&a,&z)?;
            let a=m.mul(&si,&d)?;let z=m.mul(&co,&k)?;let j_rot=m.add(&a,&z)?;
            let p_i=m.mul(&o[i],&scale)?;let p_j=m.mul(&o[j],&scale)?;
            let mut result=std::array::from_fn(|_|BigInt::from(0u8));
            result[i]=m.add(&p_i,&i_rot)?;result[j]=m.add(&p_j,&j_rot)?;
            result[axis]=m.mul(&p[axis],&scale)?;
            let denominator=m.shift(&scale,pe.unsigned_abs()as usize)?;
            Self::with(result,denominator,m)
        })
    }
    /// Full rigid proper rotation, using an exact rational quaternion
    /// proportional to (1,u). The denominator is 1+dot(u,u), so
    /// orthogonality is exact even when the displayed mesh is rounded.
    pub(crate) fn rigid_chart_binary64(point:Point,pivot:Point,u:Point,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if point.iter().chain(&pivot).chain(&u).any(|x|!x.is_finite()){
            return Err("E_TYPE: finite original rigid chart point, centre and rotation".into());
        }
        if u==[0.;3]{return Self::from_binary64(point,b,c);}
        work(b,c,|m|{
            let pe=exponent(point.into_iter().chain(pivot).chain([1.]));
            let ue=exponent(u.into_iter().chain([1.]));
            let p=m.vector(point,pe)?;let o=m.vector(pivot,pe)?;
            let q=m.vector(u,ue)?;let one=m.scaled(1.,ue)?;
            let q2=m.dot(&q,&q)?;let one2=m.mul(&one,&one)?;
            let denominator=m.add(&one2,&q2)?;let co=m.sub(&one2,&q2)?;
            let d=[m.sub(&p[0],&o[0])?,m.sub(&p[1],&o[1])?,m.sub(&p[2],&o[2])?];
            let dot=m.dot(&q,&d)?;
            let mut result=std::array::from_fn(|_|BigInt::from(0u8));
            for i in 0..3{
                let (j,k)=((i+1)%3,(i+2)%3);
                let a=m.mul(&q[j],&d[k])?;let z=m.mul(&q[k],&d[j])?;
                let cross=m.sub(&a,&z)?;
                let a=m.mul(&co,&d[i])?;let t=m.mul(&q[i],&dot)?;let w=m.mul(&one,&cross)?;
                let tmp=m.add(&t,&w)?;let plus=m.add(&tmp,&tmp)?;
                let off=m.mul(&denominator,&o[i])?;
                let sum=m.add(&off,&a)?;
                result[i]=m.add(&sum,&plus)?;
            }
            let denominator=m.shift(&denominator,pe.unsigned_abs()as usize)?;
            Self::with(result,denominator,m)
        })
    }
    /// Evaluate an exact material point without rounding its world coordinates.
    pub(crate) fn from_binary64_barycentric(triangle:Triangle,weights:Point,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if triangle.iter().flatten().any(|v|!v.is_finite())||
            weights.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v)){
            return Err("E_TYPE: finite nonnegative native material coordinates".into());
        }
        work(b,c,|m|{
            let we=exponent(weights.into_iter().chain([1.]));
            let w=m.vector(weights,we)?;let one=m.scaled(1.,we)?;
            let sum=m.add(&w[0],&w[1])?;
            if m.add(&sum,&w[2])?!=one{return Err("E_BINDING: exact source barycentric partition of unity".into());}
            let pe=exponent(triangle.into_iter().flatten().chain([1.]));
            let [x,y,z]=[m.vector(triangle[0],pe)?,m.vector(triangle[1],pe)?,m.vector(triangle[2],pe)?];
            let mut numerator=std::array::from_fn(|_|BigInt::from(0u8));
            for i in 0..3{numerator[i]=m.dot(&w,&[x[i].clone(),y[i].clone(),z[i].clone()])?;}
            let power=we.checked_add(pe).ok_or("E_LIMIT: exact material point scale")?;
            if power>0{return Err("E_INVARIANT: expected nonpositive native material scale".into());}
            let denominator=m.shift(&BigInt::from(1u8),power.unsigned_abs()as usize)?;
            Self::with(numerator,denominator,m)
        })
    }
    pub(crate) fn wire(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let bytes=self.resident_bytes()?.checked_mul(2).ok_or("E_LIMIT: retained canonical rational vertex encoding")?;
        b.charge(bytes.checked_mul(4).ok_or("E_LIMIT: retained rational encoding work")?,c)?;
        b.reserve(bytes)?;
        Ok(json!({"numerators":self.numerators.each_ref().map(|v|v.to_string()),"denominator":self.denominator.to_string()}))
    }
    pub(crate) fn read(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if value.as_object().is_none_or(|v|v.len()!=2){return Err("E_BINDING: actual retained rational source vertex fields".into());}
        let parse=|v:&Value,b:&mut Budget|->Result<BigInt>{
            let text=v.as_str().filter(|v|!v.is_empty()&&v.len()<=5000).ok_or("E_LIMIT: actual retained rational coordinate digits")?;
            let extent=u64::try_from(text.len())?;
            b.charge(extent.checked_mul(48).ok_or("E_LIMIT: retained exact vertex parsing work")?,c)?;
            b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: exact retained integer parsing memory")?)?;
            let number=BigInt::parse_bytes(text.as_bytes(),10).ok_or("E_BINDING: actual base-10 rational integer")?;
            if number.to_string()!=text{return Err("E_BINDING: retained exact integer spelling is not canonical".into());}
            Ok(number)
        };
        let p=value["numerators"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact three homogeneous vertex numerators")?;
        let numerators=[parse(&p[0],b)?,parse(&p[1],b)?,parse(&p[2],b)?];
        let denominator=parse(&value["denominator"],b)?;
        let normalized=work(b,c,|m|Self::with(numerators,denominator,m))?;
        if normalized.denominator.to_string()!=value["denominator"].as_str().unwrap_or("")||
            normalized.numerators.iter().zip(p).any(|(actual,prior)|prior.as_str().is_none_or(|v|actual.to_string()!=v)){
            return Err("E_BINDING: retained rational Character vertex was not canonically reduced".into());
        }
        Ok(normalized)
    }
    /// Compare exact rational material points against an admitted binary64
    /// coordinate tolerance. Subtract before rounding, including when the
    /// original point itself is not representable in binary64.
    pub(crate) fn within_coordinate_error(&self,other:&Self,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        if !tolerance.is_finite()||tolerance<0.{return Err("E_TYPE: finite nonnegative portable point tolerance".into());}
        if self==other{return Ok(true);}
        work(b,c,|m|{
            let denominator=m.mul(&self.denominator,&other.denominator)?;
            for axis in 0..3{
                let a=m.mul(&self.numerators[axis],&other.denominator)?;
                let z=m.mul(&other.numerators[axis],&self.denominator)?;
                let error=abs(&m.sub(&a,&z)?);
                if m.bound_compare(&error,&denominator,tolerance)?==Ordering::Greater{return Ok(false);}
            }
            Ok(true)
        })
    }
    pub(crate) fn axis_compare(&self,other:&Self,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
        if axis>=3{return Err("E_TYPE: argument of exact rational coordinate ordering".into());}
        work(b,c,|m|{
            let a=m.mul(&self.numerators[axis],&other.denominator)?;
            let z=m.mul(&other.numerators[axis],&self.denominator)?;
            m.compare(&a,&z)
        })
    }
    /// Directed physical area of the orthogonal projection, derived from
    /// exact homogeneous coordinates before any presentation conversion.
    pub(crate) fn projected_area_bounds(row:[&Self;3],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        if axis>=3{return Err("E_TYPE: actual exact projected geometry area axis".into());}
        work(b,c,|m|{
            let (twice,den)=projected_det(row,axis,m)?;
            let den=m.mul(&den,&BigInt::from(2u8))?;
            Ok(m.display(&abs(&twice),&den)?.bounds())
        })
    }
    pub(crate) fn exact_partition(source:[&Self;3],children:&[[&Self;3]],plane:&RationalPlane,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        if children.is_empty(){return Ok(false);}
        let axis=plane.dominant().0;
        work(b,c,|m|{
            let (outer,outer_den)=projected_det(source,axis,m)?;
            let sign=outer.sign();
            if sign==Sign::NoSign{return Ok(false);}
            for p in source{if plane.signed(p,m)?.sign()!=Sign::NoSign{return Ok(false);}}
            let mut total=BigInt::from(0);let mut scale=BigInt::from(1);
            for child in children{
                let (area,denominator)=projected_det(*child,axis,m)?;
                if area.sign()!=sign{return Ok(false);}
                for &corner in child{
                    if plane.signed(corner,m)?.sign()!=Sign::NoSign{return Ok(false);}
                    for i in 0..3{
                        let (area,_)=projected_det([source[i],source[(i+1)%3],corner],axis,m)?;
                        if area.sign()!=Sign::NoSign&&area.sign()!=sign{return Ok(false);}
                    }
                }
                let one=m.mul(&total,&denominator)?;let two=m.mul(&area,&scale)?;
                let numerator=m.add(&one,&two)?;let denominator=m.mul(&scale,&denominator)?;
                let common=gcd(&numerator,&denominator,m)?;
                total=numerator/&common;scale=denominator/common;
            }
            if m.mul(&total,&outer_den)?!=m.mul(&outer,&scale)?{return Ok(false);}
            // SAT on both actual oriented child domains excludes overlap
            // of their interiors. A shared boundary is not overlap.
            let separating=|a:[&Self;3],z:[&Self;3],m:&mut Arithmetic<'_>|->Result<bool>{
                for i in 0..3{
                    let mut outside=true;
                    for p in z{
                        let (side,_)=projected_det([a[i],a[(i+1)%3],p],axis,m)?;
                        if side.sign()==sign{outside=false;break;}
                    }
                    if outside{return Ok(true);}
                }
                Ok(false)
            };
            for (i,a) in children.iter().enumerate(){
                for z in &children[i+1..]{
                    m.work(16)?;
                    if !separating(*a,*z,m)?&&!separating(*z,*a,m)?{return Ok(false);}
                }
            }
            Ok(true)
        })
    }
    pub(crate) fn resident_bytes(&self)->Result<u64>{
        self.numerators.iter().chain([&self.denominator]).try_fold(192u64,|size,n|
            size.checked_add(n.bits().div_ceil(8).checked_mul(4).ok_or("E_LIMIT: retained rational geometry words")?)
                .ok_or_else(||"E_LIMIT: actual rational geometry value".into()))
    }
    pub(crate) fn presentation(&self,b:&mut Budget,c:&AtomicBool)->Result<(Point,[[f64;2];3])>{
        work(b,c,|a|{
            let mut point=[0.;3];let mut bounds=[[0.;2];3];
            for i in 0..3{
                let value=a.display(&self.numerators[i],&self.denominator)?;
                point[i]=value.value;bounds[i]=value.bounds();
            }
            Ok((point,bounds))
        })
    }
    pub(crate) fn cut(a:&Self,z:&Self,plane:&RationalPlane,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        work(b,c,|math|{
            let left=plane.signed(a,math)?;let right=plane.signed(z,math)?;
            if left.sign()==Sign::NoSign||right.sign()==Sign::NoSign||left.sign()==right.sign(){
                return Err("E_INVARIANT: an actual rational split must cross its exact plane".into());
            }
            let left=abs(&left);let right=abs(&right);
            let one=math.mul(&a.denominator,&right)?;let two=math.mul(&z.denominator,&left)?;
            let denominator=math.add(&one,&two)?;
            let mut result=std::array::from_fn(|_|BigInt::from(0u8));
            for i in 0..3{
                let one=math.mul(&a.numerators[i],&right)?;let two=math.mul(&z.numerators[i],&left)?;
                result[i]=math.add(&one,&two)?;
            }
            let point=Self::with(result,denominator,math)?;
            if plane.signed(&point,math)?.sign()!=Sign::NoSign{return Err("E_INVARIANT: exact rational crossing left the source plane".into());}
            Ok(point)
        })
    }
    pub(crate) fn barycentric(&self,triangle:[&Self;3],plane:&RationalPlane,b:&mut Budget,c:&AtomicBool)->Result<Option<[[f64;2];3]>>{
        let axis=plane.dominant().0;
        work(b,c,|m|{
            if plane.signed(self,m)?.sign()!=Sign::NoSign{return Ok(None);}
            let (area,scale)=projected_det(triangle,axis,m)?;
            if area.sign()==Sign::NoSign{return Err("E_GEOMETRY: actual rational donor triangle is degenerate".into());}
            let mut out=[[0.;2];3];
            for v in 0..3{
                let mut child=triangle;child[v]=self;
                let (area_child,scale_child)=projected_det(child,axis,m)?;
                if area_child.sign()!=Sign::NoSign&&area_child.sign()!=area.sign(){return Ok(None);}
                let top=m.mul(&abs(&area_child),&scale)?;
                let bottom=m.mul(&abs(&area),&scale_child)?;
                out[v]=m.display(&top,&bottom)?.bounds();
            }
            Ok(Some(out))
        })
    }
    pub(crate) fn orientation(a:&Self,z:&Self,q:&Self,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
        if axis>=3{return Err("E_TYPE: true rational planar projection axis".into());}
        work(b,c,|m|{
            let (i,j)=((axis+1)%3,(axis+2)%3);
            let diff=|p:&Self,k:usize,m:&mut Arithmetic<'_>|->Result<BigInt>{
                let x=m.mul(&p.numerators[k],&a.denominator)?;
                let y=m.mul(&a.numerators[k],&p.denominator)?;
                m.sub(&x,&y)
            };
            let (x,y)=(diff(z,i,m)?,diff(z,j,m)?);
            let (u,v)=(diff(q,i,m)?,diff(q,j,m)?);
            let one=m.mul(&x,&v)?;let two=m.mul(&y,&u)?;
            Ok(order(&m.sub(&one,&two)?))
        })
    }
}
impl RationalPlane{
    fn normalized(mut normal:[BigInt;3],mut offset:BigInt,a:&mut Arithmetic<'_>)->Result<Self>{
        let sign=normal.iter().find(|v|v.sign()!=Sign::NoSign).ok_or("E_GEOMETRY: exact source face plane has a zero normal")?.sign();
        if sign==Sign::Minus{normal=normal.map(|v|-v);offset=-offset;}
        let (normal,offset)=reduced(normal,offset,a)?;
        Ok(Self{normal,offset})
    }
    pub(crate) fn from_triangle(points:Triangle,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if points.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_TYPE: actual original triangles require finite exact vertex coordinates".into());
        }
        work(b,c,|m|{
            let e=exponent(points.into_iter().flatten().chain([1.]));
            let a=m.vector(points[0],e)?;let z=m.vector(points[1],e)?;let q=m.vector(points[2],e)?;
            let s=m.vector_sub(&z,&a)?;let t=m.vector_sub(&q,&a)?;
            let mut normal=m.cross(&s,&t)?;
            let offset=m.dot(&normal,&a)?;
            if e<0{for v in &mut normal{*v=m.shift(v,e.unsigned_abs()as usize)?;}}
            Self::normalized(normal,offset,m)
        })
    }
    pub(crate) fn edge_partition(&self,edge:[Point;2],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if edge.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_TYPE: finite actual original texture edge".into());
        }
        work(b,c,|m|{
            let e=exponent(edge.into_iter().flatten().chain([1.]));
            let a=m.vector(edge[0],e)?;let z=m.vector(edge[1],e)?;
            let between=m.vector_sub(&z,&a)?;
            let mut partition=m.cross(&self.normal,&between)?;
            let offset=m.dot(&partition,&a)?;
            if e<0{for x in &mut partition{*x=m.shift(x,e.unsigned_abs()as usize)?;}}
            Self::normalized(partition,offset,m)
        })
    }
    pub(crate) fn axis(axis:usize,level:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if axis>=3||!level.is_finite(){return Err("E_TYPE: actual finite enclosing plane index and level".into());}
        work(b,c,|m|{
            let e=exponent([level,1.].into_iter());
            let mut normal=std::array::from_fn(|_|BigInt::from(0u8));
            normal[axis]=m.scaled(1.,e)?;
            Self::normalized(normal,m.scaled(level,e)?,m)
        })
    }
    /// Rigid translation by a binary64 offset while retaining an
    /// exact reference-space clipping plane. In general 'level - shift'
    /// is not representable in binary64, even though both inputs are.
    pub(crate) fn axis_pullback(axis:usize,level:f64,shift:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if axis>=3||!level.is_finite()||!shift.is_finite(){return Err("E_TYPE: finite exact translated axis plane".into());}
        if shift==0.{return Self::axis(axis,level,b,c);}
        work(b,c,|m|{
            let e=exponent([level,shift,1.].into_iter());
            let mut normal=std::array::from_fn(|_|BigInt::from(0u8));
            normal[axis]=m.scaled(1.,e)?;
            let level=m.scaled(level,e)?;
            let shift=m.scaled(shift,e)?;
            Self::normalized(normal,m.sub(&level,&shift)?,m)
        })
    }
    fn signed(&self,p:&RationalVertex,a:&mut Arithmetic<'_>)->Result<BigInt>{
        let one=a.dot(&self.normal,&p.numerators)?;
        let two=a.mul(&self.offset,&p.denominator)?;
        a.sub(&one,&two)
    }
    pub(crate) fn side(&self,p:&RationalVertex,b:&mut Budget,c:&AtomicBool)->Result<Ordering>{
        work(b,c,|a|self.signed(p,a).map(|v|order(&v)))
    }
    pub(crate) fn resident_bytes(&self)->Result<u64>{
        self.normal.iter().chain([&self.offset]).try_fold(192u64,|size,n|
            size.checked_add(n.bits().div_ceil(8).checked_mul(4).ok_or("E_LIMIT: retained rational planes")?)
                .ok_or_else(||"E_LIMIT: actual rational plane value".into()))
    }
    pub(crate) fn dominant(&self)->(usize,bool){
        let axis=(0..3).max_by(|a,z|self.normal[*a].magnitude().cmp(self.normal[*z].magnitude())).unwrap_or(0);
        (axis,self.normal[axis].sign()==Sign::Plus)
    }
    pub(crate) fn presentation_normal(&self,b:&mut Budget,c:&AtomicBool)->Result<Point>{
        work(b,c,|a|{
            let axis=self.dominant().0;let scale=abs(&self.normal[axis]);let mut response=[0.;3];
            for (i,dst) in response.iter_mut().enumerate(){*dst=a.display(&self.normal[i],&scale)?.value;}
            Ok(response)
        })
    }
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn reopened_exact_rational_halves_prove_partition_and_reject_repeated_or_missing_area()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let p=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let plane=RationalPlane::from_triangle(p,&mut b,&c)?;
        let cut=RationalPlane::from_triangle([[0.,1.,0.],[1.,-2.,0.],[0.,1.,2.]],&mut b,&c)?;
        let a=RationalVertex::from_binary64(p[0],&mut b,&c)?;
        let z=RationalVertex::from_binary64(p[1],&mut b,&c)?;
        let q=RationalVertex::from_binary64(p[2],&mut b,&c)?;
        let intersection=RationalVertex::cut(&a,&z,&cut,&mut b,&c)?;
        let wire=intersection.wire(&mut b,&c)?;
        let read=RationalVertex::read(&wire,&mut b,&c)?;
        assert!(intersection==read);
        assert!(RationalVertex::exact_partition([&a,&z,&q],&[[&a,&read,&q],[&read,&z,&q]],&plane,&mut b,&c)?);
        assert!(!RationalVertex::exact_partition([&a,&z,&q],&[[&a,&read,&q],[&a,&read,&q]],&plane,&mut b,&c)?);
        let redundant=json!({"numerators":["2","0","0"],"denominator":"6"});
        assert!(RationalVertex::read(&redundant,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_planar_crossing_preserves_nondyadic_metric_coordinates_until_presentation()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let plane=RationalPlane::from_triangle([[1.,0.,0.],[0.25,2.25,0.],[1.,0.,2.]],&mut b,&c)?;
        let a=RationalVertex::from_binary64([0.,0.,1.],&mut b,&c)?;
        let z=RationalVertex::from_binary64([0.,4.,1.],&mut b,&c)?;
        let actual=RationalVertex::cut(&a,&z,&plane,&mut b,&c)?;
        assert_eq!(plane.side(&actual,&mut b,&c)?,Ordering::Equal);
        let (p,bounds)=actual.presentation(&mut b,&c)?;
        assert_eq!(p,[0.,3.,1.]);assert_eq!(bounds[1],[3.,3.]);
        let thirds=RationalPlane::from_triangle([[0.,1.,0.],[1.,-2.,0.],[0.,1.,2.]],&mut b,&c)?;
        let a=RationalVertex::from_binary64([0.,0.,1.],&mut b,&c)?;
        let z=RationalVertex::from_binary64([2.,0.,1.],&mut b,&c)?;
        let actual=RationalVertex::cut(&a,&z,&thirds,&mut b,&c)?;
        let backwards=RationalVertex::cut(&z,&a,&thirds,&mut b,&c)?;
        assert!(actual==backwards);
        assert_eq!(thirds.side(&actual,&mut b,&c)?,Ordering::Equal);
        let (p,bounds)=actual.presentation(&mut b,&c)?;
        assert_eq!(p[0],1./3.);
        assert!(bounds[0][0]<bounds[0][1]&&bounds[0][0]<=1./3.&&bounds[0][1]>=1./3.);
        Ok(())
    }
}
