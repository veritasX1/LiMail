"""Just enough of pytest for LiMail's tests (no extra package): fixtures by parameter name, raises(), and a runner.
    python3 tests/test_core.py [name-part]"""

import contextlib
import inspect
import sys
import time
import traceback

_fixtures = {}


def fixture(function):
    _fixtures[function.__name__] = function
    return function


@contextlib.contextmanager
def raises(kind):
    try:
        yield
    except kind:
        return
    raise AssertionError(f"{kind.__name__} erwartet")


def run(namespace):
    wanted = sys.argv[1] if len(sys.argv) > 1 else ""
    tests = [(n, f) for n, f in namespace.items() if n.startswith("test_") and callable(f) and wanted in n]
    failed = 0
    started = time.time()
    for name, function in tests:
        stack = contextlib.ExitStack()
        try:
            args = []
            for p in inspect.signature(function).parameters:
                gen = _fixtures[p]()
                args.append(next(gen))
                stack.callback(lambda g=gen: next(g, None))
            function(*args)
            print(f"  ok    {name}")
        except Exception:
            failed += 1
            print(f"  FEHLER {name}")
            traceback.print_exc()
        finally:
            stack.close()
    print(f"{len(tests) - failed}/{len(tests)} Tests grün ({time.time() - started:.1f} s)")
    sys.exit(1 if failed else 0)
