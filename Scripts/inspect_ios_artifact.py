#!/usr/bin/env python3
"""Inspect an iOS app bundle or the project version/bundle metadata."""

import argparse
import os
import plistlib
import re
import subprocess
import sys
import tempfile


def unquote(value):
    return value.strip().strip('"').strip("'")


def scalar_setting(text, key):
    match = re.search(r"^\s*{}:\s*([^#\s]+)\s*$".format(re.escape(key)), text, re.MULTILINE)
    return unquote(match.group(1)) if match else None


def project_metadata(path):
    with open(path, "r", encoding="utf-8") as handle:
        text = handle.read()
    bundle_ids = {}
    in_targets = False
    current_target = None
    for line in text.splitlines():
        if re.match(r"^targets:\s*$", line):
            in_targets = True
            continue
        if in_targets and re.match(r"^[A-Za-z_][^:]*:\s*$", line):
            in_targets = False
        if not in_targets:
            continue
        target_match = re.match(r"^  ([A-Za-z0-9_]+):\s*$", line)
        if target_match:
            current_target = target_match.group(1)
            continue
        id_match = re.match(r"^\s+PRODUCT_BUNDLE_IDENTIFIER:\s*([^#\s]+)\s*$", line)
        if current_target and id_match:
            bundle_ids[current_target] = unquote(id_match.group(1))
    return {
        "marketing_version": scalar_setting(text, "MARKETING_VERSION"),
        "build_number": scalar_setting(text, "CURRENT_PROJECT_VERSION"),
        "targeted_device_family": scalar_setting(text, "TARGETED_DEVICE_FAMILY"),
        "bundle_ids": bundle_ids,
    }


def check_project(path):
    metadata = project_metadata(path)
    errors = []
    if not metadata["marketing_version"]:
        errors.append("MARKETING_VERSION missing")
    if not metadata["build_number"]:
        errors.append("CURRENT_PROJECT_VERSION missing")
    if len(metadata["bundle_ids"]) < 2:
        errors.append("fewer than two target bundle identifiers found")
    if len(set(metadata["bundle_ids"].values())) != len(metadata["bundle_ids"]):
        errors.append("target bundle identifiers are not unique")
    if errors:
        for error in errors:
            print(f"ERROR: {error}", file=sys.stderr)
        return 1
    print("PROJECT_METADATA_OK marketing_version={} build_number={} bundle_ids={}".format(
        metadata["marketing_version"],
        metadata["build_number"],
        ",".join(sorted(metadata["bundle_ids"].values())),
    ))
    return 0


def run_text(command):
    completed = subprocess.run(
        command,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        errors="replace",
    )
    return completed.returncode, completed.stdout, completed.stderr


