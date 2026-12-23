//! Bounded realization of the existing E04 planar correspondence, signed
//! layer ordering and learned completion window. No scene, rig, camera,
//! or auxiliary visual engine is required.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{cell::{Cell as ValueCell,RefCell},collections::BTreeMap,mem::size_of,sync::atomic::AtomicBool};

type Point=[f64;2];
type Pixel=[f64;4];
const TILE:usize=24;
fn qty(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact native planar raster extent")?)?)}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite native planar raster value".into())}
fn array(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_SHAPE: actual planar raster array".into())}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{
    let row=array(v)?;
    if row.len()!=N{return Err("E_SHAPE: exact planar vector extent".into());}
    let mut out=[0.;N];for i in 0..N{out[i]=real(&row[i])?;}Ok(out)
}
fn extent(a:usize,z:usize)->Result<usize>{a.checked_mul(z).ok_or_else(||"E_LIMIT: actual planar raster cardinality".into())}
fn reserve(b:&mut Budget,n:usize,unit:usize)->Result<()>{b.reserve(u64::try_from(extent(n,unit)?)?)}
fn determinant(u:Point,v:Point)->f64{u[0]*v[1]-u[1]*v[0]}
fn subtract(a:Point,z:Point)->Point{[a[0]-z[0],a[1]-z[1]]}
fn triangle(v:&Value)->Result<[Point;3]>{
    let row=array(v)?;
    if row.len()!=3{return Err("E_SHAPE: concrete native planar facet".into());}
    Ok([vector(&row[0])?,vector(&row[1])?,vector(&row[2])?])
}

#[derive(Clone,Copy,PartialEq)]
enum PigmentLaw{Add,Multiply}
#[derive(Clone,Copy,PartialEq)]
pub(crate) struct Pigment{amount:[f64;3],law:PigmentLaw,linear:bool,clamp:bool}
impl Pigment{
    pub(crate) fn from_value(source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let candidates=array(source)?;
        let Some(first)=candidates.first()else{return Ok(None)};
        let law=match first["operator"].as_str(){Some("add")=>PigmentLaw::Add,Some("multiply")=>PigmentLaw::Multiply,
            _=>return Err("E_SCOPE: actual declared pigment operation".into())};
        let linear=match first["units"].as_str(){Some("linear-rgb")=>true,Some("srgb-unit")=>false,_=>return Err("E_SCOPE: authored pigment units".into())};
        let clamp=match first["boundary"].as_str(){Some("clamp")=>true,Some("reject")=>false,_=>return Err("E_SCOPE: authored pigment range policy".into())};
        let mut amount=[if matches!(law,PigmentLaw::Add){0.}else{1.};3];
        for source in candidates{
            b.charge(100,c)?;
            if source["units"]!=first["units"]||source["operator"]!=first["operator"]||source["boundary"]!=first["boundary"]
                ||candidates.len()>1&&!matches!((law,source["composition"].as_str()),(PigmentLaw::Add,Some("additive"))|(PigmentLaw::Multiply,Some("multiplicative"))){
                return Err("E_SCOPE: overlapping native pigment laws need compatible composition".into());
            }
            let values=array(&source["value"])?;
            if !matches!(values.len(),1|3){return Err("E_SHAPE: actual signed pigment channels".into());}
            for i in 0..3{
                let x=real(&values[if values.len()==1{0}else{i}])?;
                match law{PigmentLaw::Add=>amount[i]+=x,PigmentLaw::Multiply=>amount[i]*=x}
            }
        }
        Ok(Some(Self{amount,law,linear,clamp}))
    }
    pub(crate) fn is_identity(self)->bool{
        self.amount==[if self.law==PigmentLaw::Add{0.}else{1.};3]
    }
    pub(crate) fn apply(self,mut rgba:[f64;4])->Result<[f64;4]>{
        for k in 0..3{
            let x=(rgba[k]+1.)/2.;
            let x=if !self.linear{x}else if x<=0.04045{x/12.92}else{libm::pow((x+0.055)/1.055,2.4)};
            let x=match self.law{PigmentLaw::Add=>x+self.amount[k],PigmentLaw::Multiply=>x*self.amount[k]};
            if !x.is_finite()||!self.clamp&&!(0. ..=1.).contains(&x){return Err("E_EVIDENCE: original pigment leaves declared color domain".into());}
            let x=x.clamp(0.,1.);
            let x=if !self.linear{x}else if x<=0.0031308{12.92*x}else{1.055*libm::pow(x,1./2.4)-0.055};
            rgba[k]=2.*x-1.;
        }
        Ok(rgba)
    }
}
struct Cell<'a>{points:[Point;3],original:[Point;3],minimum:Point,maximum:Point,
    region:&'a str,layer:u64,opacity:f64,flow:Point,pigment:Option<Pigment>,pigment_count:usize}
