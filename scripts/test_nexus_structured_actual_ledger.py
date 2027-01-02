#!/usr/bin/env python3
"""Read and reconstruct a real repository ledger through the production store."""
import os
import subprocess
import tempfile
from pathlib import Path
repo = Path(__file__).resolve().parents[1]
source = repo / 'app/src/main/java/com/asterion/nexus'
ledger = repo / 'docs/nexus-corrective-ledger-20261207.json'
probe = '''package com.asterion.nexus;
import java.io.*;import java.nio.file.*;
public class LedgerProbe {
 public static void main(String[] args)throws Exception {
  File dir=Files.createTempDirectory("structured-real-ledger").toFile();String original=Files.readString(Path.of(args[0]));long start=System.nanoTime();
  try(NexusStructuredStore store=new NexusStructuredStore(dir);Reader captured=store.capture(new StringReader(original))){
    NexusStructuredProjection.parse(NexusStructuredProjection.Format.JSON,captured,store::append,()->false);
    var result=store.interpretation(NexusStructuredProjection.Format.JSON);StringBuilder rebuilt=new StringBuilder();long at=0;
    while(at<store.rawCount()){String page=store.rawPage(at);if(page.isEmpty())throw new AssertionError("No source progress");rebuilt.append(page);at+=page.length();}
    if(!original.contentEquals(rebuilt))throw new AssertionError("Source mismatch");
    if(store.interpretation(NexusStructuredProjection.Format.JSON)!=result)throw new AssertionError("Stable interpretation recomputed");
    long facts=0;for(long page=0;page<store.pages();page++)facts+=store.page(page).size();if(facts!=store.factCount())throw new AssertionError("Fact coverage mismatch");
    if(result.layout()!=NexusStructuredProjection.Layout.RECORDS)throw new AssertionError("Unexpected ledger interpretation "+result);
    System.out.printf("Actual corrective ledger: %,d UTF-16 source units, %,d exact facts, %,d pages, whole-source layout %s, exact reconstruction, %.2f sec%n",store.rawCount(),facts,store.pages(),result.layout(),(System.nanoTime()-start)/1e9);
  }finally{for(File f:dir.listFiles())f.delete();dir.delete();}
 }
}'''
with tempfile.TemporaryDirectory(prefix='nexus-real-ledger-probe-') as scratch:
    scratch = Path(scratch)
    java = scratch / 'LedgerProbe.java'
    java.write_text(probe)
    subprocess.run([os.environ.get('JAVAC', 'javac'), '-d', str(scratch), str(source/'NexusStructuredProjection.java'), str(source/'NexusStructuredStore.java'), str(java)], check=True)
    subprocess.run(['java','-cp',str(scratch),'com.asterion.nexus.LedgerProbe',str(ledger)],check=True)
