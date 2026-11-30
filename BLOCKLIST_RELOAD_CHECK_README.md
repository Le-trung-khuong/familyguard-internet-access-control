# FamilyGuard – In-process Blocklist Reload Check

This is an additive local test only. It does not modify the production C++ source.

## What it tests

- Calls the actual `reload_external_blocklist()` implementation from `vps-deploy/dns_forwarder.cpp`.
- Loads the real `artifacts/stevenblack-hosts.txt` file and checks the C++ loaded count against the most recent Python count (166886).
- Calls the actual `handle_command()` implementation for `GET_STATUS` and `RELOAD_EXTERNAL_BLOCKLIST`.
- Verifies a valid replacement file replaces (not appends to) the active external set.
- Verifies a missing or empty feed does not erase the previously active set.
- Verifies the manually managed blacklist remains separate.

## Safety boundary

The test includes the production translation unit but renames its `main` symbol and never calls it. It does not start the DNS daemon, create sockets, bind ports, contact a VPS, or invoke the firewall-related command branches. The disposable Ubuntu container installs its compiler and JSON header package from Ubuntu repositories before compiling. The test executable itself only reads/writes local temporary files and calls in-process C++ functions; it does not use sockets or network APIs.

This tests in-process handler logic, not the TCP session authentication gate. The existing Python protocol tests cover session authentication separately. No deployment or service restart is part of this check.

## Run

1. Extract this ZIP into the root of `E:\FamilyGuardVer1`, preserving folders.
2. Ensure `artifacts\stevenblack-hosts.txt` exists from the previous download step.
3. In PowerShell, from the project root:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\test_blocklist_reload.ps1
```

The expected count is currently 166886, matching the user's last `BLOCKLIST_UPDATE=PASS` result. If the feed is downloaded again and `SOURCE_DOMAINS` changes, update `$expectedCount` and the matching argument in this script to that new count.
