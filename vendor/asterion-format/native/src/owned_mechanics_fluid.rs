//! File-owned Saint-Venant channel dynamics for E04. The same numerical
//! mass and tracer flux cross each finite-volume face once. The resulting
//! actual heights can drive explicitly bound native surface coordinates.
use super::{bytes,cycle,interval,real,size,Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

#[path="owned_mechanics_fluid_grid.rs"]mod grid;
#[path="owned_mechanics_fluid_crest.rs"]mod crest;
#[path="owned_mechanics_fluid_energy.rs"]mod energy;
#[path="owned_mechanics_fluid_momentum.rs"]mod momentum;
#[path="owned_mechanics_fluid_particle_momentum.rs"]mod particle_momentum;
#[path="owned_mechanics_fluid_drive.rs"]mod drive;
#[path="owned_mechanics_fluid_particle.rs"]mod particle;
#[path="owned_mechanics_fluid_fleet.rs"]mod fleet;
#[path="owned_mechanics_fluid_planar_hull.rs"]mod planar;
#[path="owned_mechanics_fluid_bottom.rs"]mod bottom;
#[path="owned_mechanics_environment_pressure.rs"]mod environment_pressure;
const CONSERVED_DYE:&str="asterion.conserved-liquid-material-projection/1";
const CONSERVED_DYE_INTERPOLATION:&str="conserved-volume-linear";
type State=[f64;3]; // depth, discharge density, passive volume fraction × depth
fn read(v:&Value)->Result<State>{
    let v=v.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual fluid depth, discharge and tracer mass")?;
    Ok([real(&v[0])?,real(&v[1])?,real(&v[2])?])
}
fn primitive([h,q,d]:State,g:f64,floor:f64)->Result<(State,f64)>{
    if !h.is_finite()||h<floor||!q.is_finite()||!d.is_finite()||d<0.||d>h{
        return Err("E_EVIDENCE: fluid state left its admitted positive-depth and dye bounds".into());
    }
    if h==0.{
        if q==0.&&d==0.{return Ok(([0.;3],0.));}
        return Err("E_EVIDENCE: dry liquid cell cannot retain unowned momentum or tracer".into());
    }
    let velocity=q/h;
    let flux=[q,velocity*q+0.5*g*h*h,velocity*d];
    let speed=velocity.abs()+libm::sqrt(g*h);
    if flux.iter().any(|x|!x.is_finite())||!speed.is_finite(){return Err("E_NUMERIC: actual liquid flux or wave speed".into());}
    Ok((flux,speed))
}
fn interface(a:State,z:State,g:f64,floor:f64)->Result<State>{
    let (l,lw)=primitive(a,g,floor)?;let (r,rw)=primitive(z,g,floor)?;
    let wave=lw.max(rw);
    Ok(std::array::from_fn(|k|0.5*(l[k]+r[k]-wave*(z[k]-a[k]))))
}
/// Hydrostatic reconstruction assigns actual uneven-bed pressure sources
/// on each side of a single shared mass/tracer face; equal free-surface
/// heads with zero motion have no artificial flow down a bed step.
fn bed_interface(a:State,z:State,beds:[f64;2],g:f64,floor:f64)->Result<[State;2]>{
    hydrostatic_interface(a,z,beds,beds[0].max(beds[1]),g,floor)
}
// The side of a representable bed/crest must be decided by the actual
// binary64 operands, not by a twice-rounded subtraction of large bed levels.
// Two-sum retains the addition residual when the free surface rounds to
// the crest; a positive subnormal depth is not a dry cell.
fn native_head_above(bed:f64,depth:f64,crown:f64)->Result<bool>{
    let head=bed+depth;
    if !head.is_finite()||!crown.is_finite()||depth<0.{
        return Err("E_NUMERIC: actual liquid head at native crest".into());
    }
    if head!=crown{return Ok(head>crown);}
    let rounded_depth=head-bed;
    let residual=(bed-(head-rounded_depth))+(depth-rounded_depth);
    if !residual.is_finite(){return Err("E_NUMERIC: exact native liquid head residual".into());}
    Ok(residual>0.)
}
fn reconstructed_depth(depth:f64,bed:f64,crown:f64)->Result<f64>{
    if !bed.is_finite()||!crown.is_finite()||!depth.is_finite()||depth<0.||crown<bed{
        return Err("E_BINDING: actual finite nonnegative hydrostatic face depth".into());
    }
    if bed==crown{return Ok(depth);}
    if !native_head_above(bed,depth,crown)?{return Ok(0.);}
    let head=bed+depth;
    let rounded_depth=head-bed;
    let residual=(bed-(head-rounded_depth))+(depth-rounded_depth);
    let primary=head-crown;
    // Error-free difference of the rounded head and the crown.
    let bv=head-primary;let av=primary+bv;
    let correction=(head-av)+(bv-crown);
    let h=primary+(residual+correction);
    if !h.is_finite()||h<=0.||h>depth{
        return Err("E_NUMERIC: actual positive reconstructed liquid depth is not representable within original column".into());
    }
    Ok(h)
}
fn hydrostatic_interface(a:State,z:State,beds:[f64;2],crown:f64,g:f64,floor:f64)->Result<[State;2]>{
    if beds==[crown;2]{let flux=interface(a,z,g,floor)?;return Ok([flux;2]);}
    let recover=|q:State,bed:f64|->Result<State>{
        primitive(q,g,floor)?;
        if q[0]==0.{return Ok(q);}
        let h=reconstructed_depth(q[0],bed,crown)?;
        let scale=h/q[0];
        let values=[h,q[1]*scale,q[2]*scale];
        // The wet-cell storage floor is not a lower bound on an
        // interface's hydrostatically reconstructed fluid depth.
        primitive(values,g,0.)?;
        Ok(values)
    };
    let left=recover(a,beds[0])?;let right=recover(z,beds[1])?;
    let common=interface(left,right,g,0.)?;
    let mut side=[common;2];
    side[0][1]+=0.5*g*(a[0]*a[0]-left[0]*left[0]);
    side[1][1]+=0.5*g*(z[0]*z[0]-right[0]*right[0]);
    if side.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual hydrostatic bed pressure split".into());}
    Ok(side)
}
/// Exact constant-drive linear drag source update at the current
/// finite-volume substep, avoiding the cancellation in 1 - exp(-x).
fn source_integral(drag:f64,dt:f64)->Result<(f64,f64)>{
    let product=drag*dt;
    if !product.is_finite()||product<0.||!dt.is_finite()||dt<=0.{
        return Err("E_NUMERIC: actual liquid drive-and-drag clock".into());
    }
    let attenuation=libm::exp(-product);
    let impulse=if product==0.{dt}else{-libm::expm1(-product)/drag};
    if !impulse.is_finite()||impulse<=0.{return Err("E_NUMERIC: actual liquid impulse duration".into());}
    Ok((attenuation,impulse))
}

fn reflect(mut value:State)->State{value[1]=-value[1];value}
fn ledger(values:&[State],area:f64,b:&mut Budget,c:&AtomicBool)->Result<[interval::Range;2]>{
    let mut result=[interval::Range::exact(0.);2];
    for cell in values{
        b.charge(24,c)?;
        result[0]=result[0].add(interval::Range::exact(cell[0]));
        result[1]=result[1].add(interval::Range::exact(cell[2]));
    }
    Ok(result.map(|sum|sum.mul(interval::Range::exact(area))))
}
fn check_conserved(initial:[interval::Range;2],current:[interval::Range;2],bound:[f64;2])->Result<[f64;2]>{
    let mut maximum=[0.;2];
    for k in 0..2{
        let error=current[k].sub(initial[k]);
        if !error.defined||error.low< -bound[k]||error.high>bound[k]{
            return Err("E_EVIDENCE: actual liquid volume or passive tracer conservation exceeds its source tolerance".into());
        }
        maximum[k]=error.low.abs().max(error.high.abs());
    }
    Ok(maximum)
}
fn integrate(initial:&[State],reference:&[State],bed:&[f64],clock:&[Value],max_steps:usize,config:&Value,forcing:Option<&[drive::Schedule]>,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Value>,Vec<State>,[f64;2],usize,Value,Value)>{
    let mut water=initial.to_vec();
    let cells=water.len();
    if reference.len()!=cells||bed.len()!=cells||bed.iter().any(|v|!v.is_finite()){return Err("E_BINDING: exact actual liquid cell bed heights".into());}
    let mut stepped=0usize;
    let declared_floor=real(&config["minimumDepthMetres"])?;
    let dry=config["allowDryCells"]==true;
    let depth_floor=if dry{0.}else{declared_floor};
    let dx=real(&config["cellLengthMetres"])?;
    let area=dx*real(&config["channelWidthMetres"])?;
    let gravity=real(&config["gravityMetresPerSecondSquared"])?;
    let drag=real(&config["linearDragPerSecond"])?;
    let volume=real(&config["maximumVolumeResidualCubicMetres"])?;
    let tracer=real(&config["maximumTracerResidualCubicMetres"])?;
    let cfl=real(&config["courantLimit"])?;
    if !(0.<cfl&&cfl<=0.45)||max_steps==0||area<=0.||!area.is_finite()||dx<=0.||gravity<=0.||declared_floor<=0.||
        drag<0.||volume<=0.||tracer<=0.{return Err("E_SCOPE: admitted finite-volume channel numerics".into());}
    let periodic=config["boundary"]=="periodic";
    if !periodic&&config["boundary"]!="reflecting"{return Err("E_SCOPE: admitted liquid boundary is a periodic channel or a sealed reflecting channel".into());}
    let first=ledger(reference,area,b,c)?;
    let mut energy=energy::Policy::read(config,bed,gravity,area)?.map(energy::Policy::ledger);
    let mut momentum=momentum::Ledger::read(config,1)?;
    let momentum_domain=momentum::Domain{bed,barriers:None,rows:1,columns:cells,
        spacing:[dx,real(&config["channelWidthMetres"])?],wrapped:periodic,gravity,drag};
    let mut worst:[f64;2]=[0.;2];
    let mut frames=Vec::new();
    let mut flux=vec![[[0.;3];2];cells+1];
    let mut updated=vec![[0.;3];cells];
    for (key,clock_cell) in clock.windows(2).enumerate(){
        let (_,width)=cycle::clock_projection(&clock_cell[0],&clock_cell[1])?;
        let driver=real(config["accelerationMetresPerSecondSquared"].get(key).ok_or("E_SHAPE: actual channel forcing clock")?)?;
        let affine=forcing.and_then(|rows|rows.get(key)).filter(|row|row.time_varying());
        let force_cap=affine.map_or_else(||driver.abs(),|row|row.peak[0]);
        let mut elapsed=0.;
        while elapsed<width{
            if stepped==max_steps{return Err("E_LIMIT: actual bounded finite-volume liquid substeps".into());}
            stepped+=1;
            let mut maximum=0f64;
            for &cell in &water{
                b.charge(96,c)?;
                maximum=maximum.max(primitive(cell,gravity,depth_floor)?.1);
            }
            let remaining=width-elapsed;
            let dt=(cfl*dx/(maximum+force_cap*remaining)).min(remaining);
            if !dt.is_finite()||dt<=0.||elapsed+dt<=elapsed{return Err("E_NUMERIC: admitted actual liquid CFL time".into());}
            flux[0]=if periodic{bed_interface(water[cells-1],water[0],[bed[cells-1],bed[0]],gravity,depth_floor)?}
                else{let mut f=interface(reflect(water[0]),water[0],gravity,depth_floor)?;f[0]=0.;f[2]=0.;[f;2]};
            for i in 1..cells{
                b.charge(192,c)?;
                flux[i]=bed_interface(water[i-1],water[i],[bed[i-1],bed[i]],gravity,depth_floor)?;
            }
            flux[cells]=if periodic{flux[0]}else{
                let mut f=interface(water[cells-1],reflect(water[cells-1]),gravity,depth_floor)?;f[0]=0.;f[2]=0.;[f;2]
            };
            let ratio=dt/dx;let (attenuation,impulse)=source_integral(drag,dt)?;
            let velocity_drive=if let Some(row)=affine{row.numerical_impulse(elapsed,drag,dt,impulse,b,c)?[0]}else{impulse*driver};
            let mut energy_step=energy::Step::empty();
            for i in 0..cells{
                b.charge(96,c)?;
                let advected=std::array::from_fn(|k|water[i][k]+ratio*(flux[i][1][k]-flux[i+1][0][k]));
                let mut damped=advected;damped[1]*=attenuation;
                let mut next=damped;next[1]+=velocity_drive*next[0];
                if let Some(ledger)=&energy{energy_step.cell(ledger,[water[i],advected,damped,next],bed[i],b,c)?;}
                primitive(next,gravity,depth_floor)?;
                updated[i]=next;
            }
            if let Some(ledger)=&mut energy{ledger.submit(energy_step)?;}
            if let Some(ledger)=&mut momentum{
                let signed=affine.map(|row|(row,elapsed));
                ledger.observe_with_force(&water,&updated,&momentum_domain,dt,[driver,0.],signed,b,c)?;
            }
            let residual=check_conserved(first,ledger(&updated,area,b,c)?,[volume,tracer])?;
            for k in 0..2{worst[k]=worst[k].max(residual[k]);}
            std::mem::swap(&mut water,&mut updated);
            elapsed=if dt==remaining{width}else{elapsed+dt};
        }
        b.reserve(bytes(cells,256)?.checked_add(2048).ok_or("E_LIMIT: actual retained liquid cells for animation")?)?;
        frames.push(json!({"time":clock_cell[1],"state":water}));
    }
    Ok((frames,water,worst,stepped,energy.map_or(Value::Null,energy::Ledger::receipt),
        momentum.map_or(Value::Null,momentum::Ledger::receipt)))
}
fn visual_state(v:&Value)->Result<[f64;3]>{
    let v=v.as_array().filter(|v|matches!(v.len(),3|4)).ok_or("E_SHAPE: actual channel or grid liquid appearance state")?;
    Ok([real(&v[0])?,real(&v[1])?,real(&v[2])?])
}
fn dye_material_channels(config:&Value,initial:&Value,frames:&[Value],clock:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(targets)=config.get("dyeMaterialTargets")else{return Ok(Value::Null)};
    let targets=targets.as_array().ok_or("E_TYPE: actual liquid dye material slots")?;
    if targets.is_empty(){return Ok(Value::Null);}
    let component=config["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: actual liquid dye surface")?;
    let palette=|row:&Value|->Result<[f64;3]>{
        let colors=read(row)?;
        if colors.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_RANGE: actual linear liquid dye color".into());}
        Ok(colors)
    };
    let mut used=std::collections::BTreeSet::new();let mut rows=Vec::new();
    for target in targets{
        b.charge(64,c)?;
        let cell=size(&target["cell"])?;let material=size(&target["material"])?;
        if !used.insert(material){return Err("E_BINDING: exclusive actual liquid dye authority per material slot".into());}
        b.reserve(96)?;
        let clear=palette(&target["clearLinearRGB"])?;let dye=palette(&target["fullLinearRGB"])?;
        let amount_and_color=|state:&Value|->Result<([f64;2],[f64;3])>{
            let [h,_,density]=visual_state(state.as_array().and_then(|v|v.get(cell)).ok_or("E_BINDING: actual native liquid tracer cell")?)?;
            if h<0.||density<0.||density>h{return Err("E_EVIDENCE: actual conserved depth/dye state".into());}
            let fraction=if h==0.&&density==0.{0.}else{density/h};
            if !(0. ..=1.).contains(&fraction){return Err("E_EVIDENCE: actual advected dye fraction".into());}
            Ok(([h,density],std::array::from_fn(|k|(clear[k]*(1.-fraction)+dye[k]*fraction)
                .clamp(clear[k].min(dye[k]),clear[k].max(dye[k])))))
        };
        b.reserve(bytes(clock.len(),400)?.checked_add(2048).ok_or("E_LIMIT: native retained liquid tracer appearance and depth keys")?)?;
        let (first,color)=amount_and_color(initial)?;
        let mut colors=vec![color];let mut extensive=vec![first];
        colors.try_reserve_exact(frames.len())?;extensive.try_reserve_exact(frames.len())?;
        for frame in frames{
            b.charge(64,c)?;
            let (row,color)=amount_and_color(&frame["state"])?;
            extensive.push(row);colors.push(color);
        }
        rows.push(json!({"component":component,"material":material,"property":"base-color-linear-rgb",
            "interpolation":CONSERVED_DYE_INTERPOLATION,"values":colors,
            "conservedTracer":{"schema":CONSERVED_DYE,"cell":cell,"clearLinearRGB":clear,"fullLinearRGB":dye,"waterAndDyeMetres":extensive}}));
    }
    Ok(json!({"schema":"asterion.native-material-timeline/1","times":clock,"channels":rows}))
}
fn bind_conserved_dye(config:&Value,conservation:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let Some(targets)=config["dyeMaterialTargets"].as_array().filter(|v|!v.is_empty())else{return Ok(());};
    let rows=array(&conservation["dyeMaterialChannels"]["channels"])?;
    let frames=array(&conservation["frames"])?;
    if frames.len()!=steps||frames.is_empty()||rows.len()<targets.len(){
        return Err("E_BINDING: exact original material and retained flow endpoint coverage".into());
    }
    for (target,row) in targets.iter().zip(rows){
        b.charge(128,c)?;
        let evidence=&row["conservedTracer"];let cell=size(&target["cell"])?;
        if evidence["schema"]!=CONSERVED_DYE||row["interpolation"]!=CONSERVED_DYE_INTERPOLATION||
            row["component"]!=config["component"]||row["material"]!=target["material"]||evidence["cell"]!=target["cell"]||
            read(&evidence["clearLinearRGB"])?!=read(&target["clearLinearRGB"])?||
            read(&evidence["fullLinearRGB"])?!=read(&target["fullLinearRGB"])?{
            return Err("E_BINDING: exact original liquid material authority and captured palette".into());
        }
        let amounts=array(&evidence["waterAndDyeMetres"])?;let displayed=array(&row["values"])?;
        if amounts.len()!=steps+1||displayed.len()!=amounts.len(){
            return Err("E_BINDING: exact recovered extensive dye state per material source key".into());
        }
        let clear=read(&target["clearLinearRGB"])?;let full=read(&target["fullLinearRGB"])?;
        for (key,field) in [(0,&conservation["initialState"]),(steps,&frames[steps-1]["state"])]{
            let water=array(field)?.get(cell).ok_or("E_BINDING: confirmed original dye cell")?;
            let [h,_,d]=visual_state(water)?;
            let lane=array(&amounts[key])?;
            let s=if h==0.{0.}else{d/h};
            let expected=std::array::from_fn(|i|(clear[i]*(1.-s)+full[i]*s).clamp(clear[i].min(full[i]),clear[i].max(full[i])));
            if lane.len()!=2||real(&lane[0])?!=h||real(&lane[1])?!=d||!(0. ..=1.).contains(&s)||read(&displayed[key])?!=expected{
                return Err("E_EVIDENCE: actual liquid cell and retained dye projection disagree at the authenticated frontier".into());
            }
        }
    }
    Ok(())
}
fn wetness_material_channels(config:&Value,initial:&Value,frames:&[Value],clock:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(targets)=config.get("wetnessMaterialTargets")else{
        return if config["allowDryCells"]==true{Err("E_SCOPE: opted-in dry liquid needs native per-cell surface MASK targets".into())}
            else{Ok(Value::Null)};
    };
    let targets=targets.as_array().filter(|rows|!rows.is_empty())
        .ok_or("E_LIMIT: actual cell-local wetness controls")?;
    let component=config["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: visible liquid wetness component")?;
    let cells=array(initial)?.len();
    let mut used=std::collections::BTreeSet::new();let mut covered=std::collections::BTreeSet::new();let mut rows=Vec::new();
    for target in targets{
        b.charge(48,c)?;
        let cell=size(&target["cell"])?;let material=size(&target["material"])?;
        if cell>=cells||!used.insert(material){return Err("E_BINDING: each actual wetness material slot has one liquid cell".into());}
        b.reserve(192)?;covered.insert(cell);
        b.reserve(bytes(clock.len(),192)?.checked_add(2048).ok_or("E_LIMIT: separately retained wetness mask clock")?)?;
        let mask=|values:&Value|->Result<Value>{
            let [h,_,_]=visual_state(array(values)?.get(cell).ok_or("E_BINDING: actual wetness cell state")?)?;
            Ok(json!([if h>0.{1.}else{0.}]))
        };
        let mut values=vec![mask(initial)?];
        for frame in frames{b.charge(12,c)?;values.push(mask(&frame["state"])?);}
        rows.push(json!({"component":component,"material":material,"property":"surface-visibility","interpolation":"step","values":values}));
    }
    if config["allowDryCells"]==true&&covered.len()!=cells{
        return Err("E_BINDING: every actual opted-in dry/wet liquid cell needs an independently bound surface mask".into());
    }
    Ok(json!({"schema":"asterion.native-material-timeline/1","times":clock,"channels":rows}))
}
// Depth/tracer closure is not sufficient for appearance: trace divided
// by a shallow depth can amplify small physical residuals, and any
// zero/nonzero depth change can toggle a whole authored MASK face.
fn observe_periodic_material_seam(track:&Value,clock:&[Value],policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if policy["schema"]!="asterion.native-periodic-liquid-material-policy/1"||
        policy.as_object().is_none_or(|row|row.len()!=3)||clock.len()<2||track["times"].as_array().is_none_or(|v|v.as_slice()!=clock){
        return Err("E_SCOPE: periodic liquid material verification needs its exact independent policy and source clock".into());
    }
    let color_limit=real(&policy["maximumColorDifference"])?;
    let rate_limit=real(&policy["maximumColorRateDifferencePerSecond"])?;
    if !(0. ..=1.).contains(&color_limit)||rate_limit<0.{
        return Err("E_TYPE: bounded normalized periodic material seam tolerances".into());
    }
    let terminal=clock.len()-1;
    let duration=|start:usize,stop:usize|->Result<interval::Range>{
        let left=interval::rational_clock_key(cycle::rational(&clock[start])?);
        let right=interval::rational_clock_key(cycle::rational(&clock[stop])?);
        let dt=right.sub(left);
        if !dt.defined||dt.low<=0.{return Err("E_CLOCK: independently enclosed periodic material interval".into());}
        Ok(dt)
    };
    let opening=duration(0,1)?;
    let closing=duration(terminal-1,terminal)?;
    let mut masks=0usize;
    let mut colors=0usize;
    let mut max_color=0f64;
    let mut max_rate=0f64;
    for row in array(&track["channels"])?{
        b.charge(128,c)?;
        let values=array(&row["values"])?;
        if values.len()!=clock.len(){return Err("E_BINDING: exact periodic liquid material key coverage".into());}
        match (row["property"].as_str(),row["interpolation"].as_str()){
            (Some("surface-visibility"),Some("step"))=>{
                let mask=|at:usize|->Result<bool>{let v=array(&values[at])?;
                    if v.len()!=1||!(v[0]==0.||v[0]==1.){return Err("E_BINDING: binary liquid mask seam".into());}
                    Ok(v[0]==1.)};
                let at_entry=mask(0)?;
                if mask(terminal)?!=at_entry||mask(terminal-1)?!=at_entry{
                    return Err("E_UNIDENTIFIED: actual liquid MASK has a periodic wrap discontinuity".into());
                }
                masks+=1;
            }
            (Some("base-color-linear-rgb"),Some("linear"))=>{
                let a=read(&values[0])?;let b1=read(&values[1])?;
                let y=read(&values[terminal-1])?;let z=read(&values[terminal])?;
                for k in 0..3{
                    let delta=|a:f64,z:f64|if a==z{interval::Range::exact(0.)}
                        else{interval::Range::exact(a).sub(interval::Range::exact(z))};
                    let difference=delta(z[k],a[k]);
                    let rate=delta(b1[k],a[k]).div(opening).sub(delta(z[k],y[k]).div(closing));
                    if !difference.defined||!rate.defined{return Err("E_NUMERIC: bounded periodic liquid material seam".into());}
                    max_color=max_color.max(difference.low.abs().max(difference.high.abs()));
                    max_rate=max_rate.max(rate.low.abs().max(rate.high.abs()));
                }
                colors+=1;
            }
            (Some("base-color-linear-rgb"),Some(CONSERVED_DYE_INTERPOLATION))=>{
                let native=&row["conservedTracer"];let pairs=array(&native["waterAndDyeMetres"])?;
                if native["schema"]!=CONSERVED_DYE||pairs.len()!=clock.len(){
                    return Err("E_BINDING: periodic liquid material requires all actual extensive registers".into());
                }
                use interval::Range;
                let e=Range::exact;
                let amounts=|i:usize|->Result<[f64;2]>{
                    let fields=array(&pairs[i])?;
                    if fields.len()!=2{return Err("E_BINDING: native material seam extensive state".into());}
                    let (h,d)=(real(&fields[0])?,real(&fields[1])?);
                    if h<0.||d<0.||d>h{return Err("E_EVIDENCE: physical extensive seam phase".into());}
                    Ok([h,d])
                };
                let derivative=|a:[f64;2],z:[f64;2],at:[f64;2],dt:Range|->Result<Range>{
                    if at[0]==0.{
                        if (a[0]==0.||a[1]==0.)&&(z[0]==0.||z[1]==0.){return Ok(e(0.));}
                        return Err("E_UNIDENTIFIED: periodic dry dye key has a discontinuous adjacent nonclear wet limit".into());
                    }
                    let numerator=e(z[1]).mul(e(a[0])).sub(e(a[1]).mul(e(z[0])));
                    Ok(numerator.div(dt.mul(e(at[0]).square())))
                };
                let a=amounts(0)?;let z=amounts(terminal)?;
                let rate=derivative(a,amounts(1)?,a,opening)?.sub(derivative(amounts(terminal-1)?,z,z,closing)?);
                let left=read(&values[0])?;let right=read(&values[terminal])?;
                let clear=read(&native["clearLinearRGB"])?;let full=read(&native["fullLinearRGB"])?;
                for k in 0..3{
                    let difference=e(right[k]).sub(e(left[k]));let slope=rate.mul(e(full[k]).sub(e(clear[k])));
                    if !difference.defined||!slope.defined{return Err("E_EVIDENCE: actual conserved periodic color or derivative enclosure".into());}
                    max_color=max_color.max(difference.low.abs().max(difference.high.abs()));
                    max_rate=max_rate.max(slope.low.abs().max(slope.high.abs()));
                }
                colors+=1;
            }
            _=>return Err("E_BINDING: actual independent liquid material seam encountered a foreign channel".into()),
        }
    }
    if colors+masks==0{return Err("E_EVIDENCE: no visible owned liquid channels to observe".into());}
    if max_color>color_limit||max_rate>rate_limit{
        return Err("E_UNIDENTIFIED: actual liquid dye color or its source-clock derivative does not close".into());
    }
    Ok(json!({"checkedVisibilitySlots":masks,"checkedDyeSlots":colors,"maximumColorDifferenceUpper":max_color,
        "maximumColorRateDifferencePerSecondUpper":max_rate,"scope":"actual liquid MASK and owned dye trajectories across the periodic wrap"}))
}

#[derive(Default)]
struct RunEvidence{steps:usize,energy:Value,momentum:Value}
impl RunEvidence{
    fn add(&mut self,actual:usize,energy_value:&Value,momentum_value:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if actual==0||[energy_value,momentum_value].iter().any(|v|!v.is_null()
            &&v["observedSubsteps"].as_u64()!=u64::try_from(actual).ok()){
            return Err("E_BINDING: actual liquid work and independent observations cover different substeps".into());
        }
        if self.steps==0{
            self.energy=super::copy(energy_value,b,c)?;
            self.momentum=super::copy(momentum_value,b,c)?;
        }else{
            energy::merge(&mut self.energy,energy_value)?;
            if !(self.momentum.is_null()&&momentum_value.is_null()){
                momentum::merge(&mut self.momentum,momentum_value,b,c)?;
            }
        }
        self.steps=self.steps.checked_add(actual).ok_or("E_LIMIT: all actual observed liquid substeps")?;
        Ok(())
    }
    fn scope(self,published:usize,total:usize)->Result<Value>{
        if self.steps!=total||published==0||published>total{
            return Err("E_BINDING: actual liquid work count is not the covered warm and published population".into());
        }
        let warm=total-published;
        Ok(json!({"publishedVerifiedSubsteps":published,"discardedWarmVerifiedSubsteps":warm,
            "aggregateIndependentWarmAndPublishedEvidence":(warm!=0).then(||json!({
                "mechanicalEnergy":self.energy,"momentum":self.momentum,"verifiedSubsteps":total}))}))
    }
}

fn channel(program:&Value,input:&Value,config:&Value,forcing:Option<&[drive::Schedule]>,particle:Option<&particle::Plan<'_>>,fleet:Option<&fleet::Fleet<'_>>,planar:Option<&planar::Hull<'_>>,bottom:Option<&bottom::Plan>,
    vertical_axis:usize,baffles:&grid::BarrierMap,crests:Option<&crest::Crests<'_>>,reference:Option<&Value>,one_trial:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if config["schema"]!="asterion.native-conserved-shallow-liquid-channel/1"{
        return Err("E_SCOPE: actual file-owned finite-volume liquid domain".into());
    }
    let maximum_cells=size(&program["fluid"]["maximumCells"])?;
    let maximum_substeps=size(&program["fluid"]["maximumSubsteps"])?;
    let cells=config["initialState"].as_array().filter(|v|(3..=maximum_cells).contains(&v.len()))
        .ok_or("E_LIMIT: actual spatial liquid cells exceed the signed admission")?;
    let clock=input["times"].as_array().filter(|v|v.len()>=2&&v.len()-1<=maximum_substeps)
        .ok_or("E_CLOCK: exact liquid intervals have at least one substep each within their total grant")?;
    if reference.is_none()&&cycle::rational(&clock[0])?.numerator!=0||
        config["accelerationMetresPerSecondSquared"].as_array().is_none_or(|v|v.len()+1!=clock.len()){
        return Err("E_CLOCK: complete exact liquid forcing and phase schedule".into());
    }
    let dimension=size(&input["coordinates"])?;
    let channels=config["coordinateTargets"].as_array().filter(|v|!v.is_empty()&&v.len()<=dimension)
        .ok_or("E_BINDING: actual liquid-to-visible coordinate map has no more entries than the signed original surface layout")?;
    let mut seen=std::collections::BTreeSet::new();
    b.reserve(bytes(cells.len(),512)?.checked_add(bytes(channels.len(),1024)?).ok_or("E_LIMIT: retained liquid grid and coordinate binding")?)?;
    let mut bed=vec![None;cells.len()];
    for target in channels{
        b.charge(24,c)?;
        let cell=size(&target["cell"])?;
        let entry=bed.get_mut(cell).ok_or("E_BINDING: actual liquid bed cell")?;
        let level=real(&target["bedLevelMetres"])?;
        if entry.is_some_and(|v|v!=level){return Err("E_BINDING: actual mapped liquid cell has conflicting bed heights".into());}
        *entry=Some(level);
    }
    let mut bed=bed.into_iter().map(|v|v.ok_or_else(||"E_BINDING: exactly one original bed height per actual liquid cell".into())).collect::<Result<Vec<_>>>()?;
    if let Some(plan)=particle{plan.hydraulic_bed(&mut bed)?;}
    let periodic=input["periodic"]==true;
    let (initial_state,mut frames,evidence)=if !config["grid"].is_null(){
        grid::solve_with_trial(program,config,clock,&bed,periodic,baffles,crests,reference,one_trial,forcing,particle,fleet,planar,bottom,vertical_axis,b,c)?
    }else{
        let original=cells.iter().map(read).collect::<Result<Vec<_>>>()?;
        let maximum_warm=config.get("maximumWarmCycles").map(size).transpose()?.unwrap_or(0);
        if !periodic&&maximum_warm!=0{return Err("E_SCOPE: bounded warm starts belong to a signed periodic liquid request".into());}
        let tolerance=[real(&config["maximumPeriodicDepthDifferenceMetres"])?,real(&config["maximumPeriodicDischargeDifference"])?,real(&config["maximumPeriodicDyeDifference"])?];
        if tolerance.iter().any(|v|*v<=0.){return Err("E_RANGE: independently declared positive liquid closure tolerances".into());}
        let max_substeps=maximum_substeps;
        let area=real(&config["cellLengthMetres"])?*real(&config["channelWidthMetres"])?;
        let ledger_tolerance=[real(&config["maximumVolumeResidualCubicMetres"])?,real(&config["maximumTracerResidualCubicMetres"])?];
        let reference_state=if let Some(source)=reference{
            b.reserve(bytes(cells.len(),64)?)?;
            array(source)?.iter().map(read).collect::<Result<Vec<_>>>()?
        }else{original.clone()};
        let original_total=ledger(&reference_state,area,b,c)?;
        let mut initial=original;
        let mut cycles=0usize;let mut total_steps=0usize;let mut run=RunEvidence::default();
        let (mut frames,error,residual,energy,momentum,scope)=loop{
            let remaining=max_substeps.checked_sub(total_steps).ok_or("E_LIMIT: actual aggregate liquid warm work")?;
            let (frames,after,residual,steps,error,energy,momentum)=b.with_live_scope(|b|->Result<_>{
                let (frames,after,residual,steps,energy,momentum)=integrate(&initial,&reference_state,&bed,clock,remaining,config,forcing,b,c)?;
                let mut error=[0f64;3];
                for (a,z) in initial.iter().zip(&after){for i in 0..3{
                    b.charge(12,c)?;
                    let delta=interval::Range::exact(a[i]).sub(interval::Range::exact(z[i]));
                    if !delta.defined{return Err("E_NUMERIC: actual liquid seam residual".into());}
                    error[i]=error[i].max(delta.low.abs().max(delta.high.abs()));
                }}
                check_conserved(original_total,ledger(&after,area,b,c)?,ledger_tolerance)?;
                Ok((frames,after,residual,steps,error,energy,momentum))
            })?;
            total_steps=total_steps.checked_add(steps).ok_or("E_LIMIT: actual aggregate advanced liquid work")?;
            run.add(steps,&energy,&momentum,b,c)?;
            if !periodic||(0..3).all(|i|error[i]<=tolerance[i]){
                for frame in &frames{let retained=super::held(frame,b,c)?;b.reserve(retained)?;}
                break (frames,error,residual,energy,momentum,run.scope(steps,total_steps)?);
            }
            if one_trial{
                b.reserve(bytes(after.len(),384)?.checked_add(4096).ok_or("E_LIMIT: actual independently observed periodic line preparation state")?)?;
                return Ok(json!({"state":"actual-unclosed-periodic-liquid-trial","nextInitialState":after,
                    "verifiedSubsteps":steps,"actualCellBedLevelsMetres":bed,"mechanicalEnergy":energy,
                    "independentMomentum":momentum,"observedClosureResidual":error,"observedVolumeAndTracerResidualCubicMetres":residual}));
            }
            if cycles==maximum_warm{
                return Err("E_UNIDENTIFIED: actual liquid phase did not close in depth, momentum and advected material".into());
            }
            cycles+=1;drop(frames);initial=after;
        };
        (json!(initial),frames,json!({"observedVolumeAndTracerResidualCubicMetres":residual,"observedClosureResidual":error,
            "warmCycles":cycles,"verifiedSubsteps":total_steps,"mechanicalEnergy":energy,"independentMomentum":momentum,
            "publishedVerifiedSubsteps":scope["publishedVerifiedSubsteps"],"discardedWarmVerifiedSubsteps":scope["discardedWarmVerifiedSubsteps"],
            "aggregateIndependentWarmAndPublishedEvidence":scope["aggregateIndependentWarmAndPublishedEvidence"]}))
    };
    if evidence["state"]=="actual-unclosed-periodic-liquid-trial"{
        let mut actual=evidence;
        actual["actualCellBedLevelsMetres"]=json!(bed);
        return Ok(actual);
    }
    let n=size(&input["coordinates"])?;
    let mut mapping=Vec::new();let mut used_cells=std::collections::BTreeSet::new();
    for row in channels{
        b.charge(32,c)?;
        let cell=size(&row["cell"])?;let coordinate=size(&row["coordinate"])?;
        if cell>=cells.len()||coordinate>=n||!seen.insert(coordinate){
            return Err("E_BINDING: distinct actual owned liquid coordinate targets".into());
        }
        used_cells.insert(cell);
        mapping.push((cell,coordinate,real(&row["bedLevelMetres"])?));
    }
    if used_cells.len()!=cells.len(){return Err("E_BINDING: each actual liquid cell needs a visible surface target".into());}
    let values=|state:&Value,beds:&[f64],b:&mut Budget|->Result<Value>{
        let mut targets=Vec::new();
        b.reserve(bytes(mapping.len(),512)?)?;
        for &(cell,coordinate,_) in &mapping{
            b.charge(16,c)?;
            let height=beds[cell]+real(&state[cell][0])?;
            if !height.is_finite(){return Err("E_NUMERIC: actual visible liquid height".into());}
            targets.push(json!({"coordinate":coordinate,"heightMetres":height}));
        }
        Ok(json!(targets))
    };
    b.reserve(bytes(bed.len(),32)?)?;
    let cross_column=particle.filter(|p|p.cross.is_some());
    let mut float_entry=Value::Null;
    let initial_beds=if let Some(p)=bottom{p.beds_for(&p.entry(),|cell|real(&initial_state[cell][0]))?}
        else if cross_column.is_some()||fleet.is_some()||planar.is_some(){
            let water=b.with_live_scope(|b|{
                let rows=array(&initial_state)?;
                b.reserve(bytes(rows.len(),128)?)?;
                let mut out=Vec::with_capacity(rows.len());
                for row in rows{
                    b.charge(32,c)?;
                    let row=array(row)?;
                    if row.len()!=4{return Err("E_BINDING: actual immersed-solid starting grid water columns".into());}
                    out.push([real(&row[0])?,real(&row[1])?,real(&row[2])?,real(&row[3])?]);
                }
                Ok::<_,Box<dyn std::error::Error>>(out)
            })?;
            b.reserve(bytes(water.len(),32)?)?;
            let gravity=real(&config["gravityMetresPerSecondSquared"])?;
            let beds=if let Some(p)=cross_column{p.cross_initial(&water,&bed,gravity,b,c)?}
                else if let Some(p)=fleet{
                    b.with_live_scope(|b|{
                        b.reserve(bytes(p.plans.len(),32)?)?;
                        p.bed(&p.entry(),&water,&bed,gravity,b,c)
                    })?
                }else if let Some(h)=planar{
                    let (beds,wet)=h.render_beds(h.entry,&water,&bed,b,c)?;
                    float_entry=wet;
                    beds
                }else{return Err("E_BINDING: measured occupied fluid geometry is absent".into());};
            if fleet.is_some(){b.reserve(bytes(beds.len(),8)?)?;}
            b.release(bytes(water.len(),32)?);
            beds
        }else{bed.clone()};
    let initial_targets=values(&initial_state,&initial_beds,b)?;
    for frame in &mut frames{
        let actual=if bottom.is_some()||cross_column.is_some()||fleet.is_some()||planar.is_some(){array(&frame["actualBedLevelsMetres"])?.iter().map(real).collect::<Result<Vec<_>>>()?}else{bed.clone()};
        if actual.len()!=bed.len(){return Err("E_BINDING: exact actual moving bed field".into());}
        frame["targets"]=values(&frame["state"],&actual,b)?;
    }
    let mut materials=dye_material_channels(config,&initial_state,&frames,clock,b,c)?;
    let (mut wetness,wet_topology)=if !config["wetTopology"].is_null(){
        super::wet_topology::produce_with_beds(input,&initial_state,&frames,clock,Some(&initial_beds),b,c)?
    }else{(wetness_material_channels(config,&initial_state,&frames,clock,b,c)?,Value::Null)};
    if periodic&&!wet_topology.is_null(){
        let keys=array(&wet_topology["keys"])?;
        if keys.len()<2||keys[0]["activeFaces"]!=keys[keys.len()-1]["activeFaces"]||
            keys[0]["activeFaces"]!=keys[keys.len()-2]["activeFaces"]{
            return Err("E_EVIDENCE: actual sampled wet subcomplex is not closed across the periodic step seam".into());
        }
    }
    if materials.is_null(){materials=wetness;}
    else if !wetness.is_null(){
        let Value::Array(mut channels)=wetness["channels"].take()else{return Err("E_BINDING: actual wetness curves".into())};
        materials["channels"].as_array_mut().ok_or("E_BINDING: actual dye curves")?.append(&mut channels);
    }
    let material_seam=if periodic{
        config.get("periodicMaterialVerification").map(|policy|
            observe_periodic_material_seam(&materials,clock,policy,b,c)).transpose()?.unwrap_or(Value::Null)
    }else{Value::Null};
    let mut result=json!({"state":"native-conserved-channel-dynamics","initialState":initial_state,"dyeMaterialChannels":materials,
        "initialTargets":initial_targets,"frames":frames,"exactSourceClock":clock,
        "closureRequired":periodic,"independentPeriodicMaterialSeam":material_seam,"actualCellBedLevelsMetres":bed,"wellBalancedBedPressureSource":true,"wetOnly":config["allowDryCells"]!=true,
        "wetnessObservation":"step-values-at-declared-render-clock; no unsampled dry-front pixel claim","geometryMutated":false});
    let Value::Object(fields)=evidence else{return Err("E_INTEGRITY: actual independent liquid evidence".into())};
    for (key,value) in fields{result[key.as_str()]=value;}
    if !wet_topology.is_null(){result["wetTopology"]=wet_topology;}
    if let Some(p)=bottom{result["initialMovingBottomStates"]=p.states(&p.entry());}
    if bottom.is_some()||cross_column.is_some()||fleet.is_some()||planar.is_some(){result["initialActualBedLevelsMetres"]=json!(initial_beds);}
    if let Some(p)=particle{
        result["initialImmersedParticle"]=p.encode(p.entry);
    }
    if let Some(p)=fleet{
        result["initialImmersedFleet"]=b.with_live_scope(|b|{
            b.reserve(bytes(p.plans.len(),64)?)?;
            p.layout(&p.entry(),b,c)
        })?;
        let held=super::held(&result["initialImmersedFleet"],b,c)?;b.reserve(held)?;
    }
    if let Some(hull)=planar{
        b.reserve(1536)?;
        result["initialImmersedPlanarSolid"]=hull.entry.wire();
        if !float_entry.is_null(){result["initialFloatingHullWetState"]=float_entry;}
    }
    planar::bind(config,program,&result,size(&result["verifiedSubsteps"])?,b,c)?;
    fleet::bind(config,program,&result,size(&result["verifiedSubsteps"])?,b,c)?;
    particle::rotor::bind(config,program,&result,size(&result["verifiedSubsteps"])?)?;
    bottom::bind_receipt(&result,config,size(&result["verifiedSubsteps"])?,b,c)?;
    particle::bind_partial_support(config,&result["immersedParticleExchange"],size(&result["verifiedSubsteps"])?,b,c)?;
    particle::cross::bind(config,&result,size(&result["verifiedSubsteps"])?,b,c)?;
    Ok(result)
}

