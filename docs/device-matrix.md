# Device support matrix

**Status: no validated physical iPhone configuration.** Integrated main baseline 74f6faf passed package tests and unsigned simulator builds for LocationLab and LocationObserver ([CI 47276972374](https://github.com/skytuhua-org/locationlab/actions/runs/47276972374)). DeviceServiceBackend is a bounded adapter to DeveloperTransport; no actual native transport is integrated. The app defaults to PreviewBackend. iOS 17.0 is a compilation floor, not supported-device evidence.

| Device model | Exact iOS build | Signing mode | Transport/library revision | Set/hold/clear | GPX/drive | App switch | Lock 60 min | Network loss | Restore evidence | Verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| Not tested | Not tested | Not tested | Not selected | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | Unsupported until proven |

Launch A [#10](https://github.com/skytuhua-org/locationlab/issues/10) owns validation and the [device plan](launch/01-device-validation.md); C coordinates app integration. Use [report template](evidence/device-report-template.md). Record toolchain, candidate SHA, independent observations and per-scenario outcomes. Keep raw samples, coordinates and device IDs local. Service receipt and simulated-source flag are not proof of physical presence. Do not suppress source metadata. No supported verdict without exact hardware/OS/build evidence and independently assessed clear/recovery.
