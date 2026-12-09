import os
import sys
from importlib.machinery import ExtensionFileLoader
from importlib.util import module_from_spec, spec_from_loader


_failures = {}


def load(name):
    if name not in ("_ssl", "unicodedata"):
        raise ValueError(name)
    if name in _failures:
        raise RuntimeError(_failures[name])

    session = os.environ.get("RIVET_PYTHON_SESSION", "")
    marker = None
    if len(session) == 32 and all(c in "0123456789abcdef" for c in session):
        marker = os.path.join(os.path.dirname(__file__), ".rivet-native", session + "-" + name)
        if os.path.lexists(marker):
            _failures[name] = _message(name, "load failed earlier in this Rivet run")
            raise RuntimeError(_failures[name])

    try:
        # pip sets argv[0] to "python3"; the kernel still knows the installed PIE.
        native = os.path.dirname(os.readlink("/proc/self/exe"))
        loader = ExtensionFileLoader(name, os.path.join(native, "libpyext_" + name + ".so"))
        spec = spec_from_loader(name, loader)
        module = module_from_spec(spec)
        sys.modules[name] = module
        loader.exec_module(module)
    except (ImportError, OSError, MemoryError) as err:
        detail = _message(name, str(err) or type(err).__name__)
        if marker:
            try:
                os.close(os.open(marker, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
            except FileExistsError:
                pass
            except OSError as record_error:
                detail += f" Could not record this failure for the next command: {record_error}."
        _failures[name] = detail
        # urllib and the codec registry silently discard ImportError.
        raise RuntimeError(detail) from err


def _message(name, reason):
    return f"Sandbox Python could not load {name}: {reason}. Restart Rivet to check it again."
