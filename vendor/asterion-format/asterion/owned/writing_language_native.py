"""Evidence-bound Writing locale selection and shared native inflection."""
from __future__ import annotations

from copy import deepcopy
from .construction_native import and_
from .contracts import OwnedFault
from .grammar import admitted_grammar, tree_schema
from .identification_native import keys
from .production_native import length
from .resolver_native import at, bind, branch, call, compare, const, function, get, record, require, var


def admitted_writing_languages(value,evidence,*,maximum_document_bytes,maximum_label_bytes):
    if not isinstance(value,dict) or set(value)!={"default","profiles"} or not isinstance(value["profiles"],dict) or not value["profiles"]:
        raise OwnedFault("invalid_profile","Writing language selection requires an authored locale catalog")
    if value["default"] is not None and value["default"] not in value["profiles"]:
        raise OwnedFault("invalid_profile","Default writing locale is outside the acquired language catalog")
    result={"default":value["default"],"profiles":{}}
    for locale,profile in value["profiles"].items():
        if (not isinstance(locale,str) or not locale or not isinstance(profile,dict)
                or not {"modelLanguage","calibration"}<=set(profile)<={"modelLanguage","calibration","grammar","morphology"}):
            raise OwnedFault("invalid_profile","Each writing locale needs an exact acquired model language and calibration")
        calibration=profile["calibration"]
        language=profile["modelLanguage"]
        if (not isinstance(language,str) or not language or not isinstance(calibration,dict)
                or calibration.get("independent") is not True or not calibration.get("revision") or not calibration.get("evidence")
                or not set(calibration["evidence"])<=set(evidence)):
            raise OwnedFault("unavailable_linguistic_calibration","Writing locale exceeds independently pinned language evidence",locale=locale)
        grammar=profile.get("grammar")
        morphology=profile.get("morphology")
        if grammar is not None:
            grammar=deepcopy(admitted_grammar(grammar,evidence,maximum_document_bytes=maximum_document_bytes))
            if any(row.get("language")!=language for row in grammar["lexemes"]):
                raise OwnedFault("invalid_grammar","Explicit Writing grammar cannot import another locale's lexical paradigms",locale=locale)
            owned_morphology=grammar.pop("morphology",None)
            if owned_morphology is not None and morphology is not None and owned_morphology!=morphology:
                raise OwnedFault("invalid_grammar","Writing locale contains conflicting productive morphology revisions",locale=locale)
            if morphology is None:morphology=owned_morphology
        if morphology is not None:
            if (not isinstance(morphology,dict) or morphology.get("schema")!="asterion.morphology/1" or not morphology.get("revision")
                    or not morphology.get("evidence") or not set(morphology["evidence"])<=set(evidence)
                    or not isinstance(morphology.get("rules"),list) or not morphology["rules"]
                    or any(not isinstance(rule,dict) or rule.get("language")!=language for rule in morphology["rules"])):
                raise OwnedFault("unavailable_linguistic_calibration","Productive morphology must match the admitted locale's evidence",locale=locale)
            if grammar is not None:grammar["morphology"]=morphology
        result["profiles"][locale]={"modelLanguage":language,"calibrationRevision":calibration["revision"],
            "grammar":grammar,"morphology":morphology,
            "treeSchema":None if grammar is None else tree_schema(grammar,maximum_label_bytes=maximum_label_bytes)}
    return result


def writing_language_functions(namespace,plan):
    profiles=plan.get("writing_languages",{"default":None,"profiles":{}})
    catalog=const(profiles["profiles"])
    no_locale=const({"locale":None,"profile":None,"explicit":False})
    chosen=var("chosen")
    request=var("requested")
    descriptor=var("descriptor")
    read={"op":"native.query","request":record(operation=const("get"),kind=const("objects"),namespace=const(namespace),
        revision=const("self"),id=descriptor,pointer=const(""),limit=const(1))}
    return {"writing.locale":function(["requested"],bind([
        ("chosen",branch(compare("eq",request,const(None)),const(profiles["default"]),request)),
    ],branch(compare("eq",chosen,const(None)),no_locale,record(locale=chosen,
        profile=at(catalog,require(compare("in",chosen,keys(catalog)),chosen,"requested-Writing-locale-needs-its-own-acquired-language")),
        explicit=compare("ne",request,const(None)))))),
        "writing.language-asset":function(["descriptor","locale","expectedType"],bind([
            ("id",require(compare("ne",descriptor,const(None)),descriptor,"actual-selected-Writing-language-asset")),
            ("read",read),
            ("selection",at(require(and_(get(var("read"),"/complete"),compare("eq",length(get(var("read"),"/records")),const(1))),
                get(var("read"),"/records"),"one-selected-Writing-language-asset"),const(0))),
        ],require(and_(compare("eq",get(var("selection"),"/id"),descriptor),
            compare("eq",get(var("selection"),"/type"),var("expectedType")),
            compare("eq",get(var("selection"),"/payload/locale"),var("locale"))),
            get(var("selection"),"/payload"),"exact-selected-Writing-language-asset-authority")))}


def morphology_program(namespace,plan):
    inputs={"op":"input","path":""}
    profile=var("profile")
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":writing_language_functions(namespace,plan),
        "body":bind([
            ("language",call("writing.locale",get(inputs,"/locale"))),
            ("profile",get(var("language"),"/profile")),
            ("morphology",get(call("writing.language-asset",get(profile,"/morphologyObject",None),get(var("language"),"/locale"),
                const("linguistics:productive-morphology")),"/morphology")),
            ("forms",{"op":"text.apply-morphology","morphology":var("morphology"),
                "request":record(lemma=get(inputs,"/lemma"),category=get(inputs,"/category"),features=get(inputs,"/features"),
                    language=get(profile,"/modelLanguage"))}),
        ],record(locale=get(var("language"),"/locale"),forms=var("forms"),
            morphologyRevision=get(var("morphology"),"/revision"),
            calibrationRevision=get(profile,"/calibrationRevision"),canonicalWrite=const(False)))}
