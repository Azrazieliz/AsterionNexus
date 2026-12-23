//! Correlated moving triangle-pair geometry. Reduce differences of the
//! original expression trees before bounding the common clock. A shared
//! translation, skin driver or other equal source term then cancels even
//! when the two triangles have different articulation or deformation.
use super::{all_defined,cross,dot,edge_crossing_from_differences,interval,plane_terms,Budget,MovingAxis,Point,Range,Result,Value};
use std::mem::size_of;
use std::sync::atomic::AtomicBool;

const VERTICES:usize=6;
type Values=[[f64;3];VERTICES];
type Differences=[[Point;VERTICES];VERTICES];
const ZERO:Point=[Range{low:0.,high:0.,defined:true};3];

pub(super) struct Source<'a>{
    constant:Values,
    terms:Vec<(&'a Value,Values,u64)>,
}

impl<'a> Source<'a>{
    pub(super) fn read(ids:[usize;VERTICES],original:&'a [Value],maximum_depth:usize,
        b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let mut positions=[[&Value::Null;3];VERTICES];
        for (row,id) in ids.into_iter().enumerate(){
            let position=original[id]["position"].as_array().filter(|v|v.len()==3)
                .ok_or("E_BINDING: actual 3D narrow-phase source vertex")?;
            positions[row]=[&position[0],&position[1],&position[2]];
        }
        Self::read_bound_positions(positions,maximum_depth,b,c)
    }

    pub(super) fn read_bound_positions(positions:[[&'a Value;3];VERTICES],maximum_depth:usize,
        b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let source=b.with_live_scope(|b|{
            let mut constant=[[0.;3];VERTICES];let mut terms=Vec::new();
            for (row,position) in positions.into_iter().enumerate(){
                for axis in 0..3{
                    if !plane_terms(position[axis],1.,row,axis,0,maximum_depth,&mut constant,&mut terms,b,c)?{
                        return Ok(None);
                    }
                }
            }
            // Drop entire shared drivers before the repeated temporal pass.
            // World expressions themselves must still be defined separately.
            b.charge(super::super::bytes(terms.len(),3*VERTICES)?,c)?;
            terms.retain(|(_,entries,_)|entries.iter().skip(1).any(|p|*p!=entries[0]));
            Ok(Some(Self{constant,terms}))
        })?;
        if let Some(value)=&source{
            b.reserve(super::super::bytes(value.terms.capacity(),size_of::<(&Value,Values,u64)>())?)?;
        }
        Ok(source)
    }

    /// Independently verify the actual supporting face's original
    /// coplanar direction before projecting any swept body candidates.
    pub(super) fn signed_support_direction(&self,chart:super::super::cartesian_face_slide::Chart,
        b:&mut Budget,c:&AtomicBool)->Result<bool>{
        use crate::native_geometry::exact_affine_enclosure;
        let direction=chart.direction();
        let coefficients=[direction[0],direction[1],direction[2],-direction[0],-direction[1],-direction[2]];
        for row in std::iter::once(&self.constant).chain(self.terms.iter().map(|(_,row,_)|row)){
            b.charge(16,c)?;
            for corner in [4,5]{
                if chart.direction.is_none(){
                    if row[corner][chart.axis]!=row[3][chart.axis]{return Ok(false);}
                }else if exact_affine_enclosure(&coefficients,&[row[corner][0],row[corner][1],row[corner][2],row[3][0],row[3][1],row[3][2]],0.,b,c)?!=[0.,0.]{
                    return Ok(false);
                }
            }
        }
        Ok(true)
    }

    /// Independent normal-coordinate uniformity in BOTH actual source
    /// sheets, before any trajectory is substituted for the source terms.
    /// This proves virtual work is identical at every point of each face.
    pub(super) fn parallel_normal_layers(&self,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(16,c)?;
        if axis>=3{return Ok(false);}
        for row in std::iter::once(&self.constant).chain(self.terms.iter().map(|(_,row,_)|row)){
            b.charge(16,c)?;
            if [0,3].into_iter().any(|i|row[i][axis]!=row[i+1][axis]||row[i][axis]!=row[i+2][axis]){
                return Ok(false);
            }
        }
        Ok(true)
    }

    /// Source-reduced normal projection for the discrete solver only.
    /// Eliminate jointly tangent source terms before numerical evaluation
    /// so a tangential correction cannot leave a spurious normal gap.
    /// The independent retained-path certification below still uses the
    /// original triangles, exact dyadic projection, and directed clocks.
    pub(super) fn prepare_fixed_normal_gap(&self,direction:[f64;3],b:&mut Budget,c:&AtomicBool)
        ->Result<Option<super::super::cartesian_face_slide::FixedNormalGap<'a>>>{
        use crate::native_geometry::exact_affine_enclosure;
        let doubled=[direction[0],direction[1],direction[2],-direction[0],-direction[1],-direction[2]];
        let projection=|p:Values,a:usize,z:usize,b:&mut Budget|
            exact_affine_enclosure(&doubled,&[p[a][0],p[a][1],p[a][2],p[z][0],p[z][1],p[z][2]],0.,b,c);
        for points in std::iter::once(&self.constant).chain(self.terms.iter().map(|(_,points,_)|points)){
            b.charge(16,c)?;
            if projection(*points,4,3,b)?!=[0.,0.]||projection(*points,5,3,b)?!=[0.,0.]{
                return Err("E_BINDING: actual support face is not in its signed fixed world-normal family".into());
            }
        }
        let [base,high]=projection(self.constant,0,3,b)?;
        if base!=high{return Ok(None);}
        let norm=libm::hypot(libm::hypot(direction[0],direction[1]),direction[2]);
        if !norm.is_finite()||norm<=0.{return Ok(None);}
        b.reserve(super::super::bytes(self.terms.len(),size_of::<(&Value,f64)>())?)?;
        let mut terms=Vec::new();terms.try_reserve_exact(self.terms.len())?;
        for (term,points,_) in &self.terms{
            let [lo,hi]=projection(*points,0,3,b)?;
            if lo!=hi{return Ok(None);}
            if lo!=0.{terms.push((*term,lo));}
        }
        Ok(Some(super::super::cartesian_face_slide::FixedNormalGap{base,norm,terms}))
    }

    /// The exact signed barycentric points can coincide throughout the
    /// retained physical clock even when an independent normal coordinate
    /// would open the gap. This does not substitute equal sample locations.
    pub(super) fn focal_clock_coincidence(&self,weights:[[f64;3];2],state:&interval::State<'_>,
        program:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        use crate::native_geometry::exact_affine_enclosure;
        for row in weights{
            if row.iter().any(|v|!v.is_finite()||*v<0.||*v>1.)||
                exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(false);}
        }
        let [a,z]=weights;
        let coefficients=[a[0],a[1],a[2],-z[0],-z[1],-z[2]];
        // A coordinate fixed throughout the actual retained phase need
        // not be fixed at zero. Fold exact stationary source terms into
        // the literal basis before deciding coincidence. Do not replace
        // a varying expression with a sampled or approximately stationary
        // value, or round a nonrepresentable weighted coefficient.
        let n=self.terms.len().checked_add(VERTICES).ok_or("E_LIMIT: focal stationary source basis")?;
        b.with_live_scope(|b|{
            b.reserve(super::super::bytes(n,16)?)?;
            let mut constant=Vec::new();let mut values=Vec::new();
            constant.try_reserve_exact(n)?;values.try_reserve_exact(n)?;
            for axis in 0..3{
                constant.clear();values.clear();
                constant.extend(coefficients);values.extend(self.constant.map(|point|point[axis]));
                for (term,points,_) in &self.terms{
                    let basis=exact_affine_enclosure(&coefficients,&points.map(|v|v[axis]),0.,b,c)?;
                    if basis==[0.,0.]{continue;}
                    let observed=interval::evaluate(term,state,program,b,c)?;
                    if !observed.defined||observed.low!=observed.high{return Ok(false);}
                    if observed.low==0.{continue;}
                    if basis[0]!=basis[1]{return Ok(false);}
                    constant.push(basis[0]);values.push(observed.low);
                }
                if exact_affine_enclosure(&constant,&values,0.,b,c)?!=[0.,0.]{return Ok(false);}
            }
            Ok(true)
        })
    }

