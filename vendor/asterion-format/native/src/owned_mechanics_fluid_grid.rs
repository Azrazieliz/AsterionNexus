//! Two-dimensional native shallow liquid on a signed rectangular material
//! grid. It shares the one-dimensional hydrostatic interface law and
//! independent liquid/tracer ledger; transverse momentum adds the second
//! spatial equation instead of inventing visual motion.
use super::*;
type Cell=[f64;4]; // depth, x discharge, tracer depth, z discharge

fn cell(v:&Value)->Result<Cell>{
    let row=v.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: real grid depth, x discharge, tracer and z discharge")?;
    Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?,real(&row[3])?])
}
fn axis(q:Cell,direction:usize)->State{[q[0],q[if direction==0{1}else{3}],q[2]]}
fn tangent(q:Cell,direction:usize)->f64{q[if direction==0{3}else{1}]}
fn reflected(mut q:Cell,direction:usize)->Cell{let d=if direction==0{1}else{3};q[d]=-q[d];q}
fn face(a:Cell,z:Cell,beds:[f64;2],direction:usize,g:f64,floor:f64)->Result<[Cell;2]>{
    crest_face(a,z,beds,beds[0].max(beds[1]),direction,g,floor)
}
fn through_hull_aperture(a:Cell,z:Cell,beds:[f64;2],direction:usize,g:f64,floor:f64,opening:Option<interval::Range>)->Result<[Cell;2]>{
    let mut flux=face(a,z,beds,direction,g,floor)?;
    let Some(open)=opening else{return Ok(flux);};
    let f=open.low;
    if !open.defined||!(0. ..=1.).contains(&f)||open.high>1.{
        return Err("E_EVIDENCE: actual directed wetted opening is not in the original physical face".into());
    }
    // Restrict the shared transport, including Rusanov dissipation.
    // Preserve common hydrostatic pressure and separate bed corrections:
    // the original moving-shell pressure operator already owns its load.
    let crown=beds[0].max(beds[1]);
    let [ha,hz]=[reconstructed_depth(a[0],beds[0],crown)?,reconstructed_depth(z[0],beds[1],crown)?];
    let normal=if direction==0{1}else{3};
    let pressure_mean=0.25*g*(ha*ha+hz*hz);
    let left_bed=0.5*g*(a[0]*a[0]-ha*ha);
    let delta=(1.-f)*(flux[0][normal]-left_bed-pressure_mean);
    for side in &mut flux{
        for k in 0..4{
            side[k]=if k==normal{side[k]-delta}else{side[k]*f};
            if !side[k].is_finite(){return Err("E_NUMERIC: actual shared aperture-constrained hydraulic transport".into());}
        }
    }
    Ok(flux)
}
fn crest_face(a:Cell,z:Cell,beds:[f64;2],crown:f64,direction:usize,g:f64,floor:f64)->Result<[Cell;2]>{
    let l=axis(a,direction);let r=axis(z,direction);
    let base=hydrostatic_interface(l,r,beds,crown,g,floor)?;
    let dl=reconstructed_depth(l[0],beds[0],crown)?;let dr=reconstructed_depth(r[0],beds[1],crown)?;
    let recover=|cell:Cell,h:f64|->Result<(f64,f64,f64)>{
        let q=axis(cell,direction);
        if q[0]==0.{
            if tangent(cell,direction)!=0.{return Err("E_EVIDENCE: actual dry grid transverse momentum".into());}
            return Ok((0.,0.,0.));
        }
        if h==0.{return Ok((0.,0.,0.));}
        let v=q[1]/q[0];
        let z=tangent(cell,direction)*(h/q[0]);
        Ok((v,z,v.abs()+libm::sqrt(g*h)))
    };
    let (ul,tl,al)=recover(a,dl)?;let (ur,tr,ar)=recover(z,dr)?;
    let side=0.5*(ul*tl+ur*tr-al.max(ar)*(tr-tl));
    if !side.is_finite(){return Err("E_NUMERIC: actual transverse finite-volume momentum flux".into());}
    Ok(base.map(|f|if direction==0{[f[0],f[1],f[2],side]}else{[f[0],side,f[2],f[1]]}))
}
fn wall(value:Cell,bed:f64,direction:usize,upper:bool,g:f64,floor:f64)->Result<[Cell;2]>{
    let ghost=reflected(value,direction);
    let mut result=if upper{face(value,ghost,[bed;2],direction,g,floor)?}
        else{face(ghost,value,[bed;2],direction,g,floor)?};
    for row in &mut result{row[0]=0.;row[2]=0.;}
    Ok(result)
}
fn totals(water:&[Cell],area:f64,b:&mut Budget,c:&AtomicBool)->Result<[interval::Range;2]>{
    let mut result=[interval::Range::exact(0.);2];
    for q in water{
        b.charge(24,c)?;
        result[0]=result[0].add(interval::Range::exact(q[0]));
        result[1]=result[1].add(interval::Range::exact(q[2]));
    }
    Ok(result.map(|sum|sum.mul(interval::Range::exact(area))))
}

#[derive(Clone, Copy,Debug)]
pub(super) struct Barrier { pub axis:usize, pub lower:usize, pub bottom:f64, pub top:f64, pub allows_overflow:bool,
    pub bypass:Option<Lateral> }
#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Lateral{pub blocked:[f64;2],pub face_width:f64,pub exact_plane:Option<f64>}
impl Lateral{
    fn open(self)->f64{1.-(self.blocked[1]-self.blocked[0])/self.face_width}
    pub(super) fn directed(self)->interval::Range{
        let e=interval::Range::exact;
        e(1.).sub(e(self.blocked[1]).sub(e(self.blocked[0])).div(e(self.face_width)))
    }
}
/// A rigid fragment is coupled to a stationary strip only after the
/// original rigid cross-section proves it shares no wet area with that
/// exact strip. Pressure remains on the two original mechanical owners.
#[derive(Clone,Copy)]
pub(super) struct HullOpening{hull:interval::Range,lateral:Option<Lateral>}
impl HullOpening{
    pub(super) fn verified(hull:interval::Range,lateral:Option<(Lateral,interval::Range)>)->Result<Self>{
        let lateral=match lateral{
            Some((shape,common)) if shape.exact_plane.is_some()&&common.defined&&common.high==0.&&common.low==0.=>Some(shape),
            Some(_)=>return Err("E_EVIDENCE: original moving shell wets the stationary baffle strip or separation is unproved".into()),
            None=>None,
        };
        Ok(Self{hull,lateral})
    }
    fn applied(self,wall:Option<Barrier>)->Result<interval::Range>{
        use interval::Range;
        if wall.is_some_and(|row|row.allows_overflow||row.bypass.is_none())||
            wall.and_then(|row|row.bypass)!=self.lateral||
            !self.hull.defined||self.hull.low<0.||self.hull.high>1.{
            return Err("E_EVIDENCE: original moving shell and stationary strip have no matched disjoint wet-face certificate".into());
        }
        let Some(strip)=self.lateral else{return Ok(self.hull);};
        let blocked=Range::exact(1.).sub(strip.directed());
        let joint=self.hull.sub(blocked);
        if !blocked.defined||!joint.defined||joint.high<0.{
            return Err("E_EVIDENCE: independently disjoint blockers exceed actual wet-face area".into());
        }
        Ok(Range::interval(joint.low.max(0.),joint.high.min(1.)))
    }
}
pub(super) type HullOpenings=std::collections::BTreeMap<(usize,usize),HullOpening>;
pub(super) type BarrierMap=std::collections::BTreeMap<(usize,usize),Barrier>;
const BYPASS:&str="asterion.native-original-lateral-baffle-bypass/1";
const HULL_APERTURE:&str="asterion.native-posed-rigid-wet-aperture-transport/1";
const HULL_APERTURE_SCOPE:&str="exact original moving rigid cross sections limit shared water, tracer and momentum transport; existing pressure exchange remains separate";

// If the rounded head and the original crest differ, the rounding bin
// cannot cross that representable crest. At equality, the residual of
// the two-sum recovers the exact side without a tolerance or deadband.
fn head_above(bed:f64,depth:f64,top:f64)->Result<bool>{
    let head=bed+depth;
    if !head.is_finite(){return Err("E_NUMERIC: actual liquid head at native crest".into());}
    if head!=top{return Ok(head>top);}
    let rounded_depth=head-bed;
    let residual=(bed-(head-rounded_depth))+(depth-rounded_depth);
    if !residual.is_finite(){return Err("E_NUMERIC: exact native liquid head residual".into());}
    Ok(residual>0.)
}

fn barrier_flux(a:Cell,z:Cell,beds:[f64;2],solid:Barrier,dt:f64,width:f64,g:f64,floor:f64,
    joint:Option<HullOpening>,reaction:&mut interval::Range,crest_reaction:&mut interval::Range,transport:&mut [interval::Range;2])->Result<[Cell;2]>{
    let mut strictly_below=true;
    for (q,bed) in [a,z].into_iter().zip(beds){
        let overtops=head_above(bed,q[0],solid.top)?;
        if bed<solid.bottom||(!solid.allows_overflow&&overtops){
            return Err("E_UNIDENTIFIED: original stationary baffle does not cover the actual liquid column; overtopping is not a wall".into());
        }
        strictly_below&=!overtops;
    }
    let normal=if solid.axis==0{1}else{3};
    let solid_flux=||->Result<_>{Ok([wall(a,beds[0],solid.axis,true,g,floor)?[0],wall(z,beds[1],solid.axis,false,g,floor)?[1]])};
    let joint=joint.map(|plan|plan.applied(Some(solid))).transpose()?;
    let mut blocked_flux=None;
    let flux=if let Some(bypass)=solid.bypass{
        let opening=bypass.open();
        let moving=face(a,z,beds,solid.axis,g,floor)?;
        let fixed=solid_flux()?;
        blocked_flux=Some(fixed);
        if let Some(joint)=joint{
            // The common numerical face runs once on the real open union.
            // Over the hull alone keep only the hydrostatic transport
            // pressure: the original hull shell already contributes its
            // own wetted force, and must not also act as a reflecting wall.
            let shared=joint.low;
            if shared>opening{return Err("E_INVARIANT: combined wet opening exceeds original baffle bypass".into());}
            let crown=beds[0].max(beds[1]);
            let h=[reconstructed_depth(a[0],beds[0],crown)?,reconstructed_depth(z[0],beds[1],crown)?];
            let common=0.25*g*(h[0]*h[0]+h[1]*h[1]);
            let pressure=[common+0.5*g*(a[0]*a[0]-h[0]*h[0]),common+0.5*g*(z[0]*z[0]-h[1]*h[1])];
            std::array::from_fn(|side|std::array::from_fn(|k|{
                shared*moving[side][k]+(1.-opening)*fixed[side][k]+
                    if k==normal{(opening-shared)*pressure[side]}else{0.}
            }))
        }else{
            std::array::from_fn(|side|std::array::from_fn(|k|opening*moving[side][k]+(1.-opening)*fixed[side][k]))
        }
    }else if solid.allows_overflow&&!strictly_below{
        // The real original crest elevates the common hydrostatic face
        // datum but does not alter cell bathymetry or fabricate water.
        let crown=beds[0].max(beds[1]).max(solid.top);
        crest_face(a,z,beds,crown,solid.axis,g,floor)?
    }else{
        solid_flux()?
    };
    let [l,r]=flux;
    if flux.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual mixed hydraulic face flux".into());}
    if l[0]!=r[0]||l[2]!=r[2]{return Err("E_INVARIANT: liquid crest must have one shared water and tracer flux".into());}
    let integrate=|value:interval::Range|value.mul(interval::Range::exact(dt)).mul(interval::Range::exact(width));
    let signed=integrate(interval::Range::exact(l[normal]).sub(interval::Range::exact(r[normal])));
    if solid.allows_overflow{
        *crest_reaction=crest_reaction.add(signed);
        for (slot,k) in [0usize,2].into_iter().enumerate(){
            if l[k]!=0.{transport[slot]=transport[slot].add(integrate(interval::Range::exact(l[k].abs())));}
            if !transport[slot].defined{return Err("E_NUMERIC: measured liquid and tracer transfer over crest".into());}
        }
    }else if let Some(bypass)=solid.bypass{
        // Report only the actual reflecting blocked-width contribution as
        // a wall load, never the bed jump on the unblocked opening.
        let [a,z]=blocked_flux.ok_or("E_INVARIANT: actual weighted lateral wall flux")?;
        let amount=interval::Range::exact(1.).sub(bypass.directed());
        *reaction=reaction.add(integrate(amount.mul(interval::Range::exact(a[normal]).sub(interval::Range::exact(z[normal])))));
    }else{*reaction=reaction.add(signed);}
    if !reaction.defined||!crest_reaction.defined{return Err("E_NUMERIC: bounded hydrodynamic face reaction".into());}
    Ok(flux)
}

