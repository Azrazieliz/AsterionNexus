//! One exact prior Artwork raster supports a common source-conditioned
//! spatial continuation. The host owns global overlap reconciliation and
//! checks the complete parent digest; native windows bind exact local inputs
//! and evaluate the existing acquired source-conditioned field, not a new
//! heuristic art model.
use super::*;

pub(super) const SCHEMA:&str="asterion.artwork-parent-shared-structure/1";

pub(super) struct Scope<'a>{
    row:&'a Value,
    pub(super) kind:&'a str,
    pub(super) visible:[usize;2],
    frame:[usize;2],
    cell:[usize;2],
}
impl<'a> Scope<'a>{
    pub(super) fn parse(q:&'a Value,frame:[usize;2],window:[usize;4],grid:[usize;2],b:&mut Budget<'_>)->Result<Option<Self>>{
        let Some(row)=q.get("artworkParentStructure")else{return Ok(None)};
        let [cw,ch]=frame;let [x,y,w,h]=window;let [lw,lh]=grid;
        let kind=operative::field(row,"kind")?;
        if row["schema"]!=SCHEMA||row["phase"]!=q["artworkPhase"]||!matches!(kind,"encode"|"overview-encode"|"velocity"|"decode")||w%lw!=0||h%lh!=0{
            return Err("E_SCOPE: exact shared source-conditioned Artwork law".into())
        }
        let visible:[usize;2]=serde_json::from_value(row["visibleFrame"].clone())?;
        let [vw,vh]=visible;let sx=w/lw;let sy=h/lh;
        if vw==0||vh==0||vw>cw||vh>ch||x%sx!=0||y%sy!=0||x>=vw||y>=vh||
            cw!=vw.div_ceil(sx).checked_mul(sx).ok_or("E_LIMIT: parent structure frame")?.max(w)||
            ch!=vh.div_ceil(sy).checked_mul(sy).ok_or("E_LIMIT: parent structure frame")?.max(h)||
            x.checked_add(w).is_none_or(|v|v>cw)||y.checked_add(h).is_none_or(|v|v>ch){
            return Err("E_SCOPE: exact visible source and padded native structure frame".into())
        }
        Digest::from_str(operative::field(row,"parentRasterSha256")?)?;
        let result=Self{row,kind,visible,frame,cell:[x/sx,y/sy]};
        if kind=="velocity"{
            if q.get("rgba").is_some()||q["artworkLattice"]["kind"]!="velocity"{
                return Err("E_SCOPE: shared source conditioned velocity observation".into())
            }
            result.check_hash("sourceLatticeSha256")?;
            result.check_wire("sourceWireSha256",operative::field(row,"sourceState")?,b)?;
        }else{
            if matches!(kind,"encode"|"overview-encode")&&q.get("artworkLattice").is_some()||kind=="decode"&&q["artworkLattice"]["kind"]!="decode"{
                return Err("E_SCOPE: exact shared parent encoder or decoder".into())
            }
            if kind=="decode"{
                result.check_hash("sourceLatticeSha256")?;result.check_hash("fieldLatticeSha256")?;
                result.check_wire("fieldWireSha256",operative::field(&q["artworkLattice"],"state")?,b)?;
            }
        }
        if kind=="overview-encode"&&(x!=0||y!=0||row["wholeProjection"]!="asterion.artwork-padded-area-parent/1"){
            return Err("E_SCOPE: bound actual whole-frame parent area projection".into())
        }
        Ok(Some(result))
    }
    fn check_hash(&self,name:&str)->Result<()>{
        Digest::from_str(operative::field(self.row,name)?)?;Ok(())
    }
    fn check_wire(&self,name:&str,wire:&str,b:&mut Budget<'_>)->Result<()>{
        self.check_hash(name)?;
        b.charge(wire.len() as u64,0)?;
        if self.row[name]!=global_reference::sha(wire.as_bytes()){return Err("E_INTEGRITY: exact shared parent structure tensor wire".into())}
        Ok(())
    }
    pub(super) fn pixels(&self,q:&Value,window:[usize;4],b:&mut Budget<'_>)->Result<Vec<u8>>{
        let [x,y,w,h]=window;let [vw,vh]=self.visible;
        let count=w.checked_mul(h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: shared parent structure raster")?;
        let pixels=bytes(operative::field(q,"rgba")?,count)?;
        self.check_hash("sourceTileSha256")?;
        if self.row["sourceTileSha256"]!=global_reference::sha(&pixels){return Err("E_INTEGRITY: exact shared parent structure raster".into())}
        b.charge(count as u64,0)?;
        for j in 0..h{b.check()?;for i in 0..w{
            if self.kind!="overview-encode"&&(x+i>=vw||y+j>=vh)&&pixels[4*(j*w+i)..4*(j*w+i)+4]!=[0;4]{
                return Err("E_EVIDENCE: parent structure padding must be zero coverage".into())
            }
        }}
        Ok(pixels)
    }
    pub(super) fn source(&self,lc:usize,lh:usize,lw:usize,b:&mut Budget<'_>)->Result<Value>{
        lattice_tensor(&self.row["sourceState"],lc,lh,lw,b)
    }
    pub(super) fn proof(&self)->Value{
        let mut p=json!({"schema":SCHEMA,"kind":self.kind,"visibleFrame":self.visible,"frame":self.frame,
            "globalCell":self.cell,"parentRasterSha256":self.row["parentRasterSha256"],"phase":self.row["phase"],"claimsCanonicalTruth":false});
        for name in ["sourceTileSha256","sourceLatticeSha256","sourceWireSha256","fieldLatticeSha256","fieldWireSha256","wholeProjection"]{
            if let Some(value)=self.row.get(name){p[name]=value.clone();}
        }
        p
    }
}
