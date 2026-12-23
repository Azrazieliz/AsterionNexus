"""Version-pinned named types with explicit inheritance and field constraints."""
from .store import require,canonical
from .engine import matches

def check_type(env,owner,obj,expected=None):
    if "schema" not in obj:
        return expected is None or expected==obj["type"]
    visited=set()
    active=set()
    names=set()
    fields={}
    def visit(caller,address):
        require(address not in active,"E_CONTRADICTION","Cyclic type inheritance",address=address)
        if address in visited: return
        require(len(visited)+len(active)<128,"E_LIMIT","Type traversal budget")
        decl=env.raw(caller,address)
        require(decl["type"]=="schema:type","E_TYPE","Expected a type declaration",address=address)
        value=decl["value"]
        require(isinstance(value,dict) and isinstance(value.get("name"),str) and
                isinstance(value.get("fields",{}),dict) and isinstance(value.get("parents",[]),list),"E_TYPE","Malformed declared type")
        names.add(value["name"])
        active.add(address)
        for parent in value.get("parents",[]):visit(address.split("/")[0],parent)
        for key,spec in value.get("fields",{}).items():
            require(key not in fields or canonical(fields[key])==canonical(spec),"E_CONTRADICTION","Incompatible field declarations",field=key)
            fields[key]=spec
        active.remove(address);visited.add(address)
        return value["name"]
    declared=visit(owner,obj["schema"])
    require(obj["type"]==declared,"E_TYPE","Object conflicts with declared schema")
    for key,spec in fields.items():
        require(isinstance(obj["value"],dict),"E_TYPE","Structured value required")
        data=obj["value"]
        if key not in data:
            require(not spec.get("required",True),"E_DEFINITION","Required property missing",field=key)
            continue
        require(matches(data[key],spec["type"]),"E_TYPE","Property type mismatch",field=key)
        if "unit" in spec:
            require(obj.get("units",{}).get(key)==spec["unit"],"E_TYPE","Property unit mismatch",field=key)
    return expected is None or expected in names
