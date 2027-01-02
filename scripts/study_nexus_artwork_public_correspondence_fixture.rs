//! Independent public-image local appearance benchmark; this module is compiled only in a disposable host harness.
use super::*;
use std::sync::atomic::AtomicBool;
fn map(v:&[u8],view:usize)->(LocalMap,Vec<Option<usize>>){
    let (w,h,c)=(65,65,3);let n=w*h;let mut values=vec![0.;n*c];let mut support=vec![0.;n];let mut truth=vec![None;n];
    for i in 0..n{let (x,y)=(i%w,i/w);if (view==1&&x<8)||(view==2&&y>56){continue;}
        let(qx,qy)=match view{1=>(64-y,x),2=>(64-x,y),_=>(x,y)};let j=qy*w+qx;support[j]=1.;truth[i]=Some(j);
        for k in 0..c{let b=0.1+v[i*3+k]as f64/255.;values[k*n+j]=match view{1=>libm::pow(b,4.4+0.3*k as f64),2=>libm::pow(b,0.23+0.04*k as f64),_=>b};}
    }
    let total=support.iter().sum::<f64>();let mut mean=vec![0.;c];let mut spread=vec![0.;c];
    for k in 0..c{mean[k]=(0..n).map(|i|support[i]*values[k*n+i]).sum::<f64>()/total;spread[k]=libm::sqrt((0..n).map(|i|support[i]*(values[k*n+i]-mean[k]).powi(2)).sum::<f64>()/total);}
    (LocalMap{c,w,h,values,support,moments:Moments{mean,spread}},truth)
}
#[test]fn actual_large_public_illustration_native_directions_under_dense_insufficient_grant()->Result<()>{
    let rows:serde_json::Value=serde_json::from_str(include_str!("../public-grid-65.json"))?;
    let rows=rows.as_array().unwrap();let stop=AtomicBool::new(false);let mut before=0.;let mut after=0.;let mut collateral=0.;let mut good=0;let mut bad=0;let mut altered=0;let mut directions=0;let mut negative=0;let mut elapsed=0;let mut work=0u64;let n=65*65;
    for (r,row) in rows.iter().enumerate(){
      let v:Vec<u8>=serde_json::from_value(row["values"].clone())?;
      let (original,_)=map(&v,0);let(mut parent,_)=map(&v,0);let(a,at)=map(&v,1);let(z,zt)=map(&v,2);
      let mut changed=BTreeSet::new();for y in (10..55).step_by(7){for x in (11..61).step_by(7){let i=y*65+x;changed.insert(i);for c in 0..3{parent.values[c*n+i]+=0.4;}}}
      let mut b=Budget::new(crate::operative::Limits{work:150_000_000,memory_bytes:128<<20,output_bytes:16<<20,..Default::default()},&stop);
      let now=std::time::Instant::now();let plan=plan_perspective(&[a.clone(),z],&parent,true,&mut b)?;elapsed+=now.elapsed().as_micros();work+=b.work;
      assert_eq!(plan["status"],"measured");assert_eq!(plan["recovery"]["status"],"resource-deferred");let field=Field::parse(&plan,3,2)?;
      for row in plan["cells"].as_array().unwrap(){let i=row["index"].as_u64().unwrap()as usize;let views:Vec<[usize;2]>=serde_json::from_value(row["witnesses"].clone())?;if at[i].zip(zt[i]).is_some_and(|(a,z)|views==vec![[0,a],[1,z]]){good+=1}else{bad+=1};}
      for i in 0..n{let mut weights=BTreeMap::new();field.accumulate((i%65)as f64/65.+0.5/65.,(i/65)as f64/65.+0.5/65.,1.,&mut weights);
        for c in 0..3{let(d,_)=field.direction(c,&weights);let target=original.value(c,i);let observed=parent.value(c,i);let residual=(observed-target).powi(2);let next=(observed+d-target).powi(2);
           if changed.contains(&i){before+=residual;after+=next;if d.abs()>1.0e-10{directions+=1};altered+=1}else{collateral+=next;}
        }}
      let other=&rows[(r+2)%rows.len()];assert_ne!(row["source"],other["source"]);let ov:Vec<u8>=serde_json::from_value(other["values"].clone())?;let(neg,_)=map(&ov,2);
      let mut b=Budget::new(crate::operative::Limits{work:150_000_000,memory_bytes:128<<20,output_bytes:16<<20,..Default::default()},&stop);
      let reject=plan_perspective(&[a,neg],&parent,true,&mut b)?;negative+=reject["cells"].as_array().unwrap().len();
    }
    println!("public illustrations large grid: exact positive direction cells {good}, erroneous {bad}, cross-family {negative}; changed channel occurrences {directions}/{altered}; true changed-pixel SSE {before:.8}->{after:.8}; unchanged SSE {collateral:.12}; aggregate work {work}; host debug us {elapsed}");
    assert!(good>0&&bad==0&&negative==0&&after<before&&collateral<1e-14);Ok(())
}
