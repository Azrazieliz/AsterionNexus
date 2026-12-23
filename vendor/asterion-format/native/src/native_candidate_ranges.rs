//! Closed same-unit, same-frame canonical ranges. The ordinary E08 supplies
//! already admitted subject-local term alternatives, not arbitrary numerical
//! predictions. Their signed K07 definitions supply the query ranges. These
//! are positive prioritization cues only, never discrete exclusion proofs.
use super::*;

#[derive(Clone,Debug,Serialize,Deserialize,PartialEq)]
pub(super) struct Interval{lower:f64,upper:f64,unit:String,frame:String,index:usize}

pub(super) fn append(attribute:&Value,index:usize,family:&str,terms:&Value,held:&mut u64,cap:u64,
    intervals:&mut Vec<Interval>,b:&mut Budget<'_>)->Result<()>{
    if attribute["applicability"]!="applicable"{return Ok(());}
    let mut add=|range:&Value|->Result<()>{
        let Some((lower,upper,unit,frame))=crate::knowledge_native::taxonomy_range(range)?else{return Ok(());};
        // Include owned axis keys, both ordered lists, the balanced tree
        // and bounded construction scratch, not just endpoint payloads.
        add_bytes(held,4096+8*(unit.len()+frame.len())as u64,cap)?;
        intervals.try_reserve(1)?;
        intervals.push(Interval{lower,upper,unit:unit.into(),frame:frame.into(),index});Ok(())
    };
    if !attribute["range"].is_null(){return add(&attribute["range"]);}
    for term in attribute["values"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        let term=term.as_str().ok_or("E_TYPE: signed range term")?;
        if terms[term]["family"]==family&&terms[term]["lifecycle"]!="retired"{add(&terms[term]["range"])?;}
    }
    Ok(())
}

pub(super) fn sort(rows:&mut [Interval],b:&mut Budget<'_>)->Result<()>{
    b.charge((rows.len()as u64).saturating_mul(u64::from(usize::BITS-rows.len().max(1).leading_zeros())+1),0)?;
    rows.sort_unstable_by(|a,z|a.lower.total_cmp(&z.lower).then_with(||a.upper.total_cmp(&z.upper))
        .then_with(||a.index.cmp(&z.index)));
    Ok(())
}

pub(super) type Query<'a>=(f64,f64,&'a str,&'a str);
pub(super) fn queries<'a>(ids:&BTreeSet<String>,terms:&'a Value,cap:u64,b:&mut Budget<'_>)->Result<Vec<Query<'a>>>{
    let mut result=Vec::new();let mut held=0;
    for id in ids{
        b.charge(1,0)?;
        if let Some(q)=crate::knowledge_native::taxonomy_range(&terms[id.as_str()]["range"])?{
            add_bytes(&mut held,128,cap)?;result.try_reserve(1)?;result.push(q);
        }
    }
    Ok(result)
}

// Split on the median lower endpoint. Both strict children contain at most
// half the parent. Every crossing interval is kept exactly once, in two
// orders. A closed overlap query costs O(log A + hits) per selected range
// once the corresponding disposable page projection is resident.
#[derive(Serialize,Deserialize)]
struct Node{
    center:f64,ascending:Vec<usize>,descending:Vec<usize>,
    left:Option<Box<Node>>,right:Option<Box<Node>>,
}
impl Node{
    fn build(rows:&[Interval],positions:Vec<usize>,b:&mut Budget<'_>)->Result<Self>{
        b.branch()?;
        let center=rows[positions[positions.len()/2]].lower;
        let mut left=Vec::new();let mut right=Vec::new();let mut ascending=Vec::new();
        for pos in positions{
            b.charge(1,0)?;
            let row=&rows[pos];
            let bucket=if row.upper<center{&mut left}else if row.lower>center{&mut right}else{&mut ascending};
            bucket.try_reserve(1)?;bucket.push(pos);
        }
        let mut descending=ascending.clone();
        b.charge((descending.len()as u64).saturating_mul(u64::from(usize::BITS-descending.len().max(1).leading_zeros())+1),0)?;
        descending.sort_unstable_by(|a,z|rows[*z].upper.total_cmp(&rows[*a].upper).then_with(||a.cmp(z)));
        let left=if left.is_empty(){None}else{Some(Box::new(Self::build(rows,left,b)?))};
        let right=if right.is_empty(){None}else{Some(Box::new(Self::build(rows,right,b)?))};
        Ok(Self{center,ascending,descending,left,right})
    }
    fn hit(&self,rows:&[Interval],low:f64,high:f64,words:&mut [u64],b:&mut Budget<'_>)->Result<()>{
        b.branch()?;
        let order=if high<self.center{&self.ascending}else{&self.descending};
        for &pos in order{
            b.charge(1,0)?;
            let row=rows.get(pos).ok_or("E_INTEGRITY: interval posting position")?;
            if row.upper<low||row.lower>high{break;}
            if row.index/64>=words.len(){return Err("E_INTEGRITY: interval posting candidate".into());}
            set(words,row.index);
        }
        if low<self.center{if let Some(left)=&self.left{left.hit(rows,low,high,words,b)?;}}
        if high>self.center{if let Some(right)=&self.right{right.hit(rows,low,high,words,b)?;}}
        Ok(())
    }
}

