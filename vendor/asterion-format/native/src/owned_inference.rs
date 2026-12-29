//! Checked generic CPU tensor execution for file-owned learned programs.
//!
//! The program, topology, constants, codecs and actual weights are supplied by
//! the file. This module owns no domain model or pretrained parameters. Its
//! limits are per-invocation resource grants, not a model-size product ceiling.
use crate::Result;
#[path="owned_artwork_field_frame.rs"] pub(crate) mod artwork_frame;
use serde_json::{json,Value};
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};

#[derive(Clone, Debug)]
pub struct Tensor { pub shape: Vec<usize>, pub values: Vec<f32> }

pub(crate) fn extent(shape: &[usize]) -> Result<usize> {
    shape.iter().try_fold(1usize, |a, b| a.checked_mul(*b).ok_or_else(|| "E_LIMIT: tensor extent overflow".into()))
}
impl Tensor {
    pub fn new(shape: Vec<usize>, values: Vec<f32>) -> Result<Self> {
        if shape.len() > 16 || shape.contains(&0) || extent(&shape)? != values.len() || values.iter().any(|v| !v.is_finite()) {
            return Err("E_MODEL: invalid tensor extent or numeric value".into());
        }
        Ok(Self { shape, values })
    }
    pub fn bytes(&self) -> Result<u64> { Ok(u64::try_from(self.values.len())?.checked_mul(4).ok_or("E_LIMIT: bytes")?) }
}

pub struct Budget { pub max_bytes: u64, pub max_work: u64, pub work: u64, pub live_bytes: u64, pub peak_bytes: u64, pub acceleration: crate::native_acceleration::State }
impl Budget {
    pub fn new(max_bytes: u64, max_work: u64) -> Self { Self { max_bytes, max_work, work: 0, live_bytes: 0, peak_bytes: 0, acceleration: crate::native_acceleration::State::default() } }
    pub fn charge(&mut self, work: u64, cancelled: &AtomicBool) -> Result<()> {
        if cancelled.load(Ordering::Relaxed) { return Err("E_CANCELLED".into()); }
        let next=self.work.checked_add(work).ok_or("E_LIMIT: work overflow")?;
        if next>self.max_work{return Err("E_BUDGET: owned inference work".into());}
        self.work=next;Ok(())
    }
    /// Reconcile an already-admitted dispatch. Revocation still blocks new
    /// arithmetic, not the receipt for submitted work or copies already done.
    pub(crate) fn settle_admitted_work(&mut self,admitted:u64,observed:u64)->Result<()> {
        let unused=admitted.checked_sub(observed).ok_or("E_INTEGRITY: numerical dispatch exceeded its admitted work")?;
        self.work=self.work.checked_sub(unused).ok_or("E_INVARIANT: numerical dispatch reservation")?;
        Ok(())
    }
    pub fn reserve(&mut self, bytes: u64) -> Result<()> {
        let next = self.live_bytes.checked_add(bytes).ok_or("E_LIMIT: memory overflow")?;
        if next > self.max_bytes { return Err("E_BUDGET: owned inference memory".into()); }
        self.live_bytes = next;
        self.peak_bytes = self.peak_bytes.max(next);
        Ok(())
    }
    /// Revoke a phase's live scratch on every return. Work already observed
    /// and the recorded peak do not roll back with memory ownership.
    pub(crate) fn with_live_scope<T>(&mut self,phase:impl FnOnce(&mut Self)->Result<T>)->Result<T>{
        let base=self.live_bytes;
        let result=phase(self);
        self.live_bytes=base;
        result
    }
    pub fn release(&mut self, bytes: u64) { self.live_bytes = self.live_bytes.saturating_sub(bytes); }
}

/// A capability-mediated immutable parameter reader. Implementations verify the
/// descriptor digest, pinned owner/revision, shape and dtype before returning.
#[path="owned_inference_paged.rs"]mod paged;
pub trait ParameterSource {
    /// An attenuated host-owned invocation scratch capability. The file's
    /// program, inputs and parameter declarations cannot supply this object.
    fn inference_storage(&self)->Option<&dyn crate::owned_training::CheckpointStorage>{None}
    fn load(&self, name: &str, descriptor: &Value, budget: &mut Budget, cancelled: &AtomicBool) -> Result<Tensor>;
    /// Native owners override this with authenticated bounded chunk access.
    /// The reference-only default must admit the actual whole tensor.
    fn visit_f32(&self,name:&str,descriptor:&Value,consume:&mut dyn FnMut(&[f32],&mut Budget,&AtomicBool)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let shape=integers(&descriptor["shape"])?;
        let amount=(extent(&shape)?as u64).checked_mul(4).ok_or("E_LIMIT: resident parameter visit")?;b.reserve(amount)?;
        let result=(||{let t=self.load(name,descriptor,b,c)?;
            if t.shape!=shape{return Err("E_INTEGRITY: parameter visitor shape".into());}
            for block in t.values.chunks(16384){b.charge(1,c)?;consume(block,b,c)?;}Ok(())
        })();b.release(amount);result
    }
}

pub(crate) fn integer(v: &Value, key: &str) -> Result<usize> { Ok(usize::try_from(v[key].as_u64().ok_or_else(|| format!("E_MODEL: {key}"))?)?) }
pub(crate) fn integers(v: &Value) -> Result<Vec<usize>> { v.as_array().ok_or("E_MODEL: dimensions")?.iter().map(|n| Ok(usize::try_from(n.as_u64().ok_or("E_MODEL: dimension")?)?)).collect() }
pub(crate) fn number(v: &Value, key: &str, default: f64) -> Result<f64> {
    let value = v.get(key).map(|x| x.as_f64().ok_or("E_MODEL: scalar")).transpose()?.unwrap_or(default);
    if !value.is_finite() { return Err("E_MODEL: nonfinite scalar".into()); } Ok(value)
}
pub(crate) fn strides(shape: &[usize]) -> Vec<usize> {
    let mut result = vec![1; shape.len()]; let mut stride = 1;
    for (i, &size) in shape.iter().enumerate().rev() { result[i] = stride; stride *= size; } result
}
pub(crate) fn coordinates(mut index: usize, shape: &[usize]) -> Vec<usize> {
    let mut result = vec![0; shape.len()];
    for (i, &size) in shape.iter().enumerate().rev() { if size != 0 { result[i] = index % size; index /= size; } } result
}
pub(crate) fn offset(coordinate: &[usize], stride: &[usize]) -> usize { coordinate.iter().zip(stride).map(|(a,b)| a*b).sum() }
pub(crate) fn broadcast(a: &[usize], b: &[usize]) -> Result<Vec<usize>> {
    let rank = a.len().max(b.len()); let mut shape = vec![1; rank];
    for i in 0..rank {
        let x = a.iter().rev().nth(i).copied().unwrap_or(1); let y = b.iter().rev().nth(i).copied().unwrap_or(1);
        if x != y && x != 1 && y != 1 { return Err("E_MODEL: incompatible broadcast".into()); }
        shape[rank-1-i] = x.max(y);
    } Ok(shape)
}
pub(crate) fn broadcast_index(coordinate: &[usize], shape: &[usize]) -> usize {
    let mut value = 0;
    for (&c, &size) in coordinate[coordinate.len()-shape.len()..].iter().zip(shape) { value = value * size + if size == 1 {0} else {c}; } value
}

fn elementwise(op: &str, a: &Tensor, b: Option<&Tensor>, attrs: &Value) -> Result<Tensor> {
    let shape = if let Some(b) = b { broadcast(&a.shape, &b.shape)? } else { a.shape.clone() };
    let mut values = Vec::with_capacity(extent(&shape)?);
    let scalar = number(attrs, "scalar", 0.0)?;
    for i in 0..extent(&shape)? {
        let coord = coordinates(i, &shape); let x = a.values[broadcast_index(&coord, &a.shape)] as f64;
        let y = b.map(|b| b.values[broadcast_index(&coord, &b.shape)] as f64).unwrap_or(scalar);
        let value = match op {
            "add" => x+y, "sub" => x-y, "mul" => x*y, "div" => x/y,
            "not_equal" => if x!=y {1.0}else{0.0},
            "silu" => x/(1.0+libm::exp(-x)), "sigmoid" => 1.0/(1.0+libm::exp(-x)),
            "tanh" => libm::tanh(x), "sin" => libm::sin(x), "cos" => libm::cos(x),
            "exp" => libm::exp(x), "log" => libm::log(x), "sqrt" => libm::sqrt(x),
            "relu" => x.max(0.0), "softplus" => if x>20.0 { x } else { libm::log1p(libm::exp(x)) },
            "clamp" => x.max(number(attrs,"min",f32::MIN as f64)?).min(number(attrs,"max",f32::MAX as f64)?),
            _ => return Err("E_CAPABILITY: generic elementwise operator".into()),
        }; values.push(value as f32);
    } Tensor::new(shape, values)
}

fn linear(x: &Tensor, weight: &Tensor, bias: Option<&Tensor>) -> Result<Tensor> {
    if weight.shape.len()!=2 || x.shape.last()!=weight.shape.get(1) { return Err("E_MODEL: linear dimensions".into()); }
    let (out,inner)=(weight.shape[0],weight.shape[1]);
    if let Some(b)=bias { if b.shape!=vec![out] { return Err("E_MODEL: linear bias".into()); } }
    let mut shape=x.shape.clone(); *shape.last_mut().ok_or("E_MODEL: linear rank")?=out;
    let mut values=vec![0.0;extent(&shape)?];
    for row in 0..x.values.len()/inner { for column in 0..out {
        let mut sum=bias.map_or(0.0,|b|b.values[column] as f64);
        for k in 0..inner { sum+=x.values[row*inner+k] as f64*weight.values[column*inner+k] as f64; }
        values[row*out+column]=sum as f32;
    }} Tensor::new(shape,values)
}

