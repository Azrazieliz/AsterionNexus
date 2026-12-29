//! Align the order of local activity in an observed motion with the activity
//! of the target clip. Compare distributions over supported screen cells.
//! An unmatched source cell is unknown, never evidence of a stationary part.
use super::*;

fn activity(row:&[Option<[f64;2]>])->[Option<f64>;16]{
    std::array::from_fn(|i|row[i].map(|[x,y]|libm::sqrt(x*x+y*y)))
}
fn distance(law:&[Option<f64>;16],clip:&[f64;16])->Option<f64>{
    let mut a=0.;let mut z=0.;let mut matched=0;
    for (x,y) in law.iter().zip(clip){
        if let Some(x)=x{a+=x;z+=y;matched+=1;}
    }
    if matched<4||a<=1e-10||z<=1e-10{return None}
    let mut affinity=0.;
    for (x,y) in law.iter().zip(clip){
        if let Some(x)=x{affinity+=libm::sqrt((x/a)*(y/z));}
    }
    Some((1.0-affinity).clamp(0.,1.))
}
pub(super) fn describe(m:&Motion,b:&mut Budget<'_>)->Result<Value>{
    let mut rows=Vec::new();
    for (i,row) in m.tracks.iter().enumerate(){
        b.charge(2048,0)?;
        let observed=activity(row);
        let mut centroid=[0.;2];let mut sum=0.;let mut vector=[0.;2];
        for (k,v) in row.iter().enumerate(){
            if let Some([dx,dy])=v{
                let magnitude=observed[k].unwrap_or_default();
                sum+=magnitude;
                vector[0]+=dx;vector[1]+=dy;
                centroid[0]+=magnitude*((k%4)as f64+0.5)/4.;
                centroid[1]+=magnitude*((k/4)as f64+0.5)/4.;
            }
        }
        let support=row.iter().flatten().count();
        let mut record=json!({"interval":i,"support":support,"moving":sum>1e-10});
        if sum>1e-10{
            record["centre"]=json!(centroid.map(|x|x/sum));
            record["directionalAgreement"]=json!((libm::sqrt(vector[0]*vector[0]+vector[1]*vector[1])/sum).min(1.));
        }
        if i>0{
            // Compare only repeated support. A tile that dropped out cannot
            // by itself create a reversal or an activity change.
            let mut opposed=0;let mut both=0;
            for (prev,next) in m.tracks[i-1].iter().zip(row){
                if let (Some([x,y]),Some([a,z]))=(prev,next){
                    let norm=libm::sqrt((x*x+y*y)*(a*a+z*z));
                    if norm>1e-12{both+=1;if x*a+y*z< -0.5*norm{opposed+=1;}}
                }
            }
            record["sharedMotion"]=json!(both);record["opposingDirections"]=json!(opposed);
        }
        rows.push(record);
    }
    Ok(json!(rows))
}

// Trace the selected monotone path in linear space. Each live cost
// carries the exact edge by which its predecessor chain crossed the
// middle row of this rectangle. At the bottom right that edge belongs
// to the selected path. Revisit only the two rectangles on either side,
// carrying the exact accumulated cost, never a reversed floating sum.
// Keep the historical order and strict diagonal/vertical/horizontal ties.
#[derive(Clone,Copy)]
struct Crossing{column:usize,vertical:bool,cost:f64}
#[derive(Clone,Copy)]
struct Cell{cost:f64,edge:Option<Crossing>}
const UNKNOWN:Cell=Cell{cost:f64::INFINITY,edge:None};
#[derive(Clone,Copy)]
struct Region{top:usize,left:usize,bottom:usize,right:usize,initial:Option<f64>}
impl Region{
    fn split(self)->usize{self.top+(self.bottom-self.top).div_ceil(2)}
}
#[derive(Default)]
struct Comparison{equal:f64,coverage:usize}

