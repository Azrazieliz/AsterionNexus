#!/usr/bin/env python3
"""Compile the nine owner-authorized K02 files into native writer inputs.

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
from functools import lru_cache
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
              "theme": "898739a6-7dc7-478f-937a-a1eeadd4d047",
              "outfit":"6b8713b3-5fc0-432a-adbc-d69377db0985",
              "weapon":"f2252233-c3f2-4c36-a86b-826f7c12fca0",
              "creature":"d660abdf-381e-43bc-9b6b-d7b620ed4992",
              "transformation":"64c58f23-65e0-4370-80a7-9842ba960e6c",
              "mutation":"6c822019-0b27-44f7-9743-85e27fd945c4",
              "alternateuniverse":"cc63fb42-8897-4a2d-b1ef-d14f455883aa",
              "feminisation":"620d1126-b8a5-4ebf-bf64-787c2241bdb5"}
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


def legacy_character_taxonomy():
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


def legacy_theme_taxonomy():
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
def legacy_authored_method(which):
    ns=NAMESPACES[which]
    if which=="character":
        taxonomy=legacy_character_taxonomy()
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
        taxonomy=legacy_theme_taxonomy();title="Theme Creation"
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

# Exact authoring archive, not a reference document or generated design.
CONSOLIDATED = SOURCE / "consolidated-20270101"
ARCHIVE_SHA="d78577d33f8159622e3892ebe1164f8adf609ac635fe9d8b6ba347699bc6ba05"
CONSOLIDATED_PINS={
    "Character-graph.json":"8b860f6cd53f0e2d6b7acb0f1452eabe75689c8aafdd7294f6fd23728707dcef",
    "Theme-atoms.tsv":"b875d5616dd670b2fe75a76e569bcc6f99d822b30ad69f3bedce2c8d60f489f4",
    "Methods.json":"177ae0dee454ffb5d7e2e1ed7f05cf10205801b91fc076fb16d9c3d65f6d2f46",
    "Records.json.gz":"68540c5869fe0762fc3a849a0e2106ea22bfeef65b6f29650542adbf2bea6bae",
    "Method-sections.json":"79461ed789af1f103e80fe05c494e752db549e94072993692b72601e6185269e",
    "Inventory.tsv":"652120955903a637598cbfc873af668a03a3d5f764b640a7b7cf4d785c8fd83c",
}
PRIOR_PACKAGES={
    "character":"157979a936b5c9795a75a4c896d2182e1b258c847cc359d640818f6d06103fd9",
    "theme":"065b5123251e2bb6f9edd4ccdbfe75fbc69cb0b15286c0f8867da4ad331624a9",
}
METHOD_NAMES={"character":"Character","outfit":"Outfit","weapon":"Weapon","creature":"Creature",
    "transformation":"Transformation","mutation":"Mutation","alternateuniverse":"Alternate Universe","feminisation":"Feminisation","theme":"Theme"}
SECTION_KEYS={k:(v.lower().replace(" ","-")+"-creation" if k!="feminisation" else "feminisation") for k,v in METHOD_NAMES.items()}
COUNTS={"character":498,"outfit":901,"weapon":713,"creature":424,"transformation":427,"mutation":101,
    "alternateuniverse":325,"feminisation":0,"theme":2592}

@lru_cache(maxsize=None)
def consolidated_bytes(name):
    raw=(CONSOLIDATED/name).read_bytes()
    if hashlib.sha256(raw).hexdigest()!=CONSOLIDATED_PINS[name]:
        raise ValueError(f"{name}: consolidated authored source changed")
    return raw

@lru_cache(maxsize=1)
def source_records():
    raw=gzip.decompress(consolidated_bytes("Records.json.gz"))
    expected=""+hashlib.sha256(raw).hexdigest()
    if expected!=RECORDS_EXACT_SHA:
        raise ValueError("Exact consolidated original definitions changed")
    return json.loads(raw)

RECORDS_EXACT_SHA="6f355e0dbf866e8a0f9fba66937e25c1670586ba92e49ae7f54f4e6442e0fc0a"

def authored_entries(which):
    all_records=source_records()
    membership=json.loads(consolidated_bytes("Methods.json"))[METHOD_NAMES[which]]["members"]
    if len(set(membership))!=len(membership):
        raise ValueError(f"{which}: duplicate membership")
    selected={identity:all_records[identity] for identity in membership}
    if any(METHOD_NAMES[which] not in r["methods"] or r["id"]!=identity for identity,r in selected.items()):
        raise ValueError(f"{which}: unregistered authored membership")
    return selected

def definition_entry(rec):
    identity=rec["id"];body=rec["body"];related=rec["related"]
    original=source_records()[related] if related else None
    if original is not None and (original["id"]!=related or original["kind"]=="Linked"):
        raise ValueError(f"{identity}: related record is not an exact source identity")
    source_hash=hashlib.sha256(body.encode()).hexdigest()
    fragment={"id":identity,"name":rec["name"],"semanticDefinition":body,"definitionSha256":source_hash,
        "authoredPath":rec["path"],"definitionKind":rec["kind"]}
    if original:
        # A linked application is not another base identity. Carry the exact
        # shared definition AND the authored local consequence. Never resolve
        # through a display name, fuzzy search, or an accidental same-name leaf.
        fragment["relatedDefinition"]={"id":related,"name":original["name"],"sourceBody":original["body"],
            "definitionSha256":hashlib.sha256(original["body"].encode()).hexdigest()}
        fragment["localApplication"]=body
    return {"id":identity,"name":rec["name"],"sourceBody":body,"sourceSha256":RECORDS_EXACT_SHA,
        "definitionSha256":source_hash,"authoredPath":rec["path"],"authoredKind":rec["kind"],"related":related,
        **({"core":rec["core"]} if "core" in rec else {}),
        "kind":"leaf","canonical":True,"selectable":True,"fragment":fragment,"constructionOperations":["methodology.bind-concept"]}

def character_taxonomy():
    old=legacy_character_taxonomy()
    graph=json.loads(consolidated_bytes("Character-graph.json"))
    records=authored_entries("character")
    active=set(graph["activeIds"]);variants=set(graph["fixedVariantMap"])
    if (len(active),len(variants),len(graph["roots"]),len(graph["nodes"])-len(graph["roots"]),
            len(graph["domains"]),len(graph["aliases"]),len(graph["qualifiers"]))!=(482,16,18,74,12,59,3):
        raise ValueError("Expanded Character graph inventory")
    if set(old["entries"])-active-variants or graph["fixedVariantMap"]!=old["fixedVariantMap"]:
        raise ValueError("Historic Character identity removed or changed")
    entries={}
    for identity in sorted(active|variants):
        record=records[identity]
        if identity in old["entries"]:
            prior=old["entries"][identity]
            if prior["sourceBody"]!=record["body"] or prior["name"]!=record["name"]:
                raise ValueError(f"{identity}: old definition was changed")
            entries[identity]=deepcopy(prior)
            # Keep the existing definition and digest; the complete original
            # definition (not just the opening paragraph) enters construction.
            entries[identity]["fragment"]["semanticDefinition"]=record["body"]
        else:
            entries[identity]=definition_entry(record)
        entries[identity]["delegatedEligible"]=identity in active
    for toolset in old["internalTools"].values():
        for identity,prior in toolset.items():
            if prior["sourceBody"]!=records[identity]["body"] or prior["name"]!=records[identity]["name"]:
                raise ValueError(f"{identity}: internal construction tool changed")
    if set(records)!=active|variants|{i for t in old["internalTools"].values() for i in t}:
        raise ValueError("Unexpected Character membership")
    out={**old,"roots":graph["roots"],"nodes":graph["nodes"],"entries":entries,
        "domains":[{"id":i,**row,"kind":"view"} for i,row in graph["domains"].items()],
        "aliases":[{"id":f"alias-{n+1:03d}",**row} for n,row in enumerate(graph["aliases"])],
        "qualifiers":graph["qualifiers"],"fixedVariantMap":graph["fixedVariantMap"],
        "source":{**old["source"],"consolidatedArchiveSha256":ARCHIVE_SHA,"graphSha256":CONSOLIDATED_PINS["Character-graph.json"],
            "consolidatedRecordsSha256":RECORDS_EXACT_SHA}}
    validate_taxonomy(out)
    if set(pools_for_taxonomy(out)["all"])!=active:
        raise ValueError("Expanded Character selected pool changed")
    return out

def theme_taxonomy():
    rows=list(csv.DictReader(consolidated_bytes("Theme-atoms.tsv").decode().splitlines(),delimiter="	"))
    historic=list(csv.DictReader(read("TC-atoms.tsv").decode().splitlines(),delimiter="	"))
    if rows[:len(historic)]!=historic:
        raise ValueError("Historic Theme atom sequence changed")
    old=legacy_theme_taxonomy()
    roots=deepcopy(old["roots"]);nodes=deepcopy(old["nodes"]);entries=deepcopy(old["entries"])
    domains={nodes[i]["name"]:i for i in roots}
    families={(nodes[i]["name"],nodes[j]["name"]):j for i in roots for j in nodes[i]["children"]}
    for n,row in enumerate(rows[len(historic):],len(historic)+1):
        atom,identity,domain,family=row["atom"],row["id"],row["domain"],row["family"]
        if identity!=f"TA-{n:04d}" or len(atom.split())!=1 or domain not in domains:
            raise ValueError("Consolidated Theme identity/order")
        did=domains[domain]
        if (domain,family) not in families:
            fid=f"family-{len(families)+1:03d}"
            families[(domain,family)]=fid;nodes[fid]={"name":family,"children":[],"leaves":[]};nodes[did]["children"].append(fid)
        nodes[families[(domain,family)]]["leaves"].append(identity)
        entries[identity]={"id":identity,"name":atom,"domain":domain,"family":family,
            "kind":"leaf","canonical":True,"selectable":True,"fragment":{"id":identity,"name":atom},
            "constructionOperations":["methodology.bind-concept"]}
    if (len(entries),len({x["name"] for x in entries.values()}),len(domains),len(families))!=(2592,2592,21,117):
        raise ValueError("Consolidated Theme inventory")
    out={**old,"nodes":nodes,"entries":entries,"source":{**old["source"],"consolidatedArchiveSha256":ARCHIVE_SHA,
        "orderedVocabularySha256":CONSOLIDATED_PINS["Theme-atoms.tsv"]}}
    validate_taxonomy(out)
    return out

def ordinary_taxonomy(which):
    records=authored_entries(which)
    roots=[];nodes={};paths={};entries={}
    for identity,rec in records.items():
        parent=None
        for component in rec["path"].split(" / "):
            path=(parent,component)
            if path not in paths:
                # Name-independent object identity remains stable when new
                # siblings are added; full path defines this scoped view.
                key="branch-"+hashlib.sha256(json.dumps(path,ensure_ascii=False).encode()).hexdigest()[:24]
                paths[path]=key;nodes[key]={"name":component,"children":[],"leaves":[]}
                if parent is None:roots.append(key)
                else:nodes[parent]["children"].append(key)
            parent=paths[path]
        nodes[parent]["leaves"].append(identity);entries[identity]=definition_entry(rec)
    out={"roots":roots,"nodes":nodes,"entries":entries,"source":{"consolidatedArchiveSha256":ARCHIVE_SHA,
        "recordsSha256":RECORDS_EXACT_SHA,"methodMembershipSha256":CONSOLIDATED_PINS["Methods.json"]}}
    validate_taxonomy(out)
    return out

def source_slot(identity,label,required=False,multiple=False):
    contract=ordinary_contract("character","correspondence",["feature","representation"],
        ["feature","correspondences","receiverModified","authority"],nullable=["representation"])
    return {"id":identity,"label":label,"required":required,"multiple":multiple,"profileObject":True,
        "requiresQuery":True,"semanticRole":"asterion:character/feature","requiredProfile":"K01",
        "requiredOperation":"character.correspondence","requiredContract":contract,
        "sourcePointer":"/payload/data/character"}

def authored_method(which):
    sections=json.loads(consolidated_bytes("Method-sections.json"))[SECTION_KEYS[which]]
    spec=json.loads(consolidated_bytes("Methods.json"))[METHOD_NAMES[which]]
    authority=NAMESPACES[which]
    if which in ("character","theme"):
        method=legacy_authored_method(which)
        method["taxonomy"]=character_taxonomy() if which=="character" else theme_taxonomy()
    else:
        population=10 if which in ("outfit","weapon") else 1 if which in ("feminisation","transformation","mutation") else 5
        selection_minimum=0 if which in ("feminisation","outfit","alternateuniverse") else 1
        allowed=[] if which=="feminisation" else ["fixed","constrained"]
        policy={"allowedKinds":allowed,"minimumTerms":selection_minimum,"defaultPopulation":population,
            "maximumRepairs":0,"variationScope":"source-authored independently realized visual design"}
        if which in ("transformation","mutation"):
            policy["allowedCounts"]=[1,5]
        else:
            policy["fixedCount"]=population
        if which=="feminisation":policy["maximumTerms"]=0
        # Distinguish the authored typed creative direction from an art-quality
        # weighting. The native producer receives the exact raw control value;
        # no universal artistic response curve is manufactured.
        controls={key:{"name":key,"minimum":c["minimum"],"maximum":c["maximum"],"default":"X","autonomous":True,
            "calibration":{"kind":"source-polynomial","coefficients":[0,1,0],"sourceRevision":sections["sha256"]}}
            for key,c in spec["controls"].items()}
        title=spec["title"][0].upper()+spec["title"][1:]
        kinds={"outfit":"integrated-outfit-board","weapon":"fictional-visual-prop-board","creature":"nonhumanoid-creature-board",
            "transformation":"linked-character-form","mutation":"linked-character-derivative","alternateuniverse":"alternate-world-character-design",
            "feminisation":"human-feminine-reinterpretation"}
        output={"kind":kinds[which],"background":"white" if which=="feminisation" else "neutral",
            "boardsPerIndividual":1,"retention":{"profile":"K01","classification":"Derivative"} if which in ("transformation","mutation","alternateuniverse","feminisation") else
            {"profile":"K01","classification":"Original"} if which=="creature" else {"profile":"Gallery","classification":"VisualAsset"},
            "actualRealizationRequired":True,"independentVisualEvaluationRequired":True,
            "semanticConstraints":sections["purpose"],"laboratoryChecks":sections["laboratory"].split("### Study",1)[0].strip()}
        # Weapon is a purely fictional illustrative prop. No physical
        # engineering, functional build specification or weapon operation.
        if which=="weapon":output["scope"]="nonfunctional fictional visual object design only"
        if which in ("transformation","mutation","alternateuniverse","feminisation"):
            output["retention"]["primarySourceSlot"]={"transformation":"parent","mutation":"parent","alternateuniverse":"characters","feminisation":"source"}[which]
        if which=="feminisation":
            output["canvas"]={"orientation":"portrait","aspect":[9,16],"alternate":"approved multiview"};output["refinementTarget"]=4.5
        source_slots={
            "outfit":[source_slot("wearer","Optional exact wearer and selected form")],
            "weapon":[source_slot("wearer","Optional exact character source")],
            "creature":[source_slot("characterRelationship","Optional exact character relationship")],
            "transformation":[source_slot("parent","Exact starting character form",True),source_slot("contributingForms","Optional existing contributing forms",False,True)],
            "mutation":[source_slot("parent","Exact immediate parent",True),source_slot("original","Exact retention reference",True)],
            "alternateuniverse":[source_slot("characters","Exact original characters",True,True)],
            "feminisation":[source_slot("source","Exact entity or transformation from Knowledge")]
        }[which]
        method={"authority":authority,"purpose":{"title":title,"description":output["kind"]},"taxonomy":ordinary_taxonomy(which),
            "selectionPolicy":policy,"controls":controls,"integration":{"mode":"authored-validation-population"},
            "differentiation":{},"rules":{},"taskContext":{"output":output},"laboratoryInputs":[],
            "sourceSlots":source_slots,"laboratory":{"title":title,"hideInstruction":True,"onlyCreationAction":True,
            "producerRole":"asterion:native/construction","producerProfile":"E01","producerOperation":"produce/image",
            "presentation":"independent-native-production"}}
        if which in ("transformation","mutation"):
            method["laboratory"]["parameterControls"]=[{"id":"count","label":"Production","type":"choice",
                "options":[{"label":"Directed (one)","value":1},{"label":"Explore (five)","value":5}],"default":1}]
        if which=="feminisation":
            method["laboratoryInputs"]=[{"id":"source","label":"Or original source image","acceptedMimeTypes":[
                "image/png","image/jpeg","image/webp","image/gif","image/bmp","image/x-ms-bmp"],
                "required":False,"multiple":False,"maxBytes":9223372036854775807,"nativeRoles":["source"]}]
            method["sourceRequirements"]={"originalAlternative":{"slot":"source","inputRole":"source"}}
            method["laboratory"]["parameterControls"]=[{"id":"boardPresentation","label":"Presentation","type":"choice","bindToConstruction":True,
                "options":[{"label":"Single full-body view","value":"single"},{"label":"Alternative multiview board","value":"multiview"}],"default":"single"}]
        if which=="transformation":
            method["sourceRequirements"]={"selectedGroup":{"identities":["TF001","TF002","TF003","TF004","TF005"],"minimum":1,"maximum":1},
                "conditionalFamily":{"identity":"TF004","slot":"contributingForms","primary":"parent","familyPath":"/identity/baseIdentity",
                    "formPath":"/identity/form","identityPath":"/identity/canonicalForm","requiredForms":["Base","Alter","Awakened","Berserker"]}}
        if which=="mutation":
            lock_roster={"input":"featureLocks","states":[{"id":x.lower(),"label":x} for x in
                ("Protected","Stable","Flexible","Open")]}
            method["sourceSlots"][0]["lockRoster"]=lock_roster
            method["sourceRequirements"]={"featureRoster":{"slot":"parent",**lock_roster},"lineage":{"parent":"parent","original":"original",
                "familyPath":"/identity/baseIdentity","identityPath":"/identity/canonicalForm"}}
        method["invariants"]={}
    if len(method["taxonomy"]["entries"])!=COUNTS[which]:
        raise ValueError(f"{which}: exact authored leaf count")
    source={"consolidatedArchiveSha256":ARCHIVE_SHA,"authoredMethodSha256":sections["sha256"],"recordsSha256":RECORDS_EXACT_SHA,
        "methodologyRevision":20270101}
    method["purpose"]["source"]={**method["purpose"].get("source",{}),**source}
    method["purpose"]["authoredPurposeAndRules"]=sections["purpose"]
    method["purpose"]["laboratoryChecks"]=sections["laboratory"]
    method["purpose"]["sourceDefinedTaxonomy"]=sections["sourceDefinedTaxonomy"]
    method["rules"]["owner-consolidated-purpose"]={"title":"Purpose and rules","description":sections["purpose"]}
    method["rules"]["owner-consolidated-laboratory"]={"title":"Laboratory checks","description":sections["laboratory"]}
    method["taskContext"]["output"]["authoredProcedureSha256"]=sections["sha256"]
    # Rules are producer inputs, not an external prompt, prebuilt design,
    # claimed score or hallucinated native quality evaluation.
    method["taskContext"]["output"]["authoredProcedure"]=sections["purpose"]
    method["taskContext"]["output"]["authoredValidation"]=sections["laboratory"].split("### Study",1)[0].strip()
    if which=="theme":
        for key,row in method["controls"].items():
            row["calibration"]["sourceRevision"]=sections["sha256"]
    # Preserve the old exact construction predicate while rebinding it to
    # the expanded signed output; this checks closure, not artistry.
    expected=Map(G(I("/context"),"/bindings"),R(slot=G(V("item"),"/slot"),identity=G(V("item"),"/identity")))
    method["invariants"]["exact-inputs"]={"scope":"authored-native-construction","authority":authority,
        "evidence":[sections["sha256"]],"predicate":Both(Q("eq",G(I("/native"),"/conceptOccurrences"),expected),
            Q("eq",G(I("/native"),"/output"),C(method["taskContext"]["output"])))}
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
        sourceEvidence=G(I("/state"),"/sourceEvidence",C({})),
        authoredControls=G(I("/state"),"/controls",C({})),
        creativeRealizationRequired=C(True))
    if any(row.get("bindToConstruction") for row in method["laboratory"].get("parameterControls",[])):
        from asterion.knowledge_providers import Merge
        complete=Merge(complete,R(authoredParameters=G(I("/state"),"/authoredParameters")))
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
    manifest={"schema":"nexus.owner-methodology-bundle/1","sources":PINS,"consolidatedSources":CONSOLIDATED_PINS,"archiveSha256":ARCHIVE_SHA,"packages":[]}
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
            **({"previousSourceSha256":PRIOR_PACKAGES[which]} if which in PRIOR_PACKAGES else {}),
            "compressedBytes":len(compressed),"compressedSha256":hashlib.sha256(compressed).hexdigest(),
            "bytes":len(raw),"sha256":hashlib.sha256(raw).hexdigest()})
        print(which,"native writer input",len(raw),"bytes", "compressed",len(compressed),"chunks",len(chunks))
    (args.output/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")

if __name__=="__main__":
    main()
