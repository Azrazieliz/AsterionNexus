//! A timed planar, two-point similarity constraint for E04. Both drivers
//! are evaluated by the same world rig that supplies the depth pass.
//! There is no inferred anatomy or projection-space approximation: a prop
//! can only join two points at the same depth, within the authored scale
//! allowance. Outside the interval the exact independent track resumes.
use super::*;
use std::collections::BTreeMap;

const SCHEMA:&str="e04.planar-hold/1";

pub(super) struct Constraint {
    pub(super) sources:[usize;2],
    ids:[String;2], sockets:[[f64;2];2], grips:[[f64;2];2],
    start:usize, end:usize, factor:f64,
    held:usize, first:Option<[f64;8]>, last:Option<[f64;8]>,
    max_factor:f64, max_residual:f64,
}

impl Constraint {
    pub(super) fn read(v:&Value,duration:usize,ids:&BTreeMap<String,usize>)->Result<Self>{
        if v["schema"]!=SCHEMA||v.as_object().is_none_or(|o|o.len()!=6){
            return Err("E_TYPE: E04 two-socket constraint".into())
        }
        let start=usize::try_from(v["start"].as_u64().ok_or("E_CLOCK: E04 grip start")?)?;
        let end=usize::try_from(v["end"].as_u64().ok_or("E_CLOCK: E04 grip end")?)?;
        let factor=finite(&v["factor"])?;
        if end<start||end>=duration||factor<1.{
            return Err("E_RANGE: E04 hold interval or allowed scale factor".into())
        }
        let endpoint=|point:&Value|->Result<(String,usize,[f64;2],[f64;2])>{
            if point.as_object().is_none_or(|o|o.len()!=3){return Err("E_TYPE: E04 contact fields".into())}
            let name=operative::field(point,"source")?;
            joints::identifier(name)?;
            let index=*ids.get(name).ok_or("E_IDENTITY: E04 holder absent from shot")?;
            Ok((name.to_owned(),index,joints::anchor(&point["socket"])?,joints::anchor(&point["grip"])?))
        };
        let (left,a,sa,ga)=endpoint(&v["a"])?;
        let (right,z,sz,gz)=endpoint(&v["b"])?;
        if a==z||ga==gz{return Err("E_GEOMETRY: E04 needs distinct holders and grip points".into())}
        Ok(Self{sources:[a,z],ids:[left,right],sockets:[sa,sz],grips:[ga,gz],
            start,end,factor,held:0,first:None,last:None,max_factor:1.,max_residual:0.})
    }

    pub(super) fn apply(&mut self,prop:&mut joints::Transform,drivers:[joints::Transform;2],
                        aspect:f64,frame:usize,b:&mut Budget<'_>)->Result<()>{
        if !(self.start..=self.end).contains(&frame){return Ok(())}
        b.charge(3072,0)?;b.check()?;
        let depth=drivers[0].center[2];
        if drivers[1].center[2]!=depth{return Err("E_GEOMETRY: E04 holders must share one world depth".into())}
        let socket=|i:usize|{
            let p=drivers[i];
            let delta=p.offset(self.sockets[i],aspect);
            [p.center[0]+delta[0],p.center[1]+delta[1]]
        };
        let a=socket(0);
        let z=socket(1);
        let u=(self.grips[1][0]-self.grips[0][0])*aspect;
        let v=self.grips[1][1]-self.grips[0][1];
        let x=z[0]-a[0];
        let y=z[1]-a[1];
        let span=libm::sqrt(x*x+y*y);
        let local=libm::sqrt(u*u+v*v);
        if !span.is_finite()||!local.is_finite()||span<=0.||local<=0.{
            return Err("E_GEOMETRY: E04 contact points coincide or lost precision".into())
        }
        // Orthogonal, orientation-preserving fit. No shear or reflection.
        let cos=(x/span)*(u/local)+(y/span)*(v/local);
        let sin=(y/span)*(u/local)-(x/span)*(v/local);
        let height=span/local;
        let ratio=(height/prop.scale).max(prop.scale/height);
        if !height.is_finite()||height<=0.||!ratio.is_finite()||
            ratio>self.factor&&ratio/self.factor>1.+64.*f64::EPSILON{
            return Err("E_GEOMETRY: E04 hold exceeds its allowed size change".into())
        }
        prop.scale=height;prop.cos=cos;prop.sin=sin;
        let delta=prop.offset(self.grips[0],aspect);
        prop.center=[a[0]-delta[0],a[1]-delta[1],depth];
        if prop.center.iter().any(|n|!n.is_finite()){
            return Err("E_NUMERIC: E04 held prop transform".into())
        }
        // Check the actual fitted transform back at *both* contacts in
        // units of the grip span, not absolute screen/world coordinates.
        for (i,p) in [a,z].iter().enumerate(){
            let q=prop.offset(self.grips[i],aspect);
            for axis in 0..2{
                let residual=(prop.center[axis]+q[axis]-p[axis]).abs()/span;
                if !residual.is_finite()||residual>256.*f64::EPSILON{
                    return Err("E_GEOMETRY: E04 two-point constraint lost precision".into())
                }
                self.max_residual=self.max_residual.max(residual);
            }
        }
        self.max_factor=self.max_factor.max(ratio);
        let sample=[a[0],a[1],z[0],z[1],depth,height,cos,sin];
        self.first.get_or_insert(sample);
        self.last=Some(sample);
        self.held+=1;
        Ok(())
    }

    pub(super) fn evidence(&self)->Value{
        json!({"schema":SCHEMA,"sources":self.ids,"start":self.start,"end":self.end,
            "factor":self.factor,"held":self.held,"first":self.first,"last":self.last,
            "peakFactor":self.max_factor,"peakRelativeError":self.max_residual})
    }
}
