//! Re-evaluate the exact replaced pointwise law on the current input
//! produced by each approved example. This regularizes a local function,
//! never claims to reconstruct the old model's full behavior. The reference
//! is a detached target. The normal task objective remains active.
use super::*;
use crate::owned_training::ordered::Stream;

impl Parameters<'_>{
    #[allow(clippy::too_many_arguments)]
    pub(super) fn match_response(&self,spec:&Value,nodes:&[Value],values:&mut Records,gradients:&mut Records,
        locals:&Rows,catalog:&Rows,source:&dyn ParameterSource,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let id=field(spec,"id")?;
        let depth=count(spec,"depth")?;
        let old=field(spec,"matchResponse")?;
        if !matches!(old,"silu"|"tanh"|"relu"|"softplus"|"sigmoid"){return Err("E_MODEL: unsupported local response law".into())}
        // Node ordinals can change during expansion. The insertion's
        // parameter identities survive renaming and are never reused.
        let first=format!("parameter/evolution.{id}.0.norm");
        let last=format!("parameter/evolution.{id}.{}.down",depth-1);
        let mut start=None;let mut finish=None;
        for node in nodes{
            b.charge(1,c)?;
            if node["op"]=="rms_norm"&&node["inputs"][1].as_str()==Some(first.as_str()){
                if start.replace(node["inputs"][0].as_str().ok_or("E_MODEL: transfer input")?).is_some(){
                    return Err("E_INTEGRITY: ambiguous response input".into())
                }
            }
            if node["op"]=="linear"&&node["inputs"][1].as_str()==Some(last.as_str()){
                if finish.replace(field(node,"id")?).is_some(){return Err("E_INTEGRITY: ambiguous response output".into())}
            }
        }
        let input=start.ok_or("E_MODEL: missing response input")?;
        let output=finish.ok_or("E_MODEL: missing replacement projection")?;
        let shape=self.edge_shape(input,values,locals)?;
        if self.edge_shape(output,values,locals)?!=shape||!(2..=3).contains(&shape.len()){
            return Err("E_INCOMPATIBLE: activation response contracts differ".into())
        }
        self.prepare_paged(&[input,output],values,locals,catalog,source,b,c)?;
        let x=self.paged_record(input,values,locals)?;
        let y=self.paged_record(output,values,locals)?;
        let len=extent(&shape)?;
        if len==0{return Err("E_SHAPE: empty response transfer".into())}
        let weight=0.1/len as f64;
        let mut loss=0.0;
        let gradient=b.with_live_scope(|b|{
            let mut input=Stream::open(self.store,x,&shape,"f32le",b,c)?;
            let mut actual=Stream::open(self.store,y,&shape,"f32le",b,c)?;
            let mut prior=gradients.get(output).map(|record|
                Stream::open(self.store,record,&shape,"f64le",b,c)).transpose()?;
            let result=self.store.write_f64_blocks(&shape,&mut |offset,n,b,c|{
                b.reserve(bytes(n,40)?.checked_add(1<<17).ok_or("E_LIMIT: response block")?)?;
                b.charge(bytes(n,40)?,c)?;
                let xs=input.take32(offset,n,b,c)?;
                let ys=actual.take32(offset,n,b,c)?;
                let mut g=if let Some(prior)=&mut prior{
                    prior.take64(offset,n,b,c)?
                }else{vec![0.0;n]};
                for i in 0..n{
                    if i%4096==0{b.charge(1,c)?;}
                    let value=xs[i]as f64;
                    let predicted=match old{
                        "silu"=>value/(1.0+libm::exp(-value)),
                        "tanh"=>libm::tanh(value),
                        "relu"=>value.max(0.0),
                        "softplus"=>if value>20.0{value}else{libm::log1p(libm::exp(value))},
                        "sigmoid"=>1.0/(1.0+libm::exp(-value)),
                        _=>return Err("E_MODEL: unknown local teacher".into()),
                    };
                    // The retired operator's public edge was f32.
                    let difference=ys[i]as f64-(predicted as f32)as f64;
                    loss+=weight*difference*difference;
                    g[i]+=2.0*weight*difference;
                }
                Ok(g)
            },b,c)?;
            input.finish()?;actual.finish()?;
            if let Some(prior)=prior{prior.finish()?;}
            Ok(result)
        })?;
        put(gradients,output.to_owned(),gradient,b)?;
        Ok(loss)
    }
}