struct Field<'a>{cells:Vec<Cell<'a>>,tile_map:Vec<Vec<usize>>,width:usize,height:usize,columns:usize}
impl<'a> Field<'a>{
    fn read(raw:&'a Value,width:usize,height:usize,cap:usize,minimum:f64,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let catalog=array(raw)?;
        if catalog.len()>cap{return Err("E_LIMIT: actual placed planar facet count".into());}
        reserve(b,catalog.len(),size_of::<Cell>())?;
        let columns=width.div_ceil(TILE);let tiles=extent(columns,height.div_ceil(TILE))?;
        reserve(b,tiles,48)?;
        let mut field=Self{cells:Vec::with_capacity(catalog.len()),tile_map:(0..tiles).map(|_|Vec::new()).collect(),width,height,columns};
        let bin=|v:f64,extent:usize|v.clamp(0.,(extent-1)as f64) as usize/TILE;
        for row in catalog{
            b.charge(128,c)?;
            let points=triangle(&row["points"])?;let original=triangle(&row["original"])?;
            let ab=subtract(points[1],points[0]);let ac=subtract(points[2],points[0]);let area=determinant(ab,ac);
            let old=determinant(subtract(original[1],original[0]),subtract(original[2],original[0]));
            if !area.is_finite()||!old.is_finite()||area.abs()<=minimum||old==0.||area.is_sign_positive()!=old.is_sign_positive(){
                return Err("E_EVIDENCE: native planar warp changed original facet orientation".into());
            }
            let region=row["region"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: signed native artwork region")?;
            let layer=row["layer"].as_u64().ok_or("E_BINDING: declared independent original layer order")?;
            let opacity=real(&row["opacity"])?;
            if !(0. ..=1.).contains(&opacity){return Err("E_TYPE: authorized native layer opacity".into());}
            let flow=vector(&row["flow"])?;
            let pigment=Pigment::from_value(&row["pigment"],b,c)?;
            let pigment_count=array(&row["pigment"])?.len();
            let cell=field.cells.len();
            let minimum=std::array::from_fn(|k|points.iter().map(|p|p[k]).fold(f64::INFINITY,f64::min));
            let maximum=std::array::from_fn(|k|points.iter().map(|p|p[k]).fold(f64::NEG_INFINITY,f64::max));
            field.cells.push(Cell{points,original,minimum,maximum,region,layer,opacity,flow,pigment,pigment_count});
            // One-cell halo is conservative at exact tile boundaries.
            let bounds=|k:usize,size:usize|(bin(minimum[k].floor()-1.,size),bin(maximum[k].ceil()+1.,size));
            let (x,z)=bounds(0,width);let (a,y)=bounds(1,height);
            for row in a..=y{for col in x..=z{
                b.charge(8,c)?;b.reserve(2*size_of::<usize>()as u64)?;
                field.tile_map[row*columns+col].push(cell);
            }}
        }
        // Sort each already-budgeted tile by complete layer order, then by
        // original cell ordinal. An occluder encountered first must never
        // hide incompatible same-depth lower regions from the ray observer.
        // Sorting is in place; charge the comparison work at the tile
        // construction boundary rather than allocating a per-pixel map.
        let cells=&field.cells;
        for tile in &mut field.tile_map{
            if tile.len()>1{
                let levels=u64::from(usize::BITS-tile.len().leading_zeros());
                let work=u64::try_from(tile.len())?.checked_mul(levels).and_then(|n|n.checked_mul(32))
                    .ok_or("E_LIMIT: actual planar tile depth ordering work")?;
                b.charge(work,c)?;
                tile.sort_unstable_by_key(|&i|(cells[i].layer,i));
            }
        }
        Ok(field)
    }
    /// A frame with no warp still has to admit its actual semantic layer
    /// order. Only tiles containing incompatible same-depth declarations
    /// need pixel readback; benign repeated tessellation and disjoint
    /// depths do not turn an exact retained image into a generated frame.
    fn verify_unwarped_order(&self,b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (index,tile) in self.tile_map.iter().enumerate(){
            b.charge(16,c)?;
            let mut possible_conflict=false;
            for pair in tile.windows(2){
                b.charge(48,c)?;
                let a=&self.cells[pair[0]];let z=&self.cells[pair[1]];
                if a.layer==z.layer&&(a.region!=z.region||a.opacity!=z.opacity||a.flow!=z.flow||
                    a.pigment!=z.pigment||a.pigment_count!=z.pigment_count||a.points!=a.original||z.points!=z.original){
                    possible_conflict=true;break;
                }
            }
            if !possible_conflict{continue;}
            let x=(index%self.columns)*TILE;let y=(index/self.columns)*TILE;
            for row in y..y.saturating_add(TILE).min(self.height){
                for column in x..x.saturating_add(TILE).min(self.width){
                    b.charge(16,c)?;
                    self.hit([column as f64,row as f64],b,c)?;
                }
            }
        }
        Ok(())
    }
    fn hit(&self,p:Point,b:&mut Budget,c:&AtomicBool)->Result<Option<(&Cell<'a>,[f64;3])>>{
        self.trace_under(p,None,false,b,c)
    }
    /// Keep validating all coincident geometric declarations, but do not
    /// let a zero-opacity layer own flat source paint or block a visible ray.
    fn visible_under(&self,p:Point,before:Option<u64>,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<(&Cell<'a>,[f64;3])>>{
        self.trace_under(p,before,true,b,c)
    }
    fn trace_under(&self,p:Point,before:Option<u64>,visible_only:bool,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<(&Cell<'a>,[f64;3])>>{
        if p.iter().any(|v|!v.is_finite())||p[0]<0.||p[1]<0.||p[0]>(self.width-1)as f64||p[1]>(self.height-1)as f64{return Ok(None);}
        let tile=(p[1]as usize/TILE)*self.columns+p[0]as usize/TILE;
        let mut result:Option<(&Cell<'a>,[f64;3])>=None;
        let mut visible=None;
        for i in &self.tile_map[tile]{
            b.charge(32,c)?;
            let cell=&self.cells[*i];
            if before.is_some_and(|top|cell.layer>=top){continue;}
            // Exact axis extrema precede tolerant floating barycentrics,
            // so clipping the bin catalog cannot create a false hole.
            if (0..2).any(|k|p[k]<cell.minimum[k]||p[k]>cell.maximum[k]){continue;}
            let Some(bary)=crate::native_geometry::planar_material_weights(p,cell.points,b,c)?else{continue;};
            if let Some((prior,_))=result{
                if prior.layer>cell.layer{continue;}
                if prior.layer==cell.layer{
                    b.charge(u64::try_from(prior.region.len().max(cell.region.len()))?.div_ceil(8)+1,c)?;
                    if prior.region!=cell.region||prior.opacity!=cell.opacity||prior.flow!=cell.flow
                        ||prior.pigment!=cell.pigment||prior.pigment_count!=cell.pigment_count{
                        return Err("E_EVIDENCE: coincident planar coverage needs coherent owner layer order and material state".into());
                    }
                    let trivial=(prior.points==prior.original&&cell.points==cell.original)
                        ||(prior.points==cell.points&&prior.original==cell.original);
                    if !trivial&&!crate::native_geometry::planar_inverse_maps_agree(
                        p,[prior.points,cell.points],[prior.original,cell.original],[prior.flow,cell.flow],b,c)?{
                        return Err("E_EVIDENCE: one artwork layer has conflicting inverse material coordinates".into());
                    }
                    continue;
                }
            }
            result=Some((cell,bary));
            if cell.opacity>0.{visible=result;}
        }
        Ok(if visible_only{visible}else{result})
    }
}

struct Media<'a>{values:&'a [Value],width:usize,height:usize,channels:usize,frames:usize,plane:usize}
impl<'a> Media<'a>{
    fn read(v:&'a Value,shape:[usize;5],original:bool)->Result<Self>{
        let actual=array(&v["shape"])?;
        let reduced=[shape[0],shape[1],shape[3],shape[4]];
        let dimensions=if original{reduced.as_slice()}else{shape.as_slice()};
        if actual.len()!=dimensions.len()||actual.iter().zip(dimensions).any(|(a,z)|a.as_u64()!=Some(*z as u64)){
            return Err("E_SHAPE: actual planar source/learned completion tensor layout".into());
        }
        let [_,channels,frames,height,width]=shape;
        let plane=extent(height,width)?;
        let values=array(&v["values"])?;
        if values.len()!=extent(extent(channels,frames)?,plane)?{return Err("E_SHAPE: all actual planar raster values".into());}
        Ok(Self{values,width,height,channels,frames,plane})
    }
    fn pixel(&self,f:usize,x:usize,y:usize)->Result<Pixel>{
        let mut values=[1.;4];
        for (k,out) in values.iter_mut().enumerate().take(self.channels){
            *out=real(&self.values[(k*self.frames+f)*self.plane+y*self.width+x])?;
            if !(-1.000001..=1.000001).contains(out){return Err("E_SCOPE: actual retained signed-unit native pixels".into());}
        }
        Ok(values)
    }
}
/// Borrow the exact independently reopened source-plane bytes from the
/// enrolled program. They are authenticated original material, not outputs
/// of the learned continuation or observations of the flattened cover.
struct OriginalPlane<'a>{rect:[usize;4],hex:Option<&'a [u8]>,sha:&'a str,inverse:Option<&'a Value>,partial:bool}
type OriginalPlanes<'a>=BTreeMap<(&'a str,u64),OriginalPlane<'a>>;
fn hex_nibble(v:u8)->Option<u8>{match v{b'0'..=b'9'=>Some(v-b'0'),b'a'..=b'f'=>Some(v-b'a'+10),_=>None}}
fn sha_text(value:&Value)->Option<&str>{
    value.as_str().filter(|v|v.len()==64&&v.bytes().all(|c|hex_nibble(c).is_some()))
}
fn original_planes<'a>(program:&'a Value,input:&Value,field:&Field<'_>,channels:usize,b:&mut Budget,c:&AtomicBool)->Result<OriginalPlanes<'a>>{
    let mut planes=BTreeMap::new();
    let Some(catalog)=program.get("originalRenderPlanes")else{return Ok(planes);};
    let (Some(source),Some(authority))=(sha_text(&input["source"]["sourceSha256"]),sha_text(&input["source"]["originalLayerAuthority"]))
        else{return Ok(planes);};
    let scopes=array(catalog)?;
    if channels!=4||scopes.len()>64{return Err("E_SCOPE: admitted RGBA original composition population".into());}
    let mut selected=None;
    for scope in scopes{
        b.charge(96,c)?;
        if sha_text(&scope["artworkSha256"])==Some(source)&&sha_text(&scope["authoritySha256"])==Some(authority){
            if selected.replace(scope).is_some(){return Err("E_BINDING: a unique independently authored original composition".into());}
        }
    }
    let Some(scope)=selected else{return Ok(planes);};
    let entries=array(&scope["planes"])?;
    if entries.is_empty()||entries.len()>field.cells.len(){
        return Err("E_SCOPE: independent original planes must bind actual native facets".into());
    }
    reserve(b,entries.len(),256)?;
    let mut sha_seen=std::collections::BTreeSet::new();
    for row in entries{
        b.charge(96,c)?;
        let region=row["region"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: observed original region")?;
        let layer=row["layer"].as_u64().ok_or("E_BINDING: observed original layer order")?;
        let inverse=row.get("inverseCompositing");
        let partial=row["partialMaterial"]==true;
        let sha=match inverse{
            Some(proof) if row["sourceSha256"].is_null()&&proof["schema"]=="asterion.native-independent-inverse-composited-layer/1"
                &&proof["derivedSha256"]==row["derivedSha256"]&&proof["observedOriginalPixels"]==false
                &&(if partial{proof["fitStatus"]=="unique-support-partial-rgba8"
                        &&proof["heldOutStatus"]=="exact-known-material-and-compatible-unknown-support"
                        &&proof["knownMaterialTexels"].as_u64().unwrap_or(0)>0&&proof["unknownMaterialTexels"].as_u64().unwrap_or(0)>0}
                    else{proof["fitStatus"]=="unique-rgba8-before-holdout"&&proof["heldOutStatus"]=="exact-independent-composite"})=>{
                sha_text(&row["derivedSha256"])
            },
            None if !partial&&row["derivedSha256"].is_null()=>sha_text(&row["sourceSha256"]),
            _=>return Err("E_BINDING: separately reconstructed appearance cannot claim an original layer source".into()),
        }.filter(|v|*v!=source&&*v!=authority).ok_or("E_BINDING: independent original or separately calibrated native layer identity")?;
        let dimensions=array(&row["rect"])?;
        if dimensions.len()!=4{return Err("E_SHAPE: exact observed original retention rectangle".into());}
        let [x,y,w,h]=[qty(&dimensions[0])?,qty(&dimensions[1])?,qty(&dimensions[2])?,qty(&dimensions[3])?];
        let borrow=match row.get("borrowVerifiedDisjointComposite"){
            None=>false,
            Some(flag) if flag==true&&inverse.is_none()&&row["rgbaHex"].is_null()=>true,
            _=>return Err("E_SCOPE: only a complete verified disjoint original may borrow its flattened raster".into()),
        };
        let hex=if borrow{None}else{Some(row["rgbaHex"].as_str().ok_or("E_SHAPE: actual enrolled RGBA plane bytes")?.as_bytes())};
        let needed=extent(extent(w,h)?,8)?;
        if w==0||h==0||x.checked_add(w).map_or(true,|v|v>field.width)||y.checked_add(h).map_or(true,|v|v>field.height)
            ||hex.is_some_and(|bytes|needed!=bytes.len()){return Err("E_SCOPE: original plane bytes must match its exact canvas support".into());}
        let mut owns=false;
        for cell in &field.cells{
            b.charge(8,c)?;
            if cell.region==region&&cell.layer==layer{owns=true;break;}
        }
        if !owns||!sha_seen.insert(sha)||planes.insert((region,layer),OriginalPlane{rect:[x,y,w,h],hex,sha,inverse,partial}).is_some(){
            return Err("E_BINDING: original material needs distinct source custody and exact enrolled layer".into());
        }
    }
    Ok(planes)
}
impl OriginalPlane<'_>{
    /// Direct original/independently calibrated texel, before filtering.
    /// A known transparent texel is different from an unresolved texel.
    fn tap(&self,p:[usize;2],source:&Media<'_>,original:&Field<'_>,chart:&Cell<'_>,
        b:&mut Budget,c:&AtomicBool)->Result<Option<Pixel>>{
        b.charge(32,c)?;
        let [x,y,w,h]=self.rect;
        let [sx,sy]=p;
        if sx<x||sy<y||sx>=x+w||sy>=y+h{return Ok(Some([-1.;4]));}
        if let Some(hex)=self.hex{
            let offset=((sy-y)*w+sx-x)*8;
            let mut raw=[0_u8;4];
            for (k,v) in raw.iter_mut().enumerate(){
                let hi=hex_nibble(hex[offset+2*k]).ok_or("E_BINDING: exact authenticated plane byte")?;
                let lo=hex_nibble(hex[offset+2*k+1]).ok_or("E_BINDING: exact authenticated plane byte")?;
                *v=(hi<<4)|lo;
            }
            if self.partial&&raw==[255,1,254,0]{return Ok(None);}
            Ok(Some(raw.map(|byte|f64::from(byte)/127.5-1.)))
        }else{
            // Independent source-layer replay proved there is no competing
            // owner at a lattice centre. Never borrow a neighbour's RGB.
            let Some((owner,_))=original.visible_under([sx as f64,sy as f64],None,b,c)? else {return Ok(Some([-1.;4]));};
            if owner.region!=chart.region||owner.layer!=chart.layer{return Ok(Some([-1.;4]));}
            Ok(Some(source.pixel(0,sx,sy)?))
        }
    }

    fn sample(&self,p:Point,source:&Media<'_>,original:&Field<'_>,chart:&Cell<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<(Pixel,bool,bool)>>{
        b.charge(64,c)?;
        if p.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: finite independently observed planar material tap".into());}
        let [x,y,w,h]=self.rect;
        if p[0]<=x as f64-1.||p[1]<=y as f64-1.||p[0]>=(x+w)as f64||p[1]>=(y+h)as f64{return Ok(Some(([-1.;4],false,false)));}
        let low=p.map(f64::floor);
        let fraction=[p[0]-low[0],p[1]-low[1]];
        let mut sampled=[0.;4];let mut opaque=true;let mut has_ink=false;
        for dy in 0..2{for dx in 0..2{
            let wx=if dx==0{1.-fraction[0]}else{fraction[0]};
            let wy=if dy==0{1.-fraction[1]}else{fraction[1]};
            if wx<=0.||wy<=0.{continue;}
            let weight=wx*wy;
            let sx=low[0]+dx as f64;let sy=low[1]+dy as f64;
            let px=if sx<0.||sy<0.{[-1.;4]}else{
                let Some(tap)=self.tap([sx as usize,sy as usize],source,original,chart,b,c)?else{return Ok(None);};
                tap
            };
            opaque&=px[3]==1.;has_ink|=px[3]>-1.;
            let rgba=premultiplied(px,4);
            for k in 0..4{sampled[k]+=weight*rgba[k];}
        }}
        Ok(Some((straight_material(sampled),opaque,has_ink)))
    }
}
fn complete_planes(planes:&OriginalPlanes<'_>,field:&Field<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if planes.is_empty(){return Ok(false);}
    for cell in &field.cells{
        b.charge(16,c)?;
        if !planes.contains_key(&(cell.region,cell.layer)){return Ok(false);}
    }
    Ok(true)
}
/// A read-only native ray pass acquires *which* owned material may need
/// completion. Unknown RGBA is allowed to expose lower candidates for
/// discovery; these provisional transparent values cannot be emitted.
struct LayerDemand{
    regions:RefCell<BTreeMap<String,u64>>,
    canvas:ValueCell<bool>,
    maximum_regions:usize,
}
impl LayerDemand{
    fn layer(&self,cell:&Cell<'_>)->Result<()>{
        if cell.region.len()>256{return Err("E_BINDING: exact learned material region name".into());}
        let mut known=self.regions.borrow_mut();
        if let Some(depth)=known.get(cell.region){
            if *depth!=cell.layer{return Err("E_CONFLICT: one learned rest material owns conflicting native layers".into());}
            return Ok(());
        }
        if known.len()>=self.maximum_regions{return Err("E_LIMIT: actual unresolved visible material population".into());}
        known.insert(cell.region.to_owned(),cell.layer);Ok(())
    }
}

/// A decoded layer candidate has its own file-owned conditioned invocation.
/// Its pixels are task-local estimates, never isolated original observations.
struct Completion<'a>{
    scene:Option<Media<'a>>,
    layers:BTreeMap<&'a str,(u64,Media<'a>)>,
    rest_anchor:bool,
    temporal_material:bool,
    sparse_layer_demand:bool,
    prefer_local_chart:bool,
    mixed_filter_support:bool,
    demand:Option<LayerDemand>,
}
impl<'a> Completion<'a>{
    fn read(value:&'a Value,shape:[usize;5],original:&Field<'_>,bound:usize,complete_original:bool,rest_anchor:bool,temporal_material:bool,
        prefer_local_chart:bool,mixed_filter_support:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let scene=if value["authority"]=="complete-original-material-no-completion"{
            if !complete_original||value["shape"]!=json!(shape)||!value["values"].is_null()||!value["layerBank"].is_null(){
                return Err("E_BINDING: absent generated completion needs exact independently observed source-layer coverage".into());
            }
            None
        }else{Some(Media::read(value,shape,false)?)};
        let mut layers=BTreeMap::new();
        if let Some(bank)=value.get("layerBank").filter(|bank|!bank.is_null()){
            let expected=if temporal_material{"asterion.native-planar-learned-layer-bank/3"}
                else if rest_anchor{"asterion.native-planar-learned-layer-bank/2"}else{"asterion.native-planar-learned-layer-bank/1"};
            if bank["schema"]!=expected||rest_anchor&&bank["materialCoordinateDomain"]!="original-rest-canvas"||
                temporal_material&&!bank["anchorFrame"].is_null()||rest_anchor&&!temporal_material&&bank["anchorFrame"]!=0{
                return Err("E_TYPE: actual independently enrolled learned layer candidate coordinate domain and anchor".into());
            }
            let mut layer_shape=shape;
            if rest_anchor&&!temporal_material{layer_shape[2]=1;}
            let rows=array(&bank["regions"])?;
            if rows.is_empty()||rows.len()>bound{return Err("E_LIMIT: admitted learned planar material regions".into());}
            reserve(b,rows.len(),512)?;
            let mut invocations=std::collections::BTreeSet::new();
            for row in rows{
                b.charge(96,c)?;
                let id=row["region"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_BINDING: exact learned material region")?;
                let depth=row["layer"].as_u64().ok_or("E_BINDING: exact learned material layer")?;
                let proof=row["conditionDigest"].as_str().filter(|sha|sha.len()==64&&sha.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))
                    .ok_or("E_BINDING: distinct actual material conditioning digest")?;
                let mut owns_region=false;
                for cell in &original.cells{
                    b.charge(8,c)?;
                    if cell.region==id&&cell.layer==depth{owns_region=true;break;}
                }
                if !owns_region||!invocations.insert(proof)||layers.insert(id,(depth,Media::read(&row["media"],layer_shape,false)?)).is_some(){
                    return Err("E_BINDING: one separately conditioned candidate per original native layer".into());
                }
            }
        }
        let sparse_layer_demand=value["ownedLayerDemand"]==true;
        if sparse_layer_demand&&(!rest_anchor||temporal_material||bound==0){
            return Err("E_BINDING: sparse source-ray demand requires its admitted stable rest material model".into());
        }
        let rest_anchor=rest_anchor&&!layers.is_empty();
        Ok(Self{scene,layers,rest_anchor,temporal_material,sparse_layer_demand,prefer_local_chart,
            mixed_filter_support,demand:None})
    }
    fn pixel(&self,frame:usize,x:usize,y:usize)->Result<Pixel>{
        if let Some(demand)=&self.demand{demand.canvas.set(true);return Ok([-1.;4]);}
        self.scene.as_ref().ok_or("E_EVIDENCE: original-only planar renderer encountered unobserved material")?.pixel(frame,x,y)
    }
    fn layer(&self,cell:&Cell<'_>,original:&Field<'_>,rest:Point,frame:usize,x:usize,y:usize,
        b:&mut Budget,c:&AtomicBool)->Result<(Pixel,bool)>{
        b.charge(48,c)?;
        if let Some(demand)=&self.demand{demand.layer(cell)?;return Ok(([-1.;4],false));}
        match self.layers.get(cell.region){
            Some((depth,layer)) if *depth==cell.layer=>{
                let pixel=if self.rest_anchor{anchored_layer_pixel(layer,original,cell,rest,
                    if self.temporal_material{frame}else{0},b,c)?}
                    else{layer.pixel(frame,x,y)?};
                Ok((pixel,true))
            },
            None if self.layers.is_empty()&&!self.sparse_layer_demand=>Ok((self.pixel(frame,x,y)?,false)),
            _=>Err("E_BINDING: unresolved visible layer has no separately conditioned native completion".into())
        }
    }
}
fn anchored_layer_pixel(anchor:&Media<'_>,original:&Field<'_>,chart:&Cell<'_>,p:Point,frame:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Pixel>{
    if !chart_support(original,Some(chart),p,b,c)?{
        return Err("E_EVIDENCE: posed learned material does not project inside its own original rest chart".into());
    }
    let [x,y]=p.map(|v|v.floor() as usize);
    let [u,v]=[p[0]-x as f64,p[1]-y as f64];
    let mut pixel=[0.;4];let mut support=0.;
    for (dx,dy,w) in [(0,0,(1.-u)*(1.-v)),(1,0,u*(1.-v)),(0,1,(1.-u)*v),(1,1,u*v)]{
        if w==0.{continue;}
        let tap=[(x+dx).min(anchor.width-1),(y+dy).min(anchor.height-1)];
        let point=tap.map(|q|q as f64);
        if (p!=point&&!chart_step(original,chart,p,point,b,c)?)||chart_owner(original,chart,point,b,c)?.is_none(){continue;}
        b.charge(32,c)?;
        let color=premultiplied(anchor.pixel(frame,tap[0],tap[1])?,anchor.channels);
        for k in 0..4{pixel[k]+=w*color[k];}
        support+=w;
    }
    if support<=0.{return Err("E_EVIDENCE: learned rest material has no connected original filter support".into());}
    Ok(straight_material(pixel.map(|x|x/support)))
}
/// A local, reference-conditioned material estimate in the original chart.
/// No occluder RGB or scene-level prediction enters the fit. Two nonparallel
/// two-sided chords must independently predict the same premultiplied value.
/// This is an appearance hypothesis, not a reconstruction certificate.
#[derive(Clone, Copy)]
struct LocalMaterial { radius: usize, disagreement: f64, pattern:Option<LocalPattern> }
#[derive(Clone,Copy)]
struct LocalPattern{radius:isize,search:usize,contrast:f64,residual:f64}
impl LocalPattern{
    fn read(value:&Value)->Result<Self>{
        let r=qty(&value["patchRadiusPx"])?;let search=qty(&value["maximumDonorSearchSites"])?;
        let contrast=real(&value["minimumPremultipliedTextureContrast"])?;
        let residual=real(&value["maximumPremultipliedPatchResidual"])?;
        if value["schema"]!="asterion.native-registered-source-pattern-policy/1"||!(1..=4).contains(&r)
            ||!(16..=1089).contains(&search)||contrast<=0.||contrast>0.25||residual<=0.||residual>0.25{
            return Err("E_SCOPE: observed texture recurrence needs signed donor and residual bounds".into());
        }
        Ok(Self{radius:isize::try_from(r)?,search,contrast,residual})
    }
}

fn premultiplied(value:Pixel,channels:usize)->Pixel{
    let a=signed_alpha(value,channels);
    [a*value[0],a*value[1],a*value[2],a]
}
fn straight_material(value:Pixel)->Pixel{
    let a=value[3].clamp(0.,1.);
    let rgb: [f64;3]=if a==0.{[-1.;3]}else{std::array::from_fn(|k|(value[k]/a).clamp(-1.,1.))};
    [rgb[0],rgb[1],rgb[2],2.*a-1.]
}
fn chart_owner<'f,'a>(field:&'f Field<'a>,chart:&Cell<'_>,point:Point,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<&'f Cell<'a>>>{
    // Exclude higher layers without treating their RGB as source material.
    Ok(field.visible_under(point,chart.layer.checked_add(1),b,c)?.map(|(owner,_)|owner)
        .filter(|owner|owner.layer==chart.layer&&owner.region==chart.region))
}
fn chart_support(field:&Field<'_>,chart:Option<&Cell<'_>>,point:Point,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if point.iter().any(|v|!v.is_finite())||point[0]<0.||point[1]<0.
        ||point[0]>(field.width-1)as f64||point[1]>(field.height-1)as f64{return Ok(false);}
    match chart{
        Some(chart)=>Ok(chart_owner(field,chart,point,b,c)?.is_some()),
        // No explicit background surface exists. A canvas-space estimate may
        // cross the footprint, but every endpoint must lie outside all layers.
        None=>Ok(true),
    }
}
/// A same-name facet on the far side of a subpixel gap does not authorize
/// a material chord. Traverse a fine source tessellation only where the
/// exact original layer covers the entire sampling step with real seams.
fn chart_step(field:&Field<'_>,chart:&Cell<'_>,a:Point,z:Point,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(left)=chart_owner(field,chart,a,b,c)?else{return Ok(false);};
    let Some(right)=chart_owner(field,chart,z,b,c)?else{return Ok(false);};
    let common=std::ptr::eq(left,right)||left.points==right.points;
    let stable=|cell:&Cell<'_>|cell.region==chart.region&&cell.opacity==left.opacity&&cell.points==cell.original
        &&cell.flow==[0.;2]&&cell.pigment.is_none();
    // All callers walk neighbouring source pixel centers. A unit corridor
    // can intersect at most four source bins; including the tile halo is
    // deliberately conservative, and exact segment clipping prunes it.
    if (0..2).any(|axis|(a[axis]-z[axis]).abs()>1.){return Ok(false);}
    b.with_live_scope(|b|{
        let lower:Point=std::array::from_fn(|k|a[k].min(z[k]));
        let upper:Point=std::array::from_fn(|k|a[k].max(z[k]));
        const CAP:usize=64;
        reserve(b,CAP,size_of::<usize>()+2*size_of::<[Point;3]>())?;
        let mut ids=[usize::MAX;CAP];let mut count=0;
        let mut admitted=[[[0.;2];3];CAP];let mut accepted=0;
        let mut blockers=[[[0.;2];3];CAP];let mut blocked=0;
        for y in (lower[1]as usize/TILE)..=(upper[1]as usize/TILE){
            for x in (lower[0]as usize/TILE)..=(upper[0]as usize/TILE){
                for &id in &field.tile_map[y*field.columns+x]{
                    b.charge(32,c)?;
                    let candidate=&field.cells[id];
                    if candidate.layer!=chart.layer || (0..2).any(|k|candidate.minimum[k]>upper[k]||candidate.maximum[k]<lower[k]){
                        continue;
                    }
                    b.charge(u64::try_from(count)?,c)?;
                    if ids[..count].contains(&id){continue;}
                    if count==CAP{return Ok(false);}
                    ids[count]=id;count+=1;
                    if stable(candidate){
                        if !common{admitted[accepted]=candidate.points;accepted+=1;}
                    }else{
                        blockers[blocked]=candidate.points;blocked+=1;
                    }
                }
            }
        }
        if common&&stable(left){
            if blocked==0{return Ok(true);}
            return crate::native_geometry::exact_planar_chart_segment([a,z],&[left.points],&blockers[..blocked],b,c);
        }
        crate::native_geometry::exact_planar_chart_segment([a,z],&admitted[..accepted],&blockers[..blocked],b,c)
    })
}
fn isolated_lattice(field:&Field<'_>,source:&Media<'_>,chart:Option<&Cell<'_>>,xy:[usize;2],
    b:&mut Budget,c:&AtomicBool)->Result<Option<Pixel>>{
    b.charge(40,c)?;
    let p=xy.map(|v|v as f64);
    let owner=field.visible_under(p,None,b,c)?;
    match (owner,chart){
        (Some((owner,_)),Some(chart)) if owner.region==chart.region&&owner.layer==chart.layer&&owner.opacity==1.=>{
            let value=source.pixel(0,xy[0],xy[1])?;
            if signed_alpha(value,source.channels)<1.&&field.visible_under(p,Some(owner.layer),b,c)?.is_some(){
                return Ok(None);
            }
            return Ok(Some(premultiplied(value,source.channels)));
        }
        (None,None)=>{},
        _=>return Ok(None),
    }
    let value=source.pixel(0,xy[0],xy[1])?;
    Ok(Some(premultiplied(value,source.channels)))
}
fn material_anchor(field:&Field<'_>,source:&Media<'_>,chart:Option<&Cell<'_>>,xy:[usize;2],direction:[isize;2],
    radius:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Pixel)>>{
    for r in 1..=radius{
        b.charge(24,c)?;
        let delta=direction.map(|v|v*r as isize);
        let (Some(x),Some(y))=(xy[0].checked_add_signed(delta[0]),xy[1].checked_add_signed(delta[1]))
            else{return Ok(None);};
        if x>=source.width||y>=source.height{return Ok(None);}
        if let Some(chart)=chart{
            let end=[x as f64,y as f64];
            let start=[end[0]-direction[0]as f64,end[1]-direction[1]as f64];
            if !chart_step(field,chart,start,end,b,c)?{return Ok(None);}
        }
        if let Some(sample)=isolated_lattice(field,source,chart,[x,y],b,c)?{return Ok(Some((r,sample)));}
    }
    Ok(None)
}
const MATERIAL_CHORD:u8=1;
const MATERIAL_NONCOLLINEAR:u8=2;
const MATERIAL_PATTERN:u8=4;
const MATERIAL_MIXED_FOOTPRINT:u8=8;

