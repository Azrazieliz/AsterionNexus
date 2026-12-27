//! Explicit UV-aligned anisotropic microfacet surface. It consumes authored
//! directional roughness and actual geometry, never inferred material labels.
use super::{V,Result,fields,real,count,PI};
use serde_json::Value;
#[derive(Clone,Copy)]pub(super) struct Authored{
    pub axes:[f64;2],pub uv_set:usize,rotation:f64,
}
#[derive(Clone,Copy)]pub(super) struct Surface{
    pub alpha:[f64;2],pub tangent:V,pub bitangent:V,
}
impl Authored{
    pub fn parse(material:&Value,kind:&str,enabled:bool)->Result<Option<Self>>{
        if !enabled{return Ok(None);}
        let Some(raw)=material.get("anisotropicSurface")else{return Ok(None);};
        if !matches!(kind,"conductor"|"dielectric")||raw.as_object().is_none_or(|v|v.len()!=3){
            return Err("E_TYPE: actual authored directional microfacet material".into());
        }
        let r=raw["roughnessAxes"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: two authored microfacet roughness axes")?;
        let axes=[real(&r[0])?,real(&r[1])?];
        if axes.iter().any(|v|*v<=0.||*v>1.){return Err("E_RANGE: actual authored nondegenerate roughness axes".into());}
        Ok(Some(Self{axes,uv_set:count(&raw["uvSet"])?,rotation:real(&raw["rotationRadians"])?}))
    }
    pub fn frame(self,sets:&[fields::Uv],points:[V;3],normal:V,axes:[f64;2])->Result<Option<Surface>>{
        if axes==[0.,0.]{return Ok(None);}
        if axes.iter().any(|v|!v.is_finite()||*v<=0.||*v>1.){return Err("E_NUMERIC: actual anisotropic roughness field".into());}
        let alpha=axes.map(|v|v*v);
        if alpha.iter().any(|v|*v==0.)||alpha[0]*alpha[1]==0.{return Err("E_NUMERIC: anisotropic microfacet distribution not representable".into());}
        let uv=sets.iter().find(|v|v.set==self.uv_set).ok_or("E_GEOMETRY: actual anisotropic material UV frame absent")?;
        let mut a=std::array::from_fn::<_,2,_>(|i|uv.values[1][i]-uv.values[0][i]);
        let mut z=std::array::from_fn::<_,2,_>(|i|uv.values[2][i]-uv.values[0][i]);
        for k in 0..2{let scale=a[k].abs().max(z[k].abs());if scale==0.||!scale.is_finite(){return Err("E_GEOMETRY: actual directional material UV axis".into());}a[k]/=scale;z[k]/=scale;}
        let determinant=a[0]*z[1]-a[1]*z[0];
        if determinant==0.||!determinant.is_finite(){return Err("E_GEOMETRY: actual directional material UV determinant".into());}
        let e1=points[1].sub(points[0]);let e2=points[2].sub(points[0]);
        let du=e1.scale(z[1]).sub(e2.scale(a[1])).scale(determinant.signum());
        let dv=e2.scale(a[0]).sub(e1.scale(z[0])).scale(determinant.signum());
        let tangent=du.sub(normal.scale(du.dot(normal))).unit()?;
        let mut bitangent=normal.cross(tangent);if bitangent.dot(dv)<0.{bitangent=bitangent.scale(-1.);}
        let s=libm::sin(self.rotation);let c=libm::cos(self.rotation);
        let rotated=tangent.scale(c).add(bitangent.scale(s)).unit()?;
        let rotated_second=bitangent.scale(c).sub(tangent.scale(s)).unit()?;
        Ok(Some(Surface{alpha,tangent:rotated,bitangent:rotated_second}))
    }
}
impl Surface{
    pub fn local(self,v:V,n:V)->V{V([v.dot(self.tangent),v.dot(self.bitangent),v.dot(n)])}
    pub fn world(self,v:V,n:V)->Result<V>{self.tangent.scale(v.0[0]).add(self.bitangent.scale(v.0[1])).add(n.scale(v.0[2])).unit()}
    pub fn d(self,h:V)->f64{
        if h.0[2]<=0.{return 0.;}
        let [a,z]=self.alpha;
        let q=(h.0[0]/a).powi(2)+(h.0[1]/z).powi(2)+h.0[2]*h.0[2];
        1./(PI*a*z*q*q)
    }
    pub fn g1(self,v:V)->f64{
        let c=v.0[2].abs();if c==0.{0.}else{2.*c/(c+libm::sqrt(c*c+(self.alpha[0]*v.0[0]).powi(2)+(self.alpha[1]*v.0[1]).powi(2)))}
    }
    /// Visible GGX microfacet normal sampling by exact elliptic stretching
    /// of the same hemisphere construction as the isotropic implementation.
    pub fn half(self,wo:V,u:f64,v:f64)->Result<V>{
        let [a,z]=self.alpha;
        let stretched=V([a*wo.0[0],z*wo.0[1],wo.0[2]]).unit()?;
        let length=stretched.0[0]*stretched.0[0]+stretched.0[1]*stretched.0[1];
        let t1=if length>0.{V([-stretched.0[1],stretched.0[0],0.]).scale(1./libm::sqrt(length))}else{V([1.,0.,0.])};
        let t2=stretched.cross(t1);let radius=libm::sqrt(u);let phi=2.*PI*v;
        let x=radius*libm::cos(phi);let mut y=radius*libm::sin(phi);let s=0.5*(1.+stretched.0[2]);
        y=(1.-s)*libm::sqrt((1.-x*x).max(0.))+s*y;
        let h=t1.scale(x).add(t2.scale(y)).add(stretched.scale(libm::sqrt((1.-x*x-y*y).max(0.))));
        V([a*h.0[0],z*h.0[1],h.0[2].max(0.)]).unit()
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_uv_axes_rotate_directional_gloss_and_isotropy_reduces_to_previous_law()->Result<()>{
        let points=[V([0.,0.,0.]),V([1.,0.,0.]),V([0.,1.,0.])];
        let sets=[fields::Uv{set:0,values:[[0.,0.],[1.,0.],[0.,1.]]}];
        let n=V([0.,0.,1.]);
        let authored=Authored{axes:[0.2,0.8],uv_set:0,rotation:0.};
        let material=serde_json::json!({"anisotropicSurface":{"roughnessAxes":[0.2,0.8],"uvSet":0,"rotationRadians":0.}});
        assert!(Authored::parse(&material,"conductor",false)?.is_none());
        assert!(Authored::parse(&material,"conductor",true)?.is_some());
        assert!(Authored::parse(&material,"diffuse",true).is_err());

        let frame=authored.frame(&sets,points,n,authored.axes)?.unwrap();
        let h_u=V([0.5,0.,libm::sqrt(0.75)]);let h_v=V([0.,0.5,libm::sqrt(0.75)]);
        assert!(frame.d(frame.local(h_u,n))<frame.d(frame.local(h_v,n)));
        let turned=Authored{rotation:PI*0.5,..authored}.frame(&sets,points,n,authored.axes)?.unwrap();
        let expected=frame.d(frame.local(h_v,n));let observed=turned.d(turned.local(h_u,n));
        assert!((observed-expected).abs()<1e-12);
        assert!((turned.world(turned.local(h_u,n),n)?.sub(h_u)).norm()<1e-12);
        let iso=authored.frame(&sets,points,n,[0.5,0.5])?.unwrap();
        let alpha=0.25;
        assert!((iso.d(h_u)-super::super::ggx_d(h_u,alpha)).abs()<1e-12);
        assert!((iso.g1(h_v)-super::super::ggx_g1(h_v,alpha)).abs()<1e-12);
        assert!(authored.frame(&[],points,n,authored.axes).is_err());
        let singular=[fields::Uv{set:0,values:[[0.,0.],[1.,1.],[2.,2.]]}];
        assert!(authored.frame(&singular,points,n,authored.axes).is_err());
        Ok(())
    }
    #[test]fn sampled_anisotropic_reflection_uses_the_actual_matching_mis_pdf()->Result<()>{
        let points=[V([0.,0.,0.]),V([1.,0.,0.]),V([0.,1.,0.])];
        let sets=[fields::Uv{set:0,values:[[0.,0.],[1.,0.],[0.,1.]]}];
        let n=V([0.,0.,1.]);let authored=Authored{axes:[0.3,0.6],uv_set:0,rotation:0.};
        let frame=authored.frame(&sets,points,n,authored.axes)?.unwrap();
        let surface=super::super::Surface{kind:"conductor",reflectance:0.8,eta:0.5,k:2.,emission:0.,roughness:0.6,normal:n,anisotropy:Some(frame),film:None};
        let mut rng=super::super::Rng{seed:[23;32],counter:0};
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=super::super::Budget::new(1<<20,10000);
        let mut accepted=0;
        for _ in 0..16{
            if let Some(actual)=super::super::scatter(&surface,n,1.,1.,&mut rng,&mut b,&cancel)?{
                let(f,pdf)=super::super::bsdf(&surface,n,actual.direction,1.,1.)?;
                assert_eq!(actual.pdf,pdf);assert_eq!(actual.weight,f*actual.direction.0[2].abs()/pdf);
                assert!(!actual.delta&&!actual.transmission);accepted+=1;
            }
        }
        assert!(accepted>0);Ok(())
    }
}
