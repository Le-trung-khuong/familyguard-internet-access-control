$ErrorActionPreference = 'Stop'

$repo = (Get-Location).Path
$feedPath = Join-Path $repo 'artifacts\stevenblack-hosts.txt'
$testSource = Join-Path $repo 'vps-deploy\tests\blocklist_reload_integration_test.cpp'

if (-not (Test-Path -LiteralPath $feedPath -PathType Leaf)) {
    throw "Không tìm thấy hosts feed: $feedPath. Hãy chạy update_blocklist.py trước."
}
if (-not (Test-Path -LiteralPath $testSource -PathType Leaf)) {
    throw "Không tìm thấy test source: $testSource"
}

# Theo kết quả lần tải gần nhất của người dùng. Nếu tải feed mới, cập nhật
# ExpectedCount theo SOURCE_DOMAINS mà update_blocklist.py in ra.
$expectedCount = 166886

Write-Host '[1/1] Compile and run the actual DNS forwarder blocklist loader in-process' -ForegroundColor Cyan
Write-Host 'MODE=IN_PROCESS_NO_SOCKET_NO_FIREWALL'
Write-Host "FEED_PATH=$feedPath"
Write-Host "EXPECTED_DOMAINS=$expectedCount"

$dockerCommand = @"
set -e
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends g++ nlohmann-json3-dev

g++ -std=c++17 -O2 -Wall -Wextra -pthread \
  tests/blocklist_reload_integration_test.cpp \
  -o /tmp/blocklist_reload_integration_test

/tmp/blocklist_reload_integration_test \
  /src/artifacts/stevenblack-hosts.txt \
  $expectedCount
"@

# Package installation uses Ubuntu repositories. The test executable itself
# only reads/writes local temp files and calls in-process C++ functions.
# It does not start daemon main, open sockets, or invoke iptables/conntrack.
docker run --rm `
    -v "${repo}:/src" `
    -w /src/vps-deploy `
    ubuntu:22.04 `
    bash -lc $dockerCommand

$testExitCode = $LASTEXITCODE
Write-Host "`nBLOCKLIST_RELOAD_EXIT_CODE=$testExitCode"
if ($testExitCode -eq 0) {
    Write-Host 'BLOCKLIST_RELOAD_TEST=PASS' -ForegroundColor Green
} else {
    Write-Host 'BLOCKLIST_RELOAD_TEST=FAIL' -ForegroundColor Red
}
exit $testExitCode
