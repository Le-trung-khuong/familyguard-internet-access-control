#include "../domain_filter.h"

#include <iostream>
#include <string>
#include <unordered_set>
#include <vector>

namespace {
int passed = 0;
int failed = 0;

void check(bool condition, const std::string& name) {
    if (condition) {
        ++passed;
        std::cout << "[PASS] " << name << '\n';
    } else {
        ++failed;
        std::cerr << "[FAIL] " << name << '\n';
    }
}
}

int main() {
    const std::unordered_set<std::string> blocked = {
        "example.com", "tiktok.com", "another.test"
    };

    check(familyguard::domain_matches_set("example.com", blocked),
          "domain goc duoc match");
    check(familyguard::domain_matches_set("api.example.com", blocked),
          "subdomain cap 1 duoc match");
    check(familyguard::domain_matches_set("v2.api.example.com", blocked),
          "subdomain nhieu cap duoc match");
    check(familyguard::domain_matches_set("api.tiktok.com", blocked),
          "subdomain ung dung duoc match");
    check(!familyguard::domain_matches_set("notexample.com", blocked),
          "khong match nham hau to khong co ranh gioi nhan");
    check(!familyguard::domain_matches_set("example.com.evil", blocked),
          "khong match nham domain doc lap phia sau");
    check(!familyguard::domain_matches_set("unrelated.test", blocked),
          "domain khong thuoc danh sach duoc cho qua");
    check(!familyguard::domain_matches_set("tiktok-login.attacker.com", blocked),
          "khong nhan nham domain chi chua tu khoa ung dung");

    check(familyguard::normalize_domain("  API.Example.COM.  ") == "api.example.com",
          "normalize viet hoa va dau cham cuoi");
    check(familyguard::is_valid_domain("api.example.com"),
          "hostname hop le");
    check(!familyguard::is_valid_domain("-bad.example"),
          "tu choi label bat dau bang dau gach noi");
    check(!familyguard::is_valid_domain("bad_.example"),
          "tu choi ky tu underscore trong hostname thong thuong");

    const auto hosts = familyguard::parse_hosts_line(
        "0.0.0.0 Ads.Example.COM another.example.net localhost # local comment");
    check(hosts.size() == 2 && hosts[0] == "ads.example.com" &&
              hosts[1] == "another.example.net",
          "parse hosts feed, chuan hoa va bo qua localhost/comment");

    const auto loopback = familyguard::parse_hosts_line("127.0.0.1 tracker.example.org");
    check(loopback.size() == 1 && loopback[0] == "tracker.example.org",
          "chap nhan hosts entry 127.0.0.1");
    check(familyguard::parse_hosts_line("192.0.2.10 allowed.example.org").empty(),
          "bo qua ban ghi hosts khong phai sinkhole");
    check(familyguard::parse_hosts_line("# 0.0.0.0 commented.example").empty(),
          "bo qua dong comment");

    std::cout << "\nDOMAIN_FILTER_TESTS=" << passed << "/" << (passed + failed) << '\n';
    return failed == 0 ? 0 : 1;
}