#[derive(Clone,Copy)]
struct MaterialWitness{offset:[i32;2],sample:Pixel}
const EMPTY_WITNESS:MaterialWitness=MaterialWitness{offset:[0;2],sample:[0.;4]};

/// Convex interpolation at the query (the origin) uses exact bounded lattice
/// determinants. Strict positive barycentrics reject extrapolation and
/// edge-only candidates even when they happen to predict an admissible color.
fn enclosed_material(points:[MaterialWitness;3])->Option<Pixel>{
    let [a,z,q]=points.map(|w|w.offset);
    let cross=|v:[i32;2],u:[i32;2]|v[0]*u[1]-v[1]*u[0];
    let numerators=[cross(z,q),cross(q,a),cross(a,z)];
    let sum=numerators.iter().sum::<i32>();
    if sum==0||numerators.iter().any(|w|*w==0||w.signum()!=sum.signum()){return None;}
    Some(std::array::from_fn(|ch|(0..3).map(|i|f64::from(numerators[i])*points[i].sample[ch]).sum::<f64>()/f64::from(sum)))
}

fn stencil_agreement(witnesses:&[MaterialWitness],chord:Option<Pixel>,disagreement:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Pixel>>{
    if witnesses.len()<6{return Ok(None);}
    if witnesses.len()>16{return Err("E_LIMIT: bounded native planar stencil witness count".into());}
    // Each admitted stencil has at most two measurements in each of the
    // eight directional sectors, so all triangles and masks fit this fixed
    // scratch. Evaluate all enclosing estimates, not merely a good pair.
    let mut masks=[0_u16;560];let mut used=0usize;let mut separate=false;
    let mut min=chord.unwrap_or([f64::INFINITY;4]);
    let mut max=chord.unwrap_or([f64::NEG_INFINITY;4]);
    let mut sum=[0.;4];
    for i in 0..witnesses.len(){for j in i+1..witnesses.len(){for k in j+1..witnesses.len(){
        b.charge(32,c)?;
        let Some(value)=enclosed_material([witnesses[i],witnesses[j],witnesses[k]])else{continue;};
        let mask=(1_u16<<i)|(1_u16<<j)|(1_u16<<k);
        if !separate{
            b.charge(u64::try_from(used)?,c)?;
            separate=masks[..used].iter().any(|old|*old&mask==0);
        }
        masks[used]=mask;used+=1;
        for ch in 0..4{
            min[ch]=min[ch].min(value[ch]);max[ch]=max[ch].max(value[ch]);
            if max[ch]-min[ch]>disagreement{return Ok(None);}
            sum[ch]+=value[ch];
        }
    }}}
    Ok(separate.then(||sum.map(|v|v/used as f64)))
}

/// Find non-collinear, genuinely observed isolated samples by walking the
/// retained source chart. Unlike straight opposing rays, a valid local path
/// can bend around a cut-out. Walks never cross an unproved chart edge; a
/// failed walk does not turn the sample into a hidden observation.
fn local_material_stencil(field:&Field<'_>,source:&Media<'_>,chart:Option<&Cell<'_>>,xy:[usize;2],
    model:LocalMaterial,chord:Option<Pixel>,b:&mut Budget,c:&AtomicBool)->Result<Option<Pixel>>{
    b.with_live_scope(|b|->Result<Option<Pixel>>{
        let side=2*model.radius+1;
        let occupancy=extent(side,side)?;
        let radius=i32::try_from(model.radius)?;
        reserve(b,occupancy,size_of::<[i32;2]>()+2)?;
        b.reserve(8192)?;
        let mut visited=Vec::new();visited.try_reserve_exact(occupancy)?;visited.resize(occupancy,false);
        let mut queue=Vec::new();queue.try_reserve_exact(occupancy)?;
        let index=|offset:[i32;2]|->usize{(offset[1]+radius)as usize*side+(offset[0]+radius)as usize};
        visited[index([0,0])]=true;
        queue.push([0,0]);
        let mut sectors=[0usize;9];
        let mut witnesses=[EMPTY_WITNESS;16];let mut count=0usize;
        let mut cursor=0;
        let at=|offset:[i32;2]|->Option<[usize;2]>{
            let x=xy[0].checked_add_signed(offset[0]as isize)?;
            let y=xy[1].checked_add_signed(offset[1]as isize)?;
            (x<source.width&&y<source.height).then_some([x,y])
        };
        while cursor<queue.len()&&count<witnesses.len(){
            let from=queue[cursor];cursor+=1;
            let source_from=at(from).ok_or("E_INVARIANT: admitted original material stencil location")?;
            for [dx,dy] in [[-1,0],[1,0],[0,-1],[0,1],[-1,-1],[-1,1],[1,-1],[1,1]]{
                b.charge(16,c)?;
                let dest=[from[0]+dx,from[1]+dy];
                if dest.iter().any(|v|v.abs()>radius){continue;}
                let ix=index(dest);
                if visited[ix]{continue;}
                let Some(source_dest)=at(dest)else{continue;};
                if let Some(chart)=chart{
                    if !chart_step(field,chart,source_from.map(|v|v as f64),source_dest.map(|v|v as f64),b,c)?{continue;}
                }
                visited[ix]=true;queue.push(dest);
                let sector=((dest[0].signum()+1)*3+dest[1].signum()+1)as usize;
                if sectors[sector]<2{
                    if let Some(sample)=isolated_lattice(field,source,chart,source_dest,b,c)?{
                        witnesses[count]=MaterialWitness{offset:dest,sample};
                        count+=1;sectors[sector]+=1;
                        if count==witnesses.len(){break;}
                    }
                }
            }
        }
        stencil_agreement(&witnesses[..count],chord,model.disagreement,b,c)
    })
}
fn relative_lattice(xy:[usize;2],dx:isize,dy:isize,source:&Media<'_>)->Option<[usize;2]>{
    let x=xy[0].checked_add_signed(dx)?;let y=xy[1].checked_add_signed(dy)?;
    (x<source.width&&y<source.height).then_some([x,y])
}
fn connected_lattice(field:&Field<'_>,chart:&Cell<'_>,mut a:[usize;2],target:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    while a!=target{
        b.charge(16,c)?;
        let axis=|k:usize| match a[k].cmp(&target[k]){
            std::cmp::Ordering::Less=>a[k]+1,
            std::cmp::Ordering::Greater=>a[k]-1,
            std::cmp::Ordering::Equal=>a[k],
        };
        let next=[axis(0),axis(1)];
        if !chart_step(field,chart,a.map(|v|v as f64),next.map(|v|v as f64),b,c)?{return Ok(false);}
        a=next;
    }
    Ok(true)
}
fn repeated_material_patch(field:&Field<'_>,source:&Media<'_>,chart:&Cell<'_>,xy:[usize;2],model:LocalMaterial,
    policy:LocalPattern,b:&mut Budget,c:&AtomicBool)->Result<Option<Pixel>>{
    b.with_live_scope(|b|->Result<Option<Pixel>>{
        b.reserve(16_384)?;
        // Patch evidence is actual visible same-chart material around the
        // missing sample. Donors are qualified on both fixed disjoint sets.
        let mut anchors=Vec::new();let mut fit=0;let mut check=0;
        let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];
        for dy in -policy.radius..=policy.radius{for dx in -policy.radius..=policy.radius{
            b.charge(16,c)?;
            if dx==0&&dy==0{continue;}
            let Some(point)=relative_lattice(xy,dx,dy,source)else{continue;};
            let Some(pixel)=isolated_lattice(field,source,Some(chart),point,b,c)?else{continue;};
            if !connected_lattice(field,chart,xy,point,b,c)?{continue;}
            let reserved=(3*dx+2*dy).rem_euclid(5)==0;
            if reserved{check+=1;}else{fit+=1;}
            for k in 0..3{low[k]=low[k].min(pixel[k]);high[k]=high[k].max(pixel[k]);}
            anchors.push((dx,dy,pixel,reserved));
        }}
        if fit<4||check<2||!(0..3).any(|k|high[k]-low[k]>=policy.contrast){return Ok(None);}
        let mut lo=[f64::INFINITY;4];let mut hi=[f64::NEG_INFINITY;4];
        let mut sum=[0.;4];let mut accepted=0usize;
        let mut first:Option<(isize,isize)>=None;let mut disjoint=false;let mut inspected=0usize;
        let radius=isize::try_from(model.radius)?;
        'donors:for ring in 2..=radius{for dy in -ring..=ring{for dx in -ring..=ring{
            if dx.abs().max(dy.abs())!=ring{continue;}
            if inspected==policy.search{break 'donors;}
            inspected+=1;
            b.charge(28,c)?;
            let Some(donor)=relative_lattice(xy,dx,dy,source)else{continue;};
            let Some(chosen)=isolated_lattice(field,source,Some(chart),donor,b,c)?else{continue;};
            if !connected_lattice(field,chart,xy,donor,b,c)?{continue;}
            let agrees=|reserved:bool,b:&mut Budget|->Result<bool>{
                for &(u,v,expected,check_only) in &anchors{
                    if check_only!=reserved{continue;}
                    b.charge(16,c)?;
                    let Some(sample)=relative_lattice(donor,u,v,source)else{return Ok(false);};
                    let Some(observed)=isolated_lattice(field,source,Some(chart),sample,b,c)?else{return Ok(false);};
                    if (0..4).any(|k|(observed[k]-expected[k]).abs()>policy.residual)
                        ||!connected_lattice(field,chart,donor,sample,b,c)?{
                        return Ok(false);
                    }
                }
                Ok(true)
            };
            if !agrees(false,b)?{continue;}
            // The held-out neighbours can falsify an admitted fit, but
            // cannot be used to hunt for a better-looking donor.
            if !agrees(true,b)?{return Ok(None);}
            if let Some((u,v))=first{disjoint|=(dx-u).abs().max((dy-v).abs())>2*policy.radius;}
            else{first=Some((dx,dy));}
            for k in 0..4{
                lo[k]=lo[k].min(chosen[k]);hi[k]=hi[k].max(chosen[k]);
                if hi[k]-lo[k]>model.disagreement{return Ok(None);}
                sum[k]+=chosen[k];
            }
            accepted+=1;
        }}}
        Ok((accepted>=2&&disjoint).then(||sum.map(|v|v/accepted as f64)))
    })
}

fn local_material_tap(field:&Field<'_>,source:&Media<'_>,chart:Option<&Cell<'_>>,xy:[usize;2],
    model:LocalMaterial,b:&mut Budget,c:&AtomicBool)->Result<Option<(Pixel,u8)>>{
    if let Some(observed)=isolated_lattice(field,source,chart,xy,b,c)?{return Ok(Some((observed,0)));}
    if !chart_support(field,chart,xy.map(|v|v as f64),b,c)?{return Ok(None);}
    let mut estimate:Pixel=[0.;4];let mut weights=0.;
    let mut min=[f64::INFINITY;4];let mut max=[f64::NEG_INFINITY;4];
    let mut chords=0usize;
    for axis in [[1,0],[0,1],[1,1],[1,-1]]{
        let Some((a,p))=material_anchor(field,source,chart,xy,axis,model.radius,b,c)?else{continue;};
        let Some((z,q))=material_anchor(field,source,chart,xy,axis.map(|v|-v),model.radius,b,c)?else{continue;};
        let span=(a+z)as f64;
        let weight=1./(span*if axis[0]!=0&&axis[1]!=0{std::f64::consts::SQRT_2}else{1.});
        chords+=1;weights+=weight;
        for k in 0..4{
            let value=(z as f64*p[k]+a as f64*q[k])/span;
            min[k]=min[k].min(value);max[k]=max[k].max(value);
            if max[k]-min[k]>model.disagreement{
                return match (chart,model.pattern){
                    (Some(chart),Some(pattern))=>repeated_material_patch(field,source,chart,xy,model,pattern,b,c)
                        .map(|v|v.map(|p|(p,MATERIAL_PATTERN))),
                    _=>Ok(None),
                };
            }
            estimate[k]+=weight*value;
        }
    }
    if chords>=2{return Ok(Some((estimate.map(|v|v/weights),MATERIAL_CHORD)));}
    if let Some(sample)=local_material_stencil(field,source,chart,xy,model,(chords==1).then(||estimate.map(|v|v/weights)),b,c)?{
        return Ok(Some((sample,MATERIAL_NONCOLLINEAR)));
    }
    match (chart,model.pattern){
        (Some(chart),Some(pattern))=>repeated_material_patch(field,source,chart,xy,model,pattern,b,c)
            .map(|v|v.map(|p|(p,MATERIAL_PATTERN))),
        _=>Ok(None),
    }
}
fn local_material_source(field:&Field<'_>,source:&Media<'_>,chart:Option<&Cell<'_>>,p:Point,
    model:LocalMaterial,b:&mut Budget,c:&AtomicBool)->Result<Option<(Pixel,u8)>>{
    if !chart_support(field,chart,p,b,c)?{return Ok(None);}
    let [x,y]=p.map(|v|v.floor()as usize);
    let [a,z]=[p[0]-x as f64,p[1]-y as f64];
    let mut out=[0.;4];let mut inferred=0_u8;
    for (dx,dy,w) in [(0,0,(1.-a)*(1.-z)),(1,0,a*(1.-z)),(0,1,(1.-a)*z),(1,1,a*z)]{
        if w==0.{continue;}
        let xy=[x.saturating_add(dx).min(source.width-1),y.saturating_add(dy).min(source.height-1)];
        if let Some(chart)=chart{
            let tap=xy.map(|v|v as f64);
            if p!=tap&&!chart_step(field,chart,p,tap,b,c)?{return Ok(None);}
        }
        let Some((tap,new))=local_material_tap(field,source,chart,xy,model,b,c)?else{return Ok(None);};
        inferred|=new;
        for k in 0..4{out[k]+=w*tap[k];}
    }
    Ok((inferred!=0).then(||(straight_material(out),inferred)))
}
fn shaped_source(original:&Field<'_>,source:&Media<'_>,p:Point,chart:&Cell<'_>,strict_isolation:bool,b:&mut Budget,c:&AtomicBool)->Result<(Option<Pixel>,&'static str)>{
    let same_chart=|owner:&Cell<'_>|owner.region==chart.region&&owner.layer==chart.layer;
    if !original.visible_under(p,None,b,c)?.is_some_and(|(cell,_)|same_chart(cell)){
        return Ok((None,"no-observed-source-at-inverse-coordinate"));
    }
    let [x,y]=p.map(|v|v.floor()as usize);
    let [a,z]=[p[0]-x as f64,p[1]-y as f64];
    let mut accum=[0.;4];
    for [dx,dy,weight] in [[0.,0.,(1.-a)*(1.-z)],[1.,0.,a*(1.-z)],[0.,1.,(1.-a)*z],[1.,1.,a*z]]{
        if weight==0.{continue;}
        let x=(x+dx as usize).min(source.width-1);let y=(y+dy as usize).min(source.height-1);
        let tap=[x as f64,y as f64];
        let Some((owner,_))=original.visible_under(tap,None,b,c)?else{return Ok((None,"occlusion-crosses-source-filter-footprint"));};
        if !same_chart(owner)||p!=tap&&!chart_step(original,chart,p,tap,b,c)?{
            return Ok((None,"occlusion-crosses-source-filter-footprint"));
        }
        let values=source.pixel(0,x,y)?;
        let alpha=signed_alpha(values,source.channels);
        if owner.opacity!=1.||(strict_isolation||alpha<1.)&&original.visible_under(tap,Some(owner.layer),b,c)?.is_some(){
            return Ok((None,"source-flat-pixel-does-not-isolate-layer-material"));
        }
        for k in 0..3{accum[k]+=weight*alpha*values[k];}
        accum[3]+=weight*alpha;
    }
    if source.channels==4{
        for k in 0..3{accum[k]=if accum[3]==0.{-1.}else{accum[k]/accum[3]};}
        accum[3]=2.*accum[3]-1.;
    }else{accum[3]=1.;}
    Ok((Some(accum),""))
}

