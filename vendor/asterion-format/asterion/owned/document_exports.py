"""Actual selected conventional Writing output through owned native codecs."""
from .resolver_native import const, var, record, array, get, compare, branch, concat, require


def format_control():
    return {"id": "outputFormat", "label": "Document format", "type": "choice", "default": "txt", "options": [
        {"value": "txt", "label": "Plain text"}, {"value": "markdown", "label": "Markdown"}, {"value": "docx", "label": "Word document"}]}


def selected_export(namespace, entries, request, text, passages=None):
    from .production_native import native_invocation
    requested = get(request, "/outputFormat", "txt")
    encoded = get(native_invocation(namespace, entries["export"], record(text=text)), "/result")
    if "export_markdown" in entries:
        encoded = branch(compare("eq", requested, const("markdown")),
            get(native_invocation(namespace, entries["export_markdown"], record(text=text)), "/result"), encoded)
    document = text
    if passages is not None:
        passage = var("document_export_passage")
        title = get(passage, "/title")
        kind = get(passage, "/kind")
        heading = branch(compare("eq", kind, const("paragraph")), const([]), array(record(kind=const("heading"),
            level=branch(compare("eq", kind, const("chapter")), const(1), const(2)), text=title)))
        blocks = {"op": "fold", "value": passages, "itemName": "document_export_passage", "initial": const([]),
            "body": concat(var("acc"), heading, array(record(kind=const("paragraph"), text=get(passage, "/text"))))}
        document = record(schema=const("asterion.document/1"), blocks=blocks)
    if "export_docx" in entries:
        encoded = branch(compare("eq", requested, const("docx")),
            get(native_invocation(namespace, entries["export_docx"], record(text=document)), "/result"), encoded)
    formats = ["txt"] + (["markdown"] if "export_markdown" in entries else []) + (["docx"] if "export_docx" in entries else [])
    return require(compare("in", requested, const(formats)), encoded, "owned-selected-document-format-is-available")
