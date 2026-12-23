//! CPU windows for matrix rows held in authenticated spans. One lane is
//! one complete scalar reduction. No partial sum leaves f64, and a row
//! stripe never crosses a batch, a destination block or a span boundary.
use super::*;

// Cancellation polling interval only. Longer rows are visited in full.
const POLL:usize=8192;

fn append(p:&mut Pages<'_>,operand:usize,start:usize,len:usize,dst:&mut Vec<f64>,
          b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut done=0;
    while done<len{
        b.charge(0,c)?;
        let span=p.window(operand,start+done,b,c)?;
        let take=(len-done).min(span.len()).min(POLL);
        dst.extend_from_slice(&span[..take]);
        done+=take;
    }
    Ok(())
}

/// Called only after both device tile routes have declined and any
/// mandatory-device request has failed closed. The output vector belongs
/// to the already reserved immutable writer block, not a second tensor.
pub(super) fn forward(op:&str,start:usize,count:usize,s:&[Vec<usize>],p:&mut Pages<'_>,
                      output:&mut Vec<f32>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let batch=op=="batch_matmul";
    let (m,k,n)=if batch{(s[0][1],s[0][2],s[1][2])}
        else{(extent(&s[0])?/s[1][1],s[1][1],s[1][0])};
    let (first_row,first_col)=(start/n,start%n);
    let bank=first_row/m;
    // Leave a native span reader and its verification scratch free. A very
    // tight grant can still take the scalar route; nothing is re-authorized.
    let cells=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(128<<10)/8)
        .unwrap_or(usize::MAX);
    let lanes=count.min(cells/2);
    if lanes==0{return Ok(false);}
    let columns=lanes.min(n-first_col);
    let rows=if columns==n{(lanes/n).min(m-first_row%m)}else{1};
    let take=columns.checked_mul(rows).ok_or("E_LIMIT: CPU matrix lanes")?;
    let inner=k.min((cells-take)/rows);
    if inner==0||take==0{return Err("E_INVARIANT: CPU matrix window progress".into());}
    b.with_live_scope(|b|{
        let source=rows.checked_mul(inner).ok_or("E_LIMIT: CPU matrix source window")?;
        let scratch=(source as u64).checked_add(take as u64).and_then(|x|x.checked_mul(8))
            .ok_or("E_LIMIT: CPU matrix window bytes")?;
        b.reserve(scratch)?;
        // Same arithmetic admission as forward_scalar: one per destination
        // and two per product. Page misses separately meter their own I/O.
        count_work(take,1,b,c)?;
        let mut sums=Vec::<f64>::new();sums.try_reserve_exact(take)?;
        if s.len()==3{
            append(p,2,first_col,columns,&mut sums,b,c)?;
            for _ in 1..rows{sums.extend_from_within(..columns);}
        }else{sums.resize(take,0.0);}
        let mut input=Vec::<f64>::new();input.try_reserve_exact(source)?;
        for base in (0..k).step_by(inner){
            let width=inner.min(k-base);
            input.clear();
            for row in 0..rows{
                append(p,0,(first_row+row)*k+base,width,&mut input,b,c)?;
            }
            if batch{
                // [batch,K,N]: a whole contiguous band of output columns
                // consumes the current B row before advancing K. This avoids
                // reading K distinct signed pages again for every column.
                for term in 0..width{
                    let offset=(bank*k+base+term)*n+first_col;
                    let mut col=0;
                    while col<columns{
                        let weights=p.window(1,offset+col,b,c)?;
                        let run=weights.len().min(columns-col).min(POLL);
                        for row in 0..rows{
                            count_work(run,2,b,c)?;
                            let x=input[row*width+term];
                            let out=row*columns+col;
                            for (sum,&w) in sums[out..out+run].iter_mut().zip(&weights[..run]){
                                *sum+=x*w;
                            }
                        }
                        col+=run;
                    }
                }
            }else{
                // [N,K]: read the ordered weight row once per group of
                // source rows. Bias, then every product in increasing K.
                for col in 0..columns{
                    let offset=(first_col+col)*k+base;
                    let mut term=0;
                    while term<width{
                        let weights=p.window(1,offset+term,b,c)?;
                        let run=weights.len().min(width-term).min(POLL);
                        for row in 0..rows{
                            count_work(run,2,b,c)?;
                            let from=row*width+term;
                            let sum=&mut sums[row*columns+col];
                            for (&x,&w) in input[from..from+run].iter().zip(&weights[..run]){
                                *sum+=x*w;
                            }
                        }
                        term+=run;
                    }
                }
            }
        }
        for value in sums{
            let rounded=value as f32;
            if !rounded.is_finite(){return Err("E_NUMERIC: paged forward result".into());}
            output.push(rounded);
        }
        b.charge(0,c)?;
        Ok(true)
    })
}

