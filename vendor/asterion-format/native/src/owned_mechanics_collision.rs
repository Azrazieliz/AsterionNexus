//! Bounded continuous triangle-set collision coverage for actual file-owned
//! world-position expressions. A swept hierarchy covers every unordered pair;
//! fixed separating axes and explicit shared-topology predicates prove only
//! genuine separation. Unresolved cells are retained for actual correction.
use super::{bytes,continuous::Path,copy,interval,real,size,Budget,Result};
use interval::Range;
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_mechanics_solid.rs"]mod solid;

type Point=[Range;3];
#[derive(Clone,Copy)]struct Bounds{lower:[f64;3],upper:[f64;3],valid:bool}
impl Bounds{
    fn empty()->Self{Self{lower:[f64::INFINITY;3],upper:[f64::NEG_INFINITY;3],valid:true}}
    fn include(&mut self,point:Point,radius:f64){for axis in 0..3{let value=point[axis].add(Range::interval(-radius,radius));self.valid&=value.defined;self.lower[axis]=self.lower[axis].min(value.low);self.upper[axis]=self.upper[axis].max(value.high);}}
    fn union(mut self,other:Self)->Self{self.valid&=other.valid;for axis in 0..3{self.lower[axis]=self.lower[axis].min(other.lower[axis]);self.upper[axis]=self.upper[axis].max(other.upper[axis]);}self}
    fn separated(self,other:Self)->Option<usize>{if !self.valid||!other.valid{return None;} (0..3).find(|axis|self.upper[*axis]<other.lower[*axis]||other.upper[*axis]<self.lower[*axis])}
    fn separated_by(self,other:Self,gap:f64)->Option<usize>{
        if gap==0.{return self.separated(other);}
        if !self.valid||!other.valid{return None;}
        (0..3).find(|axis|{
            let k=*axis;
            let a=Range::exact(self.lower[k]).sub(Range::exact(other.upper[k]));
            let z=Range::exact(other.lower[k]).sub(Range::exact(self.upper[k]));
            a.defined&&a.low>gap||z.defined&&z.low>gap
        })
    }
    fn value(self)->Value{if self.valid{json!([self.lower,self.upper])}else{Value::Null}}
}
struct Triangle{vertices:[usize;3],radius:f64,bounds:Bounds}
struct Node{bounds:Bounds,start:usize,end:usize,children:Option<[usize;2]>}
struct Hierarchy{nodes:Vec<Node>,order:Vec<usize>}
impl Hierarchy{
    fn build(triangles:&[Triangle],leaf:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let capacity=triangles.len().checked_mul(2).ok_or("E_LIMIT: swept hierarchy node extent")?;
        b.reserve(bytes(capacity,std::mem::size_of::<Node>())?.checked_add(bytes(triangles.len(),std::mem::size_of::<usize>())?).ok_or("E_LIMIT: actual swept hierarchy admission")?)?;
        let mut result=Self{nodes:Vec::new(),order:(0..triangles.len()).collect()};result.nodes.try_reserve_exact(capacity)?;
        if !triangles.is_empty(){result.branch(triangles,0,triangles.len(),leaf,b,c)?;}Ok(result)
    }
    fn branch(&mut self,triangles:&[Triangle],start:usize,end:usize,leaf:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        let mut bounds=Bounds::empty();for index in &self.order[start..end]{b.charge(6,c)?;bounds=bounds.union(triangles[*index].bounds);}
        let index=self.nodes.len();self.nodes.push(Node{bounds,start,end,children:None});
        if end-start>leaf{let mut axis=0;for candidate in 1..3{if bounds.upper[candidate]-bounds.lower[candidate]>bounds.upper[axis]-bounds.lower[axis]{axis=candidate;}}
            let count=end-start;let levels=(usize::BITS-count.leading_zeros())as u64;b.charge((count as u64).checked_mul(levels+1).ok_or("E_LIMIT: swept partition work")?,c)?;
            // The chosen centroid is only a deterministic partition key. An
            // unknown bound is never interpreted as an absent primitive.
            self.order[start..end].sort_unstable_by(|a,z|{let aa=&triangles[*a].bounds;let zz=&triangles[*z].bounds;
                let ac=if aa.valid{aa.lower[axis]*0.5+aa.upper[axis]*0.5}else{0.};let zc=if zz.valid{zz.lower[axis]*0.5+zz.upper[axis]*0.5}else{0.};ac.total_cmp(&zc).then_with(||a.cmp(z))});
            let middle=start+count/2;let first=self.branch(triangles,start,middle,leaf,b,c)?;let second=self.branch(triangles,middle,end,leaf,b,c)?;self.nodes[index].children=Some([first,second]);
        }Ok(index)
    }
}
fn subtract(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i].sub(z[i]))}
fn dot(a:Point,z:Point)->Range{let mut result=Range::exact(0.);for axis in 0..3{result=result.add(a[axis].mul(z[axis]));}result}
fn cross(a:Point,z:Point)->Point{[a[1].mul(z[2]).sub(a[2].mul(z[1])),a[2].mul(z[0]).sub(a[0].mul(z[2])),a[0].mul(z[1]).sub(a[1].mul(z[0]))]}
fn plain_sub(a:[f64;3],z:[f64;3])->[f64;3]{std::array::from_fn(|i|a[i]-z[i])}
fn plain_cross(a:[f64;3],z:[f64;3])->[f64;3]{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn identity(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    if value.is_null(){return Err("E_IDENTITY: actual collision identity is absent".into());}
    let(native,encoded)=crate::native_program::canonical_extent(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let scratch=native.checked_mul(2).and_then(|v|v.checked_add(encoded.checked_mul(2)?)).ok_or("E_LIMIT: collision identity scratch")?;b.reserve(scratch)?;b.charge(scratch/16+1,c)?;
    let result=crate::operative::canonical(value)?;b.release(scratch);b.reserve(result.capacity()as u64+128)?;Ok(result)
}
fn point(source:&Value,path:&Path<'_>,time:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let coordinates=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
    let state=interval::State{coordinate:&coordinates,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
    let source=source["position"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual world-space collision position expressions")?;
    Ok([interval::evaluate(&source[0],&state,program,b,c)?,interval::evaluate(&source[1],&state,program,b,c)?,interval::evaluate(&source[2],&state,program,b,c)?])
}
fn vertices(triangle:&Triangle,sources:&[Value],path:&Path<'_>,time:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[Point;3]>{
    Ok([point(&sources[triangle.vertices[0]],path,time,u,program,b,c)?,point(&sources[triangle.vertices[1]],path,time,u,program,b,c)?,point(&sources[triangle.vertices[2]],path,time,u,program,b,c)?])
}
// For direct retained coordinates, differences commute with the actual
// linear or Hermite basis. Bound the difference before evaluating time,
// not by subtracting two independently widened swept boxes. This uses all
// defining control data (including both velocities for Hermite), so equal
// endpoints alone can never certify a deforming trajectory as rigid.
fn direct_relative_cell<const N:usize>(ids:[usize;N],sources:&[Value],path:&Path<'_>,u:Range,
    b:&mut Budget,c:&AtomicBool)->Result<Option<[Point;N]>>{
    use super::continuous::bernstein_cell;
    let mut indices=[[0usize;3];N];
    for (row,id) in ids.into_iter().enumerate(){
        let terms=sources[id]["position"].as_array().filter(|v|v.len()==3)
            .ok_or("E_BINDING: direct relative original vertex extent")?;
        for (axis,term) in terms.iter().enumerate(){
            b.charge(12,c)?;
            if term["op"]!="coordinate"{return Ok(None);}
            indices[row][axis]=size(&term["index"])?;
        }
    }
    let mut result=[[Range::exact(0.);3];N];
    let difference=|values:&[f64],i:usize,j:usize|->Result<Range>{
        let a=*values.get(i).ok_or("E_BINDING: direct original relative coordinate")?;
        let z=*values.get(j).ok_or("E_BINDING: direct original relative origin")?;
        Ok(Range::exact(a).sub(Range::exact(z)))
    };
    for row in 0..N{for axis in 0..3{
        b.charge(96,c)?;
        let i=indices[row][axis];let j=indices[0][axis];
        let q0=difference(path.previous,i,j)?;
        let q1=difference(path.current,i,j)?;
        result[row][axis]=if path.cubic{
            let v0=difference(path.previous_velocity,i,j)?;
            let v1=difference(path.current_velocity,i,j)?;
            let third=Range::exact(path.dt).div(Range::exact(3.));
            bernstein_cell([q0,q0.add(v0.mul(third)),q1.sub(v1.mul(third)),q1],u)
        }else{bernstein_cell([q0,q1],u)};
    }}
    Ok(all_defined(&result).then_some(result))
}

// A common translation is removed symbolically, not inferred from equal
// samples or subtracted as unrelated intervals. Then independent dyadic
// predicates can prove a genuinely moving oblique boundary contact.
fn literal(v:&Value)->Result<Option<f64>>{
    if v.is_number(){return Ok(Some(real(v)?));}
    if v["op"]=="constant"{return Ok(Some(real(&v["value"])?));}
    Ok(None)
}
fn translation_term(v:&Value)->Result<(f64,Option<&Value>)>{
    if let Some(number)=literal(v)?{return Ok((number,None));}
    if v["op"]=="add"{
        if let Some(args)=v["args"].as_array().filter(|v|v.len()==2){
            match(literal(&args[0])?,literal(&args[1])?){
                (Some(a),None)=>return Ok((a,Some(&args[1]))),
                (None,Some(z))=>return Ok((z,Some(&args[0]))),
                _=>{}
            }
        }
    }
    Ok((0.,Some(v)))
}
fn translated_local<const N:usize>(ids:[usize;N],sources:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<[Point;N]>>{
    let mut local=[[Range::exact(0.);3];N];let mut translated=false;
    for axis in 0..3{
        let (_,common)=translation_term(&sources[ids[0]]["position"][axis])?;
        translated|=common.is_some();
        let authority_work=match common{Some(v)=>crate::native_program::value_bytes(v,b.max_bytes,0)?,None=>0};
        for(i,id)in ids.into_iter().enumerate(){
            let (constant,term)=translation_term(&sources[id]["position"][axis])?;
            let work=crate::native_program::value_bytes(&sources[id]["position"][axis],b.max_bytes,0)?;
            b.charge(authority_work.checked_add(work).ok_or("E_LIMIT: common translation identity work")?,c)?;
            if term!=common{return Ok(None);}
            local[i][axis]=Range::exact(constant);
        }
    }
    Ok(translated.then_some(local))
}
// TwoSum accepts a coefficient reduction only when its residual is
// exactly zero. Approximate addition could manufacture a false common plane.
fn exact_sum(a:f64,z:f64)->Option<f64>{
    let s=a+z;
    if !s.is_finite(){return None;}
    let v=s-a;
    let residual=(a-(s-v))+(z-v);
    (residual==0.).then_some(s)
}
type PlaneBasis<'a>=Vec<(&'a Value,[[f64;3];6],u64)>;
fn plane_terms<'a>(expr:&'a Value,sign:f64,row:usize,axis:usize,depth:usize,maximum_depth:usize,
    base:&mut [[f64;3];6],basis:&mut PlaneBasis<'a>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(1,c)?;
    if depth>maximum_depth{return Ok(false);}
    if let Some(value)=literal(expr)?{
        let Some(sum)=exact_sum(base[row][axis],sign*value)else{return Ok(false);};
        base[row][axis]=sum;return Ok(true);
    }
    if expr["op"]=="add"{
        let Some(args)=expr["args"].as_array().filter(|v|!v.is_empty())else{return Ok(false);};
        for child in args{
            if !plane_terms(child,sign,row,axis,depth+1,maximum_depth,base,basis,b,c)?{return Ok(false);}
        }
        return Ok(true);
    }
    if let Some(args)=transform_args(expr,"sub",2){
        return Ok(plane_terms(&args[0],sign,row,axis,depth+1,maximum_depth,base,basis,b,c)?&&
            plane_terms(&args[1],-sign,row,axis,depth+1,maximum_depth,base,basis,b,c)?);
    }
    if let Some(args)=transform_args(expr,"neg",1){
        return plane_terms(&args[0],-sign,row,axis,depth+1,maximum_depth,base,basis,b,c);
    }
    let mut term=expr;let mut scale=sign;
    if let Some(args)=transform_args(expr,"mul",2){
        match (literal(&args[0])?,literal(&args[1])?){
            (Some(0.),Some(_))|(Some(_),Some(0.))=>return Ok(true),
            (Some(a),Some(z)) if a.abs()==1.||z.abs()==1.=>{
                let Some(sum)=exact_sum(base[row][axis],sign*a*z)else{return Ok(false);};
                base[row][axis]=sum;return Ok(true);
            }
            (Some(value),None)=>{term=&args[1];scale*=value;}
            (None,Some(value))=>{term=&args[0];scale*=value;}
            _=>{}
        }
    }
    if scale==0.{return Ok(true);}
    let extent=crate::native_program::value_bytes(term,b.max_bytes,0)?;
    for (known,coefficients,known_extent) in basis.iter_mut(){
        b.charge(extent.checked_add(*known_extent).ok_or("E_LIMIT: exact plane basis comparison")?,c)?;
        if *known!=term{continue;}
        let Some(sum)=exact_sum(coefficients[row][axis],scale)else{return Ok(false);};
        coefficients[row][axis]=sum;return Ok(true);
    }
    b.reserve(bytes(4,std::mem::size_of::<(&Value,[[f64;3];6],u64)>())?)?;
    let mut coefficients=[[0.;3];6];coefficients[row][axis]=scale;
    basis.push((term,coefficients,extent));Ok(true)
}
fn independently_common_plane(ids:[usize;6],sources:&[Value],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let baseline=b.live_bytes;
    let result=(||->Result<Option<usize>>{
        let mut basis=Vec::new();let mut base=[[0.;3];6];
        for (row,id) in ids.into_iter().enumerate(){for axis in 0..3{
            if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                return Ok(None);
            }
        }}
        // The dyadic predicate uses the SAME exact normal from the unchanged
        // baseline for all basis vectors, including coordinate, time and
        // nonlinear source functions. These functions need not be correlated
        // or equal across different basis slots.
        let mut axis=None;
        for (_,coefficients,_) in basis{
            let candidate=crate::native_geometry::affine_common_plane(base,coefficients,b,c)?;
            if candidate.is_none(){return Ok(None);}
            if axis.is_some()&&candidate!=axis{return Err("E_INVARIANT: independently derived common plane changed baseline normal".into());}
            axis=candidate;
        }
        Ok(axis)
    })();
    b.live_bytes=baseline;result
}

fn invariant_parallel_basis(ids:[usize;6],sources:&[Value],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<[[f64;3];6]>>{
    let baseline=b.live_bytes;
    let result=(||->Result<Option<[[f64;3];6]>>{
        let mut basis=Vec::new();let mut base=[[0.;3];6];
        for (row,id) in ids.into_iter().enumerate(){for axis in 0..3{
            if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                return Ok(None);
            }
        }}
        if basis.is_empty(){return Ok(None);}
        for (_,coefficients,_) in basis{
            if !crate::native_geometry::common_plane_shift(base,coefficients,b,c)?{return Ok(None);}
        }
        Ok(Some(base))
    })();
    b.live_bytes=baseline;result
}
fn invariant_line(ids:[usize;4],sources:&[Value],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let baseline=b.live_bytes;
    let result=(||->Result<Option<usize>>{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in ids.into_iter().enumerate(){for axis in 0..3{
            if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                return Ok(None);
            }
        }}
        let [a,z,q,w,_,_]=base;let points=[a,z,q,w];
        let Some(axis)=crate::native_geometry::common_line_axis(points,[[0.;3];4],b,c)?else{return Ok(None);};
        for (_,coefficient,_) in basis{
            let [a,z,q,w,_,_]=coefficient;
            if crate::native_geometry::common_line_axis(points,[a,z,q,w],b,c)?!=Some(axis){return Ok(None);}
        }
        Ok(Some(axis))
    })();
    b.live_bytes=baseline;result
}

// Recognize the actual surface.transform lowering, including a common
// skin palette, from the world expressions themselves. A declaration that two
// triangles move together, or agreement at sampled times, is insufficient.
type AffineMatrix<'a>=[[&'a Value;3];3];
struct CommonAffine<'a,const N:usize>{matrix:AffineMatrix<'a>,local:[Point;N]}
struct AffineBinding<'a>{matrix:AffineMatrix<'a>,offsets:[&'a Value;3]}
pub(super) fn transform_args<'a>(expr:&'a Value,op:&str,n:usize)->Option<&'a [Value]>{
    (expr["op"]==op).then(||expr["args"].as_array()).flatten().filter(|v|v.len()==n).map(Vec::as_slice)
}
fn exact_local_atom(mut term:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    // The usual no-morph term is add([constant]). Nontrivial morph
    // intercepts are not approximated by a rounded point for an exact proof.
    for _ in 0..8{
        b.charge(1,c)?;
        if let Some(value)=literal(term)?{return Ok(Some(value));}
        let Some(row)=transform_args(term,"add",1)else{return Ok(None);};
        term=&row[0];
    }
    Ok(None)
}
fn affine_vertex<'a>(source:&'a Value,binding:Option<&AffineBinding<'a>>,b:&mut Budget,c:&AtomicBool)->Result<Option<(AffineBinding<'a>,Point)>>{
    let Some(position)=source["position"].as_array()else{return Ok(None);};
    affine_position(position,binding,b,c)
}
fn affine_position<'a>(position:&'a [Value],binding:Option<&AffineBinding<'a>>,b:&mut Budget,c:&AtomicBool)->Result<Option<(AffineBinding<'a>,Point)>>{
    if position.len()!=3{return Ok(None);}
    static ABSENT:Value=Value::Null;
    let mut matrix=[[&ABSENT;3];3];let mut offsets=[&ABSENT;3];
    let mut local=[Range::exact(0.);3];
    for axis in 0..3{
        let term=&position[axis];
        b.charge(8,c)?;
        let Some(args)=transform_args(term,"add",4)else{return Ok(None);};
        offsets[axis]=&args[3];
        if let Some(expected)=binding{
            let extent=crate::native_program::value_bytes(&args[3],b.max_bytes,0)?;
            b.charge(extent,c)?;
            if expected.offsets[axis]!=offsets[axis]{return Ok(None);}
        }
        for coord in 0..3{
            let Some(mul)=transform_args(&args[coord],"mul",2)else{return Ok(None);};
            let Some(point)=exact_local_atom(&mul[1],b,c)?else{return Ok(None);};
            matrix[axis][coord]=&mul[0];
            if let Some(expected)=binding{
                let extent=crate::native_program::value_bytes(&mul[0],b.max_bytes,0)?;
                b.charge(extent,c)?;
                if expected.matrix[axis][coord]!=matrix[axis][coord]{return Ok(None);}
            }
            if axis==0{local[coord]=Range::exact(point);}
            else if local[coord].low!=point{return Ok(None);}
        }
    }
    Ok(Some((AffineBinding{matrix,offsets},local)))
}
fn common_affine<'a,const N:usize>(ids:[usize;N],sources:&'a [Value],b:&mut Budget,c:&AtomicBool)->Result<Option<CommonAffine<'a,N>>>{
    let mut binding=None;let mut local=[[Range::exact(0.);3];N];
    for (i,id) in ids.into_iter().enumerate(){
        let Some((frame,point))=affine_vertex(&sources[id],binding.as_ref(),b,c)?else{return Ok(None);};
        if binding.is_none(){binding=Some(frame);}
        local[i]=point;
    }
    Ok(binding.map(|frame|CommonAffine{matrix:frame.matrix,local}))
}
fn nonsingular(matrix:&AffineMatrix<'_>,path:&Path<'_>,time:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    let coordinates=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
    let state=interval::State{coordinate:&coordinates,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
    let mut rows=[[Range::exact(0.);3];3];
    for (i,row) in matrix.iter().enumerate(){for (j,term) in row.iter().enumerate(){
        rows[i][j]=interval::evaluate(term,&state,program,b,c)?;
    }}
    let determinant=dot(rows[0],cross(rows[1],rows[2]));
    Ok((determinant.defined&&(determinant.low>0.||determinant.high<0.)).then_some(determinant))
}
/// Bound the world metric of a shared, time-varying affine map without
/// pretending its reference coordinates are isometric. Gershgorin on
/// the directed Gram matrix bounds every displacement, so it remains
/// valid when the nearest world feature differs from the reference one.
fn common_affine_metric(matrix:&AffineMatrix<'_>,path:&Path<'_>,time:f64,u:Range,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
    b.with_live_scope(|b|{
        let coordinate=|index|path.value(index,u,false);let velocity=|index|path.value(index,u,true);
        let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
        let mut columns=[[Range::exact(0.);3];3];
        for (i,row) in matrix.iter().enumerate(){for (j,term) in row.iter().enumerate(){
            columns[j][i]=interval::evaluate(term,&state,program,b,c)?;
        }}
        let mut lower=f64::INFINITY;let mut upper=0f64;
        for i in 0..3{
            b.charge(192,c)?;
            let diagonal=columns[i].into_iter().fold(Range::exact(0.),|sum,x|sum.add(x.square()));
            let mut radius=Range::exact(0.);
            for j in 0..3{
                if i==j{continue;}
                let term=dot(columns[i],columns[j]);
                if !term.defined{return Ok(None);}
                radius=radius.add(Range::exact(term.low.abs().max(term.high.abs())));
            }
            let enclosure=diagonal.add(Range::interval(-radius.high,radius.high));
            if !enclosure.defined{return Ok(None);}
            lower=lower.min(enclosure.low);upper=upper.max(enclosure.high);
        }
        let metric=Range::interval(lower.max(0.),upper);
        Ok(metric.defined.then_some(metric))
    })
}

fn local_affine_triangle_distance(frame:&CommonAffine<'_,6>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    b.with_live_scope(|b|{
        let [a,z,q,r,s,t]=frame.local.map(|p|p.map(|v|v.low));
        let proof=crate::native_geometry::exact_triangle_envelopes([a,z,q],[r,s,t],[0.;2],None,None,b,c)?;
        Ok(Range::interval(proof.square_metres[0],proof.square_metres[1]))
    })
}

fn scene_affine_reference(sources:&[Value],world:&[Point],path:&Path<'_>,time:f64,u:Range,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<Point>,Range)>>{
    if sources.is_empty()||sources.len()!=world.len(){return Ok(None);}
    let baseline=b.live_bytes;
    let result=(||->Result<Option<(Vec<Point>,Range)>>{
        let Some((authority,first))=affine_vertex(&sources[0],None,b,c)?else{return Ok(None);};
        let Some(det)=nonsingular(&authority.matrix,path,time,u,program,b,c)?else{return Ok(None);};
        b.reserve(bytes(sources.len(),std::mem::size_of::<Point>())?)?;
        let mut points=Vec::new();points.try_reserve_exact(sources.len())?;points.push(first);
        if !all_defined(world){return Ok(None);}
        for source in &sources[1..]{
            let Some((_,local))=affine_vertex(source,Some(&authority),b,c)?else{return Ok(None);};
            points.push(local);
        }
        Ok(Some((points,det)))
    })();
    if !matches!(&result,Ok(Some(_))){b.live_bytes=baseline;}
    result
}
fn local_plane(a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let [a0,a1,a2]=a;let [z0,z1,z2]=z;
    crate::native_geometry::affine_common_plane([a0,a1,a2,z0,z1,z2].map(|p|p.map(|v|v.low)),[[0.;3];6],b,c)
}

fn all_defined(points:&[Point])->bool{points.iter().flatten().all(|coordinate|coordinate.defined)}
fn midpoint(points:[Point;3])->Option<[[f64;3];3]>{
    if points.iter().flatten().any(|v|!v.defined){return None;}Some(std::array::from_fn(|vertex|std::array::from_fn(|axis|points[vertex][axis].low*0.5+points[vertex][axis].high*0.5)))
}
/// Metric enclosure independent of any particular minimizing feature. For
/// every barycentric point, the matched point on the reference triangle
/// moves by at most its largest corner displacement, in both directions.
#[derive(Clone,Copy)]
struct SweptMetric{distance:Range,reference_squared:[f64;2],travel:[f64;2]}
impl SweptMetric{
    fn compare(self,threshold:Range,include_upper_boundary:bool)->Option<Ordering>{
        if !threshold.defined{return None;}
        if self.distance.low>threshold.high{Some(Ordering::Greater)}
        else if self.distance.high<threshold.low||include_upper_boundary&&self.distance.high==threshold.low{Some(Ordering::Less)}
        else{None}
    }
}
fn swept_metric(a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<SweptMetric>>{
    b.charge(128,c)?;
    let (Some(ar),Some(zr))=(midpoint(a),midpoint(z))else{return Ok(None);};
    let mut travel=[0.;2];
    for (side,(actual,reference)) in [(a,ar),(z,zr)].into_iter().enumerate(){
        let r=reference.map(|vertex|vertex.map(Range::exact));
        let normal=cross(subtract(r[1],r[0]),subtract(r[2],r[0]));
        // The reference need not be a realizable pose. Never call the
        // nondegenerate fixed-triangle predicates on a collapsed reference.
        if !normal.iter().any(|v|v.defined&&(v.low>0.||v.high<0.)){return Ok(None);}
        let mut maximum=0.0f64;
        for vertex in 0..3{
            let mut squared=Range::exact(0.);
            for axis in 0..3{squared=squared.add(actual[vertex][axis].sub(r[vertex][axis]).square());}
            if !squared.defined{return Ok(None);}
            maximum=maximum.max(squared.high);
        }
        let bound=interval::sqrt_range(Range::exact(maximum),b,c)?;
        if !bound.defined{return Ok(None);}
        travel[side]=bound.high;
    }
    let reference_squared=crate::native_geometry::exact_triangle_envelopes(ar,zr,[0.;2],None,None,b,c)?.square_metres;
    let reference=interval::sqrt_range(Range::interval(reference_squared[0].max(0.),reference_squared[1]),b,c)?;
    let deviation=Range::exact(travel[0]).add(Range::exact(travel[1]));
    let lower=reference.sub(deviation);let upper=reference.add(deviation);
    if !lower.defined||!upper.defined{return Ok(None);}
    Ok(Some(SweptMetric{distance:Range::interval(lower.low.max(0.),upper.high),reference_squared,travel}))
}
fn shared_separation(first:&Triangle,second:&Triangle,a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<&'static str>>{
    let mut shared=[0usize;3];let mut shared_count=0;for id in first.vertices{if second.vertices.contains(&id){shared[shared_count]=id;shared_count+=1;}}let shared=&shared[..shared_count];
    let result=(||->Result<_>{
        if shared.len()==3{return Err("E_INCONSISTENT: collision surface repeats the same three native vertex identities".into());}
        if shared.len()!=2{return Ok(None);}
        b.charge(128,c)?;let locate=|ids:&[usize;3],id|ids.iter().position(|v|*v==id).ok_or("E_INVARIANT: actual shared collision vertex");
        let origin=a[locate(&first.vertices,shared[0])?];let edge=subtract(a[locate(&first.vertices,shared[1])?],origin);
        let first_other=first.vertices.iter().position(|id|!shared.contains(id)).ok_or("E_INVARIANT: first actual incident third vertex")?;
        let second_other=second.vertices.iter().position(|id|!shared.contains(id)).ok_or("E_INVARIANT: second actual incident third vertex")?;
        let x=subtract(a[first_other],origin);let y=subtract(z[second_other],origin);
        let triple=dot(edge,cross(x,y));if triple.defined&&(triple.low>0.||triple.high<0.){return Ok(Some("shared-edge-distinct-planes"));}
        let halfspaces=dot(cross(edge,x),cross(edge,y));if halfspaces.defined&&halfspaces.high<0.{return Ok(Some("shared-edge-opposite-halfplanes"));}Ok(None)
    })();result
}
// A triangle intersects the separating plane only at the shared vertex if
// BOTH remaining vertices are strict on its side. One strict vertex on each
// side is insufficient: each triangle can still have an overlapping edge on
// the plane, including edges with different native vertex identities.
fn shared_vertex_only(first:[Range;2],second:[Range;2])->bool{
    let side=|values:[Range;2],sign:f64,strict:bool|values.iter().all(|value|{
        let lower=if sign>0.{value.low}else{-value.high};
        value.defined && if strict{lower>0.}else{lower>=0.}
    });
    [1.,-1.].into_iter().any(|sign|
        (side(first,sign,true)&&side(second,-sign,false))||
        (side(first,sign,false)&&side(second,-sign,true)))
}

/// Independent whole-cell Euclidean lower distance bound from a
/// proposed actual direction. No midpoint point or closest-feature
/// identity is trusted: project every original vertex and independently
/// separate their support intervals. Squared L2 scaling avoids the L1 padding of an
/// oblique world separation and avoids relying on normalization.
fn projected_clearance(a:[Point;3],z:[Point;3],axis:[f64;3],radius:f64,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<f64>>{
    b.charge(96,c)?;
    let magnitude=axis.iter().map(|v|v.abs()).fold(0.,f64::max);
    if !magnitude.is_finite()||magnitude==0.{return Ok(None);}
    let n=axis.map(|v|Range::exact(v/magnitude));
    let norm=dot(n,n);
    if !norm.defined||norm.low<=0.{return Ok(None);}
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let origin=a[0].map(|v|Range::exact(v.low*0.5+v.high*0.5));
    let mut support=[[f64::INFINITY,f64::NEG_INFINITY];2];
    for (side,sheet) in [a,z].into_iter().enumerate(){for point in sheet{
        b.charge(24,c)?;
        let projection=dot(subtract(point,origin),n);
        if !projection.defined{return Ok(None);}
        support[side][0]=support[side][0].min(projection.low);
        support[side][1]=support[side][1].max(projection.high);
    }}
    let gap=Range::exact(support[1][0]).sub(Range::exact(support[0][1])).low
        .max(Range::exact(support[0][0]).sub(Range::exact(support[1][1])).low);
    if gap<=0.{return Ok(None);}
    let quotient=Range::exact(gap).square().div(norm);
    let threshold=Range::exact(radius).square();
    if quotient.defined&&threshold.defined&&quotient.low>threshold.high{return Ok(Some(quotient.low));}
    // An exact positive projected distance also certifies zero-thickness
    // even if its positive square rounded to a subnormal interval at 0.
    Ok((radius==0.).then_some(0.))
}

fn separating_axis(a:[Point;3],z:[Point;3],first_mid:[[f64;3];3],second_mid:[[f64;3];3],radius:f64,shared:Option<(usize,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;3],bool)>>{
    let ae=std::array::from_fn::<_,3,_>(|i|plain_sub(first_mid[(i+1)%3],first_mid[i]));let ze=std::array::from_fn::<_,3,_>(|i|plain_sub(second_mid[(i+1)%3],second_mid[i]));
    let an=plain_cross(ae[0],ae[1]);let zn=plain_cross(ze[0],ze[1]);let mut axes=[[0.;3];17];axes[0]=an;axes[1]=zn;let mut next=2;
    for x in ae{for y in ze{axes[next]=plain_cross(x,y);next+=1;}}
    for edge in ae{axes[next]=plain_cross(an,edge);next+=1;}for edge in ze{axes[next]=plain_cross(zn,edge);next+=1;}
    for axis in axes{b.charge(128,c)?;let maximum=axis.iter().map(|v|v.abs()).fold(0.,f64::max);if !maximum.is_finite()||maximum==0.{continue;}
        // Scaling selects another actual separating direction. It does not
        // assert an exact normalization of a numerically constructed normal.
        let axis=axis.map(|value|value/maximum);let exact=axis.map(Range::exact);let length_square=dot(exact,exact);
        if !length_square.defined||length_square.high==0.{continue;}
        if let Some((ai,zi))=shared{
            let origin=a[ai];
            let av=std::array::from_fn(|i|dot(subtract(a[(ai+i+1)%3],origin),exact));
            let zv=std::array::from_fn(|i|dot(subtract(z[(zi+i+1)%3],origin),exact));
            if shared_vertex_only(av,zv){return Ok(Some((axis,true)));}
        }
        if projected_clearance(a,z,axis,radius,b,c)?.is_some(){return Ok(Some((axis,false)));}
    }Ok(None)
}

// Use an actual original incident edge as a dependent projected
// separating line. All intervals enclose the same vertex coordinates;
// exact shared vertex identities remain on their own edge, rather than
// being treated as independently uncertain copies of that endpoint.
// A strict projected half-plane exclusion implies 3D exclusion as well.
fn directed_projected_edge_separation(a:&Triangle,z:&Triangle,left:[Point;3],right:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for (first,second,p,q) in [(a,z,left,right),(z,a,right,left)]{
        for i in 0..3{
            let j=(i+1)%3;let k=(i+2)%3;
            let edge=subtract(p[j],p[i]);
            let third=cross(edge,subtract(p[k],p[i]));
            for axis in 0..3{
                b.charge(96,c)?;
                let reference=third[axis];
                if !reference.defined||!(reference.low>0.||reference.high<0.){continue;}
                let mut separated=true;
                for m in 0..3{
                    if second.vertices[m]==first.vertices[i]||second.vertices[m]==first.vertices[j]{continue;}
                    let side=cross(edge,subtract(q[m],p[i]))[axis];
                    if !side.defined||if reference.low>0.{side.high>=0.}else{side.low<=0.}{
                        separated=false;break;
                    }
                }
                if separated{return Ok(true);}
            }
        }
    }
    Ok(false)
}

/// Independent narrow phase for a complete shell whose vertex enclosures
/// were computed from another directed native path, not from sampled
/// positions or the geometry producer's expression coefficients.
pub(super) fn directed_shell_cell(points:&[[Range;3]],faces:&[[usize;3]],maximum_candidates:usize,narrow_remaining:&mut usize,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.with_live_scope(|b|{
        b.reserve(bytes(faces.len(),std::mem::size_of::<Triangle>())?)?;
        let mut triangles=Vec::new();triangles.try_reserve_exact(faces.len())?;
        for &vertices in faces{
            b.charge(128,c)?;
            let mut bounds=Bounds::empty();
            let mut a=[[Range::exact(0.);3];3];
            for (i,vertex) in vertices.into_iter().enumerate(){
                a[i]=*points.get(vertex).ok_or("E_BINDING: actual directed shell triangle vertex")?;
                bounds.include(a[i],0.);
            }
            if !bounds.valid||!cross(subtract(a[1],a[0]),subtract(a[2],a[0]))
                .iter().any(|v|v.defined&&(v.low>0.||v.high<0.)){return Ok(false);}
            triangles.push(Triangle{vertices,radius:0.,bounds});
        }
        // Sort a complete axis projection once per cell. If the next
        // lower bound is beyond this triangle's upper bound, every later
        // member is independently excluded on that axis, including pairs
        // not mentioned in the source's cap or adjacency declarations.
        let mut extent=Bounds::empty();
        for triangle in &triangles{extent=extent.union(triangle.bounds);}
        let axis=(0..3).max_by(|&a,&z|(extent.upper[a]-extent.lower[a]).total_cmp(&(extent.upper[z]-extent.lower[z])))
            .ok_or("E_INVARIANT: actual directed shell axis domain")?;
        let length=u64::try_from(triangles.len())?;
        let sort_work=length.checked_mul(u64::from(u64::BITS-length.leading_zeros())+1)
            .and_then(|n|n.checked_mul(48)).ok_or("E_LIMIT: bounded independently sorted directed shell cell")?;
        b.charge(sort_work,c)?;
        // Ordinal tie-breaking makes ambiguity and budget behavior
        // deterministic under equal intervals; no floating comparison
        // can suppress an overlapping candidate.
        b.reserve(bytes(triangles.len(),std::mem::size_of::<usize>())?)?;
        let mut order=Vec::new();order.try_reserve_exact(triangles.len())?;order.extend(0..triangles.len());
        order.sort_unstable_by(|&a,&z|triangles[a].bounds.lower[axis].total_cmp(&triangles[z].bounds.lower[axis]).then(a.cmp(&z)));
        let mut candidates=0usize;
        for (index,&ordinal) in order.iter().enumerate(){
            let a=&triangles[ordinal];
            for &other in &order[index+1..]{
                b.charge(24,c)?;
                let z=&triangles[other];
                if z.bounds.lower[axis]>a.bounds.upper[axis]{break;}
                if a.bounds.separated(z.bounds).is_some(){continue;}
                candidates=candidates.checked_add(1).ok_or("E_LIMIT: directed shell overlap candidate count")?;
                if candidates>maximum_candidates{return Ok(false);}
                *narrow_remaining=narrow_remaining.checked_sub(1)
                    .ok_or("E_LIMIT: independently decoded swept shell narrow-phase cell grant")?;
                let left=a.vertices.map(|vertex|points[vertex]);
                let right=z.vertices.map(|vertex|points[vertex]);
                let mut shared=None;let mut incidence=0;
                for ai in 0..3{for zi in 0..3{
                    if a.vertices[ai]==z.vertices[zi]{incidence+=1;shared=Some((ai,zi));}
                }}
                if shared_separation(a,z,left,right,b,c)?.is_some(){continue;}
                if directed_projected_edge_separation(a,z,left,right,b,c)?{continue;}
                if let (Some(am),Some(zm))=(midpoint(left),midpoint(right)){
                    if separating_axis(left,right,am,zm,0.,shared.filter(|_|incidence==1),b,c)?.is_some(){continue;}
                }
                if incidence==0&&swept_metric(left,right,b,c)?.is_some_and(|m|m.distance.low>0.){continue;}
                return Ok(false);
            }
        }
        Ok(true)
    })
}

// Distinct authoring vertices may meet at an isolated, persistent point.
// Neither identity equality nor agreement at the endpoints is assumed.
// For each signed cell the exact point must be present in both triangles,
// and at least one open triangle must be strictly on its side of a plane
// through that point. This rules out a hidden shared edge or area.
fn isolated_point_contact(a:[Point;3],z:[Point;3],first:&Triangle,second:&Triangle,sources:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize,[f64;3])>>{
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let nondegenerate=|t:[Point;3]|cross(subtract(t[1],t[0]),subtract(t[2],t[0]))
        .iter().any(|v|v.defined&&(v.low>0.||v.high<0.));
    if !nondegenerate(a)||!nondegenerate(z){return Ok(None);}
    let (Some(am),Some(zm))=(midpoint(a),midpoint(z))else{return Ok(None);};
    for ai in 0..3{for zi in 0..3{
        b.charge(96,c)?;
        let av=first.vertices[ai];let zv=second.vertices[zi];
        if av==zv{continue;} // Existing same-topology adjacency is separate.
        let mut same=true;
        for axis in 0..3{
            let x=a[ai][axis];let y=z[zi][axis];
            if x.low==x.high&&y.low==y.high&&x.low==y.low{continue;}
            let x=&sources[av]["position"][axis];let y=&sources[zv]["position"][axis];
            let work=crate::native_program::value_bytes(x,b.max_bytes,0)?
                .checked_add(crate::native_program::value_bytes(y,b.max_bytes,0)?)
                .ok_or("E_LIMIT: exact point-contact source comparison")?;
            b.charge(work,c)?;
            if x!=y{same=false;break;}
        }
        if !same{continue;}
        // Coordinate axes avoid dependence on a sampled construction. The
        // witness axes nominated from midpoints are only candidates; the
        // actual directed cell calculation decides the predicate.
        for axis in [[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]]{
            b.charge(96,c)?;
            let exact=axis.map(Range::exact);
            let one=std::array::from_fn(|i|dot(subtract(a[(ai+i+1)%3],a[ai]),exact));
            let two=std::array::from_fn(|i|dot(subtract(z[(zi+i+1)%3],z[zi]),exact));
            if shared_vertex_only(one,two){return Ok(Some((ai,zi,axis)));}
        }
        if let Some((axis,true))=separating_axis(a,z,am,zm,0.,Some((ai,zi)),b,c)?{
            return Ok(Some((ai,zi,axis)));
        }
    }}
    Ok(None)
}

struct MovingAxis{index:usize,direction:Point,signed_lower:f64,thickness_upper:f64}
fn moving_axis(a:[Point;3],z:[Point;3],radius:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<MovingAxis>>{
    if !all_defined(&a)||!all_defined(&z){return Ok(None);}
    let ae=std::array::from_fn::<_,3,_>(|i|subtract(a[(i+1)%3],a[i]));
    let ze=std::array::from_fn::<_,3,_>(|i|subtract(z[(i+1)%3],z[i]));
    let an=cross(ae[0],ae[1]);let zn=cross(ze[0],ze[1]);
    let mut candidates=[[Range::exact(0.);3];17];candidates[0]=an;candidates[1]=zn;
    let mut next=2;
    for x in ae{for y in ze{candidates[next]=cross(x,y);next+=1;}}
    for edge in ae{candidates[next]=cross(an,edge);next+=1;}
    for edge in ze{candidates[next]=cross(zn,edge);next+=1;}
    for (index,direction) in candidates.into_iter().enumerate(){
        b.charge(243,c)?;
        if direction.iter().any(|v|!v.defined){continue;}
        let l1=direction.into_iter().fold(Range::exact(0.),|a,v|
            a.add(Range::exact(v.low.abs().max(v.high.abs()))));
        let padding=l1.mul(Range::exact(radius));
        if !padding.defined{continue;}
        let mut forward=f64::INFINITY;let mut reverse=f64::INFINITY;let mut defined=true;
        for one in a{for two in z{
            // Shared time parameter; independent intervals only overbound
            // the actual simultaneous dot product, never pair samples from
            // different time cells or infer a constant midpoint direction.
            let product=dot(subtract(two,one),direction);
            defined&=product.defined;forward=forward.min(product.low);reverse=reverse.min(-product.high);
        }}
        let gap=forward.max(reverse);
        if defined&&gap>padding.high{
            let signed=if forward>=reverse{direction}else{direction.map(Range::neg)};
            return Ok(Some(MovingAxis{index,direction:signed,signed_lower:gap,thickness_upper:padding.high}));
        }
    }
    Ok(None)
}
// A strict edge/triangle interior crossing is a sufficient independent
// intersection witness. Directed ranges make this valid at every parameter
// in the cell; grazing, coplanarity and undecidable very small cells remain
// unresolved rather than being classified from an asserted contact.
#[path="owned_mechanics_correlated_narrow.rs"]mod correlated_narrow;
#[path="owned_mechanics_contact_area.rs"]mod contact_area;
fn edge_crossing(start:Point,end:Point,face:[Point;3])->Option<[Range;4]>{
    edge_crossing_from_differences(subtract(end,start),subtract(face[1],face[0]),
        subtract(face[2],face[0]),subtract(start,face[0]))
}
fn edge_crossing_from_differences(direction:Point,ab:Point,ac:Point,offset:Point)->Option<[Range;4]>{
    let h=cross(direction,ac);let determinant=dot(ab,h);
    if !determinant.defined||determinant.low<=0.&&determinant.high>=0.{return None;}
    let q=cross(offset,ab);
    let time=dot(ac,q);
    let u=dot(offset,h);let v=dot(direction,q);
    // Directed homogeneous complements retain the actual orientation
    // before division; 1 minus wide quotients can erase genuine inside
    // support, even though each barycentric complement has a strict sign.
    let w=determinant.sub(u).sub(v);
    let rest=determinant.sub(time);
    let values=[time,u,v,w,rest];
    let sign=if determinant.low>0.{1.}else{-1.};
    if values.iter().all(|value|value.defined&&(if sign>0.{value.low}else{-value.high})>0.){
        let inside=|value:Range|{
            let v=value.div(determinant);
            if !v.defined{return v;}
            Range::interval(v.low.max(0.),v.high.min(1.))
        };
        let confirmed=[time,u,v,w].map(inside);
        if confirmed.iter().all(|v|v.defined){return Some(confirmed);}
    }
    let [t,u,v]=[time,u,v].map(|value|value.div(determinant));
    let w=Range::exact(1.).sub(u).sub(v);
    let confirmed=[t,u,v,w];
    (t.high<1.&&confirmed.iter().all(|value|value.defined&&value.low>0.)).then_some(confirmed)
}

fn transverse_crossing(a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize,[Range;4])>>{
    for (side,(edges,face)) in [(a,z),(z,a)].into_iter().enumerate(){
        for edge in 0..3{
            b.charge(384,c)?;
            if let Some(bounds)=edge_crossing(edges[edge],edges[(edge+1)%3],face){
                return Ok(Some((side,edge,bounds)));
            }
        }
    }
    Ok(None)
}
// Strict positive-area coplanar intersection, independently enclosed over a
// full path cell. The plane coordinate must be proved exactly equal by
// constant interval values or identical owned expressions, not be merely
// near coplanar at a sampled midpoint. A contact patch is not evidence
// of solid penetration, authorized load-bearing contact, or permission to
// bypass a mechanical constraint.
fn coplanar_contact(a:[Point;3],z:[Point;3],common:[bool;3],projected_axis:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,&'static str,usize,usize)>>{
    b.charge(96,c)?;
    let plane=projected_axis.or_else(||(0..3).find(|axis|{
        let k=*axis;
        let level=a[0][k].low;
        a.iter().chain(&z).all(|p|p[k].defined&&(common[k]||p[k].low==level&&p[k].high==level))
    }));
    let Some(axis)=plane else{return Ok(None)};
    let project=|p:Point|[p[(axis+1)%3],p[(axis+2)%3]];
    let a=a.map(project);let z=z.map(project);
    let orient=|x:[Range;2],y:[Range;2],p:[Range;2]|y[0].sub(x[0]).mul(p[1].sub(x[1])).sub(y[1].sub(x[1]).mul(p[0].sub(x[0])));
    let sign=|v:Range|if v.defined&&v.low>0.{1}else if v.defined&&v.high<0.{-1}else{0};
    let aa=sign(orient(a[0],a[1],a[2]));let zz=sign(orient(z[0],z[1],z[2]));
    if aa==0||zz==0{return Ok(None);}
    let inside=|p:[Range;2],face:[[Range;2];3],winding:i32|(0..3).all(|i|sign(orient(face[i],face[(i+1)%3],p))==winding);
    for(side,(source,target,winding))in [(a,z,zz),(z,a,aa)].into_iter().enumerate(){
        for(v,p)in source.into_iter().enumerate(){
            b.charge(192,c)?;
            if inside(p,target,winding){return Ok(Some((axis,"vertex-in-open-face",side,v)));}
        }
        let centroid=std::array::from_fn(|k|source[0][k].add(source[1][k]).add(source[2][k]).div(Range::exact(3.)));
        b.charge(192,c)?;
        if inside(centroid,target,winding){return Ok(Some((axis,"centroid-in-open-face",side,0)));}
    }
    for i in 0..3{
        for j in 0..3{
            b.charge(256,c)?;
            let p=a[i];let q=a[(i+1)%3];let x=z[j];let y=z[(j+1)%3];
            if sign(orient(p,q,x))*sign(orient(p,q,y))<0&&sign(orient(x,y,p))*sign(orient(x,y,q))<0{
                return Ok(Some((axis,"proper-planar-edge-crossing",i,j)));
            }
        }
    }
    Ok(None)
}
/// Strict directed SAT for the two independent finite projected triangles.
/// Each actual edge supplies a necessary separating direction, and the
/// opposing vertices supply interval-certified attainable projections.
/// No single nearest vertex or edge must stay active through the cell.
fn projected_sat_overlap(a:[Point;3],z:[Point;3],an:Point,zn:Point,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for (source,other,n) in [(a,z,an),(z,a,zn)]{
        for i in 0..3{
            b.charge(320,c)?;
            let p=source[i];let edge=subtract(source[(i+1)%3],p);
            let project=|vertex|dot(n,cross(edge,subtract(vertex,p)));
            // The two source endpoints have projection exactly zero.
            // The third is strictly positive for an oriented nondegenerate
            // source. The opposite domain must strictly span the interior
            // of this interval regardless of which corner is extremal.
            let height=project(source[(i+2)%3]);
            if !height.defined||height.low<=0.{return Ok(false);}
            let mut above_zero=false;let mut below_height=false;
            for vertex in other{
                let bound=project(vertex);
                above_zero|=bound.defined&&bound.low>0.;
                below_height|=bound.defined&&bound.high<height.low;
            }
            if !above_zero||!below_height{return Ok(false);}
        }
    }
    Ok(true)
}

// Once the enclosing source law independently establishes parallel
// support planes with invariant normal gap, an in-plane signed edge
// function ignores the other's perpendicular displacement. Strict open
// overlap may be witnessed by a vertex, centroid, or proper edge crossing;
// neither centroid needs to be inside the other finite triangle.
fn opposed_projected_area(a:[Point;3],z:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(896,c)?;
    let normal=|p:[Point;3]|cross(subtract(p[1],p[0]),subtract(p[2],p[0]));
    let (a_normal,z_normal)=(normal(a),normal(z));
    let opposing=dot(a_normal,z_normal);
    let toward_z=dot(a_normal,subtract(z[0],a[0]));
    if !opposing.defined||opposing.high>=0.||!toward_z.defined||toward_z.low<=0.{return Ok(false);}
    if projected_sat_overlap(a,z,a_normal,z_normal,b,c)?{return Ok(true);}
    let edge_side=|a:Point,z:Point,p:Point,n:Point|dot(n,cross(subtract(z,a),subtract(p,a)));
    let inside=|p:Point,target:[Point;3],n:Point|{
        (0..3).all(|edge|{
            let side=edge_side(target[edge],target[(edge+1)%3],p,n);
            side.defined&&side.low>0.
        })
    };
    for (source,target,n) in [(a,z,z_normal),(z,a,a_normal)]{
        for p in source{
            b.charge(192,c)?;
            if inside(p,target,n){return Ok(true);}
        }
        let centroid=std::array::from_fn(|i|source[0][i].add(source[1][i]).add(source[2][i]).div(Range::exact(3.)));
        b.charge(192,c)?;
        if inside(centroid,target,n){return Ok(true);}
    }
    let opposite=|a:Range,z:Range|a.defined&&z.defined&&(a.low>0.&&z.high<0.||z.low>0.&&a.high<0.);
    for i in 0..3{for j in 0..3{
        b.charge(384,c)?;
        let p=a[i];let q=a[(i+1)%3];let x=z[j];let y=z[(j+1)%3];
        if opposite(edge_side(p,q,x,a_normal),edge_side(p,q,y,a_normal))
            &&opposite(edge_side(x,y,p,z_normal),edge_side(x,y,q,z_normal)){
            return Ok(true);
        }
    }}
    Ok(false)
}
fn supported_edge_contact(a:[Point;3],z:[Point;3],i:usize,j:usize,axis:usize,closed_anchor:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(192,c)?;
    let ends_a=[a[i][axis],a[(i+1)%3][axis]];let ends_z=[z[j][axis],z[(j+1)%3][axis]];
    if ends_a.iter().chain(&ends_z).any(|v|!v.defined){return Ok(None);}
    let min_upper=|edges:[Range;2]|edges[0].high.min(edges[1].high);
    let max_lower=|edges:[Range;2]|edges[0].low.max(edges[1].low);
    let overlap=Range::exact(max_lower(ends_a).min(max_lower(ends_z)))
        .sub(Range::exact(min_upper(ends_a).max(min_upper(ends_z))));
    // A common exact source point proves nonempty closed overlap even
    // when an independent positive-width projection is unavailable.
    // It never exempts the open faces or proves a nonzero contact area.
    if (!overlap.defined||overlap.low<=0.)&&!closed_anchor{return Ok(None);}
    let direction=subtract(a[(i+1)%3],a[i]);
    let first=cross(direction,subtract(a[(i+2)%3],a[i]));
    let second=cross(direction,subtract(z[(j+2)%3],z[j]));
    let opposing=dot(first,second);
    // In the coplanar case this keeps the open faces on opposite sides
    // of the common line. Noncoplanar sheets meet on at most the line.
    Ok((opposing.defined&&opposing.high<0.).then_some(if overlap.defined{overlap.low.max(0.)}else{0.}))
}

fn singleton_contact(a:[Point;3],a_ids:[usize;3],z:[Point;3],z_ids:[usize;3],b:&mut Budget,c:&AtomicBool)->Result<Option<&'static str>>{
    if a.iter().chain(&z).flatten().any(|v|!v.defined||v.low!=v.high){return Ok(None);}
    crate::native_geometry::singleton_boundary_contact(a.map(|p|p.map(|v|v.low)),a_ids,
        z.map(|p|p.map(|v|v.low)),z_ids,b,c)
}
fn contact_gap(policy:&Value)->Result<Option<f64>>{
    policy.get("contactObservationMetres").map(|value|{
        let gap=real(value)?;
        if gap<0.{return Err("E_TYPE: nonnegative signed contact observation distance".into());}
        Ok(gap)
    }).transpose()
}
fn upper_distance(a:Point,z:Point)->Option<Range>{
    let delta=subtract(a,z);
    let bound=delta.into_iter().fold(Range::exact(0.),|sum,value|sum.add(value.square()));
    bound.defined.then_some(bound)
}
// Midpoints select an actual barycentric candidate only. Membership and
// distance are independently checked using directed interval arithmetic.
fn float_dot(a:[f64;3],z:[f64;3])->f64{
    a.into_iter().zip(z).map(|(x,y)|x*y).sum()
}
fn unit_candidate(v:f64)->Option<f64>{(v.is_finite()&&(0. ..=1.).contains(&v)).then_some(v)}
fn point_segment_candidate(point:[f64;3],start:[f64;3],end:[f64;3])->Option<f64>{
    let d=plain_sub(end,start);let length=float_dot(d,d);
    if length<=0.||!length.is_finite(){return None;}
    unit_candidate(float_dot(plain_sub(point,start),d)/length)
}
fn segment_pair_candidate(a:[f64;3],b:[f64;3],z:[f64;3],w:[f64;3])->Option<[f64;2]>{
    let u=plain_sub(b,a);let v=plain_sub(w,z);let s=plain_sub(a,z);
    let uu=float_dot(u,u);let vv=float_dot(v,v);let uv=float_dot(u,v);
    let us=float_dot(u,s);let vs=float_dot(v,s);
    let determinant=uu*vv-uv*uv;
    if determinant<=0.||!determinant.is_finite(){return None;}
    Some([unit_candidate((uv*vs-vv*us)/determinant)?,unit_candidate((uu*vs-uv*us)/determinant)?])
}
fn segment_point(a:Point,z:Point,t:f64)->Point{
    std::array::from_fn(|i|a[i].add(z[i].sub(a[i]).mul(Range::exact(t))))
}
fn projected_weights(point:[f64;3],face:[[f64;3];3])->Option<[f64;2]>{
    let u=plain_sub(face[1],face[0]);let v=plain_sub(face[2],face[0]);let z=plain_sub(point,face[0]);
    let uu=float_dot(u,u);let vv=float_dot(v,v);let uv=float_dot(u,v);let uz=float_dot(u,z);let vz=float_dot(v,z);
    let determinant=uu*vv-uv*uv;
    if determinant<=0.||!determinant.is_finite(){return None;}
    let x=(vv*uz-uv*vz)/determinant;let y=(uu*vz-uv*uz)/determinant;
    let sum=Range::exact(x).add(Range::exact(y));
    (x>=0.&&y>=0.&&sum.defined&&sum.high<=1.).then_some([x,y])
}
fn proximity(a:[Point;3],z:[Point;3],gap:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let(mut ab,mut zb)=(Bounds::empty(),Bounds::empty());
    for point in a{ab.include(point,0.);}for point in z{zb.include(point,0.);}
    if let Some(axis)=ab.separated_by(zb,gap){return Ok(Some(json!({"state":"far","boundingAxis":axis})));}
    if let (Some(am),Some(zm))=(midpoint(a),midpoint(z)){
        // Standard separating directions prove some oblique far-field
        // cases even when no axis-aligned box or common finite feature
        // survives the whole interval. Try nearer-pair directions below
        // if these ordinary feature normals do not establish the bound.
        if let Some((axis,false))=separating_axis(a,z,am,zm,gap,None,b,c)?{
            return Ok(Some(json!({"state":"far","cause":"directed-finite-support-projection","separatingDirection":axis})));
        }
    }
    let squared=Range::exact(gap).square();
    if !squared.defined{return Ok(None);}
    for (i,p) in a.into_iter().enumerate(){for (j,q) in z.into_iter().enumerate(){
        b.charge(96,c)?;
        if let Some(bound)=upper_distance(p,q).filter(|v|v.high<=squared.low){
            return Ok(Some(json!({"state":"within-distance","vertices":[i,j],"distanceUpperSquaredSquareMetres":bound.high})));
        }
    }}
    for (side,(points,face)) in [(a,z),(z,a)].into_iter().enumerate(){
        let (Some(points_mid),Some(face_mid))=(midpoint(points),midpoint(face))else{continue;};
        let u=subtract(face[1],face[0]);let v=subtract(face[2],face[0]);
        for (vertex,point) in points.into_iter().enumerate(){
            b.charge(192,c)?;
            if let Some([alpha,beta])=projected_weights(points_mid[vertex],face_mid){
                let target=std::array::from_fn(|i|face[0][i].add(u[i].mul(Range::exact(alpha))).add(v[i].mul(Range::exact(beta))));
                if let Some(bound)=upper_distance(point,target).filter(|v|v.high<=squared.low){
                    return Ok(Some(json!({"state":"within-distance","pointTriangleSide":side,"localVertex":vertex,
                        "faceCoordinates":[alpha,beta],"distanceUpperSquaredSquareMetres":bound.high})));
                }
                let candidate=std::array::from_fn(|k|face_mid[0][k]+alpha*(face_mid[1][k]-face_mid[0][k])
                    +beta*(face_mid[2][k]-face_mid[0][k]));
                let direction=plain_sub(candidate,points_mid[vertex]);
                if let Some(bound)=projected_clearance(a,z,direction,gap,b,c)?{
                    return Ok(Some(json!({"state":"far","cause":"directed-finite-support-projection",
                        "separatingDirection":direction,"distanceLowerSquaredSquareMetres":bound})));
                }
            }
            for edge in 0..3{
                b.charge(128,c)?;
                let end=(edge+1)%3;
                if let Some(t)=point_segment_candidate(points_mid[vertex],face_mid[edge],face_mid[end]){
                    let target=segment_point(face[edge],face[end],t);
                    if let Some(bound)=upper_distance(point,target).filter(|v|v.high<=squared.low){
                        return Ok(Some(json!({"state":"within-distance","pointTriangleSide":side,"localVertex":vertex,
                            "edge":[edge,end],"edgeParameter":t,"distanceUpperSquaredSquareMetres":bound.high})));
                    }
                }
            }
        }
    }
    if let(Some(am),Some(zm))=(midpoint(a),midpoint(z)){
        for i in 0..3{for j in 0..3{
            b.charge(256,c)?;
            let ie=(i+1)%3;let je=(j+1)%3;
            if let Some([u,v])=segment_pair_candidate(am[i],am[ie],zm[j],zm[je]){
                let point=segment_point(a[i],a[ie],u);let target=segment_point(z[j],z[je],v);
                if let Some(bound)=upper_distance(point,target).filter(|r|r.high<=squared.low){
                    return Ok(Some(json!({"state":"within-distance","edges":[[i,ie],[j,je]],
                        "edgeParameters":[u,v],"distanceUpperSquaredSquareMetres":bound.high})));
                }
            }
        }}
    }
    Ok(None)
}
#[derive(Clone,Copy)]struct Segment{low:f64,high:f64,depth:usize}
fn primitive(index:usize,triangle:&Triangle,sources:&[Value],path:&Path<'_>,time:f64,program:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let limit=size(&policy["maximumIntervals"])?;let depth=size(&policy["maximumDepth"])?;let width=real(&policy["minimumParameterWidth"])?;
    if limit==0||depth==0||depth>53||width<=0.||width>1.{return Err("E_TYPE: actual primitive interval policy".into());}
    let extent=limit.checked_add(depth).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: actual primitive partition extent")?;
    b.reserve(bytes(depth+2,std::mem::size_of::<Segment>())?.checked_add(bytes(extent,3072)?).ok_or("E_LIMIT: primitive proof admission")?)?;
    let local=translated_local(triangle.vertices,sources,b,c)?;
    let affine=if local.is_none(){common_affine(triangle.vertices,sources,b,c)?}else{None};
    let mut pending=Vec::new();pending.try_reserve_exact(depth+2)?;pending.push(Segment{low:0.,high:1.,depth:0});let mut records=Vec::new();records.try_reserve_exact(extent)?;let mut visited=0;let mut valid=true;
    let area=|positions:[Point;3]|{
        let normal=cross(subtract(positions[1],positions[0]),subtract(positions[2],positions[0]));dot(normal,normal)
    };
    let mut relative_source=None;
    while let Some(segment)=pending.pop(){b.charge(1,c)?;let mut frame_bound=None;let mut reference_area=None;let mut source_relative_area=false;
        let bound=if visited<limit{visited+=1;let u=Range::interval(segment.low,segment.high);
            let world=vertices(triangle,sources,path,time,u,program,b,c)?;
            let mut bound=area(if all_defined(&world){local.unwrap_or(world)}else{world});
            if (!bound.defined||bound.low<=0.)&&all_defined(&world){
                if let Some(frame)=&affine{
                    let reference=area(frame.local);
                    if reference.defined&&reference.low>0.{
                        frame_bound=nonsingular(&frame.matrix,path,time,u,program,b,c)?;
                        if frame_bound.is_some(){reference_area=Some([reference.low,reference.high]);}
                    }
                }
                if frame_bound.is_none(){
                    // A native mesh can own separate coordinate indices
                    // for each moving point, including immersed rigid
                    // solids. Independently reduce the retained path basis.
                    if let Some(local)=direct_relative_cell(triangle.vertices,sources,path,u,b,c)?{
                        let tight=area(local);
                        if tight.defined&&tight.low>0.{bound=tight;source_relative_area=true;}
                    }
                }
                if frame_bound.is_none()&&(!bound.defined||bound.low<=0.){
                    if relative_source.is_none(){
                        let [a,z,w]=triangle.vertices;
                        relative_source=Some(correlated_narrow::Source::read([a,z,w,a,z,w],sources,
                            size(&program["maximumExpressionDepth"])?,b,c)?);
                    }
                    if let Some(Some(model))=&relative_source{
                        let (tight,used)=b.with_live_scope(|b|{
                            b.reserve(bytes(2,std::mem::size_of::<correlated_narrow::Cell>())?)?;
                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                            let Some(cell)=model.enclose(&state,program,b,c)?else{return Ok((bound,false));};
                            let area=cell.first_triangle_area();
                            let narrowed=if area.defined&&bound.defined{
                                Range::interval(area.low.max(bound.low),area.high.min(bound.high))
                            }else{area};
                            if !narrowed.defined{return Ok((bound,false));}
                            Ok((narrowed,true))
                        })?;
                        bound=tight;source_relative_area=used;
                    }
                }
            }
            bound
        }else{Range{low:f64::NEG_INFINITY,high:f64::INFINITY,defined:false}};
        let proved=(bound.defined&&bound.low>0.)||frame_bound.is_some();
        if !proved&&visited<limit&&segment.depth<depth&&segment.high-segment.low>width{let middle=segment.low+(segment.high-segment.low)*0.5;
            if middle>segment.low&&middle<segment.high{pending.push(Segment{low:middle,high:segment.high,depth:segment.depth+1});pending.push(Segment{low:segment.low,high:middle,depth:segment.depth+1});continue;}}
        valid&=proved;records.push(json!({"parameter":[segment.low,segment.high],"depth":segment.depth,"squaredDoubleAreaBound":if bound.defined{Some([bound.low,bound.high])}else{None},
            "commonAffineDeterminantBound":frame_bound.map(|v|[v.low,v.high]),"referenceSquaredDoubleAreaBound":reference_area,
            "sourceCorrelatedMovingArea":source_relative_area,
            "classification":if proved{"proved-nondegenerate"}else if bound.defined&&bound.high==0.{"proved-degenerate"}else{"unresolved"}}));
    }
    b.reserve(4096)?;Ok(json!({"triangle":index,"state":if valid{"proved"}else{"unresolved"},"coverageComplete":true,"intervals":records}))
}
fn shared_plane_expression(a:&Triangle,z:&Triangle,sources:&[Value],b:&mut Budget,c:&AtomicBool)->Result<[bool;3]>{
    let mut matched=[true;3];
    for axis in 0..3{
        let first=&sources[a.vertices[0]]["position"][axis];
        for id in a.vertices.into_iter().skip(1).chain(z.vertices){
            let next=&sources[id]["position"][axis];
            let work=crate::native_program::value_bytes(first,b.max_bytes,0)?
                .checked_add(crate::native_program::value_bytes(next,b.max_bytes,0)?).ok_or("E_LIMIT: planar expression identity work")?;
            b.charge(work,c)?;
            if first!=next{matched[axis]=false;break;}
        }
    }
    Ok(matched)
}
#[derive(Clone,Copy)]
struct BoundaryLaw<'a>{id:&'a str,vertex_anchors:Option<(usize,usize)>,anchor_rows:Option<[[f64;3];2]>,
    sliding_normal:Option<SlidingNormal>,frictionless_finite_patch:bool,prescribed_friction_patch:bool,ordered_second_face:Option<usize>,
    moving_edge_event:Option<super::edge_impact_binding::EdgeBinding>,
    moving_cartesian_face:Option<super::cartesian_face_slide::Chart>,transition_endpoint:Option<bool>,
    impact_rotation_chart:Option<super::cartesian_face_slide::Chart>,
    passive_rotating_departure:bool,
    rotating_deforming_bearing:Option<super::cartesian_face_slide::Chart>,measured_terminal_material:bool}
pub(in crate::owned_mechanics) use anchored_edge_contact::deforming_edge_normal_sources;
#[derive(Clone,Copy)]
struct SlidingNormal{direction:[f64;3],signed_fixed_cross:bool,coulomb:bool,prescribed_axial:bool,deforming:bool,authored_pair_reversed:bool}
fn anchor_row(value:&Value)->Option<[f64;3]>{
    let values=value.as_array().filter(|v|v.len()==3)?;
    Some([values[0].as_f64()?,values[1].as_f64()?,values[2].as_f64()?])
}
fn invariant_normal_covector_axes(a:&Triangle,z:&Triangle,source:&[Value],weights:[[f64;3];2],
    b:&mut Budget,c:&AtomicBool)->Result<[bool;3]>{
    // Exact barycentric totals are required: otherwise even an identical
    // normal motion on every corner would rescale the virtual-work load.
    for row in weights{
        if row.iter().any(|w|!w.is_finite()||*w<0.)||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{
            return Ok([false;3]);
        }
    }
    let mut axes=[true;3];
    for (axis,uniform) in axes.iter_mut().enumerate(){for face in [a,z]{
        let term=&source[face.vertices[0]]["position"][axis];
        for &vertex in &face.vertices[1..]{
            let other=&source[vertex]["position"][axis];
            let work=crate::native_program::value_bytes(other,b.max_bytes,0)?
                .checked_add(crate::native_program::value_bytes(term,b.max_bytes,0)?)
                .ok_or("E_LIMIT: actual finite normal covector source")?;
            b.charge(work,c)?;
            if term!=other{*uniform=false;break;}
        }
        if !*uniform{break;}
    }}
    Ok(axes)
}
/// Compile the already source-bound original focal/face contact for
/// numerical XPBD. Retained collision/force certificates reopen the full
/// original pair independently and do not trust this compact projection.
pub(super) fn prepare_fixed_normal_gap<'a>(point:[&'a Value;3],body:[[&'a Value;3];3],direction:[f64;3],
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<super::cartesian_face_slide::FixedNormalGap<'a>>>{
    let gap=b.with_live_scope(|b|{
        let Some(source)=correlated_narrow::Source::read_bound_positions([point,point,point,body[0],body[1],body[2]],
            size(&program["maximumExpressionDepth"])?,b,c)?else{return Ok(None);};
        source.prepare_fixed_normal_gap(direction,b,c)
    })?;
    if let Some(row)=&gap{b.reserve(row.held()?)?;}
    Ok(gap)
}
struct FixedObliquePatch<'a>{projection_axis:usize,separation_terms:Vec<&'a Value>}
fn fixed_oblique_patch<'a>(ids:[usize;6],source:&'a [Value],weights:[[f64;3];2],maximum_depth:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<FixedObliquePatch<'a>>>{
    for row in weights{
        if row.iter().any(|w|!w.is_finite()||*w<0.)||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(None);}
    }
    let result=b.with_live_scope(|b|{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in ids.into_iter().enumerate(){for axis in 0..3{
            if !plane_terms(&source[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                return Ok(None);
            }
        }}
        let Some(projection_axis)=crate::native_geometry::affine_common_plane(base,[[0.;3];6],b,c)?else{return Ok(None);};
        // Degeneracy is rejected independently on every retained cell. Here
        // both baseline faces are explicitly nondegenerate to pin the same
        // fixed plane, not a compatible but otherwise arbitrary normal.
        let double=|rows:[[f64;3];6],side:usize|std::array::from_fn(|i|rows[side*3+i%3]);
        if crate::native_geometry::affine_common_plane(double(base,1),[[0.;3];6],b,c)?.is_none(){return Ok(None);}
        let mut separation_terms=Vec::new();b.reserve(bytes(basis.len(),16)?)?;
        separation_terms.try_reserve_exact(basis.len())?;
        for (term,coefficients,_) in basis{
            for side in 0..2{
                // Independent source displacement from each basis can
                // translate the face normally, but relative displacements
                // within a face must be tangent to the exact baseline.
                if crate::native_geometry::affine_common_plane(double(base,side),double(coefficients,side),b,c)?.is_none(){
                    return Ok(None);
                }
            }
            if crate::native_geometry::affine_common_plane(base,coefficients,b,c)?.is_none(){
                separation_terms.push(term);
            }
        }
        Ok(Some(FixedObliquePatch{projection_axis,separation_terms}))
    })?;
    if let Some(value)=result.as_ref(){b.reserve(bytes(value.separation_terms.capacity(),16)?.checked_add(128).ok_or("E_LIMIT: oblique finite patch model")?)?;}
    Ok(result)
}
struct PrescribedPatch<'a>{matrix:AffineMatrix<'a>,translations:[[&'a Value;3];2],projection_axis:usize,
    reference:[[Point;3];2],local_translations:Option<[[&'a Value;3];2]>}
fn exact_rotated_translation_pair<'a>(a:&AffineBinding<'a>,z:&AffineBinding<'a>,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<[[&'a Value;3];2]>>{
    static ABSENT:Value=Value::Null;
    let mut local=[[&ABSENT;3];2];
    let same=|x:&Value,y:&Value,b:&mut Budget|->Result<bool>{
        let work=crate::native_program::value_bytes(x,b.max_bytes,0)?
            .checked_add(crate::native_program::value_bytes(y,b.max_bytes,0)?)
            .ok_or("E_LIMIT: exact prescribed translation expression comparison")?;
        b.charge(work,c)?;Ok(x==y)
    };
    for world in 0..3{
        let (Some(first),Some(second))=(transform_args(a.offsets[world],"add",4),
            transform_args(z.offsets[world],"add",4)) else{return Ok(None);};
        // A shared world offset is irrelevant. Every other displacement
        // must be the same actual rotation times the face's local shift.
        if !same(&first[3],&second[3],b)?{return Ok(None);}
        for (face,args) in [first,second].into_iter().enumerate(){for axis in 0..3{
            let Some(factors)=transform_args(&args[axis],"mul",2)else{return Ok(None);};
            if !same(&factors[0],a.matrix[world][axis],b)?{return Ok(None);}
            if world==0{local[face][axis]=&factors[1];}
            else if !same(local[face][axis],&factors[1],b)?{return Ok(None);}
        }}
    }
    Ok(Some(local))
}
fn prescribed_time_expression(expr:&Value,depth:usize,maximum:usize,time:&mut bool,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(6,c)?;
    if depth>maximum||matches!(expr["op"].as_str(),Some("coordinate"|"velocity")){return Ok(false);}
    *time|=expr["op"]=="time";
    if let Some(args)=expr["args"].as_array(){for term in args{
        if !prescribed_time_expression(term,depth+1,maximum,time,b,c)?{return Ok(false);}
    }}
    Ok(true)
}
fn axial_position_expression(expr:&Value,depth:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(6,c)?;
    if depth>maximum||expr["op"]=="velocity"{return Ok(false);}
    if let Some(args)=expr["args"].as_array(){for term in args{
        if !axial_position_expression(term,depth+1,maximum,b,c)?{return Ok(false);}
    }}
    Ok(true)
}
struct AxialCrossedEdges<'a>{
    angle:&'a Value,
    reference:[[Point;3];2],
    shifts:[[&'a Value;3];2],
    axis:usize,
}
pub(super) fn nominate_swept_source_focal(points:[[&Value;3];6],chart:super::cartesian_face_slide::Chart,path:&Path<'_>,
    time:f64,limits:[usize;2],program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Value)>>{
    let independent_corner=if chart.independent_body(){
        if !chart.material_carrier()||chart.independent_axial_impact(){return Ok(None);}
        let Some(corner)=super::rotating_face::independently_recentered_original_corner(points,b,c)?else{return Ok(None);};
        Some(corner)
    }else{None};
    let mut eligible=[true;3];
    let mut reference=independent_corner.unwrap_or(0);
    if let Some(axis)=chart.body_local_rotor_axis{
        if !chart.material_carrier(){return Ok(None);}
        for (corner,valid) in eligible.iter_mut().enumerate(){
            *valid=super::rotating_face::off_axis_original_rotor_corner(points[corner],axis,b,c)?;
        }
        let Some(chosen)=eligible.iter().position(|v|*v)else{return Ok(None);};
        // The proper carrier exists over the entire original triangle. A
        // valid reference lets it reobserve that shared source frame; the
        // eventual chosen focal material point may be a different corner.
        reference=chosen;
    }
    let carrier=if chart.material_carrier(){
        Some(super::rotating_face::Carrier::read(points,chart,0,reference,program,b,c)?)
    }else{None};
    let local=carrier.as_ref().map_or(points,|binding|binding.locals);
    let Some(source)=correlated_narrow::Source::read_bound_positions(local,size(&program["maximumExpressionDepth"])?,b,c)?else{return Ok(None);};
    if !source.signed_support_direction(chart,b,c)?{return Ok(None);}
    let mut pending=Vec::new();let mut observed=Vec::new();
    let [maximum,depth]=limits;
    b.reserve(bytes(depth+1,std::mem::size_of::<Segment>())?.checked_add(bytes(maximum,1408)?)
        .ok_or("E_LIMIT: complete swept candidate source scan")?)?;
    pending.try_reserve_exact(depth+1)?;observed.try_reserve_exact(maximum)?;
    pending.push(Segment{low:0.,high:1.,depth:0});
    let mut selected=None;let mut visited=0usize;let mut cursor=0.;
    while let Some(s)=pending.pop(){
        b.charge(16,c)?;
        visited+=1;if visited>maximum{return Ok(None);}
        let u=Range::interval(s.low,s.high);
        let candidate=b.with_live_scope(|b|{
            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
            let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
            let frame_observation=if let Some(frame)=&carrier{
                let Some(observed)=frame.observe(chart,&state,b,c,program)?else{return Ok(None);};
                Some(observed)
            }else{None};
            // Read every original world expression on this same cell; a
            // well-behaved local chart cannot hide undefined world motion.
            for world in points{
                for expression in world{if !interval::evaluate(expression,&state,program,b,c)?.defined{return Ok(None);}}
            }
            let Some(cell)=source.enclose(&state,program,b,c)?else{return Ok(None);};
            if let Some(corner)=independent_corner{
                // Independent carrier locals intentionally retain only the
                // real compensated focal point. The two other corners must
                // use their actual independent world half-space margins.
                let Some((_,_,Some((margins,_,_)),_))=frame_observation else{return Ok(None);};
                let Some(weights)=cell.sliding_fixed_normal_barycentric(0,corner,chart.axis,chart.sign,b,c)?else{return Ok(None);};
                return Ok(Some((corner,weights,margins[0].low.min(margins[1].low))));
            }
            cell.unique_swept_focal(chart,b,c)
        })?;
        if let Some((corner,weights,minimum))=candidate{
            if s.low!=cursor||!eligible[corner]||selected.is_some_and(|previous|previous!=corner){return Ok(None);}
            cursor=s.high;selected=Some(corner);
            observed.push(json!({"sourcePhase":[s.low,s.high],"corner":corner,
                "finiteProjectedFaceWeights":weights.map(|v|[v.low,v.high]),"nextCornerNormalClearanceLowerMetres":minimum}));
        }else{
            if s.depth>=depth{return Ok(None);}
            let m=s.low+(s.high-s.low)*0.5;
            if m<=s.low||m>=s.high{return Ok(None);}
            pending.push(Segment{low:m,high:s.high,depth:s.depth+1});
            pending.push(Segment{low:s.low,high:m,depth:s.depth+1});
        }
    }
    if cursor!=1.{return Ok(None);}
    Ok(selected.map(|corner|(corner,json!({"selectedOriginalCorner":corner,"testedCells":visited,
        "completeContinuousCoverage":true,"intervals":observed,"switching":false,
        "originalOffAxisRotorCorner":chart.body_local_rotor_axis.map(|axis|json!({"localAxis":axis,"corner":corner})),
        "originalIndependentWorldPivotCorner":independent_corner,"independentWorldNonfocalMarginsUsed":independent_corner.is_some()}))))
}
pub(super) fn admit_native_impact_carrier<'a>(points:[[&'a Value;3];6],chart:super::cartesian_face_slide::Chart,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<super::rotating_face::Carrier<'a>>{
    let grant=if chart.impact_pivot_corner.is_some(){"allowIndependentPivotFiniteImpacts"}
        else if chart.independent_axial_impact(){"allowIndependentAxialFiniteImpacts"}else{"allowProperCarrierFiniteImpacts"};
    if program["continuous"][grant]!=true||program["continuous"]["automaticFiniteFaceFeatures"].is_null(){
        return Err("E_SCOPE: signed native rotating automatic finite impact grant".into());
    }
    let carrier=super::rotating_face::Carrier::read(points,chart,0,chart.impact_pivot_corner.unwrap_or(0),program,b,c)?;
    if chart.impact_pivot_corner.is_some(){carrier.validate_rigid_pivot_offsets(b,c)?;}
    let local=correlated_narrow::Source::read_bound_positions(carrier.locals,size(&program["maximumExpressionDepth"])?,b,c)?
        .ok_or("E_UNIDENTIFIED: original rotating face cannot be reduced in its admitted exact contact metric")?;
    if !local.signed_support_direction(chart,b,c)?{
        return Err("E_BINDING: actual rotating support is not flat in the signed chart normal direction".into());
    }
    Ok(carrier)
}
fn rotating_deforming_bearing_source<'a>(points:[[&'a Value;3];6],chart:super::cartesian_face_slide::Chart,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(super::rotating_face::Carrier<'a>,correlated_narrow::Source<'a>)>{
    if program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true||
        program["continuous"]["forceBalance"]["allowCoRotatingDeformingBearing"]!=true{
        return Err("E_SCOPE: signed decomposed rotating bearing force and geometry grant".into());
    }
    let carrier=super::rotating_face::Carrier::read(points,chart,0,0,program,b,c)?;
    let model=correlated_narrow::Source::read_bound_positions(carrier.locals,size(&program["maximumExpressionDepth"])?,b,c)?
        .ok_or("E_UNIDENTIFIED: original bearing local coefficient model")?;
    if !model.parallel_normal_layers(chart.axis,b,c)?{
        return Err("E_BINDING: both actual deforming bearing layers need uniform metric normal virtual work".into());
    }
    Ok((carrier,model))
}
pub(super) fn prepare_rotating_deforming_bearing<'a>(constraint:&Value,geometry:&'a Value,chart:super::cartesian_face_slide::Chart,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<super::cartesian_face_slide::FixedNormalGap<'a>>{
    if !super::friction::independently_admits_boundary(constraint,geometry,b,c)?{
        return Err("E_BINDING: actual original oriented finite bearing source row".into());
    }
    let binding=&constraint["friction"]["geometryBinding"];
    if binding["first"]["component"]==binding["second"]["component"]||binding["normal"]!="oriented-second-face"{
        return Err("E_BINDING: distinct original deforming bearing surfaces with second-face normal".into());
    }
    for side in ["first","second"]{
        let w=anchor_row(&binding["anchors"][side]["barycentric"]).ok_or("E_BINDING: actual rotating bearing material anchor")?;
        if w.iter().any(|v|*v<0.)||crate::native_geometry::exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{
            return Err("E_BINDING: exact unit anchor partition of actual finite rotating bearing".into());
        }
    }
    let gap=b.with_live_scope(|b|{
        let corners=super::affine_impact::original_signed_finite_corners(geometry,binding,b,c)?;
        let points=std::array::from_fn(|i|std::array::from_fn(|j|&corners[i/3][i%3][j]));
        let (_,model)=rotating_deforming_bearing_source(points,chart,program,b,c)?;
        model.prepare_fixed_normal_gap(chart.direction(),b,c)?.ok_or_else(||"E_UNIDENTIFIED: exact local rotating bearing gap and virtual work".into())
    })?;
    b.reserve(gap.held()?)?;
    Ok(gap)
}

pub(super) fn exact_contact_rotation_angle<'a>(matrix:[[&'a Value;3];3],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<&'a Value>>{
    rigid_reference::proper_axis_angle(matrix,axis,b,c)
}
pub(super) fn proper_contact_rotation(matrix:[[&Value;3];3],state:&interval::State<'_>,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut evaluate=|value:&Value,b:&mut Budget|interval::evaluate(value,state,program,b,c);
    rigid_reference::prove_proper(matrix,size(&program["maximumExpressionDepth"])?,&mut evaluate,b,c)
}
fn prescribed_axial_edges<'a>(corners:[[&'a [Value];3];2],weights:[[f64;3];2],
    direction:[f64;3],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<AxialCrossedEdges<'a>>>{
    let Some(axis)=anchored_edge_contact::cartesian_axis(direction)else{return Ok(None);};
    let frame=|corners:[&'a [Value];3],b:&mut Budget|->Result<Option<(AffineBinding<'a>,[Point;3])>>{
        let Some((binding,a))=affine_position(corners[0],None,b,c)?else{return Ok(None);};
        let Some((_,z))=affine_position(corners[1],Some(&binding),b,c)?else{return Ok(None);};
        let Some((_,v))=affine_position(corners[2],Some(&binding),b,c)?else{return Ok(None);};
        Ok(Some((binding,[a,z,v])))
    };
    let (Some((a,local_a)),Some((z,local_z)))=(frame(corners[0],b)?,frame(corners[1],b)?)else{return Ok(None);};
    for (row,other) in a.matrix.into_iter().zip(z.matrix){for (entry,candidate) in row.into_iter().zip(other){
        b.charge(crate::native_program::value_bytes(entry,b.max_bytes,0)?
            .checked_add(crate::native_program::value_bytes(candidate,b.max_bytes,0)?)
            .ok_or("E_LIMIT: actual crossed-edge co-rotation comparison")?,c)?;
        if entry!=candidate{return Ok(None);}
    }}
    let Some(angle)=rigid_reference::proper_axis_angle(a.matrix,axis,b,c)?else{return Ok(None);};
    let mut time_dependent=false;
    if !prescribed_time_expression(angle,0,maximum_depth,&mut time_dependent,b,c)?||!time_dependent{return Ok(None);}
    let Some(shifts)=exact_rotated_translation_pair(&a,&z,b,c)?else{return Ok(None);};
    for term in shifts.into_iter().flatten().chain([&a.offsets[0]["args"][3],&a.offsets[1]["args"][3],&a.offsets[2]["args"][3]]){
        if !axial_position_expression(term,0,maximum_depth,b,c)?{return Ok(None);}
    }
    // Each face is an independent translation in the same proper,
    // prescribed axial frame. The fixed world axis remains its normal,
    // and the shift contributes the same normal virtual work at all edge
    // endpoints. Establish signed reference incidence on the actual faces.
    let reference=[local_a,local_z];
    let mut level=None;
    for (face,row) in reference.iter().zip(weights){
        for (corner,weight) in face.iter().zip(row){
            if weight==0.{continue;}
            let coordinate=corner[axis].low;
            if level.is_some_and(|value|value!=coordinate){return Ok(None);}
            level=Some(coordinate);
        }
    }
    let valid=b.with_live_scope(|b|{
        b.reserve(8192)?;
        let terms=reference.map(|face|face.map(|p|p.map(|v|json!(v.low))));
        let corners=terms.each_ref().map(|face|face.each_ref().map(|p|p.as_slice()));
        anchored_edge_contact::fixed_oriented_normal(corners,weights,direction,maximum_depth,b,c)
    })?;
    Ok(valid.then_some(AxialCrossedEdges{angle,reference,shifts,axis}))
}
pub(super) fn valid_prescribed_axial_edge_sources(corners:[[&[Value];3];2],weights:[[f64;3];2],
    direction:[f64;3],maximum_depth:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    Ok(prescribed_axial_edges(corners,weights,direction,maximum_depth,b,c)?.is_some())
}
fn observe_axial_edges(model:&AxialCrossedEdges<'_>,anchors:anchored_edge_contact::Anchors,state:&interval::State<'_>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<([Range;2],[Range;2])>>{
    if !interval::evaluate(model.angle,state,program,b,c)?.defined{return Ok(None);}
    let mut shifts=[[Range::exact(0.);3];2];
    for (row,terms) in shifts.iter_mut().zip(model.shifts){for (component,term) in row.iter_mut().zip(terms){
        *component=interval::evaluate(term,state,program,b,c)?;
        if !component.defined{return Ok(None);}
    }}
    let axis=model.axis;
    let [a,z]=shifts.map(|row|row[axis]);
    if model.shifts[0][axis]!=model.shifts[1][axis]&&!(a.low==a.high&&a.low==z.low&&a.low==z.high){
        return Ok(None);
    }
    let [a,z]=std::array::from_fn(|i|model.reference[i].map(|p|std::array::from_fn(|k|p[k].add(shifts[i][k]))));
    anchored_edge_contact::sliding_contact(a,z,anchors,b,c)
}
fn prescribed_patch<'a>(ids:[usize;6],source:&'a [Value],weights:[[f64;3];2],program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<PrescribedPatch<'a>>>{
    for row in weights{
        if row.iter().any(|w|!w.is_finite()||*w<0.)||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(None);}
    }
    let first=|side:usize,b:&mut Budget|->Result<Option<(AffineBinding<'a>,[Point;3])>>{
        let at=3*side;
        let Some((frame,origin))=affine_vertex(&source[ids[at]],None,b,c)?else{return Ok(None);};
        let Some((_,a))=affine_vertex(&source[ids[at+1]],Some(&frame),b,c)?else{return Ok(None);};
        let Some((_,z))=affine_vertex(&source[ids[at+2]],Some(&frame),b,c)?else{return Ok(None);};
        Ok(Some((frame,[origin,a,z])))
    };
    let (Some((a,local_a)),Some((z,local_z)))=(first(0,b)?,first(1,b)?)else{return Ok(None);};
    let maximum=size(&program["maximumExpressionDepth"])?;
    let mut time_dependent=false;
    for (row,other) in a.matrix.into_iter().zip(z.matrix){for (entry,candidate) in row.into_iter().zip(other){
        let work=crate::native_program::value_bytes(entry,b.max_bytes,0)?;
        b.charge(work,c)?;
        if entry!=candidate||!prescribed_time_expression(entry,0,maximum,&mut time_dependent,b,c)?{return Ok(None);}
    }}
    if !time_dependent{return Ok(None);}
    let Some(axis)=local_plane(local_a,local_z,b,c)?else{return Ok(None);};
    let an=cross(subtract(local_a[1],local_a[0]),subtract(local_a[2],local_a[0]));
    let zn=cross(subtract(local_z[1],local_z[0]),subtract(local_z[2],local_z[0]));
    let opposed=dot(an,zn);
    if !opposed.defined||opposed.high>=0.{return Ok(None);}
    let level=local_a[0][axis].low;
    let local_translations=if local_a.iter().chain(&local_z).all(|p|p[axis].low==level&&p[axis].high==level){
        exact_rotated_translation_pair(&a,&z,b,c)?
    }else{None};
    Ok(Some(PrescribedPatch{matrix:a.matrix,translations:[a.offsets,z.offsets],projection_axis:axis,
        reference:[local_a,local_z],local_translations}))
}
fn admitted_prescribed_patch(model:&PrescribedPatch<'_>,state:&interval::State<'_>,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<([[Point;3];2],bool)>>{
    let mut evaluate=|term:&Value,b:&mut Budget|interval::evaluate(term,state,program,b,c);
    if !rigid_reference::prove(model.matrix,size(&program["maximumExpressionDepth"])?,&mut evaluate,b,c)?{
        return Ok(None);
    }
    let [base_a,base_z]=model.reference;
    let an=cross(subtract(base_a[1],base_a[0]),subtract(base_a[2],base_a[0]));
    let zn=cross(subtract(base_z[1],base_z[0]),subtract(base_z[2],base_z[0]));
    let same_directed_constant=|x:Range,y:Range|x.defined&&y.defined&&x.low==x.high&&y.low==y.high&&x.low==y.low;
    let k=model.projection_axis;
    let (a,z,tangent_motion)=if let Some(local)=model.local_translations{
        let mut shifts=[[Range::exact(0.);3];2];
        for i in 0..2{for j in 0..3{
            shifts[i][j]=evaluate(local[i][j],b)?;
            if !shifts[i][j].defined{return Ok(None);}
        }}
        let [a,z]=shifts;
        if local[0][k]!=local[1][k]&&!same_directed_constant(a[k],z[k]){return Ok(None);}
        // Exact equal local-plane displacement permits different tangential
        // motion. Strict open overlap must be re-observed from the actual
        // moving local face bounds, not inherited from the authored pose.
        (base_a.map(|p|std::array::from_fn(|j|p[j].add(a[j]))),
         base_z.map(|p|std::array::from_fn(|j|p[j].add(z[j]))),true)
    }else{
        // A prescribed orthogonal matrix contributes no generalized partial.
        // Common world translation still requires actual relocation
        // coincidence over the entire cell, never just sampled agreement.
        for (a,z) in model.translations[0].into_iter().zip(model.translations[1]){
            let x=evaluate(a,b)?;
            if !x.defined{return Ok(None);}
            b.charge(crate::native_program::value_bytes(z,b.max_bytes,0)?,c)?;
            if a!=z&&!same_directed_constant(x,evaluate(z,b)?){return Ok(None);}
        }
        (base_a,base_z,false)
    };
    Ok((coplanar_contact(a,z,[false;3],Some(k),b,c)?.is_some()||
        projected_sat_overlap(a,z,an,zn,b,c)?).then_some(([a,z],tangent_motion)))
}
fn exact_cell_anchor_coincidence(a:[Point;3],z:[Point;3],weights:[[f64;3];2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Exact constant enclosures over the entire cell, not a sampled pose.
    // These can coincide along the retained path whilst the authored
    // coordinates remain independently movable in the virtual-work law.
    for row in weights{
        if row.iter().any(|w|!w.is_finite()||*w<0.)||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(false);}
    }
    let [x,y]=weights;
    let coefficients=[x[0],x[1],x[2],-y[0],-y[1],-y[2]];
    for k in 0..3{
        let points=[a[0][k],a[1][k],a[2][k],z[0][k],z[1][k],z[2][k]];
        if points.iter().any(|p|!p.defined||p.low!=p.high)||
           crate::native_geometry::exact_affine_enclosure(&coefficients,&points.map(|p|p.low),0.,b,c)?!=[0.,0.]{
            return Ok(false);
        }
    }
    Ok(true)
}
fn exact_vertex_anchor(value:&Value)->Option<usize>{
    let row=value.as_array().filter(|v|v.len()==3)?;
    let index=row.iter().position(|v|v.as_f64()==Some(1.))?;
    row.iter().enumerate().all(|(i,value)|value.as_f64()==Some(if i==index{1.}else{0.})).then_some(index)
}
// Compare the vertex with its authored face anchor in each exact,
// independent expression basis, not just at a pair of trajectory samples.
fn invariant_vertex_face(ids:[usize;4],weights:[f64;3],sources:&[Value],maximum_depth:usize,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let baseline=b.live_bytes;
    let result=(||->Result<bool>{
        let mut base=[[0.;3];6];let mut basis=Vec::new();
        for (row,id) in ids.into_iter().enumerate(){for axis in 0..3{
            if !plane_terms(&sources[id]["position"][axis],1.,row,axis,0,maximum_depth,&mut base,&mut basis,b,c)?{
                return Ok(false);
            }
        }}
        let exact=|v:[[f64;3];6],b:&mut Budget|crate::native_geometry::exact_barycentric_point(
            v[0],[v[1],v[2],v[3]],weights,b,c);
        if !exact(base,b)?{return Ok(false);}
        for (_,v,_) in basis{if !exact(v,b)?{return Ok(false);}}
        Ok(true)
    })();
    b.live_bytes=baseline;result
}
fn vertex_face_halfspace(points:[Point;3],vertex:usize,face:[Point;3],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(128,c)?;
    if !all_defined(&points)||!all_defined(&face){return Ok(false);}
    let normal=cross(subtract(face[1],face[0]),subtract(face[2],face[0]));
    let value=[(vertex+1)%3,(vertex+2)%3].map(|i|dot(normal,subtract(points[i],face[0])));
    let open=cross(subtract(points[1],points[0]),subtract(points[2],points[0]));
    Ok(open.iter().any(|v|v.defined&&(v.low>0.||v.high<0.))&&
        (value.iter().all(|v|v.defined&&v.low>0.)||value.iter().all(|v|v.defined&&v.high<0.)))
}
fn vertex_face_anchors(law:BoundaryLaw<'_>)->Option<(usize,usize,[f64;3])>{
    let [a,z]=law.anchor_rows?;
    let exact_vertex=|v:[f64;3]|{
        v.iter().position(|x|*x==1.).filter(|p|v.iter().enumerate().all(|(i,w)|*w==(if i==*p{1.}else{0.})))
    };
    if z.iter().all(|w|*w>0.&&*w<1.){return exact_vertex(a).map(|p|(0,p,z));}
    if a.iter().all(|w|*w>0.&&*w<1.){return exact_vertex(z).map(|p|(1,p,a));}
    None
}
// Two positive-thickness faces of the same actually joined component
// can share material near their seam. Exempt only the opted-in, bounded
// hinge collar, never an entire pair based on topology. Projection along
// an axis perpendicular to the actual edge proves that any contact with
// at least one point outside the collar is impossible throughout this cell.
fn joined_collar(a:[Point;3],z:[Point;3],one:&Triangle,two:&Triangle,fraction:f64,padding:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<([usize;2],f64,f64)>>{
    b.charge(96,c)?;
    if !all_defined(&a)||!all_defined(&z)||!padding.is_finite()||padding<=0.{return Ok(None);}
    let mut shared=[0usize;2];let mut extent=0;
    for id in one.vertices{
        if two.vertices.contains(&id){
            if extent==2{return Ok(None);}
            shared[extent]=id;extent+=1;
        }
    }
    if extent!=2{return Ok(None);}
    let first=one.vertices.iter().position(|v|*v==shared[0]).ok_or("E_INVARIANT: actual joined collar first endpoint")?;
    let last=one.vertices.iter().position(|v|*v==shared[1]).ok_or("E_INVARIANT: actual joined collar second endpoint")?;
    let origin=a[first];let edge=subtract(a[last],origin);
    let far=|t:&Triangle|t.vertices.iter().position(|v|!shared.contains(v)).ok_or("E_INVARIANT: actual joined collar opposite corner");
    let x=subtract(a[far(one)?],origin);let y=subtract(z[far(two)?],origin);
    for driver in [subtract(x,y),x,y.map(Range::neg)]{
        b.charge(144,c)?;
        let axis=cross(cross(edge,driver),edge);
        let x_margin=dot(x,axis);let y_margin=dot(y,axis).neg();
        if !x_margin.defined||!y_margin.defined||x_margin.low<=0.||y_margin.low<=0.{continue;}
        let length=axis.into_iter().fold(Range::exact(0.),|a,v|
            a.add(Range::exact(v.low.abs().max(v.high.abs()))));
        let thickness=Range::exact(padding).mul(length);
        let first=Range::exact(fraction).mul(x_margin);
        let second=Range::exact(fraction).mul(y_margin);
        if thickness.defined&&first.defined&&second.defined&&first.low>thickness.high&&second.low>thickness.high{
            return Ok(Some((shared,first.low.min(second.low),thickness.high)));
        }
    }
    Ok(None)
}
#[path="owned_mechanics_edge_contact.rs"]mod anchored_edge_contact;
pub(super) use anchored_edge_contact::{fixed_friction_frame,fixed_oriented_normal};
pub(super) const FINITE_EDGE_CROSS_KIND:&str="exact-frictionless-crossed-sliding-edges-with-uniform-normal-covector";
pub(super) const FINITE_ROTATING_DEFORMING_BEARING_KIND:&str="exact-co-rotating-deforming-finite-bearing-with-uniform-normal-work";
pub(super) const FINITE_EDGE_COULOMB_KIND:&str="exact-coulomb-crossed-sliding-edges-with-uniform-material-translation";
pub(super) const FINITE_DEFORMING_EDGE_COULOMB_KIND:&str="exact-coulomb-deforming-crossed-edges-with-current-material-transport";
pub(super) const FINITE_CLOCK_FOCAL_KIND:&str="exact-vertex-on-open-face-reduced-over-retained-source-clock";
pub(super) const FINITE_OFF_PIVOT_ROTOR_FACE_KIND:&str="exact-off-pivot-rotor-material-contact-on-moving-finite-face";
pub(super) const FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND:&str="exact-sliding-pivot-on-independently-rotating-finite-body-and-face";
pub(super) const FINITE_ROTATING_FACE_SLIDE_KIND:&str="exact-sliding-vertex-on-co-rotating-material-face";
pub(super) const FINITE_OBLIQUE_FACE_SLIDE_KIND:&str="exact-sliding-vertex-on-moving-fixed-normal-material-face";
pub(super) const FINITE_CARTESIAN_FACE_SLIDE_KIND:&str="exact-sliding-vertex-on-moving-cartesian-material-face";
pub(super) const FINITE_CLOCK_PATCH_KIND:&str="exact-nested-moving-face-patch-with-uniform-material-virtual-work";
pub(super) const FINITE_CLOCK_CLIPPED_PATCH_KIND:&str="exact-clipped-moving-face-patch-with-uniform-material-virtual-work";

#[path="owned_mechanics_rigid_reference.rs"]mod rigid_reference;
#[path="owned_mechanics_thickness_support.rs"]mod thickness_support;
#[path="owned_mechanics_normal_motion.rs"]mod normal_motion;

fn observed_grazing_margin(source:&Value,path:&Path<'_>,time:f64,segment:Segment,minimum_width:f64,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let value=|u:Range,rate:bool,b:&mut Budget|->Result<Range>{
        let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
        let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
        if rate{
            Ok(interval::evaluate_with_rate(source,&state,&|i|path.acceleration(i,u),program,b,c)?.1)
        }else{interval::evaluate(source,&state,program,b,c)}
    };
    let sign=|v:Range|if !v.defined{None}else if v.low>0.{Some(Ordering::Greater)}else if v.high<0.{Some(Ordering::Less)}
        else if v.low==0.&&v.high==0.{Some(Ordering::Equal)}else{None};
    let (a,z)=(segment.low,segment.high);
    let direction=value(Range::interval(a,z),true,b)?;
    let monotone=direction.defined&&(direction.low>0.||direction.high<0.);
    let start=sign(value(Range::exact(a),false,b)?);let end=sign(value(Range::exact(z),false,b)?);
    let endpoints=[start==Some(Ordering::Equal),end==Some(Ordering::Equal)];
    if endpoints.into_iter().any(|v|v){
        b.reserve(1024)?;
        return Ok(Some(json!({"state":"exact-retained-endpoint-grazing","parameter":if endpoints[0]&&endpoints[1]{vec![a,z]}
            else if endpoints[0]{vec![a]}else{vec![z]},"uniqueWithinCell":monotone,
            "sourceMarginRatePerSecond":if direction.defined{Some([direction.low,direction.high])}else{None},
            "squaredMarginOnly":true,"dynamicContactLoad":false})));
    }
    let (Some(first),Some(last))=(start,end)else{return Ok(None);};
    if !monotone||first==last{return Ok(None);}
    let(mut low,mut high)=(a,z);
    for _ in 0..53{
        if high-low<=minimum_width{break;}
        let mid=low+(high-low)*0.5;
        if mid<=low||mid>=high{break;}
        let middle=sign(value(Range::exact(mid),false,b)?);
        if middle.is_none(){
            // Outward arithmetic often encloses zero at an exactly
            // representable root. Keep the two certified outside signs
            // and narrow the bracket from both sides instead of choosing
            // a direction from an unproved midpoint sign.
            let (left,right)=(low+(mid-low)*0.5,mid+(high-mid)*0.5);
            if left<=low||right>=high{break;}
            let x=sign(value(Range::exact(left),false,b)?);let y=sign(value(Range::exact(right),false,b)?);
            if x==Some(Ordering::Equal){low=left;high=left;break;}
            if y==Some(Ordering::Equal){low=right;high=right;break;}
            if x==Some(first)&&y==Some(last){low=left;high=right;continue;}
            break;
        }
        let middle=middle.ok_or("E_INVARIANT: actual grazing midpoint sign")?;
        if middle==Ordering::Equal{low=mid;high=mid;break;}
        if middle==first{low=mid;}else if middle==last{high=mid;}else{return Ok(None);}
    }
    b.reserve(1024)?;
    Ok(Some(json!({"state":"unique-grazing-from-opposite-signed-source-margin",
        "parameterEnclosure":[low,high],"uniqueWithinCell":true,"sourceMarginRatePerSecond":[direction.low,direction.high],
        "squaredMarginOnly":true,"dynamicContactLoad":false})))
}

fn pair(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,program:&Value,policy:&Value,
    law:Option<BoundaryLaw<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    pair_with_join(first,second,triangles,sources,path,time,program,policy,law,None,b,c)
}
fn pair_with_join(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,program:&Value,policy:&Value,
    law:Option<BoundaryLaw<'_>>,collar_fraction:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let limit=size(&policy["maximumIntervals"])?;
    if limit==0{return Err("E_TYPE: actual continuous collision partition policy".into());}
    pair_window(first,second,triangles,sources,path,time,program,policy,law,collar_fraction,[0.,1.],limit,b,c)
}
/// Admit only the original signed left boundary contact and then prove
/// that every centre-sheet projection increases its finite separation.
/// No endpoint sample can stand in for the positive-duration interval.
fn separating_initial_envelope(first:&Triangle,second:&Triangle,sources:&[Value],path:&Path<'_>,time:f64,u:Range,
    at_start:bool,anchor:[[f64;3];2],program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,f64,f64)>>{
    let start=Range::exact(if at_start{0.}else{1.});
    let one=vertices(first,sources,path,time,start,program,b,c)?;
    let two=vertices(second,sources,path,time,start,program,b,c)?;
    if one.iter().chain(&two).flatten().any(|v|!v.defined||v.low!=v.high){return Ok(None);}
    let a=one.map(|p|p.map(|v|v.low));let z=two.map(|p|p.map(|v|v.low));
    let radii=[first.radius,second.radius];
    let actual=crate::native_geometry::exact_triangle_envelopes(a,z,radii,None,Some(anchor),b,c)?;
    if actual.thickness!=Ordering::Equal||!actual.author_anchors_at_minimum{return Ok(None);}
    let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
    let acceleration=|i|path.acceleration(i,u);
    let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
    for k in 0..3{
        for sign in [1.,-1.]{
            let mut touching=false;let mut admitted=true;
            for x in a{for y in z{
                b.charge(32,c)?;
                let margin=crate::native_geometry::exact_affine_enclosure(&[sign,-sign,-1.,-1.],&[x[k],y[k],radii[0],radii[1]],0.,b,c)?;
                if margin[0]<0.{admitted=false;}
                touching|=margin==[0.,0.];
            }}
            if !admitted||!touching{continue;}
            let rate=|vertex:usize,b:&mut Budget|->Result<Range>{
                let term=sources.get(vertex).and_then(|v|v["position"].as_array()).and_then(|v|v.get(k))
                    .ok_or("E_BINDING: actual finite boundary separating vertex coordinate")?;
                let (_,r)=interval::evaluate_with_rate(term,&state,&acceleration,program,b,c)?;
                Ok(r.mul(Range::exact(sign)))
            };
            let mut lower=f64::INFINITY;
            for i in first.vertices{
                let a=rate(i,b)?;
                for j in second.vertices{
                    let z=rate(j,b)?;
                    let difference=if at_start{a.sub(z)}else{z.sub(a)};
                    if !difference.defined||difference.low<=0.{admitted=false;}
                    else{lower=lower.min(difference.low);}
                }
            }
            if admitted{return Ok(Some((k,sign,lower)));}
        }
    }
    Ok(None)
}
#[cfg(test)]
mod initial_separating_fixture{
    use super::*;
    #[test]
    fn exact_finite_initial_contact_and_positive_support_plane_separation_are_both_required(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let q=json!({"op":"coordinate","index":0});
        let sources=[json!({"position":[0.,0.,q]}),json!({"position":[1.,0.,q]}),json!({"position":[0.,1.,q]}),
            json!({"position":[0.,0.,0.]}),json!({"position":[1.,0.,0.]}),json!({"position":[0.,1.,0.]})];
        let first=Triangle{vertices:[0,1,2],radius:0.25,bounds:Bounds::empty()};
        let second=Triangle{vertices:[3,4,5],radius:0.75,bounds:Bounds::empty()};
        let anchors=[[0.5,0.25,0.25];2];
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8});
        let path=Path{previous:&[1.],previous_velocity:&[1.],current:&[2.],current_velocity:&[1.],dt:1.,cubic:false};
        let verified=separating_initial_envelope(&first,&second,&sources,&path,0.,Range::interval(0.,1.),true,anchors,&program,&mut b,&c).unwrap();
        assert!(verified.is_some_and(|(axis,sign,lower)|axis==2&&sign>0.&&lower>0.));
        let path=Path{current:&[0.5],..path};
        assert!(separating_initial_envelope(&first,&second,&sources,&path,0.,Range::interval(0.,1.),true,anchors,&program,&mut b,&c).unwrap().is_none());
        let approach=Path{previous:&[2.],previous_velocity:&[-1.],current:&[1.],current_velocity:&[-1.],dt:1.,cubic:false};
        let verified=separating_initial_envelope(&first,&second,&sources,&approach,0.,Range::interval(0.,1.),false,anchors,&program,&mut b,&c).unwrap();
        assert!(verified.is_some_and(|(axis,sign,lower)|axis==2&&sign>0.&&lower>0.));

    }
}

fn exact_zero_sheet_focal_endpoint(ids:[usize;6],sources:&[Value],path:&Path<'_>,time:f64,starts:bool,
    side:usize,vertex:usize,weights:[f64;3],program:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let state=if starts{
        super::expression::State{coordinates:path.previous,velocity:path.previous_velocity,time:Some(time)}
    }else{
        super::expression::State{coordinates:path.current,velocity:path.current_velocity,time:Some(time+path.dt)}
    };
    let point=|id:usize,b:&mut Budget|->Result<[f64;3]>{
        let mut result=[0.;3];
        for (k,v) in result.iter_mut().enumerate(){
            *v=super::initial_impact::rest_position(&sources[id]["position"][k],state,true,program,b,c)?;
        }
        Ok(result)
    };
    let support=3*(1-side);
    let at=point(ids[3*side+vertex],b)?;
    let plane=[point(ids[support],b)?,point(ids[support+1],b)?,point(ids[support+2],b)?];
    // Prove material incidence at the original executable vertex and
    // strict interior barycentrics, not a phase/pose sample from the UI.
    if weights.iter().any(|&v|v<=0.||v>=1.)||
        !crate::native_geometry::exact_barycentric_point(at,plane,weights,b,c)?{return Ok(false);}
    let actual=crate::native_geometry::exact_triangle_weights(at,plane,b,c)?;
    Ok(actual.is_some_and(|row|row.into_iter().zip(weights).all(|(w,p)|w==[p,p])))
}

fn exact_zero_sheet_moving_edge_endpoint(ids:[usize;6],sources:&[Value],path:&Path<'_>,time:f64,starts:bool,
    binding:super::edge_impact_binding::EdgeBinding,weights:[[f64;3];2],program:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let state=if starts{
        super::expression::State{coordinates:path.previous,velocity:path.previous_velocity,time:Some(time)}
    }else{
        super::expression::State{coordinates:path.current,velocity:path.current_velocity,time:Some(time+path.dt)}
    };
    let mut originals=[[[0.;3];3];2];
    for (row,id) in ids.into_iter().enumerate(){
        for axis in 0..3{
            originals[row/3][row%3][axis]=super::initial_impact::rest_position(&sources[id]["position"][axis],state,true,program,b,c)?;
        }
    }
    let [a,z]=originals;
    Ok(super::edge_impact_binding::exact_witness(a,z,binding.starts,b,c)?
        .is_some_and(|proved|proved.binding==binding&&proved.weights==weights))
}

#[derive(Clone,Copy)]
struct SeatingEndpoint<'a>{id:&'a str,starts:bool,side:usize,vertex:usize,chart:super::cartesian_face_slide::Chart,
    weights:[[f64;2];3],normal_gap_controls:[[f64;2];4]}
fn exact_finite_seating_endpoint<'a>(law:BoundaryLaw<'a>,ids:[usize;6],sources:&[Value],path:&Path<'_>,time:f64,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<SeatingEndpoint<'a>>>{
    let (Some(starts),Some(chart),Some((side,vertex,_)))=(law.transition_endpoint,law.moving_cartesian_face,vertex_face_anchors(law))
        else{return Ok(None);};
    if !path.cubic||law.ordered_second_face!=Some(1-side){return Ok(None);}
    let point=3*side+vertex;let support=3*(1-side);
    let terms=|local:usize|->Result<[&Value;3]>{
        let row=sources[ids[local]]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original finite transition vertex")?;
        Ok([&row[0],&row[1],&row[2]])
    };
    let p=terms(point)?;
    let body=[terms(support)?,terms(support+1)?,terms(support+2)?];
    let Some(affine)=prepare_fixed_normal_gap(p,body,chart.direction(),program,b,c)?else{return Ok(None);};
    let Some([left,left_rate])=affine.affine_endpoint(path.previous,path.previous_velocity,time,b,c)?else{return Ok(None);};
    let Some([right,right_rate])=affine.affine_endpoint(path.current,path.current_velocity,time+path.dt,b,c)?else{return Ok(None);};
    let third=Range::exact(path.dt).div(Range::exact(3.));
    let controls=[left,left.add(third.mul(left_rate)),right.sub(third.mul(right_rate)),right];
    let (touch,clear)=if starts{(left,right)}else{(right,left)};
    // The opposite endpoint's strictly positive Bernstein basis weight
    // gives strict clearance at every non-touching time, including a
    // lift from zero normal speed under positive release acceleration.
    if touch.low!=0.||touch.high!=0.||!clear.defined||clear.low<=0.||
        controls.iter().any(|v|!v.defined||v.low<0.){
        return Ok(None);
    }
    let state=if starts{super::expression::State{coordinates:path.previous,velocity:path.previous_velocity,time:Some(time)}}
        else{super::expression::State{coordinates:path.current,velocity:path.current_velocity,time:Some(time+path.dt)}};
    let evaluate=|terms:[&Value;3],b:&mut Budget|->Result<[f64;3]>{
        let mut xyz=[0.;3];
        for (out,term) in xyz.iter_mut().zip(terms){*out=super::initial_impact::rest_position(term,state,true,program,b,c)?;}
        Ok(xyz)
    };
    let actual=evaluate(p,b)?;
    let face=[evaluate(body[0],b)?,evaluate(body[1],b)?,evaluate(body[2],b)?];
    let Some(weights)=crate::native_geometry::exact_triangle_weights(actual,face,b,c)?else{return Ok(None);};
    if weights.iter().any(|[lo,hi]|*lo<=0.||*hi>=1.){return Ok(None);}
    Ok(Some(SeatingEndpoint{id:law.id,starts,side,vertex,chart,weights,
        normal_gap_controls:controls.map(|v|[v.low,v.high])}))
}

fn pair_window(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,program:&Value,policy:&Value,
    law:Option<BoundaryLaw<'_>>,collar_fraction:Option<f64>,window:[f64;2],limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let endpoint_only=law.filter(|entry|entry.transition_endpoint.is_some());
    let law=law.filter(|entry|entry.transition_endpoint.is_none());
    let admitted_constraint=law.map(|law|law.id);
    let contact=contact_gap(policy)?;
    let depth=size(&policy["maximumDepth"])?;let width=real(&policy["minimumParameterWidth"])?;
    if depth==0||depth>53||width<=0.||width>1.||!(0.0<=window[0]&&window[0]<window[1]&&window[1]<=1.0){
        return Err("E_TYPE: actual continuous collision partition policy and signed cell".into());
    }
    if limit==0{
        b.reserve(2048)?;
        return Ok(json!({"triangles":[first,second],"intervals":[{"parameter":window,
            "classification":"unresolved-aggregate-temporal-contact-grant"}],"coverageComplete":true,
            "parameter":window,"testedTemporalCells":0,"state":"unresolved"}));
    }
    let extent=limit.checked_add(depth).and_then(|v|v.checked_add(2)).ok_or("E_LIMIT: collision interval extent")?;
    b.reserve(bytes(depth+2,std::mem::size_of::<Segment>())?.checked_add(bytes(extent,2048)?).ok_or("E_LIMIT: collision interval/output admission")?)?;
    let [a0,a1,a2]=triangles[first].vertices;let[z0,z1,z2]=triangles[second].vertices;
    let zero_thickness=triangles[first].radius==0.&&triangles[second].radius==0.;
    let bounded_zero_sheet_endpoint=zero_thickness&&
        program["continuous"]["allowVariableContactNormalization"]==true&&
        law.is_some_and(|row|row.frictionless_finite_patch&&row.anchor_rows.is_some()&&
            row.impact_rotation_chart.is_none()&&row.moving_cartesian_face.is_none()&&
            row.rotating_deforming_bearing.is_none()&&row.sliding_normal.is_none())&&
        super::affine_impact::admits_bounded_event_policy(program)?;
    let endpoint=if zero_thickness{
        endpoint_only.map(|entry|b.with_live_scope(|b|exact_finite_seating_endpoint(entry,[a0,a1,a2,z0,z1,z2],sources,path,time,program,b,c)))
            .transpose()?.flatten()
    }else{None};
    let local=translated_local([a0,a1,a2,z0,z1,z2],sources,b,c)?;
    let edge_anchors=if zero_thickness{law.map(|law|anchored_edge_contact::anchors(law,b,c)).transpose()?.flatten()}else{None};
    let affine=if local.is_none(){
        common_affine([a0,a1,a2,z0,z1,z2],sources,b,c)?
    }else{None};
    let rotating_original=if let Some(chart)=law.and_then(|p|p.moving_cartesian_face).filter(|v|v.material_carrier()){
        let mut positions=[[&Value::Null;3];6];
        for (i,id) in [a0,a1,a2,z0,z1,z2].into_iter().enumerate(){
            let point=sources[id]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual rotating source surface vertex")?;
            positions[i]=[&point[0],&point[1],&point[2]];
        }
        let Some((point_side,focal,_))=law.and_then(vertex_face_anchors)else{
            return Err("E_BINDING: original rotating face must expose its actual focal source vertex".into());
        };
        let carrier=super::rotating_face::Carrier::read(positions,chart,point_side,focal,program,b,c)?;
        let model=correlated_narrow::Source::read_bound_positions(carrier.locals,size(&program["maximumExpressionDepth"])?,b,c)?;
        model.map(|model|(carrier,model))
    }else{None};
    let proper_impact=if let Some(chart)=law.and_then(|row|row.impact_rotation_chart){
        if !zero_thickness{return Err("E_SCOPE: actual proper-carrier impact on independently authorized zero sheets".into());}
        let passive=law.is_some_and(|row|row.passive_rotating_departure);
        let anchors=law.and_then(vertex_face_anchors);
        // An inactive discovery template still signs the order of its actual
        // source triangles, but its placeholder weights do not locate the
        // already-applied impact. Infer the focal support at departure only.
        let side=if let Some((side,_,_))=anchors{side}
            else if passive{1-law.and_then(|row|row.ordered_second_face)
                .ok_or("E_BINDING: passive proper-carrier template needs ordered original surfaces")?}
            else{return Err("E_BINDING: actual proper-carrier impact law needs its original focal corner and finite support".into());};
        let mut world=[[&Value::Null;3];6];
        let ids=if side==0{[a0,a1,a2,z0,z1,z2]}else{[z0,z1,z2,a0,a1,a2]};
        for (i,id) in ids.into_iter().enumerate(){
            let p=sources[id]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual rotating impact source vertex")?;
            world[i]=[&p[0],&p[1],&p[2]];
        }
        let carrier=admit_native_impact_carrier(world,chart,program,b,c)?;
        let ordered=if side==0{carrier.locals}else{std::array::from_fn(|i|carrier.locals[(i+3)%6])};
        let model=correlated_narrow::Source::read_bound_positions(ordered,size(&program["maximumExpressionDepth"])?,b,c)?
            .ok_or("E_UNIDENTIFIED: original proper-carrier local swept finite model")?;
        Some((chart,side,anchors,world,carrier,model,passive))
    }else{None};
    let rotating_bearing=if let Some(chart)=law.and_then(|row|row.rotating_deforming_bearing){
        if !zero_thickness{return Err("E_SCOPE: genuinely rotating bearing is two original zero-thickness boundary faces".into());}
        let face=law.and_then(|row|row.ordered_second_face).ok_or("E_BINDING: actual rotating bearing signed surface order")?;
        let ids=if face==1{[a0,a1,a2,z0,z1,z2]}else{[z0,z1,z2,a0,a1,a2]};
        let mut points=[[&Value::Null;3];6];
        for (i,id) in ids.into_iter().enumerate(){
            let p=sources[id]["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual rotating bearing source vertex")?;
            points[i]=[&p[0],&p[1],&p[2]];
        }
        let (carrier,model)=rotating_deforming_bearing_source(points,chart,program,b,c)?;
        Some((chart,carrier,model))
    }else{None};
    let mut sliding_edge_zero_terms=None;
    let mut paired_source=None;
    let axial_model=match (law.and_then(|law|law.sliding_normal),edge_anchors){
        (Some(binding),Some(anchors)) if binding.prescribed_axial=>{
            let mut corners=[[&[][..];3];2];
            for (row,ids) in corners.iter_mut().zip([[a0,a1,a2],[z0,z1,z2]]){
                for (column,id) in row.iter_mut().zip(ids){
                    *column=sources[id]["position"].as_array().ok_or("E_BINDING: actual axial edge position")?;
                }
            }
            let direction=if binding.authored_pair_reversed{binding.direction.map(|v|-v)}else{binding.direction};
            let model=prescribed_axial_edges(corners,anchors.weights,direction,size(&program["maximumExpressionDepth"])?,b,c)?
                .ok_or("E_BINDING: independently rebound exact axial contact references")?;
            Some((binding,anchors,model))
        },
        _=>None,
    };
    let mut exact_collinear_anchor_coincidence=None;
    let mut affine_local_distance=None;
    let mut pending=Vec::new();pending.try_reserve_exact(depth+2)?;pending.push(Segment{low:window[0],high:window[1],depth:0});let mut records=Vec::new();records.try_reserve_exact(extent)?;let mut count=0;let mut proved=true;let mut penetration=false;let mut common_plane=None;let mut affine_plane=None;let mut frame_plane=None;let mut parallel_basis=None;let mut edge_axes=[[None;3];3];let mut exact_vertex_face=None;let mut exact_edge_anchors=None;let mut exact_thickness_support=None;let mut exact_harmonic_support=None;let mut exact_normalized_support=None;let mut symbolic_patch_anchor=None;let mut normal_covector_axes=None;let mut oblique_model=None;let mut prescribed_model=None;let mut articulated_patch_model=None;
    while let Some(segment)=pending.pop(){b.charge(1,c)?;let mut axis=None;let mut moving=None;let mut topological=None;let mut crossing=None;let mut planar_contact=None;let mut fixed_contact=None;let mut near=None;let mut common_translation=false;let mut exact_affine_plane=false;let mut admitted_patch=false;let mut common_frame=None;let mut common_metric_frame=false;let mut thick=None;let mut exact_envelope=None;let mut anchor_envelope=None;let mut harmonic_envelope=None;let mut normalized_envelope=None;let mut strict_moving_overlap=None;let mut moving_feature_envelope=None;let mut swept_envelope=None;let mut affine_metric_envelope=None;let mut swept_order=None;let mut attempted_feature_support=false;let mut admitted_thick=false;let mut moving_thick=false;let mut moving_edge=None;let mut anchored_edge=None;let mut sliding_edge=None;let mut isolated_point=None;let mut interior_contact=None;let mut collar_proof=None;let mut separating_impact_boundary=None;let mut approaching_impact_boundary=None;
        let mut correlated_clearance=false;
        let mut direct_relative_clearance=false;
        let mut independent_pivot_clearance=false;
        let mut correlated_crossing=false;
        let mut focal_source_margins=None;
        let mut focal_normal_gradient=None;
        let mut cartesian_face_weights=None;
        let mut rotating_face_frame=None;
        let mut articulated_patch=None;
        let mut zero_sheet_endpoint=None;
        let mut moving_edge_endpoint=None;
        let mut seating_endpoint=None;
        let mut cell_coplanar_anchor=false;
        let mut cell_sliding_patch_axis=None;
        let mut cell_fixed_oblique_axis=None;
        let mut cell_prescribed_rotation_axis=None;
        let mut cell_prescribed_rotation_local_motion=false;
        let mut pressure_footprint=None;
        let mut rotating_bearing_frame=None;
        if count<limit{count+=1;let u=Range::interval(segment.low,segment.high);let a=vertices(&triangles[first],sources,path,time,u,program,b,c)?;let z=vertices(&triangles[second],sources,path,time,u,program,b,c)?;
            let (world_a,world_z)=(a,z);
            let (a,z)=if all_defined(&a)&&all_defined(&z){
                if let Some([a0,a1,a2,z0,z1,z2])=local{
                    common_translation=true;([a0,a1,a2],[z0,z1,z2])
                }else if let Some(frame)=&affine{
                    if zero_thickness{common_frame=nonsingular(&frame.matrix,path,time,u,program,b,c)?;}
                    else{
                        let position=|index|path.value(index,u,false);
                        let velocity=|index|path.value(index,u,true);
                        let state=interval::State{coordinate:&position,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                        let mut evaluate=|term:&Value,b:&mut Budget|interval::evaluate(term,&state,program,b,c);
                        common_metric_frame=rigid_reference::prove(frame.matrix,size(&program["maximumExpressionDepth"])?,&mut evaluate,b,c)?;
                    }
                    if common_frame.is_some()||common_metric_frame{
                        let [a0,a1,a2,z0,z1,z2]=frame.local;
                        ([a0,a1,a2],[z0,z1,z2])
                    }else{(a,z)}
                }else{(a,z)}
            }else{(a,z)};
            // Exact shared incidence describes centre sheets only. It
            // cannot prove nonintersection of two positive envelopes, even
            // when both triangles belong to the same apparent shell.
            if all_defined(&world_a)&&all_defined(&world_z){
                if let Some((binding,anchors,model))=&axial_model{
                    let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                    let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                        time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                    sliding_edge=b.with_live_scope(|b|observe_axial_edges(model,*anchors,&state,program,b,c))?
                        .map(|(parameters,sides)|(*anchors,parameters,sides,*binding,"shared-proper-axial-frame-on-retained-clock"));
                }
            }
            if let Some((chart,carrier,model))=&rotating_bearing{
                let maximum=size(&program["continuous"]["forceBalance"]["maximumCoordinates"])?;
                if all_defined(&world_a)&&all_defined(&world_z)&&path.previous.len()<=maximum{
                    let proof=b.with_live_scope(|b|{
                        let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                        let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                            time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                        let Some((normal,rate))=carrier.bearing_axes(*chart,&state,b,c,program)?else{return Ok(None);};
                        let Some(cell)=model.enclose(&state,program,b,c)?else{return Ok(None);};
                        if !cell.fixed_face_orientation_positive(0,chart.axis,chart.sign,b,c)?||
                            !cell.fixed_face_orientation_positive(1,chart.axis,-chart.sign,b,c)?{return Ok(None);}
                        let Some(gradient)=model.fixed_normal_focal(0,0,*chart,path.previous.len(),&state,None,program,b,c)?else{return Ok(None);};
                        let [a,z]=cell.origin_relative_pair();
                        let Some(area)=contact_area::observe(a,z,chart.axis,"proved-prescribed-orthogonal-reference",b,c)?
                            else{return Ok(None);};
                        Ok(Some((normal,rate,area,gradient)))
                    })?;
                    if let Some((normal,rate,area,gradient))=proof{
                        b.reserve(bytes(gradient.capacity(),std::mem::size_of::<Range>())?
                            .checked_add(bytes(gradient.len(),128)?).ok_or("E_LIMIT: actual rotating bearing work column")?)?;
                        planar_contact=Some((chart.axis,"exact-co-rotating-deforming-open-metric-footprint",0,0));
                        admitted_patch=true;
                        pressure_footprint=Some(area);
                        focal_normal_gradient=Some(gradient);
                        rotating_bearing_frame=Some((chart.rotation_axis,chart.axis,normal,rate));
                    }
                }
            }
            if let Some((chart,side,_,_,carrier,model,_))=&proper_impact{
                if let Some(pivot)=chart.impact_pivot_corner{
                    if all_defined(&world_a)&&all_defined(&world_z){
                        moving=b.with_live_scope(|b|{
                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                            let Some((normal,_,Some(_),_))=carrier.observe(*chart,&state,b,c,program)?else{return Ok(None);};
                            let Some(cell)=model.enclose(&state,program,b,c)?else{return Ok(None);};
                            if !cell.fixed_face_orientation_positive(*side,chart.axis,chart.sign,b,c)?{return Ok(None);}
                            let gap=cell.signed_metric_point_gap(*side,pivot,chart.axis,chart.sign);
                            // Whole rigid body triangle is strictly above
                            // the actual supporting sheet because its
                            // other two vertices are strictly ABOVE the
                            // already-separated original pivot.
                            Ok((gap.defined&&gap.low>0.).then_some(MovingAxis{index:1-*side,direction:normal,
                                signed_lower:gap.low,thickness_upper:0.}))
                        })?;
                        independent_pivot_clearance=moving.is_some();
                    }
                }
            }
            if rotating_bearing_frame.is_none()&&moving.is_none()&&sliding_edge.is_none()&&zero_thickness{topological=shared_separation(&triangles[first],&triangles[second],a,z,b,c)?;}
            if rotating_bearing_frame.is_none()&&moving.is_none()&&sliding_edge.is_none()&&topological.is_none(){let middle=segment.low+(segment.high-segment.low)*0.5;
                let am=if common_translation||common_frame.is_some()||common_metric_frame{midpoint(a)}else{midpoint(vertices(&triangles[first],sources,path,time,Range::exact(middle),program,b,c)?)};
                let zm=if common_translation||common_frame.is_some()||common_metric_frame{midpoint(z)}else{midpoint(vertices(&triangles[second],sources,path,time,Range::exact(middle),program,b,c)?)};
                if let(Some(am),Some(zm))=(am,zm){let padding=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius)).high;if !padding.is_finite(){return Err("E_NUMERIC: actual collision thickness sum".into());}
                    let mut shared=None;let mut count=0;for ai in 0..3{for zi in 0..3{if triangles[first].vertices[ai]==triangles[second].vertices[zi]{shared=Some((ai,zi));count+=1;}}}if count!=1||!zero_thickness{shared=None;}
                    if let Some((direction,vertex_only))=separating_axis(a,z,am,zm,padding,shared,b,c)?{
                        axis=Some(direction);
                        if vertex_only{topological=Some("shared-vertex-separating-halfspaces");}
                    }}
            }
            let mut relative_cell=None;
            if rotating_bearing_frame.is_none()&&moving.is_none()&&sliding_edge.is_none()&&axis.is_none()&&topological.is_none()&&common_frame.is_none()&&!common_translation&&!common_metric_frame&&all_defined(&world_a)&&all_defined(&world_z){
                if let Some([a0,a1,a2,z0,z1,z2])=direct_relative_cell([a0,a1,a2,z0,z1,z2],sources,path,u,b,c)?{
                    let a=[a0,a1,a2];let z=[z0,z1,z2];
                    // Translation of the shared origin preserves both the
                    // metric and every incidence. No contact law is
                    // synthesized from this path-only geometric evidence.
                    if zero_thickness{
                        topological=shared_separation(&triangles[first],&triangles[second],a,z,b,c)?;
                    }
                    if topological.is_none(){
                        let radius=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius));
                        if radius.defined{
                            if let (Some(am),Some(zm))=(midpoint(a),midpoint(z)){
                                if let Some((direction,_))=separating_axis(a,z,am,zm,radius.high,None,b,c)?{
                                    axis=Some(direction);
                                }
                            }
                            if axis.is_none(){moving=moving_axis(a,z,radius.high,b,c)?;}
                        }
                    }
                    direct_relative_clearance=topological.is_some()||axis.is_some()||moving.is_some();
                }
            }
            if rotating_bearing_frame.is_none()&&moving.is_none()&&sliding_edge.is_none()&&axis.is_none()&&topological.is_none()&&common_frame.is_none()&&!common_translation&&!common_metric_frame{
                let radius=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius));
                if radius.defined{
                    moving=moving_axis(a,z,radius.high,b,c)?;
                    // Keep the original raw interval witness when already
                    // sufficient. When not, independently retain the common
                    // original expression basis and evaluate relative motion
                    // on this very same clock, not a resampled viewport.
                    if moving.is_none()&&all_defined(&world_a)&&all_defined(&world_z){
                        if paired_source.is_none(){
                            paired_source=Some(correlated_narrow::Source::read([a0,a1,a2,z0,z1,z2],sources,
                                size(&program["maximumExpressionDepth"])?,b,c)?);
                            if paired_source.as_ref().is_some_and(Option::is_some){
                                b.reserve(bytes(2,std::mem::size_of::<correlated_narrow::Cell>())?)?;
                            }
                        }
                        if let Some(Some(model))=&paired_source{
                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                            relative_cell=b.with_live_scope(|b|model.enclose(&state,program,b,c))?;
                            if let Some(cell)=&relative_cell{
                                moving=cell.separate(radius.high,b,c)?;
                                correlated_clearance=moving.is_some();
                            }
                        }
                    }
                }
            }
            if axis.is_none()&&moving.is_none()&&topological.is_none()&&!zero_thickness{
                if let Some(fraction)=collar_fraction{
                    let padding=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius));
                    if padding.defined{
                        collar_proof=joined_collar(a,z,&triangles[first],&triangles[second],fraction,padding.high,b,c)?;
                    }
                }
            }
            if rotating_bearing_frame.is_none()&&sliding_edge.is_none()&&axis.is_none()&&moving.is_none()&&topological.is_none()&&collar_proof.is_none(){
                crossing=transverse_crossing(a,z,b,c)?;
                if crossing.is_none(){
                    if let Some(cell)=&relative_cell{
                        crossing=cell.crossing(b,c)?;
                        correlated_crossing=crossing.is_some();
                    }
                }
                if crossing.is_none(){
                    let common=if common_frame.is_some(){[false;3]}else{match common_plane{
                        Some(value)=>value,
                        None=>{let value=shared_plane_expression(&triangles[first],&triangles[second],sources,b,c)?;common_plane=Some(value);value}
                    }};
                    let oblique=if common_frame.is_some(){
                        match frame_plane{
                            Some(value)=>value,
                            None=>{let value=local_plane(a,z,b,c)?;frame_plane=Some(value);value}
                        }
                    }else if all_defined(&a)&&all_defined(&z){
                        match affine_plane{Some(value)=>value,None=>{
                            let value=independently_common_plane([a0,a1,a2,z0,z1,z2],sources,size(&program["maximumExpressionDepth"])?,b,c)?;
                            affine_plane=Some(value);value
                        }}
                    }else{None};
                    exact_affine_plane=oblique.is_some();
                    let world_relative=relative_cell.as_ref().map(correlated_narrow::Cell::origin_relative_pair);
                    let [metric_a,metric_z]=world_relative.unwrap_or([world_a,world_z]);
                    let [tested_a,tested_z]=world_relative.unwrap_or([a,z]);
                    let mut prescribed_metric=None;
                    planar_contact=coplanar_contact(tested_a,tested_z,common,oblique,b,c)?;
                    if zero_thickness&&common_frame.is_none()&&
                        program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true{
                        if let Some(weights)=law.filter(|row|row.frictionless_finite_patch).and_then(|row|row.anchor_rows){
                            let uniform=if let Some(value)=normal_covector_axes{value}else{
                                let value=invariant_normal_covector_axes(&triangles[first],&triangles[second],sources,weights,b,c)?;
                                normal_covector_axes=Some(value);value
                            };
                            // Establish the actual world plane over the cell.
                            // The finite projected contact patch may move; the
                            // generalized normal covector cannot depend on
                            // the pressure's location on either source face.
                            for k in 0..3{
                                if !uniform[k]{continue;}
                                let level=world_a[0][k].low;
                                if !world_a.iter().chain(&world_z).all(|p|p[k].defined&&
                                    (common[k]||p[k].low==level&&p[k].high==level)){continue;}
                                let an=cross(subtract(metric_a[1],metric_a[0]),subtract(metric_a[2],metric_a[0]));
                                let zn=cross(subtract(metric_z[1],metric_z[0]),subtract(metric_z[2],metric_z[0]));
                                let opposed=dot(an,zn);
                                if opposed.defined&&opposed.high<0.&&
                                    (planar_contact.is_some_and(|(axis,_,_,_)|axis==k)||
                                     projected_sat_overlap(metric_a,metric_z,an,zn,b,c)?){
                                    cell_sliding_patch_axis=Some(k);
                                    if planar_contact.is_none(){
                                        planar_contact=Some((k,"strict-open-projected-sat-overlap",0,0));
                                    }
                                    break;
                                }
                            }
                            if cell_sliding_patch_axis.is_none(){
                                if oblique_model.is_none(){
                                    oblique_model=Some(fixed_oblique_patch([a0,a1,a2,z0,z1,z2],sources,weights,
                                        size(&program["maximumExpressionDepth"])?,b,c)?);
                                }
                                if let Some(Some(model))=&oblique_model{
                                    let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                    let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                    let mut coincident=true;
                                    for term in &model.separation_terms{
                                        let value=interval::evaluate(term,&state,program,b,c)?;
                                        if !value.defined||value.low!=0.||value.high!=0.{coincident=false;break;}
                                    }
                                    if coincident{
                                        let k=model.projection_axis;
                                        let an=cross(subtract(metric_a[1],metric_a[0]),subtract(metric_a[2],metric_a[0]));
                                        let zn=cross(subtract(metric_z[1],metric_z[0]),subtract(metric_z[2],metric_z[0]));
                                        let opposed=dot(an,zn);
                                        if opposed.defined&&opposed.high<0.{
                                            let witnessed=coplanar_contact(metric_a,metric_z,[false;3],Some(k),b,c)?;
                                            if witnessed.is_some()||projected_sat_overlap(metric_a,metric_z,an,zn,b,c)?{
                                                cell_fixed_oblique_axis=Some(k);
                                                planar_contact=witnessed.or(Some((k,"strict-open-projected-sat-overlap",0,0)));
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if zero_thickness&&program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true{
                        if let Some(weights)=law.filter(|row|row.frictionless_finite_patch||row.prescribed_friction_patch).and_then(|row|row.anchor_rows){
                            if prescribed_model.is_none(){
                                prescribed_model=Some(prescribed_patch([a0,a1,a2,z0,z1,z2],sources,weights,program,b,c)?);
                            }
                            if let Some(Some(model))=&prescribed_model{
                                let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                if let Some((metric,local_motion))=b.with_live_scope(|b|admitted_prescribed_patch(model,&state,program,b,c))?{
                                    let axis=model.projection_axis;
                                    prescribed_metric=Some(metric);
                                    cell_prescribed_rotation_axis=Some(axis);
                                    cell_prescribed_rotation_local_motion=local_motion;
                                    planar_contact=Some((axis,"exact-prescribed-shared-rotation-rest-plane",0,0));
                                }
                            }
                        }
                    }
                    // Material nesting and uniform relative virtual work
                    // are proved against every actual source coefficient.
                    // This supports independently driven normal coordinates
                    // and a changing face orientation without presuming a
                    // rigid shared reference or a pressure distribution.
                    let force_policy=&program["continuous"]["forceBalance"];
                    if zero_thickness&&planar_contact.is_none()&&force_policy["requireFiniteLoadSupportWindows"]==true{
                        let signed=law.filter(|row|row.frictionless_finite_patch)
                            .and_then(|row|row.ordered_second_face.zip(row.anchor_rows));
                        if let (Some((support,weights)),Some(cell),Some(Some(model)))=
                            (signed,relative_cell.as_ref(),paired_source.as_ref()){
                            let first=1-support;
                            if articulated_patch_model.is_none(){
                                let rows=model.articulated_patch_rows(first,weights,b,c)?;
                                articulated_patch_model=Some(if let Some(rows)=rows{
                                    if rows.iter().flatten().all(|&w|(0. ..=1.).contains(&w)){
                                        Some((rows,None))
                                    }else{
                                        contact_area::support_chart_fraction(rows,b,c)?.map(|fraction|(rows,Some(fraction)))
                                    }
                                }else{None});
                            }
                            if let Some(Some((rows,clipped)))=articulated_patch_model{
                                let coordinates=path.previous.len();
                                if coordinates<=size(&force_policy["maximumCoordinates"])?{
                                    let observed=b.with_live_scope(|b|{
                                        let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                        let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                            time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                        if !model.focal_clock_coincidence(weights,&state,program,b,c)?{return Ok(None);}
                                        let Some(area)=cell.articulated_patch_metric(first,clipped,b,c)?else{return Ok(None);};
                                        let Some(gradient)=model.focal_normal_gradient(cell,weights,first,coordinates,&state,program,b,c)?
                                            else{return Ok(None);};
                                        Ok(Some((area,gradient)))
                                    })?;
                                    if let Some((area,gradient))=observed{
                                        b.reserve(bytes(gradient.capacity(),std::mem::size_of::<Range>())?
                                            .checked_add(bytes(gradient.len(),128)?).ok_or("E_LIMIT: articulated finite patch wrench")?)?;
                                        focal_normal_gradient=Some(gradient);
                                        let predicate=if clipped.is_some(){"exact-source-affine-material-overlap"}
                                            else{"exact-source-affine-material-nesting"};
                                        planar_contact=Some((area.projection_axis,predicate,0,0));
                                        pressure_footprint=Some(area);
                                        articulated_patch=Some((first,rows,clipped));
                                    }
                                }
                            }
                        }
                    }
                    if admitted_constraint.is_some()&&planar_contact.is_some()&&zero_thickness{
                        b.charge(96,c)?;
                        let an=cross(subtract(tested_a[1],tested_a[0]),subtract(tested_a[2],tested_a[0]));
                        let zn=cross(subtract(tested_z[1],tested_z[0]),subtract(tested_z[2],tested_z[0]));
                        let opposed=dot(an,zn);
                        admitted_patch=articulated_patch.is_some()||cell_prescribed_rotation_axis.is_some()||opposed.defined&&opposed.high<0.;
                        if admitted_patch&&program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true{
                            if let Some((axis,_,_,_))=planar_contact.filter(|_|articulated_patch.is_none()){
                                let ([one,two],frame)=if let Some(metric)=prescribed_metric{
                                    (metric,"proved-prescribed-orthogonal-reference")
                                }else if world_relative.is_some(){
                                    ([metric_a,metric_z],"source-correlated-world-translation")
                                }else{
                                    // A shared nonsingular affine frame is
                                    // not automatically a world area metric.
                                    ([world_a,world_z],"original-world")
                                };
                                pressure_footprint=b.with_live_scope(|b|{
                                    b.reserve(8192)?;
                                    contact_area::observe(one,two,axis,frame,b,c)
                                })?;
                            }
                            if let Some(weights)=law.and_then(|law|law.anchor_rows){
                                let symbolic=if let Some(value)=symbolic_patch_anchor{value}else{
                                    let value=anchored_edge_contact::coincident_weights(&triangles[first],&triangles[second],weights,sources,
                                        size(&program["maximumExpressionDepth"])?,b,c)?;
                                    symbolic_patch_anchor=Some(value);value
                                };
                                cell_coplanar_anchor=symbolic||exact_cell_anchor_coincidence(a,z,weights,b,c)?;
                            }
                        }
                    }
                    if planar_contact.is_none(){
                        if let Some(anchors)=edge_anchors{
                            let deforming=law.and_then(|row|row.sliding_normal).is_some_and(|row|row.deforming);
                            let fixed_anchor_sides=if deforming{None}
                                else{anchored_edge_contact::opposing_plane(a,z,anchors,b,c)?};
                            if let Some(sides)=fixed_anchor_sides{
                                let invariant=match exact_edge_anchors{
                                    Some(value)=>value,
                                    None=>{
                                        let value=anchored_edge_contact::invariant(&triangles[first],&triangles[second],anchors,sources,
                                            size(&program["maximumExpressionDepth"])?,b,c)?;
                                        exact_edge_anchors=Some(value);value
                                    }
                                };
                                if invariant{anchored_edge=Some((anchors,sides));}
                            }
                            if anchored_edge.is_none(){
                                if let Some(binding)=law.and_then(|law|law.sliding_normal).filter(|binding|!binding.prescribed_axial){
                                    let normal=binding.direction;
                                    if sliding_edge_zero_terms.is_none(){
                                        sliding_edge_zero_terms=Some(anchored_edge_contact::plane_zero_terms(
                                            &triangles[first],&triangles[second],anchors,normal,sources,
                                            size(&program["maximumExpressionDepth"])?,b,c)?);
                                    }
                                    let terms=sliding_edge_zero_terms.as_ref().and_then(Option::as_deref);
                                    let mut closure=terms.is_some_and(|terms|terms.is_empty()).then_some("all-source-bases");
                                    if closure.is_none()&&(binding.coulomb||law.is_some_and(|row|row.frictionless_finite_patch)){
                                        if let Some(terms)=terms{
                                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                            if anchored_edge_contact::zero_on_clock(terms,b,c,|term,b|
                                                interval::evaluate(term,&state,program,b,c))?{
                                                closure=Some("reduced-source-bases-on-retained-clock");
                                            }
                                        }
                                        if closure.is_none()&&anchored_edge_contact::closed_fixed_plane(world_a,world_z,anchors,normal,b,c)?{
                                            closure=Some("exact-cell-coordinate-projections");
                                        }
                                    }
                                    if let Some(closure)=closure{
                                        if !binding.deforming||anchored_edge_contact::oriented_deforming_edges(
                                            world_a,world_z,anchors,binding.direction,binding.authored_pair_reversed,b,c)?{
                                            sliding_edge=anchored_edge_contact::sliding_contact(world_a,world_z,anchors,b,c)?
                                                .filter(|(limits,_)|!binding.deforming||!binding.coulomb||
                                                    limits.iter().all(|v|v.low>0.&&v.high<1.))
                                                .map(|(limits,sides)|(anchors,limits,sides,binding,closure));
                                        }
                                    }
                                }
                            }
                        }
                        if anchored_edge.is_none()&&sliding_edge.is_none()&&zero_thickness{
                            isolated_point=isolated_point_contact(a,z,&triangles[first],&triangles[second],sources,b,c)?;
                        }
                        if anchored_edge.is_none()&&sliding_edge.is_none()&&isolated_point.is_none()&&zero_thickness{
                            if let (Some((side,vertex,weights)),Some(chart))=(law.and_then(vertex_face_anchors),law.and_then(|law|law.moving_cartesian_face)){
                                let force_policy=&program["continuous"]["forceBalance"];
                                let coordinates=path.previous.len();
                                if law.is_some_and(|row|row.ordered_second_face==Some(1-side))&&
                                    force_policy["requireFiniteLoadSupportWindows"]==true&&coordinates<=size(&force_policy["maximumCoordinates"])?{
                                    let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                    let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                        time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                    let found=b.with_live_scope(|b|{
                                        let witness=|cell:&correlated_narrow::Cell,model:&correlated_narrow::Source<'_>,actual_body_opening:Option<[Range;2]>,b:&mut Budget|
                                            ->Result<Option<([Range;2],[Range;3],Vec<Range>)>>{
                                            let margins=match actual_body_opening{Some(margins)=>Some(margins),
                                                None=>cell.vertex_on_open_face_support(side,vertex,b,c)?};
                                            let (Some(margins),Some(row))=(margins,
                                                cell.sliding_fixed_normal_barycentric(side,vertex,chart.axis,chart.sign,b,c)?)else{return Ok(None);};
                                            let affine_path=(!chart.material_carrier()).then_some((path,time));
                                            let Some(gradient)=model.fixed_normal_focal(side,vertex,chart,coordinates,&state,affine_path,program,b,c)?else{return Ok(None);};
                                            Ok(Some((margins,row,gradient)))
                                        };
                                        if let Some(scope)=chart.carrier_scope(){
                                            // A valid analytic chart must not hide an undefined common
                                            // world translation or a nonfinite actual source corner.
                                            if !all_defined(&world_a)||!all_defined(&world_z){return Ok(None);}
                                            let Some((carrier,model))=rotating_original.as_ref()else{return Ok(None);};
                                            let Some((normal,rate,independent,rotor))=carrier.observe(chart,&state,b,c,program)?else{return Ok(None);};
                                            if independent.is_some()!=chart.independent_body()||
                                                rotor.is_some()!=chart.body_local_rotor_axis.is_some(){return Ok(None);}
                                            let Some(cell)=model.enclose(&state,program,b,c)?else{return Ok(None);};
                                            Ok(witness(&cell,model,independent.map(|value|value.0),b)?
                                                .map(|result|(result,Some((scope,normal,rate,chart.independent_body_scope().zip(independent),chart.body_local_rotor_axis.zip(rotor))))))
                                        }else if let (Some(cell),Some(Some(model)))=(relative_cell.as_ref(),paired_source.as_ref()){
                                            Ok(witness(cell,model,None,b)?.map(|result|(result,None)))
                                        }else{Ok(None)}
                                    })?;
                                    if let Some(((margins,row,gradient),carrier))=found{
                                        b.reserve(bytes(gradient.capacity(),std::mem::size_of::<Range>())?
                                            .checked_add(bytes(gradient.len(),128)?).ok_or("E_LIMIT: actual moving face normal covector")?)?;
                                        focal_normal_gradient=Some(gradient);
                                        focal_source_margins=Some(margins);
                                        cartesian_face_weights=Some(row.map(|v|[v.low,v.high]));
                                        rotating_face_frame=carrier;
                                        interior_contact=Some((side,vertex,weights));
                                    }

                                }
                            }else if let Some((side,vertex,weights))=law.and_then(vertex_face_anchors){
                                let (point,face)=if side==0{(a,z)}else{(z,a)};
                                if vertex_face_halfspace(point,vertex,face,b,c)?{
                                    let exact=match exact_vertex_face{
                                        Some(value)=>value,
                                        None=>{
                                            let (p,f)=if side==0{(&triangles[first],&triangles[second])}
                                                else{(&triangles[second],&triangles[first])};
                                            let [x,y,z]=f.vertices;
                                            let value=invariant_vertex_face([p.vertices[vertex],x,y,z],weights,sources,
                                                size(&program["maximumExpressionDepth"])?,b,c)?;
                                            exact_vertex_face=Some(value);value
                                        }
                                    };
                                    if exact{interior_contact=Some((side,vertex,weights));}
                                }
                                // A source-clock constrained focal seat can
                                // retain an independent normal DOF. Require
                                // the declared second material face to be
                                // the actual support and reject its back side.
                                if interior_contact.is_none()&&law.is_some_and(|row|row.ordered_second_face==Some(1-side)){
                                    if let (Some(cell),Some(Some(model)),Some(rows))=
                                        (relative_cell.as_ref(),paired_source.as_ref(),law.and_then(|law|law.anchor_rows)){
                                        if let Some(margins)=cell.vertex_on_open_face_support(side,vertex,b,c)?{
                                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                            if model.focal_clock_coincidence(rows,&state,program,b,c)?{
                                                focal_source_margins=Some(margins);
                                                interior_contact=Some((side,vertex,weights));
                                                let force_policy=&program["continuous"]["forceBalance"];
                                                let coordinates=path.previous.len();
                                                if force_policy["requireFiniteLoadSupportWindows"]==true&&
                                                    coordinates<=size(&force_policy["maximumCoordinates"])?{
                                                    let observed=b.with_live_scope(|b|model.focal_normal_gradient(
                                                        cell,rows,side,coordinates,&state,program,b,c))?;
                                                    if let Some(gradient)=observed{
                                                        b.reserve(bytes(gradient.capacity(),std::mem::size_of::<Range>())?
                                                            .checked_add(bytes(gradient.len(),128)?).ok_or("E_LIMIT: focal native normal covector")?)?;
                                                        focal_normal_gradient=Some(gradient);
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if anchored_edge.is_none()&&sliding_edge.is_none()&&isolated_point.is_none()&&interior_contact.is_none(){fixed_contact=singleton_contact(a,triangles[first].vertices,z,triangles[second].vertices,b,c)?;}
                    }
                }
            }
            if zero_thickness&&axis.is_none()&&moving.is_none()&&topological.is_none()&&crossing.is_none()&&
                planar_contact.is_none()&&fixed_contact.is_none()&&anchored_edge.is_none()&&sliding_edge.is_none()&&isolated_point.is_none()&&interior_contact.is_none()&&all_defined(&a)&&all_defined(&z){
                'edges:for i in 0..3{for j in 0..3{
                    b.charge(16,c)?;
                    let reference=match &mut edge_axes[i][j]{
                        Some(value)=>*value,
                        place=>{
                            let value=if common_frame.is_some()||common_translation{
                                let ends=[a[i],a[(i+1)%3],z[j],z[(j+1)%3]].map(|p|p.map(|v|v.low));
                                crate::native_geometry::common_line_axis(ends,[[0.;3];4],b,c)?
                            }else{
                                let a=triangles[first].vertices;let z=triangles[second].vertices;
                                invariant_line([a[i],a[(i+1)%3],z[j],z[(j+1)%3]],sources,size(&program["maximumExpressionDepth"])?,b,c)?
                            };
                            // A reference transform may prove nonsingular
                            // only on some cells; never reuse an axis from
                            // a different coordinate system.
                            if common_frame.is_none()&&affine.is_none(){*place=Some(value);}
                            value
                        }
                    };
                    if let Some(axis)=reference{
                        let weights=law.and_then(|law|law.anchor_rows);
                        // Only the two actual source edges may own these
                        // material points. An anchor on an unrelated face
                        // or a normal-only plane equation cannot establish
                        // the closed finite-support intersection.
                        let common_anchor=if let Some(weights)=weights.filter(|w|w[0][(i+2)%3]==0.&&w[1][(j+2)%3]==0.){
                            let exact=match exact_collinear_anchor_coincidence{
                                Some(value)=>value,
                                None=>{
                                    let value=anchored_edge_contact::coincident_weights(&triangles[first],&triangles[second],weights,
                                        sources,size(&program["maximumExpressionDepth"])?,b,c)?;
                                    exact_collinear_anchor_coincidence=Some(value);value
                                }
                            };
                            if exact{Some(weights)}else{None}
                        }else{None};
                        if let Some(overlap)=supported_edge_contact(a,z,i,j,axis,common_anchor.is_some(),b,c)?{
                            moving_edge=Some((i,j,axis,overlap,common_anchor));break 'edges;
                        }
                    }
                }}
            }
            if sliding_edge.is_none()&&axis.is_none()&&moving.is_none()&&topological.is_none()&&crossing.is_none()&&collar_proof.is_none()&&common_frame.is_none()&&
                (triangles[first].radius>0.||triangles[second].radius>0.){
                let radii=[triangles[first].radius,triangles[second].radius];
                if a.iter().chain(&z).flatten().all(|v|v.defined&&v.low==v.high){
                    thick=crate::native_geometry::parallel_envelope(a.map(|p|p.map(|v|v.low)),z.map(|p|p.map(|v|v.low)),radii,contact,b,c)?;
                }else if all_defined(&a)&&all_defined(&z){
                    let basis=match parallel_basis{
                        Some(value)=>value,
                        None=>{
                            let value=invariant_parallel_basis([a0,a1,a2,z0,z1,z2],sources,size(&program["maximumExpressionDepth"])?,b,c)?;
                            parallel_basis=Some(value);value
                        }
                    };
                    if let Some([a0,a1,a2,z0,z1,z2])=basis{
                        thick=crate::native_geometry::parallel_envelope([a0,a1,a2],[z0,z1,z2],radii,contact,b,c)?;
                        if let Some(found)=&mut thick{
                            // Clear the stationary finite-face witness: it
                            // cannot stand in for currently sliding faces.
                            let overlap=opposed_projected_area(a,z,b,c)?;
                            found.set_projected_overlap(overlap);
                            moving_thick=true;
                        }
                    }
                }
                admitted_thick=thick.as_ref().is_some_and(|proof|proof.thickness==Ordering::Equal&&proof.projected_open_area)&&
                    admitted_constraint.is_some()&&exact_sum(radii[0],radii[1]).is_some();
                let parallel_decides=thick.as_ref().is_some_and(|proof|proof.thickness==Ordering::Greater||proof.projected_open_area);
                if !parallel_decides&&a.iter().chain(&z).flatten().all(|v|v.defined&&v.low==v.high){
                    exact_envelope=Some(crate::native_geometry::exact_triangle_envelopes(
                        a.map(|p|p.map(|v|v.low)),z.map(|p|p.map(|v|v.low)),radii,contact,law.and_then(|law|law.anchor_rows),b,c)?);
                    admitted_thick=exact_envelope.as_ref().is_some_and(|proof|proof.thickness==Ordering::Equal&&proof.author_anchors_at_minimum)
                        &&exact_sum(radii[0],radii[1]).is_some();
                }else if !parallel_decides&&all_defined(&a)&&all_defined(&z){
                    if let Some(weights)=law.and_then(|law|law.anchor_rows){
                        let support=match exact_thickness_support{
                            Some(value)=>value,
                            None=>{
                                let proof=thickness_support::derive(&triangles[first],&triangles[second],weights,sources,
                                    size(&program["maximumExpressionDepth"])?,contact,b,c)?;
                                exact_thickness_support=Some(proof);proof
                            }
                        };
                        if let Some(proof)=support{
                            if thickness_support::proves(proof,a,z,b,c)?{
                                admitted_thick=proof.relation==Ordering::Equal&&exact_sum(radii[0],radii[1]).is_some();
                                anchor_envelope=Some(proof);
                            }
                        }
                        if anchor_envelope.is_none(){
                            let harmonic=match exact_harmonic_support{
                                Some(value)=>value,
                                None=>{
                                    let result=thickness_support::harmonic(&triangles[first],&triangles[second],weights,sources,
                                        size(&program["maximumExpressionDepth"])?,contact,b,c)?;
                                    exact_harmonic_support=Some(result);result
                                }
                            };
                            if let Some(proof)=harmonic{
                                if let Some(direction)=thickness_support::harmonic_support(proof,world_a,world_z,b,c)?{
                                    admitted_thick=proof.relation==Ordering::Equal&&exact_sum(radii[0],radii[1]).is_some();
                                    harmonic_envelope=Some((proof,direction));
                                }
                            }
                        }
                        if anchor_envelope.is_none()&&harmonic_envelope.is_none(){
                            let normalized=match exact_normalized_support{
                                Some(value)=>value,
                                None=>{
                                    let result=thickness_support::normalized(&triangles[first],&triangles[second],weights,sources,
                                        size(&program["maximumExpressionDepth"])?,contact,b,c)?;
                                    exact_normalized_support=Some(result);result
                                }
                            };
                            if let Some(proof)=normalized{
                                let position=|index|path.value(index,u,false);
                                let velocity=|index|path.value(index,u,true);
                                let state=interval::State{coordinate:&position,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                let evaluate=|term:&Value,b:&mut Budget|interval::evaluate(term,&state,program,b,c);
                                if let Some((direction,strict))=thickness_support::normalized_support(proof,world_a,world_z,evaluate,b,c)?{
                                    admitted_thick=!strict&&proof.relation==Ordering::Equal&&exact_sum(radii[0],radii[1]).is_some();
                                    normalized_envelope=Some((proof,direction,strict));
                                }
                            }
                        }
                    }
                    if anchor_envelope.is_none()&&harmonic_envelope.is_none()&&normalized_envelope.is_none(){
                        attempted_feature_support=true;
                        moving_feature_envelope=thickness_support::moving_features(a,z,radii,contact,b,c)?;
                    }
                    // One actual pair of valid material points suffices
                    // for strict overlap even when closest-feature order
                    // changes. The outward upper bound must be strictly
                    // below the exact combined radius throughout the cell.
                    let radius=Range::exact(radii[0]).add(Range::exact(radii[1]));
                    if anchor_envelope.is_none()&&harmonic_envelope.is_none()&&normalized_envelope.is_none()&&moving_feature_envelope.and_then(|proof|proof.thickness).is_none()&&radius.defined&&radius.low>0.{
                        let threshold=Range::exact(radius.low).square();
                        if threshold.defined{
                            if let Some(proof)=proximity(a,z,radius.low,b,c)?{
                                if proof["state"]=="within-distance"&&proof["distanceUpperSquaredSquareMetres"].as_f64().is_some_and(|v|v<threshold.low){
                                    strict_moving_overlap=Some(proof);
                                }
                            }
                        }
                    }
                }
            }
            if let Some(endpoint)=endpoint{
                if axis.is_none()&&moving.is_none()&&crossing.is_none()&&all_defined(&world_a)&&all_defined(&world_z){
                    if paired_source.is_none(){
                        paired_source=Some(correlated_narrow::Source::read([a0,a1,a2,z0,z1,z2],sources,
                            size(&program["maximumExpressionDepth"])?,b,c)?);
                    }
                    let observes=|cell:&correlated_narrow::Cell,b:&mut Budget|->Result<Option<[Range;2]>>{
                        if !cell.fixed_face_orientation_positive(endpoint.side,endpoint.chart.axis,endpoint.chart.sign,b,c)?{return Ok(None);}
                        cell.vertex_on_open_face_support(endpoint.side,endpoint.vertex,b,c)
                    };
                    let margins=if let Some(cell)=relative_cell.as_ref(){observes(cell,b)?}
                        else if let Some(Some(model))=paired_source.as_ref(){
                            b.with_live_scope(|b|{
                                let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                                let state=interval::State{coordinate:&coordinate,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                                let Some(cell)=model.enclose(&state,program,b,c)?else{return Ok(None);};
                                observes(&cell,b)
                            })?
                        }else{None};
                    if let Some(margins)=margins{seating_endpoint=Some((endpoint,margins));}
                }
            }
            if (segment.low==0.||segment.high==1.)&&axis.is_none()&&moving.is_none()&&crossing.is_none(){
                if let Some((chart,side,anchors,world,carrier,model,passive_departure))=proper_impact.as_ref(){
                    if all_defined(&world_a)&&all_defined(&world_z){
                        zero_sheet_endpoint=b.with_live_scope(|b|{
                            let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                            let state=interval::State{coordinate:&coordinate,velocity:&velocity,
                                time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                            if carrier.observe(*chart,&state,b,c,program)?.is_none(){return Ok(None);}
                            let (Some(local),Some(rates))=(model.enclose(&state,program,b,c)?,
                                model.enclose_rate(&state,&|i|path.acceleration(i,u),program,b,c)?)else{return Ok(None);};
                            if !local.fixed_face_orientation_positive(*side,chart.axis,chart.sign,b,c)?{return Ok(None);}
                            for starts in [true,false]{
                                if starts&&segment.low!=0.||!starts&&segment.high!=1.{continue;}
                                let inferred=starts&&*passive_departure;
                                if !inferred&&anchors.is_none(){continue;}
                                let phase=if starts{
                                    super::expression::State{coordinates:path.previous,velocity:path.previous_velocity,time:Some(time)}
                                }else{
                                    super::expression::State{coordinates:path.current,velocity:path.current_velocity,time:Some(time+path.dt)}
                                };
                                if let Some(pivot)=chart.impact_pivot_corner{
                                    if !inferred&&anchors.is_none_or(|(_,vertex,_)|pivot!=vertex){continue;}
                                    let Some((gap,margin))=local.signed_metric_point_endpoint(
                                        &rates,*side,pivot,chart.axis,chart.sign,starts,b,c)?else{continue;};
                                    let exact=super::rotating_face::exact_independent_pivot_contact(*world,*chart,phase,program,b,c);
                                    let (p,z)=match exact{
                                        Ok(value)=>value,
                                        Err(error) if inferred&&error.to_string().starts_with("E_UNIDENTIFIED:")=>continue,
                                        Err(error)=>return Err(error),
                                    };
                                    let actual=if inferred{
                                        let Some(row)=crate::native_geometry::exact_triangle_weights(p,z,b,c)?else{continue;};
                                        if row.iter().any(|w|w[0]<=0.||w[0]!=w[1]||w[1]>=1.){continue;}
                                        row.map(|w|w[0])
                                    }else{anchors.ok_or("E_INVARIANT: located proper-carrier endpoint anchors")?.2};
                                    if actual.iter().all(|w|*w>0.&&*w<1.)&&
                                        crate::native_geometry::exact_barycentric_point(p,z,actual,b,c)?{
                                        return Ok(Some((starts,*side,pivot,actual,gap,margin)));
                                    }
                                    continue;
                                }
                                for corner in 0..3{
                                    if !inferred&&anchors.is_none_or(|(_,vertex,_)|corner!=vertex){continue;}
                                    let Some((gap,margin))=local.finite_endpoint_gap(&rates,*side,corner,starts,b,c)?else{continue;};
                                    let pose=super::rotating_face::exact_local_impact_pose(*world,*chart,phase,program,b,c);
                                    let [a,z]=match pose{
                                        Ok(value)=>value,
                                        Err(error) if inferred&&error.to_string().starts_with("E_UNIDENTIFIED:")=>continue,
                                        Err(error)=>return Err(error),
                                    };
                                    let actual=if inferred{
                                        let Some(row)=crate::native_geometry::exact_triangle_weights(a[corner],z,b,c)?else{continue;};
                                        if row.iter().any(|w|w[0]<=0.||w[0]!=w[1]||w[1]>=1.){continue;}
                                        row.map(|w|w[0])
                                    }else{anchors.ok_or("E_INVARIANT: located proper-carrier endpoint anchors")?.2};
                                    if actual.iter().all(|v|*v>0.&&*v<1.)&&
                                        crate::native_geometry::exact_barycentric_point(a[corner],z,actual,b,c)?{
                                        // The directed cell proves the two
                                        // other original corners open, so
                                        // no other focal candidate can meet
                                        // the same finite support boundary.
                                        return Ok(Some((starts,*side,corner,actual,gap,margin)));
                                    }
                                }
                            }
                            Ok(None)
                        })?;
                    }
                }
            }
            if zero_thickness&&(segment.low==0.||segment.high==1.)&&axis.is_none()&&moving.is_none()&&crossing.is_none()&&
                program["continuous"]["automaticFiniteFaceFeatures"].is_object()&&proper_impact.is_none(){
                if let (Some(cell),Some(Some(model)),Some((point_side,vertex,weights)))=
                    (relative_cell.as_ref(),paired_source.as_ref(),law.and_then(vertex_face_anchors)){
                    if law.is_some_and(|row|row.ordered_second_face==Some(1-point_side)){
                        let coordinates=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                        let state=interval::State{coordinate:&coordinates,velocity:&velocity,
                            time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                        let rates=b.with_live_scope(|b|{
                            b.reserve(bytes(2,std::mem::size_of::<correlated_narrow::Cell>())?)?;
                            model.enclose_rate(&state,&|i|path.acceleration(i,u),program,b,c)
                        })?;
                        if let Some(rate)=rates.as_ref(){
                            for starts in [true,false]{
                                if starts&&segment.low!=0.||!starts&&segment.high!=1.{continue;}
                                if let Some((gap,margin))=cell.finite_endpoint_gap(rate,point_side,vertex,starts,b,c)?{
                                    let coincident=b.with_live_scope(|b|exact_zero_sheet_focal_endpoint(
                                        [a0,a1,a2,z0,z1,z2],sources,path,time,starts,point_side,vertex,weights,program,b,c))?;
                                    if coincident{
                                        zero_sheet_endpoint=Some((starts,point_side,vertex,weights,gap,margin));
                                        break;
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if zero_thickness&&(segment.low==0.||segment.high==1.)&&axis.is_none()&&moving.is_none()&&crossing.is_none(){
                if let (Some(cell),Some(Some(model)),Some(binding),Some(weights))=
                    (relative_cell.as_ref(),paired_source.as_ref(),law.and_then(|law|law.moving_edge_event),law.and_then(|law|law.anchor_rows)){
                    let coordinates=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
                    let state=interval::State{coordinate:&coordinates,velocity:&velocity,
                        time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
                    let rates=b.with_live_scope(|b|{
                        b.reserve(bytes(2,std::mem::size_of::<correlated_narrow::Cell>())?)?;
                        model.enclose_rate(&state,&|i|path.acceleration(i,u),program,b,c)
                    })?;
                    if let Some(rate)=rates.as_ref(){
                        for starts in [true,false]{
                            if starts&&segment.low!=0.||!starts&&segment.high!=1.{continue;}
                            if let Some((gap,margin))=cell.moving_edge_endpoint_gap(rate,binding.starts,binding.sign,starts,b,c)?{
                                let coincident=b.with_live_scope(|b|exact_zero_sheet_moving_edge_endpoint(
                                    [a0,a1,a2,z0,z1,z2],sources,path,time,starts,binding,weights,program,b,c))?;
                                if coincident{
                                    moving_edge_endpoint=Some((starts,binding,weights,gap,margin));
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            // A signed zero-sheet pair with changing normalization need
            // not be rigid. An exact common support plane plus strictly
            // directed vertex-pair rates proves isolated endpoint contact
            // without treating the touching patches as sustained load.
            let directed_envelope=!zero_thickness||bounded_zero_sheet_endpoint;
            if directed_envelope&&segment.low==0.&&axis.is_none()&&moving.is_none()&&crossing.is_none()
                &&collar_proof.is_none()&&!admitted_thick{
                if let Some(anchor)=law.and_then(|law|law.anchor_rows){
                    separating_impact_boundary=separating_initial_envelope(&triangles[first],&triangles[second],sources,path,time,u,true,anchor,program,b,c)?;
                }
            }
            if directed_envelope&&segment.high==1.&&axis.is_none()&&moving.is_none()&&crossing.is_none()
                &&collar_proof.is_none()&&!admitted_thick&&separating_impact_boundary.is_none(){
                if let Some(anchor)=law.and_then(|law|law.anchor_rows){
                    approaching_impact_boundary=separating_initial_envelope(&triangles[first],&triangles[second],sources,path,time,u,false,anchor,program,b,c)?;
                }
            }
            if let Some(gap)=contact{
                if !zero_thickness&&!attempted_feature_support&&anchor_envelope.is_none()&&harmonic_envelope.is_none()
                    &&normalized_envelope.is_none()&&exact_envelope.is_none()&&thick.as_ref().and_then(|p|p.metric_threshold).is_none(){
                    // A separation axis does not by itself prove the
                    // requested finite distance. Observe independently
                    // in world coordinates, not in an affine reference.
                    moving_feature_envelope=thickness_support::moving_features(world_a,world_z,
                        [triangles[first].radius,triangles[second].radius],Some(gap),b,c)?;
                }
                if let Some(vertex)=triangles[first].vertices.iter().find(|vertex|triangles[second].vertices.contains(*vertex)){
                    near=Some(json!({"state":"within-distance","sharedNativeVertex":vertex,"distanceUpperSquaredSquareMetres":0.}));
                }else if crossing.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"observed-transverse-intersection","distanceUpperSquaredSquareMetres":0.}));
                }else if planar_contact.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-coplanar-area-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if fixed_contact.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"exact-singleton-boundary-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if interior_contact.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-vertex-open-face-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if isolated_point.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-isolated-point-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if anchored_edge.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-unique-moving-edge-crossing-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if sliding_edge.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-moving-normal-only-slide-of-two-finite-edges","distanceUpperSquaredSquareMetres":0.}));
                }else if moving_edge.is_some(){
                    near=Some(json!({"state":"within-distance","cause":"proved-moving-collinear-boundary-contact","distanceUpperSquaredSquareMetres":0.}));
                }else if let Some(relation)=anchor_envelope.and_then(|proof|proof.metric_threshold){
                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                        "cause":"exact-moving-signed-support-plane-distance","metricThresholdMetres":gap}));
                }else if let Some(relation)=harmonic_envelope.and_then(|(proof,_)|proof.metric_threshold){
                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                        "cause":"exact-rotating-signed-material-anchor-distance","metricThresholdMetres":gap}));
                }else if let Some(relation)=normalized_envelope.and_then(|(proof,_,_)|proof.metric_threshold){
                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                        "cause":"exact-normalized-source-vector-material-anchor-distance","metricThresholdMetres":gap}));
                }else if let Some(proof)=moving_feature_envelope.filter(|proof|proof.metric_threshold.is_some()){
                    near=Some(json!({"state":if proof.metric_threshold==Some(Ordering::Greater){"far"}else{"within-distance"},
                        "cause":"directed-time-varying-finite-feature-support-distance","metricThresholdMetres":gap,
                        "distanceSquaredSquareMetresEnclosure":[proof.squared.low,proof.squared.high]}));
                }else if let Some((relation,square))=exact_envelope.as_ref().and_then(|proof|proof.observation.map(|relation|(relation,proof.square_metres))){
                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                        "cause":"exact-complete-finite-triangle-distance","metricThresholdMetres":gap,"distanceSquaredSquareMetresEnclosure":square}));
                }else if let Some(relation)=thick.as_ref().and_then(|proof|proof.metric_threshold){
                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                        "cause":"exact-parallel-centresheet-gap","metricThresholdMetres":gap}));
                }else{
                    // General invertible affine maps do not preserve a
                    // metric. Only exact zero-distance witnesses transfer.
                    near=if common_frame.is_some(){proximity(world_a,world_z,gap,b,c)?}else{proximity(a,z,gap,b,c)?};
                }
            }
            let need_relation=axis.is_none()&&moving.is_none()&&topological.is_none()
                &&crossing.is_none()&&planar_contact.is_none()&&fixed_contact.is_none()
                &&collar_proof.is_none()&&interior_contact.is_none()&&isolated_point.is_none()
                &&moving_edge.is_none()&&anchored_edge.is_none()&&sliding_edge.is_none()&&!admitted_thick
                &&separating_impact_boundary.is_none()&&approaching_impact_boundary.is_none()
                &&exact_envelope.is_none()&&!thick.as_ref().is_some_and(|proof|proof.thickness==Ordering::Greater||proof.projected_open_area)
                &&anchor_envelope.is_none()
                &&harmonic_envelope.is_none()&&normalized_envelope.is_none()&&strict_moving_overlap.is_none()
                &&moving_feature_envelope.and_then(|proof|proof.thickness).is_none();
            if need_relation||contact.is_some()&&near.is_none(){
                if let Some(frame)=&affine{
                    if let Some(gain)=common_affine_metric(&frame.matrix,path,time,u,program,b,c)?{
                        let local=if let Some(value)=affine_local_distance{value}else{
                            let value=local_affine_triangle_distance(frame,b,c)?;affine_local_distance=Some(value);value
                        };
                        let distance=gain.mul(local);
                        if distance.defined{
                            let distance=Range::interval(distance.low.max(0.),distance.high);
                            let compare=|limit:Range,allow_inside:bool|->Option<Ordering>{
                                let threshold=limit.square();
                                if !threshold.defined{return None;}
                                if distance.low>threshold.high{Some(Ordering::Greater)}
                                else if distance.high<threshold.low||allow_inside&&distance.high==threshold.low{Some(Ordering::Less)}
                                else{None}
                            };
                            let padding=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius));
                            if need_relation{swept_order=compare(padding,false);}
                            if let Some(gap)=contact.filter(|_|near.is_none()){
                                if let Some(relation)=compare(Range::exact(gap),true){
                                    near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                                        "cause":"measured-shared-affine-metric-bound","metricThresholdMetres":gap,
                                        "distanceSquaredSquareMetresEnclosure":[distance.low,distance.high]}));
                                }
                            }
                            affine_metric_envelope=Some((gain,distance));
                        }
                    }
                }
            }
            if (need_relation&&swept_order.is_none())||contact.is_some()&&near.is_none(){
                // Work in world coordinates: nonrigid common frames do
                // not preserve distance. A synthetic reference establishes
                // an enclosure only, never contact, anchors or load.
                if let Some(proof)=swept_metric(world_a,world_z,b,c)?{
                    let radii=Range::exact(triangles[first].radius).add(Range::exact(triangles[second].radius));
                    if need_relation&&swept_order.is_none(){swept_order=proof.compare(radii,false);}
                    if let Some(gap)=contact.filter(|_|near.is_none()){
                        if let Some(relation)=proof.compare(Range::exact(gap),true){
                            near=Some(json!({"state":if relation==Ordering::Greater{"far"}else{"within-distance"},
                                "cause":"independent-barycentric-displacement-envelope","metricThresholdMetres":gap,
                                "distanceMetresEnclosure":[proof.distance.low,proof.distance.high]}));
                        }
                    }
                    swept_envelope=Some(proof);
                }
            }
        }
        let thick_separated=thick.as_ref().is_some_and(|p|p.thickness==Ordering::Greater)
            ||exact_envelope.as_ref().is_some_and(|p|p.thickness==Ordering::Greater)
            ||anchor_envelope.is_some_and(|p|p.relation==Ordering::Greater)
            ||harmonic_envelope.is_some_and(|(p,_)|p.relation==Ordering::Greater)
            ||normalized_envelope.is_some_and(|(_,_,strict)|strict)
            ||moving_feature_envelope.is_some_and(|p|p.thickness==Some(Ordering::Greater))||swept_order==Some(Ordering::Greater);
        let thick_overlap=thick.as_ref().is_some_and(|p|p.thickness==Ordering::Less&&p.projected_open_area)
            ||exact_envelope.as_ref().is_some_and(|p|p.thickness==Ordering::Less)
            ||anchor_envelope.is_some_and(|p|p.relation==Ordering::Less)
            ||harmonic_envelope.is_some_and(|(p,_)|p.relation==Ordering::Less)
            ||normalized_envelope.is_some_and(|(p,_,_)|p.relation==Ordering::Less)
            ||moving_feature_envelope.is_some_and(|p|p.thickness==Some(Ordering::Less))||strict_moving_overlap.is_some()||swept_order==Some(Ordering::Less);
        let band_settled=seating_endpoint.is_some()||zero_sheet_endpoint.is_some()||moving_edge_endpoint.is_some()||thick_separated||admitted_thick||separating_impact_boundary.is_some()||approaching_impact_boundary.is_some()||thick_overlap||exact_envelope.is_some()||anchor_envelope.is_some()||harmonic_envelope.is_some()||normalized_envelope.is_some()
            ||thick.as_ref().is_some_and(|p|p.thickness==Ordering::Equal&&p.projected_open_area);
        let admitted_edge=moving_edge.is_some()&&admitted_constraint.is_some();
        let admitted_point=isolated_point.is_some_and(|(i,j,_)|
            law.and_then(|law|law.vertex_anchors)==Some((i,j)));
        if ((rotating_bearing.is_some()&&rotating_bearing_frame.is_none()&&axis.is_none()&&moving.is_none()&&topological.is_none()&&
                !thick_separated&&crossing.is_none())||(!band_settled&&collar_proof.is_none()&&interior_contact.is_none()&&isolated_point.is_none()&&moving_edge.is_none()&&anchored_edge.is_none()&&sliding_edge.is_none()&&crossing.is_none()&&((planar_contact.is_none()&&fixed_contact.is_none())||
            admitted_constraint.is_some()&&planar_contact.is_some()&&!admitted_patch)&&axis.is_none()&&moving.is_none()&&topological.is_none())
            ||(contact.is_some()&&near.is_none()))&&count<limit&&segment.depth<depth&&segment.high-segment.low>width{
            let middle=segment.low+(segment.high-segment.low)*0.5;
            if middle>segment.low&&middle<segment.high{pending.push(Segment{low:middle,high:segment.high,depth:segment.depth+1});pending.push(Segment{low:segment.low,high:middle,depth:segment.depth+1});continue;}}
        let separated=axis.is_some()||moving.is_some()||topological.is_some()||thick_separated;
        proved&=seating_endpoint.is_some()||zero_sheet_endpoint.is_some()||moving_edge_endpoint.is_some()||separated||admitted_patch||admitted_thick||separating_impact_boundary.is_some()||approaching_impact_boundary.is_some()||admitted_edge||anchored_edge.is_some()||sliding_edge.is_some()||admitted_point||interior_contact.is_some()||collar_proof.is_some();
        penetration|=crossing.is_some()||thick_overlap;
        let witness=crossing.map(|(side,edge,bounds)|json!({
            "edgeOfTriangle":if side==0{first}else{second},"faceTriangle":if side==0{second}else{first},
            "localEdge":[edge,(edge+1)%3],"edgeParameter":[bounds[0].low,bounds[0].high],
            "faceBarycentric":bounds[1..].iter().map(|value|[value.low,value.high]).collect::<Vec<_>>(),
            "barycentricCornerOrder":[1,2,0]}));
        let grazing=if let Some((proof,_,false))=normalized_envelope{
            if let Some((_,margin))=proof.margin{observed_grazing_margin(margin,path,time,segment,width,program,b,c)?}else{None}
        }else{None};
        // A geometric permission alone is not a finite load seat. Retain
        // only positive-duration exact focal or distributed finite contact,
        // never merely a proximity or endpoint event.
        let pressure_footprint=pressure_footprint.map(|bounds|json!({
            "areaSquareMetres":bounds.area,"projectionAxis":bounds.projection_axis,
            "method":bounds.method,"metricFrame":bounds.frame,
            "scope":"certified-geometric-overlap-not-identified-loaded-area"}));
        let solved_spatial=law.and_then(|law|law.moving_cartesian_face).is_some_and(|chart|chart.solved_spatial_body());
        let rotating_material=rotating_face_frame.map(|(axes,normal,rate,body,rotor)|json!({"rotationAndLocalNormalAxes":axes,
            "signedWorldUnitNormalBounds":normal.map(|v|[v.low,v.high]),"angleRateRadiansPerSecond":rate.map(|r|[r.low,r.high]),
            "originalPrescribedProperSpatialCarrier":axes[0].is_none(),
            "independentWorldBodyRotationAxis":body.and_then(|value|value.0),
            "originalIndependentPrescribedProperSpatialBody":body.is_some_and(|value|value.0.is_none())&&!solved_spatial,
            "originalIndependentSolvedProperSpatialBody":body.is_some_and(|value|value.0.is_none())&&solved_spatial,
            "independentBodyAngleRateRadiansPerSecond":body.and_then(|(_,(_,value,_))|value).map(|rate|[rate.low,rate.high]),
            "actualIndependentBodyCornerNormalGapMetres":body.map(|(_, (margins,_,_))|margins.map(|v|[v.low,v.high])),
            "actualIndependentBodyMaterialAnchorMetres":body.map(|(_,(_,_,anchor))|anchor),
            "bodyLocalRotorAxis":rotor.map(|value|value.0),
            "actualConfigurationDrivenLocalRotor":rotor.is_some()&&law.and_then(|law|law.moving_cartesian_face).is_some_and(|chart|chart.solved_rotor()),
            "actualRotorAnchorFromAxisOriginMetres":rotor.map(|(_,(_,_,anchor))|anchor),
            "actualRotorAngularRateRadiansPerSecond":rotor.map(|(_,(_,rate,_))|[rate.low,rate.high]),
            "actualRotorTangentMaterialVelocityMetresPerSecond":rotor.map(|(_,(tangent,_,_))|tangent.map(|v|[v.low,v.high])),
            "relativeGaugeRateCanceledByExactCoincidence":true}));
        let rotating_bearing_metric=rotating_bearing_frame.map(|(rotation,axis,normal,rate)|json!({
            "worldRotationAxis":rotation,"localNormalAxis":axis,
            "signedWorldNormalBounds":normal.map(|x|[x.low,x.high]),
            "prescribedRotationRateRadiansPerSecond":[rate.low,rate.high],
            "exactNormalVirtualWorkUniformAcrossBothOriginalSurfaces":true}));
        let loaded_support=if program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true
            &&!separated&&!thick_overlap&&crossing.is_none(){
            if let Some(law)=law{
                let sliding_load=sliding_edge.as_ref().map(|(_,_,_,normal,_)|*normal).filter(|normal|normal.signed_fixed_cross);
                let sliding_load_normal=sliding_load.map(|normal|normal.direction);
                let sliding_load_axis=sliding_load_normal.and_then(anchored_edge_contact::cartesian_axis);
                let proof=if rotating_bearing_frame.is_some(){FINITE_ROTATING_DEFORMING_BEARING_KIND}
                    else if law.rotating_deforming_bearing.is_some()||sliding_load.is_none()&&law.sliding_normal.is_some_and(|row|row.deforming){""}
                    else if let Some((_,_,clipped))=articulated_patch{
                    if clipped.is_some(){FINITE_CLOCK_CLIPPED_PATCH_KIND}else{FINITE_CLOCK_PATCH_KIND}
                }
                    else if cartesian_face_weights.is_some(){
                        if rotating_face_frame.is_some_and(|frame|frame.4.is_some()){FINITE_OFF_PIVOT_ROTOR_FACE_KIND}
                        else if rotating_face_frame.is_some_and(|frame|frame.3.is_some()){FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND}
                        else if rotating_face_frame.is_some(){FINITE_ROTATING_FACE_SLIDE_KIND}
                        else if law.moving_cartesian_face.is_some_and(|v|v.direction.is_some()){FINITE_OBLIQUE_FACE_SLIDE_KIND}
                        else{FINITE_CARTESIAN_FACE_SLIDE_KIND}
                    }
                    else if focal_normal_gradient.is_some(){FINITE_CLOCK_FOCAL_KIND}
                    else if interior_contact.is_some(){"exact-vertex-on-open-face"}
                    else if let Some(normal)=sliding_load{
                        if normal.coulomb&&normal.deforming{FINITE_DEFORMING_EDGE_COULOMB_KIND}
                        else if normal.coulomb{FINITE_EDGE_COULOMB_KIND}else{FINITE_EDGE_CROSS_KIND}
                    }
                    else if anchored_edge.is_some(){"exact-interior-edge-anchors"}
                    else if admitted_edge&&moving_edge.is_some_and(|(_,_,_,_,anchor)|anchor.is_some()){
                        "exact-closed-edge-anchors"
                    }else if admitted_point{"exact-isolated-material-corner"}
                    else if admitted_patch&&cell_prescribed_rotation_axis.is_some(){"exact-prescribed-rotating-open-patch-with-uniform-normal-covector"}
                    else if cell_coplanar_anchor{"exact-coincident-anchors-on-opposed-faces"}
                    else if admitted_patch&&cell_sliding_patch_axis.is_some(){"exact-moving-open-patch-with-uniform-normal-covector"}
                    else if admitted_patch&&cell_fixed_oblique_axis.is_some(){"exact-oblique-open-patch-with-uniform-normal-covector"}
                    else if admitted_thick&&(exact_envelope.as_ref().is_some_and(|p|p.author_anchors_at_minimum)
                         ||anchor_envelope.is_some()||harmonic_envelope.is_some()
                         ||normalized_envelope.is_some_and(|(p,_,_)|p.margin.is_none())){
                        "exact-finite-thickness-material-minimum"
                    }else{""};
                if proof.is_empty(){None}else{Some(json!({"constraint":law.id,"actualTriangles":[first,second],
                    "parameter":[segment.low,segment.high],"kind":proof,
                    "actualSourceClockFocalCoincidence":focal_source_margins.is_some(),
                    "focalNormalGradientBounds":focal_normal_gradient.as_ref().map(|column|
                        column.iter().map(|v|[v.low,v.high]).collect::<Vec<_>>()),
                    "actualSlidingFaceMaterialWeights":cartesian_face_weights,"actualCoRotatingMaterialFrame":rotating_material,
                    "actualFixedWorldNormalDirection":cartesian_face_weights.and_then(|_|law.moving_cartesian_face.and_then(|v|v.direction)),
                    "uniformNormalCovectorAxis":sliding_load_axis.or(cell_sliding_patch_axis),
                    "uniformNormalCovectorWorld":sliding_load_normal,
                    "uniformMaterialTranslationForTangents":sliding_load.is_some_and(|normal|normal.coulomb&&!normal.deforming),
                    "actualDeformingEdgeMaterialWeights":sliding_edge.filter(|(_,_,_,row,_)|row.deforming&&row.coulomb)
                        .map(|(_,params,_,row,_)|edge_material_order(params,row.authored_pair_reversed)),
                    "obliquePressureProjectionAxis":cell_fixed_oblique_axis,
                    "prescribedRotationReferenceProjectionAxis":cell_prescribed_rotation_axis,
                    "actualRotatingReferenceTangentialTranslationChecked":cell_prescribed_rotation_local_motion,
                    "bearingFootprint":pressure_footprint.as_ref(),"actualRotatingDeformingBearing":rotating_bearing_metric.as_ref(),
                    "pressureDistributionIdentified":false,"forceNotYetProved":true}))}
            }else{None}
        }else{None};
        let contact_patch=planar_contact.map(|(axis,kind,a,z)|json!({"planeAxis":axis,"predicate":kind,
            "localWitness":[a,z],"exactCommonAffinePlane":exact_affine_plane,
            "planeAxisFrame":if articulated_patch.is_some(){"source-basis-articulated-world-metric"}
                else if cell_prescribed_rotation_axis.is_some()||rotating_bearing_frame.is_some(){"proved-prescribed-orthogonal-reference"}
                else if common_frame.is_some(){"proved-common-affine-reference"}else{"world-aligned"},
            "authorization":if admitted_patch{"exact-authored-boundary-law"}else{"unresolved"},
            "admittedConstraint":if admitted_patch{admitted_constraint}else{None},"penetrationInferred":false,
            "bearingFootprint":pressure_footprint.as_ref(),"actualRotatingDeformingBearing":rotating_bearing_metric.as_ref(),
            "continuousLoadTransferProved":false,
            "actualMaterialNesting":articulated_patch.filter(|(_,_,clipped)|clipped.is_none()).map(|(side,rows,_)|json!({
                "nestedTriangle":if side==0{first}else{second},
                "supportTriangle":if side==0{second}else{first},"nestedCornersInSupportMaterialCoordinates":rows,
                "uniformRelativeVirtualDisplacementInEachActualBasis":true,"signedAnchorCoincidentThroughoutSourceClock":true
            })),
            "actualMaterialOverlapChart":articulated_patch.and_then(|(side,rows,clipped)|clipped.map(|fraction|json!({
                "firstTriangle":if side==0{first}else{second},
                "supportTriangle":if side==0{second}else{first},"firstCornersInSupportMaterialCoordinates":rows,
                "overlapFractionOfFullSupportFace":[fraction.low,fraction.high],
                "uniformRelativeVirtualDisplacementInEachActualBasis":true,"signedAnchorCoincidentThroughoutSourceClock":true
            })))}));
        let sliding_is_coulomb=sliding_edge.is_some_and(|(_,_,_,binding,_)|binding.coulomb);
        let sliding_witness=sliding_edge.map(|(anchors,parameters,sides,binding,closure)|json!({
            "firstEdge":anchors.first,"secondEdge":anchors.second,"materialEdgeParameterEnclosures":parameters.map(|v|[v.low,v.high]),
            "oppositeOpenFaceScalarTripleProducts":sides.map(|v|[v.low,v.high]),"exactAuthoredNormal":binding.direction,
            "finiteSupportIncludesOnlyProvedClosedEdges":true,
            "allIntersectionParametersStrictlyInterior":parameters.iter().all(|v|v.low>0.&&v.high<1.),
            "admittedConstraint":admitted_constraint,"sourceNormalProjectionIdenticalInEveryBasis":closure=="all-source-bases",
            "normalClosureProof":closure,"exactNormalProjectionThroughoutRetainedCell":true,
            "changingSourceEdgeDirectionsIndependentlyProved":binding.deforming,
            "edgeIntervalReferenceFrame":if binding.prescribed_axial{"proved-prescribed-orthogonal-rotation-axis"}else{"world"},
            "uniformMaterialTranslationForTangents":binding.coulomb&&!binding.deforming,
            "actualDeformingEdgeMaterialWeights":(binding.coulomb&&binding.deforming)
                .then(||edge_material_order(parameters,binding.authored_pair_reversed)),
            "tangentialImpulseAuthorized":false,"continuousLoadTransferProved":false}));
        records.push(json!({"parameter":[segment.low,segment.high],"depth":segment.depth,
            "classification":if separated{"proved-separated"}else if witness.is_some(){"proved-transverse-intersection"}
                else if collar_proof.is_some(){"proved-only-authorized-joined-thickness-collar"}
                else if moving_edge_endpoint.is_some_and(|v|v.0){"proved-admitted-exact-separating-moving-edge-impact"}
                else if moving_edge_endpoint.is_some(){"proved-admitted-exact-approaching-moving-edge-impact"}
                else if seating_endpoint.is_some_and(|(v,_)|v.starts){"proved-separation-after-signed-finite-face-release"}
                else if seating_endpoint.is_some(){"proved-clear-approach-to-signed-finite-face-seat"}
                else if zero_sheet_endpoint.is_some_and(|v|v.0){"proved-admitted-exact-separating-material-vertex-face"}
                else if zero_sheet_endpoint.is_some(){"proved-admitted-exact-approaching-material-vertex-face"}
                else if separating_impact_boundary.is_some(){"proved-admitted-exact-separating-initial-contact"}
                else if approaching_impact_boundary.is_some(){"proved-admitted-exact-approaching-terminal-contact"}
                else if admitted_patch{"proved-admitted-opposed-zero-thickness-contact"}
                else if admitted_thick&&normalized_envelope.is_some_and(|(p,_,_)|p.margin.is_some()){
                    "proved-admitted-source-gap-nonpenetration-contact-possible"
                }else if admitted_thick{"proved-admitted-thickness-boundary-contact"}
                else if anchored_edge.is_some(){"proved-admitted-unique-moving-edge-crossing-contact"}
                else if sliding_is_coulomb{"proved-admitted-coulomb-finite-sliding-edge-contact"}
                else if sliding_witness.is_some(){"proved-admitted-normal-only-finite-sliding-edge-contact"}
                else if admitted_edge{"proved-admitted-moving-edge-contact"}
                else if moving_edge.is_some(){"proved-unadmitted-moving-edge-contact"}
                else if interior_contact.is_some(){"proved-admitted-moving-vertex-open-face-contact"}
                else if admitted_point{"proved-admitted-isolated-point-contact"}
                else if isolated_point.is_some(){"proved-unadmitted-isolated-point-contact"}
                else if thick_overlap{"proved-thickness-envelope-overlap"}
                else if thick.as_ref().is_some_and(|p|p.thickness==Ordering::Equal&&p.projected_open_area)
                    ||exact_envelope.as_ref().is_some_and(|p|p.thickness==Ordering::Equal)
                    ||anchor_envelope.is_some_and(|p|p.relation==Ordering::Equal)
                    ||harmonic_envelope.is_some_and(|(p,_)|p.relation==Ordering::Equal)
                    ||normalized_envelope.is_some_and(|(p,_,_)|p.relation==Ordering::Equal){"proved-unadmitted-thickness-boundary-contact"}
                else if contact_patch.is_some(){"proved-coplanar-area-contact"}else if fixed_contact.is_some(){
                    if common_frame.is_some(){"proved-common-affine-boundary-contact"}
                    else if common_translation{"proved-co-translated-contact"}else{"proved-fixed-pose-contact"}
                }else{"unresolved-overlap"},
            "exactFiniteLoadSupport":loaded_support,
            "exactSignedFixedNormalSeatingEndpoint":seating_endpoint.filter(|(w,_)|
                if w.starts{segment.low==0.}else{segment.high==1.}).map(|(w,margins)|json!({
                "atInitialBoundary":w.starts,"constraint":w.id,"vertexTriangle":if w.side==0{first}else{second},
                "faceTriangle":if w.side==0{second}else{first},"vertexCorner":w.vertex,
                "actualEndpointMaterialWeights":w.weights,"originalNormalGapBernsteinBounds":w.normal_gap_controls,
                "signedWorldNormalDirection":w.chart.direction(),"opposingCornerPositivePlaneMargins":margins.map(|v|[v.low,v.high]),
                "scope":"independently reopened finite focal boundary; strict clearance elsewhere without an active load row",
                "continuousLoadTransferProved":false})),
            "exactZeroSheetEndpoint":zero_sheet_endpoint.map(|(starts,side,vertex,weights,gap,margin)|json!({
                "atInitialBoundary":starts,"vertexTriangle":if side==0{first}else{second},
                "faceTriangle":if side==0{second}else{first},"vertexCorner":vertex,
                "exactFaceBarycentric":weights,"admittedConstraint":admitted_constraint,
                "orientedNormalGapMetres":gap,
                "minimumDirectedOrientedVolumeRate":(!proper_impact.as_ref().is_some_and(|(chart,..)|chart.impact_pivot_corner.is_some())).then_some(margin),
                "minimumDirectedMetricNormalRateMetresPerSecond":proper_impact.as_ref().is_some_and(|(chart,..)|chart.impact_pivot_corner.is_some()).then_some(margin),
                "scope":if proper_impact.as_ref().is_some_and(|(chart,..)|chart.impact_pivot_corner.is_some()){
                    "analytic-independent-oblique-pivot-with-world-nonfocal-clearance"
                }else if proper_impact.as_ref().is_some_and(|(chart,..)|chart.independent_axial_impact()){
                    "analytic-independent-axial-world-metric-and-directed-original-finite-endpoint"
                }else if proper_impact.is_some(){"analytic-original-proper-carrier-metric-and-local-directed-finite-source-endpoint"}
                    else{"original-directed-deforming-support-witness-only-at-endpoint"},
                "continuousLoadTransferProved":false})),
            "exactZeroSheetEdgeEndpoint":moving_edge_endpoint.map(|(starts,binding,weights,gap,margin)|json!({
                "atInitialBoundary":starts,"actualTriangles":[first,second],"cyclicActualEdgeStarts":binding.starts,
                "physicalOrientationInPairOrder":binding.sign,"exactMaterialWeights":weights,"admittedConstraint":admitted_constraint,
                "orientedNormalGapMetres":gap,"minimumDirectedOrientedVolumeRate":margin,
                "scope":"original-directed-transverse-edge-approach-or-departure-only-at-endpoint",
                "continuousLoadTransferProved":false})),
            "exactInitialContactThenSeparating":separating_impact_boundary.map(|(axis,sign,lower)|json!({
                "worldAxis":axis,"positiveDirection":sign,"minimumSeparationRateMetresPerSecond":lower,
                "admittedConstraint":admitted_constraint,"actualInitialMaterialAnchorsAtMinimum":true,
                "sourceContinuousLoadProofSeparate":true})),
            "exactTerminalContactAfterApproaching":approaching_impact_boundary.map(|(axis,sign,lower)|json!({
                "worldAxis":axis,"positiveDirection":sign,"minimumApproachRateMetresPerSecond":lower,
                "admittedConstraint":admitted_constraint,"actualTerminalMaterialAnchorsAtMinimum":true,
                "sourceContinuousLoadProofSeparate":true})),
            "commonTranslationCancelled":common_translation,
            "commonAffineDeterminantBound":common_frame.map(|v|[v.low,v.high]),
            "commonExactMetricReference":common_metric_frame,
            "axisFrame":if common_frame.is_some(){"proved-common-affine-reference"}
                else if common_metric_frame{"proved-common-isometric-reference"}else{"world-aligned"},"axis":axis,
            "movingAxis":moving.map(|proof|json!({"actualAxisIndex":proof.index,
                "worldDirectionEnclosure":proof.direction.map(|v|[v.low,v.high]),"signedGapLower":proof.signed_lower,
                "physicalThicknessProjectionUpper":proof.thickness_upper,
                "predicate":if independent_pivot_clearance{"strict original proper support metric and positive independently rotated nonfocal half-spaces"}
                    else if direct_relative_clearance{"strict actual moving axis using exact shared retained coordinate basis and Euclidean thickness"}
                    else if correlated_clearance{"strict actual moving axis using source-correlated corner differences and Euclidean thickness"}
                    else{"strict actual time-varying face or edge axis in directed world bounds"}})),
            "directRetainedCoordinatePathCorrelation":direct_relative_clearance,
            "sourceCorrelatedMovingNarrowPhase":if direct_relative_clearance{Some("direct-original-coordinate-differences-in-common-retained-trajectory-basis")}
                else if correlated_clearance{Some("nine-relative-corner-pair-support-bounds")}
                else if correlated_crossing{Some("strict-oriented-edge-face-incidence-from-original-relative-corners")}
                else if focal_source_margins.is_some(){Some("signed-focal-seat-on-actual-source-clock")}else{None},
            "topologyPredicate":topological,"transverseWitness":witness,"coplanarContactWitness":contact_patch,
            "exactFixedContact":fixed_contact.map(|predicate|json!({"predicate":predicate,
                "scope":if common_frame.is_some(){"exact-reference-incidence-throughout-common-invertible-affine-motion"}
                    else if common_translation{"exact-relative-coordinates-throughout-common-translation"}else{"exact-coordinates-throughout-cell"},
                "authorization":"unresolved","penetrationInferred":false})),
            "movingAnchoredEdgeContact":anchored_edge.map(|(anchors,sides)|json!({
                "firstEdge":anchors.first,"secondEdge":anchors.second,"actualMaterialBarycentric":anchors.weights,
                "oppositeOpenFaceScalarTripleProducts":sides.map(|v|[v.low,v.high]),"admittedConstraint":admitted_constraint,
                "scope":"unique exact zero-thickness contact of finite edges; no physical load proof or envelope exemption"})),
            "normalOnlySlidingEdgeContact":sliding_witness.as_ref().filter(|_|!sliding_is_coulomb),
            "coulombSlidingEdgeContact":sliding_witness.as_ref().filter(|_|sliding_is_coulomb),
            "joinedThicknessCollar":collar_proof.map(|(edge,gap,padding)|json!({
                "sharedNativeEdge":edge,"maximumAuthorizedCrossEdgeFraction":collar_fraction,
                "outsideCollarSignedGapLower":gap,"thicknessProjectionUpper":padding,
                "scope":"authorized bounded local material join; neither whole-face exemption nor continuous load transfer"})),
            "movingVertexFaceContact":interior_contact.map(|(side,vertex,weights)|json!({
                "vertexTriangle":if side==0{first}else{second},"faceTriangle":if side==0{second}else{first},
                "vertexCorner":vertex,
                "exactFaceBarycentric":cartesian_face_weights.is_none().then_some(weights),
                "actualSlidingFaceMaterialWeights":cartesian_face_weights,"actualCoRotatingMaterialFrame":rotating_material,"admittedConstraint":admitted_constraint,
                "actualFixedWorldNormalDirection":cartesian_face_weights.and_then(|_|law.and_then(|p|p.moving_cartesian_face).and_then(|v|v.direction)),
                "actualSourceClockFocalCoincidence":focal_source_margins.is_some(),
                "opposingCornerPositivePlaneMargins":focal_source_margins.map(|margins|margins.map(|v|[v.low,v.high])),
                "scope":"zero-thickness directed open-surface clearance and exact signed focal incidence",
                "continuousLoadTransferProved":false})),
            "isolatedPointContact":isolated_point.map(|(i,j,axis)|json!({
                "firstVertex":triangles[first].vertices[i],"secondVertex":triangles[second].vertices[j],
                "direction":axis,"directionFrame":if common_frame.is_some(){"proved-common-affine-reference"}else{"world-aligned"},
                "admittedConstraint":if admitted_point{admitted_constraint}else{None},
                "scope":"zero-thickness exact persistent vertex coincidence and directed open-surface halfspaces",
                "continuousLoadTransferProved":false})),
            "movingBoundaryContact":moving_edge.map(|(i,j,axis,overlap,anchor)|json!({
                "firstEdge":[i,(i+1)%3],"secondEdge":[j,(j+1)%3],"lineProjectionAxis":axis,
                "projectionFrame":if common_frame.is_some(){"proved-common-affine-reference"}else{"world-aligned"},
                "positiveProjectedOverlapLower":overlap,"strictlyPositiveOverlapProved":overlap>0.,
                "exactCoincidentClosedMaterialAnchor":anchor,
                "admittedConstraint":if admitted_edge{admitted_constraint}else{None},
                "scope":"zero-thickness closed finite edge contact with opposing open surface domains","continuousLoadTransferProved":false})),
            "exactFiniteEnvelope":exact_envelope.map(|p|json!({
                "gapVersusExactThicknessSum":match p.thickness{Ordering::Less=>"less",Ordering::Equal=>"equal",Ordering::Greater=>"greater"},
                "minimumSquaredSquareMetresEnclosure":p.square_metres,"nearestFeature":p.feature,"featureIndices":p.indices,
                "admittedConstraint":if admitted_thick{admitted_constraint}else{None},"authorAnchorsAtMinimum":p.author_anchors_at_minimum,
                "frame":if common_metric_frame{"exact-source-common-orthogonal-transform"}else{"fixed-relative-world-metric"},
                "scope":"complete fixed-relative finite triangle distance; isotropic thickness; no continuous load transfer"})),
            "exactMovingAnchorEnvelope":anchor_envelope.map(|p|json!({
                "gapVersusExactThicknessSum":match p.relation{Ordering::Less=>"less",Ordering::Equal=>"equal",Ordering::Greater=>"greater"},
                "exactMaterialAnchorOffsetMetres":p.direction,"exactCoplanarVertices":p.exact_outward_plane_vertices,
                "admittedConstraint":if admitted_thick{admitted_constraint}else{None},
                "scope":"exact constant offset; independently directed outward support despite relative tangential deformation; no load claim"})),
            "independentSignedGapGrazingOccurrence":grazing,
            "exactNormalizedAnchorEnvelope":normalized_envelope.map(|(p,v,strict)|json!({
                "signedCornerIncidence":if p.weights.iter().all(|r|r.contains(&1.)){Some(p.anchors)}else{None},
                "signedMaterialBarycentric":p.weights,"exactOutwardPlaneVertices":p.exact_outward_plane_vertices,
                "absoluteSourceGapMetres":if p.margin.is_none(){Some(p.gain.abs())}else{None},
                "nonnegativeSquaredMarginLaw":p.margin.is_some(),
                "actualDirectionEnclosure":v.map(|d|[d.low,d.high]),
                "gapVersusExactThicknessSum":if strict{"greater"}else if p.margin.is_some(){"at-least"}
                    else{match p.relation{Ordering::Less=>"less",Ordering::Equal=>"equal",Ordering::Greater=>"greater"}},
                "admittedConstraint":if admitted_thick{admitted_constraint}else{None},
                "scope":"original nonlinear direction with exact self-normalizing length and independent finite outward support"
            })),
            "exactRotatingAnchorEnvelope":harmonic_envelope.map(|(p,v)|json!({
                "signedCornerIncidence":if p.weights.iter().all(|r|r.contains(&1.)){Some(p.anchors)}else{None},
                "signedMaterialBarycentric":p.weights,"exactOutwardPlaneVertices":p.exact_outward_plane_vertices,
                "zeroPhaseReferenceOffsetMetres":p.reference,
                "actualDirectionEnclosure":v.map(|d|[d.low,d.high]),
                "gapVersusExactThicknessSum":match p.relation{Ordering::Less=>"less",Ordering::Equal=>"equal",Ordering::Greater=>"greater"},
                "admittedConstraint":if admitted_thick{admitted_constraint}else{None},
                "scope":"exact common-phase orthogonal harmonic gap magnitude and independent finite opposing support; no load claim"
            })),
            "movingCornerEnvelope":moving_feature_envelope.filter(|p|p.kind=="vertex-vertex").map(|p|json!({
                "finiteCentreSheetMinimizers":[p.first,p.second],
                "worldDirectionEnclosure":p.direction.map(|range|[range.low,range.high]),
                "minimumSquaredSquareMetresEnclosure":[p.squared.low,p.squared.high],
                "gapVersusExactThicknessSum":p.thickness.map(|order|if order==Ordering::Less{"less"}else{"greater"}),
                "scope":"independently discovered finite vertices and directed opposing support cones; never authorizes boundary contact or load"
            })),
            "movingFeatureEnvelope":moving_feature_envelope.filter(|p|p.kind!="vertex-vertex").map(|p|json!({
                "finiteCentreSheetFeaturePair":p.kind,"actualLocalFeatures":[p.first,p.second],
                "featureParameters":[[p.parameters[0],p.parameters[1]],[p.parameters[2],p.parameters[3]]],
                "worldDirectionEnclosure":p.direction.map(|range|[range.low,range.high]),
                "minimumSquaredSquareMetresEnclosure":[p.squared.low,p.squared.high],
                "gapVersusExactThicknessSum":p.thickness.map(|order|if order==Ordering::Less{"less"}else{"greater"}),
                "scope":"independently solved finite projection or line-pair minima; no boundary or load authority"
            })),
            "commonAffineSweptMetric":affine_metric_envelope.map(|(gain,distance)|json!({
                "gramSpectrumBounds":[gain.low,gain.high],
                "worldMinimumDistanceSquaredEnclosure":[distance.low,distance.high],
                "strictRelationOnly":true,"contactForceOrEqualityProved":false})),
            "featureIndependentSweptMetric":swept_envelope.map(|p|json!({
                "distanceMetresEnclosure":[p.distance.low,p.distance.high],
                "referenceMinimumSquaredSquareMetresEnclosure":p.reference_squared,
                "maximumCornerDisplacementsMetres":p.travel,
                "gapVersusExactThicknessSum":swept_order.map(|order|if order==Ordering::Less{"less"}else{"greater"}),
                "referenceKind":"synthetic-corner-box-midpoints-not-a-pose-or-contact-witness"
            })),
            "strictMovingEnvelopeOverlap":strict_moving_overlap,
            "parallelThicknessEnvelope":thick.map(|p|json!({
                "gapVersusExactThicknessSum":match p.thickness{Ordering::Less=>"less",Ordering::Equal=>"equal",Ordering::Greater=>"greater"},
                "positiveProjectedOverlap":p.projected_open_area,"admittedConstraint":if admitted_thick{admitted_constraint}else{None},
                "scope":if moving_thick{"invariant normal gap plus directed finite overlap for moving tangential parallel centre sheets"}
                    else{"exact posed or co-translated outward-facing parallel centre sheets with isotropic thickness; not a volume solid"},
                "continuousLoadTransferProved":false})),
            "surfaceProximity":near.or_else(||contact.map(|_|json!({"state":"unresolved"}))),"paddingRule":"sum-of-actual-triangle-thicknesses-times-axis-L1-upper-bound-or-exact-parallel-gap"}));
    }
    b.reserve(4096)?;Ok(json!({"triangles":[first,second],"intervals":records,"coverageComplete":true,
        "parameter":window,"testedTemporalCells":count,"state":if proved{"proved"}else if penetration{"violating"}else{"unresolved"}}))
}

#[derive(Clone,Copy)]
struct TimedLaw<'a>{law:BoundaryLaw<'a>,range:[f64;2]}
fn automatic_focal_gap_authorized(program:&Value,lanes:&[TimedLaw<'_>])->bool{
    let Some(ids)=program["continuous"]["forceBalance"]["automaticFiniteFocalSelection"]["constraints"].as_array()else{return false;};
    !lanes.is_empty()&&lanes.len()<=2&&lanes.iter().all(|entry|entry.range==[0.,1.]&&
        entry.law.transition_endpoint.is_some()&&entry.law.moving_cartesian_face.is_some_and(|chart|
            !chart.material_carrier()&&!chart.independent_body()&&chart.body_local_rotor_axis.is_none())&&
        ids.iter().any(|id|id.as_str()==Some(entry.law.id)))&&
        (lanes.len()==1||lanes[0].law.transition_endpoint!=lanes[1].law.transition_endpoint)
}

// Every original body corner's normal gap is a cubic on the retained
// Hermite phase when its actual source-normal projection is affine in
// native coordinates and time. Nonnegative directed Bernstein controls
// and at least one positive control prove strictly open positive clearance
// for *all* body vertices, hence the entire body triangle. Each physically
// different endpoint may independently reopen a different finite vertex.
fn automatic_focal_flight(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,
    program:&Value,policy:&Value,lanes:&[TimedLaw<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if !path.cubic||triangles[first].radius!=0.||triangles[second].radius!=0.||contact_gap(policy)?.is_some(){return Ok(None);}
    let first_law=lanes[0].law;
    let Some(support)=first_law.ordered_second_face else{return Ok(None);};
    let Some(chart)=first_law.moving_cartesian_face else{return Ok(None);};
    if support>=2||lanes.iter().any(|entry|entry.law.ordered_second_face!=Some(support)||
        !entry.law.moving_cartesian_face.is_some_and(|other|other.axis==chart.axis&&
            other.sign==chart.sign&&other.direction==chart.direction)){
        return Ok(None);
    }
    let body=1-support;
    let faces=[triangles[first].vertices,triangles[second].vertices];
    let point=|id:usize|->Result<[&Value;3]>{
        let original=sources.get(id).and_then(|row|row["position"].as_array()).filter(|v|v.len()==3)
            .ok_or("E_BINDING: actual sequential flight original source corner")?;
        Ok([&original[0],&original[1],&original[2]])
    };
    let support_terms=[point(faces[support][0])?,point(faces[support][1])?,point(faces[support][2])?];
    let body_terms=[point(faces[body][0])?,point(faces[body][1])?,point(faces[body][2])?];
    let controls=b.with_live_scope(|b|{
        let mut controls=[[Range::exact(0.);4];3];
        let dt_over_three=Range::exact(path.dt).div(Range::exact(3.));
        let direction=chart.direction();
        let norm=interval::sqrt_range(direction.into_iter().fold(Range::exact(0.),|a,x|a.add(Range::exact(x).square())),b,c)?;
        if !norm.defined||norm.low<=0.{return Ok(None);}
        for (row,vertex) in controls.iter_mut().zip(body_terms){
            let Some(model)=prepare_fixed_normal_gap(vertex,support_terms,direction,program,b,c)?else{return Ok(None);};
            let Some([left,v_left])=model.affine_endpoint(path.previous,path.previous_velocity,time,b,c)?else{return Ok(None);};
            let Some([right,v_right])=model.affine_endpoint(path.current,path.current_velocity,time+path.dt,b,c)?else{return Ok(None);};
            *row=[left,left.add(dt_over_three.mul(v_left)),right.sub(dt_over_three.mul(v_right)),right].map(|v|v.div(norm));
            if row.iter().any(|v|!v.defined||v.low<0.)||!row.iter().any(|v|v.low>0.){return Ok(None);}
        }
        Ok(Some(controls))
    })?;
    let Some(controls)=controls else{return Ok(None);};
    let positions=if body==0{
        [body_terms[0],body_terms[1],body_terms[2],support_terms[0],support_terms[1],support_terms[2]]
    }else{[support_terms[0],support_terms[1],support_terms[2],body_terms[0],body_terms[1],body_terms[2]]};
    let Some(model)=correlated_narrow::Source::read_bound_positions(positions,size(&program["maximumExpressionDepth"])?,b,c)?
        else{return Ok(None);};
    let cell=|u:Range,b:&mut Budget|->Result<Option<correlated_narrow::Cell>>{
        let coordinate=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
        let state=interval::State{coordinate:&coordinate,velocity:&velocity,
            time:Some(if u.low==u.high&&u.low==1.{Range::exact(time+path.dt)}else{Range::exact(time).add(u.mul(Range::exact(path.dt)))})};
        for position in positions{
            for expr in position{if !interval::evaluate(expr,&state,program,b,c)?.defined{return Ok(None);}}
        }
        model.enclose(&state,program,b,c)
    };
    let Some(whole)=cell(Range::interval(0.,1.),b)?else{return Ok(None);};
    if !whole.fixed_face_orientation_positive(body,chart.axis,chart.sign,b,c)?{return Ok(None);}
    let mut endpoints=Vec::new();
    b.reserve(32768)?;endpoints.try_reserve_exact(2)?;
    for (starts,column) in [(true,0),(false,3)]{
        let signed=lanes.iter().find(|entry|entry.law.transition_endpoint==Some(starts));
        let mut actual=None;
        for (corner,range) in controls.iter().map(|row|row[column]).enumerate(){
            if range.low==0.&&range.high==0.{
                if actual.replace(corner).is_some(){return Ok(None);}
            }else if range.low<=0.{return Ok(None);}
        }
        let (Some(signed),Some(corner))=(signed,actual)else{
            if signed.is_some()||actual.is_some(){return Ok(None);}
            continue;
        };
        let Some(geometry)=cell(Range::exact(if starts{0.}else{1.}),b)?else{return Ok(None);};
        let Some(weights)=geometry.sliding_fixed_normal_barycentric(body,corner,chart.axis,chart.sign,b,c)?else{return Ok(None);};
        let gaps=Vec::from([controls[(corner+1)%3][column].low,controls[(corner+2)%3][column].low]);
        endpoints.push(json!({"atInitialBoundary":starts,"constraint":signed.law.id,"vertexTriangle":if body==0{first}else{second},
            "faceTriangle":if support==0{first}else{second},"vertexCorner":corner,
            "actualEndpointMaterialWeights":weights.map(|v|[v.low,v.high]),"originalNormalGapBernsteinBounds":controls[corner].map(|v|[v.low,v.high]),
            "signedWorldNormalDirection":chart.direction(),"otherCornerNormalClearanceLowerMetres":gaps,
            "independentlyAcquiredOriginalFocal":true,"continuousLoadTransferProved":false}));
    }
    let rows=controls.map(|row|row.map(|v|[v.low,v.high]));
    Ok(Some(json!({"triangles":[first,second],"intervals":[{
        "parameter":[0.,1.],"depth":0,"classification":"proved-open-flight-between-original-finite-contact-seats",
        "exactSignedFiniteFlightEndpoints":endpoints,
        "exactSignedFiniteFlight":{"strictlySeparatedAtEveryOpenPhaseTime":true,
            "originalCornerNormalGapBernsteinBoundsMetres":rows,"supportMetricAndOriginalOrientationProvedThroughout":true,
            "source":"all three original body corners, actual directed support plane and complete Hermite path",
            "certifiedNoContinuousContactLoad":true}}],
        "coverageComplete":true,"parameter":[0.,1.],"testedTemporalCells":1,"state":"proved"})))
}

#[path="owned_mechanics_edge_bearing.rs"]mod coupled_edge_bearing;
pub(super) use coupled_edge_bearing::{coupled_kind,coupled_lanes,coupled_seat_matches_cell};
#[cfg(test)]
pub(super) use coupled_edge_bearing::{FINITE_COUPLED_EDGE_NORMAL_KIND,FINITE_COUPLED_EDGE_COULOMB_KIND,FINITE_COUPLED_FACE_NORMAL_KIND,FINITE_COUPLED_FACE_COULOMB_KIND};
fn pair_with_laws(first:usize,second:usize,triangles:&[Triangle],sources:&[Value],path:&Path<'_>,time:f64,program:&Value,policy:&Value,
    laws:&[TimedLaw<'_>],joined:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if automatic_focal_gap_authorized(program,laws){
        if size(&policy["maximumIntervals"])?==0{return Err("E_LIMIT: an actual finite flight cannot bypass its signed collision interval grant".into());}
        return match automatic_focal_flight(first,second,triangles,sources,path,time,program,policy,laws,b,c)?{
            Some(proof)=>Ok(proof),
            None=>{
                b.reserve(2048)?;
                Ok(json!({"triangles":[first,second],"intervals":[{"parameter":[0.,1.],
                    "classification":"unresolved-automatic-finite-flight-or-transition"}],"coverageComplete":true,
                    "parameter":[0.,1.],"testedTemporalCells":1,"state":"unresolved"}))
            }
        };
    }
    if let Some(bearing)=coupled_edge_bearing::admitted_terminal(program,laws)?{
        return coupled_edge_bearing::observe_terminal(first,second,triangles,sources,path,time,program,policy,bearing,b,c);
    }
    if let Some(bearing)=coupled_edge_bearing::admitted(program,laws){
        return coupled_edge_bearing::observe(first,second,triangles,sources,path,time,program,policy,bearing,b,c);
    }
    if laws.is_empty(){return pair_with_join(first,second,triangles,sources,path,time,program,policy,None,joined,b,c);}
    if laws.len()==1&&laws[0].range==[0.,1.]{
        return pair_with_join(first,second,triangles,sources,path,time,program,policy,Some(laws[0].law),joined,b,c);
    }
    let extent=laws.len().checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: admitted finite contact handoff windows")?;
    let limit=size(&policy["maximumIntervals"])?;
    if limit==0{return Err("E_TYPE: actual continuous collision partition policy".into());}
    b.reserve(bytes(extent,192)?)?;
    let mut windows=Vec::new();windows.try_reserve_exact(extent)?;
    let mut cursor=0.;
    for &entry in laws{
        b.charge(12,c)?;
        let [a,z]=entry.range;
        if !(cursor<=a&&a<z&&z<=1.){return Err("E_SCOPE: contact laws overlap or leave the actual retained source clock".into());}
        if cursor<a{windows.push(([cursor,a],None));}
        windows.push(([a,z],Some(entry.law)));cursor=z;
    }
    if cursor<1.{windows.push(([cursor,1.],None));}
    let mut tested=0usize;let mut intervals=Vec::new();let mut handoff=Vec::new();let mut proved=true;let mut violating=false;
    for (window,law) in windows{
        b.charge(32,c)?;
        let remainder=limit.checked_sub(tested).ok_or("E_INVARIANT: aggregate actual collision window work")?;
        let saved=b.live_bytes;
        let mut result=pair_window(first,second,triangles,sources,path,time,program,policy,law,joined,window,remainder,b,c)?;
        tested=tested.checked_add(size(&result["testedTemporalCells"])?).ok_or("E_LIMIT: actual collision handoff proof work")?;
        proved&=result["state"]=="proved";violating|=result["state"]=="violating";
        b.reserve(1024)?;
        let identity=json!({"parameter":window,"admittedConstraint":law.map(|one|one.id),"state":result["state"]});
        let retained=result["intervals"].take();
        let wanted=super::held(&retained,b,c)?.checked_add(super::held(&identity,b,c)?).ok_or("E_LIMIT: retained actual contact handoff receipt")?;
        drop(result);b.live_bytes=saved;
        b.reserve(wanted.checked_add(256).ok_or("E_LIMIT: remaining contact handoff certificate")?)?;
        let Value::Array(values)=retained else{return Err("E_INVARIANT: collision handoff produced no actual directed intervals".into());};
        intervals.extend(values);handoff.push(identity);
    }
    b.reserve(4096)?;
    Ok(json!({"triangles":[first,second],"intervals":intervals,"coverageComplete":true,"parameter":[0.,1.],
        "testedTemporalCells":tested,"authorizedBoundaryLawWindows":handoff,
        "state":if proved{"proved"}else if violating{"violating"}else{"unresolved"}}))
}
fn exact_contact_window(start:&Value,end:&Value,step:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;2]>>{
    use crate::operative::contracts::Rational;
    use num_bigint::BigUint;
    if step["units"]!="s"{return Err("E_CLOCK: absolute contact windows need the actual retained rational step clock".into());}
    let rational=super::cycle::rational;
    let (a,z,l,r)=(rational(start)?,rational(end)?,rational(&step["start"])?,rational(&step["end"])?);
    let order=|x:&Rational,y:&Rational|(i128::from(x.numerator)*i128::from(y.denominator))
        .cmp(&(i128::from(y.numerator)*i128::from(x.denominator)));
    if order(&a,&z)!=Ordering::Less||order(&l,&r)!=Ordering::Less{
        return Err("E_CLOCK: advancing absolute contact window and actual step clock".into());
    }
    let left=if order(&a,&l)==Ordering::Greater{a}else{l};
    let right=if order(&z,&r)==Ordering::Less{z}else{r};
    if order(&left,&right)!=Ordering::Less{return Ok(None);}
    let difference=|x:&Rational,y:&Rational|->Result<u128>{
        let value=(i128::from(x.numerator)*i128::from(y.denominator))
            .checked_sub(i128::from(y.numerator)*i128::from(x.denominator)).ok_or("E_CLOCK: exact contact rational difference")?;
        Ok(u128::try_from(value)?)
    };
    let saved=b.live_bytes;
    let result=(||->Result<_>{
        b.reserve(8192)?;
        let project=|x:&Rational,b:&mut Budget|->Result<f64>{
            b.charge(96,c)?;
            if order(x,&l)==Ordering::Equal{return Ok(0.);}if order(x,&r)==Ordering::Equal{return Ok(1.);}
            let numerator=BigUint::from(difference(x,&l)?)*BigUint::from(r.denominator);
            let denominator=BigUint::from(difference(&r,&l)?)*BigUint::from(x.denominator);
            let (mut a,mut z)=(numerator.clone(),denominator.clone());
            while z!=BigUint::default(){
                b.charge(32,c)?;
                let rest=&a%&z;a=z;z=rest;
            }
            let top=numerator/&a;let bottom=denominator/&a;
            let places=usize::try_from(bottom.bits().checked_sub(1).ok_or("E_CLOCK: empty contact window phase denominator")?)?;
            let digits=top.to_u64_digits();
            if bottom!=(BigUint::from(1u8)<<places)||digits.len()!=1||top.bits()>53{
                return Err("E_CLOCK: absolute law boundary cannot be projected exactly into this native interval".into());
            }
            let result=(digits[0]as f64)*2f64.powi(-i32::try_from(places)?);
            if !(0.<result&&result<1.){return Err("E_CLOCK: invalid exact absolute contact phase projection".into());}
            Ok(result)
        };
        let a=project(&left,b)?;let z=project(&right,b)?;
        if a>=z{return Err("E_CLOCK: absolute contact window collapsed in the actual coordinate path".into());}
        Ok(Some([a,z]))
    })();
    b.live_bytes=saved;result
}
pub(super) fn contact_windows<'a>(policy:&'a Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<BTreeMap<&'a str,Option<[f64;2]>>>{
    if policy["allowBoundSurfaceContact"]!=true&&!policy["contactLawWindows"].is_null(){
        return Err("E_SCOPE: timed boundary contact windows need signed bound-contact admission".into());
    }
    let mut windows=BTreeMap::new();
    if let Some(raw)=super::optional(policy,"contactLawWindows"){
        let rows=raw.as_array().filter(|v|!v.is_empty()&&v.len()<=4096).ok_or("E_SCOPE: bounded exact contact law windows")?;
        for row in rows{
            b.charge(24,c)?;b.reserve(128)?;
            if row.as_object().is_none_or(|v|v.len()!=3){return Err("E_TYPE: exact signed contact law window fields".into());}
            let name=row["constraint"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual timed contact law identity")?;
            let range=if row.get("startClock").is_some()||row.get("endClock").is_some(){
                super::cycle::validate_step_clock(inputs)?;
                exact_contact_window(&row["startClock"],&row["endClock"],&inputs["clock"],b,c)?
            }else{
                let a=real(&row["startParameter"])?;let z=real(&row["endParameter"])?;
                if !(0.<=a&&a<z&&z<=1.){return Err("E_SCOPE: exact advancing signed boundary contact phase window".into());}
                Some([a,z])
            };
            if windows.insert(name,range).is_some(){
                return Err("E_SCOPE: unique signed boundary contact time window per actual constraint".into());
            }
        }
    }
    Ok(windows)
}
fn admitted_pairs<'a>(program:&Value,policy:&Value,inputs:&'a Value,triangles:&[Value],automatic_boundary:bool,allow_edge:bool,b:&mut Budget,c:&AtomicBool)->Result<std::collections::BTreeMap<(usize,usize),Vec<TimedLaw<'a>>>>{
    let mut admitted=std::collections::BTreeMap::<(usize,usize),Vec<TimedLaw<'a>>>::new();
    if policy["allowBoundSurfaceContact"]!=true{
        if !policy["contactLawWindows"].is_null(){return Err("E_SCOPE: timed boundary contact windows need signed bound-contact admission".into());}
        return Ok(admitted);
    }
    let mut windows=contact_windows(policy,inputs,b,c)?;
    let mut identities=BTreeSet::new();
    let constraints=inputs["constraints"].as_array().ok_or("E_TYPE: actual owned contact constraints")?;
    for constraint in constraints{
        if !super::friction::independently_admits_sustained_boundary(constraint,&inputs["collisionGeometry"],policy,b,c)?{continue;}
        let binding=&constraint["friction"]["geometryBinding"];
        let signed_fixed_cross=super::friction::uses_edge_cross_binding(constraint);
        let original_edge=super::edge_impact_binding::EdgeBinding::from_source(binding)?;
        if original_edge.is_some()&&(!automatic_boundary||!allow_edge||!super::edge_impact_binding::transient(constraint,program)){
            return Err("E_SCOPE: transient moving edge contact requires the original automatic geometry, material and exact clock grant".into());
        }
        if binding["first"]["component"]==binding["second"]["component"]{
            if signed_fixed_cross{return Err("E_BINDING: signed crossed-edge load needs separate component surfaces".into());}
            continue;
        }
        let mut first=None;let mut second=None;
        for (i,triangle) in triangles.iter().enumerate(){
            let work=crate::native_program::value_bytes(&triangle["source"],b.max_bytes,0)?;
            b.charge(work.checked_add(32).ok_or("E_LIMIT: actual permitted contact pair lookup")?,c)?;
            if triangle["source"]==binding["first"]{first=Some(i);}
            if triangle["source"]==binding["second"]{second=Some(i);}
        }
        let (Some(first),Some(second))=(first,second)else{return Err("E_BINDING: verified contact-pair lookup failed".into());};
        let identity=constraint["id"].as_str().ok_or("E_TYPE: actual permitted contact identity")?;
        let anchors=&binding["anchors"];
        let vertex_anchors=exact_vertex_anchor(&anchors["first"]["barycentric"])
            .zip(exact_vertex_anchor(&anchors["second"]["barycentric"]))
            .map(|(i,j)|if first<second{(i,j)}else{(j,i)});
        let anchor_rows=anchor_row(&anchors["first"]["barycentric"]).zip(anchor_row(&anchors["second"]["barycentric"]))
            .map(|(i,j)|if first<second{[i,j]}else{[j,i]});
        b.reserve(256)?;
        if !identities.insert(identity){return Err("E_SCOPE: duplicate actual allowed contact constraint identifier".into());}
        let declared_window=windows.remove(identity);
        let moving_cartesian_face=super::cartesian_face_slide::chart(&constraint["friction"])?;
        let mut transition_endpoint=None;
        let range=match declared_window{
            Some(Some(range))=>range,
            Some(None) if moving_cartesian_face.is_some_and(|v|!v.material_carrier())=>{
                use super::cartesian_face_slide::Transition;
                let traversing=super::cartesian_face_slide::transition(program,inputs,identity,b,c)?;
                match traversing{
                    Some(Transition::Approach)=>transition_endpoint=Some(false),
                    Some(Transition::Release)=>transition_endpoint=Some(true),
                    _=>continue,
                }
                [0.,1.]
            },
            Some(None)=>continue,
            None if signed_fixed_cross=>return Err("E_SCOPE: signed crossed-edge load needs its finite clock".into()),
            None=>[0.,1.],
        };
        let sliding_normal={
            let friction=&constraint["friction"];
            let mu=friction["coefficient"].as_f64();
            let coulomb=signed_fixed_cross&&mu.is_some_and(|mu|mu>0.);
            let permitted=if coulomb{policy["allowCoulombSlidingEdgeContact"]==true}
                else{policy["allowNormalOnlySlidingEdgeContact"]==true&&mu==Some(0.)};
            let constant=|v:&Value|if v["op"]=="constant"{v["value"].as_f64()}else{v.as_f64()};
            if permitted&&constant(&friction["normalOffset"])==Some(0.){
                let normal=&friction["normalVector"];
                if let [Some(a),Some(z),Some(w)]=[constant(&normal[0]),constant(&normal[1]),constant(&normal[2])]{
                    Some(SlidingNormal{direction:[a,z,w],signed_fixed_cross,coulomb,
                        prescribed_axial:super::friction::uses_prescribed_axial_edge_frame(constraint),
                        deforming:super::friction::uses_deforming_edge_normal(constraint),authored_pair_reversed:first>second})
                }else{None}
            }else{None}
        };
        let moving_edge_event=original_edge.map(|mut edge|{
            if first>second{edge.starts.swap(0,1);}
            edge
        });
        if moving_cartesian_face.is_some(){
            if declared_window.is_none(){
                return Err("E_SCOPE: moving fixed-normal material face needs its signed physical support clock".into());
            }
            super::friction::admit_incremental_transport(constraint,&constraint["friction"],&inputs["collisionGeometry"],program,b,c)?;
        }
        let rotating_deforming_bearing=super::cartesian_face_slide::bearing_chart(&constraint["friction"])?;
        if let Some(chart)=rotating_deforming_bearing{
            if declared_window.is_none(){return Err("E_SCOPE: each rotating deforming bearing needs its original finite load clock".into());}
            b.with_live_scope(|b|prepare_rotating_deforming_bearing(constraint,&inputs["collisionGeometry"],chart,program,b,c))?;
        }
        let impact_rotation_chart=super::cartesian_face_slide::impact_chart(&constraint["friction"])?;
        let event=&inputs["initialContactImpact"];
        let admitted_impulse=event["constraint"]==identity||event["contacts"].as_array().is_some_and(|rows|
            rows.iter().any(|row|row["constraint"]==identity));
        if impact_rotation_chart.is_some()&&!automatic_boundary{
            if admitted_impulse{
                return Err("E_SCOPE: active proper-carrier impulse requires original exact automatic finite boundary authority".into());
            }
            // An inactive template does not exempt or omit either
            // surface. Keep ordinary independent swept geometry without
            // granting any contact boundary or sustained row.
            continue;
        }
        let passive_rotating_departure=impact_rotation_chart.is_some()&&!admitted_impulse;
        let measured_terminal_material=automatic_boundary&&super::deformable_surface::terminal_friction::uses(constraint)&&
            constraint["friction"]["frame"]["bodyOffsetKinematics"]=="centre-sheets-only";
        // The signed incremental material transport can carry Coulomb
        // traction on a proven prescribed proper rotating patch. Enroll
        // only that distinct geometric branch, not the normal-only edge,
        // thick shell or transient impact permissions.
        let prescribed_friction_patch=declared_window.is_some()&&moving_edge_event.is_none()&&!signed_fixed_cross&&
            moving_cartesian_face.is_none()&&impact_rotation_chart.is_none()&&rotating_deforming_bearing.is_none()&&
            constraint["friction"]["coefficient"].as_f64().is_some_and(|mu|mu>0.)&&
            super::friction::uses_incremental_transport(&constraint["friction"]);
        if prescribed_friction_patch{
            super::friction::admit_incremental_transport(constraint,&constraint["friction"],&inputs["collisionGeometry"],program,b,c)?;
        }
        let law=BoundaryLaw{prescribed_friction_patch,measured_terminal_material,moving_cartesian_face,transition_endpoint,impact_rotation_chart,passive_rotating_departure,
            rotating_deforming_bearing,id:identity,vertex_anchors,anchor_rows,sliding_normal,moving_edge_event,
            ordered_second_face:(!signed_fixed_cross&&moving_edge_event.is_none()&&(declared_window.is_some()||automatic_boundary||measured_terminal_material)).then_some(if first<second{1}else{0}),
            frictionless_finite_patch:moving_edge_event.is_none()&&binding.is_object()&&constraint["friction"]["coefficient"].as_f64()==Some(0.)};
        admitted.entry((first.min(second),first.max(second))).or_default().push(TimedLaw{law,range});
    }
    if windows.values().any(Option::is_some){return Err("E_SCOPE: an active contact window did not bind an actual authorized geometry/constraint pair".into());}
    for lanes in admitted.values_mut(){
        b.charge(u64::try_from(lanes.len())?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: enrolled boundary law window ordering")?,c)?;
        lanes.sort_unstable_by(|a,z|a.range[0].total_cmp(&z.range[0]));
        if lanes.windows(2).any(|p|p[0].range[1]>p[1].range[0])&&!automatic_focal_gap_authorized(program,lanes)&&coupled_edge_bearing::admitted(program,lanes).is_none()&&
            coupled_edge_bearing::admitted_terminal(program,lanes)?.is_none(){
            return Err("E_SCOPE: two actual boundary contact laws overlap on the same pair clock".into());
        }
    }
    Ok(admitted)
}

fn joined_collar_policy<'a>(policy:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,f64>>{
    let mut result=BTreeMap::new();
    let Some(rows)=super::optional(policy,"joinedThicknessCollars")else{return Ok(result);};
    let rows=rows.as_array().ok_or("E_TYPE: actual signed joined material collar catalog")?;
    for row in rows{
        b.charge(48,c)?;b.reserve(128)?;
        let component=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual signed joined component identity")?;
        let fraction=real(&row["maximumCrossEdgeFraction"])?;
        if ! (0.<fraction&&fraction<1.)||result.insert(component,fraction).is_some(){
            return Err("E_TYPE: unique component with a genuinely bounded signed hinge collar".into());
        }
    }
    Ok(result)
}
fn edge_material_order(mut parameters:[Range;2],reversed:bool)->[[f64;2];2]{
    if reversed{parameters.swap(0,1);}
    parameters.map(|v|[v.low,v.high])
}
pub(super) fn deforming_edge_weights(seat:&Value,cell:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;2]>>{
    if seat["kind"]!=FINITE_DEFORMING_EDGE_COULOMB_KIND{return Ok(None);}
    b.charge(32,c)?;
    let witness=&cell["coulombSlidingEdgeContact"];
    let weights=&seat["actualDeformingEdgeMaterialWeights"];
    if witness["admittedConstraint"]!=seat["constraint"]||witness["changingSourceEdgeDirectionsIndependentlyProved"]!=true||
        witness["allIntersectionParametersStrictlyInterior"]!=true||witness["actualDeformingEdgeMaterialWeights"]!=*weights||
        witness["exactNormalProjectionThroughoutRetainedCell"]!=true||
        witness["exactAuthoredNormal"]!=seat["uniformNormalCovectorWorld"]{
        return Err("E_INVARIANT: deforming-edge tangent work needs the actual signed finite geometry witness".into());
    }
    let weight=|w:&Value|->Result<Range>{
        let row=w.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual finite material edge parameter")?;
        let t=Range::interval(real(&row[0])?,real(&row[1])?);
        if !t.defined||t.low<=0.||t.high>=1.{return Err("E_INVARIANT: actual strict original material edge domain".into());}
        Ok(t)
    };
    let row=weights.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: both actual finite material edge parameters")?;
    Ok(Some([weight(&row[0])?,weight(&row[1])?]))
}
pub(super) fn finite_edge_receipt_covector(seat:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;3]>>{
    let coulomb=seat["kind"]==FINITE_EDGE_COULOMB_KIND;
    if seat["kind"]!=FINITE_EDGE_CROSS_KIND&&seat["kind"]!=FINITE_DEFORMING_EDGE_COULOMB_KIND&&!coulomb{return Ok(None);}
    if coulomb&&seat["uniformMaterialTranslationForTangents"]!=true{
        return Err("E_INVARIANT: crossed-edge Coulomb seat lacks uniform signed material translation".into());
    }
    let vector=seat["uniformNormalCovectorWorld"].as_array().filter(|v|v.len()==3)
        .ok_or("E_INVARIANT: actual fixed crossed-edge load covector")?;
    let normal=[real(&vector[0])?,real(&vector[1])?,real(&vector[2])?];
    let reported=&seat["uniformNormalCovectorAxis"];
    let reported=if reported.is_null(){None}else{Some(size(reported)?)};
    if !anchored_edge_contact::metric_normal(normal,b,c)?||reported!=anchored_edge_contact::cartesian_axis(normal){
        return Err("E_INVARIANT: actual fixed crossed-edge normal metric or axis disagreement".into());
    }
    Ok(Some(normal))
}
pub(super) fn focal_receipt_matches_cell(seat:&Value,cell:&Value,pair:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(16,c)?;
    let focal=&cell["movingVertexFaceContact"];
    let normal_side=[&focal["vertexTriangle"],&focal["faceTriangle"]];
    if seat["actualSourceClockFocalCoincidence"]!=true||focal["actualSourceClockFocalCoincidence"]!=true||
        focal["admittedConstraint"]!=seat["constraint"]||normal_side[0]==normal_side[1]||
        normal_side.iter().any(|side|*side!=&pair["triangles"][0]&&*side!=&pair["triangles"][1])||
        seat["focalNormalGradientBounds"].as_array().is_none_or(Vec::is_empty){
        return Ok(false);
    }
    let Some(weights)=anchor_row(&focal["exactFaceBarycentric"])else{return Ok(false);};
    if size(&focal["vertexCorner"])? >=3||weights.iter().any(|&v|v<=0.||v>=1.)||
        crate::native_geometry::exact_affine_enclosure(&[1.;3],&weights,-1.,b,c)?!=[0.,0.]{
        return Ok(false);
    }
    let margins=focal["opposingCornerPositivePlaneMargins"].as_array().filter(|v|v.len()==2)
        .ok_or("E_INVARIANT: actual two focal open-side margins")?;
    for margin in margins{
        if margin.as_array().is_none_or(|v|v.len()!=2)||real(&margin[0])?<=0.||real(&margin[1])?<real(&margin[0])?{
            return Ok(false);
        }
    }
    Ok(true)
}
pub(super) fn articulated_patch_receipt_matches_cell(seat:&Value,cell:&Value,pair:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(32,c)?;
    let clipped=seat["kind"]==FINITE_CLOCK_CLIPPED_PATCH_KIND;
    let patch=&cell["coplanarContactWitness"];
    let nesting=&patch[if clipped{"actualMaterialOverlapChart"}else{"actualMaterialNesting"}];
    let predicate=if clipped{"exact-source-affine-material-overlap"}else{"exact-source-affine-material-nesting"};
    let method=if clipped{"directed-support-material-chart-clipping-and-world-area"}
        else{"source-constant-material-nesting-and-world-cross-product"};
    let outer=&nesting["supportTriangle"];let inner=&nesting[if clipped{"firstTriangle"}else{"nestedTriangle"}];
    if patch["predicate"]!=predicate||
        patch["authorization"]!="exact-authored-boundary-law"||patch["admittedConstraint"]!=seat["constraint"]||
        patch["planeAxisFrame"]!="source-basis-articulated-world-metric"||
        nesting["uniformRelativeVirtualDisplacementInEachActualBasis"]!=true||
        nesting["signedAnchorCoincidentThroughoutSourceClock"]!=true||outer==inner||
        [outer,inner].iter().any(|side|*side!=&pair["triangles"][0]&&*side!=&pair["triangles"][1])||
        seat["focalNormalGradientBounds"].as_array().is_none_or(Vec::is_empty)||
        seat["bearingFootprint"]!=patch["bearingFootprint"]||
        patch["bearingFootprint"]["method"]!=method||
        patch["bearingFootprint"]["metricFrame"]!="source-basis-articulated-world-metric"{
        return Ok(false);
    }
    let Some(rows)=nesting[if clipped{"firstCornersInSupportMaterialCoordinates"}else{"nestedCornersInSupportMaterialCoordinates"}]
        .as_array().filter(|v|v.len()==3)else{return Ok(false);};
    let mut chart=[[0.;3];3];
    for (out,row) in chart.iter_mut().zip(rows){
        let Some(w)=anchor_row(row)else{return Ok(false);};
        if w.iter().any(|&v|!v.is_finite()||(!clipped&&!(0. ..=1.).contains(&v)))||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&w,-1.,b,c)?!=[0.,0.]{
            return Ok(false);
        }
        *out=w;
    }
    if clipped{
        if chart.iter().flatten().all(|&w|(0. ..=1.).contains(&w)){return Ok(false);}
        let Some(fraction)=contact_area::support_chart_fraction(chart,b,c)?else{return Ok(false);};
        let reported=&nesting["overlapFractionOfFullSupportFace"];
        if reported.as_array().is_none_or(|v|v.len()!=2)||real(&reported[0])?!=fraction.low||real(&reported[1])?!=fraction.high{
            return Ok(false);
        }
    }
    Ok(true)
}
pub(super) fn sliding_fixed_normal_face_receipt_matches_cell(seat:&Value,cell:&Value,pair:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(24,c)?;
    let focal=&cell["movingVertexFaceContact"];
    let point=&focal["vertexTriangle"];let face=&focal["faceTriangle"];
    let direction=&seat["actualFixedWorldNormalDirection"];
    let kind=seat["kind"].as_str();
    if kind==Some(FINITE_OBLIQUE_FACE_SLIDE_KIND){
        let Some(row)=direction.as_array().filter(|v|v.len()==3)else{return Ok(false);};
        if [real(&row[0])?,real(&row[1])?,real(&row[2])?]==[0.;3]{return Ok(false);}
    }
    if !matches!(kind,Some(FINITE_CARTESIAN_FACE_SLIDE_KIND|FINITE_OBLIQUE_FACE_SLIDE_KIND|FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|FINITE_OFF_PIVOT_ROTOR_FACE_KIND))||
        (kind==Some(FINITE_CARTESIAN_FACE_SLIDE_KIND)&&!direction.is_null())||
        direction!=&focal["actualFixedWorldNormalDirection"]||
        seat["actualCoRotatingMaterialFrame"]!=focal["actualCoRotatingMaterialFrame"]||
        matches!(kind,Some(FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|FINITE_OFF_PIVOT_ROTOR_FACE_KIND))!=(!seat["actualCoRotatingMaterialFrame"].is_null())||
        seat["actualSourceClockFocalCoincidence"]!=true||
        focal["actualSourceClockFocalCoincidence"]!=true||focal["admittedConstraint"]!=seat["constraint"]||
        !focal["exactFaceBarycentric"].is_null()||size(&focal["vertexCorner"])? >=3||point==face||
        [point,face].into_iter().any(|v|v!=&pair["triangles"][0]&&v!=&pair["triangles"][1])||
        seat["focalNormalGradientBounds"].as_array().is_none_or(Vec::is_empty)||
        seat["actualSlidingFaceMaterialWeights"]!=focal["actualSlidingFaceMaterialWeights"]{
        return Ok(false);
    }
    if matches!(kind,Some(FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|FINITE_OFF_PIVOT_ROTOR_FACE_KIND)){
        let frame=&seat["actualCoRotatingMaterialFrame"];
        let axes=frame["rotationAndLocalNormalAxes"].as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual co-rotating scope axes")?;
        let rotation=(!axes[0].is_null()).then(||size(&axes[0])).transpose()?;
        let normal=size(&axes[1])?;
        let world=frame["signedWorldUnitNormalBounds"].as_array().filter(|v|v.len()==3).ok_or("E_INVARIANT: actual moving unit normal bounds")?;
        if normal>=3||frame["relativeGaugeRateCanceledByExactCoincidence"]!=true{return Ok(false);}
        let rate=&frame["angleRateRadiansPerSecond"];
        if let Some(axis)=rotation{
            let rate=rate.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual carrier angle rate bounds")?;
            if axis>=3||real(&rate[0])?>real(&rate[1])?||frame["originalPrescribedProperSpatialCarrier"]==true{return Ok(false);}
        }else if !rate.is_null()||frame["originalPrescribedProperSpatialCarrier"]!=true||
            !matches!(kind,Some(FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND)){
            return Ok(false);
        }
        for value in world{
            if value.as_array().is_none_or(|v|v.len()!=2)||real(&value[0])?>real(&value[1])?{return Ok(false);}
        }
        let body=&frame["independentWorldBodyRotationAxis"];
        let body_rate=&frame["independentBodyAngleRateRadiansPerSecond"];
        let body_margins=&frame["actualIndependentBodyCornerNormalGapMetres"];
        let body_anchor=&frame["actualIndependentBodyMaterialAnchorMetres"];
        let prescribed_spatial_body=frame["originalIndependentPrescribedProperSpatialBody"]==true;
        let solved_spatial_body=frame["originalIndependentSolvedProperSpatialBody"]==true;
        if prescribed_spatial_body&&solved_spatial_body{return Ok(false);}
        let spatial_body=prescribed_spatial_body||solved_spatial_body;
        if kind==Some(FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND){
            let anchor=body_anchor.as_array().filter(|v|v.len()==3).ok_or("E_INVARIANT: signed independent rotating body's actual material anchor")?;
            for coordinate in anchor{real(coordinate)?;}
            if spatial_body{
                if rotation.is_some()||!body.is_null()||!body_rate.is_null(){return Ok(false);}
            }else{
                if size(body)?>=3||rotation.is_none(){return Ok(false);}
                let interval=body_rate.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: independently rotating body's angular velocity witness")?;
                if real(&interval[0])?>real(&interval[1])?{return Ok(false);}
            }
            let gaps=body_margins.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual independently rotating body non-focal clearance")?;
            for bound in gaps{
                if bound.as_array().is_none_or(|row|row.len()!=2)||real(&bound[0])?<=0.||real(&bound[1])?<real(&bound[0])?{
                    return Ok(false);
                }
            }
        }else if spatial_body||!body.is_null()||!body_rate.is_null()||!body_margins.is_null()||!body_anchor.is_null(){return Ok(false);}
        let rotor=&frame["bodyLocalRotorAxis"];
        let solved_rotor=frame["actualConfigurationDrivenLocalRotor"]==true;
        let rotor_rate=&frame["actualRotorAngularRateRadiansPerSecond"];
        let rotor_anchor=&frame["actualRotorAnchorFromAxisOriginMetres"];
        let rotor_slip=&frame["actualRotorTangentMaterialVelocityMetresPerSecond"];
        if kind==Some(FINITE_OFF_PIVOT_ROTOR_FACE_KIND){
            let axis=size(rotor)?;
            if axis>=3{return Ok(false);}
            let anchor=rotor_anchor.as_array().filter(|v|v.len()==3).ok_or("E_INVARIANT: actual off-axis material point")?;
            let mut displaced=false;
            for (i,value) in anchor.iter().enumerate(){if real(value)?!=0.&&i!=axis{displaced=true;}}
            let rate=rotor_rate.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual rotor angular rate")?;
            let [lo,hi]=[real(&rate[0])?,real(&rate[1])?];
            if !displaced||lo>hi{return Ok(false);}
            let slip=rotor_slip.as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual off-pivot angular material velocity")?;
            for bound in slip{
                if bound.as_array().is_none_or(|row|row.len()!=2){return Ok(false);}
                let [lo,hi]=[real(&bound[0])?,real(&bound[1])?];
                if lo>hi{return Ok(false);}
            }
        }else if solved_rotor||!rotor.is_null()||!rotor_rate.is_null()||!rotor_anchor.is_null()||!rotor_slip.is_null(){return Ok(false);}


    }
    let Some(weights)=seat["actualSlidingFaceMaterialWeights"].as_array().filter(|v|v.len()==3)else{return Ok(false);};
    for weight in weights{
        if weight.as_array().is_none_or(|v|v.len()!=2){return Ok(false);}
        let low=real(&weight[0])?;let high=real(&weight[1])?;
        if !(0.<low&&low<=high&&high<1.){return Ok(false);}
    }
    let Some(margins)=focal["opposingCornerPositivePlaneMargins"].as_array().filter(|v|v.len()==2)else{return Ok(false);};
    for value in margins{
        if value.as_array().is_none_or(|v|v.len()!=2)||real(&value[0])?<=0.||real(&value[1])?<real(&value[0])?{return Ok(false);}
    }
    Ok(true)
}
pub(super) fn rotating_bearing_receipt_matches_cell(seat:&Value,cell:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(64,c)?;
    let patch=&cell["coplanarContactWitness"];
    let orientation=&seat["actualRotatingDeformingBearing"];
    let normal=orientation["signedWorldNormalBounds"].as_array().filter(|v|v.len()==3)
        .ok_or("E_INVARIANT: original proper world bearing normal enclosure")?;
    let axis=size(&orientation["localNormalAxis"])?;
    let rotation=size(&orientation["worldRotationAxis"])?;
    if axis>=3||rotation>=3||axis==rotation||size(&patch["planeAxis"])?!=axis||
        patch["predicate"]!="exact-co-rotating-deforming-open-metric-footprint"||
        patch["authorization"]!="exact-authored-boundary-law"||patch["admittedConstraint"]!=seat["constraint"]||
        patch["actualRotatingDeformingBearing"]!=*orientation||
        orientation["exactNormalVirtualWorkUniformAcrossBothOriginalSurfaces"]!=true||
        seat["focalNormalGradientBounds"].as_array().is_none_or(Vec::is_empty)||
        seat["bearingFootprint"].is_null()||patch["bearingFootprint"]!=seat["bearingFootprint"]||
        seat["bearingFootprint"]["metricFrame"]!="proved-prescribed-orthogonal-reference"{
        return Ok(false);
    }
    for row in normal.iter().chain(std::iter::once(&orientation["prescribedRotationRateRadiansPerSecond"])){
        let Some(bounds)=row.as_array().filter(|v|v.len()==2)else{return Ok(false);};
        if real(&bounds[0])?>real(&bounds[1])?{return Ok(false);}
    }
    Ok(true)
}
pub(super) fn uniform_patch_exact_zero_kind(kind:&str)->bool{
    coupled_kind(kind).is_some()||matches!(kind,"exact-oblique-open-patch-with-uniform-normal-covector"|
        "exact-prescribed-rotating-open-patch-with-uniform-normal-covector"|FINITE_ROTATING_DEFORMING_BEARING_KIND|FINITE_EDGE_CROSS_KIND|FINITE_EDGE_COULOMB_KIND|FINITE_DEFORMING_EDGE_COULOMB_KIND|FINITE_CLOCK_FOCAL_KIND|FINITE_CLOCK_PATCH_KIND|FINITE_CLOCK_CLIPPED_PATCH_KIND|FINITE_CARTESIAN_FACE_SLIDE_KIND|FINITE_OBLIQUE_FACE_SLIDE_KIND|FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|FINITE_OFF_PIVOT_ROTOR_FACE_KIND)
}
pub(super) fn exact_uniform_plane_zero_cells<'a>(geometry:&'a Value,b:&mut Budget,c:&AtomicBool)
    ->Result<BTreeMap<&'a str,Vec<[f64;2]>>>{
    let mut result=BTreeMap::<&str,Vec<[f64;2]>>::new();
    if geometry["state"]!="proved"||geometry["coverageComplete"]!=true{return Ok(result);}
    let pairs=geometry["pairs"].as_array().ok_or("E_INVARIANT: actual exact collision pair intervals")?;
    for pair in pairs{
        b.charge(6,c)?;
        let rows=pair["intervals"].as_array().ok_or("E_INVARIANT: actual exact collision pair intervals")?;
        for cell in rows{
            b.charge(6,c)?;
            let lanes=coupled_lanes(cell,pair,b,c)?;
            for finite in std::iter::once(&cell["exactFiniteLoadSupport"]).chain(lanes){
                let kind=finite["kind"].as_str().unwrap_or("");
                if !uniform_patch_exact_zero_kind(kind){continue;}
                let valid_covector=match kind{
                    _ if coupled_kind(kind).is_some()=>coupled_seat_matches_cell(finite,cell,pair,b,c)?,
                    FINITE_EDGE_CROSS_KIND|FINITE_EDGE_COULOMB_KIND=>finite_edge_receipt_covector(finite,b,c)?.is_some(),
                    FINITE_DEFORMING_EDGE_COULOMB_KIND=>finite_edge_receipt_covector(finite,b,c)?.is_some()&&
                        deforming_edge_weights(finite,cell,b,c)?.is_some(),
                    FINITE_CLOCK_FOCAL_KIND=>focal_receipt_matches_cell(finite,cell,pair,b,c)?,
                    FINITE_ROTATING_DEFORMING_BEARING_KIND=>rotating_bearing_receipt_matches_cell(finite,cell,b,c)?,
                    FINITE_CARTESIAN_FACE_SLIDE_KIND|FINITE_OBLIQUE_FACE_SLIDE_KIND|FINITE_ROTATING_FACE_SLIDE_KIND|FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND|FINITE_OFF_PIVOT_ROTOR_FACE_KIND=>sliding_fixed_normal_face_receipt_matches_cell(finite,cell,pair,b,c)?,
                    FINITE_CLOCK_PATCH_KIND|FINITE_CLOCK_CLIPPED_PATCH_KIND=>articulated_patch_receipt_matches_cell(finite,cell,pair,b,c)?,
                    "exact-oblique-open-patch-with-uniform-normal-covector"=>size(&finite["obliquePressureProjectionAxis"])?<=2,
                    _=>size(&finite["prescribedRotationReferenceProjectionAxis"])?<=2,
                };
                let phase=&finite["parameter"];let range=[real(&phase[0])?,real(&phase[1])?];
                if !(0.<=range[0]&&range[0]<range[1]&&range[1]<=1.)||phase!=&cell["parameter"]||
                    finite["actualTriangles"]!=pair["triangles"]||!valid_covector{
                    return Err("E_INVARIANT: exact oblique gap must come from the same proved collision seat".into());
                }
                let name=finite["constraint"].as_str().ok_or("E_INVARIANT: exact oblique gap source law")?;
                b.reserve(128)?;
                let seats=result.entry(name).or_default();
                seats.try_reserve(1)?;seats.push(range);
            }
        }
    }
    for ranges in result.values_mut(){
        b.charge(u64::try_from(ranges.len())?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: oblique gap phase ordering")?,c)?;
        ranges.sort_unstable_by(|a,z|a[0].total_cmp(&z[0]));
        if ranges.windows(2).any(|p|p[0][1]>p[1][0]){return Err("E_INVARIANT: overlapping exact oblique zero cells".into());}
    }
    Ok(result)
}
pub(super) fn exact_finite_endpoint_nonnegative<'a>(geometry:&'a Value,b:&mut Budget,c:&AtomicBool)
    ->Result<BTreeMap<&'a str,Vec<([f64;2],f64)>>>{
    let mut result=BTreeMap::<&str,Vec<([f64;2],f64)>>::new();
    if geometry["state"]!="proved"||geometry["coverageComplete"]!=true{return Ok(result);}
    let pairs=geometry["pairs"].as_array().ok_or("E_INVARIANT: actual finite endpoint collision pair roster")?;
    for pair in pairs{
        let intervals=pair["intervals"].as_array().ok_or("E_INVARIANT: actual finite endpoint collision partition")?;
        for cell in intervals{
            b.charge(16,c)?;
            let point=&cell["exactZeroSheetEndpoint"];
            let edge=&cell["exactZeroSheetEdgeEndpoint"];
            let receipt=if !point.is_null(){point}else{edge};
            if receipt.is_null(){continue;}
            if !point.is_null()&&!edge.is_null(){return Err("E_INVARIANT: one signed boundary extent cannot borrow distinct physical features".into());}
            let key=receipt["admittedConstraint"].as_str().ok_or("E_INVARIANT: actual moving endpoint law source")?;
            let [from,to]=[real(&cell["parameter"][0])?,real(&cell["parameter"][1])?];
            let at_start=receipt["atInitialBoundary"].as_bool().ok_or("E_INVARIANT: exact terminal or initial law direction")?;
            let l=real(&receipt["orientedNormalGapMetres"][0])?;
            let h=real(&receipt["orientedNormalGapMetres"][1])?;
            let indices=&pair["triangles"];
            let witness_valid=if !point.is_null(){
                let v=&receipt["vertexTriangle"];let f=&receipt["faceTriangle"];
                v!=f&&[v,f].into_iter().all(|i|i==&indices[0]||i==&indices[1])
            }else{
                let [a,z]=[size(&receipt["cyclicActualEdgeStarts"][0])?,size(&receipt["cyclicActualEdgeStarts"][1])?];
                let sign=receipt["physicalOrientationInPairOrder"].as_i64().filter(|v|matches!(*v,-1|1))
                    .ok_or("E_INVARIANT: exact oriented endpoint edge incidence")?;
                let [Some(a_weights),Some(z_weights)]=[anchor_row(&receipt["exactMaterialWeights"][0]),
                    anchor_row(&receipt["exactMaterialWeights"][1])]else{
                    return Err("E_INVARIANT: moving edge endpoint material partition".into());
                };
                let pair=super::edge_impact_binding::EdgeBinding{starts:[a,z],sign:i8::try_from(sign)?};
                a<3&&z<3&& &receipt["actualTriangles"]==indices&&pair.weights_fit([a_weights,z_weights],b,c)?
            };
            let metric_pivot=!point.is_null()&&receipt["scope"]=="analytic-independent-oblique-pivot-with-world-nonfocal-clearance";
            let rate=if metric_pivot{&receipt["minimumDirectedMetricNormalRateMetresPerSecond"]}
                else{&receipt["minimumDirectedOrientedVolumeRate"]};
            if !(0.<=from&&from<to&&to<=1.)||(if at_start{from!=0.}else{to!=1.})||l!=0.||h<0.||
                real(rate)?<=0.||!witness_valid{
                return Err("E_INVARIANT: exact finite point or edge gap must match its original retained support cell".into());
            }
            b.reserve(128)?;
            let lanes=result.entry(key).or_default();
            lanes.try_reserve(1)?;lanes.push(([from,to],h));
        }
    }
    for cells in result.values_mut(){
        b.charge(bytes(cells.len(),usize::BITS as usize)?,c)?;
        cells.sort_unstable_by(|a,z|a.0[0].total_cmp(&z.0[0]));
        if cells.windows(2).any(|p|p[0].0[1]>p[1].0[0]){
            return Err("E_INVARIANT: overlapping original focal endpoint proof cells".into());
        }
    }
    Ok(result)
}
/// Internal only: a verified liquid solver enrolls a known water surface
/// and its exact original hull. Authored path inputs cannot declare a
/// general pair exception or authorize rigid penetration.
#[derive(Clone,Copy)]
pub(super) struct FluidInterface<'a>{pub liquid:&'a str,pub hull:&'a str,pub liquid_faces:&'a [usize]}
impl FluidInterface<'_>{
    fn pair(self,a:usize,z:usize,a_id:Option<&str>,z_id:Option<&str>)->bool{
        (a_id==Some(self.liquid)&&z_id==Some(self.hull)&&self.liquid_faces.binary_search(&a).is_ok())||
            (z_id==Some(self.liquid)&&a_id==Some(self.hull)&&self.liquid_faces.binary_search(&z).is_ok())
    }
}
pub(super) fn verify(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    verify_with_footprints(program,inputs,path,time,None,None,b,c)
}
pub(super) fn verify_fluid(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,footprints:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    verify_with_footprints(program,inputs,path,time,Some(footprints),None,b,c)
}
pub(super) fn verify_floating(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,footprints:Option<&Value>,
    interface:FluidInterface<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    verify_with_footprints(program,inputs,path,time,footprints,Some(interface),b,c)
}
fn verify_with_footprints(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,footprints:Option<&Value>,
    interface:Option<FluidInterface<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if inputs.get("liquidCellFootprints").is_some()||inputs.get("floatingHullInterface").is_some(){
        return Err("E_AUTHORITY: caller-supplied fluid footprint or floating interface cannot alter collision coverage".into());
    }
    let Some(policy)=program.get("collision")else{return Ok(None);};let source=&inputs["collisionGeometry"];
    let contact=contact_gap(policy)?;
    if source["schema"]!="asterion.mechanical-collision-geometry/1"||source["positionUnit"]!="m"||source["frame"]!="world"{return Err("E_TYPE: actual metre/world collision geometry binding".into());}
    let vertices_source=source["vertices"].as_array().ok_or("E_TYPE: complete actual collision vertex expressions")?;
    let triangle_source=source["triangles"].as_array().ok_or("E_TYPE: complete actual collision triangle set")?;
    if let Some(domain)=interface{
        if domain.liquid==domain.hull||domain.liquid.is_empty()||domain.hull.is_empty()||
            source["surfacePhysics"][domain.liquid]["domain"]!="surface"||
            source["surfacePhysics"][domain.hull]["domain"]!="solid"{
            return Err("E_BINDING: exact nonrigid fluid surface and independently closed rigid hull domain identities required".into());
        }
        let mut count=[0usize;2];
        for triangle in triangle_source{
            b.charge(42,c)?;
            if let Some(k)=[domain.liquid,domain.hull].iter().position(|v|triangle["source"]["component"]==*v){
                if real(&triangle["thickness"])?!=0.{
                    return Err("E_BINDING: floating interface cannot authorize collision with a thick rigid envelope".into());
                }
                count[k]+=1;
            }
        }
        if count.contains(&0)||domain.liquid_faces.is_empty()||
            domain.liquid_faces.windows(2).any(|p|p[0]>=p[1]){
            return Err("E_BINDING: actual original water and hull primitive universes are required".into());
        }
        for &face in domain.liquid_faces{
            b.charge(42,c)?;
            if triangle_source.get(face).is_none_or(|v|v["source"]["component"]!=domain.liquid){
                return Err("E_BINDING: floating surface authority must bind only actual enrolled resident water triangles".into());
            }
        }
    }
    if vertices_source.len()>size(&policy["maximumVertices"])?||triangle_source.len()>size(&policy["maximumTriangles"])?{return Err("E_BUDGET: actual collision geometry extent".into());}
    let leaf=size(&policy["leafTriangles"])?;let pairs=size(&policy["maximumPairs"])?;if leaf==0||pairs==0{return Err("E_TYPE: actual swept collision traversal policy".into());}
    b.reserve(bytes(triangle_source.len(),std::mem::size_of::<Triangle>())?.checked_add(bytes(vertices_source.len(),std::mem::size_of::<Point>())?).ok_or("E_LIMIT: swept native primitive admission")?)?;
    let mut vertex_keys=BTreeSet::new();let mut bounded=Vec::new();bounded.try_reserve_exact(vertices_source.len())?;
    for vertex in vertices_source{b.charge(1,c)?;if !vertex_keys.insert(identity(&vertex["id"],b,c)?){return Err("E_IDENTITY: collision vertex identity repeats".into());}bounded.push(point(vertex,path,time,Range::interval(0.,1.),program,b,c)?);}
    let mut triangles=Vec::new();triangles.try_reserve_exact(triangle_source.len())?;let mut triangle_keys=BTreeSet::new();let mut faces=BTreeSet::new();
    for triangle in triangle_source{b.charge(1,c)?;if !triangle_keys.insert(identity(&triangle["id"],b,c)?){return Err("E_IDENTITY: actual collision primitive identity repeats".into());}
        if triangle["source"].is_null(){return Err("E_TYPE: collision primitive has no native surface/primitive binding".into());}
        let indices=triangle["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual collision triangle extent")?;let ids=[size(&indices[0])?,size(&indices[1])?,size(&indices[2])?];
        if ids.iter().any(|index|*index>=bounded.len())||ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]{return Err("E_TYPE: actual triangle references three distinct existing vertices".into());}
        let mut key=ids;key.sort_unstable();b.reserve(128)?;if !faces.insert(key){return Err("E_INCONSISTENT: actual collision surface contains a duplicate indexed face".into());}
        let radius=real(&triangle["thickness"])?;if radius<0.{return Err("E_TYPE: actual nonnegative physical surface thickness".into());}
        let mut bounds=Bounds::empty();for index in ids{bounds.include(bounded[index],radius);}triangles.push(Triangle{vertices:ids,radius,bounds});
    }
    b.reserve(bytes(triangles.len(),std::mem::size_of::<Value>())?)?;let mut primitive_validity=Vec::new();primitive_validity.try_reserve_exact(triangles.len())?;let mut primitives_complete=true;
    for(index,triangle)in triangles.iter().enumerate(){let baseline=b.live_bytes;let result=primitive(index,triangle,vertices_source,path,time,program,policy,b,c)?;primitives_complete&=result["state"]=="proved";
        b.live_bytes=baseline;let retained=super::held(&result,b,c)?;b.reserve(retained)?;primitive_validity.push(result);}
    let automatic_boundary=if program["continuous"]["automaticFiniteFaceFeatures"].is_object()
        &&program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true&&inputs["clock"]["units"]=="s"{
        let start=interval::rational_clock_key(super::cycle::rational(&inputs["clock"]["start"])?);
        let end=interval::rational_clock_key(super::cycle::rational(&inputs["clock"]["end"])?);
        start.defined&&end.defined&&start.low==time&&start.high==time&&end.low==time+path.dt&&end.high==end.low
    }else{false};
    let admitted=admitted_pairs(program,policy,inputs,triangle_source,automatic_boundary,super::edge_impact_binding::authorized(program),b,c)?;
    let footprints=footprints.map(|record|super::wet_topology::footprints::collision_cells(record,source,&bounded,b,c)).transpose()?;
    let collars=joined_collar_policy(policy,b,c)?;
    let hierarchy=Hierarchy::build(&triangles,leaf,b,c)?;
    let solid=solid::verify_with_interface(source,&triangles,&hierarchy,vertices_source,path,time,program,policy,interface,b,c)?;
    let normal=normal_motion::observe(source,&triangles,triangle_source,vertices_source,path,time,program,policy,b,c)?;
    let maximum_cells=triangles.len().checked_mul(triangles.len()).ok_or("E_LIMIT: collision pair cell bound")?.min(size(&policy["maximumCoverageCells"])?);
    if maximum_cells==0&&!triangles.is_empty(){return Err("E_TYPE: positive actual collision coverage-cell admission".into());}
    b.reserve(bytes(maximum_cells,2048)?.checked_add(bytes(hierarchy.nodes.len().checked_mul(4).ok_or("E_LIMIT: collision traversal depth")?,std::mem::size_of::<(usize,usize)>())?).ok_or("E_LIMIT: actual pair coverage admission")?)?;
    let mut pending=Vec::new();pending.try_reserve_exact(hierarchy.nodes.len().checked_mul(4).ok_or("E_LIMIT: actual pair traversal capacity")?)?;if !hierarchy.nodes.is_empty(){pending.push((0usize,0usize));}
    let possible_pairs=triangles.len().checked_mul(triangles.len().saturating_sub(1)).ok_or("E_LIMIT: actual unordered primitive pair extent")?/2;
    let admitted_pairs=pairs.min(possible_pairs);b.reserve(bytes(admitted_pairs,std::mem::size_of::<Value>())?)?;
    let mut cells=Vec::new();cells.try_reserve_exact(maximum_cells)?;let mut pair_results=Vec::new();pair_results.try_reserve_exact(admitted_pairs)?;let mut tested=0usize;let mut pruned=0usize;let mut complete=primitives_complete&&matches!(solid["state"].as_str(),Some("proved-outside-throughout-cell"|"proved-endpoints-outside"));
    let mut violating=solid["state"]=="interpenetrating";
    while let Some((first,second))=pending.pop(){b.charge(1,c)?;let a=&hierarchy.nodes[first];let z=&hierarchy.nodes[second];
        if first!=second{if let Some(axis)=a.bounds.separated_by(z.bounds,contact.unwrap_or(0.)){if cells.len()>=maximum_cells{return Err("E_BUDGET: complete swept collision coverage record extent".into());}let represented=(a.end-a.start).checked_mul(z.end-z.start).ok_or("E_LIMIT: separated pair cell extent")?;
            pruned=pruned.checked_add(represented).ok_or("E_LIMIT: separated pair coverage")?;
            cells.push(json!({"nodes":[first,second],"classification":"proved-separated-swept-box","axis":axis,"primitivePairCount":represented}));continue;}}
        match(a.children,z.children){
            (Some([al,ar]),Some(_)) if first==second=>{pending.push((ar,ar));pending.push((al,ar));pending.push((al,al));},
            (Some([al,ar]),_)=>{pending.push((ar,second));pending.push((al,second));},
            (None,Some([zl,zr]))=>{pending.push((first,zr));pending.push((first,zl));},
            (None,None)=>{let before=tested;for ia in a.start..a.end{for iz in z.start..z.end{let left=hierarchy.order[ia];let right=hierarchy.order[iz];if first==second&&left>=right{continue;}tested=tested.checked_add(1).ok_or("E_LIMIT: actual collision pair counter")?;
                if tested>pairs{return Err("E_BUDGET: full collision pair coverage exceeds declared work; no complete certificate emitted".into());}
                let baseline=b.live_bytes;let first=left.min(right);let second=left.max(right);let permission=admitted.get(&(first,second)).map(Vec::as_slice).unwrap_or(&[]);
                let component=triangle_source[first]["source"]["component"].as_str();
                let joined=component.filter(|id|triangle_source[second]["source"]["component"].as_str()==Some(*id))
                    .and_then(|id|collars.get(id).copied());
                let cell_pair=footprints.as_ref().and_then(|v|v[first].zip(v[second]));
                let result=if let Some(boundary)=interface.filter(|v|v.pair(first,second,component,triangle_source[second]["source"]["component"].as_str())){
                    if !permission.is_empty()||joined.is_some(){
                        return Err("E_BINDING: exact floating boundary cannot also become a rigid load/contact law".into());
                    }
                    // This is an independently solved two-material
                    // interface, not hidden/unaccounted rigid collision.
                    // Keep the entire primitive pair roster and authority.
                    b.charge(96,c)?;b.reserve(3072)?;
                    json!({"triangles":[first,second],"intervals":[{"parameter":[0.,1.],
                        "classification":"independently-observed-nonrigid-floating-liquid-hull-interface",
                        "liquid":boundary.liquid,"hull":boundary.hull,"rigidNonpenetrationClaimed":false,
                        "source":"same native hydrostatic wet volume and original exterior force solve"}],
                        "coverageComplete":true,"parameter":[0.,1.],"testedTemporalCells":1,"state":"proved"})
                }else if let Some((a,z))=cell_pair.filter(|_|permission.is_empty()&&joined.is_none()){
                    // Both actual triangles belong to an independently checked
                    // nonoverlapping projected cell cover over the whole path.
                    // Shared projected borders are internal fluid incidence,
                    // not solid collision exclusions or load-bearing contacts.
                    b.charge(96,c)?;b.reserve(2048)?;
                    json!({"triangles":[first,second],"intervals":[{"parameter":[0.,1.],
                        "classification":"proved-internal-fluid-footprint-interiors-disjoint","sourceCells":[a,z],
                        "surfaceProximity":contact.map(|_|json!({"state":"unresolved"})),
                        "continuousLoadTransferProved":false}], "coverageComplete":true,"parameter":[0.,1.],
                        "testedTemporalCells":1,"state":"proved"})
                }else{pair_with_laws(first,second,&triangles,vertices_source,path,time,program,policy,permission,joined,b,c)?};
                complete&=result["state"]=="proved";violating|=result["state"]=="violating";b.live_bytes=baseline;let retained=super::held(&result,b,c)?;b.reserve(retained)?;pair_results.push(result);
            }}if cells.len()>=maximum_cells{return Err("E_BUDGET: collision coverage terminal extent".into());}cells.push(json!({"nodes":[first,second],"classification":"explicit-primitive-pairs","primitivePairCount":tested-before}));},
        }
    }
    complete&=normal.as_ref().is_none_or(|value|value["state"]=="proved");
    violating|=normal.as_ref().is_some_and(|value|value["state"]=="violating");
    if tested.checked_add(pruned)!=Some(possible_pairs){
        return Err("E_INVARIANT: swept traversal does not account for the entire unordered pair universe".into());
    }
    b.reserve(bytes(hierarchy.nodes.len(),2048)?.checked_add(bytes(hierarchy.order.len(),128)?).and_then(|v|v.checked_add(32768)).ok_or("E_LIMIT: actual swept hierarchy certificate")?)?;
    let original=copy(source,b,c)?;
    let mut result=json!({"schema":"asterion.mechanical-collision-verification/1","state":if complete{"proved"}else if violating{"violating"}else{"unresolved"},"coverageComplete":true,
        "scope":"every-unordered-pair-of-the-bound-native-triangle-set-and-declared-solid-domains","sourceBinding":"requires-independent-complete-native-surface-enumeration-check",
        "hierarchy":{"order":hierarchy.order,"nodes":hierarchy.nodes.iter().map(|node|json!({"bounds":node.bounds.value(),"range":[node.start,node.end],"children":node.children})).collect::<Vec<_>>()},
        "contactObservationMetres":contact,"contactInterpretation":"surface distance only; does not establish a load-bearing or allowed contact",
        "testedPrimitivePairs":tested,"sweptBoxSeparatedPrimitivePairs":pruned,"totalUnorderedPrimitivePairs":possible_pairs,"excludedPairs":[],
        "sharedTopology":"zero-thickness centre sheets only; proved-shared-edge-distinct-planes-or-opposite-halfplanes; proved-shared-vertex-separating-halfspaces","empiricalAcceptance":"pending"});
    let output=result.as_object_mut().ok_or("E_INVARIANT: actual collision certificate")?;output.insert("geometry".into(),original);output.insert("solids".into(),solid);
    if let Some(v)=interface{output.insert("originalNonrigidFloatingInterface".into(),json!({
         "liquid":v.liquid,"hull":v.hull,"liquidFaceOrdinals":v.liquid_faces,
        "exactCrossComponentPairsOnly":true,"rigidPairCoverageOtherwiseUnchanged":true
    }));}
    if let Some(normal)=normal{output.insert("continuousSmoothWorldNormalMotion".into(),normal);}
    output.insert("coverage".into(),Value::Array(cells));output.insert("pairs".into(),Value::Array(pair_results));output.insert("primitiveValidity".into(),Value::Array(primitive_validity));Ok(Some(result))
}


#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn direct_coordinate_motion_reduces_shared_translation_without_masking_deformation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let start=[0.,0.,0.,1.,0.,0.,0.,1.,0.,0.,0.,1.];
        let end=std::array::from_fn::<_,12,_>(|i|start[i]+if i%3==0{10.}else{0.});
        let velocity=std::array::from_fn::<_,12,_>(|i|if i%3==0{10.}else{0.});
        let vertices=(0..4).map(|i|json!({"position":(0..3).map(|k|
            json!({"op":"coordinate","index":3*i+k})).collect::<Vec<_>>()})).collect::<Vec<_>>();
        let triangle=|vertices|Triangle{vertices,radius:0.,bounds:Bounds::empty()};
        let u=Range::interval(0.,1.);
        let path=Path{previous:&start,previous_velocity:&velocity,current:&end,current_velocity:&velocity,dt:1.,cubic:true};
        let [a,z,w,x]=direct_relative_cell([0,1,2,3],&vertices,&path,u,&mut b,&c).unwrap().unwrap();
        assert_eq!((z[0].low,z[0].high),(1.,1.));
        assert_eq!(shared_separation(&triangle([0,1,2]),&triangle([0,1,3]),[a,z,w],[a,z,x],&mut b,&c).unwrap(),
            Some("shared-edge-distinct-planes"));
        // The identical endpoint translation does not hide a changed
        // Hermite control that makes the fourth point enter the first face.
        let mut changed=velocity;changed[11]=-12.;
        let bad=Path{previous_velocity:&changed,..path};
        let [a,z,w,x]=direct_relative_cell([0,1,2,3],&vertices,&bad,u,&mut b,&c).unwrap().unwrap();
        assert!(x[2].low<=0.&&x[2].high>=1.);
        assert_ne!(shared_separation(&triangle([0,1,2]),&triangle([0,1,3]),[a,z,w],[a,z,x],&mut b,&c).unwrap(),
            Some("shared-edge-distinct-planes"));
    }

    #[test]
    fn whole_shell_directed_sweep_excludes_distant_pairs_but_inspects_unlisted_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let base=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        let mut points=(0..16).flat_map(|i|base.map(|[x,y,z]|[x+4.*i as f64,y,z].map(Range::exact))).collect::<Vec<_>>();
        let faces=(0..16).map(|i|[3*i,3*i+1,3*i+2]).collect::<Vec<_>>();
        let mut budget=0;
        assert!(directed_shell_cell(&points,&faces,1,&mut budget,&mut b,&c).unwrap());
        for i in 0..3{let earlier=points[i];points[45+i]=earlier;}
        budget=1;
        assert!(!directed_shell_cell(&points,&faces,1,&mut budget,&mut b,&c).unwrap());
        assert_eq!(budget,0);
    }

    #[test]
    fn swept_distance_does_not_require_one_nearest_feature_and_cannot_authorize_equality(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let fixed=|tri:[[f64;3];3]|tri.map(|p|p.map(Range::exact));
        let a=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let left=[[-0.25,0.5,1.],[-0.25,0.5,2.],[-0.25,0.75,1.]];
        let right=left.map(|mut p|{p[0]+=0.5;p});
        let l=crate::native_geometry::exact_triangle_envelopes(a,left,[0.;2],None,None,&mut b,&c).unwrap();
        let r=crate::native_geometry::exact_triangle_envelopes(a,right,[0.;2],None,None,&mut b,&c).unwrap();
        assert_ne!(l.feature,r.feature);
        let mut moving=fixed(left);
        for p in &mut moving{p[0]=Range::interval(-0.25,0.25);}
        let proof=swept_metric(fixed(a),moving,&mut b,&c).unwrap().unwrap();
        assert_eq!(proof.compare(Range::exact(0.5),false),Some(Ordering::Greater));
        assert_eq!(proof.compare(Range::exact(1.5),false),Some(Ordering::Less));
        assert_eq!(proof.compare(Range::exact(1.),false),None);
        assert!(swept_metric(fixed(a),fixed([[0.;3];3]),&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn exact_absolute_contact_windows_clip_to_the_current_native_step_only(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let r=|n,d|json!({"numerator":n,"denominator":d});
        let step=json!({"units":"s","start":r(1,2),"end":r(3,2)});
        assert_eq!(exact_contact_window(&r(3,4),&r(5,4),&step,&mut b,&c).unwrap(),Some([0.25,0.75]));
        assert_eq!(exact_contact_window(&r(-1,1),&r(5,4),&step,&mut b,&c).unwrap(),Some([0.,0.75]));
        assert_eq!(exact_contact_window(&r(2,1),&r(3,1),&step,&mut b,&c).unwrap(),None);
        assert!(exact_contact_window(&r(2,3),&r(5,4),&step,&mut b,&c).is_err());
    }

    #[test]
    fn actual_contact_handoff_uses_only_each_signed_law_window_and_shared_work_grant(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let sources=[point([0.,0.,0.]),point([2.,0.,0.]),point([0.,2.,0.]),
            point([0.25,0.25,0.25]),point([0.25,1.25,0.25]),point([1.25,0.25,0.25])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let mut policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let mut lanes=[TimedLaw{law:BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"first-contact-anchor",vertex_anchors:None,anchor_rows:Some([[0.5,0.25,0.25],[0.5,0.25,0.25]])},range:[0.,0.5]},
            TimedLaw{law:BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"second-contact-anchor",vertex_anchors:None,anchor_rows:Some([[0.5,0.125,0.375],[0.5,0.375,0.125]])},range:[0.5,1.]}];
        let verified=pair_with_laws(0,1,&triangles,&sources,&path,0.,&program,&policy,&lanes,None,&mut b,&c).unwrap();
        assert_eq!(verified["state"],"proved");
        assert_eq!(verified["authorizedBoundaryLawWindows"][0]["admittedConstraint"],"first-contact-anchor");
        assert_eq!(verified["authorizedBoundaryLawWindows"][1]["admittedConstraint"],"second-contact-anchor");
        policy["maximumIntervals"]=json!(1);
        let incomplete=pair_with_laws(0,1,&triangles,&sources,&path,0.,&program,&policy,&lanes,None,&mut b,&c).unwrap();
        assert_eq!(incomplete["testedTemporalCells"],1);
        assert_eq!(incomplete["state"],"unresolved");
        policy["maximumIntervals"]=json!(8);
        lanes[1].range[0]=0.75;
        let gap=pair_with_laws(0,1,&triangles,&sources,&path,0.,&program,&policy,&lanes,None,&mut b,&c).unwrap();
        assert_eq!(gap["authorizedBoundaryLawWindows"][1]["admittedConstraint"],Value::Null);
        assert_ne!(gap["state"],"proved");
        lanes[1].range[0]=0.25;
        assert!(pair_with_laws(0,1,&triangles,&sources,&path,0.,&program,&policy,&lanes,None,&mut b,&c).is_err());
    }

    #[test]
    fn directed_oblique_proximity_uses_euclidean_support_even_with_axis_box_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=[[0.,0.,0.],[1.,-1.,0.],[0.,0.,1.]];
        let first=source.map(|p|p.map(Range::exact));
        let peer=source.map(|p|[p[0]+0.2,p[1]+0.2,p[2]]);
        let last=peer.map(|p|[
            Range::interval(p[0]-0.004,p[0]+0.004),Range::interval(p[1]-0.004,p[1]+0.004),Range::exact(p[2])]);
        let proof=projected_clearance(first,last,[1.,1.,0.],0.25,&mut b,&c).unwrap().unwrap();
        assert!(proof>0.25*0.25&&proof<0.08);
        assert!(projected_clearance(first,last,[1.,1.,0.],0.29,&mut b,&c).unwrap().is_none());
        let result=proximity(first,last,0.25,&mut b,&c).unwrap().unwrap();
        assert_eq!(result["state"],"far");
        assert_eq!(result["cause"],"directed-finite-support-projection");
        let near=proximity(first,last,0.3,&mut b,&c).unwrap().unwrap();
        assert_eq!(near["state"],"within-distance");
    }

    #[test]
    fn directed_proximity_finds_an_interior_face_witness_without_accepting_contact(){
        let point=|p:[f64;3]|p.map(Range::exact);
        let a=[[0.4,0.4,0.03],[0.5,0.4,0.03],[0.4,0.5,0.03]].map(point);
        let z=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(point);
        let stop=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let near=proximity(a,z,0.05,&mut b,&stop).unwrap().unwrap();
        assert_eq!(near["state"],"within-distance");
        assert!(near["faceCoordinates"].is_array());
        let far=proximity(a,z,0.01,&mut b,&stop).unwrap().unwrap();
        assert_eq!(far["state"],"far");
    }
    #[test]
    fn thick_shared_edges_do_not_inherit_the_centre_sheet_separation_certificate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]].map(|p|json!({"position":p}));
        let mut triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[1,0,3],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let thin=pair(0,1,&triangles,&source,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(thin["state"],"proved");
        triangles[0].radius=0.125;triangles[1].radius=0.125;
        let thick=pair(0,1,&triangles,&source,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_ne!(thick["state"],"proved");
        assert!(thick["intervals"].as_array().unwrap().iter().all(|cell|cell["topologyPredicate"].is_null()));
    }

    #[test]
    fn directed_moving_axes_distinguish_strict_separation_from_thickness_boundary(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let point=|x,y,z|[Range::exact(x),Range::exact(y),z];
        let first=[point(0.,0.,Range::exact(0.)),point(1.,0.,Range::interval(-0.02,0.02)),
            point(0.,1.,Range::interval(-0.01,0.01))];
        let other=[point(0.,0.,Range::interval(0.5,0.55)),point(1.,0.,Range::interval(0.48,0.57)),
            point(0.,1.,Range::interval(0.44,0.60))];
        let proof=moving_axis(first,other,0.125,&mut b,&c).unwrap().unwrap();
        assert_eq!(proof.index,0);
        assert!(proof.direction[0].low<proof.direction[0].high);
        assert!(proof.signed_lower>proof.thickness_upper);
        let lower=[point(0.,0.,Range::exact(0.)),point(1.,0.,Range::exact(0.)),point(0.,1.,Range::exact(0.))];
        let boundary=[point(0.,0.,Range::exact(0.25)),point(1.,0.,Range::exact(0.25)),point(0.,1.,Range::exact(0.25))];
        assert!(moving_axis(lower,boundary,0.25,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn closest_interior_edge_parameters_are_witnesses_not_plane_intersections(){
        let pair=segment_pair_candidate([-1.,0.,0.],[1.,0.,0.],[0.,-1.,0.03],[0.,1.,0.03]).unwrap();
        assert_eq!(pair,[0.5,0.5]);
        assert!(segment_pair_candidate([-1.,0.,0.],[1.,0.,0.],[-1.,1.,0.],[1.,1.,0.]).is_none());
    }
    #[test]
    fn transverse_interior_crossing_is_not_a_grazing_contact(){
        let point=|p:[f64;3]|p.map(Range::exact);
        let face=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(point);
        let hit=edge_crossing(point([0.5,0.5,-1.]),point([0.5,0.5,1.]),face).unwrap();
        assert!(hit[0].low<=0.5&&hit[0].high>=0.5);
        assert!(edge_crossing(point([0.5,0.5,0.]),point([0.5,0.5,1.]),face).is_none());
        assert!(edge_crossing(point([2.,2.,-1.]),point([2.,2.,1.]),face).is_none());
    }
    #[test]
    fn coplanar_edges_at_a_shared_vertex_are_not_dismissed(){
        let a=[Range::exact(0.),Range::exact(1.)];
        let z=[Range::exact(0.),Range::exact(-1.)];
        assert!(!shared_vertex_only(a,z));
    }
    #[test]
    fn strict_side_on_one_triangle_is_sufficient_and_uncertainty_is_not(){
        let a=[Range::exact(1.),Range::interval(0.5,2.)];
        let z=[Range::exact(0.),Range::interval(-2.,-1.)];
        assert!(shared_vertex_only(a,z));
        assert!(shared_vertex_only(z,a));
        assert!(!shared_vertex_only([Range::interval(-0.1,1.),a[1]],z));
    }
}

#[cfg(test)]
mod planar_contact_tests{
    use super::*;
    #[test]
    fn exact_plane_overlap_is_not_inferred_from_approximately_coplanar_motion(){
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(1<<20,1<<20);
        let plane=|x,y,z|[Range::exact(x),Range::exact(y),z];
        let flat=Range::exact(0.);
        let first=[plane(0.,0.,flat),plane(3.,0.,flat),plane(0.,3.,flat)];
        let interior=[plane(0.5,0.5,flat),plane(2.,0.5,flat),plane(0.5,2.,flat)];
        assert_eq!(coplanar_contact(first,interior,[false;3],None,&mut budget,&cancel).unwrap().unwrap().1,"centroid-in-open-face");
        let moving=interior.map(|[x,y,_]|[x,y,Range::interval(-1e-12,1e-12)]);
        assert!(coplanar_contact(first,moving,[false;3],None,&mut budget,&cancel).unwrap().is_none());
        let adjacent=[plane(0.,0.,flat),plane(3.,0.,flat),plane(0.,-3.,flat)];
        assert!(coplanar_contact(first,adjacent,[false;3],None,&mut budget,&cancel).unwrap().is_none());
    }
}

#[cfg(test)]
mod translated_contact_tests{
    use super::*;
    #[test]
    fn exact_oblique_contact_survives_common_motion_but_not_unrelated_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let point=|[x,y,z]:[f64;3]|json!({"position":[{"op":"add","args":[x,{"op":"coordinate","index":0}]},y,z]});
        let mut sources=[[0.,0.,0.],[2.,0.,2.],[0.,2.,2.],[0.5,0.5,1.],[1.,0.5,1.5],[0.5,1.,1.5]].map(point);
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.,0.],previous_velocity:&[3.,0.],current:&[3.,1.],current_velocity:&[3.,0.],dt:1.,cubic:true};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(result["intervals"][0]["classification"],"proved-coplanar-area-contact");
        assert_eq!(result["intervals"][0]["commonTranslationCancelled"],true);
        assert_eq!(result["intervals"][0]["coplanarContactWitness"]["authorization"],"unresolved");
        assert_eq!(result["state"],"unresolved");
        assert_eq!(result["intervals"][0]["parameter"],json!([0.,1.]));
        sources[3]["position"][0]["args"][1]["index"]=json!(1);
        assert!(translated_local([0,1,2,3,4,5],&sources,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn common_co_rotating_surfaces_are_checked_in_a_proved_invertible_reference(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let phase=json!({"op":"coordinate","index":0});
        let cosine=json!({"op":"cos","args":[phase]});let sine=json!({"op":"sin","args":[phase]});
        let matrix=[[cosine.clone(),json!({"op":"neg","args":[sine]}),json!(0.)],
            [sine,cosine,json!(0.)],[json!(0.),json!(0.),json!(1.)]];
        let emit=|point:[f64;3],matrix:&[[Value;3];3]|{
            let world=matrix.iter().map(|row|{
                let mut args=row.iter().zip(point).map(|(entry,coord)|
                    json!({"op":"mul","args":[entry,{"op":"add","args":[{"op":"constant","value":coord}]}]})).collect::<Vec<_>>();
                args.push(json!({"op":"time"}));json!({"op":"add","args":args})
            }).collect::<Vec<_>>();json!({"position":world})
        };
        let local=[[0.,0.,0.],[2.,0.,2.],[0.,2.,2.],[0.25,0.25,0.5],[0.25,0.75,1.],[0.75,0.25,1.]];
        let mut sources=local.map(|v|emit(v,&matrix));
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.35],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"existing-normal-law",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        let proof=&result["intervals"][0];
        assert_eq!(proof["parameter"],json!([0.,1.]));
        assert_eq!(proof["classification"],"proved-admitted-opposed-zero-thickness-contact");
        assert_eq!(proof["coplanarContactWitness"]["planeAxisFrame"],"proved-common-affine-reference");
        assert_eq!(proof["coplanarContactWitness"]["continuousLoadTransferProved"],false);
        assert!(proof["commonAffineDeterminantBound"][0].as_f64().unwrap()>0.);
        sources[3]["position"][0]["args"][3]=json!(0.);
        assert!(common_affine([0,1,2,3,4,5],&sources,&mut b,&c).unwrap().is_none());
        let mut singular=matrix;
        singular[2][2]=json!(0.);
        let sources=local.map(|v|emit(v,&singular));
        let frame=common_affine([0,1,2,3,4,5],&sources,&mut b,&c).unwrap().unwrap();
        assert!(nonsingular(&frame.matrix,&path,0.,Range::interval(0.,1.),&program,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn shared_nonisometric_motion_uses_a_bounded_world_metric_not_the_reference_distance(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let q=json!({"op":"coordinate","index":1});
        let matrix=[[json!(1.),json!(0.),json!(0.)],[json!(0.),json!(1.),json!(0.)],[json!(0.),json!(0.),q]];
        let emit=|point:[f64;3]|{
            json!({"position":matrix.iter().map(|row|{
                let mut args=row.iter().zip(point).map(|(entry,coord)|json!({"op":"mul","args":[entry,coord]})).collect::<Vec<_>>();
                args.push(json!({"op":"coordinate","index":0}));json!({"op":"add","args":args})
            }).collect::<Vec<_>>()})
        };
        let sources=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,0.3],[1.,0.,0.3],[0.,1.,0.3]].map(emit);
        let pair_geometry=[Triangle{vertices:[0,1,2],radius:0.1,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.1,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.,1.],previous_velocity:&[0.;2],current:&[20.,1.25],current_velocity:&[0.;2],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.4});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let checked=pair(0,1,&pair_geometry,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(checked["state"],"proved");
        let proof=&checked["intervals"][0]["commonAffineSweptMetric"];
        assert!(proof["worldMinimumDistanceSquaredEnclosure"][0].as_f64().unwrap()>0.04);
        assert!(proof["worldMinimumDistanceSquaredEnclosure"][1].as_f64().unwrap()<0.16);
        assert_eq!(proof["contactForceOrEqualityProved"],false);
        let compressed=Path{previous:&[0.,0.4],previous_velocity:&[0.;2],current:&[20.,0.5],current_velocity:&[0.;2],dt:1.,cubic:false};
        let checked=pair(0,1,&pair_geometry,&sources,&compressed,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_ne!(checked["state"],"proved");
    }

    #[test]
    fn exact_oblique_slide_requires_the_same_normal_plane_for_the_full_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let point=|[x,y,z]:[f64;3],moving:bool|{
            let motion=|v|if moving{json!({"op":"add","args":[v,{"op":"coordinate","index":0}]})}else{json!(v)};
            json!({"position":[motion(x),json!(y),motion(z)]})
        };
        let mut sources=[point([0.,0.,0.],false),point([2.,0.,2.],false),point([0.,2.,2.],false),
            point([0.25,0.25,0.5],true),point([0.75,0.25,1.],true),point([0.25,0.75,1.],true)];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.0625],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let pair_result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(pair_result["intervals"][0]["classification"],"proved-coplanar-area-contact");
        assert_eq!(pair_result["intervals"][0]["coplanarContactWitness"]["exactCommonAffinePlane"],true);
        assert_eq!(pair_result["intervals"][0]["coplanarContactWitness"]["authorization"],"unresolved");
        sources[3]["position"][2]=json!(0.5);
        assert!(independently_common_plane([0,1,2,3,4,5],&sources,12,&mut b,&c).unwrap().is_none());
    }


    #[test]
    fn exact_oblique_plane_survives_two_independent_tangential_deformations(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let x=json!({"op":"coordinate","index":0});
        let y=json!({"op":"sin","args":[{"op":"coordinate","index":1}]});
        let term=|v:&Value,f:f64|json!({"op":"mul","args":[f,v]});
        let point=|[a,d,e]:[f64;3],s,t|json!({"position":[
            {"op":"add","args":[a,term(&x,s)]},
            {"op":"add","args":[d,term(&y,t)]},
            {"op":"add","args":[e,term(&x,s),term(&y,t)]}
        ]});
        let mut sources=[point([0.,0.,0.],0.,0.),point([2.,0.,2.],0.,0.),point([0.,2.,2.],0.,0.),
            point([0.25,0.25,0.5],1.,1.),point([0.25,0.75,1.],0.5,1.),point([0.75,0.25,1.],1.,0.5)];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.,0.],previous_velocity:&[0.,0.],current:&[0.03125,0.03125],
            current_velocity:&[0.,0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"existing-normal-law",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["intervals"][0]["parameter"],json!([0.,1.]));
        assert_eq!(result["intervals"][0]["coplanarContactWitness"]["exactCommonAffinePlane"],true);
        sources[3]["position"][2]["args"][2]["args"][0]=json!(1.125);
        assert!(independently_common_plane([0,1,2,3,4,5],&sources,12,&mut b,&c).unwrap().is_none());
        assert_eq!(exact_sum(1.,f64::EPSILON/2.),None);
    }

    #[test]
    fn exact_moving_collinear_edges_require_opposite_face_domains_and_real_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3],moving:bool|{
            let x=if moving{json!({"op":"add","args":[x,{"op":"coordinate","index":0}]})}else{json!(x)};
            json!({"position":[x,y,z]})
        };
        let mut sources=[point([0.,0.,0.],false),point([2.,0.,0.],false),point([0.,1.,0.],false),
            point([0.25,0.,0.],true),point([1.25,0.,0.],true),point([0.25,-1.,0.],true)];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.25],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let allowed=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-bound-edge",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(allowed["state"],"proved");
        assert_eq!(allowed["intervals"][0]["classification"],"proved-admitted-moving-edge-contact");
        assert_eq!(allowed["intervals"][0]["parameter"],json!([0.,1.]));
        assert!(allowed["intervals"][0]["movingBoundaryContact"]["positiveProjectedOverlapLower"].as_f64().unwrap()>0.);
        let denied=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(denied["state"],"unresolved");
        sources[3]["position"][1]=json!({"op":"coordinate","index":0});
        assert!(invariant_line([0,1,3,4],&sources,12,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn exact_collinear_endpoint_support_is_not_positive_width_or_an_unrelated_anchor(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3]|json!({"position":[{"op":"add","args":[x,{"op":"coordinate","index":0}]},y,z]});
        let mut sources=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],
            [1.,0.,0.],[2.,0.,0.],[2.,-1.,0.]].map(point);
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let weights=[[0.,1.,0.],[1.,0.,0.]];
        assert!(anchored_edge_contact::coincident_weights(&triangles[0],&triangles[1],weights,&sources,12,&mut b,&c).unwrap());
        let a=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]].map(|v|v.map(Range::exact));
        let z=[[1.,0.,0.],[2.,0.,0.],[2.,-1.,0.]].map(|v|v.map(Range::exact));
        assert_eq!(supported_edge_contact(a,z,0,0,0,false,&mut b,&c).unwrap(),None);
        assert_eq!(supported_edge_contact(a,z,0,0,0,true,&mut b,&c).unwrap(),Some(0.));
        assert!(!anchored_edge_contact::coincident_weights(&triangles[0],&triangles[1],[[1.,0.,0.],[1.,0.,0.]],&sources,12,&mut b,&c).unwrap());
        sources[3]["position"][0]=json!({"op":"add","args":[1.,{"op":"mul","args":[2.,{"op":"coordinate","index":0}]}]});
        assert!(!anchored_edge_contact::coincident_weights(&triangles[0],&triangles[1],weights,&sources,12,&mut b,&c).unwrap());
        let same_side=[[1.,0.,0.],[2.,0.,0.],[2.,1.,0.]].map(|v|v.map(Range::exact));
        assert_eq!(supported_edge_contact(a,same_side,0,0,0,true,&mut b,&c).unwrap(),None);
    }

    #[test]
    fn two_independently_moving_crossed_edges_only_meet_at_their_exact_bound_material_point(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let rotating=|y,sign|json!({"position":[0.,y,{"op":"mul","args":[sign,{"op":"coordinate","index":0}]}]});
        let mut sources=[point([-1.,0.,0.]),point([1.,0.,0.]),point([0.,0.,-1.]),
            rotating(-1.,-1.),rotating(1.,1.),point([0.,0.,1.])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.125],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-finite-edge-roots",vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        let row=&result["intervals"][0];
        assert_eq!(row["parameter"],json!([0.,1.]));
        assert_eq!(row["classification"],"proved-admitted-unique-moving-edge-crossing-contact");
        assert_eq!(row["movingAnchoredEdgeContact"]["firstEdge"],json!([0,1]));
        let denied=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert!(denied["intervals"].as_array().unwrap().iter().all(|v|v["movingAnchoredEdgeContact"].is_null()));
        sources[3]["position"][2]["args"][0]=json!(-0.5);
        let wrong=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(wrong["intervals"].as_array().unwrap().iter().all(|v|v["movingAnchoredEdgeContact"].is_null()));
        sources[3]=rotating(-1.,-1.);sources[2]=point([0.,0.,1.5]);
        let same_side=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(same_side["intervals"].as_array().unwrap().iter().all(|v|v["movingAnchoredEdgeContact"].is_null()));
    }

    #[test]
    fn independently_bound_frictionless_edges_slide_without_claiming_a_fixed_material_point(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let moving=|y,z|json!({"position":[{"op":"coordinate","index":0},y,z]});
        let mut sources=[point([-1.,0.,0.]),point([1.,0.,0.]),point([0.,0.,1.]),
            moving(-0.5,0.),moving(0.5,0.),moving(0.,-1.)];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.25],current:&[0.25],current_velocity:&[0.25],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":16,"maximumDepth":5,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":128,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:Some(SlidingNormal{direction:[0.,0.,1.],signed_fixed_cross:false,coulomb:false,prescribed_axial:false,deforming:false,authored_pair_reversed:false}),id:"independent-frictionless-edge-plane",
            vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        let record=&result["intervals"][0];
        assert_eq!(record["classification"],"proved-admitted-normal-only-finite-sliding-edge-contact");
        assert_eq!(record["parameter"],json!([0.,1.]));
        let contact=&record["normalOnlySlidingEdgeContact"];
        assert_eq!(contact["tangentialImpulseAuthorized"],false);
        assert_eq!(contact["continuousLoadTransferProved"],false);
        assert!(contact["materialEdgeParameterEnclosures"][0][1].as_f64().unwrap()>=0.625);
        let unauthorized=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,
            Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,..law}),&mut b,&c).unwrap();
        assert!(unauthorized["intervals"].as_array().unwrap().iter().all(|row|row["normalOnlySlidingEdgeContact"].is_null()));
        // Identical start pose, but a later normal displacement cannot
        // inherit the proof from matching anchors at the initial instant.
        sources[4]["position"][2]=json!({"op":"coordinate","index":0});
        let outside=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(outside["intervals"].as_array().unwrap().iter().all(|row|row["normalOnlySlidingEdgeContact"].is_null()));
    }

    #[test]
    fn skew_thickness_contact_requires_the_actual_closest_material_anchors_and_detects_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let sources=[point([-1.,0.,0.]),point([1.,0.,0.]),point([0.,0.,-1.]),
            point([0.,-1.,0.25]),point([0.,1.,0.25]),point([0.,0.,1.])];
        let mut triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.125});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-skew-thick-contact",vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        let row=&proof["intervals"][0];
        assert_eq!(row["classification"],"proved-admitted-thickness-boundary-contact");
        assert_eq!(row["exactFiniteEnvelope"]["nearestFeature"],"edge-edge");
        assert_eq!(row["surfaceProximity"]["state"],"far");
        let bad=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,anchor_rows:Some([[1.,0.,0.],[0.5,0.5,0.]]),..law};
        let wrong=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(bad),&mut b,&c).unwrap();
        assert_eq!(wrong["state"],"unresolved");
        triangles[0].radius=0.25;
        let overlap=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(overlap["state"],"violating");
        assert_eq!(overlap["intervals"][0]["classification"],"proved-thickness-envelope-overlap");
    }

    #[test]
    fn exact_skew_thick_anchored_contact_survives_actual_common_rotation_not_an_arbitrary_affine(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let x=json!({"op":"coordinate","index":0});
        let sine=json!({"op":"sin","args":[x]});let cosine=json!({"op":"cos","args":[x]});
        let matrix=[[cosine.clone(),json!({"op":"neg","args":[sine]}),json!(0.)],
            [sine,cosine,json!(0.)],[json!(0.),json!(0.),json!(1.)]];
        let emit=|point:[f64;3],matrix:&[[Value;3];3]|json!({"position":matrix.iter().map(|row|{
            let mut terms=row.iter().zip(point).map(|(coefficient,value)|json!({"op":"mul","args":[coefficient,value]})).collect::<Vec<_>>();
            terms.push(json!(0.));json!({"op":"add","args":terms})
        }).collect::<Vec<_>>()});
        let local=[[-1.,0.,0.],[1.,0.,0.],[0.,0.,-1.],[0.,-1.,0.25],[0.,1.,0.25],[0.,0.,1.]];
        let sources=local.map(|v|emit(v,&matrix));
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[1.],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":300,"maximumExpressionDepth":20});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-rotating-skew-thick",vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        let row=&proof["intervals"][0];
        assert_eq!(row["commonExactMetricReference"],true);
        assert_eq!(row["exactFiniteEnvelope"]["frame"],"exact-source-common-orthogonal-transform");
        let mut scaled=matrix;scaled[2][2]=json!(2.);
        let stretched=local.map(|v|emit(v,&scaled));
        let proof=pair(0,1,&triangles,&stretched,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(proof["intervals"].as_array().unwrap().iter().all(|row|row["commonExactMetricReference"]==false));
    }
    #[test]
    fn exact_harmonic_moving_corner_contact_binds_only_the_signed_finite_support(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let phase=json!({"op":"coordinate","index":0});
        let mut sources=[point([0.,0.,0.]),point([-1.,-1.,0.]),point([-1.,0.,-1.]),
            json!({"position":[{"op":"mul","args":[0.25,{"op":"cos","args":[phase]}]},
                {"op":"mul","args":[0.25,{"op":"sin","args":[phase]}]},0.]}),
            point([1.,0.15,0.4]),point([1.,0.35,-0.4])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.2],current_velocity:&[0.2],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":32,"maximumDepth":6,"minimumParameterWidth":0.001,"contactObservationMetres":0.2});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-rotating-thickness-boundary",vertex_anchors:Some((0,3)),anchor_rows:Some([[1.,0.,0.];2])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        for row in proof["intervals"].as_array().unwrap(){
            assert_eq!(row["exactRotatingAnchorEnvelope"]["gapVersusExactThicknessSum"],"equal");
            assert_eq!(row["exactRotatingAnchorEnvelope"]["admittedConstraint"],law.id);
            assert_eq!(row["surfaceProximity"]["state"],"far");
        }
        let denied=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert!(denied["intervals"].as_array().unwrap().iter().all(|row|row["exactRotatingAnchorEnvelope"].is_null()));
        sources[3]["position"][1]["args"][0]=json!(0.125);
        let changed=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(changed["intervals"].as_array().unwrap().iter().all(|row|row["exactRotatingAnchorEnvelope"].is_null()));
    }

    #[test]
    fn exact_normalized_nonlinear_gap_does_not_require_a_common_rigid_scene_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let q=json!({"op":"coordinate","index":0});
        let nonlinear=json!({"op":"mul","args":[q,q]});
        let directions=[json!(1.),q,nonlinear];
        let norm=json!({"op":"sqrt","args":[{"op":"add","args":directions.iter().map(|d|
            json!({"op":"mul","args":[d,d]})).collect::<Vec<_>>()}]});
        let scaled=directions.iter().map(|d|json!({"op":"mul","args":[0.25,{"op":"div","args":[d,norm]}]})).collect::<Vec<_>>();
        let mut sources=[point([0.,0.,0.]),point([-1.,-1.,0.]),point([-1.,0.,-1.]),
            json!({"position":scaled}),point([1.,0.15,0.4]),point([1.,0.35,-0.4])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.125],current:&[0.125],current_velocity:&[0.125],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":32,"maximumDepth":6,"minimumParameterWidth":0.001,"contactObservationMetres":0.2});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-arbitrary-normalized-thickness-support",vertex_anchors:Some((0,3)),anchor_rows:Some([[1.,0.,0.];2])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        for row in proof["intervals"].as_array().unwrap(){
            assert_eq!(row["exactNormalizedAnchorEnvelope"]["admittedConstraint"],law.id);
            assert_eq!(row["exactNormalizedAnchorEnvelope"]["absoluteSourceGapMetres"],0.25);
            assert_eq!(row["surfaceProximity"]["state"],"far");
        }
        let mut grazes=sources.clone();
        let phase=json!({"op":"coordinate","index":0});
        for axis in 0..3{
            grazes[3]["position"][axis]["args"][0]=json!({"op":"add","args":[0.25,{"op":"mul","args":[phase,phase]}]});
        }
        let admitted=pair(0,1,&triangles,&grazes,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(admitted["state"],"proved");
        let records=admitted["intervals"].as_array().unwrap();
        assert_eq!(records[0]["classification"],"proved-admitted-source-gap-nonpenetration-contact-possible");
        assert_eq!(records[0]["exactNormalizedAnchorEnvelope"]["gapVersusExactThicknessSum"],"at-least");
        assert!(records[0]["exactNormalizedAnchorEnvelope"]["absoluteSourceGapMetres"].is_null());
        assert_eq!(records[0]["independentSignedGapGrazingOccurrence"]["state"],"exact-retained-endpoint-grazing");
        let margin=json!({"op":"sub","args":[phase,0.0625]});
        for axis in 0..3{
            grazes[3]["position"][axis]["args"][0]["args"][1]=json!({"op":"mul","args":[margin,margin]});
        }
        let inside=pair(0,1,&triangles,&grazes,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        let event=&inside["intervals"][0]["independentSignedGapGrazingOccurrence"];
        assert_eq!(event["state"],"unique-grazing-from-opposite-signed-source-margin");
        let bracket=event["parameterEnclosure"].as_array().unwrap();
        let (lo,hi)=(bracket[0].as_f64().unwrap(),bracket[1].as_f64().unwrap());
        assert!(lo<=0.5&&hi>=0.5&&hi-lo<0.002);
        for axis in 0..3{grazes[3]["position"][axis]["args"][0]["args"][0]=json!(0.125);}
        let penetration=pair(0,1,&triangles,&grazes,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_ne!(penetration["state"],"proved");
        sources[3]["position"][1]["args"][1]["args"][1]=json!(1.);
        let invalid=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(invalid["intervals"].as_array().unwrap().iter().all(|row|row["exactNormalizedAnchorEnvelope"].is_null()));
    }

    #[test]
    fn normalized_nonharmonic_edge_anchors_keep_their_actual_symbolic_support_planes(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let q=json!({"op":"coordinate","index":0});
        let norm=json!({"op":"sqrt","args":[{"op":"add","args":[{"op":"mul","args":[1.,1.]},
            {"op":"mul","args":[q,q]},0.]}]});
        let normalized=|component:Value|json!({"op":"mul","args":[0.25,{"op":"div","args":[component,norm]}]});
        let endpoint=|s:f64|json!({"position":[
            {"op":"add","args":[normalized(json!(1.)),{"op":"mul","args":[-s,q]}]},
            {"op":"add","args":[normalized(q.clone()),s]},0.]});
        let mut sources=[point([0.,0.,-0.5]),point([0.,0.,0.5]),point([-1.,-1.,0.]),
            endpoint(-0.5),endpoint(0.5),point([1.,0.2,0.4])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.125],current:&[0.125],current_velocity:&[0.125],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":32,"maximumDepth":6,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-normalized-nonharmonic-edge",vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        for row in proof["intervals"].as_array().unwrap(){
            let witness=&row["exactNormalizedAnchorEnvelope"];
            assert_eq!(witness["signedCornerIncidence"],Value::Null);
            assert_eq!(witness["exactOutwardPlaneVertices"],json!([[true,true,false],[true,true,false]]));
            assert_eq!(witness["admittedConstraint"],law.id);
        }
        // Keep both enrolled anchor centres unchanged yet alter the
        // actual support plane of the second material edge.
        sources[3]["position"][0]["args"][1]["args"][0]=json!(0.75);
        sources[4]["position"][0]["args"][1]["args"][0]=json!(-0.75);
        let invalid=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(invalid["intervals"].as_array().unwrap().iter().all(|row|row["exactNormalizedAnchorEnvelope"].is_null()));
    }

    #[test]
    fn exact_harmonic_edge_interiors_keep_independent_finite_support_as_the_normal_rotates(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let phase=json!({"op":"coordinate","index":0});
        let term=|op:&str,k:f64|json!({"op":"mul","args":[k,{"op":op,"args":[phase]}]});
        let endpoint=|sign:f64|json!({"position":[
            {"op":"add","args":[term("cos",0.25),term("sin",-0.5*sign)]},
            {"op":"add","args":[term("sin",0.25),term("cos",0.5*sign)]},0.]});
        let mut sources=[point([0.,0.,-0.5]),point([0.,0.,0.5]),point([-1.,-1.,0.]),
            endpoint(-1.),endpoint(1.),point([1.,0.2,0.4])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.125],current:&[0.125],current_velocity:&[0.125],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":32,"maximumDepth":6,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let weights=[[0.5,0.5,0.];2];
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-rotating-skew-spanning-interiors",vertex_anchors:None,anchor_rows:Some(weights)};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        for row in proof["intervals"].as_array().unwrap(){
            let witness=&row["exactRotatingAnchorEnvelope"];
            assert_eq!(witness["signedCornerIncidence"],Value::Null);
            assert_eq!(witness["signedMaterialBarycentric"],json!(weights));
            assert_eq!(witness["exactOutwardPlaneVertices"],json!([[true,true,false],[true,true,false]]));
            assert_eq!(witness["admittedConstraint"],law.id);
        }
        let unbound=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert!(unbound["intervals"].as_array().unwrap().iter().all(|row|row["exactRotatingAnchorEnvelope"].is_null()));
        sources[4]["position"][1]["args"][1]["args"][0]=json!(0.75);
        let perturbed=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(perturbed["intervals"].as_array().unwrap().iter().all(|row|row["exactRotatingAnchorEnvelope"].is_null()));
    }

    #[test]
    fn thick_independently_deforming_edges_need_exact_material_offset_and_outward_halfspaces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let q=json!({"op":"coordinate","index":0});
        let mut sources=[point([-1.,0.,0.]),point([1.,0.,0.]),json!({"position":[0.,0.,{"op":"sub","args":[-1.,q]}]}),
            point([0.,-1.,0.25]),point([0.,1.,0.25]),json!({"position":[0.,0.,{"op":"add","args":[1.,q]}]})];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.125],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-thick-moving-edge-offset",vertex_anchors:None,anchor_rows:Some([[0.5,0.5,0.];2])};
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["intervals"][0]["classification"],"proved-admitted-thickness-boundary-contact");
        assert_eq!(result["intervals"][0]["exactMovingAnchorEnvelope"]["exactMaterialAnchorOffsetMetres"],json!([0.,0.,0.25]));
        sources[2]["position"][2]["args"][0]=json!(1.);
        let invalid=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert!(invalid["intervals"].as_array().unwrap().iter().all(|row|row["exactMovingAnchorEnvelope"].is_null()));
    }

    #[test]
    fn exact_persistent_point_requires_two_surfaces_and_an_admitted_law(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let moving=json!({"position":[{"op":"coordinate","index":0},0.,0.]});
        let mut sources=[moving.clone(),point([2.,1.,0.]),point([2.,-1.,0.]),
            moving,point([-2.,0.,1.]),point([-2.,0.,-1.])];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.25],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let allowed=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-bound-point",vertex_anchors:Some((0,0)),anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(allowed["state"],"proved");
        assert_eq!(allowed["intervals"][0]["classification"],"proved-admitted-isolated-point-contact");
        assert_eq!(allowed["intervals"][0]["parameter"],json!([0.,1.]));
        assert_eq!(allowed["intervals"][0]["isolatedPointContact"]["continuousLoadTransferProved"],false);
        let denied=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(denied["state"],"unresolved");
        let wrong=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,
            Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"law-on-other-anchors",vertex_anchors:Some((1,1)),anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(wrong["state"],"unresolved");
        assert_eq!(exact_vertex_anchor(&json!([0.,1.,0.])),Some(1));
        assert_eq!(exact_vertex_anchor(&json!([0.,1.,1e-14])),None);
        sources[3]["position"][0]=json!({"op":"mul","args":[2.,{"op":"coordinate","index":0}]});
        let different=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-bound-point",vertex_anchors:Some((0,0)),anchor_rows:None}),&mut b,&c).unwrap();
        assert!(different["intervals"].as_array().unwrap().iter().all(|cell|cell["isolatedPointContact"].is_null()));
    }

    #[test]
    fn exact_point_inside_a_moving_target_face_is_not_a_transverse_crossing(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3]|json!({"position":[x,y,z]});
        let q=json!({"op":"coordinate","index":0});
        let half=json!({"op":"mul","args":[0.5,q]});
        let mut sources=[json!({"position":[{"op":"add","args":[0.5,half]},1.,half]}),
            point([0.,1.,1.]),point([1.,1.5,1.]),
            point([0.,0.,0.]),point([2.,0.,0.]),json!({"position":[q,2.,q]})];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.125],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":16,"maximumDepth":5,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let law=BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-vertex-face",vertex_anchors:None,anchor_rows:Some([[1.,0.,0.],[0.25,0.25,0.5]])};
        let proof=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(law),&mut b,&c).unwrap();
        assert_eq!(proof["state"],"proved");
        assert_eq!(proof["intervals"][0]["classification"],"proved-admitted-moving-vertex-open-face-contact");
        assert_eq!(proof["intervals"][0]["parameter"],json!([0.,1.]));
        let unsigned=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_ne!(unsigned["state"],"proved");
        sources[0]["position"][2]["args"][0]=json!(0.625);
        assert!(!invariant_vertex_face([0,3,4,5],[0.25,0.25,0.5],&sources,12,&mut b,&c).unwrap());
    }

    #[test]
    fn only_a_proved_bounded_joined_thickness_collar_exempts_native_hinge_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut sources=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,-1.,0.3]].map(|position|json!({"position":position}));
        let triangles=[Triangle{vertices:[0,1,2],radius:0.05,bounds:Bounds::empty()},
            Triangle{vertices:[1,0,3],radius:0.05,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let supported=pair_with_join(0,1,&triangles,&sources,&path,0.,&program,&policy,None,Some(0.25),&mut b,&c).unwrap();
        assert_eq!(supported["state"],"proved");
        let proof=&supported["intervals"][0]["joinedThicknessCollar"];
        assert!(proof["outsideCollarSignedGapLower"].as_f64().unwrap()>proof["thicknessProjectionUpper"].as_f64().unwrap());
        for admitted in [None,Some(0.05)]{
            let result=pair_with_join(0,1,&triangles,&sources,&path,0.,&program,&policy,None,admitted,&mut b,&c).unwrap();
            assert_ne!(result["state"],"proved");
        }
        sources[3]["position"]=json!([0.,1.,0.]);
        let folded=pair_with_join(0,1,&triangles,&sources,&path,0.,&program,&policy,None,Some(0.25),&mut b,&c).unwrap();
        assert_ne!(folded["state"],"proved");
    }

    #[test]
    fn moving_parallel_projected_edge_crossings_need_no_centroid_or_vertex_inclusion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[-2.,0.,0.],[2.,0.,0.],[-2.,0.3,0.]];
        let z=[[-0.1,-2.,0.25],[-0.1,2.,0.25],[0.2,-2.,0.25]];
        let baseline=crate::native_geometry::parallel_envelope(a,z,[0.125,0.125],Some(0.3),&mut b,&c).unwrap().unwrap();
        assert!(!baseline.projected_open_area); // the older exact centroid witness deliberately abstains
        let a=a.map(|p|p.map(Range::exact));
        let crossing=z.map(|[x,y,z]|[Range::interval(x-0.002,x+0.002),Range::exact(y),Range::exact(z)]);
        assert!(opposed_projected_area(a,crossing,&mut b,&c).unwrap());
        let normal=|p:[Point;3]|cross(subtract(p[1],p[0]),subtract(p[2],p[0]));
        assert!(projected_sat_overlap(a,crossing,normal(a),normal(crossing),&mut b,&c).unwrap());
        let disjoint=z.map(|[x,y,z]|[Range::interval(x+3.,x+3.01),Range::exact(y),Range::exact(z)]);
        assert!(!opposed_projected_area(a,disjoint,&mut b,&c).unwrap());
        assert!(!projected_sat_overlap(a,disjoint,normal(a),normal(disjoint),&mut b,&c).unwrap());
    }

    #[test]
    fn tangent_projection_can_activate_a_previously_unattained_parallel_plane_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[0.,0.,0.],[3.,0.,0.],[0.,3.,0.]];
        let z=[[4.,0.25,0.25],[4.,0.75,0.25],[4.5,0.25,0.25]];
        let mut band=crate::native_geometry::parallel_envelope(a,z,[0.125,0.125],Some(0.3),&mut b,&c).unwrap().unwrap();
        assert_eq!(band.metric_threshold,None);
        let fixed=a.map(|p|p.map(Range::exact));
        let moved=z.map(|[x,y,z]|[Range::interval(x-3.75,x-3.70),Range::exact(y),Range::exact(z)]);
        assert!(opposed_projected_area(fixed,moved,&mut b,&c).unwrap());
        band.set_projected_overlap(true);
        assert_eq!(band.metric_threshold,Some(Ordering::Less));
        band.set_projected_overlap(false);
        assert_eq!(band.metric_threshold,None);
    }

    #[test]
    fn tangent_sliding_thick_contact_checks_current_finite_faces_not_base_projection(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3],moving:bool|{
            let x=if moving{json!({"op":"add","args":[x,{"op":"coordinate","index":0}]})}else{json!(x)};
            json!({"position":[x,y,z]})
        };
        let mut sources=[point([0.,0.,0.],false),point([3.,0.,0.],false),point([0.,3.,0.],false),
            point([0.25,0.25,0.25],true),point([0.25,1.,0.25],true),point([1.,0.25,0.25],true)];
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.03125],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let result=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-normal-law",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(result["state"],"proved");
        assert_eq!(result["intervals"][0]["parameter"],json!([0.,1.]));
        assert_eq!(result["intervals"][0]["parallelThicknessEnvelope"]["scope"],
            "invariant normal gap plus directed finite overlap for moving tangential parallel centre sheets");
        sources[3]["position"][2]=json!({"op":"add","args":[0.25,{"op":"coordinate","index":0}]});
        assert!(invariant_parallel_basis([0,1,2,3,4,5],&sources,12,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn exact_co_translated_thickness_band_needs_gap_overlap_orientation_and_authority(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|[x,y,z]:[f64;3]|json!({"position":[{"op":"add","args":[x,{"op":"coordinate","index":0}]},y,z]});
        let mut sources=[[0.,0.,0.],[3.,0.,0.],[0.,3.,0.],[0.25,0.25,0.25],[0.25,1.,0.25],[1.,0.25,0.25]].map(point);
        let triangles=[Triangle{vertices:[0,1,2],radius:0.125,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.125,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.35],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001,"contactObservationMetres":0.});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let unresolved=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(unresolved["state"],"unresolved");
        assert_eq!(unresolved["intervals"][0]["classification"],"proved-unadmitted-thickness-boundary-contact");
        let supported=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-normal-law",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(supported["state"],"proved");
        let proof=&supported["intervals"][0];
        assert_eq!(proof["parameter"],json!([0.,1.]));
        assert_eq!(proof["classification"],"proved-admitted-thickness-boundary-contact");
        assert_eq!(proof["surfaceProximity"]["state"],"far"); // zero centre-sheet threshold
        assert_eq!(proof["parallelThicknessEnvelope"]["continuousLoadTransferProved"],false);
        for vertex in &mut sources[3..]{vertex["position"][2]=json!(0.1875);}
        let overlap=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"signed-normal-law",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(overlap["state"],"violating");
        assert_eq!(overlap["intervals"][0]["classification"],"proved-thickness-envelope-overlap");
    }

    #[test]
    fn only_authorized_opposed_zero_thickness_face_pairs_are_admitted(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let point=|p:[f64;3]|json!({"position":p});
        let sources=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[0.25,0.25,0.],[0.25,0.75,0.],[0.75,0.25,0.]].map(point);
        let mut triangles=[Triangle{vertices:[0,1,2],radius:0.,bounds:Bounds::empty()},
            Triangle{vertices:[3,4,5],radius:0.,bounds:Bounds::empty()}];
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let policy=json!({"maximumIntervals":8,"maximumDepth":4,"minimumParameterWidth":0.001});
        let program=json!({"maximumExpressionNodes":100,"maximumExpressionDepth":12});
        let denied=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,None,&mut b,&c).unwrap();
        assert_eq!(denied["state"],"unresolved");
        let admitted=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"authorized-cloth-contact",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(admitted["state"],"proved");
        assert_eq!(admitted["intervals"][0]["classification"],"proved-admitted-opposed-zero-thickness-contact");
        assert_eq!(admitted["intervals"][0]["coplanarContactWitness"]["continuousLoadTransferProved"],false);
        triangles[1].vertices=[3,5,4];
        let same_orientation=pair(0,1,&triangles,&sources,&path,0.,&program,&policy,Some(BoundaryLaw{measured_terminal_material:false,moving_cartesian_face:None,transition_endpoint:None,impact_rotation_chart:None,passive_rotating_departure:false,rotating_deforming_bearing:None,moving_edge_event:None,ordered_second_face:None,frictionless_finite_patch:false,prescribed_friction_patch:false,sliding_normal:None,id:"authorized-cloth-contact",vertex_anchors:None,anchor_rows:None}),&mut b,&c).unwrap();
        assert_eq!(same_orientation["state"],"unresolved");
    }

}
