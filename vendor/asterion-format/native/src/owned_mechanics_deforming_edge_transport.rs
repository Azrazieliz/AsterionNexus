//! Material transport of the two *current* finite crossed edges. Solver
//! projection freezes the current intersection parameters before observing
//! a material increment and its virtual work. The independent force pass
//! only consumes bounded parameters reopened on the retained original mesh.
use super::{bytes,expression,interval::{self,Range,State},real,Budget,Result,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

#[derive(Clone,Copy)]
pub(super) struct EdgeMaterial<'a>{endpoints:[[[&'a Value;3];2];2]}
pub(super) fn uses(source:&Value)->bool{
    source["frame"]["schema"]=="asterion.native-deforming-finite-edge-coulomb/1"
}
type Sparse=Vec<(usize,f64)>;
fn add_range(a:Range,z:Range,t:Range)->Range{
    if a.defined&&z.defined&&a.low==a.high&&z.low==z.high&&a.low==z.low{return a;}
    a.mul(Range::exact(1.).sub(t)).add(z.mul(t))
}

impl<'a> EdgeMaterial<'a>{
    pub fn read(source:&Value,geometry:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        if !uses(source){return Ok(None);}
        let binding=&source["geometryBinding"];
        let originals=super::affine_impact::original_signed_finite_corners(geometry,binding,b,c)?;
        let mut endpoints=[[[&Value::Null;3];2];2];
        for (side,label) in ["first","second"].into_iter().enumerate(){
            let weights=binding["anchors"][label]["barycentric"].as_array().filter(|v|v.len()==3)
                .ok_or("E_BINDING: original two crossed-edge material points")?;
            let mut count=0;
            for (corner,value) in weights.iter().enumerate(){
                b.charge(8,c)?;
                let value=real(value)?;
                if value>0.{
                    if count>=2{return Err("E_BINDING: edge transport requires exactly two signed material corners per side".into());}
                    endpoints[side][count]=std::array::from_fn(|j|&originals[side][corner][j]);
                    count+=1;
                }
            }
            if count!=2{return Err("E_BINDING: missing original finite edge endpoint".into());}
        }
        Ok(Some(Self{endpoints}))
    }
    fn numerical_parameters(&self,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        let mut p=[[[0.;3];2];2];
        for (out,pair) in p.iter_mut().zip(self.endpoints){
            for (to,from) in out.iter_mut().zip(pair){
                for (value,term) in to.iter_mut().zip(from){*value=expression::scalar(term,state,program,b,c)?;}
            }
        }
        b.charge(192,c)?;
        let sub=|a:[f64;3],z:[f64;3]|std::array::from_fn(|i|a[i]-z[i]);
        let cross=|a:[f64;3],z:[f64;3]|-> [f64;3] {std::array::from_fn(|i|a[(i+1)%3]*z[(i+2)%3]-a[(i+2)%3]*z[(i+1)%3])};
        let a=sub(p[0][1],p[0][0]);let z=sub(p[1][1],p[1][0]);let d=sub(p[1][0],p[0][0]);
        let n=cross(a,z);let denominator=super::dot(&n,&n)?;
        if denominator<=0.{return Err("E_UNIDENTIFIED: current original finite material edges intersect in no unique line point".into());}
        let t=[super::dot(&cross(d,z),&n)?/denominator,super::dot(&cross(d,a),&n)?/denominator];
        if !t.iter().all(|x|*x>0.&&*x<1.){
            return Err("E_UNIDENTIFIED: current edge material crossing leaves its original open segment".into());
        }
        Ok(t)
    }
    pub fn incremental(&self,tangent:&[Value],state:expression::State<'_>,start:expression::State<'_>,work:bool,
        program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Sparse)>{
        if start.time.is_none()||state.time.is_none()||tangent.len()!=3{
            return Err("E_CLOCK: actual edge material increments require a start and end in the signed tangent frame".into());
        }
        let result=b.with_live_scope(|b|->Result<_>{
            let params=self.numerical_parameters(state,program,b,c)?;let mut value=0.;
            let mut rows=BTreeMap::<usize,f64>::new();
            for (axis,term) in tangent.iter().enumerate(){
                let basis=expression::scalar(term,state,program,b,c)?;
                if basis==0.{continue;}
                for (side,pair) in self.endpoints.iter().enumerate(){
                    let t=params[side];let sign=if side==0{1.}else{-1.};
                    for (k,point) in pair.iter().enumerate(){
                        let weight=if k==0{1.-t}else{t};let source=point[axis];
                        let from=expression::scalar(source,start,program,b,c)?;
                        let to=if work&&k==0{
                            // The source admission proves this exact
                            // Cartesian work column identical along an
                            // edge. Apply it once, not two rounded weights.
                            let (end,gradient)=expression::position_gradient(source,state,0.,program,b,c)?;
                            for (index,g) in gradient{
                                b.charge(16,c)?;
                                if !rows.contains_key(&index){b.reserve(128)?;}
                                *rows.entry(index).or_default()+=sign*basis*g;
                            }
                            end
                        }else{expression::scalar(source,state,program,b,c)?};
                        value+=sign*basis*weight*(to-from);
                    }
                }
            }
            let result=rows.into_iter().filter(|(_,v)|*v!=0.).collect::<Vec<_>>();
            if !value.is_finite()||result.iter().any(|(_,g)|!g.is_finite()){
                return Err("E_NUMERIC: actual current edge increment or virtual work".into());
            }
            b.reserve(bytes(result.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
            Ok((value,result))
        })?;
        b.reserve(bytes(result.1.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
        Ok(result)
    }

    pub fn observe(&self,weights:[Range;2],basis:[[Range;3];2],state:&State<'_>,n:usize,program:&Value,
        b:&mut Budget,c:&AtomicBool)->Result<Option<([Range;2],[Vec<Range>;2])>>{
        if !weights.iter().all(|v|v.defined&&v.low>0.&&v.high<1.){return Ok(None);}
        let zero=Range::exact(0.);
        let dot=|a:[Range;3],z:[Range;3]|a.into_iter().zip(z).fold(zero,|r,(x,y)|r.add(x.mul(y)));
        let mut rates=[zero;3];
        for axis in 0..3{
            let mut material=[zero;2];
            for (out,(edge,t)) in material.iter_mut().zip(self.endpoints.into_iter().zip(weights)){
                let a=interval::evaluate_with_rate(edge[0][axis],state,&|_|Ok(zero),program,b,c)?.1;
                let z=interval::evaluate_with_rate(edge[1][axis],state,&|_|Ok(zero),program,b,c)?.1;
                *out=add_range(a,z,t);
            }
            rates[axis]=material[0].sub(material[1]);
        }
        let speeds=basis.map(|row|dot(row,rates));
        b.reserve(bytes(n,2*std::mem::size_of::<Range>())?)?;
        let mut columns=[vec![zero;n],vec![zero;n]];
        for i in 0..n{
            let mut work=[zero;3];
            for (axis,out) in work.iter_mut().enumerate(){
                let a=interval::evaluate_with_coordinate_partial(self.endpoints[0][0][axis],state,i,program,b,c)?.1;
                let z=interval::evaluate_with_coordinate_partial(self.endpoints[1][0][axis],state,i,program,b,c)?.1;
                *out=a.sub(z);
            }
            for k in 0..2{
                columns[k][i]=dot(basis[k],work);
                if !columns[k][i].defined{return Ok(None);}
            }
        }
        Ok(speeds.iter().all(|v|v.defined).then_some((speeds,columns)))
    }
}