fn norm(x:&Tensor,weight:&Tensor,bias:Option<&Tensor>,attrs:&Value,grouped:bool)->Result<Tensor>{
    let epsilon=number(attrs,"epsilon",if grouped {1e-5}else{1e-6})?;
    if epsilon<=0.0{return Err("E_MODEL: normalization epsilon".into());}
    let mut values=x.values.clone();
    if grouped {
        if x.shape.len()<3{return Err("E_MODEL: group norm rank".into());}
        let (batch,channels)=(x.shape[0],x.shape[1]);let groups=integer(attrs,"groups")?;
        if groups==0||channels%groups!=0||weight.shape!=vec![channels]||bias.is_none_or(|b|b.shape!=vec![channels]){return Err("E_MODEL: group norm shape".into());}
        let spatial=extent(&x.shape[2..])?;let width=channels/groups*spatial;
        for b in 0..batch{for group in 0..groups{
            let start=(b*groups+group)*width;let segment=&x.values[start..start+width];
            let mean=segment.iter().map(|v|*v as f64).sum::<f64>()/width as f64;
            let variance=segment.iter().map(|v|(*v as f64-mean).powi(2)).sum::<f64>()/width as f64;
            for i in 0..width{let channel=group*(channels/groups)+i/spatial;
                values[start+i]=((x.values[start+i] as f64-mean)/libm::sqrt(variance+epsilon)*weight.values[channel] as f64+bias.unwrap().values[channel] as f64)as f32;
            }
        }}
    }else{
        let width=*x.shape.last().ok_or("E_MODEL: RMS norm rank")?;
        if weight.shape!=vec![width]{return Err("E_MODEL: RMS norm shape".into());}
        for row in 0..x.values.len()/width{
            let start=row*width;let mean=x.values[start..start+width].iter().map(|v|(*v as f64).powi(2)).sum::<f64>()/width as f64;
            for i in 0..width{values[start+i]=(x.values[start+i]as f64/libm::sqrt(mean+epsilon)*weight.values[i]as f64)as f32;}
        }
    }Tensor::new(x.shape.clone(),values)
}

