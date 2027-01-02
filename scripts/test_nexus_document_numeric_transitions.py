#!/usr/bin/env python3
"""Exercise actual independent report arithmetic against exact source anchors.
No trained model, owner originals, APK or external service is involved."""
import os
import subprocess
import tempfile
from pathlib import Path
repo = Path(__file__).resolve().parents[1]
source = repo / 'app/src/main/java/com/asterion/nexus/NexusDocumentComprehensionCore.java'
report = repo / 'docs/NEXUS-CONSOLIDATION-20270102.md'
program = '''package com.asterion.nexus;
import java.nio.file.*;import java.util.*;
public class TransitionActualProbe {
 public static void main(String[] args)throws Exception {
   List<String> lines=Files.readAllLines(Path.of(args[0]));
   String[][] checks={{"Calculate the difference in E05 false observations.","Difference (second minus first): -21."},
     {"Calculate the percentage decrease in E05 false observations.","Relative change: -100%"}};
   for(String[] check:checks){
     var output=NexusDocumentComprehensionCore.analyze(target->{for(int i=0;i<lines.size();i++){
       var stream=new NexusDocumentComprehensionCore.Sentences(i,"Report line "+(i+1),"native_text",target);
       stream.accept(lines.get(i));stream.finish();}},check[0],null,NexusDocumentComprehensionCore.Detail.BRIEF,1<<20,null,()->{});
     if(!output.text().contains(check[1]))throw new AssertionError(output.text());
     boolean exact=false;
     for(var a:output.citations()){
       String line=lines.get(a.section());int begin=line.offsetByCodePoints(0,(int)a.startCodePoint()),end=line.offsetByCodePoints(0,(int)a.endCodePoint());
       if(!line.substring(begin,end).equals(a.source()))throw new AssertionError("Citation escaped original report");
       if(a.source().equals("40 irregular negatives false observations 21→0"))exact=true;
     }
     if(!exact)throw new AssertionError("Missing exact independently witnessed transition");
     System.out.println("PASS actual report calculation: "+check[1]+" · "+output.sections()+" sections, "+output.sourceCodePoints()+" source points");
   }
 }
}'''
with tempfile.TemporaryDirectory(prefix='nexus-real-transition-') as scratch:
    scratch = Path(scratch)
    harness = scratch / 'TransitionActualProbe.java'
    harness.write_text(program)
    subprocess.run([os.environ.get('JAVAC', 'javac'), '-d', str(scratch), str(source), str(source.with_name('NexusDocumentDialogue.java')), str(source.with_name('NexusDocumentMeasureLedger.java')), str(harness)], check=True)
    subprocess.run([os.environ.get('JAVA','java'),'-cp',str(scratch),'com.asterion.nexus.TransitionActualProbe',str(report)],check=True)
