//! Exact adjoints of structural views and additive/broadcast graph edges.
//! Produce immutable result spans directly instead of allocating mutable
//! full-tensor gradients, including ordered multi-axis broadcast reductions.
//! Aliased arguments remain on the existing ordered scatter path.
use super::*;

struct View {
    shape: Vec<usize>,
    // For each destination axis, the supported interval and the source
    // stride. `base` is the source ordinal at the supported lower corner.
    lower: Vec<usize>,
    upper: Vec<usize>,
    step: Vec<usize>,
    base: usize,
    identity: bool,
}
impl View {
    fn compile(op:&str,arg:usize,s:&[Vec<usize>],out:&[usize],attrs:&Value)->Result<Self>{
        let shape=s[arg].clone();
        if op=="reshape" {return Ok(Self{shape,lower:vec![],upper:vec![],step:vec![],base:0,identity:true});}
        let mut lower=vec![0;shape.len()];let mut upper=shape.clone();let mut step=strides(out);let mut base=0usize;
        match op {
            "transpose"=>{
                let permutation=integers(&attrs["permutation"])?;
                let output_step=step.clone();
                for (axis,&input_axis) in permutation.iter().enumerate(){step[input_axis]=output_step[axis];}
            },
            "concat"=>{
                let axis=integer(attrs,"axis")?;
                let before=s[..arg].iter().try_fold(0usize,|sum,row|sum.checked_add(row[axis]).ok_or("E_LIMIT: concat prefix"))?;
                base=before.checked_mul(step[axis]).ok_or("E_LIMIT: concat adjoint prefix")?;
            },
            "slice"=>{
                lower=integers(&attrs["start"])?;
                for axis in 0..shape.len(){upper[axis]=lower[axis].checked_add(out[axis]).ok_or("E_LIMIT: slice extent")?;}
            },
            "pad"=>{
                let start=integers(&attrs["start"])?;
                // Padding can deliberately crop all of the input, even
                // when a start offset is out of the result's full extent.
                for axis in 0..shape.len(){upper[axis]=upper[axis].min(out[axis].saturating_sub(start[axis]));}
                if !upper.contains(&0){
                    for axis in 0..shape.len(){base=base.checked_add(start[axis].checked_mul(step[axis]).ok_or("E_LIMIT: padding adjoint axis")?).ok_or("E_LIMIT: padding adjoint base")?;}
                }
            },
            _=>return Err("E_INVARIANT: structural adjoint view".into()),
        }
        let identity=base==0&&lower.iter().all(|&x|x==0)&&upper==shape&&step==strides(&shape)&&extent(&shape)?==extent(out)?;
        Ok(Self{shape,lower,upper,step,base,identity})
    }
    /// A run stays within one destination row. At most one source stripe
    /// is mapped, allowing borrowed authenticated page tails to be reused
    /// while preserving the original per-element + operation (incl. -0).
    fn run(&self,index:usize,count:usize)->Result<(usize,Option<(usize,usize)>)>{
        if self.identity{return Ok((count,Some((index,1))));}
        if self.shape.is_empty(){return Ok((1,Some((self.base,1))));}
        let last=self.shape.len()-1;let col=index%self.shape[last];
        let row=(self.shape[last]-col).min(count).min(8192);
        let mut ordinal=index;let mut source=self.base;let mut valid=true;
        for axis in (0..self.shape.len()).rev(){let pos=ordinal%self.shape[axis];ordinal/=self.shape[axis];
            if pos<self.lower[axis]||pos>=self.upper[axis]{valid=false;}
            else if valid{source=source.checked_add((pos-self.lower[axis]).checked_mul(self.step[axis]).ok_or("E_LIMIT: view axis")?).ok_or("E_LIMIT: view offset")?;}
        }
        if !valid {
            let take=if col<self.lower[last]{row.min(self.lower[last]-col)}else{row};
            return Ok((take,None));
        }
        Ok((row.min(self.upper[last]-col),Some((source,self.step[last]))))
    }
}

