"""Lossless structural index for a written Methodology.

The index is derived, not a second source of rules. It keeps UTF-8 byte ranges
for headings and sections and makes full documents navigable before or after
E09 grounds their operative statements. It never regards explanatory prose as
a compiled procedure merely because it has a heading.
"""
from __future__ import annotations

from bisect import bisect_right
from hashlib import sha256
import re

_HEADING = re.compile(r"^[ \t]{0,3}(#{1,6})[ \t]+(.+?)[ \t]*#*[ \t]*$")
_FENCE = re.compile(r"^[ \t]{0,3}(`{3,}|~{3,})(.*)$")
_PREFERENCE = {"preference", "preferences", "recommendation", "recommendations", "preferred"}
_REQUIREMENT = {"requirement", "requirements", "constraint", "constraints", "rules", "mandatory rules"}


def document_sections(source, *, budget=None):
    raw = source.encode("utf-8")
    if budget is not None:
        budget.charge(work=len(raw) + 1)
    result = []
    stack = []
    offset, fence = 0, None

    def entry(title, depth, start, end, parent):
        return {"id": "section-" + str(start), "title": title, "depth": depth,
                "parent": parent, "heading": {"startByte": start, "endByte": end},
                "content": {"startByte": end, "endByte": len(raw)}}

    root = entry("Document", 0, 0, 0, None)
    root["id"] = "document"
    result.append(root)
    stack.append(root)
    for line in source.splitlines(keepends=True):
        content = line.rstrip("\r\n")
        end = offset + len(line.encode("utf-8"))
        marker = _FENCE.fullmatch(content)
        if marker is not None:
            token, rest = marker.groups()
            if fence is None:
                fence = token
            elif token[0] == fence[0] and len(token) >= len(fence) and not rest.strip():
                fence = None
        elif fence is None:
            match = _HEADING.fullmatch(content)
            if match:
                depth, title = len(match.group(1)), match.group(2).strip()
                if title:
                    # Each section owns its direct content, not a second copy
                    # of every descendant. Hierarchy remains explicitly linked.
                    result[-1]["content"]["endByte"] = offset
                    while stack[-1]["depth"] >= depth:
                        stack.pop()
                    parent = stack[-1]
                    section = entry(title, depth, offset, end, parent["id"])
                    result.append(section)
                    stack.append(section)
        offset = end
    return {"schema": "asterion.written-method-document/1", "sourceSha256": sha256(raw).hexdigest(),
            "bytes": len(raw), "sections": result}


class DocumentIndex:
    def __init__(self, source, *, budget=None):
        self.document = document_sections(source, budget=budget)
        self.sections = self.document["sections"]
        self.starts = [s["heading"]["startByte"] for s in self.sections]
        self.by_id = {s["id"]: s for s in self.sections}
        self.headings = {s["heading"]["startByte"] for s in self.sections if s["depth"]}

    def at(self, start):
        return self.sections[max(0, bisect_right(self.starts, start) - 1)]

    def obligation(self, section):
        current = section
        while current is not None:
            name = " ".join(current["title"].casefold().strip().split())
            if name in _PREFERENCE:
                return "preference"
            if name in _REQUIREMENT:
                return "constraint"
            current = self.by_id.get(current["parent"])
        return None
