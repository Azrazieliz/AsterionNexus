"""Install measured relation/law exports in their independently owned K file.

These are reusable native mechanisms and inspectable source-derived records,
not newly invented authoritative Theme constraints or a colour-only Style.
"""
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,filter_,concat,merge,require
from .production_native import length
from .construction_native import kind_is


def keys(value):return {"op":"keys","value":value}
def object_(rows,name,key,value):return {"op":"object","entries":map_(rows,name,array(key,value))}


def observed_fit_setup(derivative):
    proposal=var("proposal");catalog=var("fit_catalog")
    prefix="theme" if derivative=="K03" else "style"
    role="theme.observed" if derivative=="K03" else "style.grammar"
    fits=filter_(keys(catalog),"name",compare("ne",get(at(catalog,var("name")),"/program",None),const(None)))
    # Stable fit keys isolate the native semantic object, mechanism and export.
    key=concat(const(prefix+"-fitted-law:"),var("name"))
    object_key=concat(key,const(":evidence"))
    export=concat(const(prefix+".measured/"),var("name"))
    # Fit values and programs are bound by the shared closure compiler. The
    # actual constructor can consume their typed outputs without depending on
    # the creator after publication.
    new_mechanisms=map_(fits,"name",record(key=key,kernel=const("native.program"),mode=const("deterministic"),
        program=record(nativeFitProgram=var("name")),contract=get(at(catalog,var("name")),"/contract")))
    new_operations=object_(fits,"name",export,record(nativeRef=key))
    new_exports=object_(fits,"name",export,record(object=record(nativeRef=key),contract=get(at(catalog,var("name")),"/contract"),
        policy=get({"op":"input","path":""},"/objective/export_policy"),
        closureRoots=array(record(table=const("mechanisms"),id=record(nativeRef=key)))))
    new_refs=map_(fits,"name",record(nativeRef=object_key))
    source_row=at(catalog,var("name"))
    if derivative=="K03":
        examples=get(source_row,"/value/contexts",[])
        actions=object_(examples,"example",concat(const("Evaluate context · "),
            {"op":"digest","domain":"theme-context-action","value":get(var("example"),"/context")}),
            record(operation=export,inputs=record(context=get(var("example"),"/context"))))
    else:
        examples=get(source_row,"/value/exampleInputs",[])
        actions=object_(examples,"example",concat(const("Evaluate measured role · "),get(var("example"),"/role")),
            record(operation=export,inputs=var("example")))
    new_objects=map_(fits,"name",record(key=object_key,type=const(prefix+":measured-knowledge"),payload=record(
        title=concat(const("Observed relationship · " if derivative=="K03" else "Measured visual law · "),var("name")),
        fit=record(nativeFit=var("name")),sourceScope=get(source_row,"/sourceScope"),
        uncertainty=get(source_row,"/uncertainty",[]),actions=actions,hideInstruction=const(True),
        operation=record(nativeRef=key),export=export,independentAcceptance=const("required"))))
    content=merge(get(proposal,"/content"),record(**{role:concat(get(get(proposal,"/content"),"/"+role,[]),new_refs)}))
    data=get(proposal,"/data")
    if derivative=="K03":
        theme=get(data,"/theme",{})
        versions=get(theme,"/versions",{})
        # Each version can inspect shared evidence, but no evidence is
        # silently made a mandatory version rule.
        def project_version(version):
            return merge(version,record(content=merge(get(version,"/content",{}),
                record(**{role:concat(get(get(version,"/content",{}),"/"+role,[]),new_refs)}))))
        version_map=branch(kind_is(versions,"object"),
            object_({"op":"entries","value":versions},"entry",at(var("entry"),const(0)),project_version(at(var("entry"),const(1)))),
            map_(versions,"version",project_version(var("version"))))
        data=merge(data,record(theme=merge(theme,record(versions=version_map))))
    update=merge(proposal,record(mechanisms=concat(get(proposal,"/mechanisms"),new_mechanisms),
        objects=concat(get(proposal,"/objects"),new_objects),operations=merge(get(proposal,"/operations"),new_operations),
        exports=merge(get(proposal,"/exports"),new_exports),content=content,data=data))
    return [("observedFits",fits),("proposal",branch(compare("gt",length(var("observedFits")),const(0)),update,proposal))]
