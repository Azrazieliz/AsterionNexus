//! Complete local subproblems of the original owned operation. Output
//! positions, source windows and upstream values are derived from admitted
//! topology, never from untrusted device parameters. A split adjoint is only
//! a proposal; exact f64 scatter remains the canonical accumulator.
use super::*;
use crate::native_acceleration::{self as device,BilinearWindow};

struct Tile{
    args:Vec<Tensor>,attrs:Value,selected:Vec<usize>,take:usize,window:Option<BilinearWindow>,complete_reference:bool,
}
fn fit(elements:usize,output:usize,reverse:bool,b:&Budget)->bool{
    (elements as u64).checked_mul(if reverse{48}else{16}).and_then(|n|n.checked_add((output as u64).checked_mul(if reverse{32}else{16})?))
        .and_then(|n|n.checked_add(3<<20)).is_some_and(|n|n<=b.max_bytes.saturating_sub(b.live_bytes))
}
fn admit(elements:usize,output:usize,b:&mut Budget)->Result<()>{
    b.reserve((elements as u64).checked_mul(4).and_then(|n|n.checked_add((output as u64).checked_mul(16)?)).and_then(|n|n.checked_add(8192)).ok_or("E_LIMIT: operator tile residency")?)
}
fn gather(p:&mut Pages<'_>,arg:usize,shape:Vec<usize>,mut index:impl FnMut(usize)->Result<Option<usize>>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    let n=extent(&shape)?;let mut values=Vec::new();values.try_reserve_exact(n)?;
    for i in 0..n{if i%4096==0{b.charge(1,c)?;}values.push(if let Some(k)=index(i)?{p.get(arg,k,b,c)?as f32}else{0.0});}
    Tensor::new(shape,values)
}
fn contiguous(p:&mut Pages<'_>,arg:usize,shape:Vec<usize>,start:usize,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    if !b.acceleration.complete_paged_forward(){return gather(p,arg,shape,|i|Ok(Some(start+i)),b,c);}
    let n=extent(&shape)?;let mut values=Vec::new();values.try_reserve_exact(n)?;
    p.append_f32(arg,start,n,&mut values,b,c)?;Tensor::new(shape,values)
}
/// A query block is an actual full attention operation over the same K/V
/// prefix. All heads share the acquired K/V storage rather than gathering
/// them separately per query/head. A causal row-offset is encoded in the
/// actual local mask (not an inferred or changed generation objective).
fn attention_block(start:usize,count:usize,s:&[Vec<usize>],attrs:&Value,p:&mut Pages<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Tile>>{
    let heads=integer(attrs,"heads")?;let width=s[0][2];let queries=s[0][1];let keys=s[1][1];
    if start%width!=0||count<width{return Ok(None);}
    let batch=start/(queries*width);let row=start/width%queries;let causal=attrs["causal"].as_bool().unwrap_or(false);
    let end=p.attention_key_end(s,b,c)?;let mut rows=(count/width).min(queries-row);
    let live_keys=loop{
        let live=if causal{end.min(row+rows)}else{end};if live==0{return Ok(None);}
        let output=rows.checked_mul(width).ok_or("E_LIMIT: complete attention query block")?;
        let mask=if causal||s.len()==4{heads.checked_mul(rows).and_then(|v|v.checked_mul(live)).ok_or("E_LIMIT: complete attention mask")?}else{0};
        let elements=live.checked_mul(width).and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(output)).and_then(|v|v.checked_add(mask)).ok_or("E_LIMIT: complete attention block residency")?;
        // Reserve multiple query rows only within actual physical and
        // arithmetic headroom. There is no permanent query/sequence ceiling.
        let work=(output as u64).checked_mul(live as u64).and_then(|v|v.checked_mul((width/heads)as u64)).and_then(|v|v.checked_mul(256));
        if fit(elements,output,false,b)&&work.is_some_and(|v|v<=b.max_work.saturating_sub(b.work)){
            admit(elements,output,b)?;break live;
        }
        if rows<=1{return Ok(None);}rows=(rows/2).max(1);
    };
    let mut args=Vec::new();
    args.push(contiguous(p,0,vec![1,rows,width],(batch*queries+row)*width,b,c)?);
    for arg in [1,2]{args.push(contiguous(p,arg,vec![1,live_keys,width],batch*keys*width,b,c)?);}
    if causal||s.len()==4{
        let shape=vec![1,heads,rows,live_keys];let total=extent(&shape)?;let mut mask=Vec::new();mask.try_reserve_exact(total)?;
        for h in 0..heads{for q in 0..rows{for k in 0..live_keys{
            if k%1024==0{b.charge(0,c)?;}
            let value=if causal&&k>row+q{0.0}else if s.len()==4{p.get(3,broadcast_index(&[batch,h,row+q,k],&s[3]),b,c)?as f32}else{1.0};
            mask.push(value);
        }}}
        args.push(Tensor::new(shape,mask)?);
    }
    let mut attrs=attrs.clone();attrs["causal"]=json!(false);
    let take=rows*width;Ok(Some(Tile{args,attrs,selected:(0..take).collect(),take,window:None,complete_reference:true}))
}
fn make(op:&str,start:usize,count:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,reverse:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Tile>>{
    if count==0{return Err("E_INVARIANT: empty operator tile".into());}
    let adaptive=!reverse&&b.acceleration.complete_paged_forward();
    if adaptive&&op=="attention"{if let Some(tile)=attention_block(start,count,s,attrs,p,b,c)?{return Ok(Some(tile));}}
    let mut args=Vec::new();let mut local_attrs=attrs.clone();let mut selected=Vec::new();let mut window=None;
    let mut complete_reference=matches!(op,"add"|"sub"|"mul"|"div"|"relu"|"sigmoid"|"silu"|"tanh"|"exp"|"log"|"sqrt"|"sin"|"cos"|"softplus"|"clamp"|"rms_norm"|"group_norm"|"softmax"|"attention");
    let take=match op{
        "add"|"sub"|"mul"|"div"|"relu"|"sigmoid"|"silu"|"tanh"|"exp"|"log"|"sqrt"|"sin"|"cos"|"softplus"|"clamp"=>{
            // Expanded broadcast inputs use their actual per-position values.
            // Cap reverse chunks to avoid quadratic generic scatter kernels.
            let mut n=if adaptive{count}else{count.min(if reverse{1024}else{16384})};
            while !fit(n.checked_mul(s.len()).ok_or("E_LIMIT: elementwise tile")?,n,reverse,b){if n==1{return Ok(None);}n=(n/2).max(1);}
            admit(n*s.len(),n,b)?;
            for(a,sh)in s.iter().enumerate(){
                args.push(if adaptive&&sh.as_slice()==shape{contiguous(p,a,vec![n],start,b,c)?}
                    else{gather(p,a,vec![n],|i|Ok(Some(broadcast_index(&coordinates(start+i,shape),sh))),b,c)?});
            }
            selected.extend(0..n);n
        },
        "rms_norm"=>{
            let width=*s[0].last().ok_or("E_MODEL: RMS tile width")?;let row=start/width;let col=start%width;
            let mut rows=if col==0{let r=(count/width).max(1);if adaptive{r}else{r.min(64)}}else{1};
            rows=rows.min(extent(&s[0])?/width-row);
            while !fit(rows.checked_add(1).and_then(|v|v.checked_mul(width)).ok_or("E_LIMIT: RMS tile")?,rows*width,reverse,b){if rows==1{return Ok(None);}rows=(rows/2).max(1);}
            let n=rows*width;admit(n+width,n,b)?;
            args.push(contiguous(p,0,vec![rows,width],row*width,b,c)?);args.push(contiguous(p,1,vec![width],0,b,c)?);
            let take=(n-col).min(count);selected.extend(col..col+take);take
        },
        "group_norm"=>{
            let spatial=extent(&s[0][2..])?;let groups=integer(attrs,"groups")?;let channels=s[0][1]/groups;
            let width=channels.checked_mul(spatial).ok_or("E_LIMIT: group tile width")?;
            let group=start/width;let col=start%width;
            if !fit(width.checked_add(channels*2).ok_or("E_LIMIT: group tile")?,width,reverse,b){return Ok(None);}
            admit(width+channels*2,width,b)?;let mut local=vec![1,channels];local.extend(&s[0][2..]);
            args.push(contiguous(p,0,local,group*width,b,c)?);let first=(group%groups)*channels;
            args.push(contiguous(p,1,vec![channels],first,b,c)?);args.push(contiguous(p,2,vec![channels],first,b,c)?);
            local_attrs["groups"]=json!(1);let take=(width-col).min(count);selected.extend(col..col+take);take
        },
        "softmax"=>{
            let axis=integer(attrs,"axis")?;let width=shape[axis];let inner=extent(&shape[axis+1..])?;
            let row=start/(width*inner);let lane=start%inner;let level=(start/inner)%width;
            let mut cols=(inner-lane).min(count);if !adaptive{cols=cols.min(256);}
            while !fit(width.checked_mul(cols).ok_or("E_LIMIT: softmax tile")?,width*cols,reverse,b){if cols==1{return Ok(None);}cols=(cols/2).max(1);}
            let n=width*cols;admit(n,n,b)?;
            args.push(gather(p,0,vec![width,cols],|i|Ok(Some((row*width+i/cols)*inner+lane+i%cols)),b,c)?);
            local_attrs["axis"]=json!(0);
            // When the reduction is contiguous, consume the whole remaining
            // segment at once rather than recomputing one row per scalar.
            if inner==1{let take=(width-level).min(count);selected.extend(level..level+take);take}
            else{selected.extend(level*cols..level*cols+cols);cols}
        },
        "attention"=>{
            let heads=integer(attrs,"heads")?;let width=s[0][2];let d=width/heads;let queries=s[0][1];let keys=s[1][1];
            let batch=start/(queries*width);let row=start/width%queries;let head=start%width/d;let feature=start%d;
            let causal=attrs["causal"].as_bool().unwrap_or(false);let end=p.attention_key_end(s,b,c)?;
            let live_keys=if causal{end.min(row+1)}else{end};
            if live_keys==0{return Ok(None);}
            let elements=live_keys.checked_mul(d).and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(d)).and_then(|v|v.checked_add(if s.len()==4{live_keys}else{0})).ok_or("E_LIMIT: attention tile")?;
            if !fit(elements,d,reverse,b){return Ok(None);}
            admit(elements,d,b)?;
            args.push(contiguous(p,0,vec![1,1,d],(batch*queries+row)*width+head*d,b,c)?);
            for arg in [1,2]{args.push(gather(p,arg,vec![1,live_keys,d],|i|Ok(Some((batch*keys+i/d)*width+head*d+i%d)),b,c)?);}
            if s.len()==4{args.push(gather(p,3,vec![1,1,1,live_keys],|i|Ok(Some(broadcast_index(&[batch,head,row,i],&s[3]))),b,c)?);}
            local_attrs["heads"]=json!(1);local_attrs["causal"]=json!(false);
            let take=(d-feature).min(count);selected.extend(feature..feature+take);take
        },
        "conv"|"conv_transpose"=>{
            let transposed=op=="conv_transpose";let input=&s[0][2..];let output=&shape[2..];let kernel=&s[1][2..];
            let stride=integers(&attrs["stride"])?;let pad=integers(&attrs["padding"])?;
            let ins=extent(input)?;let outs=extent(output)?;let ks=extent(kernel)?;let(ic,oc)=(s[0][1],shape[1]);
            let batch=start/(oc*outs);let channel=start/outs%oc;let coord=coordinates(start%outs,output);let last=coord.len()-1;
            let mut take=(output[last]-coord[last]).min(count);if !adaptive{take=take.min(64);}
            if adaptive&&!transposed{
                // Isolate padding boundaries so a long interior stripe can
                // use the complete local route. Keep the existing distinct
                // original-padding oracle on border samples (including
                // their signed-zero reduction behavior).
                let interval=|axis:usize|->Option<(usize,usize)>{
                    let lo=pad[axis].div_ceil(stride[axis]);
                    let end=input[axis].checked_add(pad[axis])?.checked_sub(kernel[axis])?;
                    Some((lo,end/stride[axis]+1))
                };
                let other_interior=(0..last).all(|axis|interval(axis).is_some_and(|(lo,hi)|coord[axis]>=lo&&coord[axis]<hi));
                if other_interior{
                    if let Some((lo,hi))=interval(last){
                        let col=coord[last];
                        if col<lo{take=take.min(lo-col);}
                        else if col<hi{take=take.min(hi-col);}
                    }
                }
            }
            let (origin,local,local_out,output_origin)=loop{
                let mut origin=Vec::<i128>::new();let mut local=Vec::new();let mut local_out=Vec::new();let mut output_origin=Vec::new();
                for axis in 0..coord.len(){
                    let run=if axis==last{take}else{1};
                    if !transposed{
                        origin.push((coord[axis]as i128)*(stride[axis]as i128)-pad[axis]as i128);
                        local.push((run-1).checked_mul(stride[axis]).and_then(|n|n.checked_add(kernel[axis])).ok_or("E_LIMIT: convolution receptive field")?);
                        local_out.push(run);output_origin.push(0);
                    }else{
                        let target=coord[axis].checked_add(pad[axis]).ok_or("E_LIMIT: transpose tile coordinate")?;
                        let end=target.checked_add(run-1).ok_or("E_LIMIT: transpose tile output range")?;
                        let mut lower=target.saturating_sub(kernel[axis]-1).div_ceil(stride[axis]);
                        let mut upper=(end/stride[axis]).min(input[axis]-1);
                        if lower>upper{
                            // A stride gap is represented by its two real
                            // neighboring inputs; no fabricated learned data.
                            lower=(target/stride[axis]).min(input[axis]-1);
                            upper=(lower+1).min(input[axis]-1);
                        }
                        let n=upper-lower+1;origin.push(lower as i128);local.push(n);
                        let out=(n-1).checked_mul(stride[axis]).and_then(|n|n.checked_add(kernel[axis])).ok_or("E_LIMIT: transpose tile output")?;
                        let at=target.checked_sub(lower.checked_mul(stride[axis]).ok_or("E_LIMIT: transpose origin")?).ok_or("E_INVARIANT: transpose output origin")?;
                        if at.checked_add(run).is_none_or(|n|n>out){return Ok(None);}
                        local_out.push(out);output_origin.push(at);
                    }
                }
                let elements=extent(&local)?.checked_mul(ic).and_then(|n|n.checked_add(ic.checked_mul(ks)?)).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: convolution tile")?;
                let out=extent(&local_out)?;
                if fit(elements,out,reverse,b){admit(elements,out,b)?;break (origin,local,local_out,output_origin);}
                if take==1{return Ok(None);}take=(take/2).max(1);
            };
            complete_reference=!transposed&&origin.iter().zip(&local).zip(input).all(|((&o,&len),&bound)|o>=0&&o+len as i128<=bound as i128);
            let local_ins=extent(&local)?;let mut local_shape=vec![1,ic];local_shape.extend(&local);let input_stride=strides(input);
            args.push(gather(p,0,local_shape,|i|{
                let ch=i/local_ins;let coord=coordinates(i%local_ins,&local);let mut actual=Vec::new();
                for(axis,position)in coord.iter().enumerate(){let v=origin[axis]+*position as i128;if v<0||v>=input[axis]as i128{return Ok(None);}actual.push(v as usize);}
                Ok(Some((batch*ic+ch)*ins+offset(&actual,&input_stride)))
            },b,c)?);
            let mut ws=if transposed{vec![ic,1]}else{vec![1,ic]};ws.extend(kernel);
            args.push(gather(p,1,ws,|i|Ok(Some(if transposed{(i/ks*oc+channel)*ks+i%ks}else{channel*ic*ks+i})),b,c)?);
            if s.len()==3{args.push(contiguous(p,2,vec![1],channel,b,c)?);}
            local_attrs["padding"]=json!(vec![0usize;coord.len()]);
            let local_stride=strides(&local_out);
            for i in 0..take{let mut coordinate=output_origin.clone();coordinate[last]+=i;selected.push(offset(&coordinate,&local_stride));}
            take
        },
        "bilinear"=>{
            let(ih,iw,oh,ow)=(s[0][2],s[0][3],shape[2],shape[3]);let plane=start/(oh*ow);let y=start/ow%oh;let x=start%ow;
            let mut take=(ow-x).min(count).min(4096);
            let axis=|i:usize,from:usize,to:usize|->(usize,usize){
                let q=((i as f64+0.5)*from as f64/to as f64-0.5).max(0.0);
                let a=(q.floor()as usize).min(from-1);(a,(a+1).min(from-1))
            };
            let (y0,y1)=axis(y,ih,oh);let (x0,_)=axis(x,iw,ow);
            let (h,w)=loop{let(_,x1)=axis(x+take-1,iw,ow);let h=y1-y0+1;let w=x1-x0+1;
                if fit(h.checked_mul(w).ok_or("E_LIMIT: bilinear source window")?,take,reverse,b){admit(h*w,take,b)?;break(h,w);}
                if take==1{return Ok(None);}take=(take/2).max(1);
            };
            args.push(gather(p,0,vec![1,1,h,w],|i|Ok(Some(plane*ih*iw+(y0+i/w)*iw+x0+i%w)),b,c)?);
            local_attrs["height"]=json!(1);local_attrs["width"]=json!(take);
            window=Some(BilinearWindow{original_input:[ih,iw],original_output:[oh,ow],input_origin:[y0,x0],output_origin:[y,x]});
            selected.extend(0..take);take
        },
        _=>return Ok(None),
    };
    Ok(Some(Tile{args,attrs:local_attrs,selected,take,window,complete_reference}))
}
fn bilinear_coefficients(window:BilinearWindow,local_width:usize,x:usize)->[(usize,f64);4]{
    let [ih,iw]=window.original_input;let[oh,ow]=window.original_output;let[oy,ox]=window.output_origin;let[iy,ix]=window.input_origin;
    let fy=((oy as f64+0.5)*ih as f64/oh as f64-0.5).max(0.0);let fx=(((ox+x)as f64+0.5)*iw as f64/ow as f64-0.5).max(0.0);
    let y0=(fy.floor()as usize).min(ih-1);let x0=(fx.floor()as usize).min(iw-1);let y1=(y0+1).min(ih-1);let x1=(x0+1).min(iw-1);
    let(dy,dx)=(fy-y0 as f64,fx-x0 as f64);let idx=|y:usize,x:usize|(y-iy)*local_width+x-ix;
    [(idx(y0,x0),(1.0-dy)*(1.0-dx)),(idx(y0,x1),(1.0-dy)*dx),(idx(y1,x0),dy*(1.0-dx)),(idx(y1,x1),dy*dx)]
}
pub(super) fn forward(op:&str,start:usize,count:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    if !b.acceleration.has_device_route(op,"forward"){return Ok(None);}
    b.with_live_scope(|b|{
        let Some(tile)=make(op,start,count,s,shape,attrs,p,false,b,c)?else{return Ok(None);};
        let args=tile.args.iter().collect::<Vec<_>>();
        if b.acceleration.complete_paged_forward()&&tile.complete_reference&&tile.window.is_none(){
            // The local operands are the complete equivalent source problem.
            // Reuse ordinary actual dispatch + numerical qualification. The
            // distinct CPU reference (if needed) runs once, not once per
            // paged scalar and then again over the same operand tile.
            // Account for material projection and complete reductions even
            // when the CPU primitive normally has no per-element work charge.
            let scalars=tile.args.iter().try_fold(0u64,|sum,t|sum.checked_add(t.values.len()as u64).ok_or("E_LIMIT: local forward work"))?;
            b.charge(scalars.checked_add(tile.take as u64).ok_or("E_LIMIT: local forward work")?,c)?;
            let result=super::forward::primitive(op,&args,&tile.attrs,b,c)?;
            if tile.selected.iter().any(|i|*i>=result.values.len()){
                return Err("E_INVARIANT: complete operator projection".into());
            }
            b.acceleration.record_complete_paged_forward(op);
            return Ok(Some((tile.take,tile.selected.iter().map(|i|result.values[*i]).collect())));
        }
        let mut stats=Stats::default();let mut original=Vec::new();original.try_reserve_exact(tile.take)?;
        let conv=if matches!(op,"conv"|"conv_transpose"){Some(ConvolutionAxes::new(s,shape,attrs)?)}else{None};
        for index in start..start+tile.take{original.push(forward_scalar(op,index,s,shape,attrs,conv.as_ref(),p,&mut stats,b,c)?);}
        let expected=if tile.window.is_some(){original.iter().map(|x|*x as f64).collect::<Vec<_>>()}
            else{let reference=super::forward::primitive_reference(op,&args,&tile.attrs,b,c)?;
                let mut values=reference.values.into_iter().map(f64::from).collect::<Vec<_>>();
                for(i,local)in tile.selected.iter().enumerate(){values[*local]=original[i]as f64;}values};
        let result=device::operator_tile_proposal(op,&args,&tile.attrs,None,None,&expected,tile.window,b,c)?;
        let output=if let Some(values)=result{tile.selected.iter().map(|i|values[*i]).collect()}else{original};
        Ok(Some((tile.take,output)))
    })
}
pub(super) fn backward_proposals(op:&str,s:&[Vec<usize>],shape:&[usize],attrs:&Value,p:&mut Pages<'_>,gi:usize,mapping:&[Option<usize>],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let total=extent(shape)?;let mut start=0usize;let mut statistics=super::split_tiles::ReductionCache::default();
    while start<total{
        let take=b.with_live_scope(|b|{
            let Some(tile)=make(op,start,total-start,s,shape,attrs,p,true,b,c)?else{
                return super::split_tiles::backward(op,start,total-start,s,shape,attrs,p,gi,mapping,&mut statistics,b,c);
            };
            let args=tile.args.iter().collect::<Vec<_>>();let output_shape=super::forward::primitive_shape(op,&args,&tile.attrs)?;let n=extent(&output_shape)?;
            let entries=tile.args.iter().try_fold(0u64,|sum,t|sum.checked_add(t.values.len()as u64).ok_or("E_LIMIT: tile adjoint reference"))?;
            b.reserve(entries.checked_mul(8).and_then(|n|n.checked_add((extent(&output_shape).ok()?as u64).checked_mul(12)?)).ok_or("E_LIMIT: tile adjoint oracle memory")?)?;
            let mut upstream=vec![0.0;n];for(i,local)in tile.selected.iter().enumerate(){upstream[*local]=p.get(gi,start+i,b,c)?;}
            let mut reference=tile.args.iter().map(|t|vec![0.0;t.values.len()]).collect::<Vec<_>>();
            if let Some(window)=tile.window{
                let width=tile.args[0].shape[3];count_work(tile.take,16,b,c)?;
                for x in 0..tile.take{for(i,weight)in bilinear_coefficients(window,width,x){reference[0][i]+=upstream[x]*weight;}}
            }else{
                let out=super::forward::primitive_reference(op,&args,&tile.attrs,b,c)?;
                crate::owned_backward::backward_reference(op,&args,&out,&upstream,&tile.attrs,b,c,|a,i,v|{reference[a][i]+=v;Ok(())})?;
            }
            for(arg,expected)in reference.iter().enumerate(){
                if mapping[arg].is_none(){continue;}
                let _actual=device::operator_tile_proposal(op,&args,&tile.attrs,Some(arg),Some(&upstream),expected,tile.window,b,c)?;
            }
            Ok(Some(tile.take))
        })?;
        match take{Some(n)if n>0=>start=start.checked_add(n).ok_or("E_LIMIT: reverse operator tile progress")?,
            _=>{if b.acceleration.requires_device(op,"backward"){return Err("E_RESOURCE_EXHAUSTED: required device route has no complete admitted operator subproblem".into());}break;}}
    }
    Ok(())
}

