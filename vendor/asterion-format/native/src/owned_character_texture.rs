//! K01 nonuniform diffuse fields from actual multi-view first-hit samples.
//! A chart owns a continuous triangular Bernstein field, not a crop of a
//! source picture. Fit and visual registration use no held-out color target.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

#[path="owned_character_texture_completion.rs"]mod completion;
type Rgb=[f64;3];
#[derive(Clone,Copy)]pub(super) struct Sample{
    pub rgb:Rgb,pub weights:[f64;3],pub localization_error:f64,pub coverage:u8,
}
fn positive(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or_else(||"E_TYPE: finite positive texture tolerance".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().filter(|&v|v>0).ok_or("E_LIMIT: actual positive chart resource bound")?)?)}
fn terms(degree:usize)->Result<usize>{
    degree.checked_add(1).and_then(|n|n.checked_mul(degree.checked_add(2)?)).map(|n|n/2)
        .ok_or_else(||"E_LIMIT: triangular Bernstein chart extent".into())
}
pub(super) fn indices(degree:usize,i:usize,j:usize)->usize{
    // Bounded by terms(degree), already admitted by the caller.
    i*(degree+1)-i*i.saturating_sub(1)/2+j
}
pub(super) struct Settings{
    degree:usize,controls:usize,max_samples:usize,min_pixels:usize,min_fit:usize,min_check:usize,
    minimum_pivot:f64,fit_limit:f64,check_limit:f64,completion:Option<completion::Settings>,
    complementary:Option<(usize,usize)>,
}
impl Settings{
    pub(super) fn read(scope:&Value)->Result<Self>{
        let degree=count(&scope["degree"])?;let controls=terms(degree)?;
        if controls>count(&scope["maximumControlPoints"])?{return Err("E_LIMIT: declared texture degree exceeds the control domain".into());}
        let complementary=scope.get("complementaryIndependentCoverage").map(|policy|->Result<_>{
            let cells=count(&policy["coverageSubdivisions"])?;
            let samples=count(&policy["minimumSamplesPerCell"])?;
            if !(2..=12).contains(&cells)||samples>16{
                return Err("E_LIMIT: actual independent texture fit cell coverage".into());
            }
            Ok((cells,samples))
        }).transpose()?;
        let result=Self{degree,controls,max_samples:count(&scope["maximumSamples"])?,
            min_pixels:count(&scope["minimumPixelsPerFacePerView"])?,
            min_fit:count(&scope["minimumFitViews"])?,
            min_check:count(&scope["minimumHeldoutViews"])?,
            minimum_pivot:positive(&scope["minimumRelativePivot"])?,
            fit_limit:positive(&scope["maximumFitChannelError"])?,
            check_limit:positive(&scope["maximumHeldoutChannelError"])?,complementary,
            completion:scope.get("completion").filter(|row|!row.is_null()).map(completion::Settings::read).transpose()?};
        if result.min_fit<2||result.min_pixels<3||result.max_samples<controls||result.minimum_pivot>=1.
            ||result.fit_limit>1.||result.check_limit>1.{
            return Err("E_EVIDENCE: independently observed and numerically bounded nonuniform diffuse chart".into());
        }
        Ok(result)
    }
}
struct Capture<'a>{root:&'a str,work:&'a str,pins:Vec<&'a str>,heldout:bool,uncertainty:f64}
struct FaceView{capture:usize,pixels:Vec<Sample>,supports_whole_chart:bool}
pub(super) struct Collector<'a>{settings:Settings,views:Vec<Capture<'a>>,faces:Vec<Vec<FaceView>>,retained_samples:usize,spatial_holdout:bool}
impl<'a> Collector<'a>{
    pub(super) fn new(settings:Settings,faces:usize,b:&mut Budget)->Result<Self>{
        let memory=u64::try_from(faces)?.checked_mul(96).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: native nonuniform face domain")?;
        b.reserve(memory)?;
        Ok(Self{settings,views:Vec::new(),faces:(0..faces).map(|_|Vec::new()).collect(),retained_samples:0,spatial_holdout:false})
    }
    pub(super) fn add_sample(&self,samples:&mut BTreeMap<usize,Vec<Sample>>,face:usize,sample:Sample,
        pending:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(32,c)?;
        *pending=pending.checked_add(1).ok_or("E_LIMIT: simultaneous registered texture samples")?;
        if self.retained_samples.checked_add(*pending).is_none_or(|v|v>self.settings.max_samples){
            return Err("E_LIMIT: actual retained and pending texture sample extent".into());
        }
        b.reserve(144)?;if !samples.contains_key(&face){b.reserve(256)?;}
        samples.entry(face).or_default().push(sample);Ok(())
    }
    pub(super) fn retain(&mut self,root:&'a str,work:&'a str,lineage:&'a [Value],original:&'a str,heldout:bool,uncertainty:f64,
        samples:BTreeMap<usize,Vec<Sample>>,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        self.retain_views(root,work,lineage,original,heldout,uncertainty,samples,None,b,c)
    }
    pub(super) fn retain_with_coverage(&mut self,root:&'a str,work:&'a str,lineage:&'a [Value],original:&'a str,heldout:bool,
        uncertainty:f64,samples:BTreeMap<usize,Vec<Sample>>,full_faces:&BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        self.spatial_holdout=true;
        self.retain_views(root,work,lineage,original,heldout,uncertainty,samples,Some(full_faces),b,c)
    }
    fn retain_views(&mut self,root:&'a str,work:&'a str,lineage:&'a [Value],original:&'a str,heldout:bool,uncertainty:f64,
        samples:BTreeMap<usize,Vec<Sample>>,full_faces:Option<&BTreeSet<usize>>,b:&mut Budget,c:&AtomicBool)->Result<u64>{
        let mut durable=u64::try_from(lineage.len())?.checked_add(1).and_then(|n|n.checked_mul(32))
            .and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: retained texture capture provenance")?;
        b.reserve(durable)?;
        let mut pins=Vec::new();pins.try_reserve_exact(lineage.len()+1)?;
        for pin in lineage{
            b.charge(32,c)?;pins.push(pin.as_str().ok_or("E_EVIDENCE: exact registered texture lineage")?);
        }
        pins.push(original);
        let id=self.views.len();self.views.push(Capture{root,work,pins,heldout,uncertainty});
        for (face,pixels) in samples{
            b.charge(u64::try_from(pixels.len())?.checked_add(1).ok_or("E_LIMIT: actual texture spatial support")?,c)?;
            let supports_whole_chart=pixels.len()>=self.settings.min_pixels&&pixels.iter().fold(0u8,|mask,p|mask|p.coverage)==0b111
                &&full_faces.is_none_or(|faces|faces.contains(&face));
            if !supports_whole_chart&&full_faces.is_none(){continue;}
            let buffer=u64::try_from(pixels.capacity())?.checked_mul(u64::try_from(std::mem::size_of::<Sample>())?)
                .ok_or("E_LIMIT: retained texture texel fit domain")?;
            let spent=u64::try_from(pixels.len())?.checked_mul(144).ok_or("E_LIMIT: accumulated texture sample workspace")?;
            if buffer>spent{b.reserve(buffer-spent)?;}
            let space=buffer.checked_add(192).ok_or("E_LIMIT: retained texture texel fit domain")?;
            self.retained_samples=self.retained_samples.checked_add(pixels.len()).ok_or("E_LIMIT: retained texture sample count")?;
            durable=durable.checked_add(space).ok_or("E_LIMIT: retained texture view bytes")?;
            // Pixel buffer capacity is covered by add_sample; account the
            // additional retained face-view vector before admitting the row.
            b.reserve(192)?;self.faces[face].push(FaceView{capture:id,pixels,supports_whole_chart});
        }
        Ok(durable)
    }