fn attention(q:&Tensor,k:&Tensor,v:&Tensor,mask:Option<&Tensor>,attrs:&Value,budget:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    if q.shape.len()!=3||k.shape.len()!=3||v.shape!=k.shape||q.shape[0]!=k.shape[0]||q.shape[2]!=k.shape[2]{return Err("E_MODEL: attention shapes".into());}
    let (b,n,d,m)=(q.shape[0],q.shape[1],q.shape[2],k.shape[1]);let heads=integer(attrs,"heads")?;
    if heads==0||d%heads!=0||m==0{return Err("E_MODEL: attention dimensions".into());}
    let width=d/heads;let causal=attrs["causal"].as_bool().unwrap_or(false);let mut output=vec![0.0;q.values.len()];
    // A broadcast key mask often has a large all-PAD tail. Those columns
    // are -infinity before softmax, exactly zero after it, for every query.
    // Validate once and keep the original column stride and reduction order.
    let mut end=m;
    if let Some(mask)=mask{
        if mask.shape.len()>4||broadcast(&mask.shape,&[b,heads,n,m])?!=vec![b,heads,n,m]{return Err("E_MODEL: attention mask shape".into());}
        if mask.shape==[1,1,1,m] {
            budget.charge(m as u64,c)?;
            end=mask.values.iter().rposition(|v|*v!=0.0).map_or(0,|i|i+1);
        }
    }
    let scratch=u64::try_from(end)?.checked_add(u64::try_from(width)?).and_then(|n|n.checked_mul(8)).ok_or("E_LIMIT: attention scratch")?;budget.reserve(scratch)?;
    let outcome=(||{
        let mut workspace=vec![f64::NEG_INFINITY;end];let mut accum=vec![0.0f64;width];
        let shared_mask=mask.filter(|m|m.shape==[1,1,1,m.values.len()]);
        let length=libm::sqrt(width as f64);
        for batch in 0..b{for head in 0..heads{for row in 0..n{
            let columns=if causal{end.min(row+1)}else{end};
            budget.charge(u64::try_from(columns.max(1))?.checked_mul(width as u64).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: attention work")?,c)?;
            let logits=&mut workspace[..columns];logits.fill(f64::NEG_INFINITY);
            let qstart=(batch*n+row)*d+head*width;let kstart=batch*m*d+head*width;
            let query=&q.values[qstart..qstart+width];
            for col in 0..columns{
                if shared_mask.is_some_and(|mask|mask.values[col]==0.0)||shared_mask.is_none()&&mask.is_some_and(|mask|mask.values[broadcast_index(&[batch,head,row,col],&mask.shape)]==0.0){continue;}
                let key=kstart+col*d;
                let mut dot=0.0;for(&a,&z)in query.iter().zip(&k.values[key..key+width]){dot+=a as f64*z as f64;}
                logits[col]=dot/length;
            }
            let maximum=logits.iter().copied().fold(f64::NEG_INFINITY,f64::max);
            if maximum==f64::NEG_INFINITY{continue;}
            let sum=logits.iter_mut().map(|x|{*x=libm::exp(*x-maximum);*x}).sum::<f64>();
            // Compute each probability once; each destination retains the
            // original column-by-column f64 reduction order and cast.
            accum.fill(0.0);
            for col in 0..columns{let probability=logits[col]/sum;let key=kstart+col*d;
                for(dst,&value)in accum.iter_mut().zip(&v.values[key..key+width]){*dst+=probability*value as f64;}}
            for(dst,&value)in output[qstart..qstart+width].iter_mut().zip(&accum){*dst=value as f32;}
        }}}
        Tensor::new(q.shape.clone(),output)
    })();budget.release(scratch);outcome
}

/// Resolve one kernel ordinal directly into a source/target flat offset.
/// The former innermost loop allocated two coordinate vectors per term,
/// especially expensive for full-resolution image codecs and adjoints.
/// Integer indexing only: the summation/scatter order and precision remain
/// unchanged. Larger kernels use the same path, not a capped lookup table.
pub(crate) fn convolution_offset(coordinate:&[usize],mut kernel_index:usize,kernel:&[usize],
    stride:&[usize],padding:&[usize],bound:&[usize],bound_stride:&[usize])->Option<usize>{
    let mut result=0usize;
    for axis in (0..coordinate.len()).rev(){
        let k=kernel_index%kernel[axis];kernel_index/=kernel[axis];
        let p=coordinate[axis].checked_mul(stride[axis])?.checked_add(k)?;
        let p=p.checked_sub(padding[axis])?;
        if p>=bound[axis]{return None;}
        result=result.checked_add(p.checked_mul(bound_stride[axis])?)?;
    }
    Some(result)
}

fn convolution(x:&Tensor,w:&Tensor,bias:Option<&Tensor>,attrs:&Value,transpose:bool,budget:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    let dimensions=x.shape.len().checked_sub(2).ok_or("E_MODEL: convolution rank")?;
    if !(1..=3).contains(&dimensions)||w.shape.len()!=x.shape.len(){return Err("E_MODEL: convolution dimension".into());}
    let stride=integers(&attrs["stride"])?;let padding=integers(&attrs["padding"])?;
    if stride.len()!=dimensions||padding.len()!=dimensions||stride.contains(&0){return Err("E_MODEL: convolution stride/padding".into());}
    let (input_channels,output_channels)=if transpose{(w.shape[0],w.shape[1])}else{(w.shape[1],w.shape[0])};
    if x.shape[1]!=input_channels||bias.is_some_and(|b|b.shape!=vec![output_channels]){return Err("E_MODEL: convolution channels".into());}
    let kernel=&w.shape[2..];let mut spatial=Vec::new();
    for i in 0..dimensions{
        let size=if transpose{(x.shape[i+2]-1).checked_mul(stride[i]).and_then(|v|v.checked_add(kernel[i])).and_then(|v|v.checked_sub(2*padding[i]))}
        else{x.shape[i+2].checked_add(2*padding[i]).and_then(|v|v.checked_sub(kernel[i])).map(|v|v/stride[i]+1)}.ok_or("E_MODEL: convolution extent")?;
        if size==0{return Err("E_MODEL: empty convolution".into());}spatial.push(size);
    }
    let mut shape=vec![x.shape[0],output_channels];shape.extend(&spatial);let count=extent(&shape)?;
    let in_spatial=extent(&x.shape[2..])?;let out_spatial=extent(&spatial)?;let kernel_size=extent(kernel)?;
    let mut output=vec![0.0;count];let in_stride=strides(&x.shape[2..]);let out_stride=strides(&spatial);
    for batch in 0..x.shape[0]{for oc in 0..output_channels{for index in 0..out_spatial{output[(batch*output_channels+oc)*out_spatial+index]=bias.map_or(0.0,|b|b.values[oc]);}}}
    if transpose{
        for batch in 0..x.shape[0]{for ic in 0..input_channels{for input_index in 0..in_spatial{
            budget.charge(u64::try_from(output_channels*kernel_size)?,c)?;let coordinate=coordinates(input_index,&x.shape[2..]);
            let mut offsets=[usize::MAX;64];
            if kernel_size<=offsets.len(){for ki in 0..kernel_size{offsets[ki]=convolution_offset(&coordinate,ki,kernel,&stride,&padding,&spatial,&out_stride).unwrap_or(usize::MAX);}}
            for oc in 0..output_channels{for ki in 0..kernel_size{
                let target=if kernel_size<=offsets.len(){(offsets[ki]!=usize::MAX).then_some(offsets[ki])}
                    else{convolution_offset(&coordinate,ki,kernel,&stride,&padding,&spatial,&out_stride)};
                if let Some(target)=target{let oi=(batch*output_channels+oc)*out_spatial+target;
                    output[oi]+=x.values[(batch*input_channels+ic)*in_spatial+input_index]*w.values[(ic*output_channels+oc)*kernel_size+ki];}
            }}
        }}}
    }else{
        for batch in 0..x.shape[0]{for output_index in 0..out_spatial{
            let coordinate=coordinates(output_index,&spatial);let mut offsets=[usize::MAX;64];
            if kernel_size<=offsets.len(){for ki in 0..kernel_size{offsets[ki]=convolution_offset(&coordinate,ki,kernel,&stride,&padding,&x.shape[2..],&in_stride).unwrap_or(usize::MAX);}}
            for oc in 0..output_channels{
                budget.charge(u64::try_from(input_channels*kernel_size)?,c)?;
                let mut sum=bias.map_or(0.0,|b|b.values[oc]as f64);
                for ic in 0..input_channels{for ki in 0..kernel_size{
                    let source=if kernel_size<=offsets.len(){(offsets[ki]!=usize::MAX).then_some(offsets[ki])}
                        else{convolution_offset(&coordinate,ki,kernel,&stride,&padding,&x.shape[2..],&in_stride)};
                    if let Some(source)=source{sum+=x.values[(batch*input_channels+ic)*in_spatial+source]as f64*w.values[(oc*input_channels+ic)*kernel_size+ki]as f64;}
                }}output[(batch*output_channels+oc)*out_spatial+output_index]=sum as f32;
            }
        }}
    }Tensor::new(shape,output)
}

fn structural(op:&str,args:&[&Tensor],attrs:&Value)->Result<Tensor>{
    let x=args[0];match op{
        "time_embedding"=>{
            if x.shape.len()!=1{return Err("E_MODEL: time input rank".into());}
            let width=integer(attrs,"width")?;let scale=number(attrs,"scale",1000.0)?;
            if width==0||width%2!=0{return Err("E_MODEL: time feature width".into());}
            let mut values=vec![0.0;x.values.len()*width];
            for (row,&time)in x.values.iter().enumerate(){for pair in 0..width/2{
                let phase=time as f64*libm::exp(-libm::log(10000.0)*(2*pair)as f64/width as f64)*scale;
                values[row*width+2*pair]=libm::sin(phase)as f32;values[row*width+2*pair+1]=libm::cos(phase)as f32;
            }}Tensor::new(vec![x.values.len(),width],values)
        },
        "expand"=>{
            let shape=integers(&attrs["shape"])?;if broadcast(&x.shape,&shape)?!=shape{return Err("E_MODEL: expanded shape".into());}
            let values=(0..extent(&shape)?).map(|i|x.values[broadcast_index(&coordinates(i,&shape),&x.shape)]).collect();Tensor::new(shape,values)
        },
        "unit_norm"=>{
            let width=*x.shape.last().ok_or("E_MODEL: unit norm rank")?;let epsilon=number(attrs,"epsilon",1e-12)?;
            let mut values=x.values.clone();
            for row in 0..values.len()/width{let start=row*width;let length=libm::sqrt(x.values[start..start+width].iter().map(|v|(*v as f64).powi(2)).sum::<f64>()).max(epsilon);
                for i in 0..width{values[start+i]=(x.values[start+i]as f64/length)as f32;}}
            Tensor::new(x.shape.clone(),values)
        },
        "bilinear"=>{
            if x.shape.len()!=4{return Err("E_MODEL: bilinear rank".into());}
            let height=integer(attrs,"height")?;let width=integer(attrs,"width")?;
            if height==0||width==0{return Err("E_MODEL: bilinear extent".into());}
            let (batch,channels,ih,iw)=(x.shape[0],x.shape[1],x.shape[2],x.shape[3]);let mut values=vec![0.0;batch*channels*height*width];
            for b in 0..batch{for channel in 0..channels{for y in 0..height{for z in 0..width{
                let fy=((y as f64+0.5)*ih as f64/height as f64-0.5).max(0.0);let fx=((z as f64+0.5)*iw as f64/width as f64-0.5).max(0.0);
                let y0=(fy.floor()as usize).min(ih-1);let x0=(fx.floor()as usize).min(iw-1);let y1=(y0+1).min(ih-1);let x1=(x0+1).min(iw-1);
                let dy=fy-y0 as f64;let dx=fx-x0 as f64;let base=(b*channels+channel)*ih*iw;
                let a=x.values[base+y0*iw+x0]as f64*(1.0-dx)+x.values[base+y0*iw+x1]as f64*dx;
                let q=x.values[base+y1*iw+x0]as f64*(1.0-dx)+x.values[base+y1*iw+x1]as f64*dx;
                values[((b*channels+channel)*height+y)*width+z]=(a*(1.0-dy)+q*dy)as f32;
            }}}}Tensor::new(vec![batch,channels,height,width],values)
        },
        "threshold_mask"=>{
            if x.shape.len()!=4{return Err("E_MODEL: mask rank".into());}
            let prefix=integer(attrs,"prefix")?;let(b,queries,spatial)=(x.shape[0],x.shape[1],x.shape[2]*x.shape[3]);let length=prefix+spatial;let mut values=vec![1.0;b*queries*length];
            for row in 0..b*queries{let source=&x.values[row*spatial..(row+1)*spatial];let empty=!source.iter().any(|v|*v>=0.0);
                for i in 0..spatial{values[row*length+prefix+i]=if empty||source[i]>=0.0{1.0}else{0.0};}}
            Tensor::new(vec![b,1,queries,length],values)
        },
        "reshape"=>Tensor::new(integers(&attrs["shape"])?,x.values.clone()),
        "transpose"=>{
            let permutation=integers(&attrs["permutation"])?;
            let mut sorted=permutation.clone();sorted.sort();
            if sorted!=(0..x.shape.len()).collect::<Vec<_>>(){return Err("E_MODEL: transpose permutation".into());}
            let shape=permutation.iter().map(|&i|x.shape[i]).collect::<Vec<_>>();let source_stride=strides(&x.shape);let mut values=vec![0.0;x.values.len()];
            for (i,value) in values.iter_mut().enumerate(){let target=coordinates(i,&shape);let mut original=vec![0;x.shape.len()];for (axis,&p) in permutation.iter().enumerate(){original[p]=target[axis];}*value=x.values[offset(&original,&source_stride)];}Tensor::new(shape,values)
        },
        "concat"=>{
            let axis=integer(attrs,"axis")?;if axis>=x.shape.len(){return Err("E_MODEL: concatenation axis".into());}
            let mut shape=x.shape.clone();shape[axis]=0;
            for a in args{if a.shape.len()!=shape.len()||a.shape.iter().enumerate().any(|(i,&s)|i!=axis&&s!=x.shape[i]){return Err("E_MODEL: concatenation shape".into());}shape[axis]+=a.shape[axis];}
            let outer=extent(&shape[..axis])?;let inner=extent(&shape[axis+1..])?;let mut values=Vec::with_capacity(extent(&shape)?);
            for row in 0..outer{for a in args{let size=a.shape[axis]*inner;values.extend_from_slice(&a.values[row*size..(row+1)*size]);}}Tensor::new(shape,values)
        },
        "slice"|"pad"=>{
            let shape=integers(&attrs["shape"])?;let start=integers(&attrs["start"])?;
            if shape.len()!=x.shape.len()||start.len()!=shape.len(){return Err("E_MODEL: slice/padding rank".into());}
            let mut values=vec![0.0;extent(&shape)?];let source_stride=strides(&x.shape);
            for (i,value) in values.iter_mut().enumerate(){let mut coord=coordinates(i,&shape);let mut inside=true;
                for axis in 0..coord.len(){if op=="slice"{coord[axis]+=start[axis];if coord[axis]>=x.shape[axis]{return Err("E_MODEL: slice bounds".into());}}
                    else if coord[axis]<start[axis]||coord[axis]-start[axis]>=x.shape[axis]{inside=false;break;}else{coord[axis]-=start[axis];}}
                if inside{*value=x.values[offset(&coord,&source_stride)];}
            }Tensor::new(shape,values)
        },
        "embedding"=>{
            let table=args.get(1).ok_or("E_MODEL: embedding table")?;if table.shape.len()!=2{return Err("E_MODEL: embedding rank".into());}
            let mut shape=x.shape.clone();shape.push(table.shape[1]);let mut values=Vec::with_capacity(extent(&shape)?);
            for &index in &x.values{if index<0.0||index.fract()!=0.0||index as usize>=table.shape[0]{return Err("E_MODEL: token outside vocabulary".into());}
                let start=index as usize*table.shape[1];values.extend_from_slice(&table.values[start..start+table.shape[1]]);}Tensor::new(shape,values)
        },
        "adaptive_avg_pool"=>{
            if x.shape.len()!=3{return Err("E_MODEL: pool rank".into());}let out=integer(attrs,"length")?;let (b,n,d)=(x.shape[0],x.shape[1],x.shape[2]);
            if out==0{return Err("E_MODEL: empty pool".into());}let mut values=vec![0.0;b*out*d];
            for batch in 0..b{for i in 0..out{let start=i*n/out;let end=((i+1)*n).div_ceil(out);
                for channel in 0..d{let sum=(start..end).map(|j|x.values[(batch*n+j)*d+channel]as f64).sum::<f64>();values[(batch*out+i)*d+channel]=(sum/(end-start)as f64)as f32;}
            }}Tensor::new(vec![b,out,d],values)
        },
        "softmax"=>{
            let axis=integer(attrs,"axis")?;if axis>=x.shape.len(){return Err("E_MODEL: softmax axis".into());}
            let outer=extent(&x.shape[..axis])?;let n=x.shape[axis];let inner=extent(&x.shape[axis+1..])?;let mut values=x.values.clone();
            for row in 0..outer{for col in 0..inner{let max=(0..n).map(|k|x.values[(row*n+k)*inner+col]).fold(f32::NEG_INFINITY,f32::max);let sum=(0..n).map(|k|libm::exp((x.values[(row*n+k)*inner+col]-max)as f64)).sum::<f64>();
                for k in 0..n{values[(row*n+k)*inner+col]=(libm::exp((x.values[(row*n+k)*inner+col]-max)as f64)/sum)as f32;}}}Tensor::new(x.shape.clone(),values)
        },
        _=>Err("E_CAPABILITY: unsupported structural tensor operator".into())
    }
}

fn generated(op:&str,attrs:&Value)->Result<Tensor>{
    let shape=integers(&attrs["shape"])?;let mut values=vec![0.0;extent(&shape)?];
    if op=="constant"{let source=attrs["values"].as_array().ok_or("E_MODEL: constant values")?;if source.len()!=values.len(){return Err("E_MODEL: constant extent".into());}
        for (out,value)in values.iter_mut().zip(source){*out=value.as_f64().filter(|v|v.is_finite()).ok_or("E_MODEL: constant numeric")? as f32;}}
    else if op=="position_grid"{
        if shape.len()!=3||shape[0]!=1||shape[2]%2!=0{return Err("E_MODEL: positional shape".into());}
        let spatial=integers(&attrs["spatial"])?;if extent(&spatial)?!=shape[1]{return Err("E_MODEL: positional extent".into());}
        let d=shape[2];for index in 0..shape[1]{let coordinates=coordinates(index,&spatial);for pair in 0..d/2{
            let scale=libm::exp(-libm::log(10000.0)*(2*pair)as f64/d as f64);
            for position in &coordinates{let phase=*position as f64*scale;values[index*d+2*pair]+= (libm::sin(phase)/libm::sqrt(spatial.len()as f64))as f32;values[index*d+2*pair+1]+=(libm::cos(phase)/libm::sqrt(spatial.len()as f64))as f32;}
        }}
    }else{return Err("E_CAPABILITY: generated tensor operator".into());}Tensor::new(shape,values)
}

/// The forward algebra is shared by inference and the separately authorized
/// reverse-mode acquisition engine. Topology and parameters remain file-owned.
/// The caller admits output storage before invoking this primitive.
pub(crate) fn primitive_shape(op:&str,args:&[&Tensor],attrs:&Value)->Result<Vec<usize>>{
    for arg in args{if arg.shape.len()>16||arg.shape.contains(&0)||extent(&arg.shape)?!=arg.values.len(){return Err("E_MODEL: admitted tensor shape/extent".into());}}
    primitive_shape_dimensions(op,args.len(),|i|args[i].shape.as_slice(),attrs)
}

/// Admission of an owned, not yet materialized architecture uses exactly
/// the same operator shape algebra, without manufacturing parameter storage.
/// Runtime invocation still enters primitive_shape and checks every extent.
pub(crate) fn primitive_shape_descriptors(op:&str,args:&[&[usize]],attrs:&Value)->Result<Vec<usize>>{
    primitive_shape_dimensions(op,args.len(),|i|args[i],attrs)
}
/// Storage-backed operands use the same topology algebra.
pub(crate) fn primitive_shape_only(op:&str,shapes:&[&[usize]],attrs:&Value)->Result<Vec<usize>>{
    primitive_shape_dimensions(op,shapes.len(),|i|shapes[i],attrs)
}
fn primitive_shape_dimensions<'a>(op:&str,arity:usize,shape_at:impl Fn(usize)->&'a [usize],attrs:&Value)->Result<Vec<usize>>{
    for i in 0..arity{
        let shape=shape_at(i);
        if shape.len()>16||shape.contains(&0){return Err("E_MODEL: admitted tensor shape/extent".into());}
        extent(shape)?;
    }
    let valid=match op{
        "constant"|"position_grid"=>arity==0,"linear"|"conv"|"conv_transpose"=>(2..=3).contains(&arity),
        "rms_norm"|"embedding"|"batch_matmul"=>arity==2,"group_norm"=>arity==3,"attention"=>(3..=4).contains(&arity),
        "concat"=>arity!=0,"add"|"sub"|"mul"|"div"|"not_equal"=>(1..=2).contains(&arity),_=>arity==1,
    };
    if !valid{return Err("E_MODEL: exact native primitive input arity".into());}
    let x=if arity==0{&[][..]}else{shape_at(0)};
    let result=match op{
        "constant"|"position_grid"|"expand"|"slice"|"pad"|"reshape"=>{
            let shape=integers(&attrs["shape"])?;
            match op{
                "reshape" if extent(&shape)?!=extent(x)?=>return Err("E_MODEL: reshape extent".into()),
                "expand" if broadcast(x,&shape)?!=shape=>return Err("E_MODEL: expand extent".into()),
                "slice"|"pad"=>{let start=integers(&attrs["start"])?;
                    if start.len()!=shape.len()||x.len()!=shape.len(){return Err("E_MODEL: slice/padding rank".into());}
                    if op=="slice"&&start.iter().zip(&shape).zip(x).any(|((start,size),bound)|start.checked_add(*size).is_none_or(|end|end>*bound)){
                        return Err("E_MODEL: slice extent".into());
                    }
                },_=>{},
            }shape
        },
        "linear"=>{
            let w=shape_at(1);if x.is_empty()||w.len()!=2||x.last()!=w.get(1){return Err("E_MODEL: linear dimensions".into());}
            if (arity>2&&shape_at(2)!=[w[0]].as_slice()){return Err("E_MODEL: linear bias dimensions".into());}
            let mut shape=x.to_vec();*shape.last_mut().ok_or("E_MODEL: linear rank")?=w[0];shape
        },
        "conv"|"conv_transpose"=>{
            let dimensions=x.len().checked_sub(2).filter(|n|(1..=3).contains(n)).ok_or("E_MODEL: convolution rank")?;
            let w=shape_at(1);let stride=integers(&attrs["stride"])?;let padding=integers(&attrs["padding"])?;
            if w.len()!=x.len()||stride.len()!=dimensions||padding.len()!=dimensions||stride.contains(&0){return Err("E_MODEL: convolution topology".into());}
            let transposed=op=="conv_transpose";let(ic,oc)=if transposed{(w[0],w[1])}else{(w[1],w[0])};
            if x[1]!=ic||(arity>2&&shape_at(2)!=[oc].as_slice()){return Err("E_MODEL: convolution channels/bias".into());}
            let mut shape=vec![x[0],oc];for axis in 0..dimensions{
                let pad=padding[axis].checked_mul(2).ok_or("E_LIMIT: convolution padding")?;
                let size=if transposed{(x[axis+2]-1).checked_mul(stride[axis]).and_then(|n|n.checked_add(w[axis+2])).and_then(|n|n.checked_sub(pad))}
                    else{x[axis+2].checked_add(pad).and_then(|n|n.checked_sub(w[axis+2])).and_then(|n|(n/stride[axis]).checked_add(1))};
                shape.push(size.filter(|n|*n>0).ok_or("E_MODEL: convolution extent")?);
            }shape
        },
        "batch_matmul"=>{let z=shape_at(1);if x.len()!=3||z.len()!=3||x[0]!=z[0]||x[2]!=z[1]{return Err("E_MODEL: batch matrix extent".into());}vec![x[0],x[1],z[2]]},
        "transpose"=>{let p=integers(&attrs["permutation"])?;let mut ordered=p.clone();ordered.sort();if ordered!=(0..x.len()).collect::<Vec<_>>(){return Err("E_MODEL: permutation".into());}p.iter().map(|i|x[*i]).collect()},
        "concat"=>{let axis=integer(attrs,"axis")?;if axis>=x.len(){return Err("E_MODEL: concatenation axis".into());}let mut shape=x.to_vec();shape[axis]=0;
            for index in 0..arity{let arg=shape_at(index);
                if arg.len()!=shape.len()||arg.iter().enumerate().any(|(i,n)|i!=axis&&*n!=x[i]){return Err("E_MODEL: concatenation shape".into());}
                shape[axis]=shape[axis].checked_add(arg[axis]).ok_or("E_LIMIT: concatenation extent")?;}shape},
        "embedding"=>{let w=shape_at(1);if w.len()!=2{return Err("E_MODEL: embedding table rank".into());}let mut shape=x.to_vec();shape.push(w[1]);shape},
        "adaptive_avg_pool"=>{if x.len()!=3{return Err("E_MODEL: pooling rank".into());}vec![x[0],integer(attrs,"length")?,x[2]]},
        "time_embedding"=>{if x.len()!=1{return Err("E_MODEL: time rank".into());}vec![x[0],integer(attrs,"width")?]},
        "bilinear"=>{if x.len()!=4{return Err("E_MODEL: interpolation rank".into());}vec![x[0],x[1],integer(attrs,"height")?,integer(attrs,"width")?]},
        "threshold_mask"=>{if x.len()!=4{return Err("E_MODEL: mask rank".into());}vec![x[0],1,x[1],extent(&x[2..])?.checked_add(integer(attrs,"prefix")?).ok_or("E_LIMIT: mask extent")?]},
        "add"|"sub"|"mul"|"div"|"not_equal"=>if arity>1{broadcast(x,shape_at(1))?}else{x.to_vec()},
        "rms_norm"=>{let width=*x.last().ok_or("E_MODEL: RMS norm rank")?;
            if shape_at(1)!=[width].as_slice()||number(attrs,"epsilon",1e-6)?<=0.0{return Err("E_MODEL: RMS norm shape/epsilon".into());}x.to_vec()},
        "group_norm"=>{if x.len()<3{return Err("E_MODEL: group norm rank".into());}let groups=integer(attrs,"groups")?;
            if groups==0||x[1]%groups!=0||shape_at(1)!=[x[1]].as_slice()||shape_at(2)!=[x[1]].as_slice()||number(attrs,"epsilon",1e-5)?<=0.0{return Err("E_MODEL: group norm shape/epsilon".into());}x.to_vec()},
        "softmax"=>{if integer(attrs,"axis")?>=x.len(){return Err("E_MODEL: softmax axis".into());}x.to_vec()},
        "attention"=>{let k=shape_at(1);let v=shape_at(2);
            if x.len()!=3||k.len()!=3||v!=k||x[0]!=k[0]||x[2]!=k[2]{return Err("E_MODEL: attention shapes".into());}let heads=integer(attrs,"heads")?;
            if heads==0||x[2]%heads!=0||attrs.get("causal").is_some_and(|v|!v.is_boolean()){return Err("E_MODEL: attention heads/causality".into());}
            if arity>3&&shape_at(3).len()>4{return Err("E_MODEL: attention mask rank".into());}
            if arity>3{let target=vec![x[0],heads,x[1],k[1]];if broadcast(shape_at(3),&target)?!=target{return Err("E_MODEL: attention mask shape".into());}}x.to_vec()},
        "unit_norm"=>{if x.is_empty()||number(attrs,"epsilon",1e-12)?<=0.0{return Err("E_MODEL: unit norm rank/epsilon".into());}x.to_vec()},
        "clamp"=>{if number(attrs,"min",f32::MIN as f64)?>number(attrs,"max",f32::MAX as f64)?{return Err("E_MODEL: clamp interval".into());}x.to_vec()},
        "silu"|"sigmoid"|"tanh"|"sin"|"cos"|"exp"|"log"|"sqrt"|"relu"|"softplus"=>x.to_vec(),
        _=>return Err("E_CAPABILITY: generic native tensor operator".into()),
    };
    if result.len()>16||result.contains(&0){return Err("E_MODEL: native primitive nonempty bounded rank".into());}
    extent(&result)?;Ok(result)
}

