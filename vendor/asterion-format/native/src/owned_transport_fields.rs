//! Actual linear spectral/scalar texture fields. No RGB-to-spectrum guess,
//! texture acquisition, semantic material inference, or hidden white fallback.
use super::{count,real,reserve,Budget,Result,V};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]enum Wrap{Repeat,Clamp,Mirror}
#[derive(Clone,Copy)]enum Filter{Nearest,Bilinear}
pub(super) struct Texture{width:usize,height:usize,pub channels:usize,values:Vec<f64>,wrap:[Wrap;2],filter:Filter}
#[derive(Clone,Copy)]pub(super) struct Binding{pub texture:usize,pub uv_set:usize,pub transform:[f64;6],multiply:bool}
#[derive(Default)]pub(super) struct Fields{
    pub albedo:Option<Binding>,pub roughness:Option<Binding>,pub eta:Option<Binding>,
    pub extinction:Option<Binding>,pub emission:Option<Binding>,pub normal:Option<Binding>,
}
pub(super) struct Uv{pub set:usize,pub values:[[f64;2];3]}
fn wrap(v:&Value)->Result<Wrap>{match v.as_str(){Some("repeat")=>Ok(Wrap::Repeat),Some("clamp")=>Ok(Wrap::Clamp),Some("mirror")=>Ok(Wrap::Mirror),_=>Err("E_TYPE: explicit physical texture wrap policy".into())}}
pub(super) fn textures(native:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Texture>>{
    let Some(source)=native.get("textures")else{return Ok(Vec::new());};let source=source.as_array().ok_or("E_TYPE: actual physical texture list")?;
    if source.len()>count(&program["maximumTextures"])?{return Err("E_BUDGET: physical texture count".into());}
    reserve(b,source.len(),std::mem::size_of::<Texture>())?;let mut result=Vec::new();result.try_reserve_exact(source.len())?;let mut total=0usize;
    for texture in source{b.charge(1,c)?;let width=count(&texture["width"])?;let height=count(&texture["height"])?;let channels=count(&texture["channels"])?;
        if width==0||height==0||channels==0||width>1usize<<30||height>1usize<<30||texture["encoding"]!="linear"{return Err("E_TYPE: finite linear physical texture dimensions and encoding".into());}
        let length=width.checked_mul(height).and_then(|n|n.checked_mul(channels)).ok_or("E_LIMIT: physical texture extent")?;
        total=total.checked_add(length).ok_or("E_LIMIT: physical texture values")?;if total>count(&program["maximumTextureValues"])?{return Err("E_BUDGET: actual physical texture values".into());}
        let values=texture["values"].as_array().filter(|v|v.len()==length).ok_or("E_TYPE: complete row-major linear physical texture")?;
        reserve(b,length,8)?;let mut data=Vec::new();data.try_reserve_exact(length)?;for value in values{b.charge(1,c)?;data.push(real(value)?);}
        let filter=match texture["filter"].as_str(){Some("nearest")=>Filter::Nearest,Some("bilinear")=>Filter::Bilinear,_=>return Err("E_TYPE: explicit native texture interpolation".into())};
        result.push(Texture{width,height,channels,values:data,wrap:[wrap(&texture["wrapU"])?,wrap(&texture["wrapV"])?],filter});
    }Ok(result)
}
pub(super) fn uv_sets(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Uv>>{
    let Some(sets)=source.get("uvSets")else{return Ok(Vec::new());};let sets=sets.as_object().ok_or("E_TYPE: native triangle UV-set map")?;
    reserve(b,sets.len(),std::mem::size_of::<Uv>())?;let mut result=Vec::new();result.try_reserve_exact(sets.len())?;
    for(key,value)in sets{b.charge(key.len()as u64+6,c)?;let set=key.parse::<usize>()?;if set.to_string().as_str()!=key.as_str(){return Err("E_TYPE: canonical native UV-set identifier".into());}
        let rows=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: three actual triangle UV coordinates")?;let mut values=[[0.;2];3];
        for(row,source)in rows.iter().enumerate(){let source=source.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual UV pair")?;values[row]=[real(&source[0])?,real(&source[1])?];}
        result.push(Uv{set,values});
    }Ok(result)
}
fn binding(value:&Value,textures:&[Texture])->Result<Binding>{
    let texture=count(&value["texture"])?;if texture>=textures.len(){return Err("E_TYPE: physical field references an absent actual texture".into());}
    let uv_set=count(&value["uvSet"])?;let source=value["transform"].as_array().filter(|v|v.len()==6).ok_or("E_TYPE: explicit affine physical texture transform")?;
    let mut transform=[0.;6];for(index,v)in source.iter().enumerate(){transform[index]=real(v)?;}
    let multiply=match value["combine"].as_str(){Some("multiply")=>true,Some("replace")=>false,_=>return Err("E_TYPE: physical field replace/multiply policy".into())};
    Ok(Binding{texture,uv_set,transform,multiply})
}
impl Fields{
    pub fn parse(source:&Value,textures:&[Texture],wavelengths:usize,dielectric:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let Some(fields)=source.get("fields")else{return Ok(Self::default());};let fields=fields.as_object().ok_or("E_TYPE: physical material field map")?;let mut result=Self::default();
        for(key,value)in fields{b.charge(1,c)?;let field=binding(value,textures)?;let texture=&textures[field.texture];
            let slot=match key.as_str(){"albedo"=>&mut result.albedo,"roughness"=>&mut result.roughness,"refractiveIndex"=>&mut result.eta,"extinctionCoefficient"=>&mut result.extinction,"emissionRadiance"=>&mut result.emission,"normal"=>&mut result.normal,_=>return Err("E_UNSUPPORTED: declared physical material field".into())};
            if key=="normal"{if texture.channels!=3||field.multiply||value["encoding"]!="tangent-signed"{return Err("E_TYPE: tangent-signed three-channel normal field with replace semantics".into());}}
            else if texture.channels!=1&&(key=="roughness"||texture.channels!=wavelengths){return Err("E_TYPE: physical field channels must retain the actual spectral table".into());}
            if key=="refractiveIndex"&&dielectric{return Err("E_UNSUPPORTED: varying dielectric optical index requires a corresponding gradient-index ray model".into());}
            for(index,value)in texture.values.iter().copied().enumerate(){b.charge(1,c)?;
                if key=="normal"{if !(-1. ..=1.).contains(&value)||(index%3==2&&value<=0.){return Err("E_TYPE: tangent normal field must face its geometric hemisphere".into());}continue;}
                let base=if key=="roughness"{real(&source[key])?}else{let spectrum=source[key].as_array().filter(|a|a.len()==wavelengths).ok_or("E_TYPE: actual field base spectrum")?;
                    // Scalar textures apply to all wavelengths; check each base
                    // below rather than silently treating channel zero as all.
                    if texture.channels==1{for base in spectrum{b.charge(1,c)?;let combined=if field.multiply{value*real(base)?}else{value};domain(key,combined)?;}continue;}
                    real(&spectrum[index%texture.channels])?};
                domain(key,if field.multiply{base*value}else{value})?;
            }
            *slot=Some(field);
        }Ok(result)
    }
    pub fn bindings(&self)->[Option<Binding>;6]{[self.albedo,self.roughness,self.eta,self.extinction,self.emission,self.normal]}
    pub fn validate_uv(&self,uv:&[Uv],b:&mut Budget,c:&AtomicBool)->Result<()>{for field in self.bindings().into_iter().flatten(){b.charge(uv.len()as u64+1,c)?;if !uv.iter().any(|v|v.set==field.uv_set){return Err("E_TYPE: material field has no corresponding native triangle UV set".into());}}Ok(())}
}
fn domain(key:&str,value:f64)->Result<()>{
    if !value.is_finite()||value<0.||matches!(key,"albedo"|"roughness")&&value>1.||key=="refractiveIndex"&&value==0.{return Err("E_TYPE: material field leaves its physical numerical domain".into());}Ok(())
}
impl Binding{
    fn transform_derivative(self,uv:[f64;2])->Result<[f64;2]>{
        let[a,b,_,d,e,_]=self.transform;let result=[a*uv[0]+b*uv[1],d*uv[0]+e*uv[1]];
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual texture linear transform overflow".into());}
        Ok(result)
    }
    fn transform_uv(self,uv:[f64;2],texture:&Texture)->Result<[f64;2]>{
        let linear=self.transform_derivative(uv)?;
        let offset=[self.transform[2],self.transform[5]];
        let result=std::array::from_fn(|axis|match texture.wrap[axis]{
            Wrap::Clamp=>linear[axis]+offset[axis],
            // Periodic texture offsets are coordinate changes, not amounts
            // of world geometry: never let an integral tile displacement
            // erase the small fractional coordinate before addressing.
            Wrap::Repeat=>linear[axis].rem_euclid(1.)+offset[axis].rem_euclid(1.),
            // Preserve the full TWO-tile period: an odd mirror offset also
            // reverses the signed tangential normal component.
            Wrap::Mirror=>linear[axis].rem_euclid(2.)+offset[axis].rem_euclid(2.),
        });
        if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual texture transform overflow".into());}
        Ok(result)
    }
    pub fn sample(self,textures:&[Texture],sets:&[Uv],barycentric:[f64;3],wavelength:usize,base:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        b.charge(sets.len()as u64+32,c)?;let uv=sets.iter().find(|uv|uv.set==self.uv_set).ok_or("E_TYPE: missing native texture correspondence")?;
        let texture=&textures[self.texture];
        let point=std::array::from_fn(|axis|uv.values.iter().zip(barycentric).map(|(uv,w)|uv[axis]*w).sum());let point=self.transform_uv(point,texture)?;
        let value=texture.sample(point,if texture.channels==1{0}else{wavelength})?;let value=if self.multiply{value*base}else{value};
        if !value.is_finite(){return Err("E_NUMERIC: sampled native physical field overflow".into());}Ok(value)
    }
    pub fn normal(self,textures:&[Texture],sets:&[Uv],points:[V;3],barycentric:[f64;3],geometric:V,b:&mut Budget,c:&AtomicBool)->Result<V>{
        b.charge(sets.len()as u64+128,c)?;
        let uv=sets.iter().find(|uv|uv.set==self.uv_set).ok_or("E_TYPE: missing normal field UV correspondence")?;
        // Translation has zero derivative. Computing transformed absolute
        // endpoints first can erase an otherwise valid UV tangent (large
        // periodic offsets) even when the real triangle is nonsingular.
        let mut a=self.transform_derivative(std::array::from_fn(|axis|uv.values[1][axis]-uv.values[0][axis]))?;
        let mut z=self.transform_derivative(std::array::from_fn(|axis|uv.values[2][axis]-uv.values[0][axis]))?;
        for axis in 0..2{
            let scale=a[axis].abs().max(z[axis].abs());
            if scale==0.{return Err("E_GEOMETRY: normal field has a singular actual UV tangent frame".into());}
            a[axis]/=scale;z[axis]/=scale;
        }
        let determinant=a[0]*z[1]-a[1]*z[0];
        if !determinant.is_finite()||determinant==0.{return Err("E_GEOMETRY: normal field has a singular actual UV tangent frame".into());}
        let orientation=determinant.signum();
        // Only the directions and handedness are used. Positive row
        // normalization above and positive determinant magnitude divide out
        // of the frame; never amplify them into an overflowing direction.
        let e1=points[1].sub(points[0]);let e2=points[2].sub(points[0]);let du=e1.scale(z[1]).sub(e2.scale(a[1])).scale(orientation);
        let dv=e2.scale(a[0]).sub(e1.scale(z[0])).scale(orientation);let tangent=du.sub(geometric.scale(du.dot(geometric))).unit()?;
        let mut bitangent=geometric.cross(tangent);if bitangent.dot(dv)<0.{bitangent=bitangent.scale(-1.);}
        let point=std::array::from_fn(|axis|uv.values.iter().zip(barycentric).map(|(uv,w)|uv[axis]*w).sum());
        let texture=&textures[self.texture];
        let point=self.transform_uv(point,texture)?;
        let local=V([texture.sample_component(point,0,Some(0))?,
            texture.sample_component(point,1,Some(1))?,texture.sample(point,2)?]).unit()?;
        let normal=tangent.scale(local.0[0]).add(bitangent.scale(local.0[1])).add(geometric.scale(local.0[2])).unit()?;
        if normal.dot(geometric)<=0.{return Err("E_NUMERIC: normal-field interpolation crossed its declared hemisphere".into());}Ok(normal)
    }
}
impl Texture{
    fn coordinate(value:f64,wrap:Wrap)->Result<f64>{if !value.is_finite(){return Err("E_NUMERIC: nonfinite actual texture coordinate".into());}Ok(match wrap{Wrap::Clamp=>value.clamp(0.,1.),Wrap::Repeat=>value.rem_euclid(1.),Wrap::Mirror=>{let v=value.rem_euclid(2.);if v>1.{2.-v}else{v}}})}
    fn index(value:i64,extent:usize,wrap:Wrap)->usize{let n=extent as i64;match wrap{Wrap::Clamp=>value.clamp(0,n-1)as usize,Wrap::Repeat=>value.rem_euclid(n)as usize,Wrap::Mirror=>{let v=value.rem_euclid(n*2);if v>=n{(n*2-v-1)as usize}else{v as usize}}}}
    fn sample(&self,uv:[f64;2],channel:usize)->Result<f64>{
        self.sample_component(uv,channel,None)
    }
    fn sample_component(&self,uv:[f64;2],channel:usize,tangent_axis:Option<usize>)->Result<f64>{
        if channel>=self.channels{return Err("E_TYPE: native physical texture channel".into());}
        // Ordinary fields and the Z normal component are even under reflection.
        // Tangent U/V are odd only along their own mirrored material axis.
        // Keep the unfolded two-tile coordinate through tap selection so the
        // signs of neighboring taps at a bilinear fold are combined correctly.
        let mirrored=|axis:usize|tangent_axis==Some(axis)&&matches!(self.wrap[axis],Wrap::Mirror);
        let coordinate=|axis:usize,extent:usize|->Result<f64>{
            let folded=Self::coordinate(uv[axis],self.wrap[axis])?;
            Ok((if mirrored(axis){uv[axis].rem_euclid(2.)}else{folded})*extent as f64)
        };
        let x=coordinate(0,self.width)?;let y=coordinate(1,self.height)?;
        let odd=|value:i64,extent:usize|{let n=extent as i64;value.rem_euclid(2*n)>=n};
        let at=|x:i64,y:i64|{
            let value=self.values[(Self::index(y,self.height,self.wrap[1])*self.width+Self::index(x,self.width,self.wrap[0]))*self.channels+channel];
            if mirrored(0)&&odd(x,self.width)||mirrored(1)&&odd(y,self.height){-value}else{value}
        };
        let result=match self.filter{Filter::Nearest=>at(libm::floor(x)as i64,libm::floor(y)as i64),Filter::Bilinear=>{let x=x-0.5;let y=y-0.5;let left=libm::floor(x);let top=libm::floor(y);let u=x-left;let v=y-top;
            let a=at(left as i64,top as i64)*(1.-u)+at(left as i64+1,top as i64)*u;let z=at(left as i64,top as i64+1)*(1.-u)+at(left as i64+1,top as i64+1)*u;a*(1.-v)+z*v}};
        if !result.is_finite(){return Err("E_NUMERIC: physical texture interpolation overflow".into());}Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn native_triangle_mirrored_normal_field_follows_material_parity()->Result<()>{
        let textures=[Texture{width:1,height:1,channels:3,values:vec![0.6,0.3,1.],
            wrap:[Wrap::Mirror,Wrap::Mirror],filter:Filter::Bilinear}];
        let binding=Binding{texture:0,uv_set:0,transform:[1.,0.,0.,0.,1.,0.],multiply:false};
        let uv=[Uv{set:0,values:[[0.,0.],[2.,0.],[0.,2.]]}];
        let points=[V([0.,0.,0.]),V([2.,0.,0.]),V([0.,2.,0.])];
        let up=V([0.,0.,1.]);let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,1<<20);
        let primary=binding.normal(&textures,&uv,points,[0.75,0.125,0.125],up,&mut b,&cancel)?;
        let mirrored_u=binding.normal(&textures,&uv,points,[0.25,0.625,0.125],up,&mut b,&cancel)?;
        let mirrored_v=binding.normal(&textures,&uv,points,[0.25,0.125,0.625],up,&mut b,&cancel)?;
        let fold_u=binding.normal(&textures,&uv,points,[0.375,0.5,0.125],up,&mut b,&cancel)?;
        assert!(primary.0[0]>0.&&primary.0[1]>0.&&primary.0[2]>0.);
        for(axis,sign)in[-1.,1.,1.].into_iter().enumerate(){assert!((primary.0[axis]*sign-mirrored_u.0[axis]).abs()<1e-12);}
        for(axis,sign)in[1.,-1.,1.].into_iter().enumerate(){assert!((primary.0[axis]*sign-mirrored_v.0[axis]).abs()<1e-12);}
        assert!(fold_u.0[0].abs()<1e-12&&fold_u.0[1]>0.&&fold_u.0[2]>0.);
        assert!((binding.sample(&textures,&uv,[0.25,0.625,0.125],0,0.,&mut b,&cancel)?-0.6).abs()<1e-12);
        // A whole two-tile offset must preserve the interior phase and
        // normal, even if adding that offset would round the fraction away.
        let even=Binding{transform:[1.,0.,9_007_199_254_740_992.,0.,1.,0.],..binding};
        let same=even.normal(&textures,&uv,points,[0.75,0.125,0.125],up,&mut b,&cancel)?;
        for axis in 0..3{assert!((primary.0[axis]-same.0[axis]).abs()<1e-12);}
        let odd=Binding{transform:[1.,0.,4_503_599_627_370_497.,0.,1.,0.],..binding};
        let flipped=odd.normal(&textures,&uv,points,[0.75,0.125,0.125],up,&mut b,&cancel)?;
        for axis in 0..3{assert!((mirrored_u.0[axis]-flipped.0[axis]).abs()<1e-12);}
        Ok(())
    }
}
