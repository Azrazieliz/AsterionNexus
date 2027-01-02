//! Generic bounded geometry. Source triangle identities and all artistic or
//! physical policy remain in the file-owned program.
//!
//! The BVH uses outward-rounded slabs only to reject definitely disjoint
//! bounds. Triangle membership, distance order, interval admission, and equal
//! distance ties use exact integers for the supplied finite binary64 values.
//! Returned coordinates are rounded to binary64 with directed enclosing bounds;
//! this does not assert that measured input geometry is exact physical truth.
use crate::{owned_inference::Budget,Result};
use num_bigint::{BigInt,Sign};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::BTreeMap,sync::atomic::AtomicBool};
#[path="native_geometry_exact_planes.rs"]mod exact_planes;
pub(crate) use exact_planes::{RationalVertex,RationalPlane,exact_calibrated_mass_tensor};
#[path="native_geometry_predicates.rs"]mod predicates;
#[path="native_geometry_planar_chart.rs"]mod planar_chart;
#[path="native_geometry_clearance.rs"]mod clearance;
pub(crate) use planar_chart::exact_planar_chart_segment;
pub use predicates::{orientation_2d,orientation_3d,midpoint_with_error,distance_upper_add};
pub(crate) use predicates::singleton_transverse_contact;
pub(crate) use predicates::exact_edge_interpolant;
pub(crate) use predicates::EdgeFraction;
pub(crate) use predicates::{shell_orientation,exact_normal_alignment,exact_measured_ray_enclosure,exact_triangle_weights,planar_inverse_maps_agree,planar_material_weights};
pub(crate) use predicates::{affine_common_plane,common_line_axis,common_plane_shift,exact_affine_enclosure,exact_barycentric_point,exact_metric_plane_crossing,exact_planar_partition,exact_triangle_envelopes,exact_point_radius_order,metric_plane_side,exact_radius_distance_order,parallel_envelope,planar_midpoint_domain,singleton_boundary_contact};

pub type Point=[f64;3];
pub type Triangle=[Point;3];
const INTEGER_BITS:u64=16_384;
// The maximum expression above has fewer than 100 simultaneous bounded
// integers. This source policy also reserves multiplication/division scratch.
// Actual allocator/ABI peak remains a later empirical resource gate.
const EXACT_SCRATCH:u64=2<<20;

#[derive(Clone,Copy,Debug)]
pub struct Ray{pub origin:Point,pub direction:Point}
#[derive(Clone,Copy,Debug)]
pub struct Interval{pub minimum:f64,pub maximum:f64,pub include_minimum:bool,pub include_maximum:bool}
impl Interval{
    pub fn closed(minimum:f64,maximum:f64)->Self{Self{minimum,maximum,include_minimum:true,include_maximum:true}}
    pub fn open(minimum:f64,maximum:f64)->Self{Self{minimum,maximum,include_minimum:false,include_maximum:false}}
    fn validate(self)->Result<()>{if self.minimum.is_nan()||self.maximum.is_nan()||self.minimum>self.maximum||self.minimum==f64::INFINITY||self.maximum==f64::NEG_INFINITY{
        return Err("E_RANGE: geometry ray parameter interval".into());}Ok(())}
}
#[derive(Clone,Copy,Debug)]
pub struct Hit{
    pub index:usize,pub parameter:f64,pub parameter_bounds:[f64;2],
    pub barycentric:Point,pub barycentric_bounds:[[f64;2];3],
    pub position:Point,pub position_bounds:[[f64;2];3],pub front_facing:bool,
}
#[derive(Clone,Copy)]struct Bounds{lower:Point,upper:Point}
impl Bounds{
    fn empty()->Self{Self{lower:[f64::INFINITY;3],upper:[f64::NEG_INFINITY;3]}}
    fn include(&mut self,p:Point){for axis in 0..3{self.lower[axis]=self.lower[axis].min(p[axis]);self.upper[axis]=self.upper[axis].max(p[axis]);}}
    fn contains(self,other:Self)->bool{
        (0..3).all(|axis|self.lower[axis]<=other.lower[axis]&&self.upper[axis]>=other.upper[axis])
    }
    fn hit(self,ray:Ray,interval:Interval,upper:f64)->bool{
        let mut low=interval.minimum;let mut high=interval.maximum.min(upper);
        for axis in 0..3{
            let d=ray.direction[axis];let origin=ray.origin[axis];
            if d==0.{if origin<self.lower[axis]||origin>self.upper[axis]{return false;}continue;}
            let a=quotient_interval(subtract_interval(self.lower[axis],origin),d);
            let z=quotient_interval(subtract_interval(self.upper[axis],origin),d);
            low=low.max(a[0].min(z[0]));high=high.min(a[1].max(z[1]));
            if low>high{return false;}
        }true
    }
}
fn next_up(v:f64)->f64{if v==f64::INFINITY{return v;}if v==0.{return f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()+1}else{v.to_bits()-1})}
fn next_down(v:f64)->f64{if v==f64::NEG_INFINITY{return v;}if v==0.{return -f64::from_bits(1);}f64::from_bits(if v>0.{v.to_bits()-1}else{v.to_bits()+1})}
fn subtract_interval(a:f64,b:f64)->[f64;2]{let v=a-b;[next_down(v),next_up(v)]}
fn quotient_interval(v:[f64;2],d:f64)->[f64;2]{
    let(a,z)=if d>0.{(v[0]/d,v[1]/d)}else{(v[1]/d,v[0]/d)};
    if a.is_nan()||z.is_nan(){[f64::NEG_INFINITY,f64::INFINITY]}else{[next_down(a),next_up(z)]}
}