pub(crate) fn primitive(op:&str,args:&[&Tensor],attrs:&Value,budget:&mut Budget,cancelled:&AtomicBool)->Result<Tensor>{
    // Shape/arity admission precedes both reference and device allocations.
    primitive_shape(op,args,attrs)?;
    if let Some(output)=crate::native_acceleration::forward(op,args,attrs,budget,cancelled)?{return Ok(output);}
    let before=budget.work;let start=std::time::Instant::now();let output=primitive_reference(op,args,attrs,budget,cancelled);
    budget.acceleration.record_reference(op,"forward",start.elapsed().as_nanos().min(u64::MAX as u128)as u64,budget.work.saturating_sub(before));output
}

pub(crate) fn primitive_reference(op:&str,args:&[&Tensor],attrs:&Value,budget:&mut Budget,cancelled:&AtomicBool)->Result<Tensor>{
    let valid=match op{
        "constant"|"position_grid"=>args.is_empty(),"linear"|"conv"|"conv_transpose"=>(2..=3).contains(&args.len()),
        "rms_norm"|"embedding"|"batch_matmul"=>args.len()==2,"group_norm"=>args.len()==3,"attention"=>(3..=4).contains(&args.len()),
        "concat"=>!args.is_empty(),"add"|"sub"|"mul"|"div"|"not_equal"=>(1..=2).contains(&args.len()),_=>args.len()==1,
    };
    if !valid{return Err("E_MODEL: exact native primitive input arity".into());}
    match op{
        "constant"|"position_grid"=>generated(op,attrs),
        "linear"=>{let x=args[0];let w=args[1];if w.shape.len()!=2{return Err("E_MODEL: linear weight rank".into());}
            budget.charge(u64::try_from(x.values.len())?.checked_mul(w.shape[0]as u64).ok_or("E_LIMIT: linear work")?,cancelled)?;linear(x,w,args.get(2).copied())},
        "rms_norm"|"group_norm"=>norm(args[0],args[1],args.get(2).copied(),attrs,op=="group_norm"),
        "attention"=>attention(args[0],args[1],args[2],args.get(3).copied(),attrs,budget,cancelled),
        "conv"|"conv_transpose"=>convolution(args[0],args[1],args.get(2).copied(),attrs,op=="conv_transpose",budget,cancelled),
        "batch_matmul"=>{
            let a=args[0];let b=args[1];if a.shape.len()!=3||b.shape.len()!=3||a.shape[0]!=b.shape[0]||a.shape[2]!=b.shape[1]{return Err("E_MODEL: batched matrix shape".into());}
            let(batch,rows,inner,columns)=(a.shape[0],a.shape[1],a.shape[2],b.shape[2]);let mut output=vec![0.0;extent(&[batch,rows,columns])?];
            for batch_index in 0..batch{for row in 0..rows{budget.charge(u64::try_from(inner)?.checked_mul(columns as u64).ok_or("E_LIMIT: matmul work")?,cancelled)?;
                for column in 0..columns{let mut sum=0.0;for k in 0..inner{sum+=a.values[(batch_index*rows+row)*inner+k]as f64*b.values[(batch_index*inner+k)*columns+column]as f64;}
                    output[(batch_index*rows+row)*columns+column]=sum as f32;}}}
            Tensor::new(vec![batch,rows,columns],output)
        },
        "reshape"|"transpose"|"concat"|"slice"|"pad"|"embedding"|"adaptive_avg_pool"|"softmax"|"time_embedding"|"expand"|"unit_norm"|"bilinear"|"threshold_mask"=>structural(op,args,attrs),
        _=>elementwise(op,args[0],args.get(1).copied(),attrs),
    }
}

