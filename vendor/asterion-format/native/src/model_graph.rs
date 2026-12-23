//! Canonical typed model objects and bounded reference execution. Numerical
//! engines may consume the portable resource spans without an external runtime
//! becoming a dependency of the document reader. No implicit device transfer.
use crate::{canonical,executor::Environment,persistence::{hash,ident},session::{string,Session},Package,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::{AtomicBool,Ordering}};
const BACKEND:&str="tensor-graph/reference-cpu-v1";
const EXEC_ELEMENTS:usize=4_000_000;
const EXEC_BYTES:usize=64<<20;
const WORK:u64=100_000_000;
const INLINE_OUTPUT_ELEMENTS:usize=65_536;
const EXEC_PORTS:usize=64;
const EXEC_GRAPH_ITEMS:usize=256;
// This is a cancellable structural-inspection budget for this host profile,
// not a restriction on storage or on other graph/profile implementations.
const INSPECT_GRAPH_ITEMS:usize=65_536;
fn check(c:&AtomicBool)->Result<()>{
    if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}
}
fn shape(v:&Value)->Result<Vec<u64>>{
    let a=v.as_array().filter(|a|a.len()<=16).ok_or("E_MODEL: tensor rank")?;
    a.iter().map(|n|n.as_u64().filter(|n|(1..=9_007_199_254_740_991).contains(n)).ok_or_else(||"E_MODEL: tensor dimension".into())).collect()
}
fn count(s:&[u64])->Result<u64>{s.iter().try_fold(1u64,|a,n|a.checked_mul(*n).filter(|n|*n<=9_007_199_254_740_991).ok_or_else(||"E_LIMIT: tensor extent".into()))}
fn numeric(v:&Value,k:&str)->Result<u64>{v[k].as_u64().ok_or_else(||format!("E_MODEL: {k}").into())}
fn dtype_bits(d:&str)->Result<u64>{match d{
    "f32le"=>Ok(32),"f16le"|"bf16le"=>Ok(16),"i8"|"u8"=>Ok(8),"i4"|"u4"=>Ok(4),
    _=>Err("E_CAPABILITY: tensor encoding".into())
}}
fn quant(d:&str,v:&Value)->Result<Option<(f64,i32)>>{
    if !matches!(d,"i8"|"u8"|"i4"|"u4"){
        if v.get("quantization").is_some(){return Err("E_MODEL: float quantization metadata".into());}return Ok(None);
    }
    let q=&v["quantization"];
    if q["scheme"]!="affine-per-tensor"{return Err("E_CAPABILITY: quantization scheme".into());}
    let num=numeric(q,"numerator")?;let den=numeric(q,"denominator")?;
    let z=q["zeroPoint"].as_i64().ok_or("E_MODEL: zero point")?;
    let (lo,hi)=match d{"i8"=>(-128,127),"u8"=>(0,255),"i4"=>(-8,7),_=>(0,15)};
    if num==0||den==0||num>9_007_199_254_740_991||den>9_007_199_254_740_991||z<lo||z>hi{return Err("E_MODEL: quantization range".into());}
    Ok(Some((num as f64/den as f64,z as i32)))
}
struct Tensor<'a>{
    package:&'a Package,revision:String,address:String,resource:String,
    dims:Vec<u64>,dtype:String,offset:u64,bytes:u64,n:u64,digest:String,quant:Option<(f64,i32)>,quantization:Option<Value>,interface:Option<String>
}
impl<'a> Tensor<'a>{
    fn open(env:&Environment<'a>,caller:&str,address:&str)->Result<Self>{
        let o=env.resolve(caller,address)?;
        if o["type"]!="model:tensor"||o["value"]["version"]!=1{return Err("E_MODEL: tensor descriptor".into());}
        let (owner,_)=address.split_once('/').ok_or("E_SCOPE")?;
        let (package,revision,m)=env.snapshot(owner)?;
        let v=&o["value"];let dims=shape(&v["shape"])?;let n=count(&dims)?;
        let dtype=string(v,"dtype")?.to_owned();let bits=dtype_bits(&dtype)?;
        let bytes=n.checked_mul(bits).ok_or("E_LIMIT: tensor bits")?.div_ceil(8);
        let offset=v.get("offset").map_or(Some(0),Value::as_u64).ok_or("E_MODEL: offset")?;
        let resource=string(v,"resource")?.to_owned();
        if !ident(&resource)||offset.checked_add(bytes).is_none_or(|end|end>m["resources"][&resource]["size"].as_u64().unwrap_or(0)){
            return Err("E_MODEL: tensor resource extent".into());
        }
        if !crate::schema::digest(&v["sha256"]){return Err("E_MODEL: tensor content digest".into());}
        if bits>=8&&offset%(bits/8)!=0{return Err("E_MODEL: unaligned tensor offset".into());}
        let interface=v.get("interface").map(|v|v.as_str().filter(|s|!s.is_empty()&&s.len()<=180)
            .map(str::to_owned).ok_or("E_MODEL: tensor interface")).transpose()?;
        Ok(Self{package,revision:revision.to_owned(),address:address.to_owned(),resource,dims,dtype,offset,bytes,n,
            digest:string(v,"sha256")?.to_owned(),quant:quant(string(v,"dtype")?,v)?,quantization:v.get("quantization").cloned(),interface})
    }
    fn describe(&self)->Value{
        json!({"address":self.address,"revision":self.revision,"resource":self.resource,"shape":self.dims,
            "dtype":self.dtype,"elements":self.n,"offset":self.offset,"byteLength":self.bytes,"sha256":self.digest,
            "storage":"verified immutable resource ranges","device":"cpu","layout":"row-major","quantization":self.quantization,
            "wholeTensorDigestVerified":false,"interface":self.interface,
            "referenceExecution":{"elementLimit":EXEC_ELEMENTS,"withinElementLimit":self.n<=EXEC_ELEMENTS as u64}})
    }
    fn span(&self,start:u64,end:u64)->Result<Vec<u8>>{
        if start>end||end>self.bytes||end-start>4<<20{return Err("E_RANGE: tensor bytes".into());}
        let mut b=Vec::with_capacity((end-start)as usize);
        self.package.range(&self.revision,&self.resource,self.offset+start,self.offset+end,&mut b)?;
        if b.len()as u64!=end-start{return Err("E_INTEGRITY: tensor extent".into());}Ok(b)
    }
    fn verify(&self,c:&AtomicBool)->Result<()>{
        let mut at=0;let mut h=Sha256::new();
        while at<self.bytes{check(c)?;let end=(at+(1<<20)).min(self.bytes);h.update(self.span(at,end)?);at=end;}
        if format!("{:x}",h.finalize())!=self.digest{return Err("E_INTEGRITY: tensor digest".into());}Ok(())
    }
    // Host-only export: verify each resource range and the full tensor span
    // before exposing a new destination. Never overwrite an existing file.
    fn export(&self,path:&std::path::Path,c:&AtomicBool)->Result<Value>{
        use std::io::Write;
        if path.exists(){return Err("E_COLLISION: tensor export destination".into());}
        let parent=path.parent().filter(|p|!p.as_os_str().is_empty()).unwrap_or(std::path::Path::new("."));
        let mut staged=tempfile::NamedTempFile::new_in(parent)?;
        let mut at=0;let mut h=Sha256::new();
        while at<self.bytes{
            check(c)?;let end=(at+(1<<20)).min(self.bytes);
            let bytes=self.span(at,end)?;h.update(&bytes);staged.write_all(&bytes)?;at=end;
        }
        if format!("{:x}",h.finalize())!=self.digest{return Err("E_INTEGRITY: tensor export digest".into());}
        staged.as_file().sync_all()?;check(c)?;
        staged.persist_noclobber(path)?;
        let mut result=self.describe();result["wholeTensorDigestVerified"]=json!(true);
        Ok(json!({"tensor":result,"bytes":self.bytes,"exported":true}))
    }
    fn load(&self,c:&AtomicBool)->Result<Vec<f32>>{
        self.load_limit(EXEC_ELEMENTS,c)
    }
    fn load_limit(&self,limit:usize,c:&AtomicBool)->Result<Vec<f32>>{
        if self.n>limit as u64{return Err("E_LIMIT: reference tensor execution".into());}
        let mut out=Vec::with_capacity(self.n as usize);
        let mut h=Sha256::new();let mut offset=0;
        while offset<self.bytes{
            check(c)?;let end=(offset+(1<<20)).min(self.bytes);let raw=self.span(offset,end)?;h.update(&raw);
            match self.dtype.as_str(){
                "f32le"=>for b in raw.chunks_exact(4){out.push(f32::from_le_bytes(b.try_into()?));},
                "f16le"=>for b in raw.chunks_exact(2){out.push(half(u16::from_le_bytes(b.try_into()?)));},
                "bf16le"=>for b in raw.chunks_exact(2){out.push(f32::from_bits(u32::from(u16::from_le_bytes(b.try_into()?))<<16));},
                "i8"|"u8"|"i4"|"u4"=>{
                    let (scale,zero)=self.quant.ok_or("E_MODEL: quantization")?;
                    for b in raw{
                        let signed=self.dtype.starts_with('i');
                        if self.dtype.ends_with('4'){
                            for v in [b&15,b>>4]{
                                if out.len()==self.n as usize{break;}
                                let x=if signed&&v>=8{i32::from(v)-16}else{i32::from(v)};
                                out.push(((x-zero)as f64*scale)as f32);
                            }
                        }else{
                            let x=if signed{i32::from(b as i8)}else{i32::from(b)};out.push(((x-zero)as f64*scale)as f32);
                        }
                    }
                }
                _=>return Err("E_CAPABILITY: dtype".into()),
            }
            if out.len()>self.n as usize{return Err("E_INTEGRITY: tensor decode".into());}
            offset=end;
        }
        if out.len()!=self.n as usize||format!("{:x}",h.finalize())!=self.digest{return Err("E_INTEGRITY: tensor digest or count".into());}
        if out.iter().any(|n|!n.is_finite()){return Err("E_MODEL: nonfinite tensor".into());}
        Ok(out)
    }
}
fn half(b:u16)->f32{
    let sign=(u32::from(b&0x8000))<<16;let exponent=(b>>10)&31;let fraction=u32::from(b&1023);
    if exponent==0{
        if fraction==0{f32::from_bits(sign)}else{
            let v=(fraction as f32)*2f32.powi(-24);if sign!=0{-v}else{v}
        }
    }else if exponent==31{f32::from_bits(sign|0x7f800000|(fraction<<13))}
    else{f32::from_bits(sign|((u32::from(exponent)+112)<<23)|(fraction<<13))}
}
fn name(v:&Value,k:&str)->Result<String>{let s=string(v,k)?;if !ident(s){return Err("E_MODEL: graph name".into());}Ok(s.to_owned())}
fn dims_at(map:&BTreeMap<String,Vec<u64>>,v:&Value)->Result<Vec<u64>>{
    map.get(v.as_str().ok_or("E_MODEL: graph edge")?).cloned().ok_or_else(||"E_MODEL: unresolved or forward graph edge".into())
}
fn compatible_interface(v:&Value)->Result<()>{
    let label=string(v,"interface")?;
    if label.is_empty()||label.len()>180||v["dtype"]!="f32le"{return Err("E_MODEL: reference conditioning interface".into());}
    count(&shape(&v["shape"])?)?;Ok(())
}

