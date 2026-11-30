# FamilyGuard – DNS Domain Filter Performance Check

This additive benchmark measures the existing `familyguard::parse_hosts_line()` and `familyguard::domain_matches_set()` from `vps-deploy/domain_filter.h` against the local StevenBlack hosts feed.

## Metrics

- Number of feed lines, accepted host entries, and unique domains.
- Feed load/parse time.
- Process RSS before and after loading the set (Linux `/proc/self/status`; this is an observed process RSS delta, not a precise per-container allocation accounting).
- P50/P95/P99 and mean lookup time for exact blocked names, blocked subdomains, allowed misses, and DNS-label-boundary near misses.
- Correctness checks that blocked names match and allowed/boundary near misses do not.

## Safety boundary

- Reads the selected local hosts file only.
- Includes `domain_filter.h`; does not include or execute `dns_forwarder.cpp`.
- Does not start the DNS daemon, bind sockets, send DNS requests, call firewall commands, or connect to AWS.
- Docker downloads Ubuntu compiler packages using `apt-get`; the benchmark itself does no outbound network access.
- Container is removed using `--rm`.

This is a domain-set/parser microbenchmark. It is not an end-to-end DNS latency test and does not prove application-level blocking on a phone or computer.

## Run

From the project root in PowerShell:

```powershell
Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
.\benchmark_dns_filter.ps1
```

Defaults expect 166886 unique domains and run 20000 lookups per case. To benchmark a newer feed with a different count:

```powershell
.\benchmark_dns_filter.ps1 -ExpectedDomains 0 -Iterations 20000
```

`-ExpectedDomains 0` skips the fixed count comparison while retaining correctness checks.
