#!/usr/bin/env python3
"""Unit tests for FamilyGuard's Python TCP protocol (no real firewall changes)."""

import json
import socket
import sys
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

PROJECT_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PROJECT_ROOT))
import vps_server  # noqa: E402


TEST_PASSWORD = "unit-test-password-never-use-in-production"


class FamilyGuardProtocolTests(unittest.TestCase):
    def setUp(self):
        self.password_patcher = patch.object(vps_server, "AUTH_PASSWORD", TEST_PASSWORD)
        self.password_patcher.start()
        self.subprocess_patcher = patch("subprocess.run")
        self.mock_run = self.subprocess_patcher.start()
        self.sessions = []

    def tearDown(self):
        for client, server, thread in self.sessions:
            try:
                client.close()
            except OSError:
                pass
            try:
                server.close()
            except OSError:
                pass
            thread.join(timeout=1)
        self.subprocess_patcher.stop()
        self.password_patcher.stop()

    def create_session(self):
        server_sock, client_sock = socket.socketpair()
        client_sock.settimeout(2)
        thread = threading.Thread(
            target=vps_server.handle_client,
            args=(server_sock, ("127.0.0.1", 12345)),
            daemon=True,
        )
        thread.start()
        self.sessions.append((client_sock, server_sock, thread))
        return client_sock

    @staticmethod
    def exchange(sock, payload):
        sock.sendall((json.dumps(payload) + "\n").encode("utf-8"))
        data = bytearray()
        while b"\n" not in data:
            chunk = sock.recv(4096)
            if not chunk:
                raise ConnectionError("server closed socket before response")
            data.extend(chunk)
        line, _ = data.split(b"\n", 1)
        return json.loads(line.decode("utf-8"))

    def authenticate(self, sock):
        return self.exchange(sock, {"action": "AUTH", "password": TEST_PASSWORD})

    def test_control_action_rejected_before_auth_then_accepted_after_auth(self):
        client = self.create_session()

        denied = self.exchange(client, {"action": "PING"})
        self.assertEqual("UNAUTHORIZED", denied.get("status"))

        accepted = self.authenticate(client)
        self.assertEqual("AUTH_SUCCESS", accepted.get("status"))

        command_ack = self.exchange(client, {"action": "PING"})
        self.assertEqual("SUCCESS", command_ack.get("status"))
        self.assertEqual("PING", command_ack.get("action_ack"))

    def test_each_socket_requires_its_own_authentication(self):
        authenticated_client = self.create_session()
        self.assertEqual("AUTH_SUCCESS", self.authenticate(authenticated_client).get("status"))

        second_client = self.create_session()
        denied = self.exchange(second_client, {"action": "PING"})
        self.assertEqual("UNAUTHORIZED", denied.get("status"))

    def test_wrong_password_fails_and_closes_session(self):
        client = self.create_session()
        response = self.exchange(client, {"action": "AUTH", "password": "wrong-password"})
        self.assertEqual("AUTH_FAILED", response.get("status"))
        self.assertEqual(b"", client.recv(1), "Server phải đóng socket sau AUTH_FAILED")

    def test_repeated_authentication_is_rejected_and_closes_session(self):
        client = self.create_session()
        self.assertEqual("AUTH_SUCCESS", self.authenticate(client).get("status"))
        repeated = self.authenticate(client)
        self.assertEqual("AUTH_ALREADY_COMPLETED", repeated.get("status"))
        self.assertEqual(b"", client.recv(1), "Server phải đóng socket khi nhận AUTH lặp lại")

    def test_emergency_pause_is_dispatched_only_after_auth(self):
        client = self.create_session()
        self.assertEqual("AUTH_SUCCESS", self.authenticate(client).get("status"))

        response = self.exchange(client, {"action": "EMERGENCY_PAUSE", "paused": True})
        self.assertEqual("SUCCESS", response.get("status"))
        self.assertEqual("EMERGENCY_PAUSE", response.get("action_ack"))
        self.assertTrue(self.mock_run.called)
        self.assertTrue(any("iptables" in str(call.args[0]) for call in self.mock_run.call_args_list))

        resume = self.exchange(client, {"action": "EMERGENCY_PAUSE", "paused": False})
        self.assertEqual("SUCCESS", resume.get("status"))
        self.assertEqual("EMERGENCY_PAUSE", resume.get("action_ack"))
        self.assertTrue(any("while iptables -D FORWARD" in str(call.args[0])
                            for call in self.mock_run.call_args_list))


if __name__ == "__main__":
    unittest.main(verbosity=2)
