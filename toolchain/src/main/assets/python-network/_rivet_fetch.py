# SPDX-License-Identifier: Apache-2.0
"""Small HTTP(S) download shim for the Rivet shell, not GNU wget or libcurl.

Curl mode prints status, content type and size by default (to stderr so stdout
stays usable for pipes), supports the flags agents commonly need, and has an
atomic --max-size / -m guard. Wget keeps its older narrow contract.
"""
import io
import os
import re
import socket
import ssl
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request


_USAGE = {
    "wget": "wget [-q] [-O FILE|-] URL",
    "curl": ("curl [-fsSL] [-o FILE|- | -O] [-m SECS] [-w FORMAT] [-I] "
             "[-A UA] [-H 'Name: Value'] [--max-size BYTES] URL"),
}

_HELP = (
    "Rivet download subset: HTTP(S) only, verified TLS.\n\n"
    "curl [-fsSL] [-o FILE|- | -O] [-m SECS] [-w FORMAT] [-I] [-A UA] "
    "[-H 'Name: Value'] [--max-size BYTES] URL\n"
    "  -o FILE, --output FILE   save body to FILE ('-' is stdout)\n"
    "  -O, --remote-name        save under the URL filename\n"
    "  -L, --location           follow verified HTTPS redirects (no downgrade)\n"
    "  -f, --fail               fail on HTTP errors\n"
    "  -s, --silent             accepted for script compatibility\n"
    "  -S, --show-error         accepted for script compatibility\n"
    "  -I, --head               print response headers only\n"
    "  -m SECS, --max-time SECS abort after SECS total\n"
    "  -w FORMAT, --write-out FORMAT  custom completion line "
    "(%{http_code}, %{content_type}, %{size_download}, %{url_effective}, "
    "%{time_total}, %{num_redirects})\n"
    "  -A UA, --user-agent UA   send User-Agent\n"
    "  -H 'Name: Value', --header 'Name: Value'  add request header\n"
    "  --max-size BYTES         refuse bodies larger than BYTES (K/M/G suffix)\n"
    "  --help, -h               show this help\n"
    "  Default completion line on stderr: status=200 type=text/html size=123\n\n"
    "wget [-q] [-O FILE|-] URL\n"
    "  -q                       quiet; -O FILE save output; follows verified redirects\n"
)


class _TooLarge(Exception):
    pass


class _TimedOut(Exception):
    pass


def _url(raw):
    parts = urllib.parse.urlsplit(raw)
    if parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None:
        raise ValueError("expected an HTTP(S) URL without credentials")
    return parts


def _parse_int(text, name):
    match = re.fullmatch(r"(\d+)([kKmMgG]?)", text.strip())
    if not match:
        raise ValueError(f"{name} needs a number")
    scale = {"": 1, "k": 1024, "m": 1024 * 1024, "g": 1024 * 1024 * 1024}[match.group(2).lower()]
    return int(match.group(1)) * scale


def _parse_time(text):
    try:
        value = float(text)
    except ValueError:
        raise ValueError("max-time needs seconds")
    if not value > 0:
        raise ValueError("max-time must be above 0")
    return value


def _take_value(args, arg, index, option):
    if index < len(args):
        return args[index], index + 1
    raise ValueError(f"missing value for {option}")


class _Options:
    def __init__(self, tool):
        self.tool = tool
        self.url = None
        self.follow = tool == "wget"
        self.remote_name = tool == "wget"
        self.output = None
        self.max_time = None
        self.write_out = None
        self.head = False
        self.user_agent = None
        self.headers = []
        self.max_size = None
        self.fail = False


def _parse_wget(args):
    opts = _Options("wget")
    iterator = iter(args)
    for arg in iterator:
        if not arg.startswith("-") or arg == "-":
            if opts.url is not None:
                raise ValueError("expected one URL")
            opts.url = arg
            continue
        if not arg[1:]:
            raise ValueError("missing option")
        # The old wrapper accepted combined options such as -qO-.
        for i, flag in enumerate(arg[1:]):
            if flag == "O":
                if opts.output is not None:
                    raise ValueError("choose one output")
                opts.output = arg[i + 2:] or next(iterator, None)
                if not opts.output:
                    raise ValueError("missing output name")
                opts.remote_name = False
                break
            if flag == "q":
                continue
            raise ValueError("unsupported option")
    if not opts.url:
        raise ValueError("missing URL")
    _url(opts.url)
    return opts


