//! Piecewise-affine deformation of native paint contours. Each mapped segment
//! remains an original-degree Bézier piece, not a sampled polyline.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

type P=[f64;2];
pub(super) type Map<'a>=dyn Fn(f64,P)->Result<P>+'a;
type PaintMap<'a>=dyn Fn(P,P,&mut Budget)->Result<P>+'a;
type SplitTimes<'a>=dyn Fn(Curve,&mut Budget,&AtomicBool)->Result<Vec<f64>>+'a;

pub(super) struct MaterialCuts<'a>{pub origin:P,pub gradient:P,pub knots:&'a [[f64;2]]}
impl MaterialCuts<'_>{
    fn coordinate(&self,[x,y]:P)->f64{
        (x-self.origin[0])*self.gradient[0]+(y-self.origin[1])*self.gradient[1]
    }
    fn interior(&self)->impl ExactSizeIterator<Item=f64>+'_{
        self.knots[1..self.knots.len()-1].iter().map(|k|k[0])
    }
}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_TYPE: finite editable path coordinate".into())}
fn point(v:&Value)->Result<P>{
    let a=v.as_array().filter(|p|p.len()==2).ok_or("E_TYPE: native Bézier coordinate pair")?;
    Ok([scalar(&a[0])?,scalar(&a[1])?])
}
fn mix(a:P,b:P,t:f64)->P{[a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t]}
#[derive(Clone,Copy)]
struct Curve{p:[P;4],degree:usize}
impl Curve{
    fn line(u:P,v:P)->Self{Self{p:[u,v,v,v],degree:1}}
    fn split(self,t:f64)->(Self,Self){
        let mut work=self.p;let mut left=self;let mut right=self;
        for pass in 1..=self.degree{
            for k in 0..=self.degree-pass{work[k]=mix(work[k],work[k+1],t);}
            left.p[pass]=work[0];right.p[self.degree-pass]=work[self.degree-pass];
        }
        (left,right)
    }
    fn eval(self,t:f64)->P{let (a,_)=self.split(t);a.p[self.degree]}
    fn extrema(self,chart:&dyn Fn(P)->f64)->([f64;4],usize){
        // Projecting the cubic onto the signed material axis preserves its
        // polynomial degree. Derivative roots expose every monotone segment.
        let q=self.p.map(chart);
        let a=q[1]-q[0];
        let mut critical=[0.,1.,1.,1.];let mut count=2;
        let mut insert=|u:f64|{if u>0.&&u<1.&&u.is_finite()&&count<4{critical[count]=u;count+=1;}};
        if self.degree==2{
            let b=q[2]-q[1];if a!=b{insert(a/(a-b));}
        }
        if self.degree==3{
            let b=q[2]-q[1];let d=q[3]-q[2];
            let quadratic=a-2.*b+d;let linear=2.*(b-a);
            if quadratic==0.{if linear!=0.{insert(-a/linear);}}else{
                let discriminant=linear*linear-4.*quadratic*a;
                if discriminant>=0.{
                    let root=discriminant.sqrt();let r=-0.5*(linear+root.copysign(linear));
                    if r==0.{insert(-linear/(2.*quadratic));}else{insert(r/quadratic);insert(a/r);}
                }
            }
        }
        critical[..count].sort_by(f64::total_cmp);(critical,count)
    }
    fn roots(self,chart:&dyn Fn(P)->f64,knots:impl ExactSizeIterator<Item=f64>,budget:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        budget.charge(16,c)?;
        let (critical,count)=self.extrema(chart);let cuts=&critical[..count];
        let n=knots.len().checked_mul(self.degree).ok_or("E_LIMIT: actual editable split extent")?;
        let extent=n.checked_mul(std::mem::size_of::<f64>()).ok_or("E_LIMIT: editable split times")?;
        budget.reserve(extent as u64)?;
        let mut times=Vec::new();times.try_reserve_exact(n)?;
        for knot in knots{
            for pair in cuts.windows(2){
                budget.charge(4,c)?;
                let (mut start,mut end)=(pair[0],pair[1]);
                let mut a=chart(self.eval(start))-knot;
                let z=chart(self.eval(end))-knot;
                // At a tangent the adjacent pieces need the same coordinate;
                // duplicate endpoints are removed after all knots are checked.
                if a==0.&&start>0.&&start<1.&&z!=0.{times.push(start);continue;}
                if z==0.&&end>0.&&end<1.{continue;}
                if (a<0.)==(z<0.)||a==0.||z==0.{continue;}
                for _ in 0..56{
                    budget.charge(1,c)?;
                    let t=0.5*(start+end);if t==start||t==end{break;}
                    let middle=chart(self.eval(t))-knot;
                    if middle==0.{start=t;end=t;break;}
                    if (a<0.)==(middle<0.){start=t;a=middle;}else{end=t;}
                }
                let found=0.5*(start+end);
                if found>0.&&found<1.{times.push(found);}
            }
        }
        budget.charge((times.len()as u64).saturating_mul(u64::from(times.len().max(1).ilog2())+1),c)?;
        times.sort_by(f64::total_cmp);times.dedup_by(|a,z|a==z);
        Ok(times)
    }
}

