//! Independent Coulomb support blocks derived from authored normal and
//! material-tangent coordinate incidence, not the number of scene objects.
use super::{bytes,position_only,size,Budget,Contact,Metric,Result,Value};
use super::super::{expression,interval::{self,Range,State}};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

struct Components{parent:Vec<usize>,rank:Vec<u8>}
impl Components{
    fn root(&mut self,mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        while self.parent[i]!=i{
            b.charge(12,c)?;
            self.parent[i]=self.parent[self.parent[i]];
            i=self.parent[i];
        }
        Ok(i)
    }
    fn join(&mut self,a:usize,z:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let (mut a,mut z)=(self.root(a,b,c)?,self.root(z,b,c)?);
        if a==z{return Ok(());}
        if self.rank[a]<self.rank[z]{std::mem::swap(&mut a,&mut z);}
        self.parent[z]=a;
        if self.rank[a]==self.rank[z]{
            self.rank[a]=self.rank[a].checked_add(1).ok_or("E_LIMIT: independent contact component rank")?;
        }
        Ok(())
    }
}
fn coordinates(root:&Value,maximum:usize,mut visit:impl FnMut(usize,&mut Budget)->Result<()>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    fn walk(e:&Value,n:usize,visit:&mut impl FnMut(usize,&mut Budget)->Result<()>,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(12,c)?;
        if e["op"]=="coordinate"{
            let i=size(&e["index"])?;
            if i>=n{return Err("E_BINDING: exact enrolled Coulomb contact coordinate domain".into());}
            visit(i,b)?;
        }
        if let Some(children)=e["args"].as_array(){for child in children{walk(child,n,visit,b,c)?;}}
        Ok(())
    }
    walk(root,maximum,&mut visit,b,c)
}
fn join_directed_forward_blocks(matrix:&Value,original:expression::State<'_>,clock:Range,program:&Value,
    blocks:&mut Components,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=original.coordinates.len();
    let entries=matrix["entries"].as_array().filter(|v|v.len()==n)
        .ok_or("E_UNIDENTIFIED: complete original M(q,t) source for independent large impact blocks")?;
    if entries.iter().any(|r|r.as_array().is_none_or(|v|v.len()!=n)){
        return Err("E_TYPE: actual original forward kinetic matrix extent".into());
    }
    let q=|i:usize|original.coordinates.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: original forward kinetic contact coordinate".into());
    let v=|i:usize|original.velocity.get(i).copied().map(Range::exact)
        .ok_or_else(||"E_BINDING: original forward kinetic contact velocity".into());
    let state=State{coordinate:&q,velocity:&v,time:Some(clock)};
    b.with_live_scope(|b|{
        let cells=n.checked_mul(n).ok_or("E_LIMIT: actual directed forward kinetic matrix")?;
        b.reserve(bytes(cells,std::mem::size_of::<Range>())?)?;
        let mut values=vec![Range::exact(0.);cells];
        for i in 0..n{for j in 0..=i{
            let source=&entries[i][j];let reflected=&entries[j][i];
            let expression_work=super::super::held(source,b,c)?.checked_add(super::super::held(reflected,b,c)?)
                .ok_or("E_LIMIT: original symmetric kinetic expression work")?;
            b.charge(expression_work,c)?;
            if source!=reflected{
                return Err("E_UNIDENTIFIED: original symmetric kinetic terms are not independently identical".into());
            }
            // Only a directed exact zero at the same original clock and
            // actual impact pose can separate forward-metric components.
            let value=interval::evaluate(source,&state,program,b,c)?;
            if !value.defined{return Err("E_UNIDENTIFIED: unknown actual forward kinetic coefficient".into());}
            if i!=j&&(value.low!=0.||value.high!=0.){blocks.join(i,j,b,c)?;}
            values[i*n+j]=value;values[j*n+i]=value;
        }}
        if !interval::positive_definite_enclosure(&mut values,n,b,c)?{
            return Err("E_UNIDENTIFIED: no directed positive original forward kinetic block proof".into());
        }
        Ok(())
    })
}

pub(super) fn calibrated(contacts:&[Contact<'_>],metric:&Metric,original:expression::State<'_>,source:&Value,clock:Range,
    exact_clock:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<usize>>>{
    let n=original.coordinates.len();
    let maximum=super::coupled_contact_limit(program)?;
    if contacts.len()<=8&&contacts.len()<=maximum{
        b.reserve(bytes(contacts.len(),64)?)?;
        return Ok(vec![(0..contacts.len()).collect()]);
    }
    let result=b.with_live_scope(|b|{
        b.reserve(bytes(contacts.len(),256)?.checked_add(bytes(n,96)?).ok_or("E_LIMIT: actual initial contact component catalog")?)?;
        let mut coordinate_blocks=Components{parent:(0..n).collect(),rank:vec![0;n]};
        if !metric.visit_exact_inverse_links(|i,j,b|coordinate_blocks.join(i,j,b,c),b,c)?{
            join_directed_forward_blocks(&source["massMatrix"],original,clock,program,&mut coordinate_blocks,b,c)?;
        }
        let mut graphs=Components{parent:(0..contacts.len()).collect(),rank:vec![0;contacts.len()]};
        let mut seen=BTreeMap::<usize,usize>::new();
        for(i,row)in contacts.iter().enumerate(){
            let tangent=if row.coulomb{
                row.constraint["friction"]["expressions"].as_array().filter(|x|x.len()==2)
                    .ok_or("E_BINDING: both physical material tangent expressions")?.as_slice()
            }else{&[][..]};
            for e in std::iter::once(row.equation).chain(tangent){
                // Structural incidence, including a derivative that happens
                // to round to zero, cannot falsely separate contact support.
                position_only(e,exact_clock,program,b,c)?;
                coordinates(e,n,|index,b|{
                    if !metric.fixed(index){
                        // Contacts touching any coordinates in one exact
                        // inverse block belong to the same impulse solve.
                        // Transitive links through unmentioned coordinates
                        // are retained, so disjoint contact supports cannot
                        // silently erase a cross-body inertial connection.
                        let block=coordinate_blocks.root(index,b,c)?;
                        if let Some(other)=seen.insert(block,i){graphs.join(i,other,b,c)?;}
                    }
                    Ok(())
                },b,c)?;
            }
        }
        let mut groups=BTreeMap::<usize,Vec<usize>>::new();
        for i in 0..contacts.len(){
            b.charge(32,c)?;
            let group=groups.entry(graphs.root(i,b,c)?).or_default();
            if group.len()>=maximum{
                return Err("E_UNIDENTIFIED: actual coupled Coulomb support exceeds its independently admitted block solver".into());
            }
            group.push(i);
        }
        let mut groups=groups.into_values().collect::<Vec<_>>();
        groups.sort_unstable_by_key(|v|v[0]);
        Ok(groups)
    })?;
    b.reserve(bytes(contacts.len(),128)?)?;
    Ok(result)
}