    /// Reconstruct the exact affine map into the actual support face's
    /// material chart from independent source-basis channels. Negative
    /// weights are valid outside that triangle and are clipped later.
    /// Every point of the first face has the same relative virtual
    /// displacement as the signed material anchor, even off this clock.
    pub(super) fn articulated_patch_rows(&self,first:usize,anchors:[[f64;3];2],
        b:&mut Budget,c:&AtomicBool)->Result<Option<[[f64;3];3]>>{
        use crate::native_geometry::exact_affine_enclosure;
        for row in anchors{
            if row.iter().any(|w|!w.is_finite()||*w<0.||*w>1.)||
                exact_affine_enclosure(&[1.;3],&row,-1.,b,c)?!=[0.,0.]{return Ok(None);}
        }
        let bases=||std::iter::once(&self.constant).chain(self.terms.iter().map(|(_,source,_)|source))
            .flat_map(|source|(0..3).map(move|k|std::array::from_fn(|i|source[(i+3*first)%6][k])));
        let mut initial=None;
        let anchors=[anchors[first],anchors[1-first]];
        for channel in bases(){
            b.charge(16,c)?;
            if channel[3]==channel[4]&&channel[3]==channel[5]{continue;}
            let key=match initial{Some(key)=>key,None=>{initial=Some(channel);continue;}};
            match nested_coordinates([key,channel],anchors,b,c)?{
                MaterialMap::Dependent=>continue,
                MaterialMap::Unrepresented=>return Ok(None),
                MaterialMap::Mapped(rows)=>{
                    // A nonzero projected determinant only supplies candidate
                    // material coordinates. Prove the same relation in every
                    // actual source term before admitting pressure/virtual work.
                    for row in 0..3{
                        let mut corner=[0.;3];corner[row]=1.;
                        let expected:[f64;12]=std::array::from_fn(|i|
                            [corner,rows[row].map(|w|-w),anchors[0].map(|w|-w),anchors[1]][i/3][i%3]);
                        let verified=b.with_live_scope(|b|{
                            for basis in bases(){
                                let mut values=[0.;12];values[..6].copy_from_slice(&basis);values[6..].copy_from_slice(&basis);
                                if exact_affine_enclosure(&expected,&values,0.,b,c)?!=[0.,0.]{return Ok(false);}
                            }
                            Ok(true)
                        })?;
                        if !verified{return Ok(None);}
                    }
                    return Ok(Some(rows));
                }
            }
        }
        Ok(None)
    }

