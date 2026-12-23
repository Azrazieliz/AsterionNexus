//! A vertex can join two unrelated sheets even when each incident edge
//! has legal multiplicity. Its triangle link must be one path or cycle.
use super::*;

pub(super) fn observe(mesh:&Value,b:&mut Budget<'_>)->Result<Value>{
    let max=observation_capacity(b,2048)?;
    let vertices=array(&mesh["vertices"],max)?.len();
    let mut links=vec![Vec::<(usize,usize)>::new();vertices];
    for face in array(&mesh["faces"],max)?{
        b.charge(128,0)?;
        let mut ids=[0usize;3];
        for i in 0..3{ids[i]=face[i].as_u64().filter(|v|*v<vertices as u64).ok_or("E_TOPOLOGY: vertex link index")? as usize;}
        for k in 0..3{links[ids[k]].push((ids[(k+1)%3],ids[(k+2)%3]));}
    }
    let mut pinched=0;let mut branched=0;
    for link in links{
        if link.is_empty(){continue}
        b.charge(link.len()as u64*1024,0)?;
        let mut neighbors=BTreeMap::<usize,Vec<usize>>::new();
        for (u,v) in link{
            neighbors.entry(u).or_default().push(v);neighbors.entry(v).or_default().push(u);
        }
        let mut queue=vec![*neighbors.keys().next().ok_or("E_TOPOLOGY: absent ring")?];
        let mut visited=BTreeSet::new();
        while let Some(i)=queue.pop(){
            if visited.insert(i){queue.extend(neighbors[&i].iter().copied());}
        }
        if visited.len()!=neighbors.len(){pinched+=1;}
        if neighbors.iter().any(|(i,edges)|edges.len()>2||edges.contains(i)||edges.len()==2&&edges[0]==edges[1]){
            branched+=1;
        }
    }
    Ok(json!({"disconnectedVertexLinks":pinched,"branchedVertexLinks":branched}))
}