    fn independent<'b>(&self,rows:&[&'b FaceView],b:&mut Budget,c:&AtomicBool)->Result<Vec<&'b FaceView>>{
        let mut distinct=Vec::new();let mut works=BTreeSet::new();let mut captures=BTreeSet::new();
        for row in rows{
            let view=&self.views[row.capture];
            b.charge(u64::try_from(view.pins.len())?.checked_mul(64).and_then(|n|n.checked_add(64))
                .ok_or("E_LIMIT: distinct texture registration work")?,c)?;
            if works.contains(view.work)||view.pins.iter().any(|v|captures.contains(v)){continue;}
            b.reserve(u64::try_from(view.pins.len())?.checked_mul(96).and_then(|n|n.checked_add(128))
                .ok_or("E_LIMIT: exact texture registration workspace")?)?;
            works.insert(view.work);captures.extend(view.pins.iter().copied());distinct.push(*row);
        }
        Ok(distinct)
    }

    fn partition_cell_coverage(&self,rows:&[&FaceView],n:usize,required:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        b.with_live_scope(|b|{
            let extent=2*n*n;
            b.reserve(u64::try_from(extent)?.checked_mul(64).ok_or("E_LIMIT: spatial texture fit verification workspace")?)?;
            let mut independent=vec![0usize;extent];
            let mut local=vec![0usize;extent];
            for row in rows{
                b.charge(u64::try_from(extent)?.checked_mul(24).ok_or("E_LIMIT: actual view-cell texture rank")?,c)?;
                local.fill(0);
                for sample in &row.pixels{
                    b.charge(32,c)?;
                    if let Some(cell)=super::coverage_cell(sample.weights,sample.localization_error,n){
                        if local[cell]<required{
                            local[cell]+=1;
                            if local[cell]==required{independent[cell]+=1;}
                        }
                    }
                }
            }
            let mut minimum=usize::MAX;
            for i in 0..n{for j in 0..n-i{
                b.charge(8,c)?;
                let k=2*(i*n+j);minimum=minimum.min(independent[k]);
                if i+j+1<n{minimum=minimum.min(independent[k+1]);}
            }}
            Ok(minimum)
        })
    }

    fn chart(&self,rows:&[FaceView],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let s=&self.settings;
        b.charge(u64::try_from(rows.len())?.checked_mul(8).ok_or("E_LIMIT: texture evidence partition")?,c)?;
        b.reserve(u64::try_from(rows.len())?.checked_mul(96).ok_or("E_LIMIT: texture evidence view references")?)?;
        let (check,fit):(Vec<_>,Vec<_>)=rows.iter().partition(|row|self.views[row.capture].heldout);
        if s.complementary.is_some()&&!self.spatial_holdout{
            return Err("E_SCOPE: complementary texture coverage requires registered first-hit spatial originals".into());
        }
        let admitted=|row:&&FaceView|row.supports_whole_chart||s.complementary.is_some()&&row.pixels.len()>=s.min_pixels;
        let covered_fit=fit.iter().copied().filter(admitted).collect::<Vec<_>>();
        let covered_check=check.iter().copied().filter(admitted).collect::<Vec<_>>();
        let train=self.independent(&covered_fit,b,c)?;let independent_check=self.independent(&covered_check,b,c)?;
        let coverage=if let Some((n,samples))=s.complementary{
            let fit=self.partition_cell_coverage(&train,n,samples,b,c)?;
            let heldout=self.partition_cell_coverage(&independent_check,n,samples,b,c)?;
            (fit,heldout)
        }else{(train.len(),independent_check.len())};
        let coverage_record=json!({"mode":if s.complementary.is_some(){"each-cell-across-views"}else{"whole-face-per-view"},
            "minimumIndependentFitChecks":coverage.0,"minimumIndependentHeldoutChecks":coverage.1});
        if coverage.0<s.min_fit||coverage.1<s.min_check{
            return Ok(json!({"state":"insufficient-independent-visible-texture-coverage",
                "fitIndependentViews":train.len(),"heldoutIndependentViews":independent_check.len(),
                "independentCoverage":coverage_record,"controls":null}));
        }
        let n=s.controls;let stride=n.checked_add(3).ok_or("E_LIMIT: texture matrix stride")?;
        let extent=n.checked_mul(stride).ok_or("E_LIMIT: texture normal matrix")?;
        let memory=u64::try_from(extent)?.checked_mul(8).and_then(|v|v.checked_add(u64::try_from(n).ok()?.checked_mul(256)?))
            .ok_or("E_LIMIT: actual texture solve working matrix")?;
        b.reserve(memory)?;
        let mut matrix=vec![0.;extent];let mut basis=vec![0.;n];let mut previous=vec![0.;n];
        for row in &train{
            let weight=1./(row.pixels.len() as f64);
            for p in &row.pixels{
                fill_basis(s.degree,p.weights,&mut basis,&mut previous,b,c)?;
                for i in 0..n{
                    b.charge(u64::try_from(stride)?.checked_mul(4).ok_or("E_LIMIT: native texture matrix result work")?,c)?;
                    let weighted=basis[i]*weight;let offset=i*stride;
                    for k in 0..n{matrix[offset+k]+=weighted*basis[k];}
                    for k in 0..3{matrix[offset+n+k]+=weighted*p.rgb[k];}
                }
            }
        }
        let Some((controls,pivot))=solve(matrix,n,stride,s.minimum_pivot,b,c)?else{
            return Ok(json!({"state":"rank-deficient-texture-chart","fitIndependentViews":train.len(),
                "heldoutIndependentViews":independent_check.len(),"controls":null}));
        };
        // Do not clip unsupported color controls or claim a result outside
        // the acquisition's physically admitted [0,1] diffuse domain.
        if controls.iter().flatten().any(|v|!(0. ..=1.).contains(v)){
            return Ok(json!({"state":"unphysical-diffuse-texture-controls","controls":null}));
        }
        let mut maximum_fit=0f64;let mut maximum_check=0f64;
        let mut independent_current=Vec::new();let mut independent_next=Vec::new();
        if self.spatial_holdout{
            independent_current.resize(n,[0.;3]);independent_next.resize(n,[0.;3]);
        }
        for (heldout,partition,maximum) in [(false,&fit,&mut maximum_fit),(true,&check,&mut maximum_check)]{
            for row in partition{
                let uncertainty=self.views[row.capture].uncertainty;
                for p in &row.pixels{
                    let rgb:Rgb=if heldout&&self.spatial_holdout{
                        super::super::texture_preview::evaluate(&controls,s.degree,p.weights,&mut independent_current,&mut independent_next,b,c)?
                    }else{
                        fill_basis(s.degree,p.weights,&mut basis,&mut previous,b,c)?;
                        b.charge(u64::try_from(n)?.checked_mul(8).ok_or("E_LIMIT: actual texture candidate observation work")?,c)?;
                        std::array::from_fn(|k|(0..n).map(|j|controls[j][k]*basis[j]).sum::<f64>())
                    };
                    let error=(0..3).fold(0f64,|m,k|m.max((rgb[k]-p.rgb[k]).abs()));
                    // For a degree d Bernstein field with coefficients in
                    // [0,1], gradient in barycentric coordinates is at most
                    // d per direction. Include the outward localization
                    // error as well as color measurement uncertainty.
                    let observed=error+uncertainty+s.degree as f64*p.localization_error+
                        u64::try_from(n)? as f64*(s.degree as f64+1.)*128.*f64::EPSILON;
                    if !observed.is_finite(){return Ok(json!({"state":"unresolved-texture-evaluation-bound","controls":null}));}
                    *maximum=maximum.max(observed);
                }
            }
        }
        let state=if maximum_fit>s.fit_limit{"unresolved-mixed-or-unfitted-texture"}else if maximum_check>s.check_limit{
            "unresolved-independent-texture-disagreement"
        }else{"independently-supported-nonuniform-diffuse-chart"};
        let provenance=rows.iter().try_fold(0u64,|sum,row|->Result<u64>{
            let capture=&self.views[row.capture];
            capture.pins.iter().copied().chain([capture.root,capture.work]).try_fold(sum,|total,source|->Result<u64>{
                b.charge(u64::try_from(source.len())?.div_ceil(16)+1,c)?;
                total.checked_add(u64::try_from(source.len())?.checked_add(128).ok_or("E_LIMIT: retained measured texture source identity")?)
                    .ok_or_else(||"E_LIMIT: retained measured texture source identities".into())
            })
        })?;
        b.reserve(u64::try_from(rows.len())?.checked_mul(384).and_then(|v|v.checked_add(u64::try_from(n).ok()?.checked_mul(256)?))
            .and_then(|v|v.checked_add(1024)).and_then(|v|v.checked_add(provenance)).ok_or("E_LIMIT: retained texture receipt workspace")?)?;
        Ok(json!({"state":state,"controls":(state=="independently-supported-nonuniform-diffuse-chart").then_some(controls),
            "fitIndependentViews":train.len(),"heldoutIndependentViews":independent_check.len(),"independentCoverage":coverage_record,"actualRelativePivot":pivot,
            "maximumFitChannelResidualWithUncertainty":maximum_fit,"maximumHeldoutChannelResidualWithUncertainty":maximum_check,
            "views":rows.iter().map(|r|json!({"root":self.views[r.capture].root,"sourceWork":self.views[r.capture].work,
                "actualOriginalAndCapturePins":self.views[r.capture].pins,
                "visibleTexels":r.pixels.len(),"supportsWholeChart":r.supports_whole_chart,
                "partition":if self.views[r.capture].heldout{"heldout"}else{"fit"}})).collect::<Vec<_>>()}))
    }

    pub(super) fn finish(self,continue_hidden:bool,semantics:&Value,vertices:&[[f64;3]],triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.reserve(u64::try_from(self.faces.len())?.checked_mul(64).ok_or("E_LIMIT: native texture chart index")?)?;
        let mut charts=Vec::with_capacity(self.faces.len());let mut supported=0usize;
        for (face,rows) in self.faces.iter().enumerate(){
            let baseline=b.live_bytes;
            let mut result=self.chart(rows,b,c)?;
            result["face"]=json!(face);
            if result["state"]=="independently-supported-nonuniform-diffuse-chart"{supported+=1;}
            b.live_bytes=baseline;
            let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.charge(bytes.div_ceil(16)+1,c)?;b.reserve(bytes)?;charts.push(result);
        }
        let continuation=if continue_hidden{
            let settings=self.settings.completion.as_ref().ok_or("E_SCOPE: actual independently checked texture continuity enrollment")?;
            completion::apply(&self,&mut charts,semantics,vertices,triangles,settings,b,c)?
        }else{Value::Null};
        let inferred=usize::try_from(continuation["inferredFaces"].as_u64().unwrap_or(0))?;
        let total=supported.checked_add(inferred).ok_or("E_LIMIT: retained texture success count")?;
        let degree=self.settings.degree;
        b.reserve(u64::try_from(self.settings.controls)?.checked_mul(320).ok_or("E_LIMIT: texture Bernstein chart index")?)?;
        let mut exponents=Vec::new();
        for i in 0..=degree{for j in 0..=degree-i{b.charge(1,c)?;exponents.push([i,j,degree-i-j]);}}
        Ok(json!({"schema":"asterion.character-depth-diffuse-texture-field/1","surface":"per-face continuous triangular Bernstein",
            "state":if total==0{"unresolved"}else if total==charts.len(){"all-faces-supported"}else{"partially-supported"},
            "colorSpace":"linear-srgb","degree":degree,"controlExponents":exponents,"charts":charts,"continuation":continuation,
            "independentlyFittedFaces":supported,"independentlyCheckedInferredFaces":inferred,
            "scope":"calibrated independently supported diffuse field of the inferred shell; bounded continuation is inferred, and other optical properties remain unknown",
            "canonicalMutation":false}))
    }
}

