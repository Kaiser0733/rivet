import base64
import contextlib
import fcntl
import gzip
import hashlib
import io
import json
import os
import re
import stat
import struct
import subprocess
import sys
import threading

mode, token, bash = sys.argv[1:4]
max_entries, max_bytes, max_names, preview, page = map(int, sys.argv[4:9])
request = json.loads(sys.argv[9])
home = os.path.realpath(os.path.expanduser("~"))
directory = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW


def checked(condition):
    if not condition:
        raise ValueError("unsupported checkout")


def encode(data):
    return base64.b64encode(data).decode("ascii")


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True).encode("ascii")).hexdigest()


def identity(item):
    return item.st_dev, item.st_ino


def revision(item):
    return identity(item) + (item.st_ctime_ns, item.st_size, item.st_mode, item.st_nlink)


def info(fd, name):
    return os.stat(name, dir_fd=fd, follow_symlinks=False)


def open_file(parent, name, flags=os.O_RDONLY):
    fd = os.open(name, flags | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600, dir_fd=parent)
    item = os.fstat(fd)
    if not stat.S_ISREG(item.st_mode) or item.st_nlink != 1 or revision(info(parent, name)) != revision(item):
        os.close(fd)
        raise ValueError("unsupported file")
    return fd


@contextlib.contextmanager
def checkout(parent, key, create=False):
    checked(re.fullmatch("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", key))
    name = ".rivet-sync-" + key
    if create:
        os.mkdir(name, 0o700, dir_fd=parent)
    stage = os.open(name, directory, dir_fd=parent)
    try:
        fcntl.flock(stage, fcntl.LOCK_EX | fcntl.LOCK_NB)
        checked(identity(info(parent, name)) == identity(os.fstat(stage)))
        yield stage, name
    finally:
        os.close(stage)


def seed_pin(stage):
    return digest((revision(os.fstat(stage)), revision(info(stage, "seed"))))


def upload(stage):
    offset = request["offset"]
    chunk = base64.b64decode(request["data"], validate=True)
    checked(0 < len(chunk) <= page and offset + len(chunk) <= max_bytes + max_names + 1024 * 1024)
    if offset:
        checked(seed_pin(stage) == request["pin"])
    flags = os.O_WRONLY | os.O_APPEND if offset else os.O_WRONLY | os.O_CREAT | os.O_EXCL
    with os.fdopen(open_file(stage, "seed", flags), "ab") as output:
        checked(os.fstat(output.fileno()).st_size == offset)
        output.write(chunk)
    return seed_pin(stage)


def unpack(stage, root, pin):
    checked(seed_pin(stage) == pin)
    with os.fdopen(open_file(stage, "seed"), "rb") as source:
        checked(hashlib.sha256(source.read()).hexdigest() == request["hash"])
        source.seek(0)
        before = {}
        remaining = max_bytes
        names = max_names
        with gzip.GzipFile(fileobj=source) as stream:
            def number():
                return struct.unpack(">i", stream.read(4))[0]

            while True:
                length = number()
                if length == 0:
                    checked(not stream.read(1))
                    break
                checked(0 < length <= names and len(before) < max_entries)
                names -= length
                path = stream.read(length).decode("utf-8")
                parts = path.split("/")
                checked(path not in before and len(parts) <= 64 and all(p not in ("", ".", "..") for p in parts))
                with contextlib.ExitStack() as stack:
                    fd = root
                    for part in parts[:-1]:
                        fd = os.open(part, directory, dir_fd=fd)
                        stack.callback(os.close, fd)
                    size = number()
                    if size == -1:
                        os.mkdir(parts[-1], 0o700, dir_fd=fd)
                        before[path] = None
                        continue
                    sha = hashlib.sha256()
                    out = open_file(fd, parts[-1], os.O_WRONLY | os.O_CREAT | os.O_EXCL)
                    with os.fdopen(out, "wb") as target:
                        while size:
                            checked(0 < size <= remaining)
                            data = stream.read(size)
                            checked(len(data) == size)
                            remaining -= size
                            sha.update(data)
                            target.write(data)
                            size = number()
                    before[path] = sha.hexdigest()
    checked(seed_pin(stage) == pin)
    os.unlink("seed", dir_fd=stage)
    return before