/// Geometry supplied by the existing adjoint router. The writable block
/// never aliases another graph edge; aliased groups retain ordered scatter.
pub(super) struct Adjoint {
    pub batch:usize,pub row:usize,pub col:usize,pub inner:usize,
    pub available:usize,pub reduction:usize,pub m:usize,pub k:usize,pub n:usize,
}

pub(super) fn backward(op:&str,arg:usize,start:usize,run:Adjoint,p:&mut Pages<'_>,
                       gradient:usize,prior:Option<usize>,b:&mut Budget,c:&AtomicBool)
                       ->Result<Option<(usize,Vec<f64>)>>{
    let Adjoint{batch,row,col,inner,available,reduction,m,k,n}=run;
    let batched=op=="batch_matmul";
    let cells=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(128<<10)/8)
        .unwrap_or(usize::MAX);
    let lanes=available.min(cells/2);
    if lanes==0{return Ok(None);}
    let band=if arg==0&&batched{reduction.min(cells-lanes)}else{0};
    b.with_live_scope(|b|{
        b.reserve(((lanes+band) as u64).checked_mul(8).ok_or("E_LIMIT: CPU matrix adjoint window")?)?;
        let mut sums=Vec::new();sums.try_reserve_exact(lanes)?;
        if let Some(operand)=prior{
            // Combining a fresh gradient with the old one afterward is not
            // equivalent to accumulating directly into these exact lanes.
            append(p,operand,start,lanes,&mut sums,b,c)?;
        }else{sums.resize(lanes,0.0);}
        let work=(lanes as u64).checked_mul(reduction as u64).and_then(|x|x.checked_mul(3))
            .ok_or("E_LIMIT: CPU matrix adjoint terms")?;
        let clock=std::time::Instant::now();
        if arg==0&&batched{
            if band==0{return Err("E_INVARIANT: empty adjoint source band".into());}
            let mut upstream=Vec::new();upstream.try_reserve_exact(band)?;
            for base in (0..reduction).step_by(band){
                let width=band.min(reduction-base);
                upstream.clear();
                append(p,gradient,(batch*m+row)*n+base,width,&mut upstream,b,c)?;
                for (lane,sum) in sums.iter_mut().enumerate(){
                    let offset=(batch*k+inner+lane)*n+base;
                    let mut done=0;
                    while done<width{
                        let weights=p.window(1,offset+done,b,c)?;
                        let take=weights.len().min(width-done).min(POLL);
                        count_work(take,3,b,c)?;
                        for (&g,&w) in upstream[done..done+take].iter().zip(&weights[..take]){
                            *sum+=g*w;
                        }
                        done+=take;
                    }
                }
            }
        }else{
            // Linear input and weight gradients, batched right operands and
            // bias all have a contiguous destination axis for a single
            // reduction term. Visit that entire row before advancing.
            for term in 0..reduction{
                let (operand,offset,left,right)=match(arg,batched){
                    (0,false)=>(1,term*k+inner,Some(p.get(gradient,row*n+term,b,c)?),None),
                    (1,false)=>(0,term*k+inner,Some(p.get(gradient,term*n+col,b,c)?),None),
                    (1,true)=>(gradient,(batch*m+term)*n+col,None,Some(p.get(0,(batch*m+term)*k+inner,b,c)?)),
                    (2,false)=>(gradient,term*n+col,None,None),
                    _=>return Err("E_INVARIANT: CPU matrix adjoint argument".into()),
                };
                let mut done=0;
                while done<lanes{
                    let values=p.window(operand,offset+done,b,c)?;
                    let take=values.len().min(lanes-done).min(POLL);
                    count_work(take,3,b,c)?;
                    for (sum,&v) in sums[done..done+take].iter_mut().zip(&values[..take]){
                        *sum+=if let Some(g)=left{g*v}else if let Some(x)=right{v*x}else{v};
                    }
                    done+=take;
                }
            }
        }
        if sums.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: ordered tiled matrix adjoint".into());}
        b.charge(0,c)?;
        b.acceleration.record_reference(op,"backward",clock.elapsed().as_nanos().min(u64::MAX as u128)as u64,work);
        Ok(Some((lanes,sums)))
    })
}