/// A broadcast adjoint is a reduction over precisely those output axes
/// absent from the source or expanded from one. Each destination stripe
/// accumulates in increasing original output ordinal, without a mutable
/// full gradient, and shares the actual contiguous upstream page windows.
struct Broadcast {
    shape:Vec<usize>, output_step:Vec<usize>, broadcast:Vec<(usize,usize)>, combinations:usize, identity:bool,
}
impl Broadcast {
    fn compile(shape:&[usize],out:&[usize])->Result<Self>{
        let rank=out.len().checked_sub(shape.len()).ok_or("E_MODEL: broadcast adjoint rank")?;
        let step=strides(out);let mut broadcast=Vec::new();let mut combinations=1usize;
        for (axis,&size) in out.iter().enumerate(){
            let input=if axis<rank{1}else{shape[axis-rank]};
            if input!=size&&input!=1{return Err("E_MODEL: broadcast adjoint extent".into());}
            if input==1&&size>1{broadcast.push((size,step[axis]));combinations=combinations.checked_mul(size).ok_or("E_LIMIT: broadcast adjoint reduction")?;}
        }
        Ok(Self{shape:shape.to_vec(),output_step:step[rank..].to_vec(),broadcast,combinations,identity:combinations==1})
    }
    fn stripe(&self,mut index:usize,count:usize)->Result<(usize,usize)>{
        if self.shape.is_empty(){return Ok((1,0));}
        let last=self.shape.len()-1;let lane=if self.output_step[last]==1{count.min(self.shape[last]-index%self.shape[last]).min(8192)}else{1};
        let mut base=0usize;
        for axis in (0..self.shape.len()).rev(){let pos=index%self.shape[axis];index/=self.shape[axis];
            base=base.checked_add(pos.checked_mul(self.output_step[axis]).ok_or("E_LIMIT: broadcast adjoint source")?).ok_or("E_LIMIT: broadcast adjoint base")?;}
        Ok((lane,base))
    }
    fn ordinal(&self,mut cell:usize,base:usize)->Result<usize>{
        let mut index=base;
        for &(size,step) in self.broadcast.iter().rev(){let coordinate=cell%size;cell/=size;
            index=index.checked_add(coordinate.checked_mul(step).ok_or("E_LIMIT: broadcast adjoint offset")?).ok_or("E_LIMIT: broadcast adjoint source ordinal")?;}
        if cell!=0{return Err("E_INVARIANT: broadcast reduction coverage".into());}Ok(index)
    }
    fn accumulate(&self,start:usize,values:&mut [f64],negative:bool,pages:&mut Pages<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let mut pos=0;while pos<values.len(){let (lane,base)=self.stripe(start+pos,values.len()-pos)?;
            if lane==0{return Err("E_INVARIANT: broadcast adjoint progress".into());}
            // Every lane observes the same contribution order as the scalar
            // scatter even when several independent broadcast axes expand.
            for k in 0..self.combinations{b.charge(0,c)?;let mut source=self.ordinal(k,base)?;let mut done=0;
                count_work(lane,2,b,c)?;
                while done<lane{let page=pages.window(0,source,b,c)?;let take=page.len().min(lane-done).min(8192);
                    for i in 0..take{let v=if negative{-page[i]}else{page[i]};values[pos+done+i]+=v;
                        if !values[pos+done+i].is_finite(){return Err("E_NUMERIC: broadcast adjoint accumulation overflow".into());}}
                    done+=take;if done<lane{source=source.checked_add(take).ok_or("E_LIMIT: broadcast adjoint stripe")?;}
                }
            }
            pos+=lane;
        }Ok(())
    }
}

/// The exact ordered reference initializes a fresh destination to positive
/// zero, then adds every incoming value once. A reshape can share immutable
/// spans, but only after verifying all bytes and excluding negative zero
/// (whose sign would otherwise disagree with +0 + -0).
fn identity_reuse(store:&dyn CheckpointStorage,g:&Value,out:&[usize],view:&View,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if !view.identity{return Ok(None);}
    let total=extent(out)?;let mut reader=ordered::Stream::open(store,g,out,"f64le",b,c)?;
    let block=usize::try_from(b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(128<<10)/32).unwrap_or(usize::MAX).min(8192);
    if block==0{return Ok(None);}
    let mut exact=true;
    for start in (0..total).step_by(block){let n=(total-start).min(block);
        let part=b.with_live_scope(|b|{b.reserve((n as u64)*32)?;let v=reader.take64(start,n,b,c)?;count_work(n,1,b,c)?;
            Ok(!v.iter().any(|x|x.to_bits()==(-0.0f64).to_bits()))})?;
        exact&=part;
    }
    reader.finish()?;
    if !exact{return Ok(None);}
    let mut record=g.clone();record["shape"]=json!(view.shape);Ok(Some(record))
}