// NumPy/ONNX-style matrix multiplication, including vector promotion and
// right-aligned broadcasting of all leading dimensions. Shape arithmetic
// never allocates a tensor or depends on the reference CPU memory budget.
struct MatmulLayout { batch:Vec<u64>, output:Vec<u64>, rows:u64, inner:u64, cols:u64 }
fn matmul_layout(a:&[u64],b:&[u64])->Result<MatmulLayout>{
    if a.is_empty()||b.is_empty(){return Err("E_MODEL: matmul requires non-scalar operands".into());}
    let av=a.len()==1;let bv=b.len()==1;
    let rows=if av{1}else{a[a.len()-2]};
    let inner=a[a.len()-1];
    let (other,cols)=if bv{(b[0],1)}else{(b[b.len()-2],b[b.len()-1])};
    if inner!=other{return Err("E_MODEL: matmul inner dimension".into());}
    let ab=&a[..a.len().saturating_sub(2)];let bb=&b[..b.len().saturating_sub(2)];
    let rank=ab.len().max(bb.len());
    let mut batch=Vec::with_capacity(rank);
    for i in 0..rank{
        let x=if i<rank-ab.len(){1}else{ab[i-(rank-ab.len())]};
        let y=if i<rank-bb.len(){1}else{bb[i-(rank-bb.len())]};
        if x!=y&&x!=1&&y!=1{return Err("E_MODEL: matmul batch broadcast".into());}
        batch.push(x.max(y));
    }
    let mut output=batch.clone();
    if !av{output.push(rows);}
    if !bv{output.push(cols);}
    count(&output)?;
    Ok(MatmulLayout{batch,output,rows,inner,cols})
}
fn batch_offset(batch:&[u64],input:&[u64],mut index:usize)->usize{
    let mut offset=0usize;let mut stride=1usize;
    for (i,&d) in batch.iter().rev().enumerate(){
        let coordinate=index%d as usize;index/=d as usize;
        if let Some(&size)=input.iter().rev().nth(i){
            if size!=1{offset+=coordinate*stride;}
            stride*=size as usize;
        }
    }
    offset
}
fn broadcast_shape(a:&[u64],b:&[u64])->Result<Vec<u64>>{
    let rank=a.len().max(b.len());let mut output=vec![1;rank];
    for i in 0..rank{
        let x=a.iter().rev().nth(i).copied().unwrap_or(1);
        let y=b.iter().rev().nth(i).copied().unwrap_or(1);
        if x!=y&&x!=1&&y!=1{return Err("E_MODEL: elementwise broadcast shape".into());}
        output[rank-1-i]=x.max(y);
    }
    count(&output)?;Ok(output)
}
fn axis(n:&Value,rank:usize)->Result<usize>{
    let a=n["axis"].as_i64().ok_or("E_MODEL: axis")?;
    let a=if a<0{a+i64::try_from(rank)?}else{a};
    usize::try_from(a).ok().filter(|v|*v<rank).ok_or_else(||"E_MODEL: axis range".into())
}
fn keep_dims(n:&Value)->Result<bool>{
    n.get("keepDims").map_or(Some(false),Value::as_bool).ok_or_else(||"E_MODEL: keepDims".into())
}
fn permutation(n:&Value,rank:usize)->Result<Vec<usize>>{
    let p=n["perm"].as_array().filter(|v|v.len()==rank).ok_or("E_MODEL: transpose permutation")?;
    let mut seen=BTreeSet::new();let mut result=vec![];
    for v in p{
        let a=usize::try_from(v.as_u64().ok_or("E_MODEL: transpose axis")?)?;
        if a>=rank||!seen.insert(a){return Err("E_MODEL: transpose axis".into());}result.push(a);
    }
    Ok(result)
}
// Numerical attributes remain canonical integers/rationals. Both backends
// receive the same explicit epsilon; no framework default enters the graph.
fn norm_epsilon(n:&Value)->Result<f64>{
    let e=n["epsilon"].as_object().filter(|v|v.len()==2).ok_or("E_MODEL: layerNorm epsilon")?;
    let part=|key:&str|e.get(key).and_then(Value::as_u64).filter(|v|(1..=9_007_199_254_740_991).contains(v));
    Ok(part("numerator").ok_or("E_MODEL: layerNorm epsilon numerator")? as f64/
        part("denominator").ok_or("E_MODEL: layerNorm epsilon denominator")? as f64)
}
fn gelu_approximation(n:&Value)->Result<&str>{
    match n["approximate"].as_str(){
        Some(v @ ("none"|"tanh"))=>Ok(v),
        _=>Err("E_MODEL: GELU approximation must be none or tanh".into()),
    }
}
fn spatial_attribute<const N:usize>(n:&Value,key:&str,zero_allowed:bool)->Result<[u64;N]>{
    let v=n[key].as_array().filter(|v|v.len()==N).ok_or_else(||format!("E_MODEL: conv2d {key}"))?;
    let mut result=[0;N];
    for (i,x) in v.iter().enumerate(){
        result[i]=x.as_u64().filter(|v|*v<=9_007_199_254_740_991&&(zero_allowed||*v>0))
            .ok_or_else(||format!("E_MODEL: conv2d {key} value"))?;
    }
    Ok(result)
}
struct Conv2dLayout{output:Vec<u64>,strides:[u64;2],dilations:[u64;2],pads:[u64;4],groups:u64}
fn conv2d_layout(n:&Value,a:&[u64],w:&[u64])->Result<Conv2dLayout>{
    if a.len()!=4||w.len()!=4{return Err("E_MODEL: conv2d requires NCHW and OIHW tensors".into());}
    let groups=n["groups"].as_u64().filter(|v|(1..=9_007_199_254_740_991).contains(v)).ok_or("E_MODEL: conv2d groups")?;
    if a[1]%groups!=0||w[0]%groups!=0||w[1]!=a[1]/groups{return Err("E_MODEL: conv2d grouped channel shape".into());}
    let strides=spatial_attribute::<2>(n,"strides",false)?;
    let dilations=spatial_attribute::<2>(n,"dilations",false)?;
    let pads=spatial_attribute::<4>(n,"pads",true)?;
    let mut output=vec![a[0],w[0]];
    for i in 0..2{
        // Attributes may be large even when an executable tensor is small.
        // Keep spatial arithmetic wide on both 32- and 64-bit hosts.
        let padded=u128::from(a[i+2])+u128::from(pads[i])+u128::from(pads[i+2]);
        let kernel=u128::from(dilations[i])*u128::from(w[i+2]-1)+1;
        if padded<kernel{return Err("E_MODEL: conv2d kernel exceeds padded input".into());}
        let size=(padded-kernel)/u128::from(strides[i])+1;
        if size>9_007_199_254_740_991{return Err("E_LIMIT: conv2d spatial extent".into());}
        output.push(size as u64);
    }
    count(&output)?;Ok(Conv2dLayout{output,strides,dilations,pads,groups})
}
fn layer_norm(a:&[f32],scale:&[f32],bias:Option<&Vec<f32>>,dims:&[u64],axis:usize,epsilon:f64,c:&AtomicBool)->Result<Vec<f32>>{
    let width=usize::try_from(count(&dims[axis..])?)?;
    let mut result=Vec::with_capacity(a.len());
    for row in a.chunks_exact(width){
        check(c)?;
        // Welford population variance avoids E[x^2] - E[x]^2 cancellation.
        // f64 accumulation is the native reference precision, as for matmul.
        let (mut mean,mut m2)=(0f64,0f64);
        for (i,&x) in row.iter().enumerate(){
            if i%16384==0&&i>0{check(c)?;}
            let delta=f64::from(x)-mean;mean+=delta/(i+1)as f64;m2+=delta*(f64::from(x)-mean);
        }
        let inverse=(m2/width as f64+epsilon).sqrt().recip();
        for (i,&x) in row.iter().enumerate(){
            if i%16384==0&&i>0{check(c)?;}
            result.push(((f64::from(x)-mean)*inverse*f64::from(scale[i])+bias.map_or(0.,|b|f64::from(b[i])))as f32);
        }
    }
    Ok(result)
}
fn gelu(a:&[f32],approximate:&str,c:&AtomicBool)->Result<Vec<f32>>{
    let mut result=Vec::with_capacity(a.len());
    for (i,&x) in a.iter().enumerate(){
        if i%16384==0{check(c)?;}
        let x=f64::from(x);
        let cdf=if approximate=="none"{1.+libm::erf(x*std::f64::consts::FRAC_1_SQRT_2)}
            else{1.+((2./std::f64::consts::PI).sqrt()*(x+0.044715*x*x*x)).tanh()};
        result.push((0.5*x*cdf)as f32);
    }
    Ok(result)
}
fn conv2d(n:&Value,a:&[f32],w:&[f32],bias:Option<&Vec<f32>>,ad:&[u64],wd:&[u64],c:&AtomicBool)->Result<Vec<f32>>{
    let layout=conv2d_layout(n,ad,wd)?;
    let (batches,cin,height,width)=(ad[0]as usize,ad[1]as usize,ad[2]as usize,ad[3]as usize);
    let (cout,group_cin,kh,kw)=(wd[0]as usize,wd[1]as usize,wd[2]as usize,wd[3]as usize);
    let (oh,ow)=(layout.output[2]as usize,layout.output[3]as usize);let group_cout=cout/layout.groups as usize;
    let mut result=Vec::with_capacity(usize::try_from(count(&layout.output)?)?);let mut ticks=0u32;
    // Direct cross-correlation: no hidden im2col allocation outside liveness.
    for batch in 0..batches{for oc in 0..cout{for y in 0..oh{
        check(c)?;
        for x in 0..ow{
            let mut sum=bias.map_or(0.,|b|f64::from(b[oc]));let group_start=(oc/group_cout)*group_cin;
            for ic in 0..group_cin{for ky in 0..kh{for kx in 0..kw{
                ticks+=1;if ticks==16384{check(c)?;ticks=0;}
                let iy=(y as u128)*u128::from(layout.strides[0])+(ky as u128)*u128::from(layout.dilations[0]);
                let ix=(x as u128)*u128::from(layout.strides[1])+(kx as u128)*u128::from(layout.dilations[1]);
                let (top,left)=(u128::from(layout.pads[0]),u128::from(layout.pads[1]));
                if iy<top||ix<left||iy-top>=height as u128||ix-left>=width as u128{continue;}
                let ai=((batch*cin+group_start+ic)*height+(iy-top)as usize)*width+(ix-left)as usize;
                let wi=((oc*group_cin+ic)*kh+ky)*kw+kx;
                sum+=f64::from(a[ai])*f64::from(w[wi]);
            }}}
            result.push(sum as f32);
        }
    }}}
    Ok(result)
}
fn elementwise(op:&str,a:&[f32],b:&[f32],ad:&[u64],bd:&[u64],out:&[u64],c:&AtomicBool)->Result<Vec<f32>>{
    let n=usize::try_from(count(out)?)?;let mut result=Vec::with_capacity(n);
    for i in 0..n{
        if i%16384==0{check(c)?;}
        let x=a[if ad==out{i}else{batch_offset(out,ad,i)}];
        let y=b[if bd==out{i}else{batch_offset(out,bd,i)}];
        result.push(match op{"add"=>x+y,"subtract"=>x-y,"multiply"=>x*y,"divide"=>x/y,_=>return Err("E_MODEL: elementwise operator".into())});
    }
    Ok(result)
}
fn transpose(a:&[f32],dims:&[u64],perm:&[usize],c:&AtomicBool)->Result<Vec<f32>>{
    let out=perm.iter().map(|&i|dims[i]).collect::<Vec<_>>();
    let mut strides=vec![1usize;dims.len()];let mut stride=1usize;
    for i in (0..dims.len()).rev(){strides[i]=stride;stride*=dims[i]as usize;}
    let mut result=Vec::with_capacity(a.len());
    for i in 0..a.len(){
        if i%16384==0{check(c)?;}
        let mut at=i;let mut offset=0usize;
        for j in (0..out.len()).rev(){
            let size=out[j]as usize;offset+=(at%size)*strides[perm[j]];at/=size;
        }
        result.push(a[offset]);
    }
    Ok(result)
}
fn reduce(op:&str,a:&[f32],dims:&[u64],axis:usize,c:&AtomicBool)->Result<Vec<f32>>{
    let inner=usize::try_from(count(&dims[axis+1..])?)?;
    let width=dims[axis]as usize;let outer=a.len()/inner/width;
    let mut result=Vec::with_capacity(outer*inner);
    for i in 0..outer{
        check(c)?;
        for j in 0..inner{
            if j%1024==0{check(c)?;}
            let mut sum=0f64;
            for k in 0..width{
                if k%16384==0&&k>0{check(c)?;}
                sum+=f64::from(a[(i*width+k)*inner+j]);
            }
            result.push((if op=="reduceMean"{sum/width as f64}else{sum}) as f32);
        }
    }
    Ok(result)
}
fn softmax(a:&[f32],dims:&[u64],axis:usize,c:&AtomicBool)->Result<Vec<f32>>{
    let inner=usize::try_from(count(&dims[axis+1..])?)?;
    let width=dims[axis]as usize;let outer=a.len()/inner/width;
    let mut result=vec![0f32;a.len()];
    for i in 0..outer{
        check(c)?;
        for j in 0..inner{
            if j%1024==0{check(c)?;}
            let offset=|k:usize|(i*width+k)*inner+j;
            let mut max=f32::NEG_INFINITY;
            for k in 0..width{
                if k%16384==0&&k>0{check(c)?;}max=max.max(a[offset(k)]);
            }
            let mut sum=0f64;
            for k in 0..width{
                if k%16384==0&&k>0{check(c)?;}sum+=(f64::from(a[offset(k)])-f64::from(max)).exp();
            }
            for k in 0..width{
                if k%16384==0&&k>0{check(c)?;}result[offset(k)]=((f64::from(a[offset(k)])-f64::from(max)).exp()/sum)as f32;
            }
        }
    }
    Ok(result)
}
fn matmul(a:&[f32],b:&[f32],ad:&[u64],bd:&[u64],c:&AtomicBool)->Result<Vec<f32>>{
    let layout=matmul_layout(ad,bd)?;
    // Called only after the reference execution extent has been checked.
    let (rows,inner,cols)=(layout.rows as usize,layout.inner as usize,layout.cols as usize);
    let ab=&ad[..ad.len().saturating_sub(2)];let bb=&bd[..bd.len().saturating_sub(2)];
    let mut out=Vec::with_capacity(usize::try_from(count(&layout.output)?)?);
    for index in 0..usize::try_from(count(&layout.batch)?)?{
        check(c)?;
        let ao=batch_offset(&layout.batch,ab,index)*rows*inner;
        let bo=batch_offset(&layout.batch,bb,index)*inner*cols;
        for r in 0..rows{
            check(c)?;
            for col in 0..cols{
                let mut sum=0f64;
                for k in 0..inner{sum+=f64::from(a[ao+r*inner+k])*f64::from(b[bo+k*cols+col]);}
                out.push(sum as f32);
            }
        }
    }
    Ok(out)
}

