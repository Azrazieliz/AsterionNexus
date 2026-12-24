//! Exact objective reduction and f64 adjoints over immutable numerical pages.
use super::*;
use super::paged::Pages;
fn cross_stats(p:&mut Pages<'_>,row:usize,col:usize,n:usize,inner:usize,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    b.charge(bytes(n,4)?,c)?;let mut max=f64::NEG_INFINITY;
    for k in 0..n{max=max.max(p.get(0,(row*n+k)*inner+col,b,c)?);}
    let mut sum=0.0;for k in 0..n{sum+=libm::exp(p.get(0,(row*n+k)*inner+col,b,c)?-max);}
    Ok([max,sum])
}
fn cosine_stats(p:&mut Pages<'_>,row:usize,col:usize,n:usize,inner:usize,epsilon:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;4]>{
    b.charge(bytes(n,24)?,c)?;let(mut aa,mut zz,mut az)=(0.0,0.0,0.0);
    for k in 0..n{let i=(row*n+k)*inner+col;let a=p.get(0,i,b,c)?;let z=p.get(1,i,b,c)?;aa+=a*a;zz+=z*z;az+=a*z;}
    let a=libm::sqrt(aa);let z=libm::sqrt(zz);let denominator=a.max(epsilon)*z.max(epsilon);
    Ok([aa,a,az/denominator,denominator])
}
fn cached<const N:usize>(cache:&mut BTreeMap<usize,[f64;N]>,key:usize,make:impl FnOnce()->Result<[f64;N]>)->Result<[f64;N]>{
    if let Some(v)=cache.get(&key){return Ok(*v);}let value=make()?;
    if cache.len()>=64{if let Some(first)=cache.keys().next().copied(){cache.remove(&first);}}cache.insert(key,value);Ok(value)
}
pub(super) fn run(store:&dyn CheckpointStorage,prediction:&Value,target:&Value,validity:Option<&Value>,prior:Option<&Value>,objective:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Value)>{
    let kind=field(objective,"kind")?;let weight=number(objective,"weight",1.0)?;if weight<=0.0{return Err("E_MODEL: positive objective weight".into());}
    let shape=integers(&prediction["shape"])?;let size=extent(&shape)?;
    validate_image_protection_evidence(&shape,target,validity,objective)?;
    let protection=image_protection(&shape,objective)?;
    let mut records=vec![prediction,target];let mask=validity.map(|v|{let i=records.len();records.push(v);i});let previous=prior.map(|v|{let i=records.len();records.push(v);i});
    if prediction["dtype"]!="f32le"||target["dtype"]!="f32le"||validity.is_some_and(|v|v["dtype"]!="f32le"){return Err("E_TYPE: actual paged objective input representation".into());}
    if let Some(prior)=prior{if integers(&prior["shape"])?!=shape||prior["dtype"]!="f64le"{return Err("E_INTEGRITY: previous objective adjoint topology".into());}}
    let mut p=Pages::new(store,&records,b,c)?;b.reserve(64<<10)?;b.charge(bytes(size,32)?,c)?;
    let mut loss=0.0;
    if kind=="spatial_gradient"{
        if integers(&target["shape"])?!=shape{return Err("E_MODEL: spatial gradient target shape".into());}
        let layout=SpatialGradient::new(&shape,objective)?;
        let per_channel=if let Some(record)=validity{let mask_shape=integers(&record["shape"])?;let exact=mask_shape==shape;
            if !exact&&mask_shape.as_slice()!=layout.mask_shape(&shape){return Err("E_EVIDENCE: spatial gradient validity topology".into());}exact}else{false};
        fn valid(p:&mut Pages<'_>,mask:Option<usize>,layout:SpatialGradient,per_channel:bool,i:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
            let v=if let Some(k)=mask{p.get(k,if per_channel{i}else{layout.mask(i)},b,c)?}else{1.0};if !(0.0..=1.0).contains(&v){return Err("E_EVIDENCE: spatial gradient validity".into());}Ok(v)
        }
        fn residual(p:&mut Pages<'_>,i:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{Ok(p.get(0,i,b,c)?-p.get(1,i,b,c)?)}
        let mut divisor=0.0;
        for i in 0..size{if i%16384==0{b.charge(1,c)?;}let a=valid(&mut p,mask,layout,per_channel,i,b,c)?;let r=residual(&mut p,i,b,c)?;
            for j in layout.neighbours(i)[..2].iter().flatten().copied(){let w=a.min(valid(&mut p,mask,layout,per_channel,j,b,c)?);let delta=r-residual(&mut p,j,b,c)?;loss+=w*delta*delta;divisor+=w;}
        }
        if divisor<=0.0||!divisor.is_finite(){return Err("E_EVIDENCE: spatial gradient has no observed pair".into());}
        let factor=weight/divisor;loss*=factor;if !loss.is_finite(){return Err("E_NUMERIC: spatial gradient loss".into());}
        let record=store.write_f64_blocks(&shape,&mut |start,n,b,c|{
            let mut out=Vec::new();out.try_reserve_exact(n)?;
            for i in start..start+n{if i%16384==0{b.charge(1,c)?;}let a=valid(&mut p,mask,layout,per_channel,i,b,c)?;let r=residual(&mut p,i,b,c)?;let mut gradient=0.0;
                for j in layout.neighbours(i).iter().flatten().copied(){gradient+=2.0*factor*a.min(valid(&mut p,mask,layout,per_channel,j,b,c)?)*(r-residual(&mut p,j,b,c)?);}
                if let Some(j)=previous{gradient+=p.get(j,i,b,c)?;}out.push(gradient);
            }Ok(out)
        },b,c)?;
        return Ok((loss,record));
    }
    let record=if kind=="cross_entropy"{
        if validity.is_some(){return Err("E_MODEL: categorical acquisition validity uses its exact ignore_index".into());}
        let axis=integer(objective,"class_axis")?;if axis>=shape.len(){return Err("E_MODEL: class axis".into());}
        let mut reduced=shape.clone();let classes=reduced.remove(axis);
        if integers(&target["shape"])?!=reduced{return Err("E_MODEL: class label topology".into());}
        let outer=extent(&shape[..axis])?;let inner=extent(&shape[axis+1..])?;let ignore=objective["ignore_index"].as_i64().unwrap_or(-100);
        let mut valid=0u64;let mut stats=BTreeMap::<usize,[f64;2]>::new();
        for row in 0..outer{for col in 0..inner{let key=row*inner+col;let label=p.get(1,key,b,c)?;
            if label.fract()!=0.0{return Err("E_TYPE: actual integer class label".into());}if label==ignore as f64{continue;}
            if label<0.0||label>=classes as f64{return Err("E_TYPE: actual class label outside the declared vocabulary".into());}
            let[max,sum]=cross_stats(&mut p,row,col,classes,inner,b,c)?;
            loss+=libm::log(sum)+max-p.get(0,(row*classes+label as usize)*inner+col,b,c)?;valid=valid.checked_add(1).ok_or("E_LIMIT: class labels")?;
        }}
        if valid==0{return Err("E_EVIDENCE: objective has no actual class labels".into());}
        loss=loss*weight/valid as f64;let scale=weight/valid as f64;
        store.write_f64_blocks(&shape,&mut |start,n,b,c|{
            let mut out=Vec::new();out.try_reserve_exact(n)?;
            for i in start..start+n{b.charge(1,c)?;let row=i/(classes*inner);let col=i%inner;let key=row*inner+col;let label=p.get(1,key,b,c)?;
                let gradient=if label==ignore as f64{0.0}else{
                    let [max,sum]=cached(&mut stats,key,||cross_stats(&mut p,row,col,classes,inner,b,c))?;
                    (libm::exp(p.get(0,i,b,c)?-max)/sum-if (i/inner)%classes==label as usize{1.0}else{0.0})*scale
                };
                out.push(if let Some(j)=previous{p.get(j,i,b,c)?+gradient}else{gradient});
            }Ok(out)
        },b,c)?
    }else{
        if integers(&target["shape"])?!=shape{return Err("E_MODEL: objective targets cannot silently broadcast".into());}
        let axis=if kind=="cosine"{let i=integer(objective,"axis")?;if i>=shape.len(){return Err("E_MODEL: cosine feature axis".into());}Some(i)}else{None};
        let mut reduced=shape.clone();if let Some(i)=axis{reduced.remove(i);}
        let count=extent(&reduced)?;
        let divisor=if let Some(j)=mask{
            let expected=protection.as_ref().map(|layout|&layout.mask_shape[..]).unwrap_or(&reduced);
            if integers(&validity.ok_or("E_INVARIANT: objective mask")?["shape"])?.as_slice()!=expected{return Err("E_EVIDENCE: actual validity topology".into());}
            let mut sum=0.0;for i in 0..extent(expected)?{if i%8192==0{b.charge(1,c)?;}let v=p.get(j,i,b,c)?;if !(0.0..=1.0).contains(&v){return Err("E_EVIDENCE: actual validity weights".into());}sum+=v;}
            sum*protection.map_or(1.0,|layout|layout.channels as f64)
        }else{count as f64};
        if divisor<=0.0||!divisor.is_finite(){return Err("E_EVIDENCE: objective validity has no observed elements".into());}
        if let Some(axis)=axis{
            let outer=extent(&shape[..axis])?;let width=shape[axis];let inner=extent(&shape[axis+1..])?;
            let epsilon=number(objective,"epsilon",1e-8)?;if epsilon<=0.0{return Err("E_MODEL: positive cosine floor".into());}
            let mut stats=BTreeMap::<usize,[f64;4]>::new();
            for row in 0..outer{for col in 0..inner{
                let [_,_,cosine,_]=cosine_stats(&mut p,row,col,width,inner,epsilon,b,c)?;
                let factor=(if let Some(j)=mask{p.get(j,row*inner+col,b,c)?}else{1.0})*weight/divisor;
                loss+=factor*(1.0-cosine);
            }}
            store.write_f64_blocks(&shape,&mut |start,n,b,c|{
                let mut out=Vec::new();out.try_reserve_exact(n)?;
                for i in start..start+n{b.charge(1,c)?;let row=i/(width*inner);let col=i%inner;let key=row*inner+col;
                    let [aa,a,cosine,denominator]=cached(&mut stats,key,||cosine_stats(&mut p,row,col,width,inner,epsilon,b,c))?;
                    let factor=(if let Some(j)=mask{p.get(j,key,b,c)?}else{1.0})*weight/divisor;
                    let grad=factor*(-p.get(1,i,b,c)?/denominator+if a>=epsilon{cosine*p.get(0,i,b,c)?/aa}else{0.0});
                    out.push(if let Some(j)=previous{p.get(j,i,b,c)?+grad}else{grad});
                }Ok(out)
            },b,c)?
        }else{
            let delta=number(objective,"delta",1.0)?;if kind=="huber"&&delta<=0.0{return Err("E_MODEL: positive Huber delta".into());}
            store.write_f64_blocks(&shape,&mut |start,n,b,c|{
                let mut out=Vec::new();out.try_reserve_exact(n)?;
                for i in start..start+n{if i%16384==0{b.charge(1,c)?;}
                    let a=p.get(0,i,b,c)?;let z=p.get(1,i,b,c)?;let d=a-z;
                    let(value,derivative)=match kind{
                        "mse"=>(d*d,2.0*d),"l1"=>(d.abs(),if d>0.0{1.0}else if d<0.0{-1.0}else{0.0}),
                        "huber"=>if d.abs()<=delta{(0.5*d*d,d)}else{(delta*(d.abs()-0.5*delta),delta*d.signum())},
                        "binary_cross_entropy"=>{if !(0.0..=1.0).contains(&z){return Err("E_EVIDENCE: binary label outside its actual domain".into());}
                            (a.max(0.0)-a*z+libm::log1p(libm::exp(-a.abs())),1.0/(1.0+libm::exp(-a))-z)},
                        _=>return Err("E_CAPABILITY: unsupported actual acquisition objective".into()),
                    };
                    let index=protection.map_or(i,|layout|layout.index(i));
                    let factor=(if let Some(j)=mask{p.get(j,index,b,c)?}else{1.0})*weight/divisor;
                    loss+=value*factor;let grad=derivative*factor;out.push(if let Some(j)=previous{p.get(j,i,b,c)?+grad}else{grad});
                }Ok(out)
            },b,c)?
        }
    };
    if !loss.is_finite(){return Err("E_NUMERIC: paged objective loss".into());}Ok((loss,record))
}
