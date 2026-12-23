//! Admit a nonrepresentable world origin only when every original scene
//! vertex has an identical constant Jacobian column for that coordinate.
//! This is an exact translational symmetry of every actual finite pair,
//! not permission to move one face or change their oriented separation.
use super::*;

fn zero()->RationalGap{RationalGap::sparse([],BigInt::from(1u8))}
fn literal(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<RationalGap>>{
    if !(row.is_number()||row["op"]=="constant"){return Ok(None);}
    let value=real(if row.is_number(){row}else{&row["value"]})?;
    let mut result=RationalGap::sparse([(0,dyadic_scaled(value))],BigInt::from(1u8)<<1074usize);
    result.normalize(b,c)?;
    Ok(Some(result))
}
fn fixed_translation(e:&Value,axis:usize,limits:[usize;2],depth:usize,visited:&mut usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<RationalGap>>{
    let result=b.with_live_scope(|b|{
        *visited=visited.checked_add(1).ok_or("E_LIMIT: original translation expression nodes")?;
        if depth>limits[0]||*visited>limits[1]{return Err("E_LIMIT: original translation expression grant".into());}
        b.reserve(32768)?;b.charge(896,c)?;
        if e.is_number()||e["op"]=="constant"{return Ok(Some(zero()));}
        if e["op"]=="coordinate"{
            return Ok(Some(RationalGap::sparse([(0,BigInt::from(u8::from(size(&e["index"])?==axis)))],BigInt::from(1u8))));
        }
        let op=e["op"].as_str().ok_or("E_TYPE: actual translation position graph")?;
        let args=e["args"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual translation expression operands")?;
        let mut read=|row:&Value,b:&mut Budget|fixed_translation(row,axis,limits,depth+1,visited,b,c);
        let mut columns=Vec::new();b.reserve(bytes(args.len(),1024)?)?;columns.try_reserve_exact(args.len())?;
        for source in args{
            let Some(v)=read(source,b)?else{return Ok(None);};
            columns.push(v);
        }
        if columns.iter().all(|v|v.numerators[0].sign()==Sign::NoSign){return Ok(Some(zero()));}
        let mut out=zero();
        match op{
            "add"|"sub" if op=="add"||args.len()==2=>{
                for (i,column) in columns.into_iter().enumerate(){out.add(column,op=="sub"&&i==1,b,c)?;}
            },
            "neg" if args.len()==1=>out=RationalGap::sparse([(0,-columns[0].numerators[0].clone())],columns[0].denominator.clone()),
            "div" if args.len()==2&&columns[1].numerators[0].sign()==Sign::NoSign=>{
                let Some(scale)=literal(&args[1],b,c)?else{return Ok(None);};
                out=columns.remove(0);out.divide(scale,b,c)?;
            },
            "mul"=>{
                let mut nonzero=columns.iter().enumerate().filter(|(_,v)|v.numerators[0].sign()!=Sign::NoSign);
                let Some((index,_))=nonzero.next()else{return Ok(Some(zero()));};
                if nonzero.next().is_some(){return Ok(None);}
                out=columns.swap_remove(index);
                for (i,source) in args.iter().enumerate(){
                    if i==index{continue;}
                    let Some(scale)=literal(source,b,c)?else{return Ok(None);};
                    out.multiply(scale,1,b,c)?;
                }
            },
            _=>return Ok(None),
        }
        Ok(Some(out))
    })?;
    if let Some(value)=result.as_ref(){b.reserve(value.retained_bytes()?)?;}
    Ok(result)
}

pub(super) fn prove(geometry:&Value,index:usize,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|{
        let vertices=geometry["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: original translation scene vertices")?;
        let mut first:Option<[RationalGap;3]>=None;
        b.reserve(32768)?;
        for vertex in vertices{
            let coordinates=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original translation world axes")?;
            let mut column=std::array::from_fn(|_|zero());
            b.with_live_scope(|b|->Result<()>{
                for axis in 0..3{
                    b.charge(128,c)?;
                    let Some(value)=fixed_translation(&coordinates[axis],index,limits,0,&mut 0,b,c)?else{
                        return Err("E_UNIDENTIFIED: finite geometry is not a common rigid translation".into());
                    };
                    if let Some(origin)=&first{
                        let prior=&origin[axis];
                        if &prior.numerators[0]*&value.denominator!=&value.numerators[0]*&prior.denominator{
                            return Err("E_UNIDENTIFIED: actual finite vertices have different absolute translation columns".into());
                        }
                    }
                    column[axis]=value;
                }
                Ok(())
            })?;
            if first.is_none(){first=Some(column);}
        }
        let column=first.ok_or("E_INVARIANT: original complete translation column")?;
        Ok(Some(json!({"coordinate":index,"sameColumnForEveryOriginalVertex":true,"originalVertexCount":vertices.len(),
            "worldTranslationPerCoordinate":column.iter().map(|value|json!({
                "numerator":value.numerators[0].to_string(),"denominator":value.denominator.to_string()})).collect::<Vec<_>>()})))
    });
    let result=match result{
        Ok(value)=>value,
        Err(error) if matches!(error.to_string().as_str(),
            "E_UNIDENTIFIED: finite geometry is not a common rigid translation"|
            "E_UNIDENTIFIED: actual finite vertices have different absolute translation columns")=>None,
        Err(error)=>return Err(error),
    };
    if let Some(value)=result.as_ref(){let retained=super::super::super::held(value,b,c)?;b.reserve(retained)?;}
    Ok(result)
}

/// A surface's common world-origin column does not by itself prove a
/// user-authored material frame is invariant. Each original tangent world
/// axis must independently have zero affine coefficient of that origin.
pub(super) fn tangent_frame_invariant(law:&Value,index:usize,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.with_live_scope(|b|{
        let basis=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: original tangent basis for translation proof")?;
        for row in basis{
            let terms=row.as_array().filter(|v|v.len()==3).ok_or("E_BINDING: original tangent world axes for translation proof")?;
            for term in terms{
                let Some(v)=fixed_translation(term,index,limits,0,&mut 0,b,c)?else{return Ok(false);};
                if v.numerators[0].sign()!=Sign::NoSign{return Ok(false);}
            }
        }
        Ok(true)
    })
}

fn exact_vertices(program:&Value,geometry:&Value,q:&[f64],velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let state=expression::State{coordinates:q,velocity,time:None};
    let rows=geometry["vertices"].as_array().ok_or("E_BINDING: actual finite origin gauge vertices")?;
    for vertex in rows{
        let coordinates=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual finite origin gauge axes")?;
        for axis in coordinates{
            let result=b.with_live_scope(|b|{
                let (number,_)=expression::sparse(axis,state,program,b,c)?;
                super::prove_exact_impact_vertex(axis,q,None,number,program,b,c)
            });
            match result{
                Ok(())=>(),
                Err(error) if error.to_string()=="E_UNIDENTIFIED: rounded impact vertex differs from its original exact finite geometry"=>return Ok(false),
                Err(error)=>return Err(error),
            }
        }
    }
    Ok(true)
}
fn dyadic_grid(q:f64,discard:i32)->f64{
    if q==0.{return q;}
    let exp=libm::floor(libm::log2(q.abs())) as i32;
    let e=exp.saturating_sub(52).saturating_add(discard).clamp(-1074,1023);
    let bits=if e< -1022{1u64<<((e+1074) as u32)}else{((e+1023) as u64)<<52};
    let grid=f64::from_bits(bits);
    (q/grid).round()*grid
}

/// Snap only the certified gauge coordinates, checking that every actual
/// retained world vertex remains an exactly represented value. Nomination
/// never weakens the signed full-state position budget.
pub(super) fn choose(program:&Value,geometry:&Value,q:&mut[f64],nominal:&[f64],incoming:&[f64],gauge:&[usize],
    root:&[Range],key:&[Range],tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if gauge.is_empty(){return Ok(());}
    for discard in -1..=53{
        b.charge(64,c)?;
        let mut physical=Range::exact(0.);
        let mut corrected=Range::exact(0.);
        for &i in gauge{
            let v=if discard<0{nominal[i]}else{dyadic_grid(nominal[i],discard)};
            q[i]=v;
            if !v.is_finite(){physical=Range::interval(f64::NEG_INFINITY,f64::INFINITY);break;}
            let delta=|y:Range|{
                let dx=Range::exact(v).sub(y);
                if dx.defined{Range::exact(dx.low.abs().max(dx.high.abs()))}else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)}
            };
            physical=physical.add(delta(root[i]));
            corrected=corrected.add(delta(key[i]));
        }
        if physical.defined&&corrected.defined&&physical.high<=tolerance&&corrected.high<=tolerance&&
            exact_vertices(program,geometry,q,incoming,b,c)?{
            return Ok(());
        }
    }
    Err("E_UNIDENTIFIED: no exact common world-translation representative within signed source-state errors".into())
}
