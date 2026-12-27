//! Bounded numerical execution over authenticated immutable spans. The
//! resident fast path and these exact out-of-core operators share shape
//! admission. Scratch is charged by the existing numerical/host grants.
//! No intermediate rounding of an f64 reduction or stale parameter update.
use super::*;
use crate::owned_inference::{coordinates,strides,offset,broadcast_index,convolution_offset};

// Each authenticated operand has a direct slot locator for every span.
// The slot index and coverage endpoint together fit the original two-word
// index charge. The last span hint is per operand (a dot product alternates
// between operands), not per process or per retained model.
const ABSENT:usize=usize::MAX;
struct Window { end:usize, slot:usize }
struct Record<'a>{value:&'a Value,windows:Vec<Window>,count:usize,last:usize}
struct Page{operand:usize,span:usize,values:Vec<f64>,older:usize,newer:usize}
pub(super) struct Pages<'a>{
    store:&'a dyn CheckpointStorage,records:Vec<Record<'a>>,
    cache:Vec<Page>,slots:usize,newest:usize,oldest:usize,attention_end:Option<usize>,
}
impl<'a> Pages<'a>{
    pub(super) fn new(store:&'a dyn CheckpointStorage,records:&[&'a Value],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mut index=Vec::new();let mut largest=0u64;let mut complete=0u64;let mut spans_total=0usize;
        b.reserve((records.len()as u64).checked_mul(512).ok_or("E_LIMIT: paged operands")?)?;
        index.try_reserve_exact(records.len())?;
        for record in records{
            let width=match record["dtype"].as_str(){Some("f32le")=>4usize,Some("f64le")=>8usize,_=>return Err("E_TYPE: paged numeric record".into())};
            let count=extent(&integers(&record["shape"])?)?;
            let spans=record["nativeSpans"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: paged native span index")?;
            b.reserve((spans.len()as u64).checked_mul(16).ok_or("E_LIMIT: paged span index")?)?;
            spans_total=spans_total.checked_add(spans.len()).ok_or("E_LIMIT: paged span count")?;
            let mut windows=Vec::new();windows.try_reserve_exact(spans.len())?;let mut total=0usize;
            for span in spans{
                let bytes=usize::try_from(span["bytes"].as_u64().ok_or("E_INTEGRITY: span byte extent")?)?;
                if bytes==0||bytes>1<<20||bytes%width!=0{return Err("E_INTEGRITY: bounded aligned numerical page".into());}
                let n=bytes/width;total=total.checked_add(n).ok_or("E_LIMIT: paged span coverage")?;
                windows.push(Window{end:total,slot:ABSENT});
                let unit=(n as u64)*8+128; // decoded values, slot links and vector bookkeeping
                largest=largest.max(unit);complete=complete.saturating_add(unit);
            }
            if total!=count{return Err("E_INTEGRITY: paged tensor coverage".into());}
            // Independently verify the full digest once, before arbitrary
            // range access. Each later page miss authenticates its span again.
            store.validate_record(record,false,b,c)?;
            index.push(Record{value:record,windows,count,last:0});
        }
        let remaining=b.max_bytes.saturating_sub(b.live_bytes);
        let share=remaining.saturating_sub(256<<10)/3;
        // A complete fit requires no replacement buffer. Otherwise retain
        // only the worst-case pages justified by this invocation's grant,
        // including one separate incoming page until it passes verification.
        let (slots,bytes)=if complete<=share{(spans_total,complete)}else{
            let n=(share/largest.max(1)).min(spans_total as u64);
            let bytes=(n+1).checked_mul(largest).ok_or("E_LIMIT: paged replacement window")?;
            (usize::try_from(n)?,bytes)
        };
        if spans_total!=0&&slots==0{return Err("E_RESOURCE_EXHAUSTED: paged input cache workspace".into());}
        b.reserve(bytes.checked_add(128<<10).ok_or("E_LIMIT: bounded page cache")?)?;
        let mut cache=Vec::new();cache.try_reserve_exact(slots)?;
        Ok(Self{store,records:index,cache,slots,newest:ABSENT,oldest:ABSENT,attention_end:None})
    }

    // Intrusive LRU links avoid a scan or tree allocation per scalar.
    fn detach(&mut self,slot:usize){
        let (older,newer)=(self.cache[slot].older,self.cache[slot].newer);
        if older==ABSENT{self.oldest=newer;}else{self.cache[older].newer=newer;}
        if newer==ABSENT{self.newest=older;}else{self.cache[newer].older=older;}
    }
    fn promote(&mut self,slot:usize){
        self.cache[slot].older=self.newest;self.cache[slot].newer=ABSENT;
        if self.newest==ABSENT{self.oldest=slot;}else{self.cache[self.newest].newer=slot;}
        self.newest=slot;
    }