/// Execute a canonical file-owned typed program. Live intermediate values are
/// released at their final edge; parameter chunks are read only when reached.
/// Input/output residency belongs to the caller. This function admits its
/// actual internal copies and output-clone peak, then restores the caller's
/// baseline on both success and failure. Callers must reserve returned tensors
/// for the full lifetime of those arrays before another operation proceeds.
/// A stable ready frontier over the declared, topologically ordered graph.
pub(crate) struct ReadyGraph {
    remaining:Vec<usize>,children:Vec<Vec<usize>>,ready:std::collections::BTreeSet<usize>,done:usize
}
impl ReadyGraph{
    pub(crate) fn new(nodes:&[Value],inputs:&serde_json::Map<String,Value>,parameters:&serde_json::Map<String,Value>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut edges=0u64;for node in nodes{edges=edges.checked_add(node["inputs"].as_array().ok_or("E_MODEL: input edges")?.len()as u64).ok_or("E_LIMIT: graph edges")?;}
        b.reserve((nodes.len()as u64).checked_mul(384).and_then(|n|edges.checked_mul(96).and_then(|e|n.checked_add(e))).ok_or("E_LIMIT: ready graph workspace")?)?;
        let mut ids=BTreeMap::<&str,usize>::new();let mut remaining=vec![0;nodes.len()];let mut children=vec![Vec::new();nodes.len()];let mut ready=std::collections::BTreeSet::new();
        for (index,node) in nodes.iter().enumerate(){
            b.charge(1,c)?;let id=node["id"].as_str().ok_or("E_MODEL: node identity")?;
            if inputs.contains_key(id)||parameters.contains_key(id)||ids.contains_key(id){return Err("E_MODEL: duplicate graph identity".into());}
            let mut parents=std::collections::BTreeSet::new();
            for e in node["inputs"].as_array().ok_or("E_MODEL: graph input edges")?{
                b.charge(1,c)?;let e=e.as_str().ok_or("E_MODEL: edge identity")?;
                if let Some(parent)=ids.get(e){parents.insert(*parent);}else if !inputs.contains_key(e)&&!parameters.contains_key(e){return Err("E_MODEL: unresolved/forward edge".into());}
            }
            for parent in &parents{children[*parent].push(index);}
            remaining[index]=parents.len();if parents.is_empty(){ready.insert(index);}ids.insert(id,index);
        }
        Ok(Self{remaining,children,ready,done:0})
    }
    pub(crate) fn candidates(&self)->Vec<usize>{self.ready.iter().take(3).copied().collect()}
    pub(crate) fn complete(&mut self,index:usize)->Result<()>{
        if !self.ready.remove(&index){return Err("E_INVARIANT: completing nonready graph node".into());}
        self.done+=1;for child in &self.children[index]{let n=&mut self.remaining[*child];*n=n.checked_sub(1).ok_or("E_INVARIANT: graph dependency count")?;if *n==0{self.ready.insert(*child);}}Ok(())
    }
    pub(crate) fn finish(&self)->Result<()>{if self.done!=self.remaining.len(){Err("E_MODEL: graph dependency frontier did not complete".into())}else{Ok(())}}
}
fn graph_inputs<'a>(node:&'a Value)->Result<Vec<&'a str>>{
    node["inputs"].as_array().ok_or("E_MODEL: edges")?.iter().map(|v|v.as_str().ok_or_else(||"E_MODEL: edge".into())).collect()
}
fn materialize_inputs(names:&[&str],values:&mut BTreeMap<String,Tensor>,parameters:&serde_json::Map<String,Value>,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for name in names{if !values.contains_key(*name){
        let descriptor=parameters.get(*name).ok_or("E_MODEL: unresolved/forward edge")?;
        let shape=integers(&descriptor["shape"])?;
        b.reserve((extent(&shape)?as u64).checked_mul(4).ok_or("E_LIMIT: parameter bytes")?)?;
        let tensor=source.load(name,descriptor,b,c)?;if tensor.shape!=shape{return Err("E_MODEL: parameter shape".into());}values.insert((*name).to_owned(),tensor);
    }}Ok(())
}
fn release_graph_inputs(names:&[&str],refs:&mut BTreeMap<String,usize>,values:&mut BTreeMap<String,Tensor>,b:&mut Budget)->Result<()>{
    for name in names{let count=refs.get_mut(*name).ok_or("E_INVARIANT: graph reference count")?;*count=count.checked_sub(1).ok_or("E_INVARIANT: exhausted graph reference")?;
        if *count==0{if let Some(tensor)=values.remove(*name){b.release(tensor.bytes()?);}}
    }Ok(())
}
fn graph_wave(indices:&[usize],nodes:&[Value],values:&mut BTreeMap<String,Tensor>,parameters:&serde_json::Map<String,Value>,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Tensor>>>{
    if !cfg!(target_os="android")||indices.len()<2||!indices.iter().any(|i|nodes[*i]["op"].as_str().is_some_and(|op|b.acceleration.has_device_route(op,"forward"))){return Ok(None);}
    let mut missing=std::collections::BTreeSet::new();let mut names=Vec::new();let mut need=0u64;
    for idx in indices{
        let node=&nodes[*idx];let inputs=graph_inputs(node)?;
        for name in &inputs{if !values.contains_key(*name)&&missing.insert(*name){let shape=integers(&parameters.get(*name).ok_or("E_MODEL: wave parameter")?["shape"])?;need=need.checked_add((extent(&shape)?as u64).checked_mul(12).ok_or("E_LIMIT: wave operand")?).ok_or("E_LIMIT: wave operands")?;}}
        need=need.checked_add((extent(&integers(&node["shape"])?)?as u64).checked_mul(16).ok_or("E_LIMIT: wave output")?).ok_or("E_LIMIT: wave outputs")?;
        names.push(inputs);
    }
    if need.checked_add(12<<20).is_none_or(|n|n>b.max_bytes.saturating_sub(b.live_bytes)/2){return Ok(None);}
    for inputs in &names{materialize_inputs(inputs,values,parameters,source,b,c)?;}
    let mut jobs=Vec::new();
    for (idx,inputs) in indices.iter().zip(names.iter()){
        let node=&nodes[*idx];let op=node["op"].as_str().ok_or("E_MODEL: operator")?;
        let args=inputs.iter().map(|name|values.get(*name).ok_or("E_MODEL: missing ready edge")).collect::<std::result::Result<Vec<_>,_>>()?;
        if primitive_shape(op,&args,&node["attrs"])?!=integers(&node["shape"])?{return Err("E_MODEL: ready node typed shape".into());}
        jobs.push(crate::native_acceleration::ForwardJob{op,args,attrs:&node["attrs"]});
    }
    crate::native_acceleration::execute_ready_wave(&jobs,b,c)
}
/// Project an actual signed optional-specialist graph before parameter
/// readers, liveness planning or any operator dispatch. Default ordinary
/// execution uses the complete graph. An explicit selected set is a
/// controlled route, never evidence that a learned specialist is unnecessary.
/// Bypassing a residual substitutes its original base edge directly; only
/// descendants needed by the selected outputs survive, including any
/// shared parameters still used by another active operation.
pub(crate) fn route_specialists(program:&Value,selection:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let nodes=program["nodes"].as_array().ok_or("E_MODEL: specialist graph nodes")?;
    let inputs=program["inputs"].as_object().ok_or("E_MODEL: specialist graph inputs")?;
    let parameters=program["parameters"].as_object().ok_or("E_MODEL: specialist graph parameters")?;
    let outputs=program["outputs"].as_object().ok_or("E_MODEL: specialist graph outputs")?;
    let admitted=crate::native_program::value_bytes(program,b.max_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: sparse specialist graph workspace")?;
    b.reserve(admitted)?;b.charge(admitted.div_ceil(32),c)?;
    let mut selected=std::collections::BTreeSet::new();
    for value in selection.as_array().ok_or("E_TYPE: selected specialist identities")?{
        let id=value.as_str().ok_or("E_TYPE: selected specialist identity")?;
        if !selected.insert(id.to_owned()){return Err("E_CONFLICT: duplicate selected specialist".into());}
    }
    let mut shapes=BTreeMap::<&str,&Value>::new();let mut by_id=BTreeMap::<&str,&Value>::new();
    for (name,row)in inputs.iter().chain(parameters){shapes.insert(name,&row["shape"]);}
    for node in nodes{let id=node["id"].as_str().ok_or("E_TYPE: native specialist node")?;
        if shapes.insert(id,&node["shape"]).is_some()||by_id.insert(id,node).is_some(){return Err("E_MODEL: duplicate specialist graph edge".into());}}
    let mut declared=std::collections::BTreeSet::new();let mut aliases=BTreeMap::<&str,&str>::new();
    for node in nodes{
        b.charge(1,c)?;
        let Some(value)=node["attrs"].get("optionalSpecialist")else{continue};
        let id=value.as_str().filter(|id|!id.is_empty()&&id.len()<=128&&id.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
            .ok_or("E_TYPE: signed optional specialist identity")?;
        let args=graph_inputs(node)?;let edge=node["id"].as_str().ok_or("E_TYPE: specialist residual identity")?;
        if node["op"]!="add"||args.len()!=2||node["attrs"].get("scalar").is_some()||shapes.get(args[0])!=Some(&&node["shape"])||shapes.get(args[1])!=Some(&&node["shape"]){
            return Err("E_MODEL: signed optional specialist is not an exact residual".into());
        }
        declared.insert(id.to_owned());
        if !selected.contains(id){aliases.insert(edge,args[0]);}
    }
    if !selected.is_subset(&declared){return Err("E_SCOPE: this signed graph does not own all selected specialists".into());}
    fn original<'a>(mut id:&'a str,aliases:&BTreeMap<&'a str,&'a str>,b:&mut Budget,c:&AtomicBool)->Result<&'a str>{
        let mut visited=0usize;while let Some(next)=aliases.get(id){b.charge(1,c)?;visited+=1;if visited>aliases.len(){return Err("E_MODEL: cyclic optional specialist alias".into());}id=*next;}Ok(id)
    }
    let mut needed=std::collections::BTreeSet::<&str>::new();let mut frontier=Vec::new();let mut routed_outputs=serde_json::Map::new();
    for (name,value)in outputs{let edge=original(value.as_str().ok_or("E_MODEL: specialist output")?,&aliases,b,c)?;frontier.push(edge);routed_outputs.insert(name.clone(),json!(edge));}
    while let Some(edge)=frontier.pop(){b.charge(1,c)?;if !needed.insert(edge){continue;}
        if let Some(node)=by_id.get(edge){for value in graph_inputs(node)?{frontier.push(original(value,&aliases,b,c)?);}}
        else if !shapes.contains_key(edge){return Err("E_MODEL: unavailable specialist graph ancestor".into());}
    }
    let mut active_nodes=Vec::new();
    for node in nodes{b.charge(1,c)?;let id=node["id"].as_str().unwrap_or_default();
        if !needed.contains(id){continue;}
        let mut row=node.clone();for value in row["inputs"].as_array_mut().ok_or("E_MODEL: specialist graph edges")?{
            *value=json!(original(value.as_str().ok_or("E_TYPE: specialist operand")?,&aliases,b,c)?);
        }
        active_nodes.push(row);
    }
    let mut active_parameters=serde_json::Map::new();let(mut total,mut active)=(0u64,0u64);let mut omitted=Vec::new();
    for (name,row)in parameters{b.charge(1,c)?;let count=extent(&integers(&row["shape"])?)? as u64;
        total=total.checked_add(count).ok_or("E_LIMIT: total specialist parameter elements")?;
        if needed.contains(name.as_str()){active=active.checked_add(count).ok_or("E_LIMIT: active specialist parameter elements")?;active_parameters.insert(name.clone(),row.clone());}
        else{omitted.push(name.clone());}
    }
    let report=json!({"schema":"asterion.explicit-specialist-route/1","declared":declared,"active":selected,
        "totalParameterElements":total,"activeParameterElements":active,"omittedParameterElements":total-active,
        "omittedParameters":omitted,"totalNodes":nodes.len(),"activeNodes":active_nodes.len(),"omittedNodes":nodes.len()-active_nodes.len(),
        "competenceVerified":false});
    let mut graph=Value::Object(program.as_object().ok_or("E_MODEL: specialist program")?.iter()
        .filter(|(name,_)|!matches!(name.as_str(),"nodes"|"parameters"|"outputs")).map(|(name,row)|(name.clone(),row.clone())).collect());
    graph["nodes"]=json!(active_nodes);graph["parameters"]=Value::Object(active_parameters);graph["outputs"]=Value::Object(routed_outputs);
    Ok((graph,report))
}
pub fn execute(program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,budget:&mut Budget,cancelled:&AtomicBool)->Result<BTreeMap<String,Tensor>>{
    if let Some(storage)=source.inference_storage(){
        if paged::needs_spill(program,budget,cancelled)?{
            return paged::execute(storage,program,inputs,source,budget,cancelled);
        }
    }
    execute_resident(program,inputs,source,budget,cancelled)
}
/// Pure actual signed graph liveness; this is a planning observation,
/// not a device qualification or a new memory grant.
pub(crate) fn flow_route_resources(program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let actual=paged::route_resources(program,b,c)?;
    Ok(json!({"residentBytes":actual.resident_bytes,"recordPeakBytes":actual.record_peak_bytes,
        "oneFieldWriteBytes":actual.one_field_write_bytes,"includesAllContextPages":false}))
}
pub(crate) fn flow_resident_requirement(program:&Value,state:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<u64>{
    let state_peak=state.bytes()?.checked_mul(5).ok_or("E_LIMIT: flow state workspace")?;
    let state_min=state_peak.checked_mul(2).ok_or("E_LIMIT: flow state requirement")?;
    if state_min>b.max_bytes.saturating_sub(b.live_bytes){return Ok(state_min);}
    let graph=paged::needed_bytes(program,b,c)?;
    Ok(state_min.max(state_peak.checked_add(graph).ok_or("E_LIMIT: resident flow requirement")?))
}
pub(crate) fn flow_needs_spill(program:&Value,state:&Tensor,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    Ok(flow_resident_requirement(program,state,b,c)?>b.max_bytes.saturating_sub(b.live_bytes))
}
pub(crate) fn integrate_paged(store:&dyn crate::owned_training::CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],steps:usize,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    paged::integrate(store,program,inputs,source,state_name,time_name,velocity_name,time_shape,steps,&[],None,None,None,true,None,b,c)
}
pub(crate) fn integrate_paged_artwork(store:&dyn crate::owned_training::CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],steps:usize,contexts:&[(Tensor,Tensor)],global:Option<(&Tensor,f32)>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    paged::integrate(store,program,inputs,source,state_name,time_name,velocity_name,time_shape,steps,contexts,None,global,None,true,None,b,c)
}
pub(crate) fn integrate_paged_artwork_aligned(store:&dyn crate::owned_training::CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],steps:usize,contexts:&[(Tensor,Tensor)],global:Option<(&Tensor,f32)>,frame:Option<&artwork_frame::ArtworkFieldFrame>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    paged::integrate(store,program,inputs,source,state_name,time_name,velocity_name,time_shape,steps,contexts,None,global,frame,true,None,b,c)
}
pub(crate) fn integrate_paged_artwork_scoped(store:&dyn crate::owned_training::CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],steps:usize,contexts:&[(Tensor,Tensor)],scoped:Option<&[Option<Vec<f32>>]>,global:Option<(&Tensor,f32)>,frame:Option<&artwork_frame::ArtworkFieldFrame>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    paged::integrate(store,program,inputs,source,state_name,time_name,velocity_name,time_shape,steps,contexts,scoped,global,frame,true,None,b,c)
}
/// A shared lattice needs one actual signed velocity, not a local
/// integrated output. Keep original context (including an actual fixed
/// source latent for explicitly admitted conditional probes) and immutable parameter records
/// live throughout the signed field page course under the same scratch grant.
pub(crate) fn probe_paged_artwork_scoped(store:&dyn crate::owned_training::CheckpointStorage,program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,
    state_name:&str,time_name:&str,velocity_name:&str,time_shape:&[usize],time:f32,contexts:&[(Tensor,Tensor)],scoped:Option<&[Option<Vec<f32>>]>,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
    paged::integrate(store,program,inputs,source,state_name,time_name,velocity_name,time_shape,0,contexts,scoped,None,None,!contexts.is_empty(),Some(time),b,c)
}
pub(crate) fn execute_resident(program:&Value,inputs:&BTreeMap<String,Tensor>,source:&dyn ParameterSource,budget:&mut Budget,cancelled:&AtomicBool)->Result<BTreeMap<String,Tensor>>{
    if program["version"]!=1||program["origin"]!="asterion-developed"{return Err("E_MODEL: unowned or unsupported program".into());}
    let nodes=program["nodes"].as_array().ok_or("E_MODEL: program nodes")?;
    let parameters=program["parameters"].as_object().ok_or("E_MODEL: program parameters")?;
    let signatures=program["inputs"].as_object().ok_or("E_MODEL: program input signatures")?;
    if signatures.len()!=inputs.len(){return Err("E_MODEL: input set".into());}
    let outputs=program["outputs"].as_object().ok_or("E_MODEL: output signatures")?;
    let mut values=BTreeMap::new();let baseline=budget.live_bytes;
    let outcome=(||{
        let mut ready=ReadyGraph::new(nodes,signatures,parameters,budget,cancelled)?;
        let mut references:BTreeMap<String,usize>=BTreeMap::new();
        for node in nodes{for input in graph_inputs(node)?{*references.entry(input.to_owned()).or_default()+=1;}}
        for value in outputs.values(){*references.entry(value.as_str().ok_or("E_MODEL: output edge")?.to_owned()).or_default()+=1;}
        for(name,tensor)in inputs{if integers(&signatures[name]["shape"])?!=tensor.shape{return Err("E_MODEL: native input shape".into());}budget.reserve(tensor.bytes()?)?;values.insert(name.clone(),tensor.clone());}
        loop{
            let indices=ready.candidates();if indices.is_empty(){break;}
            budget.charge(1,cancelled)?;
            let mut wave=None;
            for width in (2..=indices.len()).rev(){if let Some(results)=graph_wave(&indices[..width],nodes,&mut values,parameters,source,budget,cancelled)?{wave=Some((width,results));break;}}
            if let Some((width,results))=wave{
                if results.len()!=width{return Err("E_INVARIANT: ready wave coverage".into());}
                for(idx,tensor)in indices[..width].iter().zip(results.into_iter()){
                    let node=&nodes[*idx];let name=node["id"].as_str().ok_or("E_MODEL: node identity")?;
                    if tensor.shape!=integers(&node["shape"])?{return Err("E_MODEL: wave output shape".into());}
                    budget.reserve(tensor.bytes()?)?;budget.charge(tensor.values.len()as u64,cancelled)?;values.insert(name.to_owned(),tensor);
                }
                for idx in &indices[..width]{release_graph_inputs(&graph_inputs(&nodes[*idx])?,&mut references,&mut values,budget)?;let id=nodes[*idx]["id"].as_str().ok_or("E_MODEL: node identity")?;if !references.contains_key(id){if let Some(t)=values.remove(id){budget.release(t.bytes()?);}}ready.complete(*idx)?;}
                continue;
            }
            let idx=indices[0];let node=&nodes[idx];let name=node["id"].as_str().ok_or("E_MODEL: node identity")?;
            let input_names=graph_inputs(node)?;materialize_inputs(&input_names,&mut values,parameters,source,budget,cancelled)?;
            let args=input_names.iter().map(|name|values.get(*name).ok_or("E_MODEL: missing edge")).collect::<std::result::Result<Vec<_>,_>>()?;
            let op=node["op"].as_str().ok_or("E_MODEL: operator")?;let attrs=&node["attrs"];
            let expected=integers(&node["shape"])?;let bytes=u64::try_from(extent(&expected)?)?.checked_mul(4).ok_or("E_LIMIT: tensor bytes")?;
            if primitive_shape(op,&args,attrs)?!=expected{return Err("E_MODEL: primitive allocation differs from its admitted shape".into());}
            budget.reserve(bytes)?;let result=primitive(op,&args,attrs,budget,cancelled)?;
            if result.shape!=expected{return Err("E_MODEL: computed output shape differs from typed program".into());}
            budget.charge(result.values.len()as u64,cancelled)?;values.insert(name.to_owned(),result);
            release_graph_inputs(&input_names,&mut references,&mut values,budget)?;if !references.contains_key(name){if let Some(t)=values.remove(name){budget.release(t.bytes()?);}}ready.complete(idx)?;
        }
        ready.finish()?;
        let mut result=BTreeMap::new();for(name,edge)in outputs{let edge=edge.as_str().ok_or("E_MODEL: output")?;materialize_inputs(&[edge],&mut values,parameters,source,budget,cancelled)?;let tensor=values.get(edge).ok_or("E_MODEL: unavailable output")?;budget.reserve(tensor.bytes()?)?;result.insert(name.clone(),tensor.clone());}
        Ok(result)
    })();budget.live_bytes=baseline;outcome
}

