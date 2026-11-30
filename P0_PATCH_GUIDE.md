# FamilyGuard – P0 patch (baseline e7a5d21)

This bundle contains only the files changed for the approved P0 scope. It does not contain `.git`, `target/`, `familyguard.db`, database backups, or real credentials.

## Apply to the existing repository

1. Close the JavaFX application and make a backup of `E:\FamilyGuardVer1`.
2. Extract this archive into the existing repository root, preserving the folder structure and allowing the listed files to be overwritten.
3. Do not replace or delete the repository's `.git` directory or SQLite database files.
4. Review `git diff` before committing. Do not commit a real value for `FAMILYGUARD_AUTH_PASSWORD`.

## Configure the same control credential on VPS and parent PC

Generate one random 32-byte secret on a trusted machine, for example:

```bash
python3 -c "import secrets; print(secrets.token_hex(32))"
```

Use that same 64-character hexadecimal value when `vps-deploy/deploy.sh` prompts for `FAMILYGUARD_AUTH_PASSWORD`, and set it in the parent application's process environment. The deployment script writes it to `/etc/familyguard/familyguard.env` with root-only permissions; the value is not stored in this repository.

Windows PowerShell (same generated value):

```powershell
$env:FAMILYGUARD_VPS_HOST = "10.0.0.1"
$env:FAMILYGUARD_VPS_PORT = "9000"
$env:FAMILYGUARD_AUTH_PASSWORD = "<SAME_64_HEX_CHARACTER_SECRET>"
```

Never paste the real value into source files, README, `.env.example`, chat, or Git.

## Deploy and test

- The VPS deployment updates `/etc/wireguard/wg0.conf`, limits TCP 9000 to `wg0`, installs the C++ JSON header dependency, and restarts WireGuard/FamilyGuard services. Run it only during a planned maintenance window after backing up the VPS configuration.
- Parent traffic to TCP 9000 must use the parent WireGuard profile and connect to `10.0.0.1:9000`. Do not use the VPS public IP for TCP Control.
- Python protocol unit tests (no real firewall changes):

```bash
python3 -m unittest discover -s vps-deploy -p 'test_protocol.py' -v
```

- Java tests on a machine with JDK 24 and Maven dependencies available:

```powershell
.\mvnw.cmd test
```

- Live C++ protocol test (staging only):

```bash
FAMILYGUARD_AUTH_PASSWORD="<SAME_64_HEX_CHARACTER_SECRET>" python3 vps-deploy/test_client.py --host 10.0.0.1 --port 9000
```

**Important:** `test_client.py` sends actual control commands, including device firewall and curfew operations. Do not run it against production; use a staging VPS and reset any test policy changes afterward.

## Environment blockers from this implementation run

- Python compile/unit tests and `bash -n vps-deploy/deploy.sh` ran successfully here.
- Java tests could not run in this environment: only JDK 21 is installed (the project requires Java 24), and Maven Wrapper could not download Maven because `repo.maven.apache.org` did not resolve. Workaround: use JDK 24 on Windows and run `mvnw.cmd test` with dependencies cached or a configured Maven mirror.
- C++ compilation could not run here because `/usr/include/nlohmann/json.hpp` is missing. On Ubuntu, install it with `sudo apt-get update && sudo apt-get install -y nlohmann-json3-dev` (the VPS deploy script installs this package).
- No SQLite schema/table/API/action name migrations were made in P0.