/// Filter the actually supported rest-chart taps separately from unknown
/// ones. In particular a visible antialiased edge tap never gets replaced
/// by a generated output-pixel color merely because its neighbor is
/// hidden. The known part remains part of the actual premultiplied sum.
fn mixed_material_footprint(source:&Media<'_>,completion:&Completion<'_>,original:&Field<'_>,
    plane:Option<&OriginalPlane<'_>>,chart:&Cell<'_>,p:Point,frame:usize,xy:[usize;2],
    model:Option<LocalMaterial>,b:&mut Budget,c:&AtomicBool)->Result<Option<(Pixel,u8)>>{
    if !completion.mixed_filter_support||p.iter().all(|v|v.fract()==0.)
        ||!chart_support(original,Some(chart),p,b,c)?{return Ok(None);}
    let [x,y]=p.map(|v|v.floor() as usize);
    let [u,v]=[p[0]-x as f64,p[1]-y as f64];
    let mut sum=[0.;4];
    let mut known=0.;
    let mut unknown=[([0.;2],0.);4];let mut missing=0;
    for (dx,dy,w) in [(0,0,(1.-u)*(1.-v)),(1,0,u*(1.-v)),(0,1,(1.-u)*v),(1,1,u*v)]{
        if w==0.{continue;}
        b.charge(32,c)?;
        let address=[(x+dx).min(source.width-1),(y+dy).min(source.height-1)];
        let tap=address.map(|a|a as f64);
        // No tap can borrow paint from another disconnected part of this
        // layer, even if it happens to reuse the same semantic label.
        if p!=tap&&!chart_step(original,chart,p,tap,b,c)?{return Ok(None);}
        let sample=if let Some(plane)=plane{
            plane.tap(address,source,original,chart,b,c)?
        }else if let Some((front,_))=original.visible_under(tap,None,b,c)?{
            if front.region==chart.region&&front.layer==chart.layer&&front.opacity==1.{
                let raw=source.pixel(0,address[0],address[1])?;
                if signed_alpha(raw,source.channels)==1.
                    ||original.visible_under(tap,Some(chart.layer),b,c)?.is_none(){Some(raw)}else{None}
            }else{None}
        }else{None};
        if let Some(sample)=sample{
            let rgba=premultiplied(sample,source.channels);
            for k in 0..4{sum[k]+=w*rgba[k];}
            known+=w;
        }else{
            unknown[missing]=(tap,w);missing+=1;
        }
    }
    if known<=0.||missing==0{return Ok(None);}
    let mut methods=MATERIAL_MIXED_FOOTPRINT;
    for (tap,w) in unknown.into_iter().take(missing){
        let (candidate,_,continued)=unresolved_material(source,completion,original,chart,tap,frame,xy,
            if plane.is_some(){None}else{model},b,c)?;
        // A geometry-only demand read must not let hypothetical opaque
        // RGB hide other layers. It accounts just the known fraction and
        // records any missing material through the very same source ray.
        if completion.demand.is_some()&&continued==0{continue;}
        let rgba=premultiplied(candidate,source.channels);
        for k in 0..4{sum[k]+=w*rgba[k];}
        methods|=continued;
    }
    Ok(Some((straight_material(sum),methods)))
}

struct Revealed<'a>{
    region:&'a str,occluder:&'a str,layer:u64,cover:u64,source:Point,
    generated:Pixel,opacity:f64,pigment:usize,generated_background:bool,background:Option<Pixel>,learned_per_layer:bool,local_material:u8,
}
impl Revealed<'_>{
    fn receipt(&self,index:usize)->Value{
        json!({"region":self.region,"originalOccluder":self.occluder,"currentLayer":self.layer,
            "sourceCoverLayer":self.cover,"sourceCoordinate":self.source,"pixelIndex":index,
            "completionWasGenerated":true,"completionSample":self.generated,
            "surfaceOpacity":self.opacity,"pigmentOperationCount":self.pigment,
            "usesGeneratedBackground":self.generated_background,"compositeBackgroundSample":self.background,
            "separatelyConditionedLayerCandidate":self.learned_per_layer,
            "sourceChartMaterialHypothesis":self.local_material!=0,
            "sourceChartNoncollinearHypothesis":(self.local_material&MATERIAL_NONCOLLINEAR)!=0,
            "sourceChartRepeatedPatternHypothesis":(self.local_material&MATERIAL_PATTERN)!=0})
    }
}
fn inverse_coordinate(cell:&Cell<'_>,bary:[f64;3],point:Point)->Point{
    if cell.points==cell.original&&cell.flow==[0.;2]{point}
    else{std::array::from_fn(|k|(0..3).map(|i|bary[i]*cell.original[i][k]).sum::<f64>()+cell.flow[k])}
}
fn exact_same_material_at(a:&Cell<'_>,z:&Cell<'_>,point:Point,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if a.flow==z.flow&&((a.points==a.original&&z.points==z.original)||
        (a.points==z.points&&a.original==z.original)){return Ok(true);}
    crate::native_geometry::planar_inverse_maps_agree(point,[a.points,z.points],[a.original,z.original],[a.flow,z.flow],b,c)
}
/// An unchanged ray is already observed as a whole in the original raster.
/// It need not be reconstructed from invented isolated translucent paint.
/// Only actual equivalent ordered material coordinates qualify; a moving
/// lower layer invalidates equivalence even with a stationary foreground.
fn unchanged_ray<'r,'a>(original:&'r Field<'a>,posing:&'r Field<'a>,point:Point,
    mut old:Option<(&'r Cell<'a>,[f64;3])>,mut now:Option<(&'r Cell<'a>,[f64;3])>,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    loop{
        b.charge(96,c)?;
        match (old,now){
            (None,None)=>return Ok(true),
            (Some((a,aw)),Some((z,zw)))=>{
                if a.region!=z.region||a.layer!=z.layer||a.opacity!=z.opacity||
                    a.pigment.is_some()||z.pigment.is_some()||
                    inverse_coordinate(a,aw,point)!=inverse_coordinate(z,zw,point)||
                    !exact_same_material_at(a,z,point,b,c)?{
                    return Ok(false);
                }
                old=original.visible_under(point,Some(a.layer),b,c)?;
                now=posing.visible_under(point,Some(z.layer),b,c)?;
            },
            _=>return Ok(false),
        }
    }
}
/// Reopen the true visible contributions of a complete material ray.
/// Equal raw layers can preserve exact original codec values even when
/// some moving facets are blocked behind actual fully opaque source
/// texels. Conversely a flattened opaque alpha cannot hide a moving base
/// under a source texel whose own independent alpha is translucent.
fn observed_ray_unchanged<'r,'a>(source:&Media<'_>,planes:&OriginalPlanes<'_>,
    original:&'r Field<'a>,posing:&'r Field<'a>,point:Point,
    mut old:Option<(&'r Cell<'a>,[f64;3])>,mut now:Option<(&'r Cell<'a>,[f64;3])>,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let contributing=|field:&'r Field<'a>,mut hit:Option<(&'r Cell<'a>,[f64;3])>,b:&mut Budget|
        ->Result<(bool,Option<(&'r Cell<'a>,Point,bool)>)>{
        while let Some((cell,weight))=hit{
            b.charge(42,c)?;
            let address=inverse_coordinate(cell,weight,point);
            let plane=planes.get(&(cell.region,cell.layer)).ok_or("E_BINDING: incomplete admitted original ray")?;
            let Some((_,opaque,has_ink))=plane.sample(address,source,original,cell,b,c)? else{return Ok((false,None));};
            if cell.opacity>0.&&has_ink{return Ok((true,Some((cell,address,opaque&&cell.opacity==1.))));}
            hit=field.visible_under(point,Some(cell.layer),b,c)?;
        }
        Ok((true,None))
    };
    loop{
        let (old_known,a)=contributing(original,old,b)?;let (new_known,z)=contributing(posing,now,b)?;
        if !old_known||!new_known{return Ok(false);}
        match (a,z){
            (None,None)=>return Ok(true),
            (Some((a,ap,aa)),Some((z,zp,za)))=>{
                if a.region!=z.region||a.layer!=z.layer||a.opacity!=z.opacity||aa!=za||a.pigment!=z.pigment
                    ||ap!=zp||!exact_same_material_at(a,z,point,b,c)?{return Ok(false);}
                if aa{return Ok(true);}
                old=original.visible_under(point,Some(a.layer),b,c)?;
                now=posing.visible_under(point,Some(z.layer),b,c)?;
            },
            _=>return Ok(false),
        }
    }
}
fn signed_alpha(p:Pixel,channels:usize)->f64{
    if channels==4{((p[3]+1.)/2.).clamp(0.,1.)}else{1.}
}
fn backdrop(source:&Media<'_>,completion:&Completion<'_>,original:&Field<'_>,posing:&Field<'_>,
    planes:&OriginalPlanes<'_>,complete:bool,frame:usize,xy:[usize;2],top:u64,old:Pixel,old_region_present:bool,model:Option<LocalMaterial>,b:&mut Budget,c:&AtomicBool)->Result<(Pixel,bool,u8)>{
    let [x,y]=xy;
    let point=xy.map(|v|v as f64);
    let mut before=top;
    let mut remaining=1.;
    let mut rgb=[0.;3];
    let mut unknown=false;let mut local=0_u8;
    // Do not pay for a full layer catalog on every opaque pixel. This branch
    // runs only below a translucent contribution. It terminates early once
    // actual accumulated visible opacity makes the remaining layers inert.
    while remaining>0.{
        let Some((cell,bary))=posing.visible_under(point,Some(before),b,c)? else {break;};
        before=cell.layer;
        b.charge(96,c)?;
        if cell.opacity==0.{continue;}
        let pp=inverse_coordinate(cell,bary,point);
        let plane=planes.get(&(cell.region,cell.layer));
        let partial=plane.is_some_and(|v|v.partial);
        let measured=plane.map(|plane|plane.sample(pp,source,original,cell,b,c))
            .transpose()?.flatten().map(|sample|sample.0);
        let observed=if measured.is_some(){measured}else{shaped_source(original,source,pp,cell,partial,b,c)?.0};
        let known=observed.is_some();
        let (mut sample,continued)=match observed{
            Some(value)=>(value,0),
            None=>if let Some(mixed)=mixed_material_footprint(source,completion,original,plane,cell,pp,frame,xy,model,b,c)?{mixed}
            else{unresolved_material(source,completion,original,cell,pp,frame,xy,if partial{None}else{model},b,c)
                .map(|(value,_,local)|(value,local))?},
        };
        if let Some(pigment)=cell.pigment.filter(|_|completion.demand.is_none()){b.charge(if pigment.linear{768}else{64},c)?;sample=pigment.apply(sample)?;}
        let a=cell.opacity*if completion.mixed_filter_support&&completion.demand.is_some()&&!known{
            if continued==0{0.}else if continued&MATERIAL_MIXED_FOOTPRINT!=0{signed_alpha(sample,4)}else{signed_alpha(sample,source.channels)}
        }else{signed_alpha(sample,source.channels)};
        if a>0.{
            unknown|=!known;local|=continued;
            for k in 0..3{rgb[k]+=remaining*a*sample[k];}
            remaining*=1.-a;
        }
    }
    if remaining>0.{
        let (fill,continued)=if complete{([-1.;4],0)}else if old_region_present{
            unresolved_canvas(source,completion,original,frame,xy,model,b,c)?
        }else{(old,0)};
        let a=signed_alpha(fill,source.channels);
        unknown|=old_region_present&&a>0.;if a>0.{local|=continued;}
        for k in 0..3{rgb[k]+=remaining*a*fill[k];}
        remaining*=1.-a;
    }
    let a=1.-remaining;
    let mut result=[-1.;4];
    if a>0.{for k in 0..3{result[k]=rgb[k]/a;}}
    result[3]=2.*a-1.;
    Ok((result,unknown,local))
}

fn unresolved_material(source:&Media<'_>,completion:&Completion<'_>,original:&Field<'_>,cell:&Cell<'_>,
    p:Point,frame:usize,xy:[usize;2],model:Option<LocalMaterial>,b:&mut Budget,c:&AtomicBool)
    ->Result<(Pixel,bool,u8)>{
    // New sparse tasks authorize a bounded original-chart hypothesis before
    // requesting a learned material. Old tasks retain their original ordering.
    if completion.prefer_local_chart||completion.layers.is_empty()&&!completion.sparse_layer_demand{
        if let Some(model)=model{
            if let Some((candidate,method))=local_material_source(original,source,Some(cell),p,model,b,c)?{
                return Ok((candidate,false,method));
            }
        }
    }
    completion.layer(cell,original,p,frame,xy[0],xy[1],b,c).map(|(value,learned)|(value,learned,0))
}

fn unresolved_canvas(source:&Media<'_>,completion:&Completion<'_>,original:&Field<'_>,
    frame:usize,xy:[usize;2],model:Option<LocalMaterial>,b:&mut Budget,c:&AtomicBool)->Result<(Pixel,u8)>{
    if completion.prefer_local_chart||completion.layers.is_empty()&&!completion.sparse_layer_demand{
        if let Some(model)=model{
            if let Some((candidate,method))=local_material_source(original,source,None,xy.map(|v|v as f64),model,b,c)?{
                return Ok((candidate,method));
            }
        }
    }
    Ok((completion.pixel(frame,xy[0],xy[1])?,0))
}

fn composite<'a>(source:&Media<'_>,completion:&Completion<'_>,original:&Field<'a>,posing:&Field<'a>,
    planes:&OriginalPlanes<'_>,complete:bool,frame:usize,x:usize,y:usize,model:Option<LocalMaterial>,b:&mut Budget,c:&AtomicBool)->Result<(Pixel,&'static str,Option<Revealed<'a>>,u8)>{
    b.charge(96,c)?;
    let p=[x as f64,y as f64];
    let old=source.pixel(0,x,y)?;
    let old_region=original.visible_under(p,None,b,c)?;
    let current=posing.visible_under(p,None,b,c)?;
    if unchanged_ray(original,posing,p,old_region,current,b,c)?
        ||complete&&observed_ray_unchanged(source,planes,original,posing,p,old_region,current,b,c)?{
        return Ok((old,"",None,0));
    }
    let Some((cell,bary))=current else{
        return if complete&&old_region.is_some(){Ok(([-1.;4],"",None,0))}else if old_region.is_some(){
            let (fill,local)=unresolved_canvas(source,completion,original,frame,[x,y],model,b,c)?;
            Ok((fill,"newly-uncovered-original-foreground",None,local))
        }else{Ok((old,"",None,0))};
    };
    let pp=inverse_coordinate(cell,bary,p);
    let same=if let Some((previous,_))=old_region{
        pp==p&&previous.region==cell.region&&previous.layer==cell.layer&&
            exact_same_material_at(previous,cell,p,b,c)?
    }else{false};
    if planes.is_empty()&&same&&cell.opacity==1.&&cell.pigment.is_none()&&signed_alpha(old,source.channels)==1.
        &&old_region.is_some_and(|(owner,_)|owner.opacity==1.){return Ok((old,"",None,0));}
    let can_reuse_exact=same&&old_region.is_some_and(|(owner,_)|owner.opacity==1.)
        &&(signed_alpha(old,source.channels)==1.||original.visible_under(p,Some(cell.layer),b,c)?.is_none());
    let plane=planes.get(&(cell.region,cell.layer));
    let partial=plane.is_some_and(|v|v.partial);
    let measured=plane.map(|plane|plane.sample(pp,source,original,cell,b,c))
        .transpose()?.flatten().map(|sample|sample.0);
    let (paint,mut reason)=if measured.is_some(){(measured,"")}
        else if can_reuse_exact&&plane.is_none(){(Some(old),"")}
        else{shaped_source(original,source,pp,cell,partial,b,c)?};
    let mut reveal=None;let mut local=0_u8;
    let observed=paint.is_some();
    let mut painted=if let Some(value)=paint{value}else if let Some((mixed,methods))=
        mixed_material_footprint(source,completion,original,plane,cell,pp,frame,[x,y],model,b,c)?{
        local=methods;
        reason="subpixel-original-and-completed-material";
        mixed
    }else{
        let (generated,learned_per_layer,continued)=unresolved_material(source,completion,original,cell,pp,frame,[x,y],if partial{None}else{model},b,c)?;
        local=continued;
        if continued!=0{reason="source-chart-material-hypothesis";}
        if let Some((cover,_))=original.visible_under(pp,None,b,c)?{
            if cover.region!=cell.region&&cover.layer>cell.layer&&cover.opacity==1.{
                let base=[pp[0].floor() as usize,pp[1].floor() as usize];
                let end=[pp[0].ceil() as usize,pp[1].ceil() as usize];
                let mut opaque=true;
                for sy in base[1]..=end[1]{for sx in base[0]..=end[0]{
                    b.charge(36,c)?;
                    opaque&=original.visible_under([sx as f64,sy as f64],None,b,c)?.is_some_and(|(actual,_)|actual.region==cover.region&&actual.layer==cover.layer)
                        &&(source.channels==3||source.pixel(0,sx,sy)?[3]==1.);
                }}
                if opaque{
                    reason="newly-revealed-originally-occluded-material";
                    reveal=Some(Revealed{region:cell.region,occluder:cover.region,layer:cell.layer,cover:cover.layer,
                        source:pp,generated,opacity:cell.opacity,pigment:cell.pigment_count,generated_background:old_region.is_some(),background:None,learned_per_layer,local_material:continued});
                }
            }
        }
        generated
    };
    if let Some(pigment)=cell.pigment.filter(|_|completion.demand.is_none()){
        b.charge(if pigment.linear{768}else{64},c)?;
        painted=pigment.apply(painted)?;
    }
    let alpha=cell.opacity*if completion.mixed_filter_support&&completion.demand.is_some()&&!observed{
        if local==0{0.}else if local&MATERIAL_MIXED_FOOTPRINT!=0{signed_alpha(painted,4)}else{signed_alpha(painted,source.channels)}
    }else{signed_alpha(painted,source.channels)};
    if alpha==0.{reveal=None;reason="";local=0;}
    if alpha==1.{painted[3]=1.;return Ok((painted,reason,reveal,local));}
    let (back,inferred_back,local_back)=backdrop(source,completion,original,posing,planes,complete,frame,[x,y],cell.layer,old,old_region.is_some(),model,b,c)?;
    if let Some(reveal)=&mut reveal{
        reveal.generated_background=inferred_back;reveal.background=Some(back);
    }
    let ba=signed_alpha(back,source.channels);
    let oa=alpha+(1.-alpha)*ba;
    let mut output=[-1.;4];
    if oa!=0.{for k in 0..3{output[k]=(alpha*painted[k]+(1.-alpha)*ba*back[k])/oa;}}
    output[3]=2.*oa-1.;
    let reason=if !reason.is_empty(){reason}else if inferred_back{"underlying-layer-not-observed"}else{""};
    Ok((output,reason,reveal,local|local_back))
}