#[cfg(test)]
pub(super) fn check_complete_reference(store:&dyn CheckpointStorage,op:&str,records:&[Value],expected:&Tensor,attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let s=shape_list(records)?;let refs=records.iter().collect::<Vec<_>>();let mut pages=Pages::new(store,&refs,b,c)?;
    let total=expected.values.len();
    let mut checked=0usize;let mut batched=false;let mut start=0usize;
    while start<total{
        let take=b.with_live_scope(|b|{
            let Some(tile)=make(op,start,total-start,&s,&expected.shape,attrs,&mut pages,false,b,c)?else{return Ok(1usize);};
            if tile.complete_reference{
                let args=tile.args.iter().collect::<Vec<_>>();let local=super::forward::primitive_reference(op,&args,&tile.attrs,b,c)?;
                for (i,&j) in tile.selected.iter().enumerate(){assert_eq!(local.values[j].to_bits(),expected.values[start+i].to_bits(),"complete local {op} at {}",start+i);}
                checked+=tile.take;
                if op=="attention"&&tile.args[0].shape[1]>1{batched=true;}
            }
            Ok(tile.take)
        })?;
        start+=take;
    }
    if matches!(op,"add"|"sub"|"mul"|"rms_norm"|"group_norm"|"softmax"){assert_eq!(checked,total,"all complete {op}");}
    if op=="attention"&&s[0][1]>1&&s.len()==3{assert!(batched,"multi-query attention was not actually lowered");}
    Ok(())
}
