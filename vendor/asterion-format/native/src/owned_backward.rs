//! Reverse-mode derivatives of the same generic native primitive algebra used
//! by owned_inference. Domain graphs and objectives are supplied by the file;
//! this module owns no learned topology or parameters. Discrete index/mask
//! operations have explicit zero derivatives, never a fabricated estimator.
use crate::{owned_inference::{Tensor,Budget,extent,integer,integers,number,coordinates,strides,offset,broadcast_index,convolution_offset},Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

fn product(values:&[usize])->Result<u64>{Ok(u64::try_from(extent(values)?)?)}

/// Upstream and input gradient storage belongs to the caller. `add` accumulates
/// one real adjoint into an existing input edge, including repeated edges.
pub(crate) fn backward(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,b:&mut Budget,c:&AtomicBool,
    add:impl FnMut(usize,usize,f64)->Result<()>)->Result<()> {
    backward_with_disjoint_bias(op,args,out,g,attrs,false,b,c,add)
}
pub(crate) fn backward_with_disjoint_bias(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,
    disjoint_bias:bool,b:&mut Budget,c:&AtomicBool,mut add:impl FnMut(usize,usize,f64)->Result<()>)->Result<()> {
    if g.len()!=out.values.len()||g.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual finite output adjoint required".into());}
    if crate::owned_inference::primitive_shape(op,args,attrs)?!=out.shape{return Err("E_MODEL: adjoint forward topology mismatch".into());}
    if let Some(gradients)=crate::native_acceleration::backward(op,args,out,g,attrs,disjoint_bias,b,c)?{
        return b.with_live_scope(|b|{
            let retained=gradients.values.iter().try_fold(0u64,|sum,row|->Result<u64>{
                sum.checked_add(product(&[row.capacity(),8])?).ok_or_else(||"E_LIMIT: retained accelerator adjoints".into())
            })?;
            b.reserve(retained)?;
            for(argument,values)in gradients.values.into_iter().enumerate(){
                for(index,value)in values.into_iter().enumerate(){add(argument,index,value)?;}
            }
            if gradients.exact_host_linear_bias{
                let before=b.work;let start=std::time::Instant::now();
                exact_linear_bias(g,args[2].values.len(),b,c,&mut add)?;
                b.acceleration.record_reference("linear.bias","backward",start.elapsed().as_nanos().min(u64::MAX as u128)as u64,b.work.saturating_sub(before));
                b.acceleration.record_acquired_qnn_adjoint();
            }
            Ok(())
        });
    }
    let before=b.work;let start=std::time::Instant::now();let result=backward_reference(op,args,out,g,attrs,b,c,add);
    b.acceleration.record_reference(op,"backward",start.elapsed().as_nanos().min(u64::MAX as u128)as u64,b.work.saturating_sub(before));result
}

/// Fast destination routing for three *distinct* existing attention edges.
/// The ordinary accelerator dispatch and exact reference loop stay in force;
/// only repeated string-keyed gradient-map lookups are removed.
pub(crate) fn backward_attention_disjoint(args:&[&Tensor],out:&Tensor,g:&[f64],
    attrs:&Value,b:&mut Budget,c:&AtomicBool,mut gradients:[&mut [f64];3])->Result<()>{
    if !(3..=4).contains(&args.len())||gradients.iter().zip(args).any(|(v,t)|v.len()!=t.values.len()){
        return Err("E_MODEL: distinct attention adjoint extent".into());
    }
    backward_with_disjoint_bias("attention",args,out,g,attrs,false,b,c,|argument,index,value|{
        if !value.is_finite(){return Err("E_NUMERIC: nonfinite attention derivative".into());}
        if argument>=3{
            if value!=0.0{return Err("E_INVARIANT: discrete attention mask derivative".into());}
            return Ok(());
        }
        let target=gradients[argument].get_mut(index).ok_or("E_INVARIANT: attention derivative index")?;
        *target+=value;
        if !target.is_finite(){return Err("E_NUMERIC: accumulated attention derivative overflow".into());}
        Ok(())
    })
}

fn exact_linear_bias(g:&[f64],outputs:usize,b:&mut Budget,c:&AtomicBool,
    add:&mut impl FnMut(usize,usize,f64)->Result<()>)->Result<()>{
    if outputs==0||g.len()%outputs!=0{return Err("E_MODEL: linear bias reduction extent".into());}
    // Do not pre-sum or round: add to the existing separate bias edge
    // in the exact row/column order of the generic f64 adjoint.
    for row in g.chunks_exact(outputs){
        b.charge(u64::try_from(outputs)?,c)?;
        for (column,&value) in row.iter().enumerate(){add(2,column,value)?;}
    }
    b.charge(0,c)
}

/// Only derivatives with a computational path to the admitted trainable
/// roster are needed. The selected linear/matmul reductions visit exactly
/// the same summation order as the full reference, without computing the
/// other matrix adjoint or allocating inactive destinations.
pub(crate) fn backward_selected(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,selected:&[bool],
    b:&mut Budget,c:&AtomicBool,mut add:impl FnMut(usize,usize,f64)->Result<()>)->Result<()>{
    if selected.len()!=args.len()||g.len()!=out.values.len()||g.iter().any(|v|!v.is_finite())||
        crate::owned_inference::primitive_shape(op,args,attrs)?!=out.shape{return Err("E_MODEL: selected adjoint topology".into())}
    let before=b.work;let start=std::time::Instant::now();
    if matches!(op,"linear"|"batch_matmul"){b.charge(product(&[g.len(),8])?,c)?;}
    if op=="linear"{
        let x=args[0];let w=args[1];let(outputs,width)=(w.shape[0],w.shape[1]);
        let matrix_work=(selected[0]as usize+selected[1]as usize)*3;
        let bias=args.len()==3&&selected[2];
        for row in 0..x.values.len()/width{
            b.charge(product(&[outputs,width,matrix_work])?.checked_add(if bias{outputs as u64}else{0}).ok_or("E_LIMIT: selected linear adjoint work")?,c)?;
            for column in 0..outputs{
                let value=g[row*outputs+column];if bias{add(2,column,value)?;}
                if matrix_work==0{continue;}
                for inner in 0..width{
                    if selected[0]{add(0,row*width+inner,value*w.values[column*width+inner]as f64)?;}
                    if selected[1]{add(1,column*width+inner,value*x.values[row*width+inner]as f64)?;}
                }
            }
        }
    }else if op=="batch_matmul"{
        let a=args[0];let z=args[1];let(batch,rows,width,columns)=(a.shape[0],a.shape[1],a.shape[2],z.shape[2]);
        let work=(selected[0]as usize+selected[1]as usize)*3;
        if work!=0{for batch in 0..batch{for row in 0..rows{
            b.charge(product(&[width,columns,work])?,c)?;
            for column in 0..columns{let value=g[(batch*rows+row)*columns+column];for inner in 0..width{
                if selected[0]{add(0,(batch*rows+row)*width+inner,value*z.values[(batch*width+inner)*columns+column]as f64)?;}
                if selected[1]{add(1,(batch*width+inner)*columns+column,value*a.values[(batch*rows+row)*width+inner]as f64)?;}
            }}
        }}}
    }else{
        backward_reference_core(op,args,out,g,attrs,Some(selected),b,c,|argument,index,value|{
            let discrete=matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask")||
                op=="embedding"&&argument==0||op=="attention"&&argument==3;
            if selected[argument]||discrete{add(argument,index,value)?;}
            Ok(())
        })?;
    }
    b.acceleration.record_reference(op,"backward-selected",start.elapsed().as_nanos().min(u64::MAX as u128)as u64,b.work.saturating_sub(before));
    Ok(())
}
pub(crate) fn backward_reference(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,b:&mut Budget,c:&AtomicBool,
    add:impl FnMut(usize,usize,f64)->Result<()>)->Result<()>{
    backward_reference_core(op,args,out,g,attrs,None,b,c,add)
}
fn backward_reference_core(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,selected:Option<&[bool]>,b:&mut Budget,c:&AtomicBool,
    mut add:impl FnMut(usize,usize,f64)->Result<()>)->Result<()> {
    let wants=|argument:usize|selected.is_none_or(|mask|mask[argument]);
    if g.len()!=out.values.len()||g.iter().any(|value|!value.is_finite()){return Err("E_NUMERIC: finite adjoint with the exact native output extent required".into());}
    b.charge(product(&[g.len(),8])?,c)?;
    match op{
        "constant"|"position_grid"|"not_equal"|"threshold_mask"=>{},
        "add"|"sub"|"mul"|"div"|"silu"|"sigmoid"|"tanh"|"sin"|"cos"|"exp"|"log"|"sqrt"|"relu"|"softplus"|"clamp"=>{
            let x=args[0];let scalar=number(attrs,"scalar",0.0)?;
            for(index,adjoint)in g.iter().copied().enumerate(){
                if index%65536==0{b.charge(1,c)?;}
                let coordinate=coordinates(index,&out.shape);let xi=broadcast_index(&coordinate,&x.shape);let a=x.values[xi]as f64;
                let yi=args.get(1).map(|y|broadcast_index(&coordinate,&y.shape));let y=yi.map(|i|args[1].values[i]as f64).unwrap_or(scalar);
                let(dx,dy)=match op{
                    "add"=>(1.0,1.0),"sub"=>(1.0,-1.0),"mul"=>(y,a),"div"=>(1.0/y,-a/(y*y)),
                    "silu"=>{let s=1.0/(1.0+libm::exp(-a));(s*(1.0+a*(1.0-s)),0.0)},
                    "sigmoid"=>{let s=1.0/(1.0+libm::exp(-a));(s*(1.0-s),0.0)},
                    "tanh"=>(1.0-libm::tanh(a).powi(2),0.0),"sin"=>(libm::cos(a),0.0),"cos"=>(-libm::sin(a),0.0),
                    "exp"=>(libm::exp(a),0.0),"log"=>(1.0/a,0.0),"sqrt"=>(0.5/libm::sqrt(a),0.0),
                    "relu"=>(if a>0.0{1.0}else{0.0},0.0),"softplus"=>(if a>20.0{1.0}else{1.0/(1.0+libm::exp(-a))},0.0),
                    "clamp"=>(if a>=number(attrs,"min",f32::MIN as f64)?&&a<=number(attrs,"max",f32::MAX as f64)?{1.0}else{0.0},0.0),
                    _=>unreachable!(),
                };
                add(0,xi,adjoint*dx)?;if let Some(yi)=yi{add(1,yi,adjoint*dy)?;}
            }
        },
        "linear"=>{
            let x=args[0];let w=args[1];let(outputs,width)=(w.shape[0],w.shape[1]);
            for row in 0..x.values.len()/width{
                b.charge(product(&[outputs,width,6])?,c)?;
                for column in 0..outputs{let value=g[row*outputs+column];if args.len()==3{add(2,column,value)?;}
                    for inner in 0..width{add(0,row*width+inner,value*w.values[column*width+inner]as f64)?;
                        add(1,column*width+inner,value*x.values[row*width+inner]as f64)?;}
                }
            }
        },
        "batch_matmul"=>{
            let a=args[0];let z=args[1];let(batch,rows,width,columns)=(a.shape[0],a.shape[1],a.shape[2],z.shape[2]);
            for batch in 0..batch{for row in 0..rows{
                b.charge(product(&[width,columns,6])?,c)?;
                for column in 0..columns{let value=g[(batch*rows+row)*columns+column];for inner in 0..width{
                    add(0,(batch*rows+row)*width+inner,value*z.values[(batch*width+inner)*columns+column]as f64)?;
                    add(1,(batch*width+inner)*columns+column,value*a.values[(batch*rows+row)*width+inner]as f64)?;
                }}
            }}
        },
        "rms_norm"=>{
            let x=args[0];let w=args[1];let width=*x.shape.last().ok_or("E_MODEL: RMS norm rank")?;let epsilon=number(attrs,"epsilon",1e-6)?;
            for row in 0..x.values.len()/width{
                let factor=6+7*wants(0)as usize+3*wants(1)as usize;
                b.charge(product(&[width,factor])?,c)?;let start=row*width;
                let square=x.values[start..start+width].iter().map(|x|(*x as f64).powi(2)).sum::<f64>()/width as f64;
                let inverse=1.0/libm::sqrt(square+epsilon);
                let dot=if wants(0){(0..width).map(|i|g[start+i]*w.values[i]as f64*x.values[start+i]as f64).sum::<f64>()/width as f64}else{0.0};
                for i in 0..width{let value=x.values[start+i]as f64;
                    if wants(0){add(0,start+i,g[start+i]*w.values[i]as f64*inverse-value*dot*inverse.powi(3))?;}
                    if wants(1){add(1,i,g[start+i]*value*inverse)?;}
                }
            }
        },
        "group_norm"=>{
            let x=args[0];let w=args[1];let(batch,channels)=(x.shape[0],x.shape[1]);let groups=integer(attrs,"groups")?;
            let spatial=extent(&x.shape[2..])?;let width=channels/groups*spatial;let epsilon=number(attrs,"epsilon",1e-5)?;
            for batch in 0..batch{for group in 0..groups{
                b.charge(product(&[width,24])?,c)?;let start=(batch*groups+group)*width;
                let mean=x.values[start..start+width].iter().map(|x|*x as f64).sum::<f64>()/width as f64;
                let variance=x.values[start..start+width].iter().map(|x|(*x as f64-mean).powi(2)).sum::<f64>()/width as f64;
                let inverse=1.0/libm::sqrt(variance+epsilon);let mut sum=0.0;let mut weighted=0.0;
                for i in 0..width{let channel=group*(channels/groups)+i/spatial;let gradient=g[start+i]*w.values[channel]as f64;
                    sum+=gradient;weighted+=gradient*(x.values[start+i]as f64-mean)*inverse;}
                for i in 0..width{let channel=group*(channels/groups)+i/spatial;let normalized=(x.values[start+i]as f64-mean)*inverse;
                    add(0,start+i,inverse*(g[start+i]*w.values[channel]as f64-sum/width as f64-normalized*weighted/width as f64))?;
                    add(1,channel,g[start+i]*normalized)?;add(2,channel,g[start+i])?;
                }
            }}
        },
        "unit_norm"=>{
            let x=args[0];let width=*x.shape.last().ok_or("E_MODEL: unit norm rank")?;let epsilon=number(attrs,"epsilon",1e-12)?;
            if epsilon<=0.0{return Err("E_MODEL: positive native normalization floor".into());}
            for row in 0..x.values.len()/width{b.charge(product(&[width,12])?,c)?;let start=row*width;
                let norm=libm::sqrt(x.values[start..start+width].iter().map(|v|(*v as f64).powi(2)).sum::<f64>());let length=norm.max(epsilon);
                let dot=(0..width).map(|i|g[start+i]*x.values[start+i]as f64).sum::<f64>();
                for i in 0..width{add(0,start+i,g[start+i]/length-if norm>=epsilon{x.values[start+i]as f64*dot/length.powi(3)}else{0.0})?;}
            }
        },
        "softmax"=>{
            let x=args[0];let axis=integer(attrs,"axis")?;let outer=extent(&x.shape[..axis])?;let n=x.shape[axis];let inner=extent(&x.shape[axis+1..])?;
            for row in 0..outer{for column in 0..inner{b.charge(product(&[n,12])?,c)?;
                let maximum=(0..n).map(|k|x.values[(row*n+k)*inner+column]as f64).fold(f64::NEG_INFINITY,f64::max);
                let sum=(0..n).map(|k|libm::exp(x.values[(row*n+k)*inner+column]as f64-maximum)).sum::<f64>();
                let dot=(0..n).map(|k|{let i=(row*n+k)*inner+column;g[i]*libm::exp(x.values[i]as f64-maximum)/sum}).sum::<f64>();
                for k in 0..n{let i=(row*n+k)*inner+column;add(0,i,libm::exp(x.values[i]as f64-maximum)/sum*(g[i]-dot))?;}
            }}
        },
        "attention"=>{
            let(q,k,v)=(args[0],args[1],args[2]);let(batch,queries,width,keys)=(q.shape[0],q.shape[1],q.shape[2],k.shape[1]);
            let heads=integer(attrs,"heads")?;let d=width/heads;let scale=1.0/libm::sqrt(d as f64);let causal=attrs["causal"].as_bool().unwrap_or(false);
            // The forward kernel already clips the causally inaccessible
            // suffix and a shared all-PAD tail. Those positions are exactly
            // zero-probability adjoints: do not scatter billions of zero
            // contributions during native training. Preserve original
            // strides, key order and f64 reductions of every live edge.
            let mask=args.get(3).copied();
            let mut end=keys;
            if let Some(mask)=mask.filter(|m|m.shape==[1,1,1,keys]){
                b.charge(keys as u64,c)?;
                end=mask.values.iter().rposition(|v|*v!=0.0).map_or(0,|i|i+1);
            }
            let qk=wants(0)||wants(1);let value_path=wants(2);
            let per_column=9+(if qk{6}else{0})+3*(wants(0)as usize+wants(1)as usize+value_path as usize);
            let scratch=product(&[end,if qk{16}else{8}])?;b.reserve(scratch)?;
            let result=(||->Result<()>{
                let mut probabilities=vec![f64::NEG_INFINITY;end];
                let mut products=vec![0.0;if qk{end}else{0}];
                for batch in 0..batch{for head in 0..heads{for row in 0..queries{
                    let columns=if causal{end.min(row+1)}else{end};
                    b.charge(product(&[columns.max(1),d,per_column])?,c)?;
                    let probability=&mut probabilities[..columns];let dp=&mut products[..if qk{columns}else{0}];
                    probability.fill(f64::NEG_INFINITY);dp.fill(0.0);
                    let qstart=(batch*queries+row)*width+head*d;
                    let kstart=batch*keys*width+head*d;
                    let shared=mask.filter(|v|v.shape==[1,1,1,keys]);let query=&q.values[qstart..qstart+d];
                    for column in 0..columns{
                        if shared.is_some_and(|v|v.values[column]==0.0)||shared.is_none()&&mask.is_some_and(|mask|mask.values[broadcast_index(&[batch,head,row,column],&mask.shape)]==0.0){continue;}
                        let key=kstart+column*width;
                        let mut dot=0.0;for(&a,&z)in query.iter().zip(&k.values[key..key+d]){dot+=a as f64*z as f64;}
                        probability[column]=dot*scale;
                    }
                    let maximum=probability.iter().copied().fold(f64::NEG_INFINITY,f64::max);if maximum==f64::NEG_INFINITY{continue;}
                    let sum=probability.iter_mut().map(|p|{*p=libm::exp(*p-maximum);*p}).sum::<f64>();for p in probability.iter_mut(){*p/=sum;}
                    for column in 0..columns{
                        // A masked or numerically zero probability cannot
                        // contribute to any of the three differentiable edges.
                        if probability[column]==0.0{continue;}
                        let key=kstart+column*width;
                        for i in 0..d{let qi=qstart+i;let ki=key+i;
                            if qk{dp[column]+=g[qi]*v.values[ki]as f64;}
                            if value_path{add(2,ki,probability[column]*g[qi])?;}
                        }
                    }
                    if !qk{continue;}
                    let mean=probability.iter().zip(dp.iter()).map(|(p,d)|p*d).sum::<f64>();
                    for column in 0..columns{
                        if probability[column]==0.0{continue;}
                        let gradient=probability[column]*(dp[column]-mean)*scale;let key=kstart+column*width;
                        for i in 0..d{let qi=qstart+i;let ki=key+i;
                            if wants(0){add(0,qi,gradient*k.values[ki]as f64)?;}
                            if wants(1){add(1,ki,gradient*q.values[qi]as f64)?;}
                        }
                    }
                }}}Ok(())
            })();b.release(scratch);result?;
        },
        "conv"|"conv_transpose"=>{
            let(x,w)=(args[0],args[1]);let transposed=op=="conv_transpose";
            let stride=integers(&attrs["stride"])?;let padding=integers(&attrs["padding"])?;let kernel=&w.shape[2..];let kernel_size=extent(kernel)?;
            let(input_channels,output_channels)=(x.shape[1],out.shape[1]);let in_spatial=extent(&x.shape[2..])?;let out_spatial=extent(&out.shape[2..])?;
            let in_stride=strides(&x.shape[2..]);let out_stride=strides(&out.shape[2..]);
            if args.len()==3&&wants(2){for batch in 0..x.shape[0]{for oc in 0..output_channels{for index in 0..out_spatial{add(2,oc,g[(batch*output_channels+oc)*out_spatial+index])?;}}}}
            if !wants(0)&&!wants(1){return Ok(())}
            let factor=6+3*(wants(0)as usize+wants(1)as usize);
            if transposed{
                for batch in 0..x.shape[0]{for ic in 0..input_channels{for index in 0..in_spatial{
                    b.charge(product(&[output_channels,kernel_size,factor])?,c)?;let coordinate=coordinates(index,&x.shape[2..]);let xi=(batch*input_channels+ic)*in_spatial+index;
                    for oc in 0..output_channels{for ki in 0..kernel_size{
                        if let Some(target)=convolution_offset(&coordinate,ki,kernel,&stride,&padding,&out.shape[2..],&out_stride){let oi=(batch*output_channels+oc)*out_spatial+target;let wi=(ic*output_channels+oc)*kernel_size+ki;
                            if wants(0){add(0,xi,g[oi]*w.values[wi]as f64)?;}
                            if wants(1){add(1,wi,g[oi]*x.values[xi]as f64)?;}}
                    }}
                }}}
            }else{
                for batch in 0..x.shape[0]{for oc in 0..output_channels{for index in 0..out_spatial{
                    b.charge(product(&[input_channels,kernel_size,factor])?,c)?;let coordinate=coordinates(index,&out.shape[2..]);let oi=(batch*output_channels+oc)*out_spatial+index;
                    for ic in 0..input_channels{for ki in 0..kernel_size{
                        if let Some(source)=convolution_offset(&coordinate,ki,kernel,&stride,&padding,&x.shape[2..],&in_stride){let xi=(batch*input_channels+ic)*in_spatial+source;let wi=(oc*input_channels+ic)*kernel_size+ki;
                            if wants(0){add(0,xi,g[oi]*w.values[wi]as f64)?;}
                            if wants(1){add(1,wi,g[oi]*x.values[xi]as f64)?;}}
                    }}
                }}}
            }
        },
        "reshape"=>{for(i,value)in g.iter().copied().enumerate(){add(0,i,value)?;}},
        "transpose"=>{
            let permutation=integers(&attrs["permutation"])?;let stride=strides(&args[0].shape);
            for(i,value)in g.iter().copied().enumerate(){let target=coordinates(i,&out.shape);let mut source=vec![0;target.len()];for(axis,p)in permutation.iter().copied().enumerate(){source[p]=target[axis];}add(0,offset(&source,&stride),value)?;}
        },
        "expand"=>{for(i,value)in g.iter().copied().enumerate(){add(0,broadcast_index(&coordinates(i,&out.shape),&args[0].shape),value)?;}},
        "concat"=>{
            let axis=integer(attrs,"axis")?;let outer=extent(&out.shape[..axis])?;let inner=extent(&out.shape[axis+1..])?;let mut index=0;
            for row in 0..outer{for(argument,tensor)in args.iter().enumerate(){let size=tensor.shape[axis]*inner;for item in 0..size{add(argument,row*size+item,g[index])?;index+=1;}}}
        },
        "slice"|"pad"=>{
            let start=integers(&attrs["start"])?;let stride=strides(&args[0].shape);
            for(i,value)in g.iter().copied().enumerate(){let mut coordinate=coordinates(i,&out.shape);let mut inside=true;
                for axis in 0..coordinate.len(){if op=="slice"{coordinate[axis]+=start[axis];}
                    else if coordinate[axis]<start[axis]||coordinate[axis]-start[axis]>=args[0].shape[axis]{inside=false;break;}
                    else{coordinate[axis]-=start[axis];}}
                if inside{add(0,offset(&coordinate,&stride),value)?;}
            }
        },
        "embedding"=>{
            let width=args[1].shape[1];for(index,token)in args[0].values.iter().copied().enumerate(){
                b.charge(width as u64,c)?;for feature in 0..width{add(1,token as usize*width+feature,g[index*width+feature])?;}
            }
        },
        "adaptive_avg_pool"=>{
            let x=args[0];let(batch,length,width,output)=(x.shape[0],x.shape[1],x.shape[2],integer(attrs,"length")?);
            for batch in 0..batch{for row in 0..output{let start=row*length/output;let end=((row+1)*length).div_ceil(output);
                b.charge(product(&[end-start,width,3])?,c)?;for column in 0..width{let value=g[(batch*output+row)*width+column]/(end-start)as f64;
                    for position in start..end{add(0,(batch*length+position)*width+column,value)?;}
                }
            }}
        },
        "time_embedding"=>{
            let width=integer(attrs,"width")?;let scale=number(attrs,"scale",1000.0)?;
            for(row,time)in args[0].values.iter().copied().enumerate(){b.charge(product(&[width,8])?,c)?;let mut derivative=0.0;
                for pair in 0..width/2{let frequency=libm::exp(-libm::log(10000.0)*(2*pair)as f64/width as f64)*scale;let phase=time as f64*frequency;
                    derivative+=frequency*(g[row*width+2*pair]*libm::cos(phase)-g[row*width+2*pair+1]*libm::sin(phase));}
                add(0,row,derivative)?;
            }
        },
        "bilinear"=>{
            let x=args[0];let(batch,channels,height,width)=(out.shape[0],out.shape[1],out.shape[2],out.shape[3]);let(ih,iw)=(x.shape[2],x.shape[3]);
            for batch in 0..batch{for channel in 0..channels{for y in 0..height{b.charge(product(&[width,16])?,c)?;for z in 0..width{
                let fy=((y as f64+0.5)*ih as f64/height as f64-0.5).max(0.0);let fx=((z as f64+0.5)*iw as f64/width as f64-0.5).max(0.0);
                let y0=(fy.floor()as usize).min(ih-1);let x0=(fx.floor()as usize).min(iw-1);let y1=(y0+1).min(ih-1);let x1=(x0+1).min(iw-1);
                let(dy,dx)=(fy-y0 as f64,fx-x0 as f64);let base=(batch*channels+channel)*ih*iw;let value=g[((batch*channels+channel)*height+y)*width+z];
                for(index,weight)in [(y0*iw+x0,(1.0-dy)*(1.0-dx)),(y0*iw+x1,(1.0-dy)*dx),(y1*iw+x0,dy*(1.0-dx)),(y1*iw+x1,dy*dx)]{add(0,base+index,value*weight)?;}
            }}}}
        },
        _=>return Err("E_CAPABILITY: the owned forward primitive has no admitted native derivative".into()),
    }Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use serde_json::json;
    fn t(shape:&[usize],values:&[f32])->Tensor{Tensor::new(shape.to_vec(),values.to_vec()).unwrap()}
    fn directional(op:&str,arguments:Vec<Tensor>,attrs:Value,discrete:&[usize]){
        let cancelled=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let references=arguments.iter().collect::<Vec<_>>();
        let output=crate::owned_inference::primitive(op,&references,&attrs,&mut b,&cancelled).unwrap();
        let incoming=(0..output.values.len()).map(|i|0.25+(i%5)as f64*0.13).collect::<Vec<_>>();
        let mut derivatives=arguments.iter().map(|value|vec![0.0;value.values.len()]).collect::<Vec<_>>();
        backward(op,&references,&output,&incoming,&attrs,&mut b,&cancelled,|argument,index,value|{derivatives[argument][index]+=value;Ok(())}).unwrap();
        for argument in 0..arguments.len(){
            if discrete.contains(&argument){assert!(derivatives[argument].iter().all(|value|*value==0.0));continue;}
            for index in 0..arguments[argument].values.len(){
                let mut plus=arguments.clone();let mut minus=arguments.clone();let step=0.002f32;
                plus[argument].values[index]+=step;minus[argument].values[index]-=step;
                let a=crate::owned_inference::primitive(op,&plus.iter().collect::<Vec<_>>(),&attrs,&mut b,&cancelled).unwrap();
                let z=crate::owned_inference::primitive(op,&minus.iter().collect::<Vec<_>>(),&attrs,&mut b,&cancelled).unwrap();
                let delta=(plus[argument].values[index]-minus[argument].values[index])as f64;
                let observed=a.values.iter().zip(&z.values).zip(&incoming).map(|((a,z),g)|(*a as f64-*z as f64)*g/delta).sum::<f64>();
                let predicted=derivatives[argument][index];
                assert!((observed-predicted).abs()<=0.008*(1.0+observed.abs()+predicted.abs()),"{op} input {argument} at {index}: {observed} versus {predicted}");
            }
        }
    }
    #[test]
    fn primitive_adjoints_match_independent_finite_perturbations(){
        for op in ["add","sub","mul","div"]{directional(op,vec![t(&[2,2],&[0.4,0.7,1.3,1.8]),t(&[2],&[0.6,1.1])],json!({}),&[]);}
        for op in ["silu","sigmoid","tanh","sin","cos","exp","log","sqrt","relu","softplus","clamp"]{
            directional(op,vec![t(&[3],&[0.4,0.7,1.3])],json!({"min":0.5,"max":1.0}),&[]);
        }
        directional("linear",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2]),t(&[2,2],&[0.2,0.8,-0.4,0.6]),t(&[2],&[0.1,-0.2])],json!({}),&[]);
        directional("batch_matmul",vec![t(&[1,2,2],&[0.3,-0.5,0.7,1.2]),t(&[1,2,2],&[0.2,0.8,-0.4,0.6])],json!({}),&[]);
        directional("rms_norm",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2]),t(&[2],&[0.8,1.2])],json!({"epsilon":1e-4}),&[]);
        directional("group_norm",vec![t(&[1,2,2],&[0.3,-0.5,0.7,1.2]),t(&[2],&[0.8,1.2]),t(&[2],&[0.1,-0.2])],json!({"groups":1,"epsilon":1e-4}),&[]);
        directional("softmax",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({"axis":1}),&[]);
        directional("unit_norm",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({"epsilon":1e-6}),&[]);
        directional("attention",vec![t(&[1,2,2],&[0.3,-0.5,0.7,1.2]),t(&[1,2,2],&[0.2,0.8,-0.4,0.6]),
            t(&[1,2,2],&[0.9,-0.2,0.4,0.1]),t(&[1,1,2,2],&[1.0,0.0,1.0,1.0])],json!({"heads":1,"causal":false}),&[3]);
        for op in ["conv","conv_transpose"]{
            directional(op,vec![t(&[1,1,3],&[0.3,-0.5,0.7]),t(&[1,1,2],&[0.2,0.8]),t(&[1],&[0.1])],json!({"stride":[1],"padding":[0]}),&[]);
        }
        directional("reshape",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({"shape":[4]}),&[]);
        directional("transpose",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({"permutation":[1,0]}),&[]);
        directional("expand",vec![t(&[1,2],&[0.3,-0.5])],json!({"shape":[3,2]}),&[]);
        directional("concat",vec![t(&[1,2],&[0.3,-0.5]),t(&[1,1],&[0.7])],json!({"axis":1}),&[]);
        directional("slice",vec![t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({"shape":[1,2],"start":[1,0]}),&[]);
        directional("pad",vec![t(&[1,2],&[0.3,-0.5])],json!({"shape":[2,3],"start":[1,1]}),&[]);
        directional("embedding",vec![t(&[3],&[1.0,0.0,1.0]),t(&[2,2],&[0.3,-0.5,0.7,1.2])],json!({}),&[0]);
        directional("adaptive_avg_pool",vec![t(&[1,3,2],&[0.3,-0.5,0.7,1.2,-0.2,0.9])],json!({"length":2}),&[]);
        directional("time_embedding",vec![t(&[2],&[0.3,0.7])],json!({"width":4,"scale":1.0}),&[]);
        directional("bilinear",vec![t(&[1,1,2,2],&[0.3,-0.5,0.7,1.2])],json!({"height":3,"width":3}),&[]);
    }
    #[test]
    fn exact_hybrid_bias_adds_to_the_existing_edge_in_reference_order()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<20,1<<20);
        let mut destination=1.0f64;
        exact_linear_bias(&[1e16,-1e16,0.5],1,&mut budget,&cancel,&mut |arg,index,value|{
            assert_eq!((arg,index),(2,0));destination+=value;Ok(())
        })?;
        assert_eq!(destination,0.5);
        Ok(())
    }

    // Historical dense reduction, deliberately independent of the clipped
    // implementation and destination routing above. Preserve even preexisting
    // gradient contributions so shared graph accumulation remains exact.
    fn dense_attention_gradients(args:&[&Tensor],g:&[f64],heads:usize,causal:bool,mut out:[Vec<f64>;3])->[Vec<f64>;3]{
        let(q,k,v)=(args[0],args[1],args[2]);
        let(batch,queries,width,keys)=(q.shape[0],q.shape[1],q.shape[2],k.shape[1]);
        let d=width/heads;let scale=1.0/libm::sqrt(d as f64);
        for b in 0..batch{for h in 0..heads{for row in 0..queries{
            let mut probabilities=vec![f64::NEG_INFINITY;keys];let mut dp=vec![0.0;keys];
            for column in 0..keys{
                if causal&&column>row{continue;}
                if args.get(3).is_some_and(|mask|mask.values[broadcast_index(&[b,h,row,column],&mask.shape)]==0.0){continue;}
                let mut dot=0.0;for f in 0..d{dot+=q.values[(b*queries+row)*width+h*d+f]as f64*k.values[(b*keys+column)*width+h*d+f]as f64;}
                probabilities[column]=dot*scale;
            }
            let maximum=probabilities.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            if maximum==f64::NEG_INFINITY{continue;}
            let sum=probabilities.iter_mut().map(|p|{*p=libm::exp(*p-maximum);*p}).sum::<f64>();
            for p in &mut probabilities{*p/=sum;}
            for column in 0..keys{for f in 0..d{
                let qi=(b*queries+row)*width+h*d+f;let ki=(b*keys+column)*width+h*d+f;
                dp[column]+=g[qi]*v.values[ki]as f64;out[2][ki]+=probabilities[column]*g[qi];
            }}
            let mean=probabilities.iter().zip(&dp).map(|(p,d)|p*d).sum::<f64>();
            for column in 0..keys{let gradient=probabilities[column]*(dp[column]-mean)*scale;for f in 0..d{
                let qi=(b*queries+row)*width+h*d+f;let ki=(b*keys+column)*width+h*d+f;
                out[0][qi]+=gradient*k.values[ki]as f64;out[1][ki]+=gradient*q.values[qi]as f64;
            }}
        }}}
        out
    }
    #[test]
    fn attention_clipped_suffix_and_direct_edges_preserve_historical_f64_reductions()->Result<()>{
        let c=AtomicBool::new(false);
        let seq=|n:usize,offset:usize|(0..n).map(|i|((i*3+offset)%13)as f32/8.0-0.7).collect::<Vec<_>>();
        let q=t(&[2,5,4],&seq(40,1));let k=t(&[2,7,4],&seq(56,2));let v=t(&[2,7,4],&seq(56,3));
        let mask=t(&[1,1,1,7],&[1.,0.,1.,1.,0.,0.,0.]);
        let row_mask=t(&[1,1,5,7],&(0..35).map(|i|if i%3==0{0.}else{1.}).collect::<Vec<_>>());
        let g=(0..40).map(|i|((i*7)%17)as f64/8.0-1.0).collect::<Vec<_>>();
        let initial=[vec![0.25;q.values.len()],vec![-0.5;k.values.len()],vec![0.75;v.values.len()]];
        for (mask,causal) in [(Some(&mask),true),(Some(&mask),false),(Some(&row_mask),true),(Some(&row_mask),false),(None,true),(None,false)]{
            let mut args=vec![&q,&k,&v];if let Some(mask)=mask{args.push(mask);}
            let attrs=json!({"heads":2,"causal":causal});
            let mut b=Budget::new(1<<24,1<<28);
            let output=crate::owned_inference::primitive("attention",&args,&attrs,&mut b,&c)?;
            let expected=dense_attention_gradients(&args,&g,2,causal,initial.clone());
            let mut actual=initial.clone();let before=b.work;
            backward_reference("attention",&args,&output,&g,&attrs,&mut b,&c,|i,j,x|{actual[i][j]+=x;Ok(())})?;
            for i in 0..3{assert_eq!(actual[i].iter().map(|x|x.to_bits()).collect::<Vec<_>>(),
                expected[i].iter().map(|x|x.to_bits()).collect::<Vec<_>>());}
            if causal||mask.is_some_and(|m|m.shape==[1,1,1,7]){
                let old_work=40*8+2*2*5*7*2*24;
                assert!(b.work-before<old_work,"clipped attention did not reduce metered work");
            }
            let [mut qg,mut kg,mut vg]=initial.clone();
            backward_attention_disjoint(&args,&output,&g,&attrs,&mut b,&c,[&mut qg,&mut kg,&mut vg])?;
            for (direct,old) in [qg,kg,vg].into_iter().zip(expected){
                assert_eq!(direct.iter().map(|x|x.to_bits()).collect::<Vec<_>>(),old.iter().map(|x|x.to_bits()).collect::<Vec<_>>());
            }
        }Ok(())
    }

    #[test]
    fn masked_attention_never_creates_unobserved_gradient(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let args=vec![t(&[1,1,2],&[0.3,0.7]),t(&[1,1,2],&[0.5,0.8]),t(&[1,1,2],&[0.2,0.1]),t(&[1,1,1,1],&[0.0])];
        let refs=args.iter().collect::<Vec<_>>();let attrs=json!({"heads":1});let out=crate::owned_inference::primitive("attention",&refs,&attrs,&mut b,&c).unwrap();
        let mut updates=Vec::new();backward("attention",&refs,&out,&[1.0,1.0],&attrs,&mut b,&c,|i,j,g|{updates.push((i,j,g));Ok(())}).unwrap();
        assert!(updates.is_empty());assert_eq!(out.values,vec![0.0,0.0]);
    }
}
