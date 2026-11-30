import sys
import unittest
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPT_DIR))

from update_blocklist import extract_blocked_domains, is_valid_hostname  # noqa: E402


class BlocklistParserTests(unittest.TestCase):
    def test_extracts_sinkhole_hosts_and_normalizes_case(self):
        content = """
        # StevenBlack sample
        0.0.0.0 Ads.Example.COM tracker.example.net
        127.0.0.1 DOUBLECLICK.NET # inline comment
        """
        self.assertEqual(
            {
                "ads.example.com",
                "tracker.example.net",
                "doubleclick.net",
            },
            extract_blocked_domains(content),
        )

    def test_skips_non_sinkhole_records(self):
        content = "192.0.2.10 allowed.example.org\n2001:db8::1 test.example.org\n"
        self.assertEqual(set(), extract_blocked_domains(content))

    def test_skips_localhost_and_invalid_domains(self):
        content = "0.0.0.0 localhost bad_.example -bad.example good.example\n"
        self.assertEqual({"good.example"}, extract_blocked_domains(content))

    def test_hostname_validation(self):
        self.assertTrue(is_valid_hostname("api.example.com"))
        self.assertTrue(is_valid_hostname("xn--bcher-kva.example"))
        self.assertFalse(is_valid_hostname("*.example.com"))
        self.assertFalse(is_valid_hostname("example..com"))
        self.assertFalse(is_valid_hostname("-bad.example"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