/// Deterministic reference Heun integration. Random initial state is an explicit
/// pinned input; the caller records the owned seed stream and native context.
/// As with execute(), the caller owns returned-array residency. A field callback
/// accounts its internal computation and restores its entry live-byte baseline;
/// this integrator admits and retains each returned velocity until its last use.
pub fn integrate(mut state:Tensor,steps:usize,budget:&mut Budget,cancelled:&AtomicBool,mut field:impl FnMut(&Tensor,f32,&mut Budget)->Result<Tensor>)->Result<Tensor>{
    if steps==0{return Err("E_MODEL: zero flow steps".into());}
    let baseline=budget.live_bytes;
    let amount=state.bytes()?.checked_add(u64::try_from(state.shape.len())?.checked_mul(std::mem::size_of::<usize>() as u64).ok_or("E_LIMIT: flow shape")?).ok_or("E_LIMIT: flow array")?;
    let outcome=(||{
        budget.reserve(amount)?;
        for step in 0..steps{
            budget.charge(u64::try_from(state.values.len())?.checked_mul(6).ok_or("E_LIMIT: flow integration work")?,cancelled)?;
            budget.reserve(amount)?;
            let first=field(&state,step as f32/steps as f32,budget)?;
            if first.shape!=state.shape{return Err("E_MODEL: vector field shape".into());}
            budget.reserve(amount)?;
            let proposal=Tensor::new(state.shape.clone(),state.values.iter().zip(&first.values).map(|(x,v)|x+v/steps as f32).collect())?;
            budget.reserve(amount)?;
            let second=field(&proposal,(step+1)as f32/steps as f32,budget)?;
            if second.shape!=state.shape{return Err("E_MODEL: vector field shape".into());}
            budget.reserve(amount)?;
            let replacement=Tensor::new(state.shape.clone(),state.values.iter().zip(first.values.iter().zip(&second.values)).map(|(x,(a,b))|x+(a+b)/(2*steps)as f32).collect())?;
            state=replacement;
            drop(first);drop(proposal);drop(second);
            budget.release(amount.checked_mul(4).ok_or("E_LIMIT: flow live state")?);
        }
        Ok(state)
    })();
    budget.live_bytes=baseline;
    outcome
}