/// A finite number as an exact signed mantissa times a power of two. Removing
/// trailing zero bits avoids carrying thousands of zero limbs in ordinary
/// scenes while preserving the full subnormal-to-maximum finite range.
fn parts(value:f64)->(bool,u64,i32){
    let bits=value.to_bits();let field=((bits>>52)&2047)as i32;let fraction=bits&((1u64<<52)-1);
    let mantissa=if field==0{fraction}else{fraction|(1u64<<52)};
    if mantissa==0{return(false,0,0);}
    let trailing=mantissa.trailing_zeros();
    (bits>>63!=0,mantissa>>trailing,(if field==0{-1074}else{field-1075})+trailing as i32)
}
fn exponent(values:impl Iterator<Item=f64>)->i32{values.filter(|v|*v!=0.).map(|v|parts(v).2).min().unwrap_or(0)}
struct Arithmetic<'a>{budget:&'a mut Budget,cancel:&'a AtomicBool}
impl Arithmetic<'_>{
    fn work(&mut self,n:u64)->Result<()>{self.budget.charge(n.max(1),self.cancel)}
    fn extent(bits:u64)->Result<()>{if bits>INTEGER_BITS{return Err("E_NUMERIC: exact geometry integer extent".into());}Ok(())}
    fn scaled(&mut self,v:f64,power:i32)->Result<BigInt>{
        let(negative,mantissa,e)=parts(v);if mantissa==0{return Ok(BigInt::from(0u8));}
        let shift=usize::try_from(e.checked_sub(power).ok_or("E_LIMIT: exact geometry exponent")?)?;
        Self::extent(64+shift as u64)?;self.work((64+shift as u64).div_ceil(32))?;
        let value=BigInt::from(mantissa)<<shift;Ok(if negative{-value}else{value})
    }
    fn add(&mut self,a:&BigInt,b:&BigInt)->Result<BigInt>{let bits=a.bits().max(b.bits())+1;Self::extent(bits)?;self.work(bits.div_ceil(32))?;Ok(a+b)}
    fn sub(&mut self,a:&BigInt,b:&BigInt)->Result<BigInt>{let bits=a.bits().max(b.bits())+1;Self::extent(bits)?;self.work(bits.div_ceil(32))?;Ok(a-b)}
    fn mul(&mut self,a:&BigInt,b:&BigInt)->Result<BigInt>{Self::extent(a.bits()+b.bits())?;self.work(a.bits().div_ceil(32).max(1).checked_mul(b.bits().div_ceil(32).max(1)).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: exact geometry work")?)?;Ok(a*b)}
    fn shift(&mut self,a:&BigInt,n:usize)->Result<BigInt>{Self::extent(a.bits()+n as u64)?;self.work((a.bits()+n as u64).div_ceil(32))?;Ok(a<<n)}
    fn compare(&mut self,a:&BigInt,b:&BigInt)->Result<Ordering>{self.work(a.bits().max(b.bits()).div_ceil(32))?;Ok(a.cmp(b))}
    fn vector(&mut self,p:Point,e:i32)->Result<[BigInt;3]>{Ok([self.scaled(p[0],e)?,self.scaled(p[1],e)?,self.scaled(p[2],e)?])}
    fn vector_sub(&mut self,a:&[BigInt;3],b:&[BigInt;3])->Result<[BigInt;3]>{Ok([self.sub(&a[0],&b[0])?,self.sub(&a[1],&b[1])?,self.sub(&a[2],&b[2])?])}
    fn cross(&mut self,a:&[BigInt;3],b:&[BigInt;3])->Result<[BigInt;3]>{
        let mut out=[BigInt::from(0u8),BigInt::from(0u8),BigInt::from(0u8)];
        for axis in 0..3{let i=(axis+1)%3;let j=(axis+2)%3;let x=self.mul(&a[i],&b[j])?;let y=self.mul(&a[j],&b[i])?;out[axis]=self.sub(&x,&y)?;}Ok(out)
    }
    fn dot(&mut self,a:&[BigInt;3],b:&[BigInt;3])->Result<BigInt>{let mut out=BigInt::from(0u8);for axis in 0..3{let p=self.mul(&a[axis],&b[axis])?;out=self.add(&out,&p)?;}Ok(out)}
    fn ratio_compare(&mut self,n:&BigInt,d:&BigInt,m:&BigInt,e:&BigInt)->Result<Ordering>{let a=self.mul(n,e)?;let b=self.mul(m,d)?;self.compare(&a,&b)}
    fn bound_compare(&mut self,n:&BigInt,d:&BigInt,bound:f64)->Result<Ordering>{
        if bound==f64::NEG_INFINITY{return Ok(Ordering::Greater);}if bound==f64::INFINITY{return Ok(Ordering::Less);}
        let(negative,mantissa,power)=parts(bound);let value=BigInt::from(mantissa);let value=if negative{-value}else{value};
        let right=self.mul(&value,d)?;if power<0{let left=self.shift(n,power.unsigned_abs()as usize)?;self.compare(&left,&right)}else{let right=self.shift(&right,power as usize)?;self.compare(n,&right)}
    }
    /// Round an exact rational to nearest, ties to even, and its two adjacent
    /// directed bounds. No decimal conversion or unproven error epsilon occurs.
    fn display(&mut self,n:&BigInt,d:&BigInt)->Result<Display>{
        if d.sign()!=Sign::Plus{return Err("E_INVARIANT: positive geometry denominator".into());}
        self.work(n.bits().max(d.bits()).div_ceil(32).saturating_mul(8))?;
        if n.sign()==Sign::NoSign{return Ok(Display{value:0.,lower:0.,upper:0.});}
        let negative=n.sign()==Sign::Minus;let magnitude=if negative{-n}else{n.clone()};
        let mut e=i32::try_from(magnitude.bits())?-i32::try_from(d.bits())?;
        let order=if e>=0{let shifted=self.shift(d,e as usize)?;self.compare(&magnitude,&shifted)?}else{let shifted=self.shift(&magnitude,e.unsigned_abs()as usize)?;self.compare(&shifted,d)?};
        if order==Ordering::Less{e-=1;}
        if e>1023{return Err("E_NUMERIC: exact hit result exceeds finite binary64 output".into());}
        let scale=if e>=-1022{52-e}else{1074};
        let(a,z)=if scale>=0{(self.shift(&magnitude,scale as usize)?,d.clone())}else{(magnitude,self.shift(d,scale.unsigned_abs()as usize)?)};
        self.work(a.bits().div_ceil(32).max(1).checked_mul(z.bits().div_ceil(32).max(1)).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: exact quotient work")?)?;
        let q=&a/&z;let product=self.mul(&q,&z)?;let remainder=self.sub(&a,&product)?;
        let(sign,digits)=q.to_u64_digits();if sign==Sign::Minus||digits.len()>1{return Err("E_INVARIANT: geometry significand extent".into());}let q=digits.first().copied().unwrap_or(0);
        let bits=if e>=-1022{if q<(1u64<<52)||q>=(1u64<<53){return Err("E_INVARIANT: normal geometry significand".into());}((e+1023)as u64)<<52|(q-(1u64<<52))}else{if q>(1u64<<52){return Err("E_INVARIANT: subnormal geometry significand".into());}q};
        let lower=f64::from_bits(bits);let upper=if remainder.sign()==Sign::NoSign{lower}else{next_up(lower)};
        if !upper.is_finite(){return Err("E_NUMERIC: geometry directed bound exceeds finite binary64".into());}
        let twice=self.shift(&remainder,1)?;let rounding=self.compare(&twice,&z)?;
        let value=if rounding==Ordering::Greater||(rounding==Ordering::Equal&&q&1!=0){upper}else{lower};
        Ok(if negative{Display{value:-value,lower:-upper,upper:-lower}}else{Display{value,lower,upper}})
    }
}
#[derive(Clone,Copy)]struct Display{value:f64,lower:f64,upper:f64}
impl Display{fn bounds(self)->[f64;2]{[self.lower,self.upper]}}
struct ExactHit{index:usize,n:BigInt,d:BigInt,u:BigInt,v:BigInt,front:bool}
fn nondegenerate(points:Triangle,a:&mut Arithmetic<'_>)->Result<bool>{
    let e=exponent(points.into_iter().flatten());let p0=a.vector(points[0],e)?;let p1=a.vector(points[1],e)?;let p2=a.vector(points[2],e)?;
    let e1=a.vector_sub(&p1,&p0)?;let e2=a.vector_sub(&p2,&p0)?;Ok(a.cross(&e1,&e2)?.iter().any(|v|v.sign()!=Sign::NoSign))
}
fn exact_hit(index:usize,points:Triangle,ray:Ray,interval:Interval,a:&mut Arithmetic<'_>)->Result<Option<ExactHit>>{
    let e=exponent(points.into_iter().flatten().chain(ray.origin).chain(ray.direction));
    let p0=a.vector(points[0],e)?;let p1=a.vector(points[1],e)?;let p2=a.vector(points[2],e)?;
    let origin=a.vector(ray.origin,e)?;let direction=a.vector(ray.direction,e)?;
    let e1=a.vector_sub(&p1,&p0)?;let e2=a.vector_sub(&p2,&p0)?;let p=a.cross(&direction,&e2)?;let mut d=a.dot(&e1,&p)?;
    // A coplanar ray has no unique transverse crossing. Its entire overlap is
    // not silently collapsed to an invented point or numerical epsilon.
    if d.sign()==Sign::NoSign{return Ok(None);}
    let front=d.sign()==Sign::Plus;let s=a.vector_sub(&origin,&p0)?;let mut u=a.dot(&s,&p)?;let q=a.cross(&s,&e1)?;let mut v=a.dot(&direction,&q)?;let mut n=a.dot(&e2,&q)?;
    if !front{d=-d;u=-u;v=-v;n=-n;}
    if u.sign()==Sign::Minus||v.sign()==Sign::Minus{return Ok(None);}let uv=a.add(&u,&v)?;if a.compare(&uv,&d)?==Ordering::Greater{return Ok(None);}
    let low=a.bound_compare(&n,&d,interval.minimum)?;let high=a.bound_compare(&n,&d,interval.maximum)?;
    if low==Ordering::Less||(!interval.include_minimum&&low==Ordering::Equal)||high==Ordering::Greater||(!interval.include_maximum&&high==Ordering::Equal){return Ok(None);}
    Ok(Some(ExactHit{index,n,d,u,v,front}))
}
#[derive(Clone,Copy,Debug,Eq,PartialEq)]
pub(crate) enum ShellLocation{Inside,Outside,Unresolved}
enum ParityCrossing{Miss,Hit(i64),Ambiguous}
fn strict_parity_crossing(points:Triangle,ray:Ray,a:&mut Arithmetic<'_>)->Result<ParityCrossing>{
    let e=exponent(points.into_iter().flatten().chain(ray.origin).chain(ray.direction));
    let p0=a.vector(points[0],e)?;let p1=a.vector(points[1],e)?;let p2=a.vector(points[2],e)?;
    let origin=a.vector(ray.origin,e)?;let direction=a.vector(ray.direction,e)?;
    let e1=a.vector_sub(&p1,&p0)?;let e2=a.vector_sub(&p2,&p0)?;
    let p=a.cross(&direction,&e2)?;let mut d=a.dot(&e1,&p)?;
    let s=a.vector_sub(&origin,&p0)?;
    if d.sign()==Sign::NoSign{
        let normal=a.cross(&e1,&e2)?;
        return Ok(if a.dot(&normal,&s)?.sign()==Sign::NoSign{ParityCrossing::Ambiguous}else{ParityCrossing::Miss});
    }
    let mut u=a.dot(&s,&p)?;let q=a.cross(&s,&e1)?;let mut v=a.dot(&direction,&q)?;let mut t=a.dot(&e2,&q)?;
    let winding=if d.sign()==Sign::Minus{-1}else{1};
    if winding<0{d=-d;u=-u;v=-v;t=-t;}
    if u.sign()==Sign::Minus||v.sign()==Sign::Minus||t.sign()==Sign::Minus{return Ok(ParityCrossing::Miss);}
    let uv=a.add(&u,&v)?;let edge=a.compare(&uv,&d)?;
    if edge==Ordering::Greater{return Ok(ParityCrossing::Miss);}
    if edge==Ordering::Equal||[&u,&v,&t].into_iter().any(|value|value.sign()==Sign::NoSign){
        return Ok(ParityCrossing::Ambiguous);
    }
    Ok(ParityCrossing::Hit(winding))
}
fn display_hit(hit:&ExactHit,points:Triangle,a:&mut Arithmetic<'_>)->Result<Hit>{
    let t=a.display(&hit.n,&hit.d)?;let uv=a.add(&hit.u,&hit.v)?;let w=a.sub(&hit.d,&uv)?;let weights=[w,hit.u.clone(),hit.v.clone()];
    let mut barycentric=[0.;3];let mut barycentric_bounds=[[0.;2];3];for axis in 0..3{let d=a.display(&weights[axis],&hit.d)?;barycentric[axis]=d.value;barycentric_bounds[axis]=d.bounds();}
    let e=exponent(points.into_iter().flatten());let mut position=[0.;3];let mut position_bounds=[[0.;2];3];
    for axis in 0..3{let mut numerator=BigInt::from(0u8);for row in 0..3{let p=a.scaled(points[row][axis],e)?;let product=a.mul(&p,&weights[row])?;numerator=a.add(&numerator,&product)?;}
        let(n,d)=if e<0{(numerator,a.shift(&hit.d,e.unsigned_abs()as usize)?)}else{(a.shift(&numerator,e as usize)?,hit.d.clone())};
        let d=a.display(&n,&d)?;position[axis]=d.value;position_bounds[axis]=d.bounds();}
    Ok(Hit{index:hit.index,parameter:t.value,parameter_bounds:t.bounds(),barycentric,barycentric_bounds,position,position_bounds,front_facing:hit.front})
}

struct Primitive{points:Triangle,center:Point,bounds:Bounds}
struct Node{bounds:Bounds,start:usize,end:usize,children:Option<[usize;2]>}
pub struct Bvh{triangles:Vec<Primitive>,order:Vec<usize>,nodes:Vec<Node>,root:Option<usize>,bytes:u64}
impl Bvh{
    /// Build from immutable actual input order. The owned point copy prevents a
    /// caller from changing geometry after bounds admission. Degenerate input
    /// triangles fail explicitly; empty geometry is a valid all-miss query.
    pub fn build(count:usize,leaf:usize,mut source:impl FnMut(usize)->Result<Triangle>,budget:&mut Budget,cancel:&AtomicBool)->Result<Self>{
        budget.charge(1,cancel)?;if leaf==0{return Err("E_RANGE: positive BVH leaf extent".into());}
        let bytes=(count as u64).checked_mul((std::mem::size_of::<Primitive>()+std::mem::size_of::<usize>()+2*std::mem::size_of::<Node>())as u64).and_then(|n|n.checked_mul(2)).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: BVH memory extent")?;
        let held=budget.live_bytes;budget.reserve(bytes.checked_add(EXACT_SCRATCH).ok_or("E_LIMIT: BVH admission")?)?;
        let result=(||->Result<Self>{
            let mut triangles=Vec::new();triangles.try_reserve_exact(count)?;let mut order=Vec::new();order.try_reserve_exact(count)?;
            let mut nodes=Vec::new();nodes.try_reserve_exact(count.checked_mul(2).ok_or("E_LIMIT: BVH nodes")?)?;
            for index in 0..count{budget.charge(48,cancel)?;let points=source(index)?;if points.iter().flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite actual geometry coordinates".into());}
                if !nondegenerate(points,&mut Arithmetic{budget,cancel})?{return Err(format!("E_GEOMETRY: degenerate source triangle {index}").into());}
                let mut bounds=Bounds::empty();for point in points{bounds.include(point);}let center=std::array::from_fn(|axis|bounds.lower[axis]*0.5+bounds.upper[axis]*0.5);
                triangles.push(Primitive{points,center,bounds});order.push(index);
            }
            let mut bvh=Self{triangles,order,nodes,root:None,bytes};if count!=0{bvh.root=Some(bvh.build_node(0,count,leaf,0,budget,cancel)?);}Ok(bvh)
        })();
        match result{Ok(bvh)=>{budget.release(EXACT_SCRATCH);Ok(bvh)},Err(error)=>{budget.live_bytes=held;Err(error)}}
    }
    pub fn resident_bytes(&self)->u64{self.bytes}
    /// Refit the existing deterministic partition to new actual positions.
    /// Original triangle indices and equal-distance tie order never change.
    /// All coordinates and all new bounds are admitted before publication, so
    /// cancellation or invalid geometry leaves the previous BVH usable.
    pub fn refit(&mut self,mut source:impl FnMut(usize)->Result<Triangle>,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
        let scratch=(self.triangles.len()as u64).checked_mul(std::mem::size_of::<Primitive>()as u64)
            .and_then(|n|n.checked_add((self.nodes.len()as u64).checked_mul(std::mem::size_of::<Bounds>()as u64)?))
            .and_then(|n|n.checked_add(EXACT_SCRATCH+4096)).ok_or("E_LIMIT: BVH refit memory")?;
        budget.reserve(scratch)?;
        let result=(||->Result<()>{
            let mut triangles=Vec::new();triangles.try_reserve_exact(self.triangles.len())?;
            for index in 0..self.triangles.len(){budget.charge(48,cancel)?;let points=source(index)?;
                if points.iter().flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite refitted geometry coordinates".into());}
                if !nondegenerate(points,&mut Arithmetic{budget,cancel})?{return Err(format!("E_GEOMETRY: degenerate refitted triangle {index}").into());}
                let mut bounds=Bounds::empty();for point in points{bounds.include(point);}
                let center=std::array::from_fn(|axis|bounds.lower[axis]*0.5+bounds.upper[axis]*0.5);
                triangles.push(Primitive{points,center,bounds});
            }
            let mut bounds=Vec::new();bounds.try_reserve_exact(self.nodes.len())?;bounds.resize(self.nodes.len(),Bounds::empty());
            for index in(0..self.nodes.len()).rev(){budget.charge(24,cancel)?;let node=&self.nodes[index];let mut next=Bounds::empty();
                if let Some(children)=node.children{for child in children{if child<=index||child>=bounds.len(){return Err("E_INVARIANT: BVH refit child order".into());}next.include(bounds[child].lower);next.include(bounds[child].upper);}}
                else{for position in node.start..node.end{budget.charge(12,cancel)?;let triangle=&triangles[self.order[position]];next.include(triangle.bounds.lower);next.include(triangle.bounds.upper);}}
                bounds[index]=next;
            }
            // No fallible work follows publication. The old allocation is
            // released as the admitted replacement takes its place.
            self.triangles=triangles;for(node,bounds)in self.nodes.iter_mut().zip(bounds){node.bounds=bounds;}Ok(())
        })();budget.release(scratch);result
    }
    fn compare(&self,a:usize,z:usize,axis:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Ordering>{budget.charge(2,cancel)?;Ok(self.triangles[a].center[axis].total_cmp(&self.triangles[z].center[axis]).then(a.cmp(&z)))}
    fn sift(&mut self,start:usize,mut root:usize,length:usize,axis:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
        loop{let left=root.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: BVH heap index")?;if left>=length{return Ok(());}let mut largest=left;
            if left+1<length&&self.compare(self.order[start+left],self.order[start+left+1],axis,budget,cancel)?==Ordering::Less{largest=left+1;}
            if self.compare(self.order[start+root],self.order[start+largest],axis,budget,cancel)?!=Ordering::Less{return Ok(());}
            self.order.swap(start+root,start+largest);root=largest;
        }
    }
    fn sort(&mut self,start:usize,end:usize,axis:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
        let length=end-start;for root in(0..length/2).rev(){self.sift(start,root,length,axis,budget,cancel)?;}
        for tail in(1..length).rev(){self.order.swap(start,start+tail);self.sift(start,0,tail,axis,budget,cancel)?;}Ok(())
    }
    fn build_node(&mut self,start:usize,end:usize,leaf:usize,depth:u32,budget:&mut Budget,cancel:&AtomicBool)->Result<usize>{
        if depth>=usize::BITS{return Err("E_LIMIT: balanced BVH depth".into());}let mut bounds=Bounds::empty();let mut centers=Bounds::empty();
        for i in start..end{budget.charge(12,cancel)?;let triangle=&self.triangles[self.order[i]];bounds.include(triangle.bounds.lower);bounds.include(triangle.bounds.upper);centers.include(triangle.center);}
        let index=self.nodes.len();self.nodes.push(Node{bounds,start,end,children:None});
        if end-start>leaf{let mut axis=0;for next in 1..3{if centers.upper[next]*0.5-centers.lower[next]*0.5>centers.upper[axis]*0.5-centers.lower[axis]*0.5{axis=next;}}
            self.sort(start,end,axis,budget,cancel)?;let middle=start+(end-start)/2;
            let left=self.build_node(start,middle,leaf,depth+1,budget,cancel)?;let right=self.build_node(middle,end,leaf,depth+1,budget,cancel)?;self.nodes[index].children=Some([left,right]);
        }Ok(index)
    }
    /// Even/odd containment against an independently verified closed,
    /// self-intersection-free shell. A successful ray has no edge, vertex,
    /// on-surface or coplanar ambiguity anywhere in the target shell.
    pub(crate) fn strict_shell_location(&self,origin:Point,directions:&[Point],budget:&mut Budget,cancel:&AtomicBool)->Result<(ShellLocation,usize)>{
        self.strict_oriented_shell_location(origin,directions,false,budget,cancel)
    }
    pub(crate) fn strict_oriented_shell_location(&self,origin:Point,directions:&[Point],nonzero:bool,budget:&mut Budget,cancel:&AtomicBool)->Result<(ShellLocation,usize)>{
        if origin.iter().any(|v|!v.is_finite())||directions.is_empty(){return Err("E_TYPE: actual shell query origin and directions".into());}
        let Some(root)=self.root else{return Ok((ShellLocation::Unresolved,0));};
        let interval=Interval{minimum:0.,maximum:f64::INFINITY,include_minimum:true,include_maximum:false};
        budget.reserve(EXACT_SCRATCH)?;
        let result=(||->Result<(ShellLocation,usize)>{
            'directions:for (attempt,&direction) in directions.iter().enumerate(){
                budget.charge(32,cancel)?;
                if direction.iter().any(|v|!v.is_finite())||direction==[0.;3]{return Err("E_TYPE: nonzero finite shell-ray direction".into());}
                let ray=Ray{origin,direction};
                let mut stack=[0usize;128];stack[0]=root;let mut length=1;
                let mut odd=false;let mut winding=0i64;
                let mut arithmetic=Arithmetic{budget,cancel};
                while length!=0{
                    length-=1;let node=&self.nodes[stack[length]];arithmetic.work(32)?;
                    if !node.bounds.hit(ray,interval,f64::INFINITY){continue;}
                    if let Some(children)=node.children{
                        if length+2>stack.len(){return Err("E_LIMIT: exact shell ray traversal depth".into());}
                        stack[length]=children[1];stack[length+1]=children[0];length+=2;continue;
                    }
                    for position in node.start..node.end{
                        let index=self.order[position];arithmetic.work(16)?;
                        match strict_parity_crossing(self.triangles[index].points,ray,&mut arithmetic)?{
                            ParityCrossing::Miss=>{},
                            ParityCrossing::Hit(sign)=>{odd=!odd;winding=winding.checked_add(sign).ok_or("E_LIMIT: exact oriented shell crossing count")?;},
                            ParityCrossing::Ambiguous=>continue 'directions,
                        }
                    }
                }
                let inside=if nonzero{winding!=0}else{odd};
                return Ok((if inside{ShellLocation::Inside}else{ShellLocation::Outside},attempt+1));
            }
            Ok((ShellLocation::Unresolved,directions.len()))
        })();
        budget.release(EXACT_SCRATCH);result
    }

    pub(crate) fn definitely_outside_bounds(&self,p:Point)->bool{
        self.root.is_some_and(|root|{
            let bounds=self.nodes[root].bounds;
            (0..3).any(|i|p[i]<bounds.lower[i]||p[i]>bounds.upper[i])
        })
    }

    /// Full closed segment incidence from two exact input endpoints. The
    /// endpoint AABB only rejects definitely disjoint blocks; exact leaf
    /// predicates include endpoints, tangent contact and coplanar overlaps
    /// without deriving the endpoint from rounded binary64 subtraction.
    pub(crate) fn intersects_closed_segment(&self,segment:[Point;2],budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
        if segment[0]==segment[1]||segment.iter().flatten().any(|v|!v.is_finite()){
            return Err("E_TYPE: finite distinct geometry segment endpoints".into());
        }
        let Some(root)=self.root else{return Ok(false);};
        let separate=|x:Bounds|(0..3).any(|axis|{
            let lo=segment[0][axis].min(segment[1][axis]);let hi=segment[0][axis].max(segment[1][axis]);
            x.upper[axis]<lo||x.lower[axis]>hi
        });
        if separate(self.nodes[root].bounds){budget.charge(16,cancel)?;return Ok(false);}
        budget.with_live_scope(|budget|{
            budget.reserve(EXACT_SCRATCH)?;
            let mut a=Arithmetic{budget,cancel};
            let mut stack=[0usize;128];stack[0]=root;let mut len=1;
            while len!=0{
                len-=1;a.work(32)?;
                let node=&self.nodes[stack[len]];
                if separate(node.bounds){continue;}
                if let Some([first,second])=node.children{
                    if len+2>stack.len(){return Err("E_LIMIT: exact finite segment traversal depth".into());}
                    stack[len]=first;stack[len+1]=second;len+=2;
                    continue;
                }
                for at in node.start..node.end{
                    a.work(16)?;
                    let triangle=&self.triangles[self.order[at]];
                    if !separate(triangle.bounds)&&predicates::disjoint_segment_hits_triangle(segment,triangle.points,&mut a)?{
                        return Ok(true);
                    }
                }
            }
            Ok(false)
        })
    }

    /// Stream original primitive candidates whose exact (binary64
    /// input coordinate) box could contain this entire child triangle.
    /// This is only a broad phase; the caller proves actual triangle
    /// membership, orientation and incidence separately.
    pub(crate) fn visit_containing(&self,child:Triangle,mut observer:impl FnMut(usize,&mut Budget)->Result<bool>,
        budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
        budget.charge(12,cancel)?;
        if child.iter().flatten().any(|v|!v.is_finite()){return Err("E_TYPE: finite original measured support candidate".into());}
        let Some(root)=self.root else{return Ok(true);};
        let mut wanted=Bounds::empty();for p in child{wanted.include(p);}
        let stack_bytes=128*std::mem::size_of::<usize>() as u64;
        budget.reserve(stack_bytes)?;
        let outcome=(||->Result<bool>{
            let mut pending=[0usize;128];let mut length=1;pending[0]=root;
            while length>0{
                length-=1;
                budget.charge(32,cancel)?;
                let node=&self.nodes[pending[length]];
                if !node.bounds.contains(wanted){continue;}
                if let Some([left,right])=node.children{
                    if length+2>pending.len(){return Err("E_LIMIT: measured support BVH traversal depth".into());}
                    pending[length]=right;pending[length+1]=left;length+=2;
                    continue;
                }
                for pos in node.start..node.end{
                    let index=self.order[pos];
                    budget.charge(16,cancel)?;
                    if self.triangles[index].bounds.contains(wanted)&&!observer(index,budget)?{return Ok(false);}
                }
            }
            Ok(true)
        })();
        budget.release(stack_bytes);
        outcome
    }

    /// Exact distance ordering with original input index as the equal-distance
    /// tie break. Exclusions are sorted original indices, never guessed labels.
    pub fn closest(&self,ray:Ray,interval:Interval,excluded:&[usize],budget:&mut Budget,cancel:&AtomicBool)->Result<Option<Hit>>{
        self.closest_filtered(ray,interval,excluded,None,budget,cancel)
    }
    /// Eligibility does not renumber the original geometry or its exact
    /// tie breaks. A pure volume boundary is not also a surface hit.
    pub(crate) fn closest_filtered(&self,ray:Ray,interval:Interval,excluded:&[usize],eligible:Option<&[bool]>,
        budget:&mut Budget,cancel:&AtomicBool)->Result<Option<Hit>>{
        if eligible.is_some_and(|v|v.len()!=self.triangles.len()){return Err("E_TYPE: complete exact native ray eligibility domain".into());}
        budget.charge(excluded.len()as u64+1,cancel)?;
        interval.validate()?;if ray.origin.iter().chain(&ray.direction).any(|v|!v.is_finite())||ray.direction.iter().all(|v|*v==0.){return Err("E_TYPE: finite nonzero actual ray direction".into());}
        if excluded.windows(2).any(|w|w[0]>=w[1])||excluded.last().is_some_and(|id|*id>=self.triangles.len()){return Err("E_TYPE: sorted distinct actual triangle exclusions".into());}
        let Some(root)=self.root else{return Ok(None);};
        budget.reserve(EXACT_SCRATCH)?;let result=(||->Result<Option<Hit>>{
            let mut stack=[0usize;128];stack[0]=root;let mut length=1;let mut best:Option<ExactHit>=None;let mut upper=interval.maximum;
            let mut arithmetic=Arithmetic{budget,cancel};
            while length!=0{length-=1;let node=&self.nodes[stack[length]];arithmetic.work(32)?;if !node.bounds.hit(ray,interval,upper){continue;}
                if let Some(children)=node.children{if length+2>stack.len(){return Err("E_LIMIT: balanced BVH traversal depth".into());}stack[length]=children[1];stack[length+1]=children[0];length+=2;continue;}
                for position in node.start..node.end{let index=self.order[position];arithmetic.work((usize::BITS-excluded.len().leading_zeros())as u64+1)?;if eligible.is_some_and(|mask|!mask[index])||excluded.binary_search(&index).is_ok(){continue;}
                    let Some(hit)=exact_hit(index,self.triangles[index].points,ray,interval,&mut arithmetic)?else{continue;};
                    let replace=if let Some(current)=&best{match arithmetic.ratio_compare(&hit.n,&hit.d,&current.n,&current.d)?{Ordering::Less=>true,Ordering::Equal=>hit.index<current.index,Ordering::Greater=>false}}else{true};
                    if replace{upper=arithmetic.display(&hit.n,&hit.d)?.upper;best=Some(hit);}
                }
            }
            best.as_ref().map(|hit|display_hit(hit,self.triangles[hit.index].points,&mut arithmetic)).transpose()
        })();budget.release(EXACT_SCRATCH);result
    }
    /// Resolve one actual indexed vertex hit by parity of a symbolic
    /// infinitesimal transverse displacement. The displacement never enters
    /// actual ray lengths or floats; only exact barycentric derivative signs
    /// decide whether the local manifold fan changes occupancy.
    pub(crate) fn vertex_fan_crossing(&self,incident:&[(usize,usize)],direction:Point,budget:&mut Budget,cancel:&AtomicBool)->Result<bool>{
        if incident.len()<3||direction.iter().any(|v|!v.is_finite())||direction.iter().all(|v|*v==0.){
            return Err("E_BINDING: actual finite transversal original volume fan".into());
        }
        budget.with_live_scope(|budget|{
            budget.reserve(EXACT_SCRATCH)?;
            let mut a=Arithmetic{budget,cancel};
            let trials=incident.len().checked_mul(4).ok_or("E_LIMIT: exact vertex fan perturbation domain")?;
            if trials>1<<26{return Err("E_LIMIT: exact binary64 integer vertex fan basis extent".into());}
            // For every nonzero linear edge constraint, (1,k,k²) can
            // coincide with that edge for at most two distinct k. There
            // are two such constraints per transverse original face.
            'candidate:for k in 0..=trials{
                let k=k as f64;let perturb=[1.,k,k*k];let mut parity=false;
                for &(face,corner) in incident{
                    if corner>=3{return Err("E_BINDING: actual original hit corner".into());}
                    let points=self.triangles.get(face).ok_or("E_BINDING: actual original volume fan triangle")?.points;
                    let e=exponent(points.into_iter().flatten().chain(direction).chain(perturb));
                    let p0=a.vector(points[corner],e)?;
                    let p1=a.vector(points[(corner+1)%3],e)?;
                    let p2=a.vector(points[(corner+2)%3],e)?;
                    let edge1=a.vector_sub(&p1,&p0)?;let edge2=a.vector_sub(&p2,&p0)?;
                    let d=a.vector(direction,e)?;let w=a.vector(perturb,e)?;
                    let p=a.cross(&d,&edge2)?;
                    let orientation=a.dot(&edge1,&p)?.sign();
                    if orientation==Sign::NoSign{return Err("E_UNIDENTIFIED: actual original ray lies on a volume fan plane".into());}
                    let u=a.dot(&w,&p)?.sign();
                    let q=a.cross(&w,&edge1)?;let v=a.dot(&d,&q)?.sign();
                    if u==Sign::NoSign||v==Sign::NoSign{continue 'candidate;}
                    if u==orientation&&v==orientation{parity=!parity;}
                }
                return Ok(parity);
            }
            Err("E_UNIDENTIFIED: no certified transverse infinitesimal original vertex incidence".into())
        })
    }

    /// Enumerate actual intersections in exact parameter order with one
    /// BVH traversal. Charge every retained exact determinant and do not
    /// round distances to order nearby independent layers.
    pub(crate) fn ordered_hits(&self,ray:Ray,interval:Interval,limit:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Vec<Hit>>{
        interval.validate()?;
        if limit==0||ray.origin.iter().chain(&ray.direction).any(|v|!v.is_finite())||ray.direction.iter().all(|v|*v==0.){
            return Err("E_TYPE: positive hit grant and finite nonzero actual ray direction".into());
        }
        let Some(root)=self.root else{return Ok(Vec::new());};
        let output=budget.with_live_scope(|budget|->Result<Vec<Hit>>{
            budget.reserve(EXACT_SCRATCH)?;
            let mut arithmetic=Arithmetic{budget,cancel};
            let mut stack=[0usize;128];stack[0]=root;let mut length=1;let mut hits=Vec::new();
            while length!=0{
                length-=1;let node=&self.nodes[stack[length]];arithmetic.work(32)?;
                if !node.bounds.hit(ray,interval,interval.maximum){continue;}
                if let Some(children)=node.children{
                    if length+2>stack.len(){return Err("E_LIMIT: actual ordered ray BVH traversal depth".into());}
                    stack[length]=children[1];stack[length+1]=children[0];length+=2;continue;
                }
                for pos in node.start..node.end{
                    let index=self.order[pos];arithmetic.work(16)?;
                    let Some(hit)=exact_hit(index,self.triangles[index].points,ray,interval,&mut arithmetic)?else{continue;};
                    if hits.len()==limit{return Err("E_RESOURCE_EXHAUSTED: actual exact ordered ray crossing grant".into());}
                    let bytes=[&hit.n,&hit.d,&hit.u,&hit.v].iter().try_fold(384u64,|sum,value|
                        sum.checked_add(value.bits().div_ceil(8)*2).ok_or("E_LIMIT: retained exact ordered ray determinants"))?;
                    arithmetic.budget.reserve(bytes)?;
                    hits.try_reserve(1)?;hits.push(hit);
                }
            }
            let greater=|a:&ExactHit,z:&ExactHit,arithmetic:&mut Arithmetic<'_>|->Result<bool>{
                Ok(match arithmetic.ratio_compare(&a.n,&a.d,&z.n,&z.d)?{
                    Ordering::Greater=>true,Ordering::Equal=>a.index>z.index,Ordering::Less=>false,
                })
            };
            let sift=|rows:&mut[ExactHit],mut at:usize,stop:usize,arithmetic:&mut Arithmetic<'_>|->Result<()>{
                loop{
                    arithmetic.work(16)?;
                    let child=at.checked_mul(2).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: actual ray ordering index")?;
                    if child>=stop{break;}
                    let mut candidate=child;
                    if child+1<stop&&greater(&rows[child+1],&rows[child],arithmetic)?{candidate=child+1;}
                    if !greater(&rows[candidate],&rows[at],arithmetic)?{break;}
                    rows.swap(candidate,at);at=candidate;
                }
                Ok(())
            };
            let length=hits.len();
            for i in (0..length/2).rev(){sift(&mut hits,i,length,&mut arithmetic)?;}
            for i in (1..length).rev(){hits.swap(0,i);sift(&mut hits,0,i,&mut arithmetic)?;}
            arithmetic.budget.reserve(u64::try_from(length)?.checked_mul(u64::try_from(std::mem::size_of::<Hit>())?)
                .ok_or("E_LIMIT: actual retained displayed ray hits")?)?;
            let mut display=Vec::new();display.try_reserve_exact(length)?;
            for hit in &hits{display.push(display_hit(hit,self.triangles[hit.index].points,&mut arithmetic)?);}
            Ok(display)
        })?;
        budget.reserve(u64::try_from(output.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<Hit>())?)
            .ok_or("E_LIMIT: retained actual ordered ray hit array")?)?;
        Ok(output)
    }
}