fn forward(law:&Motion,trajectory:&[[f64;16]],row:&mut [Cell],r:Region,
    mut compare:Option<&mut Comparison>,b:&mut Budget<'_>)->Result<Cell>{
    let n=law.tracks.len();let m=trajectory.len()-1;
    let middle=r.split();
    let cells=&mut row[..=r.right-r.left];
    cells.fill(UNKNOWN);
    let cost=(cells.len()as u64).checked_mul(256).ok_or("E_LIMIT: action alignment row")?;
    for i in r.top..=r.bottom{
        b.charge(cost,0)?;
        let source=activity(&law.tracks[i]);
        let x=(i as f64+0.5)/n as f64;
        let mut diagonal=UNKNOWN;let mut left=UNKNOWN;
        for (k,slot) in cells.iter_mut().enumerate(){
            if k%1024==0{b.check()?}
            let j=r.left+k;
            let above=*slot;
            let y=(j as f64+0.5)/m as f64;
            let drift=(x-y).abs();
            *slot=if drift>0.34{UNKNOWN}
            else if i==r.top&&j==r.left&&r.initial.is_some(){
                Cell{cost:r.initial.ok_or("E_INTEGRITY: missing Motion prefix")?,edge:None}
            }else{
                let target=std::array::from_fn(|c|(trajectory[j+1][c]-trajectory[j][c]).max(0.));
                let score=distance(&source,&target);
                let d=score.unwrap_or(0.5);
                if let Some(stats)=compare.as_deref_mut(){
                    let center=(((2*j as u128+1)*n as u128)/(2*m as u128))as usize;
                    if i==center.min(n-1){stats.equal+=d;stats.coverage+=usize::from(score.is_some());}
                }
                let mut best=if i==0&&j==0{Cell{cost:0.,edge:None}}else{diagonal};
                let mut dir=0;
                if above.cost+0.015<best.cost{best=Cell{cost:above.cost+0.015,edge:above.edge};dir=1;}
                if left.cost+0.015<best.cost{best=Cell{cost:left.cost+0.015,edge:left.edge};dir=2;}
                let value=best.cost+d+0.1*drift;
                let edge=if i==middle&&dir!=2&&value.is_finite(){
                    Some(Crossing{column:j,vertical:dir==1,cost:value})
                }else{best.edge};
                Cell{cost:value,edge}
            };
            diagonal=above;left=*slot;
        }
    }
    Ok(cells[cells.len()-1])
}
fn memory(n:usize,m:usize,depth:usize)->Result<u64>{
    let row=(m as u64).checked_mul(std::mem::size_of::<Cell>()as u64).ok_or("E_LIMIT: Motion costs")?;
    let stack=(depth as u64).checked_mul(std::mem::size_of::<Region>()as u64).ok_or("E_LIMIT: Motion path")?;
    let result=(m as u64).checked_add(1).and_then(|x|x.checked_mul(8)).ok_or("E_LIMIT: Motion result")?;
    (n as u64).checked_add(1).and_then(|x|x.checked_mul(8))
        .and_then(|x|x.checked_add(row.checked_add(stack)?.max(result)))
        .ok_or_else(||"E_LIMIT: action alignment workspace".into())
}
pub(super) fn align(law:&Motion,trajectory:&[[f64;16]],b:&mut Budget<'_>)->Result<Option<Vec<f64>>>{
    let n=law.tracks.len();let m=trajectory.len().saturating_sub(1);
    if m<3||n<2{return Ok(None)}
    let depth=(usize::BITS-n.leading_zeros())as usize+1;
    if memory(n,m,depth)? > b.limits.memory_bytes{
        return Err("E_RESOURCE_EXHAUSTED: action alignment row and clocks".into())
    }
    let mut row=Vec::new();row.try_reserve_exact(m)?;row.resize(m,UNKNOWN);
    let mut stack=Vec::new();stack.try_reserve_exact(depth)?;
    stack.push(Region{top:0,left:0,bottom:n-1,right:m-1,initial:None});
    let mut clock=Vec::new();clock.try_reserve_exact(n+1)?;clock.resize(n+1,0.);clock[n]=m as f64;
    let mut comparison=Some(Comparison::default());
    while let Some(r)=stack.pop(){
        b.check()?;
        if r.top==r.bottom{continue}
        if r.left==r.right{
            // Only vertical steps can connect the two selected endpoints.
            b.charge((r.bottom-r.top)as u64,0)?;
            for block in clock[r.top+1..=r.bottom].chunks_mut(4096){b.check()?;block.fill(r.left as f64+0.5);}
            continue
        }
        let end=forward(law,trajectory,&mut row,r,comparison.as_mut(),b)?;
        if let Some(stats)=comparison.take(){
            if stats.coverage<m.div_ceil(2)||!end.cost.is_finite()||end.cost>=stats.equal*0.9{return Ok(None)}
        }
        let edge=end.edge.filter(|e|end.cost.is_finite()&&e.cost.is_finite()&&e.column>=r.left&&e.column<=r.right)
            .ok_or("E_INTEGRITY: missing Motion path crossing")?;
        let i=r.split();
        let j=edge.column.checked_sub(usize::from(!edge.vertical)).filter(|&j|j>=r.left)
            .ok_or("E_INTEGRITY: Motion path column")?;
        clock[i]=edge.column as f64+if edge.vertical{0.5}else{0.};
        if stack.len()+2>depth{return Err("E_INTEGRITY: Motion traceback depth".into())}
        stack.push(Region{top:i,left:edge.column,bottom:r.bottom,right:r.right,initial:Some(edge.cost)});
        stack.push(Region{top:r.top,left:r.left,bottom:i-1,right:j,initial:r.initial});
    }
    drop(row);drop(stack);
    if clock.windows(2).any(|p|p[0]>p[1]){return Err("E_INTEGRITY: nonmonotone action correspondence".into())}
    let mut result=Vec::new();result.try_reserve_exact(m+1)?;
    for k in 0..=m{
        if k%4096==0{b.check()?}
        let p=k as f64*n as f64/m as f64;
        let a=(p as usize).min(n-1);let f=p-a as f64;
        result.push(clock[a]*(1.-f)+clock[a+1]*f);
    }
    Ok(Some(result))
}

