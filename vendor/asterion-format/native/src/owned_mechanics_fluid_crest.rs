//! Typed source trajectories for zero-thickness crests with a fixed
//! footprint and driven top edge. The same two native world coordinates
//! drive the posed mesh and the finite-volume hydrostatic face datum.
use super::{array,cycle,real,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

pub(super) struct Track<'a>{
    pub(super) component:&'a str,pub(super) coordinates:[usize;2],
    pub(super) key:&'a[Value],minimum_height:f64,maximum_sweep:f64,
}
pub(super) struct Crests<'a>{rows:BTreeMap<(usize,usize),Track<'a>>,controls:BTreeMap<usize,(&'a str,u64,&'a[Value])>}
impl<'a>Crests<'a>{
    pub(super) fn read(input:&'a Value,bindings:&[Value],original:&[f64],axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut result=Self{rows:BTreeMap::new(),controls:BTreeMap::new()};
        let times=array(&input["times"])?;
        for row in input["channel"]["grid"]["stationaryBaffles"].as_array().into_iter().flatten(){
            let Some(v)=row.get("drivenTop")else{continue;};
            b.charge(128,c)?;b.reserve(640)?;
            if v["schema"]!="asterion.native-prescribed-shallow-liquid-crest/1"||v.as_object().is_none_or(|m|m.len()!=5)
                ||row["allowOvertopping"]!=true{
                return Err("E_SCOPE: an actual prescribed zero-thickness crest deliberately admits hydrostatic overtopping".into());
            }
            let index=(size(&row["axis"])?,size(&row["lowerCell"])?);
            let component=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual driven crest component")?;
            let ids=v["coordinates"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: the actual original two top vertex coordinates")?;
            let coordinates=[size(&ids[0])?,size(&ids[1])?];
            let key=v["heightsMetres"].as_array().filter(|v|v.len()==times.len()&&!v.is_empty())
                .ok_or("E_CLOCK: actual driven crest source keys cover the complete exact time schedule")?;
            let minimum_height=real(&v["minimumHeightAboveBottomMetres"])?;
            let maximum_sweep=real(&v["maximumHydraulicSweepMetresPerSubstep"])?;
            if minimum_height<=0.||maximum_sweep<=0.||coordinates[0]>=coordinates[1]{return Err("E_SCOPE: actual ordered distinct crest coordinates and positive clearance".into());}
            for height in key{b.charge(32,c)?;real(height)?;}
            if input["periodic"]==true&&key.first()!=key.last(){
                return Err("E_CLOCK: a repeating liquid crest must return to its original exact source height".into());
            }
            for coord in coordinates{
                let target=bindings.get(coord).ok_or("E_BINDING: driven crest coordinate missing from native source")?;
                if target["kind"]!="component"||target["id"]!=component||target["axis"].as_u64()!=Some(u64::try_from(axis)?)
                    ||target["frame"]!="world"||target["unit"]!="m"||original.get(coord).copied()!=Some(real(&key[0])?){
                    return Err("E_BINDING: driven crest keys must match the actual opening native world coordinates".into());
                }
                let vertex=target["vertex"].as_u64().ok_or("E_BINDING: original crest vertex identity")?;
                if let Some((old_component,old_vertex,old_time))=result.controls.get(&coord){
                    if *old_component!=component||*old_vertex!=vertex||*old_time!=key.as_slice(){
                        return Err("E_BINDING: a shared moving crest vertex cannot have two histories".into());
                    }
                }else{result.controls.insert(coord,(component,vertex,key.as_slice()));}
            }
            if result.rows.insert(index,Track{component,coordinates,key,minimum_height,maximum_sweep}).is_some(){
                return Err("E_BINDING: two prescribed heights do not control the same actual grid face".into());
            }
        }
        Ok(result)
    }
    pub(super) fn is_empty(&self)->bool{self.rows.is_empty()}
    pub(super) fn count(&self)->usize{self.rows.len()}
    pub(super) fn scope(&self,coordinate:usize)->Option<&str>{self.controls.get(&coordinate).map(|r|r.0)}
    pub(super) fn source_vertex(&self,coordinate:usize)->Option<u64>{self.controls.get(&coordinate).map(|r|r.1)}
    pub(super) fn get(&self,key:(usize,usize))->Option<&Track<'a>>{self.rows.get(&key)}
    pub(super) fn faces(&self)->impl Iterator<Item=(&(usize,usize),&Track<'a>)>{self.rows.iter()}
    pub(super) fn initialize_pose(&self,key:usize,pose:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (&axis,&(_,_,heights)) in &self.controls{
            b.charge(40,c)?;
            pose[axis]=real(heights.get(key).ok_or("E_CLOCK: native crest interpolation key is unavailable")?)?;
        }
        Ok(())
    }
    pub(super) fn initialize_velocity(&self,times:&[Value],velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.is_empty(){return Ok(());}
        let (_,duration)=cycle::clock_projection(&times[0],&times[1])?;
        for (&axis,&(_,_,heights)) in &self.controls{
            b.charge(32,c)?;
            let value=(real(&heights[1])?-real(&heights[0])?)/duration;
            let actual=velocity[axis];
            if !value.is_finite()||(value-actual).abs()>64.*f64::EPSILON*value.abs().max(actual.abs()).max(1.){
                return Err("E_BINDING: actual opening native crest velocity differs from its prescribed world trajectory".into());
            }
        }
        Ok(())
    }
    pub(super) fn validate_geometry(&self,baffles:&super::grid::BarrierMap,b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (&k,track) in &self.rows{
            let barrier=baffles.get(&k).ok_or("E_BINDING: actual prescribed crest lacks its verified original geometry")?;
            for key in track.key{
                b.charge(48,c)?;
                let height=super::interval::Range::exact(real(key)?).sub(super::interval::Range::exact(barrier.bottom));
                if !height.defined||height.low<track.minimum_height{
                    return Err("E_EVIDENCE: actual moving crest approaches or crosses its fixed original bottom edge".into());
                }
            }
        }
        Ok(())
    }
    fn span(track:&Track<'_>,step:usize)->Result<(f64,f64,super::interval::Range)>{
        let a=real(track.key.get(step).ok_or("E_CLOCK: actual moving crest source start")?)?;
        let z=real(track.key.get(step+1).ok_or("E_CLOCK: actual moving crest source end")?)?;
        let delta=if z==a{super::interval::Range::exact(0.)}else{
            super::interval::Range::exact(z).sub(super::interval::Range::exact(a))
        };
        if !delta.defined{return Err("E_NUMERIC: actual moving crest source displacement interval".into());}
        Ok((a,z,delta))
    }
    pub(super) fn substep_bound(&self,step:usize,duration:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        use super::interval::Range;
        let mut admitted=duration;
        for track in self.rows.values(){
            b.charge(96,c)?;
            let (_,_,change)=Self::span(track,step)?;
            let travel=change.low.abs().max(change.high.abs());
            if travel==0.{continue;}
            let limit=Range::exact(track.maximum_sweep).mul(Range::exact(duration)).div(Range::exact(travel));
            if !limit.defined||limit.low<=0.{return Err("E_NUMERIC: actual hydraulic crest motion substep bound".into());}
            // Account for conversion of elapsed substep times to the bounded
            // normalized source coordinate in the independent sweep check.
            let clock_error=Range::exact(duration).mul(Range::exact(16.*f64::EPSILON));
            let safe=limit.sub(clock_error);
            if !safe.defined||safe.low<=0.{return Err("E_NUMERIC: moving crest sweep is narrower than the resolved finite-volume clock".into());}
            admitted=admitted.min(safe.low);
        }
        Ok(admitted)
    }
    pub(super) fn sample(&self,step:usize,phase:[f64;2],out:&mut super::grid::BarrierMap,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        use super::interval::Range;
        if phase.iter().any(|v|!v.is_finite()||!(0. ..=1.).contains(v))||phase[0]>=phase[1]{
            return Err("E_CLOCK: actual finite-volume moving crest source subinterval".into());
        }
        let mut observed=0f64;
        for (&key,track) in &self.rows{
            b.charge(192,c)?;
            let barrier=out.get_mut(&key).ok_or("E_BINDING: actual numerical driven crest geometry")?;
            let (a,z,change)=Self::span(track,step)?;
            let portion=Range::exact(phase[1]).sub(Range::exact(phase[0]));
            let sweep=portion.mul(change);
            let maximum=sweep.low.abs().max(sweep.high.abs());
            if !sweep.defined||maximum>track.maximum_sweep{
                return Err("E_EVIDENCE: actual signed moving crest hydraulic sweep exceeds its finite-volume substep grant".into());
            }
            observed=observed.max(maximum);
            let center=phase[0]*0.5+phase[1]*0.5;
            let top=a+(z-a)*center;
            if !top.is_finite()||top<=barrier.bottom{return Err("E_EVIDENCE: actual sampled moving crest left its vertical source domain".into());}
            barrier.top=top;
        }
        Ok(observed)
    }

}
pub(super) fn slice_for_stage(source:&mut Value,step:usize)->Result<()>{
    if let Some(rows)=source.get_mut("channel").and_then(|v|v.get_mut("grid"))
        .and_then(|v|v.get_mut("stationaryBaffles")).and_then(Value::as_array_mut){
        for row in rows{
            if row["drivenTop"].is_null(){continue;}
            let keys=array(&row["drivenTop"]["heightsMetres"])?;
            let values=keys.get(step..=step+1).ok_or("E_CLOCK: complete original driven crest state across the durable window")?;
            let actual=json!(values);
            row["drivenTop"]["heightsMetres"]=actual;
        }
    }
    Ok(())
}
