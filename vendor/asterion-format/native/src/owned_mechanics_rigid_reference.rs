//! A common affine expression is not automatically a metric reference.
//! Certify actual orthogonal transforms (or their exact products) before
//! using rest-space triangle distances under broad 3D co-rotation.
use super::{literal,transform_args,AffineMatrix,Budget,Range,Result,Value};
use crate::native_geometry::exact_affine_enclosure;
use std::sync::atomic::AtomicBool;

fn same(a:&Value,z:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let bytes=crate::native_program::value_bytes(a,b.max_bytes,0)?;
    b.charge(bytes.div_ceil(4)+1,c)?;Ok(a==z)
}
fn scalar(v:&Value,value:f64)->Result<bool>{Ok(literal(v)?==Some(value))}
fn pair<'a>(expr:&'a Value,op:&str)->Option<&'a[Value]> {transform_args(expr,op,2)}
fn term_two<'a>(expr:&'a Value)->Result<Option<&'a Value>>{
    let Some(row)=pair(expr,"mul")else{return Ok(None);};
    Ok(scalar(&row[0],2.)?.then_some(&row[1]))
}
fn diagonal_pair(value:&Value)->Result<Option<[&Value;2]>>{
    let Some(row)=pair(value,"sub")else{return Ok(None);};
    if !scalar(&row[0],1.)?{return Ok(None);}
    let Some(mul)=term_two(&row[1])? else{return Ok(None);};
    let Some(sum)=pair(mul,"add")else{return Ok(None);};
    let (Some(a),Some(z))=(pair(&sum[0],"mul"),pair(&sum[1],"mul"))else{return Ok(None);};
    Ok(Some([&a[0],&z[0]]))
}
fn product(expr:&Value,x:&Value,y:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(args)=pair(expr,"mul")else{return Ok(false);};
    Ok(same(&args[0],x,b,c)?&&same(&args[1],y,b,c)?)
}
fn quaternion_matrix(matrix:AffineMatrix<'_>,eval:&mut dyn FnMut(&Value,&mut Budget)->Result<Range>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Optional exactly unit local scale. If scale is dynamic or only
    // approximately 1, the common determinant proof cannot carry metres.
    let mut m=matrix;
    let mut strip=true;
    for (i,row) in m.iter_mut().enumerate(){for (j,item) in row.iter_mut().enumerate(){
        let Some(args)=pair(matrix[i][j],"mul")else{strip=false;continue;};
        if scalar(&args[1],1.)?{*item=&args[0];}else{strip=false;}
    }}
    if !strip{m=matrix;}
    let (Some([y,z]),Some([x,_]))=(diagonal_pair(m[0][0])?,diagonal_pair(m[1][1])?)else{return Ok(false);};
    let Some(mix)=term_two(m[0][1])?else{return Ok(false);};
    let Some(difference)=pair(mix,"sub")else{return Ok(false);};
    let Some(zw)=pair(&difference[1],"mul")else{return Ok(false);};
    let w=&zw[1];
    let components=[x,y,z,w];
    for (k,(a0,a1)) in [(y,z),(x,z),(x,y)].into_iter().enumerate(){
        let Some(terms)=pair(m[k][k],"sub")else{return Ok(false);};
        if !scalar(&terms[0],1.)?{return Ok(false);}
        let Some(doubled)=term_two(&terms[1])?else{return Ok(false);};
        let Some(sum)=pair(doubled,"add")else{return Ok(false);};
        if !product(&sum[0],a0,a0,b,c)?||!product(&sum[1],a1,a1,b,c)?{return Ok(false);}
    }
    for (row,column,op,products) in [
        (0,1,"sub",[(x,y),(z,w)]),(0,2,"add",[(x,z),(y,w)]),
        (1,0,"add",[(x,y),(z,w)]),(1,2,"sub",[(y,z),(x,w)]),
        (2,0,"sub",[(x,z),(y,w)]),(2,1,"add",[(y,z),(x,w)]),
    ]{
        let Some(core)=term_two(m[row][column])?else{return Ok(false);};
        let Some(args)=pair(core,op)else{return Ok(false);};
        if !product(&args[0],products[0].0,products[0].1,b,c)?||!product(&args[1],products[1].0,products[1].1,b,c)?{
            return Ok(false);
        }
    }
    let Some(div)=pair(components[0],"div")else{return Ok(false);};
    let denominator=&div[1];
    let Some(root)=transform_args(denominator,"sqrt",1)else{return Ok(false);};
    let Some(sum)=transform_args(&root[0],"add",4)else{return Ok(false);};
    let mut norm=Range::exact(0.);
    for (i,coefficient) in components.into_iter().enumerate(){
        let Some(args)=pair(coefficient,"div")else{return Ok(false);};
        if !same(&args[1],denominator,b,c)?||!product(&sum[i],&args[0],&args[0],b,c)?{return Ok(false);}
        norm=norm.add(eval(&args[0],b)?.square());
    }
    Ok(norm.defined&&norm.low>0.)
}

