import os
import sys
from importlib.machinery import ExtensionFileLoader
from importlib.util import module_from_spec, spec_from_loader


_failures = {}


def _claim(name, session, handle):
    import errno
    import stat
    import time

    dev, ino, path = handle.split(":", 2)
    if os.path.basename(path) != f"{session}-{name}.pipe":
        raise OSError("wrong module permit")
    fd = os.open(path, os.O_RDWR | os.O_NONBLOCK | os.O_NOFOLLOW)
    try:
        info = os.fstat(fd)
        if (not stat.S_ISFIFO(info.st_mode) or info.st_uid != os.geteuid() or
                (info.st_dev, info.st_ino) != (int(dev), int(ino))):
            raise OSError("wrong module permit")
        deadline = time.monotonic() + 5
        while True:
            try:
                os.lockf(fd, os.F_TLOCK, 1)
                break
            except OSError as err:
                if err.errno not in (errno.EACCES, errno.EAGAIN):
                    raise
                if time.monotonic() >= deadline:
                    raise RuntimeError(f"Sandbox Python did not load {name}: another child is still loading it.")
                time.sleep(0.025)
        try:
            os.lockf(fd, os.F_TEST, 2)
        except OSError as err:
            if err.errno not in (errno.EACCES, errno.EAGAIN):
                raise
        else:
            raise OSError("the Rivet run ended")

        try:
            token = os.read(fd, 1)
        except BlockingIOError:
            token = b""
        if token != b"Y":
            if token not in (b"F", b"D"):
                raise RuntimeError(_message(name, "a previous load did not finish"))
            os.write(fd, token)
            detail = _message(name, "load failed earlier in this Rivet run")
            if token == b"D":
                detail += " The failure could not be recorded on disk."
            raise RuntimeError(detail)
        return fd
    except BaseException:
        os.close(fd)
        raise


def load(name):
    if name not in ("_ssl", "unicodedata"):
        raise ValueError(name)
    if name in _failures:
        raise RuntimeError(_failures[name])

    session = os.environ.get("RIVET_PYTHON_SESSION", "")
    handle = os.environ.get("RIVET_SSL_PERMIT" if name == "_ssl" else "RIVET_UNICODE_PERMIT")
    marker = None
    if len(session) == 32 and all(c in "0123456789abcdef" for c in session):
        marker = os.path.join(os.path.dirname(__file__), ".rivet-native", session + "-" + name)
        if os.path.lexists(marker):
            _failures[name] = _message(name, "load failed earlier in this Rivet run")
            raise RuntimeError(_failures[name])

    permit = None
    if session or handle is not None:
        try:
            if marker is None or not handle or handle == "unavailable":
                raise OSError("module status is unavailable")
            permit = _claim(name, session, handle)
        except (ImportError, OSError, ValueError, MemoryError) as err:
            raise RuntimeError(_message(name, f"could not check the load with Rivet: {err}")) from err
    try:
        # pip sets argv[0] to "python3"; the kernel still knows the installed PIE.
        native = os.path.dirname(os.readlink("/proc/self/exe"))
        loader = ExtensionFileLoader(name, os.path.join(native, "libpyext_" + name + ".so"))
        spec = spec_from_loader(name, loader)
        module = module_from_spec(spec)
        sys.modules[name] = module
        loader.exec_module(module)
        if permit is not None:
            os.write(permit, b"Y")
    except Exception as err:
        detail = _message(name, str(err) or type(err).__name__)
        failed = b"F"
        if marker:
            try:
                os.close(os.open(marker, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600))
            except FileExistsError:
                pass
            except OSError as record_error:
                detail += f" Could not record this failure on disk: {record_error}."
                failed = b"D"
        if permit is not None:
            try:
                os.write(permit, failed)
            except OSError:
                pass  # An empty pipe also denies the next load.
        _failures[name] = detail
        # urllib and the codec registry silently discard ImportError.
        raise RuntimeError(detail) from err
    finally:
        if permit is not None:
            os.close(permit)


def _message(name, reason):
    why = reason.lower()
    recovery = ("Close other running tools and start a new command."
                if ("reserve" in why and "address space" in why)
                or "allocate memory" in why or "map segment" in why or why == "memoryerror"
                else "Start a new command after correcting the cause.")
    return f"Sandbox Python could not load {name}: {reason}. {recovery}"
