//! Geometry-only correspondence for independently tessellated original
//! morph surfaces. Never require labels, face ordinals or equal vertex
//! counts. Compare both surfaces at all vertices, edge midpoints and face
//! interiors. Ambiguous coincident sheets must agree in the actual field;
//! the first nearest triangle alone is not admissible evidence.
use super::*;

const TOL:f64=32.*f32::EPSILON as f64;

/// A physical frame, with axes expressed in the decoded world coordinate
/// system. Direct world alignment remains the first hypothesis. Independent
/// proper rotations can be inferred from surface-area moments, which do not
/// depend on mesh tessellation or vertex population.
#[derive(Clone,Copy)]pub(super) struct Frame{center:Vec3,radius:f64,axes:[Vec3;3]}
impl Frame{
    fn direct(s:&Shape)->Self{Self{center:s.center,radius:s.span,axes:[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]}}
    fn point(self,p:Vec3)->Vec3{self.vector(sub(p,self.center))}
    fn vector(self,p:Vec3)->Vec3{self.axes.map(|axis|dot(axis,p)/self.radius)}
}
fn moments(shape:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<Frame>>{
    let mut mass=0.;let mut first=ZERO;let mut second=[[0.;3];3];
    for part in &shape.parts{for &face in &part.faces{
        b.charge(192,c)?;
        let p=face.map(|v|scale(sub(point(part.world,part.base[v]),shape.center),1./shape.span));
        let area=norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))*0.5;
        if !area.is_finite()||area<=0.{return Ok(None)}
        let sum=add(add(p[0],p[1]),p[2]);
        mass+=area;first=add(first,scale(sum,area/3.));
        for i in 0..3{for j in 0..3{
            // Exact surface-integral law for a uniformly sampled triangle:
            // E[p_i p_j]=(sum(p_i)*sum(p_j)+sum(p_i*p_j))/12.
            second[i][j]+=area*(sum[i]*sum[j]+p.iter().map(|p|p[i]*p[j]).sum::<f64>())/12.;
        }}
    }}
    if mass<=0.||!mass.is_finite(){return Ok(None)}
    let center=scale(first,1./mass);
    for i in 0..3{for j in 0..3{second[i][j]=second[i][j]/mass-center[i]*center[j];}}
    let trace=(0..3).map(|i|second[i][i]).sum::<f64>();
    if !trace.is_finite()||trace<=0.{return Ok(None)}
    // Jacobi diagonalization operates on the three measured spatial
    // dimensions. Require distinguished axes; never guess an orientation
    // from a tied eigenvalue or an isotropic point distribution.
    let mut matrix=second;let mut vectors=[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
    loop{
        b.charge(128,c)?;
        let (p,q)=[(0usize,1usize),(0,2),(1,2)].into_iter().max_by(|&(i,j),&(k,l)|matrix[i][j].abs().total_cmp(&matrix[k][l].abs())).unwrap();
        let off=matrix[p][q];
        if off.abs()<=64.*f64::EPSILON*trace{break}
        let angle=0.5*(2.*off).atan2(matrix[q][q]-matrix[p][p]);
        let (sine,cosine)=angle.sin_cos();
        // Columns p and q of J are [cos,-sin] and [sin,cos].
        let app=matrix[p][p];let aqq=matrix[q][q];
        matrix[p][p]=cosine*cosine*app-2.*sine*cosine*off+sine*sine*aqq;
        matrix[q][q]=sine*sine*app+2.*sine*cosine*off+cosine*cosine*aqq;
        matrix[p][q]=0.;matrix[q][p]=0.;
        for k in 0..3{if k!=p&&k!=q{
            let ap=matrix[k][p];let aq=matrix[k][q];
            matrix[k][p]=cosine*ap-sine*aq;matrix[p][k]=matrix[k][p];
            matrix[k][q]=sine*ap+cosine*aq;matrix[q][k]=matrix[k][q];
        }}
        for k in 0..3{
            let ap=vectors[k][p];let aq=vectors[k][q];
            vectors[k][p]=cosine*ap-sine*aq;vectors[k][q]=sine*ap+cosine*aq;
        }
    }
    let mut order=[0usize,1,2];order.sort_by(|&a,&z|matrix[z][z].total_cmp(&matrix[a][a]));
    if order.windows(2).any(|w|(matrix[w[0]][w[0]]-matrix[w[1]][w[1]])<TOL*trace){return Ok(None)}
    let first=std::array::from_fn(|r|vectors[r][order[0]]);
    let second=std::array::from_fn(|r|vectors[r][order[1]]);
    let third=cross(first,second);
    if norm(third)<1.-TOL{return Ok(None)}
    Ok(Some(Frame{center:add(shape.center,scale(center,shape.span)),radius:trace.sqrt()*shape.span,axes:[first,second,third]}))
}
pub(super) fn oriented_frames(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Frame,[Frame;4])>>{
    let Some(left)=moments(a,b,c)?else{return Ok(None)};
    let Some(right)=moments(z,b,c)?else{return Ok(None)};
    // Eigenvector signs are not semantic. Enumerate all proper rotations
    // compatible with the measured axes, then let complete geometric and
    // field evidence identify a unique receiving law.
    let frames=[[1.,1.,1.],[1.,-1.,-1.],[-1.,1.,-1.],[-1.,-1.,1.]].map(|sign|
        Frame{axes:std::array::from_fn(|i|scale(right.axes[i],sign[i])),..right});
    Ok(Some((left,frames)))
}