fn pieces(curve:Curve,crossings:&SplitTimes<'_>,budget:&mut Budget,c:&AtomicBool,
    mut consume:impl FnMut(Curve,P,f64,&mut Budget)->Result<()>)->Result<()>{
    // Roots are measured in the common original parameter domain, then
    // each cut subdivides the remaining right-hand control polygon.
    let before=budget.live_bytes;
    let knots=crossings(curve,budget,c)?;
    let queried=budget.live_bytes.saturating_sub(before);
    let mut previous=0.;let mut remaining=curve;
    let result=(||->Result<()>{
        for end in knots.iter().copied().chain(std::iter::once(1.)){
            if end<=previous{continue;}
            budget.charge(8,c)?;
            let (left,right)=if end==1.{(remaining,remaining)}
                else{remaining.split((end-previous)/(1.-previous))};
            consume(left,left.eval(0.5),end,budget)?;
            previous=end;remaining=right;
        }Ok(())
    })();
    drop(knots);budget.release(queried);result
}

fn point_value(value:P)->Result<Value>{
    if value.iter().any(|x|!x.is_finite()||x.abs()>1e8){return Err("E_NUMERIC: split editable vector point".into());}
    Ok(json!(value))
}
fn native_segment(row:&Value,origin:P,end:P)->Result<Curve>{
    Ok(match row["op"].as_str().ok_or("E_TYPE: source curve command")?{
        "line"|"L"|"close"|"Z"=>Curve::line(origin,end),
        "quadratic"|"Q"=>Curve{degree:2,p:[origin,point(&row["control"])?,end,end]},
        "cubic"|"C"=>Curve{degree:3,p:[origin,point(&row["control1"])?,point(&row["control2"])?,end]},
        _=>return Err("E_CAPABILITY: signed editable path operation cannot be approximated".into()),
    })
}
pub(super) fn complete_chart(element:&Value,chart:&dyn Fn(P)->f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let admitted=|p:P|->Result<()>{if (-1e-12..=1.+1e-12).contains(&chart(p)){Ok(())}
        else{Err("E_SCOPE: actual editable curve leaves the signed material coordinate span".into())}};
    if let Some(raw)=element.get("commands"){
        let rows=raw.as_array().ok_or("E_TYPE: source vector commands")?;
        let mut cursor=None;let mut root=None;
        for row in rows{
            b.charge(16,c)?;
            let op=row["op"].as_str().ok_or("E_TYPE: source curve command")?;
            if matches!(op,"move"|"M"){
                let p=point(&row["point"])?;admitted(p)?;cursor=Some(p);root=Some(p);continue;
            }
            let origin=cursor.ok_or("E_SHAPE: first editable command must establish its own subpath")?;
            let end=if matches!(op,"close"|"Z"){root.ok_or("E_SHAPE: no editable subpath to close")?}
                else{point(&row["point"])?};
            let segment=native_segment(row,origin,end)?;
            let (critical,count)=segment.extrema(chart);
            for &t in &critical[..count]{admitted(segment.eval(t))?;}
            cursor=Some(end);
        }
    }else if let Some(rows)=element["points"].as_array().or_else(||element["polygon"].as_array()){
        for row in rows{b.charge(1,c)?;admitted(point(row)?)?;}
    }
    Ok(())
}
fn reserve_entry(b:&mut Budget,extra:u64)->Result<()>{b.reserve(1024+extra)}
fn command(curve:Curve,u:P,map:&PaintMap<'_>,b:&mut Budget)->Result<Value>{
    reserve_entry(b,3072)?;
    let point=point_value(map(u,curve.p[curve.degree],b)?)?;
    Ok(match curve.degree{
        1=>json!({"op":"line","point":point}),
        2=>json!({"op":"quadratic","control":point_value(map(u,curve.p[1],b)?)?,"point":point}),
        3=>json!({"op":"cubic","control1":point_value(map(u,curve.p[1],b)?)?,
            "control2":point_value(map(u,curve.p[2],b)?)?,"point":point}),
        _=>return Err("E_INVARIANT: original editable curve degree".into()),
    })
}

