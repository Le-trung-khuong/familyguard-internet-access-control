$ErrorActionPreference = "Stop"

$repo = (Get-Location).Path
$testSource = Join-Path $repo "vps-deploy\tests\dns_filter_runtime_test.cpp"
$forwarderSource = Join-Path $repo "vps-deploy\dns_forwarder.cpp"
$domainHeader = Join-Path $repo "vps-deploy\domain_filter.h"

foreach ($path in @($testSource, $forwarderSource, $domainHeader)) {
    if (-not (Test-Path $path)) {
        throw "Missing required source file: $path"
    }
}

Write-Host "[1/1] Compile and run actual DNS handler with loopback mock upstream"
Write-Host "MODE=LOOPBACK_DNS_HANDLER_TEST_NO_DAEMON_NO_FIREWALL"

$dockerCommand = @'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends g++ nlohmann-json3-dev
g++ -std=c++17 -O2 -Wall -Wextra -pthread tests/dns_filter_runtime_test.cpp -o /tmp/dns_filter_runtime_test
/tmp/dns_filter_runtime_test
'@

docker run --rm `
    -v "${repo}:/src" `
    -w /src/vps-deploy `
    ubuntu:22.04 `
    bash -lc $dockerCommand

$testExitCode = $LASTEXITCODE
Write-Host "`nDNS_FILTER_RUNTIME_EXIT_CODE=$testExitCode"
if ($testExitCode -eq 0) {
    Write-Host "DNS_FILTER_RUNTIME_TEST=PASS" -ForegroundColor Green
} else {
    Write-Host "DNS_FILTER_RUNTIME_TEST=FAIL" -ForegroundColor Red
    exit $testExitCode
}