type BafflePoint=([f64;3],[interval::Range;3],Option<usize>);
fn constant_baffle_point(row:&Value,program:&Value,tolerance:f64,vertical:usize,
    driven:Option<(&crest::Crests<'_>,&[f64])>,b:&mut Budget,c:&AtomicBool)->Result<BafflePoint>{
    let position=row["position"].as_array().filter(|p|p.len()==3).ok_or("E_BINDING: original stationary baffle position")?;
    let mut point=[0.;3];let mut bounds=[interval::Range::exact(0.);3];let mut controlled=None;
    let no_state=|_:usize|->Result<interval::Range>{Err("E_SCOPE: a stationary baffle contains an actually driven source coordinate".into())};
    for (i,expr) in position.iter().enumerate(){
        b.charge(48,c)?;
        if expr.is_number(){
            let y=real(expr)?;point[i]=y;bounds[i]=interval::Range::exact(y);
        }else if i==vertical&&expr["op"]=="coordinate"&&driven.is_some_and(|(scope,_)|
            expr["index"].as_u64().and_then(|v|usize::try_from(v).ok()).is_some_and(|slot|
                scope.scope(slot).is_some_and(|component|row["source"]["component"]==component))){
            let slot=size(&expr["index"])?;
            let (authority,initial)=driven.ok_or("E_SCOPE: actual crest source workspace")?;
            if authority.source_vertex(slot)!=row["source"]["vertex"].as_u64(){
                return Err("E_BINDING: actual prescribed crest coordinate belongs to a different source vertex".into());
            }
            let value=*initial.get(slot).ok_or("E_BINDING: native crest opening coordinate")?;
            point[i]=value;bounds[i]=interval::Range::exact(value);controlled=Some(slot);
        }else{
            let (value,bound)=b.with_live_scope(|b|->Result<_>{
                let bound=interval::evaluate(expr,&interval::State{coordinate:&no_state,velocity:&no_state,time:None},
                    program,b,c)?;
                let nominal=super::super::expression::scalar(expr,super::super::expression::State{
                    coordinates:&[],velocity:&[],time:None},program,b,c)?;
                Ok((nominal,bound))
            })?;
            let discrepancy=bound.sub(interval::Range::exact(value));
            if !discrepancy.defined||bound.low>value||bound.high<value||discrepancy.low< -tolerance||discrepancy.high>tolerance{
                return Err("E_EVIDENCE: independent stationary baffle expression and renderer coordinate disagree".into());
            }
            point[i]=value;bounds[i]=bound;
        }
    }
    Ok((point,bounds,controlled))
}

/// Bind an original complete rectangular barrier to one grid-face plane.
/// Full-face wall/crest and partial-width pier/obstacle permissions are
/// distinct. For a partial face, the geometry, not a scalar input, supplies
/// the lateral aperture.
pub(super) fn bind_barriers(program:&Value,config:&Value,geometry:&Value,world_axes:[usize;2],vertical:usize,origin:[f64;2],
    spacing:[f64;2],driven:Option<(&crest::Crests<'_>,&[f64])>,b:&mut Budget,c:&AtomicBool)->Result<BarrierMap>{
    let domain=&config["grid"];
    let Some(baffles)=domain.get("stationaryBaffles")else{return Ok(BarrierMap::new())};
    let result=b.with_live_scope(|b|->Result<BarrierMap>{
    let mut result=BarrierMap::new();
    let rows=size(&domain["rows"])?;let columns=size(&domain["columns"])?;
    let n=rows.checked_mul(columns).ok_or("E_LIMIT: signed baffle grid")?;
    if n>size(&program["fluid"]["maximumCells"])?{return Err("E_LIMIT: signed baffle grid exceeds admitted actual cells".into());}
    let rows_in=baffles.as_array().filter(|v|!v.is_empty()&&v.len()<=n).ok_or("E_LIMIT: signed original baffle faces")?;
    let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: original baffle triangle catalog")?;
    let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: original baffle vertex catalog")?;
    let tolerance=real(&domain["maximumPlanarCellBindingErrorMetres"])?;
    b.reserve(bytes(rows_in.len(),768)?)?;
    let mut used=std::collections::BTreeSet::new();
    let mut index=std::collections::BTreeMap::new();
    for row in rows_in{
        let source=row["component"].as_str().filter(|id|!id.is_empty()&&*id!=config["component"].as_str().unwrap_or(""))
            .ok_or("E_BINDING: a baffle requires an independent native component")?;
        let pair=row["triangles"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original baffle pair")?;
        for tri in pair{
            b.charge(64,c)?;
            if !used.insert((source,size(tri)?)){return Err("E_BINDING: original baffle face reused".into());}
        }
    }
    for triangle in triangles{
        b.charge(96,c)?;
        let source=triangle["source"]["component"].as_str().ok_or("E_BINDING: actual baffle component catalog")?;
        let key=(source,size(&triangle["source"]["triangle"])?);
        if used.contains(&key)&&index.insert(key,triangle).is_some(){return Err("E_BINDING: duplicate original baffle face".into());}
    }
    let mut source_vertices=std::collections::BTreeMap::<usize,BafflePoint>::new();
    for row in rows_in{
        let axis=size(&row["axis"])?;
        let lower=size(&row["lowerCell"])?;
        if axis>1||lower>=n||(axis==0&&lower%columns+1>=columns)||(axis==1&&lower/columns+1>=rows){
            return Err("E_BINDING: stationary baffle must bind an internal adjacent grid face".into());
        }
        let k=world_axes[axis];let t=world_axes[1-axis];
        let source=row["component"].as_str().ok_or("E_BINDING: actual baffle component")?;
        let mut points=[[[0.;3];3];2];
        let mut point_bounds=[[[interval::Range::exact(0.);3];3];2];
        let mut controlled=[[None;3];2];
        let pair=row["triangles"].as_array().ok_or("E_BINDING: original baffle pair")?;
        for (i,tri) in pair.iter().enumerate(){
            let face=index.get(&(source,size(tri)?)).ok_or("E_BINDING: original baffle face unavailable")?;
            if real(&face["thickness"])?!=0.{return Err("E_SCOPE: only an original zero-thickness stationary baffle is admitted".into());}
            for (j,vertex) in face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: original baffle triangle")?.iter().enumerate(){
                b.charge(128,c)?;
                let index=size(vertex)?;
                let row=vertices.get(index).ok_or("E_BINDING: original baffle vertex")?;
                if row["source"]["component"].as_str()!=Some(source){return Err("E_BINDING: baffle vertex has different original authority".into());}
                let (point,bounds,control)=if let Some(&known)=source_vertices.get(&index){known}
                    else{
                        let source=constant_baffle_point(row,program,tolerance,vertical,driven,b,c)?;
                        b.reserve(256)?;source_vertices.insert(index,source);source
                    };
                points[i][j]=point;point_bounds[i][j]=bounds;controlled[i][j]=control;
            }
        }
        let bounds=|h:usize|{
            points.iter().flatten().fold([f64::INFINITY,f64::NEG_INFINITY],|[a,z],p|[a.min(p[h]),z.max(p[h])])
        };
        let across=bounds(t);let height=bounds(vertical);let plane=bounds(k);
        if across[0]>=across[1]||height[0]>=height[1]||plane[0]!=plane[1]{
            return Err("E_BINDING: original baffle is not one nondegenerate axis-aligned vertical plane".into());
        }
        let track=driven.and_then(|(domain,_)|domain.get((axis,lower)));
        if let Some(track)=track{
            if track.component!=source{return Err("E_BINDING: actual prescribed crest component mismatch".into());}
            let mut top=std::collections::BTreeSet::new();
            for (face,controls) in points.iter().zip(controlled){
                for (point,index) in face.iter().zip(controls){
                    match (point[vertical]==height[1],index){
                        (true,Some(slot))=>{top.insert(slot);},
                        (false,None)=>{},
                        _=>return Err("E_BINDING: only the two actual upper original crest vertices can move".into()),
                    }
                }
            }
            if top.into_iter().ne(track.coordinates){return Err("E_BINDING: actual native baffle triangle top does not match the signed crest path".into());}
        }else if controlled.into_iter().flatten().any(|v|v.is_some()){
            return Err("E_SCOPE: stationary original baffle cannot reuse a driven top coordinate".into());
        }
        let mut masks=[0u8;2];
        for (i,face) in points.iter().enumerate(){
            for vertex in face{
                let a=if vertex[t]==across[0]{0}else if vertex[t]==across[1]{1}else{return Err("E_BINDING: original baffle lateral corner".into())};
                let h=if vertex[vertical]==height[0]{0}else if vertex[vertical]==height[1]{2}else{return Err("E_BINDING: original baffle height corner".into())};
                masks[i]|=1u8<<(a+h);
            }
        }
        if masks.iter().any(|m|m.count_ones()!=3)||(masks[0]|masks[1])!=15||![6,9].contains(&(masks[0]&masks[1])){
            return Err("E_BINDING: original baffle triangles must partition the complete rectangle along a diagonal".into());
        }
        let location=[(lower%columns)as f64,(lower/columns)as f64];
        let pin=|actual:interval::Range,dim:usize,cell:f64|->Result<()>{
            let offset=interval::Range::exact(cell).mul(interval::Range::exact(spacing[dim]));
            let delta=actual.sub(interval::Range::exact(origin[dim])).sub(offset);
            if !delta.defined||delta.low< -tolerance||delta.high>tolerance{
                return Err("E_BINDING: original baffle rectangle does not register to the selected finite-volume face".into());
            }
            Ok(())
        };
        let partial=row.get("allowLateralBypass").is_some();
        for (row,bounds) in points.iter().zip(&point_bounds){for (point,bound) in row.iter().zip(bounds){
            pin(bound[k],axis,location[axis]+0.5)?;
            if !partial{pin(bound[t],1-axis,location[1-axis]+if point[t]==across[0]{-0.5}else{0.5})?;}
        }}
        let allows_overflow=row.get("allowOvertopping").map(|v|v.as_bool()
            .ok_or("E_TYPE: explicit original crest overtopping law")).transpose()?.unwrap_or(false);
        let bypass=if let Some(mode)=row.get("allowLateralBypass"){
            if mode!=&Value::Bool(true)||program["fluid"]["allowOriginalStationaryLateralBypass"]!=true||allows_overflow||track.is_some(){
                return Err("E_PERMISSION: signed static partial-face obstacle cannot compete with another overtopping or moving law".into());
            }
            let width=spacing[1-axis];let start=origin[1-axis]+(location[1-axis]-0.5)*width;
            let end=origin[1-axis]+(location[1-axis]+0.5)*width;
            let exact=points.iter().zip(&point_bounds).all(|(p,r)|p.iter().zip(r).all(|(p,r)|
                [k,t,vertical].into_iter().all(|i|r[i].defined&&r[i].low==p[i]&&r[i].high==p[i])));
            let shape=Lateral{blocked:across,face_width:width,exact_plane:exact.then_some(plane[0])};let bound=shape.directed();
            if !bound.defined||bound.low<=0.||bound.high>=1.||across[0]<start||across[1]>end||
                point_bounds.iter().flatten().any(|p|!p[t].defined||p[t].low<start||p[t].high>end){
                return Err("E_BINDING: actual partial original baffle must leave positive water width inside the one original face".into());
            }
            Some(shape)
        }else{None};
        if result.insert((axis,lower),Barrier{axis,lower,bottom:height[0],top:height[1],allows_overflow,bypass}).is_some(){
            return Err("E_BINDING: multiple baffles for one grid face".into());
        }
    }
    Ok(result)
    })?;
    b.reserve(bytes(result.len(),192)?)?;
    Ok(result)
}

fn compartments(rows:usize,columns:usize,wrapped:bool,baffles:&BarrierMap,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<usize>,usize)>{
    if baffles.is_empty(){return Ok((Vec::new(),0));}
    let n=rows*columns;
    let is_open=|key|baffles.get(&key).is_none_or(|barrier|barrier.allows_overflow||barrier.bypass.is_some());
    b.reserve(bytes(n,32)?)?;
    let mut labels=vec![usize::MAX;n];let mut stack=Vec::with_capacity(n);
    let mut groups=0;
    for i in 0..n{
        b.charge(24,c)?;
        if labels[i]!=usize::MAX{continue;}
        labels[i]=groups;stack.push(i);
        while let Some(at)=stack.pop(){
            let (row,col)=(at/columns,at%columns);
            let neighbours=[
                if col>0&&is_open((0,at-1)){Some(at-1)}else if col==0&&wrapped{Some(at+columns-1)}else{None},
                if col+1<columns&&is_open((0,at)){Some(at+1)}else if col+1==columns&&wrapped{Some(at+1-columns)}else{None},
                if row>0&&is_open((1,at-columns)){Some(at-columns)}else if row==0&&wrapped{Some(at+(rows-1)*columns)}else{None},
                if row+1<rows&&is_open((1,at)){Some(at+columns)}else if row+1==rows&&wrapped{Some(at-(rows-1)*columns)}else{None}
            ];
            b.charge(160,c)?;
            for other in neighbours.into_iter().flatten(){
                if labels[other]==usize::MAX{labels[other]=groups;stack.push(other);}
            }
        }
        groups+=1;
    }
    Ok((labels,groups))
}

fn separate_totals(water:&[Cell],labels:&[usize],sums:&mut [[interval::Range;2]],area:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    sums.fill([interval::Range::exact(0.);2]);
    for (cell,&group) in water.iter().zip(labels){
        b.charge(64,c)?;
        sums[group][0]=sums[group][0].add(interval::Range::exact(cell[0]));
        sums[group][1]=sums[group][1].add(interval::Range::exact(cell[2]));
    }
    for pair in sums{*pair=pair.map(|x|x.mul(interval::Range::exact(area)));}
    Ok(())
}

// Independently recount the hydraulically connected cell set on the
// actual face-time geometry, not the roster of potentially open crests.
// This is a finite-volume substep observation, not continuous wet-front
// or moving solid topology between source keys.
#[derive(Default)]
struct HydraulicLedger{
    steps:usize,maximum_components:usize,maximum_closed:usize,wettings:usize,dryings:usize,
    maximum_partition:[f64;2],maximum_cell:[f64;2],
    bypass:BypassLedger,
    hull_apertures:BypassLedger,
    maximum_hull_opening_enclosure:f64,
    minimum_hull_opening:f64,
    composed_hull_baffle:usize,
}
struct BypassLedger{count:usize,absolute:[interval::Range;2],error:[f64;2]}
impl Default for BypassLedger{
    fn default()->Self{Self{count:0,absolute:[interval::Range::exact(0.);2],error:[0.;2]}}
}
impl BypassLedger{
    fn observe(&mut self,a:Cell,z:Cell,beds:[f64;2],axis:usize,opening:interval::Range,width:f64,flux:Cell,g:f64,dt:f64,limits:[f64;2],
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        use interval::Range;
        let e=Range::exact;let crown=beds[0].max(beds[1]);
        let lane=|state:Cell,bed:f64,b:&mut Budget|->Result<([Range;2],[Range;2],Range)>{
            b.charge(190,c)?;
            if state[0]==0.{return Ok(([e(0.);2],[e(0.);2],e(0.)));}
            let uncut=e(state[0]).add(e(bed).sub(e(crown)));
            let h=Range::interval(uncut.low.max(0.),uncut.high.max(0.));
            if !h.defined{return Err("E_EVIDENCE: original lateral opening hydrostatic depth enclosure".into());}
            if h.high==0.{return Ok(([e(0.);2],[e(0.);2],e(0.)));}
            let v=e(state[if axis==0{1}else{3}]).div(e(state[0]));
            let nonnegative=|r:Range|Range::interval(if r.low<=0.&&r.high>=0.{0.}else{r.low.abs().min(r.high.abs())},
                r.low.abs().max(r.high.abs()));
            let capacity=h.mul(e(state[2])).div(e(state[0]));
            let wave0=nonnegative(v).add(interval::sqrt_range(e(g).mul(h).max(e(0.)),b,c)?);
            let wave=if h.low==0. {Range::interval(0.,wave0.high)}else{wave0};
            Ok(([h,capacity],[h.mul(v),capacity.mul(v)],wave))
        };
        let (left,adv_l,vl)=lane(a,beds[0],b)?;
        let (right,adv_r,vr)=lane(z,beds[1],b)?;
        let speed=vl.max(vr);let scale=e(dt).mul(e(width));
        for (slot,k) in [0usize,2].into_iter().enumerate(){
            let reopened=adv_l[slot].add(adv_r[slot]).sub(speed.mul(right[slot].sub(left[slot])))
                .mul(e(0.5)).mul(opening).mul(scale);
            let observed=e(flux[k]).mul(scale);
            let residual=observed.sub(reopened);
            if !residual.defined||residual.low< -limits[slot]||residual.high>limits[slot]{
                return Err("E_EVIDENCE: actual geometrically observed opening differs from independent hydraulic water and tracer transfer".into());
            }
            self.error[slot]=self.error[slot].max(residual.low.abs().max(residual.high.abs()));
            self.absolute[slot]=self.absolute[slot].add(e(flux[k].abs()).mul(scale).max(e(0.)));
            if !self.absolute[slot].defined{return Err("E_NUMERIC: actual cumulative lateral discharge".into());}
        }
        self.count=self.count.checked_add(1).ok_or("E_LIMIT: verified actual lateral face-substep population")?;
        Ok(())
    }
    fn receipt(self,barriers:&BarrierMap)->Option<Value>{
        if self.count==0{return None;}
        let faces=barriers.values().filter_map(|barrier|barrier.bypass.map(|shape|json!({
            "axis":barrier.axis,"lowerCell":barrier.lower,"originalBlockedLateralMetres":shape.blocked,
            "fullFaceWidthMetres":shape.face_width,"stationaryWallHeightMetres":[barrier.bottom,barrier.top],
            "measuredOpenFraction":shape.open()}))).collect::<Vec<_>>();
        Some(json!({"schema":BYPASS,"faces":faces,"verifiedFaceSubsteps":self.count,"maximumTransferResidualCubicMetres":self.error,
            "absoluteSharedTransferCubicMetres":self.absolute.map(|r|[r.low,r.high]),
            "scope":"original stationary blocked width and complementary lateral aperture; no sub-cell jet or mixed overtopping claim"}))
    }
}
fn root(parent:&mut [usize],mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    while parent[i]!=i{
        b.charge(16,c)?;
        parent[i]=parent[parent[i]];i=parent[i];
    }Ok(i)
}
impl HydraulicLedger{
    fn observe(&mut self,water:&[Cell],updated:&[Cell],bed:&[f64],barriers:&BarrierMap,
        xflux:&[[Cell;2]],zflux:&[[Cell;2]],rows:usize,columns:usize,wrapped:bool,
        dt:f64,spacing:[f64;2],area:f64,gravity:f64,limits:[f64;2],openings:&HullOpenings,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        use interval::Range;
        let n=rows.checked_mul(columns).ok_or("E_LIMIT: hydraulic cell incidence")?;
        if water.len()!=n||updated.len()!=n||bed.len()!=n||rows<2||columns<2||
            xflux.len()!=rows*(columns+1)||zflux.len()!=(rows+1)*columns{
            return Err("E_BINDING: actual finite-volume hydraulic topology incidence".into());
        }
        let (groups,closed,wettings,dryings,partition,cell_error)=b.with_live_scope(|b|->Result<_>{
            b.reserve(bytes(n,160)?)?;
            let mut parent=(0..n).collect::<Vec<_>>();let mut rank=vec![0usize;n];
            let mut closed=0usize;
            {
                let mut edge=|axis:usize,a:usize,z:usize,solid:Option<&Barrier>,flux:[Cell;2],b:&mut Budget|->Result<()>{
                    b.charge(224,c)?;
                    if flux[0][0]!=flux[1][0]||flux[0][2]!=flux[1][2]{
                        return Err("E_EVIDENCE: actual shared grid face does not conserve liquid and tracer".into());
                    }
                    let mut crown=bed[a].max(bed[z]);
                    // A measured lateral aperture transmits below the wall top; only
                    // a full-width crest raises the hydraulic opening datum.
                    if let Some(wall)=solid.filter(|wall|wall.bypass.is_none()){crown=crown.max(wall.top);}
                    let joint=openings.get(&(axis,a)).copied().map(|plan|plan.applied(solid.copied())).transpose()?;
                    if let Some((wall,shape))=solid.and_then(|wall|wall.bypass.map(|shape|(wall,shape))){
                        self.bypass.observe(water[a],water[z],[bed[a],bed[z]],wall.axis,
                            joint.map_or_else(||shape.directed(),|open|Range::exact(open.low)),
                            shape.face_width,flux[0],gravity,dt,limits,b,c)?;
                    }
                    if let Some(open)=joint{
                        if solid.is_some(){
                            self.composed_hull_baffle=self.composed_hull_baffle.checked_add(1)
                                .ok_or("E_LIMIT: actual combined hull and baffle face-substep extent")?;
                        }
                        self.minimum_hull_opening=self.minimum_hull_opening.min(open.low);
                        self.maximum_hull_opening_enclosure=self.maximum_hull_opening_enclosure.max(open.high-open.low);
                        self.hull_apertures.observe(water[a],water[z],[bed[a],bed[z]],axis,Range::exact(open.low),
                            spacing[1-axis],flux[0],gravity,dt,limits,b,c)?;
                    }
                    let blocked=joint.is_some_and(|open|open.low==0.)||
                        solid.is_some_and(|wall|!wall.allows_overflow&&wall.bypass.is_none())||
                        !head_above(bed[a],water[a][0],crown)?&&!head_above(bed[z],water[z][0],crown)?;
                    if blocked{
                        if flux.iter().any(|side|side[0]!=0.||side[2]!=0.){
                            return Err("E_EVIDENCE: actual closed hydraulic face transported water or tracer".into());
                        }
                        closed+=1;
                    }else{
                        let mut p=root(&mut parent,a,b,c)?;let mut q=root(&mut parent,z,b,c)?;
                        if p!=q{
                            if rank[p]<rank[q]{std::mem::swap(&mut p,&mut q);}
                            parent[q]=p;if rank[p]==rank[q]{rank[p]+=1;}
                        }
                    }Ok(())
                };
                for row in 0..rows{
                    let start=row*columns;let face_start=row*(columns+1);
                    for i in 1..columns{
                        let a=start+i-1;edge(0,a,a+1,barriers.get(&(0,a)),xflux[face_start+i],b)?;
                    }
                    if wrapped{
                        if xflux[face_start]!=xflux[face_start+columns]{return Err("E_BINDING: one actual periodic x-face flux".into());}
                        edge(0,start+columns-1,start,None,xflux[face_start],b)?;
                    }else{
                        for side in [xflux[face_start],xflux[face_start+columns]]{
                            b.charge(48,c)?;
                            if side.iter().any(|f|f[0]!=0.||f[2]!=0.){return Err("E_EVIDENCE: reflecting x boundary transported liquid or tracer".into());}
                        }
                    }
                }
                for col in 0..columns{
                    for row in 1..rows{
                        let z=row*columns+col;let a=z-columns;
                        edge(1,a,z,barriers.get(&(1,a)),zflux[z],b)?;
                    }
                    if wrapped{
                        if zflux[col]!=zflux[rows*columns+col]{return Err("E_BINDING: one actual periodic z-face flux".into());}
                        edge(1,(rows-1)*columns+col,col,None,zflux[col],b)?;
                    }else{
                        for side in [zflux[col],zflux[rows*columns+col]]{
                            b.charge(48,c)?;
                            if side.iter().any(|f|f[0]!=0.||f[2]!=0.){return Err("E_EVIDENCE: reflecting z boundary transported liquid or tracer".into());}
                        }
                    }
                }
            }
            let mut labels=Vec::with_capacity(n);let mut groups=0usize;
            for i in 0..n{
                let p=root(&mut parent,i,b,c)?;labels.push(p);
                if p==i{groups+=1;}
            }
            let mut initial=vec![[Range::exact(0.);2];n];let mut terminal=initial.clone();
            separate_totals(water,&labels,&mut initial,area,b,c)?;
            separate_totals(updated,&labels,&mut terminal,area,b,c)?;
            let mut partition=[0f64;2];let mut cell_error=[0f64;2];let mut wettings=0usize;let mut dryings=0usize;
            for at in 0..n{
                b.charge(240,c)?;
                if labels[at]==at{
                    let e=check_conserved(initial[at],terminal[at],limits)?;
                    for k in 0..2{partition[k]=partition[k].max(e[k]);}
                }
                let row=at/columns;let col=at%columns;let x=row*(columns+1)+col;
                let incoming=[xflux[x][1],xflux[x+1][0].map(|v|-v),zflux[at][1],zflux[at+columns][0].map(|v|-v)];
                for (slot,k) in [0usize,2].into_iter().enumerate(){
                    let dx=Range::exact(dt/spacing[0]);let dz=Range::exact(dt/spacing[1]);
                    let expected=Range::exact(water[at][k])
                        .add(dx.mul(Range::exact(incoming[0][k]).add(Range::exact(incoming[1][k]))))
                        .add(dz.mul(Range::exact(incoming[2][k]).add(Range::exact(incoming[3][k]))));
                    let e=Range::exact(updated[at][k]).sub(expected).mul(Range::exact(area));
                    if !e.defined||e.low< -limits[slot]||e.high>limits[slot]{
                        return Err("E_EVIDENCE: actual local hydraulic cell volume or tracer update exceeds independent flux budget".into());
                    }
                    cell_error[slot]=cell_error[slot].max(e.low.abs().max(e.high.abs()));
                }
                if water[at][0]==0.&&updated[at][0]>0.{
                    if incoming.iter().all(|face|face[0]<=0.){
                        return Err("E_EVIDENCE: dry cell rewetted without actual incoming water flux".into());
                    }
                    wettings+=1;
                }
                if water[at][0]>0.&&updated[at][0]==0.{dryings+=1;}
            }
            Ok((groups,closed,wettings,dryings,partition,cell_error))
        })?;
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: actual hydraulic substeps")?;
        self.maximum_components=self.maximum_components.max(groups);self.maximum_closed=self.maximum_closed.max(closed);
        self.wettings=self.wettings.checked_add(wettings).ok_or("E_LIMIT: actual hydraulic wettings")?;
        self.dryings=self.dryings.checked_add(dryings).ok_or("E_LIMIT: actual hydraulic dryings")?;
        for k in 0..2{self.maximum_partition[k]=self.maximum_partition[k].max(partition[k]);self.maximum_cell[k]=self.maximum_cell[k].max(cell_error[k]);}
        Ok(())
    }
    fn receipt(self,barriers:&BarrierMap,hull_apertures_enabled:bool)->Value{
        let aperture=if hull_apertures_enabled{Some(json!({"schema":HULL_APERTURE,"observedSubsteps":self.steps,
            "clippedFaceSubsteps":self.hull_apertures.count,"minimumAppliedOpenFraction":self.minimum_hull_opening,
            "disjointStationaryBaffleFaceSubsteps":self.composed_hull_baffle,
            "maximumOpeningFractionEnclosureWidth":self.maximum_hull_opening_enclosure,
            "absoluteWaterAndTracerTransferCubicMetres":self.hull_apertures.absolute.map(|r|[r.low,r.high]),
            "maximumWaterAndTracerResidualCubicMetres":self.hull_apertures.error,
            "scope":HULL_APERTURE_SCOPE}))}else{None};
        json!({"schema":"asterion.native-grid-hydraulic-topology-observation/1",
            "scope":"published actual finite-volume face-time substeps, including dry cells; no continuous wet-front or moving-solid sweep claim",
            "observedSubsteps":self.steps,"maximumHydraulicComponents":self.maximum_components,
            "maximumClosedInternalFaces":self.maximum_closed,"observedCellWettings":self.wettings,"observedCellDryings":self.dryings,
            "maximumComponentVolumeAndTracerResidualCubicMetres":self.maximum_partition,
            "maximumCellFluxResidualCubicMetres":self.maximum_cell,
            "stationaryLateralBypass":self.bypass.receipt(barriers),"movingHullTransportApertures":aperture})
    }
}
pub(super) fn merge_hydraulic(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!="asterion.native-grid-hydraulic-topology-observation/1"||before["schema"]!=after["schema"]||before["scope"]!=after["scope"]{
        return Err("E_BINDING: resumed actual hydraulic topology observation domain changed".into());
    }
    for key in ["observedSubsteps","observedCellWettings","observedCellDryings"]{
        let a=before[key].as_u64().ok_or("E_BINDING: actual hydraulic observation count")?;
        let z=after[key].as_u64().ok_or("E_BINDING: actual hydraulic observation count")?;
        before[key]=json!(a.checked_add(z).ok_or("E_LIMIT: aggregate actual hydraulic observation count")?);
    }
    for key in ["maximumHydraulicComponents","maximumClosedInternalFaces"]{
        // Zero closed faces is legitimate; do not require a positive count.
        let a=before[key].as_u64().ok_or("E_BINDING: actual hydraulic count")?;
        let z=after[key].as_u64().ok_or("E_BINDING: actual hydraulic count")?;
        before[key]=json!(a.max(z));
    }
    for key in ["maximumComponentVolumeAndTracerResidualCubicMetres","maximumCellFluxResidualCubicMetres"]{
        for k in 0..2{before[key][k]=json!(real(&before[key][k])?.max(real(&after[key][k])?));}
    }
    let old=&mut before["stationaryLateralBypass"];let next=&after["stationaryLateralBypass"];
    if !old.is_null()||!next.is_null(){
        if old["schema"]!=BYPASS||next["schema"]!=BYPASS||old["faces"]!=next["faces"]||old["scope"]!=next["scope"]{
            return Err("E_BINDING: recovered original lateral aperture geometry differs from the actual resumed native face".into());
        }
        let count=size(&old["verifiedFaceSubsteps"])?.checked_add(size(&next["verifiedFaceSubsteps"])?)
            .ok_or("E_LIMIT: recovered complete lateral opening observations")?;
        old["verifiedFaceSubsteps"]=json!(count);
        for i in 0..2{
            use interval::Range;
            let read=|x:&Value|->Result<Range>{
                let r=Range::interval(real(&x[i][0])?,real(&x[i][1])?);
                if !r.defined||r.low<0.{return Err("E_EVIDENCE: recovered actual lateral water/tracer transfer interval".into());}
                Ok(r)
            };
            let before=read(&old["absoluteSharedTransferCubicMetres"])?;
            let after=read(&next["absoluteSharedTransferCubicMetres"])?;
            let total=before.add(after);
            if !total.defined{return Err("E_EVIDENCE: recovered cumulative lateral aperture transfer".into());}
            old["absoluteSharedTransferCubicMetres"][i]=json!([total.low,total.high]);
            let error=real(&old["maximumTransferResidualCubicMetres"][i])?.max(real(&next["maximumTransferResidualCubicMetres"][i])?);
            old["maximumTransferResidualCubicMetres"][i]=json!(error);
        }
    }
    let old=&mut before["movingHullTransportApertures"];let next=&after["movingHullTransportApertures"];
    if !old.is_null()||!next.is_null(){
        if old["schema"]!=HULL_APERTURE||next["schema"]!=HULL_APERTURE||old["scope"]!=next["scope"]{
            return Err("E_BINDING: unchanged original moving hull aperture proof scope after resumption".into());
        }
        for k in ["observedSubsteps","clippedFaceSubsteps"]{
            let sum=size(&old[k])?.checked_add(size(&next[k])?).ok_or("E_LIMIT: resumed moving hull aperture counts")?;
            old[k]=json!(sum);
        }
        let combined="disjointStationaryBaffleFaceSubsteps";
        let count=old.get(combined).map(size).transpose()?.unwrap_or(0).checked_add(
            next.get(combined).map(size).transpose()?.unwrap_or(0)).ok_or("E_LIMIT: resumed combined hull/baffle substeps")?;
        if count>size(&old["clippedFaceSubsteps"])?{return Err("E_BINDING: resumed combined hydraulic faces exceed actual rigid clips".into());}
        old[combined]=json!(count);
        let key="maximumOpeningFractionEnclosureWidth";
        old[key]=json!(real(&old[key])?.max(real(&next[key])?));
        let key="minimumAppliedOpenFraction";
        old[key]=json!(real(&old[key])?.min(real(&next[key])?));
        for axis in 0..2{
            let key="maximumWaterAndTracerResidualCubicMetres";
            old[key][axis]=json!(real(&old[key][axis])?.max(real(&next[key][axis])?));
            let key="absoluteWaterAndTracerTransferCubicMetres";
            let parse=|v:&Value|->Result<interval::Range>{Ok(interval::Range::interval(real(&v[key][axis][0])?,real(&v[key][axis][1])?))};
            let total=parse(old)?.add(parse(next)?);
            if !total.defined||total.low<0.{return Err("E_EVIDENCE: actual nonnegative resumed moving hull water/tracer flux".into());}
            old[key][axis]=json!([total.low,total.high]);
        }
    }
    Ok(())
}
pub(super) fn bind_hull_apertures(config:&Value,receipt:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let hull=&config["immersedPlanarSolid"];
    let wanted=!hull["spatialRigidResponse"]["freeSurface"].is_null();
    let a=&receipt["movingHullTransportApertures"];
    if !wanted{return if a.is_null(){Ok(())}else{Err("E_BINDING: no signed original moving hull aperture route".into())};}
    // These are originally admitted *shared* faces, not two potential
    // faces per wet cell. Rebuild the signed cell rectangle and exclude
    // outer edges, row wrapping and a forged missing interior source cell.
    let cells=array(&hull["cells"])?;
    let columns=size(&config["grid"]["columns"])?;
    let rows=size(&config["grid"]["rows"])?;
    if columns<2||rows<2{return Err("E_BINDING: original moving hull aperture grid extent".into());}
    let first=size(cells.first().ok_or("E_BINDING: original moving hull aperture rectangle")?)?;
    let last=size(cells.last().ok_or("E_BINDING: original moving hull aperture rectangle")?)?;
    let [x0,z0]=[first%columns,first/columns];let [x1,z1]=[last%columns,last/columns];
    if x1<x0||z1<z0||z1>=rows{return Err("E_BINDING: original moving hull aperture rectangle".into());}
    let [width,height]=[x1-x0+1,z1-z0+1];
    if width.checked_mul(height)!=Some(cells.len()){
        return Err("E_BINDING: complete original moving hull aperture rectangle".into());
    }
    for (i,key) in cells.iter().enumerate(){
        b.charge(48,c)?;
        let row=z0+i/width;let col=x0+i%width;
        let expected=row.checked_mul(columns).and_then(|x|x.checked_add(col))
            .ok_or("E_LIMIT: original moving hull aperture cell identity")?;
        if size(key)?!=expected{return Err("E_BINDING: actual original moving hull aperture cell missing or substituted".into());}
    }
    let limit=(width-1).checked_mul(height).and_then(|across|{
        (height-1).checked_mul(width).and_then(|along|across.checked_add(along))
    }).and_then(|shared|shared.checked_mul(steps))
        .ok_or("E_LIMIT: actual retained moving hull face-substep population")?;
    let actual=size(&a["clippedFaceSubsteps"])?;
    let combined=a.get("disjointStationaryBaffleFaceSubsteps").map(size).transpose()?.unwrap_or(0);
    if combined!=0{
        let mut viable=0usize;
        if let Some(faces)=config["grid"]["stationaryBaffles"].as_array(){
            for row in faces{
                b.charge(32,c)?;
                if row["allowLateralBypass"]!=true{continue;}
                let axis=size(&row["axis"])?;let cell=size(&row["lowerCell"])?;
                let [x,z]=[cell%columns,cell/columns];
                if x0<=x&&x<=x1&&z0<=z&&z<=z1&&(axis==0&&x<x1||axis==1&&z<z1){
                    viable=viable.checked_add(1).ok_or("E_LIMIT: original baffles shared with the actual hull rectangle")?;
                }
            }
        }
        if combined>actual||!viable.checked_mul(steps).is_some_and(|bound|combined<=bound){
            return Err("E_BINDING: recovered combined aperture count exceeds original shared hull and baffle face support".into());
        }
    }
    let open=real(&a["minimumAppliedOpenFraction"])?;
    let uncertainty=real(&a["maximumOpeningFractionEnclosureWidth"])?;
    if a["schema"]!=HULL_APERTURE||a["scope"]!=HULL_APERTURE_SCOPE||size(&a["observedSubsteps"])?!=steps||actual>limit||
        !(0. ..=1.).contains(&open)||!(0. ..=1.).contains(&uncertainty)||
        (actual==0&&(open!=1.||uncertainty!=0.)){
        return Err("E_BINDING: original hull aperture coverage or validated range changed across recovery".into());
    }
    for (i,k) in ["maximumVolumeResidualCubicMetres","maximumTracerResidualCubicMetres"].into_iter().enumerate(){
        let error=real(&a["maximumWaterAndTracerResidualCubicMetres"][i])?;
        let lower=real(&a["absoluteWaterAndTracerTransferCubicMetres"][i][0])?;
        let upper=real(&a["absoluteWaterAndTracerTransferCubicMetres"][i][1])?;
        if lower<0.||upper<lower||error<0.||error>real(&config[k])?||
            (actual==0&&(error!=0.||lower!=0.||upper!=0.)){
            return Err("E_EVIDENCE: signed original moving hull aperture ledger exceeds its physical transport bound".into());
        }
    }
    Ok(())
}
pub(super) fn bind_lateral_hydraulic(config:&Value,receipt:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut original=std::collections::BTreeSet::new();
    if let Some(faces)=config["grid"]["stationaryBaffles"].as_array(){
        for row in faces{
            b.charge(40,c)?;
            if row["allowLateralBypass"]==true{
                b.reserve(96)?;
                original.insert((size(&row["axis"])?,size(&row["lowerCell"])?));
            }
        }
    }
    let evidence=&receipt["stationaryLateralBypass"];
    if original.is_empty(){
        return if evidence.is_null(){Ok(())}else{Err("E_BINDING: unexpected native lateral bypass evidence".into())};
    }
    let rows=array(&evidence["faces"])?;
    let count=rows.len().checked_mul(steps).ok_or("E_LIMIT: exact original lateral face-substeps")?;
    if evidence["schema"]!=BYPASS||rows.len()!=original.len()||size(&evidence["verifiedFaceSubsteps"])?!=count{
        return Err("E_BINDING: complete recovered original lateral obstacle observations".into());
    }
    for v in rows{
        b.charge(120,c)?;
        if !original.remove(&(size(&v["axis"])?,size(&v["lowerCell"])?)){
            return Err("E_BINDING: recovered lateral face is not in the signed source".into());
        }
        let blocked=[real(&v["originalBlockedLateralMetres"][0])?,real(&v["originalBlockedLateralMetres"][1])?];
        let shape=Lateral{blocked,face_width:real(&v["fullFaceWidthMetres"])?,exact_plane:None};
        if shape.face_width<=0.||blocked[0]>=blocked[1]||real(&v["measuredOpenFraction"])?!=shape.open()||
            !(0.<shape.open()&&shape.open()<1.){
            return Err("E_BINDING: recovered lateral aperture geometry and measured opening disagree".into());
        }
    }
    for (i,k) in ["maximumVolumeResidualCubicMetres","maximumTracerResidualCubicMetres"].into_iter().enumerate(){
        let lower=real(&evidence["absoluteSharedTransferCubicMetres"][i][0])?;
        let upper=real(&evidence["absoluteSharedTransferCubicMetres"][i][1])?;
        let residual=real(&evidence["maximumTransferResidualCubicMetres"][i])?;
        if lower<0.||upper<lower||residual<0.||residual>real(&config[k])?{
            return Err("E_EVIDENCE: recovered native lateral transport is outside signed numerical evidence bounds".into());
        }
    }
    Ok(())
}

#[cfg(test)]
pub(super) fn solve(program:&Value,config:&Value,clock:&[Value],bed:&[f64],periodic:bool,baffles:&BarrierMap,crests:Option<&crest::Crests<'_>>,reference:Option<&Value>,b:&mut Budget,c:&AtomicBool)
    ->Result<(Value,Vec<Value>,Value)>{
    solve_with_trial(program,config,clock,bed,periodic,baffles,crests,reference,false,None,None,None,None,None,1,b,c)
}
pub(super) fn solve_with_trial(program:&Value,config:&Value,clock:&[Value],bed:&[f64],periodic:bool,baffles:&BarrierMap,crests:Option<&crest::Crests<'_>>,reference:Option<&Value>,
    one_trial:bool,forcing:Option<&[drive::Schedule]>,particle:Option<&particle::Plan<'_>>,fleet:Option<&fleet::Fleet<'_>>,planar:Option<&planar::Hull<'_>>,bottom:Option<&bottom::Plan>,vertical_axis:usize,
    b:&mut Budget,c:&AtomicBool)->Result<(Value,Vec<Value>,Value)>{
    let grid=&config["grid"];
    if grid["schema"]!="asterion.native-conserved-shallow-liquid-rectangular-grid/1"||
        grid.as_object().is_none_or(|v|v.len()!=(if v.contains_key("stationaryBaffles"){6}else{5}))||
        grid.get("stationaryBaffles").is_some()==baffles.is_empty(){
        return Err("E_SCOPE: actual native rectangular liquid grid scope".into());
    }
    let columns=size(&grid["columns"])?;let rows=size(&grid["rows"])?;
    let n=columns.checked_mul(rows).filter(|_|rows>=2&&columns>=2).ok_or("E_LIMIT: complete rectangular liquid cell domain")?;
    if n!=bed.len()||n>size(&program["fluid"]["maximumCells"])?{
        return Err("E_BINDING: actual rectangular liquid grid and bed extents".into());
    }
    let values=config["initialState"].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: actual grid liquid start state incidence")?;
    let cross=grid["accelerationAcrossMetresPerSecondSquared"].as_array().filter(|v|v.len()+1==clock.len())
        .ok_or("E_CLOCK: actual transverse fluid forcing follows the native clip clock")?;
    let dx=real(&config["cellLengthMetres"])?;let dz=real(&config["channelWidthMetres"])?/rows as f64;
    let area=dx*dz;let gravity=real(&config["gravityMetresPerSecondSquared"])?;
    let admitted_depth=real(&config["minimumDepthMetres"])?;
    let floor=if config["allowDryCells"]==true{0.}else{admitted_depth};
    let drag=real(&config["linearDragPerSecond"])?;
    let cfl=real(&config["courantLimit"])?;
    let conservation=[real(&config["maximumVolumeResidualCubicMetres"])?,real(&config["maximumTracerResidualCubicMetres"])?];
    let tolerance=[real(&config["maximumPeriodicDepthDifferenceMetres"])?,real(&config["maximumPeriodicDischargeDifference"])?,
        real(&config["maximumPeriodicDyeDifference"])?,real(&config["maximumPeriodicDischargeDifference"])?];
    let wrapped=config["boundary"]=="periodic";
    let max_steps=size(&program["fluid"]["maximumSubsteps"])?;
    let warm=config.get("maximumWarmCycles").map(size).transpose()?.unwrap_or(0);
    if clock.len().saturating_sub(1)>max_steps||
        !wrapped&&config["boundary"]!="reflecting"||dx<=0.||dz<=0.||area<=0.||!area.is_finite()||
        gravity<=0.||admitted_depth<=0.||drag<0.||!(0.<cfl&&cfl<=0.45)||conservation.iter().chain(&tolerance).any(|v|*v<=0.)||max_steps==0||
        !periodic&&warm!=0{
        return Err("E_SCOPE: admitted conservative rectangular liquid numerics".into());
    }
    b.reserve(bytes(n,1024)?.checked_add(8192).ok_or("E_LIMIT: simultaneously retained actual liquid grid fluxes")?)?;
    let mut entry=values.iter().map(cell).collect::<Result<Vec<_>>>()?;
    let reference_values=if let Some(source)=reference{
        b.reserve(bytes(n,64)?)?;
        Some(source.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: original staged liquid grid extent")?
            .iter().map(cell).collect::<Result<Vec<_>>>()?)
    }else{None};
    let reference=reference_values.as_deref().unwrap_or(&entry);
    let original=totals(reference,area,b,c)?;
    let (partitions,groups)=compartments(rows,columns,wrapped,baffles,b,c)?;
    let admitted_crests=baffles.values().filter(|v|v.allows_overflow).count();
    let hull_apertures_enabled=planar.is_some_and(planar::Hull::has_rigid_transport_apertures);
    let lateral_bypasses=baffles.values().filter(|v|v.bypass.is_some()).count();
    b.reserve(bytes(lateral_bypasses,640)?)?;
    let moving_crests=crests.map_or(0,crest::Crests::count);
    let stationary=baffles.len().checked_sub(moving_crests).ok_or("E_BINDING: actual fixed and moving crest count")?;
    b.reserve(bytes(groups,128)?)?;
    let mut partition_original=vec![[interval::Range::exact(0.);2];groups];
    let mut partition_updated=partition_original.clone();
    separate_totals(reference,&partitions,&mut partition_original,area,b,c)?;
    let mut total_steps=0usize;let mut cycles=0usize;let mut run=RunEvidence::default();
    let horizontal=columns.checked_add(1).and_then(|v|v.checked_mul(rows)).ok_or("E_LIMIT: actual grid horizontal face count")?;
    let vertical=rows.checked_add(1).and_then(|v|v.checked_mul(columns)).ok_or("E_LIMIT: actual grid vertical face count")?;
    let mut xflux=vec![[[0.;4];2];horizontal];let mut zflux=vec![[[0.;4];2];vertical];
    let mut updated=vec![[0.;4];n];
    let energy_policy=energy::Policy::read(config,bed,gravity,area)?;
    let mut changed_baffles=if crests.is_some_and(|scope|!scope.is_empty()){
        b.reserve(bytes(baffles.len(),224)?)?;Some(baffles.clone())
    }else{None};
    loop{
        let before=total_steps;
        let (final_state,frames,residual,seam,reaction,crest_reaction,crest_transport,partition_residual,
            energy,momentum,maximum_crest_sweep,tracer_balance,fleet_balance,planar_balance,bottom_balance,hydraulic)=b.with_live_scope(|b|->Result<_>{
            b.reserve(bytes(n,64)?)?;
            let mut water=entry.clone();
            let mut frames=Vec::new();
            let mut residual=[0f64;2];
            let mut energy=energy_policy.map(energy::Policy::ledger);
            let mut momentum=momentum::Ledger::read(config,2)?;
            let mut passive_momentum=particle_momentum::Spec::read(config,program)?.map(particle_momentum::Ledger::new);
            let mut reaction=[interval::Range::exact(0.);2];
            let mut crest_reaction=[interval::Range::exact(0.);2];
            let mut crest_transport=[[interval::Range::exact(0.);2];2];
            let mut partition_residual=[0f64;2];
            let mut maximum_crest_sweep=0f64;let mut hydraulic=HydraulicLedger{minimum_hull_opening:1.,..Default::default()};
            let mut tracer_state=particle.map(|plan|plan.entry);
            let mut cross_ledger=particle::cross::Ledger::new();
            let mut rotor_ledger=particle::rotor::Ledger::new();
            let mut planar_phase=planar.map(|p|p.entry);
            let planar_wave_factor=planar.map(|p|p.free_surface_wave_factor(b,c)).transpose()?.unwrap_or(1.);
            let mut planar_ledger=planar::Ledger::new();

            let mut fleet_work=if let Some(plan)=fleet{
                b.reserve(bytes(plan.plans.len(),4096)?)?;
                Some((plan.entry(),vec![particle::cross::Ledger::new();plan.plans.len()]))
            }else{None};

            if particle.is_some_and(|p|p.cross.is_some())&&(bottom.is_some()||periodic){
                return Err("E_BINDING: prescribed immersed lane cannot consume a second moving boundary or a periodic seam".into());
            }
            let mut observed_partial_support=0usize;
            let mut bottom_state=bottom.map(bottom::Plan::entry);let mut bottom_ledger=bottom::Ledger::new();
            b.reserve(bytes(n,24)?)?;
            let mut tracer_impulse=interval::Range::exact(0.);let mut tracer_energy=interval::Range::exact(0.);
            if moving_crests>0&&momentum.is_none(){
                return Err("E_EVIDENCE: actual moving crest needs independent signed liquid momentum verification".into());
            }
            if lateral_bypasses>0&&momentum.is_none(){
                return Err("E_EVIDENCE: original lateral obstacle requires signed independent liquid momentum verification".into());
            }
            b.reserve(bytes(moving_crests,32)?)?;
            let mut imposed_face_impulse=vec![interval::Range::exact(0.);moving_crests];
            for (i,times) in clock.windows(2).enumerate(){
                imposed_face_impulse.fill(interval::Range::exact(0.));
                let (start,duration)=cycle::clock_projection(&times[0],&times[1])?;
                let ax=real(config["accelerationMetresPerSecondSquared"].get(i).ok_or("E_CLOCK: actual longitudinal liquid acceleration")?)?;
                let az=real(&cross[i])?;
                let affine=forcing.and_then(|rows|rows.get(i)).filter(|row|row.time_varying());
                let force_cap=affine.map_or([ax.abs(),az.abs()],|row|row.peak);
                let driven_step=crests.map(|scope|scope.substep_bound(i,duration,b,c)).transpose()?.unwrap_or(duration);
                let mut elapsed=0.;
                let mut rotor_holds=Vec::new();let mut spatial_holds=Vec::new();
                while elapsed<duration{
                    if total_steps==max_steps{return Err("E_LIMIT: actual bounded rectangular liquid substep work".into());}
                    total_steps+=1;
                    let mut speed=[0f64;2];
                    for &q in &water{
                        b.charge(128,c)?;
                        for k in 0..2{speed[k]=speed[k].max(primitive(axis(q,k),gravity,floor)?.1);}
                    }
                    // A reciprocal half-kick is a convex velocity relaxation.
                    // A fluid row may accelerate up to the admitted hull speed
                    // before flux evaluation; bound that increase in the CFL.
                    if let Some(plan)=particle{
                        if let Some(route)=plan.cross.as_ref().filter(|r|r.dynamic()){
                            speed[plan.lane]+=route.speed_limit();
                        }
                    }
                    let remaining=duration-elapsed;
                    let fleet_step=if let Some(plan)=fleet{
                        let (step,capped)=plan.clock_and_speeds(remaining,b,c)?;
                        for axis in 0..2{speed[axis]+=capped[axis];}
                        step
                    }else{remaining};
                    let planar_step=if let Some(hull)=planar{
                        let (dt,speed_bound)=hull.step(remaining);
                        speed[0]+=speed_bound;speed[1]+=speed_bound;dt
                    }else{remaining};
                    // A hull excludes part of the column's storage area.
                    // Ordinary shallow-water wave speed alone is not a
                    // conservative upper clock bound at the wet transition.
                    let rate=(speed[0]*planar_wave_factor+force_cap[0]*remaining)/dx
                        +(speed[1]*planar_wave_factor+force_cap[1]*remaining)/dz;
                    let particle_step=match (particle,tracer_state){
                        (Some(plan),Some(previous))=>plan.tracer_substep_bound(previous,
                            speed[plan.lane]+force_cap[plan.lane]*remaining,remaining),
                        _=>remaining,
                    };
                    let bottom_step=match (bottom,&bottom_state){(Some(p),Some(s))=>p.substep(s,&water,gravity,remaining,b,c)?,_=>remaining};
                    let dt=(cfl/rate).min(remaining).min(driven_step).min(particle_step).min(bottom_step).min(fleet_step).min(planar_step);
                    if !dt.is_finite()||dt<=0.||elapsed+dt<=elapsed{return Err("E_NUMERIC: actual shared two-axis CFL clock".into());}
                    // The particle is stationary through each split bed
                    // update. Prove the pre-bed limit; during each linear bed
                    // sweep both head and occupied floor are monotone in the
                    // panel offset for a fixed liquid volume.
                    if let (Some(p),Some(s),Some(t),Some(pose))=(bottom,&bottom_state,particle,tracer_state){
                        let at=interval::Range::exact(pose.displacement);
                        for &cell in t.support_cells(){
                            b.charge(13,c)?;
                            if !p.particle_occupies_partial_cell(t,cell,at)?{continue;}
                            let depth=water.get(cell).ok_or("E_BINDING: original tracer-support cell")?[0];
                            if let Some((head,floor))=p.particle_clearance(s,t,cell,depth,at,b,c)?{
                                t.verify_clearance(head,floor,vertical_axis)?;
                            }
                        }
                    }
                    let passive_entry=if passive_momentum.is_some(){
                        Some((particle_momentum::discharges(&water,b,c)?,tracer_state
                            .ok_or("E_BINDING: original combined passive water/body entry")?.velocity))
                    }else{None};
                    let actual_beds=if let (Some(p),Some(s))=(bottom,bottom_state.as_mut()){
                        p.half(s,&water,gravity,dt*0.5,&mut bottom_ledger,b,c)?;Some(p.beds_for(s,|cell|Ok(water[cell][0]))?)
                    }else{None};
                    let original_bed=bed;
                    let cross_authority=particle.and_then(|p|p.cross.as_ref().map(|route|(p,route)));
                    let middle=if let Some((p,route))=cross_authority{
                        let previous=tracer_state.ok_or("E_BINDING: actual native cross-column entry state")?;
                        if route.dynamic(){
                            let half=0.5*dt;
                            // Old and new transport states remain separately
                            // observed; no drag appears in an inviscid flux
                            // or in the hydraulic water/tracer mass ledger.
                            let kicked=if p.has_drag(){p.cross_kick(previous,&mut water,half,false,&mut cross_ledger,b,c)?}else{previous};
                            if route.hydrostatic(){
                                let (mid,effective)=p.cross_hydrostatic(kicked,&water,original_bed,gravity,half,&mut cross_ledger,b,c)?;
                                Some((mid,None,effective))
                            }else{
                                let mid=route.drift(kicked,half)?;
                                let end=route.drift(mid,half)?;
                                let effective=p.cross_pressure(previous,mid,&water,original_bed,gravity,&mut cross_ledger,b,c)?;
                                Some((mid,Some(end),effective))
                            }
                        }else{
                            let mid=route.state_at(start+(elapsed+0.5*dt))?;
                            let end=if dt==remaining{route.key_state(&times[1])?}else{route.state_at(start+(elapsed+dt))?};
                            let effective=p.cross_pressure(previous,mid,&water,original_bed,gravity,&mut cross_ledger,b,c)?;
                            Some((mid,Some(end),effective))
                        }
                    }else{None};
                    let fleet_middle=if let (Some(plan),Some((states,ledgers)))=(fleet,fleet_work.as_mut()){
                        plan.half(states,ledgers,&mut water,original_bed,gravity,dt*0.5,false,true,b,c)?
                    }else{None};
                    let planar_middle=if let (Some(hull),Some(previous))=(planar,planar_phase){
                        let (next,effective)=hull.half(previous,&mut water,original_bed,gravity,dt*0.5,false,&mut planar_ledger,b,c)?;
                        if hull.has_spatial_rigid(){
                            spatial_holds.try_reserve(2)?;
                            spatial_holds.push(hull.spatial_replay_hold(previous,next,[elapsed,elapsed+dt*0.5],dt*0.5,b,c)?);
                        }
                        planar_phase=Some(next);
                        Some(effective.ok_or("E_BINDING: actual original planar hull transport occupancy missing")?)
                    }else{None};
                    let bed=middle.as_ref().map(|(_,_,heights)|heights.as_slice()).or(fleet_middle.as_deref()).or(planar_middle.as_deref())
                        .or(actual_beds.as_deref()).unwrap_or(original_bed);
                    let apertures=if let (Some(hull),Some(phase))=(planar,planar_phase){
                        b.with_live_scope(|b|hull.transport_face_openings(phase,&water,original_bed,baffles,b,c))?
                    }else{Default::default()};
                    let aperture_memory=bytes(apertures.len(),160)?;
                    b.reserve(aperture_memory)?;
                    let active_baffles=if let (Some(scope),Some(sample))=(crests,changed_baffles.as_mut()){
                        let source_end=if dt==remaining{duration}else{elapsed+dt};
                        let amount=scope.sample(i,[elapsed/duration,(source_end/duration).min(1.)],sample,b,c)?;
                        maximum_crest_sweep=maximum_crest_sweep.max(amount);
                        &*sample
                    }else{baffles};
                    for row in 0..rows{
                        let begin=row*columns;let right=begin+columns-1;let out=row*(columns+1);
                        xflux[out]=if wrapped{face(water[right],water[begin],[bed[right],bed[begin]],0,gravity,floor)?}
                            else{wall(water[begin],bed[begin],0,false,gravity,floor)?};
                        for i in 1..columns{
                            b.charge(224,c)?;
                            let a=begin+i-1;let z=a+1;
                            xflux[out+i]=if let Some(&wall)=active_baffles.get(&(0,a)){
                                b.charge(224,c)?;
                                barrier_flux(water[a],water[z],[bed[a],bed[z]],wall,dt,dz,gravity,floor,apertures.get(&(0,a)).copied(),
                                    &mut reaction[0],&mut crest_reaction[0],&mut crest_transport[0])?
                            }else{through_hull_aperture(water[a],water[z],[bed[a],bed[z]],0,gravity,floor,
                                apertures.get(&(0,a)).copied().map(|plan|plan.applied(None)).transpose()?)?};
                        }
                        xflux[out+columns]=if wrapped{xflux[out]}else{wall(water[right],bed[right],0,true,gravity,floor)?};
                    }
                    for col in 0..columns{
                        let last=(rows-1)*columns+col;
                        zflux[col]=if wrapped{face(water[last],water[col],[bed[last],bed[col]],1,gravity,floor)?}
                            else{wall(water[col],bed[col],1,false,gravity,floor)?};
                        for row in 1..rows{
                            b.charge(224,c)?;
                            let at=row*columns+col;
                            let a=at-columns;
                            zflux[at]=if let Some(&wall)=active_baffles.get(&(1,a)){
                                b.charge(224,c)?;
                                barrier_flux(water[a],water[at],[bed[a],bed[at]],wall,dt,dx,gravity,floor,apertures.get(&(1,a)).copied(),
                                    &mut reaction[1],&mut crest_reaction[1],&mut crest_transport[1])?
                            }else{through_hull_aperture(water[a],water[at],[bed[a],bed[at]],1,gravity,floor,
                                apertures.get(&(1,a)).copied().map(|plan|plan.applied(None)).transpose()?)?};
                        }
                        zflux[rows*columns+col]=if wrapped{zflux[col]}else{wall(water[last],bed[last],1,true,gravity,floor)?};
                    }
                    if let Some(scope)=crests.filter(|scope|!scope.is_empty()){
                        let observer=momentum.as_ref().ok_or("E_EVIDENCE: original moving crest momentum observer")?;
                        for (((direction,a),_),sum) in scope.faces().zip(&mut imposed_face_impulse){
                            b.charge(160,c)?;
                            let solid=*active_baffles.get(&(*direction,*a)).ok_or("E_BINDING: actual moving crest face in solved grid")?;
                            let (z,flux,k,width)=match *direction{
                                0=>(*a+1,xflux[(*a/columns)*(columns+1)+(*a%columns)+1],1,dz),
                                1=>(*a+columns,zflux[*a+columns],3,dx),
                                _=>return Err("E_BINDING: invalid native crest incidence axis".into())
                            };
                            let impulse=observer.verify_moving_face([water[*a],water[z]],[bed[*a],bed[z]],solid,
                                [gravity,dt,width],[flux[0][k],flux[1][k]],b,c)?;
                            *sum=sum.add(impulse);
                            if !sum.defined{return Err("E_NUMERIC: cumulative actual moving crest interface impulse".into());}
                        }
                    }
                    let (attenuation,impulse)=source_integral(drag,dt)?;
                    let drive=if let Some(row)=affine{row.numerical_impulse(elapsed,drag,dt,impulse,b,c)?}else{[impulse*ax,impulse*az]};
                    let mut energy_step=energy::Step::empty();
                    for row in 0..rows{for col in 0..columns{
                        b.charge(160,c)?;
                        let at=row*columns+col;let x=row*(columns+1)+col;
                        let advected=std::array::from_fn(|k|water[at][k]+dt/dx*(xflux[x][1][k]-xflux[x+1][0][k])+
                            dt/dz*(zflux[at][1][k]-zflux[at+columns][0][k]));
                        let mut damped=advected;damped[1]*=attenuation;damped[3]*=attenuation;
                        let mut q=damped;q[1]+=drive[0]*q[0];q[3]+=drive[1]*q[0];
                        if let Some(ledger)=&energy{
                            let actual=match (bottom,&bottom_state){(Some(p),Some(s))=>p.wet_geometry(s,at),_=>None};
                            let wetted_hull=match (planar,planar_phase){
                                (Some(hull),Some(phase))=>hull.free_surface_transport_potential(phase,at,original_bed[at],
                                    [water[at][0],advected[0]],ledger.datum(),b,c)?,
                                _=>None,
                            };
                            let states=[water[at],advected,damped,q];
                            match (actual,wetted_hull){
                                (Some(geom),None)=>energy_step.partially_wet_cell(ledger,states,geom,b,c)?,
                                (None,Some(physical))=>energy_step.floating_hull_cell(ledger,states,physical,b,c)?,
                                (None,None)=>energy_step.cell(ledger,states,bed[at],b,c)?,
                                (Some(_),Some(_))=>return Err("E_BINDING: overlapping independent floating hull and moving bottom energy authority".into()),
                            }
                        }
                        primitive(axis(q,0),gravity,floor)?;primitive(axis(q,1),gravity,floor)?;
                        updated[at]=q;
                    }}
                    if let Some(ledger)=&mut energy{ledger.submit(energy_step)?;}
                    let external_impulse=if let Some(ledger)=&mut momentum{
                        let actual=momentum::Domain{bed,barriers:Some(active_baffles),rows,columns,spacing:[dx,dz],wrapped,gravity,drag};
                        Some(ledger.observe_with_force(&water,&updated,&actual,dt,[ax,az],affine.map(|row|(row,elapsed)),b,c)?)
                    }else{None};
                    if let (Some(plan),Some(previous))=(particle.filter(|p|p.rotor.is_some()),tracer_state){
                        let (next,observation)=plan.spin(previous,&mut updated,&water,bed,vertical_axis,area,dt,b,c)?;
                        primitive(axis(updated[plan.cell],0),gravity,floor)?;primitive(axis(updated[plan.cell],1),gravity,floor)?;
                        b.reserve(2304)?;b.charge(96,c)?;
                        rotor_holds.try_reserve(1)?;
                        let end=if dt==remaining{duration}else{elapsed+dt};
                        rotor_holds.push(json!({"rangeSeconds":[elapsed,end],"hold":observation.hold}));
                        rotor_ledger.observe(observation)?;
                        tracer_state=Some(next);
                    }
                    if let (Some(plan),Some(previous))=(particle.filter(|p|p.cross.is_none()&&p.rotor.is_none()),tracer_state){
                        let moving_clearance=|cell:usize,depth:f64,path:interval::Range,b:&mut Budget,c:&AtomicBool|match (bottom,&bottom_state){
                            (Some(p),Some(s))=>p.particle_clearance(s,plan,cell,depth,path,b,c),_=>Ok(None),
                        };
                        let (next,impulse,energy)=if plan.has_distributed_support(){
                            let (result,cells)=plan.exchange_pair_with_clearance(previous,&mut updated,&water,bed,&moving_clearance,vertical_axis,area,dt,b,c)?;
                            for cell in cells{
                                primitive(axis(updated[cell],0),gravity,floor)?;primitive(axis(updated[cell],1),gravity,floor)?;
                            }
                            result
                        }else{
                            let old=water.get(plan.cell).ok_or("E_BINDING: original immersed tracer cell")?[0];
                            let output=updated.get_mut(plan.cell).ok_or("E_BINDING: actual updated immersed tracer cell")?;
                            let proof=|depth,path,b:&mut Budget,c:&AtomicBool|moving_clearance(plan.cell,depth,path,b,c);
                            let result=plan.exchange_path(previous,output,old,bed[plan.cell],&proof,vertical_axis,area,dt,b,c)?;
                            primitive(axis(*output,0),gravity,floor)?;primitive(axis(*output,1),gravity,floor)?;
                            result
                        };
                        tracer_state=Some(next);tracer_impulse=tracer_impulse.add(impulse);tracer_energy=tracer_energy.add(energy);
                        if !tracer_impulse.defined||!tracer_energy.defined{return Err("E_NUMERIC: aggregate reciprocal drag observations".into());}
                    }
                    let before_apertures=hydraulic.hull_apertures.count;
                    hydraulic.observe(&water,&updated,bed,active_baffles,&xflux,&zflux,rows,columns,wrapped,dt,[dx,dz],area,gravity,conservation,&apertures,b,c)?;
                    if before_apertures.checked_add(apertures.len())!=Some(hydraulic.hull_apertures.count){
                        return Err("E_INVARIANT: actual wetted moving rigid face count differs from updated and verified shared transport".into());
                    }
                    drop(apertures);b.release(aperture_memory);
                    let end_beds=if let (Some(p),Some(s))=(bottom,bottom_state.as_mut()){
                        let check=|s:&[bottom::State],b:&mut Budget|->Result<bool>{
                            let mut observed=false;
                            if let (Some(t),Some(end))=(particle,tracer_state){
                                let at=interval::Range::exact(end.displacement);
                                for &cell in t.support_cells(){
                                    b.charge(13,c)?;
                                    observed|=p.contains_partial_support(cell);
                                    if !p.particle_occupies_partial_cell(t,cell,at)?{continue;}
                                    // Transport is complete at this split:
                                    // only the terminal pose and its actual
                                    // fixed-volume bed sweep still matter.
                                    let d=updated.get(cell).ok_or("E_BINDING: actual terminal tracer wet corridor cell")?[0];
                                    if let Some((head,floor))=p.particle_clearance(s,t,cell,d,at,b,c)?{
                                        t.verify_clearance(head,floor,vertical_axis)?;
                                    }
                                }
                            }
                            Ok(observed)
                        };
                        let admitted=check(s,b)?;
                        p.half(s,&updated,gravity,dt*0.5,&mut bottom_ledger,b,c)?;
                        if check(s,b)?!=admitted{return Err("E_BINDING: independently checked partial-floor support changed cell incidence".into());}
                        if admitted{
                            observed_partial_support=observed_partial_support.checked_add(1).ok_or("E_LIMIT: actual partial-floor tracer support population")?;
                        }
                        Some(p.beds_for(s,|cell|Ok(updated[cell][0]))?)
                    }else{None};
                    let cross_end=if let (Some((plan,route)),Some((midpoint,end,_)))=(cross_authority,middle.as_ref()){
                        let(end,effective)=if let Some(end)=end{
                            (*end,plan.cross_pressure(*midpoint,*end,&updated,original_bed,gravity,&mut cross_ledger,b,c)?)
                        }else{
                            plan.cross_hydrostatic(*midpoint,&updated,original_bed,gravity,dt*0.5,&mut cross_ledger,b,c)?
                        };
                        tracer_state=Some(if route.dynamic()&&plan.has_drag(){
                            let kicked=plan.cross_kick(end,&mut updated,dt*0.5,true,&mut cross_ledger,b,c)?;
                            for cell in route.cells(){
                                b.charge(96,c)?;
                                primitive(axis(updated[*cell],0),gravity,floor)?;primitive(axis(updated[*cell],1),gravity,floor)?;
                            }
                            kicked
                        }else{end});
                        Some(effective)
                    }else{None};
                    if let (Some(plan),Some((states,ledgers)))=(fleet,fleet_work.as_mut()){
                        plan.half(states,ledgers,&mut updated,original_bed,gravity,dt*0.5,true,false,b,c)?;
                        for p in &plan.plans{
                            let route=p.cross.as_ref().ok_or("E_BINDING: original concurrent hull support")?;
                            for &cell in route.cells(){
                                b.charge(96,c)?;
                                primitive(axis(updated[cell],0),gravity,floor)?;primitive(axis(updated[cell],1),gravity,floor)?;
                            }
                        }
                    }
                    if let (Some(hull),Some(previous))=(planar,planar_phase){
                        let (next,_)=hull.half(previous,&mut updated,original_bed,gravity,dt*0.5,true,&mut planar_ledger,b,c)?;
                        if hull.has_spatial_rigid(){
                            let end=if dt==remaining{duration}else{elapsed+dt};
                            spatial_holds.push(hull.spatial_replay_hold(previous,next,[elapsed+dt*0.5,end],dt*0.5,b,c)?);
                        }
                        planar_phase=Some(next);
                        for &cell in hull.cells(){
                            b.charge(96,c)?;
                            let q=*updated.get(cell).ok_or("E_BINDING: actual changed planar hydraulic support")?;
                            primitive(axis(q,0),gravity,floor)?;primitive(axis(q,1),gravity,floor)?;
                        }
                    }
                    if let Some(ledger)=&mut passive_momentum{
                        let (entry,velocity)=passive_entry.ok_or("E_BINDING: exact pre-exchange passive fluid/body state")?;
                        let end=tracer_state.ok_or("E_BINDING: actual terminal passive rigid momentum")?.velocity;
                        ledger.observe(entry,&updated,[velocity,end],
                            external_impulse.ok_or("E_BINDING: independent external liquid impulse for complete passive solve")?,b,c)?;
                    }
                    let bed=cross_end.as_deref().or(end_beds.as_deref()).unwrap_or(bed);
                    for solid in active_baffles.values(){
                        b.charge(16,c)?;
                        if solid.allows_overflow{continue;}
                        let upper=solid.lower+if solid.axis==0{1}else{columns};
                        for i in [solid.lower,upper]{
                            b.charge(56,c)?;
                            if head_above(bed[i],updated[i][0],solid.top)?{
                                return Err("E_UNIDENTIFIED: liquid step overtops the original stationary baffle".into());
                            }
                        }
                    }
                    let error=check_conserved(original,totals(&updated,area,b,c)?,conservation)?;
                    for k in 0..2{residual[k]=residual[k].max(error[k]);}
                    if groups!=0{
                        separate_totals(&updated,&partitions,&mut partition_updated,area,b,c)?;
                        for (&original,&actual) in partition_original.iter().zip(&partition_updated){
                            b.charge(52,c)?;
                            let error=check_conserved(original,actual,conservation)?;
                            for k in 0..2{partition_residual[k]=partition_residual[k].max(error[k]);}
                        }
                    }
                    if let Some((_,_,mid))=middle{b.release(bytes(mid.len(),8)?);}
                    if let Some(mid)=fleet_middle{b.release(bytes(mid.len(),8)?);}
                    if let Some(mid)=planar_middle{b.release(bytes(mid.len(),8)?);}
                    if let Some(end)=cross_end{b.release(bytes(end.len(),8)?);}
                    std::mem::swap(&mut water,&mut updated);
                    elapsed=if dt==remaining{duration}else{elapsed+dt};
                }
                b.reserve(bytes(n,384)?.checked_add(1024).ok_or("E_LIMIT: checked native liquid grid output step")?)?;
                let mut frame=json!({"time":times[1],"state":water});
                if let (Some(p),Some(s))=(bottom,&bottom_state){b.reserve(bytes(n,64)?.checked_add(bytes(s.len(),512)?).ok_or("E_LIMIT: actual moving bottom key")?)?;
                    frame["movingBottomStates"]=p.states(s);frame["actualBedLevelsMetres"]=json!(p.beds_for(s,|cell|Ok(water[cell][0]))?);}
                if let Some(state)=tracer_state{
                    b.reserve(768)?;
                    let plan=particle.ok_or("E_BINDING: immersed state without original geometry")?;
                    frame["immersedParticle"]=plan.encode(state);
                    if plan.rotor.is_some(){
                        b.reserve(12288)?;
                        let model=plan.rotor_playback_model(area).ok_or("E_BINDING: actual mounted rotor replay model")?;
                        frame["rotorWindow"]=json!({"schema":"asterion.native-immersed-rotor-replay-window/1",
                            "clock":{"start":times[0],"end":times[1],"units":"s"},"model":model,"holds":rotor_holds});
                    }
                    if let Some(p)=particle.filter(|p|p.cross.is_some()){
                        frame["actualBedLevelsMetres"]=b.with_live_scope(|b|{
                            let effective=p.cross_pressure(state,state,&water,bed,gravity,&mut particle::cross::Ledger::new(),b,c)?;
                            Ok::<_,Box<dyn std::error::Error>>(json!(effective))
                        })?;
                    }
                }
                if let (Some(hull),Some(state))=(planar,planar_phase){
                    b.reserve(1536)?;
                    frame["immersedPlanarSolid"]=state.wire();
                    if let Some(model)=hull.spatial_replay_model(){
                        use crate::owned_mechanics::spatial_rigid_replay as replay;
                        b.reserve(2304)?;
                        frame["spatialRigidWindow"]=json!({"schema":replay::SCHEMA,"scope":replay::SCOPE,
                            "clock":{"start":times[0],"end":times[1],"units":"s"},"model":model,"holds":spatial_holds});
                    }
                    let (effective,wet)=b.with_live_scope(|b|{
                        let (effective,wet)=hull.render_beds(state,&water,bed,b,c)?;
                        b.reserve(bytes(effective.len(),128)?)?;
                        Ok::<_,Box<dyn std::error::Error>>((json!(effective),wet))
                    })?;
                    frame["actualBedLevelsMetres"]=effective;
                    if !wet.is_null(){frame["floatingHullWetState"]=wet;}
                }
                if let (Some(plan),Some((states,_)))=(fleet,&fleet_work){
                    frame["immersedFleet"]=plan.layout(states,b,c)?;
                    frame["actualBedLevelsMetres"]=b.with_live_scope(|b|{
                        let effective=plan.bed(states,&water,bed,gravity,b,c)?;
                        Ok::<_,Box<dyn std::error::Error>>(json!(effective))
                    })?;
                }
                if let Some(scope)=crests.filter(|scope|!scope.is_empty()){
                    b.reserve(bytes(moving_crests,480)?)?;
                    let mut impulse=Vec::with_capacity(moving_crests);
                    for (((axis,cell),track),observed) in scope.faces().zip(&imposed_face_impulse){
                        b.charge(96,c)?;
                        impulse.push(json!({"gridAxis":axis,"lowerCell":cell,"component":track.component,
                            "topCoordinates":track.coordinates,"signedImpulsePerDensity":[observed.low,observed.high]}));
                    }
                    frame["independentlyObservedMovingCrestImpulse"]=json!({
                        "sourceClock":{"start":times[0],"end":times[1],"units":"s"},
                        "units":"m4/s per liquid density",
                        "scope":"native interface increment over uncapped bed; no body integration",
                        "faces":impulse});
                }
                frames.push(frame);
            }
            let mut seam=[0f64;4];
            for (a,z) in entry.iter().zip(&water){for k in 0..4{
                b.charge(16,c)?;
                let error=interval::Range::exact(a[k]).sub(interval::Range::exact(z[k]));
                if !error.defined{return Err("E_NUMERIC: closed rectangular grid liquid seam".into());}
                seam[k]=seam[k].max(error.low.abs().max(error.high.abs()));
            }}
            if (total_steps-before).checked_mul(lateral_bypasses)!=Some(hydraulic.bypass.count){
                return Err("E_INVARIANT: every original lateral blockage must be observed on every finite-volume substep".into());
            }
            Ok((water,frames,residual,seam,reaction,crest_reaction,crest_transport,partition_residual,energy.map_or(Value::Null,energy::Ledger::receipt),
                momentum.map_or(Value::Null,momentum::Ledger::receipt),maximum_crest_sweep,
                particle.map(|plan|->Result<Value>{
                    let reciprocal=plan.cross.as_ref().is_some_and(|route|route.dynamic());
                    let (tracer_impulse,tracer_energy)=if reciprocal{particle::cross::Cross::impulse_and_dissipation(cross_ledger)}
                        else{(tracer_impulse,tracer_energy)};
                    let mut out=json!({"schema":"asterion.native-two-way-immersed-tracer-observation/1",
                    "component":plan.name,"cell":plan.cell,"worldAxis":plan.world_axis,
                    "adjacentWetSupport":plan.adjacent_receipt(),
                    "observedSubsteps":total_steps-before,
                    "bodyMomentumTransferNewtonSeconds":[tracer_impulse.low,tracer_impulse.high],
                    "dissipatedExchangeEnergyJoules":[tracer_energy.low,tracer_energy.high],
                    "relativeLawIndependentlyObserved":plan.rotor.is_none()&&(plan.cross.is_none()||reciprocal)&&plan.has_drag(),"displacedVolumeModel":plan.has_displaced_solid()});
                    if let Some(cross)=&plan.cross{
                        out[cross.receipt_key()]=cross.receipt(cross_ledger);
                    }
                    if let Some(rotor)=&plan.rotor{
                        out["anchoredRotor"]=rotor.receipt(rotor_ledger,plan.cell);
                        // Rotary receipt owns the physical work and moment;
                        // do not present its angular impulse as linear drag.
                        out.as_object_mut().ok_or("E_INVARIANT: actual rotor exchange receipt object")?.remove("bodyMomentumTransferNewtonSeconds");
                        out.as_object_mut().ok_or("E_INVARIANT: actual rotor exchange receipt object")?.remove("dissipatedExchangeEnergyJoules");
                    }
                    if let Some(ledger)=passive_momentum{
                        out["wholeHorizontalMomentum"]=ledger.receipt();
                    }
                    if plan.has_displaced_solid(){out["residentDisplacedSolid"]=plan.displacement_receipt()?;}
                    if observed_partial_support>0{
                        out["partialMovingFloorSupport"]=json!({"law":particle::PARTIAL_FLOOR_LAW,"observedSubsteps":observed_partial_support});
                    }
                    Ok(out)
                }).transpose()?.unwrap_or(Value::Null),
                if let (Some(plan),Some((_,ledgers)))=(fleet,&fleet_work){
                    plan.receipt(ledgers,total_steps-before,b,c)?
                }else{Value::Null},
                planar.map(|p|p.receipt(planar_ledger,total_steps-before,b,c)).transpose()?.unwrap_or(Value::Null),
                bottom.map(|p|p.receipt(bottom_ledger,b,c)).transpose()?.unwrap_or(Value::Null),hydraulic.receipt(baffles,hull_apertures_enabled)))
        })?;
        let advanced=total_steps.checked_sub(before).ok_or("E_LIMIT: actual liquid pass substep count")?;
        run.add(advanced,&energy,&momentum,b,c)?;
        if !periodic||(0..4).all(|k|seam[k]<=tolerance[k]){
            let scope=run.scope(advanced,total_steps)?;
            for frame in &frames{let size=super::super::held(frame,b,c)?;b.reserve(size)?;}
            return Ok((json!(entry),frames,json!({"actualGrid":[rows,columns],"warmCycles":cycles,"verifiedSubsteps":total_steps,
                "observedVolumeAndTracerResidualCubicMetres":residual,"observedClosureResidual":seam,
                "mechanicalEnergy":energy,"independentMomentum":momentum,
                "immersedParticleExchange":tracer_balance,"immersedFleetExchange":fleet_balance,"immersedPlanarSolidExchange":planar_balance,"movingBottomExchange":bottom_balance,"hydraulicTopology":hydraulic,
                "publishedVerifiedSubsteps":scope["publishedVerifiedSubsteps"],"discardedWarmVerifiedSubsteps":scope["discardedWarmVerifiedSubsteps"],
                "aggregateIndependentWarmAndPublishedEvidence":scope["aggregateIndependentWarmAndPublishedEvidence"],
                "stationaryOriginalBaffleFaces":stationary,"actualPrescribedMovingCrests":moving_crests,
                "maximumObservedMovingCrestSweepPerSubstepMetres":(moving_crests>0).then_some(maximum_crest_sweep),
                "prescribedCrestKinematics":(moving_crests>0).then_some("actual native world top edge and midpoint hydrostatic face; no horizontal body motion or backreaction"),"independentlyRecountedLiquidCompartments":groups,
                "observedCompartmentVolumeAndTracerResidualCubicMetres":partition_residual,
                "stationaryBaffleReactionImpulsePerDensity":[[reaction[0].low,reaction[0].high],[reaction[1].low,reaction[1].high]],
                "baffleReactionScope":"published cycle only; fixed no-through-flow face regions only",
                "admittedOvertoppingCrests":(admitted_crests!=0).then_some(admitted_crests),
                "crestAndBedReactionImpulsePerDensity":(admitted_crests!=0).then(||crest_reaction.map(|x|[x.low,x.high])),
                "absoluteCrestTransferCubicMetres":(admitted_crests!=0).then(||crest_transport.map(|x|x.map(|v|[v.low.max(0.),v.high]))),
                "crestTransportScope":(admitted_crests!=0).then_some("original crest geometry and hydrostatic shallow-water reconstruction; prescribed vertical tops only, no immersed body or detached spray")})));
        }
        if one_trial{
            b.reserve(bytes(n,384)?.checked_add(4096).ok_or("E_LIMIT: exact conserved periodic grid preparation state")?)?;
            return Ok((Value::Null,Vec::new(),json!({"state":"actual-unclosed-periodic-liquid-trial",
                "nextInitialState":final_state,"verifiedSubsteps":advanced,"mechanicalEnergy":energy,"independentMomentum":momentum,"hydraulicTopology":hydraulic,
                "observedClosureResidual":seam,"observedVolumeAndTracerResidualCubicMetres":residual})));
        }
        if cycles==warm{return Err("E_UNIDENTIFIED: actual four-field liquid grid did not close within its original phase and work grant".into());}
        cycles+=1;entry=final_state;
    }
}

#[cfg(test)]
mod future_grid_channel_fixtures{
    use super::*;
    #[test]
    fn retained_moving_hull_aperture_counts_cannot_invent_original_shared_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let mut source=json!({"grid":{"columns":3,"rows":3},"immersedPlanarSolid":{"cells":[0,1,3,4],
            "spatialRigidResponse":{"freeSurface":{}}},"maximumVolumeResidualCubicMetres":1e-8,
            "maximumTracerResidualCubicMetres":1e-8});
        let mut proof=json!({"movingHullTransportApertures":{"schema":HULL_APERTURE,"scope":HULL_APERTURE_SCOPE,
            "observedSubsteps":2,"clippedFaceSubsteps":8,"minimumAppliedOpenFraction":0.5,
            "maximumOpeningFractionEnclosureWidth":0.,"absoluteWaterAndTracerTransferCubicMetres":[[0.,0.],[0.,0.]],
            "maximumWaterAndTracerResidualCubicMetres":[0.,0.]}});
        bind_hull_apertures(&source,&proof,2,&mut b,&c).unwrap();
        proof["movingHullTransportApertures"]["clippedFaceSubsteps"]=json!(9);
        assert!(bind_hull_apertures(&source,&proof,2,&mut b,&c).unwrap_err().to_string().contains("aperture coverage"));
        proof["movingHullTransportApertures"]["clippedFaceSubsteps"]=json!(8);
        source["immersedPlanarSolid"]["cells"]=json!([0,2,3,4]);
        assert!(bind_hull_apertures(&source,&proof,2,&mut b,&c).unwrap_err().to_string().contains("substituted"));
        source["immersedPlanarSolid"]["cells"]=json!([2,3]);
        assert!(bind_hull_apertures(&source,&proof,2,&mut b,&c).is_err());
    }
    #[test]
    fn disjoint_source_baffle_and_hull_share_transport_but_never_reflected_pressure()->Result<()>{
        use interval::Range;
        let e=Range::exact;
        let strip=Lateral{blocked:[0.,0.25],face_width:1.,exact_plane:Some(0.5)};
        let wall_shape=Barrier{axis:0,lower:0,bottom:0.,top:2.,allows_overflow:false,bypass:Some(strip)};
        // A hull blocks one quarter of the shared wet face away from the
        // stationary quarter-width strip. The actual open fraction is 1/2,
        // not 9/16 (multiplication of two marginal aperture fractions).
        let plan=HullOpening::verified(e(0.75),Some((strip,e(0.))))?;
        assert_eq!(plan.applied(Some(wall_shape))?.low,0.5);
        assert!(plan.applied(None).is_err());
        assert!(HullOpening::verified(e(0.75),Some((strip,e(0.03125)))).is_err());
        assert!(HullOpening::verified(e(0.75),Some((strip,Range::interval(0.,0.03125)))).is_err());
        let left=[1.,0.25,0.25,0.125];let right=[0.5,-0.125,0.0625,-0.0625];
        let dt=0.0625;
        let (mut combined_impulse,mut wall_only_impulse)=(e(0.),e(0.));
        let (mut crest,mut overflow)=(e(0.),[e(0.);2]);
        let flow=barrier_flux(left,right,[0.;2],wall_shape,dt,1.,8.,0.,Some(plan),
            &mut combined_impulse,&mut crest,&mut overflow)?;
        let wall_only=barrier_flux(left,right,[0.;2],wall_shape,dt,1.,8.,0.,None,
            &mut wall_only_impulse,&mut crest,&mut overflow)?;
        let unblocked=face(left,right,[0.;2],0,8.,0.)?;
        for k in [0,2,3]{
            assert_eq!(flow[0][k],0.5*unblocked[0][k]);
            assert_eq!(flow[1][k],flow[0][k]);
            assert_ne!(wall_only[0][k],flow[0][k]);
        }
        // Independently computed equal-side hydrostatic transport
        // pressure leaves the existing wall load exactly unchanged.
        let common_pressure=0.25*8.*(1.+0.25);
        let reflected=[wall(left,0.,0,true,8.,0.)?[0][1],wall(right,0.,0,false,8.,0.)?[1][1]];
        for side in 0..2{
            assert_eq!(flow[side][1],0.5*unblocked[side][1]+0.25*reflected[side]+0.25*common_pressure);
        }
        assert_eq!([combined_impulse.low,combined_impulse.high],[wall_only_impulse.low,wall_only_impulse.high]);
        let cancel=AtomicBool::new(false);
        BypassLedger::default().observe(left,right,[0.;2],0,e(0.5),1.,flow[0],8.,dt,[1e-10;2],
            &mut Budget::new(1<<24,1<<28),&cancel)?;
        Ok(())
    }

    #[test]
    fn original_hull_aperture_limits_one_shared_water_dye_and_tangential_flux_without_second_bed_pressure(){
        let e=interval::Range::exact;
        let a=[1.,0.4,0.3,0.2];let z=[0.8,-0.1,0.2,-0.15];let beds=[0.,0.1];
        let clear=face(a,z,beds,0,8.,0.).unwrap();
        let partial=through_hull_aperture(a,z,beds,0,8.,0.,Some(e(0.25))).unwrap();
        for k in [0,2,3]{
            assert_eq!(partial[0][k],partial[1][k]);
            assert_eq!(partial[0][k],0.25*clear[0][k]);
        }
        assert!(((partial[0][1]-partial[1][1])-(clear[0][1]-clear[1][1])).abs()<1e-14);
        let stopped=through_hull_aperture(a,z,beds,0,8.,0.,Some(e(0.))).unwrap();
        for side in stopped{for k in [0,2,3]{assert_eq!(side[k],0.);}}
        let still=[1.,0.,0.25,0.];let still_shallow=[0.5,0.,0.125,0.];
        assert_eq!(through_hull_aperture(still,still_shallow,[0.,0.5],0,8.,0.,Some(e(0.))).unwrap(),
            face(still,still_shallow,[0.,0.5],0,8.,0.).unwrap());
    }
    #[test]
    fn exact_native_crest_threshold_orders_heads_in_the_same_binary64_rounding_bin(){
        let next=f64::from_bits(1f64.to_bits()+1);
        assert!(!head_above(0.5,0.5,1.).unwrap());
        assert!(head_above(1.,f64::from_bits(1),1.).unwrap());
        assert!(!head_above(1.,f64::from_bits(1),next).unwrap());
        assert!(!head_above(-1.,1.,0.).unwrap());
        assert!(head_above(-1.,next,0.).unwrap());
    }
    #[test]
    fn transports_actual_liquid_and_tracer_across_the_second_spatial_axis(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<26);
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":16})];
        let config=json!({"grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1",
                "rows":2,"columns":2,"maximumPlanarCellBindingErrorMetres":0.001,"accelerationAcrossMetresPerSecondSquared":[0.]},
            "boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,
            "linearDragPerSecond":0.,"courantLimit":0.4,
            "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1",
                "maximumMomentumResidualPerDensityPerSubstep":1e-9},"maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
            "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,"maximumPeriodicDyeDifference":1e-6,
            "accelerationMetresPerSecondSquared":[0.],"initialState":[[0.25,0.,0.125,0.03],[0.25,0.,0.125,0.03],
                [0.125,0.,0.,0.],[0.125,0.,0.,0.]]});
        let program=json!({"fluid":{"maximumCells":16,"maximumSubsteps":64}});
        let (_,frames,evidence)=solve(&program,&config,&clock,&[0.;4],false,&BarrierMap::new(),None,None,&mut b,&c).unwrap();
        assert!(frames[0]["state"][2][0].as_f64().unwrap()>0.125);
        assert!(frames[0]["state"][2][2].as_f64().unwrap()>0.);
        assert!(frames[0]["state"][2][3].as_f64().unwrap()>0.);
        assert!(evidence["observedVolumeAndTracerResidualCubicMetres"][0].as_f64().unwrap()<1e-8);
        assert_eq!(evidence["independentMomentum"]["axes"],2);
        assert_eq!(evidence["independentMomentum"]["observedSubsteps"],evidence["verifiedSubsteps"]);
    }
    #[test]
    fn conserved_rectangular_solver_uses_its_signed_cell_grant_not_a_legacy_4096_limit(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":64})];
        let n=65usize*65;
        let mut cells=vec![[0.25,0.,0.,0.];n];
        cells[32*65+32]=[0.5,0.,0.25,0.];
        let config=json!({"grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1",
                "rows":65,"columns":65,"maximumPlanarCellBindingErrorMetres":0.001,"accelerationAcrossMetresPerSecondSquared":[0.]},
            "boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":65.,
            "gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,"courantLimit":0.4,
            "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
            "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,"maximumPeriodicDyeDifference":1e-6,
            "accelerationMetresPerSecondSquared":[0.],"initialState":cells});
        let mut policy=json!({"fluid":{"maximumCells":n,"maximumSubsteps":64}});
        let beds=vec![0.;n];
        let (_,frames,receipt)=solve(&policy,&config,&clock,&beds,false,&BarrierMap::new(),None,None,&mut b,&c).unwrap();
        assert_eq!(frames[0]["state"].as_array().unwrap().len(),n);
        assert!(frames[0]["state"][32*65+33][2].as_f64().unwrap()>0.);
        assert!(receipt["observedVolumeAndTracerResidualCubicMetres"][0].as_f64().unwrap()<1e-8);
        policy["fluid"]["maximumCells"]=json!(n-1);
        assert!(solve(&policy,&config,&clock,&beds,false,&BarrierMap::new(),None,None,&mut b,&c).is_err());
    }

    #[test]
    fn actual_bed_step_and_dry_side_are_recounted_at_each_face_state(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":32})];
        let mut config=json!({"grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1",
            "rows":2,"columns":2,"maximumPlanarCellBindingErrorMetres":0.001,"accelerationAcrossMetresPerSecondSquared":[0.]},
            "boundary":"reflecting","minimumDepthMetres":0.001,"allowDryCells":true,
            "cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,
            "linearDragPerSecond":0.,"courantLimit":0.4,
            "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
            "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,"maximumPeriodicDyeDifference":1e-6,
            "accelerationMetresPerSecondSquared":[0.],"initialState":[[0.25,0.,0.125,0.],[0.,0.,0.,0.],[0.25,0.,0.125,0.],[0.,0.,0.,0.]]});
        let program=json!({"fluid":{"maximumCells":16,"maximumSubsteps":64}});
        let (_,frames,sealed)=solve(&program,&config,&clock,&[0.,1.,0.,1.],false,&BarrierMap::new(),None,None,&mut b,&c).unwrap();
        assert_eq!(frames[0]["state"][1][0],0.);
        assert_eq!(sealed["hydraulicTopology"]["maximumHydraulicComponents"],3);
        assert_eq!(sealed["hydraulicTopology"]["observedCellWettings"],0);
        config["initialState"][0][0]=json!(1.25);
        let (_,frames,open)=solve(&program,&config,&clock,&[0.,1.,0.,1.],false,&BarrierMap::new(),None,None,&mut b,&c).unwrap();
        assert!(frames[0]["state"][1][0].as_f64().unwrap()>0.);
        assert!(open["hydraulicTopology"]["observedCellWettings"].as_u64().unwrap()>0);
        assert_eq!(open["hydraulicTopology"]["observedSubsteps"],open["publishedVerifiedSubsteps"]);
        assert_eq!(reconstructed_depth(0.5,0.5,1.).unwrap(),0.);
        let small=f64::from_bits(1);
        assert_eq!(reconstructed_depth(small,1.,1.).unwrap(),small);
    }

    #[test]
    fn verified_static_panel_blocks_mass_and_dye_in_the_actual_flux(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<26);
        let clock=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":32})];
        let config=json!({"grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1",
                "rows":2,"columns":2,"maximumPlanarCellBindingErrorMetres":0.001,"accelerationAcrossMetresPerSecondSquared":[0.],
                "stationaryBaffles":[{"axis":0,"lowerCell":0,"component":"glass","triangles":[0,1]},
                    {"axis":0,"lowerCell":2,"component":"glass","triangles":[2,3]}]},
            "component":"water","boundary":"reflecting","minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":2.,
            "gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,"courantLimit":0.4,
            "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
            "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,
            "maximumPeriodicDyeDifference":1e-6,"accelerationMetresPerSecondSquared":[0.],
            "initialState":[[0.25,0.,0.125,0.],[0.125,0.,0.,0.],[0.25,0.,0.125,0.],[0.125,0.,0.,0.]]});
        let positions=[[0.5,0.,-0.5],[0.5,0.,0.5],[0.5,1.,-0.5],[0.5,1.,0.5],[0.5,0.,1.5],[0.5,1.,1.5]];
        let geometry=json!({
            "vertices":positions.iter().enumerate().map(|(i,p)|json!({"source":{"component":"glass","vertex":i},"position":p})).collect::<Vec<_>>(),
            "triangles":([[0,1,2],[2,1,3],[1,4,3],[3,4,5]].iter().enumerate()
                .map(|(i,face)|json!({"source":{"component":"glass","triangle":i},"thickness":0.,"vertices":face})).collect::<Vec<_>>())
        });
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":8,
            "fluid":{"maximumCells":16,"maximumSubsteps":64}});
        let barriers=bind_barriers(&program,&config,&geometry,[0,2],1,[0.,0.],[1.,1.],None,&mut b,&c).unwrap();
        let mut expressed=geometry.clone();
        for point in expressed["vertices"].as_array_mut().unwrap(){
            let source=point["position"].as_array_mut().unwrap();
            for v in source{*v=json!({"op":"mul","args":[2.,{"op":"constant","value":v.as_f64().unwrap()*0.5}]});}
        }
        let written=bind_barriers(&program,&config,&expressed,[0,2],1,[0.,0.],[1.,1.],None,&mut b,&c).unwrap();
        assert_eq!(written.len(),barriers.len());
        for (face,barrier) in &barriers{assert_eq!(written[face].top,barrier.top);}
        expressed["vertices"][0]["position"][0]=json!({"op":"add","args":[0.5,{"op":"coordinate","index":0}]});
        assert!(bind_barriers(&program,&config,&expressed,[0,2],1,[0.,0.],[1.,1.],None,&mut b,&c).unwrap_err().to_string().contains("driven source"));
        let (_,frames,receipt)=solve(&program,&config,&clock,&[0.;4],false,&barriers,None,None,&mut b,&c).unwrap();
        assert_eq!(frames[0]["state"],config["initialState"]);
        assert_eq!(receipt["independentlyRecountedLiquidCompartments"],2);
        assert!(receipt["stationaryBaffleReactionImpulsePerDensity"][0][0].as_f64().unwrap()>0.);
        let mut forged=geometry.clone();forged["triangles"][1]["vertices"]=json!([0,1,3]);
        assert!(bind_barriers(&program,&config,&forged,[0,2],1,[0.,0.],[1.,1.],None,&mut b,&c).is_err());
        let mut overflow=config;overflow["initialState"][0][0]=json!(1.25);
        assert!(solve(&program,&overflow,&clock,&[0.;4],false,&barriers,None,None,&mut b,&c).is_err());
        for row in overflow["grid"]["stationaryBaffles"].as_array_mut().unwrap(){row["allowOvertopping"]=json!(true);}
        let crests=bind_barriers(&program,&overflow,&geometry,[0,2],1,[0.,0.],[1.,1.],None,&mut b,&c).unwrap();
        let (_,frames,measured)=solve(&program,&overflow,&clock,&[0.;4],false,&crests,None,None,&mut b,&c).unwrap();
        assert!(frames[0]["state"][1][0].as_f64().unwrap()>0.125);
        assert!(frames[0]["state"][1][2].as_f64().unwrap()>0.);
        assert_eq!(frames[0]["state"][3][2],0.);
        assert_eq!(measured["admittedOvertoppingCrests"],2);
        assert_eq!(measured["independentlyRecountedLiquidCompartments"],1);
        assert!(measured["absoluteCrestTransferCubicMetres"][0][0][0].as_f64().unwrap()>0.);
        assert!(measured["absoluteCrestTransferCubicMetres"][0][1][0].as_f64().unwrap()>0.);
        assert!(measured["observedVolumeAndTracerResidualCubicMetres"][0].as_f64().unwrap()<1e-8);
    }

    #[test]
    fn admitted_crest_remains_a_reflecting_wall_when_both_actual_heads_are_below_it(){
        let crest=Barrier{axis:0,lower:0,bottom:0.,top:1.,allows_overflow:true,bypass:None};
        let left=[0.25,0.125,0.125,0.];let right=[0.125,-0.0625,0.,0.];
        let zero=interval::Range::exact(0.);
        let mut sealed=zero;let mut led=zero;let mut cross=[zero;2];
        let actual=barrier_flux(left,right,[0.;2],crest,0.01,1.,8.,0.,None,&mut sealed,&mut led,&mut cross).unwrap();
        assert_eq!(actual,[wall(left,0.,0,true,8.,0.).unwrap()[0],wall(right,0.,0,false,8.,0.).unwrap()[1]]);
        assert!(cross.iter().all(|v|v.low==0.&&v.high==0.));
    }

}
