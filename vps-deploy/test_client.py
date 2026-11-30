#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
=============================================================================
FAMILYGUARD - KỊCH BẢN KIỂM THỬ GIAO THỨC TCP IPC (PORT 9000)
=============================================================================
Dùng để kiểm tra trực tiếp VPS có nhận và phản hồi đúng các lệnh JSON từ
máy phụ huynh hay không.
CẢNH BÁO: Script gửi lệnh firewall/chính sách thật (DEVICE_BLOCK, CURFEW_UPDATE,
EMERGENCY_PAUSE). Chỉ chạy trên VPS staging hoặc môi trường thử nghiệm cô lập.

Cách sử dụng:
    export FAMILYGUARD_AUTH_PASSWORD="<64_HEX_CHARACTER_SECRET>"
    python3 test_client.py --host 10.0.0.1 --port 9000
=============================================================================
"""

import socket
import json
import sys
import argparse
import os

DEFAULT_HOST = os.environ.get("FAMILYGUARD_VPS_HOST", "10.0.0.1")
DEFAULT_PORT = 9000
AUTH_PASS = os.environ.get("FAMILYGUARD_AUTH_PASSWORD", "")

SENSITIVE_KEYS = {
    "password", "auth_key", "authorization", "token", "secret",
    "privatekey", "private_key", "configtext", "qrbase64"
}


def redact_for_display(value):
    """Ẩn credential và cấu hình khóa khi in JSON phản hồi."""
    if isinstance(value, dict):
        return {
            key: ("[REDACTED]" if key.lower() in SENSITIVE_KEYS else redact_for_display(item))
            for key, item in value.items()
        }
    if isinstance(value, list):
        return [redact_for_display(item) for item in value]
    return value


def send_and_recv(sock, payload_dict):
    msg = json.dumps(payload_dict) + "\n"
    if payload_dict.get("action") == "AUTH":
        print("\n-> GỬI: {\"action\": \"AUTH\", \"password\": \"[REDACTED]\"}")
    else:
        print(f"\n-> GỬI: {msg.strip()}")
    sock.sendall(msg.encode("utf-8"))

    # Đọc đúng một dòng NDJSON; phần dư (nếu có) không được xem là phản hồi này.
    buf = bytearray()
    while b"\n" not in buf:
        chunk = sock.recv(4096)
        if not chunk:
            raise ConnectionError("Máy chủ đã đóng kết nối!")
        buf.extend(chunk)

    line, _ = bytes(buf).split(b"\n", 1)
    try:
        response = json.loads(line.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        print("<- NHẬN: [phản hồi không phải JSON; nội dung đã ẩn]")
        return {"raw": "[REDACTED]"}

    print("<- NHẬN: " + json.dumps(redact_for_display(response), ensure_ascii=False))
    return response

def main():
    parser = argparse.ArgumentParser(description="FamilyGuard VPS Test Client")
    parser.add_argument("--host", default=DEFAULT_HOST, help="Địa chỉ WireGuard VPS")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="Cổng TCP")
    args = parser.parse_args()

    if args.host not in {"10.0.0.1", "127.0.0.1"}:
        print("[!] Chỉ cho phép địa chỉ WireGuard 10.0.0.1 hoặc loopback 127.0.0.1.")
        return 2

    if not AUTH_PASS:
        print("[!] Thiếu FAMILYGUARD_AUTH_PASSWORD; không chạy test với credential mặc định.")
        return 2

    print(f"[*] Đang kết nối tới {args.host}:{args.port}...")
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
            sock.settimeout(10)
            sock.connect((args.host, args.port))
            print("[✓] Kết nối TCP Socket thành công!")

            # 1. Lệnh trước AUTH phải bị từ chối trên socket chưa xác thực.
            unauth = send_and_recv(sock, {"action": "PING"})
            if unauth.get("status") != "UNAUTHORIZED":
                raise AssertionError("Server phải từ chối lệnh trước AUTH")

            # 2. Một socket khác không được thừa hưởng trạng thái AUTH của socket thứ nhất.
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as second_sock:
                second_sock.settimeout(10)
                second_sock.connect((args.host, args.port))
                second_unauth = send_and_recv(second_sock, {"action": "PING"})
                if second_unauth.get("status") != "UNAUTHORIZED":
                    raise AssertionError("Trạng thái AUTH không được chia sẻ giữa các socket")

            # 3. AUTH sai phải thất bại và server đóng socket đó.
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as failed_auth_sock:
                failed_auth_sock.settimeout(10)
                failed_auth_sock.connect((args.host, args.port))
                failed = send_and_recv(failed_auth_sock, {
                    "action": "AUTH", "password": "intentionally-wrong-test-value"
                })
                if failed.get("status") != "AUTH_FAILED":
                    raise AssertionError("AUTH sai phải trả AUTH_FAILED")
                if failed_auth_sock.recv(1) != b"":
                    raise AssertionError("Server phải đóng socket sau AUTH_FAILED")

            # 4. AUTH đúng và chỉ tiếp tục sau AUTH_SUCCESS.
            auth = send_and_recv(sock, {"action": "AUTH", "password": AUTH_PASS, "client": "TestScript"})
            if auth.get("status") != "AUTH_SUCCESS":
                raise AssertionError("AUTH không thành công; dừng test")

            # 5. AUTH lặp lại trên một socket đã xác thực phải bị từ chối và đóng socket.
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as repeated_auth_sock:
                repeated_auth_sock.settimeout(10)
                repeated_auth_sock.connect((args.host, args.port))
                first_auth = send_and_recv(repeated_auth_sock, {"action": "AUTH", "password": AUTH_PASS})
                if first_auth.get("status") != "AUTH_SUCCESS":
                    raise AssertionError("AUTH đầu tiên trên socket kiểm thử phải thành công")
                repeated = send_and_recv(repeated_auth_sock, {"action": "AUTH", "password": AUTH_PASS})
                if repeated.get("status") != "AUTH_ALREADY_COMPLETED":
                    raise AssertionError("AUTH lặp lại phải bị từ chối")
                if repeated_auth_sock.recv(1) != b"":
                    raise AssertionError("Server phải đóng socket sau AUTH lặp lại")

            # 6. Test lệnh điều khiển cơ bản.
            status = send_and_recv(sock, {"action": "GET_STATUS"})
            if status.get("success") is False:
                raise AssertionError("GET_STATUS thất bại")

            send_and_recv(sock, {"action": "ADD_BLACKLIST", "domain": "tiktok.com"})
            send_and_recv(sock, {"action": "ADD_WHITELIST", "domain": "hocmai.vn"})
            send_and_recv(sock, {"action": "SET_STATUS", "enabled": True})

            # 7. Kiểm tra Emergency Pause bật và tắt; chỉ chạy trên VPS staging/test.
            pause_on = send_and_recv(sock, {"action": "EMERGENCY_PAUSE", "paused": True})
            if pause_on.get("success") is not True or pause_on.get("paused") is not True:
                raise AssertionError("EMERGENCY_PAUSE bật không được xác nhận thành công")
            pause_off = send_and_recv(sock, {"action": "EMERGENCY_PAUSE", "paused": False})
            if pause_off.get("success") is not True or pause_off.get("paused") is not False:
                raise AssertionError("EMERGENCY_PAUSE tắt không được xác nhận thành công")

            send_and_recv(sock, {"action": "DEVICE_BLOCK", "ip": "10.0.0.2", "blocked": True})
            send_and_recv(sock, {"action": "CURFEW_UPDATE", "enabled": True,
                                 "startTime": "21:30", "endTime": "06:00"})
            send_and_recv(sock, {"action": "SET_APP_POLICY", "client_ip": "10.0.0.2",
                                 "app_id": "TIKTOK", "time_limit_minutes": 30, "blocked": True})
            send_and_recv(sock, {"action": "GET_APP_USAGE"})
            send_and_recv(sock, {"action": "RESET_APP_USAGE", "client_ip": "10.0.0.2",
                                 "app_id": "TIKTOK"})

        print("\n[✓] HOÀN TẤT: AUTH theo socket và Emergency Pause đã được kiểm tra.")
        return 0

    except Exception as e:
        print(f"[!] Lỗi kết nối / kiểm thử: {e}")
        return 1

if __name__ == "__main__":
    sys.exit(main())
