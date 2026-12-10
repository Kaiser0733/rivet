#!/usr/bin/env python3
import argparse
import json
from pathlib import Path
import re
import secrets
import subprocess
from datetime import datetime, timezone

from build import APKS, BASE, digest

TRIALS = [
    ("trusted", "server", "client", "reply", "granted", "heartbeat"),
    ("wrong_key_same_id", "server", "client-wrong", "bind_denied", "denied", None),
    ("debug_key_same_id", "server", "client-debug", "bind_denied", "denied", None),
    ("unrelated_app", "server", "other", "bind_denied", "denied", None),
    ("unrelated_same_signer", "server", "other-same-signer", "identity_denied", "granted", "identity"),
    ("mispinned_server", "server-mispinned", "client", "signer_denied", "granted", "signer"),
    ("restored_trust", "server", "client", "reply", "granted", "heartbeat"),
]


def verify_apks(folder):
    inventory = json.loads((folder / "artifacts.json").read_text())
    signers = {}
    if set(inventory) != {row[0] for row in APKS}:
        raise ValueError("Incomplete APK set")
    for name, _, suffix, key, _ in APKS:
        path = folder / (name + ".apk")
        info = inventory[name]
        if digest(path) != info["sha256"] or path.stat().st_size != info["bytes"]:
            raise ValueError("Artifact changed: " + name)
        if info["package"] != BASE + "." + suffix:
            raise ValueError("Wrong package: " + name)
        cert = info["cert_sha256"]
        if not re.fullmatch(r"[0-9a-f]{64}", cert) or signers.setdefault(key, cert) != cert:
            raise ValueError("Wrong signer pairing: " + name)
    if len(set(signers.values())) != 4:
        raise ValueError("Expected four different disposable signers")
    return inventory


def instrument_receipt(output):
    values = {}
    for key, val in re.findall(r"^INSTRUMENTATION_RESULT: (\w+)=(.*)$", output, re.MULTILINE):
        if key in values:
            raise ValueError("Duplicate instrumentation field: " + key)
        values[key] = val.strip()
    codes = re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)\s*$", output, re.MULTILINE)
    if codes != ["-1"]:
        raise ValueError("Instrumentation did not finish normally: " + output[-250:])
    return values


def judge(trial, result, audit, nonce, caller, server, package):
    _, _, _, outcome, permission, stage = trial
    if not re.fullmatch(r"[0-9a-f]{32}", nonce) or caller == server or min(caller, server) < 10000:
        return False
    expected = {"nonce": nonce, "package": package, "uid": str(caller),
                "permission": permission, "outcome": outcome}
    if outcome == "reply":
        expected["reply"] = f"pong:{nonce}:{caller}:{server}"
    wanted = [f"{nonce} {caller} {server} {stage}"] if stage is not None else []
    return result == expected and audit == wanted


class Device:
    def __init__(self, adb, serial):
        self.base = [adb, "-s", serial]
        self.owned = set()

    def cmd(self, *args, timeout=120):
        proc = subprocess.run([*self.base, *map(str, args)], stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, text=True, timeout=timeout)
        if proc.returncode:
            raise RuntimeError(f"ADB {args[0]} failed ({proc.returncode}): {proc.stdout[-300:]}")
        return proc.stdout.strip()

    def prepare(self):
        if self.cmd("get-state") != "device":
            raise ValueError("The selected device is not ready.")
        users = self.cmd("shell", "pm", "list", "users")
        if re.findall(r"UserInfo\{(\d+):", users) != ["0"]:
            raise ValueError("Use a disposable single-user device; no packages were touched.")
        if self.cmd("shell", "am", "get-current-user") != "0":
            raise ValueError("The primary test user must be active.")
        installed = self.cmd("shell", "pm", "list", "packages", "-u", BASE + ".")
        if installed.strip():
            raise ValueError("P2 fixture IDs already exist; use a fresh device or remove them yourself.")
        props = {key: self.cmd("shell", "getprop", prop) for key, prop in [
            ("api", "ro.build.version.sdk"), ("android", "ro.build.version.release"),
            ("build", "ro.build.id"), ("abi", "ro.product.cpu.abi"), ("qemu", "ro.kernel.qemu")]}
        if int(props["api"]) < 28:
            raise ValueError("This fixture requires Android 9 (API 28) or newer.")
        return props

    def install(self, folder, name, package):
        args = ["install", "-t", "--no-streaming"]
        if package in self.owned:
            args.append("-r")
        output = self.cmd(*args, folder / (name + ".apk"))
        if "Success" not in output.splitlines():
            raise RuntimeError(f"Could not install {name}: {output[-200:]}")
        self.owned.add(package)

    def uninstall(self, package):
        if package in self.owned:
            if self.cmd("uninstall", package) != "Success":
                raise RuntimeError("Could not uninstall " + package)
            self.owned.remove(package)

    def uid(self, package):
        rows = self.cmd("shell", "pm", "list", "packages", "-U", package)
        matches = re.findall(r"^package:" + re.escape(package) + r"\s+uid:(\d+)$", rows, re.MULTILINE)
        if len(matches) != 1:
            raise ValueError("No unique installed UID for " + package)
        return int(matches[0])

    def trial(self, trial, alias, package):
        nonce = secrets.token_hex(16)
        client = self.uid(package)
        server = self.uid(BASE + ".server")
        runner = package + "/" + BASE + ".client.Trial"
        result = instrument_receipt(self.cmd("shell", "am", "instrument", "-w", "-r", "-e",
                                             "nonce", nonce, runner))
        logs = self.cmd("logcat", "-d", "-b", "main", "-v", "raw", "-s", "RivetP2:I", "*:S")
        audit = [s.strip() for s in logs.splitlines() if s.startswith(nonce + " ")]
        return {"name": trial[0], "client_apk": alias, "server_apk": trial[1], "nonce": nonce,
                "installed_client_uid": client, "installed_server_uid": server,
                "instrumentation": result, "service_records": audit,
                "pass": judge(trial, result, audit, nonce, client, server, package)}


def record(device, folder, out):
    inventory = verify_apks(folder)
    report = {"time_utc": datetime.now(timezone.utc).isoformat(), "artifacts": inventory,
              "trials": [], "verdict": "INCOMPLETE"}
    active_server = None
    try:
        report["device"] = device.prepare()
        for trial in TRIALS:
            label, server, client, _, _, _ = trial
            if active_server != server:
                device.install(folder, server, BASE + ".server")
                active_server = server
            package = inventory[client]["package"]
            device.install(folder, client, package)
            receipt = device.trial(trial, client, package)
            report["trials"].append(receipt)
            print(label, "PASS" if receipt["pass"] else "FAIL", receipt["instrumentation"]["outcome"],
                  flush=True)
            device.uninstall(package)
        report["verdict"] = "PASS" if all(r["pass"] for r in report["trials"]) else "FAIL"
    finally:
        try:
            for package in sorted(device.owned.copy()):
                device.uninstall(package)
        finally:
            out.write_text(json.dumps(report, indent=2) + "\n")
    return report["verdict"] == "PASS"


def main():
    parser = argparse.ArgumentParser(description="Run P2 on one explicitly selected disposable Android device.")
    parser.add_argument("--apks", type=Path, required=True)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--out", type=Path, required=True, help="New results JSON")
    parser.add_argument("--adb", default="adb")
    args = parser.parse_args()
    if args.out.exists():
        parser.error("Use a new results path.")
    ok = record(Device(args.adb, args.serial), args.apks.resolve(), args.out)
    raise SystemExit(0 if ok else 1)


if __name__ == "__main__":
    main()