#[cfg(test)]
mod convolution_offset_fixtures{
    use super::*;
    #[test]
    fn cached_dense_convolution_matches_independent_scalar_order(){
        let cancel=AtomicBool::new(false);
        for (input,kernel,stride,pad) in [
            (vec![72],vec![65],vec![2],vec![2]),
            (vec![13,14],vec![9,9],vec![1,2],vec![2,3]),
            (vec![6,7,5],vec![3,3,3],vec![2,1,1],vec![1,1,1]),
            (vec![17,15],vec![3,3],vec![1,1],vec![1,1])
        ]{
            let (ic,oc)=(3usize,5usize);
            for transpose in [false,true]{
                let mut xs=vec![2,ic];xs.extend(&input);
                let mut ws=if transpose{vec![ic,oc]}else{vec![oc,ic]};ws.extend(&kernel);
                let data=|shape:&[usize],seed:usize| (0..extent(shape).unwrap()).map(|i|
                    (((i*17+seed*11)%101)as f32-50.0)/53.0).collect();
                let x=Tensor::new(xs.clone(),data(&xs,1)).unwrap();
                let w=Tensor::new(ws.clone(),data(&ws,2)).unwrap();
                let bias=Tensor::new(vec![oc],data(&[oc],3)).unwrap();
                let mut budget=Budget::new(1<<30,1_000_000_000);
                let actual=convolution(&x,&w,Some(&bias),&serde_json::json!({"stride":stride,"padding":pad}),transpose,&mut budget,&cancel).unwrap();
                let output=&actual.shape[2..];let ins=extent(&input).unwrap();
                let outs=extent(output).unwrap();let ks=extent(&kernel).unwrap();
                let mut expected=vec![0.0f32;actual.values.len()];
                let source=|coord:&[usize],ki:usize,bound:&[usize]|->Option<Vec<usize>>{
                    let k=coordinates(ki,&kernel);
                    coord.iter().enumerate().map(|(i,v)|(v*stride[i]+k[i]).checked_sub(pad[i]).filter(|p|*p<bound[i])).collect()
                };
                if transpose{
                    for b in 0..2{for o in 0..oc{for j in 0..outs{expected[(b*oc+o)*outs+j]=bias.values[o];}}}
                    for b in 0..2{for i in 0..ic{for q in 0..ins{
                        let coord=coordinates(q,&input);
                        for o in 0..oc{for k in 0..ks{if let Some(dst)=source(&coord,k,output){
                            expected[(b*oc+o)*outs+offset(&dst,&strides(output))]+=x.values[(b*ic+i)*ins+q]*w.values[(i*oc+o)*ks+k];
                        }}}
                    }}}
                }else{
                    for b in 0..2{for o in 0..oc{for q in 0..outs{
                        let coord=coordinates(q,output);let mut sum=bias.values[o]as f64;
                        for i in 0..ic{for k in 0..ks{if let Some(src)=source(&coord,k,&input){
                            sum+=x.values[(b*ic+i)*ins+offset(&src,&strides(&input))]as f64*w.values[(o*ic+i)*ks+k]as f64;
                        }}}
                        expected[(b*oc+o)*outs+q]=sum as f32;
                    }}}
                }
                assert!(expected.iter().zip(&actual.values).all(|(a,b)|a.to_bits()==b.to_bits()));
            }
        }
    }