fn close_implicit(needed:bool,can_close:bool,cursor:Option<P>,root:Option<P>,crossings:&SplitTimes<'_>,
    map:&PaintMap<'_>,b:&mut Budget,c:&AtomicBool,updated:&mut Vec<Value>)->Result<()>{
    let (Some(cursor),Some(root))=(cursor,root)else{return Ok(());};
    if !needed||cursor==root{return Ok(());}
    pieces(Curve::line(cursor,root),crossings,b,c,|piece,middle,t,b|{
        if t!=1.{
            if !can_close{return Err("E_CAPABILITY: a mixed open fill/stroke has different material closing edges".into());}
            updated.push(command(piece,middle,map,b)?);
        }Ok(())
    })
}
pub(super) fn partition(element:&mut Value,region:bool,chart:&dyn Fn(P)->f64,knots:&[f64],map:&Map<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    partition_by(element,region,&|curve,b,c|curve.roots(chart,knots.iter().copied(),b,c),
        &|witness,point,_|map(chart(witness),point),b,c)
}

pub(super) fn transport(element:&mut Value,region:bool,charts:&[MaterialCuts<'_>],map:&PaintMap<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let crossings=|curve:Curve,b:&mut Budget,c:&AtomicBool|->Result<Vec<f64>>{
        let maximum=charts.iter().try_fold(0usize,|sum,chart|sum.checked_add(chart.interior().len())
            .ok_or("E_LIMIT: overlapping native material cuts"))?.checked_mul(curve.degree)
            .ok_or("E_LIMIT: overlapping native material roots")?;
        b.reserve((maximum as u64).checked_mul(8).ok_or("E_LIMIT: overlapping native material root bytes")?)?;
        let mut merged=Vec::new();merged.try_reserve_exact(maximum)?;
        for chart in charts{
            let before=b.live_bytes;
            let source=curve.roots(&|p|chart.coordinate(p),chart.interior(),b,c)?;
            merged.extend_from_slice(&source);drop(source);
            b.release(b.live_bytes.saturating_sub(before));
        }
        b.charge((merged.len()as u64).saturating_mul(u64::from(merged.len().max(1).ilog2())+1),c)?;
        merged.sort_by(f64::total_cmp);merged.dedup_by(|a,z|a==z);
        Ok(merged)
    };
    partition_by(element,region,&crossings,map,b,c)
}

