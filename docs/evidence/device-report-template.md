# Physical test report (template)

Date; commit; device model (no serial or UDID); OS version/build; Xcode/signing mode; tunnel configuration/version; library revision; app/observer version; background settings; start/end conditions. Record scenario PASS / FAIL / NOT RUN / UNKNOWN with reason. Evidence summary: sample counts, median/P95 intervals, missed updates, max gap, error distribution, clear result, source flags, speed/course validity, battery/thermal observation; no personal coordinates or credentials.

Scenarios: first prepare; invalid credentials; hold synthetic A; switch to synthetic B; replay sequence; pause/resume; boundary confirmation; foreground observer while simulator backgrounded; lock for 60 min; permission change; low power; Wi-Fi/cellular change; tunnel loss; reconnect; app termination; device restart; explicit stop/clear; observer after clear. No implied pass from omitted results.
