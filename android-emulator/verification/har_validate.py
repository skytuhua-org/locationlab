#!/usr/bin/env python3
"""
Independent Human Activity Recognition (HAR) & biomechanical validation suite
for LocationLab Android Emulator 50 Hz REALISTIC_NOISE IMU traces.

Evaluates 20-second 50 Hz CSV traces (stationary, walking, running, bike, car)
against published UCI-HAR / WISDM / Android ActivityRecognition biomechanical
criteria using only IMU signals (accelerometer + gyroscope) for classification.
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Dict, List, Tuple

import numpy as np
from scipy import signal

PROFILES = ["STATIONARY", "WALKING", "RUNNING", "BIKE", "CAR"]
GRAVITY_MPS2 = 9.80665


@dataclass
class ProfileMetrics:
    profile: str
    sample_count: int
    sample_rate_hz: float
    duration_s: float
    mean_speed_mps: float
    accel_mag_mean: float
    accel_dyn_rms: float
    accel_p2p: float
    dominant_freq_hz: float
    dominant_peak_ratio: float
    broadband_energy_ratio_2_18hz: float
    step_count: int
    gyro_rms: float
    gyro_peak: float
    predicted_class: str
    passed: bool
    failures: List[str]


def load_trace(csv_path: Path) -> Dict[str, np.ndarray]:
    cols: Dict[str, List[float]] = {
        "time_s": [],
        "ax": [], "ay": [], "az": [],
        "gx": [], "gy": [], "gz": [],
        "mx": [], "my": [], "mz": [],
        "speed_mps": [],
    }
    with csv_path.open("r", encoding="utf-8", newline="") as f:
        reader = csv.DictReader(f)
        for row in reader:
            for k in cols:
                cols[k].append(float(row[k]))
    return {k: np.asarray(v, dtype=np.float64) for k, v in cols.items()}


def compute_fft_features(dyn_mag: np.ndarray, fs: float) -> Tuple[float, float, float]:
    """Compute dominant frequency (0.5-20 Hz), narrowband peak ratio, and 2-18 Hz broadband ratio."""
    n = len(dyn_mag)
    window = np.hanning(n)
    centered = dyn_mag - np.mean(dyn_mag)
    spec = np.abs(np.fft.rfft(centered * window)) ** 2
    freqs = np.fft.rfftfreq(n, d=1.0 / fs)

    band_mask = (freqs >= 0.5) & (freqs <= 20.0)
    band_freqs = freqs[band_mask]
    band_power = spec[band_mask]
    total_power = float(np.sum(band_power)) + 1e-12

    peak_idx = int(np.argmax(band_power))
    dom_freq = float(band_freqs[peak_idx])

    # Fraction of total 0.5-20 Hz power concentrated within +/- 0.35 Hz of the dominant frequency
    narrow_mask = np.abs(band_freqs - dom_freq) <= 0.35
    dom_peak_ratio = float(np.sum(band_power[narrow_mask]) / total_power)

    # Fraction of energy in 2.5-18 Hz road/vibration band
    broad_mask = (band_freqs >= 2.5) & (band_freqs <= 18.0)
    broadband_ratio = float(np.sum(band_power[broad_mask]) / total_power)

    return dom_freq, dom_peak_ratio, broadband_ratio


def count_steps(dyn_mag: np.ndarray, fs: float) -> int:
    """
    Independent biomechanical peak-based step counter:
    - 4th-order zero-phase Butterworth bandpass [0.8, 4.5] Hz
    - Minimum peak height 1.15 m/s^2 and prominence 1.40 m/s^2 (rejects stationary/car/bike rumble)
    - Refractory period 0.25 s (max 4.0 steps/s)
    """
    sos = signal.butter(4, [0.8, 4.5], btype="bandpass", fs=fs, output="sos")
    filtered = signal.sosfiltfilt(sos, dyn_mag)
    min_distance = max(1, int(round(0.25 * fs)))
    peaks, _ = signal.find_peaks(
        filtered,
        height=1.15,
        prominence=1.40,
        distance=min_distance,
    )
    return int(len(peaks))


def classify_har(
    accel_dyn_rms: float,
    accel_p2p: float,
    dom_freq_hz: float,
    dom_peak_ratio: float,
    broadband_ratio: float,
    step_count: int,
    gyro_rms: float,
) -> str:
    """
    IMU-only rule + feature-space HAR classifier (no GPS speed input).
    Separates [STATIONARY, WALKING, RUNNING, BIKE, CAR] using biomechanical features.
    """
    if accel_dyn_rms < 0.15 and gyro_rms < 0.03:
        return "STATIONARY"

    # High-impact running gait: high RMS/p2p, high step rate >= 2.35 Hz, strong gyro swing
    if accel_dyn_rms >= 2.8 and accel_p2p >= 9.5 and dom_freq_hz >= 2.35 and step_count >= 45:
        return "RUNNING"

    # Bipedal walking gait: 1.5-2.35 Hz periodic step impacts, clear step count, moderate-high gyro
    if (
        1.1 <= accel_dyn_rms <= 4.8
        and 3.2 <= accel_p2p <= 11.0
        and 1.45 <= dom_freq_hz <= 2.35
        and step_count >= 25
    ):
        return "WALKING"

    # Cycling vs Car: bike has 1.0-1.85 Hz pedal cadence + higher handlebar gyro + higher RMS than car
    if (
        accel_dyn_rms >= 0.45
        and gyro_rms >= 0.12
        and (0.95 <= dom_freq_hz <= 1.85 or broadband_ratio >= 0.15)
    ):
        return "BIKE"

    return "CAR"


def evaluate_profile(profile: str, csv_path: Path) -> ProfileMetrics:
    data = load_trace(csv_path)
    t = data["time_s"]
    n = len(t)
    dt = float(np.median(np.diff(t)))
    fs = 1.0 / dt
    duration_s = float(t[-1] - t[0] + dt)

    accel_mag = np.sqrt(data["ax"] ** 2 + data["ay"] ** 2 + data["az"] ** 2)
    accel_mag_mean = float(np.mean(accel_mag))
    dyn_mag = accel_mag - accel_mag_mean
    accel_dyn_rms = float(np.sqrt(np.mean(dyn_mag ** 2)))
    accel_p2p = float(np.max(accel_mag) - np.min(accel_mag))

    gyro_mag = np.sqrt(data["gx"] ** 2 + data["gy"] ** 2 + data["gz"] ** 2)
    gyro_rms = float(np.sqrt(np.mean(gyro_mag ** 2)))
    gyro_peak = float(np.max(gyro_mag))

    dom_freq, dom_peak_ratio, broadband_ratio = compute_fft_features(dyn_mag, fs)
    steps = count_steps(dyn_mag, fs)
    mean_speed = float(np.mean(data["speed_mps"]))

    predicted = classify_har(
        accel_dyn_rms=accel_dyn_rms,
        accel_p2p=accel_p2p,
        dom_freq_hz=dom_freq,
        dom_peak_ratio=dom_peak_ratio,
        broadband_ratio=broadband_ratio,
        step_count=steps,
        gyro_rms=gyro_rms,
    )

    failures: List[str] = []

    if abs(fs - 50.0) > 0.5:
        failures.append(f"sample_rate {fs:.2f} Hz != 50 Hz")
    if abs(accel_mag_mean - GRAVITY_MPS2) > 0.6:
        failures.append(f"accel_mag_mean {accel_mag_mean:.3f} drifted from gravity {GRAVITY_MPS2:.3f}")

    if profile == "STATIONARY":
        if accel_dyn_rms >= 0.15:
            failures.append(f"accel_dyn_rms {accel_dyn_rms:.3f} >= 0.15 m/s^2")
        if steps > 0:
            failures.append(f"false steps {steps} > 0")
        if gyro_rms >= 0.03:
            failures.append(f"gyro_rms {gyro_rms:.4f} >= 0.03 rad/s")

    elif profile == "CAR":
        if not (0.20 <= accel_dyn_rms <= 1.20):
            failures.append(f"accel_dyn_rms {accel_dyn_rms:.3f} not in [0.20, 1.20] m/s^2")
        if not (1.0 <= dom_freq <= 18.0):
            failures.append(f"dom_freq {dom_freq:.2f} Hz not in [1.0, 18.0] Hz")
        if broadband_ratio < 0.25:
            failures.append(f"broadband_ratio {broadband_ratio:.3f} < 0.25 (lacks road/suspension spectrum)")
        if steps > 2:
            failures.append(f"false steps {steps} > 2")
        if gyro_rms > 0.15:
            failures.append(f"gyro_rms {gyro_rms:.3f} > 0.15 rad/s for straight highway car")

    elif profile == "BIKE":
        if not (0.45 <= accel_dyn_rms <= 2.00):
            failures.append(f"accel_dyn_rms {accel_dyn_rms:.3f} not in [0.45, 2.00] m/s^2")
        if not (1.0 <= dom_freq <= 1.85):
            failures.append(f"dom_freq {dom_freq:.2f} Hz not in [1.0, 1.85] Hz")
        if broadband_ratio < 0.15:
            failures.append(f"broadband_ratio {broadband_ratio:.3f} < 0.15 (lacks pavement vibration energy)")
        if not (0.10 <= gyro_rms <= 1.00):
            failures.append(f"gyro_rms {gyro_rms:.3f} not in [0.10, 1.00] rad/s")

    elif profile == "WALKING":
        if not (1.20 <= accel_dyn_rms <= 4.50):
            failures.append(f"accel_dyn_rms {accel_dyn_rms:.3f} not in [1.20, 4.50] m/s^2")
        if not (3.50 <= accel_p2p <= 10.00):
            failures.append(f"accel_p2p {accel_p2p:.3f} not in [3.50, 10.00] m/s^2")
        if not (1.50 <= dom_freq <= 2.30):
            failures.append(f"dom_freq {dom_freq:.2f} Hz not in [1.50, 2.30] Hz")
        if not (32 <= steps <= 44):
            failures.append(f"step_count {steps} not in [32, 44]")
        if not (0.35 <= gyro_rms <= 2.50):
            failures.append(f"gyro_rms {gyro_rms:.3f} not in [0.35, 2.50] rad/s")

    elif profile == "RUNNING":
        if not (3.00 <= accel_dyn_rms <= 9.00):
            failures.append(f"accel_dyn_rms {accel_dyn_rms:.3f} not in [3.00, 9.00] m/s^2")
        if not (10.00 <= accel_p2p <= 25.00):
            failures.append(f"accel_p2p {accel_p2p:.3f} not in [10.00, 25.00] m/s^2")
        if not (2.40 <= dom_freq <= 3.50):
            failures.append(f"dom_freq {dom_freq:.2f} Hz not in [2.40, 3.50] Hz")
        if not (50 <= steps <= 66):
            failures.append(f"step_count {steps} not in [50, 66]")
        if not (0.80 <= gyro_rms <= 5.00):
            failures.append(f"gyro_rms {gyro_rms:.3f} not in [0.80, 5.00] rad/s")

    if predicted != profile:
        failures.append(f"HAR classifier predicted {predicted} instead of {profile}")

    return ProfileMetrics(
        profile=profile,
        sample_count=n,
        sample_rate_hz=round(fs, 2),
        duration_s=round(duration_s, 2),
        mean_speed_mps=round(mean_speed, 2),
        accel_mag_mean=round(accel_mag_mean, 3),
        accel_dyn_rms=round(accel_dyn_rms, 3),
        accel_p2p=round(accel_p2p, 3),
        dominant_freq_hz=round(dom_freq, 3),
        dominant_peak_ratio=round(dom_peak_ratio, 3),
        broadband_energy_ratio_2_18hz=round(broadband_ratio, 3),
        step_count=steps,
        gyro_rms=round(gyro_rms, 3),
        gyro_peak=round(gyro_peak, 3),
        predicted_class=predicted,
        passed=len(failures) == 0,
        failures=failures,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate 50 Hz HAR traces against biomechanical criteria.")
    parser.add_argument(
        "--trace-dir",
        type=Path,
        default=Path(__file__).resolve().parent / "build" / "har-traces",
        help="Directory containing stationary.csv, walking.csv, running.csv, bike.csv, car.csv",
    )
    parser.add_argument("--json", action="store_true", help="Print JSON summary")
    args = parser.parse_args()

    results: List[ProfileMetrics] = []
    for profile in PROFILES:
        csv_path = args.trace_dir / f"{profile.lower()}.csv"
        if not csv_path.is_file():
            print(f"ERROR: Missing trace CSV: {csv_path}", file=sys.stderr)
            return 2
        results.append(evaluate_profile(profile, csv_path))

    correct_classifications = sum(1 for r in results if r.predicted_class == r.profile)
    all_passed = all(r.passed for r in results) and correct_classifications == len(PROFILES)

    if args.json:
        print(
            json.dumps(
                {
                    "all_profiles_passed": all_passed,
                    "classification_accuracy": f"{correct_classifications}/{len(PROFILES)}",
                    "profiles": [asdict(r) for r in results],
                },
                indent=2,
            )
        )
    else:
        print("=== LocationLab 50 Hz HAR & Biomechanical Validation ===")
        header = (
            f"{'Profile':<11} {'RMS(m/s2)':>9} {'P2P(m/s2)':>9} {'DomHz':>7} "
            f"{'Broad%':>7} {'Steps':>5} {'GyroRMS':>8} {'GyroPk':>7} {'Pred':<11} {'Status'}"
        )
        print(header)
        print("-" * len(header))
        for r in results:
            status = "PASS" if r.passed else "FAIL"
            print(
                f"{r.profile:<11} {r.accel_dyn_rms:9.3f} {r.accel_p2p:9.3f} {r.dominant_freq_hz:7.2f} "
                f"{r.broadband_energy_ratio_2_18hz * 100:6.1f}% {r.step_count:5d} "
                f"{r.gyro_rms:8.3f} {r.gyro_peak:7.3f} {r.predicted_class:<11} {status}"
            )
            for fail in r.failures:
                print(f"   ! {fail}")
        print(f"\nClassifier accuracy: {correct_classifications}/{len(PROFILES)} ({correct_classifications * 100 // len(PROFILES)}%)")
        print(f"Overall HAR validation: {'PASS' if all_passed else 'FAIL'}")

    return 0 if all_passed else 1


if __name__ == "__main__":
    sys.exit(main())