// Estimates are exact counts of logical decoded values and work units, not
// physical RAM guarantees. Large stored graphs remain inspectable.
struct ExecutionExtent{
    max_tensor:u128, decoded_bytes:u128, peak_live_bytes:u128, work:u128, inline_output:u128,
    inputs:usize, outputs:usize, parameters:usize, nodes:usize,
}
#[derive(Clone,Copy)]
struct ExecutionBudget{live_bytes:usize,tensor_elements:usize,work:u64,graph_items:usize,ports:usize,inline:bool}
impl ExecutionBudget{
    fn inline()->Self{Self{live_bytes:EXEC_BYTES,tensor_elements:EXEC_ELEMENTS,work:WORK,
        graph_items:EXEC_GRAPH_ITEMS,ports:EXEC_PORTS,inline:true}}
    fn binary(v:Option<&Value>)->Result<Self>{
        // Only a trusted host request chooses budgets, not the document.
        // The upper ceilings bound the initial portable CPU implementation.
        let mut b=Self{live_bytes:EXEC_BYTES,tensor_elements:EXEC_BYTES/4,work:WORK,
            graph_items:4096,ports:EXEC_PORTS,inline:false};
        if let Some(v)=v{
            let m=v.as_object().ok_or("E_TYPE: execution budget")?;
            for(k,x)in m{
                let n=x.as_u64().ok_or("E_TYPE: execution budget")?;
                match k.as_str(){
                    "liveValueBytes" if (1_048_576..=268_435_456).contains(&n)=>b.live_bytes=n as usize,
                    "workUnits" if (1..=1_000_000_000).contains(&n)=>b.work=n,
                    "graphItems" if (1..=8192).contains(&n)=>b.graph_items=n as usize,
                    "ports" if (1..=256).contains(&n)=>b.ports=n as usize,
                    _=>return Err("E_LIMIT: unsupported execution budget or value".into()),
                }
            }
        }
        b.tensor_elements=b.live_bytes/4;Ok(b)
    }
    fn describe(&self)->Value{
        json!({"tensorElements":self.tensor_elements,"peakLiveValueBytes":self.live_bytes,"workUnits":self.work,
            "inlineOutputElements":if self.inline{json!(INLINE_OUTPUT_ELEMENTS)}else{Value::Null},
            "inputs":self.ports,"outputs":self.ports,"parameters":self.graph_items,"nodes":self.graph_items})
    }
}
fn exact_extent(n:u128)->Value{
    if n<=9_007_199_254_740_991{json!(n as u64)}else{json!(n.to_string())}
}
impl ExecutionExtent{
    fn exceeded(&self,b:&ExecutionBudget)->Vec<Value>{
        let checks=[
            ("tensorElements",self.max_tensor,b.tensor_elements as u128),
            ("peakLiveValueBytes",self.peak_live_bytes,b.live_bytes as u128),
            ("workUnits",self.work,b.work as u128),
            ("inlineOutputElements",self.inline_output,if b.inline{INLINE_OUTPUT_ELEMENTS as u128}else{u128::MAX}),
            ("inputs",self.inputs as u128,b.ports as u128),
            ("outputs",self.outputs as u128,b.ports as u128),
            ("parameters",self.parameters as u128,b.graph_items as u128),
            ("nodes",self.nodes as u128,b.graph_items as u128),
        ];
        checks.iter().filter(|(_,needed,limit)|needed>limit)
            .map(|(metric,needed,limit)|json!({"metric":metric,"required":exact_extent(*needed),"limit":exact_extent(*limit)}))
            .collect()
    }
    fn plan(&self,b:&ExecutionBudget)->Value{
        let exceeded=self.exceeded(b);
        json!({"backend":BACKEND,"scope":"logical reference execution counts, excluding cache, transport, allocator and host overhead; not physical RAM or storage limits",
            "required":{"tensorElements":exact_extent(self.max_tensor),"decodedValueBytes":exact_extent(self.decoded_bytes),
                "peakLiveValueBytes":exact_extent(self.peak_live_bytes),"workUnits":exact_extent(self.work),
                "inlineOutputElements":exact_extent(self.inline_output),"inputs":self.inputs,"outputs":self.outputs,
                "parameters":self.parameters,"nodes":self.nodes},
            "limits":b.describe(),"withinBudgets":exceeded.is_empty(),"exceeded":exceeded})
    }
    fn describe(&self)->Result<Value>{
        let mut v=self.plan(&ExecutionBudget::inline());
        let binary=self.plan(&ExecutionBudget::binary(None)?);
        v["withinBinaryExecutionBudgets"]=binary["withinBudgets"].clone();
        v["binaryExecution"]=binary;Ok(v)
    }
    fn enforce(&self,b:&ExecutionBudget)->Result<()>{
        if self.inputs>b.ports||self.outputs>b.ports||self.parameters>b.graph_items||self.nodes>b.graph_items{
            return Err("E_LIMIT: reference graph topology".into());
        }
        if self.max_tensor>b.tensor_elements as u128{return Err("E_LIMIT: reference graph tensor".into());}
        if self.peak_live_bytes>b.live_bytes as u128{return Err("E_LIMIT: peak live graph memory".into());}
        if self.work>b.work as u128{return Err("E_LIMIT: graph work".into());}
        if b.inline&&self.inline_output>INLINE_OUTPUT_ELEMENTS as u128{return Err("E_LIMIT: inline model output; use modelMaterialize for binary results".into());}
        Ok(())
    }
}
fn dead_after(uses:&mut BTreeMap<String,usize>,id:&str,args:&[Value])->Result<Vec<String>>{
    let mut dead=vec![];
    for arg in args{
        let name=arg.as_str().ok_or("E_MODEL: edge")?;
        let n=uses.get_mut(name).ok_or("E_INTERNAL: liveness edge")?;
        *n=n.checked_sub(1).ok_or("E_INTERNAL: liveness count")?;
        if *n==0{dead.push(name.to_owned());}
    }
    if uses.get(id)==Some(&0){dead.push(id.to_owned());}
    Ok(dead)
}
fn accept_activation(values:&mut BTreeMap<String,Vec<f32>>,fingerprints:&mut BTreeMap<String,String>,
    uses:&mut BTreeMap<String,usize>,id:&str,args:&[Value],result:Vec<f32>,live:&mut usize,peak:&mut usize)->Result<()>{
    *live+=result.len()*4;*peak=(*peak).max(*live);
    values.insert(id.to_owned(),result);
    for name in dead_after(uses,id,args)?{
        let v=values.remove(&name).ok_or("E_INTERNAL: missing live value")?;
        *live-=v.len()*4;fingerprints.remove(&name);
    }
    Ok(())
}

#[derive(Default)]
pub(crate) struct ActivationCache{
    entries:std::collections::VecDeque<(String,Vec<f32>)>,
    bytes:usize,hits:u64,misses:u64,
}
impl ActivationCache{
    const LIMIT:usize=32<<20;
    fn get(&mut self,key:&str)->Option<Vec<f32>>{
        let at=self.entries.iter().position(|(k,_)|k==key);
        if let Some(i)=at{
            let entry=self.entries.remove(i)?;
            let result=entry.1.clone();self.entries.push_back(entry);
            self.hits=self.hits.saturating_add(1);Some(result)
        }else{self.misses=self.misses.saturating_add(1);None}
    }
    fn put(&mut self,key:String,value:&[f32]){
        let size=value.len()*4;
        if size>Self::LIMIT{return;}
        while self.bytes+size>Self::LIMIT||self.entries.len()>=256{
            if let Some((_,v))=self.entries.pop_front(){self.bytes-=v.len()*4;}else{break;}
        }
        self.bytes+=size;self.entries.push_back((key,value.to_vec()));
    }
    fn stats(&self)->Value{json!({"entries":self.entries.len(),"bytes":self.bytes,"hits":self.hits,"misses":self.misses,"limitBytes":Self::LIMIT,"scope":"host session; exact decoded CPU values and operator semantics"})}
}
fn activation_digest(v:&[f32])->String{
    let mut h=Sha256::new();
    for x in v{h.update(x.to_bits().to_le_bytes());}
    format!("{:x}",h.finalize())
}

