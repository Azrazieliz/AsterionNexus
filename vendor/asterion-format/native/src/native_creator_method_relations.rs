//! Construct joint exact integer assignments for authored comparison
//! networks. Relative constraints are not independent thresholds; solve
//! signed difference constraints and report actual positive cycles.
use super::*;
type Address=(String,String);
#[derive(Clone)]
struct Relation{left:Address,right:Address,op:String,unit:Option<String>,rule:String,span:Value}
fn address(v:&Value)->Option<Address>{let side=v["from"].as_str().filter(|v|matches!(*v,"native"|"case"))?;
    Some((side.into(),v["path"].as_str().filter(|v|v.starts_with('/'))?.into()))}
fn relations(condition:&Value,rule:&Value,out:&mut Vec<Relation>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(1,c)?;
    if let Some(children)=condition["all"].as_array(){
        for child in children{relations(child,rule,out,b,c)?}return Ok(())
    }
    let Some(row)=condition.get("compare")else{return Ok(())};
    if row.get("type").is_some()&&row["type"]!="integer"{return Ok(())}
    let(Some(left),Some(right),Some(op),Some(id))=(address(&row["left"]),address(&row["right"]),row["op"].as_str().filter(|s|matches!(*s,"lt"|"le"|"eq"|"gt"|"ge")),rule["id"].as_str())else{return Ok(())};
    b.reserve((left.0.len()+left.1.len()+right.0.len()+right.1.len()+id.len())as u64+512)?;
    out.push(Relation{left,right,op:op.into(),unit:row["unit"].as_str().map(str::to_owned),rule:id.into(),span:rule["span"].clone()});
    Ok(())
}
#[derive(Clone)]
struct Edge{from:usize,to:usize,delta:i128,rule:Option<String>}
struct Graph{edges:Vec<Edge>,n:usize}
impl Graph{
    fn edge(&mut self,from:usize,to:usize,delta:i128,rule:Option<&str>,b:&mut Budget)->Result<()>{
        b.reserve(rule.map_or(0,|s|s.len())as u64+128)?;
        self.edges.push(Edge{from,to,delta,rule:rule.map(str::to_owned)});Ok(())
    }
    fn solve(&self,b:&mut Budget,c:&AtomicBool)->Result<std::result::Result<Vec<i128>,Vec<String>>>{
        let mut distances=vec![0i128;self.n];let mut previous=vec![None;self.n];
        for turn in 0..self.n{
            let mut last=None;
            for(i,e)in self.edges.iter().enumerate(){
                b.charge(1,c)?;
                let value=distances[e.from].checked_add(e.delta).ok_or("E_LIMIT: exact relational witness extent")?;
                if value>distances[e.to]{distances[e.to]=value;previous[e.to]=Some(i);last=Some(e.to);}
            }
            let Some(mut at)=last else{return Ok(Ok(distances))};
            if turn+1==self.n{
                for _ in 0..self.n{
                    b.charge(1,c)?;let idx=previous[at].ok_or("E_INTEGRITY: relational witness predecessor")?;
                    at=self.edges[idx].from;
                }
                let start=at;let mut rules=BTreeSet::new();let mut sum=0i128;
                loop{
                    b.charge(1,c)?;let idx=previous[at].ok_or("E_INTEGRITY: exact relational cycle")?;
                    let e=&self.edges[idx];sum=sum.checked_add(e.delta).ok_or("E_LIMIT: relational cycle extent")?;
                    if let Some(rule)=&e.rule{rules.insert(rule.clone());}
                    at=e.from;if at==start{break}
                }
                if sum<=0||rules.is_empty(){return Err("E_INTEGRITY: relational positive cycle proof invalid".into())}
                return Ok(Err(rules.into_iter().collect()))
            }
        }Ok(Ok(distances))
    }
}
pub(super) struct ResultSet{pub assignments:BTreeMap<Address,Value>,pub exercised:BTreeMap<Address,Value>,pub failures:Vec<Value>,pub covered:BTreeSet<Address>}
pub(super) fn construct(rules:&[Value],groups:&Groups,b:&mut Budget,c:&AtomicBool)->Result<ResultSet>{
    let mut all=Vec::new();let mut adjacent=BTreeMap::<Address,BTreeSet<Address>>::new();let mut incident=BTreeMap::<Address,Vec<usize>>::new();
    for row in rules{
        if row["kind"]=="constraint"&&row.get("exceptions").is_none(){relations(&row["condition"],row,&mut all,b,c)?;}
    }
    for(i,row)in all.iter().enumerate(){
        b.charge(1,c)?;adjacent.entry(row.left.clone()).or_default().insert(row.right.clone());adjacent.entry(row.right.clone()).or_default().insert(row.left.clone());
        incident.entry(row.left.clone()).or_default().push(i);incident.entry(row.right.clone()).or_default().push(i);
    }
    let mut out=ResultSet{assignments:BTreeMap::new(),exercised:BTreeMap::new(),failures:vec![],covered:BTreeSet::new()};
    let mut visited=BTreeSet::new();
    for first in adjacent.keys(){
        if visited.contains(first){continue}
        let mut members=BTreeSet::new();let mut pending=vec![first.clone()];let mut ids=BTreeSet::new();
        while let Some(at)=pending.pop(){
            b.charge(1,c)?;if !members.insert(at.clone()){continue}
            visited.insert(at.clone());pending.extend(adjacent[&at].iter().filter(|a|!members.contains(*a)).cloned());
            ids.extend(incident[&at].iter().copied());
        }
        let selected=ids.iter().map(|i|&all[*i]).collect::<Vec<_>>();
        let mut units=BTreeMap::<Address,Option<String>>::new();let mut compatible=true;
        for row in &selected{
            for at in [&row.left,&row.right]{
                if units.get(at).is_some_and(|v|*v!=row.unit){compatible=false;}
                units.insert(at.clone(),row.unit.clone());
            }
        }
        // Do not reject unsupported mixed domains or conditional logic.
        // The old independent witness remains available for these groups.
        for at in &members{
            for bound in groups.get(at).into_iter().flatten(){
                match &bound.value{
                    Requirement::Scalar{value,op,unit} if value.as_i64().is_some()&&unit==&units[at]&&op!="ne"=>{},
                    _=>compatible=false
                }
            }
        }
        if !compatible{continue}
        let index=members.iter().enumerate().map(|(i,a)|(a.clone(),i+1)).collect::<BTreeMap<_,_>>();
        let mut g=Graph{edges:vec![],n:index.len()+1};
        for(at,&i)in &index{
            g.edge(0,i,i64::MIN as i128,None,b)?;g.edge(i,0,-(i64::MAX as i128),None,b)?;
            for bound in groups.get(at).into_iter().flatten(){
                let Requirement::Scalar{value,op,..}=&bound.value else{unreachable!()};
                let v=value.as_i64().unwrap()as i128;
                if matches!(op.as_str(),"eq"|"gt"|"ge"){g.edge(0,i,v+i128::from(op=="gt"),Some(&bound.rule),b)?;}
                if matches!(op.as_str(),"eq"|"lt"|"le"){g.edge(i,0,-v+i128::from(op=="lt"),Some(&bound.rule),b)?;}
            }
        }
        for row in &selected{
            let l=index[&row.left];let r=index[&row.right];
            if matches!(row.op.as_str(),"eq"|"lt"|"le"){g.edge(l,r,i128::from(row.op=="lt"),Some(&row.rule),b)?;}
            if matches!(row.op.as_str(),"eq"|"gt"|"ge"){g.edge(r,l,i128::from(row.op=="gt"),Some(&row.rule),b)?;}
        }
        out.covered.extend(members.iter().cloned());
        match g.solve(b,c)?{
            Ok(values)=>{
                for(at,&i)in &index{
                    let number=i64::try_from(values[i]-values[0]).map_err(|_|"E_INTEGRITY: witness exceeds signed integer state")?;
                    let value=if let Some(unit)=&units[at]{json!({"unit":unit,"value":number})}else{json!(number)};
                    out.assignments.insert(at.clone(),value);
                }
                // Construct a concrete inverted comparison for the real
                // evaluator. It need not be a second valid state.
                for row in &selected{
                    if row.left==row.right{continue}
                    let z=values[index[&row.right]]-values[0];
                    let bad=match row.op.as_str(){"lt"|"gt"=>Some(z),"le"=>z.checked_add(1),"ge"=>z.checked_sub(1),
                        "eq"=>z.checked_add(1).filter(|v|*v<=i64::MAX as i128).or_else(||z.checked_sub(1)),_=>None};
                    if let Some(value)=bad.and_then(|v|i64::try_from(v).ok()){
                        let value=if let Some(unit)=&units[&row.left]{json!({"unit":unit,"value":value})}else{json!(value)};
                        out.exercised.insert(row.left.clone(),value);break
                    }
                }
            }
            Err(rules)=>{
                let witness=rules.iter().map(|id|json!({"rules":[id]})).collect::<Vec<_>>();
                out.failures.push(json!({"proof":{"reason":"strict-integer-relational-positive-cycle","cycle":witness},
                    "requirements":selected.iter().map(|r|json!({"rule":r.rule,"sourceSpan":r.span,"left":r.left,"right":r.right,"op":r.op,"unit":r.unit})).collect::<Vec<_>>()}));
            }
        }
    }
    Ok(out)
}
