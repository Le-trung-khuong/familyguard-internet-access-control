$ErrorActionPreference = "Stop"

$repo = (Resolve-Path $PSScriptRoot).Path
$vpsDeploy = Join-Path $repo "vps-deploy"
$testRoot = Join-Path $vpsDeploy "tests"

Write-Host "[1/3] Existing Python protocol tests (P0)" -ForegroundColor Cyan
python -m unittest discover -s $vpsDeploy -p "test_protocol.py" -v
if ($LASTEXITCODE -ne 0) {
    Write-Host "PYTHON_PROTOCOL_TEST=FAIL" -ForegroundColor Red
    exit $LASTEXITCODE
}
Write-Host "PYTHON_PROTOCOL_TEST=PASS" -ForegroundColor Green

Write-Host "[2/3] Python blocklist parser tests" -ForegroundColor Cyan
python -m unittest discover -s $testRoot -p "test_*.py" -v
if ($LASTEXITCODE -ne 0) {
    Write-Host "PYTHON_BLOCKLIST_TEST=FAIL" -ForegroundColor Red
    exit $LASTEXITCODE
}
Write-Host "PYTHON_BLOCKLIST_TEST=PASS" -ForegroundColor Green

Write-Host "[3/3] C++ domain matcher tests in temporary Ubuntu container" -ForegroundColor Cyan
# ubuntu:22.04 is a minimal image and does not include g++ by default.
# Install the compiler inside this disposable container only; nothing is installed on Windows.
docker run --rm `
    -v "${repo}:/src" `
    -w /src/vps-deploy `
    ubuntu:22.04 `
    bash -lc "set -e; export DEBIAN_FRONTEND=noninteractive; apt-get update; apt-get install -y --no-install-recommends g++; g++ -std=c++17 -O2 -Wall -Wextra -Werror tests/domain_filter_test.cpp -o /tmp/domain_filter_test; /tmp/domain_filter_test"
if ($LASTEXITCODE -ne 0) {
    Write-Host "CPP_DOMAIN_FILTER_TEST=FAIL" -ForegroundColor Red
    exit $LASTEXITCODE
}

Write-Host "CPP_DOMAIN_FILTER_TEST=PASS" -ForegroundColor Green
Write-Host "DOMAIN_FILTER_TESTS=PASS" -ForegroundColor Green