fn verify_material_incidence(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let config=&input["channel"];
    let Some(policy)=config.get("materialIncidence")else{return Ok(Value::Null)};
    if policy["schema"]!="asterion.native-liquid-material-incidence/1"||policy.as_object().is_none_or(|v|v.len()!=2){
        return Err("E_SCOPE: separately signed original liquid material incidence authority".into());
    }
    let neighbour=usize::try_from(policy["maximumNeighbourCellSteps"].as_u64().ok_or("E_SCOPE: signed local cell-face neighbourhood")?)?;
    let component=config["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual liquid appearance source component")?;
    let cells=array(&config["initialState"])?.len();
    let columns=if config["grid"].is_null(){cells}else{size(&config["grid"]["columns"])?};
    if cells==0||columns>cells||neighbour>=cells{return Err("E_LIMIT: actual liquid local material cell domain".into());}
    let targets=array(&config["coordinateTargets"])?;
    let binding=array(&input["bindings"])?;
    let geometry=&input["collisionGeometry"];
    let vertices=array(&geometry["vertices"])?;
    let faces=array(&geometry["triangles"])?;
    let result=b.with_live_scope(|b|{
        let mut slots=std::collections::BTreeMap::<usize,(usize,usize)>::new();
        for name in ["dyeMaterialTargets","wetnessMaterialTargets"]{
            for row in config[name].as_array().into_iter().flatten(){
                b.charge(64,c)?;
                let cell=usize::try_from(row["cell"].as_u64().ok_or("E_BINDING: actual liquid appearance cell identity")?)?;
                let material=usize::try_from(row["material"].as_u64().ok_or("E_BINDING: actual liquid material slot identity")?)?;
                if cell>=cells{return Err("E_BINDING: real liquid material targets a nonexistent cell".into());}
                match slots.entry(material){
                    std::collections::btree_map::Entry::Occupied(prior) if prior.get().0==cell=>{},
                    std::collections::btree_map::Entry::Occupied(_)=>return Err("E_BINDING: one original liquid material cannot be driven by different cells".into()),
                    std::collections::btree_map::Entry::Vacant(row)=>{b.reserve(128)?;row.insert((cell,0));},
                }
            }
        }
        if slots.is_empty(){return Err("E_SCOPE: actual signed cell-material proof needs at least one native appearance channel".into());}
        let source_index=|value:&Value|->Result<usize>{
            Ok(usize::try_from(value.as_u64().ok_or("E_BINDING: exact liquid source vertex identity")?)?)
        };
        let mut vertex_cells=std::collections::BTreeMap::<usize,usize>::new();
        for target in targets{
            b.charge(64,c)?;
            let row=binding.get(source_index(&target["coordinate"])?).ok_or("E_BINDING: actual fluid height coordinate")?;
            if row["kind"]!="component"||row["id"]!=component||row["axis"]!=config["verticalAxis"]{
                return Err("E_BINDING: actual local liquid appearance source vertex height".into());
            }
            let vertex=source_index(&row["vertex"])?;let cell=source_index(&target["cell"])?;
            if cell>=cells||vertex_cells.get(&vertex).is_some_and(|prior|*prior!=cell){
                return Err("E_BINDING: actual liquid material vertex has contradictory cell ownership".into());
            }
            if !vertex_cells.contains_key(&vertex){b.reserve(128)?;vertex_cells.insert(vertex,cell);}
        }
        for face in faces{
            b.charge(64,c)?;
            if face["source"]["component"]!=component{continue;}
            let slot=source_index(&face["sourceMaterial"])?;
            let Some((cell,count))=slots.get_mut(&slot)else{continue;};
            let ids=face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual liquid material face incidence")?;
            let mut owned=false;
            for id in ids{
                b.charge(48,c)?;
                let v=vertices.get(source_index(id)?).ok_or("E_BINDING: actual liquid material source triangle vertex")?;
                if v["source"]["component"]!=component{return Err("E_BINDING: liquid material crosses an independent component".into());}
                let sourced=*vertex_cells.get(&source_index(&v["source"]["vertex"])?)
                    .ok_or("E_BINDING: liquid material face contains an independently unbound source vertex")?;
                let distance=(sourced/columns).abs_diff(*cell/columns)+(sourced%columns).abs_diff(*cell%columns);
                if distance>neighbour{return Err("E_EVIDENCE: actual liquid material face lies outside its signed source-cell neighbourhood".into());}
                owned|=sourced==*cell;
            }
            if !owned{return Err("E_EVIDENCE: actual liquid material face not incident on the driven source cell".into());}
            *count=count.checked_add(1).ok_or("E_LIMIT: actual local liquid material source triangles")?;
        }
        if slots.values().any(|(_,n)|*n==0){return Err("E_BINDING: actual liquid material slot has no local source triangle".into());}
        b.reserve(bytes(slots.len(),512)?.checked_add(1024).ok_or("E_LIMIT: actual local liquid material incidence receipt")?)?;
        b.charge(u64::try_from(slots.len())?*48,c)?;
        Ok(json!({"schema":"asterion.observed-liquid-material-incidence/1","component":component,
            "maximumNeighbourCellSteps":neighbour,"actualSourceMaterialFaces":slots.into_iter().map(|(material,(cell,n))|
                json!({"material":material,"cell":cell,"actualSourceFaces":n})).collect::<Vec<_>>(),
            "wholeCellDrawableSurfaceIndependentlyProved":false}))
    })?;
    let retained=super::held(&result,b,c)?;b.reserve(retained)?;Ok(result)
}

