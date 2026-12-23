"""Preserve an authored Theme's actual frozen compositional provenance.

A K03 can originate from observation or from Theme Creation. Only the latter
carries an atomic selection and molecular realization. No atom, score or
scene is inferred from a missing declaration. The native construction sees
the same frozen composition that the file presents.
"""
from copy import deepcopy

from .owned.contracts import OwnedFault
from .knowledge_providers import keyed


def _fault(message, **details):
    raise OwnedFault("invalid_theme_composition", message, **details)


def authored_composition(value):
    """Validate identities and membership of an explicitly authored trace.

    The payload of an atom or a molecule remains independently authored
    operative knowledge. No category-specific restrictions are added.
    """
    if value is None:
        return None
    if not isinstance(value, dict):
        _fault("An authored compositional trace is a native record")
    atoms = keyed(value.get("atoms", {}))
    heavy = keyed(value.get("heavyAtoms", {}))
    molecule = value.get("molecule")
    if not atoms or not isinstance(molecule, dict) or set(atoms) & set(heavy):
        _fault("The frozen atomic and molecular identities must be distinct and present")
    for identity, row in atoms.items():
        if not isinstance(row, dict) or row.get("id", identity) != identity:
            _fault("An atom has no exact retained identity", atom=identity)
    for identity, row in heavy.items():
        members = row.get("members")
        if not isinstance(members, list) or not 1 <= len(members) <= 3 or not all(isinstance(m, str) and m in atoms for m in members) or len(set(members)) != len(members):
            _fault("A heavy atom must refer only to its frozen selected atoms", heavyAtom=identity)
    components = molecule.get("components")
    available=set(atoms)|set(heavy)
    if not isinstance(components, list) or not all(isinstance(x, str) and x in available for x in components):
        _fault("A molecule must reference the actual retained atomic components")
    if len(set(components)) != len(components):
        _fault("Molecular component identities must be unambiguous")
    covered = set()
    for component in components:
        covered.update(heavy[component]["members"] if component in heavy else [component])
    if covered != set(atoms):
        _fault("The molecular realization has lost a frozen atom", missing=sorted(set(atoms)-covered))
    for relation in molecule.get("relations", ()):
        if not isinstance(relation, dict) or not isinstance(relation.get("ports"), dict):
            _fault("Molecular relations need actual component references")
        if any(not isinstance(port, str) or port not in components for port in relation["ports"].values()):
            _fault("A molecular relation refers to a component outside the realization")
    return {**deepcopy(value), "atoms": deepcopy(atoms), "heavyAtoms": deepcopy(heavy)}
