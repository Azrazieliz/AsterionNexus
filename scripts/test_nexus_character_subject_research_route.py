#!/usr/bin/env python3
"""The Character landing must use the exact retained durable research job."""
from pathlib import Path
src=Path(__file__).resolve().parents[1]/"app/src/main/java/com/asterion/nexus"
read=lambda name:(src/name).read_text()
screen=read("NexusNativeResearchActivity.kt")
wire=read("NexusNativeResearchContinuation.kt")
jobs=read("NexusNativeAcquisitionJobs.kt")
assert 'fun characterReferences(c:Context):Intent=' in screen
assert 'else if(!isCharacterEntry)chooseSetup(automatic=true)' in screen
assert 'subject.id->NexusNativeResearchContinuation.CHARACTER_SUBJECT' in screen
assert 'NexusNativeAcquisitionJobs.enqueueResearch(this,file,g,uri,pk,hk,deps,calUri,cal,objective)' in screen
assert 'Construct approved Characters' in screen
assert 'if(mode=="update-characters")' in wire
assert 'if(objective.mode=="update-characters")q.put("series",objective.reference)' in wire
assert 'else actual.getString("reference")==objective.reference' in wire
assert 'if(objective.usesCharacterSubject)' in jobs
assert 'NexusNativeResearchContinuation.characterWebOnly(actual.sources.isEmpty(),actual.research)' in jobs
assert 'NexusNativeResearchContinuation.characterWebOnly(g.sources.isEmpty(),g.research)' in jobs
