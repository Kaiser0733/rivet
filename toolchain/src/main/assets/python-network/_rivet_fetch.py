# SPDX-License-Identifier: Apache-2.0
"""Single-URL HTTP(S) downloads for the Rivet shell, not GNU wget or libcurl."""
import os
import ssl
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request


_USAGE = {
    "wget": "wget [-q] [-O FILE|-] URL",
    "curl": "curl [-fsSL] [-o FILE|- | -O] URL",
}


def _url(raw):
    parts = urllib.parse.urlsplit(raw)
    if parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None:
        raise ValueError("expected an HTTP(S) URL without credentials")
    return parts


class _Redirects(urllib.request.HTTPRedirectHandler):
    def __init__(self, follow):
        self.follow = follow

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = _url(newurl)
        if not self.follow:
            raise ValueError("redirect refused; use -L to follow")
        if req.type == "https" and target.scheme != "https":
            raise ValueError("refusing HTTPS downgrade")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def parse(tool, args):
    follow = tool == "wget"
    remote_name = follow
    output = None
    url = None
    args = iter(args)
    for arg in args:
        if not arg.startswith("-"):
            if url is not None:
                raise ValueError("expected one URL")
            url = arg
            continue
        if not arg[1:]:
            raise ValueError("missing option")
        for i, flag in enumerate(arg[1:]):
            if flag == ("O" if tool == "wget" else "o"):
                if output is not None or (tool == "curl" and remote_name):
                    raise ValueError("choose one output")
                output = arg[i+2:] or next(args, None)
                if not output:
                    raise ValueError("missing output name")
                remote_name = False
                break
            if tool == "curl" and flag == "L":
                follow = True
            elif tool == "curl" and flag == "O" and output is None:
                remote_name = True
            elif flag not in ("q" if tool == "wget" else "fsS"):
                raise ValueError("unsupported option")
    if not url:
        raise ValueError("missing URL")
    parts = _url(url)
    if remote_name:
        output = parts.path.rsplit("/", 1)[-1] or "index.html"
        if output in (".", "..", "-") or "\\" in output:
            raise ValueError("unsafe remote filename")
    return url, follow, output or "-", remote_name


def _copy(response, dest):
    while chunk := response.read(64 * 1024):
        dest.write(chunk)
    if response.length:
        raise OSError("truncated response")


def download(url, follow, output, remote_name):
    ctx = ssl.create_default_context(cafile=os.environ.get("SSL_CERT_FILE"))
    opener = urllib.request.build_opener(
        urllib.request.ProxyHandler({}), urllib.request.HTTPSHandler(context=ctx), _Redirects(follow))
    with opener.open(url, timeout=30) as response:
        if output == "-":
            _copy(response, sys.stdout.buffer)
            return
        fd, tmp = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(output)))
        try:
            with os.fdopen(fd, "wb") as dest:
                _copy(response, dest)
            if remote_name:
                os.link(tmp, output)
            else:
                os.replace(tmp, output)
        finally:
            try:
                os.unlink(tmp)
            except FileNotFoundError:
                pass


def main(tool, args):
    if args == ["--help"]:
        print("Rivet download subset:", _USAGE[tool])
        return 0
    try:
        download(*parse(tool, args))
        return 0
    except ValueError as exc:
        reason = f"{exc}. Usage: {_USAGE[tool]}"
    except urllib.error.HTTPError as exc:
        reason = f"HTTP {exc.code}"
    except urllib.error.URLError as exc:
        reason = "TLS verification failed" if isinstance(exc.reason, ssl.SSLCertVerificationError) else "connection failed"
    except FileExistsError:
        reason = "output already exists"
    except OSError:
        reason = "could not finish the download"
    print(f"{tool}: {reason}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2:]))