    /// A borrowed tail never crosses a checked span or survives another
    /// cache access. This also supplies contiguous matrix lanes without an
    /// intermediate materialization or a lookup for each scalar.
    fn window(&mut self,operand:usize,index:usize,b:&mut Budget,c:&AtomicBool)->Result<&[f64]>{
        let record=self.records.get_mut(operand).ok_or("E_INVARIANT: paged operand")?;
        if index>=record.count{return Err("E_MODEL: paged scalar outside topology".into());}
        let mut span=record.last;
        if index>=record.windows[span].end || (span>0&&index<record.windows[span-1].end){
            span=record.windows.partition_point(|w|w.end<=index);
            record.last=span;
        }
        let start=if span==0{0}else{record.windows[span-1].end};
        let mut slot=record.windows[span].slot;
        if slot==ABSENT{
            let values=self.store.read_numeric_span(record.value,span,b,c)?;
            if values.len()!=record.windows[span].end-start{return Err("E_INTEGRITY: paged read shape".into());}
            let page=Page{operand,span,values,older:ABSENT,newer:ABSENT};
            if self.cache.len()<self.slots{
                slot=self.cache.len();self.cache.push(page);
            }else{
                slot=self.oldest;
                let retired=self.cache.get(slot).ok_or("E_INVARIANT: numerical page cache")?;
                self.records[retired.operand].windows[retired.span].slot=ABSENT;
                self.detach(slot);self.cache[slot]=page;
            }
            self.records[operand].windows[span].slot=slot;
            self.promote(slot);
        }else if slot!=self.newest{
            self.detach(slot);self.promote(slot);
        }
        Ok(&self.cache[slot].values[index-start..])
    }
    // The mask is one authenticated immutable operand for this invocation.
    // Scan a broadcast tail once, not once per query or output channel.
    fn attention_key_end(&mut self,s:&[Vec<usize>],b:&mut Budget,c:&AtomicBool)->Result<usize>{
        if let Some(end)=self.attention_end{return Ok(end);}
        let mut end=s[1][1];
        if s.len()==4&&s[3]==[1,1,1,end]{
            while end>0{b.charge(1,c)?;if self.get(3,end-1,b,c)?!=0.0{break;}end-=1;}
        }
        self.attention_end=Some(end);Ok(end)
    }
    /// Reuse contiguous authenticated numerical pages for a weight lane.
    /// No new page, scalar precision or reduction order is invented.
    fn copy_range(&mut self,operand:usize,mut index:usize,mut target:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()> {
        while !target.is_empty(){
            let page=self.window(operand,index,b,c)?;
            let n=target.len().min(page.len());
            if n==0{return Err("E_INTEGRITY: empty paged numerical lane".into());}
            target[..n].copy_from_slice(&page[..n]);
            index=index.checked_add(n).ok_or("E_LIMIT: paged numerical lane")?;
            target=&mut target[n..];
        }
        Ok(())
    }
    /// Materialize native device tensor lanes directly from authenticated
    /// page windows. Preserve the exact old f64-to-f32 casts and traversal
    /// order, but avoid the cache/index lookup for every transferred scalar.
    fn append_f32(&mut self,operand:usize,mut index:usize,mut count:usize,target:&mut Vec<f32>,b:&mut Budget,c:&AtomicBool)->Result<()> {
        index.checked_add(count).ok_or("E_LIMIT: packed device input extent")?;
        target.try_reserve(count)?;
        while count!=0{
            b.charge(0,c)?;
            let page=self.window(operand,index,b,c)?;
            let n=count.min(page.len()).min(4096);
            if n==0{return Err("E_INTEGRITY: empty packed device page".into());}
            target.extend(page[..n].iter().map(|&v|v as f32));
            index+=n;count-=n;
        }Ok(())
    }
    fn append_f64(&mut self,operand:usize,index:usize,count:usize,target:&mut Vec<f64>,b:&mut Budget,c:&AtomicBool)->Result<()> {
        let old=target.len();let end=old.checked_add(count).ok_or("E_LIMIT: packed native upstream extent")?;
        target.try_reserve(count)?;target.resize(end,0.0);
        let mut copied=0;while copied<count{b.charge(0,c)?;let n=(count-copied).min(4096);
            self.copy_range(operand,index.checked_add(copied).ok_or("E_LIMIT: packed upstream offset")?,&mut target[old+copied..old+copied+n],b,c)?;copied+=n;}Ok(())
    }
    pub(super) fn get(&mut self,operand:usize,index:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        Ok(self.window(operand,index,b,c)?[0])
    }
}
#[path="owned_training_operator_tiles.rs"]mod operator_tiles;
#[path="owned_training_matrix_cpu.rs"]mod matrix_cpu;
#[path="owned_training_split_tiles.rs"]mod split_tiles;
#[path="owned_training_structural_adjoint.rs"]mod structural_adjoint;
fn shape_list(records:&[Value])->Result<Vec<Vec<usize>>>{records.iter().map(|r|integers(&r["shape"])).collect()}
fn count_work(n:usize,factor:u64,b:&mut Budget,c:&AtomicBool)->Result<()>{b.charge((n as u64).checked_mul(factor).ok_or("E_LIMIT: paged arithmetic")?,c)}
// Attention uses contiguous authenticated head lanes. Borrow one page at
// a time and preserve every multiply/add in scalar order, including across
// span boundaries; no intermediate f32 conversion or alternate reduction.
fn paged_attention_dot(p:&mut Pages<'_>,q:usize,k:usize,width:usize,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut lane=[0.0f64;64];let mut sum=0.0;
    for start in (0..width).step_by(lane.len()){
        b.charge(0,c)?;let n=(width-start).min(lane.len());
        p.copy_range(0,q+start,&mut lane[..n],b,c)?;
        let mut at=0;
        while at<n{
            let keys=p.window(1,k+start+at,b,c)?;
            let take=(n-at).min(keys.len());
            if take==0{return Err("E_INTEGRITY: empty attention key lane".into());}
            for i in 0..take{sum+=lane[at+i]*keys[i];}
            at+=take;
        }
    }
    Ok(sum)
}
fn dot_logit(p:&mut Pages<'_>,s:&[Vec<usize>],batch:usize,head:usize,row:usize,col:usize,heads:usize,causal:bool,backward:bool,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let (n,d,m)=(s[0][1],s[0][2],s[1][1]);let width=d/heads;
    if causal&&col>row{return Ok(f64::NEG_INFINITY);}
    if s.len()==4&&p.get(3,broadcast_index(&[batch,head,row,col],&s[3]),b,c)?==0.0{return Ok(f64::NEG_INFINITY);}
    count_work(width,2,b,c)?;
    let dot=paged_attention_dot(p,(batch*n+row)*d+head*width,(batch*m+col)*d+head*width,width,b,c)?;
    let length=libm::sqrt(width as f64);
    Ok(if backward{dot*(1.0/length)}else{dot/length})
}
fn attention_stats(p:&mut Pages<'_>,s:&[Vec<usize>],batch:usize,head:usize,row:usize,heads:usize,causal:bool,backward:bool,b:&mut Budget,c:&AtomicBool)->Result<(f64,f64)>{
    let end=p.attention_key_end(s,b,c)?;let keys=if causal{end.min(row+1)}else{end};let mut maximum=f64::NEG_INFINITY;
    for col in 0..keys{maximum=maximum.max(dot_logit(p,s,batch,head,row,col,heads,causal,backward,b,c)?);}
    if maximum==f64::NEG_INFINITY{return Ok((maximum,0.0));}
    let mut sum=0.0;for col in 0..keys{sum+=libm::exp(dot_logit(p,s,batch,head,row,col,heads,causal,backward,b,c)?-maximum);}
    Ok((maximum,sum))
}
#[derive(Default)]
struct Stats{entries:BTreeMap<usize,(f64,f64)>}
impl Stats{
    fn fetch(&mut self,key:usize,make:impl FnOnce()->Result<(f64,f64)>)->Result<(f64,f64)>{
        if let Some(v)=self.entries.get(&key){return Ok(*v);}
        let v=make()?;if self.entries.len()>=64{if let Some(first)=self.entries.keys().next().copied(){self.entries.remove(&first);}}self.entries.insert(key,v);Ok(v)
    }
}
// A full image visits millions of scalar outputs. Decode the signed
// convolution geometry once, not once per output pixel, and keep the
// 1D/2D/3D coordinate arithmetic on the stack.
struct ConvolutionAxes{
    stride:Vec<usize>,pad:Vec<usize>,input_stride:Vec<usize>,kernel_stride:Vec<usize>,
    input_size:usize,output_size:usize,kernel_size:usize,
}
impl ConvolutionAxes{
    fn new(s:&[Vec<usize>],shape:&[usize],attrs:&Value)->Result<Self>{
        Ok(Self{stride:integers(&attrs["stride"])?,pad:integers(&attrs["padding"])?,
            input_stride:strides(&s[0][2..]),kernel_stride:strides(&s[1][2..]),
            input_size:extent(&s[0][2..])?,output_size:extent(&shape[2..])?,kernel_size:extent(&s[1][2..])?})
    }
}
fn spatial_coordinate(mut index:usize,shape:&[usize])->[usize;3]{
    debug_assert!((1..=3).contains(&shape.len()));
    let mut values=[0;3];for axis in (0..shape.len()).rev(){values[axis]=index%shape[axis];index/=shape[axis];}values
}
fn gather_transpose_offsets(mut ordinal:usize,lower:&[usize],sizes:&[usize],coord:&[usize],axes:&ConvolutionAxes)->(usize,usize){
    let mut input=0;let mut kernel=0;
    for axis in (0..coord.len()).rev(){let src=ordinal%sizes[axis]+lower[axis];ordinal/=sizes[axis];
        input+=src*axes.input_stride[axis];kernel+=(coord[axis]+axes.pad[axis]-src*axes.stride[axis])*axes.kernel_stride[axis];}
    (input,kernel)
}
fn forward_scalar(op:&str,index:usize,s:&[Vec<usize>],shape:&[usize],attrs:&Value,conv:Option<&ConvolutionAxes>,p:&mut Pages<'_>,stats:&mut Stats,b:&mut Budget,c:&AtomicBool)->Result<f32>{
    macro_rules! v{($a:expr,$i:expr)=>{p.get($a,$i,b,c)?}}
    b.charge(1,c)?;
    let value=match op{
        "linear"=>{let(k,n)=(s[1][1],s[1][0]);let(row,col)=(index/n,index%n);count_work(k,2,b,c)?;
            let mut sum=if s.len()==3{v!(2,col)}else{0.0};
            for inner in 0..k{sum+=v!(0,row*k+inner)*v!(1,col*k+inner);}sum},
        "batch_matmul"=>{let(m,k,n)=(s[0][1],s[0][2],s[1][2]);let(batch,row,col)=(index/(m*n),(index/n)%m,index%n);
            count_work(k,2,b,c)?;let mut sum=0.0;for inner in 0..k{sum+=v!(0,(batch*m+row)*k+inner)*v!(1,(batch*k+inner)*n+col);}sum},
        "constant"=>{let values=attrs["values"].as_array().ok_or("E_MODEL: constant values")?;
            if values.len()!=extent(shape)?{return Err("E_MODEL: constant extent".into());}values[index].as_f64().filter(|v|v.is_finite()).ok_or("E_MODEL: constant scalar")?},
        "position_grid"=>{if shape.len()!=3||shape[0]!=1||shape[2]%2!=0{return Err("E_MODEL: positional shape".into());}
            let spatial=integers(&attrs["spatial"])?;if extent(&spatial)?!=shape[1]{return Err("E_MODEL: positional extent".into());}
            let d=shape[2];let pair=(index%d)/2;let scale=libm::exp(-libm::log(10000.0)*(2*pair)as f64/d as f64);let mut sum=0.0f32;
            for pos in coordinates(index/d,&spatial){let phase=pos as f64*scale;
                sum+=((if index%2==0{libm::sin(phase)}else{libm::cos(phase)})/libm::sqrt(spatial.len()as f64))as f32;}
            sum as f64},
        "reshape"=>v!(0,index),
        "transpose"=>{let perm=integers(&attrs["permutation"])?;let coord=coordinates(index,shape);let mut source=vec![0;coord.len()];
            for (axis,from)in perm.iter().enumerate(){source[*from]=coord[axis];}v!(0,offset(&source,&strides(&s[0])))},
        "expand"=>v!(0,broadcast_index(&coordinates(index,shape),&s[0])),
        "slice"|"pad"=>{let start=integers(&attrs["start"])?;let mut coord=coordinates(index,shape);let mut inside=true;
            for axis in 0..coord.len(){if op=="slice"{coord[axis]+=start[axis];}else if coord[axis]<start[axis]||coord[axis]-start[axis]>=s[0][axis]{inside=false;break;}else{coord[axis]-=start[axis];}}
            if inside{v!(0,offset(&coord,&strides(&s[0])))}else{0.0}},
        "concat"=>{let axis=integer(attrs,"axis")?;let inner=extent(&shape[axis+1..])?;let width=shape[axis]*inner;let row=index/width;let mut col=index%width;
            let mut actual=None;for (a,sh)in s.iter().enumerate(){let n=sh[axis]*inner;if col<n{actual=Some(v!(a,row*n+col));break;}col-=n;}actual.ok_or("E_INVARIANT: concat coordinate")?},
        "embedding"=>{let width=s[1][1];let token=v!(0,index/width);
            if token<0.0||token.fract()!=0.0||token>=s[1][0]as f64{return Err("E_MODEL: token outside vocabulary".into());}
            v!(1,token as usize*width+index%width)},
        "time_embedding"=>{let width=integer(attrs,"width")?;if width==0||width%2!=0{return Err("E_MODEL: time feature width".into());}
            let pair=index%width/2;let phase=v!(0,index/width)*libm::exp(-libm::log(10000.0)*(2*pair)as f64/width as f64)*number(attrs,"scale",1000.0)?;
            if index%2==0{libm::sin(phase)}else{libm::cos(phase)}},
        "adaptive_avg_pool"=>{let(n,d,out)=(s[0][1],s[0][2],shape[1]);let(batch,row,col)=(index/(out*d),(index/d)%out,index%d);
            let start=row*n/out;let end=((row+1)*n).div_ceil(out);count_work(end-start,1,b,c)?;
            let mut sum=0.0;for j in start..end{sum+=v!(0,(batch*n+j)*d+col);}sum/(end-start)as f64},
        "bilinear"=>{let(ih,iw,h,w)=(s[0][2],s[0][3],shape[2],shape[3]);let row=index/w%h;let col=index%w;let base=index/(h*w)*ih*iw;
            let fy=((row as f64+0.5)*ih as f64/h as f64-0.5).max(0.0);let fx=((col as f64+0.5)*iw as f64/w as f64-0.5).max(0.0);
            let y0=(fy.floor()as usize).min(ih-1);let x0=(fx.floor()as usize).min(iw-1);let y1=(y0+1).min(ih-1);let x1=(x0+1).min(iw-1);
            let(dy,dx)=(fy-y0 as f64,fx-x0 as f64);let a=v!(0,base+y0*iw+x0)*(1.0-dx)+v!(0,base+y0*iw+x1)*dx;
            let z=v!(0,base+y1*iw+x0)*(1.0-dx)+v!(0,base+y1*iw+x1)*dx;a*(1.0-dy)+z*dy},
        "threshold_mask"=>{let prefix=integer(attrs,"prefix")?;let spatial=extent(&s[0][2..])?;let length=prefix+spatial;let row=index/length;let col=index%length;
            if col<prefix{1.0}else{let (any,_)=stats.fetch(row,||{count_work(spatial,1,b,c)?;for i in 0..spatial{if p.get(0,row*spatial+i,b,c)? >=0.0{return Ok((1.0,0.0));}}Ok((0.0,0.0))})?;
                if any==0.0||v!(0,row*spatial+col-prefix)>=0.0{1.0}else{0.0}}},
        "rms_norm"|"unit_norm"|"group_norm"=>{
            let(group_width,channel)=if op=="group_norm"{let spatial=extent(&s[0][2..])?;let channels=s[0][1];let groups=integer(attrs,"groups")?;
                (channels/groups*spatial,index/spatial%channels)}else{let width=*s[0].last().ok_or("E_MODEL: normalization rank")?;(width,index%width)};
            let row=index/group_width;let start=row*group_width;
            let (mean,square)=stats.fetch(row,||{
                count_work(group_width,3,b,c)?;let mut mean=0.0;if op=="group_norm"{for i in 0..group_width{mean+=p.get(0,start+i,b,c)?;}mean/=group_width as f64;}
                let mut square=0.0;for i in 0..group_width{square+=(p.get(0,start+i,b,c)?-mean).powi(2);}if op!="unit_norm"{square/=group_width as f64;}Ok((mean,square))
            })?;
            let epsilon=number(attrs,"epsilon",if op=="group_norm"{1e-5}else if op=="unit_norm"{1e-12}else{1e-6})?;
            if op=="unit_norm"{v!(0,index)/libm::sqrt(square).max(epsilon)}
            else if op=="rms_norm"{v!(0,index)/libm::sqrt(square+epsilon)*v!(1,channel)}
            else{(v!(0,index)-mean)/libm::sqrt(square+epsilon)*v!(1,channel)+v!(2,channel)}
        },
        "softmax"=>{let axis=integer(attrs,"axis")?;let n=shape[axis];let inner=extent(&shape[axis+1..])?;let row=index/(n*inner);let col=index%inner;
            let(maximum,sum)=stats.fetch(row*inner+col,||{count_work(n,4,b,c)?;let mut maximum=f32::NEG_INFINITY;
                for k in 0..n{maximum=maximum.max(p.get(0,(row*n+k)*inner+col,b,c)?as f32);}
                let mut sum=0.0;for k in 0..n{sum+=libm::exp((p.get(0,(row*n+k)*inner+col,b,c)?as f32-maximum)as f64);}Ok((maximum as f64,sum))})?;
            libm::exp((v!(0,index)as f32-maximum as f32)as f64)/sum},
        "attention"=>{let(n,d,m)=(s[0][1],s[0][2],s[1][1]);let heads=integer(attrs,"heads")?;let width=d/heads;let batch=index/(n*d);let row=index/d%n;let head=index%d/width;let feature=index%width;
            let causal=attrs["causal"].as_bool().unwrap_or(false);let key=(batch*n+row)*heads+head;
            let(maximum,sum)=stats.fetch(key,||attention_stats(p,s,batch,head,row,heads,causal,false,b,c))?;
            let end=p.attention_key_end(s,b,c)?;let live=if causal{end.min(row+1)}else{end};
            if maximum==f64::NEG_INFINITY{0.0}else{let mut value=0.0;for col in 0..live{let logit=dot_logit(p,s,batch,head,row,col,heads,causal,false,b,c)?;
                let coefficient=libm::exp(logit-maximum)/sum;if coefficient!=0.0{value+=coefficient*v!(2,(batch*m+col)*d+head*width+feature);}}value}},
        "conv"|"conv_transpose"=>{
            let transposed=op=="conv_transpose";let axes=conv.ok_or("E_INVARIANT: admitted convolution axes")?;
            let stride=&axes.stride;let pad=&axes.pad;let kernel=&s[1][2..];let input=&s[0][2..];
            let (ks,ins,outs)=(axes.kernel_size,axes.input_size,axes.output_size);
            let (ic,oc)=(s[0][1],shape[1]);let batch=index/(oc*outs);let channel=index/outs%oc;
            let position=spatial_coordinate(index%outs,&shape[2..]);let coord=&position[..input.len()];
            let bias=if s.len()==3{v!(2,channel)}else{0.0};let in_stride=&axes.input_stride;
            if !transposed{count_work(ic.checked_mul(ks).ok_or("E_LIMIT: convolution reduction")?,2,b,c)?;let mut sum=bias;
                // Typical spatial kernels fit this small cache; a larger
                // kernel is traversed directly without any imposed extent.
                let mut offsets=[usize::MAX;64];
                if ks<=offsets.len(){for ki in 0..ks{offsets[ki]=convolution_offset(coord,ki,kernel,stride,pad,input,in_stride).unwrap_or(usize::MAX);}}
                let mut weights=[0.0f64;64];
                for i in 0..ic{for first in (0..ks).step_by(weights.len()){
                    let take=(ks-first).min(weights.len());
                    p.copy_range(1,(channel*ic+i)*ks+first,&mut weights[..take],b,c)?;
                    for j in 0..take{
                        let ki=first+j;
                        let src=if ks<=offsets.len(){(offsets[ki]!=usize::MAX).then_some(offsets[ki])}
                            else{convolution_offset(coord,ki,kernel,stride,pad,input,in_stride)};
                        if let Some(src)=src{sum+=v!(0,(batch*ic+i)*ins+src)*weights[j];}
                    }
                }}sum
            }else{
                // Ascending source ordinals, exactly the prior scatter
                // accumulation and f32 multiply/add rounding.
                let mut lower=[0;3];let mut sizes=[0;3];let mut empty=false;
                for axis in 0..input.len(){let target=coord[axis].checked_add(pad[axis]).ok_or("E_LIMIT: transpose convolution offset")?;
                    let lo=target.saturating_sub(kernel[axis]-1).div_ceil(stride[axis]);let hi=(target/stride[axis]).min(input[axis]-1);
                    if lo>hi{empty=true;break;}lower[axis]=lo;sizes[axis]=hi-lo+1;}
                let mut sum=bias as f32;if !empty{let count=extent(&sizes[..input.len()])?;count_work(ic.checked_mul(count).ok_or("E_LIMIT: transpose convolution reduction")?,2,b,c)?;
                    for i in 0..ic{for j in 0..count{let(src,kc)=gather_transpose_offsets(j,&lower,&sizes,coord,axes);
                        sum+=(v!(0,(batch*ic+i)*ins+src)as f32)*(v!(1,(i*oc+channel)*ks+kc)as f32);
                    }}
                }sum as f64
            }
        },
        "add"|"sub"|"mul"|"div"|"not_equal"|"silu"|"sigmoid"|"tanh"|"sin"|"cos"|"exp"|"log"|"sqrt"|"relu"|"softplus"|"clamp"=>{
            let coord=coordinates(index,shape);let x=v!(0,broadcast_index(&coord,&s[0]));
            let y=if s.len()==2{v!(1,broadcast_index(&coord,&s[1]))}else{number(attrs,"scalar",0.0)?};
            match op{"add"=>x+y,"sub"=>x-y,"mul"=>x*y,"div"=>x/y,"not_equal"=>if x!=y{1.0}else{0.0},
                "silu"=>x/(1.0+libm::exp(-x)),"sigmoid"=>1.0/(1.0+libm::exp(-x)),"tanh"=>libm::tanh(x),"sin"=>libm::sin(x),"cos"=>libm::cos(x),
                "exp"=>libm::exp(x),"log"=>libm::log(x),"sqrt"=>libm::sqrt(x),"relu"=>x.max(0.0),"softplus"=>if x>20.0{x}else{libm::log1p(libm::exp(x))},
                "clamp"=>x.max(number(attrs,"min",f32::MIN as f64)?).min(number(attrs,"max",f32::MAX as f64)?),_=>unreachable!()}
        },
        _=>return Err("E_CAPABILITY: paged forward operator".into())
    };
    let value=value as f32;if !value.is_finite(){return Err("E_NUMERIC: paged forward result".into());}Ok(value)
}
/// Complete-reduction device tiles use the existing real dispatch and
/// independent numerical authority. No rounded partial product is composed.
fn matrix_tile(op:&str,start:usize,count:usize,s:&[Vec<usize>],p:&mut Pages<'_>,attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    if !b.acceleration.has_device_route(op,"forward"){return Ok(None);}
    let batch_mat=op=="batch_matmul";let(k,n,m)=if batch_mat{(s[0][2],s[1][2],s[0][1])}else{(s[1][1],s[1][0],extent(&s[0])?/s[1][1])};
    let batch=if batch_mat{start/(m*n)}else{0};let row=(start/n)%m;let col=start%n;
    let mut rows=if col==0&&count>=n{(count/n).min(m-row).min(64)}else{1};
    let mut cols=if rows>1{n}else{(n-col).min(count).min(256)};
    let remaining=b.max_bytes.saturating_sub(b.live_bytes);
    let envelope=|r:usize,z:usize|->Option<u64>{
        let input=(r as u64).checked_add(z as u64)?.checked_mul(k as u64)?;
        input.checked_mul(16)?.checked_add((r as u64).checked_mul(z as u64)?.checked_mul(40)?)?.checked_add(2<<20)
    };
    while envelope(rows,cols).is_none_or(|v|v>remaining){
        if rows>1{rows=(rows/2).max(1);if rows==1{cols=cols.min(256);}}
        else if cols>1{cols=(cols/2).max(1);}else{return Ok(None);}
    }
    let take=rows.checked_mul(cols).ok_or("E_LIMIT: matrix tile output")?;
    if rows>1&&cols!=n{return Err("E_INVARIANT: noncontiguous output tile".into());}
    let output=b.with_live_scope(|b|{
        let elements=rows.checked_add(cols).and_then(|v|v.checked_mul(k)).and_then(|v|v.checked_add(take+cols)).ok_or("E_LIMIT: matrix tile residency")?;
        b.reserve((elements as u64).checked_mul(4).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: matrix tile buffers")?)?;
        let mut a=Vec::new();a.try_reserve_exact(rows*k)?;
        p.append_f32(0,(batch*m+row)*k,rows*k,&mut a,b,c)?;
        let mut w=Vec::new();w.try_reserve_exact(cols*k)?;
        if batch_mat{for kk in 0..k{p.append_f32(1,(batch*k+kk)*n+col,cols,&mut w,b,c)?;}}
        else{p.append_f32(1,col*k,cols*k,&mut w,b,c)?;}
        let x=Tensor::new(if batch_mat{vec![1,rows,k]}else{vec![rows,k]},a)?;
        let weight=Tensor::new(if batch_mat{vec![1,k,cols]}else{vec![cols,k]},w)?;
        let bias=if s.len()==3{let mut bias=Vec::with_capacity(cols);p.append_f32(2,col,cols,&mut bias,b,c)?;Some(Tensor::new(vec![cols],bias)?)}else{None};
        let mut args=vec![&x,&weight];if let Some(bias)=&bias{args.push(bias);}
        let result=forward::primitive(op,&args,attrs,b,c)?;
        if result.values.len()!=take{return Err("E_INVARIANT: complete-reduction tile result".into());}Ok(result.values)
    })?;
    Ok(Some((take,output)))
}
/// Keep each output lane's full reduction in its original order, even
/// when neither the input nor its reduction dimension can reside in RAM.
/// Device subproducts are actual proposals, never rounded partial sums.
fn split_matrix_forward(op:&str,start:usize,count:usize,s:&[Vec<usize>],p:&mut Pages<'_>,attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<f32>)>>{
    if b.acceleration.private_matrix_trial()||!b.acceleration.has_device_route(op,"forward"){return Ok(None);}
    // The ordinary caller already omits discarded optional proposals.
    // Independent evaluation or a required device still enters this path.
    let batch_mat=op=="batch_matmul";let(k,n,m)=if batch_mat{(s[0][2],s[1][2],s[0][1])}else{(s[1][1],s[1][0],extent(&s[0])?/s[1][1])};
    let batch=start/(m*n);let row=start/n%m;let col=start%n;
    let cols=(n-col).min(count).min(128);
    let remaining=b.max_bytes.saturating_sub(b.live_bytes);
    let inner=((remaining.saturating_sub(2<<20)/32)/(cols as u64+1)).min(1024).min(k as u64)as usize;
    if inner==0{return Ok(None);}
    b.with_live_scope(|b|{
        b.reserve((cols as u64).checked_mul(32).ok_or("E_LIMIT: ordered forward lanes")?)?;
        let mut sums=Vec::with_capacity(cols);for cc in 0..cols{sums.push(if s.len()==3{p.get(2,col+cc,b,c)?}else{0.0});}
        for base in (0..k).step_by(inner){
            let take=(k-base).min(inner);
            b.with_live_scope(|b|{
                b.reserve(((take as u64)*(cols as u64+1)*16).checked_add((cols as u64)*48+4096).ok_or("E_LIMIT: split forward tile buffers")?)?;
                let mut x=Vec::with_capacity(take);p.append_f32(0,(batch*m+row)*k+base,take,&mut x,b,c)?;
                let mut weights=Vec::with_capacity(take*cols);
                if batch_mat{for kk in 0..take{p.append_f32(1,(batch*k+base+kk)*n+col,cols,&mut weights,b,c)?;}}
                else{for cc in 0..cols{p.append_f32(1,(col+cc)*k+base,take,&mut weights,b,c)?;}}
                let x=Tensor::new(if batch_mat{vec![1,1,take]}else{vec![1,take]},x)?;
                let w=Tensor::new(if batch_mat{vec![1,take,cols]}else{vec![cols,take]},weights)?;
                let bias=if s.len()==3{Some(Tensor::new(vec![cols],(0..cols).map(|cc|if base==0{Ok(p.get(2,col+cc,b,c)?as f32)}else{Ok(0.0)}).collect::<Result<Vec<_>>>()?)?)}else{None};
                let mut args=vec![&x,&w];if let Some(bias)=&bias{args.push(bias);}
                count_work(take.checked_mul(cols).ok_or("E_LIMIT: ordered split reduction")?,3,b,c)?;
                let clock=std::time::Instant::now();let mut expected=vec![0.0;cols];
                for cc in 0..cols{expected[cc]=bias.as_ref().map_or(0.0,|t|t.values[cc]as f64);for kk in 0..take{
                    let product=x.values[kk]as f64*w.values[if batch_mat{kk*cols+cc}else{cc*take+kk}]as f64;
                    expected[cc]+=product;sums[cc]+=product;
                }}
                b.acceleration.record_reference(op,"forward",clock.elapsed().as_nanos().min(u64::MAX as u128)as u64,(take as u64)*(cols as u64)*3);
                // The device sees the original phase and operator and real
                // sliced operands. INT8 calibration cannot be inherited by
                // a partial reduction with different output bounds.
                let _proposal=crate::native_acceleration::matrix_tile_proposal(op,&args,attrs,None,None,&expected,b,c)?;
                Ok(())
            })?;
        }
        let output=sums.into_iter().map(|v|v as f32).collect::<Vec<_>>();if output.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: ordered split forward result".into());}Ok(Some((cols,output)))
    })
}

// Compute a contiguous part of one query/head in one ordered key pass.
    // Unlike the scalar fallback, every output feature shares the actual
    // probability, rather than recomputing the Q·K reduction for each lane.
fn attention_forward_run(index:usize,count:usize,s:&[Vec<usize>],attrs:&Value,
    p:&mut Pages<'_>,stats:&mut Stats,values:&mut Vec<f32>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let(n,width,keys)=(s[0][1],s[0][2],s[1][1]);let heads=integer(attrs,"heads")?;let d=width/heads;
    let batch=index/(n*width);let row=index/width%n;let head=index%width/d;let feature=index%d;
    let lanes=(d-feature).min(count).min(256);
    if lanes==0{return Err("E_INVARIANT: paged attention lane progress".into());}
    let causal=attrs["causal"].as_bool().unwrap_or(false);let key=(batch*n+row)*heads+head;
    let end=p.attention_key_end(s,b,c)?;let live=if causal{end.min(row+1)}else{end};
    // The query/key dot products do not change between normalizing and
    // applying the attention distribution. Retain one row only, against
    // actual remaining memory, rather than evaluating each dot three times.
    // The max, exponential sum and value reduction still use their original
    // ascending key order and f64 arithmetic.
    b.with_live_scope(|b|{
        b.reserve((lanes as u64).checked_mul(8).ok_or("E_LIMIT: paged attention lane state")?)?;
        b.charge(lanes as u64,c)?;let mut sums=vec![0.0;lanes];
        let bytes=(live as u64).checked_mul(8).ok_or("E_LIMIT: exact forward attention row")?;
        let cached=bytes<=b.max_bytes.saturating_sub(b.live_bytes)/4;
        let mut logits=Vec::<f64>::new();
        let (maximum,sum)=if cached{
            b.reserve(bytes)?;logits.try_reserve_exact(live)?;
            count_work(live,4,b,c)?;
            let mut maximum=f64::NEG_INFINITY;
            for col in 0..live{
                if col%1024==0{b.charge(0,c)?;}
                let logit=dot_logit(p,s,batch,head,row,col,heads,causal,false,b,c)?;
                logits.push(logit);maximum=maximum.max(logit);
            }
            let mut sum=0.0;
            if maximum!=f64::NEG_INFINITY{
                for &logit in &logits{sum+=libm::exp(logit-maximum);}
            }
            (maximum,sum)
        }else{stats.fetch(key,||attention_stats(p,s,batch,head,row,heads,causal,false,b,c))?};
        if maximum!=f64::NEG_INFINITY{
            for col in 0..live{
                let logit=if cached{logits[col]}else{dot_logit(p,s,batch,head,row,col,heads,causal,false,b,c)?};
                let probability=libm::exp(logit-maximum)/sum;if probability==0.0{continue;}
                count_work(lanes,2,b,c)?;
                let start=(batch*keys+col)*width+head*d+feature;
                for (lane,total) in sums.iter_mut().enumerate(){*total+=probability*p.get(2,start+lane,b,c)?;}
            }
        }
        for sum in sums{let value=sum as f32;if !value.is_finite(){return Err("E_NUMERIC: paged attention output".into());}values.push(value);}
        Ok(())
    })
}

#[cfg(test)]
pub(super) fn check_complete_reference(store:&dyn CheckpointStorage,op:&str,records:&[Value],expected:&Tensor,attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    operator_tiles::check_complete_reference(store,op,records,expected,attrs,b,c)
}

/// CPU convolution stripes consume each authenticated weight once for a
/// horizontal output band. A lane retains exactly the scalar reference's
/// bias, channel and kernel contribution order in f64. The band never
/// crosses a spatial row, channel or batch; actual memory determines width.
/// Arbitrary stride, padding and kernel extent are supported; a tight grant
/// falls back to the existing complete scalar operation.
fn convolution_forward_run(index:usize,count:usize,s:&[Vec<usize>],shape:&[usize],axes:&ConvolutionAxes,
    p:&mut Pages<'_>,output:&mut Vec<f32>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let input=&s[0][2..];let spatial=&shape[2..];let kernel=&s[1][2..];
    let last=input.len()-1;let stride=axes.stride[last];let pad=axes.pad[last];
    let (ic,oc)=(s[0][1],shape[1]);let (ins,outs,ks)=(axes.input_size,axes.output_size,axes.kernel_size);
    let batch=index/(oc*outs);let channel=index/outs%oc;
    let coord=spatial_coordinate(index%outs,spatial);let column=coord[last];
    let map_bytes=(ks as u64).checked_mul(std::mem::size_of::<Option<(usize,usize,usize)>>()as u64).ok_or("E_LIMIT: convolution stripe geometry")?;
    let room=b.max_bytes.saturating_sub(b.live_bytes).saturating_sub(128<<10).saturating_sub(map_bytes);
    let lanes=count.min(spatial[last]-column).min(usize::try_from(room/8).unwrap_or(usize::MAX));
    if lanes<2{return Ok(false);}
    b.with_live_scope(|b|{
        b.reserve(map_bytes.checked_add((lanes as u64).checked_mul(8).ok_or("E_LIMIT: convolution stripe")?).ok_or("E_LIMIT: convolution stripe workspace")?)?;
        let mut mapping=Vec::new();mapping.try_reserve_exact(ks)?;
        let far=input[last].checked_sub(1).and_then(|n|n.checked_add(pad)).ok_or("E_LIMIT: convolution stripe bound")?;
        for ki in 0..ks{
            b.charge(0,c)?;
            let first=column.checked_mul(stride).and_then(|n|n.checked_add(ki%kernel[last])).ok_or("E_LIMIT: convolution stripe offset")?;
            let begin=pad.saturating_sub(first).div_ceil(stride).min(lanes);
            let end=if first>far{0}else{((far-first)/stride).saturating_add(1).min(lanes)};
            let mut start=coord;start[last]+=begin;
            let lane=if begin<end{convolution_offset(&start[..input.len()],ki,kernel,&axes.stride,&axes.pad,input,&axes.input_stride).map(|src|(begin,end,src))}else{None};
            mapping.push(lane);
        }
        count_work(lanes,1,b,c)?;
        let bias=if s.len()==3{p.get(2,channel,b,c)?}else{0.0};
        let mut sums=vec![bias;lanes];let mut weights=[0.0f64;64];
        // Channel and kernel order identical to forward_scalar, including
        // omitted padding rather than adding an artificial zero product.
        for ch in 0..ic{
            count_work(lanes.checked_mul(ks).ok_or("E_LIMIT: convolution stripe work")?,2,b,c)?;
            for first in (0..ks).step_by(weights.len()){
                let size=(ks-first).min(weights.len());
                p.copy_range(1,(channel*ic+ch)*ks+first,&mut weights[..size],b,c)?;
                for j in 0..size{
                    let Some((mut lane,end,src))=mapping[first+j]else{continue};
                    let mut pos=(batch*ic+ch)*ins+src;
                    while lane<end{
                        b.charge(0,c)?;
                        let values=p.window(0,pos,b,c)?;
                        let take=((values.len()-1)/stride+1).min(end-lane).min(8192);
                        for (k,sum) in sums[lane..lane+take].iter_mut().enumerate(){*sum+=values[k*stride]*weights[j];}
                        lane+=take;
                        if lane<end{pos=pos.checked_add(take.checked_mul(stride).ok_or("E_LIMIT: convolution stripe step")?).ok_or("E_LIMIT: convolution stripe position")?;}
                    }
                }
            }
        }
        for sum in sums{let value=sum as f32;if !value.is_finite(){return Err("E_NUMERIC: paged convolution output".into());}output.push(value);}
        Ok(true)
    })
}

pub(crate) fn run_forward(store:&dyn CheckpointStorage,op:&str,records:&[Value],expected:&[usize],attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let s=shape_list(records)?;let shapes=s.iter().map(Vec::as_slice).collect::<Vec<_>>();
    if forward::primitive_shape_only(op,&shapes,attrs)?!=expected{return Err("E_MODEL: paged forward topology".into());}
    if op=="reshape"&&!b.acceleration.requires_device(op,"forward"){
        let mut record=records[0].clone();record["shape"]=json!(expected);return Ok(record);
    }
    let conv=if matches!(op,"conv"|"conv_transpose"){Some(ConvolutionAxes::new(&s,expected,attrs)?)}else{None};
    let refs=records.iter().collect::<Vec<_>>();let mut pages=Pages::new(store,&refs,b,c)?;
    b.reserve(32<<10)?;let mut stats=Stats::default();let mut split_cache=split_tiles::ReductionCache::default();
    let mut reference_work=0u64;let mut reference_ns=0u64;
    let result=store.write_f32_blocks(expected,&mut |start,n,b,c|{
        let mut values=Vec::new();values.try_reserve_exact(n)?;
        while values.len()<n{
            let index=start+values.len();
            if matches!(op,"linear"|"batch_matmul"){
                if let Some((take,mut tile))=matrix_tile(op,index,n-values.len(),&s,&mut pages,attrs,b,c)?{
                    if take==0||take!=tile.len(){return Err("E_INVARIANT: bounded matrix tile progress".into());}values.append(&mut tile);continue;
                }
                if !b.acceleration.skip_discarded_paged_route(op,"forward"){
                    if let Some((take,mut tile))=split_matrix_forward(op,index,n-values.len(),&s,&mut pages,attrs,b,c)?{
                        if take==0||take!=tile.len(){return Err("E_INVARIANT: split matrix tile progress".into());}values.append(&mut tile);continue;
                    }
                }
            }
            if !matches!(op,"linear"|"batch_matmul"){
                if let Some((take,mut tile))=operator_tiles::forward(op,index,n-values.len(),&s,expected,attrs,&mut pages,b,c)?{
                    if take==0||tile.len()!=take{return Err("E_INVARIANT: bounded operator tile progress".into());}values.append(&mut tile);continue;
                }
                // Split attention/convolution already publish the exact
                // ordered host result; the device sub-proposals are never
                // accumulated. Normalization forward tiles may consume a
                // complete device result and therefore remain unaffected.
                if !matches!(op,"attention"|"conv"|"conv_transpose")||!b.acceleration.skip_discarded_paged_route(op,"forward"){
                    if let Some((take,mut tile))=split_tiles::forward(op,index,n-values.len(),&s,expected,attrs,&mut pages,&mut split_cache,b,c)?{
                        if take==0||tile.len()!=take{return Err("E_INVARIANT: split operator tile progress".into());}values.append(&mut tile);continue;
                    }
                }
            }
            if b.acceleration.requires_device(op,"forward"){return Err("E_RESOURCE_EXHAUSTED: required device route cannot fit a mathematically complete admitted tile".into());}
            let before=b.work;let clock=std::time::Instant::now();
            if op=="attention"{attention_forward_run(index,n-values.len(),&s,attrs,&mut pages,&mut stats,&mut values,b,c)?;}
            else if op=="conv"&&convolution_forward_run(index,n-values.len(),&s,expected,conv.as_ref().ok_or("E_INVARIANT: admitted convolution axes")?,&mut pages,&mut values,b,c)?{}
            else if !matches!(op,"linear"|"batch_matmul")||
                !matrix_cpu::forward(op,index,n-values.len(),&s,&mut pages,&mut values,b,c)?{
                let value=forward_scalar(op,index,&s,expected,attrs,conv.as_ref(),&mut pages,&mut stats,b,c)?;
                values.push(value);
            }
            reference_work=reference_work.saturating_add(b.work.saturating_sub(before));
            reference_ns=reference_ns.saturating_add(clock.elapsed().as_nanos().min(u64::MAX as u128)as u64);
        }Ok(values)
    },b,c)?;
    if reference_work>0{b.acceleration.record_reference(op,"forward",reference_ns,reference_work);}
    Ok(result)
}
/// One bounded contiguous destination run. Partition only the reduction
/// axis; retain all f64 contributions in canonical order. Real device
/// adjoints are compared on each subproblem with its actual upstream values.
// A rounded device proposal is useful only at the whole reduction boundary.
// This helper never accepts partial products or substitutes for a rejected
// numerical comparison; a retained prior contribution is added exactly once.
fn promote_complete_adjoint(sums:&mut[f64],initial:&[f64],candidate:&[f32],base:usize,take:usize,reduction:usize)->Result<()> {
    if base!=0||take!=reduction||reduction==0||candidate.len()!=sums.len()||initial.len()!=sums.len(){return Err("E_INVARIANT: incomplete device adjoint promotion".into());}
    for ((sum,&prior),&value) in sums.iter_mut().zip(initial).zip(candidate){let next=prior+f64::from(value);
        if !next.is_finite(){return Err("E_NUMERIC: nonfinite complete device adjoint".into());}*sum=next;}
    Ok(())
}
fn matrix_adjoint_run(op:&str,arg:usize,start:usize,count:usize,s:&[Vec<usize>],p:&mut Pages<'_>,gi:usize,pi:Option<usize>,attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<(usize,Vec<f64>)>{
    let batched=op=="batch_matmul";
    let(m,k,n)=if batched{(s[0][1],s[0][2],s[1][2])}else{(extent(&s[0])?/s[1][1],s[1][1],s[1][0])};
    let(batch,row,col,inner,available,reduction)=match(arg,batched){
        (0,_)=>{let batch=start/(m*k);let row=start/k%m;let inner=start%k;(batch,row,0,inner,(k-inner).min(count),n)},
        (1,false)=>{let col=start/k;let inner=start%k;(0,0,col,inner,(k-inner).min(count),m)},
        (1,true)=>{let batch=start/(k*n);let inner=start/n%k;let col=start%n;(batch,0,col,inner,(n-col).min(count),m)},
        (2,false)=>(0,0,start,0,(n-start).min(count),m),
        _=>return Err("E_INVARIANT: tiled adjoint argument".into())
    };
    let lanes=available.min(128); // Device tile shape; not a CPU strip limit.
    if lanes==0{return Err("E_INVARIANT: tiled adjoint progress".into());}
    let remaining=b.max_bytes.saturating_sub(b.live_bytes);
    let tile=((remaining.saturating_sub(3<<20)/64)/(lanes as u64+1)).min(1024).min(reduction as u64)as usize;
    let consume=b.acceleration.consume_complete_paged_adjoint();
    let accelerated=b.acceleration.has_device_route(op,"backward")&&tile>0&&(!consume||tile>=reduction||b.acceleration.requires_device(op,"backward"));
    if !accelerated&&b.acceleration.requires_device(op,"backward"){return Err("E_RESOURCE_EXHAUSTED: mandatory matrix adjoint tile memory".into());}
    if !accelerated{
        let geometry=matrix_cpu::Adjoint{batch,row,col,inner,available,reduction,m,k,n};
        if let Some(result)=matrix_cpu::backward(op,arg,start,geometry,p,gi,pi,b,c)?{return Ok(result);}
    }
    let tile=if accelerated{tile}else{reduction.min(1024).max(1)};
    b.with_live_scope(|b|{
        b.reserve((lanes as u64).checked_mul(32).ok_or("E_LIMIT: matrix adjoint lanes")?)?;
        let mut sums=Vec::with_capacity(lanes);for lane in 0..lanes{sums.push(if let Some(i)=pi{p.get(i,start+lane,b,c)?}else{0.0});}
        let initial=(consume&&accelerated&&tile>=reduction).then(||sums.clone());
        for base in (0..reduction).step_by(tile){
            let take=(reduction-base).min(tile);
            b.with_live_scope(|b|{
                let (rows,width,cols)=match(arg,batched){(0,_)=>(1,lanes,take),(1,false)=>(take,lanes,1),(1,true)=>(take,1,lanes),(2,false)=>(take,1,lanes),_=>unreachable!()};
                // For the CPU-only path no operand arrays are necessary.
                // For actual device tiles the full native subproblem is
                // constructed from the relevant input/weight/upstream spans.
                let mut av=Vec::<f32>::new();let mut wv=Vec::<f32>::new();let mut gv=Vec::<f64>::new();let mut bv=Vec::<f32>::new();
                if accelerated{
                    let elements=(rows as u64).checked_mul(width as u64).and_then(|v|v.checked_add(width as u64*cols as u64)).and_then(|v|v.checked_add(rows as u64*cols as u64)).ok_or("E_LIMIT: adjoint tile buffers")?;
                    b.reserve(elements.checked_mul(16).and_then(|v|v.checked_add((cols as u64)*8+4096)).ok_or("E_LIMIT: adjoint tile workspace")?)?;
                    for rr in 0..rows{let source_row=if arg==0{row}else{base+rr};p.append_f32(0,(batch*m+source_row)*k+inner,width,&mut av,b,c)?;}
                    if batched{for kk in 0..width{let source_col=if arg==0{base}else{col};p.append_f32(1,(batch*k+inner+kk)*n+source_col,cols,&mut wv,b,c)?;}}
                    else{for cc in 0..cols{let source_col=if arg==0{base+cc}else{col+cc};p.append_f32(1,source_col*k+inner,width,&mut wv,b,c)?;}}
                    for rr in 0..rows{let source_row=if arg==0{row}else{base+rr};let source_col=if arg==0{base}else{col};p.append_f64(gi,(batch*m+source_row)*n+source_col,cols,&mut gv,b,c)?;}
                    if s.len()==3{p.append_f32(2,if arg==0{base}else{col},cols,&mut bv,b,c)?;}
                }
                let clock=std::time::Instant::now();let mut expected=vec![0.0;lanes];count_work(take.checked_mul(lanes).ok_or("E_LIMIT: matrix adjoint terms")?,3,b,c)?;
                for lane in 0..lanes{for t in 0..take{
                    let product=if accelerated{match(arg,batched){
                        (0,false)=>gv[t]*wv[t*width+lane]as f64,(0,true)=>gv[t]*wv[lane*cols+t]as f64,
                        (1,false)=>gv[t]*av[t*width+lane]as f64,(1,true)=>gv[t*cols+lane]*av[t]as f64,
                        (2,false)=>gv[t*cols+lane],_=>unreachable!()
                    }}else{match(arg,batched){
                        (0,false)=>p.get(gi,row*n+base+t,b,c)?*p.get(1,(base+t)*k+inner+lane,b,c)?,
                        (0,true)=>p.get(gi,(batch*m+row)*n+base+t,b,c)?*p.get(1,(batch*k+inner+lane)*n+base+t,b,c)?,
                        (1,false)=>p.get(gi,(base+t)*n+col,b,c)?*p.get(0,(base+t)*k+inner+lane,b,c)?,
                        (1,true)=>p.get(gi,(batch*m+base+t)*n+col+lane,b,c)?*p.get(0,(batch*m+base+t)*k+inner,b,c)?,
                        (2,false)=>p.get(gi,(base+t)*n+col+lane,b,c)?,_=>unreachable!()
                    }};
                    expected[lane]+=product;sums[lane]+=product;
                }}
                b.acceleration.record_reference(op,"backward",clock.elapsed().as_nanos().min(u64::MAX as u128)as u64,(take as u64)*(lanes as u64)*3);
                if accelerated{
                    let x=Tensor::new(if batched{vec![1,rows,width]}else{vec![rows,width]},av)?;
                    let w=Tensor::new(if batched{vec![1,width,cols]}else{vec![cols,width]},wv)?;
                    let bias=if s.len()==3{Some(Tensor::new(vec![cols],bv)?)}else{None};
                    let mut args=vec![&x,&w];if let Some(bias)=&bias{args.push(bias);}
                    let proposal=crate::native_acceleration::matrix_tile_proposal(op,&args,attrs,Some(arg),Some(&gv),&expected,b,c)?;
                    // A complete output-lane reduction has the same numerical
                    // boundary as the native in-memory accepted adjoint. The
                    // existing signed comparison authorizes actual device
                    // values; retain the independently exact CPU fallback.
                    if let (Some(initial),Some(values))=(&initial,proposal){
                        promote_complete_adjoint(&mut sums,initial,&values,base,take,reduction)?;
                        b.acceleration.record_paged(op,"consumed-complete-device-adjoint");
                    }
                }Ok(())
            })?;
        }
        if sums.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: ordered tiled matrix adjoint".into());}Ok((lanes,sums))
    })
}

/// Generate each independent matrix adjoint block in its original reduction
/// order. Starting with the preexisting adjoint matters: adding a separately
/// rounded sum afterward would change f64 accumulation.
fn matrix_reverse(store:&dyn CheckpointStorage,op:&str,records:&[Value],output:&[usize],g:&Value,attrs:&Value,groups:&[(Vec<usize>,Option<&Value>)],mapping:&[Option<usize>],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Value>>>{
    if !matches!(op,"linear"|"batch_matmul"){return Ok(None);}
    let mut seen=BTreeSet::new();if mapping.iter().flatten().any(|i|!seen.insert(*i)){return Ok(None);}
    let s=shape_list(records)?;
    if integers(&g["shape"])?!=output{return Err("E_MODEL: matrix upstream shape".into());}
    let mut result=Vec::new();for(group,(shape,prior))in groups.iter().enumerate(){
        let arg=mapping.iter().position(|v|*v==Some(group)).ok_or("E_INVARIANT: matrix adjoint group")?;
        if s.get(arg)!=Some(shape){return Err("E_MODEL: matrix adjoint destination shape".into());}
        if let Some(previous)=prior{
            if previous["dtype"]!="f64le"||integers(&previous["shape"])?.as_slice()!=shape.as_slice(){
                return Err("E_INTEGRITY: matrix adjoint predecessor topology".into());
            }
        }
        let record=b.with_live_scope(|b|{
            let mut refs=records.iter().collect::<Vec<_>>();let gi=refs.len();refs.push(g);
            let pi=prior.map(|v|{let i=refs.len();refs.push(v);i});let mut p=Pages::new(store,&refs,b,c)?;
            store.write_f64_blocks(shape,&mut |start,count,b,c|{
                let mut values=Vec::new();values.try_reserve_exact(count)?;
                while values.len()<count{
                    let(take,mut tile)=matrix_adjoint_run(op,arg,start+values.len(),count-values.len(),&s,&mut p,gi,pi,attrs,b,c)?;
                    if take==0||take!=tile.len(){return Err("E_INVARIANT: bounded adjoint run".into());}values.append(&mut tile);
                }Ok(values)
            },b,c)
        })?;
        b.reserve(crate::native_program::value_bytes(&record,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: paged matrix adjoint metadata")?)?;result.push(record);
    }Ok(Some(result))
}
pub(super) fn run_backward(store:&dyn CheckpointStorage,op:&str,records:&[Value],shape:&[usize],gradient:&Value,attrs:&Value,groups:&[(Vec<usize>,Option<&Value>)],mapping:&[Option<usize>],b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let s=shape_list(records)?;let shapes=s.iter().map(Vec::as_slice).collect::<Vec<_>>();
    if forward::primitive_shape_only(op,&shapes,attrs)?!=shape||integers(&gradient["shape"])?!=shape||gradient["dtype"]!="f64le"||mapping.len()!=s.len(){return Err("E_MODEL: paged reverse topology".into());}
    if let Some(result)=matrix_reverse(store,op,records,shape,gradient,attrs,groups,mapping,b,c)?{return Ok(result);}
    let structural_start=std::time::Instant::now();let structural_work=b.work;
    if let Some(result)=structural_adjoint::reverse(store,op,records,&s,shape,gradient,attrs,groups,mapping,b,c)?{
        b.acceleration.record_reference(op,"backward",structural_start.elapsed().as_nanos().min(u64::MAX as u128)as u64,b.work.saturating_sub(structural_work));return Ok(result);
    }
    // Every eligible sliced device adjoint is independently checked. The
    // shared/aliased destination accumulator retains the canonical direct
    // scatter order, never adds a rounded partial gradient to another.
    let started=std::time::Instant::now();let before=b.work;
    let mut workspace=store.adjoint_workspace(groups,b,c)?;
    let mut refs=records.iter().collect::<Vec<_>>();let gi=refs.len();refs.push(gradient);let mut p=Pages::new(store,&refs,b,c)?;
    let n=extent(shape)?;count_work(n,8,b,c)?;
    if b.acceleration.has_device_route(op,"backward")&&!b.acceleration.skip_discarded_paged_route(op,"backward"){
        if matches!(op,"linear"|"batch_matmul"){
            // Repeated/aliased matrix edges still receive real phase-specific
            // device proposals, while the subsequent scatter stays ordered.
            for(arg,shape)in s.iter().enumerate(){if mapping[arg].is_none(){continue;}let mut at=0usize;let total=extent(shape)?;
                while at<total{let(take,_)=matrix_adjoint_run(op,arg,at,total-at,&s,&mut p,gi,None,attrs,b,c)?;
                    if take==0{return Err("E_INVARIANT: aliased matrix tile coverage".into());}at+=take;}
            }
        }else{
            operator_tiles::backward_proposals(op,&s,shape,attrs,&mut p,gi,mapping,b,c)?;
        }
    }
    macro_rules! v{($a:expr,$i:expr)=>{p.get($a,$i,b,c)?}}
    macro_rules! g{($i:expr)=>{p.get(gi,$i,b,c)?}}
    let selective=b.acceleration.selective_training();
    macro_rules! add{($a:expr,$i:expr,$z:expr)=>{{
        let argument=$a;
        if let Some(group)=mapping[argument]{let value=$z;workspace.add(group,$i,value,b,c)?;}
        else if !selective||matches!(op,"constant"|"position_grid"|"not_equal"|"threshold_mask")||
            op=="embedding"&&argument==0||op=="attention"&&argument==3{
            let value=$z;if value!=0.0{return Err("E_INVARIANT: nonzero discrete paged adjoint".into());}
        }
        // Unselected differentiable arguments deliberately neither read
        // their local derivative operands nor allocate/write adjoints.
    }}}
    match op{
        "constant"|"position_grid"|"not_equal"|"threshold_mask"=>{},
        "add"|"sub"|"mul"|"div"|"silu"|"sigmoid"|"tanh"|"sin"|"cos"|"exp"|"log"|"sqrt"|"relu"|"softplus"|"clamp"=>{
            let scalar=number(attrs,"scalar",0.0)?;for index in 0..n{b.charge(1,c)?;
                let coordinate=coordinates(index,shape);let xi=broadcast_index(&coordinate,&s[0]);let a=v!(0,xi);
                let yi=if s.len()==2{Some(broadcast_index(&coordinate,&s[1]))}else{None};let y=if let Some(yi)=yi{v!(1,yi)}else{scalar};
                let(dx,dy)=match op{"add"=>(1.0,1.0),"sub"=>(1.0,-1.0),"mul"=>(y,a),"div"=>(1.0/y,-a/(y*y)),
                    "silu"=>{let z=1.0/(1.0+libm::exp(-a));(z*(1.0+a*(1.0-z)),0.0)},
                    "sigmoid"=>{let z=1.0/(1.0+libm::exp(-a));(z*(1.0-z),0.0)},
                    "tanh"=>(1.0-libm::tanh(a).powi(2),0.0),"sin"=>(libm::cos(a),0.0),"cos"=>(-libm::sin(a),0.0),"exp"=>(libm::exp(a),0.0),
                    "log"=>(1.0/a,0.0),"sqrt"=>(0.5/libm::sqrt(a),0.0),"relu"=>(if a>0.0{1.0}else{0.0},0.0),
                    "softplus"=>(if a>20.0{1.0}else{1.0/(1.0+libm::exp(-a))},0.0),
                    "clamp"=>(if a>=number(attrs,"min",f32::MIN as f64)?&&a<=number(attrs,"max",f32::MAX as f64)?{1.0}else{0.0},0.0),_=>unreachable!()};
                let upstream=g!(index);add!(0,xi,upstream*dx);if let Some(yi)=yi{add!(1,yi,upstream*dy);}
            }
        },
        "linear"=>{let(outputs,width)=(s[1][0],s[1][1]);let rows=extent(&s[0])?/width;
            for row in 0..rows{count_work(outputs.checked_mul(width).ok_or("E_LIMIT: linear adjoint work")?,6,b,c)?;
                for col in 0..outputs{let value=g!(row*outputs+col);if s.len()==3{add!(2,col,value);}
                    for k in 0..width{add!(0,row*width+k,value*v!(1,col*width+k));add!(1,col*width+k,value*v!(0,row*width+k));}}}},
        "batch_matmul"=>{let(batch,rows,width,cols)=(s[0][0],s[0][1],s[0][2],s[1][2]);
            for batch in 0..batch{for row in 0..rows{count_work(width.checked_mul(cols).ok_or("E_LIMIT: batch adjoint")?,6,b,c)?;
                for col in 0..cols{let value=g!((batch*rows+row)*cols+col);for k in 0..width{
                    add!(0,(batch*rows+row)*width+k,value*v!(1,(batch*width+k)*cols+col));add!(1,(batch*width+k)*cols+col,value*v!(0,(batch*rows+row)*width+k));}}
            }}},
        "rms_norm"|"unit_norm"=>{let width=*s[0].last().ok_or("E_MODEL: normalization width")?;let epsilon=number(attrs,"epsilon",if op=="rms_norm"{1e-6}else{1e-12})?;
            for row in 0..n/width{count_work(width,16,b,c)?;let start=row*width;let mut square=0.0;
                for i in 0..width{square+=v!(0,start+i).powi(2);}
                if op=="rms_norm"{let inverse=1.0/libm::sqrt(square/width as f64+epsilon);let mut dot=0.0;
                    for i in 0..width{dot+=g!(start+i)*v!(1,i)*v!(0,start+i);}dot/=width as f64;
                    for i in 0..width{let x=v!(0,start+i);let gradient=g!(start+i);add!(0,start+i,gradient*v!(1,i)*inverse-x*dot*inverse.powi(3));add!(1,i,gradient*x*inverse);}
                }else{let norm=libm::sqrt(square);let length=norm.max(epsilon);let mut dot=0.0;for i in 0..width{dot+=g!(start+i)*v!(0,start+i);}
                    for i in 0..width{add!(0,start+i,g!(start+i)/length-if norm>=epsilon{v!(0,start+i)*dot/length.powi(3)}else{0.0});}}
            }},
        "group_norm"=>{let(batch,channels)=(s[0][0],s[0][1]);let groups=integer(attrs,"groups")?;let spatial=extent(&s[0][2..])?;let width=channels/groups*spatial;let epsilon=number(attrs,"epsilon",1e-5)?;
            for batch in 0..batch{for group in 0..groups{count_work(width,24,b,c)?;let start=(batch*groups+group)*width;
                let mut mean=0.0;for i in 0..width{mean+=v!(0,start+i);}mean/=width as f64;
                let mut variance=0.0;for i in 0..width{variance+=(v!(0,start+i)-mean).powi(2);}variance/=width as f64;
                let inverse=1.0/libm::sqrt(variance+epsilon);let mut sum=0.0;let mut weighted=0.0;
                for i in 0..width{let channel=group*(channels/groups)+i/spatial;let gradient=g!(start+i)*v!(1,channel);sum+=gradient;weighted+=gradient*(v!(0,start+i)-mean)*inverse;}
                for i in 0..width{let channel=group*(channels/groups)+i/spatial;let normalized=(v!(0,start+i)-mean)*inverse;let gradient=g!(start+i);
                    add!(0,start+i,inverse*(gradient*v!(1,channel)-sum/width as f64-normalized*weighted/width as f64));add!(1,channel,gradient*normalized);add!(2,channel,gradient);}
            }}},
        "softmax"=>{let axis=integer(attrs,"axis")?;let outer=extent(&shape[..axis])?;let width=shape[axis];let inner=extent(&shape[axis+1..])?;
            for row in 0..outer{for col in 0..inner{count_work(width,12,b,c)?;let mut maximum=f64::NEG_INFINITY;
                for k in 0..width{maximum=maximum.max(v!(0,(row*width+k)*inner+col));}
                let mut sum=0.0;for k in 0..width{sum+=libm::exp(v!(0,(row*width+k)*inner+col)-maximum);}
                let mut dot=0.0;for k in 0..width{let i=(row*width+k)*inner+col;dot+=g!(i)*libm::exp(v!(0,i)-maximum)/sum;}
                for k in 0..width{let i=(row*width+k)*inner+col;add!(0,i,libm::exp(v!(0,i)-maximum)/sum*(g!(i)-dot));}
            }}},
        "attention"=>{let(batch,queries,width,keys)=(s[0][0],s[0][1],s[0][2],s[1][1]);let heads=integer(attrs,"heads")?;let d=width/heads;
            let scale=1.0/libm::sqrt(d as f64);let causal=attrs["causal"].as_bool().unwrap_or(false);
            let end=p.attention_key_end(&s,b,c)?;
            // A selectively trained value projection needs only dV, not
            // the softmax Jacobian or Q/K operand products. Conversely Q/K
            // still need the exact value/upstream product even when dV is frozen.
            let jacobian=!selective||mapping[0].is_some()||mapping[1].is_some();
            // A row's logits and upstream/value products are immutable
            // during its adjoint. Cache them only when their actual bytes
            // fit; a tight grant keeps the earlier streamed exact path.
            let bytes=(end as u64).checked_mul(if jacobian{16}else{8}).ok_or("E_LIMIT: attention row cache")?;
            let cached=bytes<=b.max_bytes.saturating_sub(b.live_bytes)/4;
            let(mut logits,mut products)=(Vec::<f64>::new(),Vec::<f64>::new());
            if cached{b.reserve(bytes)?;logits.try_reserve_exact(end)?;
                logits.resize(end,0.0);
                if jacobian{products.try_reserve_exact(end)?;products.resize(end,0.0);}}
            for batch in 0..batch{for head in 0..heads{for row in 0..queries{
                let live=if causal{end.min(row+1)}else{end};
                let(maximum,sum)=if cached{
                    count_work(live,4,b,c)?;
                    let mut maximum=f64::NEG_INFINITY;
                    for col in 0..live{if col%1024==0{b.charge(0,c)?;}let logit=dot_logit(&mut p,&s,batch,head,row,col,heads,causal,true,b,c)?;
                        logits[col]=logit;maximum=maximum.max(logit);}
                    let mut sum=0.0;
                    if maximum!=f64::NEG_INFINITY{for &logit in &logits[..live]{sum+=libm::exp(logit-maximum);}}
                    (maximum,sum)
                }else{attention_stats(&mut p,&s,batch,head,row,heads,causal,true,b,c)?};
                if maximum==f64::NEG_INFINITY{continue;}
                let mut mean=0.0;
                for col in 0..live{
                    let logit=if cached{logits[col]}else{dot_logit(&mut p,&s,batch,head,row,col,heads,causal,true,b,c)?};
                    let probability=libm::exp(logit-maximum)/sum;
                    if probability==0.0{continue;}count_work(d,if jacobian{6}else{2},b,c)?;let mut dp=0.0;
                    for i in 0..d{let qi=(batch*queries+row)*width+head*d+i;let ki=(batch*keys+col)*width+head*d+i;let upstream=g!(qi);
                        if jacobian{dp+=upstream*v!(2,ki);}
                        add!(2,ki,probability*upstream);}
                    if jacobian{if cached{products[col]=dp;}mean+=probability*dp;}
                }
                if !jacobian{continue;}
                for col in 0..live{
                    let logit=if cached{logits[col]}else{dot_logit(&mut p,&s,batch,head,row,col,heads,causal,true,b,c)?};
                    let probability=libm::exp(logit-maximum)/sum;
                    if probability==0.0{continue;}count_work(d,if cached{6}else{8},b,c)?;
                    let dp=if cached{products[col]}else{let mut dp=0.0;
                        for i in 0..d{dp+=g!((batch*queries+row)*width+head*d+i)*v!(2,(batch*keys+col)*width+head*d+i);}dp};
                    let gradient=probability*(dp-mean)*scale;
                    for i in 0..d{let qi=(batch*queries+row)*width+head*d+i;let ki=(batch*keys+col)*width+head*d+i;
                        add!(0,qi,gradient*v!(1,ki));add!(1,ki,gradient*v!(0,qi));}
                }
            }}}
            if cached{b.release(bytes);}
        },
        "conv"|"conv_transpose"=>{
            let transposed=op=="conv_transpose";let axes=ConvolutionAxes::new(&s,shape,attrs)?;
            let kernel=&s[1][2..];let input=&s[0][2..];let spatial=&shape[2..];
            let (ks,ins,outs)=(axes.kernel_size,axes.input_size,axes.output_size);let(ic,oc)=(s[0][1],shape[1]);
            let dx=!selective||mapping[0].is_some();let dw=!selective||mapping[1].is_some();
            let factor=if dx&&dw{12}else{8};let out_stride=strides(spatial);
            if s.len()==3&&(!selective||mapping[2].is_some()){
                for batch in 0..s[0][0]{for channel in 0..oc{for index in 0..outs{add!(2,channel,g!((batch*oc+channel)*outs+index));}}}
            }
            // Without a selected input or weight adjoint, a bias-only
            // update never visits convolution tensors. For the remaining
            // cases cache geometry once per spatial location and borrow
            // complete contiguous weight rows only when dX actually needs
            // them. Preserve the reference's scatter order even when
            // parameter edges alias one shared destination accumulator.
            if dx||dw{
                if transposed{for batch in 0..s[0][0]{for i in 0..ic{for index in 0..ins{
                    count_work(oc.checked_mul(ks).ok_or("E_LIMIT: transpose convolution reverse")?,factor,b,c)?;
                    let position=spatial_coordinate(index,input);let coord=&position[..input.len()];let xi=(batch*ic+i)*ins+index;
                    let x=if dw{v!(0,xi)}else{0.0};let mut offsets=[usize::MAX;64];let mut weights=[0.0f64;64];
                    if ks<=offsets.len(){for ki in 0..ks{offsets[ki]=convolution_offset(coord,ki,kernel,&axes.stride,&axes.pad,spatial,&out_stride).unwrap_or(usize::MAX);}}
                    for o in 0..oc{for first in (0..ks).step_by(weights.len()){
                        let take=(ks-first).min(weights.len());let wi=(i*oc+o)*ks+first;
                        if dx{p.copy_range(1,wi,&mut weights[..take],b,c)?;}
                        for j in 0..take{let ki=first+j;
                            let target=if ks<=offsets.len(){(offsets[ki]!=usize::MAX).then_some(offsets[ki])}
                                else{convolution_offset(coord,ki,kernel,&axes.stride,&axes.pad,spatial,&out_stride)};
                            if let Some(target)=target{let g=g!((batch*oc+o)*outs+target);
                                if dx{add!(0,xi,g*weights[j]);}if dw{add!(1,wi+j,g*x);}}
                        }
                    }}
                }}}}else{for batch in 0..s[0][0]{for o in 0..oc{for index in 0..outs{
                    count_work(ic.checked_mul(ks).ok_or("E_LIMIT: convolution reverse")?,factor,b,c)?;
                    let position=spatial_coordinate(index,spatial);let coord=&position[..input.len()];let g=g!((batch*oc+o)*outs+index);
                    let mut offsets=[usize::MAX;64];let mut weights=[0.0f64;64];
                    if ks<=offsets.len(){for ki in 0..ks{offsets[ki]=convolution_offset(coord,ki,kernel,&axes.stride,&axes.pad,input,&axes.input_stride).unwrap_or(usize::MAX);}}
                    for i in 0..ic{for first in (0..ks).step_by(weights.len()){
                        let take=(ks-first).min(weights.len());let wi=(o*ic+i)*ks+first;
                        if dx{p.copy_range(1,wi,&mut weights[..take],b,c)?;}
                        for j in 0..take{let ki=first+j;
                            let source=if ks<=offsets.len(){(offsets[ki]!=usize::MAX).then_some(offsets[ki])}
                                else{convolution_offset(coord,ki,kernel,&axes.stride,&axes.pad,input,&axes.input_stride)};
                            if let Some(source)=source{let xi=(batch*ic+i)*ins+source;
                                if dx{add!(0,xi,g*weights[j]);}if dw{add!(1,wi+j,g*v!(0,xi));}}
                        }
                    }}
                }}}}
            }
        },
        "reshape"=>{for i in 0..n{if i%8192==0{b.charge(1,c)?;}add!(0,i,g!(i));}},
        "transpose"=>{let perm=integers(&attrs["permutation"])?;let stride=strides(&s[0]);for i in 0..n{b.charge(1,c)?;let target=coordinates(i,shape);let mut source=vec![0;target.len()];
            for(axis,p)in perm.iter().enumerate(){source[*p]=target[axis];}add!(0,offset(&source,&stride),g!(i));}},
        "expand"=>{for i in 0..n{b.charge(1,c)?;add!(0,broadcast_index(&coordinates(i,shape),&s[0]),g!(i));}},
        "concat"=>{let axis=integer(attrs,"axis")?;let outer=extent(&shape[..axis])?;let inner=extent(&shape[axis+1..])?;let mut index=0;
            for row in 0..outer{for(a,t)in s.iter().enumerate(){let size=t[axis]*inner;for item in 0..size{b.charge(1,c)?;add!(a,row*size+item,g!(index));index+=1;}}}},
        "slice"|"pad"=>{let start=integers(&attrs["start"])?;let stride=strides(&s[0]);for i in 0..n{b.charge(1,c)?;let mut coord=coordinates(i,shape);let mut inside=true;
            for axis in 0..coord.len(){if op=="slice"{coord[axis]+=start[axis];}else if coord[axis]<start[axis]||coord[axis]-start[axis]>=s[0][axis]{inside=false;break;}else{coord[axis]-=start[axis];}}
            if inside{add!(0,offset(&coord,&stride),g!(i));}}},
        "embedding"=>{let width=s[1][1];for index in 0..extent(&s[0])?{let token=v!(0,index);if token<0.0||token.fract()!=0.0||token>=s[1][0]as f64{return Err("E_MODEL: paged embedding token".into());}
            count_work(width,1,b,c)?;for feature in 0..width{add!(1,token as usize*width+feature,g!(index*width+feature));}}},
        "adaptive_avg_pool"=>{let(batch,length,width,output)=(s[0][0],s[0][1],s[0][2],shape[1]);for batch in 0..batch{for row in 0..output{let start=row*length/output;let end=((row+1)*length).div_ceil(output);
            count_work((end-start).checked_mul(width).ok_or("E_LIMIT: pool adjoint")?,3,b,c)?;for col in 0..width{let value=g!((batch*output+row)*width+col)/(end-start)as f64;for pos in start..end{add!(0,(batch*length+pos)*width+col,value);}}}}},
        "time_embedding"=>{let width=integer(attrs,"width")?;let scale=number(attrs,"scale",1000.0)?;for row in 0..extent(&s[0])?{count_work(width,8,b,c)?;let time=v!(0,row);let mut derivative=0.0;
            for pair in 0..width/2{let frequency=libm::exp(-libm::log(10000.0)*(2*pair)as f64/width as f64)*scale;let phase=time*frequency;
                derivative+=frequency*(g!(row*width+2*pair)*libm::cos(phase)-g!(row*width+2*pair+1)*libm::sin(phase));}add!(0,row,derivative);}},
        "bilinear"=>{let(batch,channels,height,width)=(shape[0],shape[1],shape[2],shape[3]);let(ih,iw)=(s[0][2],s[0][3]);for batch in 0..batch{for channel in 0..channels{for y in 0..height{count_work(width,16,b,c)?;for z in 0..width{
            let fy=((y as f64+0.5)*ih as f64/height as f64-0.5).max(0.0);let fx=((z as f64+0.5)*iw as f64/width as f64-0.5).max(0.0);
            let y0=(fy.floor()as usize).min(ih-1);let x0=(fx.floor()as usize).min(iw-1);let y1=(y0+1).min(ih-1);let x1=(x0+1).min(iw-1);let(dy,dx)=(fy-y0 as f64,fx-x0 as f64);
            let base=(batch*channels+channel)*ih*iw;let value=g!(((batch*channels+channel)*height+y)*width+z);
            for(index,weight)in[(y0*iw+x0,(1.0-dy)*(1.0-dx)),(y0*iw+x1,(1.0-dy)*dx),(y1*iw+x0,dy*(1.0-dx)),(y1*iw+x1,dy*dx)]{add!(0,base+index,value*weight);}
        }}}}},
        _=>return Err("E_CAPABILITY: paged reverse operator".into())
    }
    let result=workspace.finish(b,c)?;
    b.acceleration.record_reference(op,"backward",started.elapsed().as_nanos().min(u64::MAX as u128)as u64,b.work.saturating_sub(before));Ok(result)
}
/// Sum two complete f64 records without allocating either full adjoint.
/// The addition order is the existing deterministic shared-parameter order.
pub(super) fn merge(store:&dyn CheckpointStorage,first:&Value,second:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let shape=integers(&first["shape"])?;if integers(&second["shape"])?!=shape||first["dtype"]!="f64le"||second["dtype"]!="f64le"{return Err("E_INTEGRITY: paged adjoint merge topology".into());}
    // The cursor authenticates complete spans before any addition and the
    // ordered digest before any result is returned. A failed pass leaves
    // only disposable private scratch, never an admitted gradient.
    let mut left=ordered::Stream::open(store,first,&shape,"f64le",b,c)?;
    let mut right=ordered::Stream::open(store,second,&shape,"f64le",b,c)?;
    let result=store.write_f64_blocks(&shape,&mut |start,n,b,c|{
        b.reserve((n as u64).checked_mul(32).ok_or("E_LIMIT: blocked adjoint merge")?)?;
        let mut a=left.take64(start,n,b,c)?;let z=right.take64(start,n,b,c)?;count_work(n,1,b,c)?;
        for(a,z)in a.iter_mut().zip(z){*a+=z;if !a.is_finite(){return Err("E_NUMERIC: merged adjoint".into());}}Ok(a)
    },b,c)?;
    left.finish()?;right.finish()?;Ok(result)
}

#[cfg(test)]
mod convolution_geometry_fixtures{
    use super::*;
    #[test]
    fn whole_device_adjoint_preserves_prior_once_and_never_promotes_partial(){
        let prior=[0.125,-0.5];let accepted=[2.5f32,-1.25];let mut sums=[2.625,-1.75];
        promote_complete_adjoint(&mut sums,&prior,&accepted,0,9,9).unwrap();assert_eq!(sums,[2.625,-1.75]);
        let original=sums;assert!(promote_complete_adjoint(&mut sums,&prior,&accepted,0,4,9).is_err());assert_eq!(sums,original);
        assert!(promote_complete_adjoint(&mut sums,&prior,&accepted,4,5,9).is_err());assert_eq!(sums,original);
    }
    #[test]
    fn transpose_gather_keeps_original_source_order_for_all_spatial_ranks(){
        for(input,kernel,stride,pad)in [
            (vec![17],vec![129],vec![2],vec![64]),
            (vec![17,13],vec![4,5],vec![2,3],vec![1,2]),
            (vec![7,9,11],vec![3,4,5],vec![2,1,3],vec![1,1,2])
        ]{
            let output:Vec<_>=input.iter().zip(&kernel).zip(&stride).zip(&pad)
                .map(|(((b,k),s),p)|(b-1)*s+k-2*p).collect();
            let axes=ConvolutionAxes{input_stride:strides(&input),kernel_stride:strides(&kernel),stride,pad,
                input_size:extent(&input).unwrap(),output_size:extent(&output).unwrap(),kernel_size:extent(&kernel).unwrap()};
            for index in 0..axes.output_size{
                let coord=coordinates(index,&output);
                assert_eq!(&spatial_coordinate(index,&output)[..output.len()],coord.as_slice());
                let mut lower=vec![];let mut sizes=vec![];let mut empty=false;
                for a in 0..input.len(){let target=coord[a]+axes.pad[a];
                    let lo=target.saturating_sub(kernel[a]-1).div_ceil(axes.stride[a]);let hi=(target/axes.stride[a]).min(input[a]-1);
                    if lo>hi{empty=true;break;}lower.push(lo);sizes.push(hi-lo+1);}
                if empty{continue;}
                for j in 0..extent(&sizes).unwrap(){
                    let mut src=coordinates(j,&sizes);for a in 0..src.len(){src[a]+=lower[a];}
                    let kc=src.iter().enumerate().map(|(a,v)|coord[a]+axes.pad[a]-v*axes.stride[a]).collect::<Vec<_>>();
                    assert_eq!(gather_transpose_offsets(j,&lower,&sizes,&coord,&axes),
                        (offset(&src,&axes.input_stride),offset(&kc,&axes.kernel_stride)));
                }
            }
        }
    }
}
