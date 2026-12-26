//! Independent held-out acoustic measurement of actual signed mono PCM.
//! Fixed basis is recovered from the admitted graph constants. This is
//! waveform structure evidence, not pronunciation, identity or quality.
use super::*;
const SCALE:f64=1_048_576.;
fn magnitude(power:f64)->f64{libm::log(1.+32.*libm::sqrt(power+1e-8))}
fn check(value:&Value,shape:&[usize],expected:&[f64],b:&mut Budget<'_>)->Result<()>{
    if value["shape"]!=json!(shape)||value["dtype"]!="f32le"{
        return Err("E_EVIDENCE: exact spectral observation tensor shape".into());
    }
    let rows=value["values"].as_array().filter(|v|v.len()==expected.len()).ok_or("E_EVIDENCE: actual spectral observation extent")?;
    for (row,wanted) in rows.iter().zip(expected){
        b.charge(16,0)?;
        let got=row.as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: spectral target")?;
        if (got-wanted).abs()>1e-5*(1.+wanted.abs()){return Err("E_EVIDENCE: spectral target differs from independently measured actual PCM".into());}
    }Ok(())
}
fn pcm(value:&Value)->Result<Vec<f64>>{
    if value["shape"]!=json!([1,1,4096])||value["dtype"]!="f32le"{return Err("E_SHAPE: exact observed mono Voice PCM".into())}
    value["values"].as_array().filter(|a|a.len()==4096).ok_or("E_EVIDENCE: actual observed PCM")?.iter()
        .map(|r|r.as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).map(|v|v as f32 as f64).ok_or_else(||"E_EVIDENCE: actual signed-unit PCM".into())).collect()
}
pub(super) fn verify(request:&Value,rows:&[Value],b:&mut Budget<'_>)->Result<()>{
    if !super::refinement::spectral_voice_component(request){return Ok(())}
    let graph=&request["proposal"]["architecture"]["programs"]["voice.waveform-continuation"];
    let nodes=graph["nodes"].as_array().ok_or("E_MODEL: admitted studio spectral graph")?;
    let mut bases=Vec::new();
    for (window,expected_count) in [(64usize,10usize),(256,16),(1024,20)]{
        let constants=nodes.iter().filter(|n|n["op"]=="constant"&&n["shape"]==json!([2*expected_count,1,window]))
            .collect::<Vec<_>>();
        let [basis]=constants.as_slice()else{return Err("E_MODEL: one exact studio spectral basis per clock".into())};
        let count=basis["shape"][0].as_u64().filter(|v|*v>0&&*v%2==0).ok_or("E_MODEL: spectral quadrature count")? as usize/2;
        let values=basis["attrs"]["values"].as_array().filter(|a|a.len()==2*count*window).ok_or("E_MODEL: spectral basis extent")?;
        let coefficients=values.iter().map(|v|v.as_i64().filter(|n|n.abs()<=1<<20).map(|n|n as f64/SCALE).ok_or("E_MODEL: exact Q20 spectral coefficient")).collect::<std::result::Result<Vec<_>,_>>()?;
        bases.push((window,count,coefficients));
    }
    for row in rows{
        for (prefix,field) in [("prefix","media"),("future","future")]{
            let data=pcm(&row["fields"][field])?;
            for(window,count,coeff)in &bases{
                let hop=window/2;let frames=(data.len()-window)/hop+1;
                let mut expected=Vec::with_capacity(count*frames);
                for k in 0..*count{for frame in 0..frames{
                    b.charge(*window as u64*8,0)?;
                    let start=frame*hop;let(mut re,mut im)=(0.,0.);
                    for i in 0..*window{
                        let x=data[start+i];re+=x*coeff[k*window+i];im+=x*coeff[(k+count)*window+i];
                    }
                    expected.push(magnitude(re*re+im*im));
                }}
                check(&row["fields"][format!("{prefix}Spectrum{window}Target")],&[1,*count,frames],&expected,b)?;
            }
            let delta=data.windows(2).map(|v|(v[1]as f32-v[0]as f32)as f64).collect::<Vec<_>>();
            for(kind,samples)in [("Energy",&data),("Articulation",&delta)]{
                let mut expected=Vec::with_capacity(64);
                for bin in 0..64{
                    let a=bin*samples.len()/64;let z=((bin+1)*samples.len()).div_ceil(64);
                    b.charge((z-a)as u64*4,0)?;
                    expected.push(magnitude(samples[a..z].iter().map(|v|v*v).sum::<f64>()/(z-a)as f64));
                }
                check(&row["fields"][format!("{prefix}{kind}Target")],&[1,64,1],&expected,b)?;
            }
        }
    }Ok(())
}
