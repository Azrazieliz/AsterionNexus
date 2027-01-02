#!/usr/bin/env python3
"""Evaluate actual source report retrieval and exact citations, not invented QA.

This invokes the production source-bound comprehension core with no acquired
E07 runtime. It is intentionally not a general semantic competence benchmark.
Set JAVAC to a source compiler wrapper if needed.
"""
import os
import subprocess
import tempfile
from pathlib import Path
repo = Path(__file__).resolve().parents[1]
source = repo / 'app/src/main/java/com/asterion/nexus/NexusDocumentComprehensionCore.java'
report = repo / 'docs/NEXUS-CONSOLIDATION-20270101.md'
program = '''package com.asterion.nexus;
import java.nio.file.*;import java.util.*;
public class ReportContextProbe {
 public static void main(String[] args)throws Exception {
   List<String> lines=Files.readAllLines(Path.of(args[0]));
   String[][] checks={
      {"What remains unqualified for offline HTML?","no actual Android WebView or live route leakage qualification", "first"},
      {"What was fresh sketch precision and recall before and after?","precision 82.4742→82.2335%, recall 47.9042→48.5030%", "any"},
      {"Was a new APK produced by this branch?","No new APK requested or produced by this branch", "first"}
   };
   for(String[] check:checks){
     var output=NexusDocumentComprehensionCore.analyze(target->{
       for(int i=0;i<lines.size();i++){var stream=new NexusDocumentComprehensionCore.Sentences(i,"Report line "+(i+1),"native_text",target);stream.accept(lines.get(i));stream.finish();}
     },check[0],null,NexusDocumentComprehensionCore.Detail.BRIEF,1<<20,null,()->{});
     if(output.citations().isEmpty())throw new AssertionError(check[0]);
     for(var a:output.citations()){
       String line=lines.get(a.section());int begin=line.offsetByCodePoints(0,(int)a.startCodePoint()),end=line.offsetByCodePoints(0,(int)a.endCodePoint());
       if(!line.substring(begin,end).equals(a.source()))throw new AssertionError("Citation escaped original report");
     }
     boolean found=check[2].equals("first")?output.citations().get(0).source().contains(check[1]):output.citations().stream().anyMatch(a->a.source().contains(check[1]));
     if(!found)throw new AssertionError(output.text());
     System.out.println("PASS exact report reference: "+check[0]+" · "+check[2]+" · "+output.sections()+" sections, "+output.sourceCodePoints()+" source points");
   }
 }
}'''
with tempfile.TemporaryDirectory(prefix='nexus-real-report-') as scratch:
    scratch = Path(scratch)
    harness = scratch / 'ReportContextProbe.java'
    harness.write_text(program)
    subprocess.run([os.environ.get('JAVAC', 'javac'), '-d', str(scratch), str(source), str(source.with_name('NexusDocumentDialogue.java')), str(source.with_name('NexusDocumentMeasureLedger.java')), str(harness)], check=True)
    subprocess.run(['java','-cp',str(scratch),'com.asterion.nexus.ReportContextProbe',str(report)],check=True)
