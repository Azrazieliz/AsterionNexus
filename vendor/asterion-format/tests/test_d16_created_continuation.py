"""D16 continuation signed optional pin source checks; no native execution."""
from uuid import UUID

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.d16_created_continuation import original_pin


@pytest.mark.parametrize("defect",(None,"wrong-revision","wrong-role","historical","alias-mechanism","alias-contract","foreign-owner","no-constructor","aliased-constructor"))
def test_d16_dynamic_original_uses_only_actual_current_head_and_exact_optional_artwork_pin(defect):
    namespace=str(UUID(int=2))
    report={"profile":"K03","namespace":str(UUID(int=1)),"revision":"1"*64,"signedManifestChunk":"2"*64,
            "authority":"authorized-for-observation","ignoredTailBytes":0,"retainedLogicalRevision":defect=="historical"}
    required={"complete":True,"closureDigest":"3"*64}
    artwork={"namespace":namespace,"revision":"4"*64,"manifestChunk":"5"*64}
    observed_revision="6"*64 if defect=="wrong-revision" else artwork["revision"]
    identity=UUID(int=1).bytes+UUID(int=3).bytes
    study=(UUID(int=4 if defect=="foreign-owner" else 1).bytes+UUID(int=5).bytes)
    construct=UUID(int=1).bytes+UUID(int=6).bytes
    info={"dependencies":[(UUID(namespace).bytes,bytes.fromhex(observed_revision),bytes.fromhex(artwork["manifestChunk"]),
                           0 if defect=="wrong-role" else 3)],
          "exports":{"theme.resolve":(identity,b"a"*32,b"b"*32),
                      "theme.construct":(study if defect=="aliased-constructor" else construct,b"e"*32,b"f"*32),
                     "theme.study":(identity if defect=="alias-mechanism" else study,
                                    b"a"*32 if defect=="alias-contract" else b"c"*32,b"d"*32)}}
    if defect=="no-constructor":
        info["exports"].pop("theme.construct")
    if defect:
        with pytest.raises(OwnedFault):
            original_pin(report,required,info,artwork)
    else:
        pin=original_pin(report,required,info,artwork)
        assert pin["revision"]==report["revision"]
        assert pin["manifestChunk"]==report["signedManifestChunk"]
        assert pin["closureDigest"]==required["closureDigest"]
        assert pin["constructMechanism"]==report["namespace"]+":"+str(UUID(int=6))
