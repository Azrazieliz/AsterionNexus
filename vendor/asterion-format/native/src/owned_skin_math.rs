//! Bounded double-precision affine and dual-quaternion skin transforms.
//! The stretch/rigid decomposition is explicit: scale and shear are not
//! discarded to make a transform look like a rotation. Source conventions:
//! Kavan et al., Geometric Skinning with Approximate Dual Quaternion Blending,
//! https://users.cs.utah.edu/~ladislav/kavan08geometric/ .
use super::*;
pub(super) type M3=[Point;3];
pub(super) type M4=[[f64;4];4];
pub(super) type Quat=[f64;4];
pub(super) fn identity3()->M3{[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]}
pub(super) fn identity4()->M4{[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]]}
pub(super) fn m3(a:M3,z:M3)->M3{std::array::from_fn(|i|std::array::from_fn(|j|(0..3).map(|k|a[i][k]*z[k][j]).sum()))}
pub(super) fn transpose(a:M3)->M3{std::array::from_fn(|i|std::array::from_fn(|j|a[j][i]))}
pub(super) fn transform(a:M3,x:Point)->Point{a.map(|row|dot(row,x))}
pub(super) fn m4(a:M4,z:M4)->M4{std::array::from_fn(|i|std::array::from_fn(|j|(0..4).map(|k|a[i][k]*z[k][j]).sum()))}
pub(super) fn affine(a:M4,x:Point)->Point{std::array::from_fn(|i|a[i][3]+(0..3).map(|j|a[i][j]*x[j]).sum::<f64>())}
pub(super) fn inverse(a:M3,tolerance:f64)->Result<M3>{let scale_=a.iter().flatten().fold(0f64,|n,v|n.max(v.abs()));if scale_==0.{return Err("E_RIG: singular actual skin transform".into());}
    let a=a.map(|row|scale(row,1./scale_));let determinant=dot(a[0],cross(a[1],a[2]));if !determinant.is_finite()||determinant.abs()<=tolerance{return Err("E_RIG: unresolved actual skin transform inverse".into());}
    let columns=[cross(a[1],a[2]),cross(a[2],a[0]),cross(a[0],a[1])];let result=std::array::from_fn(|i|std::array::from_fn(|j|columns[j][i]/determinant/scale_));Ok(result)
}
pub(super) fn quaternion(value:&Value,tolerance:f64)->Result<Quat>{let q=vector::<4>(value)?;let length=q.iter().fold(0f64,|v,x|v.hypot(*x));
    if !length.is_finite()||length==0.||(length-1.).abs()>tolerance{return Err("E_RIG: actual unit quaternion required".into());}Ok(q.map(|v|v/length))}
pub(super) fn qmul(a:Quat,z:Quat)->Quat{let av=[a[0],a[1],a[2]];let zv=[z[0],z[1],z[2]];let v=add(add(scale(zv,a[3]),scale(av,z[3])),cross(av,zv));[v[0],v[1],v[2],a[3]*z[3]-dot(av,zv)]}
pub(super) fn conjugate(q:Quat)->Quat{[-q[0],-q[1],-q[2],q[3]]}
pub(super) fn qdot(a:Quat,z:Quat)->f64{(0..4).map(|i|a[i]*z[i]).sum()}
pub(super) fn rotation(q:Quat)->M3{let[x,y,z,w]=q;[[1.-2.*(y*y+z*z),2.*(x*y-z*w),2.*(x*z+y*w)],
    [2.*(x*y+z*w),1.-2.*(x*x+z*z),2.*(y*z-x*w)],[2.*(x*z-y*w),2.*(y*z+x*w),1.-2.*(x*x+y*y)]]}
pub(super) fn trs(value:&Value,p:&Policy)->Result<M4>{let t=vector::<3>(&value["translation"])?;let q=quaternion(&value["rotation"],p.quaternion_tolerance)?;let s=vector::<3>(&value["scale"])?;
    if s.iter().any(|x|*x<=p.minimum_scale||*x>p.maximum_scale){return Err("E_RIG: actual invertible positive joint scale outside its admitted range".into());}
    let r=rotation(q);let mut result=identity4();for i in 0..3{for j in 0..3{result[i][j]=finite(r[i][j]*s[j])?;}result[i][3]=t[i];}Ok(result)}
