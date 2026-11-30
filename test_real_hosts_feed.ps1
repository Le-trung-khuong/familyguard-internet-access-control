$ErrorActionPreference = "Stop"

$repo = (Resolve-Path $PSScriptRoot).Path
$feed = Join-Path $repo "artifacts\stevenblack-hosts.txt"

if (-not (Test-Path -LiteralPath $feed -PathType Leaf)) {
    Write-Host "REAL_HOSTS_FEED_TEST=FAIL reason=feed_not_found path=$feed" -ForegroundColor Red
    exit 2
}

Write-Host "[1/1] Parse the downloaded StevenBlack feed using the C++ production parser" -ForegroundColor Cyan
Write-Host "FEED_PATH=$feed"
Write-Host "MODE=READ_ONLY_LOCAL_TEST"

# Read-only mount: the test container cannot modify the project tree or feed.
# The binary is built and executed only inside the disposable container.
docker run --rm `
    -v "${repo}:/src:ro" `
    -w /src/vps-deploy `
    ubuntu:22.04 `
    bash -lc "set -e; export DEBIAN_FRONTEND=noninteractive; apt-get update -qq; apt-get install -y -qq --no-install-recommends g++; g++ -std=c++17 -O2 -Wall -Wextra -Werror tests/real_hosts_feed_test.cpp -o /tmp/real_hosts_feed_test; /tmp/real_hosts_feed_test /src/artifacts/stevenblack-hosts.txt"

$testExitCode = $LASTEXITCODE
if ($testExitCode -ne 0) {
    Write-Host "REAL_HOSTS_FEED_TEST=FAIL exit_code=$testExitCode" -ForegroundColor Red
    exit $testExitCode
}

Write-Host "REAL_HOSTS_FEED_TEST=PASS" -ForegroundColor Green