def inspect_artifact(path, project_file, target, require_iphone_only=False, require_distribution_signature=False, forbid_debug_hooks=False):
    errors = []
    warnings = []
    if not os.path.isdir(path):
        return 1, [], [f"artifact directory does not exist: {path}"], []
    info_path = os.path.join(path, "Info.plist")
    if not os.path.isfile(info_path):
        return 1, [], [f"Info.plist missing in {path}"], []
    try:
        with open(info_path, "rb") as handle:
            info = plistlib.load(handle)
    except (OSError, plistlib.InvalidFileException) as error:
        return 1, [], [f"cannot parse Info.plist: {error}"], []

    metadata = project_metadata(project_file) if project_file else {
        "marketing_version": None,
        "build_number": None,
        "targeted_device_family": None,
        "bundle_ids": {},
    }
    executable_name = info.get("CFBundleExecutable")
    executable = os.path.join(path, executable_name) if executable_name else None
    if not executable_name or not executable or not os.path.isfile(executable):
        errors.append("CFBundleExecutable missing from bundle")

    expected_bundle_id = metadata["bundle_ids"].get(target) if target else None
    actual_bundle_id = info.get("CFBundleIdentifier")
    if expected_bundle_id and actual_bundle_id != expected_bundle_id:
        errors.append(f"bundle identifier {actual_bundle_id!r} != project value {expected_bundle_id!r}")
    if metadata["marketing_version"] and info.get("CFBundleShortVersionString") != metadata["marketing_version"]:
        errors.append(
            "marketing version {!r} != project value {!r}".format(
                info.get("CFBundleShortVersionString"), metadata["marketing_version"]
            )
        )
    if metadata["build_number"] and info.get("CFBundleVersion") != metadata["build_number"]:
        errors.append(
            "build number {!r} != project value {!r}".format(
                info.get("CFBundleVersion"), metadata["build_number"]
            )
        )
    if not info.get("MinimumOSVersion"):
        errors.append("MinimumOSVersion missing")
    if not info.get("CFBundleSupportedPlatforms"):
        errors.append("CFBundleSupportedPlatforms missing")

    family = info.get("UIDeviceFamily", [])
    if require_iphone_only and family != [1]:
        errors.append(f"UIDeviceFamily {family!r} is not iPhone-only [1]")
    elif metadata["targeted_device_family"] == "1" and family != [1]:
        warnings.append(
            f"UIDeviceFamily {family!r} does not match project iPhone-only setting 1; shared project.yml review required"
        )

    architectures = "unknown"
    if executable and os.path.isfile(executable):
        code, stdout, _stderr = run_text(["lipo", "-info", executable])
        if code == 0 and "are:" in stdout:
            architectures = stdout.split("are:", 1)[1].strip().replace(" ", ",")
        else:
            code, stdout, _stderr = run_text(["file", executable])
            if code == 0:
                architectures = stdout.strip()

    debug_hook_marker_count = None
    if forbid_debug_hooks and executable and os.path.isfile(executable):
        code, stdout, stderr = run_text(["strings", executable])
        if code != 0:
            errors.append(f"cannot inspect binary for debug hooks: {stderr.strip() or 'strings failed'}")
        else:
            debug_hook_marker_count = stdout.count("-uitest-")
            if debug_hook_marker_count:
                errors.append("release artifact contains UI-test/debug hook activation markers")

    signature = "unknown"
    team_identifier = "unknown"
    _code, stdout, stderr = run_text(["codesign", "-dv", path])
    signing_text = stdout + stderr
    signature_match = re.search(r"^Signature=(.+)$", signing_text, re.MULTILINE)
    team_match = re.search(r"^TeamIdentifier=(.+)$", signing_text, re.MULTILINE)
    if signature_match:
        signature = signature_match.group(1).strip()
    elif "code object is not signed at all" in signing_text:
        signature = "unsigned"
    if team_match:
        team_identifier = team_match.group(1).strip()
    if require_distribution_signature and (signature in {"unsigned", "adhoc", "unknown"} or team_identifier in {"not set", "unknown"}):
        errors.append("artifact does not have a distribution signing identity/team")

    _code, entitlement_stdout, entitlement_stderr = run_text(["codesign", "-d", "--entitlements", "-", path])
    entitlement_bytes = len(entitlement_stdout.encode("utf-8"))
    privacy_count = sum(
        1
        for _root, _dirs, files in os.walk(path)
        for name in files
        if name == "PrivacyInfo.xcprivacy"
    )

    fields = [
        ("artifact", path),
        ("target", target or "unspecified"),
        ("bundle_identifier", actual_bundle_id or "missing"),
        ("marketing_version", info.get("CFBundleShortVersionString", "missing")),
        ("build_number", info.get("CFBundleVersion", "missing")),
        ("minimum_os_version", info.get("MinimumOSVersion", "missing")),
        ("supported_platforms", ",".join(info.get("CFBundleSupportedPlatforms", [])) or "missing"),
        ("device_family", ",".join(str(item) for item in family) or "missing"),
        ("architectures", architectures),
        ("signature", signature),
        ("team_identifier", team_identifier),
        ("entitlements_xml_bytes", str(entitlement_bytes)),
        ("privacy_manifest_count", str(privacy_count)),
        ("debug_hook_marker_count", str(debug_hook_marker_count) if debug_hook_marker_count is not None else "not_scanned"),
    ]
    if entitlement_stderr.strip() and "Executable=" not in entitlement_stderr:
        warnings.append("codesign entitlement inspection emitted unexpected output")
    return (1 if errors else 0), fields, errors, warnings


