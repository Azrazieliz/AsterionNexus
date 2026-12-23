//! Reciprocal operator-split drag against two actual adjacent wet reservoirs.
//! Spatial weights are frozen within one certified substep and independently
//! limited along its continuous trajectory. This is not a displaced solid.
use super::*;

pub(super) struct Support{
    cells:Vec<usize>,pub residence:[f64;2],maximum_weight_sweep:f64,
    spacing:f64,left_center:Range,body_center:Range,exact_origin:f64,origin_index:usize,geometry_bounds:[f64;2],
}
impl Support{
    pub(super) fn read(record:&Value,cell:usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let sweep=real(&record["maximumWeightSweepPerSubstep"])?;
        if record.as_object().is_none_or(|v|v.len()!=3)||!(0.<sweep&&sweep<=1.){
            return Err("E_SCOPE: actual distinct wet tracer support and positive signed weight sweep".into());
        }
        let cells=match record["schema"].as_str(){
            Some("asterion.native-two-cell-immersed-drag-support/1")=>{
                let neighbour=size(&record["neighbourCell"])?;
                if neighbour==cell{return Err("E_SCOPE: actual distinct adjacent wet tracer cells".into());}
                b.reserve(64)?;
                vec![cell.min(neighbour),cell.max(neighbour)]
            },
            Some("asterion.native-wet-lane-immersed-drag-support/1")=>{
                let values=record["cells"].as_array().filter(|v|v.len()>=2&&v.len()<=maximum)
                    .ok_or("E_LIMIT: actual signed support lane bounded by native grid cells")?;
                b.reserve(bytes(values.len(),32)?)?;
                let mut cells=Vec::new();cells.try_reserve_exact(values.len())?;
                for v in values{
                    b.charge(16,c)?;
                    let index=size(v)?;
                    if cells.last().is_some_and(|&prev|prev>=index){
                        return Err("E_BINDING: strictly ordered actual wet lane cell identities".into());
                    }
                    cells.push(index);
                }
                if cells.binary_search(&cell).is_err(){return Err("E_BINDING: actual native reservoir origin is outside the wet lane".into());}
                cells
            },
            _=>return Err("E_SCOPE: actual admitted two-cell or ordered wet support schema".into()),
        };
        Ok(Self{cells,residence:[0.;2],maximum_weight_sweep:sweep,spacing:0.,
            left_center:Range::exact(0.),body_center:Range::exact(0.),exact_origin:0.,origin_index:0,geometry_bounds:[0.;2]})
    }
    pub(super) fn locate(&mut self,grid:&Value,origin:[f64;2],spacing:[f64;2],axes:[usize;2],extent:[usize;2],
        lane:usize,lower:[f64;3],upper:[f64;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let left=self.cells[0];
        let right=*self.cells.last().ok_or("E_BINDING: actual signed wet lane endpoints")?;
        let [columns,rows]=extent;
        for pair in self.cells.windows(2){
            b.charge(32,c)?;
            if pair[1]/columns>=rows||
                (if lane==0{pair[1]-pair[0]!=1||pair[0]/columns!=pair[1]/columns}else{pair[1]-pair[0]!=columns}){
                return Err("E_BINDING: contiguous neighbour cells on the enrolled native horizontal tracer axis".into());
            }
        }
        if let Some(baffles)=grid["stationaryBaffles"].as_array(){
            for row in baffles{
                b.charge(48,c)?;
                let low=size(&row["lowerCell"])?;
                if size(&row["axis"])?==lane&&low<right&&self.cells.binary_search(&low).is_ok(){
                    return Err("E_SCOPE: wet tracer support cannot cross a signed solid baffle".into());
                }
            }
        }
        let s=Range::exact;
        let at=if lane==0{left%columns}else{left/columns};
        self.spacing=spacing[lane];
        self.exact_origin=origin[lane];self.origin_index=at;
        self.geometry_bounds=[lower[axes[lane]],upper[axes[lane]]];
        let h=s(self.spacing);let half=h.mul(s(0.5));
        self.left_center=s(origin[lane]).add(s(at as f64).mul(h));
        let axis=axes[lane];
        self.body_center=s(lower[axis]).mul(s(0.5)).add(s(upper[axis]).mul(s(0.5)));
        let last_center=self.left_center.add(h.mul(s((self.cells.len()-1)as f64)));
        let lower_centre=self.left_center.sub(self.body_center);
        let upper_centre=last_center.sub(self.body_center);
        let lower_surface=self.left_center.sub(half).sub(s(lower[axis]));
        let upper_surface=last_center.add(half).sub(s(upper[axis]));
        if [lower_centre,upper_centre,lower_surface,upper_surface].iter().any(|r|!r.defined){
            return Err("E_NUMERIC: actual ordered wet-lane tracer footprint".into());
        }
        self.residence=[lower_centre.high.max(lower_surface.high),upper_centre.low.min(upper_surface.low)];
        if self.residence[0]>=self.residence[1]{return Err("E_EVIDENCE: actual rigid tracer cannot fit its wet-lane interpolation span".into());}
        Ok(())
    }
    pub(super) fn substep_bound(&self,body_speed:f64,water_speed:f64,duration:f64)->f64{
        let speed=body_speed.abs().max(water_speed.abs());
        if speed==0.{duration}else{duration.min((0.5*self.maximum_weight_sweep*self.spacing)/speed)}
    }
    pub(super) fn receipt(&self)->Value{
        json!({"cells":self.cells,"maximumWeightSweepPerSubstep":self.maximum_weight_sweep,
            "spatialRule":"locally linear sampling of actual adjacent grid centres in one signed wet lane",
            "eachSubstepFreezesWeights":true,"displacedVolumeModel":false})
    }
    pub(super) fn cells(&self)->&[usize]{&self.cells}

    fn active_pair(&self,displacement:f64,b:&mut Budget,c:&AtomicBool)->Result<([usize;2],Range)>{
        let s=Range::exact;
        let continuous=self.body_center.add(s(displacement)).sub(self.left_center).div(s(self.spacing));
        if !continuous.defined||continuous.low<=0.||continuous.high>=(self.cells.len()-1)as f64{
            return Err("E_EVIDENCE: actual interpolated drag starts outside its signed wet lane".into());
        }
        let offset=continuous.low.floor() as usize;
        let (offset,weight)=if offset==continuous.high.floor() as usize{
            (offset,continuous.sub(s(offset as f64)))
        }else{
            // Exact binary input decides the side even when two directed
            // floating enclosures meet at a shared cell centre.
            b.with_live_scope(|b|->Result<(usize,Range)>{
                use crate::owned_mechanics::affine_impact::dyadic_scaled as d;
                use num_bigint::{BigInt,Sign};
                b.reserve(8192)?;b.charge(2048,c)?;
                let width=d(self.spacing)<<1usize;
                let local=d(self.geometry_bounds[0])+d(self.geometry_bounds[1])+((d(displacement)-d(self.exact_origin))<<1usize)
                    - &width*BigInt::from(self.origin_index);
                if local.sign()!=Sign::Plus||width.sign()!=Sign::Plus{return Err("E_EVIDENCE: exact positive wet-lane coordinate".into());}
                let integer=&local/&width;
                let (sign,digits)=integer.to_u64_digits();
                if sign==Sign::Minus||digits.len()>1{return Err("E_LIMIT: exact wet-lane local cell ordinal".into());}
                let index=usize::try_from(digits.first().copied().unwrap_or(0))?;
                let weight=if local%width==BigInt::from(0){s(0.)}else{continuous.sub(s(index as f64))};
                Ok((index,weight))
            })?
        };
        if !weight.defined||offset>=self.cells.len()-1{return Err("E_EVIDENCE: exact interior original lane support".into());}
        let weight=Range::interval(weight.low.max(0.),weight.high.min(1.));
        if !weight.defined{return Err("E_EVIDENCE: actual interpolated tracer coefficient".into());}
        Ok(([self.cells[offset],self.cells[offset+1]],weight))
    }

    pub(super) fn exchange(&self,plan:&Plan<'_>,before:State,water:&mut [[f64;4]],old:&[[f64;4]],bed:&[f64],
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<((State,Range,Range),[usize;2])>{
        self.exchange_with_clearance(plan,before,water,old,bed,&|_,_,_,_,_|Ok(None),vertical,area,dt,b,c)
    }
    pub(super) fn exchange_with_clearance(&self,plan:&Plan<'_>,before:State,water:&mut [[f64;4]],old:&[[f64;4]],bed:&[f64],
        clearance:&dyn Fn(usize,f64,Range,&mut Budget,&AtomicBool)->Result<Option<(Range,Range)>>,
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<((State,Range,Range),[usize;2])>{
        b.charge(1024,c)?;
        let s=Range::exact;
        let(cells,position)=self.active_pair(before.displacement,b,c)?;
        let [left,right]=cells;
        let depth_at=|id:usize|->Result<[f64;4]>{
            let q=water.get(id).ok_or("E_BINDING: actual neighbouring wet reservoir")?;
            if q[0]<=0.{return Err("E_EVIDENCE: actual wet-lane drag needs a positive reservoir".into());}
            Ok(*q)
        };
        let mut stages=[depth_at(left)?,depth_at(right)?];
        let w=position.low*0.5+position.high*0.5;
        let weights=[1.-w,w];
        let directed_weights=[s(1.).sub(position),position];
        let axis=if plan.lane==0{1}else{3};
        let before_water=stages.map(|q|q[axis]/q[0]);
        let m=stages.map(|q|plan.density*area*q[0]);
        let inverse=1./plan.mass+weights[0]*weights[0]/m[0]+weights[1]*weights[1]/m[1];
        let rate=plan.drag*inverse;
        let sample=weights[0]*before_water[0]+weights[1]*before_water[1];
        let difference=sample-before.velocity;
        if [dt,inverse,rate,sample,m[0],m[1],difference].iter().any(|x|!x.is_finite())
            ||dt<=0.||inverse<=0.||rate<=0.||m.iter().any(|x|*x<=0.){
            return Err("E_NUMERIC: actual finite two-cell drag mobility".into());
        }
        let transfer=-libm::expm1(-rate*dt);
        let impulse=difference*transfer/inverse;
        let new_velocity=before.velocity+impulse/plan.mass;
        let equilibrium=before.velocity+difference/(inverse*plan.mass);
        let displacement=before.displacement+equilibrium*dt+(before.velocity-equilibrium)*(transfer/rate);
        let q0=stages.map(|q|q[axis]);
        for i in 0..2{
            stages[i][axis]-=weights[i]*impulse/(plan.density*area);
        }
        if ![displacement,new_velocity,stages[0][axis],stages[1][axis]].iter().all(|v|v.is_finite()){
            return Err("E_NUMERIC: actual coupled two-cell drag outputs".into());
        }
        let mw=stages.map(|q|s(plan.density).mul(s(area)).mul(s(q[0])));
        let u0:[Range;2]=std::array::from_fn(|i|s(q0[i]).div(s(stages[i][0])));
        let u1:[Range;2]=std::array::from_fn(|i|s(stages[i][axis]).div(s(stages[i][0])));
        let velocity=s(before.velocity);let solid=s(plan.mass);
        let mobility=s(1.).div(solid).add(directed_weights[0].square().div(mw[0])).add(directed_weights[1].square().div(mw[1]));
        let decay_rate=s(plan.drag).mul(mobility);
        let decayed=interval::exp_range(decay_rate.mul(s(dt)).neg(),b,c)?;
        let relative=directed_weights[0].mul(u0[0]).add(directed_weights[1].mul(u0[1])).sub(velocity);
        let steady=velocity.add(relative.div(solid.mul(mobility)));
        let relative_after=directed_weights[0].mul(u1[0]).add(directed_weights[1].mul(u1[1])).sub(s(new_velocity));
        let body=solid.mul(s(new_velocity).sub(velocity));
        let water_jump:[Range;2]=std::array::from_fn(|i|mw[i].mul(u1[i].sub(u0[i])));
        let momentum=body.add(water_jump[0]).add(water_jump[1]);
        let law=relative_after.sub(relative.mul(decayed)).div(mobility);
        let balanced=|v:Range,bound:f64|v.defined&&v.low>= -bound&&v.high<=bound;
        if !balanced(momentum,plan.maximum_residual)||!balanced(law,plan.maximum_residual)
            ||(0..2).any(|i|!balanced(water_jump[i].add(directed_weights[i].mul(body)),plan.maximum_residual)){
            return Err("E_EVIDENCE: original two-cell drag shares do not conserve actual physical momentum".into());
        }
        let expected_position=displacement_at(s(before.displacement),velocity,steady,decay_rate,dt,b,c)?;
        if !balanced(s(displacement).sub(expected_position),plan.maximum_position){
            return Err("E_EVIDENCE: independent two-cell coupled trajectory displacement".into());
        }
        let sweep=s(self.spacing).mul(s(self.maximum_weight_sweep));
        let safety=[self.residence[0].max(s(before.displacement).sub(sweep).high),
            self.residence[1].min(s(before.displacement).add(sweep).low)];
        if !sweep.defined||!(safety[0]<displacement&&displacement<safety[1]){
            return Err("E_EVIDENCE: immersed trajectory leaves its signed continuous two-cell weight sweep".into());
        }
        certify_residence(safety,s(before.displacement),velocity,steady,decay_rate,dt,plan.residence_depth,b,c)?;
        // Prove submersion for every original footprint that the entire
        // certified displacement envelope might intersect, not just the two
        // source centres that supplied the initially sampled drag velocity.
        let directed=swept_displacement(s(before.displacement),velocity,steady,decay_rate,dt,plan.residence_depth,b,c)?;
        let swept=Range::interval(directed.low.min(displacement).max(safety[0]),directed.high.max(displacement).min(safety[1]));
        if !swept.defined{return Err("E_EVIDENCE: actual liquid lane tracer has no resolved swept corridor".into());}
        let w=plan.world_axis;
        let potential_footprint=[s(plan.lower[w]).add(s(swept.low)),s(plan.upper[w]).add(s(swept.high))]
            .map(|x|x.sub(self.left_center).div(s(self.spacing)).add(s(0.5)));
        if potential_footprint.iter().any(|r|!r.defined){return Err("E_NUMERIC: actual wet-lane body footprint".into());}
        let lower=potential_footprint[0].low.max(0.);
        let first=(lower.floor() as usize).saturating_sub(usize::from(lower==lower.floor()));
        let last=(potential_footprint[1].high.max(0.).floor() as usize).min(self.cells.len()-1);
        for i in first..=last{
            b.charge(64,c)?;
            let cell=self.cells[i];
            let depth=depth_at(cell)?[0].min(old.get(cell).ok_or("E_BINDING: actual earlier liquid stage")?[0]);
            let local=*bed.get(cell).ok_or("E_BINDING: actual neighbouring liquid bed")?;
            let (head,floor)=clearance(cell,depth,swept,b,c)?.unwrap_or_else(||(s(local).add(s(depth)),s(local)));
            plan.verify_clearance(head,floor,vertical)?;
        }
        let energy_before=solid.mul(velocity.square()).add(mw[0].mul(u0[0].square())).add(mw[1].mul(u0[1].square())).mul(s(0.5));
        let energy_after=solid.mul(s(new_velocity).square()).add(mw[0].mul(u1[0].square())).add(mw[1].mul(u1[1].square())).mul(s(0.5));
        let dissipated=energy_before.sub(energy_after);
        let expected=s(0.5).div(mobility).mul(relative.square()).mul(s(1.).sub(decayed.square()));
        if !balanced(dissipated.sub(expected),plan.maximum_energy)||dissipated.low< -plan.maximum_energy{
            return Err("E_EVIDENCE: actual two-cell drag transition does not establish passive energy exchange".into());
        }
        water[left]=stages[0];water[right]=stages[1];
        Ok(((State{displacement,velocity:new_velocity},body,dissipated),cells))
    }
}

#[cfg(test)]
mod future_signed_wet_lane_fixtures{
    use super::*;
    #[test]
    fn actual_tracer_body_crosses_a_cell_boundary_before_entering_a_raised_patch()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let mut plan=Plan{name:"boundary-tracer",cell:0,lane:0,world_axis:0,
            entry:State{displacement:0.,velocity:0.6},coordinates:vec![],lower:[0.85,0.12,0.35],upper:[0.95,0.22,0.45],
            residence:[0.;2],mass:1.,density:1.,drag:1.,maximum_residual:1e-8,maximum_energy:1e-8,
            maximum_position:1e-8,minimum_submersion:0.1,residence_depth:20,displacement:None,yaw:None,rotor:None,cross:None,pair:Some(Support::read(
                &json!({"schema":"asterion.native-two-cell-immersed-drag-support/1","neighbourCell":1,"maximumWeightSweepPerSubstep":0.4}),
                0,4,&mut b,&c)?)};
        plan.locate(&json!({"rows":2,"columns":2}),[0.5,0.5],[1.,1.],[0,2],&mut b,&c)?;
        let mut water=[[0.25,0.,0.,0.];4];let original=water;
        let touched=std::cell::Cell::new(0u8);
        let probe=|cell:usize,_:f64,swept:Range,_:&mut Budget,_:&AtomicBool|->Result<Option<(Range,Range)>>{
            touched.set(touched.get()|(1<<cell));
            let x=plan.corridor(1,swept)?[0];
            // Actual raised half-cell starts at x=1.25 in the right cell.
            // The directed body enters x>=1 without reaching that patch.
            let floor=if cell==1&&x.high>=1.25{0.75}else{0.};
            Ok(Some((Range::exact(0.5),Range::exact(floor))))
        };
        let ((end,impulse,energy),cells)=plan.exchange_pair_with_clearance(plan.entry,&mut water,&original,&[0.;4],&probe,1,1.,0.28,&mut b,&c)?;
        assert_eq!(cells,[0,1]);assert_eq!(touched.get(),3);
        assert!(plan.upper[0]+end.displacement>1.&&plan.upper[0]+end.displacement<1.25);
        assert!(energy.low>0.&&impulse.high<0.);
        assert!((end.velocity+water[0][1]+water[1][1]-0.6).abs()<1e-9);
        let old=water;
        let blocking=|cell:usize,_:f64,_:Range,_:&mut Budget,_:&AtomicBool|->Result<Option<(Range,Range)>>{
            Ok(Some((Range::exact(0.5),Range::exact(if cell==1{0.75}else{0.}))))
        };
        assert!(plan.exchange_pair_with_clearance(plan.entry,&mut water,&old,&[0.;4],&blocking,1,1.,0.28,&mut b,&c).is_err());
        assert_eq!(water,old);
        Ok(())
    }
    #[test]
    fn actual_middle_centre_switches_native_liquid_reservoirs_without_losing_momentum()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<27);
        let mut plan=Plan{name:"authored-tracer",cell:1,lane:0,world_axis:0,
            entry:State{displacement:0.,velocity:0.6},coordinates:vec![],lower:[0.875,0.25,-0.125],upper:[1.125,0.5,0.125],
            residence:[0.;2],mass:1.,density:1.,drag:2.,maximum_residual:1e-8,maximum_energy:1e-8,
            maximum_position:1e-8,minimum_submersion:0.1,residence_depth:20,displacement:None,yaw:None,rotor:None,cross:None,pair:Some(Support::read(
                &json!({"schema":"asterion.native-wet-lane-immersed-drag-support/1","cells":[0,1,2,3],"maximumWeightSweepPerSubstep":0.35}),
                1,8,&mut b,&c)?)};
        let grid=json!({"rows":2,"columns":4});
        plan.locate(&grid,[0.;2],[1.;2],[0,2],&mut b,&c)?;
        let mut liquid=[[1.,0.,0.,0.];8];
        let exact=plan.pair.as_ref().unwrap().active_pair(0.,&mut b,&c)?;
        assert_eq!(exact.0,[1,2]);assert_eq!(exact.1.low,0.);assert_eq!(exact.1.high,0.);
        let original=liquid;
        let((first,_,_),cells)=plan.exchange_pair(State{displacement:-0.125,velocity:0.6},&mut liquid,&original,&[0.;8],1,1.,0.3,&mut b,&c)?;
        assert_eq!(cells,[0,1]);assert!(first.displacement>0.0);
        let previous=liquid;
        let((after,_,_),cells)=plan.exchange_pair(first,&mut liquid,&previous,&[0.;8],1,1.,0.2,&mut b,&c)?;
        assert_eq!(cells,[1,2]);assert!(liquid[2][1]>0.);
        assert!((after.velocity+liquid.iter().map(|q|q[1]).sum::<f64>()-0.6).abs()<1e-10);
        let mut crossed=grid;
        crossed["stationaryBaffles"]=json!([{"axis":0,"lowerCell":1}]);
        assert!(plan.locate(&crossed,[0.;2],[1.;2],[0,2],&mut b,&c).is_err());
        Ok(())
    }
}
