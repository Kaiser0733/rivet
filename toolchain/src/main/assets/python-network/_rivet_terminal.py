# SPDX-License-Identifier: Apache-2.0
"""Terminal helper shims for Rivet: open HTTP(S) links and read/write the Android clipboard."""
import base64
import binascii
import os
import socket
import sys
from urllib.parse import urlsplit

MAX_TEXT_BYTES = 1024 * 1024
MAX_REPLY_BYTES = 2 * 1024 * 1024
TOOL_NAMES = ("xdg-open", "termux-clipboard-set", "termux-clipboard-get", "xclip", "xsel")


class BridgeError(Exception):
    pass


def _bridge_address():
    address = os.environ.get("RIVET_TERMINAL_BRIDGE", "")
    token = os.environ.get("RIVET_TERMINAL_BRIDGE_TOKEN", "")
    host, sep, port = address.rpartition(":")
    if not sep or host != "127.0.0.1" or not port.isdecimal() or not token:
        raise BridgeError("Rivet's terminal bridge is unavailable. Keep Rivet open and try again.")
    number = int(port)
    if number < 1 or number > 65535:
        raise BridgeError("Rivet's terminal bridge is unavailable. Keep Rivet open and try again.")
    return host, number, token


def _read_line(stream):
    data = bytearray()
    while True:
        chunk = stream.recv(4096)
        if not chunk:
            break
        data.extend(chunk)
        if b"\n" in data or len(data) > MAX_REPLY_BYTES:
            break
    if b"\n" not in data:
        raise BridgeError("Rivet's terminal bridge closed without a reply.")
    return bytes(data).split(b"\n", 1)[0].decode("ascii", "strict")


def _request(command, text=None):
    host, port, token = _bridge_address()
    payload = "-" if text is None else base64.b64encode(text.encode("utf-8")).decode("ascii")
    request = f"RIVET1\t{token}\t{command}\t{payload}\n".encode("ascii")
    if len(request) > MAX_REPLY_BYTES:
        raise BridgeError("Text is too large.")
    try:
        with socket.create_connection((host, port), timeout=5) as connection:
            connection.settimeout(5)
            connection.sendall(request)
            try:
                connection.shutdown(socket.SHUT_WR)
            except OSError:
                pass
            reply = _read_line(connection)
    except BridgeError:
        raise
    except OSError:
        raise BridgeError("Rivet's terminal bridge is unavailable. Keep Rivet open and try again.")
    if reply == "OK":
        return ""
    if reply.startswith("OK\t"):
        try:
            return base64.b64decode(reply[3:], validate=True).decode("utf-8")
        except (ValueError, binascii.Error, UnicodeDecodeError):
            raise BridgeError("Rivet's terminal bridge sent an unreadable reply.")
    if reply.startswith("ERR\t"):
        raise BridgeError(reply[4:])
    raise BridgeError("Rivet's terminal bridge sent an unreadable reply.")


def _read_stdin():
    raw = sys.stdin.buffer.read(MAX_TEXT_BYTES + 1)
    if len(raw) > MAX_TEXT_BYTES:
        raise BridgeError("Text is too large for the clipboard.")
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        raise BridgeError("Clipboard text must be UTF-8.")


def _clipboard_set(text):
    if len(text.encode("utf-8")) > MAX_TEXT_BYTES:
        raise BridgeError("Text is too large for the clipboard.")
    _request("CLIP_SET", text)


def _clipboard_get():
    sys.stdout.write(_request("CLIP_GET"))
    sys.stdout.flush()


def _valid_web_url(raw):
    if not raw or len(raw) > 4096:
        return False
    if any(ch.isspace() or ord(ch) < 0x20 or ord(ch) == 0x7f for ch in raw):
        return False
    try:
        parts = urlsplit(raw)
        if parts.scheme.lower() not in ("http", "https") or not parts.hostname:
            return False
        if parts.username is not None or parts.password is not None:
            return False
        if "@" in parts.netloc:
            return False
        _ = parts.port
    except ValueError:
        return False
    return True


def _xdg_open(args):
    if len(args) == 2 and args[0] == "--":
        args = args[1:]
    if len(args) != 1:
        raise BridgeError("usage: xdg-open https://example.com")
    url = args[0]
    if not _valid_web_url(url):
        raise BridgeError("only http and https URLs can be opened.")
    _request("OPEN", url)


def _termux_clipboard_set(args):
    text = " ".join(args) if args else _read_stdin()
    _clipboard_set(text)


def _termux_clipboard_get(args):
    if args:
        raise BridgeError("usage: termux-clipboard-get")
    _clipboard_get()


def _xclip(args):
    mode = None
    remove_last_newline = False
    index = 0
    while index < len(args):
        arg = args[index]
        if arg in ("-in", "-i"):
            mode = "set"
        elif arg in ("-out", "-o"):
            mode = "get"
        elif arg in ("-selection", "-sel"):
            index += 1
            if index >= len(args) or args[index].lower() not in ("clipboard", "primary"):
                raise BridgeError("usage: xclip -selection clipboard [-in|-out]")
        elif arg in ("-target", "-t"):
            index += 1
            if index >= len(args):
                raise BridgeError("missing target after -target.")
        elif arg in ("-silent", "-quiet"):
            pass
        elif arg == "-rmlastnl":
            remove_last_newline = True
        elif arg == "-loops":
            index += 1
            if index >= len(args):
                raise BridgeError("missing count after -loops.")
        elif arg.startswith("-"):
            raise BridgeError(f"unsupported option {arg}.")
        else:
            raise BridgeError("unexpected argument.")
        index += 1
    if mode is None:
        mode = "set"
    if mode == "get":
        _clipboard_get()
    else:
        text = _read_stdin()
        if remove_last_newline and text.endswith("\n"):
            text = text[:-1]
        _clipboard_set(text)


def _xsel(args):
    mode = None
    clear = False
    for index, arg in enumerate(args):
        if arg in ("--clipboard", "-b", "--primary", "-p"):
            pass
        elif arg in ("--input", "-i", "--set", "-s"):
            mode = "set"
        elif arg in ("--output", "-o"):
            mode = "get"
        elif arg == "--clear":
            clear = True
        elif arg.startswith("-"):
            raise BridgeError(f"unsupported option {arg}.")
        else:
            raise BridgeError("unexpected argument.")
    if mode is None:
        mode = "get"
    if clear:
        _clipboard_set("")
    elif mode == "get":
        _clipboard_get()
    else:
        _clipboard_set(_read_stdin())


def main(tool, args):
    if tool == "xdg-open":
        _xdg_open(args)
    elif tool == "termux-clipboard-set":
        _termux_clipboard_set(args)
    elif tool == "termux-clipboard-get":
        _termux_clipboard_get(args)
    elif tool == "xclip":
        _xclip(args)
    elif tool == "xsel":
        _xsel(args)
    else:
        raise BridgeError(f"unknown terminal shim {tool}.")


if __name__ == "__main__":
    tool = os.path.basename(sys.argv[1]) if len(sys.argv) > 1 else ""
    arguments = sys.argv[2:]
    try:
        main(tool, arguments)
        sys.exit(0)
    except BridgeError as error:
        print(f"{tool or 'rivet-terminal'}: {error}", file=sys.stderr)
        sys.exit(1)
    except KeyboardInterrupt:
        sys.exit(130)
