#!/usr/bin/env python3
"""Compile the two source-authorized owner K02 files into native writer inputs.

No private image/PDF source, signing key, model download, or generated output
is bundled. The device signs and reopens these exact compiled records under its
existing local Knowledge authority. The compiler binds constraints to the
actual selected concepts; only a compatible acquired producer can realize them.
"""
from __future__ import annotations
import argparse
import csv
import gzip
import hashlib
import json
import re
import sys
import uuid
from copy import deepcopy
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "vendor/asterion-format"))
from asterion.knowledge_providers import (Assembly, KnowledgeProvider, C, V, I, G, Q, R, L, T, Map, Len,
    Both, Program, Require, ordinary_contract, validate_taxonomy, pools_for_taxonomy)
from asterion.owned.contracts import Budget, canonical
from asterion.owned.creator import WorkItem

SOURCE = ROOT / "spec/methodologies/k02-owner"
ASSETS = ROOT / "app/src/main/assets/nexus-owner-methodologies"
PINS = {
    "CC-graph.json": "038839efbf5a2a79275633f4d9112b6f295d5829a0ba2665043792925f13eb91",
    "CC-taxonomy.md": "686a8c26d64243e60601bad929a0e43f715ed9549743c57ddd6b332f08e8de87",
    "TC-atoms.tsv": "0fd57e1296fc536761e277d829e5d77b73b9ed4b06c1d8bfb041ca9020597aaa",
}
# Independent stable identities, not part of the creator's creative vocabulary.
NAMESPACES = {"character": "526907ae-5640-49d5-94c1-10ae1cf28836",
              "theme": "898739a6-7dc7-478f-937a-a1eeadd4d047"}
SOURCE_PROVENANCE = {
    "character": {"repository": "Azrazieliz/AsterionArt",
        "revision": "27bf07f996cb5c5031080c47415a1351d7e838f0",
        "inputs": {
            "spec/methodologies/concepts_full_v3.md": "93b83879159fe40d6a8438384dc28df78c1e6bbabf7c8d11ccbde8db2e7e1299",
            "spec/taxonomies/character_v4_authored_overlay.json": "727ebab765a9010bb611ca8d5fd751dedf8137824489c048421bd6b7124f7b23",
        },
        "methodologyRevision": 3},
    "theme": {"methodologyRevision": 1},
}


def read(name):
    value = (SOURCE / name).read_bytes()
    if hashlib.sha256(value).hexdigest() != PINS[name]:
        raise ValueError(f"{name}: exact authorized taxonomy has changed")
    return value


def character_taxonomy():
    graph = json.loads(read("CC-graph.json"))
    document = read("CC-taxonomy.md").decode("utf-8")
    headings = list(re.finditer(r"^#### ((?:SC|MK|T)\d+) · (.*?) · (.*?)\s*$", document, re.M))
    records = {}
    for i, heading in enumerate(headings):
        identity, name, disposition = heading.groups()
        end = headings[i+1].start() if i+1<len(headings) else len(document)
        body = document[heading.end():end]
        # Branch/topic headings after the last definition are not part of
        # that concept. Keep every authored definition byte-for-byte inside
        # its own original source boundary and retain the original catalogue.
        marker = re.search(r"^#{1,3}\s", body, re.M)
        if marker:
            body = body[:marker.start()]
        if identity in records or not body.strip():
            raise ValueError(f"Duplicate or empty authored definition: {identity}")
        records[identity] = {"id":identity,"name":name,"disposition":disposition,
            "sourceBody":body.strip(),"sourceSha256":PINS["CC-taxonomy.md"],
            "definitionSha256":hashlib.sha256(body.strip().encode()).hexdigest()}
    active=set(graph["activeIds"]); variants=set(graph["fixedVariantMap"])
    exact={k:v for k,v in records.items() if k.startswith("SC")}
    tools={k:v for k,v in records.items() if k.startswith("MK")}
    topology={k:v for k,v in records.items() if re.fullmatch(r"T\d+",k)}
    if (len(active),len(variants),len(exact),len(graph["roots"]),len(graph["nodes"])-len(graph["roots"]),
            len(graph["domains"]),len(graph["aliases"]),len(graph["qualifiers"]),len(tools),len(topology)) != (470,16,486,18,74,12,59,3,60,23):
        raise ValueError("The complete exact Character registry roster is missing")
    if set(exact)!=active|variants or active&variants:
        raise ValueError("Character active/variant identity mismatch")
    definitions = {}
    for identity, record in exact.items():
        # The complete definition remains retrievable as sourceBody. The
        # operative concept fragment contains its exact semantic paragraphs,
        # not a guessed weighted tag or a generated visual identity.
        section=re.search(r"^\*\*Core identity and distinguishing vocabulary\*\*\s*(.*?)^\*\*Intrinsic body materialization\*\*",record["sourceBody"],re.M|re.S)
        semantic=section.group(1).strip() if section else record["sourceBody"]
        definitions[identity]={**record,"kind":"leaf","canonical":True,"selectable":True,
            "delegatedEligible":identity in active,
            "fragment":{"id":identity,"name":record["name"],"semanticDefinition":semantic,
                "definitionSha256":record["definitionSha256"]},
            "constructionOperations":["methodology.bind-concept"]}
    domains=[{"id":identity,**row,"kind":"view"} for identity,row in graph["domains"].items()]
    aliases=[{"id":f"alias-{index+1:03d}",**row} for index,row in enumerate(graph["aliases"])]
    taxonomy={"roots":graph["roots"],"nodes":graph["nodes"],"entries":definitions,
        "domains":domains,"aliases":aliases,"qualifiers":graph["qualifiers"],
        "fixedVariantMap":graph["fixedVariantMap"],"internalTools":{"materialization":tools,"topology":topology},
        "source":{"graphSha256":PINS["CC-graph.json"],"definitionsSha256":PINS["CC-taxonomy.md"],
                  **SOURCE_PROVENANCE["character"]}}
    validate_taxonomy(taxonomy)
    if set(pools_for_taxonomy(taxonomy)["all"])!=active:
        raise ValueError("Character delegated active population is not exact")
    return taxonomy