    /// Each original support edge is orthogonal to the signed fixed
    /// world direction in every independent source basis (not just on
    /// the clock). This establishes the actual unit normal once the
    /// finite support chart proves its positive orientation. The focal
    /// motion may change its in-plane material coordinates freely.
    pub(super) fn fixed_normal_focal(&self,side:usize,vertex:usize,chart:super::super::cartesian_face_slide::Chart,coordinates:usize,
        state:&interval::State<'_>,affine_path:Option<(&super::Path<'_>,f64)>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        use crate::native_geometry::exact_affine_enclosure;
        let face=(1-side)*3;let point=side*3+vertex;
        let direction=chart.direction.unwrap_or_else(||std::array::from_fn(|i|if i==chart.axis{chart.sign}else{0.}));
        // Exact affine accumulation multiplies original source doubles,
        // avoiding a rounded Cartesian subtraction followed by projection.
        let doubled=[direction[0],direction[1],direction[2],-direction[0],-direction[1],-direction[2]];
        let projected=|p:Values,a:usize,z:usize,b:&mut Budget|
            exact_affine_enclosure(&doubled,&[p[a][0],p[a][1],p[a][2],p[z][0],p[z][1],p[z][2]],0.,b,c);
        let flat=|p:Values,b:&mut Budget|->Result<bool>{
            b.charge(8,c)?;
            if chart.direction.is_none(){let k=chart.axis;return Ok(p[face][k]==p[face+1][k]&&p[face][k]==p[face+2][k]);}
            Ok(projected(p,face+1,face,b)?==[0.,0.]&&projected(p,face+2,face,b)?==[0.,0.])
        };
        if !flat(self.constant,b)?{return Ok(None);}
        let norm=if chart.direction.is_some(){
            interval::sqrt_range(direction.into_iter().fold(Range::exact(0.),|sum,v|sum.add(Range::exact(v).square())),b,c)?
        }else{Range::exact(1.)};
        if !norm.defined||norm.low<=0.{return Ok(None);}
        let n=self.terms.len().checked_add(6).ok_or("E_LIMIT: exact moving focal sheet basis")?;
        b.reserve(super::super::bytes(n,16)?.checked_add(super::super::bytes(coordinates,std::mem::size_of::<Range>())?)
            .ok_or("E_LIMIT: exact focal sheet and native covector storage")?)?;
        let mut k=doubled.to_vec();let mut v=self.constant[point].into_iter().chain(self.constant[face]).collect::<Vec<_>>();
        k.try_reserve_exact(n-6)?;v.try_reserve_exact(n-6)?;
        let mut terms=Vec::new();
        if affine_path.is_some(){
            b.reserve(super::super::bytes(self.terms.len(),size_of::<(&Value,f64)>())?)?;
            terms.try_reserve_exact(self.terms.len())?;
        }
        let mut varying=false;let mut affine_coefficients=true;
        let mut gradient=vec![Range::exact(0.);coordinates];
        for (term,basis,_) in &self.terms{
            b.charge(24,c)?;
            if !flat(*basis,b)?{return Ok(None);}
            let [lo,hi]=projected(*basis,point,face,b)?;
            if lo==0.&&hi==0.{continue;}
            let value=interval::evaluate(term,state,program,b,c)?;
            if !value.defined{return Ok(None);}
            if affine_path.is_some(){
                if lo==hi{terms.push((*term,lo));}else{affine_coefficients=false;}
            }
            if value.low!=value.high{
                if affine_path.is_none(){return Ok(None);}
                varying=true;
            }else if value.low!=0.{
                if lo!=hi{return Ok(None);}
                k.push(lo);v.push(value.low);
            }
            let coefficient=Range::interval(lo,hi).div(norm);
            for (i,component) in gradient.iter_mut().enumerate(){
                b.charge(6,c)?;
                let (_,partial)=interval::evaluate_with_coordinate_partial(term,state,i,program,b,c)?;
                *component=component.add(coefficient.mul(partial));
                if !component.defined{return Ok(None);}
            }
        }
        let seated=if varying{
            let Some((path,start))=affine_path else{return Ok(None);};
            let [base,high]=projected(self.constant,point,face,b)?;
            if !affine_coefficients||base!=high{return Ok(None);}
            // The same independently sourced normal projection can
            // vanish on the retained path while its separate q and t
            // terms both vary. Its q partials above remain actual.
            let gap=super::super::cartesian_face_slide::FixedNormalGap{base,norm:1.,terms};
            gap.closes_on_affine_path(path,start,b,c)?
        }else{exact_affine_enclosure(&k,&v,0.,b,c)?==[0.,0.]};
        if !seated{return Ok(None);}
        Ok(Some(gradient))
    }

    /// At an exact focal coincidence n·(p−q)=0 and its generalized
    /// derivative is n·(∂p−∂q). The term containing ∂n vanishes exactly.
    /// Differentiate the original shared subexpressions after cancelling
    /// their joint weighted moments, then bind the actual moving unit normal.
    pub(super) fn focal_normal_gradient(&self,cell:&Cell,weights:[[f64;3];2],point_side:usize,
        coordinates:usize,state:&interval::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        use crate::native_geometry::exact_affine_enclosure;
        let normal=cell.oriented_face_normal(point_side);
        let norm2=normal.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square()));
        let norm=interval::sqrt_range(norm2,b,c)?;
        if !norm.defined||norm.low<=0.{return Ok(None);}
        let unit=normal.map(|v|v.div(norm));
        let [a,z]=weights;
        let sign=if point_side==0{1.}else{-1.};
        let weight=[a[0],a[1],a[2],-z[0],-z[1],-z[2]].map(|v|sign*v);
        b.reserve(super::super::bytes(coordinates,size_of::<Range>())?)?;
        let mut gradient=vec![Range::exact(0.);coordinates];
        for (term,points,_) in &self.terms{
            let mut coefficient=ZERO;
            for k in 0..3{
                let [lo,hi]=exact_affine_enclosure(&weight,&points.map(|v|v[k]),0.,b,c)?;
                coefficient[k]=Range::interval(lo,hi);
            }
            let projected=dot(coefficient,unit);
            if !projected.defined{return Ok(None);}
            if projected.low==0.&&projected.high==0.{continue;}
            for (i,column) in gradient.iter_mut().enumerate(){
                b.charge(6,c)?;
                let (_,derivative)=interval::evaluate_with_coordinate_partial(term,state,i,program,b,c)?;
                *column=column.add(projected.mul(derivative));
                if !column.defined{return Ok(None);}
            }
        }
        Ok(Some(gradient))
    }

    pub(super) fn enclose(&self,state:&interval::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Cell>>{
        self.enclose_basis(true,b,c,|term,b|interval::evaluate(term,state,program,b,c))
    }

    pub(super) fn enclose_rate(&self,state:&interval::State<'_>,acceleration:&impl Fn(usize)->Result<Range>,
        program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Cell>>{
        self.enclose_basis(false,b,c,|term,b|Ok(interval::evaluate_with_rate(term,state,acceleration,program,b,c)?.1))
    }

    fn enclose_basis(&self,include_constant:bool,b:&mut Budget,c:&AtomicBool,
        mut evaluate:impl FnMut(&Value,&mut Budget)->Result<Range>)->Result<Option<Cell>>{
        let difference=|a:f64,z:f64|if a==z{Range::exact(0.)}else{Range::exact(a).sub(Range::exact(z))};
        b.charge(6*5*3/2,c)?;
        let mut delta=[[ZERO;VERTICES];VERTICES];
        if include_constant{
            for i in 0..VERTICES{for j in 0..i{
                delta[i][j]=std::array::from_fn(|axis|difference(self.constant[j][axis],self.constant[i][axis]));
            }}
        }
        for (term,coefficients,_) in &self.terms{
            let value=evaluate(term,b)?;
            if !value.defined{return Ok(None);}
            b.charge(6*5*3/2,c)?;
            for i in 0..VERTICES{for j in 0..i{for axis in 0..3{
                let a=coefficients[i][axis];let z=coefficients[j][axis];
                if a!=z{delta[i][j][axis]=delta[i][j][axis].add(difference(z,a).mul(value));}
            }}}
        }
        for i in 0..VERTICES{
            if !all_defined(&delta[i]){return Ok(None);}
            for j in 0..i{delta[j][i]=delta[i][j].map(Range::neg);}
        }
        Ok(Some(Cell{delta}))
    }
}

enum MaterialMap{Dependent,Unrepresented,Mapped([[f64;3];3])}
fn nested_coordinates(channels:[[f64;6];2],weights:[[f64;3];2],b:&mut Budget,c:&AtomicBool)->Result<MaterialMap>{
    use super::super::affine_impact::dyadic_scaled;
    use num_bigint::{BigInt,Sign};
    // Fixed binary64 integers scaled by 2^1074; bound all products and
    // reserve arithmetic scratch as a unit (no retained big integers).
    b.with_live_scope(|b|{
        b.reserve(131072)?;b.charge(24576,c)?;
        let scale=BigInt::from(1u8)<<1074usize;
        let p=channels.map(|r|r.map(dyadic_scaled));
        let weights=weights.map(|r|r.map(dyadic_scaled));
        let sub=|i:usize,j:usize|std::array::from_fn(|k|&p[k][i]-&p[k][j]);
        let det=|a:&[BigInt;2],z:&[BigInt;2]|&a[0]*&z[1]-&a[1]*&z[0];
        let (u,v)=(sub(4,3),sub(5,3));
        let cross=det(&u,&v);
        if cross.sign()==Sign::NoSign{return Ok(MaterialMap::Dependent);}
        let denominator=&cross*&scale;
        let offset:[BigInt;2]=std::array::from_fn(|axis|{
            (0..3).map(|k|&weights[1][k]*&p[axis][k+3]-&weights[0][k]*&p[axis][k]).sum()
        });
        let mut rows=[[0.;3];3];
        for (i,row) in rows.iter_mut().enumerate(){
            let w=std::array::from_fn(|k|&offset[k]+(&p[k][i]-&p[k][3])*&scale);
            let beta=det(&w,&v);let gamma=det(&u,&w);
            let alpha=&denominator-&beta-&gamma;
            for (out,numerator) in row.iter_mut().zip([alpha,beta,gamma]){
                if numerator.sign()==Sign::NoSign{continue;}
                let (n,d)=if denominator.sign()==Sign::Minus{(-numerator,-&denominator)}
                    else{(numerator,denominator.clone())};
                let negative=n.sign()==Sign::Minus;
                let n=if negative{-n}else{n};
                let (mut x,mut y)=(n.clone(),d.clone());
                while y.sign()!=Sign::NoSign{
                    b.charge(x.bits().div_ceil(32).max(1).checked_mul(y.bits().div_ceil(32).max(1))
                        .ok_or("E_LIMIT: exact contact material quotient")?,c)?;
                    let remainder=&x%&y;x=y;y=remainder;
                }
                let n=&n/&x;let d=&d/&x;
                let exponent=d.bits()-1;
                if exponent>1074||n.bits()>53||d!=BigInt::from(1u8)<<usize::try_from(exponent)?{
                    return Ok(MaterialMap::Unrepresented);
                }
                let fraction=if exponent<=1022{f64::from_bits((1023-exponent)<<52)}
                    else{f64::from_bits(1u64<<(1074-exponent))};
                let value=(n.to_u64_digits().1[0] as f64)*fraction;
                if dyadic_scaled(value)*d!=n*&scale{return Ok(MaterialMap::Unrepresented);}
                *out=if negative{-value}else{value};
            }
        }
        Ok(MaterialMap::Mapped(rows))
    })
}

pub(super) struct Cell{delta:Differences}
impl Cell{
    pub(super) fn first_triangle_area(&self)->Range{
        let normal=cross(self.delta[0][1],self.delta[0][2]);
        normal.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square()))
    }

    pub(super) fn coupled_corner_difference(&self,first:usize,second:usize)->Point{
        self.delta[first][second]
    }
    pub(super) fn origin_relative_pair(&self)->[[Point;3];2]{
        std::array::from_fn(|i|std::array::from_fn(|k|self.delta[0][i*3+k]))
    }

    /// Every feature comes from the actual moving edges; no persistent
    /// nearest pair is assumed. The signed support test covers all nine
    /// possible corner pairs simultaneously over the entire phase cell.
    pub(super) fn separate(&self,radius:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<MovingAxis>>{
        let left=std::array::from_fn::<_,3,_>(|i|self.delta[i][(i+1)%3]);
        let right=std::array::from_fn::<_,3,_>(|i|self.delta[i+3][(i+1)%3+3]);
        let an=cross(left[0],left[1]);let zn=cross(right[0],right[1]);
        let mut candidates=[ZERO;17];candidates[0]=an;candidates[1]=zn;
        let mut cursor=2;
        for x in left{for y in right{candidates[cursor]=cross(x,y);cursor+=1;}}
        for edge in left{candidates[cursor]=cross(an,edge);cursor+=1;}
        for edge in right{candidates[cursor]=cross(zn,edge);cursor+=1;}
        for (index,direction) in candidates.into_iter().enumerate(){
            b.charge(243,c)?;
            if direction.iter().any(|v|!v.defined){continue;}
            let mut forward=f64::INFINITY;let mut reverse=f64::INFINITY;
            for i in 0..3{for j in 3..6{
                let projection=dot(self.delta[i][j],direction);
                if !projection.defined{forward=f64::NEG_INFINITY;reverse=f64::NEG_INFINITY;break;}
                forward=forward.min(projection.low);reverse=reverse.min(-projection.high);
            }}
            let gap=forward.max(reverse);
            if gap<=0.||!gap.is_finite(){continue;}
            // Use the physical L2 axis norm, not scaled tolerances or an
            // L1 bound that can erase legitimate oblique shell clearance.
            let norm2=direction.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square()));
            if !norm2.defined{continue;}
            let padding=if radius==0.{Range::exact(0.)}
                else{interval::sqrt_range(norm2,b,c)?.mul(Range::exact(radius))};
            if padding.defined&&gap>padding.high{
                return Ok(Some(MovingAxis{index,direction:if forward>=reverse{direction}else{direction.map(Range::neg)},
                    signed_lower:gap,thickness_upper:padding.high}));
            }
        }
        Ok(None)
    }

    fn oriented_face_normal(&self,point_side:usize)->Point{
        let face=if point_side==0{3}else{0};
        cross(self.delta[face][face+1],self.delta[face][face+2])
    }


    pub(super) fn articulated_patch_metric(&self,first:usize,clipped:Option<Range>,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<super::contact_area::Footprint>>{
        let nested=self.oriented_face_normal(1-first);
        let support=self.oriented_face_normal(first);
        let opposed=dot(nested,support);
        if !opposed.defined||opposed.high>=0.{return Ok(None);}
        let strength=|r:Range|if !r.defined{0.}else if r.low>0.{r.low}else{(-r.high).max(0.)};
        let surface=if clipped.is_some(){support}else{nested};
        let Some(axis)=(0..3).filter(|&i|strength(surface[i])>0.)
            .max_by(|&i,&j|strength(surface[i]).total_cmp(&strength(surface[j])))else{return Ok(None);};
        let norm=surface.into_iter().fold(Range::exact(0.),|value,axis|value.add(axis.square()));
        let area=interval::sqrt_range(norm,b,c)?.mul(Range::exact(0.5)).mul(clipped.unwrap_or(Range::exact(1.)));
        if !area.defined||area.low<=0.{return Ok(None);}
        Ok(Some(super::contact_area::Footprint{area:[area.low,area.high],projection_axis:axis,
            method:if clipped.is_some(){"directed-support-material-chart-clipping-and-world-area"}
                else{"source-constant-material-nesting-and-world-cross-product"},
            frame:"source-basis-articulated-world-metric"}))
    }

    /// Prove strict departure from or approach to a zero-thickness
    /// vertex-on-face endpoint. The actual unnormalized face can move and
    /// deform; separating the vertex velocities alone omits its normal rate.
    pub(super) fn signed_metric_point_gap(&self,point_side:usize,vertex:usize,axis:usize,sign:f64)->Range{
        let (point,face)=if point_side==0{(0,3)}else{(3,0)};
        self.delta[face][point+vertex][axis].mul(Range::exact(sign))
    }
    pub(super) fn signed_metric_point_endpoint(&self,rates:&Cell,point_side:usize,vertex:usize,
        axis:usize,sign:f64,starts:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],f64)>>{
        b.charge(32,c)?;
        let (point,face)=if point_side==0{(0,3)}else{(3,0)};
        let g=self.delta[face][point+vertex][axis].mul(Range::exact(sign));
        let dg=rates.delta[face][point+vertex][axis].mul(Range::exact(sign));
        let directed=if starts{dg.low}else{-dg.high};
        Ok((g.defined&&dg.defined&&g.high>=0.&&directed>0.).then_some(([0.,g.high],directed)))
    }
    pub(super) fn finite_endpoint_gap(&self,rates:&Cell,point_side:usize,vertex:usize,starts_here:bool,
        b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],f64)>>{
        b.charge(192,c)?;
        let Some(_) = self.vertex_on_open_face_support(point_side,vertex,b,c)?else{return Ok(None);};
        let (point,face)=if point_side==0{(0,3)}else{(3,0)};
        let x=self.delta[face][face+1];let z=self.delta[face][face+2];
        let dx=rates.delta[face][face+1];let dz=rates.delta[face][face+2];
        let normal=cross(x,z);
        let one=cross(dx,z);let two=cross(x,dz);
        let dn=std::array::from_fn(|k|one[k].add(two[k]));
        let d=self.delta[face][point+vertex];let dd=rates.delta[face][point+vertex];
        let rate=dot(dn,d).add(dot(normal,dd));
        let margin=if starts_here{rate.low}else{-rate.high};
        if !rate.defined||margin<=0.{return Ok(None);}
        let norm2=normal.into_iter().fold(Range::exact(0.),|value,v|value.add(v.square()));
        let norm=interval::sqrt_range(norm2,b,c)?;
        if !norm.defined||norm.low<=0.{return Ok(None);}
        let bound=dot(normal,d).div(norm);
        if !bound.defined||bound.high<0.{return Ok(None);}
        Ok(Some(([0.,bound.high],margin)))
    }
    pub(super) fn moving_edge_endpoint_gap(&self,rates:&Cell,starts:[usize;2],sign:i8,starts_here:bool,
        b:&mut Budget,c:&AtomicBool)->Result<Option<([f64;2],f64)>>{
        b.charge(320,c)?;
        let [a,z]=starts;let j=z+3;
        let x=self.delta[a][(a+1)%3];let y=self.delta[j][(z+1)%3+3];
        let dx=rates.delta[a][(a+1)%3];let dy=rates.delta[j][(z+1)%3+3];
        let orient=|v:Point|if sign>0{v}else{v.map(Range::neg)};
        let normal=orient(cross(x,y));
        let one=cross(dx,y);let two=cross(x,dy);
        let dn=orient(std::array::from_fn(|k|one[k].add(two[k])));
        // Because the same moving cross product is orthogonal to both
        // actual finite edges, their endpoints share their own projections.
        // Each off-edge corner must remain on its fixed open side.
        let left=dot(normal,self.delta[a][(a+2)%3]);
        let right=dot(normal,self.delta[j][(z+2)%3+3]);
        if !left.defined||!right.defined||left.low<=0.||right.high>=0.{return Ok(None);}
        let d=self.delta[j][a];let dd=rates.delta[j][a];
        let rate=dot(dn,d).add(dot(normal,dd));
        let minimum=if starts_here{rate.low}else{-rate.high};
        if !rate.defined||minimum<=0.{return Ok(None);}
        let norm2=normal.into_iter().fold(Range::exact(0.),|value,v|value.add(v.square()));
        let norm=interval::sqrt_range(norm2,b,c)?;
        if !norm.defined||norm.low<=0.{return Ok(None);}
        let bound=dot(normal,d).div(norm);
        if !bound.defined||bound.high<0.{return Ok(None);}
        Ok(Some(([0.,bound.high],minimum)))
    }

    /// Discover the unique strictly lowest original body corner in the
    /// oriented, actually finite support chart. Cover the entire given
    /// source-clock cell and retain the other two original clearances.
    /// This is a nomination, not permission to penetrate or apply load.
    pub(super) fn unique_swept_focal(&self,chart:super::super::cartesian_face_slide::Chart,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<(usize,[Range;3],f64)>>{
        b.charge(160,c)?;
        let n=chart.direction().map(Range::exact);
        let norm2=n.into_iter().fold(Range::exact(0.),|a,v|a.add(v.square()));
        let norm=interval::sqrt_range(norm2,b,c)?;
        let normal_projection=|point:Point|dot(n,point);
        let x=self.delta[3][4];let y=self.delta[3][5];
        let area=cross(x,y)[chart.axis];
        let oriented=area.mul(Range::exact(chart.sign));
        if !norm.defined||norm.low<=0.||!oriented.defined||oriented.low<=0.{return Ok(None);}
        for i in 0..3{
            b.charge(80,c)?;
            let lower=(1..3).map(|j|normal_projection(self.delta[i][(i+j)%3]).div(norm))
                .map(|v|if v.defined{v.low}else{f64::NEG_INFINITY}).fold(f64::INFINITY,f64::min);
            if lower<=0.||!lower.is_finite(){continue;}
            let p=self.delta[3][i];
            let projected=if chart.direction.is_none(){p}else{
                let distance=normal_projection(p).div(norm2);
                std::array::from_fn(|k|p[k].sub(n[k].mul(distance)))
            };
            let beta=cross(projected,y)[chart.axis].div(area);
            let gamma=cross(x,projected)[chart.axis].div(area);
            let row=[Range::exact(1.).sub(beta).sub(gamma),beta,gamma];
            return Ok(row.iter().all(|w|w.defined&&w.low>0.&&w.high<1.).then_some((i,row,lower)));
        }
        Ok(None)
    }

    pub(super) fn fixed_face_orientation_positive(&self,side:usize,axis:usize,sign:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        b.charge(24,c)?;
        let p=(1-side)*3;
        let area=cross(self.delta[p][p+1],self.delta[p][p+2])[axis].mul(Range::exact(sign));
        Ok(area.defined&&area.low>0.)
    }

    pub(super) fn sliding_fixed_normal_barycentric(&self,side:usize,vertex:usize,axis:usize,sign:f64,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<[Range;3]>>{
        b.charge(96,c)?;
        let face=(1-side)*3;let point=side*3+vertex;
        let a=self.delta[face][face+1];let z=self.delta[face][face+2];let p=self.delta[face][point];
        let area=cross(a,z)[axis];
        let oriented=area.mul(Range::exact(sign));
        if !oriented.defined||oriented.low<=0.{return Ok(None);}
        let beta=cross(p,z)[axis].div(area);let gamma=cross(a,p)[axis].div(area);
        let row=[Range::exact(1.).sub(beta).sub(gamma),beta,gamma];
        Ok(row.iter().all(|v|v.defined&&v.low>0.&&v.high<1.).then_some(row))
    }

    /// The touching vertex itself is tied to the exact authored point.
    /// Both other original corners must stay strictly above the actual
    /// oriented opposing face, making this the only contact of the pair.
    pub(super) fn vertex_on_open_face_support(&self,point_side:usize,vertex:usize,b:&mut Budget,
        c:&AtomicBool)->Result<Option<[Range;2]>>{
        b.charge(96,c)?;
        let (point,face)=if point_side==0{(0,3)}else{(3,0)};
        let normal=self.oriented_face_normal(point_side);
        let margin=std::array::from_fn(|i|dot(normal,self.delta[face][point+(vertex+i+1)%3]));
        Ok(margin.iter().all(|test|test.defined&&test.low>0.).then_some(margin))
    }

    pub(super) fn crossing(&self,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize,[Range;4])>>{
        for (side,(edges,face)) in [(0,3),(3,0)].into_iter().enumerate(){
            let ab=self.delta[face][face+1];let ac=self.delta[face][face+2];
            for edge in 0..3{
                b.charge(384,c)?;
                let start=edges+edge;let end=edges+(edge+1)%3;
                if let Some(bounds)=edge_crossing_from_differences(self.delta[start][end],ab,ac,self.delta[face][start]){
                    return Ok(Some((side,edge,bounds)));
                }
            }
        }
        Ok(None)
    }
}

#[cfg(test)]
mod future_workflow {
    use super::*;
    use serde_json::json;

    fn assembly(crossing:bool)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let left=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]];
        let right=if crossing{[[0.5,0.5,-0.5],[0.5,0.5,0.5],[0.5,1.,0.25]]}
            else{[[0.5,0.5,0.5],[1.,0.5,0.5],[0.5,1.,0.5]]};
        let vertices=left.into_iter().chain(right).enumerate().map(|(i,p)|{
            let position=(0..3).map(|axis| {
                let shared=e("mul",vec![c([128.,64.,256.][axis]),q(0)]);
                let mut terms=vec![c(p[axis]),shared];
                if i==2&&axis==2{terms.push(q(1));}
                if i==5&&axis==0{terms.push(e("sin",vec![q(1)]));}
                e("add",terms)
            }).collect::<Vec<_>>();
            json!({"id":i,"position":position,"source":{"component":if i<3{"a"}else{"z"}}})
        }).collect::<Vec<_>>();
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
            "operation":"constrained-step","maximumExpressionDepth":32,"maximumExpressionNodes":2048,
            "maximumIterations":2,"residualTolerance":1e-8,"warmStart":false,
            "forceSolve":{"maximumForceIterationsPerStage":1},
            "continuous":{"maximumIntervals":16,"maximumDepth":4,"minimumParameterWidth":0.001,"scaledTolerance":1e-8},
            "collision":{"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,"maximumCoverageCells":4,
                "leafTriangles":2,"maximumIntervals":4,"maximumDepth":1,"minimumParameterWidth":0.001}});
        let inputs=json!({"time":0.,"dt":1.,"damping":0.,"state":{"coordinates":[0.,0.],"velocity":[1.,0.03125]},
            "trajectory":{"interpolation":"linear"},"inverseMass":{"diagonal":[1.,1.]},
            "coordinateUnits":["m","m"],"forces":[0.,0.],"forceUnits":["N","N"],"constraints":[],
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
                "vertices":vertices,"surfacePhysics":{"a":{"domain":"surface"},"z":{"domain":"surface"}},
                "triangles":[{"id":"a","source":{"component":"a","triangle":0},"vertices":[0,1,2],"thickness":0.02},
                    {"id":"z","source":{"component":"z","triangle":0},"vertices":[3,4,5],"thickness":0.02}]}});
        (program,inputs)
    }

    #[test]
    fn native_staged_assembly_uses_original_relative_motion_to_keep_clearance_or_block_transverse_contact()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        for crossing in [false,true]{
            let (mut program,inputs)=assembly(crossing);
            let direct=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
            let geometry=&direct["continuousVerification"]["geometry"];
            assert_eq!(geometry["coverageComplete"],true);
            assert_eq!(direct["converged"],!crossing);
            assert_eq!(geometry["state"],if crossing{"violating"}else{"proved"});
            let impact=&geometry["pairs"][0]["intervals"];
            let intervals=impact.as_array().unwrap();
            assert!(intervals.iter().any(|cell|cell["sourceCorrelatedMovingNarrowPhase"]==if crossing{
                "strict-oriented-edge-face-incidence-from-original-relative-corners"
            }else{"nine-relative-corner-pair-support-bounds"}));
            assert_eq!(geometry["primitiveValidity"][0]["state"],"proved");
            assert!(geometry["primitiveValidity"][0]["intervals"].as_array().unwrap().iter()
                .any(|one|one["sourceCorrelatedMovingArea"]==true));
            // No physical reaction can be fabricated for this unsigned
            // intersection. The same retained path rejects publication.
            assert!(intervals.iter().all(|cell|cell["exactFiniteLoadSupport"].is_null()));
            program["operation"]=json!("constrained-step-stage");
            let staged=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
            assert_eq!(staged["state"],"completed");
            assert!(staged["frontier"].is_null());
            assert_eq!(staged["solution"]["converged"],!crossing);
            assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        }
        Ok(())
    }

    fn focal_assembly(back_side:bool)->(Value,Value){
        let (mut program,mut inputs)=assembly(false);
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let h=if back_side{-1.}else{1.};
        let left=[[c(0.5),c(0.5),q(0)],[c(0.75),c(0.5),e("add",vec![q(0),c(0.5*h)])],
            [c(0.5),c(0.75),e("add",vec![q(1),c(0.75*h)])]];
        let right=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(|p|p.map(c));
        let vertices=left.iter().chain(&right).enumerate().map(|(i,p)|json!({
            "id":i,"position":p,"source":{"component":if i<3{"a"}else{"z"}}})).collect::<Vec<_>>();
        let weights=[[1.,0.,0.],[0.5,0.25,0.25]];
        let anchor=|f:&[[Value;3];3],w:[f64;3],k:usize|e("add",(0..3).map(|i|
            e("mul",vec![c(w[i]),f[i][k].clone()])).collect());
        let signed:Vec<_>=(0..3).map(|k|e("sub",vec![anchor(&left,weights[0],k),anchor(&right,weights[1],k)])).collect();
        let delta=|i:usize,k:usize|e("sub",vec![right[i][k].clone(),right[0][k].clone()]);
        let n=(0..3).map(|axis|{let x=(axis+1)%3;let z=(axis+2)%3;
            e("sub",vec![e("mul",vec![delta(1,x),delta(2,z)]),e("mul",vec![delta(1,z),delta(2,x)])])
        }).collect::<Vec<_>>();
        let length=e("sqrt",vec![e("add",n.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
        let normal=n.into_iter().map(|v|e("div",vec![v,length.clone()])).collect::<Vec<_>>();
        let basis=[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]];
        let dot=|x:&[Value]|e("add",(0..3).map(|k|e("mul",vec![x[k].clone(),signed[k].clone()])).collect());
        let a=json!({"component":"a","triangle":0});let z=json!({"component":"z","triangle":0});
        inputs["constraints"]=json!([{"id":"focal","kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
            "expression":e("add",vec![dot(&normal),c(0.)]),
            "friction":{"coefficient":0.,"unit":"m","basis":"orthonormal-material-displacement","compliance":0.,
                "residualScale":1.,"multiplierScale":1.,"frame":"measured-focal-material","normalOffset":c(0.),
                "normalVector":normal,"relativeDisplacement":signed,"basisVectors":basis,
                "expressions":[dot(&basis[0]),dot(&basis[1])],
                "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":a,"second":z,
                    "anchors":{"first":{"component":"a","triangle":0,"barycentric":weights[0]},
                        "second":{"component":"z","triangle":0,"barycentric":weights[1]}}}}}]);
        let key=|numerator|json!({"numerator":numerator,"denominator":1});
        inputs["clock"]=json!({"start":key(0),"end":key(1),"units":"s"});
        inputs["state"]["velocity"]=json!([0.,0.03125]);
        inputs["forces"]=json!([-2.,0.]);
        inputs["collisionGeometry"]["vertices"]=json!(vertices);
        for i in 0..2{inputs["collisionGeometry"]["triangles"][i]["thickness"]=json!(0.);}
        program["collision"]["allowBoundSurfaceContact"]=json!(true);
        program["collision"]["contactLawWindows"]=json!([{"constraint":"focal","startClock":key(0),"endClock":key(1)}]);
        program["continuous"]["forceBalance"]=json!({"schema":"asterion.native-affine-manifold-force-balance-policy/1",
            "requireFiniteLoadSupportWindows":true,"maximumCoordinates":2,"maximumConstraints":2,"absoluteToleranceNewtons":1e-8});
        program["frictionSolve"]=json!({"basisTolerance":1e-8,"pivotTolerance":1e-9,
            "maximumIterations":24,"multiplierTolerance":1e-9});
        (program,inputs)
    }

    fn articulated_bearing_fixture(contradictory_corner:bool,partial:bool)->(Value,Value){
        let (mut program,mut inputs)=focal_assembly(false);
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        // The large face is driven by the slope height q1 at x=1m.
        // The inset opposing face follows the same articulated surface but
        // has its own independent normal displacement coordinate q0.
        let span=if partial{2.}else{1.};
        let left=[[0.5,0.5],[0.5,span],[span,0.5]].map(|[x,y]|[c(x),c(y),
            e("add",vec![q(0),e("mul",vec![c(if contradictory_corner&&x==span{x+0.25}else{x}),q(1)])])]);
        let right=[[0.,0.],[2.,0.],[0.,2.]].map(|[x,y]|[c(x),c(y),e("mul",vec![c(x),q(1)])]);
        let weights=[[0.5,0.25,0.25],if partial{[0.125,0.4375,0.4375]}else{[0.375,0.3125,0.3125]}];
        let anchor=|f:&[[Value;3];3],w:[f64;3],k:usize|e("add",(0..3).map(|i|
            e("mul",vec![c(w[i]),f[i][k].clone()])).collect());
        let signed:Vec<_>=(0..3).map(|k|e("sub",vec![anchor(&left,weights[0],k),anchor(&right,weights[1],k)])).collect();
        let delta=|i:usize,k:usize|e("sub",vec![right[i][k].clone(),right[0][k].clone()]);
        let raw=(0..3).map(|axis|{let x=(axis+1)%3;let z=(axis+2)%3;
            e("sub",vec![e("mul",vec![delta(1,x),delta(2,z)]),e("mul",vec![delta(1,z),delta(2,x)])])
        }).collect::<Vec<_>>();
        let length=e("sqrt",vec![e("add",raw.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
        let normal=raw.into_iter().map(|v|e("div",vec![v,length.clone()])).collect::<Vec<_>>();
        let basis=[[c(0.),c(1.),c(0.)],[e("neg",vec![normal[2].clone()]),c(0.),normal[0].clone()]];
        let dot=|direction:&[Value]|e("add",(0..3).map(|k|
            e("mul",vec![direction[k].clone(),signed[k].clone()])).collect());
        let law=&mut inputs["constraints"][0];
        law["expression"]=e("add",vec![dot(&normal),c(0.)]);
        law["friction"]["geometryBinding"]["anchors"]["first"]["barycentric"]=json!(weights[0]);
        law["friction"]["geometryBinding"]["anchors"]["second"]["barycentric"]=json!(weights[1]);
        law["friction"]["frame"]=json!({"schema":"asterion.native-material-virtual-work-frame/1",
            "transport":"differentiate-signed-material-coordinates","id":"original articulated bearing faces"});
        law["friction"]["basisVectors"]=json!(basis);
        law["friction"]["expressions"]=json!([dot(&basis[0]),dot(&basis[1])]);
        law["friction"]["normalVector"]=json!(normal);
        law["friction"]["relativeDisplacement"]=json!(signed);
        inputs["collisionGeometry"]["vertices"]=json!(left.iter().chain(&right).enumerate()
            .map(|(i,p)|json!({"id":i,"position":p,"source":{"component":if i<3{"a"}else{"z"}}})).collect::<Vec<_>>());
        inputs["state"]["coordinates"]=json!([0.,-0.03125]);
        program["continuous"]["allowVariableContactNormalization"]=json!(true);
        program["continuous"]["forceBalance"]["absoluteToleranceNewtons"]=json!(0.02);
        program["frictionSolve"]["basisTolerance"]=json!(0.01);
        (program,inputs)
    }

    #[test]
    fn actual_nested_articulated_faces_carry_continuous_distributed_load_in_direct_and_staged_motion()->Result<()>{
        use super::super::FINITE_CLOCK_PATCH_KIND;
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut program,inputs)=articulated_bearing_fixture(false,false);
        let run=super::super::super::execute;
        let direct=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"];
        assert_eq!(proof["path"]["endCoordinates"],json!([0.,0.]));
        let cells=proof["geometry"]["pairs"][0]["intervals"].as_array().unwrap();
        for row in cells{
            assert_eq!(row["exactFiniteLoadSupport"]["kind"],FINITE_CLOCK_PATCH_KIND);
            assert_eq!(row["exactFiniteLoadSupport"]["focalNormalGradientBounds"][1],json!([0.,0.]));
            assert_eq!(row["coplanarContactWitness"]["actualMaterialNesting"]["nestedCornersInSupportMaterialCoordinates"],
                json!([[0.5,0.25,0.25],[0.25,0.25,0.5],[0.25,0.5,0.25]]));
        }
        let force=&proof["continuousManifoldForceBalance"];
        assert_eq!(force["solverMultipliersUsed"],false);
        for row in force["intervals"].as_array().unwrap(){
            let support=&row["actualFiniteLoadSupport"][0];
            assert_eq!(support["pressureDistributionIdentified"],false);
            assert_eq!(support["centerOfPressureIdentified"],false);
            assert_eq!(support["actualLoadedAreaIdentified"],false);
            let area=&support["certifiedGeometricOverlapAreaSquareMetres"];
            let span=&row["parameter"];
            let ideal=|u:f64|(1.+((-0.03125+0.03125*u).powi(2))).sqrt();
            assert!(area[0].as_f64().unwrap()<=0.125*ideal(span[1].as_f64().unwrap()));
            assert!(area[1].as_f64().unwrap()>=0.125*ideal(span[0].as_f64().unwrap()));
            let traction=&support["equivalentMeanNormalTractionPascals"];
            assert!(traction[0].as_f64().unwrap()<=16.&&traction[1].as_f64().unwrap()>=16.);
        }
        program["operation"]=json!("constrained-step-stage");
        let staged=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);
        let (bad_program,bad_input)=articulated_bearing_fixture(true,false);
        // Same endpoint pose; a single corner has different original
        // articulation. Direct independent observation of the full retained
        // clock must not report a finite patch or borrow a producer success.
        let bad=super::super::super::continuous::verify(&bad_program,&bad_input,&[0.,-0.03125],&[0.,0.03125],
            &[0.,0.],&[0.,0.03125],&mut b,&cancel)?;
        assert_ne!(bad["state"],"proved");
        for cell in bad["geometry"]["pairs"][0]["intervals"].as_array().unwrap(){
            assert_ne!(cell["exactFiniteLoadSupport"]["kind"],FINITE_CLOCK_PATCH_KIND);
        }
        Ok(())
    }

    #[test]
    fn actual_partially_overlapping_articulated_faces_use_clipped_world_area_and_reopen_its_witness()->Result<()>{
        use super::super::{articulated_patch_receipt_matches_cell,FINITE_CLOCK_CLIPPED_PATCH_KIND};
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (mut program,inputs)=articulated_bearing_fixture(false,true);
        let run=super::super::super::execute;
        let direct=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"];
        let pair=&proof["geometry"]["pairs"][0];
        let covers=|value:&Value,target:f64|value[0].as_f64().zip(value[1].as_f64())
            .is_some_and(|(lo,hi)|lo<=target&&target<=hi);
        for row in pair["intervals"].as_array().unwrap(){
            let seat=&row["exactFiniteLoadSupport"];
            assert_eq!(seat["kind"],FINITE_CLOCK_CLIPPED_PATCH_KIND);
            let chart=&row["coplanarContactWitness"]["actualMaterialOverlapChart"];
            assert_eq!(chart["firstCornersInSupportMaterialCoordinates"],
                json!([[0.5,0.25,0.25],[-0.25,0.25,1.],[-0.25,1.,0.25]]));
            assert!(covers(&chart["overlapFractionOfFullSupportFace"],0.25));
            assert!(chart["overlapFractionOfFullSupportFace"][1].as_f64().unwrap()<0.26);
            assert!(articulated_patch_receipt_matches_cell(seat,row,pair,&mut b,&cancel)?);
            let mut forged=row.clone();
            forged["coplanarContactWitness"]["actualMaterialOverlapChart"]["overlapFractionOfFullSupportFace"]=json!([0.75,0.75]);
            assert!(!articulated_patch_receipt_matches_cell(seat,&forged,pair,&mut b,&cancel)?);
        }
        let force=&proof["continuousManifoldForceBalance"];
        assert_eq!(force["solverMultipliersUsed"],false);
        for row in force["intervals"].as_array().unwrap(){
            let seat=&row["actualFiniteLoadSupport"][0];
            assert_eq!(seat["kind"],FINITE_CLOCK_CLIPPED_PATCH_KIND);
            let geometric=&seat["certifiedGeometricOverlapAreaSquareMetres"];
            assert!(geometric[1].as_f64().unwrap()<0.51);
            let span=&row["parameter"];
            let u=0.5*span[0].as_f64().unwrap()+0.5*span[1].as_f64().unwrap();
            let ideal=(1.+(-0.03125+0.03125*u).powi(2)).sqrt();
            assert!(covers(geometric,0.5*ideal));
            assert!(covers(&seat["normalLoadNewtons"],2.*ideal));
            assert!(covers(&seat["equivalentMeanNormalTractionPascals"],4.));
            assert_eq!(seat["pressureDistributionIdentified"],false);
        }
        program["operation"]=json!("constrained-step-stage");
        let staged=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],*proof);
        Ok(())
    }

    #[test]
    fn retained_joint_motion_uses_exact_focal_contact_for_independent_force_and_rejects_back_side()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let (program,inputs)=focal_assembly(false);
        let observed=super::super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(observed["converged"],true);
        let proof=&observed["continuousVerification"];
        assert_eq!(proof["path"]["endCoordinates"][1],0.03125);
        let pair=&proof["geometry"]["pairs"][0]["intervals"][0];
        let witness=&pair["exactFiniteLoadSupport"];
        assert_eq!(witness["kind"],"exact-vertex-on-open-face-reduced-over-retained-source-clock");
        let derivative=&witness["focalNormalGradientBounds"];
        assert!(derivative[0][0].as_f64().unwrap()<=1.&&derivative[0][1].as_f64().unwrap()>=1.);
        assert_eq!(derivative[1],json!([0.,0.]));
        let force=&proof["continuousManifoldForceBalance"];
        assert_eq!(force["solverMultipliersUsed"],false);
        let load=&force["intervals"][0]["actualFiniteLoadSupport"][0]["normalLoadNewtons"];
        assert!(load[0].as_f64().unwrap()<=2.&&load[1].as_f64().unwrap()>=2.);
        let (program,back)=focal_assembly(true);
        let rejected=super::super::super::execute(&program,&back,&mut b,&cancel)?;
        assert_eq!(rejected["converged"],false);
        Ok(())
    }

}