fn real(value:&Value)->Result<f64>{
    let value64=value.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite geometry scalar")?;
    if crate::operative::contracts::exact_real_compare(value,&json!(value64))?!=Some(Ordering::Equal){return Err("E_NUMERIC: geometry integer requires an exact binary64 conversion".into());}Ok(value64)
}
fn point(value:&Value)->Result<Point>{let row=value.as_array().filter(|r|r.len()==3).ok_or("E_TYPE: geometry three-vector")?;Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?])}
fn triangle(value:&Value)->Result<Triangle>{let rows=value["vertices"].as_array().filter(|r|r.len()==3).ok_or("E_TYPE: actual triangle vertices")?;Ok([point(&rows[0])?,point(&rows[1])?,point(&rows[2])?])}
fn identity(value:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Vec<u8>>{
    let(native,encoded)=crate::native_program::canonical_extent(value,budget.max_bytes,0)?;
    let scratch=native.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: geometry identity extent")?;
    budget.reserve(scratch)?;budget.charge(scratch.div_ceil(16),cancel)?;let result=crate::operative::canonical(value);budget.release(scratch);
    let bytes=result?;budget.reserve(bytes.capacity()as u64+24)?;Ok(bytes)
}
fn sort_exclusions(values:&mut[usize],budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
    fn sift(values:&mut[usize],mut root:usize,end:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<()>{
        loop{budget.charge(4,cancel)?;let left=root.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: exclusion sort index")?;
            if left>=end{return Ok(());}let mut child=left;if left+1<end&&values[left+1]>values[left]{child=left+1;}
            if values[root]>=values[child]{return Ok(());}values.swap(root,child);root=child;}
    }
    let length=values.len();for root in(0..length/2).rev(){sift(values,root,length,budget,cancel)?;}
    for tail in(1..length).rev(){values.swap(0,tail);sift(values,0,tail,budget,cancel)?;}Ok(())
}
/// Batch expression entry. JSON identities are canonical native projections;
/// normalized duplicate identities are rejected, and an unknown exclusion is
/// an error. Query intervals and triangle boundaries are closed. Parallel and
/// coplanar rays have no transverse hit, as declared by the kernel's policy.
pub fn query(triangle_values:&Value,ray_values:&Value,leaf:usize,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    let triangles=triangle_values.as_array().ok_or("E_TYPE: geometry triangle array")?;let rays=ray_values.as_array().ok_or("E_TYPE: geometry ray array")?;
    budget.charge(1,cancel)?;let held=budget.live_bytes;
    let result=(||->Result<Value>{
        let map_bytes=(triangles.len()as u64).checked_mul(320).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: triangle identity map")?;budget.reserve(map_bytes)?;
        let mut identities=BTreeMap::new();for(index,row)in triangles.iter().enumerate(){let id=row.get("id").ok_or("E_TYPE: actual source triangle identity")?;let key=identity(id,budget,cancel)?;
            budget.charge((key.len()as u64).checked_mul((usize::BITS-triangles.len().leading_zeros())as u64+1).ok_or("E_LIMIT: identity ordering work")?,cancel)?;
            if identities.insert(key,index).is_some(){return Err("E_IDENTITY: duplicate canonical source triangle identity".into());}}
        let bvh=Bvh::build(triangles.len(),leaf,|index|triangle(&triangles[index]),budget,cancel)?;
        budget.reserve((rays.len()as u64).checked_mul(std::mem::size_of::<Value>()as u64).and_then(|n|n.checked_add(32)).ok_or("E_LIMIT: ray result array")?)?;
        let mut output=Vec::new();output.try_reserve_exact(rays.len())?;
        for row in rays{budget.charge(32,cancel)?;let ray=Ray{origin:point(&row["origin"])?,direction:point(&row["direction"])?};let interval=Interval::closed(real(&row["minimum"])?,real(&row["maximum"])?);
            let exclusions=row["exclude"].as_array().ok_or("E_TYPE: explicit source triangle exclusion array")?;
            let scratch=(exclusions.len()as u64).checked_mul(16).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: ray exclusion extent")?;budget.reserve(scratch)?;
            let mut excluded=Vec::new();excluded.try_reserve_exact(exclusions.len())?;
            for id in exclusions{let key=identity(id,budget,cancel)?;budget.charge((key.len()as u64).checked_mul((usize::BITS-triangles.len().leading_zeros())as u64+1).ok_or("E_LIMIT: exclusion lookup work")?,cancel)?;
                let index=*identities.get(&key).ok_or("E_IDENTITY: ray excludes an absent source triangle")?;budget.release(key.capacity()as u64+24);excluded.push(index);}
            // In-place deterministic sorting checks cancellation at every
            // heap step; a large exclusion list cannot enter an opaque sort.
            sort_exclusions(&mut excluded,budget,cancel)?;
            let mut retained=0;for i in 0..excluded.len(){budget.charge(1,cancel)?;if retained==0||excluded[i]!=excluded[retained-1]{excluded[retained]=excluded[i];retained+=1;}}excluded.truncate(retained);
            let hit=bvh.closest(ray,interval,&excluded,budget,cancel)?;drop(excluded);budget.release(scratch);
            if let Some(hit)=hit{let source=&triangles[hit.index]["id"];let source_bytes=crate::native_program::value_bytes(source,budget.max_bytes,0)?;
                budget.reserve(source_bytes.checked_add(24_576).ok_or("E_LIMIT: exact ray result memory")?)?;budget.charge(source_bytes.div_ceil(16)+256,cancel)?;
                output.push(json!({"triangle":source,"index":hit.index,"parameter":hit.parameter,"barycentric":hit.barycentric,"position":hit.position,"frontFacing":hit.front_facing,
                    "bounds":{"parameter":hit.parameter_bounds,"barycentric":hit.barycentric_bounds,"position":hit.position_bounds},
                    "numericPolicy":"exact-binary64-input-predicates/directed-binary64-output-v1"}));
            }else{output.push(Value::Null);}
        }Ok(Value::Array(output))
    })();
    match result{Ok(value)=>{let actual=crate::native_program::value_bytes(&value,budget.max_bytes,0)?;budget.live_bytes=held;budget.reserve(actual)?;Ok(value)},Err(error)=>{budget.live_bytes=held;Err(error)}}
}
/// File-owned kernel descriptor route. Admission sizes and named ports belong
/// to the immutable program; they do not supply a scene prior or visibility
/// interpretation. The expression route uses the same exact implementation.
pub fn execute(program:&Value,inputs:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.geometry.ray-query/1"||program["numericPolicy"]!="exact-binary64-input-predicates/directed-binary64-output-v1"||program["coplanarPolicy"]!="no-transverse-hit"||program["degeneratePolicy"]!="reject"{
        return Err("E_TYPE: explicit geometry ray-query numerical policy".into());}
    let triangles=&inputs[program["trianglesInput"].as_str().ok_or("E_TYPE: actual triangle input port")?];let rays=&inputs[program["raysInput"].as_str().ok_or("E_TYPE: actual ray input port")?];
    for(values,key)in[(triangles,"maximumTriangles"),(rays,"maximumRays")]{let n=values.as_array().ok_or("E_TYPE: geometry input array")?.len()as u64;if n>program[key].as_u64().ok_or("E_TYPE: explicit geometry input bound")?{return Err("E_BUDGET: geometry input extent".into());}}
    let leaf=usize::try_from(program["leafTriangles"].as_u64().ok_or("E_TYPE: geometry leaf extent")?)?;query(triangles,rays,leaf,budget,cancel)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn budget()->Budget{Budget::new(32<<20,200_000_000)}
    fn source(id:Value,z:f64)->Value{json!({"id":id,"vertices":[[0.,0.,z],[1.,0.,z],[0.,1.,z]]})}
    fn ray(x:f64,y:f64,z:f64,d:f64,exclude:Value)->Value{json!({"origin":[x,y,z],"direction":[0.,0.,d],"minimum":0.,"maximum":4.,"exclude":exclude})}
    #[test]
    fn measured_containment_broad_phase_preserves_every_candidate_and_releases_cancelled_traversal()->Result<()>{
        let c=AtomicBool::new(false);let mut b=budget();
        let source=|i:usize|{
            let x=if i==1024{2000.}else{(4*i)as f64};
            if i==1024{[[x,0.,0.],[x+1.,0.,0.],[x+1.,1.,0.]]}
            else{[[x,0.,0.],[x+1.,0.,0.],[x,1.,0.]]}
        };
        let tree=Bvh::build(1025,8,|i|Ok(source(i)),&mut b,&c)?;
        let retained=b.live_bytes;let start=b.work;
        let child=[[2000.125,0.625,0.],[2000.25,0.625,0.],[2000.125,0.75,0.]];
        let mut candidates=Vec::new();
        assert!(tree.visit_containing(child,|i,_|{candidates.push(i);Ok(true)},&mut b,&c)?);
        candidates.sort_unstable();
        assert_eq!(candidates,[500,1024]);
        assert!(b.work-start<1025*8);
        assert_eq!(b.live_bytes,retained);
        for point in child{
            assert!(exact_triangle_weights(point,source(500),&mut b,&c)?.is_some());
            assert!(exact_triangle_weights(point,source(1024),&mut b,&c)?.is_none());
        }
        assert!(!tree.visit_containing(child,|_,_|Ok(false),&mut b,&c)?);
        let stopped=tree.visit_containing(child,|_,_|Err("E_CANCELLED: test observer".into()),&mut b,&c);
        assert!(stopped.is_err());
        assert_eq!(b.live_bytes,retained);
        Ok(())
    }

    #[test]
    fn actual_id_exclusions_distance_ties_and_ray_parameterization()->Result<()>{
        let c=AtomicBool::new(false);let a=json!({"object":"mesh-a","face":17});let z=json!({"object":"mesh-b","face":4});
        let triangles=json!([source(a.clone(),0.),source(z.clone(),0.)]);
        let rays=json!([ray(0.25,0.25,2.,-4.,json!([])),ray(0.25,0.25,2.,-4.,json!([a]))]);
        let before=triangles.clone();let result=query(&triangles,&rays,1,&mut budget(),&c)?;
        assert_eq!(result[0]["triangle"],triangles[0]["id"]);assert_eq!(result[0]["index"],0);assert_eq!(result[1]["triangle"],z);
        assert_eq!(result[0]["parameter"],0.5);assert_eq!(result[0]["position"],json!([0.25,0.25,0.]));
        assert_eq!(result[0]["barycentric"],json!([0.5,0.25,0.25]));assert_eq!(result[0]["frontFacing"],true);assert_eq!(triangles,before);Ok(())
    }
    #[test]
    fn directed_rational_bounds_and_closed_edge_membership()->Result<()>{
        let c=AtomicBool::new(false);let triangles=json!([source(json!("face"),0.)]);
        let rows=json!([ray(0.5,0.5,1.,-3.,json!([])),ray(0.,0.,1.,-3.,json!([])),ray(0.5,next_up(0.5),1.,-3.,json!([]))]);
        let hits=query(&triangles,&rows,1,&mut budget(),&c)?;
        assert_eq!(hits[0]["triangle"],"face");assert_eq!(hits[1]["barycentric"],json!([1.,0.,0.]));assert!(hits[2].is_null());
        let lower=hits[0]["bounds"]["parameter"][0].as_f64().unwrap();let upper=hits[0]["bounds"]["parameter"][1].as_f64().unwrap();
        assert_eq!(next_up(lower),upper);let mut b=budget();let mut a=Arithmetic{budget:&mut b,cancel:&c};
        assert_eq!(a.bound_compare(&BigInt::from(1u8),&BigInt::from(3u8),lower)?,Ordering::Greater);
        assert_eq!(a.bound_compare(&BigInt::from(1u8),&BigInt::from(3u8),upper)?,Ordering::Less);Ok(())
    }
    #[test]
    fn subnormal_geometry_is_not_mislabeled_degenerate_and_large_slabs_do_not_overflow()->Result<()>{
        let c=AtomicBool::new(false);let tiny=f64::from_bits(1);
        let bvh=Bvh::build(1,1,|_|Ok([[0.,0.,0.],[tiny,0.,0.],[0.,tiny,0.]]),&mut budget(),&c)?;
        let hit=bvh.closest(Ray{origin:[0.,0.,tiny],direction:[0.,0.,-tiny]},Interval::closed(0.,2.),&[],&mut budget(),&c)?.unwrap();
        assert_eq!(hit.parameter,1.);assert_eq!(hit.barycentric,[1.,0.,0.]);
        let big=f64::MAX;let points=[[big,-1.,-1.],[big,1.,-1.],[big,0.,1.]];
        let bvh=Bvh::build(1,1,|_|Ok(points),&mut budget(),&c)?;
        let hit=bvh.closest(Ray{origin:[-big,0.,0.],direction:[big,0.,0.]},Interval::closed(0.,3.),&[],&mut budget(),&c)?.unwrap();
        assert_eq!(hit.parameter,2.);assert_eq!(hit.position,[big,0.,0.]);Ok(())
    }
    #[test]
    fn distinct_exact_parameters_that_round_equal_keep_actual_closest_triangle()->Result<()>{
        let c=AtomicBool::new(false);let near=f64::from_bits(1);let triangles=json!([source(json!("farther"),0.),source(json!("closer"),near)]);
        let hits=query(&triangles,&json!([ray(0.25,0.25,1.,-1.,json!([]))]),1,&mut budget(),&c)?;
        assert_eq!(hits[0]["triangle"],"closer");assert_eq!(hits[0]["parameter"],1.);
        assert_eq!(hits[0]["bounds"]["parameter"],json!([next_down(1.),1.]));Ok(())
    }
    #[test]
    fn exact_intervals_coplanar_policy_and_degenerate_admission_are_explicit()->Result<()>{
        let c=AtomicBool::new(false);let points=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];let bvh=Bvh::build(1,1,|_|Ok(points),&mut budget(),&c)?;
        let ray=Ray{origin:[0.25,0.25,1.],direction:[0.,0.,-2.]};
        assert!(bvh.closest(ray,Interval::closed(0.5,0.5),&[],&mut budget(),&c)?.is_some());
        assert!(bvh.closest(ray,Interval::open(0.5,1.),&[],&mut budget(),&c)?.is_none());
        assert!(bvh.closest(Ray{origin:[0.25,0.25,0.],direction:[1.,0.,0.]},Interval::closed(0.,1.),&[],&mut budget(),&c)?.is_none());
        assert!(Bvh::build(1,1,|_|Ok([[0.;3];3]),&mut budget(),&c).is_err());
        assert!(Bvh::build(0,1,|_|Err("empty source must not be read".into()),&mut budget(),&c)?.closest(ray,Interval::closed(0.,1.),&[],&mut budget(),&c)?.is_none());Ok(())
    }
    #[test]
    fn bounded_query_rejects_unknown_identity_lossy_coordinates_and_cancelled_work()->Result<()>{
        let c=AtomicBool::new(false);let triangle=source(json!("face"),0.);let triangles=json!([triangle.clone()]);let rays=json!([ray(0.25,0.25,1.,-1.,json!([]))]);
        assert!(query(&triangles,&json!([ray(0.25,0.25,1.,-1.,json!(["absent"]))]),1,&mut budget(),&c).is_err());
        assert!(query(&json!([triangle.clone(),triangle]),&rays,1,&mut budget(),&c).is_err());
        let mut wide=triangles.clone();wide[0]["vertices"][0][0]=json!(9007199254740993u64);assert!(query(&wide,&rays,1,&mut budget(),&c).is_err());
        assert!(query(&triangles,&rays,1,&mut Budget::new(1024,200_000_000),&c).is_err());
        assert!(query(&triangles,&rays,1,&mut Budget::new(32<<20,20),&c).is_err());
        assert!(query(&triangles,&rays,1,&mut budget(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn balanced_partition_does_not_change_source_order_ties()->Result<()>{
        let c=AtomicBool::new(false);let points=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]];
        for leaf in[1,2,7,128]{let bvh=Bvh::build(257,leaf,|_|Ok(points),&mut budget(),&c)?;
            let hit=bvh.closest(Ray{origin:[0.25,0.25,1.],direction:[0.,0.,-1.]},Interval::closed(0.,2.),&[],&mut budget(),&c)?.unwrap();assert_eq!(hit.index,0);}
        Ok(())
    }
}

#[cfg(test)]
mod wp04_static_shell_checks{
    use super::*;
    #[test]
    fn exact_closed_shell_parity_rejects_ray_on_face_and_changes_for_external_point(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let points=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.],[0.,0.,2.]];
        let triangles=[[0,2,1],[0,1,3],[0,3,2],[1,2,3]];
        let tree=Bvh::build(triangles.len(),2,|i|Ok(triangles[i].map(|v|points[v])),&mut b,&c).unwrap();
        let rays=[[1.,0.4375,0.3125],[0.25,1.,-0.1875]];
        assert_eq!(tree.strict_shell_location([0.25,0.25,0.25],&rays,&mut b,&c).unwrap().0,ShellLocation::Inside);
        assert_eq!(tree.strict_shell_location([2.,2.,2.],&rays,&mut b,&c).unwrap().0,ShellLocation::Outside);
        assert_eq!(tree.strict_shell_location([0.25,0.25,0.],&rays,&mut b,&c).unwrap().0,ShellLocation::Unresolved);
    }
}


