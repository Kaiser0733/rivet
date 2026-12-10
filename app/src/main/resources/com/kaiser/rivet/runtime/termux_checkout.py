import base64
import fcntl
import hashlib
import json
import os
import shutil
import stat
import subprocess
import sys
import threading

mode, token, bash = sys.argv[1:4]
stage = os.path.join(os.path.expanduser("~"), ".rivet-sync-" + token)
root = os.path.join(stage, "files")
max_entries, max_bytes, max_names, preview = map(int, sys.argv[4:8])


def checked(condition):
    if not condition:
        raise ValueError("unsupported checkout")


def snapshot():
    result = {}
    remaining = max_bytes
    names = 0

    def visit(parent, prefix, depth):
        nonlocal names, remaining
        checked(depth <= 64)
        with os.scandir(parent) as entries:
            for entry in entries:
                name = entry.name
                path = prefix + name
                names += len(path.encode("utf-8"))
                checked(len(result) < max_entries and names <= max_names)
                item = entry.stat(follow_symlinks=False)
                if stat.S_ISDIR(item.st_mode):
                    result[path] = None
                    fd = os.open(name, os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
                    try:
                        visit(fd, path + "/", depth + 1)
                    finally:
                        os.close(fd)
                    continue
                checked(stat.S_ISREG(item.st_mode) and item.st_nlink == 1)
                fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=parent)
                with os.fdopen(fd, "rb") as handle:
                    before = os.fstat(fd)
                    checked(stat.S_ISREG(before.st_mode) and before.st_nlink == 1 and
                            (before.st_dev, before.st_ino) == (item.st_dev, item.st_ino))
                    data = handle.read(remaining + 1)
                    after = os.fstat(fd)
                remaining -= len(data)
                checked(remaining >= 0 and before.st_size == after.st_size == len(data) and
                        before.st_ctime_ns == after.st_ctime_ns)
                result[path] = base64.b64encode(data).decode("ascii")

    stage_fd = os.open(stage, os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fd = os.open("files", os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=stage_fd)
        try:
            identity = (os.fstat(stage_fd).st_ino, os.fstat(fd).st_ino)
            visit(fd, "", 0)
        finally:
            os.close(fd)
    finally:
        os.close(stage_fd)
    return result, identity


def checksum(files, identity):
    return hashlib.sha256(json.dumps((files, identity), sort_keys=True).encode("ascii")).hexdigest()


def run_command():
    def drain(pipe, data):
        with pipe:
            while True:
                chunk = pipe.read(8192)
                if not chunk:
                    return
                data.extend(chunk[:preview + 1 - len(data)])

    with subprocess.Popen([bash, "-c", sys.argv[9]], cwd=root, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, env=dict(os.environ, RIVET_WORKSPACE=root)) as proc:
        out = bytearray()
        err = bytearray()
        reader = threading.Thread(target=drain, args=(proc.stderr, err))
        reader.start()
        drain(proc.stdout, out)
        reader.join()
        status = proc.wait()

    def encoded(data):
        return base64.b64encode(data[:preview]).decode("ascii")

    return status, encoded(out), encoded(err), max(len(out), len(err)) > preview


def reserve():
    home = os.path.dirname(stage)
    # Lock the directory, not a file supplied by a previous shell command.
    fd = os.open(home, os.O_DIRECTORY)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX)
        with os.scandir(home) as entries:
            retained = sum(1 for ent in entries if ent.name.startswith(".rivet-sync-"))
        if retained >= 3:
            return False
        os.mkdir(stage, 0o700)
        return True
    finally:
        os.close(fd)


phase = "before"
try:
    if mode == "clean":
        checked(checksum(*snapshot()) == sys.argv[8])
        # The command can also write beside its cwd. Those are not synced project files.
        checked(os.listdir(stage) == ["files"])
        shutil.rmtree(root)
        os.rmdir(stage)
        sys.exit(0)
    seed = json.loads(sys.argv[8])
    if not reserve():
        print(json.dumps(dict(token=token, failure="retained")))
        sys.exit(0)
    os.mkdir(root, 0o700)
    original = (os.stat(stage).st_ino, os.stat(root).st_ino)
    for name, content in seed.items():
        checked(all(part not in ("", ".", "..") for part in name.split("/")))
        target = os.path.join(root, name)
        if content is None:
            os.mkdir(target, 0o700)
        else:
            with open(target, "xb") as output:
                output.write(base64.b64decode(content, validate=True))
    phase = "after"
    status, out, err, cut = run_command()
    tree, identity = snapshot()
    checked(identity == original)
    print(json.dumps(dict(token=token, tree=tree, sum=checksum(tree, identity), out=out, err=err,
                          status=status if status >= 0 else 128-status, cut=cut)))
except Exception:
    if mode == "clean":
        sys.exit(1)
    print(json.dumps(dict(token=token, failure=phase)))
