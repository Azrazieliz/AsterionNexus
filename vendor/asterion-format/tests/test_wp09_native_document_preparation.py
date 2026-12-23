"""Source contracts for the exact typed E09 preparation path."""
from asterion.owned.preparation_native import source_program
from asterion.owned.resolver_native import get, var


def test_preparation_binds_verified_document_mime_and_original_hash_before_tokenization():
    plan = {"modality": "text", "maximum_source_bytes": 1 << 20,
            "entries": {"decode": "original-document"}, "verified_original_text_mime": True}
    program = source_program("document-preparation", plan, {"original-document": "signed-decoder"},
                             tokenizer_operation="signed-tokenizer", token_capacity=16, tokenizer="c"*64)
    bindings = program["body"]["bindings"]
    roles = [row["name"] for row in bindings]
    assert roles.index("read") < roles.index("decoded") < roles.index("exact_text_original") < roles.index("encoded")
    compiled = {row["name"]: row["value"] for row in bindings}
    decoded = compiled["decoded"]["value"]["request"]
    assert decoded["fields"]["inputs"]["fields"]["sourceMime"] == get(var("read"), "/metadata/mime")
    guard = compiled["exact_text_original"]
    assert guard["condition"]["args"] == [
        get(var("decoded"), "/sourceSha256"), get(var("read"), "/resourcePin/sha256")]


def test_legacy_literal_decoder_keeps_its_bytes_only_port():
    plan = {"modality": "text", "maximum_source_bytes": 1 << 20, "entries": {"decode": "literal"}}
    program = source_program("document-preparation", plan, {"literal": "signed-legacy-decoder"},
                             tokenizer_operation="signed-tokenizer", token_capacity=16, tokenizer="c"*64)
    compiled = {row["name"]: row["value"] for row in program["body"]["bindings"]}
    inputs = compiled["decoded"]["value"]["request"]["fields"]["inputs"]["fields"]
    assert inputs == {"bytes": get(var("read"), "/bytes")}
    assert "exact_text_original" not in compiled