struct Graph<'a>{
    descriptor:Value,revision:String,address:String,digest:String,
    parameters:BTreeMap<String,Tensor<'a>>,shapes:BTreeMap<String,Vec<u64>>
}
impl<'a> Graph<'a>{
    fn open(env:&Environment<'a>,caller:&str,address:&str,c:&AtomicBool)->Result<Self>{
        let o=env.resolve(caller,address)?;
        if o["type"]!="model:graph"||o["value"]["version"]!=1{return Err("E_MODEL: graph descriptor".into());}
        let owner=address.split_once('/').ok_or("E_SCOPE")?.0.to_owned();
        let (_,rev,_)=env.snapshot(&owner)?;
        Self::checked(env,&owner,address,rev,o,c)
    }
    fn checked(env:&Environment<'a>,owner:&str,address:&str,rev:&str,o:Value,c:&AtomicBool)->Result<Self>{
        if o["type"]!="model:graph"||o["value"]["version"]!=1{return Err("E_MODEL: graph descriptor".into());}
        let descriptor=o["value"].clone();
        if descriptor["backend"]!=BACKEND{return Err("E_CAPABILITY: graph backend unavailable".into());}
        let inputs=descriptor["inputs"].as_object().filter(|m|!m.is_empty()).ok_or("E_MODEL: graph inputs")?;
        let parameters=descriptor["parameters"].as_object().ok_or("E_MODEL: graph parameters")?;
        let nodes=descriptor["nodes"].as_array().ok_or("E_MODEL: graph nodes")?;
        let outputs=descriptor["outputs"].as_object().filter(|m|!m.is_empty()).ok_or("E_MODEL: graph outputs")?;
        if inputs.len()+parameters.len()+nodes.len()+outputs.len()>INSPECT_GRAPH_ITEMS{
            return Err("E_LIMIT: graph structural inspection budget".into());
        }
        let mut shapes=BTreeMap::new();let mut params=BTreeMap::new();
        for(k,v)in inputs{
            check(c)?;
            if !ident(k){return Err("E_MODEL: input name".into());}compatible_interface(v)?;
            shapes.insert(k.to_owned(),shape(&v["shape"])?);
        }
        for(k,v)in parameters{
            check(c)?;
            if !ident(k)||shapes.contains_key(k){return Err("E_MODEL: duplicate graph parameter".into());}
            let t=Tensor::open(env,owner,v.as_str().ok_or("E_MODEL: parameter address")?)?;
            shapes.insert(k.to_owned(),t.dims.clone());params.insert(k.to_owned(),t);
        }
        for node in nodes{
            check(c)?;let id=name(node,"id")?;
            if shapes.contains_key(&id){return Err("E_MODEL: duplicate graph node".into());}
            let args=node["inputs"].as_array().filter(|a|(1..=16).contains(&a.len())).ok_or("E_MODEL: node inputs")?;
            let a=dims_at(&shapes,&args[0])?;
            let output=match string(node,"op")?{
                "identity"|"relu"|"sigmoid"|"tanh" if args.len()==1=>a,
                "reshape" if args.len()==1=>{let b=shape(&node["shape"])?;if count(&a)?!=count(&b)?{return Err("E_MODEL: reshape extent".into());}b}
                "add"|"multiply"|"subtract"|"divide" if args.len()==2=>broadcast_shape(&a,&dims_at(&shapes,&args[1])?)?,
                "transpose" if args.len()==1=>permutation(node,a.len())?.iter().map(|&i|a[i]).collect(),
                "reduceSum"|"reduceMean" if args.len()==1=>{
                    let at=axis(node,a.len())?;let mut out=a;
                    if keep_dims(node)?{out[at]=1;}else{out.remove(at);}out
                }
                "softmax" if args.len()==1=>{axis(node,a.len())?;a}
                "gelu" if args.len()==1=>{gelu_approximation(node)?;a}
                "layerNorm" if args.len()==2||args.len()==3=>{
                    let at=axis(node,a.len())?;norm_epsilon(node)?;
                    if dims_at(&shapes,&args[1])?!=a[at..]||(args.len()==3&&dims_at(&shapes,&args[2])?!=a[at..]){
                        return Err("E_MODEL: layerNorm affine shape must match normalized suffix".into());
                    }
                    a
                }
                "conv2d" if args.len()==2||args.len()==3=>{
                    let w=dims_at(&shapes,&args[1])?;let layout=conv2d_layout(node,&a,&w)?;
                    if args.len()==3&&dims_at(&shapes,&args[2])?!=vec![w[0]]{return Err("E_MODEL: conv2d bias shape".into());}
                    layout.output
                }
                "matmul" if args.len()==2=>matmul_layout(&a,&dims_at(&shapes,&args[1])?)?.output,
                "linear" if args.len()==2||args.len()==3=>{
                    let b=dims_at(&shapes,&args[1])?;
                    if b.len()!=2||a.last()!=Some(&b[1]){return Err("E_MODEL: linear shape".into());}
                    if args.len()==3&&dims_at(&shapes,&args[2])?!=vec![b[0]]{return Err("E_MODEL: bias shape".into());}
                    let mut output=a;*output.last_mut().ok_or("E_MODEL: scalar linear")?=b[0];output
                }
                _=>return Err("E_CAPABILITY: reference graph operator".into()),
            };
            count(&output)?;shapes.insert(id,output);
        }
        for(k,v)in outputs{
            check(c)?;
            if !ident(k){return Err("E_MODEL: output name".into());}compatible_interface(v)?;
            if dims_at(&shapes,&v["source"])?!=shape(&v["shape"])?{return Err("E_MODEL: output shape".into());}
        }
        Ok(Self{descriptor,revision:rev.to_owned(),address:address.to_owned(),digest:hash(canonical(&o)?.as_bytes()),parameters:params,shapes})
    }
    fn node_cost(&self,n:&Value)->Result<u128>{
        let id=string(n,"id")?;let args=n["inputs"].as_array().ok_or("E_MODEL")?;
        let a=&self.shapes[args[0].as_str().ok_or("E_MODEL")?];
        Ok(match string(n,"op")?{
            "linear"=>u128::from(count(a)?)*u128::from(self.shapes[args[1].as_str().ok_or("E_MODEL")?][0]),
            "matmul"=>u128::from(count(&self.shapes[id])?)*u128::from(*a.last().ok_or("E_MODEL: matmul")?),
            "add"|"multiply"|"subtract"|"divide"=>u128::from(count(&self.shapes[id])?),
            "softmax"=>3*u128::from(count(a)?),
            "layerNorm"=>12*u128::from(count(a)?),
            "gelu"=>14*u128::from(count(a)?),
            "conv2d"=>{
                let w=&self.shapes[args[1].as_str().ok_or("E_MODEL")?];
                u128::from(count(&self.shapes[id])?)*(u128::from(count(&w[1..])?)+u128::from(args.len()==3))
            }
            _=>u128::from(count(a)?),
        })
    }
    fn uses(&self)->Result<BTreeMap<String,usize>>{
        let mut uses=self.shapes.keys().map(|k|(k.clone(),0usize)).collect::<BTreeMap<_,_>>();
        for node in self.descriptor["nodes"].as_array().ok_or("E_MODEL")?{
            for arg in node["inputs"].as_array().ok_or("E_MODEL")?{
                *uses.get_mut(arg.as_str().ok_or("E_MODEL: edge")?).ok_or("E_INTERNAL: liveness edge")?+=1;
            }
        }
        for output in self.descriptor["outputs"].as_object().ok_or("E_MODEL")?.values(){
            *uses.get_mut(string(output,"source")?).ok_or("E_INTERNAL: liveness output")?+=1;
        }
        Ok(uses)
    }
    fn extent(&self)->Result<ExecutionExtent>{
        let inputs=self.descriptor["inputs"].as_object().ok_or("E_MODEL")?;
        let outputs=self.descriptor["outputs"].as_object().ok_or("E_MODEL")?;
        let nodes=self.descriptor["nodes"].as_array().ok_or("E_MODEL")?;
        let mut extent=ExecutionExtent{max_tensor:0,decoded_bytes:0,peak_live_bytes:0,work:0,inline_output:0,
            inputs:inputs.len(),outputs:outputs.len(),parameters:self.parameters.len(),nodes:nodes.len()};
        for shape in self.shapes.values(){
            let n=u128::from(count(shape)?);extent.max_tensor=extent.max_tensor.max(n);
            extent.decoded_bytes+=n*4;
        }
        let bytes=|name:&str|->Result<u128>{Ok(u128::from(count(&self.shapes[name])?)*4)};
        let mut uses=self.uses()?;
        let mut live=0u128;
        for name in inputs.keys().chain(self.parameters.keys()){live+=bytes(name)?;}
        extent.peak_live_bytes=live;
        for name in inputs.keys().chain(self.parameters.keys()){if uses[name]==0{live-=bytes(name)?;}}
        for node in nodes{
            extent.work+=self.node_cost(node)?;
            let id=string(node,"id")?;live+=bytes(id)?;
            extent.peak_live_bytes=extent.peak_live_bytes.max(live);
            for name in dead_after(&mut uses,id,node["inputs"].as_array().ok_or("E_MODEL")?)?{live-=bytes(&name)?;}
        }
        for output in self.descriptor["outputs"].as_object().ok_or("E_MODEL")?.values(){
            extent.inline_output+=u128::from(count(&self.shapes[string(output,"source")?])?);
        }
        Ok(extent)
    }
    fn describe(&self)->Result<Value>{
        Ok(json!({"address":self.address,"revision":self.revision,"graphHash":self.digest,"backend":BACKEND,"device":"cpu",
            "inputs":self.descriptor["inputs"],"outputs":self.descriptor["outputs"],"nodes":self.descriptor["nodes"],"shapes":self.shapes,
            "parameters":self.parameters.iter().map(|(k,t)|(k.clone(),t.describe())).collect::<BTreeMap<_,_>>(),
            "referenceExecution":self.extent()?.describe()?,
            "structuralInspection":{"topologyEntryLimit":INSPECT_GRAPH_ITEMS,"scope":"host inspection budget; neutral storage is independent"},
            "validation":"reference graph topology, extents, encoding and interface; resource digest checked by tensorVerify or execution"}))
    }
    fn execute(&self,conditioning:&Value,c:&AtomicBool)->Result<Value>{
        self.execute_with(conditioning,None,c)
    }
    fn execute_with(&self,conditioning:&Value,parameters:Option<&BTreeMap<String,Vec<f32>>>,c:&AtomicBool)->Result<Value>{
        self.execute_cached(conditioning,parameters,None,c)
    }
    fn execute_cached(&self,conditioning:&Value,parameters:Option<&BTreeMap<String,Vec<f32>>>,cache:Option<&mut ActivationCache>,c:&AtomicBool)->Result<Value>{
        let (values,mut receipt)=self.evaluate(conditioning,None,parameters,cache,&ExecutionBudget::inline(),c)?;
        let mut output=serde_json::Map::new();let mut emitted=0usize;
        for(k,v)in self.descriptor["outputs"].as_object().ok_or("E_MODEL")?{
            let a=values.get(string(v,"source")?).ok_or("E_MODEL")?;
            emitted=emitted.checked_add(a.len()).filter(|n|*n<=INLINE_OUTPUT_ELEMENTS).ok_or("E_LIMIT: inline model output")?;
            output.insert(k.to_owned(),json!({"interface":v["interface"],"shape":v["shape"],"dtype":"f32le","values":a}));
        }
        receipt["outputs"]=Value::Object(output);
        Ok(receipt)
    }
    fn evaluate(&self,conditioning:&Value,prepared:Option<BTreeMap<String,Vec<f32>>>,parameters:Option<&BTreeMap<String,Vec<f32>>>,
        mut cache:Option<&mut ActivationCache>,budget:&ExecutionBudget,c:&AtomicBool)->Result<(BTreeMap<String,Vec<f32>>,Value)>{
        self.extent()?.enforce(budget)?;
        let mut values=if let Some(values)=prepared{values}else{
        let mut values:BTreeMap<String,Vec<f32>>=BTreeMap::new();
        let inputs=self.descriptor["inputs"].as_object().ok_or("E_MODEL")?;
        if conditioning.as_object().map_or(0,|m|m.len())!=inputs.len(){return Err("E_MODEL: conditioning names".into());}
        for(k,v)in inputs{
            let x=&conditioning[k];
            if x["interface"]!=v["interface"]||x["shape"]!=v["shape"]||x["dtype"]!=v["dtype"]{return Err("E_MODEL: conditioning contract".into());}
            let a=x["values"].as_array().filter(|a|a.len()as u64==count(&self.shapes[k]).unwrap_or(0)).ok_or("E_MODEL: conditioning extent")?;
            let a=a.iter().map(|v|v.as_f64().map(|v|v as f32).filter(|x|x.is_finite()).ok_or("E_MODEL: conditioning number")).collect::<std::result::Result<Vec<_>,_>>()?;
            values.insert(k.to_owned(),a);
        }
        values
        };
        for(k,p)in self.descriptor["inputs"].as_object().ok_or("E_MODEL")?{
            let a=values.get(k).ok_or("E_MODEL: missing prepared input")?;
            if a.len()as u64!=count(&shape(&p["shape"])?)?||a.iter().any(|v|!v.is_finite()){
                return Err("E_MODEL: prepared input extent or value".into());
            }
        }
        for(k,t)in &self.parameters{
            let v=if let Some(p)=parameters{p.get(k).ok_or("E_MODEL: parameter override")?.clone()}else{t.load_limit(budget.tensor_elements,c)?};
            if v.len()as u64!=t.n||v.iter().any(|x|!x.is_finite()){return Err("E_MODEL: parameter extent or numeric value".into());}
            values.insert(k.clone(),v);
        }
        let mut uses=self.uses()?;
        let mut live=values.values().map(|v|v.len()*4).sum::<usize>();let mut peak=live;
        values.retain(|k,v|{if uses[k]==0{live-=v.len()*4;false}else{true}});
        let mut work=budget.work;let mut executed=0u64;let mut hits=0u64;let mut misses=0u64;
        let mut fingerprints:BTreeMap<String,String>=BTreeMap::new();
        for n in self.descriptor["nodes"].as_array().ok_or("E_MODEL")?{
            check(c)?;
            let id=string(n,"id")?;let args=n["inputs"].as_array().ok_or("E_MODEL")?;
            let get=|i:usize|->Result<&Vec<f32>>{values.get(args[i].as_str().ok_or("E_MODEL")?).ok_or_else(||"E_MODEL: runtime edge".into())};
            let a=get(0)?;let op=string(n,"op")?;
            let cost=u64::try_from(self.node_cost(n)?)?;
            work=work.checked_sub(cost).ok_or("E_LIMIT: graph work")?;
            let key=if cache.is_some(){
                let mut deps=vec![];
                for arg in args{
                    let k=arg.as_str().ok_or("E_MODEL: edge")?;
                    let d=fingerprints.entry(k.to_owned()).or_insert_with(||activation_digest(&values[k]));
                    deps.push(json!({"shape":self.shapes[k],"value":d}));
                }
                // Shape alone cannot distinguish square transposes or axis operations.
                let mut semantics=n.clone();let attributes=semantics.as_object_mut().ok_or("E_MODEL: node")?;
                attributes.remove("id");attributes.remove("inputs");
                Some(hash(canonical(&json!({"backend":BACKEND,"semantics":semantics,"shape":self.shapes[id],"inputs":deps}))?.as_bytes()))
            }else{None};
            if let (Some(k),Some(cache))=(&key,cache.as_deref_mut()){
                if let Some(result)=cache.get(k){
                    if result.len()as u64!=count(&self.shapes[id])?{return Err("E_INTERNAL: activation cache extent".into());}
                    hits+=1;
                    accept_activation(&mut values,&mut fingerprints,&mut uses,id,args,result,&mut live,&mut peak)?;
                    continue;
                }
            }
            misses+=1;executed=executed.checked_add(cost).ok_or("E_LIMIT: executed work")?;
            let result=match op{
                "identity"|"reshape"=>a.clone(),
                "relu"=>a.iter().map(|x|x.max(0.)).collect(),
                "sigmoid"=>a.iter().map(|x|(1./(1.+(-f64::from(*x)).exp()))as f32).collect(),
                "tanh"=>a.iter().map(|x|x.tanh()).collect(),
                "add"|"multiply"|"subtract"|"divide"=>elementwise(op,a,get(1)?,
                    &self.shapes[args[0].as_str().ok_or("E_MODEL")?],&self.shapes[args[1].as_str().ok_or("E_MODEL")?],&self.shapes[id],c)?,
                "transpose"=>{let dims=&self.shapes[args[0].as_str().ok_or("E_MODEL")?];transpose(a,dims,&permutation(n,dims.len())?,c)?}
                "reduceSum"|"reduceMean"=>{let dims=&self.shapes[args[0].as_str().ok_or("E_MODEL")?];reduce(op,a,dims,axis(n,dims.len())?,c)?}
                "softmax"=>{let dims=&self.shapes[args[0].as_str().ok_or("E_MODEL")?];softmax(a,dims,axis(n,dims.len())?,c)?}
                "gelu"=>gelu(a,gelu_approximation(n)?,c)?,
                "layerNorm"=>{
                    let dims=&self.shapes[args[0].as_str().ok_or("E_MODEL")?];
                    layer_norm(a,get(1)?,if args.len()==3{Some(get(2)?)}else{None},dims,axis(n,dims.len())?,norm_epsilon(n)?,c)?
                }
                "conv2d"=>conv2d(n,a,get(1)?,if args.len()==3{Some(get(2)?)}else{None},
                    &self.shapes[args[0].as_str().ok_or("E_MODEL")?],&self.shapes[args[1].as_str().ok_or("E_MODEL")?],c)?,
                "matmul"=>matmul(a,get(1)?,&self.shapes[args[0].as_str().ok_or("E_MODEL")?],
                    &self.shapes[args[1].as_str().ok_or("E_MODEL")?],c)?,
                "linear"=>{
                    let b=get(1)?;let wd=&self.shapes[args[1].as_str().ok_or("E_MODEL")?];let(rows,cols)=(wd[0]as usize,wd[1]as usize);
                    let batch=a.len()/cols;
                    let bias=if args.len()==3{Some(get(2)?)}else{None};
                    let mut out=Vec::with_capacity(batch*rows);
                    for x in a.chunks_exact(cols){
                        check(c)?;
                        for(i,row)in b.chunks_exact(cols).enumerate(){
                            let v=row.iter().zip(x).map(|(a,b)|(*a as f64) * (*b as f64)).sum::<f64>()+bias.map_or(0.,|b|b[i]as f64);
                            out.push(v as f32);
                        }
                    }
                    out
                }
                _=>return Err("E_CAPABILITY: graph op".into()),
            };
            if result.len()as u64!=count(&self.shapes[id])?||result.iter().any(|v|!v.is_finite()){return Err("E_MODEL: invalid graph result".into());}
            if let (Some(k),Some(cache))=(key,cache.as_deref_mut()){cache.put(k,&result);}
            accept_activation(&mut values,&mut fingerprints,&mut uses,id,args,result,&mut live,&mut peak)?;
        }
        if peak>budget.live_bytes{return Err("E_INTERNAL: liveness plan mismatch".into());}
        Ok((values,json!({"graph":self.address,"modelRevision":self.revision,"graphHash":self.digest,
            "backend":BACKEND,"device":"cpu","work":budget.work-work,"executedWork":executed,"cacheHits":hits,"cacheMisses":misses,
            "peakLiveValueBytes":peak,"retainedOutputBytes":live,"executionBudget":budget.describe(),"parameters":self.parameters.iter().map(|(k,t)|(k.clone(),t.digest.clone())).collect::<BTreeMap<_,_>>()})))
    }
}
// Direct little-endian resource stream over verified finite computed values.
// No JSON activation array, extra full tensor copy, or external file path.
struct FloatResource<'a>{values:&'a [f32],position:usize,cancel:&'a AtomicBool}
impl std::io::Read for FloatResource<'_>{
    fn read(&mut self,buf:&mut [u8])->std::io::Result<usize>{
        if self.cancel.load(Ordering::Relaxed){return Err(std::io::Error::other("E_CANCELLED: binary model result"));}
        let len=buf.len().min(self.values.len()*4-self.position);
        let mut written=0;
        while written<len{
            let bytes=self.values[self.position/4].to_le_bytes();
            let at=self.position%4;
            let n=(4-at).min(len-written);
            buf[written..written+n].copy_from_slice(&bytes[at..at+n]);
            self.position+=n;written+=n;
        }
        Ok(written)
    }
}
fn verified_float_digest(values:&[f32],c:&AtomicBool)->Result<String>{
    let mut h=Sha256::new();
    for chunk in values.chunks(16384){
        check(c)?;for v in chunk{h.update(v.to_le_bytes());}
    }
    Ok(format!("{:x}",h.finalize()))
}
/// Explicit host-authorized materialization into new immutable local tensors.
/// Reads pinned source tensors and graphs, never modifies them or opens paths.
pub(crate) fn materialize(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    use crate::persistence::Delta;
    check(c)?;s.require_root_write()?;
    if q["expected"]!=s.revision{return Err("E_CONFLICT: exact materialization revision".into());}
    if q.get("device").is_some_and(|v|v!="cpu"){return Err("E_CAPABILITY: reference CPU only".into());}
    let id=string(q,"id")?.to_owned();
    if !ident(&id)||s.manifest["objects"].get(&id).is_some(){return Err("E_COLLISION: model result identity".into());}
    let base=s.revision.clone();
    let owner=string(&s.manifest,"id")?.to_owned();
    let budget=ExecutionBudget::binary(q.get("executionBudget"))?;
    let (values,mut receipt,mut objects,outputs)={
        let env=s.env()?;
        let graph=Graph::open(&env,env.root_id(),string(q,"address")?,c)?;
        graph.extent()?.enforce(&budget)?;
        let ports=graph.descriptor["inputs"].as_object().ok_or("E_MODEL")?;
        let bindings=q["conditioning"].as_object().filter(|m|m.keys().eq(ports.keys())).ok_or("E_MODEL: binary conditioning names")?;
        // Reserve all output identities before reading or computing.
        let mut outputs=vec![];
        for(k,p)in graph.descriptor["outputs"].as_object().ok_or("E_MODEL")?{
            let name=format!("{id}.Output.{k}");
            if !ident(&name)||s.manifest["objects"].get(&name).is_some()||s.manifest["resources"].get(&name).is_some(){
                return Err("E_COLLISION: binary result identity".into());
            }
            outputs.push((k.clone(),name,string(p,"source")?.to_owned(),p.clone()));
        }
        let mut prepared=BTreeMap::new();let mut pins=serde_json::Map::new();
        for(k,p)in ports{
            check(c)?;
            let b=&bindings[k];
            if b.as_object().is_none_or(|m|m.len()!=1){return Err("E_MODEL: binary conditioning requires a tensor address".into());}
            let t=Tensor::open(&env,env.root_id(),string(b,"tensor")?)?;
            if t.interface.as_deref()!=p["interface"].as_str()||t.dims!=shape(&p["shape"])?{
                return Err("E_MODEL: binary conditioning interface or shape".into());
            }
            prepared.insert(k.clone(),t.load_limit(budget.tensor_elements,c)?);
            pins.insert(k.clone(),json!({"address":t.address,"revision":t.revision,"sha256":t.digest,"shape":t.dims,"dtype":t.dtype,"interface":t.interface}));
        }
        let (values,mut receipt)=graph.evaluate(&Value::Null,Some(prepared),None,None,&budget,c)?;
        receipt["inputs"]=Value::Object(pins);
        receipt["inputRevision"]=json!(base);
        receipt["transport"]=json!("package-tensor/f32le-v1");
        let mut objects=vec![];let mut result=serde_json::Map::new();
        for(k,name,source,p)in &outputs{
            let a=&values[source];
            let digest=verified_float_digest(a,c)?;
            let v=json!({"version":1,"resource":name,"shape":p["shape"],"dtype":"f32le","interface":p["interface"],"sha256":digest});
            objects.push(json!({"id":name,"type":"model:tensor","authority":"fixed","refs":[],"value":v}));
            result.insert(k.clone(),json!({"tensor":format!("{owner}/{name}"),"shape":p["shape"],"dtype":"f32le","interface":p["interface"],"sha256":digest,"byteLength":a.len()*4}));
        }
        receipt["outputs"]=Value::Object(result);
        (values,receipt,objects,outputs)
    };
    let record=json!({"id":id,"type":"model:result","authority":"fixed","refs":[],
        "value":{"version":1,"receipt":receipt}});
    objects.push(record);
    let mut streams=outputs.iter().map(|(_,name,source,_)|(name.as_str(),FloatResource{values:&values[source],position:0,cancel:c})).collect::<Vec<_>>();
    let resources=streams.iter_mut().map(|(name,stream)|(*name,stream as &mut dyn std::io::Read)).collect();
    check(c)?;
    let revision=s.package.commit(&s.branch,&base,"model-materialization",Delta{objects:&objects,resources,..Default::default()})?;
    s.root=revision.clone();s.switch(&revision)?;
    receipt["revision"]=json!(revision);
    receipt["result"]=json!(format!("{owner}/{id}"));
    receipt["committed"]=json!(true);
    Ok(receipt)
}

