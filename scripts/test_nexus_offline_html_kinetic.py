#!/usr/bin/env python3
"""Exercise the unchanged Asterion offline HTML application's real JS and bytes.

Uses the compiled production scope/MIME policy, no network and a small DOM
adapter. This is not a browser pixel or Android WebView/grant qualification.
Set JAVAC to a source compiler wrapper if standard javac is unavailable.
"""
import os
import subprocess
import tempfile
from pathlib import Path

repo = Path(__file__).resolve().parents[1]
root = repo / 'vendor/asterion-format'
policy = repo / 'app/src/main/java/com/asterion/nexus/NexusOfflineHtmlPolicy.java'
paths = [
    'examples/kinetic.html', 'examples/kinetic-viewer.mjs', 'reference/runtime.mjs',
    'examples/kinetic/Aperture.asterion', 'examples/kinetic/Mechanism.astk',
    'examples/kinetic/Motion.astk', 'examples/kinetic/Palette.asta',
]
probe = '''package com.asterion.nexus;
import java.nio.file.*;import java.util.*;
public class ProjectPolicyProbe {
  public static void main(String[] args)throws Exception {
    List<String> map=new ArrayList<>();String host="project.invalid";
    for(int i=1;i<args.length;i++) {
      String path=args[i],mime=NexusOfflineHtmlPolicy.projectMime(path,true);
      if(mime!=null){String url=NexusOfflineHtmlPolicy.localUrl(host,path);
        map.add(NexusOfflineHtmlPolicy.relative(java.net.URI.create(url),host)+"\\t"+mime);}
    }
    Files.write(Path.of(args[0]),map);
  }
}'''
viewer = '''import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import {pathToFileURL} from 'node:url';
const root=process.argv[2];
const routes=new Map(readFileSync(process.argv[3],'utf8').trim().split('\\n').map(line=>line.split('\\t')));
class Element {
  constructor(tag=''){this.tag=tag;this.children=[];this.attributes={};this.handlers={};this.textContent='';this.value='';this.disabled=false;}
  addEventListener(name,fn){this.handlers[name]=fn;}
  setAttribute(name,val){this.attributes[name]=val;}
  append(...children){this.children.push(...children);}
  replaceChildren(...children){this.children=children;}
  async invoke(name){return this.handlers[name]?.({target:this});}
}
const elements=new Map();for(const id of ['load','files','tick','play','export','view','deps','receipt','phase','radius','area','steps','tickValue','status'])elements.set(id,new Element(id));
globalThis.document={getElementById:id=>elements.get(id),createElement:name=>new Element(name),createElementNS:(uri,name)=>new Element(name)};
let missing=true;const observed=[];
globalThis.fetch=async input=>{
  const url=new URL(input,'https://project.invalid/examples/kinetic.html'),path=url.pathname.slice(1);
  assert.equal(url.host,'project.invalid');assert.ok(routes.has(path));assert.equal(routes.get(path),'application/octet-stream');observed.push(path);
  if(missing&&path.endsWith('/Motion.astk'))return new Response('Unavailable',{status:404});
  return new Response(readFileSync(root+'/'+path),{headers:{'content-type':routes.get(path)}});
};
await import(pathToFileURL(root+'/examples/kinetic-viewer.mjs'));
await elements.get('load').invoke('click');assert.match(elements.get('status').textContent,/Cannot read Motion.astk/);assert.equal(elements.get('tick').disabled,true);
missing=false;await elements.get('load').invoke('click');assert.match(elements.get('status').textContent,/four pinned packages/);assert.equal(elements.get('tick').disabled,false);
assert.equal(elements.get('view').children.filter(c=>c.tag==='polygon').length,10);assert.equal(elements.get('deps').children.length,4);
const before=elements.get('radius').textContent;elements.get('tick').value='10';await elements.get('tick').invoke('input');assert.equal(elements.get('tickValue').value,'10');assert.notEqual(elements.get('radius').textContent,before);
console.log(`Actual kinetic-viewer.mjs: missing Motion.astk reports and disables controls, retry of exact four packages computes 10 polygons, 4 dependency witnesses, radius ${before}→${elements.get('radius').textContent}; ${observed.length} local-only admitted requests. Host DOM adapter, not visual/browser verification.`);
'''
with tempfile.TemporaryDirectory(prefix='nexus-kinetic-policy-') as scratch:
    scratch = Path(scratch)
    java = scratch / 'ProjectPolicyProbe.java'
    java.write_text(probe)
    subprocess.run([os.environ.get('JAVAC', 'javac'), '-d', str(scratch), str(policy), str(java)], check=True)
    routes = scratch / 'routes.tsv'
    subprocess.run(['java', '-cp', str(scratch), 'com.asterion.nexus.ProjectPolicyProbe', str(routes), *paths], check=True)
    runner = scratch / 'viewer.mjs'
    runner.write_text(viewer)
    subprocess.run(['node', str(runner), str(root), str(routes)], check=True)
