# FamilyGuard – DNS handler runtime integration check

This is an additive test harness. It includes the current `vps-deploy/dns_forwarder.cpp` translation unit with its `main` symbol renamed, and calls the actual `handle_dns_packet()` function using UDP sockets bound only to `127.0.0.1` with ephemeral ports.

## Checks

- A subdomain covered by the external blacklist receives a DNS `REFUSED` response.
- A blocked query is not forwarded to the upstream socket.
- A non-blocked name is forwarded to a local mock upstream and the mock `NOERROR` response is returned to the client.
- The forwarded DNS question is preserved.
- An explicit whitelist entry overrides the external blacklist.
- Disabling the filter bypasses the external blacklist and forwards the query.

## Safety boundary

- Does not call the daemon `main()`.
- Does not bind UDP 53 or TCP 9000.
- The test harness uses only loopback UDP sockets and a mock upstream on `127.0.0.1`.
- Does not use public DNS, contact a VPS, or access AWS Production.
- Does not call iptables, conntrack, or any firewall command.
- Installs the compiler and JSON header only inside a disposable `ubuntu:22.04` Docker container; the container is removed with `--rm`.
- Docker uses network access to retrieve Ubuntu packages during `apt-get`; the compiled test executable itself only exercises loopback sockets and does not make outbound requests.

This is an in-process DNS handler test, not a full system, device, WireGuard, IPv6, DNS-over-HTTPS, or mobile-app test.

## Run

Extract this ZIP into the project root, preserving the `vps-deploy` folder. In PowerShell:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\test_dns_filter_runtime.ps1
```