    #[test]
    fn exact_flat_offsets_for_padded_strided_full_kernels(){
        for(bound,kernel,stride,pad)in [
            (vec![513],vec![129],vec![2],vec![64]),
            (vec![513,257],vec![3,5],vec![2,1],vec![1,2]),
            (vec![7,11,13],vec![3,5,7],vec![2,1,3],vec![1,2,2])
        ]{
            let target:Vec<_>=bound.iter().zip(&kernel).zip(&stride).zip(&pad)
                .map(|(((b,k),s),p)|(b+2*p-k)/s+1).collect();
            let st=strides(&bound);
            for position in 0..extent(&target).unwrap(){
                let coordinate=coordinates(position,&target);
                for ki in 0..extent(&kernel).unwrap(){
                    let kc=coordinates(ki,&kernel);
                    let reference:Option<Vec<_>>=coordinate.iter().enumerate().map(|(axis,q)|{
                        (q*stride[axis]+kc[axis]).checked_sub(pad[axis]).filter(|p|*p<bound[axis])
                    }).collect();
                    assert_eq!(convolution_offset(&coordinate,ki,&kernel,&stride,&pad,&bound,&st),
                        reference.map(|v|offset(&v,&st)));
                }
            }
        }
    }
}

#[cfg(test)]
mod sparse_specialist_fixtures {
    use super::*;
    struct Cold(std::cell::RefCell<Vec<String>>);
    impl ParameterSource for Cold {
        fn load(&self,name:&str,_:&Value,_:&mut Budget,_:&AtomicBool)->Result<Tensor>{
            self.0.borrow_mut().push(name.to_owned());
            Tensor::new(vec![2,2],vec![2.,0.,0.,3.])
        }
    }
    #[test]
    fn bypass_does_not_read_or_dispatch_the_optional_branch_on_a_cold_source()->Result<()>{
        let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"x":{"shape":[1,2]}},
            "parameters":{"detail":{"shape":[2,2]}},"nodes":[
                {"id":"detail-response","op":"linear","inputs":["x","detail"],"shape":[1,2],"attrs":{}},
                {"id":"residual","op":"add","inputs":["x","detail-response"],"shape":[1,2],"attrs":{"optionalSpecialist":"fine-detail"}}],
            "outputs":{"result":"residual"}});
        let cancel=AtomicBool::new(false);let mut b=Budget::new(32<<20,1_000_000);
        let source=Cold(std::cell::RefCell::new(Vec::new()));let inputs=BTreeMap::from([("x".into(),Tensor::new(vec![1,2],vec![0.25,-0.5])?)]);
        let (base,report)=route_specialists(&graph,&json!([]),&mut b,&cancel)?;
        let output=execute(&base,&inputs,&source,&mut b,&cancel)?;
        assert_eq!(output["result"].values,vec![0.25,-0.5]);assert!(source.0.borrow().is_empty());
        assert_eq!(report["activeNodes"],0);assert_eq!(report["omittedParameterElements"],4);
        let (selected,report)=route_specialists(&graph,&json!(["fine-detail"]),&mut b,&cancel)?;
        let output=execute(&selected,&inputs,&source,&mut b,&cancel)?;
        assert_eq!(output["result"].values,vec![0.75,-2.]);assert_eq!(*source.0.borrow(),vec!["detail".to_owned()]);
        assert_eq!(report["activeNodes"],2);assert_eq!(report["activeParameterElements"],4);
        assert!(route_specialists(&graph,&json!(["unknown"]),&mut b,&cancel).is_err());
        Ok(())
    }
}