fn fill_basis(degree:usize,weights:[f64;3],out:&mut [f64],old:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    out[0]=1.;
    for level in 1..=degree{
        let before=terms(level-1)?;
        b.charge(u64::try_from(terms(level)?)?.checked_mul(12).ok_or("E_LIMIT: refinement of triangular Bernstein basis")?,c)?;
        old[..before].copy_from_slice(&out[..before]);
        for i in 0..=level{for j in 0..=level-i{
            let k=level-i-j;let mut value=0.;
            if i>0{value+=weights[0]*old[indices(level-1,i-1,j)];}
            if j>0{value+=weights[1]*old[indices(level-1,i,j-1)];}
            if k>0{value+=weights[2]*old[indices(level-1,i,j)];}
            out[indices(level,i,j)]=value;
        }}
    }
    Ok(())
}
fn solve(mut matrix:Vec<f64>,n:usize,stride:usize,minimum:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<Rgb>,f64)>>{
    let mut smallest=f64::INFINITY;let mut greatest=0f64;
    let scale=(0..n).map(|i|matrix[i*stride+i]).fold(0f64,f64::max);
    if !scale.is_finite()||scale<=0.{return Ok(None);}
    for k in 0..n{
        b.charge(u64::try_from(n-k)?.checked_mul(8).ok_or("E_LIMIT: texture pivot search")?,c)?;
        let p=(k..n).max_by(|a,z|matrix[*a*stride+k].abs().total_cmp(&matrix[*z*stride+k].abs()))
            .ok_or("E_INVARIANT: actual texture pivot index")?;
        for j in k..stride{matrix.swap(k*stride+j,p*stride+j);}
        let diagonal=matrix[k*stride+k].abs();
        if !diagonal.is_finite()||diagonal<=minimum*scale{return Ok(None);}
        smallest=smallest.min(diagonal);greatest=greatest.max(diagonal);
        for i in k+1..n{
            b.charge(u64::try_from(stride-k)?.checked_mul(8).ok_or("E_LIMIT: texture matrix elimination")?,c)?;
            let factor=matrix[i*stride+k]/matrix[k*stride+k];
            for j in k+1..stride{let previous=matrix[k*stride+j];matrix[i*stride+j]-=factor*previous;}
        }
    }
    let mut controls=vec![[0.;3];n];
    for i in (0..n).rev(){
        b.charge(u64::try_from(n-i)?.checked_mul(16).ok_or("E_LIMIT: actual chart coefficient back-substitution")?,c)?;
        for k in 0..3{
            controls[i][k]=(matrix[i*stride+n+k]-(i+1..n).map(|j|matrix[i*stride+j]*controls[j][k]).sum::<f64>())/matrix[i*stride+i];
            if !controls[i][k].is_finite(){return Ok(None);}
        }
    }
    Ok((smallest/greatest>=minimum).then_some((controls,smallest/greatest)))
}
