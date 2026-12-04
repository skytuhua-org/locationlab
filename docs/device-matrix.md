# Device support matrix

Status: no physical device/build verified. Debug iOS Simulator compilation of LocationLab and LocationObserver passed on 2026-12-03 with Xcode 17F113 tooling, but iOS 17 is only a compile deployment target, not a supported OS claim. No Developer Mode, pairing or transport has been validated in the starter. Agent 03 owns the matrix and `Observer/` receiver; Agent 04 owns app-side integration.

| Device model | Exact iOS build | Signing mode | Tunnel/version | Library commit | Set/hold/clear | Switch apps | Lock 60 min | Network loss | Restore evidence | Verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| Not tested | Not tested | Not tested | Not tested | Not selected | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNKNOWN | UNSUPPORTED until proven |

Use `docs/evidence/device-report-template.md`; keep raw coordinates and UDIDs local. A service acknowledgement is not a physical location observation. Software-simulation source metadata must not be modified or suppressed. Update verdict only after fresh receiver samples, timing measurements, and documented behavior on the exact configuration.
