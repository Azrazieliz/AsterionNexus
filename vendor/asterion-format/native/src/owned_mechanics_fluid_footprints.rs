//! Conservative rectangular finite-volume surface reconstruction. Each cell
//! owns four original corners and a complete oriented triangle cover. Wet
//! cells materialize their entire horizontal footprint, not just triangles
//! whose neighbouring cell centres happen to be wet. The cellwise constant
//! elevation law is derived from conserved depth; it is not a subcell front.
use super::{arr,decode_face,bytes,real,size,Budget,Result};
use crate::{native_geometry::exact_affine_enclosure,owned_mechanics::interval::Range};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
pub(crate) const SCHEMA:&str="asterion.native-wet-cell-footprints/1";
#[derive(Clone,Copy)]
struct Cell{vertices:[usize;4],heights:[usize;4],planar:[[usize;2];4]}
#[derive(Clone,Copy)]
struct Face{cell:usize,corners:[usize;3],material:usize}
struct Layout{
    name:String,rows:usize,columns:usize,axis:usize,spacing:[f64;2],registration:f64,volume_limit:f64,
    maximum_boundary:usize,x:Vec<f64>,z:Vec<f64>,beds:Vec<f64>,cells:Vec<Cell>,faces:Vec<Face>,winding:i32,exact:bool,
}
fn axes(axis:usize)->Result<[usize;2]>{
    match axis{0=>Ok([1,2]),1=>Ok([0,2]),2=>Ok([0,1]),_=>Err("E_BINDING: original liquid vertical axis".into())}
}
fn pair(v:&Value)->Result<[f64;2]>{let row=arr(v)?;if row.len()!=2{return Err("E_TYPE: actual planar pair".into());}Ok([real(&row[0])?,real(&row[1])?])}
fn add_line(lines:&mut[Option<f64>],i:usize,value:f64)->Result<()>{
    let slot=lines.get_mut(i).ok_or("E_BINDING: original liquid grid line")?;
    if slot.is_some_and(|p|p!=value){return Err("E_EVIDENCE: adjacent finite-volume cells leave a planar gap or overlap".into());}
    *slot=Some(value);Ok(())
}
fn line_values(v:Vec<Option<f64>>,spacing:f64,error:f64,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,bool)>{
    let v=v.into_iter().collect::<Option<Vec<_>>>().ok_or("E_BINDING: incomplete original cell grid lines")?;
    if v.len()<2||v.windows(2).any(|p|p[0]>=p[1]){return Err("E_TOPOLOGY: positive nonoverlapping original cell widths".into());}
    let mut exact=true;
    for (i,&value) in v.iter().enumerate(){
        b.charge(96,c)?;
        let delta=exact_affine_enclosure(&[1.,-1.,-(i as f64)],&[value,v[0],spacing],0.,b,c)?;
        if delta[0]< -error||delta[1]>error{return Err("E_BINDING: original cell footprint does not match the physical grid registration".into());}
        exact&=delta==[0.,0.];
    }
    Ok((v,exact))
}
fn bindings_for(name:&str,bindings:&[Value],b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<usize,[usize;3]>>{
    b.reserve(bytes(bindings.len(),128)?)?;
    let mut index=BTreeMap::<usize,[usize;3]>::new();
    for (i,row) in bindings.iter().enumerate(){
        b.charge(32,c)?;
        if row["id"]!=name{continue;}
        let axis=size(&row["axis"])?;let vertex=size(&row["vertex"])?;
        if row["kind"]!="component"||row["frame"]!="world"||row["unit"]!="m"||axis>=3{return Err("E_BINDING: whole wet cell original XYZ world metre binding".into());}
        let entry=index.entry(vertex).or_insert([usize::MAX;3]);
        if entry[axis]!=usize::MAX{return Err("E_BINDING: repeated original footprint vertex coordinate".into());}
        entry[axis]=i;
    }
    if index.values().any(|v|v.contains(&usize::MAX)){return Err("E_BINDING: incomplete original footprint coordinate".into());}
    Ok(index)
}
fn source_faces(input:&Value,name:&str,index:&BTreeMap<usize,[usize;3]>,count:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<([usize;3],usize)>>{
    let geometry=&input["collisionGeometry"];
    let vertices=arr(&geometry["vertices"])?;let triangles=arr(&geometry["triangles"])?;
    b.reserve(bytes(index.len(),128)?.checked_add(bytes(count,128)?).ok_or("E_LIMIT: actual footprint source incidence")?)?;
    let mut ids=BTreeMap::new();let mut seen=BTreeSet::new();
    for (i,row) in vertices.iter().enumerate(){
        b.charge(48,c)?;
        if row["source"]["component"]!=name{continue;}
        let v=size(&row["source"]["vertex"])?;let map=index.get(&v).ok_or("E_BINDING: unexpected original footprint vertex")?;
        let p=arr(&row["position"])?;
        if p.len()!=3||!seen.insert(v){return Err("E_BINDING: unique original footprint vertex incidence".into());}
        for k in 0..3{if p[k]["op"]!="coordinate"||size(&p[k]["index"])?!=map[k]{return Err("E_BINDING: actual collision vertex lost its original coordinate".into());}}
        ids.insert(i,v);
    }
    if seen.len()!=index.len(){return Err("E_BINDING: actual collision geometry omits footprint vertices".into());}
    let mut faces=vec![None;count];
    for row in triangles{
        b.charge(48,c)?;
        if row["source"]["component"]!=name{continue;}
        let ordinal=size(&row["source"]["triangle"])?;
        let slot=faces.get_mut(ordinal).ok_or("E_BINDING: actual wet footprint source face ordinal")?;
        if slot.is_some()||real(&row["thickness"])?!=0.{return Err("E_BINDING: actual zero-thickness liquid surface face".into());}
        let global=decode_face(&row["vertices"])?;let mut local=[0;3];
        for k in 0..3{local[k]=*ids.get(&global[k]).ok_or("E_BINDING: liquid footprint face crosses an independent component")?;}
        *slot=Some((local,size(&row["sourceMaterial"])?));
    }
    faces.into_iter().collect::<Option<Vec<_>>>().ok_or_else(||"E_BINDING: original whole-cell face universe incomplete".into())
}
impl Layout{
    #[allow(clippy::too_many_arguments)]
    fn build(name:&str,rows:usize,columns:usize,axis:usize,spacing:[f64;2],registration:f64,volume_limit:f64,maximum_boundary:usize,
        index:&BTreeMap<usize,[usize;3]>,bindings:&[Value],coordinates:&[Value],targets:&[(usize,usize)],beds:&[f64],raw_faces:&[([usize;3],usize)],
        b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let n=rows.checked_mul(columns).ok_or("E_LIMIT: actual finite-volume footprint extent")?;
        let vertices=n.checked_mul(4).ok_or("E_LIMIT: original wet footprint vertex extent")?;
        if rows<2||columns<2||coordinates.len()!=bindings.len()||index.len()!=vertices||targets.len()!=vertices||beds.len()!=n||beds.iter().any(|v|!v.is_finite())||raw_faces.len()!=n*2||
            spacing.iter().any(|v|!v.is_finite()||*v<=0.)||registration<=0.||registration>=0.25*spacing[0].min(spacing[1])||
            volume_limit<=0.||maximum_boundary==0{
            return Err("E_BINDING: complete signed finite-volume footprint domain".into());
        }
        let planar=axes(axis)?;
        b.reserve(bytes(vertices,512)?.checked_add(bytes(raw_faces.len(),256)?).ok_or("E_LIMIT: original finite-volume footprint layout")?)?;
        let mut grouped=vec![Vec::<(usize,[usize;3],[f64;2])>::new();n];let mut used=BTreeSet::new();
        for &(cell,height) in targets{
            b.charge(64,c)?;
            let row=bindings.get(height).ok_or("E_BINDING: actual original footprint height binding")?;
            let v=size(&row["vertex"])?;let coord=*index.get(&v).ok_or("E_BINDING: original footprint vertex")?;
            if row["id"]!=name||coord[axis]!=height||!used.insert(v)||cell>=n{return Err("E_BINDING: distinct original cell corner height authority".into());}
            let point=[real(&coordinates[coord[planar[0]]])?,real(&coordinates[coord[planar[1]]])?];
            let slot=&mut grouped[cell];if slot.len()==4{return Err("E_TOPOLOGY: actual cell has more than four corners".into());}
            slot.push((v,coord,point));
        }
        let mut x=vec![None;columns+1];let mut z=vec![None;rows+1];
        let mut cells=Vec::new();let mut vertex_cells=BTreeMap::new();
        for (i,group) in grouped.into_iter().enumerate(){
            b.charge(192,c)?;
            if group.len()!=4{return Err("E_TOPOLOGY: a finite-volume cell lacks its complete original corners".into());}
            let mut min=[f64::INFINITY;2];let mut max=[f64::NEG_INFINITY;2];
            for (_,_,p) in &group{for k in 0..2{min[k]=min[k].min(p[k]);max[k]=max[k].max(p[k]);}}
            if (0..2).any(|k|min[k]>=max[k]){return Err("E_TOPOLOGY: nonzero original cell footprint".into());}
            let col=i%columns;let row=i/columns;
            add_line(&mut x,col,min[0])?;add_line(&mut x,col+1,max[0])?;
            add_line(&mut z,row,min[1])?;add_line(&mut z,row+1,max[1])?;
            let mut cell=Cell{vertices:[usize::MAX;4],heights:[usize::MAX;4],planar:[[usize::MAX;2];4]};
            for (v,coord,p) in group{
                if (0..2).any(|k|p[k]!=min[k]&&p[k]!=max[k]){return Err("E_TOPOLOGY: original cell vertex is not a rectangle corner".into());}
                let corner=(p[0]==max[0])as usize+2*((p[1]==max[1])as usize);
                if cell.vertices[corner]!=usize::MAX{return Err("E_TOPOLOGY: duplicate original cell corner".into());}
                cell.vertices[corner]=v;cell.heights[corner]=coord[axis];cell.planar[corner]=[coord[planar[0]],coord[planar[1]]];
                vertex_cells.insert(v,(i,corner));
            }
            cells.push(cell);
        }
        let (x,ex)=line_values(x,spacing[0],registration,b,c)?;let(z,ez)=line_values(z,spacing[1],registration,b,c)?;
        let mut tile=vec![[0u8;2];n];let mut winding=0;let mut faces=Vec::new();let mut material_ids=BTreeSet::new();
        for &(ids,material) in raw_faces{
            b.charge(96,c)?;
            let (cell,first)=*vertex_cells.get(&ids[0]).ok_or("E_BINDING: actual original footprint face corner")?;
            let mut corners=[first,0,0];
            for k in 1..3{let (other,corner)=*vertex_cells.get(&ids[k]).ok_or("E_BINDING: actual footprint corner")?;
                if other!=cell{return Err("E_TOPOLOGY: actual triangle spans independently conserved cells".into());}corners[k]=corner;}
            let mask=corners.iter().fold(0u8,|mask,i|mask|(1u8<<*i));
            let p=corners.map(|i|[(i%2)as i32,(i/2)as i32]);let sign=(p[1][0]-p[0][0])*(p[2][1]-p[0][1])-(p[1][1]-p[0][1])*(p[2][0]-p[0][0]);
            if mask.count_ones()!=3||sign.abs()!=1||winding!=0&&winding!=sign||!material_ids.insert(material){
                return Err("E_TOPOLOGY: oriented distinct original liquid face with exclusive visibility".into());
            }
            winding=sign;
            let slot=&mut tile[cell];if slot[0]==0{slot[0]=mask;}else if slot[1]==0{slot[1]=mask;}else{return Err("E_TOPOLOGY: actual cell contains an extra face".into());}
            faces.push(Face{cell,corners,material});
        }
        for [a,z] in tile{b.charge(24,c)?;if (a|z)!=15||!matches!(a&z,6|9){return Err("E_TOPOLOGY: actual cell lacks an exact nonoverlapping two-triangle cover".into());}}
        Ok(Self{name:name.to_owned(),rows,columns,axis,spacing,registration,volume_limit,maximum_boundary,x,z,beds:beds.to_vec(),cells,faces,winding,exact:ex&&ez})
    }
    fn read(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let config=&input["channel"];let grid=&config["grid"];let policy=&config["wetTopology"];
        if policy["schema"]!=SCHEMA||policy.as_object().is_none_or(|v|v.len()!=2)||config["allowDryCells"]!=true||
            !config["wetnessMaterialTargets"].is_null()||!matches!(config["boundary"].as_str(),Some("reflecting"|"periodic"))||grid.is_null(){
            return Err("E_SCOPE: original full-cell reconstruction and exclusive derived wet visibility".into());
        }
        let name=config["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual liquid component")?;
        let rows=size(&grid["rows"])?;let columns=size(&grid["columns"])?;
        let n=rows.checked_mul(columns).filter(|n|Some(*n)==config["initialState"].as_array().map(Vec::len)).ok_or("E_BINDING: original liquid grid extent")?;
        let axis=size(&config["verticalAxis"])?;
        let bindings=arr(&input["bindings"])?;let coordinates=arr(&input["initial"]["coordinates"])?;
        let index=bindings_for(name,bindings,b,c)?;
        let raw=arr(&config["coordinateTargets"])?;
        b.reserve(bytes(raw.len(),64)?.checked_add(bytes(n,32)?).ok_or("E_LIMIT: original cell bed and corner incidence")?)?;
        let mut beds=vec![None;n];let mut targets=Vec::new();
        for row in raw{b.charge(32,c)?;let cell=size(&row["cell"])?;let bed=real(&row["bedLevelMetres"])?;
            let entry=beds.get_mut(cell).ok_or("E_BINDING: original finite-volume bed cell")?;
            if entry.is_some_and(|v|v!=bed){return Err("E_BINDING: conflicting original bed heights for one cell".into());}
            *entry=Some(bed);targets.push((cell,size(&row["coordinate"])?));}
        let beds=beds.into_iter().collect::<Option<Vec<_>>>().ok_or("E_BINDING: missing original cell bed heights")?;
        let faces=source_faces(input,name,&index,n.checked_mul(2).ok_or("E_LIMIT: actual wet faces")?,b,c)?;
        Self::build(name,rows,columns,axis,[real(&config["cellLengthMetres"])?,real(&config["channelWidthMetres"])?/rows as f64],
            real(&grid["maximumPlanarCellBindingErrorMetres"])?,real(&config["maximumVolumeResidualCubicMetres"])?,size(&policy["maximumBoundaryEdgesPerKey"])?,
            &index,bindings,coordinates,&targets,&beds,&faces,b,c)
    }
    fn metadata(&self)->Value{
        json!({"schema":SCHEMA,"component":self.name,"rows":self.rows,"columns":self.columns,"verticalAxis":self.axis,
            "maximumBoundaryEdgesPerKey":self.maximum_boundary,"sourceCellVertices":self.cells.iter().map(|v|v.vertices).collect::<Vec<_>>(),
            "sourceHeightCoordinates":self.cells.iter().map(|v|v.heights).collect::<Vec<_>>(),
            "sourcePlanarCoordinates":self.cells.iter().map(|v|v.planar).collect::<Vec<_>>(),
            "sourceCellBedLevelsMetres":self.beds,
            "sourceFaceCells":self.faces.iter().map(|v|v.cell).collect::<Vec<_>>(),
            "sourceFaceCorners":self.faces.iter().map(|v|v.corners).collect::<Vec<_>>(),
            "sourceFaceMaterials":self.faces.iter().map(|v|v.material).collect::<Vec<_>>(),
            "planarGridLinesMetres":[&self.x,&self.z],"physicalCellSpacingMetres":self.spacing,"planarRegistrationMetres":self.registration,
            "maximumCellVolumeMismatchCubicMetres":self.volume_limit,"projectedWinding":self.winding,
            "interpolation":"step-left-exact-source-keys","scope":"whole original finite-volume cell footprints at conserved source keys; piecewise constant cell heights",
            "boundaryIncidence":"displayed rectangular footprint including domain perimeter; periodic physical seams are not welded",
            "wholePhysicalCellCoverageProved":self.exact,"wholeOriginalWetFootprintCoverageProved":true,"continuousWetFrontProved":false})
    }
    fn snapshot(&self,state:&Value,beds:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(Vec<bool>,Value)>{
        if beds.len()!=self.cells.len(){return Err("E_BINDING: actual dynamic bed extent".into());}
        let wet=super::wet_cells(state,self.cells.len(),b,c)?;let state=arr(state)?;
        b.reserve(bytes(self.cells.len(),512)?.checked_add(bytes(self.faces.len(),128)?).ok_or("E_LIMIT: actual whole-cell wet graph")?)?;
        let visible=self.faces.iter().map(|f|wet[f.cell]).collect::<Vec<_>>();
        let active=visible.iter().enumerate().filter_map(|(i,v)|v.then_some(i)).collect::<Vec<_>>();
        let mut boundary=Vec::new();let mut area=Range::exact(0.);let mut volume=Range::exact(0.);let mut mismatch=Range::exact(0.);
        let nominal=Range::exact(self.spacing[0]*self.spacing[1]);
        let stride=self.columns+1;
        for (i,&show) in wet.iter().enumerate(){
            b.charge(128,c)?;if !show{continue;}
            let x=i%self.columns;let z=i/self.columns;let at=z*stride+x;
            let footprint=Range::exact(self.x[x+1]).sub(Range::exact(self.x[x])).mul(Range::exact(self.z[z+1]).sub(Range::exact(self.z[z])));
            let depth=real(&state[i][0])?;let bed=beds[i];let elevation=bed+depth;
            if !elevation.is_finite()||elevation<=bed{return Err("E_EVIDENCE: conserved wet depth collapses at actual source elevation".into());}
            let actual=exact_affine_enclosure(&[1.,-1.],&[elevation,bed],0.,b,c)?;
            let cell_volume=footprint.mul(Range::interval(actual[0],actual[1]));
            area=area.add(footprint);volume=volume.add(cell_volume);
            let error=cell_volume.sub(nominal.mul(Range::exact(depth)));
            if !error.defined{return Err("E_NUMERIC: directed reconstructed cell volume".into());}
            mismatch=mismatch.add(Range::exact(error.low.abs().max(error.high.abs())));
            let corners=[at,at+1,at+stride+1,at+stride];
            let adjacent=[if z>0{Some(i-self.columns)}else{None},if x+1<self.columns{Some(i+1)}else{None},
                if z+1<self.rows{Some(i+self.columns)}else{None},if x>0{Some(i-1)}else{None}];
            for k in 0..4{
                if adjacent[k].is_some_and(|j|wet[j]){continue;}
                if boundary.len()==self.maximum_boundary{return Err("E_LIMIT: actual whole-cell shoreline exceeds signed grant".into());}
                let a=corners[k];let z=corners[(k+1)%4];boundary.push(if self.winding>0{[a,z]}else{[z,a]});
            }
        }
        if !area.defined||!volume.defined||!mismatch.defined||mismatch.high>self.volume_limit{
            return Err("E_EVIDENCE: original reconstructed physical cell volume differs from conserved volume beyond its signed grant".into());
        }
        boundary.sort_unstable();
        let mut degree=BTreeMap::<usize,(usize,usize)>::new();
        for [a,z] in &boundary{b.charge(32,c)?;degree.entry(*a).or_default().0+=1;degree.entry(*z).or_default().1+=1;}
        let branches=degree.iter().filter_map(|(i,d)|(*d!=(1,1)).then_some(*i)).collect::<Vec<_>>();
        Ok((visible,json!({"activeFaces":active,"wetCells":wet.iter().enumerate().filter_map(|(i,v)|v.then_some(i)).collect::<Vec<_>>(),
            "orientedBoundaryGridEdges":boundary,"nonManifoldBoundaryGridVertices":branches,
            "wetHorizontalAreaSquareMetresEnclosure":[area.low.max(0.),area.high],"reconstructedVolumeCubicMetresEnclosure":[volume.low.max(0.),volume.high],
            "absoluteCellVolumeMismatchCubicMetresUpperBound":mismatch.high,"continuousWetFrontProved":false})))
    }
}
pub(in crate::owned_mechanics) fn origin(input:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    b.with_live_scope(|b|{let layout=Layout::read(input,b,c)?;
        Ok([layout.x[0]+layout.spacing[0]*0.5,layout.z[0]+layout.spacing[1]*0.5])})
}
pub(super) fn produce(input:&Value,initial:&Value,frames:&[Value],clock:&[Value],b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    produce_with_beds(input,initial,frames,clock,None,b,c)
}
pub(super) fn produce_with_beds(input:&Value,initial:&Value,frames:&[Value],clock:&[Value],initial_beds:Option<&[f64]>,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    let layout=Layout::read(input,b,c)?;
    if clock.len()!=frames.len()+1{return Err("E_CLOCK: actual complete cell reconstruction clock".into());}
    b.reserve(bytes(layout.faces.len(),1024)?.checked_add(bytes(layout.cells.len(),1024)?).ok_or("E_LIMIT: retained footprint incidence")?)?;
    let mut channels=layout.faces.iter().map(|f|json!({"component":layout.name,"material":f.material,"property":"surface-visibility","interpolation":"step","values":[]})).collect::<Vec<_>>();
    let mut keys=Vec::new();
    for (i,time) in clock.iter().enumerate(){
        let state=if i==0{initial}else{&frames[i-1]["state"]};
        let (visible,mut graph)=b.with_live_scope(|b|{
            let dynamic=if i>0&&!frames[i-1]["actualBedLevelsMetres"].is_null(){Some(arr(&frames[i-1]["actualBedLevelsMetres"])?.iter().map(real).collect::<Result<Vec<_>>>()?)}else{None};
            let beds=if i==0{initial_beds.unwrap_or(&layout.beds)}else{dynamic.as_deref().unwrap_or(&layout.beds)};
            layout.snapshot(state,beds,b,c)
        })?;
        let retained=crate::owned_mechanics::held(&graph,b,c)?;
        b.reserve(retained.checked_add(bytes(visible.len(),128)?).ok_or("E_LIMIT: retained actual full-cell key")?)?;
        for (channel,show) in channels.iter_mut().zip(visible){
            b.charge(16,c)?;channel["values"].as_array_mut().ok_or("E_INVARIANT: wet cell visibility timeline")?.push(json!([if show{1.}else{0.}]));
        }
        graph["time"]=crate::owned_mechanics::copy(time,b,c)?;keys.push(graph);
    }
    let mut metadata=layout.metadata();metadata["keys"]=json!(keys);
    Ok((json!({"schema":"asterion.native-material-timeline/1","times":clock,"channels":channels}),metadata))
}
fn record_layout(native:&Value,name:&str,faces:&[[u32;3]],materials:&[usize],key:usize,b:&mut Budget,c:&AtomicBool)->Result<Layout>{
    let timeline=&native["timeline"];let record=&timeline["closure"]["conservation"]["wetTopology"];
    if record["schema"]!=SCHEMA||record["component"]!=name||timeline["coordinatePath"]["interpolation"]!="linear"||
        faces.len()!=materials.len(){return Err("E_BINDING: actual whole-cell native source and linear path".into());}
    let rows=size(&record["rows"])?;let columns=size(&record["columns"])?;let axis=size(&record["verticalAxis"])?;
    let bindings=arr(&timeline["coordinatePath"]["bindings"])?;
    let coordinates=arr(&timeline["coordinatePath"]["states"])? .get(key).ok_or("E_BINDING: actual footprint state key")?;
    let coordinates=arr(&coordinates["coordinates"])?;
    let index=bindings_for(name,bindings,b,c)?;
    let heights=arr(&record["sourceHeightCoordinates"])?;
    b.reserve(bytes(index.len(),64)?.checked_add(bytes(faces.len(),64)?).ok_or("E_LIMIT: independently rebuilt actual cell layout")?)?;
    let n=rows.checked_mul(columns).ok_or("E_LIMIT: independently rebuilt cell extent")?;
    if heights.len()!=n||index.len()!=n.checked_mul(4).ok_or("E_LIMIT: independently rebuilt corners")?{return Err("E_BINDING: retained original cell height extent".into());}
    let mut targets=Vec::new();
    for (i,row) in heights.iter().enumerate(){let row=arr(row)?;if row.len()!=4{return Err("E_BINDING: four original height corners per cell".into());}
        for height in row{b.charge(16,c)?;targets.push((i,size(height)?));}}
    let beds=arr(&timeline["closure"]["conservation"]["actualCellBedLevelsMetres"])?;
    if beds.len()!=n{return Err("E_BINDING: independently reopened finite-volume bed extent".into());}
    b.reserve(bytes(n,8)?)?;let beds=beds.iter().map(real).collect::<Result<Vec<_>>>()?;
    let raw=faces.iter().zip(materials).map(|(f,m)|(f.map(|v|v as usize),*m)).collect::<Vec<_>>();
    let layout=Layout::build(name,rows,columns,axis,pair(&record["physicalCellSpacingMetres"])?,real(&record["planarRegistrationMetres"])?,
        real(&record["maximumCellVolumeMismatchCubicMetres"])?,size(&record["maximumBoundaryEdgesPerKey"])?,&index,bindings,coordinates,&targets,&beds,&raw,b,c)?;
    let rebuilt=layout.metadata();
    if rebuilt.as_object().is_none_or(|m|m.iter().any(|(k,v)|record.get(k)!=Some(v))){
        return Err("E_EVIDENCE: independently reopened full-cell incidence differs from original footprint".into());
    }
    Ok(layout)
}
pub(super) fn observe(native:&Value,name:&str,faces:&[[u32;3]],materials:&[usize],visible:&[bool],key:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let layout=record_layout(native,name,faces,materials,key,b,c)?;
    let timeline=&native["timeline"];let conservation=&timeline["closure"]["conservation"];
    let record=&conservation["wetTopology"];let states=arr(&timeline["coordinatePath"]["states"])?;
    let coordinates=arr(&states[key]["coordinates"])?;
    let frame=if key==0{None}else{Some(arr(&conservation["frames"])?.get(key-1).ok_or("E_BINDING: actual full-cell solved key")?)};
    let state=frame.map_or(&conservation["initialState"],|v|&v["state"]);
    let targets=arr(frame.map_or(&conservation["initialTargets"],|v|&v["targets"]))?;
    let beds=arr(super::bed_key(conservation,key))?;
    let cells=arr(state)?;
    if beds.len()!=layout.cells.len()||cells.len()!=layout.cells.len()||targets.len()!=layout.cells.len()*4{
        return Err("E_BINDING: actual full-cell storage and original height coverage".into());
    }
    let mut target_heights=BTreeMap::new();b.reserve(bytes(targets.len(),128)?)?;
    for target in targets{b.charge(32,c)?;if target_heights.insert(size(&target["coordinate"])?,real(&target["heightMetres"])?).is_some(){return Err("E_BINDING: repeated solved cell height coordinate".into());}}
    for (i,cell) in layout.cells.iter().enumerate(){
        let h=real(&beds[i])?+real(&cells[i][0])?;
        for coord in cell.heights{b.charge(32,c)?;
            if target_heights.get(&coord).copied()!=Some(h)||real(&coordinates[coord])?!=h{return Err("E_EVIDENCE: actual original cell corner does not carry its conserved elevation".into());}}
    }
    let physical_beds=beds.iter().map(real).collect::<Result<Vec<_>>>()?;
    let (expected,graph)=layout.snapshot(state,&physical_beds,b,c)?;
    let retained=arr(&record["keys"])?.get(key).ok_or("E_BINDING: retained original full-cell graph")?;
    if expected.as_slice()!=visible||retained["time"]!=timeline["times"][key]||graph.as_object().is_none_or(|m|m.iter().any(|(k,v)|retained.get(k)!=Some(v))){
        return Err("E_EVIDENCE: actual whole-cell material masks or independent shoreline graph changed".into());
    }
    Ok(json!({"state":"observed-agreement","sourceKey":retained["time"],"actualDrawableTopology":graph,
        "allActualFaceMasksIndependentlyCompared":true,"wholeOriginalWetFootprintCoverageProved":true,
        "wholePhysicalCellCoverageProved":layout.exact,"continuousWetFrontProved":false}))
}
/// Recheck actual posed renderer world positions rather than treating the
/// retained height key or a material mask as a geometric observation.
pub(super) fn observe_positions(native:&Value,name:&str,positions:&[[f32;3]],key:usize,end:usize,u:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let timeline=&native["timeline"];let record=&timeline["closure"]["conservation"]["wetTopology"];
    let bindings=arr(&timeline["coordinatePath"]["bindings"])?;
    let states=arr(&timeline["coordinatePath"]["states"])?;
    let a=arr(&states.get(key).ok_or("E_BINDING: actual sampled footprint key")?["coordinates"])?;
    let z=arr(&states.get(end).ok_or("E_BINDING: actual sampled footprint end key")?["coordinates"])?;
    let index=bindings_for(name,bindings,b,c)?;
    if positions.len()!=index.len()||a.len()!=bindings.len()||z.len()!=bindings.len()||!u.is_finite()||!(0. ..=1.).contains(&u){
        return Err("E_BINDING: complete sampled full-cell world geometry".into());
    }
    let axis=size(&record["verticalAxis"])?;let plane=axes(axis)?;
    let mut max_error=0f64;
    for (&v,coord) in &index{
        b.charge(96,c)?;let p=positions.get(v).ok_or("E_BINDING: actual sampled footprint vertex")?;
        for k in 0..3{
            let first=real(&a[coord[k]])?;let last=real(&z[coord[k]])?;
            if plane.contains(&k)&&(first!=last||p[k].to_bits()!=(first as f32).to_bits()){
                return Err("E_EVIDENCE: actual fixed-grid footprint moved laterally".into());}
            let expected=if first==last||u==0.{first}else if u==1.{last}else{first*(1.-u)+last*u};
            let delta=(f64::from(p[k])-expected).abs();
            let tolerance=expected.abs()*f64::from(f32::EPSILON)*2.+first.abs().max(last.abs())*f64::EPSILON*16.+f64::from(f32::from_bits(1));
            if !p[k].is_finite()||delta>tolerance{return Err("E_EVIDENCE: sampled renderer footprint position differs from conserved coordinate path".into());}
            max_error=max_error.max(delta);
        }
    }
    verify_projected_positions(record,positions,b,c)?;
    let cells=arr(&record["sourceCellVertices"])?;let beds=arr(super::bed_key(&timeline["closure"]["conservation"],key))?;
    let wet=arr(&record["keys"][key]["wetCells"])?;
    b.reserve(bytes(cells.len(),1)?)?;let mut active=vec![false;cells.len()];
    for item in wet{b.charge(16,c)?;let i=size(item)?;*active.get_mut(i).ok_or("E_BINDING: sampled wet cell ordinal")?=true;}
    if beds.len()!=cells.len(){return Err("E_BINDING: sampled physical bed extent".into());}
    for (i,row) in cells.iter().enumerate(){let row=arr(row)?;if row.len()!=4{return Err("E_BINDING: sampled whole-cell corner extent".into());}
        let h=positions.get(size(&row[0])?).ok_or("E_BINDING: sampled whole-cell height")?[axis];
        for v in row{b.charge(16,c)?;if positions.get(size(v)?).ok_or("E_BINDING: sampled cell corner")?[axis].to_bits()!=h.to_bits(){return Err("E_EVIDENCE: actual renderer tears a constant-height cell".into());}}
        if (key==end||u==0.)&&active[i]&&h<=real(&beds[i])? as f32{return Err("E_EVIDENCE: actual display precision collapses a wet cell depth at a source key".into());}
    }
    Ok(json!({"actualWorldPositionsCompared":positions.len(),"maximumSampledWorldPositionErrorMetres":max_error,
        "wholeSampledFootprintNondegenerate":true,"sourceKeyVisibilityOnly":true,"continuousWetFrontProved":false}))
}
/// Independently verify the actual binary32 horizontal geometry, also used by
/// conventional indexed primitive readback. A common projected edge must
/// retain the same representable location, and no cell may collapse.
pub(crate) fn verify_projected_positions(record:&Value,positions:&[[f32;3]],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if record["schema"]!=SCHEMA{return Err("E_BINDING: actual projected finite-volume authority".into());}
    let rows=size(&record["rows"])?;let columns=size(&record["columns"])?;let plane=axes(size(&record["verticalAxis"] )?)?;
    let n=rows.checked_mul(columns).ok_or("E_LIMIT: actual projected cell extent")?;
    let cells=arr(&record["sourceCellVertices"])?;let lines=arr(&record["planarGridLinesMetres"])?;
    if cells.len()!=n||lines.len()!=2||positions.len()!=n.checked_mul(4).ok_or("E_LIMIT: actual projected corner extent")?{return Err("E_BINDING: complete binary32 cell footprint incidence".into());}
    let x=arr(&lines[0])?;let z=arr(&lines[1])?;
    if x.len()!=columns+1||z.len()!=rows+1{return Err("E_BINDING: actual projected lattice extent".into());}
    for line in [x,z]{for pair in line.windows(2){b.charge(16,c)?;let a=real(&pair[0])? as f32;let z=real(&pair[1])? as f32;
        if !a.is_finite()||!z.is_finite()||a>=z{return Err("E_EVIDENCE: actual binary32 geometry collapses a cell footprint".into());}}}
    b.reserve(bytes(positions.len(),1)?)?;let mut seen=vec![false;positions.len()];
    for (i,row) in cells.iter().enumerate(){let row=arr(row)?;if row.len()!=4{return Err("E_BINDING: four actual projected source corners".into());}
        for (k,v) in row.iter().enumerate(){b.charge(32,c)?;let v=size(v)?;let p=positions.get(v).ok_or("E_BINDING: actual projected vertex ordinal")?;
            if std::mem::replace(&mut seen[v],true){return Err("E_BINDING: repeated actual projected vertex".into());}
            let wanted=[real(&x[i%columns+k%2])? as f32,real(&z[i/columns+k/2])? as f32];
            if (0..2).any(|j|p[plane[j]].to_bits()!=wanted[j].to_bits()){return Err("E_EVIDENCE: decoded cell footprint differs from original grid lines".into());}
        }}
    Ok(())
}
/// Verify the static footprint law against *actual evaluated world bounds*
/// and actual collision triangle indices. A returned cell number authorizes
/// only internal fluid sheet incidence, never exclusion of foreign solids.
pub(in crate::owned_mechanics) fn collision_cells(record:&Value,geometry:&Value,bounded:&[[Range;3]],b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<usize>>>{
    if record["schema"]!=SCHEMA{return Err("E_BINDING: actual finite-volume collision footprint authority".into());}
    let name=record["component"].as_str().ok_or("E_BINDING: actual liquid footprint component")?;
    let rows=size(&record["rows"])?;let columns=size(&record["columns"])?;let axis=size(&record["verticalAxis"])?;let plane=axes(axis)?;
    let n=rows.checked_mul(columns).ok_or("E_LIMIT: actual collision footprint cells")?;
    let cells=arr(&record["sourceCellVertices"])?;let lines=arr(&record["planarGridLinesMetres"])?;
    if lines.len()!=2||cells.len()!=n||rows<2||columns<2{return Err("E_BINDING: complete actual collision footprint lattice".into());}
    let x=arr(&lines[0])?;let z=arr(&lines[1])?;
    if x.len()!=columns+1||z.len()!=rows+1{return Err("E_BINDING: actual collision footprint lines".into());}
    for line in [x,z]{for p in line.windows(2){b.charge(16,c)?;if real(&p[0])?>=real(&p[1])?{return Err("E_TOPOLOGY: nonoverlapping actual collision footprint lattice".into());}}}
    let vertices=arr(&geometry["vertices"])?;let faces=arr(&geometry["triangles"])?;
    if vertices.len()!=bounded.len(){return Err("E_BINDING: actual directed collision vertex coverage".into());}
    let cell_faces=arr(&record["sourceFaceCells"])?;let corners=arr(&record["sourceFaceCorners"])?;let materials=arr(&record["sourceFaceMaterials"])?;
    if cell_faces.len()!=n.checked_mul(2).ok_or("E_LIMIT: actual cell face count")?||corners.len()!=cell_faces.len()||materials.len()!=cell_faces.len(){
        return Err("E_BINDING: complete actual footprint face catalog".into());
    }
    b.reserve(bytes(vertices.len(),192)?.checked_add(bytes(faces.len(),128)?).ok_or("E_LIMIT: directed internal fluid sheet coverage")?)?;
    let mut expected=BTreeMap::new();
    for (i,cell) in cells.iter().enumerate(){
        let row=arr(cell)?;if row.len()!=4{return Err("E_BINDING: actual footprint corners".into());}
        for (k,v) in row.iter().enumerate(){
            b.charge(32,c)?;
            let p=[real(&x[i%columns+k%2])?,real(&z[i/columns+k/2])?];
            if expected.insert(size(v)?,(i,k,p)).is_some(){return Err("E_TOPOLOGY: original independent footprint corners alias".into());}
        }
    }
    let mut actual=BTreeMap::new();let mut seen=BTreeSet::new();
    for (i,row) in vertices.iter().enumerate(){
        b.charge(64,c)?;if row["source"]["component"]!=name{continue;}
        let v=size(&row["source"]["vertex"])?;let (cell,corner,p)=*expected.get(&v).ok_or("E_BINDING: actual collision footprint vertex outside original layout")?;
        if !seen.insert(v)||(0..2).any(|k|!bounded[i][plane[k]].defined||bounded[i][plane[k]].low!=p[k]||bounded[i][plane[k]].high!=p[k]){
            return Err("E_EVIDENCE: actual swept fluid cell footprint is not stationary on its original grid".into());}
        actual.insert(i,(cell,corner));
    }
    if seen.len()!=expected.len(){return Err("E_BINDING: actual collision footprint vertex universe incomplete".into());}
    let mut result=vec![None;faces.len()];let mut covered=BTreeSet::new();let mut tile=vec![[0u8;2];n];let mut winding=0;
    for (i,row) in faces.iter().enumerate(){
        b.charge(96,c)?;if row["source"]["component"]!=name{continue;}
        let id=size(&row["source"]["triangle"])?;
        let cell=size(cell_faces.get(id).ok_or("E_BINDING: actual collision cell face ordinal")?)?;
        if cell>=n||!covered.insert(id)||real(&row["thickness"])?!=0.||row["sourceMaterial"]!=materials[id]{
            return Err("E_BINDING: original fluid sheet identity or thickness changed".into());}
        let ids=decode_face(&row["vertices"])?;let expected_corners=decode_face(&corners[id])?;let mut local=[0;3];
        for k in 0..3{let (other,corner)=*actual.get(&ids[k]).ok_or("E_BINDING: actual fluid sheet corner")?;
            if other!=cell||corner!=expected_corners[k]{return Err("E_BINDING: actual fluid sheet face lost its cell incidence".into());}local[k]=corner;}
        let mask=local.iter().fold(0u8,|m,k|m|(1u8<<*k));
        let p=local.map(|v|[(v%2)as i32,(v/2)as i32]);let sign=(p[1][0]-p[0][0])*(p[2][1]-p[0][1])-(p[1][1]-p[0][1])*(p[2][0]-p[0][0]);
        if mask.count_ones()!=3||sign.abs()!=1||winding!=0&&winding!=sign{return Err("E_TOPOLOGY: actual directed cell projected face orientation".into());}
        winding=sign;
        let slot=&mut tile[cell];if slot[0]==0{slot[0]=mask;}else if slot[1]==0{slot[1]=mask;}else{return Err("E_TOPOLOGY: actual cell repeats a collision face".into());}
        result[i]=Some(cell);
    }
    if covered.len()!=cell_faces.len()||tile.iter().any(|&[a,z]|(a|z)!=15||!matches!(a&z,6|9)){
        return Err("E_TOPOLOGY: actual collision cell sheets do not form the complete independent planar cover".into());
    }
    Ok(result)
}
#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn actual_full_wet_cell_footprint_recovers_isolated_area_and_checks_renderer_and_collision(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let mut bindings=Vec::new();let mut coords=Vec::new();let mut geometry=Vec::new();let mut faces=Vec::new();let mut native_faces=Vec::new();let mut targets=Vec::new();
        let initial=json!([[1.,0.,0.,0.],[0.,0.,0.,0.],[0.,0.,0.,0.],[0.5,0.,0.,0.]]);
        for cell in 0..4{for corner in 0..4{
            let v=cell*4+corner;let base=v*3;let p=[(cell%2+corner%2)as f64,initial[cell][0].as_f64().unwrap(),(cell/2+corner/2)as f64];
            for (axis,value) in p.into_iter().enumerate(){bindings.push(json!({"kind":"component","id":"water","vertex":v,"axis":axis,"frame":"world","unit":"m"}));coords.push(value);}
            geometry.push(json!({"source":{"component":"water","vertex":v},"position":(0..3).map(|k|json!({"op":"coordinate","index":base+k})).collect::<Vec<_>>() }));
            targets.push(json!({"cell":cell,"coordinate":base+1,"bedLevelMetres":0.}));
        }for (k,local) in [[0,1,3],[0,3,2]].into_iter().enumerate(){
            let tri=local.map(|v|(cell*4+v)as u32);native_faces.push(tri);
            faces.push(json!({"source":{"component":"water","triangle":cell*2+k},"vertices":tri,"sourceMaterial":cell*2+k,"thickness":0.}));
        }}
        let mut input=json!({"channel":{"component":"water","verticalAxis":1,"allowDryCells":true,"boundary":"reflecting","initialState":initial,
            "cellLengthMetres":1.,"channelWidthMetres":2.,"maximumVolumeResidualCubicMetres":0.001,
            "grid":{"rows":2,"columns":2,"maximumPlanarCellBindingErrorMetres":0.01},"wetTopology":{"schema":SCHEMA,"maximumBoundaryEdgesPerKey":16},
            "coordinateTargets":targets},"bindings":bindings,"initial":{"coordinates":coords},"collisionGeometry":{"vertices":geometry,"triangles":faces}});
        assert_eq!(origin(&input,&mut b,&c).unwrap(),[0.5,0.5]);
        let clock=vec![json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":1})];
        let solved_targets=targets.iter().map(|v|json!({"coordinate":v["coordinate"],"heightMetres":initial[size(&v["cell"]).unwrap()][0]})).collect::<Vec<_>>();
        let frames=vec![json!({"state":initial,"targets":solved_targets})];
        let (channels,record)=produce(&input,&initial,&frames,&clock,&mut b,&c).unwrap();
        assert_eq!(record["keys"][0]["activeFaces"],json!([0,1,6,7]));
        assert_eq!(record["wholePhysicalCellCoverageProved"],true);
        for (field,expected) in [("wetHorizontalAreaSquareMetresEnclosure",2.),("reconstructedVolumeCubicMetresEnclosure",1.5)]{
            assert!(real(&record["keys"][0][field][0]).unwrap()<=expected&&real(&record["keys"][0][field][1]).unwrap()>=expected);}
        let mut collapsed=input.clone();
        for row in collapsed["channel"]["coordinateTargets"].as_array_mut().unwrap(){row["bedLevelMetres"]=json!(1e20);}
        assert!(produce(&collapsed,&initial,&frames,&clock,&mut b,&c).is_err());
        assert_eq!(record["keys"][0]["nonManifoldBoundaryGridVertices"],json!([4]));
        assert_eq!(channels["channels"][2]["values"],json!([[0.],[0.]]));
        let native=json!({"timeline":{"times":clock,"coordinatePath":{"interpolation":"linear","bindings":bindings,"states":[{"coordinates":coords},{"coordinates":coords}]},
            "closure":{"conservation":{"wetTopology":record,"initialState":initial,"initialTargets":solved_targets,"frames":frames,"actualCellBedLevelsMetres":[0.,0.,0.,0.]}}}});
        let materials=(0..8).collect::<Vec<_>>();let visible=[true,true,false,false,false,false,true,true];
        assert!(observe(&native,"water",&native_faces,&materials,&visible,0,&mut b,&c).is_ok());
        let mut changed=visible;changed[3]=true;
        assert!(observe(&native,"water",&native_faces,&materials,&changed,0,&mut b,&c).is_err());
        let mut posed=coords.chunks_exact(3).map(|v|[v[0]as f32,v[1]as f32,v[2]as f32]).collect::<Vec<_>>();
        assert!(observe_positions(&native,"water",&posed,0,1,0.5,&mut b,&c).is_ok());
        posed[0][1]=0.;assert!(observe_positions(&native,"water",&posed,0,1,0.5,&mut b,&c).is_err());
        let mut bounded=coords.chunks_exact(3).map(|v|[Range::exact(v[0]),Range::exact(v[1]),Range::exact(v[2])]).collect::<Vec<_>>();
        assert_eq!(collision_cells(&record,&input["collisionGeometry"],&bounded,&mut b,&c).unwrap(),vec![Some(0),Some(0),Some(1),Some(1),Some(2),Some(2),Some(3),Some(3)]);
        bounded[0][0]=Range::interval(0.,0.1);
        assert!(collision_cells(&record,&input["collisionGeometry"],&bounded,&mut b,&c).is_err());
        input["initial"]["coordinates"][12]=json!(1.125);
        assert!(origin(&input,&mut b,&c).is_err());
    }
}