pub(super) fn animate(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if input["channel"]["schema"]==environment_pressure::SCHEMA{return environment_pressure::animate(program,input,b,c);}
    animate_window_with_trial(program,input,None,None,None,None,None,None,b,c)
}
fn animate_window_with_trial(program:&Value,input:&Value,reference:Option<&Value>,warm_trial:Option<usize>,
    tracer_resume:Option<particle::Resume<'_>>,fleet_resume:Option<fleet::Resume<'_>>,planar_resume:Option<planar::Resume<'_>>,bottom_resume:Option<bottom::Resume<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if input.get("immersedParticleContinuation").is_some()||input.get("immersedFleetContinuation").is_some()||input.get("immersedPlanarSolidContinuation").is_some()||input.get("floatingHullInterface").is_some()||input.get("movingBottomContinuation").is_some(){
        return Err("E_PERMISSION: authored source cannot provide a native body recovery state".into());
    }
    if warm_trial.is_some()&&input["periodic"]!=true{return Err("E_SCOPE: actual periodic liquid trial requires original periodic authority".into());}
    if input["trajectory"]["interpolation"]!="linear"||input["collidingNativeSurface"]!=true||
        program["continuous"].is_null()||program["collision"].is_null(){
        return Err("E_SCOPE: a directly mapped liquid surface needs independent complete continuous geometry on its actual linear substep clock".into());
    }
    let times=array(&input["times"])?;
    let dimension=size(&input["coordinates"])?;
    if dimension==0||times.len()<2{return Err("E_BINDING: actual liquid displacement timeline extent".into());}
    let original_coordinates=super::vector(&input["initial"]["coordinates"],dimension,b)?;
    let original_velocity=super::vector(&input["initial"]["velocity"],dimension,b)?;
    let axis=size(&input["channel"]["verticalAxis"])?;
    let component=input["channel"]["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual visible liquid native component")?;
    let bindings=array(&input["bindings"])?;
    if axis>=3||bindings.len()!=dimension||input["collisionGeometry"]["sourceBindings"]!=input["bindings"]{
        return Err("E_BINDING: actual independently verified world-axis liquid binding domain".into());
    }
    let crests=crest::Crests::read(input,bindings,&original_coordinates,axis,b,c)?;
    let mut tracer=particle::Plan::read(input,program,axis,bindings,&original_coordinates,&original_velocity,tracer_resume,b,c)?;
    let mut fleet=fleet::Fleet::read(input,program,axis,bindings,&original_coordinates,&original_velocity,fleet_resume,b,c)?;
    let mut planar=planar::Hull::read(input,program,axis,bindings,&original_coordinates,&original_velocity,planar_resume,b,c)?;
    let mut bottom=bottom::Plan::read(input,axis,bindings,&original_coordinates,&original_velocity,bottom_resume,b,c)?;
    if cycle::rational(&times[0])?.numerator==0{crests.initialize_velocity(times,&original_velocity,b,c)?;}
    let mut seen=std::collections::BTreeMap::<usize,u8>::new();
    let mut vertical=std::collections::BTreeSet::new();
    for (i,bind) in bindings.iter().enumerate(){
        b.charge(24,c)?;b.reserve(96)?;
        let k=size(&bind["axis"])?;
        if bottom.as_ref().is_some_and(|p|p.owns(&bind["id"])){
            if crests.scope(i).is_some(){return Err("E_BINDING: moving bottom cannot share prescribed crest authority".into());}continue;
        }
        if tracer.as_ref().is_some_and(|body|bind["id"]==body.name)||fleet.as_ref().is_some_and(|body|body.owns(&bind["id"]))||planar.as_ref().is_some_and(|body|bind["id"]==body.name){
            if crests.scope(i).is_some(){return Err("E_BINDING: immersed tracer cannot share prescribed crest authority".into());}
            continue;
        }
        if let Some(owner)=crests.scope(i){
            if bind["id"]!=owner||owner==component||k!=axis{return Err("E_BINDING: actual independent prescribed crest coordinate".into());}
            continue;
        }
        if bind["kind"]!="component"||bind["id"]!=component||bind["frame"]!="world"||bind["unit"]!="m"||k>=3{
            return Err("E_BINDING: liquid heights require the original exact world-metre surface axes".into());
        }
        let row=seen.entry(size(&bind["vertex"])?).or_default();
        let flag=1u8<<k;
        if *row&flag!=0{return Err("E_BINDING: duplicate actual liquid surface vertex axis".into());}
        *row|=flag;
        if k==axis{vertical.insert(i);}
        else if original_velocity[i]!=0.{return Err("E_SCOPE: unmodeled lateral motion in fixed-grid liquid surface".into());}
    }
    if seen.values().any(|mask|*mask!=7){return Err("E_BINDING: complete original XYZ liquid surface vertices".into());}
    let baffles=if let Some(grid)=input["channel"].get("grid").filter(|v|!v.is_null()){
        let rows=size(&grid["rows"])?;let columns=size(&grid["columns"])?;
        if rows<2||columns<2{return Err("E_SCOPE: actual rectangular liquid dimensions".into());}
        let dx=real(&input["channel"]["cellLengthMetres"])?;
        let dz=real(&input["channel"]["channelWidthMetres"])?/rows as f64;
        let error=real(&grid["maximumPlanarCellBindingErrorMetres"])?;
        if error<=0.||error>=0.25*dx.min(dz){return Err("E_SCOPE: actual liquid grid surface registration bound".into());}
        let targets=array(&input["channel"]["coordinateTargets"])?;
        let mut by_vertex=std::collections::BTreeMap::<usize,[f64;3]>::new();
        for (i,bind) in bindings.iter().enumerate(){
            b.charge(24,c)?;
            if crests.scope(i).is_some()||tracer.as_ref().is_some_and(|body|bind["id"]==body.name)||fleet.as_ref().is_some_and(|body|body.owns(&bind["id"]))||planar.as_ref().is_some_and(|body|bind["id"]==body.name)||bottom.as_ref().is_some_and(|p|p.owns(&bind["id"])){continue;}
            b.reserve(96)?;
            by_vertex.entry(size(&bind["vertex"])?).or_default()[size(&bind["axis"])?]=original_coordinates[i];
        }
        let planes=(0..3).filter(|k|*k!=axis).collect::<Vec<_>>();
        let world=|target:&Value|->Result<[f64;2]>{
            let coord=size(&target["coordinate"])?;
            if !vertical.contains(&coord){return Err("E_BINDING: only a native vertical surface coordinate may carry a liquid cell".into());}
            let vertex=size(&bindings[coord]["vertex"])?;
            let p=by_vertex.get(&vertex).ok_or("E_BINDING: actual XYZ liquid surface vertex")?;
            Ok([p[planes[0]],p[planes[1]]])
        };
        let footprint=input["channel"]["wetTopology"]["schema"]==super::wet_topology::footprints::SCHEMA;
        let origin=if footprint{super::wet_topology::footprints::origin(input,b,c)?}else{
            world(targets.iter().find(|v|v["cell"].as_u64()==Some(0)).ok_or("E_BINDING: native grid anchor cell")?)?};
        if !footprint{for target in targets{
            b.charge(64,c)?;
            let cell=size(&target["cell"])?;
            if cell/columns>=rows{return Err("E_BINDING: actual native grid cell index".into());}
            let observed=world(target)?;
            let indices=[(cell%columns)as f64,(cell/columns)as f64];
            for (k,spacing) in [dx,dz].into_iter().enumerate(){
                let span=interval::Range::exact(indices[k]).mul(interval::Range::exact(spacing));
                let delta=interval::Range::exact(observed[k]).sub(interval::Range::exact(origin[k])).sub(span);
                if !delta.defined||delta.low< -error||delta.high>error{
                    return Err("E_BINDING: actual rendered liquid surface vertex does not coincide with its admitted cell centre".into());
                }
            }
        }
        }
        if let Some(particle)=tracer.as_mut(){particle.locate(grid,origin,[dx,dz],[planes[0],planes[1]],b,c)?;}
        if let Some(hulls)=fleet.as_mut(){hulls.locate(grid,origin,[dx,dz],[planes[0],planes[1]],b,c)?;}
        if let Some(hull)=planar.as_mut(){hull.locate(grid,origin,[dx,dz],b,c)?;}
        if let Some(p)=bottom.as_mut(){p.locate(&input["collisionGeometry"],&original_coordinates,origin,[dx,dz],columns,b,c)?;}
        grid::bind_barriers(program,&input["channel"],&input["collisionGeometry"],[planes[0],planes[1]],axis,origin,[dx,dz],
            Some((&crests,&original_coordinates)),b,c)?
    }else{grid::BarrierMap::new()};
    crests.validate_geometry(&baffles,b,c)?;
    let material_incidence=verify_material_incidence(input,b,c)?;
    let resolved=drive::resolve(program,input,b,c)?;
    let config=resolved.as_ref().map_or(&input["channel"],|route|&route.config);
    let forces=resolved.as_ref().map(|route|route.schedules.as_slice());
    let mut water=channel(program,input,config,forces,tracer.as_ref(),fleet.as_ref(),planar.as_ref(),bottom.as_ref(),axis,&baffles,Some(&crests),reference,warm_trial.is_some(),b,c)?;
    if let Some(route)=resolved{water["clippedForceEvidence"]=route.receipts;}
    if water["state"]=="actual-unclosed-periodic-liquid-trial"{return Ok(water);}
    if let Some(prior_trials)=warm_trial{water["warmCycles"]=json!(prior_trials);}
    if !material_incidence.is_null(){water["materialIncidence"]=material_incidence;}
    let source=array(&water["frames"])?;
    if source.len()+1!=times.len(){return Err("E_BINDING: actual solved liquid timeline extent".into());}
    let coordinates=|targets:&Value,key:usize,particle_state:&Value,b:&mut Budget|->Result<Vec<f64>>{
        let targets=targets.as_array().filter(|v|v.len()==vertical.len())
            .ok_or("E_SCOPE: directly mapped independent liquid surface must cover every actual vertical coordinate")?;
        b.reserve(bytes(dimension,32)?)?;
        let mut values=original_coordinates.to_vec();let mut visited=std::collections::BTreeSet::new();
        for target in targets{
            b.charge(16,c)?;
            let at=size(&target["coordinate"])?;
            if !vertical.contains(&at)||!visited.insert(at){return Err("E_BINDING: shared or unauthorized liquid height coordinate".into());}
            values[at]=real(&target["heightMetres"])?;
        }
        crests.initialize_pose(key,&mut values,b,c)?;
        if let Some(plan)=&tracer{
            let state=if key==0{plan.entry}else{plan.decode(particle_state)?};
            plan.project(state,&times[key],&mut values,b,c)?;
        }
        if let Some(p)=&fleet{
            let record=if key==0{&Value::Null}else{&source[key-1]["immersedFleet"]};
            p.project(record,key==0,&times[key],&mut values,b,c)?;
        }
        if let Some(hull)=&planar{
            let state=if key==0{hull.entry}else{planar::State::read(&source[key-1]["immersedPlanarSolid"])?};
            hull.project(state,&mut values,b,c)?;
        }
        if let Some(p)=&bottom{let states=if key==0{&water["initialMovingBottomStates"]}else{&source[key-1]["movingBottomStates"]};p.project(states,&mut values,b,c)?;}
        Ok(values)
    };
    let first=coordinates(&water["initialTargets"],0,&Value::Null,b)?;
    let warmed=water["warmCycles"].as_u64().unwrap_or(0)>0;
    // Resuming an exact known liquid state must rebind the actual
    // previous sampled pose; there is no retarget or smoothing here.
    if first!=original_coordinates&&!warmed{
        return Err("E_BINDING: initial native surface does not equal the actual original liquid depth datum".into());
    }
    let mut velocity_at_start=original_velocity;
    if warmed{
        let a=if source.len()==1{first.clone()}else{coordinates(&source[source.len()-2]["targets"],source.len()-1,&Value::Null,b)?};
        let z=coordinates(&source[source.len()-1]["targets"],source.len(),&Value::Null,b)?;
        let (_,dt)=cycle::clock_projection(&times[times.len()-2],&times[times.len()-1])?;
        for i in 0..dimension{velocity_at_start[i]=(z[i]-a[i])/dt;}
    }
    let resolved_initial=json!({"coordinates":first,"velocity":velocity_at_start,"multipliers":[]});
    let mut previous=first.clone();let mut previous_velocity=velocity_at_start.clone();
    let mut start_slope=None;

    b.reserve(bytes(dimension,112)?.checked_add(4096).ok_or("E_LIMIT: shared liquid verifier header")?)?;
    let shared_geometry=super::copy(&input["collisionGeometry"],b,c)?;
    let mut settings=json!({"trajectory":{"interpolation":"linear"},"constraints":[],"coordinateUnits":vec!["m";dimension]});
    settings["collisionGeometry"]=shared_geometry;
    // Borrow the solved record, not an authored collision exception or
    // a duplicate serialization of the complete retained source timeline.
    let footprints=(water["wetTopology"]["schema"]==super::wet_topology::footprints::SCHEMA)
        .then_some(&water["wetTopology"]);
    let mut frames=Vec::new();
    let floating_interface=planar.as_ref().filter(|h|h.can_cross_surface()).map(|h|h.wet_interface_faces(input,component,b,c)).transpose()?;
    for (i,frame) in source.iter().enumerate(){
        let (time,dt)=cycle::clock_projection(&times[i],&times[i+1])?;
        let clock=json!({"start":times[i],"end":times[i+1],"units":"s"});
        settings["time"]=json!(time);settings["dt"]=json!(dt);settings["clock"]=clock;
        let (end,velocity,row)=b.with_live_scope(|b|->Result<_>{
            let end=coordinates(&frame["targets"],i+1,&frame["immersedParticle"],b)?;
            b.reserve(bytes(dimension,64)?.checked_add(4096).ok_or("E_LIMIT: independently posed liquid workset")?)?;
            let velocity=end.iter().zip(&previous).map(|(a,z)|(a-z)/dt).collect::<Vec<_>>();
            if velocity.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual liquid free-surface rates".into());}
            // The observer borrows the actual shared geometry. No other
            // mechanical state can replace the real path arguments.
            let continuous=b.with_live_scope(|b|if let Some(hull)=planar.as_ref().filter(|h|h.can_cross_surface()){
                super::continuous::verify_floating_basis(program,&settings,&previous,&previous_velocity,&end,&velocity,
                    footprints,[component,hull.name],floating_interface.as_deref().ok_or("E_BINDING: actual original floating interface raster hull faces")?,b,c)
            }else{match footprints{
                Some(record)=>super::continuous::verify_fluid_basis(program,&settings,&previous,&previous_velocity,&end,&velocity,record,b,c),
                None=>{
                    let ordinary=b.with_live_scope(|b|super::continuous::verify_basis(
                        program,&settings,&previous,&previous_velocity,&end,&velocity,b,c))?;
                    // Keep the ordinary acceptance and definite rejection
                    // paths exact. Only refine an unresolved world shell.
                    if ordinary["state"]=="unresolved"&&ordinary["geometry"]["state"]=="unresolved"{
                        if let Some(hull)=tracer.as_ref().filter(|plan|plan.cross.is_some()){
                            let retained=super::held(&ordinary,b,c)?;
                            b.reserve(retained)?;
                            if let Some(proof)=b.with_live_scope(|b|cross_column_chord(
                                program,&settings,bindings,hull,&previous,&previous_velocity,&end,&velocity,b,c))?{
                                return Ok(proof);
                            }
                        }
                    }
                    Ok(ordinary)
                },
            }})?;
            let retained=super::held(&continuous,b,c)?;b.reserve(retained)?;
            if continuous["state"]!="proved"||continuous["geometry"]["coverageComplete"]!=true{
                // Retain a bounded locator of the independent failing
                // predicate rather than discarding the physical reason.
                b.charge(4096,c)?;
                return Err(format!("E_UNIDENTIFIED: actual liquid height movement failed the independent native swept-shell gate at source window {i}:{}",super::continuous::failure_location(&continuous)).into());
            }
            b.reserve(bytes(dimension,128)?.checked_add(3072).ok_or("E_LIMIT: actual native liquid motion frame")?)?;
            let mut row=json!({"state":{"coordinates":end,"velocity":velocity},"converged":true,
                "integration":{"method":"conserved-shallow-liquid-channel","startTime":time,"dt":dt,"sourceClock":settings["clock"],
                    "initialContactImpact":null}});
            if let Some(window)=input["clippedForceWindows"].get(i){
                let observers=&window["observers"];
                if !observers.is_null(){
                    let observer=super::copy(observers,b,c)?;
                    b.reserve(1024)?;
                    let request=json!({"clock":settings["clock"],"time":time,"dt":dt,
                        "trajectory":{"interpolation":"linear"},"controlReceipts":observer});
                    row["integration"]["observations"]=super::observation::step(
                        program,&request,&previous,&previous_velocity,&end,&velocity,b,c)?;
                }
            }
            if let Some(plan)=tracer.as_ref().filter(|p|p.rotor.is_some()){
                // The chord certificate remains for the liquid and other
                // bindings. Independently exclude a cross-surface collision
                // on the *actual* rotor arc: all original vertices must be
                // direct world surfaces, their liquid heights stay strictly
                // above the entire rigid-yaw support at both segment ends,
                // and the original water geometry is linear in this window.
                let mut radii=[0f64;2];
                for face in array(&input["collisionGeometry"]["triangles"])?{
                    b.charge(48,c)?;
                    let who=&face["source"]["component"];
                    let kind=if who==component{0}else if who==plan.name{1}else{
                        return Err("E_SCOPE: unrelated collision face lies outside exact immersed rotor proof".into());
                    };
                    let radius=real(&face["thickness"])?;
                    if radius<0.{return Err("E_BINDING: original mounted path has negative collision radius".into());}
                    radii[kind]=radii[kind].max(radius);
                }
                let radius=interval::Range::exact(radii[0]).add(interval::Range::exact(radii[1]));
                if !radius.defined{return Err("E_NUMERIC: original rotor and water collision radius".into());}
                for v in array(&input["collisionGeometry"]["vertices"])?{
                    b.charge(96,c)?;
                    let who=&v["source"]["component"];
                    if who!=component&&who!=plan.name{
                        return Err("E_SCOPE: unrelated collision surface lies outside exact immersed rotor proof".into());
                    }
                    let positions=array(&v["position"])?;
                    if positions.len()!=3{return Err("E_BINDING: original mounted path collision XYZ positions".into());}
                    for (world,term) in positions.iter().enumerate(){
                        let coordinate=size(&term["index"])?;
                        let source=bindings.get(coordinate).ok_or("E_BINDING: exact mounted path direct coordinate incidence")?;
                        if term["op"]!="coordinate"||source["id"]!=*who||source["vertex"]!=v["source"]["vertex"]||size(&source["axis"])?!=world{
                            return Err("E_SCOPE: exact mounted rotor/water path requires its independent direct world surface incidence".into());
                        }
                        if who==component&&world==axis{
                            let head=interval::Range::exact(previous[coordinate].min(end[coordinate]));
                            plan.verify_surface_separation(head.sub(radius),axis)?;
                        }
                    }
                }
                let mut playback=super::copy(&frame["rotorWindow"],b,c)?;
                if playback.is_null(){return Err("E_BINDING: actual mounted rotor has no time-resolved wet exchange".into());}
                playback["separation"]=json!("direct-original-surfaces; fixed-height rigid rotor beneath every original linear water face");
                row["integration"]["immersedRotorWindow"]=playback;
            }
            if tracer.is_some(){
                row["integration"]["immersedParticleSolvedState"]=super::copy(&frame["immersedParticle"],b,c)?;
                row["integration"]["immersedParticleVisualPath"]=if tracer.as_ref().is_some_and(|p|p.rotor.is_some()){
                    json!("retained actual finite-volume substep drag with analytic inter-key rigid yaw; liquid render heights remain linear")
                }else{json!("bound source-key chord in native playback; physical substep residence checked separately")};
            }
            if fleet.is_some(){
                row["integration"]["immersedFleetSolvedStates"]=super::copy(&frame["immersedFleet"],b,c)?;
                row["integration"]["immersedFleetVisualPath"]=json!("native measured hull endpoint projection; source-key chord separately swept; physical pressure trajectory verified inside each disjoint lane");
            }
            if let Some(hull)=&planar{
                row["integration"]["immersedPlanarSolidSolvedState"]=super::copy(&frame["immersedPlanarSolid"],b,c)?;
                if !frame["floatingHullWetState"].is_null(){
                    row["integration"]["floatingHullWetState"]=super::copy(&frame["floatingHullWetState"],b,c)?;
                }
                row["integration"]["immersedPlanarSolidVisualPath"]=if hull.has_spatial_rigid(){
                    if frame["spatialRigidWindow"].is_null(){return Err("E_BINDING: solved six-axis rigid motion lost its actual native pressure holds".into());}
                    row["integration"]["spatialRigidWindow"]=super::copy(&frame["spatialRigidWindow"],b,c)?;
                    json!("six-axis pressure half-hold numerical replay with an independently bounded body-sphere hydraulic path; generic pair-collision witness is only for source-key chords")
                }else if hull.has_fixed_bearing(){
                    json!("original pressure torque drives exact rigid source keys; full bearing sweep bounded independently; display between source keys is a chord, not exact rigid replay")
                }else{json!("physical two-axis native pressure substeps checked separately; bound source-key chord in original rigid geometry playback")};
            }
            if bottom.is_some(){row["integration"]["movingBottomSolvedStates"]=super::copy(&frame["movingBottomStates"],b,c)?;
                row["integration"]["movingBottomVisualPath"]=json!("source-key chord independently swept; separate hydrostatic pressure substep trajectory");}
            row["continuousVerification"]=continuous;
            Ok((end,velocity,row))
        })?;
        let retained=super::held(&row,b,c)?;b.reserve(retained)?;
        if i==0{b.reserve(bytes(dimension,8)?)?;start_slope=Some(velocity.clone());}
        frames.push(row);
        previous=end;previous_velocity=velocity;
    }
    let terminal=frames.last().ok_or("E_INTEGRITY: completed liquid animation")?;
    let motion_state=super::copy(&terminal["state"],b,c)?;
    if input["periodic"]==true{
        let tolerated=real(&input["channel"]["maximumPeriodicDepthDifferenceMetres"])?;
        let first_slope=start_slope.ok_or("E_BINDING: actual opening liquid surface derivative")?;
        let drift=real(&input["channel"]["maximumPeriodicSurfaceSpeedDifferenceMetresPerSecond"])?;
        if drift<=0.||previous.iter().zip(first).any(|(x,y)|(x-y).abs()>tolerated)||
            previous_velocity.iter().zip(&velocity_at_start).zip(first_slope).any(|((x,y),z)|(x-y).abs()>drift||(x-z).abs()>drift){
            return Err("E_UNIDENTIFIED: original visible liquid coordinate or derivative seam does not close".into());
        }
    }
    Ok(json!({"state":motion_state,"initial":resolved_initial,"frames":frames,"converged":true,"conservation":water}))
}

