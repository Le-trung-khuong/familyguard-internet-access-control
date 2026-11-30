#!/usr/bin/env python3
"""Tải StevenBlack hosts feed và ghi file theo kiểu atomic.

Script chỉ tải file vào đường dẫn local được chỉ định. Không SSH, không gọi
API VPS, không sửa firewall và không tự khởi động lại FamilyGuard.
"""

from __future__ import annotations

import argparse
import os
import tempfile
import urllib.request
from pathlib import Path

SOURCE_URL = (
    "https://raw.githubusercontent.com/StevenBlack/hosts/master/"
    "alternates/fakenews-gambling-porn/hosts"
)
MAX_DOWNLOAD_BYTES = 32 * 1024 * 1024
SINKHOLE_ADDRESSES = {"0.0.0.0", "127.0.0.1", "::", "::1"}
IGNORED_HOSTNAMES = {
    "localhost",
    "localhost.localdomain",
    "local",
    "broadcasthost",
    "ip6-localhost",
    "ip6-loopback",
}


def is_valid_hostname(value: str) -> bool:
    if not value or len(value) > 253 or value.startswith(".") or value.endswith("."):
        return False

    for label in value.split("."):
        if not label or len(label) > 63:
            return False
        if label.startswith("-") or label.endswith("-"):
            return False
        if not all(ch.isascii() and (ch.isalnum() or ch == "-") for ch in label):
            return False
    return True


def extract_blocked_domains(hosts_text: str) -> set[str]:
    """Trích domain từ hosts format; chỉ lấy dòng trỏ tới sinkhole address."""
    domains: set[str] = set()

    for raw_line in hosts_text.splitlines():
        content = raw_line.split("#", 1)[0].strip()
        if not content:
            continue

        fields = content.split()
        if len(fields) < 2 or fields[0] not in SINKHOLE_ADDRESSES:
            continue

        for raw_domain in fields[1:]:
            domain = raw_domain.strip().lower().rstrip(".")
            if not is_valid_hostname(domain) or domain in IGNORED_HOSTNAMES:
                continue
            domains.add(domain)

    return domains


def download_hosts(url: str, timeout: int = 30) -> str:
    if not url.lower().startswith("https://"):
        raise ValueError("Nguồn blocklist phải sử dụng HTTPS.")

    request = urllib.request.Request(
        url,
        headers={"User-Agent": "FamilyGuard-Blocklist-Updater/1.0"},
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        final_url = response.geturl()
        if not final_url.lower().startswith("https://"):
            raise ValueError("Nguồn tải chuyển hướng khỏi HTTPS; từ chối tải.")

        declared_size = response.headers.get("Content-Length")
        if declared_size and int(declared_size) > MAX_DOWNLOAD_BYTES:
            raise ValueError("File blocklist vượt quá giới hạn 32 MiB.")

        payload = response.read(MAX_DOWNLOAD_BYTES + 1)
        if len(payload) > MAX_DOWNLOAD_BYTES:
            raise ValueError("File blocklist vượt quá giới hạn 32 MiB.")

    return payload.decode("utf-8-sig", errors="strict")


def write_atomic(output_path: Path, content: str) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)
    temp_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            newline="\n",
            dir=output_path.parent,
            prefix=f".{output_path.name}.",
            suffix=".tmp",
            delete=False,
        ) as temp_file:
            temp_path = Path(temp_file.name)
            temp_file.write(content)
            temp_file.flush()
            os.fsync(temp_file.fileno())
        os.replace(temp_path, output_path)
    finally:
        if temp_path is not None and temp_path.exists():
            temp_path.unlink()


def main() -> int:
    parser = argparse.ArgumentParser(description="Cập nhật StevenBlack hosts feed vào file local.")
    parser.add_argument("--output", required=True, type=Path, help="Đường dẫn file hosts đầu ra")
    parser.add_argument("--url", default=SOURCE_URL, help="HTTPS URL của hosts feed")
    parser.add_argument("--min-domains", type=int, default=1000,
                        help="Số domain tối thiểu để chấp nhận bản tải (mặc định: 1000)")
    args = parser.parse_args()

    if args.min_domains < 1:
        parser.error("--min-domains phải lớn hơn 0")

    try:
        hosts_text = download_hosts(args.url)
        domains = extract_blocked_domains(hosts_text)
        if len(domains) < args.min_domains:
            raise ValueError(
                f"Chỉ tìm thấy {len(domains)} domain hợp lệ; cần tối thiểu {args.min_domains}. "
                "File cũ được giữ nguyên."
            )
        write_atomic(args.output, hosts_text)
    except (OSError, UnicodeError, ValueError) as exc:
        print(f"BLOCKLIST_UPDATE=FAIL: {exc}")
        return 1

    print(f"BLOCKLIST_UPDATE=PASS")
    print(f"SOURCE_DOMAINS={len(domains)}")
    print(f"OUTPUT={args.output.resolve()}")
    print("NOTE=Chỉ ghi file local; chưa nạp vào daemon hoặc thay đổi firewall.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
