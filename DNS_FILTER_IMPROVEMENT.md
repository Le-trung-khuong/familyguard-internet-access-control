# FamilyGuard – DNS filtering improvement (increment after P0)

## Scope of this patch

This patch is intended for the local source tree after the P0 credential-hardening patch. It is a source-code change only. It does not deploy, restart, or connect to any VPS and it does not execute firewall commands.

### 1. DNS blacklist lookup

The previous `is_domain_in_set()` iterated over every stored domain and compared suffixes. Although the container was an `std::unordered_set`, that matching loop was O(N) in the number of blacklist entries.

The new lookup checks only DNS-label suffixes. For `a.b.example.com`, it checks:

- `a.b.example.com`
- `b.example.com`
- `example.com`
- `com`

That is a bounded number of hash lookups based on the number of labels in the queried hostname, rather than a scan of the full blocklist. A base domain automatically covers its subdomains; wildcard strings such as `*.example.com` are not stored.

App-usage detection now uses the known app-domain list and DNS-label boundary matching instead of loose substring checks. This prevents unrelated names such as `tiktok-login.attacker.example` from being classified as TikTok merely because the text contains `tiktok`.

### 2. External hosts feed

The C++ DNS service has a second set named `external_blacklist`. It is kept separate from the parent's manually managed blacklist, so `SYNC_RULES` does not erase the downloaded feed.

The service reads the path from `FAMILYGUARD_BLOCKLIST_FILE`; the systemd unit defaults it to `/etc/familyguard/hosts`. Accepted hosts entries must map to a sinkhole address (`0.0.0.0`, `127.0.0.1`, `::`, or `::1`). Localhost aliases, comments, malformed names, and ordinary hostname-to-real-IP mappings are ignored.

Reload behavior is fail-safe: the service parses a candidate set first and swaps it into the active set only when the file can be read and contains valid domain entries. An unavailable, unreadable, or empty/invalid file leaves the currently active external list unchanged.

Control actions added:

- `RELOAD_EXTERNAL_BLOCKLIST` – reload the configured file after an authenticated control session.
- `GET_STATUS` now includes `external_blacklist_count`.

### 3. Download/update helper

`update_blocklist.py` downloads the StevenBlack hosts source over HTTPS and writes it to a local output path using an atomic file replacement. It enforces a 32 MiB limit and a minimum valid-domain count (default 1,000). A failed or suspicious download leaves the previous output file untouched.

The script only downloads a local file. It does not SSH to a server, upload a file, change firewall rules, restart a service, or contact AWS Production.

Example on Windows PowerShell:

```powershell
python .\vps-deploy\update_blocklist.py `
  --output .\artifacts\stevenblack-hosts.txt
```

The output folder is created automatically. Keep the downloaded feed outside source control; do not commit the generated hosts file.

### 4. Local tests

Python parser tests:

```powershell
python -m unittest discover -s .\vps-deploy\tests -p "test_*.py" -v
```

C++ domain matcher/parser test (using Docker Desktop, no extra packages required):

```powershell
$repo = (Get-Location).Path

docker run --rm `
  -v "${repo}:/src" `
  -w /src/vps-deploy `
  ubuntu:22.04 `
  bash -lc "g++ -std=c++17 -O2 -Wall -Wextra -Werror tests/domain_filter_test.cpp -o /tmp/domain_filter_test && /tmp/domain_filter_test"
```

Full C++ syntax/build check (compile only; do not run the resulting daemon):

```powershell
$repo = (Get-Location).Path

docker run --rm `
  -v "${repo}:/src" `
  -w /src/vps-deploy `
  ubuntu:22.04 `
  bash -lc "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y g++ nlohmann-json3-dev && g++ -std=c++17 -O2 -Wall -Wextra -pthread dns_forwarder.cpp -o /tmp/familyguard_dns_forwarder"
```

Do not execute `/tmp/familyguard_dns_forwarder` in this test. Compilation is not a live firewall or DNS test.

### 5. Staging activation – not performed by this patch

After a dedicated staging VPS exists and has been explicitly approved for testing:

1. Install this source patch on the staging source tree.
2. Download and inspect the hosts feed locally.
3. Copy the approved file to `/etc/familyguard/hosts` on staging with read-only permissions for the service.
4. Deploy/restart the updated service on staging only.
5. Check `external_blacklist_count` and test a controlled domain query from a staging child device.

Do not run `deploy.sh`, restart `familyguard.service`, copy files to AWS Production, or send `RELOAD_EXTERNAL_BLOCKLIST` to Production as part of this local work. AWS Production remains protected and is not a staging substitute.

## Known limitations (not solved by this patch)

- A domain absent from both manual and external blacklists is still allowed. A blacklist is not a classifier for unknown domains. A default-deny/allowlist profile requires a separate per-device policy and an explicit list of essential domains to avoid breaking normal apps and system services.
- The StevenBlack feed is a general content/blocking feed, not a complete TikTok/Facebook/YouTube app endpoint inventory. App-specific endpoint lists need separate curation and testing.
- DNS filtering alone cannot guarantee app blocking when an app uses cached IP addresses, hard-coded IPs, DNS-over-HTTPS, DNS-over-TLS, a VPN/proxy, or traffic that bypasses the FamilyGuard tunnel. Full-tunnel routing and DNS-bypass controls must be designed and validated on staging, including IPv6, before being claimed as complete.
- This patch does not prove that a mobile app is blocked, and does not change the existing screen-time, curfew, or device firewall behavior.
- Actual memory consumption for a large `unordered_set` has not been measured. Measure it with the real feed on staging rather than assuming a fixed 50–100 MiB figure.
- No deep-learning model is introduced. Dataset labels, false-positive evaluation, inference latency, and model update governance should be addressed only after deterministic filtering is measured.

## Security reminder

The P0 patch moves the control credential to `FAMILYGUARD_AUTH_PASSWORD`. Any previously embedded credential should be considered exposed and must be rotated through an approved, coordinated maintenance process. Do not paste secrets into source code, logs, Git, or chat. This patch does not rotate a credential on any server.
