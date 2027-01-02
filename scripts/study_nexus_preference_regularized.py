#!/usr/bin/env python3
"""Independent, noncommercial research comparison; no model promotion.
Uses only locally supplied MovieLens 100K u.data and u.item, not demographics.
Source: GroupLens, Harper & Konstan (2015), DOI 10.1145/2827872.
Terms: https://files.grouplens.org/datasets/movielens/ml-100k/README
Two fixed lower-variance kernel alternatives are selected on earlier per-person
calibration only, then evaluated on 100 users disjoint from the two previous
study cohorts. No rating, user identifier, source data or parameters output.
"""
import argparse, hashlib, pathlib, shutil, subprocess, tempfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--research-root',type=pathlib.Path,required=True)
p.add_argument('--kotlin-jars',type=pathlib.Path,required=True)
a=p.parse_args()
for name,sha in {'u.data':'06416e597f82b7342361e41163890c81036900f418ad91315590814211dca490','u.item':'553841ebc7de3a0fd0d6b62a204ea30c1e651aacfb2814c7a6584ac52f2c5701'}.items():
    if hashlib.sha256((a.research_root/name).read_bytes()).hexdigest()!=sha:raise SystemExit('Exact independent source changed: '+name)
stdlib=sorted(a.kotlin_jars.glob('kotlin-stdlib-*.jar'))
if len(stdlib)!=1:raise SystemExit('Provide a single Kotlin stdlib version')
with tempfile.TemporaryDirectory(prefix='nexus-pref-regularized-') as name:
    td=pathlib.Path(name);source=td/'NexusObservedPreferenceRegressor.kt';fixture=td/'Fresh.kt';jar=td/'study.jar'
    shutil.copyfile(ROOT/'app/src/main/java/com/asterion/nexus/NexusObservedPreferenceRegressor.kt',source)
    shutil.copyfile(ROOT/'scripts/study_nexus_preference_regularized_fixture.kt',fixture)
    subprocess.run(['patch','--batch','--forward','-p0','-i',str(ROOT/'scripts/study_nexus_preference_regularized.patch')],cwd=td,check=True)
    subprocess.run(['java','-cp',str(a.kotlin_jars/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',str(stdlib[0]),'-d',str(jar),str(source),str(fixture)],check=True)
    subprocess.run(['java','-Xmx1g','-cp',str(jar)+':'+str(stdlib[0]),'com.asterion.nexus.FreshKt',str(a.research_root)],check=True)