pub(super) fn reverse(store:&dyn CheckpointStorage,op:&str,records:&[Value],s:&[Vec<usize>],out:&[usize],g:&Value,attrs:&Value,
    groups:&[(Vec<usize>,Option<&Value>)],mapping:&[Option<usize>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Value>>>{
    let reducing=matches!(op,"expand"|"add"|"sub");
    if !(reducing||matches!(op,"reshape"|"transpose"|"concat"|"slice"|"pad"))||b.acceleration.requires_device(op,"backward"){return Ok(None);}
    // Nonselected differentiable arguments are allowed only by the actual
    // selective training policy; older jobs retain their original semantics.
    if !b.acceleration.selective_training()&&mapping.iter().any(Option::is_none){return Ok(None);}
    let mut seen=BTreeSet::new();if mapping.iter().flatten().any(|i|!seen.insert(*i)){return Ok(None);}
    if seen.len()!=groups.len()||seen.iter().copied().ne(0..groups.len()){return Err("E_INVARIANT: structural adjoint group mapping".into());}
    // Paged additive proposals were always discarded before publication.
    // Keep actual qualification and mandatory backend paths unchanged.
    if b.acceleration.has_device_route(op,"backward")&&!b.acceleration.skip_discarded_paged_route(op,"backward"){return Ok(None);}
    // Shape-only differentiation never reads a parameter value, but retain
    // the same full signed record authentication as the original paged path.
    for record in records{store.validate_record(record,false,b,c)?;}
    let mut result=Vec::new();
    for(group,(shape,prior))in groups.iter().enumerate(){
        let arg=mapping.iter().position(|v|*v==Some(group)).ok_or("E_INVARIANT: structural adjoint group")?;
        if &s[arg]!=shape{return Err("E_MODEL: structural adjoint destination shape".into());}
        if let Some(prior)=prior{if prior["dtype"]!="f64le"||integers(&prior["shape"])?!=*shape{return Err("E_INTEGRITY: structural adjoint prior topology".into());}}
        let broadcast=if reducing{Some(Broadcast::compile(shape,out)?)}else{None};
        let negative=op=="sub"&&arg==1;
        let view=if let Some(reduction)=&broadcast{View{shape:shape.clone(),lower:vec![],upper:vec![],step:vec![],base:0,identity:reduction.identity}}else{View::compile(op,arg,s,out,attrs)?};
        let record=b.with_live_scope(|b|{
            if prior.is_none()&&!negative{
                if let Some(record)=b.with_live_scope(|b|identity_reuse(store,g,out,&view,b,c))?{return Ok(record);}
            }
            let mut refs=vec![g];if let Some(previous)=prior{refs.push(previous);}
            let mut pages=Pages::new(store,&refs,b,c)?;
            store.write_f64_blocks(shape,&mut |start,n,b,c|{
                let mut values=vec![0.0;n];if prior.is_some(){pages.copy_range(1,start,&mut values,b,c)?;}
                if let Some(reduction)=&broadcast{reduction.accumulate(start,&mut values,negative,&mut pages,b,c)?;return Ok(values);}
                let mut pos=0;while pos<n{
                    b.charge(0,c)?;
                    let (count,source)=view.run(start+pos,n-pos)?;
                    if count==0||count>n-pos{return Err("E_INVARIANT: structural adjoint progress".into());}
                    if let Some((mut source,stride))=source{
                        if stride==0{return Err("E_INVARIANT: structural source stride".into());}
                        count_work(count,(view.shape.len() as u64).saturating_add(1),b,c)?;
                        let mut done=0;while done<count{
                            b.charge(0,c)?;let page=pages.window(0,source,b,c)?;
                            let take=((page.len()-1)/stride+1).min(count-done).min(8192);
                            for i in 0..take{values[pos+done+i]+=page[i*stride];if !values[pos+done+i].is_finite(){return Err("E_NUMERIC: structural reverse overflow".into());}}
                            done+=take;if done<count{source=source.checked_add(take.checked_mul(stride).ok_or("E_LIMIT: structural reverse step")?).ok_or("E_LIMIT: structural reverse offset")?;}
                        }
                    }else{count_work(count,1,b,c)?;}
                    pos+=count;
                }Ok(values)
            },b,c)
        })?;
        b.reserve(crate::native_program::value_bytes(&record,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: structural adjoint record")?)?;result.push(record);
    }
    Ok(Some(result))
}