fn unit_axes(matrix:AffineMatrix<'_>,proper:bool,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut values=[[0.;3];3];
    for (i,row) in matrix.iter().enumerate(){for (j,item) in row.iter().enumerate(){
        let Some(value)=literal(item)?else{return Ok(false);};values[i][j]=value;
    }}
    for i in 0..3{for j in 0..=i{
        let one=values.map(|row|row[i]);let two=values.map(|row|row[j]);
        if exact_affine_enclosure(&one,&two,if i==j{-1.}else{0.},b,c)?!=[0.,0.]{return Ok(false);}
    }}
    Ok(!proper||crate::native_geometry::orientation_3d([[0.;3],values[0],values[1],values[2]],b,c)?==std::cmp::Ordering::Greater)
}
pub(super) fn proper_axis_angle<'a>(matrix:AffineMatrix<'a>,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<&'a Value>>{
    if axis>=3||!scalar(matrix[axis][axis],1.)?{return Ok(None);}
    let x=(axis+1)%3;let z=(axis+2)%3;
    for item in [matrix[x][axis],matrix[z][axis],matrix[axis][x],matrix[axis][z]]{
        if !scalar(item,0.)?{return Ok(None);}
    }
    let cosine=matrix[x][x];
    let sine=matrix[z][x];
    let (Some(cos),Some(sin),Some(neg))=(transform_args(cosine,"cos",1),transform_args(sine,"sin",1),transform_args(matrix[x][z],"neg",1))else{return Ok(None);};
    Ok((same(cosine,matrix[z][z],b,c)?&&same(sine,&neg[0],b,c)?&&same(&cos[0],&sin[0],b,c)?).then_some(&cos[0]))
}
fn axis_trig(matrix:AffineMatrix<'_>,eval:&mut dyn FnMut(&Value,&mut Budget)->Result<Range>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for axis in 0..3{
        if let Some(angle)=proper_axis_angle(matrix,axis,b,c)?{
            if eval(angle,b)?.defined{return Ok(true);}
        }
    }
    Ok(false)
}
fn single_skin<'a>(matrix:AffineMatrix<'a>)->Result<Option<AffineMatrix<'a>>>{
    let mut child=matrix;
    for row in &mut child{for item in row{
        let Some(div)=pair(item,"div")else{return Ok(None);};
        let Some(sum)=transform_args(&div[0],"add",1)else{return Ok(None);};
        let Some(mul)=pair(&sum[0],"mul")else{return Ok(None);};
        let (Some(a),Some(z))=(literal(&mul[0])?,literal(&div[1])?)else{return Ok(None);};
        if a<=0.||a!=z{return Ok(None);}
        *item=&mul[1];
    }}
    Ok(Some(child))
}
fn composition<'a>(matrix:AffineMatrix<'a>,b:&mut Budget,c:&AtomicBool)->Result<Option<[AffineMatrix<'a>;2]>>{
    let mut one=matrix;let mut two=matrix;
    for (i,row) in matrix.iter().enumerate(){for (j,item) in row.iter().enumerate(){
        let Some(sum)=transform_args(item,"add",4)else{return Ok(None);};
        for k in 0..3{
            let Some(products)=pair(&sum[k],"mul")else{return Ok(None);};
            if j==0{one[i][k]=&products[0];}else if !same(one[i][k],&products[0],b,c)?{return Ok(None);}
            if i==0{two[k][j]=&products[1];}else if !same(two[k][j],&products[1],b,c)?{return Ok(None);}
        }
        let Some(last)=pair(&sum[3],"mul")else{return Ok(None);};
        if !scalar(&last[1],0.)?{return Ok(None);}
    }}
    Ok(Some([one,two]))
}
fn prove_metric(matrix:AffineMatrix<'_>,remaining:usize,proper:bool,eval:&mut dyn FnMut(&Value,&mut Budget)->Result<Range>,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(32,c)?;
    if remaining==0{return Ok(false);}
    if unit_axes(matrix,proper,b,c)?||axis_trig(matrix,eval,b,c)?||quaternion_matrix(matrix,eval,b,c)?{return Ok(true);}
    if let Some(inner)=single_skin(matrix)?{return prove_metric(inner,remaining-1,proper,eval,b,c);}
    if let Some([one,two])=composition(matrix,b,c)?{
        return Ok(prove_metric(one,remaining-1,proper,eval,b,c)?&&prove_metric(two,remaining-1,proper,eval,b,c)?);
    }
    Ok(false)
}
pub(super) fn prove(matrix:AffineMatrix<'_>,remaining:usize,eval:&mut dyn FnMut(&Value,&mut Budget)->Result<Range>,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    prove_metric(matrix,remaining,false,eval,b,c)
}
pub(super) fn prove_proper(matrix:AffineMatrix<'_>,remaining:usize,eval:&mut dyn FnMut(&Value,&mut Budget)->Result<Range>,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Tangent handedness and the oriented normal are physical here. An
    // orthogonal reflection preserves distances, but is not this carrier.
    prove_metric(matrix,remaining,true,eval,b,c)
}