// Lower the translated hull's world-coordinate chord into an exactly
// equivalent basis for collision evaluation. Independent coordinate
// intervals otherwise charge a shared large translation against every
// tiny local edge. Keep any nonzero binary64 key-rounding deformation;
// equality of the two linear endpoint expressions is checked exactly,
// not assumed from the hydraulic rigid-body model.
fn cross_column_chord(
    program:&Value, settings:&Value, bindings:&[Value], hull:&particle::Plan<'_>,
    previous:&[f64], previous_velocity:&[f64], end:&[f64], velocity:&[f64],
    b:&mut Budget, c:&AtomicBool,
)->Result<Option<Value>>{
    use crate::native_geometry::exact_affine_enclosure;
    let original=&settings["collisionGeometry"];
    let vertices=array(&original["vertices"])?;
    if settings["trajectory"]["interpolation"]!="linear"||hull.cross.is_none()||
        size(&program["maximumExpressionNodes"])?<3||
        size(&program["maximumExpressionDepth"])?<1{return Ok(None);}
    let mut anchor=None;
    let mut rows=Vec::new();
    b.reserve(bytes(vertices.len(),128)?)?;
    rows.try_reserve_exact(vertices.len())?;
    for (ordinal,vertex) in vertices.iter().enumerate(){
        b.charge(96,c)?;
        let source=&vertex["source"];
        if source["component"]!=hull.name{continue;}
        let Some(terms)=vertex["position"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
        let mut indices=[0;3];
        for (axis,term) in terms.iter().enumerate(){
            if term["op"]!="coordinate"{return Ok(None);}
            let index=size(&term["index"])?;
            let Some(binding)=bindings.get(index)else{return Ok(None);};
            if binding["id"]!=hull.name||binding["vertex"]!=source["vertex"]||size(&binding["axis"])?!=axis||
                (axis!=hull.world_axis&&previous[index]!=end[index]){
                return Ok(None);
            }
            indices[axis]=index;
        }
        anchor.get_or_insert(indices[hull.world_axis]);
        rows.push((ordinal,indices));
    }
    let Some(anchor)=anchor else{return Ok(None);};
    let mut span=[0f64;2];
    let mut offsets=Vec::new();
    b.reserve(bytes(rows.len(),32)?)?;
    offsets.try_reserve_exact(rows.len())?;
    for (_,indices) in &rows{
        let at=indices[hull.world_axis];
        let [a,z]=[
            exact_affine_enclosure(&[1.,-1.],&[previous[at],previous[anchor]],0.,b,c)?,
            exact_affine_enclosure(&[1.,-1.],&[end[at],end[anchor]],0.,b,c)?];
        if a[0]!=a[1]||z[0]!=z[1]||!a[0].is_finite()||!z[0].is_finite(){return Ok(None);}
        if a[0].abs()>span[0].abs(){span=[a[0],z[0]];}
        offsets.push([a[0],z[0]]);
    }
    let stretched=offsets.iter().any(|[a,z]|a!=z);
    // Rounding may give different local endpoint widths. For a common
    // axial scale, independently bind an exact affine map of BOTH actual
    // keys; this retains the rounding change without claiming isometry.
    if stretched&&(span[0]==0.||span[1]==0.||span[0].is_sign_positive()!=span[1].is_sign_positive()||
        size(&program["maximumExpressionNodes"])?<11||size(&program["maximumExpressionDepth"])?<2){
        return Ok(None);
    }
    let mut local_settings=super::copy(settings,b,c)?;
    b.reserve(bytes(previous.len().checked_add(1).ok_or("E_LIMIT: exact translated hull chord extent")?,64)?)?;
    let (mut begin,mut finish)=(previous.to_vec(),end.to_vec());
    let (mut start_rate,mut finish_rate)=(previous_velocity.to_vec(),velocity.to_vec());
    let width=begin.len();
    if stretched{
        let rate=(span[1]-span[0])/real(&settings["dt"])?;
        if !rate.is_finite(){return Ok(None);}
        begin.push(span[0]);finish.push(span[1]);start_rate.push(rate);finish_rate.push(rate);
        b.reserve(32)?;
        local_settings["coordinateUnits"].as_array_mut()
            .ok_or("E_INVARIANT: actual chord coordinate units")?.push(json!("m"));
    }
    for ((ordinal,indices),[a,z]) in rows.into_iter().zip(offsets){
        b.charge(96,c)?;
        let mut local=indices.map(|i|previous[i]);
        local[hull.world_axis]=if stretched{
            let u=a/span[0];
            if !u.is_finite()||
                exact_affine_enclosure(&[u,-1.],&[span[0],a],0.,b,c)?!=[0.;2]||
                exact_affine_enclosure(&[u,-1.],&[span[1],z],0.,b,c)?!=[0.;2]{
                return Ok(None);
            }
            u
        }else{a};
        for axis in 0..3{
            let expr=if stretched{
                b.reserve(2048)?;
                let terms:[Value;3]=std::array::from_fn(|k|{
                    let scale=if axis!=k{json!(0.)}
                        else if axis==hull.world_axis{json!({"op":"coordinate","index":width})}
                        else{json!(1.)};
                    json!({"op":"mul","args":[scale,local[k]]})
                });
                let offset=if axis==hull.world_axis{json!({"op":"coordinate","index":anchor})}else{json!(0.)};
                json!({"op":"add","args":[terms[0],terms[1],terms[2],offset]})
            }else if axis==hull.world_axis{
                b.reserve(512)?;
                json!({"op":"add","args":[local[axis],{"op":"coordinate","index":anchor}]})
            }else{json!(local[axis])};
            local_settings["collisionGeometry"]["vertices"][ordinal]["position"][axis]=expr;
        }
    }
    let mut proof=super::continuous::verify_basis(program,&local_settings,
        &begin,&start_rate,&finish,&finish_rate,b,c)?;
    if !matches!(proof["state"].as_str(),Some("proved"|"violating")){return Ok(None);}
    let basis=proof["geometry"]["geometry"].take();
    let basis_path=proof["path"].take();
    proof["geometry"]["geometry"]=super::copy(original,b,c)?;
    b.reserve(bytes(previous.len(),96)?.checked_add(4096).ok_or("E_LIMIT: exact translated hull chord receipt")?)?;
    let mut world_path=json!({});
    for (field,v) in basis_path.as_object().ok_or("E_INVARIANT: actual chord certificate path")?{
        if !matches!(field.as_str(),"startCoordinates"|"endCoordinates"|"startVelocity"|"endVelocity"|"coordinateUnits"){
            world_path[field]=super::copy(v,b,c)?;
        }
    }
    world_path["startCoordinates"]=json!(previous);world_path["endCoordinates"]=json!(end);
    world_path["startVelocity"]=json!(previous_velocity);world_path["endVelocity"]=json!(velocity);
    world_path["coordinateUnits"]=super::copy(&settings["coordinateUnits"],b,c)?;
    proof["path"]=world_path;
    let mut receipt=json!({"schema":"asterion.native-exact-cross-column-chord-basis/1",
        "scope":"original source identities and every primitive pair; exact algebraic change of coordinate basis",
        "component":hull.name,"worldAxis":hull.world_axis,"anchorCoordinate":anchor,
        "observedWidthCoordinate":stretched.then_some(width)});
    receipt["geometry"]=basis;receipt["path"]=basis_path;
    proof["geometry"]["exactCrossColumnChordBasis"]=receipt;
    Ok(Some(proof))
}

#[path="owned_mechanics_fluid_stage.rs"]
mod journal;
pub(super) use journal::stage;

fn array(value:&Value)->Result<&[Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||"E_SHAPE: actual retained liquid visibility frames".into())
}

