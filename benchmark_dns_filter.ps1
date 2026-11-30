param(
    [string]$FeedPath = ".\artifacts\stevenblack-hosts.txt",
    [long]$ExpectedDomains = 166886,
    [int]$Iterations = 20000
)

$ErrorActionPreference = "Stop"

$repo = (Get-Location).Path
$repoFull = [System.IO.Path]::GetFullPath($repo).TrimEnd('\')
$feedFull = [System.IO.Path]::GetFullPath((Join-Path $repo $FeedPath))

if (-not (Test-Path -LiteralPath $feedFull -PathType Leaf)) {
    throw "Không tìm thấy hosts feed: $feedFull"
}

$prefix = $repoFull + '\'
if (-not $feedFull.StartsWith($prefix, [System.StringComparison]::OrdinalIgnoreCase)) {
    throw "FeedPath phải nằm bên trong thư mục dự án để Docker mount an toàn."
}

$relativeFeed = $feedFull.Substring($prefix.Length).Replace('\', '/')
$containerFeed = "/src/$relativeFeed"

if ($ExpectedDomains -lt 0) {
    throw "ExpectedDomains không được âm. Dùng 0 để bỏ qua so sánh số lượng."
}
if ($Iterations -lt 1000 -or $Iterations -gt 500000) {
    throw "Iterations phải nằm trong khoảng 1000..500000."
}

$testSource = Join-Path $repo "vps-deploy\tests\domain_filter_performance.cpp"
$domainHeader = Join-Path $repo "vps-deploy\domain_filter.h"
foreach ($path in @($testSource, $domainHeader)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Thiếu file kiểm thử: $path"
    }
}

Write-Host "[1/1] Benchmark actual domain_filter.h with the local StevenBlack feed"
Write-Host "MODE=READ_ONLY_LOCAL_FEED_NO_DNS_NO_SOCKET_NO_FIREWALL"
Write-Host "FEED_PATH=$feedFull"
Write-Host "EXPECTED_DOMAINS=$ExpectedDomains"
Write-Host "ITERATIONS_PER_CASE=$Iterations"

$dockerCommand = @"
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y --no-install-recommends g++
g++ -std=c++17 -O2 -DNDEBUG -Wall -Wextra -pedantic tests/domain_filter_performance.cpp -o /tmp/domain_filter_performance
/tmp/domain_filter_performance '$containerFeed' $ExpectedDomains $Iterations
"@

docker run --rm `
    -v "${repo}:/src" `
    -w /src/vps-deploy `
    ubuntu:22.04 `
    bash -lc $dockerCommand

$benchmarkExitCode = $LASTEXITCODE
Write-Host "`nDOMAIN_FILTER_BENCHMARK_EXIT_CODE=$benchmarkExitCode"
if ($benchmarkExitCode -eq 0) {
    Write-Host "DOMAIN_FILTER_BENCHMARK=PASS" -ForegroundColor Green
} else {
    Write-Host "DOMAIN_FILTER_BENCHMARK=FAIL" -ForegroundColor Red
    exit $benchmarkExitCode
}
