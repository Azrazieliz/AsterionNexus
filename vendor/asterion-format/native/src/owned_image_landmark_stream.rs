//! Original-resolution same-region corner descriptors for E08. This is the
//! same luminance/64-bit local comparison as K01, taken while the exact
//! ordered region measurement already visits source pixels. Only 9 source
//! rows and the bounded current landmark representation are retained.
use crate::Result;
use serde_json::{json,Value};

const NONE:usize=usize::MAX;
#[derive(Clone,Copy)]
struct Sample{owner:usize,luma:f64}
const EMPTY:Sample=Sample{owner:NONE,luma:0.};
#[derive(Clone,Copy)]
struct Corner{x:usize,y:usize,response:f64,bits:u64}
pub(super) struct Collector{
    width:usize,height:usize,rows:Vec<Sample>,seen:usize,
    peaks:Vec<[Vec<Corner>;16]>,pub work:u64,valid:bool,
}
impl Collector{
    pub fn memory(w:u64,regions:u64)->Option<u64>{
        w.checked_mul(9*std::mem::size_of::<Sample>()as u64)?
            .checked_add(regions.checked_mul(16*3*128+4096)?)
    }
    // Reserve all possible 9x9 valid-stencil comparisons and local
    // descriptor computations, before borrowing work from the source pass.
    // No original-size ceiling: the operation can be omitted at a real
    // insufficient grant without changing the existing measurements.
    pub fn reserve(w:u64,h:u64)->Option<u64>{w.checked_mul(h)?.checked_mul(1200)}
    pub fn new(w:usize,h:usize,regions:usize)->Result<Self>{
        let mut rows=Vec::new();rows.try_reserve_exact(w.checked_mul(9).ok_or("E_LIMIT: source landmark rows")?)?;
        rows.resize(w*9,EMPTY);
        let mut peaks=Vec::new();peaks.try_reserve_exact(regions)?;
        for _ in 0..regions{peaks.push(std::array::from_fn(|_|Vec::with_capacity(3)));}
        Ok(Self{width:w,height:h,rows,seen:0,peaks,work:0,valid:true})
    }
    fn sample(&self,x:usize,y:usize)->Sample{self.rows[(y%9)*self.width+x]}
    pub fn invalidate(&mut self){self.valid=false;}
    pub fn observe(&mut self,x:usize,y:usize,owner:usize,rgba:[u16;4])->Result<()>{
        if !self.valid{return Ok(());}
        if y.checked_mul(self.width).and_then(|n|n.checked_add(x))!=Some(self.seen){
            return Err("E_INTEGRITY: source landmark stream order".into());
        }
        self.seen+=1;self.work+=4;
        let code=|v:u16|f64::from(((u32::from(v)+128)/257)as u8)/255.;
        self.rows[(y%9)*self.width+x]=if owner!=NONE&&code(rgba[3])>=0.99{
            Sample{owner,luma:0.2126*code(rgba[0])+0.7152*code(rgba[1])+0.0722*code(rgba[2])}
        }else{EMPTY};
        if x+1!=self.width||y<8||self.width<9{return Ok(());}
        let cy=y-4;
        for cx in 4..self.width-4{
            self.work+=8;
            let owner=self.sample(cx,cy).owner;if owner==NONE{continue;}
            if owner>=self.peaks.len(){return Err("E_INTEGRITY: source landmark region".into());}
            let rows=&self.rows;let width=self.width;
            let at=|dx:isize,dy:isize|rows[((cy as isize+dy)as usize%9)*width+(cx as isize+dx)as usize];
            let mut a=0.;let mut z=0.;let mut cross=0.;
            for dy in [-2isize,0,2]{for dx in [-2isize,0,2]{
                let gx=at(dx+1,dy).luma-at(dx-1,dy).luma;
                let gy=at(dx,dy+1).luma-at(dx,dy-1).luma;
                a+=gx*gx;z+=gy*gy;cross+=gx*gy;
            }}
            self.work+=96;
            let response=(a*z-cross*cross)/(a+z+1e-12);
            if response<0.0004{continue;}
            let slot=4*(4*cy/self.height)+4*cx/self.width;
            let row=&self.peaks[owner][slot];
            if row.len()==3&&row[2].response>=response{continue;}
            self.work+=81;
            if (-4isize..=4).any(|dy|(-4isize..=4).any(|dx|at(dx,dy).owner!=owner)){continue;}
            let local=|n:usize|{
                let dx=(n%7)as isize-3;let dy=(n/7)as isize-3;
                4.*at(dx,dy).luma+at(dx-1,dy).luma+at(dx+1,dy).luma+at(dx,dy-1).luma+at(dx,dy+1).luma
            };
            let mut bits=0u64;let mut seq=0x9e3779b9u32;
            let mut location=||{seq^=seq<<13;seq^=seq>>17;seq^=seq<<5;seq as usize%49};
            self.work+=900;
            for k in 0..64{let u=location();let mut v=location();if u==v{v=(v+24)%49;}if local(u)>local(v){bits|=1u64<<k;}}
            if !(10..=54).contains(&bits.count_ones()){continue;}
            let row=&mut self.peaks[owner][slot];
            row.push(Corner{x:cx,y:cy,response,bits});
            row.sort_by(|a,b|b.response.total_cmp(&a.response).then_with(||(a.y,a.x).cmp(&(b.y,b.x))));
            row.truncate(3);
        }
        Ok(())
    }
    pub fn finish(self,source:&Value)->Result<Vec<Value>>{
        if !self.valid||self.seen!=self.width*self.height{return Err("E_INTEGRITY: incomplete source landmark visit".into());}
        Ok(self.peaks.into_iter().enumerate().map(|(region,cells)|json!({
            "schema":"asterion.e08-original-region-landmarks/1","state":"complete-exclusive-source-visit",
            "sourceSha256":source,"sha256":source,"region":region,"width":self.width,"height":self.height,
            "descriptor":"asterion.original-luma-brief64/1","completeOriginalCoverage":true,
            "landmarks":cells.into_iter().flatten().map(|c|json!([c.x,c.y,format!("{:016x}",c.bits),c.response])).collect::<Vec<_>>(),
            "competingSupportExcluded":true,"identityClaim":false
        })).collect())
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn no_cross_region_or_transparent_stencil_can_emit_landmarks(){
        let mut c=Collector::new(32,32,2).unwrap();
        for y in 0..32{for x in 0..32{
            let value=if ((x/3+y/5)%2)==0{65535}else{0};
            c.observe(x,y,usize::from(x>=16),[value,value,value,65535]).unwrap();
        }}
        let rows=c.finish(&json!("a".repeat(64))).unwrap();
        for (i,row) in rows.iter().enumerate(){
            let points=row["landmarks"].as_array().unwrap();assert!(!points.is_empty());
            for p in points{let x=p[0].as_u64().unwrap();assert!(if i==0{x+4<16}else{x>=20});}
        }
        let mut c=Collector::new(8,8,1).unwrap();
        for y in 0..8{for x in 0..8{c.observe(x,y,0,[0,0,0,0]).unwrap();}}
        assert!(c.finish(&json!("a".repeat(64))).unwrap()[0]["landmarks"].as_array().unwrap().is_empty());
    }
}