def snapshot(root, output=None, before=None):
    entries = {}
    remaining = max_bytes
    names = max_names

    def visit(parent, prefix, depth):
        nonlocal names, remaining
        checked(depth <= 64)
        with os.scandir(parent) as children:
            for child in children:
                name = child.name
                path = prefix + name
                key = path.encode("utf-8")
                names -= len(key)
                checked(len(entries) < max_entries and names >= 0 and path not in entries)
                item = child.stat(follow_symlinks=False)
                if output is not None:
                    output.write(struct.pack(">i", len(key)) + key)
                if stat.S_ISDIR(item.st_mode):
                    entries[path] = revision(item)
                    if output is not None:
                        output.write(struct.pack(">i", -1))
                    fd = os.open(name, directory, dir_fd=parent)
                    try:
                        checked(revision(os.fstat(fd)) == revision(item))
                        visit(fd, path + "/", depth + 1)
                        checked(revision(os.fstat(fd)) == revision(item))
                    finally:
                        os.close(fd)
                    continue
                checked(stat.S_ISREG(item.st_mode) and item.st_nlink == 1 and item.st_size <= remaining)
                with os.fdopen(open_file(parent, name), "rb") as source:
                    checked(revision(os.fstat(source.fileno())) == revision(item))
                    data = source.read(remaining + 1)
                    checked(revision(os.fstat(source.fileno())) == revision(item) and len(data) == item.st_size)
                remaining -= len(data)
                sha = hashlib.sha256(data).hexdigest()
                entries[path] = revision(item) + (sha,)
                if output is not None:
                    unchanged = before.get(path) == sha
                    output.write(struct.pack(">i", -2 if unchanged else len(data)))
                    if not unchanged:
                        output.write(data)

    visit(root, "", 0)
    return entries


def proof(stage, root, entries, reply):
    return digest((revision(os.fstat(stage)), revision(os.fstat(root)), entries, reply))


def remove_entries(parent, prefix, entries):
    # Recheck each inode through its pinned parent. Never recursively remove an unknown child.
    for name in os.listdir(parent):
        path = prefix + name
        item = info(parent, name)
        checked(revision(item) == entries[path][:6])
        if stat.S_ISDIR(item.st_mode):
            child = os.open(name, directory, dir_fd=parent)
            try:
                checked(revision(os.fstat(child)) == revision(item))
                remove_entries(child, path + "/", entries)
            finally:
                os.close(child)
            checked(identity(info(parent, name)) == identity(item))
            os.rmdir(name, dir_fd=parent)
        else:
            os.unlink(name, dir_fd=parent)


def protect_projects(stage, name):
    path = os.path.join(home, name)
    checked(identity(os.stat(path)) == identity(os.fstat(stage)))
    for selected in request["protect"]:
        project = os.path.realpath(selected)
        checked(os.path.isdir(project) and os.path.samefile(project, selected))
        checked(os.path.commonpath([project, path]) not in (path, project))
        # Android can expose one HOME via /data/data and /data/user/0.
        while not os.path.samefile(project, home):
            checked(not os.path.samefile(project, path))
            parent = os.path.dirname(project)
            if parent == project:
                break
            project = parent


def clean(parent, key, expected):
    with checkout(parent, key) as (stage, name):
        protect_projects(stage, name)
        files = set(os.listdir(stage))
        if files == {"seed"}:
            checked(seed_pin(stage) == expected)
            os.unlink("seed", dir_fd=stage)
        else:
            checked(files in ({"files"}, {"files", "reply"}))
            reply = revision(info(stage, "reply")) if "reply" in files else None
            root = os.open("files", directory, dir_fd=stage)
            try:
                entries = snapshot(root)
                checked(proof(stage, root, entries, reply) == expected)
                checked(identity(info(stage, "files")) == identity(os.fstat(root)))
                checked(identity(info(parent, name)) == identity(os.fstat(stage)))
                protect_projects(stage, name)
                remove_entries(root, "", entries)
                checked(identity(info(stage, "files")) == identity(os.fstat(root)))
            finally:
                os.close(root)
            os.rmdir("files", dir_fd=stage)
            if reply is not None:
                checked(revision(info(stage, "reply")) == reply)
                os.unlink("reply", dir_fd=stage)
        checked(identity(info(parent, name)) == identity(os.fstat(stage)))
        os.rmdir(name, dir_fd=parent)


