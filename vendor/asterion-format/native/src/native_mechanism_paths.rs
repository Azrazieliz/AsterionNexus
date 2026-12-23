//! Typed multi-relation structure search. Fit observations choose the
//! connected query topology and output abstraction; held-out observations
//! are used only by the caller's independent selection/replay stage.
use super::*;

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Link{parent:usize,parent_port:usize,field:usize,port:usize}
#[derive(Clone,Debug)]
struct Chain{first:usize,links:Vec<Link>}
impl Chain{
    fn field(&self,index:usize)->usize{if index==0{self.first}else{self.links[index-1].field}}
    fn len(&self)->usize{self.links.len()+1}
}
#[derive(Clone,Copy)]
pub(super) struct Scope{depth:usize,attempts:usize,rows:usize,terms:usize}
impl Scope{
    pub(super) fn from_declaration(row:&Value,output:bool,kind:&str)->Result<Option<Self>>{
        let Some(scope)=row.get("graphSearch")else{return Ok(None);};
        if !output||kind!="array"||scope.as_object().is_none_or(|m|m.keys().any(|k|
            !matches!(k.as_str(),"maximumRelations"|"maximumAttempts"|"maximumAlignedRows"|"maximumTerms"))){
            return Err("E_TYPE: graph search scope belongs to the measured relation output".into());
        }
        let positive=|key:&str|->Result<usize>{Ok(usize::try_from(scope[key].as_u64().filter(|n|*n>0)
            .ok_or("E_RESOURCE: positive graph search frontier")?)?)};
        let result=Self{depth:positive("maximumRelations")?,attempts:positive("maximumAttempts")?,
            rows:positive("maximumAlignedRows")?,terms:positive("maximumTerms")?};
        if result.depth<2{return Err("E_TYPE: connected graph search requires at least two relation roles".into());}
        Ok(Some(result))
    }
    fn checked(self,b:&Budget<'_>)->Result<Self>{
        // Respect the actual interpreter nesting and current shared memory.
        // No domain-dependent graph or path length is encoded in the solver.
        let depth_cap=(b.limits.depth as usize).saturating_sub(8)/4;
        let entries=self.attempts.checked_mul(self.depth).and_then(|n|n.checked_mul(48))
            .and_then(|n|n.checked_add(self.rows.checked_mul(self.depth)?.checked_mul(24)?))
            .and_then(|n|n.checked_add(self.terms.checked_mul(self.depth)?.checked_mul(16384)?))
            .ok_or("E_RESOURCE_EXHAUSTED: connected graph search frontier")?;
        if self.depth>depth_cap||entries as u64>b.limits.memory_bytes/4{
            return Err("E_RESOURCE_EXHAUSTED: connected graph search declaration exceeds native working set or depth grant".into());
        }Ok(self)
    }
}
fn row_name(index:usize)->String{format!("pathRow{index}")}
type Tuple<'a>=Vec<&'a Value>;
type Aligned<'a>=(Tuple<'a>,&'a Value);

