FamilyGuard - Real StevenBlack hosts feed validation

Purpose:
- Parse the downloaded artifacts/stevenblack-hosts.txt using the same
  vps-deploy/domain_filter.h parser used by dns_forwarder.cpp.
- Report parsed hostnames and unique domain count.
- Verify exact-domain, subdomain, and DNS-label-boundary matching.

Install:
Extract this ZIP into E:\FamilyGuardVer1, preserving folder structure.
The files added are:
  test_real_hosts_feed.ps1
  vps-deploy\tests\real_hosts_feed_test.cpp

Run from PowerShell in E:\FamilyGuardVer1:
  Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass -Force
  .\test_real_hosts_feed.ps1

Safety:
- The repository is mounted read-only inside Docker.
- The test reads only artifacts\stevenblack-hosts.txt.
- It compiles and runs a standalone parser test inside a disposable Ubuntu
  container. It does not run dns_forwarder, open network ports, contact AWS,
  invoke firewall commands, upload files, or restart services.
- g++ is installed only inside the disposable container.