#[cfg(test)]
mod tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    // Former full matrix strictly as a small-case reference. This is not
    // available to production callers.
    fn rectangular(law:&Motion,trajectory:&[[f64;16]],b:&mut Budget<'_>)->Result<Option<Vec<f64>>>{
        let n=law.tracks.len();let m=trajectory.len()-1;
        let cells=n.checked_mul(m).ok_or("E_LIMIT: event alignment")?;
        if m<3{return Ok(None)}
        let mut parent=vec![0u8;cells];let mut previous=vec![f64::INFINITY;m];
        let mut current=previous.clone();let mut equal=0.;let mut coverage=0usize;
        for (i,row) in law.tracks.iter().enumerate(){
            b.charge(256*m as u64,0)?;
            let source=activity(row);
            current.fill(f64::INFINITY);
            for j in 0..m{
                if j%1024==0{b.check()?}
                let x=(i as f64+0.5)/n as f64;
                let y=(j as f64+0.5)/m as f64;
                if (x-y).abs()>0.34{continue}
                let target=std::array::from_fn(|k|(trajectory[j+1][k]-trajectory[j][k]).max(0.));
                let score=distance(&source,&target);
                let d=score.unwrap_or(0.5);
                if i==((2*j+1)*n/(2*m)).min(n-1){equal+=d;coverage+=usize::from(score.is_some());}
                let mut best=if i==0&&j==0{0.}else if i>0&&j>0{previous[j-1]}else{f64::INFINITY};
                let mut direction=0;
                if previous[j]+0.015<best{best=previous[j]+0.015;direction=1;}
                if j>0&&current[j-1]+0.015<best{best=current[j-1]+0.015;direction=2;}
                current[j]=best+d+0.1*(x-y).abs();
                parent[i*m+j]=direction;
            }
            std::mem::swap(&mut previous,&mut current);
        }
        if coverage*2<m||!previous[m-1].is_finite()||previous[m-1]>=equal*0.9{return Ok(None)}
        let mut clock=vec![0.;n+1];clock[n]=m as f64;
        let(mut i,mut j)=(n-1,m-1);
        while i>0||j>0{
            let dir=parent[i*m+j];
            if dir!=2{
                if i==0{return Err("E_INTEGRITY: event row".into())}
                clock[i]=if dir==0{j as f64}else{j as f64+0.5};
                i-=1;
            }
            if dir!=1{j=j.checked_sub(1).ok_or("E_INTEGRITY: event column")?;}
        }
        if clock.windows(2).any(|p|p[0]>p[1]){return Err("E_INTEGRITY: nonmonotone action correspondence".into())}
        let result=(0..=m).map(|k|{
            let p=k as f64*n as f64/m as f64;
            let a=(p as usize).min(n-1);let f=p-a as f64;
            clock[a]*(1.-f)+clock[a+1]*f
        }).collect();
        Ok(Some(result))
    }

    fn cases(n:usize,m:usize,shift:usize)->(Motion,Vec<[f64;16]>){
        let tracks=(0..n).map(|i|{
            let mut row=vec![Some([0.,0.]);16];
            row[i*3/n]=Some([0.125,0.]);
            row
        }).collect();
        let law=Motion{kind:"Motion".into(),fps:24,tracks,phase:(0..=n).map(|i|i as f64/n as f64).collect(),
            correspondence:Some(1),cycle:None,coupling:None,adaptive_anchors:None};
        let mut trajectory=vec![[0.;16];m+1];
        for i in 0..m{
            let k=(i.saturating_sub(shift)*3/m).min(2);
            trajectory[i+1]=trajectory[i];
            trajectory[i+1][k]+=1.;
        }
        (law,trajectory)
    }
    #[test]
    fn rolling_crossings_retain_old_decisions_and_floating_clocks(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000_000,..Default::default()},&cancel);
        let mut matched=0;
        for n in [3,7,18,24,29,40]{
            for m in [3,7,18,23,24,32,41]{
                for shift in [0,m/6,m/4]{
                    let (law,target)=cases(n,m,shift);
                    let result=align(&law,&target,&mut b).unwrap();
                    assert_eq!(result,rectangular(&law,&target,&mut b).unwrap());
                    matched+=usize::from(result.is_some());
                }
            }
        }
        assert!(matched>0);
    }
    #[test]
    fn memory_depends_on_clocks_and_one_row_not_cartesian_size(){
        let n=8_000;let m=24_000;
        let depth=(usize::BITS-(n as usize).leading_zeros())as usize+1;
        let needed=memory(n,m,depth).unwrap();
        assert!(needed<2<<20);
        let (law,target)=cases(24,24,4);
        let cancel=AtomicBool::new(false);
        let need=memory(24,24,6).unwrap();
        let mut b=Budget::new(Limits{memory_bytes:need-1,work:100_000_000,..Default::default()},&cancel);
        assert!(align(&law,&target,&mut b).is_err());
        let mut b=Budget::new(Limits{memory_bytes:need,work:100_000_000,..Default::default()},&cancel);
        assert!(align(&law,&target,&mut b).unwrap().is_some());
    }
}
