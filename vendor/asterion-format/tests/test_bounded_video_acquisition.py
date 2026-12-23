from asterion.owned.video_window_native import video_window_functions
from asterion.owned.preparation_native import source_program
from asterion.owned.observation_native import observation_program


def walk(value):
    if isinstance(value, dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value, (tuple, list)):
        for child in value:
            yield from walk(child)


def test_native_video_preparation_uses_only_range_queries_and_authenticated_clock():
    plan = {"modality":"video","source_extent":[4,2,4,4],"maximum_source_bytes":1<<24,
            "video_source_limits":{"maximumFrames":100,"maximumPixels":100000,"maximumFramePixels":10000,
                                   "maximumMetadataBytes":1<<20,"maximumEncodedFrameBytes":1<<20},
            "entries":{"decode":"video.decode"}}
    program=source_program("owner",plan,{"video.decode":"video.decode"})
    body_nodes=list(walk(program["body"]))
    assert any(node.get("function")=="video.describe" or node.get("name")=="video.describe" for node in body_nodes)
    assert not any(node.get("function")=="read_resource_bounded" or node.get("name")=="read_resource_bounded" for node in body_nodes)
    assert "conditionVideo" in str(program["functions"]["video.describe"])
    assert "frameClockDigest" in str(program["functions"]["video.window"])
    assert "paddingIsObserved" in str(program["functions"]["video.window"])
