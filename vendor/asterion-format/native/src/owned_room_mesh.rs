//! Finite-facet geometric acoustics and deterministic Lambertian scattering.
//! This is an owned numerical solver, not a room, preset, or evidence source.
use super::{amount, number, size, room_spectral::Spectrum, Signal};
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::f64::consts::PI;
use std::sync::atomic::AtomicBool;

#[derive(Clone, Copy)]
struct Point([f64; 3]);
pub(super) fn coordinate(value: &Value) -> Result<[f64;3]> { Ok(Point::read(value)?.0) }
impl Point {
    fn read(value: &Value) -> Result<Self> {
        let v = value.as_array().filter(|v| v.len() == 3).ok_or("E_SHAPE: room coordinate")?;
        Ok(Self([number(&v[0])?, number(&v[1])?, number(&v[2])?]))
    }
    fn add(self, b: Self) -> Self { Self(std::array::from_fn(|i| self.0[i] + b.0[i])) }
    fn sub(self, b: Self) -> Self { self.add(b.scale(-1.)) }
    fn scale(self, gain: f64) -> Self { Self(self.0.map(|x| x * gain)) }
    fn dot(self, b: Self) -> f64 { (0..3).map(|i| self.0[i] * b.0[i]).sum() }
    fn cross(self, b: Self) -> Self {
        Self(std::array::from_fn(|i| self.0[(i+1)%3] * b.0[(i+2)%3] - self.0[(i+2)%3] * b.0[(i+1)%3]))
    }
    fn norm(self) -> f64 { self.dot(self).sqrt() }
    fn unit(self, tolerance: f64) -> Result<Self> {
        let n = self.norm();
        if !n.is_finite() || n <= tolerance { return Err("E_GEOMETRY: resolvable acoustic direction".into()); }
        Ok(self.scale(1. / n))
    }
}
#[derive(Clone, Copy)]
struct Face { points: [Point; 3], normal: Point, specular: f64, diffuse_energy: f64, spectral:bool }
impl Face {
    fn read(value: &Value, tolerance: f64) -> Result<Self> {
        let v = value["vertices"].as_array().filter(|v| v.len() == 3).ok_or("E_SHAPE: acoustic triangular facet")?;
        let points = [Point::read(&v[0])?, Point::read(&v[1])?, Point::read(&v[2])?];
        let edge = points[1].sub(points[0]).unit(tolerance)?;
        let other = points[2].sub(points[0]);
        let normal = edge.cross(other).unit(tolerance)?;
        let reflection = number(&value["pressureReflection"])?;
        let scattering = number(&value["scatteringEnergy"])?;
        if reflection.abs() > 1. || !(0. ..=1.).contains(&scattering) {
            return Err("E_RANGE: passive acoustic facet pressure/energy coefficients".into());
        }
        let specular=if value["effectiveSpecularPressureReflection"].is_null(){
            reflection*(1.-scattering).sqrt()
        }else{number(&value["effectiveSpecularPressureReflection"])?};
        let diffuse_energy=reflection.powi(2)*scattering;
        if specular.abs()>1.||specular.powi(2)+diffuse_energy>1.+16.*f64::EPSILON{
            return Err("E_STABILITY: fitted specular response plus retained diffuse energy must remain passive".into());
        }
        Ok(Self { points, normal, specular, diffuse_energy,spectral:!value["spectralSpecularPressure"].is_null() })
    }
    fn contains(self, point: Point, tolerance: f64) -> bool {
        (0..3).all(|i| {
            let edge = self.points[(i+1)%3].sub(self.points[i]);
            edge.cross(point.sub(self.points[i])).dot(self.normal) >= -tolerance * edge.norm()
        })
    }
    fn intersect(self, point: Point, direction: Point, tolerance: f64) -> Option<(f64, Point)> {
        let denominator = direction.dot(self.normal);
        if denominator.abs() <= 32. * f64::EPSILON { return None; }
        let distance = self.points[0].sub(point).dot(self.normal) / denominator;
        if !distance.is_finite() { return None; }
        let hit = point.add(direction.scale(distance));
        self.contains(hit, tolerance).then_some((distance, hit))
    }
    fn reflect(self, point: Point) -> Point {
        point.sub(self.normal.scale(2. * point.sub(self.points[0]).dot(self.normal)))
    }
}
struct Mesh { faces: Vec<Face>, tolerance: f64 }
/// Enumerate individual, unit-reflectance geometric path clocks for an
/// independent measured-response inverse. Ignore unknown pressure/scatter
/// values when constructing its basis, not when rendering a production room.
pub(crate) fn calibration_paths(v:&Value, rate:usize, maximum_faces:usize, maximum_order:usize, maximum_paths:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<(usize, usize, f64, f64)>>> {
    let rows=v["facets"].as_array().filter(|x|!x.is_empty()&&x.len()<=maximum_faces).ok_or("E_SCOPE: admitted acoustic calibration facets")?;
    let receivers=v["receivers"].as_array().filter(|x|!x.is_empty()).ok_or("E_SHAPE: acoustic calibration receiver geometry")?;
    let tolerance=number(&v["geometricToleranceM"])?;
    let speed=number(&v["soundSpeed"])?;
    let air=number(&v["airAbsorption"])?;
    let order=size(&v["reflectionOrder"])?;
    if speed<=0.||air<0.||tolerance<=0.||order==0||order>maximum_order{
        return Err("E_SCOPE: complete finite acoustic calibration geometry and order".into());
    }
    let scratch=[amount(rows.len(),std::mem::size_of::<Face>())?,amount(receivers.len(),std::mem::size_of::<Point>())?,
        amount(order,std::mem::size_of::<usize>()+std::mem::size_of::<Point>())?]
        .into_iter().try_fold(0u64,|sum,n|sum.checked_add(n).ok_or("E_LIMIT: acoustic calibration geometry scratch"))?;
    type Event=(usize,usize,f64,f64);
    b.reserve(scratch)?;
    b.reserve(amount(receivers.len(),std::mem::size_of::<Vec<Event>>())?)?;
    let source=Point::read(&v["source"])?;
    let faces=rows.iter().map(|f| {
        b.charge(80,c)?;
        let mut face=Face::read(f,tolerance)?;
        face.specular=1.;face.diffuse_energy=0.;face.spectral=false;
        Ok(face)
    }).collect::<Result<Vec<_>>>()?;
    let mesh=Mesh{faces,tolerance};
    let points=receivers.iter().map(Point::read).collect::<Result<Vec<_>>>()?;
    let mut result=vec![Vec::<Event>::new();points.len()];
    let mut sequence=Vec::with_capacity(order);
    let mut images=Vec::with_capacity(order);
    let mut cursor=0;
    let mut retained=0usize;
    loop{
        if cursor==0{
            for (out,&receiver) in result.iter_mut().zip(&points){
                if let Some((distance,_))=mesh.image_path(source,receiver,&sequence,&images,b,c)?{
                    let clock=distance*rate as f64/speed;
                    let gain=libm::exp(-air*distance)/(4.*PI*distance);
                    if !clock.is_finite()||!gain.is_finite()||gain<=0.{return Err("E_NUMERIC: room calibration path clock/gain".into());}
                    retained=retained.checked_add(1).ok_or("E_LIMIT: calibration path provenance")?;
                    if retained>maximum_paths{return Err("E_BUDGET: complete acoustic calibration path frontier".into());}
                    b.reserve(amount(1,2*std::mem::size_of::<Event>())?)?;
                    out.push((sequence.len(),sequence.first().copied().unwrap_or(usize::MAX),clock,gain));
                }
            }
        }
        if sequence.len()<order&&cursor<mesh.faces.len(){
            b.charge(22,c)?;
            let face=cursor;
            cursor+=1;
            if sequence.last()==Some(&face){continue;}
            images.push(mesh.faces[face].reflect(*images.last().unwrap_or(&source)));
            sequence.push(face);
            cursor=0;
        }else if let Some(done)=sequence.pop(){
            images.pop();
            cursor=done+1;
        }else{break;}
    }
    drop((mesh,points,sequence,images));
    b.release(scratch);
    Ok(result)
}
impl Mesh {
    fn hit(&self, origin: Point, direction: Point, max: f64, b: &mut Budget, c: &AtomicBool)
        -> Result<Option<(usize, f64, Point)>> {
        let mut nearest = None;
        let mut best = max;
        for (i, face) in self.faces.iter().enumerate() {
            b.charge(81, c)?;
            if let Some((distance, point)) = face.intersect(origin, direction, self.tolerance) {
                if distance > self.tolerance && distance < best {
                    if nearest.is_some() && best - distance <= self.tolerance { continue; }
                    nearest = Some((i, distance, point));
                    best = distance;
                }
            }
        }
        Ok(nearest)
    }
    fn visible(&self, origin: Point, end: Point, b: &mut Budget, c: &AtomicBool) -> Result<bool> {
        let delta = end.sub(origin);
        let distance = delta.norm();
        let direction = delta.unit(self.tolerance)?;
        Ok(self.hit(origin, direction, distance - self.tolerance, b, c)?.is_none())
    }
    // A coplanar tessellation edge is owned by the first facet at that point.
    // Replace none of the material assignments or geometry away from the seam.
    fn owns(&self, face: usize, point: Point, b: &mut Budget, c: &AtomicBool) -> Result<bool> {
        let normal = self.faces[face].normal;
        for other in &self.faces[..face] {
            b.charge(73, c)?;
            if other.normal.dot(normal).abs() >= 1. - 64. * f64::EPSILON
                && other.points[0].sub(point).dot(other.normal).abs() <= self.tolerance
                && other.contains(point, self.tolerance) {
                return Ok(false);
            }
        }
        Ok(true)
    }
    fn image_path(&self, source: Point, receiver: Point, sequence: &[usize], images: &[Point], b: &mut Budget, c: &AtomicBool)
        -> Result<Option<(f64, f64)>> {
        let mut next = receiver;
        let mut length = 0.;
        let mut reflection = 1.;
        for (&surface, &image) in sequence.iter().zip(images).rev() {
            b.charge(112, c)?;
            let face = self.faces[surface];
            let line = image.sub(next);
            let image_distance = line.norm();
            if image_distance <= self.tolerance { return Ok(None); }
            let direction = line.unit(self.tolerance)?;
            let Some((distance, bounce)) = face.intersect(next, direction, self.tolerance) else { return Ok(None); };
            if distance <= self.tolerance || distance >= image_distance - self.tolerance
                || !self.owns(surface, bounce, b, c)? || !self.visible(bounce, next, b, c)? { return Ok(None); }
            length += distance;
            if !face.spectral {reflection *= face.specular;}
            if reflection == 0. { return Ok(None); }
            next = bounce;
        }
        if !self.visible(source, next, b, c)? { return Ok(None); }
        length += source.sub(next).norm();
        Ok(Some((length, reflection)))
    }
}
struct Painter { support: usize, kernel: Vec<f64>, outside: u64, clipped: u64, absolute_loss: f64 }
impl Painter {
    fn add(&mut self, channel: usize, clock: f64, gain: f64, output: &mut Signal, b: &mut Budget, c: &AtomicBool) -> Result<()> {
        self.add_filtered(channel,clock,gain,&[1.],output,b,c)
    }
    fn add_filtered(&mut self, channel: usize, clock: f64, gain: f64, transfer:&[f64], output: &mut Signal,
        b: &mut Budget, c: &AtomicBool) -> Result<()> {
        if !clock.is_finite() || clock < 0. || !gain.is_finite() {
            return Err("E_NUMERIC: finite geometric acoustic path".into());
        }
        if gain == 0. { return Ok(()); }
        let floor = clock.floor();
        let fractional = clock - floor;
        let mut abs_sum = 0.;
        let mut sum = 0.;
        for (i, tap) in self.kernel.iter_mut().enumerate() {
            b.charge(15, c)?;
            let x = i as f64 - self.support as f64 - fractional;
            *tap = if x.abs() >= self.support as f64 { 0. } else {
                let v = PI*x;
                let sinc = if v.abs() < 1e-14 { 1. } else { libm::sin(v)/v };
                sinc * (0.5 + 0.5*libm::cos(v/self.support as f64))
            };
            sum += *tap;
            abs_sum += tap.abs();
        }
        if !sum.is_finite() || sum.abs() <= 1e-14 { return Err("E_NUMERIC: fractional acoustic kernel".into()); }
        if floor >= output.samples as f64 {
            self.outside = self.outside.checked_add(1).ok_or("E_LIMIT: acoustic omitted paths")?;
            b.charge(amount(transfer.len(),3)?,c)?;
            self.absolute_loss += gain.abs()*abs_sum/sum.abs()*transfer.iter().map(|x|x.abs()).sum::<f64>();
            return Ok(());
        }
        // The symmetric fractional kernel's added latency makes every tap causal.
        let base = floor as usize;
        let mut clipped = false;
        for (i, tap) in self.kernel.iter().enumerate() {
            let value = gain*tap/sum;
            for (j,&coefficient) in transfer.iter().enumerate(){
                b.charge(6, c)?;
                let filtered=value*coefficient;
                let t=i.checked_add(j).ok_or("E_LIMIT: materialized room propagation delay")?;
                if t < output.samples-base { output.values[channel*output.samples + base+t] += filtered; }
                else if filtered != 0. { clipped = true; self.absolute_loss += filtered.abs(); }
            }
        }
        if clipped { self.clipped = self.clipped.checked_add(1).ok_or("E_LIMIT: clipped acoustic paths")?; }
        Ok(())
    }
}
struct Random(u64);
impl Random {
    // SplitMix64 is deterministic for the exact owner seed, including zero.
    fn unit(&mut self) -> f64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        let mut x = self.0;
        x = (x^(x>>30)).wrapping_mul(0xbf58476d1ce4e5b9);
        x = (x^(x>>27)).wrapping_mul(0x94d049bb133111eb);
        ((x^(x>>31))>>11) as f64 * (1. / ((1u64<<53) as f64))
    }
    fn sphere(&mut self) -> Point {
        let z=2.*self.unit()-1.;
        let azimuth=2.*PI*self.unit();
        let r=(1.-z*z).sqrt();
        Point([r*libm::cos(azimuth),r*libm::sin(azimuth),z])
    }
    fn hemisphere(&mut self, normal: Point) -> Result<Point> {
        let t=normal.cross(if normal.0[0].abs()<0.8 { Point([1.,0.,0.]) } else { Point([0.,1.,0.]) }).unit(1e-12)?;
        let u=self.unit();
        let azimuth=2.*PI*self.unit();
        let r=u.sqrt();
        Ok(t.scale(r*libm::cos(azimuth)).add(normal.cross(t).scale(r*libm::sin(azimuth))).add(normal.scale((1.-u).sqrt())))
    }
}