fn untouched_pose(pose:&Field<'_>,original:&Field<'_>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(u64::try_from(pose.cells.len())?.checked_mul(96).ok_or("E_LIMIT: actual unchanged artwork state comparison")?,c)?;
    Ok(pose.cells.len()==original.cells.len()&&pose.cells.iter().zip(&original.cells).all(|(a,z)|
        a.region==z.region&&a.layer==z.layer&&a.points==z.points&&a.original==z.original
        &&a.opacity==z.opacity&&a.flow==[0.;2]&&z.flow==[0.;2]
        &&a.pigment.is_none()&&z.pigment.is_none()&&a.pigment_count==z.pigment_count))
}

fn compositor_chart_coordinate(cell:&Cell<'_>,bary:[f64;3],point:Point,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    if cell.points==cell.original&&cell.flow==[0.;2]{return Ok(point);}
    // Match the exact numeric.sum display used by the enrolled term
    // renderer, then perform its separate final flow addition. A native
    // left-to-right rounded sum can address a different original boundary.
    b.with_live_scope(|b|{
        b.reserve(8192)?;
        b.charge(6144,c)?;
        let mut result=[0.;2];
        for i in 0..2{
            let products=std::array::from_fn(|j|bary[j]*cell.original[j][i]);
            result[i]=crate::native_program::assignment::sum_three_display(products)?+cell.flow[i];
            if !result[i].is_finite(){return Err("E_NUMERIC: actual material source address".into());}
        }
        Ok(result)
    })
}

/// Candidate preparation for the ordinary enrolled layer compositor. This
/// reuses the same exact-chart analytic solver and does not render a second
/// image or displace any observed, registered, or protected paint.
pub(crate) fn prepare_chart_candidates(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let [channels,maximum_frames,height,width]=[qty(&program["channels"])?,qty(&program["maximumFrames"])?,
        qty(&program["height"])?,qty(&program["width"])?];
    let cfg=&program["policy"];
    let radius=qty(&cfg["radiusPx"])?;
    let disagreement=real(&cfg["maximumPremultipliedDisagreement"])?;
    let limit=qty(&cfg["maximumCandidatesPerFrame"])?;
    let layer_limit=qty(&program["maximumLayersPerRay"])?;
    let cap=qty(&program["maximumCells"])?;
    let minimum=real(&program["minimumArea"])?;
    let frames=array(&input["frames"])?;
    if program["schema"]!="asterion.native-artwork-chart-candidate-window/1"||!matches!(channels,3|4)
        ||height==0||width==0||maximum_frames==0||frames.is_empty()||frames.len()>maximum_frames
        ||cfg["schema"]!="asterion.native-planar-source-chart-candidate-policy/1"||!(1..=16).contains(&radius)
        ||disagreement<=0.||disagreement>2.||!(1..=65536).contains(&limit)
        ||!(1..=1025).contains(&layer_limit)||cap==0||minimum<=0.{
        return Err("E_SCOPE: admitted native same-chart candidate preparation and window budgets".into());
    }
    let source=Media::read(&input["source"]["pixels"],[1,channels,1,height,width],true)?;
    let editable=array(&input["source"]["locality"]["editable"])?;
    if editable.len()!=extent(width,height)?{
        return Err("E_BINDING: exact source locality before preparing optional inferred paint".into());
    }
    let original=Field::read(&input["originalCells"],width,height,cap,minimum,b,c)?;
    let model=LocalMaterial{radius,disagreement,pattern:cfg.get("pattern").map(LocalPattern::read).transpose()?};
    reserve(b,frames.len(),256)?;
    let mut output=Vec::with_capacity(frames.len());
    let memo_cap=limit.min(4096);
    let memo_bytes=u64::try_from(memo_cap)?.checked_mul(384).ok_or("E_LIMIT: ephemeral same-chart cache extent")?;
    b.reserve(memo_bytes)?;
    let result=(||->Result<Value>{
    let mut memo=BTreeMap::<(&str,u64,u64,u64),Option<(Pixel,u8)>>::new();
    for fields in frames{
        let prepared=b.with_live_scope(|b|->Result<Value>{
            let pose=Field::read(fields,width,height,cap,minimum,b,c)?;
            if untouched_pose(&pose,&original,b,c)?{
                // No copied or stationary original pixel needs any candidate.
                return Ok(json!({"rows":[],"candidateBudgetSaturated":false}));
            }
            let mut rows=Vec::new();
            let mut saturated=false;
            'screen:for y in 0..height{for x in 0..width{
                let pixel=y*width+x;
                b.charge(16,c)?;
                if !editable[pixel].as_bool().ok_or("E_BINDING: typed planar pixel locality")?{continue;}
                let point=[x as f64,y as f64];
                let mut before=None;
                for layer_ordinal in 0..=layer_limit{
                    let Some((cell,bary))=pose.visible_under(point,before,b,c)?else{break;};
                    if layer_ordinal==layer_limit{
                        return Err("E_LIMIT: local paint preparation exceeds the admitted actual material ray layers".into());
                    }
                    before=Some(cell.layer);
                    let initial=inverse_coordinate(cell,bary,point);
                    let (direct,_)=shaped_source(&original,&source,initial,cell,false,b,c)?;
                    if let Some(value)=direct{
                        if cell.opacity*signed_alpha(value,channels)==1.{break;}
                        continue;
                    }
                    let material=compositor_chart_coordinate(cell,bary,point,b,c)?;
                    if material!=initial{
                        if let (Some(value),_)=shaped_source(&original,&source,material,cell,false,b,c)?{
                            if cell.opacity*signed_alpha(value,channels)==1.{break;}
                            continue;
                        }
                    }
                    // Without original chart support this operation has
                    // nothing to infer. Never use a different area's RGB.
                    if !chart_support(&original,Some(cell),material,b,c)?{continue;}
                    let bits=material.map(|v|if v==0.{0}else{v.to_bits()});
                    let lookup=(cell.region,cell.layer,bits[0],bits[1]);
                    b.charge(32,c)?;
                    let exact=match memo.get(&lookup){
                        Some(value)=>*value,
                        None=>{
                            let value=local_material_source(&original,&source,Some(cell),material,model,b,c)?;
                            if memo.len()<memo_cap{memo.insert(lookup,value);}
                            value
                        }
                    };
                    if let Some((value,mode))=exact{
                        if signed_alpha(value,channels)==0.{continue;}
                        if rows.len()==limit{
                            saturated=true;
                            break 'screen;
                        }
                        b.reserve(u64::try_from(cell.region.len())?.checked_add(1536)
                            .ok_or("E_LIMIT: actual source-style candidate proof")?)?;
                        rows.push(json!({"pixelIndex":pixel,"layer":cell.layer,"region":cell.region,
                            "sourceCoordinate":material,"values":&value[..channels],
                             "method":if mode&MATERIAL_PATTERN!=0{"repeated-observed-source-pattern"}
                                else if mode&MATERIAL_NONCOLLINEAR!=0{"noncollinear-source-chart"}else{"opposing-source-chart-chords"},
                            "isOriginalObservation":false}));
                    }
                }
            }}
            Ok(json!({"rows":rows,"candidateBudgetSaturated":saturated}))
        })?;
        let n=crate::native_program::value_bytes(&prepared,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(n.div_ceil(16)+1,c)?;b.reserve(n)?;
        output.push(prepared);
    }
    Ok(json!({"frames":output}))
    })();
    b.release(memo_bytes);
    result
}

fn material_demand(program:&Value,input:&Value,source:&Media<'_>,frames:&[Value],cap:usize,minimum:f64,
    local_material:Option<LocalMaterial>,prefer_local_chart:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let maximum=qty(&program["maximumLearnedMaterialRegions"])?;
    let actual_window=qty(&program["maximumFrames"])?.checked_add(1).ok_or("E_LIMIT: reveal demand terminal sample")?;
    let origin=qty(&input["origin"])?;
    let segmented=program["measureLayerDemandWindow"]==true;
    if !(1..=64).contains(&maximum)||!input["completion"].is_null()||input["emitMedia"]!=false
        ||!segmented&&(origin!=0||frames.len()!=actual_window){
        return Err("E_BINDING: read-only actual original raster demand cannot consume or publish a candidate".into());
    }
    let width=source.width;let height=source.height;
    let original=Field::read(&input["originalCells"],width,height,cap,minimum,b,c)?;
    let planes=original_planes(program,input,&original,source.channels,b,c)?;
    let original_coverage=complete_planes(&planes,&original,b,c)?;
    // This demand roster survives per-frame scratch release.
    reserve(b,maximum,1024)?;
    let probe=Completion{scene:None,layers:BTreeMap::new(),rest_anchor:false,temporal_material:false,
        sparse_layer_demand:true,prefer_local_chart,mixed_filter_support:program["preservePartiallyObservedFilterSupport"]==true,demand:Some(LayerDemand{regions:RefCell::new(BTreeMap::new()),canvas:ValueCell::new(false),maximum_regions:maximum})};
    for frame in frames{
        b.with_live_scope(|b|->Result<()>{
            let posing=Field::read(frame,width,height,cap,minimum,b,c)?;
            if untouched_pose(&posing,&original,b,c)?{return Ok(());}
            let complete=original_coverage&&complete_planes(&planes,&posing,b,c)?;
            for y in 0..height{for x in 0..width{
                // Same actual original/posed ray traversal, source taps,
                // known opacity and exact no-change rules as production.
                // Only an authorized source-chart continuation can establish
                // alpha here. Learned paint stays unknown until real render.
                composite(source,&probe,&original,&posing,&planes,complete,0,x,y,local_material,b,c)?;
            }}
            Ok(())
        })?;
    }
    let demand=probe.demand.ok_or("E_INVARIANT: native material demand state")?;
    let layers=demand.regions.into_inner().into_iter().map(|(region,layer)|json!({"region":region,"layer":layer})).collect::<Vec<_>>();
    Ok(json!({"schema":"asterion.native-planar-reveal-demand/1","layers":layers,
        "unknownCanvas":demand.canvas.get(),"checkedFrames":frames.len(),"origin":origin,"sourceSha256":input["source"]["sourceSha256"],
        "constructedMedia":false}))
}