// Enumerate in the same stable nested-loop order as the emitted term.
// Unlike fitting fixed row positions, every tuple follows actual typed
// port equality, including many-to-many and self-join relationships.
fn tuples<'a>(chain:&Chain,fields:&[Field<'_>],sample:&Sample<'a>,cap:usize,b:&mut Budget<'_>)->Result<Option<Vec<Tuple<'a>>>>{
    let first=typed(sample.input,&fields[chain.first])?.as_array().ok_or("E_TYPE: measured graph collection")?;
    if first.len()>cap{return Ok(None);}
    let mut tuples=first.iter().map(|row|vec![row]).collect::<Vec<_>>();
    for (index,link) in chain.links.iter().enumerate(){
        b.check()?;
        let left=&fields[chain.field(link.parent)].row_ports[link.parent_port];
        let field=&fields[link.field];let right=&field.row_ports[link.port];
        let collection=typed(sample.input,field)?.as_array().ok_or("E_TYPE: measured join collection")?;
        if collection.len()>cap{return Ok(None); }
        let mut keys=BTreeMap::<String,Vec<(&Value,&Value)>>::new();
        // Hash-based narrowing is an optimization only. Compare the exact
        // typed values after a digest hit, retaining collision safety.
        for row in collection{
            b.charge(1,0)?;
            let value=port_value(row,right)?;
            let extent=value_bytes(value,b.limits.memory_bytes,0)?;
            if extent>4096{return Ok(None); }
            b.charge(extent.div_ceil(16)+1,0)?;
            keys.entry(operative::digest("induced-graph-port-key",value)?).or_default().push((value,row));
        }
        let mut next=Vec::new();
        for tuple in &tuples{
            b.charge(1,0)?;
            let key=port_value(tuple[link.parent],left)?;
            let digest=operative::digest("induced-graph-port-key",key)?;
            if let Some(matches)=keys.get(&digest){
                for (other,row) in matches{
                    b.charge(index as u64+2,0)?;
                    if key!=*other{continue;}
                    if next.len()>=cap{return Ok(None);}
                    let mut joined=tuple.clone();joined.push(*row);next.push(joined);
                }
            }
        }
        tuples=next;
        if tuples.is_empty(){break;}
    }
    Ok(Some(tuples))
}
fn abstraction(rows:&[Aligned<'_>],b:&mut Budget<'_>,depth:u32)->Result<Option<Value>>{
    b.branch()?;
    if rows.is_empty()||depth>b.limits.depth.min(12){return Ok(None);}
    let (tuple,output)=&rows[0];
    for(index,first)in tuple.iter().enumerate(){
        let mut paths=Vec::new();row_paths(first,"",&mut paths,b,0)?;
        for path in paths{
            b.charge(rows.len()as u64,0)?;
            if rows.iter().all(|(input,target)|input[index].pointer(&path)==Some(*target)){
                return Ok(Some(variable_path(&row_name(index),&path)));
            }
        }
    }
    b.charge(rows.len()as u64,0)?;
    if rows.iter().all(|(_,y)|y==output){return Ok(Some(constant((**output).clone()))); }
    if let Some(fields)=output.as_object(){
        if rows.iter().any(|(_,row)|row.as_object().is_none_or(|m|m.keys().ne(fields.keys()))){return Ok(None);}
        let mut result=Map::new();
        for key in fields.keys(){
            let children=rows.iter().map(|(x,y)|(x.clone(),&y[key])).collect::<Vec<_>>();
            let Some(expr)=abstraction(&children,b,depth+1)?else{return Ok(None);};
            result.insert(key.clone(),expr);
        }
        return Ok(Some(json!({"op":"record","fields":result})));
    }
    if let Some(items)=output.as_array(){
        if rows.iter().any(|(_,y)|y.as_array().is_none_or(|a|a.len()!=items.len())){return Ok(None);}
        let mut result=Vec::new();
        for index in 0..items.len(){
            let children=rows.iter().map(|(x,y)|(x.clone(),&y[index])).collect::<Vec<_>>();
            let Some(expr)=abstraction(&children,b,depth+1)?else{return Ok(None);};result.push(expr);
        }
        return Ok(Some(json!({"op":"array","items":result})));
    }
    Ok(None)
}
fn compile(chain:&Chain,fields:&[Field<'_>],expression:Value)->Value{
    let mut body=json!({"op":"array","items":[expression]});
    for index in (0..chain.len()).rev(){
        let row=row_name(index);let acc=format!("pathResult{index}");
        let mut collection=input(fields[chain.field(index)].path);
        if index>0{
            let link=chain.links[index-1];
            let left=&fields[chain.field(link.parent)].row_ports[link.parent_port];
            let right=&fields[link.field].row_ports[link.port];
            collection=json!({"op":"filter","value":collection,"itemName":row,
                "body":{"op":"compare","operator":"eq","args":[variable_path(&row_name(link.parent),left.path),
                    variable_path(&row,right.path)]}});
        }
        body=json!({"op":"fold","value":collection,"itemName":row,"accumulatorName":acc,
            "initial":constant(json!([])),"body":{"op":"concat","args":[variable_path(&acc,""),body]}});
    }
    body
}
fn topology(chain:&Chain,fields:&[Field<'_>])->Value{
    json!({"root":fields[chain.first].path,"joins":chain.links.iter().map(|link|json!({
        "parent":link.parent,"parentPort":fields[chain.field(link.parent)].row_ports[link.parent_port].path,
        "field":fields[link.field].path,"port":fields[link.field].row_ports[link.port].path
    })).collect::<Vec<_>>()})
}

// Connected conjunctive query search includes branches from ANY previous
// tuple member, not only a fixed chain of three fields. Disconnected
// Cartesian products are deliberately not inferred from incidental IDs.
pub(super) fn discover(out:&Field<'_>,fields:&[Field<'_>],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<(Vec<Value>,Value)>{
    let mut terms=Vec::new();let mut witnesses=Vec::new();
    if out.kind!="array"||out.temporal.is_some(){return Ok((terms,json!({"attempts":0,"applicable":false}))); }
    let collections=fields.iter().enumerate().filter(|(_,f)|f.kind=="array"&&!f.row_ports.is_empty())
        .map(|(i,_)|i).collect::<Vec<_>>();
    if collections.is_empty(){return Ok((terms,json!({"attempts":0,"applicable":false}))); }
    let default=Scope{depth:4.min((b.limits.depth as usize).saturating_sub(8)/4),attempts:384,rows:MAX_PAIRED_ROWS,terms:12};
    let scope=out.graph_search.unwrap_or(default);
    if scope.depth<3{return Ok((terms,json!({"attempts":0,"applicable":false,"depthBound":scope.depth}))); }
    let scope=scope.checked(b)?;
    let mut frontier=std::collections::VecDeque::new();
    for index in &collections{frontier.push_back(Chain{first:*index,links:Vec::new()});}
    let mut attempted=0usize;let mut capped=false;let mut row_capped=0usize;
    while let Some(chain)=frontier.pop_front(){
        b.check()?;
        if attempted>=scope.attempts||terms.len()>=scope.terms{capped=true;break;}
        let mut aligned=Vec::new();let mut viable=true;let mut matched=true;let mut any=false;
        if chain.len()>=3{
            attempted+=1;b.branch()?;
            for sample in samples.iter().filter(|s|!s.selection){
                let target=typed(sample.output,out)?.as_array().ok_or("E_TYPE: observed graph output")?;
                let Some(tuples)=tuples(&chain,fields,sample,scope.rows,b)?else{row_capped+=1;viable=false;matched=false;break;};
                any|=!tuples.is_empty();
                if tuples.len()!=target.len(){matched=false;continue;}
                if aligned.len().saturating_add(tuples.len())>scope.rows{row_capped+=1;matched=false;continue;}
                aligned.extend(tuples.into_iter().zip(target.iter()));
            }
            if matched&&!aligned.is_empty(){
                if let Some(body)=abstraction(&aligned,b,0)?{
                    let expr=compile(&chain,fields,body);
                    if !terms.contains(&expr){
                        witnesses.push(json!({"topology":topology(&chain,fields),"bodyDigest":operative::digest("induced-connected-query",&expr)?,
                            "fitRows":aligned.len(),"selectionUsedToConstruct":false}));
                        terms.push(expr);
                    }
                }
            }
            if !viable||!any{continue;}
        }
        if chain.len()>=scope.depth{continue;}
        // Bound live queued shapes as well as evaluated shapes. The signed
        // measurement scope can enlarge the search; a cap is explicit.
        for parent in 0..chain.len(){
            for (p,left) in fields[chain.field(parent)].row_ports.iter().enumerate(){
                for field in &collections{
                    for(q,right)in fields[*field].row_ports.iter().enumerate(){
                        b.charge(1,0)?;
                        if !compatible_ports(left,right){continue;}
                        if frontier.len()>=scope.attempts{capped=true;break;}
                        let mut next=chain.clone();next.links.push(Link{parent,parent_port:p,field:*field,port:q});
                        frontier.push_back(next);
                    }
                }
            }
        }
    }
    Ok((terms,json!({"applicable":true,"attempts":attempted,"frontierCapped":capped||row_capped>0,
        "rowCapped":row_capped,"maximumRelations":scope.depth,"maximumAttempts":scope.attempts,
        "remainingQueued":frontier.len(),"topologies":witnesses,"boundedCoverageOnly":true})))
}

// A distinct, general transitive relation hypothesis. The emitted
// program expands reachability until a data-dependent bound (edge count)
// has been visited. It is not a hard-coded number of hops or a stored
// closure. Canonical unique retains exactly one copy of each endpoint pair.
pub(super) fn closure_terms(out:&Field<'_>,fields:&[Field<'_>],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<Vec<Value>>{
    if out.kind!="array"||out.temporal.is_some()||out.row_ports.len()<2{return Ok(Vec::new());}
    let mut results=Vec::new();
    for field in fields.iter().filter(|f|f.kind=="array"&&f.row_ports.len()>=2){
        for left in &field.row_ports{for right in &field.row_ports{
            if left.path==right.path||!compatible_ports(left,right){continue;}
            for start in &out.row_ports{for end in &out.row_ports{
                if start.path==end.path||!compatible_ports(start,left)||!compatible_ports(end,right){continue;}
                b.branch()?;
                // Infer an actual endpoint output record; do not strip extra
                // fields or pretend a nested/annotated relation is this pair.
                let Some(a)=start.path.strip_prefix('/').filter(|v|!v.is_empty()&&!v.contains('/')&&!v.contains('~'))else{continue;};
                let Some(z)=end.path.strip_prefix('/').filter(|v|!v.is_empty()&&!v.contains('/')&&!v.contains('~'))else{continue;};
                if samples.iter().filter(|s|!s.selection).any(|s|s.output.pointer(out.path).and_then(Value::as_array)
                    .is_none_or(|rows|rows.iter().any(|row|row.as_object().is_none_or(|m|m.len()!=2||!m.contains_key(a)||!m.contains_key(z))))){continue;}
                let edge_pair=|from:Value,to:Value|json!({"op":"record","fields":{(a):from,(z):to}});
                let initial=json!({"op":"unique","value":{"op":"map","value":input(field.path),"itemName":"reachEdge",
                    "body":edge_pair(variable_path("reachEdge",left.path),variable_path("reachEdge",right.path))}});
                let next=json!({"op":"fold","value":variable_path("reachSet",""),"itemName":"reachPair","accumulatorName":"reachAdded",
                    "initial":constant(json!([])),"body":{"op":"concat","args":[variable_path("reachAdded",""),
                        {"op":"map","itemName":"reachEdge","value":{"op":"filter","value":input(field.path),"itemName":"reachEdge",
                            "body":{"op":"compare","operator":"eq","args":[variable_path("reachPair",end.path),variable_path("reachEdge",left.path)]}},
                            "body":edge_pair(variable_path("reachPair",start.path),variable_path("reachEdge",right.path))}]}});
                let expr=json!({"op":"fold","value":input(field.path),"itemName":"reachIteration","accumulatorName":"reachSet",
                    "initial":initial,"body":{"op":"unique","value":{"op":"concat","args":[variable_path("reachSet",""),next]}}});
                // Fit qualification avoids executing every irrelevant closure
                // on the held-out set. Runtime fuel and memory remain bounded.
                let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":expr});
                let mut valid=true;
                for sample in samples.iter().filter(|s|!s.selection){
                    let cap=b.limits.memory_bytes/4;
                    let actual=b.with_memory_cap(cap,|budget|super::super::execute(&program,sample.input,budget,&mut |_,_,_,_|Err("E_EFFECT: graph closure is pure".into())))?;
                    if &actual!=typed(sample.output,out)?{valid=false;break;}
                }
                if valid&&!results.contains(&expr){results.push(expr);}
                if results.len()>=8{return Ok(results);}
            }}
        }}
    }
    Ok(results)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn connected_three_way_role_query_generalizes_to_new_rows()->Result<()>{
        let decl=json!([
            {"path":"/nodes","kind":"array","semanticType":"nodes","unit":"1","rowPorts":[{"path":"/id","kind":"string","semanticType":"node","unit":"1"}]},
            {"path":"/links","kind":"array","semanticType":"links","unit":"1","rowPorts":[{"path":"/from","kind":"string","semanticType":"node","unit":"1"},{"path":"/to","kind":"string","semanticType":"target","unit":"1"}]},
            {"path":"/targets","kind":"array","semanticType":"targets","unit":"1","rowPorts":[{"path":"/id","kind":"string","semanticType":"target","unit":"1"}]}
        ]);
        let output=json!([{"path":"/result","kind":"array","semanticType":"labeled-links","unit":"1","graphSearch":{"maximumRelations":3,"maximumAttempts":384,"maximumAlignedRows":128,"maximumTerms":8}}]);
        let ins=fields(&decl,false)?;let outs=fields(&output,true)?;
        let examples=(0..4).map(|i|{
            let a=format!("a{i}");let z=format!("z{i}");let label=format!("label{i}");let name=format!("name{i}");
            (json!({"nodes":[{"id":a,"label":label}],"links":[{"from":a,"to":z}],"targets":[{"id":z,"name":name}]}),
             json!({"result":[{"label":label,"name":name}]}))
        }).collect::<Vec<_>>();
        let names=["fit-a","fit-b","fit-c","held-out"];
        let samples=examples.iter().enumerate().map(|(i,(x,y))|Sample{input:x,output:y,selection:i==3,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:50_000_000,memory_bytes:128<<20,depth:96,..Default::default()},&cancel);
        let (terms,witness)=discover(&outs[0],&ins,&samples,&mut b)?;
        assert!(!terms.is_empty());assert!(witness["attempts"].as_u64().unwrap_or(0)>0);
        let new=json!({"nodes":[{"id":"u","label":"U"},{"id":"v","label":"V"}],
            "links":[{"from":"u","to":"w"},{"from":"v","to":"x"},{"from":"u","to":"x"}],
            "targets":[{"id":"x","name":"X"},{"id":"w","name":"W"}]});
        let expected=json!([{"label":"U","name":"W"},{"label":"U","name":"X"},{"label":"V","name":"X"}]);
        let mut found=false;
        for expr in terms{let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":expr});
            let actual=super::super::super::execute(&program,&new,&mut b,&mut |_,_,_,_|Err("E_EFFECT".into()))?;
            found|=actual==expected;}
        assert!(found);Ok(())
    }
}
