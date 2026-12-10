#!/usr/bin/env python3
import argparse
import json
from pathlib import Path

from run import Device, TRIALS, verify_apks


def record(device, folder, output):
    artifacts = verify_apks(folder)
    receipt = {"control": "authorized client and same-key other client installed together",
               "artifacts": {k: artifacts[k] for k in ("server", "client", "other-same-signer")},
               "trials": [], "verdict": "INCOMPLETE"}
    try:
        receipt["device"] = device.prepare()
        for app in receipt["artifacts"]:
            device.install(folder, app, artifacts[app]["package"])
        for trial in (TRIALS[0], TRIALS[4]):
            client = trial[2]
            row = device.trial(trial, client, artifacts[client]["package"])
            receipt["trials"].append(row)
        good, other = receipt["trials"]
        separated = (good["installed_client_uid"] != other["installed_client_uid"]
                     and good["installed_server_uid"] == other["installed_server_uid"]
                     and good["nonce"] != other["nonce"])
        passed = good["pass"] and other["pass"] and separated
        receipt["verdict"] = "CONTROL_PASS" if passed else "CONTROL_FAIL"
    finally:
        try:
            for package in sorted(device.owned.copy()):
                device.uninstall(package)
        finally:
            output.write_text(json.dumps(receipt, indent=2) + "\n")
    print(receipt["verdict"])
    return passed


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Run the additional, co-installed same-signer control.")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apks", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--adb", default="adb")
    args = parser.parse_args()
    if args.out.exists():
        parser.error("Use a new results path.")
    raise SystemExit(0 if record(Device(args.adb, args.serial), args.apks.resolve(), args.out) else 1)
