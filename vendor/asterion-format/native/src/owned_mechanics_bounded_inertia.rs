//! Independent source inertia for algebraic finite-contact events.
//! The representative impact solver's factor is not reused here: the
//! original binary coefficients are checked by a separate directed LDLᵀ.
use super::*;

pub(super) enum Inertia<'a>{
    Diagonal(&'a [Value]),
    Dense{rows:&'a [Value],factor:Vec<Range>,diagonal:Vec<Range>},
}
impl<'a> Inertia<'a>{
    pub(super) fn read(source:&'a Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if n==0||optional(source,"massMatrix").is_some()||optional(source,"viscousMetric").is_some(){
            return Err("E_SCOPE: algebraic finite contact requires an original fixed inverse physical inertia".into());
        }
        let raw=&source["inverseMass"];
        if raw.as_object().is_none_or(|v|v.len()!=1){return Err("E_BINDING: exact independent inverse inertia source".into());}
        if let Some(rows)=raw["diagonal"].as_array().filter(|v|v.len()==n){
            for value in rows{
                b.charge(16,c)?;
                if real(value)?<=0.{return Err("E_SCOPE: algebraic contact inverse inertia needs freely movable coordinates".into());}
            }
            return Ok(Self::Diagonal(rows));
        }
        let rows=raw["matrix"].as_array().filter(|v|v.len()==n)
            .ok_or("E_SCOPE: algebraic finite contact needs a full fixed inverse inertia matrix")?;
        for row in rows{
            b.charge(8,c)?;
            if row.as_array().is_none_or(|v|v.len()!=n){return Err("E_BINDING: complete square inverse inertia".into());}
        }
        let cells=n.checked_mul(n).ok_or("E_LIMIT: algebraic inverse inertia cells")?;
        b.reserve(bytes(cells.checked_add(n).ok_or("E_LIMIT: algebraic inverse inertia workspace")?,std::mem::size_of::<Range>())?)?;
        let mut factor=vec![Range::exact(0.);cells];let mut diagonal=vec![Range::exact(0.);n];
        for i in 0..n{for j in 0..=i{
            b.charge(96,c)?;
            let a=real(&rows[i][j])?;
            if a!=real(&rows[j][i])?{return Err("E_EVIDENCE: original inverse inertia is asymmetric".into());}
            let mut element=Range::exact(a);
            for k in 0..j{
                b.charge(64,c)?;
                let cross=if i==j{factor[i*n+k].square()}else{factor[i*n+k].mul(factor[j*n+k])};
                element=element.sub(cross.mul(diagonal[k]));
            }
            if !element.defined{return Err("E_EVIDENCE: unbounded directed inverse inertia factor".into());}
            if i==j{
                if element.low<=0.{return Err("E_EVIDENCE: original inverse inertia lacks a directed positive pivot".into());}
                diagonal[i]=element;factor[i*n+i]=Range::exact(1.);
            }else{
                let entry=element.div(diagonal[j]);
                if !entry.defined{return Err("E_EVIDENCE: unbounded directed inverse inertia factor division".into());}
                factor[i*n+j]=entry;
            }
        }}
        Ok(Self::Dense{rows,factor,diagonal})
    }
    pub(super) fn len(&self)->usize{
        match self{Self::Diagonal(v)|Self::Dense{rows:v,..}=>v.len()}
    }
    pub(super) fn dense(&self)->bool{matches!(self,Self::Dense{..})}
    pub(super) fn row(&self,i:usize,mut visit:impl FnMut(usize,f64,&mut Budget)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        match self{
            Self::Diagonal(values)=>{b.charge(16,c)?;visit(i,real(&values[i])?,b)?;},
            Self::Dense{rows,..}=>for (j,raw) in rows[i].as_array().ok_or("E_INVARIANT: independently checked inertia row")?.iter().enumerate(){
                b.charge(16,c)?;let value=real(raw)?;
                if value!=0.{visit(j,value,b)?;}
            },
        }
        Ok(())
    }
    pub(super) fn pair(&self,a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Range>{
        if a.len()!=self.len()||z.len()!=self.len(){return Err("E_BINDING: exact independent kinetic pairing extent".into());}
        let mut total=Range::exact(0.);
        for (i,&x) in a.iter().enumerate(){
            b.charge(8,c)?;if x==0.{continue;}
            self.row(i,|j,m,b|{
                b.charge(96,c)?;
                let g=if i==j&&x==z[j]{Range::exact(x).square()}else{Range::exact(x).mul(Range::exact(z[j]))};
                total=total.add(g.mul(Range::exact(m)));
                Ok(())
            },b,c)?;
        }
        Ok(total)
    }
    pub(super) fn inverse_product(&self,i:usize,rhs:&[Range],b:&mut Budget,c:&AtomicBool)->Result<Range>{
        let mut result=Range::exact(0.);
        self.row(i,|j,m,b|{b.charge(48,c)?;result=result.add(Range::exact(m).mul(rhs[j]));Ok(())},b,c)?;
        Ok(result)
    }
    /// Independently reopen M*v without trusting the floating solver or a
    /// serialized forward matrix. The caller budgets/owns the result vector.
    pub(super) fn momentum(&self,velocity:&[Range],out:&mut [Range],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let n=self.len();
        if velocity.len()!=n||out.len()!=n{return Err("E_BINDING: complete independent momentum state".into());}
        match self{
            Self::Diagonal(values)=>for (i,value) in values.iter().enumerate(){
                b.charge(48,c)?;out[i]=velocity[i].div(Range::exact(real(value)?));
            },
            Self::Dense{factor,diagonal,..}=>{
                for i in 0..n{
                    let mut row=velocity[i];
                    for j in 0..i{b.charge(48,c)?;row=row.sub(factor[i*n+j].mul(out[j]));}
                    out[i]=row;
                }
                for i in 0..n{b.charge(48,c)?;out[i]=out[i].div(diagonal[i]);}
                for i in (0..n).rev(){
                    for j in i+1..n{b.charge(48,c)?;out[i]=out[i].sub(factor[j*n+i].mul(out[j]));}
                }
            },
        }
        if out.iter().any(|v|!v.defined){return Err("E_EVIDENCE: original full momentum enclosure cannot be bounded".into());}
        Ok(())
    }
}