def _parse_curl(args):
    opts = _Options("curl")
    value_options = {
        "-o": "output", "-m": "max_time", "-w": "write_out", "-A": "user_agent",
        "-H": "header", "--output": "output", "--max-time": "max_time",
        "--write-out": "write_out", "--user-agent": "user_agent", "--header": "header",
        "--max-size": "max_size", "--max-filesize": "max_size",
    }
    flag_options = {
        "-L": "follow", "--location": "follow",
        "-I": "head", "--head": "head",
        "-O": "remote_name", "--remote-name": "remote_name",
        "-f": "fail", "--fail": "fail",
        "-s": None, "--silent": None,
        "-S": None, "--show-error": None,
    }
    index = 0
    end_options = False
    while index < len(args):
        arg = args[index]
        index += 1
        if end_options or arg == "-" or not arg.startswith("-"):
            if opts.url is not None:
                raise ValueError("expected one URL")
            opts.url = arg
            end_options = True
            continue
        if arg == "--":
            end_options = True
            continue
        if arg.startswith("--"):
            name, sep, inline = arg.partition("=")
            if name in flag_options and not sep:
                effect = flag_options[name]
                if effect:
                    setattr(opts, effect, True)
                continue
            if name not in value_options:
                raise ValueError("unsupported option")
            value = inline if sep else None
            if not sep:
                value, index = _take_value(args, arg, index, name)
            _set_value(opts, value_options[name], value)
            continue
        # Short option cluster, e.g. -fsSL, -oFILE or -m 5.
        position = 1
        while position < len(arg):
            flag = "-" + arg[position]
            position += 1
            if flag in flag_options:
                effect = flag_options[flag]
                if effect:
                    setattr(opts, effect, True)
                continue
            if flag not in value_options:
                raise ValueError("unsupported option")
            value = arg[position:] if position < len(arg) else None
            if value is None:
                value, index = _take_value(args, arg, index, flag)
            _set_value(opts, value_options[flag], value)
            break
    if not opts.url:
        raise ValueError("missing URL")
    parts = _url(opts.url)
    if opts.output is not None and opts.remote_name:
        raise ValueError("choose one output")
    if opts.remote_name:
        opts.output = parts.path.rsplit("/", 1)[-1] or "index.html"
        if opts.output in (".", "..", "-") or "\\" in opts.output:
            raise ValueError("unsafe remote filename")
    return opts


def _set_value(opts, name, value):
    if name == "output":
        if opts.output is not None or opts.remote_name:
            raise ValueError("choose one output")
        if not value:
            raise ValueError("missing output name")
        opts.output = value
    elif name == "max_time":
        opts.max_time = _parse_time(value)
    elif name == "write_out":
        opts.write_out = value
    elif name == "user_agent":
        if "\r" in value or "\n" in value:
            raise ValueError("invalid header value")
        opts.user_agent = value
    elif name == "header":
        if ":" not in value or "\r" in value or "\n" in value:
            raise ValueError("header must be 'Name: Value'")
        opts.headers.append(value)
    elif name == "max_size":
        opts.max_size = _parse_int(value, "max-size")


def parse(tool, args):
    return _parse_curl(args) if tool == "curl" else _parse_wget(args)


class _Redirects(urllib.request.HTTPRedirectHandler):
    def __init__(self, follow, head=False):
        self.follow = follow
        self.head = head
        self.count = 0

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = _url(newurl)
        if not self.follow:
            raise ValueError("redirect refused; use -L to follow")
        if req.type == "https" and target.scheme != "https":
            raise ValueError("refusing HTTPS downgrade")
        self.count += 1
        method = "HEAD" if self.head else "GET"
        return urllib.request.Request(newurl, headers=dict(req.header_items()), method=method)


class _Metadata:
    def __init__(self):
        self.status = 0
        self.content_type = ""
        self.size_download = 0
        self.url_effective = ""
        self.time_total = 0.0
        self.num_redirects = 0
        self.size_header = 0
        self.reason = ""

    def line(self):
        type_value = self.content_type or "unknown"
        return f"status={self.status} type={type_value} size={self.size_download}"


def _request_headers(opts):
    values = {}
    if opts.user_agent is not None:
        values["User-Agent"] = opts.user_agent
    for raw in opts.headers:
        name, value = raw.split(":", 1)
        name = name.strip()
        value = value.strip()
        if not name:
            raise ValueError("header name is empty")
        # Replace case-insensitively so an explicit -H User-Agent wins.
        for existing in list(values):
            if existing.lower() == name.lower():
                del values[existing]
        values[name] = value
    return values


def _copy(response, dest, max_size, deadline):
    total = 0
    while True:
        if deadline is not None and time.monotonic() > deadline:
            raise _TimedOut()
        try:
            chunk = response.read(64 * 1024)
        except (TimeoutError, socket.timeout):
            raise _TimedOut()
        if not chunk:
            break
        total += len(chunk)
        if max_size is not None and total > max_size:
            raise _TooLarge()
        try:
            dest.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            raise OSError("could not finish the download")
    if response.length:
        raise OSError("truncated response")
    return total


def _headers_text(response, metadata):
    reason = response.reason or ""
    lines = [f"HTTP/1.1 {response.status} {reason}".rstrip()]
    for key, value in response.headers.items():
        lines.append(f"{key}: {value}")
    body = ("\n".join(lines) + "\n").encode("utf-8")
    metadata.size_header = len(body)
    return body


def _write_output(output, data, remote_name):
    if output == "-":
        sys.stdout.buffer.write(data)
        sys.stdout.buffer.flush()
        return
    directory = os.path.dirname(os.path.abspath(output))
    fd, tmp = tempfile.mkstemp(dir=directory)
    try:
        with os.fdopen(fd, "wb") as dest:
            dest.write(data)
        if remote_name:
            os.link(tmp, output)
        else:
            os.replace(tmp, output)
    finally:
        try:
            os.unlink(tmp)
        except FileNotFoundError:
            pass


