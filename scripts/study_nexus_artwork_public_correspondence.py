#!/usr/bin/env python3
"""Reproduce the exact native indexed appearance test using bundled public originals.

This is a numerical local correspondence/intervention test, not a signed
native acquisition, phone benchmark, independent identity evaluation, or
professional creative-generation certificate. The temporary crate supplies
only the production module's Budget and parent Moments interfaces; the actual
local correspondence, calibrated appearance direction and Field parser are
copied byte-for-byte from current production source. No owner media is read.
Requires Python Pillow and an available Rust compiler/dependencies.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / 'app/src/main/assets/asterion/neutral-visual'
NATIVE = ROOT / 'vendor/asterion-format/native/src'
FILES = ('artwork_identity_local.rs', 'artwork_identity_context.rs',
         'artwork_identity_curved.rs', 'artwork_identity_projective.rs',
         'observed_curved_chart.rs')
PIN = 'bdad7589312e29e52a9afae207051b3184e64fb86387071ec39056ba84326f23'

def sha(data):
    return hashlib.sha256(data).hexdigest()

def observations(profile):
    raw_manifest = (DATA / 'manifest.json').read_bytes()
    assert sha(raw_manifest) == PIN
    rows = []
    for source in json.loads(raw_manifest)['files']:
        if source['profile'] != profile:
            continue
        chunks = []
        for part in source['parts']:
            raw = (DATA / part['file']).read_bytes()
            assert len(raw) == part['bytes'] and sha(raw) == part['sha256']
            chunks.append(raw)
        raw = b''.join(chunks)
        assert len(raw) == source['bytes'] and sha(raw) == source['sha256']
        with Image.open(io.BytesIO(raw)) as im:
            im = im.convert('RGB')
            w, h = im.size
            for x, y in ((.12, .12), (.52, .45)):
                box = (int(x*w), int(y*h), int((x+.38)*w), int((y+.38)*h))
                a = im.crop(box).resize((65, 65), Image.Resampling.LANCZOS)
                rows.append(dict(source=source['family'], sha256=source['sha256'], values=list(a.tobytes())))
    assert len({r['source'] for r in rows}) >= 3
    return rows

def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--profile', choices=('E01', 'E02'), required=True)
    cli.add_argument('--cargo', default='cargo')
    cli.add_argument('--offline', action='store_true')
    args = cli.parse_args()
    rows = observations(args.profile)
    with tempfile.TemporaryDirectory(prefix='nexus-public-visual-') as name:
        base = Path(name)
        src = base / 'src'; src.mkdir()
        for file in FILES:
            shutil.copyfile(NATIVE / file, src / file)
            print(file, sha((src / file).read_bytes()), flush=True)
        shutil.copyfile(Path(__file__).with_name('study_nexus_artwork_public_correspondence_fixture.rs'), src / 'qualification.rs')
        with (src / 'artwork_identity_local.rs').open('a') as file:
            file.write('\n#[cfg(test)] #[path="qualification.rs"] mod actual_public_indexed_grid;\n')
        (base / 'public-grid-65.json').write_text(json.dumps(rows))
        shutil.copyfile(Path(__file__).with_name('study_nexus_artwork_public_correspondence.Cargo.lock'), base / 'Cargo.lock')
        (base / 'Cargo.toml').write_text('[package]\nname="nexus-public-visual-study"\nversion="0.1.0"\nedition="2024"\n[dependencies]\nserde_json="1"\nlibm="0.2"\n')
        (src / 'lib.rs').write_text(r'''pub type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;
mod operative {
    use crate::Result;
    use std::sync::atomic::{AtomicBool, Ordering};
    pub struct Limits { pub work:u64,pub memory_bytes:u64,pub output_bytes:u64,pub branches:u64 }
    impl Default for Limits {fn default()->Self {Self{work:1_000_000,memory_bytes:256<<20,output_bytes:16<<20,branches:100_000}}}
    pub struct Budget<'a> {pub limits:Limits,pub work:u64,pub branches:u64,cancel:&'a AtomicBool}
    impl<'a> Budget<'a>{
        pub fn new(limits:Limits,cancel:&'a AtomicBool)->Self{Self{limits,work:0,branches:0,cancel}}
        pub fn check(&self)->Result<()>{if self.cancel.load(Ordering::Acquire){Err("E_CANCELLED".into())}else{Ok(())}}
        pub fn charge(&mut self,work:u64,_read:u64)->Result<()>{self.check()?;self.work=self.work.checked_add(work).filter(|n|*n<=self.limits.work).ok_or("E_RESOURCE_EXHAUSTED: work")?;Ok(())}
        pub fn branch(&mut self)->Result<()>{let next=self.branches+1;if next>self.limits.branches{return Err("E_RESOURCE_EXHAUSTED: branches".into());}self.charge(1,0)?;self.branches=next;Ok(())}
    }
}
mod artwork_identity_reference{
    #[derive(Clone,Debug)]pub(super) struct Moments{pub mean:Vec<f64>,pub spread:Vec<f64>}
    #[path=LOCAL]mod local;
}
'''.replace('LOCAL', json.dumps(str(src / 'artwork_identity_local.rs'))))
        print(args.profile, [(r['source'], r['sha256']) for r in rows], flush=True)
        command = [args.cargo,'test','--quiet','--locked']
        if args.offline:
            command.append('--offline')
        command += ['actual_large_public_illustration_native_directions_under_dense_insufficient_grant','--','--nocapture']
        subprocess.run(command, cwd=base, check=True)

if __name__ == '__main__':
    main()