def theme_taxonomy():
    rows=list(csv.DictReader(read("TC-atoms.tsv").decode("utf-8").splitlines(),delimiter="\t"))
    if len(rows)!=2400 or len({r["id"] for r in rows})!=2400 or len({r["atom"] for r in rows})!=2400:
        raise ValueError("The ordered exact Theme vocabulary is missing")
    roots=[]; nodes={}; entries={}; domains={}; families={}
    for n,row in enumerate(rows,1):
        atom,identity,domain,family=row["atom"],row["id"],row["domain"],row["family"]
        if identity!=f"TA-{n:04d}" or len(atom.split())!=1:
            raise ValueError("Exact source Theme identity/order is not admissible")
        if domain not in domains:
            did=f"domain-{len(domains)+1:02d}"
            domains[domain]=did;roots.append(did)
            nodes[did]={"name":domain,"children":[],"leaves":[]}
        did=domains[domain]
        if (domain,family) not in families:
            fid=f"family-{len(families)+1:03d}"
            families[(domain,family)]=fid
            nodes[fid]={"name":family,"children":[],"leaves":[]}
            nodes[did]["children"].append(fid)
        fid=families[(domain,family)]
        nodes[fid]["leaves"].append(identity)
        entries[identity]={"id":identity,"name":atom,"domain":domain,"family":family,
            "kind":"leaf","canonical":True,"selectable":True,
            "fragment":{"id":identity,"name":atom},"constructionOperations":["methodology.bind-concept"]}
    if len(domains)!=21 or len(families)!=105:
        raise ValueError("Theme domain/family roster changed")
    result={"roots":roots,"nodes":nodes,"entries":entries,
        "source":{"orderedVocabularySha256":PINS["TC-atoms.tsv"],**SOURCE_PROVENANCE["theme"]}}
    validate_taxonomy(result)
    return result


