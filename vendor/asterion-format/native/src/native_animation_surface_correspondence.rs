//! Geometry-only correspondence for independently tessellated original
//! morph surfaces. Never require labels, face ordinals or equal vertex
//! counts. Compare both surfaces at all vertices, edge midpoints and face
//! interiors. Ambiguous coincident sheets must agree in the actual field;
//! the first nearest triangle alone is not admissible evidence.
use super::*;
#[path="native_animation_surface_subspace.rs"]mod subspace;

const TOL:f64=32.*f32::EPSILON as f64;

/// A physical frame, with axes expressed in the decoded world coordinate
/// system. Direct world alignment remains the first hypothesis. Independent
/// proper rotations can be inferred from surface-area moments, which do not
/// depend on mesh tessellation or vertex population.
#[derive(Clone,Copy)]pub(super) struct Frame{center:Vec3,radius:f64,axes:[Vec3;3]}
impl Frame{
    pub(super) fn measured_components(self)->(Vec3,f64,[Vec3;3]){(self.center,self.radius,self.axes)}
    fn direct(s:&Shape)->Self{Self{center:s.center,radius:s.span,axes:[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]}}
    fn point(self,p:Vec3)->Vec3{self.vector(sub(p,self.center))}
    fn vector(self,p:Vec3)->Vec3{self.axes.map(|axis|dot(axis,p)/self.radius)}
    fn from_chart(self,p:Vec3)->Vec3{self.axes.iter().zip(p).fold(ZERO,|sum,(&axis,v)|add(sum,scale(axis,v)))}
}
fn moments(shape:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<Frame>>{
    measured_principal_frame(shape.parts.iter().flat_map(|part|part.faces.iter().map(move|&face|face.map(|v|point(part.world,part.base[v])))),shape.center,shape.span,false,b,c)
}
/// Shared exact area-integral frame. The rig enrollment caller has actual
/// world-space base triangles, not morph shapes or semantic attributes.
pub(super) fn measured_principal_frame(triangles:impl IntoIterator<Item=[Vec3;3]>,origin:Vec3,span:f64,skip_degenerate:bool,b:&mut Numeric,c:&AtomicBool)->Result<Option<Frame>>{
    if !span.is_finite()||span<=0.||origin.iter().any(|v|!v.is_finite()){return Ok(None);}
    let mut mass=0.;let mut first=ZERO;let mut second=[[0.;3];3];
    for triangle in triangles{
        b.charge(192,c)?;
        let p=triangle.map(|v|scale(sub(v,origin),1./span));
        let area=norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))*0.5;
        if !area.is_finite(){return Ok(None)}if area<=0.{if skip_degenerate{continue}else{return Ok(None)}}
        let sum=add(add(p[0],p[1]),p[2]);
        mass+=area;first=add(first,scale(sum,area/3.));
        for i in 0..3{for j in 0..3{
            // Exact surface-integral law for a uniformly sampled triangle:
            // E[p_i p_j]=(sum(p_i)*sum(p_j)+sum(p_i*p_j))/12.
            second[i][j]+=area*(sum[i]*sum[j]+p.iter().map(|p|p[i]*p[j]).sum::<f64>())/12.;
        }}
    }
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
    Ok(Some(Frame{center:add(origin,scale(center,span)),radius:trace.sqrt()*span,axes:[first,second,third]}))
}
// A uniform surface can have tied principal moments while its actual
// planar direction distribution is sharply constrained (a symmetric
// object is a common example). A second, independently geometry-grounded
// frame hypothesis uses aggregate unoriented facet normals. Coplanar
// subdivisions merge by measured area rather than triangle counts.
const FACET_TOL:f64=16.*TOL;
struct FacetSupport{direction:Vec3,weighted:Vec3,area:f64}
fn facet_key(v:Vec3)->[i32;3]{v.map(|x|(x/FACET_TOL).floor()as i32)}
fn facet_supports(shape:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Frame,Vec<FacetSupport>)>>{
    let mut support=Vec::<FacetSupport>::new();let mut buckets=std::collections::BTreeMap::<[i32;3],Vec<usize>>::new();
    let mut mass=0.;let mut first=ZERO;let mut second=0.;
    for part in &shape.parts{for &face in &part.faces{
        b.charge(192,c)?;
        let p=face.map(|v|scale(sub(point(part.world,part.base[v]),shape.center),1./shape.span));
        let normal=cross(sub(p[1],p[0]),sub(p[2],p[0]));let norm2=norm(normal);
        if !norm2.is_finite()||norm2<=0.{return Ok(None)}
        let area=norm2*0.5;let direction=scale(normal,1./norm2);
        let sum=add(add(p[0],p[1]),p[2]);mass+=area;first=add(first,scale(sum,area/3.));
        // Exact integrated squared radius, invariant to subdividing a face.
        second+=area*(dot(sum,sum)+p.iter().map(|q|dot(*q,*q)).sum::<f64>())/12.;
        let mut nearest=None::<(usize,f64,f64)>;
        for sign in [1.,-1.]{let axis=scale(direction,sign);let key=facet_key(axis);
            for i in -1..=1{for j in -1..=1{for k in -1..=1{
                b.charge(12,c)?;
                if let Some(rows)=buckets.get(&[key[0]+i,key[1]+j,key[2]+k]){
                    for &index in rows{b.charge(32,c)?;let distance=norm(sub(axis,support[index].direction));
                        if distance<=FACET_TOL&&nearest.is_none_or(|(_,old,_)|distance<old){nearest=Some((index,distance,sign));}
                    }
                }
            }}}
        }
        if let Some((index,_,sign))=nearest{let row=&mut support[index];row.area+=area;row.weighted=add(row.weighted,scale(direction,sign*area));}
        else{
            b.reserve(192)?;let index=support.len();support.push(FacetSupport{direction,weighted:scale(direction,area),area});
            buckets.entry(facet_key(direction)).or_default().push(index);
        }
    }}
    if !mass.is_finite()||mass<=0.{return Ok(None)}
    let center=scale(first,1./mass);let trace=second/mass-dot(center,center);
    if !trace.is_finite()||trace<=0.{return Ok(None)}
    for row in &mut support{let length=norm(row.weighted);if !length.is_finite()||length<=0.{return Ok(None)}
        row.direction=scale(row.weighted,1./length);row.area/=mass;}
    Ok(Some((Frame{center:add(shape.center,scale(center,shape.span)),radius:trace.sqrt()*shape.span,axes:[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]},support)))
}
fn pair_axes(first:Vec3,second:Vec3)->Option<[Vec3;3]>{
    let perpendicular=sub(second,scale(first,dot(first,second)));let length=norm(perpendicular);
    if !length.is_finite()||length<=FACET_TOL{return None}
    let v=scale(perpendicular,1./length);Some([first,v,cross(first,v)])
}
fn facet_frames(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Frame,Vec<Frame>)>>{
    let Some((left,sources))=facet_supports(a,b,c)?else{return Ok(None)};
    let Some((right,targets))=facet_supports(z,b,c)?else{return Ok(None)};
    b.charge((sources.len()as u64).checked_mul(96).ok_or("E_LIMIT: facet anchor selection")?,c)?;
    let Some(first)=sources.iter().max_by(|a,z|a.area.total_cmp(&z.area))else{return Ok(None)};
    let Some(second)=sources.iter().filter(|v|pair_axes(first.direction,v.direction).is_some())
        .max_by(|a,z|(a.area*norm(cross(first.direction,a.direction))).total_cmp(&(z.area*norm(cross(first.direction,z.direction)))))else{return Ok(None)};
    let axes=pair_axes(first.direction,second.direction).ok_or("E_INVARIANT: independent facet frame")?;
    let wanted=dot(first.direction,second.direction);let mut frames=Vec::new();
    // Equal-area supports may be geometrically symmetric. Explore every
    // compatible orientation, then require a single actual displacement law
    // after reciprocal geometry + field witnesses. No arbitrary orientation.
    for u in &targets{b.charge(32,c)?;if (u.area-first.area).abs()>FACET_TOL{continue}
        for v in &targets{b.charge(64,c)?;if (v.area-second.area).abs()>FACET_TOL{continue}
            for i in [-1.,1.]{for j in [-1.,1.]{b.charge(64,c)?;
                let a=scale(u.direction,i);let z=scale(v.direction,j);
                if (dot(a,z)-wanted).abs()>FACET_TOL{continue}
                if let Some(axes)=pair_axes(a,z){b.reserve(std::mem::size_of::<Frame>()as u64*2)?;frames.push(Frame{axes,..right});}
            }}
        }
    }
    Ok((!frames.is_empty()).then_some((Frame{axes,..left},frames)))
}
pub(super) fn oriented_frames(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Frame,Vec<Frame>,&'static str)>>{
    if let (Some(left),Some(right))=(moments(a,b,c)?,moments(z,b,c)?){
        // Eigenvector signs are not semantic. Enumerate all proper rotations
        // compatible with the measured axes, then let complete geometric and
        // field evidence identify a unique receiving law.
        b.reserve(4*std::mem::size_of::<Frame>()as u64)?;
        let frames=[[1.,1.,1.],[1.,-1.,-1.],[-1.,1.,-1.],[-1.,-1.,1.]].into_iter().map(|sign|
            Frame{axes:std::array::from_fn(|i|scale(right.axes[i],sign[i])),..right}).collect();
        return Ok(Some((left,frames,"reciprocal-principal-frame-sampled-surface")))
    }
    Ok(facet_frames(a,z,b,c)?.map(|(left,frames)|(left,frames,"reciprocal-facet-normal-sampled-surface")))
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
pub(super) struct PreparedFrames{indexes:[Surface;2],normalization:[Frame;2]}
impl PreparedFrames{
    pub(super) fn new(a:&Shape,z:&Shape,frames:[Frame;2],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        // All candidate orientations share the same invariant center and
        // radius. Build in their neutral world-axis chart once. Query each
        // physical orientation by orthogonally mapping the probe back into
        // that chart; actual geometric and displacement witnesses remain
        // in the selected candidate frames.
        let normalization=frames.map(|f|Frame{axes:[[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]],..f});
        let Some(left)=Surface::make(a,normalization[0],b,c)?else{return Ok(None)};
        let Some(right)=Surface::make(z,normalization[1],b,c)?else{return Ok(None)};
        Ok(Some(Self{indexes:[left,right],normalization}))
    }
    fn same_normalization(&self,frames:[Frame;2])->bool{
        frames.iter().zip(self.normalization).all(|(f,n)|f.center==n.center&&f.radius==n.radius)
    }
    pub(super) fn relation(&self,a:&Shape,z:&Shape,frames:[Frame;2],b:&mut Numeric,c:&AtomicBool)->Result<Option<Relation>>{
        if !self.same_normalization(frames){return Err("E_BINDING: independent surface index normalization".into())}
        let mut witnesses=Vec::new();
        for (side,source) in [a,z].into_iter().enumerate(){
            let target=&self.indexes[1-side];
            let mut probe=|sample:Anchor,b:&mut Numeric|->Result<bool>{
                let observation=sample.point(source,frames[side]);
                let p=if frames[1-side].axes==self.normalization[1-side].axes{b.charge(96,c)?;observation}else{
                    b.charge(128,c)?;frames[1-side].from_chart(observation)
                };
                target.visit(p,b,c,|other,b|{
                    b.reserve(2*std::mem::size_of::<(Anchor,Anchor)>() as u64)?;
                    witnesses.push(if side==0{(sample,other)}else{(other,sample)});Ok(())
                })
            };
            for (part,surface) in source.parts.iter().enumerate(){
                for v in 0..surface.base.len(){if !probe(Anchor{part,vertices:[v;3],w:[1.,0.,0.]},b)?{return Ok(None)}}
                for &vertices in &surface.faces{for w in [[1./3.;3],[0.5,0.5,0.],[0.5,0.,0.5],[0.,0.5,0.5]]{
                    if !probe(Anchor{part,vertices,w},b)?{return Ok(None)}
                }}
            }
        }
        Ok((!witnesses.is_empty()).then_some(Relation{witnesses,frames}))
    }
    pub(super) fn source_field_probes(a:&Shape,frame:Frame,active:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<Vec<(Vec3,Vec3)>>{
        let mut probes=Vec::new();b.reserve((active.len()as u64).checked_mul(64).ok_or("E_LIMIT: source facet field discriminators")?)?;
        for &basis in active{
            let mut best=None::<(Anchor,Vec3,f64)>;
            for (part,surface) in a.parts.iter().enumerate(){for v in 0..surface.base.len(){
                b.charge(64,c)?;let anchor=Anchor{part,vertices:[v;3],w:[1.,0.,0.]};let value=anchor.field(a,basis,frame);let length=norm(value);
                if length>0.&&length.is_finite()&&best.is_none_or(|(_,_,old)|length>old){best=Some((anchor,value,length));}
            }}
            if let Some((anchor,value,length))=best{probes.push((anchor.point(a,frame),scale(value,1./length)));}
        }Ok(probes)
    }
    pub(super) fn plausible_fields(&self,z:&Shape,target:Frame,probes:&[(Vec3,Vec3)],b:&mut Numeric,c:&AtomicBool)->Result<bool>{
        // A nonzero source extremum requires at least one receiving basis
        // with a parallel/antiparallel displacement at each coincident
        // witness. Only impossible candidates are rejected here; every
        // surviving orientation still faces the complete reciprocal test.
        for &(point,direction) in probes{
            b.charge(64,c)?;b.reserve(z.default.len()as u64)?;
            let mut possible=vec![true;z.default.len()];
            let found=self.indexes[1].visit(target.from_chart(point),b,c,|anchor,b|{
                for (basis,allowed) in possible.iter_mut().enumerate(){if *allowed{
                    b.charge(96,c)?;let field=anchor.field(z,basis,target);let length=norm(field);
                    if !length.is_finite()||length==0.||norm(cross(direction,scale(field,1./length)))>8.*TOL{*allowed=false;}
                }}Ok(())
            })?;
            if !found||!possible.into_iter().any(|allowed|allowed){return Ok(false)}
        }Ok(true)
    }
}
pub(super) struct Relation{witnesses:Vec<(Anchor,Anchor)>,frames:[Frame;2]}
impl Relation{
    pub(super) fn build(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        Self::build_in_frames(a,z,[Frame::direct(a),Frame::direct(z)],b,c)
    }
    pub(super) fn build_in_frames(a:&Shape,z:&Shape,frames:[Frame;2],b:&mut Numeric,c:&AtomicBool)->Result<Option<Self>>{
        let Some(prepared)=PreparedFrames::new(a,z,frames,b,c)?else{return Ok(None)};
        prepared.relation(a,z,frames,b,c)
    }
    pub(super) fn fit_subspace(&self,a:&Shape,z:&Shape,active:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<(usize,usize,f64)>,serde_json::Value)>>{
        Ok(subspace::fit(self,a,z,active,b,c)?.map(|fit|(fit.rows,serde_json::json!({"schema":"asterion.e04-actual-positional-basis-reconciliation/1",
            "independentSpatialFitWitnesses":fit.fit_witnesses,"independentSpatialHeldWitnesses":fit.held_witnesses,"completeReciprocalWitnesses":fit.validated_witnesses,
            "qualifiedTargetRank":fit.target_rank,"maximumRelativeDisplacementError":fit.maximum_relative_error,"independentAnatomicalMeaningClaimed":false}))))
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
        let(center,span)=shape_bounds(&shape.parts);shape.center=center;shape.span=span;shape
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
                    if let Some((source,targets,_))=oriented_frames(&a,&case,&mut b,&c)?{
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
    fn shape_bounds(parts:&[Part])->(Vec3,f64){
        let low=std::array::from_fn(|i|parts.iter().flat_map(|part|part.base.iter().map(|p|point(part.world,*p)[i])).fold(f64::INFINITY,f64::min));
        let high=std::array::from_fn(|i|parts.iter().flat_map(|part|part.base.iter().map(|p|point(part.world,*p)[i])).fold(f64::NEG_INFINITY,f64::max));
        (scale(add(low,high),0.5),norm(sub(high,low)))
    }
    fn remeshed(source:&Shape,gains:&[f64],offset:Vec3)->Shape{
        let world=[[1.4,0.,0.,offset[0]],[0.,1.4,0.,offset[1]],[0.,0.,1.4,offset[2]],[0.,0.,0.,1.]];let mut parts=Vec::new();
        for part in &source.parts{
            let mut points=part.base.clone();let mut fields=part.deltas.iter().map(|d|d.clone().expect("observed positional target")).collect::<Vec<_>>();
            let mut faces=Vec::new();for &f in &part.faces{
                let center=points.len();points.push(scale(f.into_iter().fold(ZERO,|sum,i|add(sum,part.base[i])),1./3.));
                for (field,original) in fields.iter_mut().zip(&part.deltas){let original=original.as_ref().unwrap();
                    field.push(scale(f.into_iter().fold(ZERO,|sum,i|add(sum,original[i])),1./3.));}
                faces.extend([[f[0],f[1],center],[f[1],f[2],center],[f[2],f[0],center]]);
            }
            faces.reverse();for (field,&gain) in fields.iter_mut().zip(gains){for row in field{*row=scale(*row,gain);}}
            fields.reverse();parts.push(Part{influences:vec![vec![];points.len()],palette:vec![],base:points,world,faces,deltas:fields.into_iter().map(Some).collect()});
        }
        let(center,span)=shape_bounds(&parts);Shape{node:0,name:None,default:source.default.clone(),parts,center,span}
    }
    fn complete_frame_laws(a:&Shape,z:&Shape,b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<(usize,usize,f64)>,&'static str)>>{
        let active=(0..a.default.len()).collect::<BTreeSet<_>>();let Some((source,targets,method))=oriented_frames(a,z,b,c)?else{return Ok(None)};
        let mut selected:Option<Vec<(usize,usize,f64)>>=None;
        let Some(prepared)=PreparedFrames::new(a,z,[source,targets[0]],b,c)?else{return Ok(None)};
        let probes=PreparedFrames::source_field_probes(a,source,&active,b,c)?;
        for target in targets{
            let measured=b.with_live_scope(|b|->Result<Option<Vec<(usize,usize,f64)>>>{
                if !prepared.plausible_fields(z,target,&probes,b,c)?{return Ok(None)}
                let Some(relation)=prepared.relation(a,z,[source,target],b,c)?else{return Ok(None)};
                correspond_bases(a,z,&active,Some(&relation),b,c)
            })?;
            if let Some(rows)=measured{
                if let Some(old)=&selected{if old.len()!=rows.len()||old.iter().zip(&rows).any(|(a,z)|a.0!=z.0||a.1!=z.1||(a.2-z.2).abs()>EPS*a.2.abs().max(z.2.abs())){return Ok(None)}}
                else{selected=Some(rows);}
            }
        }Ok(selected.map(|rows|(rows,method)))
    }
    #[test]fn covariance_tied_surfaces_use_geometric_facet_frames_without_weakening_field_evidence()->Result<()>{
        let points=vec![[-1.,-1.,-1.],[1.,-1.,-1.],[1.,1.,-1.],[-1.,1.,-1.],[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.]];
        let faces=vec![[0,1,2],[0,2,3],[4,6,5],[4,7,6],[0,4,5],[0,5,1],[3,2,6],[3,6,7],[0,3,7],[0,7,4],[1,5,6],[1,6,2]];
        let field=points.iter().map(|p|[0.13+0.07*p[0]+0.03*p[1],0.04*p[0]-0.11*p[2],0.09*p[1]+0.05*p[2]]).collect();
        let a=shape(points,faces,field,1.,ZERO);let c=AtomicBool::new(false);
        for k in 0..8{let mut b=Numeric::new(1<<24,1<<28);assert!(moments(&a,&mut b,&c)?.is_none());
            let z=rotated(remeshed(&a,&[1.2],[-2.,3.,1.]),0.19+k as f64*0.17,0.41,0.72);
            assert!(Relation::build(&a,&z,&mut b,&c)?.is_none());
            let (rows,method)=complete_frame_laws(&a,&z,&mut b,&c)?.ok_or("E_TEST: covariance-tied rotated physical transfer")?;
            assert_eq!(method,"reciprocal-facet-normal-sampled-surface");assert!((rows[0].2-1./1.2).abs()<1e-10);
            let mut bad=rotated(remeshed(&a,&[1.2],[-2.,3.,1.]),0.19+k as f64*0.17,0.41,0.72);
            bad.parts[0].deltas[0].as_mut().unwrap()[8][0]+=0.12;
            assert!(complete_frame_laws(&a,&bad,&mut b,&c)?.is_none());
        }Ok(())
    }
    #[test]
    #[ignore="requires independently authored authorized GLB supplied as ASTERION_TEST_TIED_SURFACE_GLB"]
    fn independently_authored_covariance_tied_morph_geometry_recovers_held_out_orientations()->Result<()>{
        let c=AtomicBool::new(false);let raw=std::fs::read(std::env::var("ASTERION_TEST_TIED_SURFACE_GLB")?)?;
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("E_TEST: embedded independent geometry")?;
        let doc=gltf::Gltf::from_slice(&raw)?.document;
        let primitive=doc.meshes().flat_map(|m|m.primitives()).find(|p|p.mode()==gltf::mesh::Mode::Triangles&&p.morph_targets().len()>1).ok_or("E_TEST: actual observed multi-target surface")?;
        let reader=primitive.reader(|_|Some(bin));let points=reader.read_positions().ok_or("E_TEST: actual independent positions")?.map(|p|p.map(f64::from)).collect::<Vec<_>>();
        let codes=reader.read_indices().ok_or("E_TEST: actual independent face incidence")?.into_u32().map(|v|v as usize).collect::<Vec<_>>();
        let faces=codes.chunks_exact(3).map(|p|[p[0],p[1],p[2]]).collect();
        let fields=reader.read_morph_targets().map(|(p,_,_)|p.ok_or("E_TEST: actual independent positional target").map(|v|v.map(|p|p.map(f64::from)).collect::<Vec<_>>())).collect::<std::result::Result<Vec<_>,_>>()?;
        let mut a=shape(points,faces,fields[0].clone(),1.,ZERO);a.default=vec![0.;fields.len()];a.parts[0].deltas=fields.into_iter().map(Some).collect();
        let mut baseline=Numeric::new(1<<27,1<<30);assert!(moments(&a,&mut baseline,&c)?.is_none(),"test source must have tied measured principal moments");
        let mut accepted=0;let mut rejected=0;let mut maximum=0f64;let mut max_work=0u64;let mut max_bytes=0u64;
        for k in 0..24{
            let angles=[0.21+k as f64*0.137,0.32+k as f64*0.077,0.61+k as f64*0.193];
            let gains=(0..a.default.len()).map(|i|0.7+(k+1)as f64*0.037+i as f64*0.23).collect::<Vec<_>>();
            let build=||rotated(remeshed(&a,&gains,[-2.,3.,1.]),angles[0],angles[1],angles[2]);
            let mut b=Numeric::new(1<<27,1<<30);let z=build();
            assert!(Relation::build(&a,&z,&mut b,&c)?.is_none());
            let (rows,method)=complete_frame_laws(&a,&z,&mut b,&c)?.ok_or("E_TEST: independent covariance-tied rotated geometry")?;
            assert_eq!(method,"reciprocal-facet-normal-sampled-surface");for (s,t,r) in rows{assert_eq!(t,a.default.len()-1-s);let error=(r-1./gains[s]).abs();maximum=maximum.max(error);assert!(error<1e-6);}
            accepted+=1;
            let mut bad_field=build();let center=a.parts[0].base.len();bad_field.parts[0].deltas[0].as_mut().unwrap()[center][2]+=a.span*0.1;
            assert!(complete_frame_laws(&a,&bad_field,&mut b,&c)?.is_none());rejected+=1;
            let mut bad_geometry=build();bad_geometry.parts[0].base[center][2]+=a.span*0.08;
            let part=&bad_geometry.parts[0];let low=std::array::from_fn(|i|part.base.iter().map(|p|point(part.world,*p)[i]).fold(f64::INFINITY,f64::min));
            let high=std::array::from_fn(|i|part.base.iter().map(|p|point(part.world,*p)[i]).fold(f64::NEG_INFINITY,f64::max));
            bad_geometry.center=scale(add(low,high),0.5);bad_geometry.span=norm(sub(high,low));
            assert!(complete_frame_laws(&a,&bad_geometry,&mut b,&c)?.is_none());rejected+=1;
            if k==0{
                let mut duplicate=build();let repeated=duplicate.parts[0].deltas[0].clone();duplicate.parts[0].deltas.push(repeated);duplicate.default.push(0.);
                assert!(complete_frame_laws(&a,&duplicate,&mut b,&c)?.is_none(),"equal receiving field ambiguity must remain unresolved");
            }
            max_work=max_work.max(b.work);max_bytes=max_bytes.max(b.peak_bytes);
        }
        eprintln!("independent authored covariance-tied model: {accepted} rotated/remeshed positives, {rejected} deceptive negatives, coefficient error={maximum:.10}, work={max_work}, peak={max_bytes}");
        assert_eq!((accepted,rejected),(24,48));Ok(())
    }
    fn mix_two(mut shape:Shape)->Shape{
        for part in &mut shape.parts{let fields=&mut part.deltas;fields.reverse();
        let first=fields[0].as_ref().unwrap().clone();let second=fields[1].as_ref().unwrap().clone();
        // B0=1.2 F0+0.2 F1; B1=0.3 F0+0.9 F1. No source
        // displacement is one scalar receiving field.
        fields[0]=Some(first.iter().zip(&second).map(|(&a,&z)|add(scale(a,1.2),scale(z,0.2))).collect());
        fields[1]=Some(first.iter().zip(&second).map(|(&a,&z)|add(scale(a,0.3),scale(z,0.9))).collect());}shape
    }
    fn expect_mixed(rows:&[(usize,usize,f64)])->f64{
        let det=1.2*0.9-0.2*0.3;let expected=[[0.9/det,-0.2/det],[-0.3/det,1.2/det]];
        assert_eq!(rows.len(),4);rows.iter().map(|&(s,t,r)|(r-expected[s][t]).abs()).fold(0.,f64::max)
    }
    #[test]fn mixed_positional_basis_qualifies_independent_regions_and_full_rank_only()->Result<()>{
        let points=vec![[-1.,-1.,-1.],[1.,-1.,-1.],[1.,1.,-1.],[-1.,1.,-1.],[-1.,-1.,1.],[1.,-1.,1.],[1.,1.,1.],[-1.,1.,1.]];
        let faces=vec![[0,1,2],[0,2,3],[4,6,5],[4,7,6],[0,4,5],[0,5,1],[3,2,6],[3,6,7],[0,3,7],[0,7,4],[1,5,6],[1,6,2]];
        let field=points.iter().map(|p|[0.13+0.07*p[0]+0.03*p[1],0.04*p[0]-0.11*p[2],0.09*p[1]+0.05*p[2]]).collect();
        let next=points.iter().map(|p|[-0.03+0.04*p[2],0.09+0.1*p[1],0.03*p[0]-0.12*p[1]]).collect();
        let mut a=shape(points,faces,field,1.,ZERO);a.default.push(0.);a.parts[0].deltas.push(Some(next));
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<28);let active=BTreeSet::from([0,1]);
        let z=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));let relation=Relation::build(&a,&z,&mut b,&c)?.unwrap();
        assert!(correspond_bases(&a,&z,&active,Some(&relation),&mut b,&c)?.is_none());
        let(rows,proof)=relation.fit_subspace(&a,&z,&active,&mut b,&c)?.ok_or("E_TEST: full-rank mixed actual basis")?;
        assert!(expect_mixed(&rows)<1e-10);assert_eq!(proof["qualifiedTargetRank"],2);assert!(proof["independentSpatialFitWitnesses"].as_u64().unwrap_or(0)>0);assert!(proof["independentSpatialHeldWitnesses"].as_u64().unwrap_or(0)>0);
        let mut rank=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));rank.parts[0].deltas[1]=rank.parts[0].deltas[0].clone();
        assert!(Relation::build(&a,&rank,&mut b,&c)?.unwrap().fit_subspace(&a,&rank,&active,&mut b,&c)?.is_none());
        let mut corrupted=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));let part=&mut corrupted.parts[0];
        let held=(a.parts[0].base.len()..part.base.len()).find(|&i|part.base[i][0]>0.5).unwrap();part.deltas[0].as_mut().unwrap()[held][1]+=0.09;
        assert!(Relation::build(&a,&corrupted,&mut b,&c)?.unwrap().fit_subspace(&a,&corrupted,&active,&mut b,&c)?.is_none());
        // Actual Motion consumer: both simultaneous donor coefficients
        // must accumulate into both receiving rest-relative coefficients.
        let mut target=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));target.default=vec![0.1,-0.05];let world=[target.parts[0].world];
        let receiver=Catalog{shapes:vec![target]};let donor=Catalog{shapes:vec![a]};
        let motion=Motion::new(&donor,&receiver,0,vec![0.,1.],vec![0.,0.,0.2,0.7],"LINEAR",&world,&mut b,&c)?.ok_or("E_TEST: production mixed positional motion")?;
        let expected=[0.1+0.2*0.9/1.02-0.7*0.3/1.02,-0.05-0.2*0.2/1.02+0.7*1.2/1.02];
        let values=motion.values(1.)?;for (a,z) in values.iter().zip(expected){assert!((f64::from(*a)-z).abs()<2e-6);}
        assert_eq!(motion.values(0.)?,vec![0.1,-0.05]);assert_eq!(motion.evidence("LINEAR",true)["actualMorphBasisSubspaceFit"]["qualifiedTargetRank"],2);
        // A newly available mixed target must not compete with an exact
        // established receiving basis, regardless of catalogue order.
        let mixed=mix_two(remeshed(&donor.shapes[0],&[1.,1.],[-2.,3.,1.]));
        let mut exact=remeshed(&donor.shapes[0],&[1.,1.],[-4.,1.,2.]);exact.node=1;
        let world=[mixed.parts[0].world,exact.parts[0].world];let receiver=Catalog{shapes:vec![mixed,exact]};
        let priority=Motion::new(&donor,&receiver,0,vec![0.,1.],vec![0.,0.,0.2,0.7],"LINEAR",&world,&mut b,&c)?.ok_or("E_TEST: exact original target outranks mixed candidate")?;
        assert_eq!(priority.target_node(),1);assert!(priority.evidence("LINEAR",true)["actualMorphBasisSubspaceFit"].is_null());assert_eq!(priority.values(1.)?,vec![0.7,0.2]);
        Ok(())
    }
    #[test]
    #[ignore="requires independently authored authorized GLB supplied as ASTERION_TEST_TIED_SURFACE_GLB"]
    fn independently_authored_morph_fields_reconcile_mixed_target_bases_with_held_out_geometry()->Result<()>{
        let c=AtomicBool::new(false);let raw=std::fs::read(std::env::var("ASTERION_TEST_TIED_SURFACE_GLB")?)?;
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().ok_or("E_TEST: embedded independent geometry")?;
        let doc=gltf::Gltf::from_slice(&raw)?.document;
        let primitive=doc.meshes().flat_map(|m|m.primitives()).find(|p|p.mode()==gltf::mesh::Mode::Triangles&&p.morph_targets().len()==2).ok_or("E_TEST: actual observed two-target evaluation surface")?;
        let reader=primitive.reader(|_|Some(bin));let points=reader.read_positions().ok_or("E_TEST: actual independent positions")?.map(|p|p.map(f64::from)).collect::<Vec<_>>();
        let codes=reader.read_indices().ok_or("E_TEST: actual independent face incidence")?.into_u32().map(|v|v as usize).collect::<Vec<_>>();
        let faces=codes.chunks_exact(3).map(|p|[p[0],p[1],p[2]]).collect();
        let fields=reader.read_morph_targets().map(|(p,_,_)|p.ok_or("E_TEST: actual independent positional target").map(|v|v.map(|p|p.map(f64::from)).collect::<Vec<_>>())).collect::<std::result::Result<Vec<_>,_>>()?;
        let mut a=shape(points,faces,fields[0].clone(),1.,ZERO);a.default=vec![0.;2];a.parts[0].deltas=fields.into_iter().map(Some).collect();
        let active=BTreeSet::from([0,1]);let mut positive=0usize;let mut negative=0usize;let mut maxerr=0f64;let mut fit=0u64;let mut held=0u64;let mut total=0u64;
        for trial in 0..12{
            let build=||rotated(mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.])),0.21+trial as f64*0.137,0.32+trial as f64*0.077,0.61+trial as f64*0.193);
            let evaluate=|z:&Shape,b:&mut Numeric|->Result<Option<(Vec<(usize,usize,f64)>,serde_json::Value)>>{
                let Some((source,targets,_))=oriented_frames(&a,z,b,&c)?else{return Ok(None)};
                let Some(prepared)=PreparedFrames::new(&a,z,[source,targets[0]],b,&c)?else{return Ok(None)};let mut law=None::<(Vec<(usize,usize,f64)>,serde_json::Value)>;
                for target in targets{
                    let candidate=b.with_live_scope(|b|->Result<Option<(Vec<(usize,usize,f64)>,serde_json::Value)>>{
                        let Some(r)=prepared.relation(&a,z,[source,target],b,&c)?else{return Ok(None)};
                        assert!(correspond_bases(&a,z,&active,Some(&r),b,&c)?.is_none());r.fit_subspace(&a,z,&active,b,&c)
                    })?;
                    if let Some((rows,proof))=candidate{if let Some((old,_))=&law{if old.len()!=rows.len()||old.iter().zip(&rows).any(|(x,y)|x.0!=y.0||x.1!=y.1||(x.2-y.2).abs()>EPS*x.2.abs().max(y.2.abs())){return Ok(None)}}else{law=Some((rows,proof));}}
                }Ok(law)
            };
            let mut b=Numeric::new(1<<27,1<<31);let direct=mix_two(remeshed(&a,&[1.,1.],[-2.+trial as f64*0.07,3.,1.]));
            let relation=Relation::build(&a,&direct,&mut b,&c)?.unwrap();assert!(correspond_bases(&a,&direct,&active,Some(&relation),&mut b,&c)?.is_none());
            let(rows,proof)=relation.fit_subspace(&a,&direct,&active,&mut b,&c)?.ok_or("E_TEST: independently authored aligned mixed receiving basis")?;
            maxerr=maxerr.max(expect_mixed(&rows));fit+=proof["independentSpatialFitWitnesses"].as_u64().unwrap();held+=proof["independentSpatialHeldWitnesses"].as_u64().unwrap();total+=proof["completeReciprocalWitnesses"].as_u64().unwrap();positive+=1;
            // Actual symmetric geometry alone has multiple different
            // admissible full-rank coefficient laws after rotation. Never
            // silently choose one just because the fit is numerically exact.
            assert!(evaluate(&build(),&mut b)?.is_none());negative+=1;
            let mut bad=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));let center=a.parts[0].base.len();bad.parts[0].deltas[1].as_mut().unwrap()[center][2]+=a.span*0.1;
            assert!(Relation::build(&a,&bad,&mut b,&c)?.unwrap().fit_subspace(&a,&bad,&active,&mut b,&c)?.is_none());negative+=1;
        }
        eprintln!("independent mixed actual authored symmetric fields: {positive} aligned positives, {negative} corrupted or orientation-ambiguous negatives, coefficient max={maxerr:.10}, independent fit={fit}, held={held}, complete={total}");
        assert_eq!((positive,negative),(12,24));assert!(maxerr<1e-6&&fit>0&&held>0&&total>0);Ok(())
    }
    #[test]
    #[ignore="requires independently authored authorized complex GLB supplied as ASTERION_TEST_COMPLEX_MORPH_GLB"]
    fn independently_authored_complex_mixed_basis_transfers_rotated_geometry()->Result<()>{
        let c=AtomicBool::new(false);let raw=std::fs::read(std::env::var("ASTERION_TEST_COMPLEX_MORPH_GLB")?)?;
        let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let doc=gltf::Gltf::from_slice(&raw)?.document;
        let mesh=doc.meshes().find(|m|m.primitives().all(|p|p.mode()==gltf::mesh::Mode::Triangles&&p.morph_targets().len()==3)).ok_or("E_TEST: actual observed complex 3-target mesh")?;let mut parts=Vec::new();
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        for p in mesh.primitives(){let r=p.reader(|_|Some(bin));let base=r.read_positions().unwrap().map(|v|v.map(f64::from)).collect::<Vec<_>>();
            let codes=r.read_indices().unwrap().into_u32().map(|v|v as usize).collect::<Vec<_>>();let faces=codes.chunks_exact(3).map(|v|[v[0],v[1],v[2]]).collect();
            let deltas=r.read_morph_targets().map(|(p,_,_)|p.map(|v|v.map(|p|p.map(f64::from)).collect())).collect();parts.push(Part{influences:vec![vec![];base.len()],palette:vec![],base,world:identity,faces,deltas});}
        let(center,span)=shape_bounds(&parts);let a=Shape{node:0,name:None,default:vec![0.;3],parts,center,span};let active=BTreeSet::from([0,1,2]);
        let mix=|mut z:Shape|{for p in &mut z.parts{let d=&mut p.deltas;d.reverse();let fields=d.iter().map(|x|x.as_ref().unwrap().clone()).collect::<Vec<_>>();
            for i in 0..3{let gain=[0.2,0.3,0.4][i];d[i]=Some(fields[i].iter().zip(&fields[(i+1)%3]).map(|(&a,&z)|add(a,scale(z,gain))).collect());}}
            z};
        let det=1.+0.2*0.3*0.4;let expected=[[1./det,-0.2/det,0.06/det],[0.12/det,1./det,-0.3/det],[-0.4/det,0.08/det,1./det]];
        let mut positive=0usize;let mut negative=0usize;let mut maxerr=0f64;let mut held=0u64;let mut fit=0u64;let mut full=0u64;
        let evaluate=|z:&Shape,b:&mut Numeric|->Result<Option<(Vec<(usize,usize,f64)>,serde_json::Value)>>{
            let Some((source,targets,_))=oriented_frames(&a,z,b,&c)?else{return Ok(None)};
            let Some(prepared)=PreparedFrames::new(&a,z,[source,targets[0]],b,&c)?else{return Ok(None)};let mut law=None::<(Vec<(usize,usize,f64)>,serde_json::Value)>;
            for target in targets{
                let candidate=b.with_live_scope(|b|->Result<Option<(Vec<(usize,usize,f64)>,serde_json::Value)>>{
                    let Some(r)=prepared.relation(&a,z,[source,target],b,&c)?else{return Ok(None)};
                    assert!(correspond_bases(&a,z,&active,Some(&r),b,&c)?.is_none());r.fit_subspace(&a,z,&active,b,&c)
                })?;
                if let Some((rows,proof))=candidate{if let Some((old,_))=&law{if old.len()!=rows.len()||old.iter().zip(&rows).any(|(x,y)|x.0!=y.0||x.1!=y.1||(x.2-y.2).abs()>EPS*x.2.abs().max(y.2.abs())){return Ok(None)}}else{law=Some((rows,proof));}}
            }Ok(law)
        };
        for trial in 0..4{
            let build=||rotated(mix(remeshed(&a,&[1.,1.,1.],[-2.,3.,1.])),0.24+trial as f64*0.22,0.45+trial as f64*0.11,0.61+trial as f64*0.13);
            let mut b=Numeric::new(1<<29,1<<35);let(rows,proof)=evaluate(&build(),&mut b)?.ok_or("E_TEST: independently authored rotated complex mixed basis")?;
            assert_eq!(rows.len(),9);for (s,t,r) in rows{maxerr=maxerr.max((r-expected[s][t]).abs());}held+=proof["independentSpatialHeldWitnesses"].as_u64().unwrap();fit+=proof["independentSpatialFitWitnesses"].as_u64().unwrap();full+=proof["completeReciprocalWitnesses"].as_u64().unwrap();positive+=1;
            let mut bad=build();bad.parts[0].deltas[0].as_mut().unwrap()[a.parts[0].base.len()][1]+=a.span*0.07;assert!(evaluate(&bad,&mut b)?.is_none());negative+=1;
        }
        eprintln!("independent complex actual morph subspace: {positive} rotated/remeshed positives, {negative} corrupted field negatives, coefficient max={maxerr:.10}, independent fit={fit}, held={held}, complete={full}");
        assert_eq!((positive,negative),(4,4));assert!(maxerr<1e-6&&held>0&&fit>0&&full>0);
        let mut target=rotated(mix(remeshed(&a,&[1.,1.,1.],[-2.,3.,1.])),0.39,0.63,0.51);target.default=vec![0.05,-0.02,0.04];let world=[target.parts[0].world];
        let receiver=Catalog{shapes:vec![target]};let donor=Catalog{shapes:vec![a]};let mut b=Numeric::new(1<<29,1<<35);
        let source_final=[0.2f32,0.15,0.3];let motion=Motion::new(&donor,&receiver,0,vec![0.,1.],vec![0.,0.,0.,source_final[0],source_final[1],source_final[2]],"LINEAR",&world,&mut b,&c)?.ok_or("E_TEST: actual independently authored mixed Motion consumer")?;
        let values=motion.values(1.)?;for t in 0..3{let wanted=f64::from(receiver.shapes[0].default[t])+(0..3).map(|s|f64::from(source_final[s])*expected[s][t]).sum::<f64>();assert!((f64::from(values[t])-wanted).abs()<2e-6);}
        assert_eq!(motion.evidence("LINEAR",true)["actualMorphBasisSubspaceFit"]["qualifiedTargetRank"],3);Ok(())
    }
    #[test]
    #[ignore="requires authored authorized morph GLB and cubic clock GLB as ASTERION_TEST_TIED_SURFACE_GLB and ASTERION_TEST_CUBIC_CLOCK_GLB"]
    fn independently_authored_cubic_clocks_retime_actual_mixed_morph_fields()->Result<()>{
        let c=AtomicBool::new(false);let raw=std::fs::read(std::env::var("ASTERION_TEST_TIED_SURFACE_GLB")?)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let doc=gltf::Gltf::from_slice(&raw)?.document;
        let p=doc.meshes().flat_map(|m|m.primitives()).find(|p|p.mode()==gltf::mesh::Mode::Triangles&&p.morph_targets().len()==2).ok_or("E_TEST: actual 2-field geometry")?;
        let r=p.reader(|_|Some(bin));let points=r.read_positions().unwrap().map(|v|v.map(f64::from)).collect::<Vec<_>>();let codes=r.read_indices().unwrap().into_u32().map(|v|v as usize).collect::<Vec<_>>();let faces=codes.chunks_exact(3).map(|p|[p[0],p[1],p[2]]).collect();
        let fields=r.read_morph_targets().map(|(p,_,_)|p.unwrap().map(|v|v.map(f64::from)).collect::<Vec<_>>()).collect::<Vec<_>>();let mut a=shape(points,faces,fields[0].clone(),1.,ZERO);a.default=vec![0.;2];a.parts[0].deltas=fields.into_iter().map(Some).collect();
        let mut target=mix_two(remeshed(&a,&[1.,1.],[-2.,3.,1.]));target.default=vec![0.03,-0.01];let world=[target.parts[0].world];let donor=Catalog{shapes:vec![a]};let receiver=Catalog{shapes:vec![target]};
        // Independent source family supplies actual authored cubic data
        // (raw coefficients of an animated channel, not claimed facial
        // meaning). Adapt its numeric law to the two observed fields.
        let raw=std::fs::read(std::env::var("ASTERION_TEST_CUBIC_CLOCK_GLB")?)?;let glb=gltf::binary::Glb::from_slice(&raw)?;let bin=glb.bin.as_deref().unwrap();let doc=gltf::Gltf::from_slice(&raw)?.document;
        let channel=doc.animations().flat_map(|a|a.channels()).find(|ch|ch.sampler().interpolation()==gltf::animation::Interpolation::CubicSpline&&ch.target().property()==gltf::animation::Property::Rotation).ok_or("E_TEST: actual independently authored cubic coefficient clock")?;
        let r=channel.reader(|_|Some(bin));let original=r.read_inputs().unwrap().collect::<Vec<_>>();let values=match r.read_outputs().unwrap(){gltf::animation::util::ReadOutputs::Rotations(v)=>v.into_f32().flat_map(|q|[q[3]*0.1,q[2]*0.1]).collect::<Vec<_>>(),_=>return Err("E_TEST: actual cubic numeric layout".into())};
        assert_eq!(values.len(),original.len()*6);assert!(values.chunks_exact(6).any(|row|row[0]!=0.||row[4]!=0.));
        let mut b=Numeric::new(1<<28,1<<31);let times=original.iter().map(|v|v+0.3).collect::<Vec<_>>();
        let motion=Motion::new(&donor,&receiver,0,times.clone(),values,"CUBICSPLINE",&world,&mut b,&c)?.ok_or("E_TEST: actual authored cubic receiving Motion")?;
        assert_eq!(motion.evidence("CUBICSPLINE",true)["actualMorphBasisSubspaceFit"]["qualifiedTargetRank"],2);
        let mut max_error=0f64;let mut baseline_error=0f64;let mut samples=0;let mut key_total=0;
        // Independently trim inside intervals, and extend beyond the actual
        // first/last knots (constant sides must not reuse live tangents).
        for (lo,hi) in [(0.47,2.13),(0.1,2.55)]{
            let frames=13;let fps=8;let duration=(frames-1)as f64/fps as f64;
            let(track,scheme)=motion.preserved_curve(lo,hi,frames,fps,false,&mut b,&c)?.ok_or("E_TEST: cubic authored portable transfer")?;
            assert_eq!(scheme,"CUBICSPLINE");assert_eq!(track.values.len(),track.times.len()*track.width*3);key_total+=track.times.len();
            // Old sampled frame fallback preserved centers only.
            let baseline=Track{node:0,path:"weights",width:2,times:(0..frames).map(|i|i as f32/fps as f32).collect(),values:(0..frames).map(|i|motion.values(lo+(hi-lo)*i as f64/(frames-1)as f64)).collect::<Result<Vec<_>>>()?.into_iter().flatten().collect()};
            for i in 0..513{let time=duration*(i as f64+0.381966011)/513.;let expected=motion.values(lo+(hi-lo)*time/duration)?;
                let actual=retarget::portable_sample(&track,scheme,time)?;let old=retarget::portable_sample(&baseline,"STEP",time)?;
                for ((&want,&actual),&old)in expected.iter().zip(&actual).zip(&old){max_error=max_error.max(f64::from((want-actual).abs()));baseline_error=baseline_error.max(f64::from((want-old).abs()));}samples+=1;
            }
            if lo<f64::from(times[0]){let t=retarget::clock_portable((f64::from(times[0])-lo)/(hi-lo)*duration,false);let i=track.times.iter().position(|v|*v==t).unwrap();assert_eq!(&track.values[i*6..i*6+2],&[0.,0.]);}
            if hi>f64::from(*times.last().unwrap()){let t=retarget::clock_portable((f64::from(*times.last().unwrap())-lo)/(hi-lo)*duration,false);let i=track.times.iter().position(|v|*v==t).unwrap();assert_eq!(&track.values[i*6+4..i*6+6],&[0.,0.]);}
        }
        eprintln!("independent authored cubic clocks and actual mixed morph fields: {samples} held-out probes, {key_total} retained cubic knots, sampled-frame max error={baseline_error:.9}, actual cubic max error={max_error:.9}");
        assert!(baseline_error>1e-3&&max_error<2e-6);Ok(())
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
