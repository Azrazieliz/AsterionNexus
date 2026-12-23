//! Reversible translation estimates on opaque observed projections.
//! Never extrapolate through a failed match or assume the camera was fixed.
use super::*;

struct Match { pixel:[i32;2], shift:[f64;2], margin:f64 }
fn search(a:&[u8],z:&[u8],x:i32,y:i32,b:&mut Budget<'_>)->Result<Option<Match>>{
    if !(2..=29).contains(&x)||!(2..=29).contains(&y){return Ok(None)}
    // The existing motion representation admits at most a quarter of the
    // observed extent per interval. Compare all alternatives in that domain.
    b.charge(17*17*25*18,0)?;
    let mut surface=[[u32::MAX;17];17];
    let mut best=(u32::MAX,0usize,0usize);
    for (v,row) in surface.iter_mut().enumerate(){
        let ty=y+v as i32-8;
        if !(2..=29).contains(&ty){continue}
        for (u,cell) in row.iter_mut().enumerate(){
            let tx=x+u as i32-8;
            if !(2..=29).contains(&tx){continue}
            let mut cost=0u32;
            for dy in -2..=2{for dx in -2..=2{
                let i=4*((y+dy)*32+x+dx)as usize;
                let j=4*((ty+dy)*32+tx+dx)as usize;
                for c in 0..3{cost+=a[i+c].abs_diff(z[j+c])as u32;}
            }}
            *cell=cost;
            if cost<best.0{best=(cost,u,v);}
        }
    }
    let (low,u,v)=best;
    if low>=75*40{return Ok(None)}
    let mut competitor=u32::MAX;
    for (j,row) in surface.iter().enumerate(){
        for (i,&cost) in row.iter().enumerate(){
            if i.abs_diff(u).max(j.abs_diff(v))>1{competitor=competitor.min(cost);}
        }
    }
    if competitor==u32::MAX||competitor<=low+75{return Ok(None)}
    let correction=|left:u32,right:u32|->Option<f64>{
        if left==low||right==low{return None}
        if left==u32::MAX||right==u32::MAX||low==0{return Some(0.)}
        let (l,r)=((left-low)as f64,(right-low)as f64);
        Some(0.5*(l-r)/(l+r))
    };
    // Reject ties even along diagonals. Flat and repetitive patches cannot
    // yield a trajectory through an arbitrary tie-breaking order.
    for j in v.saturating_sub(1)..=(v+1).min(16){
        for i in u.saturating_sub(1)..=(u+1).min(16){
            if (i,j)!=(u,v)&&surface[j][i]==low{return Ok(None)}
        }
    }
    let Some(cx)=correction(if u>0{surface[v][u-1]}else{u32::MAX},if u<16{surface[v][u+1]}else{u32::MAX})else{return Ok(None)};
    let Some(cy)=correction(if v>0{surface[v-1][u]}else{u32::MAX},if v<16{surface[v+1][u]}else{u32::MAX})else{return Ok(None)};
    let pixel=[u as i32-8,v as i32-8];
    Ok(Some(Match{pixel,shift:[pixel[0]as f64+cx,pixel[1]as f64+cy],margin:(competitor-low)as f64/75.}))
}

pub(super) fn reciprocal(a:&[u8],z:&[u8],x:i32,y:i32,b:&mut Budget<'_>)->Result<Option<([f64;2],f64)>>{
    let Some(f)=search(a,z,x,y,b)?else{return Ok(None)};
    let Some(r)=search(z,a,x+f.pixel[0],y+f.pixel[1],b)?else{return Ok(None)};
    let error=(0..2).map(|i|(f.shift[i]+r.shift[i]).abs()).sum::<f64>();
    if error>1.{return Ok(None)}
    Ok(Some((std::array::from_fn(|i|(f.shift[i]-r.shift[i])*0.5),f.margin.min(r.margin))))
}

pub(super) fn coordination(vectors:&[Option<[f64;2]>],margins:&[Option<f64>],b:&mut Budget<'_>)->Result<Value>{
    coordination_radius(vectors,margins,1./32.,b)
}
pub(super) fn coordination_radius(vectors:&[Option<[f64;2]>],margins:&[Option<f64>],radius:f64,b:&mut Budget<'_>)->Result<Value>{
    b.charge(8192,0)?;
    let drift:[f64;2]=std::array::from_fn(|i|{
        let mut v=vectors.iter().flatten().map(|p|p[i]).collect::<Vec<_>>();
        v.sort_by(f64::total_cmp);(v[(v.len()-1)/2]+v[v.len()/2])*0.5
    });
    let relative=vectors.iter().map(|p|p.map(|d|[d[0]-drift[0],d[1]-drift[1]])).collect::<Vec<_>>();
    let mut groups=Vec::new();let mut seen=[false;16];
    for start in 0..16usize{
        if seen[start]||relative[start].is_none(){continue}
        let mut group=vec![start];seen[start]=true;
        let mut at=0;
        while at<group.len(){
            let i=group[at];at+=1;
            let Some(v)=relative[i]else{continue};
            for j in 0..16usize{
                if seen[j]||(i/4).abs_diff(j/4)+(i%4).abs_diff(j%4)!=1{continue}
                let Some(w)=relative[j]else{continue};
                if (v[0]-w[0]).hypot(v[1]-w[1])<=radius{seen[j]=true;group.push(j);}
            }
        }
        groups.push(group);
    }
    Ok(json!({"medianDisplacement":drift,"relative":relative,"adjacentGroups":groups,
        "distinctMatchMargins":margins,"cameraMotionKnown":false}))
}