# The source is expressed through the portable native program vocabulary,
# not through magic Kotlin title matching. These constraints are input
# contracts for acquired production; they do not claim a finished drawing,
# artistic competence, or an inferred identity.
def authored_method(which):
    ns=NAMESPACES[which]
    if which=="character":
        taxonomy=character_taxonomy()
        title="Character Creation"
        output={"kind":"integrated-character-board","boardsPerIndividual":1,
            "femaleOriginal":True,"background":"white","views":[
                {"id":"front","yawDegrees":0},{"id":"profile","yawDegrees":90},{"id":"rear","yawDegrees":180}],
            "neutralPosture":True,"neutralExpression":True,"consistentIdentityAcrossViews":True,
            "visualStyle":"refined anime or manhwa","retention":{"profile":"K01","classification":"Original"},
            "excludeNonvisualIdentityFields":["name","personality","biography","occupation","narrativeRole","fictionalHistory"],
            "identityTests":["face geometry independent of hair","cranial and hair structure across views",
                "coherent body proportions independent of ornaments","same-trait population individuality"],
            "constructionRules":["all selected concepts embodied intrinsically","independent identity per individual",
                "reciprocal and higher-order integration","same-style and same-trait comparison",
                "no automatically added concepts or preset designs"]}
        policy={"allowedKinds":["fixed","constrained"],"minimumTerms":2,"defaultPopulation":5,
            "maximumRepairs":0,"selectionOnly":True,"distinctWithinCandidate":False,
            "variationScope":"body-intrinsic independent visual identity"}
        controls={}
        rules={"selection":"The selected exact stable concept occurrences remain distinct by slot, including intentional repetition.",
               "independence":"Conceive each individual independently. Preserve previous designs only for visual identity comparison.",
               "fusion":"Invent reciprocal and higher-order body-intrinsic relationships rather than an additive costume or concept checklist.",
               "board":"One white-background integrated board per individual, true front / 90-degree profile / rear, neutral posture and expression.",
               "identity":"Different faces and builds even after hair colour, costumes and concept cues are removed. Retain the original as K01 without invented personal history."}
        interpretation=None
    else:
        taxonomy=theme_taxonomy();title="Theme Creation"
        policy={"allowedKinds":[],"minimumTerms":0,"maximumTerms":0,"fixedCount":5,"defaultPopulation":5,
            "maximumRepairs":0,"automaticDraw":{"minimumAtoms":6,"maximumAtoms":15,"population":5},
            "variationScope":"visible-composition"}
        output={"kind":"written-theme","readOnly":True,"retention":{"profile":"K03","independentOfRendering":True},
            "constructionRules":["visible events and visual relationships, not fictional plot or history",
                "the internal draw remains frozen, independent of direction and reference",
                "each heavy atom describes a unified distinct entity","molecules relate ordinary or heavy entities",
                "nonexclusive constituents; no fixed count or compulsory exhaustive pairing",
                "materially distinct visual arrangements, preserving direction and any reference relationships"]}
        controls={key:{"name":label,"minimum":-100,"maximum":100,"default":"X","autonomous":True,
            "calibration":{"kind":"source-polynomial","coefficients":[0,1,0],"sourceRevision":PINS["TC-atoms.tsv"]}}
            for key,label in (("B","Badassness"),("E","Eroticism"),("D","Dynamism"))}
        rules={"direction":"Use B, E, D and binding keywords; explicit zero stays zero while X delegates. Values are continuous directions.",
               "draw":"Draw a fresh 6–15 atom set internally for each of five results. A failed realization may not reroll its chosen terms.",
               "cast":"Exactly one male and at least one female; preserve an explicitly specified female count.",
               "reference":"Optional reference automatically changes directed to combined creation. Read actual visual relationships without inheriting incidental identity or style.",
               "molecule":"Heavy atoms form unified entities, variable nonexclusive constituents; molecules establish meaningful relationships between ordinary or heavy entities.",
               "delivery":"Five distinct read-only written Themes, each independently retainable as K03 before any rendering."}
        interpretation={"schema":"asterion.theme-interpretation-authority/1","relations":{},"componentMembership":"shared",
            "automaticDraw":deepcopy(policy["automaticDraw"]),
            "constructionPolicy":{"componentMembership":"shared","rules":output["constructionRules"],
                "castRoles":[{"field":"sex","value":"male","minimum":1,"maximum":1},
                             {"field":"sex","value":"female","minimum":1}]},
            "scoreControls":{key:{"label":row["name"],"minimum":-100,"maximum":100}
                for key,row in controls.items()}}
    method={"authority":ns,"purpose":{"title":title,"description":output["kind"],
        "source":SOURCE_PROVENANCE[which],"methodologyRules":rules},"taxonomy":taxonomy,"selectionPolicy":policy,
        "controls":controls,"integration":{"mode":"authored-validation-population"},
        "differentiation":{},"rules":{k:{"title":k.capitalize(),"description":v} for k,v in rules.items()},
        "taskContext":{"output":output},"laboratoryInputs":[],
        "laboratory":{"title":title,"hideInstruction":True,"onlyCreationAction":True,
            "producerRole":"asterion:native/construction" if which=="character" else "asterion:native/theme-construction",
            "presentation":"theme-plan" if which=="theme" else "independent-native-production",
            **({"producerProfile":"E01","producerOperation":"produce/image"} if which=="character" else {})}}
    if interpretation:
        method["themeInterpretation"]=interpretation
    # Integrity predicates refer to actual construction data and its bound slots.
    # Their passing is never independent artistic acceptance.
    expected=Map(G(I("/context"),"/bindings"),R(slot=G(V("item"),"/slot"),identity=G(V("item"),"/identity")))
    method["invariants"]={"exact-inputs":{"scope":"authored-native-construction","authority":ns,
        "evidence":[PINS["CC-taxonomy.md"] if which=="character" else PINS["TC-atoms.tsv"]],
        "predicate":Both(Q("eq",G(I("/native"),"/conceptOccurrences"),expected),
            Q("eq",G(I("/native"),"/output"),C(output)))}}
    return method