#[derive(Serialize,Deserialize)]
pub(super) struct Index(BTreeMap<String,BTreeMap<String,Node>>);
impl Index{
    pub(super) fn build(rows:&[Interval],b:&mut Budget<'_>)->Result<Self>{
        let mut grouped:BTreeMap<(&str,&str),Vec<usize>>=BTreeMap::new();
        let levels=u64::from(usize::BITS-rows.len().max(1).leading_zeros())+1;
        for (i,row) in rows.iter().enumerate(){
            b.charge(levels*(row.unit.len()+row.frame.len()+1)as u64,0)?;
            let bucket=grouped.entry((&row.unit,&row.frame)).or_default();bucket.try_reserve(1)?;bucket.push(i);
        }
        let mut index=Self(BTreeMap::new());
        for ((unit,frame),positions) in grouped{
            index.0.entry(unit.into()).or_default().insert(frame.into(),Node::build(rows,positions,b)?);
        }
        Ok(index)
    }
    pub(super) fn overlaps(&self,rows:&[Interval],queries:&[Query<'_>],words:usize,b:&mut Budget<'_>)->Result<Vec<u64>>{
        let mut hits=vec![0;words];
        for &(low,high,unit,frame) in queries{
            b.charge((u64::from(usize::BITS-rows.len().max(1).leading_zeros())+1)*(unit.len()+frame.len()+1)as u64,0)?;
            if let Some(node)=self.0.get(unit).and_then(|frames|frames.get(frame)){
                node.hit(rows,low,high,&mut hits,b)?;
            }
        }
        Ok(hits)
    }
}

// D14's exhaustive path never builds or traverses the interval tree.
pub(super) fn exhaustive(rows:&[Interval],queries:&[Query<'_>],words:usize,b:&mut Budget<'_>)->Result<Vec<u64>>{
    let mut hits=vec![0;words];
    for &(low,high,unit,frame) in queries{
        for row in rows{
            b.charge((unit.len()+frame.len()+1)as u64,0)?;
            if row.unit==unit&&row.frame==frame&&row.lower<=high&&low<=row.upper{set(&mut hits,row.index);}
        }
    }
    Ok(hits)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn indexed_and_exhaustive_ranges_match_for_shared_endpoints_unknown_axes_and_nested_spans(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let mut rows=(0..135).map(|i|Interval{index:i,lower:i as f64,upper:(i+i%9)as f64,
            unit:"ratio".into(),frame:"front".into()}).collect::<Vec<_>>();
        rows.push(Interval{index:135,lower:-1.,upper:300.,unit:"ratio".into(),frame:"front".into()});
        rows.push(Interval{index:136,lower:60.,upper:70.,unit:"mm".into(),frame:"front".into()});
        rows.push(Interval{index:137,lower:60.,upper:70.,unit:"ratio".into(),frame:"side".into()});
        sort(&mut rows,&mut b).unwrap();
        let index=Index::build(&rows,&mut b).unwrap();
        for (lo,hi) in [(-10.,-1.),(0.,0.),(64.,64.),(63.5,72.),(200.,500.),(301.,302.)]{
            let queries=[(lo,hi,"ratio","front")];
            let hits=index.overlaps(&rows,&queries,3,&mut b).unwrap();
            assert_eq!(hits,exhaustive(&rows,&queries,3,&mut b).unwrap());
            assert!(!has(&hits,136)&&!has(&hits,137));
            assert_eq!(has(&hits,135),lo<=300.0&&hi>= -1.0);
        }
    }
}
