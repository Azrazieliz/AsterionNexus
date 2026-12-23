//! Example specialist component. Generates only a body-owned cranial growth, in integer model units.
//! Natural structures are operational inputs. Each chamber changes the placement and openings of the next.
use std::f64::consts::TAU;
use std::fmt::Write;
type Point = [f64; 3];
struct Surface {
    vertices: Vec<[i32; 3]>,
    faces: Vec<[usize; 3]>,
    material: Vec<usize>,
}
impl Surface {
    fn point(&mut self, p: Point) -> usize {
        self.vertices.push(p.map(|x| x.round() as i32));
        self.vertices.len() - 1
    }
    fn tri(&mut self, a: usize, b: usize, c: usize, material: usize) {
        self.faces.push([a, b, c]);
        self.material.push(material);
    }
    // A hollow septum joins two evolving boundaries. Omitted cells are real apertures.
    fn tissue(&mut self, rings: &[Vec<usize>], cadence: usize, phase: usize) {
        for j in 1..rings.len() {
            let n = rings[j].len();
            for i in 0..n {
                if j % 3 == 2 && (i + phase) % cadence == 0 {
                    continue;
                }
                let h = (i + 1) % n;
                self.tri(
                    rings[j - 1][i],
                    rings[j][i],
                    rings[j][h],
                    (j + i / cadence) % 3,
                );
                self.tri(
                    rings[j - 1][i],
                    rings[j][h],
                    rings[j - 1][h],
                    (j + i / cadence) % 3,
                );
            }
        }
    }
}
#[no_mangle]
pub extern "C" fn grow(
    chambers: i32,
    canals: i32,
    facets: i32,
    strategy: i32,
    divergence: i32,
    expression: i32,
) -> i64 {
    let count = chambers.clamp(4, 18) as usize;
    let radial = canals.clamp(4, 24) as usize;
    let facet = facets.clamp(2, 8) as usize;
    let d = divergence.clamp(-100, 100) as f64 / 100.;
    let e = expression.clamp(-100, 100) as f64 / 100.;
    let (d, e) = (d * d.abs(), e * e.abs());
    let mut s = Surface {
        vertices: vec![],
        faces: vec![],
        material: vec![],
    };
    // Auricular coil, split sagittal arch, suspended radial canopy use different graphs of attachments.
    let groups = match strategy {
        0 => 1,
        1 => 2,
        _ => 5,
    };
    let mut roots = vec![];
    for g in 0..groups {
        let n = count + g % 3;
        let mut rings = vec![];
        for j in 0..=n {
            let u = j as f64 / n as f64;
            let turn = u * (1.15 + d * 0.32) * TAU;
            let breadth = (14. + 60. * u) * (1. + e * 0.36);
            let bias = g as f64 * TAU / groups as f64;
            let (x, y, z) = match strategy {
                0 => (
                    12. + (8. + 58. * u) * turn.cos(),
                    -(8. + 58. * u) * turn.sin() - 42. * u,
                    20. * u,
                ),
                1 => (
                    (if g == 0 { -1. } else { 1. }) * (8. + 42. * (u * 3.4).sin()),
                    -110. * u,
                    28. * (turn * 0.5).sin(),
                ),
                _ => (
                    (20. + 50. * u) * (bias + 0.9 * u).cos(),
                    -32. + 105. * u * u,
                    (20. + 50. * u) * (bias + 0.9 * u).sin(),
                ),
            };
            let mut ring = vec![];
            for i in 0..radial {
                let v = i as f64 / radial as f64 * TAU;
                let fold = 1. + (v * facet as f64 + turn).cos() * (0.12 + e * 0.06);
                let width = breadth * (0.2 + 0.5 * (u * std::f64::consts::PI).sin()) * fold;
                let a = v + turn * 0.45 + bias;
                ring.push(s.point([
                    x + width * a.cos(),
                    y + 0.28 * width * (a + turn).sin(),
                    z + width * a.sin(),
                ]));
            }
            rings.push(ring);
        }
        s.tissue(&rings, facet, g);
        roots.push(rings[0].clone());
    }
    // Adjacent attachment roots share tissue and exchange tension across the construction.
    for i in 1..roots.len() {
        for k in 0..facet.min(radial - 1) {
            s.tri(roots[i - 1][k], roots[i][k], roots[i][k + 1], 2);
            s.tri(roots[i - 1][k], roots[i][k + 1], roots[i - 1][k + 1], 2);
        }
    }
    fn triples<T: std::fmt::Display>(out: &mut String, data: &[[T; 3]]) {
        out.push('[');
        for (i, p) in data.iter().enumerate() {
            if i > 0 {
                out.push(',')
            }
            write!(out, "[{},{},{}]", p[0], p[1], p[2]).unwrap();
        }
        out.push(']');
    }
    let mut out = String::from("{\"faces\":");
    triples(&mut out, &s.faces);
    out.push_str(",\"materials\":[");
    for (i, m) in s.material.iter().enumerate() {
        if i > 0 {
            out.push(',')
        }
        write!(out, "{m}").unwrap();
    }
    out.push_str("],\"vertices\":");
    triples(&mut out, &s.vertices);
    out.push('}');
    let out = out.into_bytes().into_boxed_slice();
    let result = ((out.as_ptr() as u64) << 32) | out.len() as u64;
    // The host discards this entire fresh Wasm instance immediately after copying the result.
    std::mem::forget(out);
    result as i64
}
