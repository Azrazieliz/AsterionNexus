//! Progressive and noninterleaved JPEG scans require entropy state from
//! preceding scans. Retain one bit per coefficient for the entire coded
//! block grid, but actual coefficient values only for an admitted group of
//! MCU rows and its chroma interpolation halo. Replay all scans for each
//! group when the source exceeds that bound. No decoded original canvas,
//! host scratch path, hidden persistence or receiver training is involved.
use super::*;
const COEFFICIENT_CAP:u64=32<<20;
#[derive(Clone,Copy)]
struct Layout{width:usize,global:usize,local:usize,vertical:usize}
struct Coefficients{
    layouts:Vec<Layout>,presence:Vec<u64>,values:Vec<[i32;64]>,first:usize,end:usize,
}
impl Coefficients{
    fn new(frame:&Frame,columns:usize,rows:usize,first:usize,end:usize)->Result<Self>{
        let mut layouts=Vec::new();let(mut global,mut local)=(0usize,0usize);
        for comp in &frame.components{
            let width=amount(columns,comp.h)?;
            layouts.push(Layout{width,global,local,vertical:comp.v});
            global=add(global,amount(amount(rows,comp.v)?,width)?)?;
            local=add(local,amount(amount(end-first,comp.v)?,width)?)?;
        }
        Ok(Self{layouts,presence:filled(global,0u64)?,values:filled(local,[0i32;64])?,first,end})
    }
    fn indices(&self,comp:usize,x:usize,y:usize)->Result<(usize,Option<usize>)>{
        let layout=self.layouts[comp];
        let global=add(layout.global,add(amount(y,layout.width)?,x)?)?;
        if x>=layout.width||global>=self.presence.len(){return Err("E_INTEGRITY: JPEG coefficient block incidence".into());}
        let first=self.first*layout.vertical;let end=self.end*layout.vertical;
        let local=if y>=first&&y<end{
            Some(add(layout.local,add(amount(y-first,layout.width)?,x)?)?)
        }else{None};
        if local.is_some_and(|i|i>=self.values.len()){return Err("E_INTEGRITY: retained JPEG coefficient incidence".into());}
        Ok((global,local))
    }
    fn nonzero(&self,global:usize,k:usize)->bool{self.presence[global]&(1u64<<k)!=0}
    fn set(&mut self,global:usize,local:Option<usize>,k:usize,value:i32){
        if value==0{self.presence[global]&=!(1u64<<k);}else{self.presence[global]|=1u64<<k;}
        if let Some(i)=local{self.values[i][k]=value;}
    }
    fn dc_refine(&mut self,global:usize,local:Option<usize>,bit:u8,al:u8){
        if bit!=0{
            self.presence[global]|=1;
            if let Some(i)=local{self.values[i][0]|=1i32<<al;}
        }
    }
    fn ac_refine<S:ImageByteSource>(&mut self,local:Option<usize>,k:usize,step:i32,
        bits:&mut Bits<'_, '_,S>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if bits.bit(b,c)?!=0{
            if let Some(i)=local{
                let value=&mut self.values[i][k];
                if value.unsigned_abs()&(step as u32)==0{
                    *value=if *value<0{value.checked_sub(step)}else{value.checked_add(step)}.ok_or("E_LIMIT: JPEG successive approximation")?;
                }
            }
        }
        Ok(())
    }
    fn sequential(&mut self,global:usize,local:Option<usize>,value:[i32;64]){
        let mut mask=0u64;for(k,&v)in value.iter().enumerate(){if v!=0{mask|=1u64<<k;}}
        self.presence[global]=mask;
        if let Some(i)=local{self.values[i]=value;}
    }
}
fn progressive_block<S:ImageByteSource>(frame:&Frame,scan:Scan,
    predictor:&mut i32,eob:&mut u32,store:&mut Coefficients,global:usize,local:Option<usize>,
    bits:&mut Bits<'_, '_,S>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(2048,c)?;
    let[ss,se,ah,al]=frame.spectral;
    if ss==0{
        if ah==0{
            let dc=frame.dc[scan.dc].as_ref().ok_or("E_INVARIANT: progressive JPEG DC table")?;
            let n=dc.symbol(bits,b,c)?;
            *predictor=predictor.checked_add(bits.receive(n,b,c)?).ok_or("E_LIMIT: progressive DC predictor")?;
            let value=predictor.checked_mul(1i32<<al).ok_or("E_LIMIT: progressive JPEG DC coefficient")?;
            if !(-32768..=32767).contains(&value){return Err("E_INTEGRITY: progressive JPEG DC magnitude".into());}
            store.set(global,local,0,value);
        }else{store.dc_refine(global,local,bits.bit(b,c)?,al);}
        return Ok(());
    }
    let ac=frame.ac[scan.ac].as_ref().ok_or("E_INVARIANT: progressive JPEG AC table")?;
    let(mut k,end)=(usize::from(ss),usize::from(se));
    if ah==0{
        if *eob>0{*eob-=1;return Ok(());}
        while k<=end{
            let symbol=ac.symbol(bits,b,c)?;let run=usize::from(symbol>>4);let n=symbol&15;
            if n==0{
                if run==15{if k+16>end+1{return Err("E_INTEGRITY: progressive JPEG zero run".into());}k+=16;continue;}
                *eob=(1u32<<run)+bits.unsigned(run as u8,b,c)?-1;break;
            }
            k+=run;if k>end||n>10{return Err("E_INTEGRITY: progressive JPEG AC run/magnitude".into());}
            let value=bits.receive(n,b,c)?.checked_mul(1i32<<al).ok_or("E_LIMIT: progressive JPEG AC coefficient")?;
            if !(-32768..=32767).contains(&value){return Err("E_INTEGRITY: progressive JPEG AC magnitude".into());}
            store.set(global,local,ZIG[k],value);k+=1;
        }
        return Ok(());
    }
    // Annex G AC refinement: already nonzero coefficients consume their
    // correction bits even when no new coefficient is introduced.
    let step=1i32<<al;
    if *eob==0{
        while k<=end{
            let symbol=ac.symbol(bits,b,c)?;let run=usize::from(symbol>>4);let n=symbol&15;
            if n==0&&run<15{
                *eob=(1u32<<run)+bits.unsigned(run as u8,b,c)?;break;
            }
            let value=match n{
                0=>0,1=>if bits.bit(b,c)?==0{-step}else{step},
                _=>return Err("E_INTEGRITY: progressive JPEG AC refinement symbol".into())
            };
            let mut zeros=if value==0{16}else{run};
            while k<=end{
                let at=ZIG[k];
                if store.nonzero(global,at){store.ac_refine(local,at,step,bits,b,c)?;}
                else{
                    if zeros==0{break;}
                    zeros-=1;
                }
                k+=1;
                if value==0&&zeros==0{break;}
            }
            if zeros!=0{return Err("E_INTEGRITY: progressive JPEG refinement zero run".into());}
            if value!=0{
                if k>end||store.nonzero(global,ZIG[k]){return Err("E_INTEGRITY: progressive JPEG new AC coefficient".into());}
                store.set(global,local,ZIG[k],value);k+=1;
            }
        }
    }
    if *eob>0{
        while k<=end{
            let at=ZIG[k];if store.nonzero(global,at){store.ac_refine(local,at,step,bits,b,c)?;}
            k+=1;
        }
        *eob-=1;
    }
    Ok(())
}
fn scan_coefficients<S:ImageByteSource>(frame:&Frame,reader:&mut Reader<'_,S>,
    columns:usize,rows:usize,mh:usize,mv:usize,store:&mut Coefficients,
    progression:&mut[[i8;64]],quant:&mut[Option<[u16;64]>],b:&mut Budget,c:&AtomicBool)->Result<u8>{
    let[ss,se,ah,al]=frame.spectral;
    for scan in &frame.scan{
        let comp=scan.component;
        // The quantization associated with the component is latched at
        // first scan, not silently changed by a later unrelated table.
        let table=frame.quant[frame.components[comp].q].ok_or("E_INVARIANT: JPEG quantization")?;
        if quant[comp].is_some_and(|prior|prior!=table){return Err("E_CONFLICT: JPEG quantization changes within component scans".into());}
        quant[comp]=Some(table);
        if frame.progressive&&ss>0&&progression[comp][0]<0{return Err("E_TYPE: JPEG AC scan before component DC".into());}
        for k in ss..=se{
            let previous=&mut progression[comp][usize::from(k)];
            if (ah==0&&*previous!=-1)||(ah!=0&&*previous!=ah as i8){
                return Err("E_TYPE: JPEG duplicate or out-of-order spectral refinement".into());}
            *previous=al as i8;
        }
    }
    let interleaved=frame.scan.len()>1;
    let (scan_width,scan_height)=if interleaved{(columns,rows)}else{
        let comp=frame.components[frame.scan[0].component];
        ((frame.width*comp.h).div_ceil(mh*8),(frame.height*comp.v).div_ceil(mv*8))
    };
    let mut predictors=vec![0i32;frame.components.len()];
    let mut bits=Bits{reader,value:0,left:0};let mut eob=0u32;
    for y in 0..scan_height{for x in 0..scan_width{
        let index=add(amount(y,scan_width)?,x)?;
        if frame.restart>0&&index>0&&index%frame.restart==0{
            if eob!=0{return Err("E_INTEGRITY: progressive JPEG EOB run crosses restart".into());}
            let expected=0xd0+(((index/frame.restart)-1)%8)as u8;
            if bits.boundary(b,c)?!=expected{return Err("E_INTEGRITY: JPEG scan restart sequence".into());}
            predictors.fill(0);
        }
        for &scan in &frame.scan{
            let comp=frame.components[scan.component];
            let(h,v)=if interleaved{(comp.h,comp.v)}else{(1,1)};
            for by in 0..v{for bx in 0..h{
                let(global,local)=store.indices(scan.component,x*h+bx,y*v+by)?;
                if frame.progressive{
                    progressive_block(frame,scan,&mut predictors[scan.component],&mut eob,store,global,local,&mut bits,b,c)?;
                }else{
                    let value=sequential_coefficients(frame,scan,&mut predictors[scan.component],&mut bits,b,c)?;
                    store.sequential(global,local,value);
                }
            }}
        }
    }}
    if eob!=0{return Err("E_INTEGRITY: JPEG EOB run exceeds complete scan".into());}
    bits.boundary(b,c)
}
fn replay<S:ImageByteSource>(source:&mut S,original:&Frame,columns:usize,rows:usize,mh:usize,mv:usize,
    store:&mut Coefficients,b:&mut Budget,c:&AtomicBool)->Result<Vec<[u16;64]>>{
    let mut reader=Reader::new(source);let mut frame=parse(&mut reader,amount(original.width,original.height)?,b,c)?;
    if frame.width!=original.width||frame.height!=original.height||frame.orientation!=original.orientation||
        frame.progressive!=original.progressive||frame.rgb!=original.rgb||frame.components.len()!=original.components.len()||
        frame.components.iter().zip(&original.components).any(|(a,z)|a.id!=z.id||a.h!=z.h||a.v!=z.v||a.q!=z.q){
        return Err("E_INTEGRITY: immutable JPEG replay header".into());}
    let mut progression=vec![[-1i8;64];frame.components.len()];
    let mut quant=vec![None;frame.components.len()];
    loop{
        let mut marker=scan_coefficients(&frame,&mut reader,columns,rows,mh,mv,store,&mut progression,&mut quant,b,c)?;
        loop{
            b.charge(1,c)?;
            match marker{
                0xd9=>{
                    if reader.at!=reader.source.len()||progression.iter().any(|v|v[0]<0)||
                        (!frame.progressive&&progression.iter().any(|v|v.iter().any(|k|*k!=0))){
                        return Err("E_INTEGRITY: complete JPEG frame/scan coverage and terminal EOI".into());}
                    return quant.into_iter().map(|v|v.ok_or_else(||"E_INTEGRITY: actual JPEG component quantization".into())).collect()
                }
                1=>{}
                0xda=>{
                    let data=reader.segment(b,c)?;
                    let(scan,spectral)=scan_header(&data,&frame.components,frame.progressive,&frame.quant,&frame.dc,&frame.ac)?;
                    frame.scan=scan;frame.spectral=spectral;break;
                }
                0xc4=>{let data=reader.segment(b,c)?;parse_huffman(&data,&mut frame.dc,&mut frame.ac)?;}
                0xdb=>{let data=reader.segment(b,c)?;parse_quantization(&data,&mut frame.quant)?;}
                0xdd=>{
                    let data=reader.segment(b,c)?;if data.len()!=2{return Err("E_TYPE: JPEG restart interval".into());}
                    frame.restart=usize::from(u16::from_be_bytes(data[..].try_into()?));
                }
                0xe0..=0xef|0xfe=>{
                    let data=reader.segment(b,c)?;
                    if (marker==0xe1&&data.starts_with(b"Exif\0\0"))||(marker==0xee&&data.starts_with(b"Adobe"))||
                        (marker==0xe0&&data.starts_with(b"JFIF\0"))||(marker==0xe2&&data.starts_with(b"ICC_PROFILE\0")){
                        return Err("E_CONFLICT: presentation/color authority after JPEG scan".into());}
                }
                _=>return Err("E_CAPABILITY: unsupported marker between actual JPEG scans".into())
            }
            marker=reader.marker(b,c)?;
        }
    }
}
fn reconstruct_strip(frame:&Frame,columns:usize,row:usize,store:&Coefficients,quant:&[[u16;64]],
    strip:&mut Strip,basis:&[[f64;8];8],b:&mut Budget,c:&AtomicBool)->Result<()>{
    for (component,comp) in frame.components.iter().enumerate(){
        let stride=columns*comp.h*8;
        for by in 0..comp.v{for bx in 0..columns*comp.h{
            let(_,local)=store.indices(component,bx,row*comp.v+by)?;
            let index=local.ok_or("E_INTEGRITY: actual JPEG reconstruction halo")?;
            let decoded=inverse(&store.values[index],&quant[component],basis,b,c)?;
            for y in 0..8{
                let start=(by*8+y)*stride+bx*8;
                strip[component][start..start+8].copy_from_slice(&decoded[y*8..y*8+8]);
            }
        }}
    }
    Ok(())
}
/// Reconstruct the exact rolling strip window once per coefficient batch.
/// Producer projections and code-value observers use this same progression,
/// quantization, halo, inverse transform and authenticated scan traversal.
pub(super) fn visit_replayed_strips(source:&mut impl ImageByteSource,frame:&Frame,columns:usize,rows:usize,mh:usize,mv:usize,
    strip_bytes:usize,b:&mut Budget,c:&AtomicBool,
    mut visit:impl FnMut(usize,&Strip,&Strip,&Strip,&mut Budget,&AtomicBool)->Result<()>)->Result<()>{
    b.with_live_scope(|b|{
        let blocks_per_row=frame.components.iter().try_fold(0usize,|a,v|add(a,amount(amount(columns,v.h)?,v.v)?))?;
        let mask_bytes=u64::try_from(amount(amount(blocks_per_row,rows)?,8)?)?;
        let coefficient_row=u64::try_from(amount(blocks_per_row,256)?)?;
        let base=mask_bytes.checked_add(u64::try_from(amount(strip_bytes,3)?)?).ok_or("E_LIMIT: progressive JPEG fixed memory")?;
        let available=b.max_bytes.checked_sub(b.live_bytes).and_then(|v|v.checked_sub(base)).ok_or("E_RESOURCE_EXHAUSTED: progressive JPEG coefficient-presence budget")?;
        let capacity=usize::try_from((available.min(COEFFICIENT_CAP)/coefficient_row).min(rows as u64))?;
        if capacity<rows.min(3){return Err("E_RESOURCE_EXHAUSTED: JPEG coefficient strip and chroma halo grant".into());}
        let primary=if capacity>=rows{rows}else{capacity-2};
        let reservation=base.checked_add(coefficient_row.checked_mul(capacity as u64).ok_or("E_LIMIT: JPEG coefficient batch")?).ok_or("E_LIMIT: JPEG replay memory")?;
        b.reserve(reservation)?;
        let(mut previous,mut current,mut next)=(make_strip(frame,columns)?,make_strip(frame,columns)?,make_strip(frame,columns)?);
        let basis=basis();let mut first=0usize;
        while first<rows{
            let end=(first+primary).min(rows);
            let halo_first=first.saturating_sub(1);let halo_end=(end+1).min(rows);
            let mut store=Coefficients::new(frame,columns,rows,halo_first,halo_end)?;
            let quant=replay(source,frame,columns,rows,mh,mv,&mut store,b,c)?;
            if first>0{reconstruct_strip(frame,columns,first-1,&store,&quant,&mut previous,&basis,b,c)?;}
            reconstruct_strip(frame,columns,first,&store,&quant,&mut current,&basis,b,c)?;
            for row in first..end{
                if row+1<rows{reconstruct_strip(frame,columns,row+1,&store,&quant,&mut next,&basis,b,c)?;}
                visit(row,&previous,&current,&next,b,c)?;
                std::mem::swap(&mut previous,&mut current);std::mem::swap(&mut current,&mut next);
            }
            first=end;
        }
        Ok(())
    })
}
pub(super) fn replay_conditioning(source:&mut impl ImageByteSource,frame:&Frame,columns:usize,rows:usize,mh:usize,mv:usize,
    strip_bytes:usize,selected:[u32;4],output:[usize;2],grid:Option<ProjectionGrid>,color:Option<&ColorTransform>,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let projection_bytes=u64::try_from(ScanlineProjection::allocation(output)?)?;
    let retained=u64::try_from(amount(amount(output[0],output[1])?,4)?)?;
    b.reserve(projection_bytes)?;
    let result=(||->Result<RgbaImage>{
        let mut projection=ScanlineProjection::new([frame.width,frame.height],frame.orientation,selected.map(|v|v as usize),output,grid,color,b,c)?;
        visit_replayed_strips(source,frame,columns,rows,mh,mv,strip_bytes,b,c,|row,previous,current,next,b,c|
            project_strip(frame,columns,mh,mv,row,previous,current,next,&mut projection,b,c))?;
        projection.finish(b,c)
    })();
    b.release(if result.is_ok(){projection_bytes-retained}else{projection_bytes});result
}
