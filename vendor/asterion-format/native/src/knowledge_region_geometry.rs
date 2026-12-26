//! Test each recurring colour region using only other regions as anchors.
//! A mirrored solution is a competing interpretation of the observation,
//! never permission to reverse an enrolled Character's asymmetry.
use super::*;

type Point=[f64;2];
fn delta(p:Point,q:Point)->Point{[p[0]-q[0],p[1]-q[1]]}
fn length(p:Point)->f64{libm::sqrt(p[0]*p[0]+p[1]*p[1])}

struct Transform{from:Point,to:Point,real:f64,imag:f64,mirror:bool}
impl Transform{
    fn fit(a:Point,z:Point,p:Point,q:Point,mirror:bool)->Option<Self>{
        let [x,mut y]=delta(z,a);
        if mirror{y= -y;}
        let [u,v]=delta(q,p);
        let norm=x*x+y*y;
        if norm<0.00390625||u*u+v*v<0.00390625{return None}
        let scale=(u*u+v*v)/norm;
        if !(0.0625..=16.).contains(&scale){return None}
        Some(Self{from:a,to:p,real:(x*u+y*v)/norm,imag:(x*v-y*u)/norm,mirror})
    }
    fn predict(&self,p:Point)->Point{
        let [x,mut y]=delta(p,self.from);
        if self.mirror{y= -y;}
        [self.to[0]+self.real*x-self.imag*y,self.to[1]+self.imag*x+self.real*y]
    }
}

pub(super) fn observe(a:&Appearance,z:&Graph,map:&[Option<usize>],b:&mut Budget<'_>)->Result<Value>{observe_weighted(a,z,map,1.,b)}
pub(super) fn observe_weighted(a:&Appearance,z:&Graph,map:&[Option<usize>],color_weight:f64,b:&mut Budget<'_>)->Result<Value>{
    let reverse=align_weighted(z,&a.graph,color_weight,b)?;
    let mut matched=Vec::new();let mut unresolved=Vec::new();
    for (i,&j) in map.iter().enumerate(){
        if !a.stable[i]{continue}
        if let Some(j)=j.filter(|&j|reverse[j]==Some(i)){matched.push((i,j));}
        else{unresolved.push(i);}
    }
    let mut trials=Vec::new();
    let mut supported=0;let mut mirrored=0;let mut divergent=0;
    for (target,&(i,j)) in matched.iter().enumerate(){
        let mut arms=Vec::new();let mut outcomes=[None;2];
        for (arm,mirror) in [false,true].into_iter().enumerate(){
            // The target does not participate in transform estimation or
            // model selection. Rank by consensus, then truncated error.
            let mut best:Option<(usize,f64,Transform,[usize;2])>=None;
            for (p,&(u,v)) in matched.iter().enumerate(){
                if p==target{continue}
                for (q,&(w,x)) in matched.iter().enumerate().skip(p+1){
                    if q==target{continue}
                    b.charge(1024,0)?;
                    let Some(t)=Transform::fit(a.graph.regions[u].centroid,a.graph.regions[w].centroid,
                        z.regions[v].centroid,z.regions[x].centroid,mirror)else{continue};
                    let mut count=0;let mut loss=0.;
                    for (n,&(r,s)) in matched.iter().enumerate(){
                        if n==target||n==p||n==q{continue}
                        let residual=length(delta(t.predict(a.graph.regions[r].centroid),z.regions[s].centroid));
                        if residual<=2./32.{count+=1;}
                        loss+=residual.min(4./32.);
                    }
                    if count>0&&best.as_ref().is_none_or(|(c,l,_,_)|count>*c||count==*c&&loss<*l){
                        best=Some((count,loss,t,[u,w]));
                    }
                }
            }
            if let Some((count,_,t,anchors))=best{
                let expected=t.predict(a.graph.regions[i].centroid);
                let error=length(delta(expected,z.regions[j].centroid));
                outcomes[arm]=Some(error<=2./32.);
                arms.push(json!({"mirrored":mirror,"anchors":anchors,"otherInliers":count,
                    "predicted":expected,"error":error,"withinResolution":outcomes[arm]}));
            }
        }
        let state=match outcomes{
            [Some(true),Some(true)]=>"ambiguous",
            [Some(true),_]=>{supported+=1;"direct"},
            [_,Some(true)]=>{mirrored+=1;"reflected"},
            [Some(false),Some(false)]=>{divergent+=1;"disagreement"},
            _=>"unresolved"
        };
        trials.push(json!({"region":i,"observed":j,"state":state,"alternatives":arms}));
    }
    Ok(json!({"schema":"asterion.region-prediction/1","trials":trials,"nonReciprocalOrMissing":unresolved,
        "direct":supported,"reflected":mirrored,"disagreements":divergent,"tolerance":2./32.,
        "uncalibrated":true,"occlusionConfirmed":false}))
}