pub(super) fn read_matrix(value:&Value,p:&Policy)->Result<M4>{let rows=array(value)?;if rows.len()!=4{return Err("E_RIG: actual inverse-bind matrix rows".into());}let mut matrix=[[0.;4];4];for(i,row)in rows.iter().enumerate(){matrix[i]=vector(row)?;}
    if matrix[3][..3].iter().any(|x|x.abs()>p.matrix_tolerance)||(matrix[3][3]-1.).abs()>p.matrix_tolerance{return Err("E_RIG: affine inverse-bind convention".into());}Ok(matrix)}
pub(super) fn worlds(joints:&[Value],local:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<M4>>{
    if joints.len()!=local.len()||joints.len()>p.joints{return Err("E_RIG: complete actual joint pose".into());}let mut worlds=Vec::new();
    for(i,(joint,local))in joints.iter().zip(local).enumerate(){b.charge(192,c)?;let matrix=trs(local,p)?;let matrix=if joint["parent"].is_null(){matrix}else{let parent=count(&joint["parent"])?;if parent>=i{return Err("E_RIG: exact topological joint hierarchy".into());}m4(worlds[parent],matrix)};
        if matrix.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual hierarchical joint transform".into());}worlds.push(matrix);
    }Ok(worlds)
}
pub(super) fn quaternion_from_rotation(r:M3,tolerance:f64)->Result<Quat>{
    let diagonal=[1.+r[0][0]-r[1][1]-r[2][2],1.-r[0][0]+r[1][1]-r[2][2],1.-r[0][0]-r[1][1]+r[2][2],1.+r[0][0]+r[1][1]+r[2][2]];
    let selected=(0..4).max_by(|a,z|diagonal[*a].total_cmp(&diagonal[*z]).then(a.cmp(z))).ok_or("E_RIG: actual rotation quaternion branch")?;
    if diagonal[selected]<=tolerance{return Err("E_RIG: unresolved actual rotation quaternion".into());}let root=diagonal[selected].sqrt()*0.5;let denominator=4.*root;
    let q=match selected{0=>[root,(r[0][1]+r[1][0])/denominator,(r[0][2]+r[2][0])/denominator,(r[2][1]-r[1][2])/denominator],
        1=>[(r[0][1]+r[1][0])/denominator,root,(r[1][2]+r[2][1])/denominator,(r[0][2]-r[2][0])/denominator],
        2=>[(r[0][2]+r[2][0])/denominator,(r[1][2]+r[2][1])/denominator,root,(r[1][0]-r[0][1])/denominator],
        _=>[(r[2][1]-r[1][2])/denominator,(r[0][2]-r[2][0])/denominator,(r[1][0]-r[0][1])/denominator,root]};
    let length=q.iter().fold(0f64,|n,v|n.hypot(*v));if length==0.||!length.is_finite(){return Err("E_RIG: actual rotation normalization".into());}Ok(q.map(|v|v/length))
}
#[derive(Clone,Copy)]pub(super) struct Dual{pub real:Quat,pub dual:Quat,pub stretch:M3}
pub(super) fn polar_dual(matrix:M4,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Dual>{
    let a: M3=std::array::from_fn(|i|std::array::from_fn(|j|matrix[i][j]));let original=a;let mut r=a;let mut converged=false;
    // Scaled Newton polar iteration. Every inverse and final orthogonality /
    // reconstruction residual is checked; a singular blend is not a rigid
    // transform and cannot be silently normalized into one.
    for _ in 0..p.polar_iterations{b.charge(256,c)?;let inverse_t=transpose(inverse(r,p.inverse_tolerance)?);
        let nr=r.iter().flatten().fold(0f64,|n,v|n.hypot(*v));let ni=inverse_t.iter().flatten().fold(0f64,|n,v|n.hypot(*v));let gamma=(ni/nr).sqrt();
        if !gamma.is_finite()||gamma==0.{return Err("E_NUMERIC: actual polar scaling".into());}
        let next: M3=std::array::from_fn(|i|std::array::from_fn(|j|0.5*(gamma*r[i][j]+inverse_t[i][j]/gamma)));
        let error=(0..3).flat_map(|i|(0..3).map(move|j|(next[i][j]-r[i][j]).abs())).fold(0f64,f64::max);r=next;
        if error<=p.polar_tolerance{converged=true;break;}
    }
    if !converged{return Err("E_INCOMPLETE: actual polar decomposition did not converge".into());}
    let orthogonal=m3(transpose(r),r);let identity=identity3();let error=(0..3).flat_map(|i|(0..3).map(move|j|(orthogonal[i][j]-identity[i][j]).abs())).fold(0f64,f64::max);
    if error>p.matrix_tolerance||dot(r[0],cross(r[1],r[2]))<=0.{return Err("E_RIG: reflection or unresolved nonrigid polar component".into());}
    let stretch=m3(transpose(r),original);let reconstructed=m3(r,stretch);let scale_=original.iter().flatten().fold(1f64,|n,v|n.max(v.abs()));
    if (0..3).any(|i|(0..3).any(|j|(stretch[i][j]-stretch[j][i]).abs()>p.matrix_tolerance*scale_||(reconstructed[i][j]-original[i][j]).abs()>p.matrix_tolerance*scale_)){
        return Err("E_RIG: actual stretch/rotation decomposition residual".into());}
    let real=quaternion_from_rotation(r,p.inverse_tolerance)?;let t=[matrix[0][3],matrix[1][3],matrix[2][3],0.];let dual=qmul(t,real).map(|v|v*0.5);Ok(Dual{real,dual,stretch})
}
pub(super) fn blend(joints:&[usize],weights:&[f64],matrices:&[M4],duals:&[Dual],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(M4,M4)>{
    if joints.len()!=weights.len()||joints.is_empty()||joints.len()>p.influences{return Err("E_RIG: actual full skin palette".into());}
    let anchor=(0..weights.len()).max_by(|a,z|weights[*a].total_cmp(&weights[*z]).then(joints[*z].cmp(&joints[*a]))).ok_or("E_RIG: actual nonzero skin support")?;
    let reference=duals.get(joints[anchor]).ok_or("E_RIG: source skin joint index")?.real;
    let mut real_=[0.;4];let mut dual_=[0.;4];let mut stretch=[[0.;3];3];let mut linear=[[0.;4];4];let mut sum=0.;
    for(&joint,&weight)in joints.iter().zip(weights){b.charge(96,c)?;if weight<0.||!weight.is_finite(){return Err("E_RIG: actual nonnegative skin weight".into());}
        let source=duals.get(joint).ok_or("E_RIG: actual skin palette identity")?;let sign=if qdot(reference,source.real)<0.{-1.}else{1.};sum+=weight;
        for i in 0..4{real_[i]+=source.real[i]*weight*sign;dual_[i]+=source.dual[i]*weight*sign;for j in 0..4{linear[i][j]+=matrices[joint][i][j]*weight;}}
        for i in 0..3{for j in 0..3{stretch[i][j]+=source.stretch[i][j]*weight;}}
    }
    if (sum-1.).abs()>p.weight_tolerance{return Err("E_RIG: actual skin partition of unity".into());}
    let length=real_.iter().fold(0f64,|n,v|n.hypot(*v));if !length.is_finite()||length<=p.inverse_tolerance{return Err("E_RIG: ambiguous antipodal dual-quaternion blend".into());}
    real_=real_.map(|v|v/length);dual_=dual_.map(|v|v/length);let orthogonal=qdot(real_,dual_);for i in 0..4{dual_[i]-=real_[i]*orthogonal;}
    let translation=qmul(dual_,conjugate(real_));let r=m3(rotation(real_),stretch);let mut nonlinear=identity4();for i in 0..3{for j in 0..3{nonlinear[i][j]=finite(r[i][j])?;}nonlinear[i][3]=finite(2.*translation[i])?;}
    if linear.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual conventional skin transform".into());}Ok((nonlinear,linear))
}