def run_command(stage, root, path):
    def drain(pipe, data):
        with pipe:
            while True:
                chunk = pipe.read(8192)
                if not chunk:
                    return
                data.extend(chunk[:preview + 1 - len(data)])

    command = base64.b64decode(request["command"], validate=True).decode("utf-8")
    os.fchdir(root)
    checked(os.getcwd() == path)
    # A background child inheriting this descriptor keeps cleanup out of its cwd.
    with subprocess.Popen([bash, "-c", command], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          pass_fds=(stage,), env=dict(os.environ, RIVET_WORKSPACE=path)) as proc:
        out = bytearray()
        err = bytearray()
        reader = threading.Thread(target=drain, args=(proc.stderr, err))
        reader.start()
        drain(proc.stdout, out)
        reader.join()
        status = proc.wait()
    return dict(status=status if status >= 0 else 128-status, out=encode(out[:preview]),
                err=encode(err[:preview]), cut=max(len(out), len(err)) > preview)


def pack(stage, root, before):
    packed = io.BytesIO()
    with gzip.GzipFile(fileobj=packed, mode="wb", compresslevel=1) as output:
        entries = snapshot(root, output, before)
        output.write(struct.pack(">i", 0))
    data = packed.getvalue()
    reply = None
    if len(data) > page:
        with os.fdopen(open_file(stage, "reply", os.O_WRONLY | os.O_CREAT | os.O_EXCL), "wb") as target:
            target.write(data)
        reply = revision(info(stage, "reply"))
    return dict(size=len(data), data=encode(data[:page]), hash=hashlib.sha256(data).hexdigest(),
                pin=digest((revision(os.fstat(stage)), reply)), proof=proof(stage, root, entries, reply))


def receive(stage):
    offset = request["offset"]
    with os.fdopen(open_file(stage, "reply"), "rb") as source:
        checked(digest((revision(os.fstat(stage)), revision(os.fstat(source.fileno())))) == request["pin"])
        source.seek(offset)
        return dict(offset=offset, data=encode(source.read(page)))


def transfer(parent):
    global phase
    if mode == "clean":
        clean(parent, token, request["proof"])
        return dict(clean=True)
    with checkout(parent, token, mode != "get" and not request["offset"]) as (stage, name):
        if mode == "get":
            return receive(stage)
        pin = upload(stage)
        if mode == "put":
            return dict(pin=pin)
        checked(mode == "run")
        os.mkdir("files", 0o700, dir_fd=stage)
        root = os.open("files", directory, dir_fd=stage)
        try:
            before = unpack(stage, root, seed_pin(stage))
            phase = "after"
            result = run_command(stage, root, os.path.join(home, name, "files"))
            checked(identity(info(parent, name)) == identity(os.fstat(stage)))
            checked(identity(info(stage, "files")) == identity(os.fstat(root)))
            result.update(pack(stage, root, before))
            return result
        finally:
            os.close(root)


phase = "before"
retired = []
try:
    parent = os.open(os.path.expanduser("~"), directory)
    try:
        checked(identity(os.fstat(parent)) == identity(os.stat(home)))
        # Only Rivet can supply a receipt from a verified copy or an abandoned upload.
        for key, expected in request.get("reap", {}).items():
            try:
                clean(parent, key, expected)
                retired.append(key)
            except BlockingIOError:
                pass
            except (OSError, ValueError, KeyError):
                # Gone or changed: no authority to try this receipt again.
                retired.append(key)
        result = transfer(parent)
    finally:
        os.close(parent)
except Exception:
    result = dict(failure=phase)
print(json.dumps(dict(result, token=token, retired=retired)))
