# Release notes template

Do not publish this template verbatim. Replace every bracketed item and remove rows that do not apply. Unvalidated features must be listed as unavailable, not implied.

## LocationLab [version] ([build])

Candidate commit: `[full SHA]`
Channel: `[development/TestFlight/App Store/other owner-approved channel]`
Release date: `[date]`
Owner approval: `[approver, date, exact artifact checksum]`

### Supported scope

- `[Only the exact validated hardware/OS/signing combinations.]`
- `[Validated feature: hold/GPX/drive/preview/etc.]`

### Explicitly unavailable or unsupported

- Real iPhone system-location control unless independently validated for this exact candidate.
- Live road routing/traffic unless provider approval and regional validation are complete.
- Background/locked-device operation except for measured behavior stated here.
- Any hardware/OS combination not listed in the support matrix.

### User-visible changes

- `[Accurate product change]`

### Validation summary

- Swift package: `[XCTest count/result, workflow run/commit]`
- Simulator UI: `[XCTest count/result, workflow run/commit]`
- Hosted platform tests: `[count/result or NOT RUN reason]`
- Signed installation/device evidence: `[redacted result or NOT RUN reason]`
- Archive/signing inspection: `[result or NOT RUN reason]`

### Privacy and data handling

- `[Accurate data collection/location/provider/support disclosure and URLs]`

### Known issues and recovery

- `[Known issue]`
- Recovery/clear guidance: `[validated instructions]`

### Rollback

`[Channel-specific halt/rollback steps, replacement build number, and limitations. Do not promise an installed iOS app can always be downgraded.]`
