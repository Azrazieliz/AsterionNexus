// A small decision program over a full work, learned from independent
// originals. No split sees the response channel or a source identifier.
use super::{Budget,Result,Value,Rgb,json};
type Grid=[[f64;14];16];
type Input=[f64;9];
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Program{
    role:String,
    nodes:Vec<Node>,
    low:Input,
    high:Input,
}
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
struct Node{mean:f64,split:Option<(usize,f64,usize,usize)>}
struct Point{x:Input,y:f64,work:usize}
type Stats=(f64,f64,usize);
fn stats(rows:&[&Point])->Stats{
    rows.iter().fold((0.,0.,0),|(sum,sq,n),p|(sum+p.y,sq+p.y*p.y,n+1))
}
fn loss((s,q,n):Stats)->f64{(q-s*s/n.max(1)as f64).max(0.)}
fn light(c:&[f64])->f64{0.2126*c[0]+0.7152*c[1]+0.0722*c[2]}
fn input(g:&Grid,j:usize)->Input{
    let c=g[j];
    let l=light(&c[1..4]);
    let average=g.iter().map(|z|light(&z[1..4])).sum::<f64>()/16.;
    let axis=c[10..].iter().sum::<f64>().max(1e-8);
    let far=light(&g[15-j][1..4]);
    let near=(0..16usize).filter(|k|(k%4).abs_diff(j%4)+(k/4).abs_diff(j/4)==1)
        .map(|k|(l-light(&g[k][1..4])).abs()).fold(0.,f64::max);
    [l-average,c[1]-c[2],c[3]-c[2],libm::sqrt(c[5]),(c[10]-c[11])/axis,
        (c[12]-c[13])/axis,l-far,near,libm::sqrt((c[9]-l*l).max(0.))]
}
fn ratio(c:&[f64;14])->Option<f64>{
    (c[4]>1e-8&&c[5]>1e-8).then(||libm::log(libm::sqrt(c[4]/c[5]).clamp(0.01,4.)))
}
impl Program{
    pub(super) fn check(&self,role:&str)->bool{
        self.role==role&&(1..=31).contains(&self.nodes.len())&&
        (0..9).all(|k|self.low[k].is_finite()&&self.low[k]<=self.high[k]&&self.high[k].is_finite())&&
        self.nodes.iter().enumerate().all(|(i,node)|node.mean.abs()<=8.&&
            node.split.is_none_or(|(k,t,l,r)|k<9&&t.is_finite()&&i<l&&l<r&&r<self.nodes.len()))
    }
    fn evaluate(&self,x:Input)->Option<f64>{
        let mut i=0;
        loop{
            let node=self.nodes.get(i)?;
            let Some((k,t,l,r))=node.split else{return Some(node.mean)};
            if x[k]<self.low[k]||x[k]>self.high[k]{return None}
            i=if x[k]<t{l}else{r};
        }
    }
    fn grow(&mut self,rows:&mut [&Point],depth:usize,b:&mut Budget<'_>)->Result<usize>{
        b.charge(rows.len()as u64*2600,0)?;
        let base=stats(rows);
        let id=self.nodes.len();
        self.nodes.push(Node{mean:base.0/base.2 as f64,split:None});
        if depth==4||rows.len()<16||loss(base)<1e-6{return Ok(id)}
        let mut best=loss(base)*0.90;
        let mut split=None;
        for k in 0..9{
            b.check()?;
            rows.sort_by(|a,z|a.x[k].total_cmp(&z.x[k]));
            let mut s=0.;let mut q=0.;
            let mut prefix=rows.len();let mut suffix=rows.len();
            for i in 1..rows.len(){
                if rows[i].work!=rows[0].work{prefix=prefix.min(i);}
                if rows[rows.len()-1-i].work!=rows[rows.len()-1].work{suffix=suffix.min(i);}
            }
            for i in 1..rows.len(){
                let p=rows[i-1];s+=p.y;q+=p.y*p.y;
                if i<=prefix||rows.len()-i<=suffix||i<8||rows.len()-i<8||rows[i].x[k]-p.x[k]<1e-6{continue}
                let score=loss((s,q,i))+loss((base.0-s,base.1-q,base.2-i));
                if score<best{best=score;split=Some((k,(rows[i].x[k]+p.x[k])*0.5,i));}
            }
        }
        if let Some((k,t,n))=split{
            rows.sort_by(|a,z|a.x[k].total_cmp(&z.x[k]));
            let (left,right)=rows.split_at_mut(n);
            let l=self.grow(left,depth+1,b)?;let r=self.grow(right,depth+1,b)?;
            self.nodes[id].split=Some((k,t,l,r));
        }
        Ok(id)
    }
}
pub(super) fn discover(rows:&[Value],indices:Vec<usize>,role:&str,prior:&Value,b:&mut Budget<'_>)->Result<(Option<Program>,Value)>{
    let old=prior.pointer("/structure/field/program").map(|v|serde_json::from_value::<Program>(v.clone())).transpose()?;
    if old.as_ref().is_some_and(|p|!p.check(role)){return Err("E_INTEGRITY: previous conditional program".into())}
    if indices.len()<6{return Ok((old,json!({"decision":"insufficient independent groups"})))}
    let mut train=Vec::new();let mut checks=[Vec::new(),Vec::new()];
    let cut=indices.len()-2;
    let mut next=Program{role:role.to_owned(),nodes:Vec::new(),low:[f64::INFINITY;9],high:[f64::NEG_INFINITY;9]};
    for (work,&i) in indices.iter().enumerate(){
        b.charge(50000,0)?;
        let read=|k:usize|serde_json::from_value::<Grid>(rows[k]["cells"].clone());
        let target=read(i)?;
        let source=if role=="K02"{read(i.checked_sub(1).ok_or("E_FRAME: method pair")?)?}else{target};
        for j in 0..16{
            let (Some(a),Some(z))=(ratio(&source[j]),ratio(&target[j]))else{continue};
            let x=input(&source,j);
            let point=Point{x,y:if role=="K02"{z-a}else{z},work};
            if work<cut{
                for k in 0..9{next.low[k]=next.low[k].min(x[k]);next.high[k]=next.high[k].max(x[k]);}
                train.push(point);
            }else{checks[work-cut].push(point);}
        }
    }
    if train.len()<32||checks.iter().any(|r|r.len()<6){return Ok((old,json!({"decision":"insufficient visible structure"})))}
    next.grow(&mut train.iter().collect::<Vec<_>>(),0,b)?;
    if !next.check(role){return Err("E_INTEGRITY: invalid regional program".into())}
    let mut accept=next.nodes.len()>1;
    let mut observations=Vec::new();
    for (i,check) in checks.iter().enumerate(){
        let mut base=0.;let mut candidate=0.;let mut previous=0.;let mut supported=0;
        for row in check{
            let constant=if role=="K02"{0.}else{next.nodes[0].mean};
            let prior=old.as_ref().and_then(|p|p.evaluate(row.x)).unwrap_or(constant);
            let proposal=next.evaluate(row.x);
            if proposal.is_some(){supported+=1;}
            base+=(constant-row.y).powi(2);previous+=(prior-row.y).powi(2);
            candidate+=(proposal.unwrap_or(constant)-row.y).powi(2);
        }
        accept&=supported*2>=check.len()&&candidate+1e-6<0.95*base.min(previous);
        observations.push(json!({"source":rows[indices[cut+i]]["sha256"],"supported":supported,
            "constantLoss":base,"priorLoss":previous,"proposalLoss":candidate}));
    }
    let report=json!({"decision":if accept{"adopt conditional program"}else if old.is_some(){"retain prior program"}else{"withhold"},
        "selection":observations,"nodes":next.nodes.len(),"groups":cut,"independentQualification":false});
    Ok((if accept{Some(next)}else{old},report))
}