def self_test():
    with tempfile.TemporaryDirectory() as directory:
        project = os.path.join(directory, "project.yml")
        with open(project, "w", encoding="utf-8") as handle:
            handle.write("""settings:
  base:
    MARKETING_VERSION: '0.1.0'
    CURRENT_PROJECT_VERSION: '1'
    TARGETED_DEVICE_FAMILY: '1'
targets:
  LocationLab:
    settings:
      base:
        PRODUCT_BUNDLE_IDENTIFIER: org.example.app
  LocationObserver:
    settings:
      base:
        PRODUCT_BUNDLE_IDENTIFIER: org.example.observer
""")
        assert check_project(project) == 0
        app = os.path.join(directory, "LocationLab.app")
        os.mkdir(app)
        with open(os.path.join(app, "Info.plist"), "wb") as handle:
            plistlib.dump({
                "CFBundleExecutable": "LocationLab",
                "CFBundleIdentifier": "org.example.app",
                "CFBundleShortVersionString": "0.1.0",
                "CFBundleVersion": "1",
                "MinimumOSVersion": "17.0",
                "CFBundleSupportedPlatforms": ["iPhoneSimulator"],
                "UIDeviceFamily": [1],
            }, handle)
        executable = os.path.join(app, "LocationLab")
        with open(executable, "w", encoding="utf-8") as handle:
            handle.write("#!/bin/sh\n")
        os.chmod(executable, 0o755)
        status, fields, errors, _warnings = inspect_artifact(app, project, "LocationLab", forbid_debug_hooks=True)
        assert status == 0, errors
        assert dict(fields)["bundle_identifier"] == "org.example.app"
        assert dict(fields)["debug_hook_marker_count"] == "0"
        unscanned_status, unscanned_fields, unscanned_errors, _unscanned_warnings = inspect_artifact(app, project, "LocationLab")
        assert unscanned_status == 0, unscanned_errors
        assert dict(unscanned_fields)["debug_hook_marker_count"] == "not_scanned"
        with open(executable, "a", encoding="utf-8") as handle:
            handle.write("\n# -uitest-device-unavailable\n")
        hook_status, _hook_fields, hook_errors, _hook_warnings = inspect_artifact(
            app, project, "LocationLab", forbid_debug_hooks=True
        )
        assert hook_status == 1
        assert any("debug hook" in error for error in hook_errors)
        missing_status, missing_fields, missing_errors, missing_warnings = inspect_artifact(
            os.path.join(directory, "Missing.app"), project, "LocationLab"
        )
        assert missing_status == 1
        assert missing_fields == []
        assert len(missing_errors) == 1
        assert missing_warnings == []
    print("inspect_ios_artifact self-test passed")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("artifact", nargs="?", help="path to a built .app bundle")
    parser.add_argument("--project-file", default="project.yml")
    parser.add_argument("--target", default=None)
    parser.add_argument("--check-project", metavar="PROJECT_YML", help="only validate project metadata")
    parser.add_argument("--require-iphone-only", action="store_true")
    parser.add_argument("--require-distribution-signature", action="store_true")
    parser.add_argument("--forbid-debug-hooks", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args(argv)

    if args.self_test:
        self_test()
        return 0
    if args.check_project:
        return check_project(args.check_project)
    if not args.artifact:
        parser.error("artifact is required unless --check-project or --self-test is used")

    status, fields, errors, warnings = inspect_artifact(
        args.artifact,
        args.project_file,
        args.target,
        require_iphone_only=args.require_iphone_only,
        require_distribution_signature=args.require_distribution_signature,
        forbid_debug_hooks=args.forbid_debug_hooks,
    )
    for key, value in fields:
        print(f"{key}={value}")
    for warning in warnings:
        print(f"warning={warning}")
    for error in errors:
        print(f"ERROR: {error}", file=sys.stderr)
    if status == 0:
        print("ARTIFACT_INSPECT_OK")
    return status


if __name__ == "__main__":
    sys.exit(main())