#[cfg(test)]
mod exact_ordered_medium_ray_fixtures{
    use super::*;

    #[test]
    fn single_exact_traversal_keeps_more_than_sixty_four_crossings_and_original_ties(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let tree=Bvh::build(72,8,|i|{
            let z=((71-i)/2+1)as f64/16.;
            Ok([[0.,0.,z],[1.,0.,z],[0.,1.,z]])
        },&mut b,&c).unwrap();
        let ray=Ray{origin:[0.25,0.25,0.],direction:[0.,0.,1.]};
        let observed=tree.ordered_hits(ray,Interval::open(0.,f64::INFINITY),72,&mut b,&c).unwrap();
        assert_eq!(observed.len(),72);
        assert_eq!([observed[0].index,observed[1].index],[70,71]);
        assert_eq!([observed[70].index,observed[71].index],[0,1]);
        assert_eq!(observed[0].parameter_bounds,[0.0625;2]);
        assert!(tree.ordered_hits(ray,Interval::open(0.,f64::INFINITY),71,&mut b,&c).is_err());
        let mut eligible=[true;72];eligible[70]=false;
        assert_eq!(tree.closest_filtered(ray,Interval::open(0.,f64::INFINITY),&[],Some(&eligible),&mut b,&c)
            .unwrap().unwrap().index,71);
    }
}