// Project the actual composition through all compatible programs together.
// The output is a spatial correction, never a new evidence source.
pub(super) fn control(source:&[Rgb],w:usize,h:usize,fields:&[(&str,&super::Field,f64)],visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<[f64;16]>{
    let mut gains=[0.;16];
    // These learned inputs include the mean of all cells, opposite-cell
    // colour and neighbouring-cell differences. Incomplete surround is
    // not interchangeable with observed complete composition.
    if fields.iter().all(|(_,f,_)|f.program.is_none())||visible.is_some(){return Ok(gains)}
    b.charge(source.len()as u64*384+65536,0)?;
    let mut grid:Grid=[[0.;14];16];
    for (i,&p) in source.iter().enumerate(){
        if i%1024==0{b.check()?}
        let (x,y)=(i%w,i/w);
        let (fine,broad,d)=super::measure(source,i,w,h);
        let gx=light(&source[y*w+(x+1).min(w-1)])-light(&source[y*w+x.saturating_sub(1)]);
        let gy=light(&source[(y+1).min(h-1)*w+x])-light(&source[y.saturating_sub(1)*w+x]);
        let cell=&mut grid[4*(4*y/h)+4*x/w];
        for (c,v) in [1.,p[0],p[1],p[2],light(&fine).powi(2),broad*broad,0.,0.,0.,light(&p).powi(2)].into_iter().enumerate(){cell[c]+=v;}
        cell[10+d]+=gx*gx+gy*gy;
    }
    for cell in &mut grid{let n=cell[0].max(1.);for v in cell{*v/=n;}}
    for j in 0..16{
        let Some(observed)=ratio(&grid[j])else{continue};
        let x=input(&grid,j);let mut sum=0.;let mut weight=1.;let mut min=0f64;let mut max=0f64;
        for &(role,field,g) in fields{
            if let Some(y)=field.program.as_ref().and_then(|p|p.evaluate(x)){
                let delta=if role=="K02"{y}else{y-observed};
                let d=g*delta.clamp(-0.45,0.45);
                min=min.min(d);max=max.max(d);
                sum+=d;weight+=g;
            }
        }
        // Opposing high-confidence directions are left unresolved.
        if !(min< -0.15&&max>0.15){gains[j]=sum/weight;}
    }
    Ok(gains)
}
