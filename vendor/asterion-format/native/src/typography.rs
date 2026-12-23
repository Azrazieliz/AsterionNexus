//! Bundled, offline OpenType shaping and Unicode line breaking for editorial text.
use super::{Frame,Rgb,FONT};
use std::sync::OnceLock;
const EDITORIAL:&[u8]=include_bytes!("../assets/Editorial.ttf");
const ITALIC:&[u8]=include_bytes!("../assets/EditorialItalic.ttf");
#[derive(Clone,Copy,PartialEq,Eq)]
pub(crate) enum Face{Sans,Serif,Italic}
fn bytes(face:Face)->&'static [u8]{
    match face{Face::Sans=>FONT,Face::Serif=>EDITORIAL,Face::Italic=>ITALIC}
}
fn raster(face:Face)->&'static fontdue::Font{
    static SERIF:OnceLock<fontdue::Font>=OnceLock::new();
    static ITALIC_FONT:OnceLock<fontdue::Font>=OnceLock::new();
    match face{Face::Sans=>super::interface_font(),
        Face::Serif=>SERIF.get_or_init(||fontdue::Font::from_bytes(EDITORIAL,Default::default()).expect("bundled editorial font")),
        Face::Italic=>ITALIC_FONT.get_or_init(||fontdue::Font::from_bytes(ITALIC,Default::default()).expect("bundled italic font"))}
}
struct Glyph{id:u16,x:f32,y:f32,advance:f32}
fn shape(text:&str,size:f32,face:Face)->(Face,Vec<Glyph>,f32){
    let shape_with=|face:Face|{
        let font=rustybuzz::Face::from_slice(bytes(face),0).expect("bundled OpenType font");
        let factor=size/font.units_per_em() as f32;
        let mut buf=rustybuzz::UnicodeBuffer::new();
        buf.push_str(text);buf.guess_segment_properties();
        let glyphs=rustybuzz::shape(&font,&[],buf);
        let mut advance=0.;
        let mut out=vec![];
        for (info,pos) in glyphs.glyph_infos().iter().zip(glyphs.glyph_positions()){
            let a=pos.x_advance as f32*factor;
            out.push(Glyph{id:info.glyph_id as u16,x:advance+pos.x_offset as f32*factor,
                y:pos.y_offset as f32*factor,advance:a});
            advance+=a;
        }
        (face,out,advance.abs())
    };
    let shaped=shape_with(face);
    // Fallback the entire line, preserving shaping rather than inserting
    // individual unshaped missing glyphs. Full mixed-script fallback is open.
    if face!=Face::Sans&&shaped.1.iter().any(|g|g.id==0){shape_with(Face::Sans)}else{shaped}
}
pub(crate) fn measured(text:&str,size:f32,face:Face)->f32{
    shape(text,size,face).2
}
pub(crate) fn lines(text:&str,size:f32,width:f32,face:Face)->Vec<String>{
    use unicode_linebreak::linebreaks;
    let mut result=vec![];
    let mut rest=text;
    while !rest.is_empty()&&result.len()<1024{
        if rest.chars().take(331).count()<=330&&measured(rest,size,face)<=width{
            result.push(rest.trim_end().to_owned());break;
        }
        let mut cut=0;
        for (i,_) in linebreaks(rest){
            let part=rest[..i].trim_end();
            if part.chars().take(331).count()>330||measured(part,size,face)>width{break;}
            cut=i;
        }
        if cut==0{
            // A long token may need a grapheme-safe fallback. Avoid splitting
            // UTF-8 bytes; combining-mark handling remains best-effort here.
            for (i,ch) in rest.char_indices().take(330){
                let end=i+ch.len_utf8();
                if measured(&rest[..end],size,face)>width&&cut>0{break;}
                cut=end;
            }
        }
        if cut==0{break;}
        result.push(rest[..cut].trim_end().to_owned());
        rest=rest[cut..].trim_start();
    }
    if result.is_empty(){result.push(String::new());}
    result
}
/// Complete bounded native prose layout. Paragraph breaks and extended
/// grapheme clusters survive wrapping; reaching a resource bound is an error,
/// never an apparently complete prefix of the selected knowledge.
pub(crate) fn native_lines(text:&str,size:f32,width:f32,face:Face,cancel:&std::sync::atomic::AtomicBool)->crate::Result<Vec<String>>{
    let remaining=std::cell::Cell::new(256u64<<20);let mut result=Vec::new();
    visit_native_lines(text,size,width,face,cancel,&|work|{remaining.set(remaining.get().checked_sub(work).ok_or("E_LIMIT: native text shaping work")?);Ok(())},
        &mut|line|{result.push(line.to_owned());Ok(())})?;Ok(result)
}
/// Visit complete native lines without allocating every offscreen line. The
/// caller admits one shaping workspace and charges each actual shaping pass.
pub(crate) fn visit_native_lines(text:&str,size:f32,width:f32,face:Face,cancel:&std::sync::atomic::AtomicBool,
    charge:&dyn Fn(u64)->crate::Result<()>,visit:&mut dyn FnMut(&str)->crate::Result<()>)->crate::Result<()>{
    use unicode_linebreak::linebreaks;
    use unicode_segmentation::UnicodeSegmentation;
    if !size.is_finite()||!width.is_finite()||size<=0.||width<=0.||text.len()>8<<20{return Err("E_LIMIT: native text layout extent".into());}
    let mut lines=0usize;
    for paragraph in text.split('\n'){
        let mut rest=paragraph.trim_end_matches('\r');if rest.is_empty(){charge(1)?;lines=lines.checked_add(1).filter(|n|*n<=1_000_000).ok_or("E_LIMIT: native text lines")?;visit("")?;continue;}
        while !rest.is_empty(){
            if cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: native text layout".into());}
            if lines>=1_000_000{return Err("E_LIMIT: native text lines".into());}
            let mut cut=0;
            for(index,_)in linebreaks(rest){
                let part=rest[..index].trim_end();if part.len()>4096{break;}
                charge((part.len()as u64).checked_mul(128).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: native text shaping work")?)?;
                if measured(part,size,face)>width{break;}cut=index;
            }
            if cut==0{
                for(index,cluster)in rest.grapheme_indices(true){
                    let end=index+cluster.len();if cluster.len()>4096{return Err("E_LIMIT: native grapheme extent".into());}
                    if end>4096&&cut>0{break;}
                    charge((end as u64).checked_mul(128).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: native text shaping work")?)?;
                    if measured(&rest[..end],size,face)>width&&cut>0{break;}cut=end;
                }
            }
            if cut==0{return Err("E_INTEGRITY: native text wrapping made no progress".into());}
            lines+=1;visit(rest[..cut].trim_end())?;rest=rest[cut..].trim_start_matches(' ');
        }
    }Ok(())
}
pub(crate) fn draw(f:&mut Frame,x:f32,baseline:f32,size:f32,text:&str,color:Rgb,max:f32,face:Face){
    let (face,glyphs,_)=shape(text,size,face);
    let font=raster(face);
    let w=f.pixels.width() as i32;let h=f.pixels.height() as i32;let dst=f.pixels.data_mut();
    for g in glyphs{
        if g.x+g.advance>max+1.{continue;}
        let (m,alpha)=font.rasterize_indexed(g.id,size);
        let origin_x=(x+g.x).round() as i32+m.xmin;
        let origin_y=(baseline-g.y).round() as i32-m.height as i32-m.ymin;
        if m.width==0{continue;}
        for (i,&a) in alpha.iter().enumerate(){
            if a==0{continue;}
            let xx=origin_x+(i%m.width) as i32;let yy=origin_y+(i/m.width) as i32;
            if xx<0||yy<0||xx>=w||yy>=h||(xx as f32)<x-2.||(xx as f32)>x+max+2.{continue;}
            let k=(4*(yy*w+xx)) as usize;
            for channel in 0..3{
                dst[k+channel]=((dst[k+channel] as u32*(255-u32::from(a))+color[channel] as u32*u32::from(a))/255)as u8;
            }
        }
    }
}