#[cfg(test)]
mod future_liquid_source_fixtures{
    use super::*;
    #[test]
    fn liquid_mask_left_limit_and_dye_rate_must_close_before_periodic_publication(){
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<22,1<<24);
        let times=[(0,1),(1,4),(3,4),(1,1)].map(|(n,d)|json!({"numerator":n,"denominator":d}));
        let policy=json!({"schema":"asterion.native-periodic-liquid-material-policy/1",
            "maximumColorDifference":0.,"maximumColorRateDifferencePerSecond":1e-10});
        let mut track=json!({"times":times,"channels":[
            {"property":"surface-visibility","interpolation":"step","values":[[0.],[1.],[0.],[0.]]},
            {"property":"base-color-linear-rgb","interpolation":"linear","values":[[0.5,0.,0.],[0.75,0.,0.],[0.25,0.,0.],[0.5,0.,0.]]}]});
        let receipt=observe_periodic_material_seam(&track,&times,&policy,&mut budget,&c).unwrap();
        assert_eq!(receipt["checkedVisibilitySlots"],1);
        track["channels"][0]["values"][2]=json!([1.]);
        assert!(observe_periodic_material_seam(&track,&times,&policy,&mut budget,&c).unwrap_err().to_string().contains("MASK"));
        track["channels"][0]["values"][2]=json!([0.]);
        track["channels"][1]["values"][2]=json!([0.5,0.,0.]);
        assert!(observe_periodic_material_seam(&track,&times,&policy,&mut budget,&c).unwrap_err().to_string().contains("derivative"));
    }

    #[test]
    fn periodic_warm_trials_cannot_reset_independent_liquid_evidence_grants(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<27);
        let signed=|total|json!({"energyVerification":{"schema":"asterion.native-shallow-liquid-energy-policy/1",
            "maximumAdvectionEnergyIncreasePerDensityPerSubstep":0.01,"maximumCumulativeAdvectionEnergyIncreasePerDensity":total}});
        let trial=|total,b:&mut Budget|->Value{
            let compiled=energy::Policy::read(&signed(total),&[0.],8.,1.).unwrap().unwrap();
            let mut ledger=compiled.ledger();let mut step=energy::Step::empty();
            step.cell(&ledger,[[1.,0.,0.],[1.,0.1,0.],[1.,0.1,0.],[1.,0.1,0.]],0.,b,&c).unwrap();
            ledger.submit(step).unwrap();ledger.receipt()
        };
        let observation=trial(0.008,&mut b);
        let mut failed=RunEvidence::default();
        failed.add(1,&observation,&Value::Null,&mut b,&c).unwrap();
        assert!(failed.add(1,&observation,&Value::Null,&mut b,&c).unwrap_err().to_string().contains("cumulative"));
        let observed=trial(0.02,&mut b);
        let mut accepted=RunEvidence::default();
        accepted.add(1,&observed,&Value::Null,&mut b,&c).unwrap();
        accepted.add(1,&observed,&Value::Null,&mut b,&c).unwrap();
        let actual=accepted.scope(1,2).unwrap();
        assert_eq!(actual["publishedVerifiedSubsteps"],1);
        assert_eq!(actual["discardedWarmVerifiedSubsteps"],1);
        assert_eq!(actual["aggregateIndependentWarmAndPublishedEvidence"]["mechanicalEnergy"]["observedSubsteps"],2);
        assert_eq!(observed["observedSubsteps"],1);
    }

    #[test]
    fn submerged_tracer_and_water_exchange_actual_momentum_and_resume_native_geometry(){
        let c=AtomicBool::new(false);
        let budget=||Budget::new(1<<28,1<<31);
        let times=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":32}),
            json!({"numerator":1,"denominator":16})];
        let mut positions=Vec::new();let mut velocities=Vec::new();let mut bindings=Vec::new();
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut targets=Vec::new();
        for cell in 0..5{
            let body=cell==4;
            let name=if body{"tracer"}else{"water"};
            let x=(if body{0}else{cell%2})as f64;let z=(if body{0}else{cell/2})as f64;
            let mut corners=[0;3];
            for (j,(dx,dz)) in [(0.,0.),(0.03125,0.),(0.,0.03125)].into_iter().enumerate(){
                let vertex=if body{j}else{cell*3+j};
                corners[j]=vertices.len();let base=positions.len();
                for axis in 0..3{
                    bindings.push(json!({"kind":"component","id":name,"vertex":vertex,"axis":axis,"frame":"world","unit":"m"}));
                }
                positions.extend([x+dx,if body{0.25}else{1.},z+dz]);
                velocities.extend([if body{0.2}else{0.},0.,0.]);
                vertices.push(json!({"id":{"component":name,"vertex":vertex},"source":{"component":name,"vertex":vertex},
                    "position":[{"op":"coordinate","index":base},{"op":"coordinate","index":base+1},{"op":"coordinate","index":base+2}]}));
                if !body{targets.push(json!({"cell":cell,"coordinate":base+1,"bedLevelMetres":0.}));}
            }
            triangles.push(json!({"id":{"component":name,"triangle":if body{0}else{cell}},
                "source":{"component":name,"triangle":if body{0}else{cell}},"vertices":corners,"thickness":0.}));
        }
        let source=json!({"periodic":false,"trajectory":{"interpolation":"linear"},"times":times,"coordinates":positions.len(),
            "collidingNativeSurface":true,"bindings":bindings,
            "initial":{"coordinates":positions,"velocity":velocities,"multipliers":[]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "sourceBindings":bindings,"vertices":vertices,"triangles":triangles,
                "surfacePhysics":{"water":{"domain":"surface"},"tracer":{"domain":"surface"}}},
            "channel":{"schema":"asterion.native-conserved-shallow-liquid-channel/1","boundary":"periodic",
                "component":"water","verticalAxis":1,"initialState":([[1.,0.,0.,0.];4]),
                "minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,
                "linearDragPerSecond":0.,"courantLimit":0.3,"accelerationMetresPerSecondSquared":[0.,0.],
                "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
                "grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1","columns":2,"rows":2,
                    "maximumPlanarCellBindingErrorMetres":0.0625,"accelerationAcrossMetresPerSecondSquared":[0.,0.]},
                "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1","maximumMomentumResidualPerDensityPerSubstep":1e-8},
                "energyVerification":{"schema":"asterion.native-shallow-liquid-energy-policy/1",
                    "maximumAdvectionEnergyIncreasePerDensityPerSubstep":1e-7,"maximumCumulativeAdvectionEnergyIncreasePerDensity":1e-6},
                "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,
                "maximumPeriodicDyeDifference":1e-6,"coordinateTargets":targets,
                "immersedParticle":{"schema":"asterion.native-two-way-immersed-tracer/1","component":"tracer","cell":0,"worldAxis":0,
                    "massKg":1.,"liquidDensityKgPerCubicMetre":1.,"dragKgPerSecond":2.,"minimumSubmersionMetres":0.125}}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel-stage",
            "fluid":{"maximumCells":16,"maximumSubsteps":64,"immersedParticlePolicy":{"schema":"asterion.native-two-way-immersed-tracer-policy/1",
                "maximumDragKgPerSecond":4.,"maximumExchangeMomentumResidualNewtonSeconds":1e-8,
                "maximumExchangeEnergyResidualJoules":1e-8,"maximumExchangePositionResidualMetres":1e-8}},
            "maximumExpressionNodes":128,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":48,"maximumDepth":8,"minimumParameterWidth":0.003,"scaledTolerance":0.},
            "collision":{"maximumVertices":24,"maximumTriangles":12,"maximumPairs":64,"leafTriangles":4,
                "maximumCoverageCells":48,"maximumDepth":8,"maximumIntervals":48,"minimumParameterWidth":0.003}});
        let mut forge=source.clone();
        forge["immersedParticleContinuation"]=json!({"state":{"velocityMetresPerSecond":123.},
            "component":"tracer","originalCoordinates":source["initial"]["coordinates"]});
        assert!(animate(&program,&forge,&mut budget(),&c).unwrap_err().to_string().contains("authored source"));
        assert!(stage(&program,&json!({"source":forge,"frontier":null}),&mut budget(),&c)
            .unwrap_err().to_string().contains("authored source"));
        let whole=animate(&program,&source,&mut budget(),&c).unwrap();
        let first=&whole["conservation"]["frames"][0];
        let moving=particle::State::read(&first["immersedParticle"]).unwrap();
        assert!(moving.displacement>0.&&moving.velocity<0.2);
        assert!(real(&first["state"][0][1]).unwrap()>0.);
        assert!(real(&whole["conservation"]["immersedParticleExchange"]["dissipatedExchangeEnergyJoules"][0]).unwrap()>0.);
        let first=stage(&program,&json!({"source":source,"frontier":null}),&mut budget(),&c).unwrap();
        let second=stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(second["frame"],whole["frames"][1]);
        assert_eq!(second["conservation"]["frames"],whole["conservation"]["frames"]);
        assert_eq!(second["conservation"]["immersedParticleExchange"]["observedSubsteps"],
            whole["conservation"]["verifiedSubsteps"]);
        for proof in [&whole["conservation"],&second["conservation"]]{
            let combined=&proof["immersedParticleExchange"]["wholeHorizontalMomentum"];
            assert_eq!(combined["observedSubsteps"],proof["verifiedSubsteps"]);
            assert_eq!(combined["worldAxes"],json!([0,2]));
            assert!(real(&combined["actualLiquidMomentumDeltaNewtonSeconds"][0][0]).unwrap()>0.);
            assert!(real(&combined["actualBodyMomentumDeltaNewtonSeconds"][0][1]).unwrap()<0.);
            assert_eq!(combined["independentlyReconstructedExternalImpulseNewtonSeconds"],json!([[0.,0.],[0.,0.]]));
        }
        let mut wrong_impulse=first["frontier"].clone();
        wrong_impulse["conservation"]["immersedParticleExchange"]["wholeHorizontalMomentum"]
            ["actualLiquidMomentumDeltaNewtonSeconds"][0]=json!([1.,1.]);
        assert!(stage(&program,&json!({"source":source,"frontier":wrong_impulse}),&mut budget(),&c)
            .unwrap_err().to_string().contains("lost actual liquid/body endpoints"));
        let mut altered=first["frontier"].clone();altered["immersedParticle"]["velocityMetresPerSecond"]=json!(0.02);
        assert!(stage(&program,&json!({"source":source,"frontier":altered}),&mut budget(),&c)
            .unwrap_err().to_string().contains("physical tracer state"));

        // The rotor has no translational freedom and starts with actual
        // vertex velocities of a rigid yaw. Its kinetic energy now moves
        // the initially still wet cell and its mesh rotates on both paths.
        let mut mounted=source.clone();
        let base=size(&mounted["coordinates"]).unwrap()-9;
        let speeds=mounted["initial"]["velocity"].as_array_mut().unwrap();
        for (k,v) in [0.,0.,0.,0.,0.,-0.015625,0.015625,0.,0.].into_iter().enumerate(){speeds[base+k]=json!(v);}
        mounted["channel"]["immersedParticle"]["anchoredRotor"]=json!({
            "schema":"asterion.native-anchored-immersed-rotor/1","pivotMetres":[0.,0.25,0.],
            "effectiveTangentLeverArmMetres":0.015625,"axialMomentOfInertiaKgMetresSquared":0.0009765625,
            "initialAngularSpeedRadiansPerSecond":0.5,"maximumAbsoluteAngleRadians":0.25});
        let mut mounted_program=program.clone();
        let grant=&mut mounted_program["fluid"]["immersedParticlePolicy"];
        grant["allowAnchoredImmersedRotor"]=json!(true);
        grant["maximumRotorAngularImpulseResidualNewtonMetreSeconds"]=json!(1e-10);
        grant["maximumRotorAngleResidualRadians"]=json!(1e-10);
        grant["maximumRotorProjectionErrorMetres"]=json!(1e-10);
        grant["maximumRotorVelocityErrorMetresPerSecond"]=json!(1e-10);
        grant["maximumRotorAbsoluteAngleRadians"]=json!(1.);
        let rotating=animate(&mounted_program,&mounted,&mut budget(),&c).unwrap();
        let angle=real(&rotating["conservation"]["frames"][0]["immersedParticle"]["angularPositionRadians"]).unwrap();
        let omega=real(&rotating["conservation"]["frames"][0]["immersedParticle"]["angularSpeedRadiansPerSecond"]).unwrap();
        assert!(angle>0.&&omega<0.5&&omega>0.);
        assert!(real(&rotating["conservation"]["frames"][0]["state"][0][1]).unwrap()>0.);
        assert_eq!(rotating["frames"][0]["state"]["coordinates"][base],json!(0.));
        assert!(real(&rotating["frames"][0]["state"]["coordinates"][base+5]).unwrap()<0.);
        let receipt=&rotating["conservation"]["immersedParticleExchange"]["anchoredRotor"];
        assert_eq!(receipt["signedEffectiveArmMetres"],json!([0.,0.,0.015625]));
        assert!(real(&receipt["actualRotorAngularImpulseNewtonMetreSeconds"][1]).unwrap()<0.);
        assert!(real(&receipt["dissipatedKineticEnergyJoules"][0]).unwrap()>0.);
        let win=stage(&mounted_program,&json!({"source":mounted,"frontier":null}),&mut budget(),&c).unwrap();
        let after=stage(&mounted_program,&json!({"source":mounted,"frontier":win["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(after["frame"],rotating["frames"][1]);
        assert_eq!(after["conservation"]["frames"],rotating["conservation"]["frames"]);
        let window=&rotating["frames"][0]["integration"]["immersedRotorWindow"];
        let (model,holds)=super::super::rotor_replay::original_rows(window,&rotating["frames"][0]["integration"]["sourceClock"]).unwrap();
        let model=super::super::rotor_replay::Model::read(model).unwrap();
        let first=super::super::rotor_replay::read_row(&holds[0],&model,&mut budget(),&c).unwrap();
        let angle_at_mid=first.angle((first.start+first.end)*0.5).unwrap();
        assert!(angle_at_mid>0.&&angle_at_mid<angle);
        let projected=super::super::rotor_replay::project([0.03125,0.25,0.],model.pivot,model.axis,angle_at_mid);
        assert!((projected[0].hypot(projected[2])-0.03125).abs()<1e-14);
        assert_eq!(win["frame"]["integration"]["immersedRotorWindow"],*window);

        let mut false_angular=win["frontier"].clone();
        false_angular["conservation"]["immersedParticleExchange"]["anchoredRotor"]
            ["actualRotorAngularImpulseNewtonMetreSeconds"]=json!([1.,1.]);
        assert!(stage(&mounted_program,&json!({"source":mounted,"frontier":false_angular}),&mut budget(),&c)
            .unwrap_err().to_string().contains("moment balance"));
        let mut wrong_bearing=win["frontier"].clone();
        wrong_bearing["conservation"]["immersedParticleExchange"]["anchoredRotor"]
            ["derivedBearingTangentImpulseNewtonSeconds"]=json!([1.,1.]);
        assert!(stage(&mounted_program,&json!({"source":mounted,"frontier":wrong_bearing}),&mut budget(),&c).is_err());
        let mut incompatible_spin=mounted.clone();
        incompatible_spin["initial"]["velocity"][base+5]=json!(0.0);
        assert!(animate(&mounted_program,&incompatible_spin,&mut budget(),&c).unwrap_err().to_string().contains("point velocities"));

        let mut solid=source.clone();
        let base=size(&solid["coordinates"]).unwrap();
        let ordinal=solid["collisionGeometry"]["vertices"].as_array().unwrap().len();
        solid["coordinates"]=json!(base+3);
        solid["initial"]["coordinates"].as_array_mut().unwrap().extend([json!(0.),json!(0.375),json!(0.)]);
        solid["initial"]["velocity"].as_array_mut().unwrap().extend([json!(0.2),json!(0.),json!(0.)]);
        for axis in 0..3{
            solid["bindings"].as_array_mut().unwrap().push(json!({"kind":"component","id":"tracer","vertex":3,"axis":axis,
                "frame":"world","unit":"m"}));
        }
        solid["collisionGeometry"]["sourceBindings"]=solid["bindings"].clone();
        solid["collisionGeometry"]["vertices"].as_array_mut().unwrap().push(json!({
            "id":{"component":"tracer","vertex":3},"source":{"component":"tracer","vertex":3},
            "position":(0..3).map(|k|json!({"op":"coordinate","index":base+k})).collect::<Vec<_>>()}));
        let geometry=solid["collisionGeometry"]["triangles"].as_array_mut().unwrap();
        for (i,fac) in geometry[..4].iter_mut().enumerate(){fac["source"]=json!({"component":"water","triangle":i});}
        let v=[ordinal-3,ordinal-2,ordinal-1,ordinal];
        geometry[4]["source"]=json!({"component":"tracer","triangle":0});
        for (i,t) in [[0,3,1],[0,2,3],[1,3,2]].into_iter().enumerate(){
            geometry.push(json!({"id":{"component":"tracer","triangle":i+1},"source":{"component":"tracer","triangle":i+1},
                "vertices":t.map(|j|v[j]),"thickness":0.}));
        }
        solid["collisionGeometry"]["surfacePhysics"]["tracer"]=json!({"domain":"solid","solidRule":"even-odd"});
        solid["channel"]["immersedParticle"]["residentDisplacedSolid"]=json!({
            "schema":"asterion.native-resident-convex-solid-liquid-displacement/1","maximumEquivalentBedErrorMetres":1e-8});
        let expected=0.03125*0.03125*0.125/6.;
        // The authored visible water head remains 1 m: only WATER enters
        // the conserved depth, while the actual tetra volume occupies room.
        solid["channel"]["initialState"][0][0]=json!(1.-expected);
        let mut solid_program=program.clone();
        // The independent closed-solid check needs explicit directional and
        // per-probe grants; no volume or contact predicate is bypassed.
        solid_program["collision"]["containmentDirections"]=json!([[1.,0.,0.],[0.,1.,0.],[0.,0.,1.],[1.,2.,3.]]);
        solid_program["collision"]["maximumContainmentTests"]=json!(16);
        let grant=&mut solid_program["fluid"]["immersedParticlePolicy"];
        grant["allowResidentDisplacedSolid"]=json!(true);
        grant["maximumDisplacedSolidFaces"]=json!(16);
        grant["maximumDisplacedSolidVolumeCubicMetres"]=json!(0.1);
        grant["maximumDisplacedSolidBedErrorMetres"]=json!(1e-8);
        let run=animate(&solid_program,&solid,&mut budget(),&c).unwrap();
        let liquid=&run["conservation"];
        let proof=&liquid["immersedParticleExchange"]["residentDisplacedSolid"];
        assert_eq!(liquid["immersedParticleExchange"]["displacedVolumeModel"],true);
        assert!(real(&proof["actualSolidVolumeCubicMetres"][0]).unwrap()<=expected
            &&real(&proof["actualSolidVolumeCubicMetres"][1]).unwrap()>=expected);
        assert!((real(&liquid["actualCellBedLevelsMetres"][0]).unwrap()-expected).abs()<1e-13);
        assert_eq!(proof["retainedStateVolume"],"water-only");
        assert!(real(&liquid["frames"][1]["immersedParticle"]["signedDisplacementMetres"]).unwrap()>0.);
        let first=stage(&solid_program,&json!({"source":solid,"frontier":null}),&mut budget(),&c).unwrap();
        let mut forged_floor=first["frontier"].clone();
        forged_floor["conservation"]["actualCellBedLevelsMetres"][0]=json!(0.);
        assert!(stage(&solid_program,&json!({"source":solid,"frontier":forged_floor}),&mut budget(),&c)
            .unwrap_err().to_string().contains("original cell levels"));
        let reopened=stage(&solid_program,&json!({"source":solid,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(reopened["conservation"]["frames"],liquid["frames"]);
        let mut open=solid.clone();
        open["collisionGeometry"]["triangles"].as_array_mut().unwrap().pop();
        assert!(animate(&solid_program,&open,&mut budget(),&c).unwrap_err().to_string().contains("closed"));
        let mut forged=first["frontier"].clone();
        forged["conservation"]["immersedParticleExchange"]["residentDisplacedSolid"]["sourceTriangleIds"]=json!([0,1,2,99]);
        assert!(stage(&solid_program,&json!({"source":solid,"frontier":forged}),&mut budget(),&c).is_err());
        let mut yaw=solid.clone();
        yaw["channel"]["immersedParticle"]["residentDisplacedSolid"]["prescribedYaw"]=json!({
            "schema":"asterion.native-resident-prescribed-yaw/1","pivotMetres":[0.,0.25,0.],
            "stereographicGainPerSecondSquared":64.,"maximumProjectionErrorMetres":1e-8});
        solid_program["fluid"]["immersedParticlePolicy"]["allowResidentPrescribedYaw"]=json!(true);
        solid_program["fluid"]["immersedParticlePolicy"]["maximumYawProjectionErrorMetres"]=json!(1e-8);
        let rotated=animate(&solid_program,&yaw,&mut budget(),&c).unwrap();
        let con=&rotated["conservation"];
        let proof=&con["immersedParticleExchange"]["residentDisplacedSolid"];
        assert_eq!(proof["prescribedYaw"]["continuousClosedColumnResidenceIndependentOfPoseSamples"],true);
        assert_eq!(proof["actualSolidVolumeCubicMetres"],liquid["immersedParticleExchange"]["residentDisplacedSolid"]["actualSolidVolumeCubicMetres"]);
        let end=&rotated["frames"][1]["state"]["coordinates"];
        let drift=real(&con["frames"][1]["immersedParticle"]["signedDisplacementMetres"]).unwrap();
        // Rotating the +X native vertex about the positive Y axis at
        // t=1/16 gives u=1/4, cos=15/17 and sin=8/17.
        assert!((real(&end[base-6]).unwrap()-drift-0.03125*15./17.).abs()<1e-10);
        assert!((real(&end[base-4]).unwrap()+0.03125*8./17.).abs()<1e-10);
        let first=stage(&solid_program,&json!({"source":yaw,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&solid_program,&json!({"source":yaw,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],rotated["frames"][1]);
        let mut forged=first["frontier"].clone();
        forged["state"]["coordinates"][base-4]=json!(0.01);
        assert!(stage(&solid_program,&json!({"source":yaw,"frontier":forged}),&mut budget(),&c).is_err());
        let mut outsider=yaw.clone();
        outsider["channel"]["immersedParticle"]["residentDisplacedSolid"]["prescribedYaw"]["pivotMetres"]=json!([0.75,0.25,0.]);
        assert!(animate(&solid_program,&outsider,&mut budget(),&c).is_err());
        let mut sliding=solid.clone();
        let speeds=sliding["initial"]["velocity"].as_array_mut().unwrap();
        for at in (base-9..base+1).step_by(3){speeds[at]=json!(8.);}
        sliding["channel"]["immersedParticle"]["dragKgPerSecond"]=json!(0.);
        sliding["channel"]["immersedParticle"]["residentDisplacedSolid"]["prescribedCrossColumn"]=json!({
            "schema":"asterion.native-prescribed-immersed-solid-cross-column/1","cells":[0,1],"speedMetresPerSecond":8.,
            "maximumPartitionErrorCubicMetres":1e-8,"maximumCumulativeActuatorWorkJoules":1e-6});
        let grant=&mut solid_program["fluid"]["immersedParticlePolicy"];
        grant["allowPrescribedCrossColumn"]=json!(true);
        grant["maximumPrescribedCrossColumnSpeedMetresPerSecond"]=json!(10.);
        grant["maximumCrossColumnPartitionErrorCubicMetres"]=json!(1e-8);
        grant["maximumCrossColumnCumulativeActuatorWorkJoules"]=json!(1e-6);
        grant["maximumCrossColumnCells"]=json!(4);
        let sliding_result=animate(&solid_program,&sliding,&mut budget(),&c).unwrap();
        // The primary verifier can now prove the original world chord
        // using correlated retained coordinate differences. It must not
        // deliberately discard a valid certificate merely to exercise
        // the exact reparameterization fallback. Check every published
        // cell, and independently exercise the fallback on those same
        // actual retained paths below.
        for frame in array(&sliding_result["frames"]).unwrap(){
            let proof=&frame["continuousVerification"];
            let shell=&proof["geometry"];
            assert_eq!(proof["state"],"proved");
            assert_eq!(shell["state"],"proved");
            assert_eq!(shell["coverageComplete"],true);
            assert_eq!(shell["geometry"],sliding["collisionGeometry"]);
            assert_eq!(proof["path"]["endCoordinates"],frame["state"]["coordinates"]);
            assert_eq!(shell["excludedPairs"],json!([]));
            assert_eq!(shell["totalUnorderedPrimitivePairs"],28);
            let basis=&shell["exactCrossColumnChordBasis"];
            if !basis.is_null(){assert_eq!(basis["component"],"tracer");}
        }
        let mut replay_budget=budget();
        let dim=size(&sliding["coordinates"]).unwrap();
        let bindings=array(&sliding["bindings"]).unwrap();
        let original=super::super::vector(&sliding["initial"]["coordinates"],dim,&mut replay_budget).unwrap();
        let rates=super::super::vector(&sliding["initial"]["velocity"],dim,&mut replay_budget).unwrap();
        let plan=particle::Plan::read(&sliding,&solid_program,1,bindings,&original,&rates,None,&mut replay_budget,&c)
            .unwrap().unwrap();
        let mut exact_replays=0;
        for (i,frame) in array(&sliding_result["frames"]).unwrap().iter().enumerate(){
            replay_budget.with_live_scope(|b|->Result<()>{
                let path=&frame["continuousVerification"]["path"];
                let mut settings=json!({"trajectory":{"interpolation":"linear"},"constraints":[],
                    "coordinateUnits":vec!["m";dim],"collisionGeometry":sliding["collisionGeometry"],
                    "clock":{"start":sliding["times"][i],"end":sliding["times"][i+1],"units":"s"},
                    "time":path["startTime"],"dt":path["dt"]});
                let a=super::super::vector(&path["startCoordinates"],dim,b)?;
                let va=super::super::vector(&path["startVelocity"],dim,b)?;
                let z=super::super::vector(&path["endCoordinates"],dim,b)?;
                let vz=super::super::vector(&path["endVelocity"],dim,b)?;
                if let Some(reopened)=cross_column_chord(&solid_program,&settings,bindings,&plan,&a,&va,&z,&vz,b,&c)?{
                    assert_eq!(reopened["state"],"proved");
                    let shell=&reopened["geometry"];
                    assert_eq!(shell["coverageComplete"],true);
                    assert_eq!(shell["geometry"],sliding["collisionGeometry"]);
                    assert_eq!(shell["excludedPairs"],json!([]));
                    assert_eq!(shell["totalUnorderedPrimitivePairs"],28);
                    assert_eq!(shell["exactCrossColumnChordBasis"]["component"],"tracer");
                    assert_eq!(reopened["path"],*path);
                    exact_replays+=1;
                    // A false world-axis binding cannot be normalized
                    // into an apparently rigid exact source chord.
                    let mut wrong=z.clone();
                    let k=bindings.iter().position(|row|row["id"]==plan.name&&
                        row["axis"].as_u64()==Some(1)).unwrap();
                    wrong[k]+=0.03125;
                    assert!(cross_column_chord(&solid_program,&settings,bindings,&plan,&a,&va,&wrong,&vz,b,&c)?.is_none());
                    settings["trajectory"]["interpolation"]=json!("cubic-hermite");
                    assert!(cross_column_chord(&solid_program,&settings,bindings,&plan,&a,&va,&z,&vz,b,&c)?.is_none());
                }
                Ok(())
            }).unwrap();
        }
        assert!(exact_replays>0,"independent exact cross-column basis replay");
        let water=&sliding_result["conservation"];
        let transfer=&water["immersedParticleExchange"]["prescribedCrossColumnExchange"];
        assert!(real(&water["initialActualBedLevelsMetres"][0]).unwrap()>0.);
        assert_eq!(water["frames"][1]["actualBedLevelsMetres"][0],0.);
        assert!(real(&water["frames"][1]["actualBedLevelsMetres"][1]).unwrap()>0.);
        assert!(real(&transfer["movedSolidVolumeCubicMetres"][0]).unwrap()>0.);
        assert_eq!(size(&transfer["observedPressureHalfSteps"]).unwrap(),2*size(&water["verifiedSubsteps"]).unwrap());
        assert_eq!(water["immersedParticleExchange"]["relativeLawIndependentlyObserved"],false);
        let first=stage(&solid_program,&json!({"source":sliding,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&solid_program,&json!({"source":sliding,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],sliding_result["frames"][1]);
        assert_eq!(last["conservation"]["frames"],water["frames"]);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["immersedParticleExchange"]["prescribedCrossColumnExchange"]["observedPressureHalfSteps"]=json!(0);
        assert!(stage(&solid_program,&json!({"source":sliding,"frontier":forged}),&mut budget(),&c).is_err());
        let mut reciprocal=sliding.clone();
        for at in (base-9..base+1).step_by(3){reciprocal["initial"]["velocity"][at]=json!(8.25);}
        let immersed=&mut reciprocal["channel"]["immersedParticle"];
        immersed["dragKgPerSecond"]=json!(2.);
        let displaced=immersed["residentDisplacedSolid"].as_object_mut().unwrap();
        displaced.remove("prescribedCrossColumn");
        displaced.insert("reciprocalCrossColumn".to_string(),json!({
            "schema":"asterion.native-reciprocal-immersed-solid-cross-column/1","cells":[0,1],"maximumSpeedMetresPerSecond":9.,
            "maximumPartitionErrorCubicMetres":1e-8,"maximumUnresolvedPressureWorkJoules":1e-4}));
        let grant=&mut solid_program["fluid"]["immersedParticlePolicy"];
        grant["allowReciprocalCrossColumn"]=json!(true);
        grant["maximumReciprocalCrossColumnSpeedMetresPerSecond"]=json!(10.);
        grant["maximumReciprocalCrossColumnUnresolvedPressureWorkJoules"]=json!(1e-4);
        let driven=animate(&solid_program,&reciprocal,&mut budget(),&c).unwrap();
        let flow=&driven["conservation"];
        let receipt=&flow["immersedParticleExchange"]["reciprocalCrossColumnExchange"];
        assert!(real(&receipt["hullDragImpulseNewtonSeconds"][1]).unwrap()<0.);
        assert!(real(&receipt["liquidDragImpulseNewtonSeconds"][0]).unwrap()>0.);
        assert!(real(&receipt["observedDragEnergyLossJoules"][0]).unwrap()>0.);
        assert_eq!(receipt["hydrostaticHorizontalRecoilResolved"],false);
        assert!(real(&flow["frames"][1]["actualBedLevelsMetres"][1]).unwrap()>0.);
        let first=stage(&solid_program,&json!({"source":reciprocal,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&solid_program,&json!({"source":reciprocal,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],driven["frames"][1]);
        assert_eq!(last["conservation"]["frames"],flow["frames"]);
        assert_eq!(last["conservation"]["immersedParticleExchange"]["wholeHorizontalMomentum"]["observedSubsteps"],
            flow["verifiedSubsteps"]);
        let mut changed=first["frontier"].clone();
        changed["conservation"]["immersedParticleExchange"]["reciprocalCrossColumnExchange"]["observedDragHalfSteps"]=json!(0);
        assert!(stage(&solid_program,&json!({"source":reciprocal,"frontier":changed}),&mut budget(),&c).is_err());

        let mut pressure=reciprocal.clone();
        let channels=&mut pressure["channel"];
        channels["immersedParticle"]["dragKgPerSecond"]=json!(0.);
        channels["immersedParticle"]["residentDisplacedSolid"]["reciprocalCrossColumn"]["hydrostaticPressureRecovery"]=json!({
            "schema":"asterion.native-reciprocal-immersed-solid-pressure/1","maximumImpulseResidualNewtonSeconds":1e-12,
            "maximumHalfStepSeconds":0.0078125,"maximumIterations":12});
        channels["initialState"][0][0]=json!(1.-expected*7./8.);
        channels["initialState"][1][0]=json!(1.125-expected/8.);
        for at in (base-9..base+1).step_by(3){
            let x=real(&pressure["initial"]["coordinates"][at]).unwrap();
            pressure["initial"]["coordinates"][at]=json!(0.484375+x);
            pressure["initial"]["velocity"][at]=json!(0.);
        }
        for at in [10,13,16]{pressure["initial"]["coordinates"][at]=json!(1.125);}
        let grant=&mut solid_program["fluid"]["immersedParticlePolicy"];
        grant["allowReciprocalCrossColumnHydrostatic"]=json!(true);
        grant["maximumReciprocalCrossColumnPressureImpulseResidualNewtonSeconds"]=json!(1e-10);
        grant["maximumReciprocalCrossColumnPressureHalfStepSeconds"]=json!(0.0078125);
        grant["maximumReciprocalCrossColumnPressureIterations"]=json!(24);
        // Two independently measured submerged hulls in different rows
        // move under opposed physical head gradients in one actual liquid
        // update, rather than replaying two isolated fluid simulations.
        let mut fleet_source=pressure.clone();
        let original=fleet_source["channel"]["immersedParticle"].take();
        let mut left=original.clone();
        left["dragKgPerSecond"]=json!(2.);
        let mut right=left.clone();
        right["component"]=json!("second-hull");right["cell"]=json!(2);
        right["residentDisplacedSolid"]["reciprocalCrossColumn"]["cells"]=json!([2,3]);
        fleet_source["channel"]["immersedFleet"]=json!({"schema":"asterion.native-reciprocal-immersed-fleet/1","hulls":[left,right]});
        let coord_start=size(&fleet_source["coordinates"]).unwrap();
        let hull_start=base-9;
        let old_vertices=array(&fleet_source["collisionGeometry"]["vertices"]).unwrap().len();
        let first_ids=[ordinal-3,ordinal-2,ordinal-1,ordinal];
        for i in 0..4{
            let k=hull_start+3*i;
            let xyz=[real(&fleet_source["initial"]["coordinates"][k]).unwrap(),
                real(&fleet_source["initial"]["coordinates"][k+1]).unwrap(),
                1.+real(&fleet_source["initial"]["coordinates"][k+2]).unwrap()];
            fleet_source["initial"]["coordinates"].as_array_mut().unwrap().extend(xyz.map(|v|json!(v)));
            fleet_source["initial"]["velocity"].as_array_mut().unwrap().extend([json!(0.),json!(0.),json!(0.)]);
            for axis in 0..3{
                fleet_source["bindings"].as_array_mut().unwrap().push(json!({
                    "kind":"component","id":"second-hull","vertex":i,"axis":axis,"frame":"world","unit":"m"}));
            }
            fleet_source["collisionGeometry"]["vertices"].as_array_mut().unwrap().push(json!({
                "id":{"component":"second-hull","vertex":i},"source":{"component":"second-hull","vertex":i},
                "position":(0..3).map(|k|json!({"op":"coordinate","index":coord_start+3*i+k})).collect::<Vec<_>>()}));
        }
        let faces=array(&fleet_source["collisionGeometry"]["triangles"]).unwrap()[4..8].to_vec();
        for (i,face) in faces.iter().enumerate(){
            let ids=array(&face["vertices"]).unwrap().iter().map(|j|{
                old_vertices+first_ids.iter().position(|v|*v==size(j).unwrap()).unwrap()
            }).collect::<Vec<_>>();
            fleet_source["collisionGeometry"]["triangles"].as_array_mut().unwrap().push(json!({
                "id":{"component":"second-hull","triangle":i},"source":{"component":"second-hull","triangle":i},
                "vertices":ids,"thickness":0.}));
        }
        fleet_source["coordinates"]=json!(coord_start+12);
        fleet_source["collisionGeometry"]["sourceBindings"]=fleet_source["bindings"].clone();
        fleet_source["collisionGeometry"]["surfacePhysics"]["second-hull"]=json!({"domain":"solid","solidRule":"even-odd"});
        fleet_source["channel"]["initialState"][2][0]=json!(1.125-expected*7./8.);
        fleet_source["channel"]["initialState"][3][0]=json!(1.-expected/8.);
        for at in [19,22,25]{fleet_source["initial"]["coordinates"][at]=json!(1.125);}
        let mut fleet_program=solid_program.clone();
        fleet_program["fluid"]["immersedParticlePolicy"]["allowConcurrentHydrostaticHulls"]=json!(true);
        fleet_program["fluid"]["immersedParticlePolicy"]["maximumConcurrentImmersedHulls"]=json!(4);
        fleet_program["collision"]["maximumPairs"]=json!(128);
        fleet_program["collision"]["maximumCoverageCells"]=json!(128);
        let production=animate(&fleet_program,&fleet_source,&mut budget(),&c).unwrap();
        let report=&production["conservation"];
        let phases=&report["frames"][1]["immersedFleet"];
        assert!(real(&phases[0]["state"]["velocityMetresPerSecond"]).unwrap()<0.);
        assert!(real(&phases[1]["state"]["velocityMetresPerSecond"]).unwrap()>0.);
        assert!(real(&production["frames"][1]["state"]["coordinates"][coord_start]).unwrap()>0.484375);
        let fleet_proof=&report["immersedFleetExchange"];
        let observed=size(&report["verifiedSubsteps"]).unwrap();
        assert_eq!(size(&fleet_proof["sharedTransportSubsteps"]).unwrap(),observed);
        for p in array(&fleet_proof["hulls"]).unwrap(){
            let force=&p["reciprocalCrossColumnExchange"];
            assert_eq!(size(&force["observedPressureHalfSteps"]).unwrap(),2*observed);
            assert_eq!(size(&force["observedDragHalfSteps"]).unwrap(),2*observed);
        }
        let checkpoint=stage(&fleet_program,&json!({"source":fleet_source,"frontier":null}),&mut budget(),&c).unwrap();
        let final_stage=stage(&fleet_program,&json!({"source":fleet_source,"frontier":checkpoint["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(final_stage["frame"],production["frames"][1]);
        assert_eq!(final_stage["conservation"]["frames"],report["frames"]);
        let mut bad_state=checkpoint["frontier"].clone();
        bad_state["immersedFleet"][1]["state"]["velocityMetresPerSecond"]=json!(0.0);
        assert!(stage(&fleet_program,&json!({"source":fleet_source,"frontier":bad_state}),&mut budget(),&c).is_err());
        let mut bad_support=fleet_source.clone();
        bad_support["channel"]["immersedFleet"]["hulls"][1]["residentDisplacedSolid"]["reciprocalCrossColumn"]["cells"]=json!([0,1]);
        assert!(animate(&fleet_program,&bad_support,&mut budget(),&c).unwrap_err().to_string().contains("overlapping swept pressure support"));
        let mut diagonal=pressure.clone();
        let previous=diagonal["channel"]["immersedParticle"].take();
        diagonal["channel"]["immersedPlanarSolid"]=json!({
            "schema":"asterion.native-reciprocal-immersed-planar-solid/1","component":"tracer","cells":[0,1,2,3],
            "massKg":1.,"liquidDensityKgPerCubicMetre":1.,"dragKgPerSecond":2.,"minimumSubmersionMetres":0.125,
            "maximumSpeedMetresPerSecond":9.,"maximumPartitionErrorCubicMetres":1e-8,"maximumUnresolvedPressureWorkJoules":1e-4,
            "residentDisplacedSolid":{"schema":"asterion.native-resident-convex-solid-liquid-displacement/1","maximumEquivalentBedErrorMetres":1e-8},
            "hydrostaticPressureRecovery":previous["residentDisplacedSolid"]["reciprocalCrossColumn"]["hydrostaticPressureRecovery"]});
        // Exact tetra cuts: 1/8 crosses each interior face, but the
        // open diagonal cell initially owns zero volume. Both gradients
        // accelerate the independent native solid toward lower head.
        for (i,(level,share)) in [(1.,0.75),(1.125,0.125),(1.125,0.125),(1.25,0.)].into_iter().enumerate(){
            diagonal["channel"]["initialState"][i][0]=json!(level-share*expected);
            for j in 0..3{diagonal["initial"]["coordinates"][9*i+3*j+1]=json!(level);}
        }
        for i in (base-9..base+1).step_by(3){
            let world=real(&diagonal["initial"]["coordinates"][i+2]).unwrap();
            diagonal["initial"]["coordinates"][i+2]=json!(world+0.484375);
        }
        let mut planar_program=solid_program.clone();
        planar_program["fluid"]["immersedParticlePolicy"]["allowReciprocalPlanarSolid"]=json!(true);
        planar_program["fluid"]["immersedParticlePolicy"]["maximumPlanarSolidCells"]=json!(8);
        let production=animate(&planar_program,&diagonal,&mut budget(),&c).unwrap();
        let solid=&production["conservation"];
        let receipt=&solid["immersedPlanarSolidExchange"];
        assert_eq!(receipt["horizontalWorldAxes"],json!([0,2]));
        let phase=&solid["frames"][1]["immersedPlanarSolid"];
        for i in 0..2{
            assert!(real(&phase["horizontalVelocityMetresPerSecond"][i]).unwrap()<0.);
            assert!(real(&receipt["horizontalPressureImpulseNewtonSeconds"][i][1]).unwrap()<0.);
            assert!(real(&receipt["dissipatedDragEnergyJoules"][i][0]).unwrap()>0.);
        }
        assert!(real(&production["frames"][1]["state"]["coordinates"][base-9]).unwrap()<0.484375);
        assert!(real(&production["frames"][1]["state"]["coordinates"][base-7]).unwrap()<0.484375);
        let frontier=stage(&planar_program,&json!({"source":diagonal,"frontier":null}),&mut budget(),&c).unwrap();
        let reopened=stage(&planar_program,&json!({"source":diagonal,"frontier":frontier["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(reopened["frame"],production["frames"][1]);
        assert_eq!(reopened["conservation"]["frames"],solid["frames"]);
        let mut false_impulse=frontier["frontier"].clone();
        false_impulse["conservation"]["immersedPlanarSolidExchange"]["horizontalPressureImpulseNewtonSeconds"][1]=json!([1.,1.]);
        assert!(stage(&planar_program,&json!({"source":diagonal,"frontier":false_impulse}),&mut budget(),&c).is_err());
        let mut missing=diagonal.clone();
        missing["channel"]["immersedPlanarSolid"]["cells"]=json!([0,1,2,4]);
        assert!(animate(&planar_program,&missing,&mut budget(),&c).is_err());
        // A genuine fixed bearing is not angular authoring. Higher head
        // on the right drives the tetrahedron clockwise about +Y since
        // the submerged seam lies above its pivot in +Z. Rotation
        // redistributes the same original volume and is paid by water.
        let mut angular=diagonal.clone();
        let body=&mut angular["channel"]["immersedPlanarSolid"];
        body["dragKgPerSecond"]=json!(0.);
        body["angularResponse"]=json!({"schema":"asterion.native-hydrostatic-vertical-bearing/1",
            "pivotMetres":[0.5,0.25,0.421875],"axialMomentOfInertiaKgMetresSquared":0.0001,
            "maximumAbsAngleRadians":0.25,"maximumAngularSpeedRadiansPerSecond":1.,
            "maximumProjectionErrorMetres":1e-10,"maximumAngleRepresentationErrorRadians":1e-10,
            "maximumAngularImpulseErrorNewtonMetreSeconds":1e-11,"maximumAngularPressureWorkResidualJoules":1e-8});
        for (i,(level,share)) in [(1.,0.75),(1.125,0.125),(1.,0.125),(1.125,0.)].into_iter().enumerate(){
            angular["channel"]["initialState"][i][0]=json!(level-share*expected);
            for j in 0..3{angular["initial"]["coordinates"][9*i+3*j+1]=json!(level);}
        }
        let mut angular_program=planar_program.clone();
        angular_program["fluid"]["immersedParticlePolicy"]["hydrostaticVerticalBearing"]=json!({
            "schema":"asterion.native-hydrostatic-vertical-bearing/1","minimumAxialMomentOfInertiaKgMetresSquared":0.00001,
            "maximumAxialMomentOfInertiaKgMetresSquared":1.,"maximumAbsAngleRadians":1.,"maximumAngularSpeedRadiansPerSecond":4.,
            "maximumProjectionErrorMetres":1e-9,"maximumAngleRepresentationErrorRadians":1e-9,
            "maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumAngularPressureWorkResidualJoules":1e-6});
        let rotated=animate(&angular_program,&angular,&mut budget(),&c).unwrap();
        let flow=&rotated["conservation"];
        let proof=&flow["immersedPlanarSolidExchange"];
        let end=&flow["frames"][1]["immersedPlanarSolid"];
        assert_eq!(end["horizontalDisplacementMetres"],json!([0.,0.]));
        assert!(real(&end["fixedBearingPhase"]["angleRadians"]).unwrap()<0.);
        assert!(real(&end["fixedBearingPhase"]["angularVelocityRadiansPerSecond"]).unwrap()<0.);
        let solved=&proof["angularResponse"];
        assert_eq!(proof["angularResponseApplied"],true);
        assert!(real(&solved["observedOriginalExteriorTorqueImpulseNewtonMetreSeconds"][1]).unwrap()<0.);
        assert!(real(&solved["angularKineticWorkJoules"][0]).unwrap()>0.);
        assert!(real(&solved["reciprocalActualWaterColumnPotentialWorkJoules"][1]).unwrap()<0.);
        assert_ne!(rotated["frames"][1]["state"]["coordinates"][base-9],angular["initial"]["coordinates"][base-9]);
        let first=stage(&angular_program,&json!({"source":angular,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&angular_program,&json!({"source":angular,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],rotated["frames"][1]);
        assert_eq!(last["conservation"]["frames"],flow["frames"]);
        let mut counterfeit=first["frontier"].clone();
        counterfeit["conservation"]["immersedPlanarSolidExchange"]["angularResponse"]["reciprocalActualWaterColumnPotentialWorkJoules"]=json!([1.,1.]);
        assert!(stage(&angular_program,&json!({"source":angular,"frontier":counterfeit}),&mut budget(),&c).is_err());
        let mut concurrent_drag=angular.clone();
        concurrent_drag["channel"]["immersedPlanarSolid"]["dragKgPerSecond"]=json!(0.1);
        assert!(animate(&angular_program,&concurrent_drag,&mut budget(),&c).is_err());
        // A distinct free body: unequal X and Z heads act above and
        // beside its true mass centre. The original source itself is at
        // rest; capture three world translation and angular responses.
        let mut free=angular.clone();
        let body=&mut free["channel"]["immersedPlanarSolid"];
        body.as_object_mut().unwrap().remove("angularResponse");
        body["massKg"]=json!(0.003);
        body["spatialRigidResponse"]=json!({"schema":"asterion.native-spatial-hydrostatic-rigid-body/1",
            "centreOfMassMetres":[0.4921875,0.265625,0.4921875],"isotropicMomentOfInertiaKgMetresSquared":1e-6,
            "maximumAngularSpeedRadiansPerSecond":4.,"maximumRigidProjectionErrorMetres":1e-9,
            "maximumOrientationChartResidual":1e-11,"maximumAngularImpulseErrorNewtonMetreSeconds":1e-11,
            "maximumCoupledWorkResidualJoules":1e-7});
        for (i,(level,share)) in [(1.,0.75),(1.125,0.125),(1.0625,0.125),(1.1875,0.)].into_iter().enumerate(){
            free["channel"]["initialState"][i][0]=json!(level-share*expected);
            for j in 0..3{free["initial"]["coordinates"][9*i+3*j+1]=json!(level);}
        }
        let mut free_program=angular_program.clone();
        free_program["fluid"]["immersedParticlePolicy"]["spatialHydrostaticRigidBody"]=json!({
            "schema":"asterion.native-spatial-hydrostatic-rigid-body/1","minimumIsotropicMomentOfInertiaKgMetresSquared":1e-8,
            "maximumIsotropicMomentOfInertiaKgMetresSquared":1.,"maximumAngularSpeedRadiansPerSecond":8.,
            "maximumRigidProjectionErrorMetres":1e-8,"maximumOrientationChartResidual":1e-10,
            "maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumCoupledWorkResidualJoules":1e-6});
        let native=animate(&free_program,&free,&mut budget(),&c).unwrap();
        let liquid=&native["conservation"];
        let moving=&liquid["frames"][1]["immersedPlanarSolid"];
        let phase=&moving["spatialRigidPhase"];
        let check=&liquid["immersedPlanarSolidExchange"]["spatialRigidResponse"];
        for i in 0..2{assert!(real(&moving["horizontalVelocityMetresPerSecond"][i]).unwrap()<0.);}
        assert!(real(&phase["verticalVelocityMetresPerSecond"]).unwrap()<0.);
        for i in 0..3{assert!(real(&phase["angularVelocityWorldRadiansPerSecond"][i]).unwrap().abs()>1e-8);}
        assert!(real(&check["angularKineticWorkJoules"][0]).unwrap()>0.);
        assert!(real(&check["bodyWeightImpulseNewtonSeconds"][1]).unwrap()<0.);
        assert!(real(&check["absoluteCoupledWorkResidualJoules"][1]).unwrap()<=1e-7);
        let first=stage(&free_program,&json!({"source":free,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&free_program,&json!({"source":free,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],native["frames"][1]);
        assert_eq!(last["conservation"]["frames"],liquid["frames"]);
        let output=&native["frames"][0]["integration"];
        let packet=&output["spatialRigidWindow"];
        let (model,holds)=super::super::spatial_rigid_replay::rows(packet,&output["sourceClock"]).unwrap();
        let model=super::super::spatial_rigid_replay::Model::read(model).unwrap();
        let hold=super::super::spatial_rigid_replay::Piece::read(&holds[0],model,&mut budget(),&c).unwrap();
        let sample=0.5*(hold.start+hold.end);
        let pose=hold.sample(sample).unwrap();
        let point=|start|std::array::from_fn(|k|real(&free["initial"]["coordinates"][start+k]).unwrap());
        let a=point(base-9);let z=point(base-6);
        let a_sample=pose.project(a,model.centre).unwrap();
        let z_sample=pose.project(z,model.centre).unwrap();
        let distance=|a:[f64;3],z:[f64;3]|(a[0]-z[0]).hypot(a[1]-z[1]).hypot(a[2]-z[2]);
        assert!((distance(a_sample,z_sample)-distance(a,z)).abs()<1e-12);
        let first_stage_proof=&first["frame"]["integration"]["spatialRigidWindow"];
        assert_eq!(first_stage_proof,packet);
        assert_eq!(last["frame"]["integration"]["spatialRigidWindow"],native["frames"][1]["integration"]["spatialRigidWindow"]);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"]["observedWorldCentreCrossExteriorImpulse"][0]=json!([1.,1.]);
        assert!(stage(&free_program,&json!({"source":free,"frontier":forged}),&mut budget(),&c).is_err());
        let mut impossible=free.clone();
        impossible["channel"]["immersedPlanarSolid"]["spatialRigidResponse"]["isotropicMomentOfInertiaKgMetresSquared"]=json!(0.1);
        assert!(animate(&free_program,&impossible,&mut budget(),&c).unwrap_err().to_string().contains("exceeds what any"));
        // A physically realizable non-diagonal mass tensor, not a
        // scalar relabel: positive calibrated sites are symmetrically
        // paired in the original tetrahedron around its admitted COM.
        let mut tensor=free.clone();
        let body=&mut tensor["channel"]["immersedPlanarSolid"];
        let mass:f64=0.00390625;
        body["massKg"]=json!(mass);
        let centre:[f64;3]=[0.4921875,0.265625,0.4921875];
        let site_mass=mass/8.;
        let arms=[[0.00390625,0.,0.],[0.,0.0078125,0.],[0.,0.,0.001953125],[0.001953125,0.,0.001953125]];
        let sites=arms.into_iter().flat_map(|arm|[-1.,1.].map(|sign|
            std::array::from_fn::<_,3,_>(|k|centre[k]+sign*arm[k]))).collect::<Vec<_>>();
        let source_proof="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let digest=|sites:&[[f64;3]]|{
            use sha2::{Digest,Sha256};
            let mut s=Sha256::new();
            s.update(b"ASTERION hydrostatic calibrated material mass sites v1\0");
            s.update((sites.len()as u64).to_le_bytes());
            for v in centre.into_iter().chain([mass]){s.update(v.to_bits().to_le_bytes());}
            for p in sites{for v in p.iter().copied().chain([site_mass]){s.update(v.to_bits().to_le_bytes());}}
            format!("{:x}",s.finalize())
        };
        let observed_at=|sites:&[[f64;3]]|sites.iter().map(|p|json!({
            "originalPositionMetres":p,"massKg":site_mass})).collect::<Vec<_>>();
        let sample_proof=digest(&sites);
        body["spatialRigidResponse"]=json!({"schema":"asterion.native-spatial-hydrostatic-calibrated-tensor-body/1",
            "centreOfMassMetres":centre,"calibratedMassSites":observed_at(&sites),"calibrationEvidenceSha256":source_proof,
            "calibratedMassSitesSha256":sample_proof,"minimumPrincipalInertiaKgMetresSquared":1e-10,
            "maximumPrincipalInertiaKgMetresSquared":0.001,"maximumIndependentAngularWorkResidualJoules":1e-6,
            "maximumAngularSpeedRadiansPerSecond":40.,"maximumRigidProjectionErrorMetres":1e-9,
            "maximumOrientationChartResidual":1e-11,"maximumAngularImpulseErrorNewtonMetreSeconds":1e-11,
            "maximumCoupledWorkResidualJoules":1e-6});
        let mut tensor_program=free_program.clone();
        let key="spatialAnisotropicHydrostaticRigidBody";
        tensor_program["fluid"]["immersedParticlePolicy"][key]=json!({
            "schema":"asterion.native-spatial-hydrostatic-calibrated-tensor-body/1","maximumCalibratedMassSites":16,
            "calibrationEvidenceSha256":source_proof,"calibratedMassSitesSha256":sample_proof,
            "minimumPrincipalInertiaKgMetresSquared":1e-11,"maximumPrincipalInertiaKgMetresSquared":0.001,
            "maximumIndependentAngularWorkResidualJoules":1e-5,"maximumAngularSpeedRadiansPerSecond":50.,
            "maximumRigidProjectionErrorMetres":1e-8,"maximumOrientationChartResidual":1e-10,
            "maximumAngularImpulseErrorNewtonMetreSeconds":1e-10,"maximumCoupledWorkResidualJoules":1e-5});
        let full=animate(&tensor_program,&tensor,&mut budget(),&c).unwrap();
        let observed=&full["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"];
        let calibrated=&observed["calibratedTensor"];
        assert!(real(&calibrated["originalBodyInertiaTensorKgMetresSquared"][0][2][1]).unwrap()<0.);
        assert_ne!(calibrated["originalBodyInertiaTensorKgMetresSquared"][0][0],calibrated["originalBodyInertiaTensorKgMetresSquared"][1][1]);
        assert_eq!(observed["independentMassSiteAngularWork"]["observedPressureHalfSteps"],observed["observedPressureHalfSteps"]);
        assert_ne!(full["conservation"]["frames"][1]["immersedPlanarSolid"],native["conservation"]["frames"][1]["immersedPlanarSolid"]);
        let first=stage(&tensor_program,&json!({"source":tensor,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&tensor_program,&json!({"source":tensor,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],full["frames"][1]);
        assert_eq!(last["conservation"]["frames"],full["conservation"]["frames"]);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"]["calibratedTensor"]
            ["originalBodyInertiaTensorKgMetresSquared"][0][2]=json!([0.,0.]);
        assert!(stage(&tensor_program,&json!({"source":tensor,"frontier":forged}),&mut budget(),&c).is_err());
        let mut moved=tensor.clone();
        moved["channel"]["immersedPlanarSolid"]["spatialRigidResponse"]["calibratedMassSites"][0]["massKg"]=json!(site_mass*2.);
        assert!(animate(&tensor_program,&moved,&mut budget(),&c).is_err());
        let mut outside=sites.clone();outside[0][0]=centre[0]-0.125;outside[1][0]=centre[0]+0.125;
        let new_proof=digest(&outside);let info=&mut moved["channel"]["immersedPlanarSolid"]["spatialRigidResponse"];
        info["calibratedMassSites"]=json!(observed_at(&outside));info["calibratedMassSitesSha256"]=json!(new_proof);
        let mut matched=tensor_program.clone();
        matched["fluid"]["immersedParticlePolicy"][key]["calibratedMassSitesSha256"]=json!(new_proof);
        assert!(animate(&matched,&moved,&mut budget(),&c).unwrap_err().to_string().contains("outside the actual original closed body"));
        // A genuine dry -> partly submerged six-axis hull: no imposed
        // motion. It falls under weight into different real column heads.
        // The rising wet load must simultaneously change heave and pitch.
        let mut geometric_float=free.clone();
        let body=&mut geometric_float["channel"]["immersedPlanarSolid"]["spatialRigidResponse"];
        body["freeSurface"]=json!({"schema":"asterion.native-spatial-rigid-free-surface/1",
            "maximumFreeSurfaceHeadErrorMetres":1e-11,"maximumFreeSurfaceHeadIterations":32});
        for (i,head) in [0.23828125,0.24609375,0.240234375,0.248046875].into_iter().enumerate(){
            geometric_float["channel"]["initialState"][i][0]=json!(head);
            for j in 0..3{geometric_float["initial"]["coordinates"][9*i+3*j+1]=json!(head);}
        }
        let mut float6=free_program.clone();
        float6["fluid"]["immersedParticlePolicy"]["spatialRigidFreeSurface"]=json!({
            "schema":"asterion.native-spatial-rigid-free-surface/1",
            "maximumFreeSurfaceHeadErrorMetres":1e-9,"maximumFreeSurfaceHeadIterations":48});
        let actual=animate(&float6,&geometric_float,&mut budget(),&c).unwrap();
        let water=&actual["conservation"];
        let initial=&water["initialFloatingHullWetState"]["actualOriginalColumns"];
        assert!(array(initial).unwrap().iter().all(|q|q["wetOriginalVolumeCubicMetres"]==json!([0.,0.])));
        let last=&water["frames"][1];
        let latest=&last["floatingHullWetState"]["actualOriginalColumns"];
        let lower=array(latest).unwrap().iter().map(|q|real(&q["wetOriginalVolumeCubicMetres"][0]).unwrap()).sum::<f64>();
        let upper=array(latest).unwrap().iter().map(|q|real(&q["wetOriginalVolumeCubicMetres"][1]).unwrap()).sum::<f64>();
        assert!(lower>0.&&upper<expected);
        let pose=&last["immersedPlanarSolid"]["spatialRigidPhase"];
        assert!(real(&pose["verticalVelocityMetresPerSecond"]).unwrap()<0.);
        assert!(array(&pose["angularVelocityWorldRadiansPerSecond"]).unwrap().iter()
            .any(|v|real(v).unwrap().abs()>1e-8));
        assert_eq!(water["mechanicalEnergy"]["floatingHullEnergy"]["columnsPerSubstep"],4);
        let apertures=&water["hydraulicTopology"]["movingHullTransportApertures"];
        assert_eq!(apertures["schema"],"asterion.native-posed-rigid-wet-aperture-transport/1");
        assert_eq!(apertures["observedSubsteps"],water["verifiedSubsteps"]);
        let floating_pressure_receipt=&water["immersedPlanarSolidExchange"];
        assert_eq!(floating_pressure_receipt["spatialRigidResponse"]["freeSurface"]["schema"],"asterion.native-spatial-rigid-free-surface/1");
        assert_eq!(floating_pressure_receipt["freeSurfaceCrossingAllowed"],true);
        assert!(real(&floating_pressure_receipt["originalSolidBuoyancyImpulseNewtonSeconds"][0]).unwrap()>0.);
        let first=stage(&float6,&json!({"source":geometric_float,"frontier":null}),&mut budget(),&c).unwrap();
        let final_stage=stage(&float6,&json!({"source":geometric_float,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(final_stage["frame"],actual["frames"][1]);
        assert_eq!(final_stage["conservation"]["frames"],water["frames"]);
        assert_eq!(final_stage["conservation"]["hydraulicTopology"]["movingHullTransportApertures"]["clippedFaceSubsteps"],
            apertures["clippedFaceSubsteps"]);
        let mut wrong_aperture=first["frontier"].clone();
        wrong_aperture["conservation"]["hydraulicTopology"]["movingHullTransportApertures"]["observedSubsteps"]=json!(0);
        assert!(stage(&float6,&json!({"source":geometric_float,"frontier":wrong_aperture}),&mut budget(),&c).is_err());
        let mut wrong_moment=first["frontier"].clone();
        wrong_moment["conservation"]["frames"][0]["floatingHullWetState"]["actualOriginalColumns"][0]
            ["signedWetFirstMomentsAboutMovingMassCentre"][1]=json!([1.,1.]);
        assert!(stage(&float6,&json!({"source":geometric_float,"frontier":wrong_moment}),&mut budget(),&c).is_err());
        // Enroll a second original surface owner on the actual x-face
        // cut by the free hull. The baffle is on the far (-Z) portion of
        // the same finite face; the moving tetra enters water near +Z.
        // Reuse the full original solid, camera-free mechanics and
        // recovery fixture, not a precomputed aperture or flux.
        let install_baffle=|source:&mut Value,strip:[f64;2]|{
            let geometry=&mut source["collisionGeometry"];
            let first=geometry["vertices"].as_array().unwrap().len();
            for (vertex,(height,z)) in [(0.,strip[0]),(0.,strip[1]),(0.75,strip[0]),(0.75,strip[1])].into_iter().enumerate(){
                geometry["vertices"].as_array_mut().unwrap().push(json!({
                    "id":{"component":"wall","vertex":vertex},"source":{"component":"wall","vertex":vertex},
                    "position":[0.5,height,z]}));
            }
            for (id,face) in [[0,1,2],[2,1,3]].into_iter().enumerate(){
                geometry["triangles"].as_array_mut().unwrap().push(json!({
                    "id":{"component":"wall","triangle":id},"source":{"component":"wall","triangle":id},
                    "vertices":face.map(|vertex|first+vertex),"thickness":0.}));
            }
            geometry["surfacePhysics"]["wall"]=json!({"domain":"surface"});
            source["channel"]["grid"]["stationaryBaffles"]=json!([{
                "axis":0,"lowerCell":0,"component":"wall","triangles":[0,1],"allowLateralBypass":true
            }]);
        };
        let mut combined=geometric_float.clone();
        install_baffle(&mut combined,[-0.375,-0.125]);
        combined["channel"]["initialState"][0][2]=json!(0.125);
        let mut combined_program=float6.clone();
        combined_program["fluid"]["allowOriginalStationaryLateralBypass"]=json!(true);
        let mut unsigned=combined_program.clone();
        unsigned["fluid"]["allowOriginalStationaryLateralBypass"]=json!(false);
        assert!(animate(&unsigned,&combined,&mut budget(),&c).unwrap_err().to_string()
            .contains("signed six-axis free-surface hull authority"));
        let mut impermeable=combined.clone();
        impermeable["channel"]["grid"]["stationaryBaffles"][0].as_object_mut().unwrap().remove("allowLateralBypass");
        assert!(animate(&combined_program,&impermeable,&mut budget(),&c).unwrap_err().to_string()
            .contains("only original stationary non-overtopping lateral baffles"));
        let both=animate(&combined_program,&combined,&mut budget(),&c).unwrap();
        let con=&both["conservation"];
        let topology=&con["hydraulicTopology"];
        let aperture=&topology["movingHullTransportApertures"];
        let composed=size(&aperture["disjointStationaryBaffleFaceSubsteps"]).unwrap();
        assert!(composed>0&&composed<=size(&aperture["clippedFaceSubsteps"]).unwrap());
        assert_eq!(topology["stationaryLateralBypass"]["verifiedFaceSubsteps"],con["verifiedSubsteps"]);
        assert!(real(&topology["stationaryLateralBypass"]["absoluteSharedTransferCubicMetres"][1][0]).unwrap()>0.);
        assert_eq!(con["independentMomentum"]["observedSubsteps"],con["verifiedSubsteps"]);
        assert_eq!(con["immersedPlanarSolidExchange"]["spatialRigidResponse"]["freeSurface"]["schema"],
            "asterion.native-spatial-rigid-free-surface/1");
        let first=stage(&combined_program,&json!({"source":combined,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&combined_program,&json!({"source":combined,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],both["frames"][1]);
        assert_eq!(last["conservation"]["frames"],con["frames"]);
        assert_eq!(last["conservation"]["hydraulicTopology"]["movingHullTransportApertures"]["disjointStationaryBaffleFaceSubsteps"],
            aperture["disjointStationaryBaffleFaceSubsteps"]);
        let mut false_combined=first["frontier"].clone();
        let retained=&mut false_combined["conservation"]["hydraulicTopology"]["movingHullTransportApertures"];
        retained["disjointStationaryBaffleFaceSubsteps"]=json!(size(&retained["clippedFaceSubsteps"]).unwrap()+1);
        assert!(stage(&combined_program,&json!({"source":combined,"frontier":false_combined}),&mut budget(),&c).is_err());
        let mut intersecting=geometric_float.clone();
        install_baffle(&mut intersecting,[0.4375,0.5]);
        let error=animate(&combined_program,&intersecting,&mut budget(),&c).unwrap_err();
        assert!(error.to_string().contains("continuous physical hold may intersect an original stationary baffle"),"{error}");

        // Independent finite water-cell motion plus rotating rigid
        // support exchanges actual horizontal discharges and torque.
        // No external momentum surrogate or per-cell guessed lever.
        let mut viscous=free.clone();
        viscous["channel"]["immersedPlanarSolid"]["spatialRigidResponse"]["distributedWetDrag"]=json!({
            "schema":"asterion.native-spatial-rigid-distributed-wet-drag/1",
            "wetDragKgPerSecondAtFullImmersion":0.0005,"maximumLocalMomentumResidualNewtonSeconds":1e-9,
            "maximumCumulativeWorkResidualJoules":1e-8});
        for i in 0..4{
            let true_depth=real(&viscous["channel"]["initialState"][i][0]).unwrap();
            viscous["channel"]["initialState"][i][1]=json!(true_depth*0.125);
            viscous["channel"]["initialState"][i][3]=json!(true_depth*(-0.0625));
        }
        let mut viscous_program=free_program.clone();
        viscous_program["fluid"]["immersedParticlePolicy"]["spatialRigidDistributedWetDrag"]=json!({
            "schema":"asterion.native-spatial-rigid-distributed-wet-drag/1",
            "wetDragKgPerSecondAtFullImmersion":0.01,"maximumLocalMomentumResidualNewtonSeconds":1e-8,
            "maximumCumulativeWorkResidualJoules":1e-7});
        let fluid=animate(&viscous_program,&viscous,&mut budget(),&c).unwrap();
        let receipt=&fluid["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"];
        let drag=&receipt["distributedWetDrag"];
        assert!(size(&drag["observedWetCellPairs"]).unwrap()>size(&drag["observedPressureHalfSteps"]).unwrap());
        assert!(real(&drag["dissipatedEnergyJoules"][0]).unwrap()>0.);
        assert_eq!(drag["liquidImpulseNewtonSeconds"][1],json!([0.,0.]));
        assert!(array(&drag["bodyAngularImpulseNewtonMetreSeconds"]).unwrap().iter().any(|q|{
            real(&q[0]).unwrap()>0.||real(&q[1]).unwrap()<0.
        }));
        for k in [0,2]{
            let hull=real(&drag["bodyImpulseNewtonSeconds"][k][0]).unwrap();
            let liquid=real(&drag["liquidImpulseNewtonSeconds"][k][0]).unwrap();
            assert!((hull+liquid).abs()<1e-8);
        }
        let first=stage(&viscous_program,&json!({"source":viscous,"frontier":null}),&mut budget(),&c).unwrap();
        let finished=stage(&viscous_program,&json!({"source":viscous,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(finished["frame"],fluid["frames"][1]);
        assert_eq!(finished["conservation"]["frames"],fluid["conservation"]["frames"]);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"]["distributedWetDrag"]
            ["liquidImpulseNewtonSeconds"][0]=json!([1.,1.]);
        assert!(stage(&viscous_program,&json!({"source":viscous,"frontier":forged}),&mut budget(),&c).is_err());
        let mut directed=viscous.clone();
        let (measurements,material_grant)=planar::observation_rows();
        let path=&mut directed["channel"]["immersedPlanarSolid"]["spatialRigidResponse"]["distributedWetDrag"];
        path["wetDragKgPerSecondAtFullImmersion"]=json!(0.004);
        path["directionalCalibration"]=measurements;
        let mut directed_program=viscous_program.clone();
        directed_program["fluid"]["immersedParticlePolicy"]["spatialRigidDistributedWetDrag"]["directionalCalibration"]=material_grant;
        let actual=animate(&directed_program,&directed,&mut budget(),&c).unwrap();
        let calibrated_drag=&actual["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"]["distributedWetDrag"];
        assert_eq!(calibrated_drag["directionalCalibration"]["constructionAndHeldOutObservations"],json!([2,2]));
        assert_ne!(calibrated_drag["liquidImpulseNewtonSeconds"],drag["liquidImpulseNewtonSeconds"]);
        assert_ne!(calibrated_drag["bodyAngularImpulseNewtonMetreSeconds"],drag["bodyAngularImpulseNewtonMetreSeconds"]);
        let half=stage(&directed_program,&json!({"source":directed,"frontier":null}),&mut budget(),&c).unwrap();
        let end=stage(&directed_program,&json!({"source":directed,"frontier":half["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(end["frame"],actual["frames"][1]);
        assert_eq!(end["conservation"]["frames"],actual["conservation"]["frames"]);
        let mut altered=half["frontier"].clone();
        altered["conservation"]["immersedPlanarSolidExchange"]["spatialRigidResponse"]["distributedWetDrag"]["directionalCalibration"]
            ["fittedPrincipalDragCoefficientsKgPerSecond"][1]=json!([0.0015,0.0015]);
        assert!(stage(&directed_program,&json!({"source":directed,"frontier":altered}),&mut budget(),&c).is_err());
        let mut translating=diagonal.clone();
        translating["channel"]["immersedPlanarSolid"]["verticalResponse"]=json!({
            "schema":"asterion.native-fully-submerged-vertical-buoyancy/1","maximumVerticalWorkResidualJoules":1e-8});
        let mut vertical_program=planar_program.clone();
        let authority=&mut vertical_program["fluid"]["immersedParticlePolicy"];
        authority["allowPlanarSolidVerticalBuoyancy"]=json!(true);
        authority["maximumPlanarSolidVerticalWorkResidualJoules"]=json!(1e-6);
        let full=animate(&vertical_program,&translating,&mut budget(),&c).unwrap();
        let conservation=&full["conservation"];
        let scope=&conservation["immersedPlanarSolidExchange"];
        let vertical=&scope["verticalResponse"];
        let final_state=&conservation["frames"][1]["immersedPlanarSolid"];
        assert_eq!(scope["verticalResponseApplied"],true);
        assert_eq!(scope["angularResponseApplied"],false);
        assert_eq!(vertical["verticalFluidMomentumClosureClaimed"],false);
        let acceleration=8.*(expected-1.);
        let y=real(&final_state["verticalPhase"]["signedDisplacementMetres"]).unwrap();
        let v=real(&final_state["verticalPhase"]["velocityMetresPerSecond"]).unwrap();
        assert!((y-0.5*acceleration/256.).abs()<1e-12&&(v-acceleration/16.).abs()<1e-12);
        assert!((real(&full["frames"][1]["state"]["coordinates"][base-8]).unwrap()-(0.25+y)).abs()<1e-13);
        assert!(real(&vertical["actualExteriorPressureImpulseNewtonSeconds"][0]).unwrap()>0.);
        assert!(real(&vertical["bodyWeightImpulseNewtonSeconds"][1]).unwrap()<0.);
        assert!(real(&vertical["waterExcludedHeightPotentialWorkJoules"][0]).unwrap()>0.);
        assert!(real(&vertical["bodyGravitationalPotentialWorkJoules"][1]).unwrap()<0.);
        let s1=stage(&vertical_program,&json!({"source":translating,"frontier":null}),&mut budget(),&c).unwrap();
        let s2=stage(&vertical_program,&json!({"source":translating,"frontier":s1["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(s2["frame"],full["frames"][1]);
        assert_eq!(s2["conservation"]["frames"],conservation["frames"]);
        let mut forged=s1["frontier"].clone();
        forged["conservation"]["immersedPlanarSolidExchange"]["verticalResponse"]["waterExcludedHeightPotentialWorkJoules"]=json!([1.,1.]);
        assert!(stage(&vertical_program,&json!({"source":translating,"frontier":forged}),&mut budget(),&c).is_err());
        let mut leaves_water=translating.clone();
        for i in (base-8..base+2).step_by(3){leaves_water["initial"]["velocity"][i]=json!(-8.);}
        assert!(animate(&vertical_program,&leaves_water,&mut budget(),&c).is_err());
        let mut floater=translating.clone();
        let body=&mut floater["channel"]["immersedPlanarSolid"];
        body["cells"]=json!([0]);body["massKg"]=json!(0.5*expected);body["dragKgPerSecond"]=json!(0.25);
        body["hydrostaticPressureRecovery"]["maximumIterations"]=json!(48);
        body["verticalResponse"]=json!({"schema":"asterion.native-free-surface-hull-buoyancy/1",
            "maximumVerticalWorkResidualJoules":1e-6,"maximumFreeSurfaceHeadErrorMetres":1e-11,
            "maximumFreeSurfaceHeadIterations":32});
        for i in 0..4{
            floater["channel"]["initialState"][i][0]=json!(0.24);
            for j in 0..3{floater["initial"]["coordinates"][9*i+3*j+1]=json!(0.24);}
        }
        for i in (base-9..base+1).step_by(3){
            let x=real(&floater["initial"]["coordinates"][i]).unwrap();
            let z=real(&floater["initial"]["coordinates"][i+2]).unwrap();
            floater["initial"]["coordinates"][i]=json!(x-0.484375);
            floater["initial"]["coordinates"][i+2]=json!(z-0.484375);
            floater["initial"]["velocity"][i+1]=json!(-1.);
        }
        let mut float_program=vertical_program.clone();
        let p=&mut float_program["fluid"]["immersedParticlePolicy"];
        p["allowFreeSurfaceHullBuoyancy"]=json!(true);
        p["maximumFreeSurfaceHullHeadErrorMetres"]=json!(1e-8);
        p["maximumFreeSurfaceHullHeadIterations"]=json!(48);
        p["maximumReciprocalCrossColumnPressureIterations"]=json!(48);
        let floated=animate(&float_program,&floater,&mut budget(),&c).unwrap();
        let report=&floated["conservation"];
        let scope=&report["immersedPlanarSolidExchange"];
        assert_eq!(scope["freeSurfaceCrossingAllowed"],true);
        assert_eq!(report["initialFloatingHullWetState"]["wetOriginalVolumeCubicMetres"],json!([0.,0.]));
        let wetted=&report["frames"][1]["floatingHullWetState"]["wetOriginalVolumeCubicMetres"];
        assert!(real(&wetted[0]).unwrap()>0.&&real(&wetted[1]).unwrap()<expected);
        assert_eq!(scope["verticalResponse"]["verticalFluidMomentumClosureClaimed"],false);
        assert!(size(&scope["verticalResponse"]["dryPartialAndFullObservedPhaseCounts"][0]).unwrap()>0);
        assert!(size(&scope["verticalResponse"]["dryPartialAndFullObservedPhaseCounts"][1]).unwrap()>0);
        let body=&floated["frames"][1]["state"]["coordinates"];
        assert!(real(&body[base-8]).unwrap()<real(&body[1]).unwrap());
        let geometry=&floated["frames"][0]["continuousVerification"]["geometry"];
        assert_eq!(geometry["originalNonrigidFloatingInterface"]["exactCrossComponentPairsOnly"],true);
        assert_eq!(geometry["excludedPairs"],json!([]));
        let one=stage(&float_program,&json!({"source":floater,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&float_program,&json!({"source":floater,"frontier":one["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],floated["frames"][1]);
        assert_eq!(last["conservation"]["frames"],report["frames"]);
        let mut bad_water=one["frontier"].clone();
        bad_water["conservation"]["frames"][0]["floatingHullWetState"]["actualWaterOnlyDepthMetres"]=json!(0.5);
        assert!(stage(&float_program,&json!({"source":floater,"frontier":bad_water}),&mut budget(),&c).is_err());
        // A genuine partially immersed equilibrium, not the earlier
        // full-volume force law. At H=5/16 the tetra's upper dry part
        // is exactly half its height and 1/8 its volume.
        let mut equilibrium=floater.clone();
        equilibrium["channel"]["immersedPlanarSolid"]["massKg"]=json!(7.*expected/8.);
        let head=0.3125;
        for i in 0..4{
            equilibrium["channel"]["initialState"][i][0]=json!(head-if i==0{7.*expected/8.}else{0.});
            for j in 0..3{equilibrium["initial"]["coordinates"][9*i+3*j+1]=json!(head);}
        }
        for i in (base-8..base+2).step_by(3){equilibrium["initial"]["velocity"][i]=json!(0.);}
        // A physically small but binary64-distinct authored mesh shift is
        // not accepted by the independent tighter hydraulic projection.
        let mut wrong_datum=equilibrium.clone();
        for j in 0..3{wrong_datum["initial"]["coordinates"][3*j+1]=json!(head+2f64.powi(-44));}
        assert!(stage(&float_program,&json!({"source":wrong_datum,"frontier":null}),&mut budget(),&c)
            .unwrap_err().to_string().contains("initial native surface does not equal"));
        let balanced=animate(&float_program,&equilibrium,&mut budget(),&c).unwrap();
        let balanced=&balanced["conservation"];
        let last=&balanced["frames"][1];
        let phase=&last["immersedPlanarSolid"]["verticalPhase"];
        assert!(real(&phase["signedDisplacementMetres"]).unwrap().abs()<1e-7);
        assert!(real(&phase["velocityMetresPerSecond"]).unwrap().abs()<2e-6);
        let wet=&last["floatingHullWetState"]["wetOriginalVolumeCubicMetres"];
        assert!((real(&wet[0]).unwrap()-7.*expected/8.).abs()<1e-8);
        // Original tetra crosses the x=1/2 grid plane by half its
        // width. The left head leaves a measured 1/8 dry cap; the
        // higher right head submerges the entire 1/8 right shard.
        let mut crossing=floater.clone();
        let body=&mut crossing["channel"]["immersedPlanarSolid"];
        body["cells"]=json!([0,1]);body["massKg"]=json!(0.003);
        for at in (base-9..base+1).step_by(3){
            let x=real(&crossing["initial"]["coordinates"][at]).unwrap();
            crossing["initial"]["coordinates"][at]=json!(x+0.484375);
            crossing["initial"]["velocity"][at+1]=json!(0.);
        }
        for (i,(level,share)) in [(0.3125,0.75),(0.375,0.125),(0.3125,0.),(0.375,0.)].into_iter().enumerate(){
            crossing["channel"]["initialState"][i][0]=json!(level-share*expected);
            for j in 0..3{crossing["initial"]["coordinates"][9*i+3*j+1]=json!(level);}
        }
        let direct=animate(&float_program,&crossing,&mut budget(),&c).unwrap();
        let conservation=&direct["conservation"];
        let partition=&conservation["initialFloatingHullWetState"]["actualOriginalColumns"];
        assert_eq!(array(partition).unwrap().len(),2);
        for (i,share) in [0.75,0.125].into_iter().enumerate(){
            let q=&partition[i]["wetOriginalVolumeCubicMetres"];
            assert!(real(&q[0]).unwrap()-1e-14<=share*expected&&share*expected<=real(&q[1]).unwrap()+1e-14);
        }
        let proof=&conservation["immersedPlanarSolidExchange"];
        assert_eq!(proof["verticalResponse"]["reciprocalHorizontalWetColumns"],true);
        assert!(real(&proof["horizontalPressureImpulseNewtonSeconds"][0][1]).unwrap()<0.);
        assert!(real(&proof["dissipatedDragEnergyJoules"][0][0]).unwrap()>0.);
        let drag=real(&proof["bodyDragImpulseNewtonSeconds"][0][0]).unwrap();
        let reciprocal=real(&proof["liquidDragImpulseNewtonSeconds"][0][0]).unwrap();
        assert!((drag+reciprocal).abs()<1e-8);
        assert!(real(&proof["originalSolidBuoyancyImpulseNewtonSeconds"][0]).unwrap()>0.);
        let first=stage(&float_program,&json!({"source":crossing,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&float_program,&json!({"source":crossing,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],direct["frames"][1]);
        assert_eq!(last["conservation"]["frames"],conservation["frames"]);
        let actual_energy=&conservation["mechanicalEnergy"]["floatingHullEnergy"];
        assert_eq!(actual_energy["columnsPerSubstep"],2);
        assert_eq!(size(&actual_energy["observedColumnSubsteps"]).unwrap(),2*size(&conservation["verifiedSubsteps"]).unwrap());
        assert_eq!(last["conservation"]["mechanicalEnergy"]["floatingHullEnergy"],*actual_energy);
        let mut wrong_energy=first["frontier"].clone();
        wrong_energy["conservation"]["mechanicalEnergy"]["floatingHullEnergy"]["observedColumnSubsteps"]=json!(0);
        assert!(stage(&float_program,&json!({"source":crossing,"frontier":wrong_energy}),&mut budget(),&c).is_err());
        let walls=&direct["frames"][0]["continuousVerification"]["geometry"]["originalNonrigidFloatingInterface"];
        assert_eq!(walls["exactCrossComponentPairsOnly"],true);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["frames"][0]["floatingHullWetState"]["actualOriginalColumns"].as_array_mut().unwrap().swap(0,1);
        assert!(stage(&float_program,&json!({"source":crossing,"frontier":forged}),&mut budget(),&c).is_err());
        let mut pretend=floater.clone();
        pretend["floatingHullInterface"]=json!({"liquid":"water","hull":"tracer"});
        // An external request field cannot manufacture an internal generic
        // collision exception for ordinary undifferentiated dynamics.
        pretend["channel"]["immersedPlanarSolid"]["verticalResponse"]=Value::Null;
        assert!(animate(&float_program,&pretend,&mut budget(),&c).is_err());
        let moved=animate(&solid_program,&pressure,&mut budget(),&c).unwrap();
        let flow=&moved["conservation"];
        let receipt=&flow["immersedParticleExchange"]["reciprocalCrossColumnExchange"];
        assert_eq!(receipt["hydrostaticHorizontalRecoilResolved"],true);
        assert!(flow["immersedParticleExchange"]["wholeHorizontalMomentum"].is_null());
        assert_eq!(receipt["hydrostaticRecoil"]["pressureVerifier"],"oriented clipped original wet faces; excludes newly created column caps");
        assert!(real(&receipt["hydrostaticRecoil"]["maximumIndependentExteriorImpulseResidualNewtonSeconds"]).unwrap()<=1e-12);
        assert_eq!(receipt["observedDragHalfSteps"],0);
        assert!(real(&receipt["hydrostaticRecoil"]["hullPressureImpulseNewtonSeconds"][1]).unwrap()<0.);
        assert!(real(&receipt["hydrostaticRecoil"]["opposingColumnPotentialWorkJoules"][1]).unwrap()<0.);
        let spatial=&receipt["hydrostaticRecoil"]["spatialPressureImpulse"];
        assert_eq!(spatial["angularResponseApplied"],false);
        assert!(real(&spatial["forceImpulseNewtonSeconds"][0][1]).unwrap()<0.);
        assert!(real(&spatial["forceImpulseNewtonSeconds"][1][0]).unwrap()>0.);
        assert!(real(&spatial["angularImpulseAboutOriginNewtonMetreSeconds"][2][0]).unwrap()>0.);
        let first=stage(&solid_program,&json!({"source":pressure,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&solid_program,&json!({"source":pressure,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["frame"],moved["frames"][1]);
        assert_eq!(last["conservation"]["frames"],flow["frames"]);
        let recovered=&last["conservation"]["immersedParticleExchange"]["reciprocalCrossColumnExchange"]["hydrostaticRecoil"]["spatialPressureImpulse"];
        assert_eq!(recovered["schema"],spatial["schema"]);
        for name in ["forceImpulseNewtonSeconds","angularImpulseAboutOriginNewtonMetreSeconds"]{
            for axis in 0..3{
                assert!(real(&recovered[name][axis][0]).unwrap()<=real(&spatial[name][axis][1]).unwrap());
                assert!(real(&spatial[name][axis][0]).unwrap()<=real(&recovered[name][axis][1]).unwrap());
            }
        }
        let mut unsupported=first["frontier"].clone();
        unsupported["conservation"]["immersedParticleExchange"]["reciprocalCrossColumnExchange"]["hydrostaticRecoil"]
            ["spatialPressureImpulse"]["forceImpulseNewtonSeconds"][2]=json!([1.,1.]);
        assert!(stage(&solid_program,&json!({"source":pressure,"frontier":unsupported}),&mut budget(),&c).is_err());
        let mut altered=first["frontier"].clone();
        altered["conservation"]["immersedParticleExchange"]["reciprocalCrossColumnExchange"]
            ["hydrostaticRecoil"]["observedHalfSteps"]=json!(0);
        assert!(stage(&solid_program,&json!({"source":pressure,"frontier":altered}),&mut budget(),&c).is_err());

        let mut shallow=sliding.clone();
        shallow["initial"]["coordinates"][10]=json!(0.25);
        shallow["initial"]["coordinates"][13]=json!(0.25);
        shallow["initial"]["coordinates"][16]=json!(0.25);
        shallow["channel"]["initialState"][1][0]=json!(0.25);
        assert!(animate(&solid_program,&shallow,&mut budget(),&c).is_err());
        let mut two=source.clone();
        let mut admitted=program.clone();
        admitted["fluid"]["immersedParticlePolicy"]["allowAdjacentWetSupport"]=json!(true);
        two["channel"]["immersedParticle"]["adjacentWetSupport"]=json!({"schema":"asterion.native-two-cell-immersed-drag-support/1",
            "neighbourCell":1,"maximumWeightSweepPerSubstep":0.1});
        let body=two["bindings"].as_array().unwrap().iter().enumerate()
            .filter_map(|(i,r)|(r["id"]=="tracer"&&r["axis"]==0).then_some(i)).collect::<Vec<_>>();
        for i in body{
            let x=real(&two["initial"]["coordinates"][i]).unwrap();
            two["initial"]["coordinates"][i]=json!(x+0.46875);
            two["initial"]["velocity"][i]=json!(0.5);
        }
        let output=animate(&admitted,&two,&mut budget(),&c).unwrap();
        let first=&output["conservation"]["frames"][0];
        let last=&output["conservation"]["frames"][1];
        let crossing=particle::State::read(&last["immersedParticle"]).unwrap();
        assert!(0.484375+crossing.displacement>0.5);
        assert!(real(&first["state"][0][1]).unwrap()>0.&&real(&first["state"][1][1]).unwrap()>0.);
        let first=stage(&admitted,&json!({"source":two,"frontier":null}),&mut budget(),&c).unwrap();
        let second=stage(&admitted,&json!({"source":two,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(second["conservation"]["frames"],output["conservation"]["frames"]);
        assert_eq!(second["conservation"]["immersedParticleExchange"]["adjacentWetSupport"]["cells"],json!([0,1]));
        two["channel"]["immersedParticle"]["adjacentWetSupport"]["neighbourCell"]=json!(2);
        assert!(animate(&admitted,&two,&mut budget(),&c).unwrap_err().to_string().contains("neighbour"));

    }

    #[test]
    fn same_original_driven_crest_coordinates_change_native_mesh_and_liquid_flow(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let times=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":64}),
            json!({"numerator":1,"denominator":32})];
        let mut bindings=Vec::new();let mut positions=Vec::new();let mut vertices=Vec::new();let mut triangles=Vec::new();let mut targets=Vec::new();
        for cell in 0..4{
            let x=(cell%2)as f64;let z=(cell/2)as f64;
            let h=if cell%2==0{1.25}else{0.125};
            let mut tri=[0;3];
            for (j,(dx,dz)) in [(0.,0.),(0.03125,0.),(0.,0.03125)].into_iter().enumerate(){
                let id=vertices.len();tri[j]=id;let first=positions.len();
                for axis in 0..3{bindings.push(json!({"kind":"component","id":"water","vertex":id,"axis":axis,"frame":"world","unit":"m"}));}
                positions.extend([x+dx,h,z+dz]);
                vertices.push(json!({"id":{"component":"water","vertex":id},"source":{"component":"water","vertex":id},
                    "position":[{"op":"coordinate","index":first},{"op":"coordinate","index":first+1},{"op":"coordinate","index":first+2}]}));
                targets.push(json!({"cell":cell,"coordinate":first+1,"bedLevelMetres":0.}));
            }
            triangles.push(json!({"id":{"component":"water","triangle":cell},"source":{"component":"water","triangle":cell},
                "vertices":tri,"thickness":0.}));
        }
        let first=vertices.len();let top=positions.len();
        let velocities=vec![0.;top+2];
        for vertex in 0..4{
            let is_top=vertex>=2;let z=if vertex%2==0{-0.5}else{0.5};
            let y=if is_top{
                let axis=positions.len();positions.push(1.5);
                bindings.push(json!({"kind":"component","id":"glass","vertex":vertex,"axis":1,"frame":"world","unit":"m"}));
                json!({"op":"coordinate","index":axis})
            }else{json!({"op":"constant","value":0.})};
            vertices.push(json!({"id":{"component":"glass","vertex":vertex},"source":{"component":"glass","vertex":vertex},
                "position":[0.5,y,z]}));
        }
        for (face,tri) in [[0,1,2],[2,1,3]].into_iter().enumerate(){
            triangles.push(json!({"id":{"component":"glass","triangle":face},"source":{"component":"glass","triangle":face},
                "vertices":tri.map(|v|first+v),"thickness":0.}));
        }
        let input=json!({"periodic":false,"trajectory":{"interpolation":"linear"},"times":times,
            "coordinates":positions.len(),"collidingNativeSurface":true,"bindings":bindings,
            "initial":{"coordinates":positions,"velocity":velocities,"multipliers":[]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "sourceBindings":bindings,"vertices":vertices,"triangles":triangles,
                "surfacePhysics":{"water":{"domain":"surface"},"glass":{"domain":"surface"}}},
            "channel":{"schema":"asterion.native-conserved-shallow-liquid-channel/1","component":"water","verticalAxis":1,
                "grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1","rows":2,"columns":2,
                    "maximumPlanarCellBindingErrorMetres":0.0625,"accelerationAcrossMetresPerSecondSquared":[0.,0.],
                    "stationaryBaffles":[{"axis":0,"lowerCell":0,"component":"glass","triangles":[0,1],"allowOvertopping":true,
                        "drivenTop":{"schema":"asterion.native-prescribed-shallow-liquid-crest/1","coordinates":[top,top+1],
                        "heightsMetres":[1.5,1.5,0.5],"minimumHeightAboveBottomMetres":0.25,
                        "maximumHydraulicSweepMetresPerSubstep":0.25}}]},
                "boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,
                "linearDragPerSecond":0.,"courantLimit":0.4,"accelerationMetresPerSecondSquared":[0.,0.],
                "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
                "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1",
                    "maximumMomentumResidualPerDensityPerSubstep":1e-9},
                "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,
                "maximumPeriodicDyeDifference":1e-6,"coordinateTargets":targets,
                "initialState":[[1.25,0.,0.625,0.],[0.125,0.,0.,0.],[1.25,0.,0.625,0.],[0.125,0.,0.,0.]]}});
        let program=json!({"maximumExpressionNodes":256,"maximumExpressionDepth":12,
            "fluid":{"maximumCells":16,"maximumSubsteps":64},
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0005,"scaledTolerance":0.},
            "collision":{"maximumVertices":64,"maximumTriangles":16,"maximumPairs":128,"leafTriangles":4,
                "maximumCoverageCells":128,"maximumDepth":12,"maximumIntervals":128,"minimumParameterWidth":0.0005}});
        let produced=animate(&program,&input,&mut b,&c).unwrap();
        assert_eq!(produced["frames"][0]["state"]["coordinates"][top],json!(1.5));
        assert_eq!(produced["frames"][1]["state"]["coordinates"][top],json!(0.5));
        assert!(produced["conservation"]["frames"][1]["state"][1][2].as_f64().unwrap()>0.);
        assert_eq!(produced["conservation"]["actualPrescribedMovingCrests"],1);
        assert!(real(&produced["conservation"]["maximumObservedMovingCrestSweepPerSubstepMetres"]).unwrap()<=0.25);
        assert!(produced["conservation"]["verifiedSubsteps"].as_u64().unwrap()>=5);
        let load=&produced["conservation"]["frames"][0]["independentlyObservedMovingCrestImpulse"]["faces"][0];
        assert_eq!(load["component"],"glass");
        assert_eq!(load["topCoordinates"],json!([top,top+1]));
        // At the first substep the held full-height wall sees a signed
        // pressure difference although no water crosses that interface.
        assert!(real(&load["signedImpulsePerDensity"][0]).unwrap()>0.);

        let mut window_budget=Budget::new(1<<28,1<<31);
        let opening=stage(&program,&json!({"source":input,"frontier":null}),&mut window_budget,&c).unwrap();
        assert_eq!(opening["complete"],false);
        assert_eq!(opening["frame"],produced["frames"][0]);
        assert_eq!(opening["frontier"]["conservation"]["maximumObservedMovingCrestSweepPerSubstepMetres"],0.);
        let mut reopened_budget=Budget::new(1<<28,1<<31);
        let reopened=stage(&program,&json!({"source":input,"frontier":opening["frontier"]}),&mut reopened_budget,&c).unwrap();
        assert_eq!(reopened["complete"],true);
        assert_eq!(reopened["frame"],produced["frames"][1]);
        for key in ["frames","exactSourceClock","verifiedSubsteps","maximumObservedMovingCrestSweepPerSubstepMetres"]{
            assert_eq!(reopened["conservation"][key],produced["conservation"][key]);
        }
        let mut changed=input.clone();
        changed["channel"]["grid"]["stationaryBaffles"][0]["drivenTop"]["heightsMetres"][2]=json!(0.625);
        assert!(stage(&program,&json!({"source":changed,"frontier":opening["frontier"]}),&mut b,&c)
            .unwrap_err().to_string().contains("stale or incomplete"));
        changed=input.clone();changed["collisionGeometry"]["vertices"][first+2]["source"]["vertex"]=json!(3);
        assert!(animate(&program,&changed,&mut b,&c).unwrap_err().to_string().contains("different source vertex"));

        // The same original grid now retains a stationary partial-width
        // pier, not a driven top. The two downstream cells start dry.
        let mut lateral=input;
        lateral["coordinates"]=json!(top);
        for key in ["coordinates","velocity"]{lateral["initial"][key].as_array_mut().unwrap().truncate(top);}
        lateral["bindings"].as_array_mut().unwrap().truncate(top);
        let original=lateral["bindings"].clone();
        lateral["collisionGeometry"]["sourceBindings"]=original;
        for vertex in 0..4{
            let y=if vertex>=2{1.5}else{0.};
            let z=if vertex%2==0{0.}else{0.5};
            lateral["collisionGeometry"]["vertices"][first+vertex]["position"]=json!([0.5,y,z]);
        }
        lateral["channel"]["grid"]["stationaryBaffles"][0]=json!({"axis":0,"lowerCell":0,
            "component":"glass","triangles":[0,1],"allowLateralBypass":true});
        lateral["channel"]["allowDryCells"]=json!(true);
        lateral["channel"]["initialState"]=json!([[1.25,0.,0.625,0.],[0.,0.,0.,0.],[1.25,0.,0.625,0.],[0.,0.,0.,0.]]);
        lateral["channel"]["wetnessMaterialTargets"]=json!((0..4).map(|cell|json!({"cell":cell,"material":cell})).collect::<Vec<_>>());
        lateral["channel"]["materialIncidence"]=json!({"schema":"asterion.native-liquid-material-incidence/1","maximumNeighbourCellSteps":0});
        for cell in 0..4{
            lateral["collisionGeometry"]["triangles"][cell]["sourceMaterial"]=json!(cell);
            if cell%2==1{
                for vertex in 0..3{lateral["initial"]["coordinates"][cell*9+vertex*3+1]=json!(0.);}
            }
        }
        let mut open_program=program.clone();
        assert!(animate(&open_program,&lateral,&mut b,&c).is_err());
        open_program["fluid"]["allowOriginalStationaryLateralBypass"]=json!(true);
        let direct=animate(&open_program,&lateral,&mut b,&c).unwrap();
        let receipt=&direct["conservation"]["hydraulicTopology"]["stationaryLateralBypass"];
        assert_eq!(receipt["faces"][0]["measuredOpenFraction"],0.5);
        let x=real(&direct["conservation"]["frames"][0]["state"][1][0]).unwrap();
        let mathematical=1./64.*0.5*0.5*libm::sqrt(10.)*1.25;
        assert!((x-mathematical).abs()<1e-14);
        assert!((real(&direct["conservation"]["frames"][0]["state"][1][2]).unwrap()-0.5*x).abs()<1e-14);
        let mesh_vertex=1*9+1;
        assert_eq!(direct["frames"][0]["state"]["coordinates"][mesh_vertex],json!(x));
        assert_eq!(direct["conservation"]["dyeMaterialChannels"]["channels"][1]["values"][0],json!([0.]));
        assert_eq!(direct["conservation"]["dyeMaterialChannels"]["channels"][1]["values"][1],json!([1.]));
        let first=stage(&open_program,&json!({"source":lateral,"frontier":null}),&mut b,&c).unwrap();
        let last=stage(&open_program,&json!({"source":lateral,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(last["frame"],direct["frames"][1]);
        assert_eq!(last["conservation"]["hydraulicTopology"]["stationaryLateralBypass"]["faces"],receipt["faces"]);
        let mut bad=first["frontier"].clone();
        bad["conservation"]["hydraulicTopology"]["stationaryLateralBypass"]["faces"][0]["measuredOpenFraction"]=json!(0.625);
        assert!(stage(&open_program,&json!({"source":lateral,"frontier":bad}),&mut b,&c).is_err());
    }

    #[test]
    fn liquid_appearance_must_bind_actual_local_original_surface_material_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let mut input=json!({"channel":{"component":"water","verticalAxis":1,"initialState":[0,0,0],
            "materialIncidence":{"schema":"asterion.native-liquid-material-incidence/1","maximumNeighbourCellSteps":1},
            "coordinateTargets":[{"coordinate":0,"cell":0},{"coordinate":1,"cell":1},{"coordinate":2,"cell":2}],
            "dyeMaterialTargets":[{"cell":1,"material":4}],"wetnessMaterialTargets":[{"cell":1,"material":4}]},
            "bindings":[{"kind":"component","id":"water","axis":1,"vertex":0},{"kind":"component","id":"water","axis":1,"vertex":1},
                {"kind":"component","id":"water","axis":1,"vertex":2}],
            "collisionGeometry":{"vertices":[{"source":{"component":"water","vertex":0}},{"source":{"component":"water","vertex":1}},
                {"source":{"component":"water","vertex":2}}],"triangles":[
                    {"source":{"component":"water","triangle":0},"vertices":[0,1,2],"sourceMaterial":4}]}});
        let observed=verify_material_incidence(&input,&mut b,&c).unwrap();
        assert_eq!(observed["actualSourceMaterialFaces"],json!([{"material":4,"cell":1,"actualSourceFaces":1}]));
        input["channel"]["dyeMaterialTargets"][0]["cell"]=json!(2);
        assert!(verify_material_incidence(&input,&mut b,&c).is_err());
        input["channel"]["wetnessMaterialTargets"][0]["cell"]=json!(2);
        assert!(verify_material_incidence(&input,&mut b,&c).unwrap_err().to_string().contains("neighbourhood"));
        input["channel"]["materialIncidence"]["maximumNeighbourCellSteps"]=json!(2);
        input["collisionGeometry"]["triangles"][0]["sourceMaterial"]=json!(8);
        assert!(verify_material_incidence(&input,&mut b,&c).unwrap_err().to_string().contains("no local source triangle"));
    }

    #[test]
    fn a_real_head_gradient_moves_wet_depth_and_passive_tracer_but_preserves_both_totals(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":8});
        let config=json!({"boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":0.5,
            "gravityMetresPerSecondSquared":9.81,"linearDragPerSecond":0.,"maximumVolumeResidualCubicMetres":1e-8,
            "maximumTracerResidualCubicMetres":1e-8,"courantLimit":0.4,"accelerationMetresPerSecondSquared":[0.],
            "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1",
                "maximumMomentumResidualPerDensityPerSubstep":1e-9}});
        let before=[[0.2,0.,0.1],[0.16,0.,0.05],[0.1,0.,0.]];
        let clock=[a,z];
        let (frames,after,residual,steps,_,momentum)=integrate(&before,&before,&[0.;3],&clock,32,&config,None,&mut b,&c).unwrap();
        assert!(steps>0&&after[0][0]<before[0][0]&&after[2][2]>0.);
        assert!(residual.into_iter().all(|v|v<1e-8));
        assert_eq!(momentum["observedSubsteps"],json!(steps));
        assert!(real(&momentum["boundaryAndBedImpulsePerDensity"][0][0]).unwrap()>0.);
        let palette=json!({"component":"water","dyeMaterialTargets":[{"cell":2,"material":0,
            "clearLinearRGB":[0.,0.,0.],"fullLinearRGB":[0.,0.,1.]}]});
        let effect=dye_material_channels(&palette,&json!(before),&frames,&clock,&mut b,&c).unwrap();
        assert_eq!(effect["channels"][0]["values"][0],json!([0.,0.,0.]));
        assert!(effect["channels"][0]["values"][1][2].as_f64().unwrap()>0.);
        assert!(interface([0.,0.,0.],before[1],9.81,0.001).is_err());
    }
    #[test]
    fn unequal_bed_with_equal_head_keeps_a_real_lake_at_rest(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let a=json!({"numerator":0,"denominator":1});let z=json!({"numerator":1,"denominator":8});
        let config=json!({"boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":1.,
            "gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,"maximumVolumeResidualCubicMetres":1e-8,
            "maximumTracerResidualCubicMetres":1e-8,"courantLimit":0.4,"accelerationMetresPerSecondSquared":[0.]});
        let before=[[1.,0.,0.5],[0.75,0.,0.375],[0.875,0.,0.4375]];
        let (_,after,_,_,_,_)=integrate(&before,&before,&[0.,0.25,0.125],&[a,z],32,&config,None,&mut b,&c).unwrap();
        assert_eq!(after,before);
    }

    #[test]
    fn opted_in_dry_cell_can_receive_actual_conserved_liquid_and_tracer(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":16})];
        let config=json!({"boundary":"reflecting","allowDryCells":true,"minimumDepthMetres":0.001,
            "cellLengthMetres":1.,"channelWidthMetres":1.,"gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,
            "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,"courantLimit":0.4,
            "accelerationMetresPerSecondSquared":[0.],"component":"water",
            "wetnessMaterialTargets":[{"cell":0,"material":0},{"cell":1,"material":1},{"cell":2,"material":2}]});
        let before=[[0.25,0.,0.125],[0.,0.,0.],[0.,0.,0.]];
        let (frames,after,_,_,_,_)=integrate(&before,&before,&[0.;3],&clock,32,&config,None,&mut b,&c).unwrap();
        assert!(after[1][0]>0.&&after[1][2]>0.);
        let sampled=wetness_material_channels(&config,&json!(before),&frames,&clock,&mut b,&c).unwrap();
        assert_eq!(sampled["channels"][1]["values"],json!([[0.],[1.]]));
    }

    #[test]
    fn almost_exposed_wet_bed_is_balanced_with_no_mistaken_storage_floor(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<24);
        let config=json!({"boundary":"reflecting","minimumDepthMetres":0.0625,"cellLengthMetres":1.,"channelWidthMetres":1.,
            "gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,"maximumVolumeResidualCubicMetres":1e-8,
            "maximumTracerResidualCubicMetres":1e-8,"courantLimit":0.4,"accelerationMetresPerSecondSquared":[0.]});
        // Stored cells are wet; also verify a face reconstruction can
        // become dry across a sealed topographic discontinuity.
        let flux=bed_interface([0.125,0.,0.01],[0.0625,0.,0.01],[0.,0.25],8.,0.0625).unwrap();
        assert_eq!(flux[0][0],flux[1][0]);
        assert_eq!(flux[0][2],flux[1][2]);
        let before=[[0.25,0.,0.],[0.0625,0.,0.],[0.125,0.,0.]];
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":32})];
        let (_,after,_,_,_,_)=integrate(&before,&before,&[0.,0.1875,0.125],&clock,32,&config,None,&mut b,&c).unwrap();
        assert_eq!(after,before);
    }

    #[test]
    fn exact_constant_drive_matches_the_terminal_drift_with_drag(){
        let (attenuation,impulse)=source_integral(2.,0.5).unwrap();
        assert!((attenuation*3.+impulse*6.-3.).abs()<1e-14);
        assert!((source_integral(1e-30,0.5).unwrap().1-0.5).abs()<1e-14);
        assert_eq!(source_integral(0.,0.5).unwrap(),(1.,0.5));
    }

}
