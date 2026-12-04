#!/usr/bin/env python3
"""Fail unless an XCTest log proves a nonzero number of executed tests."""

import argparse
import re
import sys

EXECUTED_RE = re.compile(r"Executed\s+(\d+)\s+tests?,\s+with\s+(?:(\d+)\s+tests?\s+skipped\s+and\s+)?(\d+)\s+failures?")


def analyze(text):
    matches = []
    all_tests_matches = []
    capture_all_tests = False
    for line_number, line in enumerate(text.splitlines(), 1):
        if re.search(r"Test Suite 'All tests' (passed|failed)", line):
            capture_all_tests = True
        match = EXECUTED_RE.search(line)
        if match:
            item = {
                "executed": int(match.group(1)) - int(match.group(2) or 0),
                "failures": int(match.group(3)),
                "line_number": line_number,
                "line": line.strip(),
            }
            matches.append(item)
            if capture_all_tests:
                all_tests_matches.append(item)
                capture_all_tests = False
    if not matches:
        return None
    if all_tests_matches:
        return {
            "executed": sum(item["executed"] for item in all_tests_matches),
            "failures": sum(item["failures"] for item in all_tests_matches),
            "line_number": all_tests_matches[-1]["line_number"],
            "line": all_tests_matches[-1]["line"],
        }
    return {
        "executed": max(item["executed"] for item in matches),
        "failures": max(item["failures"] for item in matches),
        "line_number": max(matches, key=lambda item: item["executed"])["line_number"],
        "line": max(matches, key=lambda item: item["executed"])["line"],
    }


def self_test():
    sample = """
Test Suite 'LocationLabUITests' passed at 2026-12-03 22:37:34.688.
\t Executed 10 tests, with 0 failures (0 unexpected) in 111.828 (111.834) seconds
Test Suite 'All tests' passed at 2026-12-03 22:37:34.689.
\t Executed 10 tests, with 0 failures (0 unexpected) in 111.828 (111.837) seconds
"""
    result = analyze(sample)
    assert result is not None
    assert result["executed"] == 10
    assert result["failures"] == 0
    two_bundles = sample + sample.replace("LocationLabUITests", "LocationLabPlatformTests").replace("10 tests", "10 tests")
    assert analyze(two_bundles)["executed"] == 20
    assert analyze("Executed 0 tests, with 0 failures (0 unexpected) in 0 seconds")["executed"] == 0
    assert analyze("Executed 6 tests, with 1 test skipped and 0 failures (0 unexpected) in 0 seconds")["executed"] == 5
    assert analyze("Test Suite 'All tests' passed.\n\t Executed 6 tests, with 1 test skipped and 0 failures (0 unexpected) in 0 seconds")["executed"] == 5
    assert analyze("no test result here") is None
    print("xctest_log_check self-test passed")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", nargs="?", help="xcodebuild or swift test log to inspect")
    parser.add_argument("--label", default="tests", help="human-readable check label")
    parser.add_argument("--minimum", type=int, default=1, help="minimum executed XCTest count")
    parser.add_argument("--self-test", action="store_true", help="run parser self-tests")
    args = parser.parse_args(argv)

    if args.self_test:
        self_test()
        return 0
    if not args.log:
        parser.error("log is required unless --self-test is used")
    if args.minimum < 1:
        parser.error("--minimum must be at least 1")

    try:
        with open(args.log, "r", encoding="utf-8", errors="replace") as handle:
            result = analyze(handle.read())
    except OSError as error:
        print(f"ERROR: cannot read {args.log}: {error}", file=sys.stderr)
        return 1

    if result is None:
        print(
            f"ERROR: no XCTest 'Executed N tests' result found in {args.log}; refusing a green no-op for {args.label}.",
            file=sys.stderr,
        )
        return 1
    if result["executed"] < args.minimum:
        print(
            f"ERROR: {args.label} executed {result['executed']} XCTest cases, below required minimum {args.minimum}.",
            file=sys.stderr,
        )
        return 1
    if result["failures"] != 0:
        print(
            f"ERROR: {args.label} reports {result['failures']} XCTest failures.",
            file=sys.stderr,
        )
        return 1

    print(
        "XCTEST_COUNT_OK label={} executed={} failures={} line={}".format(
            args.label, result["executed"], result["failures"], result["line_number"]
        )
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
