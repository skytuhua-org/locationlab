#!/usr/bin/env python3
"""Select an available iOS simulator runtime and iPhone device type."""

import argparse
import json
import re
import subprocess
import sys


def version_tuple(value):
    parts = []
    for part in str(value).split("."):
        match = re.match(r"(\d+)", part)
        parts.append(int(match.group(1)) if match else 0)
    return tuple(parts)


def is_ios_runtime(runtime):
    identifier = runtime.get("identifier", "")
    name = runtime.get("name", "")
    return identifier.startswith("com.apple.CoreSimulator.SimRuntime.iOS-") or name.startswith("iOS ")


def device_rank(device):
    name = device.get("name", "")
    generation_match = re.search(r"iPhone (\d+)", name)
    generation = int(generation_match.group(1)) if generation_match else 0
    plain_numbered_iphone = 0 if re.fullmatch(r"iPhone \d+", name) else 1
    return (-generation, plain_numbered_iphone, len(name), name)


def select_plan(runtimes_payload):
    candidates = []
    for runtime in runtimes_payload.get("runtimes", []):
        if not runtime.get("isAvailable") or not is_ios_runtime(runtime):
            continue
        iPhone_types = [
            device
            for device in runtime.get("supportedDeviceTypes", [])
            if device.get("productFamily") == "iPhone" and device.get("identifier")
        ]
        if not iPhone_types:
            continue
        device = sorted(iPhone_types, key=device_rank)[0]
        candidates.append(
            {
                "runtime_identifier": runtime["identifier"],
                "runtime_name": runtime.get("name", runtime["identifier"]),
                "runtime_version": runtime.get("version", "0"),
                "device_type_identifier": device["identifier"],
                "device_type_name": device.get("name", device["identifier"]),
            }
        )
    if not candidates:
        raise ValueError("No available iOS simulator runtime with an iPhone device type")
    return sorted(candidates, key=lambda item: version_tuple(item["runtime_version"]))[-1]


def load_xcrun_runtimes():
    completed = subprocess.run(
        ["xcrun", "simctl", "list", "-j", "runtimes"],
        check=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    return json.loads(completed.stdout)


def self_test():
    payload = {
        "runtimes": [
            {
                "isAvailable": True,
                "version": "17.5",
                "name": "iOS 17.5",
                "identifier": "com.apple.CoreSimulator.SimRuntime.iOS-17-5",
                "supportedDeviceTypes": [
                    {
                        "productFamily": "iPhone",
                        "identifier": "com.apple.CoreSimulator.SimDeviceType.iPhone-15-Pro",
                        "name": "iPhone 15 Pro",
                    },
                    {
                        "productFamily": "iPhone",
                        "identifier": "com.apple.CoreSimulator.SimDeviceType.iPhone-15",
                        "name": "iPhone 15",
                    },
                ],
            },
            {
                "isAvailable": True,
                "version": "18.0",
                "name": "iOS 18.0",
                "identifier": "com.apple.CoreSimulator.SimRuntime.iOS-18-0",
                "supportedDeviceTypes": [
                    {
                        "productFamily": "iPhone",
                        "identifier": "com.apple.CoreSimulator.SimDeviceType.iPhone-16",
                        "name": "iPhone 16",
                    }
                ],
            },
        ]
    }
    plan = select_plan(payload)
    assert plan["runtime_identifier"] == "com.apple.CoreSimulator.SimRuntime.iOS-18-0"
    assert plan["device_type_name"] == "iPhone 16"
    older_payload = dict(payload)
    older_payload["runtimes"] = payload["runtimes"][:1]
    assert select_plan(older_payload)["device_type_name"] == "iPhone 15"
    print("simulator self-test passed")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", nargs="?", choices=["plan"], default="plan")
    parser.add_argument("--shell", action="store_true", help="print tab-separated shell fields")
    parser.add_argument("--self-test", action="store_true", help="run selector self-tests")
    args = parser.parse_args(argv)

    if args.self_test:
        self_test()
        return 0

    try:
        plan = select_plan(load_xcrun_runtimes())
    except (OSError, subprocess.CalledProcessError, ValueError, json.JSONDecodeError) as error:
        print(f"ERROR: cannot select a dedicated iPhone simulator: {error}", file=sys.stderr)
        return 1

    if args.shell:
        print(
            "{}\t{}\t{}\t{}".format(
                plan["runtime_identifier"],
                plan["runtime_name"],
                plan["device_type_identifier"],
                plan["device_type_name"],
            )
        )
    else:
        print(json.dumps(plan, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
