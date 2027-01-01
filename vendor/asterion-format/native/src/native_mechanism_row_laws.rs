//! Discover native cross-representation row laws from observed typed ports.
//! The fit frontier establishes key correspondence and continuous equations;
//! whole held-out collections subsequently falsify each portable AST.
//! Nothing here embeds an output row from a selection work.
use super::*;

#[derive(Clone,Debug)]
pub(super) struct Scope{pub(super) pairs:usize,pub(super) rows:usize,terms:usize,candidates:usize}
impl Scope{
    pub(super) fn from_declaration(v:&Value,output:bool,kind:&str)->Result<Option<Self>>{
        let Some(s)=v.get("rowLawSearch")else{return Ok(None);};
        if !output||kind!="array"||s.as_object().is_none_or(|m|m.len()!=4){
            return Err("E_TYPE: row law search requires a typed output collection and four explicit resource bounds".into());
        }
        let count=|name:&str,cap:usize|->Result<usize>{Ok(usize::try_from(s[name].as_u64().filter(|n|*n>0&&*n<=cap as u64)
            .ok_or("E_RESOURCE: bounded row law search scope")?)?)};
        Ok(Some(Self{pairs:count("maximumAlignments",4096)?,rows:count("maximumAlignedRows",MAX_PAIRED_ROWS)?,
            terms:count("maximumTerms",MAX_CANDIDATES)?,candidates:count("maximumCandidates",128)?}))
    }
}
fn exact_key<'a>(row:&'a Value,p:&RowPort<'_>)->Result<&'a Value>{port_value(row,p)}
fn key_compatible(a:&RowPort<'_>,z:&RowPort<'_>)->bool{
    compatible_ports(a,z)&&matches!(a.kind,"string"|"integer")
}
fn numeric_port(p:&RowPort<'_>)->bool{matches!(p.kind,"number"|"integer")}
fn array_expr(field:&Field<'_>)->Value{input(field.path)}
fn query_row(name:&str,path:&str)->Value{variable_path(name,path)}
fn align<'a>(left:&Field<'_>,right:Option<&Field<'_>>,a:&RowPort<'_>,z:Option<&RowPort<'_>>,key:&RowPort<'_>,
    out:&Field<'_>,samples:&[Sample<'a>],scope:&Scope,b:&mut Budget<'_>)->Result<Option<Vec<AlignedRow<'a>>>>{
    let mut result=Vec::new();
    for sample in samples.iter().filter(|s|!s.selection){
        b.branch()?;
        let ls=typed(sample.input,left)?.as_array().ok_or("E_TYPE: actual left observed collection")?;
        let ys=typed(sample.output,out)?.as_array().ok_or("E_TYPE: actual output collection")?;
        if ls.len()>scope.rows||ys.len()>scope.rows||result.len().saturating_add(ys.len())>scope.rows{return Ok(None);}
        let mut i=0usize;
        if let (Some(right),Some(z))=(right,z){
            let rs=typed(sample.input,right)?.as_array().ok_or("E_TYPE: actual right observed collection")?;
            if rs.len()>scope.rows{return Ok(None);}
            b.charge((ls.len()as u64).checked_mul(rs.len()as u64).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: row correspondence work")?,0)?;
            for l in ls{
                let x=exact_key(l,a)?;
                for r in rs{
                    if exact_key(r,z)?!=x{continue;}
                    let Some(y)=ys.get(i)else{return Ok(None);};
                    if exact_key(y,key)?!=x{return Ok(None);}
                    result.push((l,Some(r),y));i+=1;
                }
            }
        }else{
            b.charge(ls.len()as u64+1,0)?;
            for l in ls{
                let Some(y)=ys.get(i)else{return Ok(None);};
                if exact_key(y,key)?!=exact_key(l,a)?{return Ok(None);}
                result.push((l,None,y));i+=1;
            }
        }
        if i!=ys.len(){return Ok(None);}
    }
    if result.len()<3{return Ok(None);}
    Ok(Some(result))
}
fn fits<'a>(pairs:&[AlignedRow<'a>],left:&Field<'_>,right:Option<&Field<'_>>,out:&RowPort<'_>,scope:&Scope,
    b:&mut Budget<'_>)->Result<Vec<Value>>{
    // body_candidates already descends to the declared numeric port's
    // actual value. Looking up its original absolute row pointer again
    // in the scalar leaf rejects every nested measured output coordinate.
    // Preserve the port's unit/tolerance and validate the leaf's type.
    let target=pairs.iter().map(|(_,_,v)|numeric(v)).collect::<Result<Vec<_>>>()?;
    let dummy=pairs.iter().map(|(x,_,y)|Sample{input:*x,output:*y,selection:false,id:"fit-row",root:"fit-only"}).collect::<Vec<_>>();
    let mut measured=Vec::new();
    for (field,which,name) in [(Some(left),0,"measuredRow"),(right,1,"joinedRow")]{
        let Some(field)=field else{continue;};
        for p in field.row_ports.iter().filter(|p|numeric_port(p)){
            b.branch()?;
            let values=pairs.iter().map(|(l,r,_)|numeric(port_value(if which==0{*l}else{r.ok_or("E_EVIDENCE: missing measured join row")?},p)?)).collect::<Result<Vec<_>>>()?;
            b.charge(values.len()as u64,0)?;
            measured.push(MeasuredNumeric{expr:query_row(name,p.path),values,unit:p.unit.clone()});
        }
    }
    // Existing dimensional and joint search, not a second numeric engine.
    let (base,factors,_)=measured_terms(&measured,out.unit,&dummy,b)?;
    // Preserve affine laws over the directly measured ports before greedy
    // search over dimensional products/quotients. A coincidentally stronger
    // nonlinear correlation may otherwise prevent an ordinary two-port
    // relation from ever reaching independent whole-collection replay.
    // These are fit-only alternatives, not selected using held observations.
    let mut direct=Vec::new();
    for feature in &measured{
        b.branch()?;
        if let Some(scale)=dimensional_conversion(&feature.unit,None,out.unit)?{
            b.charge(feature.values.len()as u64,0)?;
            direct.push((scaled_expression(feature.expr.clone(),scale),feature.values.iter().map(|x|x*scale).collect()));
        }
    }
    let tolerance=out.tolerance.unwrap_or(0.0);
    let mut direct_laws=joint_affine(&target,&dummy,&direct,b)?;
    direct_laws.sort_by(order);
    let (mut beam,_)=numeric_frontier(&target,&dummy,&base,&factors,scope.terms,b)?;
    let joint=joint_affine(&target,&dummy,&base,b)?;
    for c in joint{if !beam.iter().any(|old|old.expr==c.expr){beam.push(c);}}
    beam.sort_by(order);
    let mut result=Vec::new();
    for c in direct_laws.into_iter().chain(beam){
        if c.fit<=tolerance&&c.values.iter().all(|v|v.is_finite()){
            // A real numeric port declared as an integer is copied exactly
            // by the structural branch; no floating output coercion.
            if !result.contains(&c.expr){result.push(c.expr);}
            if result.len()>=scope.candidates.min(8){break;}
        }
    }
    Ok(result)
}
// Infer output record structure without allowing an undeclared numeric
// transformation. A numeric port has an explicitly measured unit and
// tolerance. Other members must generalize by exact projection, recursive
// structure or invariance. The alternatives are capped before selection.
fn body_candidates<'a>(pairs:&[AlignedRow<'a>],left:&Field<'_>,right:Option<&Field<'_>>,out:&Field<'_>,
    scope:&Scope,path:&str,b:&mut Budget<'_>,depth:u32)->Result<Vec<Value>>{
    b.branch()?;
    if depth>b.limits.depth.min(12)||pairs.is_empty(){return Ok(Vec::new());}
    if let Some(port)=out.row_ports.iter().find(|p|p.path==path&&p.kind=="number"){
        return fits(pairs,left,right,port,scope,b);
    }
    // If a numeric descendant exists, don't bypass its typed search by
    // accepting a whole literal or copying a coincidentally equal object.
    if !out.row_ports.iter().any(|p|p.kind=="number"&&p.path.strip_prefix(path).is_some_and(|tail|tail.starts_with('/'))){
        return Ok(row_abstraction(pairs,b,depth)?.into_iter().collect());
    }
    let first=pairs[0].2;
    let mut partial=vec![Value::Object(Map::new())];
    if let Some(fields)=first.as_object(){
        if pairs.iter().any(|(_,_,v)|v.as_object().is_none_or(|m|m.keys().ne(fields.keys()))){return Ok(Vec::new());}
        for key in fields.keys(){
            let children=pairs.iter().map(|(l,r,v)|(*l,*r,&v[key])).collect::<Vec<_>>();
            let alternatives=body_candidates(&children,left,right,out,scope,&format!("{path}/{}",escape(key)),b,depth+1)?;
            let mut next=Vec::new();
            for record in &partial{for expr in &alternatives{
                b.branch()?;let mut record=record.clone();record[key]=expr.clone();next.push(record);
                if next.len()>=scope.candidates{break;}
            }if next.len()>=scope.candidates{break;}}
            if next.is_empty(){return Ok(next);}
            partial=next;
        }
        return Ok(partial.into_iter().map(|fields|json!({"op":"record","fields":fields})).collect());
    }
    if let Some(items)=first.as_array(){
        if pairs.iter().any(|(_,_,v)|v.as_array().is_none_or(|a|a.len()!=items.len())){return Ok(Vec::new());}
        let mut partial=vec![Vec::<Value>::new()];
        for i in 0..items.len(){
            let children=pairs.iter().map(|(l,r,v)|(*l,*r,&v[i])).collect::<Vec<_>>();
            let alternatives=body_candidates(&children,left,right,out,scope,&format!("{path}/{i}"),b,depth+1)?;
            let mut next=Vec::new();
            for row in &partial{for expr in &alternatives{
                b.branch()?;let mut row=row.clone();row.push(expr.clone());next.push(row);
                if next.len()>=scope.candidates{break;}
            }if next.len()>=scope.candidates{break;}}
            if next.is_empty(){return Ok(Vec::new());}
            partial=next;
        }
        return Ok(partial.into_iter().map(|items|json!({"op":"array","items":items})).collect());
    }
    Ok(Vec::new())
}
fn make_term(left:&Field<'_>,right:Option<&Field<'_>>,a:&RowPort<'_>,z:Option<&RowPort<'_>>,body:Value)->Value{
    if let (Some(right),Some(z))=(right,z){
        let selected=json!({"op":"filter","value":array_expr(right),"itemName":"joinedRow",
            "body":{"op":"compare","operator":"eq","args":[query_row("measuredRow",a.path),query_row("joinedRow",z.path)]}});
        let mapped=json!({"op":"map","value":selected,"itemName":"joinedRow","body":body});
        json!({"op":"fold","value":array_expr(left),"itemName":"measuredRow","accumulatorName":"joinedResult",
            "initial":constant(json!([])),"body":{"op":"concat","args":[query_row("joinedResult",""),mapped]}})
    }else{
        json!({"op":"map","value":array_expr(left),"itemName":"measuredRow","body":body})
    }
}
pub(super) fn discover(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<(Vec<Value>,Value)>{
    let Some(scope)=&out.row_laws else{return Ok((Vec::new(),Value::Null));};
    let mut terms=Vec::new();let mut attempted=0usize;let mut retained=0u64;let mut fitted=0usize;let mut cross=0usize;
    let cap=b.limits.memory_bytes/8;
    // Search on actual declared semantic keys, including cross-modality
    // arrays with different row shapes. The output key must be observed.
    'search:for key in out.row_ports.iter().filter(|p|matches!(p.kind,"string"|"integer")){
        for left in ins.iter().filter(|f|f.kind=="array"){
            for a in left.row_ports.iter().filter(|p|key_compatible(p,key)){
                for right in std::iter::once(None).chain(ins.iter().filter(|f|f.kind=="array").map(Some)){
                    let ports:Vec<Option<&RowPort<'_>>>=match right{
                        None=>vec![None],
                        Some(r)=>r.row_ports.iter().filter(|p|key_compatible(p,a)).map(Some).collect(),
                    };
                    for z in ports{
                        b.check()?;
                        if attempted>=scope.pairs||terms.len()>=scope.candidates{break 'search;}
                        if right.is_some_and(|r|r.path==left.path)&&z.is_some_and(|p|p.path==a.path){continue;}
                        attempted+=1;b.branch()?;
                        let Some(pairs)=align(left,right,a,z,key,out,samples,scope,b)?else{continue;};
                        let alternatives=body_candidates(&pairs,left,right,out,scope,"",b,0)?;
                        if !alternatives.is_empty(){fitted+=1;if right.is_some_and(|r|r.path!=left.path){cross+=1;}}
                        for body in alternatives{
                            let expr=make_term(left,right,a,z,body);
                            if terms.contains(&expr){continue;}
                            let extent=value_bytes(&expr,cap,0)?;
                            retained=retained.checked_add(extent).filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: bounded row law frontier")?;
                            b.charge(extent.div_ceil(16)+1,0)?;
                            terms.push(expr);
                            if terms.len()>=scope.candidates{break 'search;}
                        }
                    }
                }
            }
        }
    }
    Ok((terms,json!({"schema":"asterion.native-keyed-row-law-search/1","alignmentAttempts":attempted,
        "fitSupportedAlignments":fitted,"crossRepresentationAlignments":cross,"retainedBytes":retained,
        "frontierCapped":attempted>=scope.pairs,"maximumAlignedRows":scope.rows,"selectionUsedForFit":false,"independentAcceptance":false})))
}
// All non-numeric leaves and structural cardinality remain exact. Tolerance
// is attached only to a declared numeric output port, never the entire row.
fn match_row(a:&Value,z:&Value,path:&str,ports:&[RowPort<'_>],scale:f64,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;if depth>b.limits.depth.min(48){return Err("E_LIMIT: measured row comparison depth".into());}
    if let Some(p)=ports.iter().find(|p|p.path==path&&p.kind=="number"){
        let expected=numeric(a)?;
        let Ok(actual)=numeric(z)else{return Ok(false);};
        let residual=(expected-actual).abs();
        return Ok(residual.is_finite()&&residual<=p.tolerance.unwrap_or(0.0)*scale);
    }
    if !ports.iter().any(|p|p.kind=="number"&&p.path.strip_prefix(path).is_some_and(|s|s.starts_with('/'))){return Ok(a==z);}
    match(a,z){
        (Value::Object(a),Value::Object(z))if a.keys().eq(z.keys())=>{
            for(k,v)in a{if !match_row(v,&z[k],&format!("{path}/{}",escape(k)),ports,scale,b,depth+1)?{return Ok(false);}}
            Ok(true)
        },
        (Value::Array(a),Value::Array(z))if a.len()==z.len()=>{
            for(i,(v,w))in a.iter().zip(z).enumerate(){if !match_row(v,w,&format!("{path}/{i}"),ports,scale,b,depth+1)?{return Ok(false);}}
            Ok(true)
        },_=>Ok(false)
    }
}
pub(super) fn matches(out:&Field<'_>,a:&Value,z:&Value,scale:f64,b:&mut Budget<'_>)->Result<bool>{
    let(Some(a),Some(z))=(a.as_array(),z.as_array())else{return Ok(false);};
    if a.len()!=z.len(){return Ok(false);}
    for (v,w) in a.iter().zip(z){if !match_row(v,w,"",&out.row_ports,scale,b,0)?{return Ok(false);}}
    Ok(true)
}

#[cfg(test)]
mod future_keyed_row_law_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn separate_visual_and_motion_rows_fit_jointly_and_replay_unseen_keys_and_cardinalities()->Result<()>{
        let input_scope=json!([
            {"path":"/image","kind":"array","semanticType":"visual-observations","unit":"1","rowPorts":[
                {"path":"/region","kind":"string","semanticType":"semantic-region-id","unit":"1"},
                {"path":"/extent","kind":"number","semanticType":"observed-extent","unit":"1"}]},
            {"path":"/motion","kind":"array","semanticType":"motion-observations","unit":"1","rowPorts":[
                {"path":"/subject","kind":"string","semanticType":"semantic-region-id","unit":"1"},
                {"path":"/amplitude","kind":"number","semanticType":"observed-motion","unit":"1"}]}
        ]);
        let output_scope=json!([{"path":"/coupled","kind":"array","semanticType":"coupled-observations","unit":"1",
            "rowPorts":[{"path":"/id","kind":"string","semanticType":"semantic-region-id","unit":"1"},
                {"path":"/value","kind":"number","semanticType":"coupled-response","unit":"1","tolerance":1e-8}],
            "rowLawSearch":{"maximumAlignments":16,"maximumAlignedRows":128,"maximumTerms":96,"maximumCandidates":16}}]);
        let ins=fields(&input_scope,false)?;let outs=fields(&output_scope,true)?;
        let pairs=[
            json!({"image":[{"region":"a","extent":1.0},{"region":"b","extent":2.0}],"motion":[{"subject":"b","amplitude":4.0},{"subject":"a","amplitude":3.0}]}),
            json!({"image":[{"region":"c","extent":5.0}],"motion":[{"subject":"c","amplitude":1.0}]}),
            json!({"image":[{"region":"d","extent":3.0},{"region":"e","extent":6.0}],"motion":[{"subject":"e","amplitude":8.0},{"subject":"d","amplitude":1.0}]}),
            json!({"image":[{"region":"f","extent":10.0},{"region":"g","extent":2.0},{"region":"h","extent":4.0}],"motion":[{"subject":"h","amplitude":7.0},{"subject":"f","amplitude":9.0},{"subject":"g","amplitude":6.0},{"subject":"extra","amplitude":3.0}]}),
            json!({"image":[{"region":"new","extent":7.0}],"motion":[{"subject":"new","amplitude":5.0}]})
        ];
        let values=[
            json!({"coupled":[{"id":"a","value":7.0},{"id":"b","value":10.0}]}),
            json!({"coupled":[{"id":"c","value":7.0}]}),
            json!({"coupled":[{"id":"d","value":5.0},{"id":"e","value":22.0}]}),
            json!({"coupled":[{"id":"f","value":28.0},{"id":"g","value":14.0},{"id":"h","value":18.0}]}),
            json!({"coupled":[{"id":"new","value":17.0}]})
        ];
        let names=["fit-a","fit-b","fit-c","selection-a","selection-b"];
        let samples=(0..5).map(|i|Sample{input:&pairs[i],output:&values[i],selection:i>=3,id:names[i],root:names[i]}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:80_000_000,memory_bytes:96<<20,..Default::default()},&cancel);
        let (body,witness,variable)=structural_law(&outs[0],&ins,&samples,&mut budget)?;
        assert!(variable);assert!(witness["keyedRowLawSearch"]["crossRepresentationAlignments"].as_u64().unwrap_or(0)>0);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body});
        let actual=super::super::super::execute(&program,&pairs[3],&mut budget,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert!(matches(&outs[0],&values[3]["coupled"],&actual,1.0,&mut budget)?);
        let mut corrupted=actual.clone();corrupted[0]["id"]=json!("not-the-measured-region");
        assert!(!matches(&outs[0],&values[3]["coupled"],&corrupted,1.0,&mut budget)?);
        Ok(())
    }
}
