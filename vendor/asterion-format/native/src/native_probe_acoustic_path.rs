//! Observe complete, cropped channel signals, with time displacement charged
//! separately from spectrum and recurrence. No transcript or note labels
//! are inferred by matching a reference.
use super::*;

struct Cell{bands:[f64;12],power:f64}
fn trace(samples:&[f64],rate:usize,voice:bool,b:&mut Budget<'_>)->Result<Vec<Cell>>{
    if !(8000..=192000).contains(&rate){return Err("E_SHAPE: unsupported probe sample clock".into())}
    let length=samples.len();
    let width=length.min(if voice{rate/40}else{rate/12});
    let cells=(length/(width/3).max(1)).clamp(4,64);
    let mut trace=Vec::with_capacity(cells);
    let mut total=0.;
    let bins=if voice{36}else{48};
    let mut taper=Vec::with_capacity(width);
    b.charge(width as u64*128,0)?;
    for i in 0..width{taper.push(0.5-0.5*libm::cos(std::f64::consts::TAU*i as f64/(width-1)as f64));}
    let mut window=vec![0.;width];
    for i in 0..cells{
        b.charge(width as u64*32,0)?;
        let start=(length-width)*i/(cells-1);
        let part=&samples[start..start+width];
        let dc=part.iter().sum::<f64>()/width as f64;
        for ((item,x),weight) in window.iter_mut().zip(part).zip(&taper){*item=(x-dc)*weight;}
        let power=window.iter().map(|x|x*x).sum::<f64>();
        total+=power;
        let mut bands=[0.;12];
        for k in 0..bins{
            b.charge(width as u64*8+256,0)?;
            // E05 pools octaves. E06 keeps ordered acoustic bands so a
            // shift in the vocal spectral envelope remains visible.
            let (hz,bin)=if voice{(100.*libm::pow(38.,k as f64/35.),k/3)}
                else{(110.*libm::pow(2.,k as f64/12.),k%12)};
            let coeff=2.*libm::cos(std::f64::consts::TAU*hz/rate as f64);
            let(mut x,mut y)=(0.,0.);
            for &sample in &window{let z=sample+coeff*x-y;y=x;x=z;}
            bands[bin]+=(x*x+y*y-coeff*x*y).max(0.);
        }
        let sum=bands.iter().sum::<f64>();
        for x in &mut bands{*x=libm::sqrt(*x/sum.max(1e-18));}
        trace.push(Cell{bands,power});
    }
    for cell in &mut trace{cell.power=libm::sqrt(cell.power/total.max(1e-18));}
    Ok(trace)
}
fn distance(x:&Cell,y:&Cell)->f64{
    let spectral=x.bands.iter().zip(y.bands).map(|(a,z)|(a-z).powi(2)).sum::<f64>();
    0.5*spectral+(x.power-y.power).abs()
}

fn align(a:&[Cell],z:&[Cell],b:&mut Budget<'_>)->Result<[f64;3]>{
    let n=a.len();let m=z.len();
    let mut costs=vec![f64::INFINITY;n*m];let mut prev=vec![0u8;n*m];
    for i in 0..n{
        b.charge(m as u64*160,0)?;
        for j in 0..m{
            let k=i*m+j;
            let drift=(i as f64/(n-1)as f64-j as f64/(m-1)as f64).abs();
            let local=distance(&a[i],&z[j])+drift;
            if k==0{costs[0]=local;continue}
            // Include every endpoint. Horizontal/vertical moves pay a cost
            // so a repeated frame cannot erase missing musical material.
            if i>0&&j>0{costs[k]=costs[k-m-1];}
            if i>0&&costs[k-m]+0.125<costs[k]{prev[k]=1;costs[k]=costs[k-m]+0.125;}
            if j>0&&costs[k-1]+0.125<costs[k]{prev[k]=2;costs[k]=costs[k-1]+0.125;}
            costs[k]+=local;
        }
    }
    let(mut i,mut j)=(n-1,m-1);let mut path=Vec::new();
    let mut spectral=0.;let mut drift=0.;
    loop{
        spectral+=distance(&a[i],&z[j]);
        drift+=(i as f64/(n-1)as f64-j as f64/(m-1)as f64).abs();
        path.push((i,j));
        if i==0&&j==0{break}
        match prev[i*m+j]{1=>i-=1,2=>j-=1,_=>{i-=1;j-=1;}}
    }
    let mut recurrence=0.;let mut count=0;
    for (index,&(i,j)) in path.iter().enumerate(){
        b.charge(index as u64*256,0)?;
        for &(u,v) in &path[..index]{
            recurrence+=(distance(&a[i],&a[u])-distance(&z[j],&z[v])).abs();count+=1;
        }
    }
    Ok([spectral/path.len()as f64,drift/path.len()as f64,recurrence/count as f64])
}
pub(super) fn observe(out:&[f64],reference:&[f64],rate:usize,voice:bool,b:&mut Budget<'_>)->Result<[f64;3]>{
    if b.limits.memory_bytes<1<<20{return Err("E_RESOURCE_EXHAUSTED: alignment window".into())}
    let a=trace(out,rate,voice,b)?;let z=trace(reference,rate,voice,b)?;
    align(&a,&z,b)
}