fn model_state(env:&Environment,address:&str,c:&AtomicBool)->Result<Value>{
    let o=env.resolve(env.root_id(),address)?;
    let v=&o["value"];
    if o["type"]!="model:state"||v["version"]!=1{return Err("E_MODEL: training state".into());}
    let owner=address.split_once('/').ok_or("E_SCOPE")?.0;
    let graph=Graph::open(env,owner,string(v,"graph")?,c)?;
    if v["graphHash"]!=graph.digest{return Err("E_MODEL: checkpoint graph hash mismatch".into());}
    numeric(v,"step")?;numeric(v,"seed")?;
    if !crate::schema::digest(&v["dataset"])||!crate::schema::digest(&v["experiment"]){return Err("E_MODEL: reproducibility pins".into());}
    let mut groups=BTreeSet::new();let mut seen=BTreeSet::new();
    for g in v["groups"].as_array().filter(|a|(1..=256).contains(&a.len())).ok_or("E_MODEL: parameter groups")?{
        check(c)?;let id=name(g,"name")?;
        if !groups.insert(id)||!g["trainable"].is_boolean(){return Err("E_MODEL: group identity".into());}
        let members=g["members"].as_array().filter(|a|!a.is_empty()).ok_or("E_MODEL: group members")?;
        for p in members{
            let p=p.as_str().ok_or("E_MODEL: member")?;
            if !graph.parameters.contains_key(p)||!seen.insert(p.to_owned()){return Err("E_MODEL: group overlap or unknown parameter".into());}
        }
        if let Some(state)=g.get("optimizer"){
            if g["trainable"]!=true{return Err("E_MODEL: optimizer for frozen group".into());}
            string(state,"algorithm")?;
            for (p,slots) in state["slots"].as_object().ok_or("E_MODEL: optimizer slots")?{
                if !members.contains(&json!(p)){return Err("E_MODEL: optimizer member".into());}
                for addr in slots.as_object().ok_or("E_MODEL: slot tensors")?.values(){
                    let slot=Tensor::open(env,owner,addr.as_str().ok_or("E_MODEL: slot address")?)?;
                    if slot.dims!=graph.parameters[p].dims{return Err("E_MODEL: optimizer tensor shape".into());}
                }
            }
        }
    }
    if seen.len()!=graph.parameters.len(){return Err("E_MODEL: ungrouped parameters".into());}
    Ok(json!({"state":v,"graph":graph.describe()?,"validated":true,"optimizerExecution":"host-authorized external backend; native checkpoint independently evaluates bounded reference graphs"}))
}
fn stage_value(binding:&Value,inputs:&Value,results:&BTreeMap<String,Value>)->Result<(Value,bool)>{
    if let Some(k)=binding["input"].as_str(){
        if binding.get("stage").is_some()||binding.get("output").is_some(){return Err("E_MODEL: ambiguous pipeline edge".into());}
        return Ok((inputs.get(k).ok_or("E_SCOPE: pipeline input")?.clone(),false));
    }
    let k=string(binding,"stage")?;
    let r=results.get(k).ok_or("E_SCOPE: pipeline stage dependency")?;
    if let Some(output)=binding["output"].as_str(){
        let value=r["outputs"].get(output).ok_or("E_SCOPE: model output")?.clone();return Ok((value,true));
    }
    Ok((r.get("core").ok_or("E_SCOPE: explicit model output required")?.clone(),false))
}
fn fixed(v:&Value,b:&Value)->Result<Value>{
    let scale=numeric(b,"fixedPoint")?;
    if !(1..=1_000_000_000).contains(&scale){return Err("E_MODEL: fixed point scale".into());}
    let interface=string(b,"interface")?;
    if v["interface"]!=interface||v["shape"]!=b["shape"]{return Err("E_MODEL: fixed point interface".into());}
    let a=v["values"].as_array().ok_or("E_MODEL: tensor values")?;
    let list=a.iter().map(|x|{
        let f=(x.as_f64().ok_or("E_MODEL")?*scale as f64).round();
        if !f.is_finite()||f.abs()>9_007_199_254_740_991f64{return Err("E_MODEL: fixed point overflow".into());}Ok(json!(f as i64))
    }).collect::<Result<Vec<_>>>()?;
    Ok(json!(list))
}
fn bridge(v:&Value,b:&Value)->Result<Value>{
    let divisor=numeric(b,"divisor")?;
    if !(1..=1_000_000_000).contains(&divisor){return Err("E_MODEL: tensor divisor".into());}
    let dims=shape(&b["shape"])?;let a=v.as_array().ok_or("E_MODEL: procedural vector")?;
    if count(&dims)?!=a.len()as u64{return Err("E_MODEL: procedural tensor extent".into());}
    let values=a.iter().map(|v|v.as_i64().map(|x|x as f64/divisor as f64).ok_or("E_MODEL: procedural integer feature")).collect::<std::result::Result<Vec<_>,_>>()?;
    Ok(json!({"interface":string(b,"interface")?,"shape":dims,"dtype":"f32le","values":values}))
}
fn hybrid(s:&Session,q:&Value,c:&AtomicBool)->Result<Value>{
    let env=s.env()?;
    let address=string(q,"address")?;
    let (owner,_)=address.split_once('/').ok_or("E_SCOPE")?;
    if owner!=env.root_id(){return Err("E_SCOPE: pipeline belongs to executing root".into());}
    let o=env.resolve(owner,address)?;
    let v=&o["value"];
    if o["type"]!="core:pipeline"||v["version"]!=1{return Err("E_MODEL: hybrid pipeline".into());}
    let supplied=q["inputs"].as_object().ok_or("E_MODEL: pipeline inputs")?;
    let declared=v["inputs"].as_array().filter(|a|a.len()<=64).ok_or("E_MODEL: pipeline input names")?;
    let input_names=declared.iter().map(|k|k.as_str().filter(|k|ident(k)).ok_or("E_MODEL: pipeline input name")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if input_names.len()!=declared.len()||declared.len()!=supplied.len()||input_names.iter().any(|k|!supplied.contains_key(*k)){return Err("E_MODEL: pipeline input contract".into());}
    let stages=v["stages"].as_array().filter(|a|(1..=24).contains(&a.len())).ok_or("E_LIMIT: pipeline stages")?;
    let mut results=BTreeMap::new();let mut receipts=Vec::new();let mut budget=8usize<<20;
    for stage in stages{
        check(c)?;let id=name(stage,"id")?;
        if results.contains_key(&id){return Err("E_MODEL: duplicate pipeline stage".into());}
        let model=match string(stage,"kind")?{"core"=>false,"model"=>true,_=>return Err("E_CAPABILITY: pipeline stage".into())};
        let mut args=serde_json::Map::new();
        for(k,b)in stage["bindings"].as_object().filter(|m|m.len()<=64).ok_or("E_MODEL: stage bindings")?{
            let (mut value,from_model)=stage_value(b,&q["inputs"],&results)?;
            if model&&!from_model&&b.get("stage").is_some(){value=bridge(&value,b)?;}
            if !model&&from_model{value=fixed(&value,b)?;}
            args.insert(k.to_owned(),value);
        }
        let args=Value::Object(args);
        let (result,receipt)=if model{
            let graph=Graph::open(&env,owner,string(stage,"graph")?,c)?;
            let r=graph.execute(&args,c)?;
            (json!({"outputs":r["outputs"]}),r)
        }else{
            canonical(&args)?;
            let r=env.run_with(string(stage,"entry")?,&args,0,false,c)?;
            (json!({"core":r["result"]}),r)
        };
        // Bounded inline execution; source packages never change.
        if serde_json::to_vec(&result)?.len()>2<<20{return Err("E_LIMIT: pipeline output".into());}
        budget=budget.checked_sub(serde_json::to_vec(&receipt)?.len()).ok_or("E_LIMIT: pipeline receipt budget")?;
        receipts.push(json!({"stage":id,"receipt":receipt}));results.insert(id,result);
    }
    let output=results.get(string(v,"output")?).ok_or("E_SCOPE: pipeline output")?;
    Ok(json!({"pipeline":address,"revision":s.revision,"result":output,"stages":receipts,"committed":false}))
}

// The native store owns checkpoint authority; the external numerical engine
// proposes exact parameter and optimizer bytes but cannot overwrite frozen
// tensors or commit against a stale source revision. Evaluation runs again in
// the independent reference executor before any persistent change.
fn local_editable(s:&Session,address:&str,ty:&str)->Result<Value>{
    let (owner,id)=address.split_once('/').ok_or("E_SCOPE: checkpoint address")?;
    if owner!=s.manifest["id"]{return Err("E_AUTHORITY: independent package".into());}
    let o=s.package.object(&s.revision,id)?;
    if o["type"]!=ty||o["authority"]!="editable"||o.get("schema").is_some(){
        return Err("E_AUTHORITY: checkpoint target must be an editable local typed object".into());
    }
    Ok(o)
}
fn fixed_dataset(graph:&Graph,data:&Value,c:&AtomicBool)->Result<(Vec<(Value,Vec<f64>)>,Vec<(Value,Vec<f64>)>,String)>{
    if data["version"]!=1{return Err("E_MODEL: evaluation dataset version".into());}
    let scale=numeric(data,"scale")?;
    if !(1..=1_000_000_000).contains(&scale){return Err("E_MODEL: evaluation fixed point scale".into());}
    let output=string(data,"output")?.to_owned();
    let port=graph.descriptor["outputs"].get(&output).ok_or("E_MODEL: evaluation output")?;
    let extent=count(&shape(&port["shape"])?)? as usize;
    if extent>65536{return Err("E_LIMIT: evaluation output".into());}
    let ports=graph.descriptor["inputs"].as_object().ok_or("E_MODEL: input ports")?;
    let mut keys=BTreeSet::new();
    let mut split=|key:&str|->Result<Vec<(Value,Vec<f64>)>>{
        let rows=data[key].as_array().filter(|a|(1..=64).contains(&a.len())).ok_or("E_LIMIT: evaluation split")?;
        let mut out=vec![];
        for row in rows{
            check(c)?;
            if row["conditioning"].as_object().map_or(0,|m|m.len())!=ports.len(){return Err("E_MODEL: evaluation conditioning names".into());}
            if !keys.insert(hash(canonical(&row["conditioning"])?.as_bytes())){return Err("E_EVIDENCE: duplicate or overlapping evaluation input".into());}
            let mut args=serde_json::Map::new();
            for(k,v)in ports{
                let p=&row["conditioning"][k];
                if p["interface"]!=v["interface"]||p["shape"]!=v["shape"]||p["dtype"]!=v["dtype"]{return Err("E_MODEL: evaluation conditioning interface".into());}
                let dims=shape(&v["shape"])?;
                let a=p["values"].as_array().filter(|a|a.len()as u64==count(&dims).unwrap_or(0)).ok_or("E_MODEL: evaluation input extent")?;
                let x=a.iter().map(|n|n.as_i64().map(|n|n as f64/scale as f64).ok_or("E_MODEL: evaluation fixed point input")).collect::<std::result::Result<Vec<_>,_>>()?;
                args.insert(k.clone(),json!({"interface":v["interface"],"shape":dims,"dtype":v["dtype"],"values":x}));
            }
            let target=row["target"].as_array().filter(|a|a.len()==extent).ok_or("E_MODEL: evaluation target extent")?;
            let y=target.iter().map(|n|n.as_i64().map(|n|n as f64/scale as f64).ok_or("E_MODEL: evaluation fixed point target")).collect::<std::result::Result<Vec<_>,_>>()?;
            out.push((Value::Object(args),y));
        }
        Ok(out)
    };
    let train=split("train")?;
    let holdout=split("holdout")?;
    Ok((train,holdout,output))
}
fn loss(graph:&Graph,params:&BTreeMap<String,Vec<f32>>,rows:&[(Value,Vec<f64>)],output:&str,budget:&mut u64,c:&AtomicBool)->Result<i64>{
    let mut total=0f64;let mut n=0usize;
    for(args,target)in rows{
        check(c)?;
        let r=graph.execute_with(args,Some(params),c)?;
        *budget=budget.checked_sub(r["work"].as_u64().ok_or("E_MODEL: evaluation work")?).ok_or("E_LIMIT: aggregate evaluation work")?;
        let a=r["outputs"][output]["values"].as_array().ok_or("E_MODEL: evaluation output")?;
        if a.len()!=target.len(){return Err("E_MODEL: evaluation target".into());}
        for(v,t)in a.iter().zip(target){
            let err=v.as_f64().ok_or("E_MODEL: finite evaluation value")?-t;
            total+=err*err;n+=1;
        }
    }
    let micros=(total/n as f64*1_000_000.).round();
    if !micros.is_finite()||micros<0.||micros>9_007_199_254_740_991f64{return Err("E_LIMIT: evaluation loss".into());}
    Ok(micros as i64)
}
struct Staged {
    object:Value,name:String,file:tempfile::NamedTempFile,values:Vec<f32>,
}
fn stage_tensor(s:&Session,env:&Environment,address:&str,q:&Value,resource:&str,c:&AtomicBool)->Result<Staged>{
    use std::io::{Read,Write,Seek};
    let mut object=local_editable(s,address,"model:tensor")?;
    let t=Tensor::open(env,env.root_id(),address)?;
    // The portable training profile uses FP32 master parameters and slots.
    // Quantized and reduced-precision weights may remain frozen.
    if t.dtype!="f32le"||t.n>EXEC_ELEMENTS as u64{return Err("E_CAPABILITY: trainable master tensor must be bounded FP32".into());}
    let path=std::path::Path::new(string(q,"path")?);
    if !std::fs::metadata(path)?.is_file(){return Err("E_IO: tensor update file".into());}
    let mut source=std::fs::File::open(path)?;
    if !source.metadata()?.is_file()||source.metadata()?.len()!=t.bytes{return Err("E_MODEL: update byte extent".into());}
    let claimed=string(q,"sha256")?;
    if !crate::schema::digest(&q["sha256"]){return Err("E_MODEL: update digest".into());}
    let mut file=tempfile::NamedTempFile::new()?;let mut digest=Sha256::new();
    let mut values=Vec::with_capacity(t.n as usize);let mut left=t.bytes;
    let mut buffer=vec![0u8;1<<20];
    while left>0{
        check(c)?;
        let n=left.min(buffer.len()as u64)as usize;let raw=&mut buffer[..n];
        source.read_exact(raw)?;digest.update(&*raw);file.write_all(raw)?;
        for v in raw.chunks_exact(4){
            let x=f32::from_le_bytes(v.try_into()?);
            if !x.is_finite(){return Err("E_MODEL: nonfinite checkpoint tensor".into());}
            values.push(x);
        }
        left-=n as u64;
    }
    if source.read(&mut [0u8;1])?!=0||format!("{:x}",digest.finalize())!=claimed{return Err("E_INTEGRITY: proposed tensor bytes".into());}
    file.as_file_mut().seek(std::io::SeekFrom::Start(0))?;
    object["value"]["resource"]=json!(resource);object["value"]["offset"]=json!(0);object["value"]["sha256"]=json!(claimed);
    Ok(Staged{object,name:resource.to_owned(),file,values})
}
pub(crate) fn checkpoint(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    use crate::persistence::Delta;
    check(c)?;s.require_root_write()?;
    if s.branch!="main"||q["expected"]!=s.revision||s.manifest["profile"]!="model"{return Err("E_CONFLICT: exact writable model head required".into());}
    let address=string(q,"address")?;
    let mut state=local_editable(s,address,"model:state")?;
    let original=state["value"].clone();
    let steps=numeric(q,"steps")?;
    if !(1..=10000).contains(&steps){return Err("E_LIMIT: training steps".into());}
    let group=string(q,"group")?;
    let group_idx=original["groups"].as_array().ok_or("E_MODEL: groups")?.iter().position(|g|g["name"]==group&&g["trainable"]==true).ok_or("E_AUTHORITY: selected group is not trainable")?;
    let group_desc=&original["groups"][group_idx];
    if !crate::schema::digest(&original["dataset"])||hash(canonical(&q["dataset"])?.as_bytes())!=original["dataset"]{return Err("E_EVIDENCE: dataset pin".into());}
    let evidence=&q["evidence"];
    if evidence["experiment"]!=original["experiment"]||evidence["seed"]!=original["seed"]||evidence["backend"].as_str().is_none_or(|v|v.is_empty()||v.len()>120){
        return Err("E_EVIDENCE: external training receipt".into());
    }
    if canonical(evidence)?.len()>65536{return Err("E_LIMIT: training receipt".into());}
    let base=s.revision.clone();
    let tag=hash(canonical(&json!([base,address,group,steps]))?.as_bytes());
    let mut staged=vec![];
    let mut bindings=BTreeMap::<String,String>::new();
    let mut slots=BTreeMap::<(String,String),String>::new();
    let report={
        let env=s.env()?;
        model_state(&env,address,c)?;
        let graph=Graph::open(&env,env.root_id(),string(&original,"graph")?,c)?;
        // Aliases could otherwise mutate a frozen group through a trainable name.
        let mut used=BTreeSet::new();
        for t in graph.parameters.values(){if !used.insert(t.address.clone()){return Err("E_AUTHORITY: aliased graph parameters require explicit reconstruction".into());}}
        for g in original["groups"].as_array().ok_or("E_MODEL")?{
            if let Some(all)=g["optimizer"]["slots"].as_object(){
                for (p,ss) in all{
                    for (slot,a) in ss.as_object().ok_or("E_MODEL: optimizer slot map")?{
                        let addr=a.as_str().ok_or("E_MODEL: slot address")?.to_owned();
                        if !used.insert(addr.clone()){return Err("E_AUTHORITY: aliased optimizer state".into());}
                        if g["name"]==group{slots.insert((p.clone(),slot.clone()),addr);}
                    }
                }
            }
        }
        for p in group_desc["members"].as_array().ok_or("E_MODEL: group members")?{
            let p=p.as_str().ok_or("E_MODEL: member")?;
            let t=graph.parameters.get(p).ok_or("E_MODEL: parameter")?;
            bindings.insert(p.to_owned(),t.address.clone());
        }
        let updates=q["updates"].as_array().filter(|a|a.len()==bindings.len()).ok_or("E_MODEL: complete selected group update required")?;
        let slot_updates=q["slots"].as_array().filter(|a|a.len()==slots.len()).ok_or("E_MODEL: complete selected optimizer update required")?;
        let mut previous=BTreeMap::new();let mut total=0u64;
        for(k,t)in &graph.parameters{
            total=total.checked_add(t.n).filter(|n|*n<=EXEC_ELEMENTS as u64).ok_or("E_LIMIT: reference checkpoint parameters")?;
            previous.insert(k.clone(),t.load(c)?);
        }
        let mut candidate=previous.clone();let mut seen=BTreeSet::new();
        for upd in updates{
            let p=string(upd,"parameter")?;
            if !seen.insert(p.to_owned()){return Err("E_MODEL: repeated update".into());}
            let target=bindings.get(p).ok_or("E_AUTHORITY: parameter outside selected group")?;
            let item=stage_tensor(s,&env,target,upd,&format!("Tensor.{tag}.{}",staged.len()),c)?;
            candidate.insert(p.to_owned(),item.values.clone());staged.push(item);
        }
        let mut seen_slots=BTreeSet::new();
        for upd in slot_updates{
            let key=(string(upd,"parameter")?.to_owned(),string(upd,"slot")?.to_owned());
            if !seen_slots.insert(key.clone()){return Err("E_MODEL: repeated slot".into());}
            let target=slots.get(&key).ok_or("E_AUTHORITY: optimizer outside selected group")?;
            let item=stage_tensor(s,&env,target,upd,&format!("Tensor.{tag}.{}",staged.len()),c)?;
            total=total.checked_add(item.values.len()as u64).filter(|n|*n<=2*EXEC_ELEMENTS as u64).ok_or("E_LIMIT: checkpoint optimizer state")?;
            staged.push(item);
        }
        let (train,holdout,output)=fixed_dataset(&graph,&q["dataset"],c)?;
        let mut budget=4*WORK;
        let before=loss(&graph,&previous,&train,&output,&mut budget,c)?;
        let after=loss(&graph,&candidate,&train,&output,&mut budget,c)?;
        let old_holdout=loss(&graph,&previous,&holdout,&output,&mut budget,c)?;
        let new_holdout=loss(&graph,&candidate,&holdout,&output,&mut budget,c)?;
        if after>=before||new_holdout>old_holdout{
            return Err(format!("E_EVIDENCE: checkpoint rejected; training {before}->{after}, holdout {old_holdout}->{new_holdout}").into());
        }
        json!({"evaluator":BACKEND,"loss":"mean squared error, millionths","trainBefore":before,"trainAfter":after,
            "holdoutBefore":old_holdout,"holdoutAfter":new_holdout,"trainRows":train.len(),"holdoutRows":holdout.len(),
            "graphHash":graph.digest,"dataset":original["dataset"],"experiment":original["experiment"],"backendEvidence":evidence})
    };
    let step=numeric(&original,"step")?.checked_add(steps).filter(|v|*v<=9_007_199_254_740_991).ok_or("E_LIMIT: checkpoint step")?;
    let group_step=group_desc.get("step").map_or(Some(0),Value::as_u64).ok_or("E_MODEL: group step")?.checked_add(steps).filter(|v|*v<=9_007_199_254_740_991).ok_or("E_LIMIT: checkpoint group step")?;
    let receipt_id=format!("Checkpoint.{tag}");
    state["value"]["step"]=json!(step);
    state["value"]["groups"][group_idx]["step"]=json!(group_step);
    state["value"]["lastCheckpoint"]=json!(format!("{}/{}",s.manifest["id"].as_str().ok_or("E_MODEL")?,receipt_id));
    let mut objects=staged.iter().map(|x|x.object.clone()).collect::<Vec<_>>();
    objects.push(state);
    objects.push(json!({"id":receipt_id,"type":"model:checkpoint","authority":"fixed","refs":[],"value":{
        "version":1,"from":base,"state":address,"group":group,"steps":steps,"step":step,"evaluation":report,
        "tensors":staged.iter().map(|x|json!({"id":x.object["id"],"sha256":x.object["value"]["sha256"]})).collect::<Vec<_>>()}}));
    check(c)?;
    // Files are private verified staging copies. The native SQLite transaction
    // appends immutable chunks, updates descriptors, and advances the same CAS.
    let resources=staged.iter_mut().map(|x|(x.name.as_str(),x.file.as_file_mut() as &mut dyn std::io::Read)).collect();
    let revision=s.package.commit("main",&base,"model-checkpoint",Delta{objects:&objects,resources,..Default::default()})?;
    s.root=revision.clone();s.switch(&revision)?;
    Ok(json!({"revision":revision,"parent":base,"checkpoint":receipt_id,"step":step,"groupStep":group_step,"evaluation":report,"committed":true}))
}


fn port_contract(v:&Value)->Value{json!({"interface":v["interface"],"shape":v["shape"],"dtype":v["dtype"]})}
fn public_contract(d:&Value)->Result<Value>{
    let ports=|k:&str|->Result<Value>{
        let mut result=serde_json::Map::new();
        for (name,p) in d[k].as_object().ok_or("E_MODEL: graph ports")?{result.insert(name.clone(),port_contract(p));}
        Ok(Value::Object(result))
    };
    Ok(json!({"inputs":ports("inputs")?,"outputs":ports("outputs")?}))
}
fn provenance(g:&Graph)->Value{json!({"address":g.address,"revision":g.revision,"graphHash":g.digest})}
fn compose_graph(left:&Graph,right:&Graph,connections:&Value,keep_left:bool)->Result<Value>{
    let l=&left.descriptor;let r=&right.descriptor;
    let connections=connections.as_object().filter(|m|!m.is_empty()&&m.len()<=64).ok_or("E_MODEL: composition connections")?;
    let mut inputs=serde_json::Map::new();let mut params=serde_json::Map::new();let mut nodes=vec![];let mut outputs=serde_json::Map::new();
    let mut lm=BTreeMap::new();let mut rm=BTreeMap::new();
    for(k,v)in l["inputs"].as_object().ok_or("E_MODEL")?{let name=format!("L.{k}");inputs.insert(name.clone(),v.clone());lm.insert(k.clone(),name);}
    for(k,v)in r["inputs"].as_object().ok_or("E_MODEL")?{
        if let Some(output)=connections.get(k){
            let p=l["outputs"].get(output.as_str().ok_or("E_MODEL: composition output")?).ok_or("E_MODEL: composition output")?;
            if port_contract(p)!=port_contract(v){return Err("E_MODEL: incompatible semantic conditioning ports".into());}
        }else{let name=format!("R.{k}");inputs.insert(name.clone(),v.clone());rm.insert(k.clone(),name);}
    }
    if connections.keys().any(|k|r["inputs"].get(k).is_none()){return Err("E_MODEL: unknown destination port".into());}
    fn append(d:&Value,prefix:&str,map:&mut BTreeMap<String,String>,params:&mut serde_json::Map<String,Value>,nodes:&mut Vec<Value>)->Result<()>{
        for(k,v)in d["parameters"].as_object().ok_or("E_MODEL")?{
            let name=format!("{prefix}.{k}");params.insert(name.clone(),v.clone());map.insert(k.clone(),name);
        }
        for n in d["nodes"].as_array().ok_or("E_MODEL")?{
            let mut next=n.clone();let id=string(n,"id")?;let name=format!("{prefix}.{id}");
            next["id"]=json!(name);
            for input in next["inputs"].as_array_mut().ok_or("E_MODEL")?{
                let mapped=map.get(input.as_str().ok_or("E_MODEL")?).ok_or("E_MODEL: composition graph edge")?.clone();
                *input=json!(mapped);
            }
            nodes.push(next);map.insert(id.to_owned(),name);
        }
        Ok(())
    }
    append(l,"L",&mut lm,&mut params,&mut nodes)?;
    for (input,output) in connections{
        let p=&l["outputs"][output.as_str().ok_or("E_MODEL")?];
        rm.insert(input.clone(),lm.get(string(p,"source")?).ok_or("E_MODEL: composition source")?.clone());
    }
    append(r,"R",&mut rm,&mut params,&mut nodes)?;
    for (d,prefix,map) in [(l,"L",&lm),(r,"R",&rm)]{
        if prefix=="L"&&!keep_left{continue;}
        for(k,v)in d["outputs"].as_object().ok_or("E_MODEL")?{
            let mut port=v.clone();port["source"]=json!(map.get(string(v,"source")?).ok_or("E_MODEL: composition output source")?);
            outputs.insert(format!("{prefix}.{k}"),port);
        }
    }
    Ok(json!({"version":1,"backend":BACKEND,"inputs":inputs,"parameters":params,"nodes":nodes,"outputs":outputs,
        "provenance":{"kind":"typed-composition","sources":[provenance(left),provenance(right)],"connections":connections}}))
}
fn check_reconstruction(g:&Graph,q:&Value,c:&AtomicBool)->Result<Value>{
    let checks=q["checks"].as_array().filter(|a|(1..=16).contains(&a.len())).ok_or("E_EVIDENCE: explicit graph checks required")?;
    let mut work=2*WORK;let mut results=vec![];
    for (i,row)in checks.iter().enumerate(){
        check(c)?;let tol=numeric(row,"toleranceMicros")?;
        if tol>1_000_000{return Err("E_EVIDENCE: tolerance too large".into());}
        let r=g.execute(&row["conditioning"],c)?;
        work=work.checked_sub(r["work"].as_u64().ok_or("E_MODEL")?).ok_or("E_LIMIT: graph verification work")?;
        let expected=row["expected"].as_object().ok_or("E_EVIDENCE: expected outputs")?;
        let actual=r["outputs"].as_object().ok_or("E_MODEL")?;
        if expected.len()!=actual.len(){return Err("E_EVIDENCE: every output must be checked".into());}
        let mut max_error=0f64;
        for (k,v)in actual{
            let observed=v["values"].as_array().ok_or("E_MODEL")?;
            let wanted=expected.get(k).and_then(Value::as_array).filter(|a|a.len()==observed.len()).ok_or("E_EVIDENCE: output extent")?;
            for(a,b)in observed.iter().zip(wanted){
                let error=(a.as_f64().ok_or("E_MODEL")?-b.as_f64().filter(|x|x.is_finite()).ok_or("E_EVIDENCE: finite expected result")?).abs();
                max_error=max_error.max(error);
                if error>tol as f64/1_000_000.{return Err(format!("E_EVIDENCE: graph check {} failed for {k}",i+1).into());}
            }
        }
        // Keep a hash of the explicit numeric test without embedding JSON floats in canonical storage.
        results.push(json!({"case":i+1,"checkHash":hash(&serde_json::to_vec(row)?),"maxErrorMicros":(max_error*1_000_000.).ceil()as u64}));
    }
    Ok(json!({"cases":results,"work":2*WORK-work,"backend":BACKEND}))
}
pub(crate) fn reconstruct(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;s.require_root_write()?;
    if q["expected"]!=s.revision||s.branch!="main"{return Err("E_CONFLICT: exact writable reconstruction head".into());}
    let id=string(q,"id")?.to_owned();
    if !ident(&id)||s.manifest["objects"].get(&id).is_some(){return Err("E_COLLISION: graph identity".into());}
    let owner=string(&s.manifest,"id")?.to_owned();let address=format!("{owner}/{id}");
    let base=s.revision.clone();
    let (obj,receipt)={
        let env=s.env()?;
        let value=if q["method"]=="modelCompose"{
            let left=Graph::open(&env,&owner,string(q,"left")?,c)?;
            let right=Graph::open(&env,&owner,string(q,"right")?,c)?;
            compose_graph(&left,&right,&q["connections"],q["keepLeftOutputs"]==true)?
        }else{
            let source=Graph::open(&env,&owner,string(q,"source")?,c)?;
            let mut v=source.descriptor.clone();
            if let Some(replacements)=q.get("replaceParameters"){
                for(k,a)in replacements.as_object().ok_or("E_MODEL: parameter replacements")?{
                    if v["parameters"].get(k).is_none(){return Err("E_MODEL: unknown parameter replacement".into());}
                    v["parameters"][k]=json!(a.as_str().ok_or("E_MODEL: replacement address")?);
                }
            }
            if let Some(replace)=q.get("graph"){
                for(k,value)in replace.as_object().ok_or("E_MODEL: reconstruction graph")?{
                    if !matches!(k.as_str(),"inputs"|"outputs"|"parameters"|"nodes"){return Err("E_AUTHORITY: immutable graph profile".into());}
                    v[k]=value.clone();
                }
            }
            if q["allowInterfaceChange"]!=true&&public_contract(&v)?!=public_contract(&source.descriptor)?{
                return Err("E_MODEL: reconstruction changes the public conditioning contract".into());
            }
            v["provenance"]=json!({"kind":"reconstruction","sources":[provenance(&source)]});
            v
        };
        let o=json!({"id":id,"type":"model:graph","authority":"fixed","refs":[],"value":value});
        let g=Graph::checked(&env,&owner,&address,&base,o.clone(),c)?;
        let verification=check_reconstruction(&g,q,c)?;
        let receipt=json!({"graph":g.describe()?,"verification":verification,"sourceRevision":base});
        (o,receipt)
    };
    if q["previewOnly"]==true{return Ok(json!({"committed":false,"candidate":obj,"receipt":receipt}));}
    let report_id=format!("GraphCheck.{}",hash(canonical(&json!([base,obj,receipt["verification"]]))?.as_bytes()));
    let record=json!({"id":report_id,"type":"model:validation","authority":"fixed","refs":[],"value":{
        "graph":address,"from":base,"graphHash":receipt["graph"]["graphHash"],"verification":receipt["verification"]}});
    check(c)?;
    let revision=s.package.revise("main",&base,&[obj,record],"model-reconstruction")?;
    s.root=revision.clone();s.switch(&revision)?;
    Ok(json!({"committed":true,"revision":revision,"validation":report_id,"receipt":receipt}))
}

pub(crate) fn request(s:&mut Session,q:&Value,c:&AtomicBool)->Result<Value>{
    check(c)?;
    if q.get("device").is_some_and(|v|v!="cpu"){return Err("E_CAPABILITY: device unavailable for reference backend".into());}
    if q["method"]=="hybridRun"{return hybrid(s,q,c);}
    if q["method"]=="modelCacheStats"{return Ok(s.model_cache.stats());}
    if q["method"]=="modelCacheClear"{s.model_cache=ActivationCache::default();return Ok(s.model_cache.stats());}
    if q["method"]=="modelRunCached"{
        let env=Environment::at(&s.package,&s.dependencies,&s.revision)?;
        let graph=Graph::open(&env,env.root_id(),string(q,"address")?,c)?;
        return graph.execute_cached(&q["conditioning"],None,Some(&mut s.model_cache),c);
    }
    let env=s.env()?;let address=string(q,"address")?;
    match string(q,"method")?{
        "tensorDescribe"=>Ok(Tensor::open(&env,env.root_id(),address)?.describe()),
        "tensorVerify"=>{
            let t=Tensor::open(&env,env.root_id(),address)?;t.verify(c)?;let mut r=t.describe();r["wholeTensorDigestVerified"]=json!(true);Ok(r)
        }
        "tensorExport"=>{
            let t=Tensor::open(&env,env.root_id(),address)?;
            if q["expected"]!=t.revision||q["sha256"]!=t.digest{return Err("E_CONFLICT: tensor export pin".into());}
            if numeric(q,"maxBytes")?<t.bytes{return Err("E_LIMIT: authorized tensor export bytes".into());}
            t.export(std::path::Path::new(string(q,"path")?),c)
        }
        "tensorRead"=>{
            // Bounded SDK response; bulk native consumers use verified resource ranges.
            let t=Tensor::open(&env,env.root_id(),address)?;
            let start=numeric(q,"start")?;let end=numeric(q,"end")?;
            if end.checked_sub(start).is_none_or(|n|n>65536){return Err("E_LIMIT: inline tensor range".into());}
            let data=t.span(start,end)?;
            let hex=data.iter().map(|b|format!("{b:02x}")).collect::<String>();
            Ok(json!({"tensor":t.describe(),"start":start,"end":end,"encoding":"hex","bytes":hex}))
        }
        "modelGraph"=>{
            let graph=Graph::open(&env,env.root_id(),address,c)?;
            let mut description=graph.describe()?;
            if let Some(v)=q.get("executionBudget"){
                description["requestedBinaryExecution"]=graph.extent()?.plan(&ExecutionBudget::binary(Some(v))?);
            }
            Ok(description)
        },
        "modelRun"=>Graph::open(&env,env.root_id(),address,c)?.execute(&q["conditioning"],c),
        "modelState"=>model_state(&env,address,c),
        _=>Err("E_CAPABILITY: model request".into()),
    }
}