pub(crate) fn render(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let [channels,maximum_frames,height,width]=[qty(&program["channels"])?,qty(&program["maximumFrames"])?,
        qty(&program["height"])?,qty(&program["width"])?];
    if program["schema"]!="asterion.native-artwork-raster-window/1"||!matches!(channels,3|4)||height==0||width==0||maximum_frames==0{
        return Err("E_SCOPE: exact file-owned native artwork raster contract".into());
    }
    let plane=extent(height,width)?;
    let cap=qty(&program["maximumCells"])?;
    let minimum=real(&program["minimumArea"])?;
    let frames=array(&input["frames"])?;
    let origin=qty(&input["origin"])?;
    let emit=input["emitMedia"].as_bool().ok_or("E_TYPE: explicit bounded native artwork raster purpose")?;
    let encoded=if emit{maximum_frames}else{1};
    let demand=program["measureLayerDemand"]==true;
    let available=if demand{maximum_frames.checked_add(1).ok_or("E_LIMIT: actual render demand endpoint")?}else{encoded};
    if cap==0||minimum<=0.||frames.is_empty()||frames.len()>available||origin.checked_add(frames.len()).is_none(){
        return Err("E_SCOPE: actual admitted native artwork window and facet-work grant".into());
    }
    let local_material=match program.get("sourceChartMaterialContinuation"){
        None=>None,
        Some(p)=>{
            let radius=qty(&p["radiusPx"])?;let disagreement=real(&p["maximumPremultipliedDisagreement"])?;
            if p["schema"]!="asterion.native-planar-source-chart-continuation/1"||!(1..=16).contains(&radius)
                ||!(0. ..=2.).contains(&disagreement){
                return Err("E_SCOPE: bounded original-chart material hypothesis".into());
            }
            Some(LocalMaterial{radius,disagreement,pattern:p.get("pattern").map(LocalPattern::read).transpose()?})
        }
    };
    let source=Media::read(&input["source"]["pixels"],[1,channels,1,height,width],true)?;
    let prefer_local_chart=input["source"]["preferLocalChartMaterial"]==true;
    if demand{return material_demand(program,input,&source,frames,cap,minimum,local_material,prefer_local_chart,b,c);}
    let mut requested=BTreeMap::<usize,std::collections::BTreeSet<usize>>::new();
    if !input["source"]["reappearanceProbes"].is_null(){
        let probes=array(&input["source"]["reappearanceProbes"])?;
        if probes.len()>64{return Err("E_LIMIT: bounded independently nominated reveal addresses".into());}
        reserve(b,probes.len(),4096)?;
        for probe in probes{
            b.charge(16,c)?;
            let frame=qty(&probe["frame"])?;let pixel=qty(&probe["pixelIndex"])?;
            if pixel>=plane||!requested.entry(frame).or_default().insert(pixel){
                return Err("E_BINDING: distinct native artwork reappearance addresses".into());
            }
        }
    }
    let editable=array(&input["source"]["locality"]["editable"])?;
    if editable.len()!=plane{return Err("E_BINDING: complete actual original-pixel permissions".into());}
    let total=extent(extent(channels,encoded)?,plane)?;
    let mut values=Vec::new();
    if emit{
        reserve(b,total,size_of::<Value>())?;
        values.try_reserve_exact(total)?;values.resize(total,Value::Null);
    }
    reserve(b,frames.len(),2048)?;
    let original=Field::read(&input["originalCells"],width,height,cap,minimum,b,c)?;
    let planes=original_planes(program,input,&original,channels,b,c)?;
    let original_coverage=complete_planes(&planes,&original,b,c)?;
    // Receipts expose the actual compositing order, not alphabetical region
    // names. Keep a single charged view of the existing immutable catalog.
    reserve(b,planes.len(),size_of::<(&(&str,u64),&OriginalPlane<'_>)>())?;
    b.charge(u64::try_from(planes.len())?.checked_mul(u64::from(usize::BITS)).ok_or("E_LIMIT: original plane receipt ordering")?,c)?;
    let mut plane_order=planes.iter().collect::<Vec<_>>();
    plane_order.sort_unstable_by_key(|(key,_)|(key.1,key.0));
    let only_observed=planes.values().all(|plane|plane.inverse.is_none());
    let partial=planes.values().any(|plane|plane.partial);
    let maximum_layer_bank=program.get("maximumLearnedMaterialRegions").map(qty).transpose()?.unwrap_or(0);
    if maximum_layer_bank>64{return Err("E_LIMIT: actual learned layer policy population".into());}
    // A non-emitting terminal inspection may borrow frame zero of the
    // exact published short-window completion. It does not duplicate that
    // tensor or allow a shifted completion to supply seam evidence.
    let completion_frames=if !emit&&input["completion"]["shape"].get(2).and_then(Value::as_u64)==Some(u64::try_from(maximum_frames)?){
        maximum_frames
    }else{encoded};
    let rest_anchor=program["learnedLayerCoordinateDomain"]=="original-rest-canvas";
    let temporal_material=program["learnedLayerTemporalMaterial"]==true;
    if temporal_material&&!rest_anchor{return Err("E_BINDING: temporal learned material requires its original rest chart".into());}
    let completion=Completion::read(&input["completion"],[1,channels,completion_frames,height,width],&original,maximum_layer_bank,
        original_coverage&&only_observed,rest_anchor,temporal_material,prefer_local_chart,
        program["preservePartiallyObservedFilterSupport"]==true,b,c)?;
    let mut records=Vec::new();
    let mut original_order_verified=false;
    for (f,fields) in frames.iter().enumerate(){
        let summary=b.with_live_scope(|b|->Result<Value>{
            let posing=Field::read(fields,width,height,cap,minimum,b,c)?;
            let untouched=untouched_pose(&posing,&original,b,c)?;
            let complete=original_coverage&&complete_planes(&planes,&posing,b,c)?;
            if untouched&&!original_order_verified{
                original.verify_unwarped_order(b,c)?;
                original_order_verified=true;
            }
            let mut pixel_hash=Sha256::new();
            pixel_hash.update(b"asterion-e04-native-planar-frame-f64le/1\0");
            for v in [width,height,channels]{pixel_hash.update(u64::try_from(v)?.to_le_bytes());}
            let mut inferred=0usize;let mut unveiled=0usize;let mut first=None;let mut first_unveiled=None;
            let mut revealed_count=0usize;let mut source_chart_pixels=0usize;let mut noncollinear_pixels=0usize;
            let mut repeated_pattern_pixels=0usize;let mut mixed_filter_pixels=0usize;
            let mut distinguish=BTreeMap::new();let mut reappearance_probes=Vec::new();
            let requested=requested.get(&(origin+f));
            for y in 0..height{for x in 0..width{
                let i=y*width+x;
                let (rgba,reason,reveal,local)=if untouched{
                    b.charge(24,c)?;(source.pixel(0,x,y)?,"",None,0)
                }else{composite(&source,&completion,&original,&posing,&planes,complete,f,x,y,local_material,b,c)?};
                let allowed=editable[i].as_bool().ok_or("E_BINDING: typed original-pixel authority")?;
                let rgba=if allowed{rgba}else{
                    let before=source.pixel(0,x,y)?;
                    if before[..channels]!=rgba[..channels]{
                        return Err("E_EVIDENCE: actual planar Motion changes a protected original pixel".into());
                    }
                    before
                };
                if allowed&&local&(MATERIAL_CHORD|MATERIAL_NONCOLLINEAR|MATERIAL_PATTERN)!=0{
                    source_chart_pixels+=1;if local&MATERIAL_NONCOLLINEAR!=0{noncollinear_pixels+=1;}
                    if local&MATERIAL_PATTERN!=0{repeated_pattern_pixels+=1;}}
                if allowed&&local&MATERIAL_MIXED_FOOTPRINT!=0{mixed_filter_pixels+=1;}
                if allowed&&!reason.is_empty(){
                    inferred+=1;
                    if first.is_none(){first=Some((i,reason));}
                    if reason=="newly-uncovered-original-foreground"{
                        unveiled+=1;if first_unveiled.is_none(){first_unveiled=Some(i);}
                    }
                }
                if let Some(reveal)=reveal.filter(|_|allowed){
                    revealed_count+=1;b.charge(32,c)?;
                    if let Some(set)=requested{
                        b.charge(16,c)?;
                        if set.contains(&i){
                            reserve(b,1,4096)?;
                            let mut evidence=reveal.receipt(i);
                            if temporal_material&&reveal.learned_per_layer&&reveal.local_material==0{
                                evidence["temporalRestMaterial"]=json!(true);
                            }
                            reappearance_probes.push(evidence);
                        }
                    }
                    if let std::collections::btree_map::Entry::Vacant(entry)=distinguish.entry((reveal.region,reveal.occluder)){
                        let capacity=reveal.region.len().checked_add(reveal.occluder.len()).and_then(|v|v.checked_add(2048))
                            .ok_or("E_LIMIT: actual revealed material evidence")?;
                        b.reserve(u64::try_from(capacity)?)?;
                        entry.insert((i,reveal.receipt(i)));
                    }
                }
                for k in 0..channels{
                    if !rgba[k].is_finite(){return Err("E_NUMERIC: actual native planar composite".into());}
                    pixel_hash.update((if rgba[k]==0.{0.}else{rgba[k]}).to_le_bytes());
                    if emit{values[(k*encoded+f)*plane+i]=json!(rgba[k]);}
                }
            }}
            let mut witnesses=distinguish.into_values().collect::<Vec<_>>();
            b.charge(u64::try_from(witnesses.len())?.checked_mul(64).ok_or("E_LIMIT: independent revealed material witness ordering")?,c)?;
            witnesses.sort_unstable_by_key(|row|row.0);
            let witnesses=witnesses.into_iter().map(|(_,value)|value).collect::<Vec<_>>();
            let first_revealed=witnesses.first();
            Ok(json!({"schema":"asterion.native-artwork-frame-provenance/1","frame":origin+f,
                "inferredPixels":inferred,"protectedConflicts":0,"firstInferred":first.map(|(i,reason)|json!({"pixelIndex":i,"reason":reason})),
                "firstNewlyUncovered":first_unveiled,"newlyUncoveredPixels":unveiled,"completionIsCanonicalObservation":false,
                "firstRevealedMaterial":first_revealed,"revealedMaterialWitnesses":witnesses,"newlyRevealedMaterialPixels":revealed_count,
                "reappearanceProbes":reappearance_probes,
                "rasterDigest":format!("{:x}",pixel_hash.finalize()),"digestCodec":"asterion-e04-native-planar-frame-f64le/1",
                "separatelyConditionedLayerCandidates":completion.layers.len(),
                "independentlyObservedOriginalRenderPlanes":plane_order.iter().copied().filter(|(_,plane)|plane.inverse.is_none()).map(|((region,layer),plane)|
                    json!({"region":region,"layer":layer,"sourceSha256":plane.sha})).collect::<Vec<_>>(),
                "independentlyReconstructedRenderPlanes":plane_order.iter().copied().filter_map(|((region,layer),plane)|plane.inverse.map(|proof|
                    json!({"region":region,"layer":layer,"derivedSha256":plane.sha,"inverseCalibration":{
                        "fitComposites":proof["fitEvidence"].as_array().into_iter().flatten()
                            .map(|pair|&pair["composite"]["mediaSha256"]).collect::<Vec<_>>(),
                        "heldOutComposite":proof["heldOutEvidence"]["composite"]["mediaSha256"],
                        "knownMaterialTexels":proof["knownMaterialTexels"],"unknownMaterialTexels":proof["unknownMaterialTexels"],
                        "observedOriginalPixels":false}}))).collect::<Vec<_>>(),
                "completeOriginalLayerDomain":complete&&only_observed,"completeLayerMaterialDomain":complete&&!partial,
                "completeObservedLayerFootprintDomain":complete,
                "sourceChartMaterialHypothesisPixels":source_chart_pixels,"sourceChartNoncollinearHypothesisPixels":noncollinear_pixels,
                "sourceChartRepeatedPatternHypothesisPixels":repeated_pattern_pixels,
                "partiallyObservedFilterFootprintPixels":mixed_filter_pixels,
                 "learnedLayerCandidatesAreTaskLocal":true,"learnedLayerRestMaterialAnchorReused":completion.rest_anchor&&!completion.temporal_material,
                "learnedLayerUsesTemporalRestMaterial":completion.rest_anchor&&completion.temporal_material}))
        })?;
        let n=crate::native_program::value_bytes(&summary,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.charge(n.div_ceil(16)+1,c)?;b.reserve(n)?;
        records.push(summary);
    }
    if emit{
        for k in 0..channels{for f in frames.len()..encoded{
            let offset=(k*encoded+f)*plane;
            for i in offset..offset+plane{
                b.charge(1,c)?;
                values[i]=if let Some(scene)=&completion.scene{
                    real(&scene.values[i])?;scene.values[i].clone()
                }else{source.values[k*plane+i-offset].clone()};
            }
        }}
    }
    b.reserve(4096)?;
    let mut result=json!({"inspection":records[0],"media":null});
    result["frameProvenance"]=Value::Array(records);
    if emit{result["media"]=json!({"shape":[1,channels,encoded,height,width]});result["media"]["values"]=Value::Array(values);}
    Ok(result)
}

#[cfg(test)]
mod future_indexed_artwork_raster_fixtures{
    use super::*;
    #[test]
    fn short_exact_chart_sum_does_not_change_symbolic_source_address_on_cancellation(){
        let reduction=crate::native_program::assignment::sum_three_display;
        assert_eq!(reduction([1.0e16,1.,-1.0e16]).unwrap(),1.);
        assert_eq!(reduction([1.,2f64.powi(-53),0.]).unwrap(),1.);
        assert_eq!(reduction([1.,2f64.powi(-52),2f64.powi(-53)]).unwrap(),1.+2f64.powi(-51));
        assert_eq!(reduction([-1.0e16,-1.,1.0e16]).unwrap(),-1.);
    }

    #[test]
    fn native_ordinary_animation_reveals_independently_observed_lower_plane_and_clear_canvas(){
        let c=AtomicBool::new(false);
        let source="a".repeat(64);let authority="b".repeat(64);
        let under="c".repeat(64);let over="d".repeat(64);
        let rect=|left:f64,right:f64|[
            [[left,-0.5],[right,-0.5],[left,0.5]],[[right,-0.5],[right,0.5],[left,0.5]]];
        let cell=|region,layer,points,original|json!({"region":region,"layer":layer,"points":points,
            "original":original,"opacity":1.,"flow":[0.,0.],"pigment":[]});
        let base=rect(-0.5,0.5).map(|p|cell("actual under",1,p,p));
        let cover=rect(-0.5,1.5).map(|p|cell("actual over",2,p,p));
        let moved=rect(1.5,3.5).into_iter().zip(rect(-0.5,1.5)).map(|(p,z)|cell("actual over",2,p,z));
        let original=base.iter().cloned().chain(cover).collect::<Vec<_>>();
        let posed=base.into_iter().chain(moved).collect::<Vec<_>>();
        // A genuine blue lower plate under an opaque orange pixel. The
        // second, half-alpha orange pixel has no independently drawn base.
        let alpha=128./127.5-1.;
        let mut input=json!({"source":{"sourceSha256":source,"originalLayerAuthority":authority,
            "pixels":{"shape":[1,4,1,4],"values":[1.,1.,-1.,-1.,alpha,alpha,-1.,-1.,-1.,-1.,-1.,-1.,1.,alpha,-1.,-1.]},
            "locality":{"editable":[true,true,true,true]}},
            "completion":{"shape":[1,4,1,1,4],"values":null,"authority":"complete-original-material-no-completion"},
            "originalCells":original,"frames":[posed],"origin":0,"emitMedia":true});
        let mut program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"width":4,"height":1,"maximumFrames":1,
            "maximumCells":16,"minimumArea":0.01,
            "originalRenderPlanes":[{"artworkSha256":source,"authoritySha256":authority,"planes":[
                {"region":"actual under","layer":1,"rect":[0,0,1,1],"rgbaHex":"0000ffff","sourceSha256":under},
                {"region":"actual over","layer":2,"rect":[0,0,2,1],"rgbaHex":"ff8000ffff800080","sourceSha256":over}]}]});
        let mut b=Budget::new(1<<24,1<<25);
        let actual=render(&program,&input,&mut b,&c).unwrap();
        let pixels=actual["media"]["values"].as_array().unwrap();
        assert_eq!([&pixels[0],&pixels[4],&pixels[8],&pixels[12]],[&json!(-1.),&json!(-1.),&json!(1.),&json!(1.)]);
        assert_eq!([&pixels[1],&pixels[5],&pixels[9],&pixels[13]],[&json!(-1.),&json!(-1.),&json!(-1.),&json!(-1.)]);
        assert!((pixels[15].as_f64().unwrap()-alpha).abs()<1e-14);
        assert_eq!(actual["inspection"]["completeOriginalLayerDomain"],true);
        assert_eq!(actual["inspection"]["inferredPixels"],0);
        assert_eq!(actual["inspection"]["independentlyObservedOriginalRenderPlanes"][0]["sourceSha256"],under);
        input["source"]["locality"]["editable"][0]=json!(false);
        let mut b=Budget::new(1<<24,1<<25);
        assert!(render(&program,&input,&mut b,&c).is_err());

        // Reopening the exact same opaque top layer must retain the
        // original decoded binary32 sample even when the lower visible
        // geometry changes elsewhere. Compare no floating tolerance.
        let mut changed=input["originalCells"].as_array().unwrap().clone();
        for row in changed.iter_mut().take(2){
            for point in row["points"].as_array_mut().unwrap(){
                point[0]=json!(point[0].as_f64().unwrap()+2.);
            }
        }
        input["frames"][0]=Value::Array(changed);
        let decoded_green=f64::from(128_f32/127.5-1.);
        input["source"]["pixels"]["values"][4]=json!(decoded_green);
        let mut b=Budget::new(1<<24,1<<25);
        let covered=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(covered["media"]["values"][4].as_f64().unwrap().to_bits(),decoded_green.to_bits());

        // Original flattened alpha remains opaque, but physical top is
        // translucent. Its formerly hidden base is now visible in color,
        // so the protected pixel must reject the change, not retain it.
        program["originalRenderPlanes"][0]["planes"][1]["rgbaHex"]=json!("ff800080ff800080");
        input["source"]["pixels"]["values"][0]=json!(128./127.5-1.);
        input["source"]["pixels"]["values"][4]=json!(64./127.5-1.);
        input["source"]["pixels"]["values"][8]=json!(127./127.5-1.);
        let mut b=Budget::new(1<<24,1<<25);
        assert!(render(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn native_hidden_material_is_continued_in_its_own_original_chart_not_from_occluder_or_scene_fallback(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let bases=[[[0.,0.],[4.,0.],[0.,4.]],[[4.,0.],[4.,4.],[0.,4.]]];
        let cover=[[1.75,1.75],[2.5,1.75],[1.75,2.5]];
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let base=bases.map(|p|cell("painted fabric",1,p));
        let mask=cell("independent decoration",2,cover);
        let mut pixels=[[0.;4];25];
        for y in 0..5{for x in 0..5{
            pixels[y*5+x]=[0.125*x as f64,0.125*y as f64,-0.5,1.];
        }}
        let hidden=12;
        pixels[hidden]=[-1.,1.,-1.,1.];
        let make=|pixels:[Pixel;25]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let scene=make([[-1.,-1.,1.,1.];25]);
        let mut input=json!({"source":{"pixels":{"shape":[1,4,5,5],"values":make(pixels)},"locality":{"editable":vec![true;25]}},
            "completion":{"shape":[1,4,1,5,5],"values":scene},"originalCells":[base[0],base[1],mask],
            "frames":[base],"origin":0,"emitMedia":true});
        let mut program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":5,"width":5,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01,
            "sourceChartMaterialContinuation":{"schema":"asterion.native-planar-source-chart-continuation/1",
                "radiusPx":3,"maximumPremultipliedDisagreement":0.001}});
        let out=render(&program,&input,&mut b,&c).unwrap();
        for (k,v) in [0.25,0.25,-0.5,1.].into_iter().enumerate(){
            assert!((out["media"]["values"][k*25+hidden].as_f64().unwrap()-v).abs()<1e-14);
        }
        let receipt=&out["inspection"];
        assert_eq!(receipt["sourceChartMaterialHypothesisPixels"],1);
        assert_eq!(receipt["firstRevealedMaterial"]["sourceChartMaterialHypothesis"],true);
        assert_eq!(receipt["firstRevealedMaterial"]["separatelyConditionedLayerCandidate"],false);
        assert_eq!(receipt["completionIsCanonicalObservation"],false);
        let prepare=json!({"schema":"asterion.native-artwork-chart-candidate-window/1",
            "channels":4,"width":5,"height":5,"maximumFrames":1,"maximumCells":16,"minimumArea":0.01,
            "maximumLayersPerRay":4,"policy":{"schema":"asterion.native-planar-source-chart-candidate-policy/1",
               "radiusPx":3,"maximumPremultipliedDisagreement":0.001,"maximumCandidatesPerFrame":32}});
        let candidates=prepare_chart_candidates(&prepare,&input,&mut b,&c).unwrap();
        let rows=candidates["frames"][0]["rows"].as_array().unwrap();
        assert_eq!(rows.len(),1);
        assert_eq!(rows[0]["region"],"painted fabric");
        assert_eq!(rows[0]["pixelIndex"],hidden);
        assert_eq!(rows[0]["isOriginalObservation"],false);
        for (actual,expected) in rows[0]["values"].as_array().unwrap().iter().zip([0.25,0.25,-0.5,1.]){
            assert!((actual.as_f64().unwrap()-expected).abs()<1e-14);
        }
        input["emitMedia"]=json!(false);
        let resumed=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(resumed["inspection"]["rasterDigest"],receipt["rasterDigest"]);
        input["emitMedia"]=json!(true);
        input["source"]["locality"]["editable"][hidden]=json!(false);
        assert!(render(&program,&input,&mut b,&c).is_err());
        assert_eq!(prepare_chart_candidates(&prepare,&input,&mut b,&c).unwrap()["frames"][0]["rows"],json!([]));
        input["source"]["locality"]["editable"][hidden]=json!(true);

        // A discontinuity in a single chord is inconsistent with the other
        // source directions. Do not copy occluder paint or claim that fit.
        pixels[11][0]=-1.;pixels[13][0]=-1.;
        input["source"]["pixels"]["values"]=json!(make(pixels));
        let disagreement=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(disagreement["inspection"]["sourceChartMaterialHypothesisPixels"],0);
        assert_eq!(disagreement["media"]["values"][hidden],-1.);
        assert_eq!(prepare_chart_candidates(&prepare,&input,&mut b,&c).unwrap()["frames"][0]["rows"],json!([]));

        // Explicit separately conditioned authority retains its own path.
        pixels[11][0]=0.125;pixels[13][0]=0.375;
        input["source"]["pixels"]["values"]=json!(make(pixels));
        program["maximumLearnedMaterialRegions"]=json!(1);
        input["completion"]["layerBank"]=json!({"schema":"asterion.native-planar-learned-layer-bank/1","regions":[
            {"region":"painted fabric","layer":1,"conditionDigest":"a".repeat(64),
                "media":{"shape":[1,4,1,5,5],"values":make([[0.75,0.25,0.5,1.];25])}}]});
        let bank=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(bank["media"]["values"][hidden],0.75);
        assert_eq!(bank["inspection"]["sourceChartMaterialHypothesisPixels"],0);
        assert_eq!(bank["inspection"]["firstRevealedMaterial"]["separatelyConditionedLayerCandidate"],true);
    }

    #[test]
    fn repeated_original_fabric_pattern_recovers_a_hidden_texel_without_cross_chart_or_conflicting_paint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let width=15usize;
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let fields=json!([
            cell("woven fabric",1,[[0.,0.],[14.,0.],[0.,14.]]),cell("woven fabric",1,[[14.,0.],[14.,14.],[0.,14.]]),
            cell("opaque foreground",2,[[6.8,6.8],[7.25,6.8],[6.8,7.25]])]);
        let original=Field::read(&fields,width,width,8,0.01,&mut b,&c).unwrap();
        let texture=|x:usize,y:usize|[[0.,0.75,-0.2,-0.8][x%4],[0.6,-0.6,0.1,0.4][y%4],
            0.15*(x%4)as f64-0.1*(y%4)as f64,1.];
        let mut pixels=(0..width*width).map(|p|texture(p%width,p/width)).collect::<Vec<_>>();
        let hidden=7*width+7;
        pixels[hidden]=[1.,-1.,1.,1.];
        let native=|pixels:&[Pixel]|json!({"shape":[1,4,width,width],"values":(0..4)
            .flat_map(|k|pixels.iter().map(move |p|p[k])).collect::<Vec<_>>()});
        let raster=native(&pixels);
        let evidence=Media::read(&raster,[1,4,1,width,width],true).unwrap();
        let colour=LocalMaterial{radius:5,disagreement:0.01,pattern:None};
        let chart=&original.cells[0];
        let point=[7.,7.];
        assert!(local_material_source(&original,&evidence,Some(chart),point,colour,&mut b,&c).unwrap().is_none());
        let recurrent=LocalMaterial{pattern:Some(LocalPattern{radius:2,search:128,contrast:0.05,residual:0.01}),..colour};
        let (actual,kind)=local_material_source(&original,&evidence,Some(chart),point,recurrent,&mut b,&c).unwrap().unwrap();
        assert_eq!(kind,MATERIAL_PATTERN);
        for (u,v) in actual.into_iter().zip(texture(7,7)){assert!((u-v).abs()<1e-14);}
        // This distinct donor matches the visible target ring but proposes an
        // incompatible center. No choosing a convenient minority or mode.
        pixels[7*width+3][0]=0.5;
        let contradictory=native(&pixels);
        let contrary=Media::read(&contradictory,[1,4,1,width,width],true).unwrap();
        assert!(local_material_source(&original,&contrary,Some(chart),point,recurrent,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn hidden_source_chord_cannot_cross_disconnected_subpixel_material(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let cell=|points|json!({"region":"same-id","layer":2,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let fields=json!([
            cell([[0.,0.],[2.125,0.],[0.,4.]]),
            cell([[2.125,0.],[2.125,4.],[0.,4.]]),
            cell([[2.25,0.],[4.,0.],[2.25,4.]]),
            cell([[4.,0.],[4.,4.],[2.25,4.]])
        ]);
        let original=Field::read(&fields,5,5,8,0.01,&mut b,&c).unwrap();
        let chart=&original.cells[0];
        for p in [[2.,2.],[2.5,2.],[3.,2.]]{assert!(chart_support(&original,Some(chart),p,&mut b,&c).unwrap());}
        assert!(!chart_step(&original,chart,[2.,2.],[3.,2.],&mut b,&c).unwrap());
        assert!(chart_step(&original,chart,[1.,2.],[2.,2.],&mut b,&c).unwrap());
    }

    #[test]
    fn filter_cannot_blend_across_a_gap_between_same_labelled_material_components(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let cell=|points|json!({"region":"shared signed label","layer":2,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let fields=json!([
            cell([[0.,0.],[1.375,0.],[0.,4.]]),cell([[1.375,0.],[1.375,4.],[0.,4.]]),
            cell([[1.625,0.],[4.,0.],[1.625,4.]]),cell([[4.,0.],[4.,4.],[1.625,4.]])
        ]);
        let original=Field::read(&fields,5,5,8,0.01,&mut b,&c).unwrap();
        let pixels=json!({"shape":[1,4,5,5],"values":vec![1.;100]});
        let media=Media::read(&pixels,[1,4,1,5,5],true).unwrap();
        let chart=&original.cells[0];
        let point=[1.25,2.];
        assert!(chart_support(&original,Some(chart),point,&mut b,&c).unwrap());
        assert_eq!(shaped_source(&original,&media,point,chart,false,&mut b,&c).unwrap().0,None);
        assert_eq!(local_material_source(&original,&media,Some(chart),point,LocalMaterial{radius:2,disagreement:0.01,pattern:None},&mut b,&c).unwrap(),None);
    }

    #[test]
    fn exact_fine_chart_walk_continues_actual_paint_and_rejects_an_invisible_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let grid=[0.,1.25,1.5,1.75,2.25,2.5,2.75,4.];
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let make_chart=|gap:bool|{
            let mut rows=Vec::new();
            for y in 0..grid.len()-1{for x in 0..grid.len()-1{
                if gap&&(matches!(x,2|4)||matches!(y,2|4)){continue;}
                let [a,z]=[grid[x],grid[x+1]];let [lo,hi]=[grid[y],grid[y+1]];
                rows.push(cell("native textile",1,[[a,lo],[z,lo],[a,hi]]));
                rows.push(cell("native textile",1,[[z,lo],[z,hi],[a,hi]]));
            }}
            rows
        };
        let hide=cell("independent decoration",2,[[1.875,1.875],[2.5,1.875],[1.875,2.5]]);
        let hidden=12;
        let mut pixels=[[-1.;4];25];
        for y in 0..5{for x in 0..5{pixels[5*y+x]=[0.125*x as f64,0.125*y as f64,-0.5,1.];}}
        pixels[hidden]=[-1.,1.,-1.,1.];
        let nchw=|pixels:[Pixel;25]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut posed=make_chart(false);let mut original=posed.clone();original.push(hide.clone());
        let mut input=json!({"source":{"pixels":{"shape":[1,4,5,5],"values":nchw(pixels)},"locality":{"editable":vec![true;25]}},
            "completion":{"shape":[1,4,1,5,5],"values":nchw([[-1.,-1.,1.,1.];25])},"originalCells":original,
            "frames":[posed],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"width":5,"height":5,
            "maximumFrames":1,"maximumCells":128,"minimumArea":0.001,
            "sourceChartMaterialContinuation":{"schema":"asterion.native-planar-source-chart-continuation/1",
                "radiusPx":2,"maximumPremultipliedDisagreement":0.001}});
        let measured=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(measured["inspection"]["sourceChartMaterialHypothesisPixels"],1);
        assert_eq!(measured["inspection"]["firstRevealedMaterial"]["sourceChartMaterialHypothesis"],true);
        assert_eq!(measured["inspection"]["completionIsCanonicalObservation"],false);
        for (k,v) in [0.25,0.25,-0.5,1.].into_iter().enumerate(){
            assert!((measured["media"]["values"][k*25+hidden].as_f64().unwrap()-v).abs()<1e-14);
        }
        input["emitMedia"]=json!(false);
        let resumed=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(resumed["inspection"]["rasterDigest"],measured["inspection"]["rasterDigest"]);

        // The hole leaves every integer paint sample present, but none
        // belongs to the centre's actual connected support component.
        input["emitMedia"]=json!(true);
        posed=make_chart(true);original=posed.clone();original.push(hide);
        input["originalCells"]=json!(original);input["frames"]=json!([posed]);
        let unresolved=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(unresolved["inspection"]["sourceChartMaterialHypothesisPixels"],0);
        assert_eq!(unresolved["media"]["values"][hidden],-1.);
    }

    #[test]
    fn native_noncollinear_visible_backing_recovers_a_real_reveal_with_no_opposing_chord(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<25);
        let width=9;let plane=width*width;
        let center=[4usize,4usize];let center_index=center[1]*width+center[0];
        let witness=[[2,3],[7,3],[4,7],[1,5],[5,1],[6,6]];
        let original_color=|[x,y]:[usize;2]|[0.125+(x as f64-4.)/32.,-0.25+(y as f64-4.)/32.,0.5,1.];
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let base=cell("native silk",1,[[-2.,-2.],[20.,-2.],[-2.,20.]]);
        let mut original=vec![base.clone()];let mut posed=vec![base];
        let mut source=vec![[1.,-1.,-1.,1.];plane];
        for y in 0..width{for x in 0..width{
            let xy=[x,y];
            if witness.contains(&xy){
                source[y*width+x]=original_color(xy);
            }else{
                let [x,y]=xy.map(|v|v as f64);
                let covered=cell("independent foreground",2,[[x-0.25,y-0.25],[x+0.5,y-0.25],[x-0.25,y+0.5]]);
                if xy!=center{posed.push(covered.clone());}
                original.push(covered);
            }
        }}
        let make=|pixels:&[Pixel]|(0..4).flat_map(|k|pixels.iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut input=json!({"source":{"pixels":{"shape":[1,4,width,width],"values":make(&source)},"locality":{"editable":vec![true;plane]}},
            "completion":{"shape":[1,4,1,width,width],"values":make(&vec![[-1.,-1.,1.,1.];plane])},
            "originalCells":original,"frames":[posed],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":width,"width":width,
            "maximumFrames":1,"maximumCells":100,"minimumArea":0.01,
            "sourceChartMaterialContinuation":{"schema":"asterion.native-planar-source-chart-continuation/1",
                "radiusPx":3,"maximumPremultipliedDisagreement":0.001}});
        let out=render(&program,&input,&mut b,&c).unwrap();
        for (k,v) in original_color(center).into_iter().enumerate(){
            assert!((out["media"]["values"][k*plane+center_index].as_f64().unwrap()-v).abs()<1e-14);
        }
        let receipt=&out["inspection"];
        assert_eq!(receipt["sourceChartNoncollinearHypothesisPixels"],1);
        assert_eq!(receipt["firstRevealedMaterial"]["sourceChartNoncollinearHypothesis"],true);
        assert_eq!(receipt["completionIsCanonicalObservation"],false);

        // A new sparse completion with the same-chart priority must not
        // allocate a learned region for paint its real renderer can recover.
        let mut sparse=program.clone();
        sparse["maximumLearnedMaterialRegions"]=json!(1);
        sparse["learnedLayerCoordinateDomain"]=json!("original-rest-canvas");
        let mut demand=sparse.clone();
        demand["measureLayerDemand"]=json!(true);
        let mut query=input.clone();
        query["completion"]=Value::Null;query["emitMedia"]=json!(false);
        query["frames"]=json!([input["frames"][0],input["frames"][0]]);
        let mut check=Budget::new(1<<28,1<<28);
        let legacy=render(&demand,&query,&mut check,&c).unwrap();
        assert_eq!(legacy["layers"],json!([{"region":"native silk","layer":1}]));
        query["source"]["preferLocalChartMaterial"]=json!(true);
        let ordinary=render(&demand,&query,&mut check,&c).unwrap();
        assert_eq!(ordinary["layers"],json!([]));
        assert_eq!(ordinary["constructedMedia"],false);
        let mut new_window=input.clone();
        new_window["source"]["preferLocalChartMaterial"]=json!(true);
        new_window["completion"]["ownedLayerDemand"]=json!(true);
        let rendered=render(&sparse,&new_window,&mut check,&c).unwrap();
        assert_eq!(rendered["media"],out["media"]);
        assert_eq!(rendered["inspection"]["separatelyConditionedLayerCandidates"],0);
        new_window["source"]["preferLocalChartMaterial"]=json!(false);
        assert!(render(&sparse,&new_window,&mut check,&c).is_err());
        // A contradictory observed anchor cannot be ignored to find a
        // superficially coherent pair. The existing scene candidate remains
        // strictly inferred and never enters the material anchor fit.
        let [x,y]=witness[0];
        source[y*width+x][2]=-0.5;
        input["source"]["pixels"]["values"]=json!(make(&source));
        let bad=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(bad["inspection"]["sourceChartNoncollinearHypothesisPixels"],0);
        assert_eq!(bad["media"]["values"][2*plane+center_index],1.);
    }

    #[test]
    fn native_material_demand_reopens_only_unknown_visible_layer_rays_and_never_renders_a_candidate(){
        let c=AtomicBool::new(false);
        let points=[[0.,0.],[3.,0.],[0.,2.]];
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,"original":points,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let base=cell("possible hidden underpaint",1,points);
        let cover=cell("actual visible cover",2,[[0.75,-0.25],[1.5,-0.25],[0.75,1.]]);
        let mut pixels=[[1.,-1.,-1.,1.];12];pixels[1]=[-1.,1.,-1.,1.];
        let values=(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut planned=json!({"source":{"pixels":{"shape":[1,4,3,4],"values":values},
            "sourceSha256":"a".repeat(64),"locality":{"editable":vec![true;12]}},
            "completion":null,"originalCells":[base,cover],"frames":[[base,cover],[base]],"origin":0,"emitMedia":false});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":4,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01,
            "measureLayerDemand":true,"maximumLearnedMaterialRegions":2});
        let observe=|r:&Value|render(&program,r,&mut Budget::new(1<<24,1<<25),&c).unwrap();
        let report=observe(&planned);
        assert_eq!(report["checkedFrames"],2);
        assert_eq!(report["layers"],json!([{"region":"possible hidden underpaint","layer":1}]));
        // A hidden RGBA layer has unknown intrinsic alpha. Until it is
        // resolved, the canvas beneath it may also be exposed; discovering
        // that dependency does not construct or certify any candidate pixels.
        assert_eq!(report["unknownCanvas"],true);
        assert_eq!(report["constructedMedia"],false);
        assert!(report.get("media").is_none());
        planned["frames"][1]=planned["frames"][0].clone();
        let unchanged=observe(&planned);
        assert_eq!(unchanged["layers"],json!([]));
        assert_eq!(unchanged["unknownCanvas"],false);
        planned["emitMedia"]=json!(true);
        assert!(render(&program,&planned,&mut Budget::new(1<<24,1<<25),&c).is_err());
    }

    #[test]
    fn actual_window_uses_original_region_footprint_and_terminal_digest_without_materializing_a_second_raster(){
        // Admit the exact-predicate scratch and retained proof records;
        // this is a geometric correctness fixture, not a depleted-memory trial.
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<22);
        let points=[[0.,0.],[3.,0.],[0.,2.]];
        let cell=|region,layer,posed,original|json!({"region":region,"layer":layer,"points":posed,"original":original,
            "opacity":1.,"flow":[0.,0.],"pigment":[]});
        let original=cell("ribbon",0,points,points);
        let cover=[[0.75,-0.25],[1.5,-0.25],[0.75,1.]];
        let hair=cell("hair",1,cover,cover);
        let posed=cell("ribbon",0,points,[[0.5,0.],[3.,0.],[0.,2.]]);
        let make=|pixels:[Pixel;12]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut pixels=[[1.,-1.,-1.,1.];12];pixels[1]=[-1.,1.,-1.,1.];
        let mut input=json!({"source":{"pixels":{"shape":[1,4,3,4],"values":make(pixels)},"locality":{"editable":vec![true;12]}},
            "completion":{"shape":[1,4,1,3,4],"values":make([[-1.,-1.,1.,1.];12])},"originalCells":[original,hair],
            "frames":[[posed]],"origin":5,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":4,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01});
        let out=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(out["media"]["values"][0],-1.);
        assert_eq!(out["media"]["values"][24],1.);
        assert_eq!(out["inspection"]["firstInferred"]["reason"],"occlusion-crosses-source-filter-footprint");
        assert_eq!(out["inspection"]["frame"],5);
        let mut uncovered=input.clone();
        let base=uncovered["originalCells"][0].clone();
        uncovered["frames"]=json!([[base]]);
        let exposed=render(&program,&uncovered,&mut b,&c).unwrap();
        let reveal=&exposed["inspection"]["firstRevealedMaterial"];
        assert_eq!(reveal["region"],"ribbon");
        assert_eq!(reveal["originalOccluder"],"hair");
        assert_eq!(reveal["pixelIndex"],1);
        assert_eq!(reveal["sourceCoordinate"],json!([1.,0.]));
        assert_eq!(reveal["completionSample"],json!([-1.,-1.,1.,1.]));
        assert_eq!(exposed["media"]["values"][25],1.);
        assert_eq!(exposed["inspection"]["completionIsCanonicalObservation"],false);
        assert_eq!(out["inspection"]["newlyRevealedMaterialPixels"],0);
        // Current direct-artwork kernels preserve known red and only ask the
        // learned candidate for the hidden rest tap. The green cover never
        // leaks into the output. Legacy signed kernels retain sampled mode.
        let mut current=program.clone();
        current["preservePartiallyObservedFilterSupport"]=json!(true);
        let mixed=render(&current,&input,&mut b,&c).unwrap();
        assert_eq!(mixed["media"]["values"][0],0.);
        assert_eq!(mixed["media"]["values"][12],-1.);
        assert_eq!(mixed["media"]["values"][24],0.);
        assert_eq!(mixed["media"]["values"][36],1.);
        assert_eq!(mixed["inspection"]["firstInferred"]["reason"],"subpixel-original-and-completed-material");
        assert!(mixed["inspection"]["partiallyObservedFilterFootprintPixels"].as_u64().unwrap()>0);
        assert_eq!(mixed["inspection"]["completionIsCanonicalObservation"],false);
        input["emitMedia"]=json!(false);
        let mixed_inspected=render(&current,&input,&mut b,&c).unwrap();
        assert_eq!(mixed_inspected["inspection"]["rasterDigest"],mixed["inspection"]["rasterDigest"]);
        let inspected=render(&program,&input,&mut b,&c).unwrap();
        assert_eq!(inspected["inspection"]["rasterDigest"],out["inspection"]["rasterDigest"]);
        assert!(inspected["media"].is_null());
        let mut shorter=input.clone();
        let first=make([[-1.,-1.,1.,1.];12]);
        let second=make([[1.,0.5,-1.,1.];12]);
        shorter["completion"]=json!({"shape":[1,4,2,3,4],"values":(0..4).flat_map(|k|
            first[k*12..(k+1)*12].iter().chain(second[k*12..(k+1)*12].iter())).copied().collect::<Vec<_>>()});
        let mut two=program.clone();two["maximumFrames"]=json!(2);
        let borrowed=render(&two,&shorter,&mut b,&c).unwrap();
        assert_eq!(borrowed["inspection"]["rasterDigest"],inspected["inspection"]["rasterDigest"]);
        assert!(borrowed["media"].is_null());
        input["source"]["locality"]["editable"][0]=json!(false);
        assert!(render(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn all_intersected_depths_are_checked_and_local_unchanged_translucency_preserves_original(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<25);
        let same=[[0.,0.],[2.,0.],[0.,2.]];
        let separate=[[4.,0.],[5.,0.],[4.,2.]];
        let cell=|region,layer,opacity,points,original|json!({"region":region,"layer":layer,"points":points,
            "original":original,"opacity":opacity,"flow":[0.,0.],"pigment":[]});
        let front=cell("front",3,0.5,same,same);
        let lower=cell("lower",1,0.6,same,same);
        let conflict=cell("unrelated",1,1.,same,same);
        let ambiguous=json!([front.clone(),lower.clone(),conflict.clone()]);
        let field=Field::read(&ambiguous,6,3,16,0.01,&mut b,&c).unwrap();
        assert!(field.hit([1.,0.],&mut b,&c).is_err());
        let make=|pixels:[Pixel;18]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut pixels=[[-1.,1.,-1.,1.];18];
        pixels[1]=[0.25,-0.25,0.5,0.2];
        let unrelated=cell("moving",5,1.,separate,separate);
        let moved=cell("moving",5,1.,[[3.,0.],[4.,0.],[3.,2.]],separate);
        let mut allowed=vec![true;18];allowed[1]=false;
        let input=json!({"source":{"pixels":{"shape":[1,4,3,6],"values":make(pixels)},"locality":{"editable":allowed}},
            "completion":{"shape":[1,4,1,3,6],"values":make([[-1.,-1.,1.,1.];18])},
            "originalCells":[front.clone(),lower.clone(),unrelated],
            "frames":[[lower,front,moved]],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":6,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01});
        let out=render(&program,&input,&mut b,&c).unwrap();
        for(k,truth)in pixels[1].into_iter().enumerate(){assert_eq!(out["media"]["values"][18*k+1],truth);}
        let mut unchanged=input.clone();
        unchanged["originalCells"]=ambiguous.clone();
        unchanged["frames"]=json!([ambiguous]);
        assert!(render(&program,&unchanged,&mut b,&c).is_err());
        let mut static_ok=input.clone();
        static_ok["frames"]=json!([static_ok["originalCells"]]);
        let static_out=render(&program,&static_ok,&mut b,&c).unwrap();
        for(k,truth)in pixels[1].into_iter().enumerate(){assert_eq!(static_out["media"]["values"][18*k+1],truth);}
        let mut changed=input.clone();
        changed["frames"][0][0]["flow"]=json!([0.25,0.]);
        assert!(render(&program,&changed,&mut b,&c).is_err());
    }

    #[test]
    fn exact_moving_material_seam_admits_shared_address_and_rejects_mislabeled_same_layer_overlap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[0.,0.],[3.,0.],[0.,3.]];
        let z=[[3.,0.],[3.,3.],[0.,3.]];
        let shifted=|tri:[[f64;2];3]|tri.map(|[x,y]|[x+1.,y+0.125]);
        let cell=|points,original|json!({"region":"ribbon","layer":2,"points":points,
            "original":original,"opacity":1.,"flow":[0.,0.],"pigment":[]});
        let compatible=json!([cell(a,shifted(a)),cell(z,shifted(z))]);
        let exact=Field::read(&compatible,4,4,8,0.01,&mut b,&c).unwrap();
        assert!(exact.hit([1.,2.],&mut b,&c).unwrap().is_some());
        // A shared region, depth and appearance do not authorize two
        // different actual inverse material coordinates. The discrepancy
        // is smaller than the absolute coordinate's binary64 ulp.
        let mut wrong=compatible.clone();
        wrong[1]["flow"]=json!([f64::from_bits(1),0.]);
        let mismapped=Field::read(&wrong,4,4,8,0.01,&mut b,&c).unwrap();
        assert!(mismapped.hit([1.,2.],&mut b,&c).is_err());
        let overlap=json!([cell(a,shifted(a)),cell(a,a)]);
        let ambiguous=Field::read(&overlap,4,4,8,0.01,&mut b,&c).unwrap();
        assert!(ambiguous.hit([1.,1.],&mut b,&c).is_err());
    }

    #[test]
    fn zero_opacity_geometry_does_not_replace_moving_independently_visible_lower_paint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[0.,0.],[1.,0.],[0.,2.]];
        let z=[[2.,0.],[3.,0.],[2.,2.]];
        let cell=|region,layer,opacity,points,original|json!({"region":region,"layer":layer,"points":points,
            "original":original,"opacity":opacity,"flow":[0.,0.],"pigment":[]});
        let make=|pixels:[Pixel;12]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut pixels=[[-1.,1.,-1.,1.];12];pixels[0]=[1.,-1.,-1.,1.];
        let input=json!({"source":{"pixels":{"shape":[1,4,3,4],"values":make(pixels)},"locality":{"editable":vec![true;12]}},
            "completion":{"shape":[1,4,1,3,4],"values":make([[-1.,-1.,1.,1.];12])},
            "originalCells":[cell("ribbon",1,1.,a,a),cell("invisible-cover",5,0.,a,a)],
            "frames":[[cell("ribbon",1,1.,z,a),cell("invisible-cover",5,0.,z,a)]],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":4,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01});
        let out=render(&program,&input,&mut b,&c).unwrap();
        for (k,expected) in pixels[0].into_iter().enumerate(){assert_eq!(out["media"]["values"][12*k+2],expected);}
        assert_eq!(out["inspection"]["newlyRevealedMaterialPixels"],0);
        // The geometric ambiguity is still invalid even when these
        // declarations would have no photometric contribution.
        let mut conflict=input.clone();
        conflict["frames"][0].as_array_mut().unwrap().push(cell("wrong-owner",5,0.,z,a));
        assert!(render(&program,&conflict,&mut b,&c).is_err());
    }

    #[test]
    fn independently_conditioned_nonuniform_ink_reappears_from_the_same_rest_texel_under_different_deformations()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32<<20,1<<26);
        let rest=[[0.,0.],[2.,0.],[0.,2.]];
        let shifted=[[2.,0.],[4.,0.],[2.,2.]];
        let stretched=[[3.,0.],[7.,0.],[3.,2.]];
        let cell=|region,depth,points|json!({"region":region,"layer":depth,"points":points,
            "original":rest,"opacity":1.,"flow":[0.,0.],"pigment":[]});
        let rgba=|frames:usize,p:Pixel| (0..4).flat_map(|ch|vec![p[ch];frames*24]).collect::<Vec<_>>();
        let mut paint=rgba(1,[-1.,-1.,1.,1.]); // Screen-space lookup would read blue at both destinations.
        paint[0]=1.;paint[48]=-1.; // The same underlying material coordinate is red.
        let input=json!({"source":{"pixels":{"shape":[1,4,3,8],"values":rgba(1,[-1.,1.,-1.,1.])},
                "locality":{"editable":vec![true;24]}},
            "completion":{"shape":[1,4,3,3,8],"values":rgba(3,[0.,0.,0.,1.]),"layerBank":{
                "schema":"asterion.native-planar-learned-layer-bank/2","materialCoordinateDomain":"original-rest-canvas",
                "anchorFrame":0,"regions":[{"region":"ink","layer":1,"conditionDigest":"d".repeat(64),
                "media":{"shape":[1,4,1,3,8],"values":paint}}]}},
            "originalCells":[cell("ink",1,rest),cell("cover",2,rest)],
            "frames":[[cell("ink",1,rest),cell("cover",2,rest)],[cell("ink",1,shifted)],[cell("ink",1,stretched)]],
            "origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":8,
            "maximumFrames":3,"maximumCells":16,"minimumArea":0.01,"maximumLearnedMaterialRegions":1,
            "learnedLayerCoordinateDomain":"original-rest-canvas"});
        let out=render(&program,&input,&mut b,&c)?;
        assert_eq!(out["media"]["values"][0],-1.);
        for [frame,pixel] in [[1,2],[2,3]]{
            assert_eq!(out["media"]["values"][frame*24+pixel],1.);
            assert_eq!(out["media"]["values"][(2*3+frame)*24+pixel],-1.);
            assert_eq!(out["frameProvenance"][frame]["learnedLayerRestMaterialAnchorReused"],true);
            assert_eq!(out["frameProvenance"][frame]["completionIsCanonicalObservation"],false);
        }
        Ok(())
    }

    #[test]
    fn temporal_rest_material_changes_at_the_same_chart_point_while_locked_original_remains_exact()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let rest=[[0.,0.],[2.,0.],[0.,2.]];
        let shifted=[[2.,0.],[4.,0.],[2.,2.]];
        let stretched=[[3.,0.],[7.,0.],[3.,2.]];
        let cell=|region,layer,points|json!({"region":region,"layer":layer,"points":points,
            "original":rest,"opacity":1.,"flow":[0.,0.],"pigment":[]});
        let rgba=|frames:usize,p:Pixel| (0..4).flat_map(|ch|vec![p[ch];frames*24]).collect::<Vec<_>>();
        let mut temporal=rgba(3,[-1.,-1.,1.,1.]);
        temporal[24]=1.;temporal[(2*3+1)*24]=-1.; // Red at rest (0,0) at t=1.
        temporal[(3+2)*24]=1.;temporal[(2*3+2)*24]=-1.; // Green there at t=2; screen texels stay blue.
        let mut editable=vec![true;24];editable[23]=false;
        let input=json!({"source":{"pixels":{"shape":[1,4,3,8],"values":rgba(1,[-1.,1.,-1.,1.])},
                "locality":{"editable":editable},"reappearanceProbes":[{"frame":1,"pixelIndex":2},{"frame":2,"pixelIndex":3}]},
            "completion":{"shape":[1,4,3,3,8],"values":rgba(3,[0.,0.,0.,1.]),"layerBank":{
                "schema":"asterion.native-planar-learned-layer-bank/3","materialCoordinateDomain":"original-rest-canvas",
                "regions":[{"region":"ink","layer":1,"conditionDigest":"d".repeat(64),
                "media":{"shape":[1,4,3,3,8],"values":temporal}}]}},
            "originalCells":[cell("ink",1,rest),cell("cover",2,rest)],
            "frames":[[cell("ink",1,rest),cell("cover",2,rest)],[cell("ink",1,shifted)],[cell("ink",1,stretched)]],
            "origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":8,
            "maximumFrames":3,"maximumCells":16,"minimumArea":0.01,"maximumLearnedMaterialRegions":1,
            "learnedLayerCoordinateDomain":"original-rest-canvas","learnedLayerTemporalMaterial":true});
        let out=render(&program,&input,&mut b,&c)?;
        let values=&out["media"]["values"];
        assert_eq!(values[24+2],1.);
        assert_eq!(values[(3+2)*24+3],1.);
        assert_eq!(values[2*24+3],-1.);
        for [frame,index] in [[1,2],[2,3]]{
            assert_eq!(values[(3+frame)*24+23],1.);
            assert_eq!(values[frame*24+23],-1.);
            let probe=&out["frameProvenance"][frame]["reappearanceProbes"][0];
            assert_eq!(probe["pixelIndex"],index);
            assert_eq!(probe["temporalRestMaterial"],true);
            assert_eq!(probe["sourceCoordinate"],json!([0.,0.]));
        }
        Ok(())
    }

    #[test]
    fn actual_learned_material_bank_composes_two_separate_previously_hidden_layers(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let a=[[0.,0.],[1.,0.],[0.,2.]];
        let z=[[2.,0.],[3.,0.],[2.,2.]];
        let cell=|region,layer,opacity,points,original|json!({"region":region,"layer":layer,"points":points,
            "original":original,"opacity":opacity,"flow":[0.,0.],"pigment":[]});
        let make=|pixel:Pixel| (0..4).flat_map(|ch|[pixel[ch];12]).collect::<Vec<_>>();
        let scene=make([1.,1.,-1.,1.]);
        let bank=|id:&str,layer,sha:&str,paint|json!({"region":id,"layer":layer,"conditionDigest":sha,
            "media":{"shape":[1,4,1,3,4],"values":make(paint)}});
        let mut input=json!({"source":{"pixels":{"shape":[1,4,3,4],"values":make([-1.,1.,-1.,1.])},"locality":{"editable":vec![true;12]}},
            "completion":{"shape":[1,4,1,3,4],"values":scene,"layerBank":{"schema":"asterion.native-planar-learned-layer-bank/1",
                "regions":[bank("near",2,&"a".repeat(64),[1.,-1.,-1.,1.]),bank("far",1,&"b".repeat(64),[-1.,-1.,1.,1.])]}},
            "originalCells":[cell("near",2,1.,a,a),cell("far",1,1.,a,a),cell("old-cover",3,1.,a,a)],
            "frames":[[cell("near",2,0.5,z,a),cell("far",1,0.5,z,a)]],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":4,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01,"maximumLearnedMaterialRegions":2});
        let out=render(&program,&input,&mut b,&c).unwrap();
        for (k,expected) in [0.,-0.5,-0.5,1.].into_iter().enumerate(){assert_eq!(out["media"]["values"][12*k+2],expected);}
        assert_eq!(out["inspection"]["firstRevealedMaterial"]["separatelyConditionedLayerCandidate"],true);
        assert_eq!(out["inspection"]["completionIsCanonicalObservation"],false);
        input["completion"]["layerBank"]["regions"][1]["conditionDigest"]=json!("a".repeat(64));
        assert!(render(&program,&input,&mut b,&c).is_err());
    }

    #[test]
    fn actual_translucent_foreground_composites_known_displaced_lower_original_not_the_generated_fill(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<23);
        let upper=[[0.,0.],[1.,0.],[0.,2.]];
        let lower=[[3.,0.],[4.,0.],[3.,2.]];
        let meeting=[[2.,0.],[3.,0.],[2.,2.]];
        let cell=|region,layer,opacity,points,original|json!({"region":region,"layer":layer,"points":points,
            "original":original,"opacity":opacity,"flow":[0.,0.],"pigment":[]});
        let make=|pixels:[Pixel;18]|(0..4).flat_map(|k|pixels.into_iter().map(move |p|p[k])).collect::<Vec<_>>();
        let mut pixels=[[-1.,1.,-1.,1.];18];
        pixels[0]=[1.,-1.,-1.,1.];pixels[3]=[-1.,-1.,1.,1.];
        let input=json!({"source":{"pixels":{"shape":[1,4,3,6],"values":make(pixels)},"locality":{"editable":vec![true;18]}},
            "completion":{"shape":[1,4,1,3,6],"values":make([[-1.,1.,-1.,1.];18])},
            "originalCells":[cell("top",1,1.,upper,upper),cell("bottom",0,1.,lower,lower)],
            "frames":[[cell("top",1,0.5,meeting,upper),cell("bottom",0,1.,meeting,lower)]],"origin":0,"emitMedia":true});
        let program=json!({"schema":"asterion.native-artwork-raster-window/1","channels":4,"height":3,"width":6,
            "maximumFrames":1,"maximumCells":16,"minimumArea":0.01});
        let out=render(&program,&input,&mut b,&c).unwrap();
        let actual=&out["media"]["values"];
        // Analytic opacity: half independently red, half independently
        // blue. Both the actual backdrop and generator fallback are green.
        for(k,truth)in [0.,-1.,0.,1.].into_iter().enumerate(){assert_eq!(actual[18*k+2],truth);}
    }

}