def _render_format(fmt, metadata):
    if fmt.startswith("@"):
        with open(fmt[1:], encoding="utf-8") as source:
            fmt = source.read()
    escaped = fmt.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t").replace("\\\\", "\\")
    elapsed = metadata.time_total
    speed = (metadata.size_download / elapsed) if elapsed > 0 else 0.0
    values = {
        "http_code": str(metadata.status),
        "response_code": str(metadata.status),
        "content_type": metadata.content_type,
        "size_download": str(metadata.size_download),
        "size_header": str(metadata.size_header),
        "url_effective": metadata.url_effective,
        "time_total": f"{elapsed:.6f}",
        "time_connect": f"{elapsed:.6f}",
        "num_redirects": str(metadata.num_redirects),
        "redirect_url": metadata.url_effective,
        "speed_download": f"{speed:.3f}",
    }

    def replace(match):
        return values.get(match.group(1), "")

    return re.sub(r"%\{([^}]+)\}", replace, escaped).replace("%%", "%")


def _download(opts):
    started = time.monotonic()
    deadline = started + opts.max_time if opts.max_time is not None else None
    timeout = opts.max_time if opts.max_time is not None else 30
    ctx = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE"))
    redirects = _Redirects(opts.follow, head=opts.head)
    opener = urllib.request.build_opener(
        urllib.request.ProxyHandler({}), urllib.request.HTTPSHandler(context=ctx), redirects)
    request = urllib.request.Request(
        opts.url, headers=_request_headers(opts), method="HEAD" if opts.head else "GET")
    metadata = _Metadata()
    try:
        response = opener.open(request, timeout=timeout)
    except (TimeoutError, socket.timeout):
        raise _TimedOut()
    with response:
        metadata.status = response.status
        metadata.reason = response.reason or ""
        metadata.content_type = response.headers.get("Content-Type", "") or ""
        metadata.url_effective = response.geturl() or opts.url
        metadata.num_redirects = redirects.count
        length_header = response.headers.get("Content-Length")
        try:
            declared_length = int(length_header) if length_header is not None else None
        except ValueError:
            declared_length = None
        if opts.max_size is not None and not opts.head and declared_length is not None and \
                declared_length > opts.max_size:
            raise _TooLarge()
        if opts.head:
            header_bytes = _headers_text(response, metadata)
            metadata.size_download = 0
            _write_output(opts.output or "-", header_bytes, opts.remote_name)
        else:
            if opts.output is None:
                opts.output = "-"
            if opts.output == "-":
                if opts.max_size is not None:
                    buffer = io.BytesIO()
                    metadata.size_download = _copy(response, buffer, opts.max_size, deadline)
                    sys.stdout.buffer.write(buffer.getvalue())
                    sys.stdout.buffer.flush()
                else:
                    metadata.size_download = _copy(
                        response, sys.stdout.buffer, opts.max_size, deadline)
            else:
                directory = os.path.dirname(os.path.abspath(opts.output))
                fd, tmp = tempfile.mkstemp(dir=directory)
                try:
                    with os.fdopen(fd, "wb") as dest:
                        metadata.size_download = _copy(response, dest, opts.max_size, deadline)
                    if opts.remote_name:
                        os.link(tmp, opts.output)
                    else:
                        os.replace(tmp, opts.output)
                finally:
                    try:
                        os.unlink(tmp)
                    except FileNotFoundError:
                        pass
    metadata.time_total = time.monotonic() - started
    return metadata


def _finish(opts, metadata):
    if opts.write_out is not None:
        sys.stdout.write(_render_format(opts.write_out, metadata))
        sys.stdout.flush()
    elif opts.tool == "curl":
        print(metadata.line(), file=sys.stderr)


def main(tool, args):
    if any(arg in ("--help", "-h") for arg in args):
        print(_HELP if tool == "curl" else "Rivet download subset: " + _USAGE[tool])
        return 0
    try:
        opts = parse(tool, args)
        metadata = _download(opts)
        _finish(opts, metadata)
        return 0
    except _TimedOut:
        reason = "operation timed out"
    except _TooLarge:
        reason = f"response exceeds --max-size {opts.max_size} bytes" if 'opts' in locals() else "response too large"
    except ValueError as exc:
        reason = f"{exc}. Usage: {_USAGE[tool]}"
    except urllib.error.HTTPError as exc:
        reason = f"HTTP {exc.code}"
    except urllib.error.URLError as exc:
        if isinstance(exc.reason, ssl.SSLCertVerificationError):
            reason = "TLS verification failed"
        elif isinstance(exc.reason, (TimeoutError, socket.timeout)):
            reason = "operation timed out"
        else:
            reason = "connection failed"
    except FileExistsError:
        reason = "output already exists"
    except OSError:
        reason = "could not finish the download"
    print(f"{tool}: {reason}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2:]))
