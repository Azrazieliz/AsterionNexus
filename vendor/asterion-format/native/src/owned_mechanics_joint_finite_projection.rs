//! Same-state position complementarity for genuinely coupled original
//! finite support lanes. It is a candidate projection only: the existing
//! signed sweep and independent continuous force observer still decide
//! whether the retained path and its reactions are valid.
use super::{Constraint,expression,metric,bytes,size,Budget,Result,Value};
use std::sync::atomic::AtomicBool;

pub(super) struct Plan{
    indices:Vec<usize>,
    complementarity_iterations:usize,
}
struct Linearization{
    gap:f64,
    gradient:Vec<(usize,f64)>,
    direction:Vec<(usize,f64)>,
}

impl Plan{
    pub(super) fn read(program:&Value,rows:&[Constraint<'_>],n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let gate=&program["continuous"]["forceBalance"];
        if gate["requireFiniteLoadSupportWindows"]!=true||program["forceSolve"]["jointFiniteNormalProjection"]==false{
            return Ok(None);
        }
        let max_rows=size(&gate["maximumConstraints"])?;
        if rows.len()>max_rows||n>size(&gate["maximumCoordinates"])?{return Ok(None);}
        let mut first_support=None;
        let mut different_supports=false;
        let is_contact=|row:&Constraint<'_>|row.projection_active&&row.finite_window&&row.alpha==0.&&row.unilateral&&
            row.source["friction"]["geometryBinding"].is_object();
        let mut total=0usize;
        for row in rows.iter().filter(|row|is_contact(row)){
            b.charge(16,c)?;
            let target=&row.source["friction"]["geometryBinding"]["second"];
            let Some(name)=target["component"].as_str()else{return Ok(None);};
            let source=(name,size(&target["triangle"])?);
            if let Some(prior)=first_support{different_supports|=source!=prior;}else{first_support=Some(source);}
            total=total.checked_add(1).ok_or("E_LIMIT: actual finite lane count")?;
        }
        if total<2||!different_supports{return Ok(None);}
        let iterations=super::super::optional(&program["forceSolve"],"maximumJointFiniteNormalIterations")
            .map(size).transpose()?.unwrap_or(64);
        if iterations==0{return Err("E_LIMIT: actual positive bounded finite complementarity iteration grant".into());}
        b.reserve(bytes(total,std::mem::size_of::<usize>())?)?;
        let mut indices=Vec::new();indices.try_reserve_exact(total)?;
        for (index,row) in rows.iter().enumerate(){b.charge(4,c)?;if is_contact(row){indices.push(index);}}
        Ok(Some(Self{indices,complementarity_iterations:iterations}))
    }
    pub(super) fn includes(&self,index:usize)->bool{self.indices.binary_search(&index).is_ok()}

    #[allow(clippy::too_many_arguments)]
    pub(super) fn project(&self,rows:&[Constraint<'_>],coordinates:&mut[f64],velocity:&mut[f64],
        multipliers:&mut[f64],impulses:&mut[f64],previous:&[f64],predicted:&[f64],ballistic:Option<&[f64]>,
        time:Option<f64>,dt:f64,metric:&metric::Metric,program:&Value,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.with_live_scope(|b|{
            let count=self.indices.len();let n=coordinates.len();
            b.reserve(bytes(count,std::mem::size_of::<Linearization>()+16)?)?;
            let mut active=Vec::new();active.try_reserve_exact(count)?;
            let state=expression::State{coordinates,velocity,time};
            let mut absolute=f64::INFINITY;
            for &index in &self.indices{
                b.charge(32,c)?;
                let row=&rows[index];
                let (gap,gradient)=row.actual_gap(state,1./dt,true,program,b,c)?;
                let (_,direction)=metric.direction(&gradient,b,c)?;
                absolute=absolute.min(tolerance*row.scale);
                active.push(Linearization{gap,gradient,direction});
            }
            if absolute<=0.||!absolute.is_finite(){return Err("E_NUMERIC: actual finite position tolerance".into());}
            if metric.coordinate_diagonal(){
                // Disjoint active work coordinates under an exact input
                // diagonal metric cannot interact. Do not allocate a
                // quadratic block for distant independently driven seats.
                let coupled=b.with_live_scope(|b|{
                    b.reserve(bytes(n,1)?)?;
                    let mut touched=vec![false;n];
                    for row in &active{
                        for &(i,value) in &row.gradient{
                            b.charge(6,c)?;
                            if value==0.||metric.fixed(i){continue;}
                            if touched[i]{return Ok(true);}
                            touched[i]=true;
                        }
                    }
                    Ok(false)
                })?;
                if !coupled{return Ok(false);}
            }
            let extent=count.checked_mul(count).ok_or("E_LIMIT: actual finite position matrix")?;
            b.reserve(bytes(extent,16)?.checked_add(bytes(n,24)?)
                .ok_or("E_LIMIT: bounded joint finite position projection")?)?;
            let mut observed=vec![0.;extent];let mut symmetric=vec![0.;extent];let mut interaction=false;
            for i in 0..count{for j in 0..count{
                let value=super::super::friction::sparse_dot(&active[i].gradient,&active[j].direction,b,c)?;
                if !value.is_finite(){return Err("E_NUMERIC: finite shared original support virtual work".into());}
                observed[i*count+j]=value;
                if i!=j&&value!=0.{interaction=true;}
            }}
            if !interaction{return Ok(false);}
            let mut demand=Vec::new();demand.try_reserve_exact(count)?;
            for i in 0..count{
                let mut right=-active[i].gap;
                for (j,&row) in self.indices.iter().enumerate(){
                    b.charge(8,c)?;
                    let first=observed[i*count+j];let second=observed[j*count+i];
                    let w=if first==second{first}else{0.5*first+0.5*second};
                    symmetric[i*count+j]=w;
                    right+=w*multipliers[row];
                }
                if !right.is_finite(){return Err("E_NUMERIC: complete actual finite position block demand".into());}
                demand.push(right);
            }
            let Some(next)=super::super::initial_impact::project_finite_normal_block(&symmetric,&demand,absolute,
                self.complementarity_iterations,b,c)?else{
                // No named allocation is inferred from a singular or
                // unproved shared normal matrix. Keep the existing
                // locally projected candidate and its independent checks.
                return Ok(false);
            };
            let delta=self.indices.iter().zip(&next).map(|(&i,&value)|value-multipliers[i]).collect::<Vec<_>>();
            // Re-open unsymmetrized source work, not just the numerical
            // kernel's symmetrized proposal residual, before updating.
            use super::super::interval::Range;
            for i in 0..count{
                let mut gap=Range::exact(active[i].gap);
                for (j,&lambda) in delta.iter().enumerate(){
                    b.charge(48,c)?;
                    gap=gap.add(Range::exact(observed[i*count+j]).mul(Range::exact(lambda)));
                }
                if !gap.defined||gap.low < -absolute||next[i]>0.&&gap.high>absolute{return Ok(false);}
            }
            let mut q_delta=vec![0.;n];let mut impulse=vec![0.;n];let mut touched=vec![false;n];
            for (row,&change) in active.iter().zip(&delta){
                if change==0.{continue;}
                for &(i,axis) in &row.direction{
                    b.charge(8,c)?;q_delta[i]+=axis*change;touched[i]=true;
                }
                for &(i,axis) in &row.gradient{
                    b.charge(8,c)?;impulse[i]+=axis*change/dt;
                }
            }
            for i in 0..n{
                b.charge(12,c)?;
                if touched[i]{
                    coordinates[i]+=q_delta[i];
                    velocity[i]=if let Some(exact)=ballistic{predicted[i]+(coordinates[i]-exact[i])/dt}
                        else{(coordinates[i]-previous[i])/dt};
                }
                impulses[i]+=impulse[i];
                if !coordinates[i].is_finite()||!velocity[i].is_finite()||!impulses[i].is_finite(){
                    return Err("E_NUMERIC: actual joint finite support projection state".into());
                }
            }
            for (&index,value) in self.indices.iter().zip(next){multipliers[index]=value;}
            Ok(true)
        })
    }
}


#[cfg(test)]
mod future_projection_conditioning{
    use super::*;
    #[test]
    fn shared_dependent_normals_do_not_receive_fake_named_allocations()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let project=super::super::super::initial_impact::project_finite_normal_block;
        assert!(project(&[1.,1.,1.,1.],&[1.,1.],1e-10,32,&mut b,&c)?.is_none());
        let next=project(&[2.,1.,1.,2.],&[3.,1.],1e-10,32,&mut b,&c)?.unwrap();
        assert_eq!(next,vec![1.5,0.]);
        let open=project(&[2.,1.,1.,2.],&[-1.,0.],1e-10,32,&mut b,&c)?.unwrap();
        assert_eq!(open,vec![0.,0.]);
        Ok(())
    }
}
