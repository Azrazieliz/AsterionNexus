#!/usr/bin/env python3
"""Exercise actual generated archive-local fetch/XHR alias scripts, no network.

Java parses the MHTML through the production archive and resolver. Node then
executes the actual document-start scripts against recording fetch/XHR adapters.
Android WebView document-start ordering and packet-level egress remain external.
"""
import os
import subprocess
import tempfile
from pathlib import Path
repo = Path(__file__).resolve().parents[1]
source = repo / 'app/src/main/java/com/asterion/nexus'
probe = '''package com.asterion.nexus;
import java.io.*;import java.net.URI;import java.nio.file.*;import java.nio.charset.*;
public class AliasProbe {
 public static void main(String[] args)throws Exception {
   Path dir=Path.of(args[0]);
   String m="MIME-Version: 1.0\\r\\nContent-Type: multipart/related; boundary=example\\r\\n\\r\\n"
     +"--example\\r\\nContent-Type: text/html; charset=UTF-8\\r\\nContent-Location: file:///C:/saved/report.html\\r\\n\\r\\n<h1>Report</h1>"
     +"\\r\\n--example\\r\\nContent-Type: application/json\\r\\nContent-Location: file:///C:/saved/data.json?v=2\\r\\nContent-ID: <data@report>\\r\\n\\r\\n{\\\"amount\\\":48.5}"
     +"\\r\\n--example--\\r\\n";
   var archive=NexusOfflineHtmlMimeArchive.parse(new ByteArrayInputStream(m.getBytes(StandardCharsets.UTF_8)),in->{
       Path out=Files.createTempFile(dir,"part-",".bin");try(OutputStream write=Files.newOutputStream(out)){in.transferTo(write);}return out.toFile();});
   var map=archive.dynamicAliases("project.invalid");
   for(String destination:map.values())if(archive.resolve(URI.create(destination),"project.invalid")==null)throw new AssertionError("Unresolved alias");
   if(archive.resolve(URI.create("file:///C:/saved/data.json?v=2"),"project.invalid")!=null)throw new AssertionError("Raw file allowed");
   Files.writeString(dir.resolve("alias.js"),String.join("\\n",NexusOfflineHtmlPolicy.archiveAliasScripts(map)));
 }
}'''
runner = '''import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
const seen=[];
globalThis.fetch=async (input,opts)=>{seen.push(['fetch',input instanceof Request?input.url:input,opts?.method]);return {ok:true};};
class RecordingXHR {open(method,address,...rest){seen.push(['xhr',address,method]);}}
globalThis.XMLHttpRequest=RecordingXHR;
vm.runInThisContext(readFileSync(process.argv[2],'utf8'));
await fetch('file:///C:/saved/'+'data.json?v=2');
await fetch(new URL('file:///C:/saved/data.json?v=2'));
new XMLHttpRequest().open('GET','cid:data@report');
assert.equal(seen.length,3);for(const row of seen)assert.equal(row[1],'https://project.invalid/C:/saved/data.json?v=2');
await assert.rejects(fetch('file:///private/missing.json'),/Saved resource unavailable/);
await assert.rejects(fetch('file:///C:/saved/data.json?v=3'),/Saved resource unavailable/);
await assert.rejects(fetch('file:///C:/saved/../saved/data.json?v=2'),/Saved resource unavailable/);
assert.throws(()=>new XMLHttpRequest().open('GET','cid:unknown@report'),/Saved resource unavailable/);
assert.equal(seen.length,3);assert.equal(globalThis.__nexusArchiveAliasStage,undefined);
console.log('PASS actual generated dynamic exact file/CID alias scripts: fetch string/URL and XHR admit only existing saved part, query mismatch, unknown and traversal spelling denied before platform call; staging map removed. Native resolver independently rejects raw file URLs.');
'''
with tempfile.TemporaryDirectory(prefix='nexus-dynamic-archive-') as scratch:
    scratch = Path(scratch)
    code = scratch/'AliasProbe.java'
    code.write_text(probe)
    subprocess.run([os.environ.get('JAVAC','javac'),'-d',str(scratch),str(source/'NexusOfflineHtmlPolicy.java'),str(source/'NexusOfflineHtmlMimeArchive.java'),str(code)],check=True)
    subprocess.run(['java','-cp',str(scratch),'com.asterion.nexus.AliasProbe',str(scratch)],check=True)
    js=scratch/'runner.mjs';js.write_text(runner)
    subprocess.run(['node',str(js),str(scratch/'alias.js')],check=True)