fn partition_by(element:&mut Value,region:bool,crossings:&SplitTimes<'_>,map:&PaintMap<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let visible=|v:&Value|!v.is_null()&&v.as_str()!=Some("none")
        &&v.as_array().and_then(|a|a.get(3)).and_then(Value::as_f64)!=Some(0.)
        &&v.as_str().is_none_or(|text|{let hex=text.trim_start_matches('#');hex.len()!=8||!hex.ends_with("00")});
    let fill=element.get("fill").or_else(||if region{element.get("color")}else{None});
    let filled=fill.is_some_and(visible);
    let explicit_close=element["closed"]==true;
    let ink=!region&&element.get("strokeColor").or_else(||element.get("stroke")).is_some_and(visible)
        &&element["width"].as_f64()!=Some(0.);
    if let Some(raw)=element.get("commands"){
        let rows=raw.as_array().ok_or("E_TYPE: source vector commands")?;
        let mut updated=Vec::new();let mut cursor=None;let mut root=None;
        for row in rows{
            b.charge(1,c)?;
            let op=row["op"].as_str().ok_or("E_TYPE: source curve command")?;
            if matches!(op,"move"|"M"){
                close_implicit(filled,!ink,cursor,root,crossings,map,b,c,&mut updated)?;
                let start=point(&row["point"])?;
                reserve_entry(b,1024)?;updated.push(json!({"op":"move","point":point_value(map(start,start,b)?)?}));
                cursor=Some(start);root=Some(start);continue;
            }
            let origin=cursor.ok_or("E_SHAPE: first editable command must establish its own subpath")?;
            let closed=matches!(op,"close"|"Z");
            let end=if closed{root.ok_or("E_SHAPE: no editable subpath to close")?}else{point(&row["point"])?};
            let curve=native_segment(row,origin,end)?;
            pieces(curve,crossings,b,c,|segment,middle,t,b|{
                if !(closed&&t==1.){updated.push(command(segment,middle,map,b)?);}Ok(())
            })?;
            if closed{reserve_entry(b,128)?;updated.push(json!({"op":"close"}));}
            cursor=Some(end);
        }
        close_implicit(filled||explicit_close,!ink||explicit_close,cursor,root,crossings,map,b,c,&mut updated)?;
        element["commands"]=Value::Array(updated);
        return Ok(());
    }
    if let Some(key)=["points","polygon"].into_iter().find(|key|element.get(*key).is_some()){
        let points=&element[key];
        let points=points.as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: original editable polygon")?;
        let widths=element.get("widths").map(|v|v.as_array().filter(|a|a.len()==points.len())
            .ok_or("E_SHAPE: exact authored widths along original vector points")).transpose()?;
        let first=point(&points[0])?;
        let closed=explicit_close||filled;
        let n=points.len();let edges=n-1+usize::from(closed);
        reserve_entry(b,1024)?;
        let mut output=vec![point_value(map(first,first,b)?)?];
        let mut paint_width=Vec::new();if let Some(widths)=widths{paint_width.push(json!(scalar(&widths[0])?));}
        for i in 0..edges{
            let at=i%n;let next=(i+1)%n;
            let law=widths.map(|values|->Result<_>{Ok((scalar(&values[at])?,scalar(&values[next])?))}).transpose()?;
            pieces(Curve::line(point(&points[at])?,point(&points[next])?),crossings,b,c,
                |segment,middle,t,b|{
                    if !(closed&&i==edges-1&&t==1.){
                        if closed&&i==edges-1&&t!=1.&&ink&&!explicit_close{
                            return Err("E_CAPABILITY: mixed open vector polygon has independently unsupported fill/stroke material closure".into());
                        }
                        reserve_entry(b,384)?;output.push(point_value(map(middle,segment.p[1],b)?)?);
                        if let Some((a,z))=law{paint_width.push(json!(a+(z-a)*t));}
                    }Ok(())
                })?;
        }
        let varying=widths.is_some();
        element[key]=Value::Array(output);
        if varying{element["widths"]=Value::Array(paint_width);}
    }
    Ok(())
}

#[cfg(test)]
mod future{
    use super::*;

    #[test]
    fn native_cubic_paint_keeps_exact_de_casteljau_control_polygons_at_material_knot()->Result<()>{
        let mut value=json!({"id":"paint","strokeColor":"#ff00ffff","width":1.25,"commands":[
            {"op":"move","point":[0.,0.]},
            {"op":"cubic","control1":[2.,3.],"control2":[4.,3.],"point":[6.,0.]}]});
        let shift=|region:f64,[x,y]:P|Ok([x,y+if region<=0.5{x}else{6.-x}]);
        let cancel=AtomicBool::new(false);
        partition(&mut value,false,&|p|p[0]/6.,&[0.5],&shift,&mut Budget::new(1<<20,1<<20),&cancel)?;
        assert_eq!(value["strokeColor"],"#ff00ffff");
        assert_eq!(value["width"],1.25);
        let commands=value["commands"].as_array().ok_or("editable commands")?;
        assert_eq!(commands.len(),3);
        assert_eq!(commands[1],json!({"op":"cubic","control1":[1.,2.5],"control2":[2.,4.25],"point":[3.,5.25]}));
        assert_eq!(commands[2],json!({"op":"cubic","control1":[4.,4.25],"control2":[5.,2.5],"point":[6.,0.]}));
        Ok(())
    }

    #[test]
    fn nonmonotone_editable_curve_binds_all_crossings_and_interpolates_real_line_widths()->Result<()>{
        let curve=Curve{degree:3,p:[[0.1,0.],[1.,1.],[0.,2.],[0.9,3.]]};
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let times=curve.roots(&|p|p[0],[0.5].into_iter(),&mut b,&cancel)?;
        assert_eq!(times.len(),3);
        assert!(times.iter().all(|t|(curve.eval(*t)[0]-0.5).abs()<1e-13));
        let mut line=json!({"points":[[0.,0.],[6.,0.]],"widths":[2.,8.],"strokeColor":"#010203","closed":false});
        partition(&mut line,false,&|p|p[0]/6.,&[0.5],&|_,p|Ok(p),&mut b,&cancel)?;
        assert_eq!(line["points"],json!([[0.,0.],[3.,0.],[6.,0.]]));
        assert_eq!(line["widths"],json!([2.,5.,8.]));
        assert_eq!(line["closed"],false);
        Ok(())
    }
}
