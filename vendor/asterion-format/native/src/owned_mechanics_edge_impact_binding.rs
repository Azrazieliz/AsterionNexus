//! Exact source-bound normal and contact point for a transient edge/edge
//! impact. This is not a permanent pair exemption or a friction law.
use super::{affine_impact::dyadic_scaled,bytes,copy,real,size,Budget,Result,Value};
use num_bigint::{BigInt,Sign};
use serde_json::json;
use std::sync::atomic::AtomicBool;

pub(super) const MOVING_EDGE_NORMAL:&str="oriented-generated-moving-edge-cross";
pub(super) type Corners<'a>=[[&'a [Value];3];2];
type Triangle=[[f64;3];3];
type IntegerPoint=[BigInt;3];

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(super) struct EdgeBinding{pub starts:[usize;2],pub sign:i8}
impl EdgeBinding{
    pub fn from_source(binding:&Value)->Result<Option<Self>>{
        if binding["normal"]!=MOVING_EDGE_NORMAL{return Ok(None);}
        let [a,z]=[size(&binding["firstEdgeStart"])?,size(&binding["secondEdgeStart"])?];
        let sign=binding["orientation"].as_i64().filter(|v|matches!(*v,-1|1))
            .ok_or("E_BINDING: original moving edge’s signed orientation")?;
        if a>=3||z>=3{return Err("E_BINDING: cyclic original moving face edge extent".into());}
        Ok(Some(Self{starts:[a,z],sign:i8::try_from(sign)?}))
    }
    pub fn weights_fit(self,rows:[[f64;3];2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
        for (start,w) in self.starts.into_iter().zip(rows){
            if w[(start+2)%3]!=0.||w[start]<=0.||w[(start+1)%3]<=0.||
                crate::native_geometry::exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{
                return Ok(false);
            }
        }
        Ok(true)
    }
}
pub(super) fn authorized(program:&Value)->bool{
    program["continuous"]["automaticFiniteFaceFeatures"]["maximumEdgePairs"].as_u64().is_some_and(|v|v>0&&v<=36_864)&&
        program["continuous"]["allowVariableContactNormalization"]==true&&program["warmStart"]!=true
}
pub(super) const TANGENT_FRAME:&str="asterion.original-moving-edge-impulse-tangent-frame/1";
pub(super) fn coulomb_authorized(program:&Value)->bool{
    authorized(program)&&program["continuous"]["automaticFiniteFaceFeatures"]["allowCoulombMovingEdgeImpacts"]==true
}
pub(super) fn transient(boundary:&Value,program:&Value)->bool{
    let law=&boundary["friction"];
    authorized(program)&&law["geometryBinding"]["normal"]==MOVING_EDGE_NORMAL&&
        (law["coefficient"].as_f64()==Some(0.)||
            coulomb_authorized(program)&&law["coefficient"].as_f64().is_some_and(|v|v>0.)
            &&law["frame"]["schema"]==TANGENT_FRAME)
}

fn term(op:&str,args:Vec<Value>,b:&mut Budget)->Result<Value>{
    b.reserve(bytes(args.capacity(),std::mem::size_of::<Value>())?.checked_add(512).ok_or("E_LIMIT: moving edge source term")?)?;
    Ok(json!({"op":op,"args":args}))
}
fn direction(source:[&[Value];3],edge:usize,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let end=copy(&source[(edge+1)%3][axis],b,c)?;
    let start=copy(&source[edge][axis],b,c)?;
    term("sub",vec![end,start],b)
}
fn raw(corners:Corners<'_>,binding:EdgeBinding,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut cross=Vec::new();cross.try_reserve_exact(3)?;
    for k in 0..3{
        let i=(k+1)%3;let j=(k+2)%3;
        let a=direction(corners[0],binding.starts[0],i,b,c)?;
        let z=direction(corners[1],binding.starts[1],j,b,c)?;
        let first=term("mul",vec![a,z],b)?;
        let a=direction(corners[0],binding.starts[0],j,b,c)?;
        let z=direction(corners[1],binding.starts[1],i,b,c)?;
        let second=term("mul",vec![a,z],b)?;
        let cross_component=term("sub",vec![first,second],b)?;
        cross.push(if binding.sign>0{cross_component}else{term("neg",vec![cross_component],b)?});
    }
    Ok(cross)
}

pub(super) fn crossing_polynomial_source(corners:Corners<'_>,starts:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let normal=raw(corners,EdgeBinding{starts,sign:1},b,c)?;
    let mut scalar=Vec::new();scalar.try_reserve_exact(3)?;
    for (k,one) in normal.into_iter().enumerate(){
        let a=copy(&corners[0][starts[0]][k],b,c)?;
        let z=copy(&corners[1][starts[1]][k],b,c)?;
        let relative=term("sub",vec![a,z],b)?;
        scalar.push(term("mul",vec![one,relative],b)?);
    }
    term("add",scalar,b)
}
pub(super) fn normalized(corners:Corners<'_>,binding:EdgeBinding,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let normal=raw(corners,binding,b,c)?;
    let mut powers=Vec::new();powers.try_reserve_exact(3)?;
    for component in &normal{
        let a=copy(component,b,c)?;let z=copy(component,b,c)?;
        powers.push(term("mul",vec![a,z],b)?);
    }
    let norm2=term("add",powers,b)?;
    let norm=term("sqrt",vec![norm2],b)?;
    let mut ratios=Vec::new();ratios.try_reserve_exact(3)?;
    for component in normal{
        let divisor=copy(&norm,b,c)?;
        ratios.push(term("div",vec![component,divisor],b)?);
    }
    Ok(Value::Array(ratios))
}
pub(super) fn unit_axes(raw:Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    b.reserve(bytes(raw.len(),1024)?)?;
    let mut squares=Vec::new();squares.try_reserve_exact(raw.len())?;
    for component in &raw{
        let a=copy(component,b,c)?;let z=copy(component,b,c)?;
        squares.push(term("mul",vec![a,z],b)?);
    }
    let sum=term("add",squares,b)?;let norm=term("sqrt",vec![sum],b)?;
    let mut unit=Vec::new();unit.try_reserve_exact(raw.len())?;
    for component in raw{
        let magnitude=copy(&norm,b,c)?;unit.push(term("div",vec![component,magnitude],b)?);
    }
    Ok(unit)
}
/// A rebound source frame may use any admitted physical source edge, but
/// the second tangent is always the actual normal crossed with the first.
pub(super) fn tangent_frame(edge_source:[&[Value];3],edge_index:usize,normal:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(8192)?;
    let mut edge=Vec::new();edge.try_reserve_exact(3)?;
    for axis in 0..3{edge.push(direction(edge_source,edge_index,axis,b,c)?);}
    let first=unit_axes(edge,b,c)?;
    let norm=normal.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual original support normal axes")?;
    let mut second=Vec::new();second.try_reserve_exact(3)?;
    for k in 0..3{
        let i=(k+1)%3;let j=(k+2)%3;
        let ni=copy(&norm[i],b,c)?;let tj=copy(&first[j],b,c)?;
        let nj=copy(&norm[j],b,c)?;let ti=copy(&first[i],b,c)?;
        let a=term("mul",vec![ni,tj],b)?;let z=term("mul",vec![nj,ti],b)?;
        second.push(term("sub",vec![a,z],b)?);
    }
    Ok(json!([first,second]))
}
/// Actual oriented crossing tangent frame derived from the exact endpoints.
pub(super) fn tangents(corners:Corners<'_>,binding:EdgeBinding,normal:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    tangent_frame(corners[0],binding.starts[0],normal,b,c)
}
pub(super) fn verifies_tangents(law:&Value,corners:Corners<'_>,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(binding)=EdgeBinding::from_source(geometry)?else{return Ok(false);};
    let frame=&law["frame"];
    if frame["schema"]!=TANGENT_FRAME||frame.as_object().is_none_or(|v|v.len()!=2)||
        frame["transport"]!="project-material-slip-only-at-exact-original-crossing"||
        law["basis"]!="orthonormal-material-displacement"||law["unit"]!="m"||real(&law["compliance"])?!=0.{
        return Ok(false);
    }
    b.with_live_scope(|b|{
        let expected=tangents(corners,binding,&law["normalVector"],b,c)?;
        let work=super::held(&expected,b,c)?.checked_add(super::held(&law["basisVectors"],b,c)?)
            .ok_or("E_LIMIT: exact original edge tangent proof extent")?;
        b.charge(work,c)?;
        Ok(expected==law["basisVectors"])
    })
}

pub(super) fn verifies_normal(geometry:&Value,corners:Corners<'_>,weights:[[f64;3];2],actual:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(binding)=EdgeBinding::from_source(geometry)?else{return Ok(false);};
    if !binding.weights_fit(weights,b,c)?{return Ok(false);}
    b.with_live_scope(|b|{
        let expected=normalized(corners,binding,b,c)?;
        let work=super::held(actual,b,c)?.checked_add(super::held(&expected,b,c)?)
            .ok_or("E_LIMIT: original moving edge expression comparison")?;
        b.charge(work,c)?;
        Ok(&expected==actual)
    })
}

fn subtract(a:&IntegerPoint,z:&IntegerPoint)->IntegerPoint{
    std::array::from_fn(|i|&a[i]-&z[i])
}
fn cross(a:&IntegerPoint,z:&IntegerPoint)->IntegerPoint{
    std::array::from_fn(|axis|{let i=(axis+1)%3;let j=(axis+2)%3;
        &a[i]*&z[j]-&a[j]*&z[i]})
}
fn dot(a:&IntegerPoint,z:&IntegerPoint)->BigInt{a.iter().zip(z).map(|(x,y)|x*y).sum()}
fn ratio(numerator:BigInt,denominator:&BigInt,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let (a,z)=if denominator.sign()==Sign::Minus{(-numerator,-denominator)}
        else{(numerator,denominator.clone())};
    if a.sign()!=Sign::Plus||a>=z{return Ok(None);}
    let (mut x,mut y)=(a.clone(),z.clone());
    while y.sign()!=Sign::NoSign{b.charge(768,c)?;let r=&x%&y;x=y;y=r;}
    let n=&a/&x;let d=&z/x;
    let exponent=d.bits().checked_sub(1).ok_or("E_INVARIANT: positive exact edge parameter divisor")?;
    if exponent>1074||n.bits()>53||d!=(BigInt::from(1u8)<<usize::try_from(exponent)?){
        return Err("E_UNIDENTIFIED: original strict interior crossing needs nonrepresentable edge weights".into());
    }
    let scale=if exponent<=1022{f64::from_bits((1023-exponent)<<52)}
        else{f64::from_bits(1u64<<(1074-exponent))};
    let value=n.to_string().parse::<u64>()? as f64*scale;
    let common=BigInt::from(1u8)<<1074usize;
    if !(0.<value&&value<1.)||dyadic_scaled(value)*&z!=&a*&common||
        dyadic_scaled(1.-value)+dyadic_scaled(value)!=common{
        return Err("E_UNIDENTIFIED: finite edge material partition is not exactly representable".into());
    }
    Ok(Some(value))
}

#[derive(Clone,Copy)]
pub(super) struct Witness{
    pub binding:EdgeBinding,
    pub weights:[[f64;3];2],
}
pub(super) fn exact_witness(first:Triangle,second:Triangle,starts:[usize;2],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Witness>>{
    exact_witness_with_orientation(first,second,starts,None,b,c)
}
pub(super) fn exact_witness_with_orientation(first:Triangle,second:Triangle,starts:[usize;2],wanted:Option<i8>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Witness>>{
    if starts.into_iter().any(|i|i>=3){return Err("E_BINDING: actual finite moving edge start".into());}
    b.with_live_scope(|b|{
        b.reserve(131072)?;b.charge(24576,c)?;
        let [a,z]=[first,second].map(|face|face.map(|p|p.map(dyadic_scaled)));
        let [i,j]=starts;
        let e=subtract(&a[(i+1)%3],&a[i]);let f=subtract(&z[(j+1)%3],&z[j]);
        let r=subtract(&z[j],&a[i]);let orthogonal=cross(&e,&f);
        let Some(k)=(0..3).filter(|&axis|orthogonal[axis].sign()!=Sign::NoSign)
            .max_by_key(|&axis|orthogonal[axis].bits())else{return Ok(None);};
        if dot(&orthogonal,&r).sign()!=Sign::NoSign{return Ok(None);}
        let one=dot(&orthogonal,&subtract(&a[(i+2)%3],&a[i])).sign();
        let two=dot(&orthogonal,&subtract(&z[(j+2)%3],&z[j])).sign();
        let sign=match (one,two){
            (Sign::Plus,Sign::Minus)=>1,
            (Sign::Minus,Sign::Plus)=>-1,
            _=>return Ok(None),
        };
        if wanted.is_some_and(|wanted|wanted!=sign){return Ok(None);}
        let t=cross(&r,&f)[k].clone();let u=cross(&r,&e)[k].clone();
        let strict=|v:&BigInt|if orthogonal[k].sign()==Sign::Plus{v.sign()==Sign::Plus&&v<&orthogonal[k]}
            else{v.sign()==Sign::Minus&&v>&orthogonal[k]};
        if !strict(&t)||!strict(&u){return Ok(None);}
        let Some(t)=ratio(t,&orthogonal[k],b,c)?else{return Ok(None);};
        let Some(u)=ratio(u,&orthogonal[k],b,c)?else{return Ok(None);};
        let mut weights=[[0.;3];2];
        for (row,start,v) in [(0,i,t),(1,j,u)]{
            weights[row][start]=1.-v;weights[row][(start+1)%3]=v;
        }
        let [left,right]=weights;
        let coefficients=[left[0],left[1],left[2],-right[0],-right[1],-right[2]];
        for k in 0..3{
            let parts=[first[0][k],first[1][k],first[2][k],second[0][k],second[1][k],second[2][k]];
            if crate::native_geometry::exact_affine_enclosure(&coefficients,&parts,0.,b,c)?!=[0.,0.]{
                return Err("E_INVARIANT: exact edge line solution does not match actual finite material incidence".into());
            }
        }
        Ok(Some(Witness{binding:EdgeBinding{starts,sign},weights}))
    })
}