class OwnerAssembly(Assembly):
    def identity(self, label):
        # The namespace was allocated once for the authored file. Rebuilds
        # retain its per-label identity registry deterministically instead of
        # treating an unchanged source as a new independent authored object.
        if label not in self.identities:
            material=hashlib.sha256((self.namespace+"\0"+label).encode()).digest()[:16]
            self.identities[label]=self.namespace+":"+str(uuid.UUID(bytes=material,version=4))
        return self.identities[label]


def compile_method(which):
    method=authored_method(which)
    ns=method["authority"]
    budget=Budget(256 << 20, 2_000_000_000, 256 << 20)
    item=WorkItem(method["purpose"]["title"],"K02","original",None,(),ns,
        "owner-authored-source",("native-source-integrity",),{"export_policy":{"scope":"private","publication":False}},0)
    assembly=OwnerAssembly(item,budget,ns)
    # This operation binds real selected concept fragments into the joint
    # construction source. It performs no simulated visual realization.
    assembly.program("methodology.bind-concept",Program(Require(
        Q("ne",G(I("/state"),"/fragment",C(None)),C(None)),
        R(native=G(I("/state"),"/fragment"),receiverModified=C(False)),"exact-owner-concept-fragment")),
        ordinary_contract("methodology","bind-concept",["state"],["native","receiverModified"]))
    selected=G(I("/state"),"/selectedBindings")
    complete=R(conceptOccurrences=Map(selected,R(slot=G(V("item"),"/slot"),identity=G(V("item"),"/identity"))),
        conceptMaterialization=Map(selected,G(V("item"),"/native/fragment")),
        output=C(method["taskContext"]["output"]), seed=G(I("/state"),"/seed"),
        exactPreviousIndividuals=G(I("/state"),"/populationHistory",C([])),
        authoredControls=G(I("/state"),"/controls",C({})),
        creativeRealizationRequired=C(True))
    assembly.program("methodology.construct",Program(R(native=complete,receiverModified=C(False))),
        ordinary_contract("methodology","construct",["state"],["native","receiverModified"]),creative=True)
    KnowledgeProvider("K02",lambda *args:[])._methodology(assembly,method,{},item,[],None,budget)
    assembly.data["methodology"]=method
    profile=assembly.object("asterion.profile","asterion:profile",{"content":assembly.content,"data":assembly.data,"operations":assembly.operations})
    native=assembly.finish()
    exports={**native["exports"],"asterion.profile":{"object":profile,**native["profile_export"]}}
    return {"namespace":ns,"profile":"K02","records":native["records"],"chunks":native["chunks"],
        "exports":exports,"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,default=ASSETS)
    parser.add_argument("--check",action="store_true",help="Verify authoritative exact data without writing compiled assets")
    args=parser.parse_args()
    if args.check:
        for which in NAMESPACES:
            method=authored_method(which);print(which,len(method["taxonomy"]["entries"]))
        return
    args.output.mkdir(parents=True,exist_ok=True)
    manifest={"schema":"nexus.owner-methodology-bundle/1","sources":PINS,"packages":[]}
    for which in NAMESPACES:
        value=compile_method(which)
        raw=json.dumps(value,ensure_ascii=False,separators=(",",":"),sort_keys=True).encode()
        compressed=gzip.compress(raw,compresslevel=9,mtime=0)
        for previous in args.output.glob(which+".json.gz*"):
            previous.unlink()
        chunks=[]
        for i,offset in enumerate(range(0,len(compressed),128<<10)):
            data=compressed[offset:offset+(128<<10)]
            filename=f"{which}.json.gz.{i:04d}"
            (args.output/filename).write_bytes(data)
            chunks.append({"asset":filename,"bytes":len(data),"sha256":hashlib.sha256(data).hexdigest()})
        manifest["packages"].append({"source":which,"namespace":NAMESPACES[which],"chunks":chunks,
            "compressedBytes":len(compressed),"compressedSha256":hashlib.sha256(compressed).hexdigest(),
            "bytes":len(raw),"sha256":hashlib.sha256(raw).hexdigest()})
        print(which,"native writer input",len(raw),"bytes", "compressed",len(compressed),"chunks",len(chunks))
    (args.output/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")

if __name__=="__main__":
    main()