#[derive(Clone,Copy)] struct Anchor{part:usize,vertices:[usize;3],w:[f64;3]}
impl Anchor{
    fn point(&self,shape:&Shape,frame:Frame)->Vec3{
        let p=&shape.parts[self.part];
        frame.point(self.vertices.iter().zip(self.w).fold(ZERO,|a,(&v,w)|add(a,scale(point(p.world,p.base[v]),w))))
    }
    fn field(&self,shape:&Shape,basis:usize,frame:Frame)->Vec3{
        let p=&shape.parts[self.part];
        let value=p.deltas[basis].as_ref().map_or(ZERO,|values|
            self.vertices.iter().zip(self.w).fold(ZERO,|a,(&v,w)|add(a,scale(values[v],w))));
        frame.vector(vector(p.world,value))
    }
}
#[derive(Clone,Copy)] struct Bounds{lo:Vec3,hi:Vec3}
impl Bounds{
    fn point(p:Vec3)->Self{Self{lo:p,hi:p}}
    fn combine(self,z:Self)->Self{Self{lo:std::array::from_fn(|i|self.lo[i].min(z.lo[i])),hi:std::array::from_fn(|i|self.hi[i].max(z.hi[i]))}}
    fn contains(self,p:Vec3)->bool{(0..3).all(|i|p[i]>=self.lo[i]-TOL&&p[i]<=self.hi[i]+TOL)}
}
struct Face{anchor:Anchor,points:[Vec3;3],bounds:Bounds,center:Vec3,ordinal:usize}
struct Node{bounds:Bounds,range:std::ops::Range<usize>,children:Option<[usize;2]>}
struct Surface{faces:Vec<Face>,nodes:Vec<Node>}
impl Surface{
    fn make(shape:&Shape,frame:Frame,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let count=shape.parts.iter().try_fold(0usize,|sum,part|sum.checked_add(part.faces.len())).ok_or("E_LIMIT: actual surface correspondence faces")?;
        if count==0{return Ok(None)}
        b.reserve((count as u64).checked_mul((std::mem::size_of::<Face>()+2*std::mem::size_of::<Node>())as u64).ok_or("E_LIMIT: reciprocal surface index")?)?;
        let mut faces=Vec::with_capacity(count);
        for (part,p) in shape.parts.iter().enumerate(){for &vertices in &p.faces{
            b.charge(96,c)?;
            let anchor=Anchor{part,vertices,w:[1./3.;3]};
            let points=vertices.map(|v|frame.point(point(p.world,p.base[v])));
            if points.iter().flatten().any(|v|!v.is_finite())||norm(cross(sub(points[1],points[0]),sub(points[2],points[0])))==0.{return Ok(None)}
            let bounds=points.into_iter().map(Bounds::point).reduce(Bounds::combine).unwrap();
            faces.push(Face{anchor,points,bounds,center:scale(add(add(points[0],points[1]),points[2]),1./3.),ordinal:faces.len()});
        }}
        let mut index=Self{faces,nodes:Vec::with_capacity(count.checked_mul(2).ok_or("E_LIMIT: actual surface index nodes")?)};
        index.partition(0,count,b,c)?;Ok(Some(index))
    }
    fn partition(&mut self,lo:usize,hi:usize,b:&mut Numeric,c:&AtomicBool)->Result<usize>{
        b.charge(((hi-lo) as u64).checked_mul(24).ok_or("E_LIMIT: surface index partition")?,c)?;
        let bounds=self.faces[lo..hi].iter().map(|f|f.bounds).reduce(Bounds::combine).unwrap();
        let centers=self.faces[lo..hi].iter().map(|f|Bounds::point(f.center)).reduce(Bounds::combine).unwrap();
        let at=self.nodes.len();self.nodes.push(Node{bounds,range:lo..hi,children:None});
        // Leaf size controls index layout, not the number of admitted
        // samples or faces. Every candidate within tolerance is examined.
        if hi-lo>8{
            let extent=sub(centers.hi,centers.lo);
            let axis=(0..3).max_by(|&a,&z|extent[a].total_cmp(&extent[z])).unwrap();
            let middle=lo+(hi-lo)/2;
            b.charge(((hi-lo) as u64).saturating_mul(64),c)?;
            self.faces[lo..hi].select_nth_unstable_by(middle-lo,|a,z|a.center[axis].total_cmp(&z.center[axis]).then(a.ordinal.cmp(&z.ordinal)));
            let left=self.partition(lo,middle,b,c)?;let right=self.partition(middle,hi,b,c)?;
            self.nodes[at].children=Some([left,right]);
        }
        Ok(at)
    }
    fn visit(&self,p:Vec3,b:&mut Numeric,c:&AtomicBool,mut witness:impl FnMut(Anchor,&mut Numeric)->Result<()>)->Result<bool>{
        let mut stack=[0usize;128];let mut len=1;let mut found=false;
        while len>0{
            len-=1;let node=&self.nodes[stack[len]];b.charge(24,c)?;
            if !node.bounds.contains(p){continue}
            if let Some([a,z])=node.children{
                if len+2>stack.len(){return Err("E_LIMIT: balanced surface search depth".into())}
                stack[len]=a;stack[len+1]=z;len+=2;continue
            }
            for at in node.range.clone(){
                let f=&self.faces[at];b.charge(96,c)?;
                if !f.bounds.contains(p){continue}
                if let Some(w)=barycentric(p,f.points){
                    found=true;witness(Anchor{w,..f.anchor},b)?;
                }
            }
        }
        Ok(found)
    }
}
/// Orthogonally projected barycentrics. Clamp only attempted boundary
/// matches, then verify actual Euclidean residual; no nearest extrapolation
/// beyond an admitted original face. Floating tolerances track input
/// binary32 quantization rather than the size or number of samples.
fn barycentric(p:Vec3,points:[Vec3;3])->Option<[f64;3]>{
    let a=sub(points[1],points[0]);let z=sub(points[2],points[0]);let q=sub(p,points[0]);
    let n=cross(a,z);let d=dot(n,n);
    if !d.is_finite()||d<=0.{return None}
    let u=dot(cross(q,z),n)/d;let v=dot(cross(a,q),n)/d;
    let mut w=[1.-u-v,u,v].map(|v|v.clamp(0.,1.));
    let total=w.iter().sum::<f64>();if !total.is_finite()||total<=0.{return None}
    w=w.map(|v|v/total);
    let observed=points.iter().zip(w).fold(ZERO,|r,(&p,w)|add(r,scale(p,w)));
    (norm(sub(observed,p))<=TOL).then_some(w)
}
pub(super) struct Relation{witnesses:Vec<(Anchor,Anchor)>,frames:[Frame;2]}
impl Relation{
    pub(super) fn build(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::build_in_frames(a,z,[Frame::direct(a),Frame::direct(z)],b,c)
    }
    pub(super) fn build_in_frames(a:&Shape,z:&Shape,frames:[Frame;2],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let Some(left)=Surface::make(a,frames[0],b,c)?else{return Ok(None)};
        let Some(right)=Surface::make(z,frames[1],b,c)?else{return Ok(None)};
        let mut witnesses=Vec::new();
        for (side,(source,target)) in [(a,&right),(z,&left)].into_iter().enumerate(){
            let mut probe=|sample:Anchor,b:&mut Numeric|->Result<bool>{
                let p=sample.point(source,frames[side]); b.charge(96,c)?;
                target.visit(p,b,c,|other,b|{
                    b.reserve(2*std::mem::size_of::<(Anchor,Anchor)>() as u64)?;
                    witnesses.push(if side==0{(sample,other)}else{(other,sample)});Ok(())
                })
            };
            for (part,surface) in source.parts.iter().enumerate(){
                // Retain every original vertex, including unused vertices.
                for v in 0..surface.base.len(){
                    if !probe(Anchor{part,vertices:[v;3],w:[1.,0.,0.]},b)?{return Ok(None)}
                }
                // Independent interiors and edges prevent identical vertex
                // rosters with incompatible face connectivity from passing.
                for &vertices in &surface.faces{
                    for w in [[1./3.;3],[0.5,0.5,0.],[0.5,0.,0.5],[0.,0.5,0.5]]{
                        if !probe(Anchor{part,vertices,w},b)?{return Ok(None)}
                    }
                }
            }
        }
        Ok((!witnesses.is_empty()).then_some(Self{witnesses,frames}))
    }
    pub(super) fn len(&self)->usize{self.witnesses.len()}
    pub(super) fn coefficient(&self,a:&Shape,z:&Shape,s:usize,t:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<f64>>{
        let mut numerator=0.;let mut denominator=0.;let mut observed=0.;let mut extent=0f64;
        for &(x,y) in &self.witnesses{
            b.charge(192,c)?;let left=x.field(a,s,self.frames[0]);let right=y.field(z,t,self.frames[1]);
            numerator+=dot(left,right);denominator+=dot(right,right);observed+=dot(left,left);extent=extent.max(norm(left));
        }
        if denominator<=0.||observed<=0.||!denominator.is_finite()||!observed.is_finite(){return Ok(None)}
        let factor=numerator/denominator;if !factor.is_finite()||factor==0.{return Ok(None)}
        for &(x,y) in &self.witnesses{
            b.charge(192,c)?;let left=x.field(a,s,self.frames[0]);let right=scale(y.field(z,t,self.frames[1]),factor);
            // Bound residual relative to the measured field magnitude,
            // including near-zero values created by interpolation.
            if norm(sub(left,right))>TOL*extent.max(norm(right)){return Ok(None)}
        }
        Ok(Some(factor))
    }
}

#[cfg(test)]mod tests{
    use super::*;
    fn shape(points:Vec<Vec3>,faces:Vec<[usize;3]>,field:Vec<Vec3>,factor:f64,offset:Vec3)->Shape{
        let world=[[factor,0.,0.,offset[0]],[0.,factor,0.,offset[1]],[0.,0.,factor,offset[2]],[0.,0.,0.,1.]];
        let low=std::array::from_fn(|i|points.iter().map(|p|point(world,*p)[i]).fold(f64::INFINITY,f64::min));
        let high=std::array::from_fn(|i|points.iter().map(|p|point(world,*p)[i]).fold(f64::NEG_INFINITY,f64::max));
        Shape{node:0,name:None,default:vec![0.],center:scale(add(low,high),0.5),span:norm(sub(high,low)),
            parts:vec![Part{influences:vec![vec![];points.len()],palette:vec![],base:points,world,faces,deltas:vec![Some(field)]}]}
    }
    fn rotated(mut shape:Shape,ax:f64,ay:f64,az:f64)->Shape{
        let (sx,cx)=ax.sin_cos();let(sy,cy)=ay.sin_cos();let(sz,cz)=az.sin_cos();
        // The empirical fixture independently constructs a proper physical
        // transform; it does not use the frame fitter to create its inputs.
        let r=[[cz*cy,cz*sy*sx-sz*cx,cz*sy*cx+sz*sx],[sz*cy,sz*sy*sx+cz*cx,sz*sy*cx-cz*sx],[-sy,cy*sx,cy*cx]];
        for part in &mut shape.parts{
            let factor=part.world[0][0];let offset=origin(part.world);
            part.world=[[factor*r[0][0],factor*r[0][1],factor*r[0][2],offset[0]],
                [factor*r[1][0],factor*r[1][1],factor*r[1][2],offset[1]],
                [factor*r[2][0],factor*r[2][1],factor*r[2][2],offset[2]],[0.,0.,0.,1.]];
        }
        let part=&shape.parts[0];let low=std::array::from_fn(|i|part.base.iter().map(|p|point(part.world,*p)[i]).fold(f64::INFINITY,f64::min));
        let high=std::array::from_fn(|i|part.base.iter().map(|p|point(part.world,*p)[i]).fold(f64::NEG_INFINITY,f64::max));
        shape.center=scale(add(low,high),0.5);shape.span=norm(sub(high,low));shape
    }
    #[test]fn principal_geometry_frames_generalize_independent_rotations()->Result<()>{
        exercise(true)
    }
    #[test]fn reciprocal_geometry_generalizes_held_out_tessellations_without_false_transfer()->Result<()>{
        exercise(false)
    }
    fn exercise(rotations:bool)->Result<()>{
        let c=AtomicBool::new(false);let mut tp=0;let mut tn=0;let mut fp=0;let mut missed=0;let mut worst=0f64;
        let mut max_work=0;let mut peak=0;let mut next=13u64;
        let mut random=||{next=next.wrapping_mul(6364136223846793005).wrapping_add(1);((next>>32)as u32)as f64/(u32::MAX as f64)};
        for _ in 0..100{
            let u=[0.6+random(),0.15+random()/3.,random()/4.];let v=[random()/3.,0.6+random(),random()/5.];
            let p=vec![ZERO,u,add(u,v),v];let q=add(scale(u,0.15+0.7*random()),scale(v,0.15+0.7*random()));
            let mut z=p.clone();z.push(q);
            let field=|p:Vec3|[0.07*p[0]+0.02*p[1],-0.09*p[1],0.15*p[2]+0.12*p[0]];
            let a_field=p.iter().map(|&p|field(p)).collect::<Vec<_>>();let gain=0.4+random()*3.;
            let z_field=z.iter().map(|&p|scale(field(p),gain)).collect::<Vec<_>>();
            let a=shape(p,vec![[0,1,2],[0,2,3]],a_field,0.5+random(),[2.,-3.,5.]);
            let mut field_bad=z_field.clone();field_bad[4][2]+=0.025+random()/10.;
            let faces=vec![[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
            let target=shape(z.clone(),faces.clone(),z_field.clone(),1.1+random(),[-7.,5.,2.]);
            let field_bad=shape(z.clone(),faces.clone(),field_bad,1.3,[5.,-1.,2.]);
            z[4]=add(z[4],scale(cross(u,v),0.1));
            let geometry_bad=shape(z,faces,z_field,1.3,[5.,-1.,2.]);
            for (case,truth) in [(target,true),(field_bad,false),(geometry_bad,false)]{
                let case=if rotations{rotated(case,0.2+random(),0.2+random(),0.2+random())}else{case};
                let mut b=Numeric::new(1<<24,1<<24);
                // Old same-incidence admission rejects every remesh by
                // construction. New measured relation must not admit the
                // misleading same-boundary geometry or field.
                assert!(!same_surface(&a,&case,&mut b,&c)?);
                let actual=if rotations{
                    let mut accepted:Option<f64>=None;
                    if let Some((source,targets))=oriented_frames(&a,&case,&mut b,&c)?{
                        for target in targets{
                            let current=b.with_live_scope(|b|->Result<Option<f64>>{
                                if let Some(r)=Relation::build_in_frames(&a,&case,[source,target],b,&c)?{r.coefficient(&a,&case,0,0,b,&c)}else{Ok(None)}
                            })?;
                            if let Some(x)=current{if let Some(old)=accepted{if (old-x).abs()>1e-10{accepted=None;break}}else{accepted=Some(x)}}
                        }
                    }accepted
                }else{if let Some(r)=Relation::build(&a,&case,&mut b,&c)?{r.coefficient(&a,&case,0,0,&mut b,&c)?}else{None}};
                match (truth,actual){(true,Some(x))=>{tp+=1;worst=worst.max((x-1./gain).abs())},(true,None)=>missed+=1,
                    (false,Some(_))=>fp+=1,(false,None)=>tn+=1}
                max_work=max_work.max(b.work);peak=peak.max(b.peak_bytes);
            }
        }
        println!("held-out remesh geometry: true {tp}, missed {missed}, false {fp}, rejected {tn}; coefficient error {worst:.10}; work {max_work}, peak {peak}");
        assert_eq!((tp,missed,fp,tn),(100,0,0,200));
        assert!(worst<1e-10);
        Ok(())
    }
    #[test]fn coincident_surfaces_require_every_displacement_witness()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<24);
        let points=vec![ZERO,[1.,0.,0.],[0.,1.,0.]];
        let law=vec![[0.,0.,0.],[0.,0.,0.1],[0.,0.,0.2]];
        let a=shape(points.clone(),vec![[0,1,2]],law.clone(),1.,ZERO);
        let mut z=shape(points.clone(),vec![[0,1,2]],law,1.,ZERO);
        let other=shape(points,vec![[0,1,2]],vec![ZERO;3],1.,ZERO);
        z.parts.extend(other.parts);
        let correspondence=Relation::build(&a,&z,&mut b,&c)?.ok_or("E_TEST: same geometric support")?;
        assert!(correspondence.coefficient(&a,&z,0,0,&mut b,&c)?.is_none());
        Ok(())
    }
}
