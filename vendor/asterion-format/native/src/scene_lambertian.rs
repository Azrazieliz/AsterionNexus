//! Passive local RGB reflectance shared by primary and secondary posed rays.
use super::V3;
use crate::Result;
use serde_json::Value;
use std::sync::Arc;
const MAX_DEGREE:usize=12;
const MAX_CONTROLS:usize=(MAX_DEGREE+1)*(MAX_DEGREE+2)/2;
type Point=[f64;3];
#[derive(Clone,Debug)]
pub(super) enum Law{Constant(V3),Triangular{degree:usize,controls:Arc<[Point]>}}
impl Law{
    pub(super) fn read(value:&Value)->Result<Self>{
        let rgb=|entry:&Value|->Result<V3>{
            let value=super::vector3(entry)?;
            if value.iter().any(|v|!(0. ..=1.).contains(v)){return Err("E_SCOPE: actual passive linear RGB reflectance".into());}
            Ok(value)
        };
        match value["schema"].as_str(){
            Some("asterion.native-lambertian-reflectance/1") if value.as_object().is_some_and(|v|v.len()==2)=>
                Ok(Self::Constant(rgb(&value["linearRGB"])?)),
            Some("asterion.native-triangular-bernstein-diffuse/1") if value.as_object().is_some_and(|v|v.len()==3)=>{
                let degree=usize::try_from(value["degree"].as_u64().filter(|v|(1..=MAX_DEGREE as u64).contains(v))
                    .ok_or("E_SCOPE: actual native bounded triangular diffuse degree")?)?;
                let count=(degree+1)*(degree+2)/2;
                let rows=value["controlsLinearRGB"].as_array().filter(|v|v.len()==count)
                    .ok_or("E_BINDING: complete actual triangular diffuse coefficient inventory")?;
                let mut controls=Vec::new();controls.try_reserve_exact(count)?;
                for entry in rows{
                    let x=entry.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: exact native linear RGB chart coefficient")?;
                    let channel=|v:&Value|->Result<f64>{
                        v.as_f64().filter(|x|x.is_finite()&&(0. ..=1.).contains(x))
                            .ok_or_else(||"E_SCOPE: passive native chart control gamut".into())
                    };
                    controls.push([channel(&x[0])?,channel(&x[1])?,channel(&x[2])?]);
                }
                Ok(Self::Triangular{degree,controls:Arc::from(controls)})
            },
            _=>Err("E_SCOPE: actual signed native Lambertian reflectance law".into()),
        }
    }
    pub(super) fn retained_bytes(&self)->u64{
        match self{Self::Constant(_)=>0,Self::Triangular{controls,..}=>64+24*controls.len()as u64}
    }
    pub(super) fn sample_work(&self)->u64{
        match self{Self::Constant(_)=>8,Self::Triangular{degree,..}=>{
            let n=*degree as u64;
            96+(n+1)*(n+2)*6+n*(n+1)*(n+2)*6
        }}
    }
    pub(super) fn sample(&self,weights:Point)->Result<V3>{
        let Self::Triangular{degree,controls}=self else{
            return match self{Self::Constant(value)=>Ok(*value),_=>unreachable!()};
        };
        if weights.iter().any(|v|!v.is_finite()||*v< -4e-6||*v>1.+4e-6){
            return Err("E_BINDING: actual original triangle barycentrics for native reflectance".into());
        }
        // The camera's existing raster edge tolerance can enclose a sample
        // infinitesimally outside the original triangle. Clamp only that
        // floating-point envelope, never substitute neighboring controls.
        let weights=weights.map(|v|v.clamp(0.,1.));
        let sum=weights.iter().sum::<f64>();
        if sum<=0.||!(1.-1e-5..=1.+1e-5).contains(&sum){return Err("E_BINDING: normalized actual Lambertian chart position".into());}
        let weights=weights.map(|v|v/sum);
        let index=|n:usize,i:usize,j:usize|i*(n+1)-i*i.saturating_sub(1)/2+j;
        let mut current=[[0.;3];MAX_CONTROLS];let mut next=[[0.;3];MAX_CONTROLS];
        current[..controls.len()].copy_from_slice(controls);
        for n in (1..=*degree).rev(){
            for i in 0..n{for j in 0..n-i{
                let where_=[index(n,i+1,j),index(n,i,j+1),index(n,i,j)];
                next[index(n-1,i,j)]=std::array::from_fn(|k|(0..3).map(|a|weights[a]*current[where_[a]][k]).sum());
            }}
            let count=n*(n+1)/2;
            current[..count].copy_from_slice(&next[..count]);
        }
        Ok(current[0].map(|v|v.clamp(0.,1.)as f32))
    }
    pub(super) fn is_chart(&self)->bool{matches!(self,Self::Triangular{..})}
}

#[cfg(test)]
mod future_source_fixtures{
    use super::*;
    use serde_json::json;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn actual_native_camera_samples_linear_reflectance_on_the_original_triangle(){
        let c=AtomicBool::new(false);
        let budget=super::super::RenderBudget::default();
        let chart=json!({"schema":"asterion.native-triangular-bernstein-diffuse/1","degree":1,
            "controlsLinearRGB":[[0.,0.,1.],[0.,1.,0.],[1.,0.,0.]]});
        let law=Law::read(&chart).unwrap();
        assert_eq!(law.sample([0.5,0.25,0.25]).unwrap(),[0.5,0.25,0.25]);
        let mesh=json!({"components":[{"id":"native-chart","vertices":[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]],"triangles":[[0,1,2]],"material":0}],
            "materials":[{"doubleSided":true,"nativeDiffuseReflectance":chart}]});
        let scene=super::super::NativeAsset::from_mesh(&mesh,Value::Null,&budget,&c).unwrap();
        let view=super::super::NativeView::from_value(&json!({"background":[0,0,0,0],
            "camera":{"position":[0.25,0.25,0.],"target":[0.25,0.25,1.],"up":[0.,1.,0.],
                "projection":"perspective","verticalFovDegrees":45.,"near":0.01,"far":4.},
            "lighting":{"ambient":[1.,1.,1.],"exposure":1.,"toneMap":"linear","directional":[]}})).unwrap();
        let actual=scene.render(1,1,&view,&budget,&c).unwrap();
        let encoded=|v:f64|((1.055*libm::pow(v,1./2.4)-0.055)*255.).round()as u8;
        assert_eq!(actual.rgba(),&[encoded(0.5),encoded(0.25),encoded(0.25),255]);
        assert!(law.sample([0.6,0.6,-0.2]).is_err());
    }
}
