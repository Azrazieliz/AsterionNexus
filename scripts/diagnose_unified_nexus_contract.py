#!/usr/bin/env python3
"""Report further contract failures without replacing the mandatory original gate.

A failed statement may make later statements unavailable; those exceptions
are reported separately and never count as a successful test. No production
code is executed beyond the existing source-contract test.
"""
import ast
import pathlib

path = pathlib.Path(__file__).with_name("test_unified_nexus_contract.py")
module = ast.parse(path.read_text(encoding="utf-8"), filename=str(path))
check = next(n for n in module.body if isinstance(n, ast.FunctionDef) and n.name == "check")
statements = []
for stmt in check.body:
    if isinstance(stmt, ast.Return):
        statements.append(stmt)
        continue
    handler = ast.ExceptHandler(
        type=ast.Name(id="Exception", ctx=ast.Load()),
        name="contract_error",
        body=[ast.Expr(value=ast.Call(func=ast.Name(id="_record", ctx=ast.Load()),
            args=[ast.Constant(value=stmt.lineno), ast.Name(id="contract_error", ctx=ast.Load())], keywords=[]))],
    )
    statements.append(ast.copy_location(ast.Try(body=[stmt], handlers=[handler], orelse=[], finalbody=[]), stmt))
check.body = statements
failures = []
def record(line, error):
    failures.append((line, type(error).__name__, str(error)))
    print(f"CONTRACT-DIAGNOSTIC line={line} {type(error).__name__}: {error}")
namespace = {"__name__": "__contract_diagnostic__", "__file__": str(path), "_record": record}
exec(compile(ast.fix_missing_locations(module), str(path), "exec"), namespace)
namespace["check"]()
print(f"CONTRACT-DIAGNOSTIC total={len(failures)}; original contract remains mandatory")
if failures:
    raise SystemExit(1)
