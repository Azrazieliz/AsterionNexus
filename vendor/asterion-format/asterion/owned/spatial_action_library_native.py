"""Owner-authored spatial actions selected visually and applied to the real solver."""
from copy import deepcopy
from fractions import Fraction
import math
import re

from .contracts import OwnedFault
from .construction_native import and_
from .resolver_native import at, bind, branch, compare, const, function, get, map_, merge, record, require, var

_READY=re.compile(r"[A-Za-z][A-Za-z0-9_-]{0,62}\Z")
_FIELDS={"nativeSpatialActionPreset":"none","nativeSpatialActionOffsetMillis":0,"nativeSpatialActionTempoPercent":100}


def _fail():
    raise OwnedFault("invalid_spatial_action_library","Spatial action presets need signed face roles, exact phase windows and bounded clock controls")


def _finite(value):
    if type(value) not in (int,float):
        return False
    try:
        return math.isfinite(value)
    except OverflowError:
        return False


def _exact(value):
    if (not isinstance(value,dict) or set(value)!={"numerator","denominator"}
            or any(type(v) is not int or v.bit_length()>53 for v in value.values())
            or value["numerator"]<0 or value["denominator"]<=0):
        _fail()
    return Fraction(value["numerator"],value["denominator"])


def admit_action_library(value,maximum_actions):
    if value is None:
        return {}
    if not isinstance(value,dict) or not 1<=len(value)<=maximum_actions:
        _fail()
    result={}
    for key,preset in value.items():
        required={"title","requirements","maximumStartOffsetMillis","minimumTempoPercent","maximumTempoPercent"}
        if (not isinstance(key,str) or not _READY.fullmatch(key) or key=="none" or not isinstance(preset,dict) or set(preset)!=required
                or not isinstance(preset["title"],str) or not 1<=len(preset["title"])<=128
                or any(type(preset[k]) is not int for k in ("maximumStartOffsetMillis","minimumTempoPercent","maximumTempoPercent"))
                or not 0<=preset["maximumStartOffsetMillis"]<=2**31
                or not 0<preset["minimumTempoPercent"]<=100<=preset["maximumTempoPercent"]<=2**31):
            _fail()
        rows=preset["requirements"]
        if not isinstance(rows,list) or not 1<=len(rows)<=maximum_actions:
            _fail()
        used=set();count=0
        for program in rows:
            if (not isinstance(program,dict) or set(program)!={"schema","id","actions","precedence"}
                    or program["schema"]!="asterion.spatial-anchor-action-program/1" or not isinstance(program["id"],str)
                    or not program["id"] or program["id"] in used or not isinstance(program["actions"],list)
                    or not program["actions"] or not isinstance(program["precedence"],list)):
                _fail()
            used.add(program["id"]);names=set()
            for action in program["actions"]:
                count+=1
                if (count>maximum_actions or not isinstance(action,dict) or not isinstance(action.get("id"),str)
                        or not action["id"] or action["id"] in names or action.get("kind") not in ("approach","hold","separate","clear")
                        or not isinstance(action.get("actor"),dict) or not isinstance(action.get("target"),dict)
                        or not (isinstance(action.get("solverConstraint"),dict)
                            or isinstance(action.get("facing"),dict) and isinstance(action["facing"].get("solverAuthority"),dict)
                            or isinstance(action.get("materialLock"),dict) and isinstance(action["materialLock"].get("solverAuthority"),dict))
                        or not isinstance(action.get("window"),dict) or set(action["window"])!={"start","end"}
                        or not _exact(action["window"]["start"])<_exact(action["window"]["end"])):
                    _fail()
                lock=action.get("materialLock")
                if lock is not None:
                    if (action["kind"]!="hold" or not isinstance(lock,dict)
                            or set(lock)!={"schema","offsetFrame","offsetMetres","maximumErrorMetres","solverAuthority"}
                            or lock["schema"]!="asterion.native-relative-material-lock/1" or lock["offsetFrame"]!="world"
                            or not isinstance(lock["offsetMetres"],list) or len(lock["offsetMetres"])!=3
                            or any(not _finite(v) for v in lock["offsetMetres"])
                            or not _finite(lock["maximumErrorMetres"]) or lock["maximumErrorMetres"]<=0):
                        _fail()
                    authority=lock["solverAuthority"]
                    if authority is not None:
                        if (not isinstance(authority,dict) or set(authority)!={"schema","marginMetres","residualScale"}
                                or authority["schema"]!="asterion.native-relative-material-lock-solver/1"
                                or any(not _finite(authority[k]) or authority[k]<=0
                                    for k in ("marginMetres","residualScale"))
                                or not 0<lock["maximumErrorMetres"]-authority["marginMetres"]<lock["maximumErrorMetres"]):
                            _fail()
                names.add(action["id"])
            if len(program["precedence"])>count*count:
                _fail()
            for link in program["precedence"]:
                if (not isinstance(link,dict) or set(link)!={"before","after"}
                        or not all(isinstance(v,str) and v in names for v in link.values()) or link["before"]==link["after"]):
                    _fail()
        result[key]=deepcopy(preset)
    return result


def event_library_controls(library):
    if not library:
        return {},[]
    return dict(_FIELDS),[
        {"id":"nativeSpatialActionPreset","label":"Spatial action","type":"choice","default":"none",
         "options":[{"value":"none","label":"No authored action"},
                    *({"value":key,"label":preset["title"]} for key,preset in library.items())]},
        {"id":"nativeSpatialActionOffsetMillis","label":"Action starts after","type":"integer","minimum":0,
         "maximum":max(p["maximumStartOffsetMillis"] for p in library.values()),"default":0,"units":"ms"},
        {"id":"nativeSpatialActionTempoPercent","label":"Action duration","type":"integer",
         "minimum":min(p["minimumTempoPercent"] for p in library.values()),
         "maximum":max(p["maximumTempoPercent"] for p in library.values()),"default":100,"units":"%"},
    ]


def library_functions(library):
    catalog=const(library)
    key,offset,tempo,raw=map(var,("key","offset","tempo","raw"))
    preset=var("preset")
    def place(time):
        return {"op":"rational","value":time,"scale":record(numerator=tempo,denominator=const(100)),
                "offset":record(numerator=offset,denominator=const(1000))}
    new_window=record(start=place(get(var("action"),"/window/start")),end=place(get(var("action"),"/window/end")))
    body=branch(compare("in",key,const([None,"none"])),
        require(and_(compare("eq",offset,const(0)),compare("eq",tempo,const(100))),raw,
            "spatial action clock controls apply only to an actual selected action"),
        bind([
            ("preset",at(catalog,require(compare("in",key,const(list(library))),key,"actual enrolled visual spatial action"))),
            ("authority",require(and_(compare("eq",raw,const(None)),compare("ge",offset,const(0)),
                compare("le",offset,get(preset,"/maximumStartOffsetMillis")),
                compare("ge",tempo,get(preset,"/minimumTempoPercent")),compare("le",tempo,get(preset,"/maximumTempoPercent"))),
                const(True),"spatial action clock stays inside the exact enrolled owner grant")),
        ],map_(get(preset,"/requirements"),"program",merge(var("program"),record(actions=map_(get(var("program"),"/actions"),"action",
            merge(var("action"),record(window=new_window))))))))
    return {"spatial.actions.from-controls":function(["key","offset","tempo","raw"],body)}
