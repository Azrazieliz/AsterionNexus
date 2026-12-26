//! Device finalization of reductions larger than a complete local tile.
//! Exact global statistics and canonical sums remain f64 (transposed
//! convolution retains its specified f32 scatter rounding). The submitted
//! local Vulkan/QNN operations use real operand slices and independent oracles.
use super::*;
use crate::native_acceleration::{self as device,ReductionControls};
#[derive(Default)]
pub(super) struct ReductionCache{rows:BTreeMap<usize,[f64;4]>}
impl ReductionCache{
    fn fetch(&mut self,key:usize,make:impl FnOnce()->Result<[f64;4]>)->Result<[f64;4]>{
        if let Some(v)=self.rows.get(&key){return Ok(*v);}let v=make()?;
        if self.rows.len()>=64{if let Some(key)=self.rows.keys().next().copied(){self.rows.remove(&key);}}
        self.rows.insert(key,v);Ok(v)
    }
}
fn tile_count(count:usize,b:&Budget)->usize{((b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(2<<20)/128)as usize).min(8192).min(count)}
fn statistics(op:&str,start:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,gi:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<([f64;4],usize,usize,usize)>{
    if op=="softmax"{
        let axis=integer(attrs,"axis")?;let width=shape[axis];let inner=extent(&shape[axis+1..])?;
        let row=start/(width*inner);let lane=start%inner;let key=row*inner+lane;
        let mut maximum=f32::NEG_INFINITY;for k in 0..width{if k%4096==0{b.charge(1,c)?;}maximum=maximum.max(p.get(0,(row*width+k)*inner+lane,b,c)?as f32);}
        count_work(width,12,b,c)?;let mut normalizer=0.0;let mut gradient_normalizer=0.0;let mut maximum64=f64::NEG_INFINITY;
        // The backward reference intentionally performs its subtraction in
        // f64 while the forward reference performs f32 subtraction.
        for k in 0..width{maximum64=maximum64.max(p.get(0,(row*width+k)*inner+lane,b,c)?);}
        for k in 0..width{let i=(row*width+k)*inner+lane;let x=p.get(0,i,b,c)?;
            normalizer+=libm::exp(if gi.is_some(){x-maximum64}else{(x as f32-maximum)as f64});}
        if let Some(g)=gi{for k in 0..width{let i=(row*width+k)*inner+lane;gradient_normalizer+=p.get(g,i,b,c)?*libm::exp(p.get(0,i,b,c)?-maximum64)/normalizer;}}
        return Ok(([if gi.is_some(){maximum64}else{maximum as f64},normalizer,gradient_normalizer,0.0],key,if inner==1{width-start%width}else{1},inner));
    }
    let spatial=if op=="group_norm"{extent(&s[0][2..])?}else{1};
    let width=if op=="group_norm"{s[0][1]/integer(attrs,"groups")?*spatial}else{*s[0].last().ok_or("E_MODEL: split RMS width")?};
    let row=start/width;let base=row*width;let mut mean=0.0;let mut variance=0.0;
    if op=="group_norm"{for k in 0..width{if k%4096==0{b.charge(1,c)?;}mean+=p.get(0,base+k,b,c)?;}mean/=width as f64;}
    count_work(width,24,b,c)?;
    for k in 0..width{let x=p.get(0,base+k,b,c)?;variance+=(x-mean).powi(2);}variance/=width as f64;
    let epsilon=number(attrs,"epsilon",if op=="group_norm"{1e-5}else{1e-6})?;let denominator=libm::sqrt(variance+epsilon);let inverse=1.0/denominator;
    let mut dot=0.0;let mut weighted=0.0;
    if let Some(g)=gi{
        for k in 0..width{let index=base+k;let x=p.get(0,index,b,c)?;let grad=p.get(g,index,b,c)?;
            let channel=if op=="group_norm"{index/spatial%s[0][1]}else{k};let scale=p.get(1,channel,b,c)?;
            if op=="group_norm"{dot+=grad*scale;weighted+=grad*scale*(x-mean)*inverse;}else{dot+=grad*scale*x;}
        }dot/=width as f64;weighted/=width as f64;
    }
    let control=if op=="group_norm"{[mean,inverse,if gi.is_some(){dot}else{denominator},weighted]}else{[inverse,dot,denominator,0.0]};
    Ok((control,row,width-start%width,spatial))
}
fn stat_key(op:&str,start:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value)->Result<(usize,usize,usize)>{
    if op=="softmax"{let axis=integer(attrs,"axis")?;let width=shape[axis];let inner=extent(&shape[axis+1..])?;Ok((start/(width*inner)*inner+start%inner,if inner==1{width-start%width}else{1},inner))}
    else{let spatial=if op=="group_norm"{extent(&s[0][2..])?}else{1};
        let width=if op=="group_norm"{s[0][1]/integer(attrs,"groups")?*spatial}else{*s[0].last().ok_or("E_MODEL: split normalization width")?};Ok((start/width,width-start%width,spatial))}
}
fn stat_tile(op:&str,start:usize,count:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,gi:Option<usize>,mapping:&[Option<usize>],cache:&mut ReductionCache,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    let(key,available,spatial)=stat_key(op,start,s,shape,attrs)?;
    let n=tile_count(count.min(available),b);if n==0{return Ok(None);}
    let control=cache.fetch(key,||Ok(statistics(op,start,s,shape,attrs,p,gi,b,c)?.0))?;
    b.reserve((n as u64).checked_mul(96).ok_or("E_LIMIT: global reduction tile buffers")?)?;
    let mut x=Vec::with_capacity(n);let mut w=Vec::with_capacity(n);let mut bias=Vec::with_capacity(n);let mut g=Vec::with_capacity(n);
    let mut expected=Vec::with_capacity(n);let mut dx=Vec::with_capacity(n);let mut dw=Vec::with_capacity(n);let mut db=Vec::with_capacity(n);
    for i in start..start+n{b.charge(1,c)?;let value=p.get(0,i,b,c)?;x.push(value as f32);
        let upstream=if let Some(j)=gi{let z=p.get(j,i,b,c)?;g.push(z);z}else{0.0};
        match op{
            "softmax"=>{let prob=libm::exp(if gi.is_some(){value-control[0]}else{(value as f32-control[0]as f32)as f64})/control[1];expected.push(prob);dx.push(prob*(upstream-control[2]));},
            "rms_norm"=>{let width=*s[0].last().ok_or("E_MODEL: RMS width")?;let scale=p.get(1,i%width,b,c)?;w.push(scale as f32);
                // Forward reference divides rather than multiplying by its
                // rounded reciprocal; the publication uses the global oracle.
                expected.push(value/control[2]*scale);dx.push(upstream*scale*control[0]-value*control[1]*control[0].powi(3));dw.push(upstream*value*control[0]);},
            "group_norm"=>{let channel=i/spatial%s[0][1];let scale=p.get(1,channel,b,c)?;let z=p.get(2,channel,b,c)?;
                w.push(scale as f32);bias.push(z as f32);let normalized=(value-control[0])*control[1];
                expected.push(if gi.is_none(){(value-control[0])/control[2]*scale+z}else{normalized*scale+z});dx.push(control[1]*(upstream*scale-control[2]-normalized*control[3]));dw.push(upstream*normalized);db.push(upstream);},
            _=>return Err("E_INVARIANT: global reduction tile".into())
        }
    }
    let mut local=attrs.clone();let mut args=vec![Tensor::new(if op=="group_norm"{vec![1,n,1]}else if op=="rms_norm"{vec![1,n]}else{vec![n]},x)?];
    if op=="softmax"{local["axis"]=json!(0);}else{args.push(Tensor::new(vec![n],w)?);}
    if op=="group_norm"{local["groups"]=json!(1);args.push(Tensor::new(vec![n],bias)?);}
    let refs=args.iter().collect::<Vec<_>>();
    if gi.is_none(){
        // The global reference has already been calculated in original reduction
        // order. Compare at the exact f32 publication boundary.
        for v in &mut expected{*v=(*v as f32)as f64;}
        let actual=device::reduction_tile_proposal(op,&refs,&local,None,None,&expected,ReductionControls(control),b,c)?;
        let result=actual.unwrap_or_else(||expected.iter().map(|v|*v as f32).collect());Ok(Some((n,result)))
    }else{
        let all=[dx,dw,db];for(arg,values)in all.iter().take(args.len()).enumerate(){if mapping[arg].is_some(){
            let _actual=device::reduction_tile_proposal(op,&refs,&local,Some(arg),Some(&g),values,ReductionControls(control),b,c)?;
        }}Ok(Some((n,Vec::new())))
    }
}
fn attention_tile(start:usize,count:usize,s:&[Vec<usize>],attrs:&Value,p:&mut Pages<'_>,gi:Option<usize>,mapping:&[Option<usize>],cache:&mut ReductionCache,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    let(n,width,keys)=(s[0][1],s[0][2],s[1][1]);let heads=integer(attrs,"heads")?;let d=width/heads;
    let batch=start/(n*width);let row=start/width%n;let head=start%width/d;let feature=start%d;let key=(batch*n+row)*heads+head;
    let causal=attrs["causal"].as_bool().unwrap_or(false);let end=p.attention_key_end(s,b,c)?;
    let live=if causal{end.min(row+1)}else{end};
    let lanes=tile_count((d-feature).min(count).min(128),b);if lanes==0{return Ok(None);}
    if live==0{return Ok(Some((lanes,if gi.is_none(){vec![0.0;lanes]}else{Vec::new()})));}
    let inner=((b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(2<<20)/128)/(lanes as u64+1)).min(live as u64).min(512)as usize;
    if inner==0{return Ok(None);}
    let [max,sum,mean,_]=cache.fetch(key,||{
        let(max,sum)=attention_stats(p,s,batch,head,row,heads,causal,gi.is_some(),b,c)?;
        let mut mean=0.0;if let Some(g)=gi{if max!=f64::NEG_INFINITY{for col in 0..live{
            let probability=libm::exp(dot_logit(p,s,batch,head,row,col,heads,causal,true,b,c)?-max)/sum;let mut dp=0.0;
            count_work(d,2,b,c)?;for i in 0..d{dp+=p.get(g,(batch*n+row)*width+head*d+i,b,c)?*p.get(2,(batch*keys+col)*width+head*d+i,b,c)?;}mean+=probability*dp;
        }}}Ok([max,sum,mean,0.0])
    })?;
    if max==f64::NEG_INFINITY{return Ok(Some((lanes,if gi.is_none(){vec![0.0;lanes]}else{Vec::new()})));}
    b.reserve((lanes as u64).checked_mul(64).ok_or("E_LIMIT: attention lane state")?)?;
    let mut total=vec![0.0;lanes];let mut local=attrs.clone();local["heads"]=json!(1);local["causal"]=json!(false);
    let scale=1.0/libm::sqrt(d as f64);
    for base in (0..live).step_by(inner){
        let take=(live-base).min(inner);
        b.with_live_scope(|b|{
            b.reserve((take as u64).checked_mul(lanes as u64+1).and_then(|v|v.checked_mul(64)).ok_or("E_LIMIT: attention reduction tile")?)?;
            let mut q=Vec::with_capacity(lanes);let mut k=Vec::with_capacity(take*lanes);let mut v=Vec::with_capacity(take*lanes);
            let mut g=Vec::with_capacity(lanes);let mut prob=Vec::with_capacity(take);let mut delta=Vec::with_capacity(take);
            for f in 0..lanes{let i=(batch*n+row)*width+head*d+feature+f;q.push(p.get(0,i,b,c)?as f32);if let Some(j)=gi{g.push(p.get(j,i,b,c)?);}}
            for col in base..base+take{
                let probability=libm::exp(dot_logit(p,s,batch,head,row,col,heads,causal,gi.is_some(),b,c)?-max)/sum;prob.push(probability);
                if let Some(j)=gi{let mut dp=0.0;count_work(d,2,b,c)?;
                    for i in 0..d{dp+=p.get(j,(batch*n+row)*width+head*d+i,b,c)?*p.get(2,(batch*keys+col)*width+head*d+i,b,c)?;}delta.push(probability*(dp-mean)*scale);}
                for f in 0..lanes{let i=(batch*keys+col)*width+head*d+feature+f;k.push(p.get(1,i,b,c)?as f32);v.push(p.get(2,i,b,c)?as f32);}
            }
            let q=Tensor::new(vec![1,1,lanes],q)?;let k=Tensor::new(vec![1,take,lanes],k)?;let v=Tensor::new(vec![1,take,lanes],v)?;
            let control=ReductionControls([0.0;4]);
            if gi.is_none(){
                let coefficients=Tensor::new(vec![1,1,1,take],prob.iter().map(|v|*v as f32).collect())?;
                let mut expected=vec![0.0;lanes];count_work(take*lanes,3,b,c)?;
                for f in 0..lanes{for col in 0..take{let z=prob[col]*v.values[col*lanes+f]as f64;expected[f]+=z;total[f]+=z;}}
                let _actual=device::reduction_tile_proposal("attention",&[&q,&k,&v,&coefficients],&local,None,None,&expected,control,b,c)?;
            }else{
                for arg in 0..3{if mapping[arg].is_none(){continue;}let coefficient=if arg==2{&prob}else{&delta};
                    let coefficients=Tensor::new(vec![1,1,1,take],coefficient.iter().map(|v|*v as f32).collect())?;
                    let expected=match arg{
                        0=>{let mut dx=vec![0.0;lanes];for f in 0..lanes{for col in 0..take{dx[f]+=delta[col]*k.values[col*lanes+f]as f64;}}dx},
                        1=>(0..take*lanes).map(|i|delta[i/lanes]*q.values[i%lanes]as f64).collect(),
                        2=>(0..take*lanes).map(|i|prob[i/lanes]*g[i%lanes]).collect(),_=>unreachable!()};
                    let _actual=device::reduction_tile_proposal("attention",&[&q,&k,&v,&coefficients],&local,Some(arg),Some(&g),&expected,control,b,c)?;
                }
            }Ok(())
        })?;
    }
    if gi.is_some(){return Ok(Some((lanes,Vec::new())));}
    let result=total.into_iter().map(|v|v as f32).collect::<Vec<_>>();if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: split attention output".into());}Ok(Some((lanes,result)))
}
fn convolution_tile(op:&str,start:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,gi:Option<usize>,mapping:&[Option<usize>],b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    let transposed=op=="conv_transpose";let input=&s[0][2..];let output=&shape[2..];let kernel=&s[1][2..];
    let stride=integers(&attrs["stride"])?;let pad=integers(&attrs["padding"])?;
    let ins=extent(input)?;let outs=extent(output)?;let ks=extent(kernel)?;let(ic,oc)=(s[0][1],shape[1]);
    let batch=start/(oc*outs);let channel=start/outs%oc;let coord=coordinates(start%outs,output);let is=strides(input);let kstr=strides(kernel);
    let mut lower=Vec::new();let mut sizes=Vec::new();let mut empty=false;
    if transposed{for axis in 0..input.len(){let target=coord[axis].checked_add(pad[axis]).ok_or("E_LIMIT: split transpose coordinate")?;
        let lo=target.saturating_sub(kernel[axis]-1).div_ceil(stride[axis]);let hi=(target/stride[axis]).min(input[axis]-1);
        if lo>hi{empty=true;break;}lower.push(lo);sizes.push(hi-lo+1);}}
    let inner=if transposed{if empty{0}else{extent(&sizes)?}}else{ks};
    let total=ic.checked_mul(inner).ok_or("E_LIMIT: split convolution terms")?;
    let cap=tile_count(total.max(1).min(8192),b);if cap==0{return Ok(None);}
    let bias=if s.len()==3{p.get(2,channel,b,c)?}else{0.0};let mut sum=bias;let mut scatter=bias as f32;
    let upstream=gi.map(|g|p.get(g,start,b,c)).transpose()?.unwrap_or(0.0);
    let local=json!({"stride":[1],"padding":[0]});
    for base in (0..total.max(1)).step_by(cap){
        let take=(total.max(1)-base).min(cap);
        b.with_live_scope(|b|{
            b.reserve((take as u64).checked_mul(96).ok_or("E_LIMIT: convolution split buffers")?)?;
            let mut x=Vec::with_capacity(take);let mut w=Vec::with_capacity(take);let mut valid=Vec::with_capacity(take);
            for term in base..base+take{b.charge(1,c)?;
                if total==0{valid.push(false);x.push(0.0);w.push(p.get(1,channel*ks,b,c)?as f32);continue;}
                let ch=term/inner;let k=term%inner;
                if !transposed{
                    let src=conv_source(&coord,&coordinates(k,kernel),&stride,&pad,input);valid.push(src.is_some());
                    x.push(if let Some(src)=src{p.get(0,(batch*ic+ch)*ins+offset(&src,&is),b,c)?as f32}else{0.0});
                    w.push(p.get(1,(channel*ic+ch)*ks+k,b,c)?as f32);
                }else{valid.push(true);let mut src=coordinates(k,&sizes);for axis in 0..src.len(){src[axis]+=lower[axis];}
                    let kc=src.iter().enumerate().map(|(a,v)|coord[a]+pad[a]-v*stride[a]).collect::<Vec<_>>();
                    x.push(p.get(0,(batch*ic+ch)*ins+offset(&src,&is),b,c)?as f32);w.push(p.get(1,(ch*oc+channel)*ks+offset(&kc,&kstr),b,c)?as f32);}
            }
            let a=Tensor::new(vec![1,take,1],x)?;let weight=Tensor::new(if transposed{vec![take,1,1]}else{vec![1,take,1]},w)?;
            let bt=if s.len()==3{Some(Tensor::new(vec![1],vec![if base==0{bias as f32}else{0.0}])?)}else{None};
            let mut args=vec![&a,&weight];if let Some(bias)=&bt{args.push(bias);}
            if gi.is_none(){
                let mut exact=bt.as_ref().map_or(0.0,|t|t.values[0]as f64);let mut partial=exact as f32;
                for i in 0..take{if transposed{let z=a.values[i]*weight.values[i];partial+=z;if valid[i]{scatter+=z;}}else{let z=a.values[i]as f64*weight.values[i]as f64;exact+=z;if valid[i]{sum+=z;}}}
                let expected=[if transposed{partial as f64}else{exact}];
                let _actual=device::split_operator_proposal(op,&args,&local,None,None,&expected,b,c)?;
            }else{
                for arg in 0..args.len(){if mapping[arg].is_none()||arg==2&&base!=0{continue;}let expected=match arg{0=>weight.values.iter().map(|v|upstream*(*v as f64)).collect::<Vec<_>>(),
                    1=>a.values.iter().map(|v|upstream*(*v as f64)).collect(),2=>vec![upstream],_=>unreachable!()};
                    let _actual=device::split_operator_proposal(op,&args,&local,Some(arg),Some(&[upstream]),&expected,b,c)?;
                }
            }Ok(())
        })?;
    }
    if gi.is_some(){return Ok(Some((1,Vec::new())));}
    // Preserve exact original reference, including skipped padded terms and
    // transposed convolution's mandated f32 scatter rounding.
    let result=if transposed{scatter}else{sum as f32};if !result.is_finite(){return Err("E_NUMERIC: split convolution result".into());}Ok(Some((1,vec![result])))
}
pub(super) fn forward(op:&str,start:usize,count:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,cache:&mut ReductionCache,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    if !b.acceleration.has_device_route(op,"forward"){return Ok(None);}
    b.with_live_scope(|b|{
        // Share global statistics across successive output windows.
        match op{
            "rms_norm"|"group_norm"|"softmax"=>stat_tile(op,start,count,s,shape,attrs,p,None,&[],cache,b,c),
            "attention"=>attention_tile(start,count,s,attrs,p,None,&[],cache,b,c),
            "conv"|"conv_transpose"=>convolution_tile(op,start,s,shape,attrs,p,None,&[],b,c),
            _=>Ok(None)
        }
    })
}
pub(super) fn backward(op:&str,start:usize,count:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,gi:usize,mapping:&[Option<usize>],cache:&mut ReductionCache,b:&mut Budget,c:&AtomicBool)->Result<Option<usize>>{
    let result=match op{
        "rms_norm"|"group_norm"|"softmax"=>stat_tile(op,start,count,s,shape,attrs,p,Some(gi),mapping,cache,b,c)?,
        "attention"=>attention_tile(start,count,s,attrs,p,Some(gi),mapping,cache,b,c)?,
        "conv"|"conv_transpose"=>convolution_tile(op,start,s,shape,attrs,p,Some(gi),mapping,b,c)?,
        _=>None,
    };
    Ok(result.map(|v|v.0))
}
