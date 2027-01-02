#!/usr/bin/env python3
"""Reproduce source-authorized noncommercial anonymous MovieLens 100K study.
No downloader, demographics, dataset redistribution or persisted model.
GroupLens, Harper & Konstan (2015), doi:10.1145/2827872. No endorsement.
Terms: https://files.grouplens.org/datasets/movielens/ml-100k/README
Only the two specified verified files are read, never u.user.
"""
import argparse, hashlib, pathlib, subprocess, tempfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--research-root',type=pathlib.Path,required=True,help='authorized local unmodified MovieLens 100K files')
parser.add_argument('--kotlin-jars',type=pathlib.Path,required=True,help='directory containing Kotlin compiler, runtime and dependencies')
a=parser.parse_args()
exact={'u.data':'06416e597f82b7342361e41163890c81036900f418ad91315590814211dca490','u.item':'553841ebc7de3a0fd0d6b62a204ea30c1e651aacfb2814c7a6584ac52f2c5701'}
for name,sha in exact.items():
    if hashlib.sha256((a.research_root/name).read_bytes()).hexdigest()!=sha:raise SystemExit('Exact independent source changed: '+name)
stdlib=sorted(a.kotlin_jars.glob('kotlin-stdlib-*.jar'))
if len(stdlib)!=1: raise SystemExit('Provide a single Kotlin stdlib version')
with tempfile.TemporaryDirectory(prefix='nexus-pref-research-') as td:
    jar=pathlib.Path(td)/'study.jar'
    subprocess.run(['java','-cp',str(a.kotlin_jars/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',str(stdlib[0]),'-d',str(jar),str(ROOT/'app/src/main/java/com/asterion/nexus/NexusObservedPreferenceRegressor.kt'),str(ROOT/'scripts/study_nexus_preference_temporal_fixture.kt')],check=True)
    subprocess.run(['java','-Xmx512m','-cp',str(jar)+':'+str(stdlib[0]),'com.asterion.nexus.Study_nexus_preference_temporal_fixtureKt',str(a.research_root)],check=True)
