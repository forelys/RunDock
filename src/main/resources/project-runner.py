from time import perf_counter_ns
started = perf_counter_ns()
import ast
import base64
import contextlib
import io
import json
import os
from pathlib import Path
import sys

os.environ.update(TMPDIR="/work", PYTEST_DISABLE_PLUGIN_AUTOLOAD="1")
import pytest


def validate(source):
    tree = ast.parse(source)
    allowed = (ast.Module, ast.FunctionDef, ast.arguments, ast.arg, ast.Assign,
               ast.Return, ast.Name, ast.Load, ast.Store, ast.Constant, ast.BinOp,
               ast.Add, ast.Sub, ast.Mult, ast.FloorDiv, ast.Mod, ast.UnaryOp,
               ast.USub, ast.UAdd, ast.Call)
    for node in ast.walk(tree):
        if not isinstance(node, allowed):
            raise ValueError("Only integer arithmetic is supported")
        if isinstance(node, ast.Call) and not (
                isinstance(node.func, ast.Name) and node.func.id in ("min", "max")):
            raise ValueError("Only min and max calls are supported")
        if isinstance(node, ast.Constant) and (type(node.value) is not int or abs(node.value) > 10**9):
            raise ValueError("Use small integer constants")


class Counts:
    tests = failed = 0

    def pytest_sessionfinish(self, session):
        self.tests = session.testscollected
        self.failed = session.testsfailed


def run():
    preparing = perf_counter_ns()
    files = json.loads(base64.b64decode(snapshot))
    for path in ("pricing.py", "refund.py"):
        try:
            validate(files[path])
        except (SyntaxError, ValueError) as error:
            return dict(tests=0, failed=1, summary=f"{path}: {error}")
    root = Path("/work/orders-v1")
    root.mkdir(exist_ok=True)
    for name, source in files.items():
        (root / name).write_text(source, encoding="utf8")
    os.chdir(root)
    sys.path.insert(0, str(root))
    counts, output = Counts(), io.StringIO()
    testing = perf_counter_ns()
    with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
        status = pytest.main(["-q", "-p", "no:cacheprovider", "--tb=short", "test_public.py"],
                             plugins=[counts])
    done = perf_counter_ns()
    failed = max(counts.failed, int(status != 0))
    return dict(tests=counts.tests, failed=failed, summary=output.getvalue().strip()[-700:],
                initUs=(preparing-started)//1000, prepareUs=(testing-preparing)//1000,
                pytestUs=(done-testing)//1000)


print(json.dumps(dict(amounts=[], project=run())))
