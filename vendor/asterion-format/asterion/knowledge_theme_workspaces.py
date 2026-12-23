"""File-owned Theme context controls and matched-version studies.

The authored native scene context is authoritative. UI controls address
existing observed fields and preserve all other values. No visual category or
artistic limitation is introduced here.
"""
from copy import deepcopy


def pointer_parts(pointer):
    if not isinstance(pointer,str) or not pointer.startswith("/"):
        raise ValueError("Theme context pointer needs an existing field")
    return [p.replace("~1","/").replace("~0","~") for p in pointer[1:].split("/")]


def leaves(value,prefix=""):
    if isinstance(value,dict):
        for key,child in sorted(value.items()):
            yield from leaves(child,prefix+"/"+key.replace("~","~0").replace("/","~1"))
    elif isinstance(value,list):
        for index,child in enumerate(value):
            yield from leaves(child,prefix+"/"+str(index))
    else:
        yield prefix,value


def context_controls(context,declared):
    """Project actual scalar context values, including authored choice sets."""
    available=dict(leaves(context))
    explicit={row["path"]:row for row in declared if isinstance(row,dict) and row.get("path") in available}
    result=[]
    for path,spec in explicit.items():
        value=available[path]
        if spec.get("editable") is False:
            continue
        options=spec.get("options")
        ty=("choice" if isinstance(options,list) and options else "boolean" if type(value) is bool
            else "integer" if type(value) is int else "number" if type(value) is float else None)
        if ty is None:
            continue
        if path=="":
            continue
        label=spec.get("label") or " · ".join(pointer_parts(path)).replace("_"," ")
        row={"id":"theme.context"+path,"contextPointer":path,"type":ty,"label":label,"default":deepcopy(value)}
        if ty=="choice":
            choices=[entry if isinstance(entry,dict) and "value" in entry else {"label":str(entry),"value":entry} for entry in options]
            if not any(choice["value"]==value for choice in choices):
                # Preserve the actual authored starting state even when a
                # later preferred vocabulary does not mention it.
                choices.insert(0,{"label":str(value),"value":deepcopy(value)})
            row["options"]=deepcopy(choices)
        if ty in ("integer","number"):
            for name in ("minimum","maximum"):
                if name in spec:
                    row[name]=spec[name]
        result.append(row)
    return result


def controlled_pair(left,right):
    """Only call a pair controlled when all compared context leaves have
    actual corresponding observations. Differences are explicit, not guessed."""
    a,b=dict(leaves(left)),dict(leaves(right))
    if a.keys()!=b.keys():
        return None
    controls=[key for key in a if key and a[key]==b[key]]
    changes=[key for key in a if key and a[key]!=b[key]]
    if not controls and changes:
        return None
    return {"controlledPaths":controls,"changedPaths":changes}