pub(super) fn room(program: &Value, inputs: &Value, b: &mut Budget, c: &AtomicBool) -> Result<(Signal, Value)> {
    let v = &inputs["room"];
    let policy = &program["generalRoom"];
    let rate = size(&inputs["sampleRate"])?;
    let samples = size(&v["samples"])?;
    let order = size(&v["reflectionOrder"])?;
    let speed = number(&v["soundSpeed"])?;
    let air = number(&v["airAbsorption"])?;
    let tolerance = number(&v["geometricToleranceM"])?;
    let support = size(&program["fractionalSupport"])?;
    let receivers = v["receivers"].as_array().filter(|r| !r.is_empty()).ok_or("E_SHAPE: acoustic receivers")?;
    let faces = v["facets"].as_array().filter(|r| !r.is_empty()).ok_or("E_SHAPE: acoustic facets")?;
    let rays = size(&v["diffuseRays"])?;
    let depth = size(&v["diffuseBounces"])?;
    let seed = v["seed"].as_u64().ok_or("E_TYPE: exact deterministic acoustic seed")?;
    if samples == 0 || samples > size(&program["maximumImpulseSamples"])? || rate == 0 || speed <= 0. || air < 0.
        || tolerance <= 0. || support == 0 || order > size(&program["maximumReflectionOrder"])?
        || receivers.len() > size(&program["maximumChannels"])? || faces.len() > size(&policy["maximumFacets"])?
        || rays > size(&policy["maximumDiffuseRays"])? || depth > size(&policy["maximumDiffuseBounces"])?
        || (rays == 0) != (depth == 0) {
        return Err("E_SCOPE: admitted acoustic mesh and diffuse transport bounds".into());
    }
    let source = Point::read(&v["source"])?;
    let taps = support.checked_mul(2).and_then(|n| n.checked_add(1)).ok_or("E_LIMIT: geometric propagation kernel")?;
    let scratch = [amount(taps, 8)?, amount(faces.len(), std::mem::size_of::<Face>())?,
        amount(receivers.len(), std::mem::size_of::<Point>())?, amount(order, std::mem::size_of::<usize>()+std::mem::size_of::<Point>())?]
        .into_iter().try_fold(0u64, |sum, n| sum.checked_add(n).ok_or("E_LIMIT: geometric acoustic scratch"))?;
    b.reserve(scratch)?;
    let geometry = faces.iter().map(|face| { b.charge(80, c)?; Face::read(face, tolerance) }).collect::<Result<Vec<_>>>()?;
    let mut spectral=Spectrum::read(v,faces,|i|geometry[i].diffuse_energy,order,samples,policy,b,c)?;
    let spectral_pad=spectral.as_ref().map_or(0,|s|s.delay);
    let common_latency=support.checked_add(spectral_pad).ok_or("E_LIMIT: actual room filtering latency")?;
    if spectral.is_some()&&common_latency>=samples {return Err("E_SCOPE: spectral material support fits admitted response window".into());}
    let receivers = receivers.iter().map(|value| {
        b.charge(12, c)?; let p = Point::read(value)?; source.sub(p).unit(tolerance)?; Ok(p)
    }).collect::<Result<Vec<_>>>()?;
    let mesh = Mesh { faces:geometry, tolerance };
    let mut output = Signal::zeros(receivers.len(), samples, b)?;
    let mut painter = Painter { support, kernel: vec![0.; taps], outside: 0, clipped: 0, absolute_loss: 0. };
    let mut sequence = Vec::with_capacity(order);
    let mut images = Vec::with_capacity(order);
    let mut cursor = 0;
    let mut paths = Vec::new();
    let max_paths = size(&program["maximumPaths"])?;
    loop {
        if cursor == 0 {
            for (channel, &receiver) in receivers.iter().enumerate() {
                if let Some((distance, reflection)) = mesh.image_path(source, receiver, &sequence, &images, b, c)? {
                    let clock = distance*rate as f64/speed;
                    let gain = reflection*libm::exp(-air*distance)/(4.*PI*distance);
                    let (transfer,material_delay)=if let Some(s)=spectral.as_mut(){s.path(&sequence,b,c)?}else{(&[1.][..],0)};
                    let offset=spectral_pad.checked_sub(material_delay).ok_or("E_LIMIT: negative specular material filter alignment")?;
                    painter.add_filtered(channel, clock+offset as f64, gain, transfer, &mut output, b, c)?;
                    if clock+ (offset as f64) < samples as f64 {
                        if paths.len() >= max_paths { return Err("E_BUDGET: complete retained specular path frontier".into()); }
                        b.reserve(amount(sequence.len(), 64)?.checked_add(1536).ok_or("E_LIMIT: specular receipt")?)?;
                        b.charge(amount(transfer.len(),2)?,c)?;
                        let dc=gain*transfer.iter().sum::<f64>();
                        if !dc.is_finite(){return Err("E_NUMERIC: room specular material gain".into());}
                        paths.push(json!({"facetsInSourceOrder":sequence,"receiver":channel,"distanceM":distance,"physicalDelaySamples":clock,
                            "gain":dc,"materialFilterGroupDelaySamples":material_delay,"commonImpulseGroupDelaySamples":common_latency}));
                    }
                }
            }
        }
        // Iterative bounded image-source depth-first traversal. Skip only
        // immediate self-reflections (geometrically empty) and zero-gain branches.
        if sequence.len() < order && cursor < mesh.faces.len() {
            b.charge(20, c)?;
            let i = cursor;
            cursor += 1;
            let face = mesh.faces[i];
            if sequence.last() == Some(&i) || (face.specular == 0.&&!face.spectral) { continue; }
            let image = face.reflect(*images.last().unwrap_or(&source));
            images.push(image);
            sequence.push(i);
            cursor = 0;
        } else if let Some(done) = sequence.pop() {
            images.pop();
            cursor = done + 1;
        } else { break; }
    }
    let mut diffuse_paths = 0u64;
    let mut escaped = 0u64;
    let mut diffuse_output=if v["lateField"].is_null() { None } else { Some(Signal::zeros(receivers.len(), samples, b)?) };
    let mut rng = Random(seed);
    for _ in 0..rays {
        b.charge(35, c)?;
        let mut point = source;
        let mut direction = rng.sphere();
        let mut distance = 0.;
        let mut energy = 1./rays as f64;
        for _ in 0..depth {
            let Some((face, leg, hit)) = mesh.hit(point, direction, f64::INFINITY, b, c)? else {
                escaped = escaped.checked_add(1).ok_or("E_LIMIT: escaped acoustic rays")?; break;
            };
            b.charge(52, c)?;
            let face = mesh.faces[face];
            let normal = face.normal.scale(if direction.dot(face.normal) < 0. { 1. } else { -1. });
            distance += leg;
            if distance*rate as f64/speed >= samples as f64 { break; }
            let retained=(face.specular.powi(2)+face.diffuse_energy).min(1.);
            if retained==0. {break;}
            let scattering=face.diffuse_energy/retained;
            energy *= retained * libm::exp(-2.*air*leg);
            if energy == 0. { break; }
            let scattered = energy*scattering;
            if scattered > 0. {
                let sign = if rng.unit() < 0.5 { -1. } else { 1. };
                for (channel, &receiver) in receivers.iter().enumerate() {
                    b.charge(25, c)?;
                    let delta = receiver.sub(hit);
                    let d = delta.norm();
                    if d <= tolerance { continue; }
                    let cosine = delta.scale(1./d).dot(normal);
                    if cosine <= 0. || !mesh.visible(hit, receiver, b, c)? { continue; }
                    // Receiver next-event estimator. Incoherent contributions
                    // carry signed pressure with the sampled path energy; never
                    // add a full specular-amplitude copy for the diffuse share.
                    let gain = sign*(scattered*cosine/PI).sqrt()*libm::exp(-air*d)/d;
                    painter.add(channel, (distance+d)*rate as f64/speed+spectral_pad as f64, gain,
                        diffuse_output.as_mut().unwrap_or(&mut output), b, c)?;
                    diffuse_paths = diffuse_paths.checked_add(1).ok_or("E_LIMIT: retained acoustic scattering count")?;
                }
                if rng.unit() < scattering { direction = rng.hemisphere(normal)?; }
                else { direction = direction.sub(normal.scale(2.*direction.dot(normal))).unit(1e-12)?; }
            } else { direction = direction.sub(normal.scale(2.*direction.dot(normal))).unit(1e-12)?; }
            point = hit;
        }
    }
    let (outside,clipped,loss)=(painter.outside,painter.clipped,painter.absolute_loss);
    if !loss.is_finite() { return Err("E_NUMERIC: acoustic finite-window truncation bound".into()); }
    b.reserve(1536)?;
    let spectral_receipt=spectral.as_ref().map_or(Value::Null,|s|s.receipt());
    if let Some(s)=spectral{s.release(b);}
    drop((mesh,receivers,painter,sequence,images));
    b.release(scratch);
    let tail=super::room_fdn::add_tail(program, v, &mut output, diffuse_output.as_mut(), rate, common_latency, b, c)?;
    if let Some(temporary)=diffuse_output { temporary.release(b); }
    b.reserve(3072)?;
    Ok((output, json!({"method":"finite-facet-image-source-and-seeded-lambertian-transport","paths":paths,"lateField":tail,
        "spectralReflection":spectral_receipt,
        "diffuseReceiverConnections":diffuse_paths,"diffuseRays":rays,"escapedRays":escaped,"seed":seed,
        "maximumReflectionOrder":order,"maximumDiffuseBounces":depth,"algorithmicLatencySamples":common_latency,
        "omittedOutsideDeclaredTimeWindow":outside,"clippedFractionalFilterPaths":clipped,
        "discardedAbsoluteGainBound":loss,"sourceUnit":v["sourceUnit"],"outputUnit":v["outputUnit"],
        "limits":["geometric-acoustics","opaque-triangular-boundaries","frequency-independent-diffuse-scattering-coefficients",
            "finite-reflection-frontier","incoherent-diffuse-pressure-realization","no-diffraction-model"],
        "independentAcousticAcceptance":"required"})))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    fn policy() -> Value {
        json!({"maximumImpulseSamples":512,"maximumReflectionOrder":2,"maximumChannels":4,
            "maximumPaths":64,"fractionalSupport":4,
            "generalRoom":{"maximumFacets":64,"maximumDiffuseRays":512,"maximumDiffuseBounces":4}})
    }
    fn scene(facets: Value, receivers: Value, reflection_order: usize, rays: usize, bounces: usize) -> Value {
        json!({"sampleRate":1000,"room":{"schema":"asterion.acoustic-room-facets/1","samples":128,
            "soundSpeed":1000.,"airAbsorption":0.,"reflectionOrder":reflection_order,"source":[1.,0.,0.],
            "receivers":receivers,"facets":facets,"geometricToleranceM":1e-8,"diffuseRays":rays,
            "diffuseBounces":bounces,"seed":1856,"sourceUnit":"volume-velocity","outputUnit":"pressure"}})
    }
    fn oblique(scattering: f64) -> Value {
        json!({"vertices":[[-20.,20.,-20.],[20.,-20.,-20.],[0.,0.,20.]],
            "pressureReflection":0.5,"scatteringEnergy":scattering})
    }
    #[test]
    fn oblique_reflection_matches_independent_unfolded_distance_and_gain() -> Result<()> {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(1_000_000_000,1_000_000_000);
        let input = scene(json!([oblique(0.)]), json!([[2.,1.,0.]]), 1, 0, 0);
        let (audio, r) = room(&policy(), &input, &mut b, &c)?;
        let paths = r["paths"].as_array().unwrap();
        assert_eq!(paths.len(), 2);
        // x+y=0 reflects the source (1,0,0) to (0,-1,0).
        let reflected_distance = 8f64.sqrt();
        assert_eq!(paths[1]["facetsInSourceOrder"], json!([0]));
        assert!((number(&paths[1]["distanceM"])? - reflected_distance).abs() < 1e-12);
        assert!((audio.values.iter().sum::<f64>()-(1./2f64.sqrt()+0.5/reflected_distance)/(4.*PI)).abs()<1e-12);
        Ok(())
    }
    #[test]
    fn opaque_finite_facet_removes_shadowed_direct_path_not_other_receiver() -> Result<()> {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(1_000_000_000,1_000_000_000);
        let input = scene(json!([{"vertices":[[2.,-0.25,-0.25],[2.,0.25,-0.25],[2.,0.,0.25]],
            "pressureReflection":0.,"scatteringEnergy":0.}]), json!([[3.,0.,0.],[3.,1.,0.]]), 0, 0, 0);
        let (audio, r) = room(&policy(), &input, &mut b, &c)?;
        assert!(audio.values[..128].iter().all(|x| *x == 0.));
        assert_eq!(r["paths"].as_array().unwrap().len(), 1);
        assert!((audio.values[128..].iter().sum::<f64>()-1./(4.*PI*5f64.sqrt())).abs()<1e-12);
        Ok(())
    }
    #[test]
    fn diffuse_paths_are_seeded_material_responses_and_causal() -> Result<()> {
        let c = AtomicBool::new(false);
        let mut b = Budget::new(1_000_000_000,1_000_000_000);
        let input = scene(json!([oblique(1.)]), json!([[2.,1.,0.]]), 1, 512, 1);
        let (first, r) = room(&policy(), &input, &mut b, &c)?;
        assert!(r["diffuseReceiverConnections"].as_u64().unwrap() > 0);
        assert_eq!(r["paths"].as_array().unwrap().len(), 1);
        let (second, _) = room(&policy(), &input, &mut b, &c)?;
        assert_eq!(first.values, second.values);
        let dry = scene(json!([oblique(1.)]), json!([[2.,1.,0.]]), 1, 0, 0);
        let (baseline, _) = room(&policy(), &dry, &mut b, &c)?;
        assert_eq!(first.values[..2], baseline.values[..2]);
        assert_ne!(first.values, baseline.values);
        Ok(())
    }
    #[test]
    fn spectral_material_changes_actual_room_impulse_and_preserves_a_common_clock() -> Result<()> {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1_000_000_000,1_000_000_000);
        let mut p=policy();
        p["generalRoom"]["maximumSpectralDegree"]=json!(8);
        p["generalRoom"]["maximumSpectralDelaySamples"]=json!(32);
        let mut input=scene(json!([{"vertices":[[0.,-50.,-50.],[0.,50.,-50.],[0.,0.,50.]],"pressureReflection":0.0,
            "scatteringEnergy":0.,"spectralSpecularPressure":[0.,1.]}]),json!([[3.,0.,0.]]),1,0,0);
        input["room"]["spectralReflectionDegree"]=json!(1);
        let (actual,receipt)=room(&p,&input,&mut b,&c)?;
        assert_eq!(receipt["algorithmicLatencySamples"],5);
        // Independent expected taps: the direct distance is 2 m, the reflected
        // distance is 4 m. A degree-one 0→1 high-pass is [-1/4,1/2,-1/4].
        let expected=[(7,1./(4.*PI*2.)),(8,-0.25/(4.*PI*4.)),(9,0.5/(4.*PI*4.)),(10,-0.25/(4.*PI*4.))];
        for (i,&sample) in actual.values.iter().enumerate() {
            let reference=expected.iter().find(|(t,_)|*t==i).map_or(0.,|(_,x)|*x);
            assert!((sample-reference).abs()<1e-12);
        }
        assert_eq!(receipt["paths"][1]["materialFilterGroupDelaySamples"],1);
        Ok(())
    }
}
