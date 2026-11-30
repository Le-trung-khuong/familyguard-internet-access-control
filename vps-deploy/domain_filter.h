#pragma once

#include <algorithm>
#include <cctype>
#include <sstream>
#include <string>
#include <unordered_set>
#include <vector>

namespace familyguard {

// Chuẩn hóa hostname giống cách DNS query được chuẩn hóa trong forwarder.
inline std::string normalize_domain(std::string domain) {
    while (!domain.empty() && std::isspace(static_cast<unsigned char>(domain.front()))) {
        domain.erase(domain.begin());
    }
    while (!domain.empty() && std::isspace(static_cast<unsigned char>(domain.back()))) {
        domain.pop_back();
    }
    while (!domain.empty() && domain.back() == '.') {
        domain.pop_back();
    }
    std::transform(domain.begin(), domain.end(), domain.begin(), [](unsigned char ch) {
        return static_cast<char>(std::tolower(ch));
    });
    return domain;
}

// Kiểm tra hostname ASCII/punycode. Wildcard không được lưu trực tiếp;
// domain gốc sẽ tự áp dụng cho mọi subdomain khi tra cứu.
inline bool is_valid_domain(const std::string& domain) {
    if (domain.empty() || domain.size() > 253 || domain.front() == '.' || domain.back() == '.') {
        return false;
    }

    std::size_t label_length = 0;
    char previous = '\0';

    for (std::size_t i = 0; i < domain.size(); ++i) {
        const unsigned char ch = static_cast<unsigned char>(domain[i]);
        if (ch == '.') {
            if (label_length == 0 || label_length > 63 || previous == '-') {
                return false;
            }
            label_length = 0;
            previous = '\0';
            continue;
        }

        if (!(std::isalnum(ch) || ch == '-')) {
            return false;
        }
        if (label_length == 0 && ch == '-') {
            return false;
        }
        ++label_length;
        previous = static_cast<char>(ch);
    }

    return label_length > 0 && label_length <= 63 && previous != '-';
}

// So khớp một domain hoặc bất kỳ subdomain nào của nó.
// Thay vì duyệt toàn bộ HashSet, chỉ tra cứu các suffix bắt đầu tại ranh giới nhãn:
// a.b.example.com -> a.b.example.com -> b.example.com -> example.com.
// Số lần hash lookup tỷ lệ với số nhãn trong hostname, không tỷ lệ với số phần tử blacklist.
inline bool domain_matches_set(
    const std::string& queried_domain,
    const std::unordered_set<std::string>& domain_set
) {
    if (queried_domain.empty() || domain_set.empty()) {
        return false;
    }

    std::size_t start = 0;
    while (start < queried_domain.size()) {
        if (domain_set.find(queried_domain.substr(start)) != domain_set.end()) {
            return true;
        }

        const std::size_t dot = queried_domain.find('.', start);
        if (dot == std::string::npos) {
            break;
        }
        start = dot + 1;
    }

    return false;
}

inline bool is_sinkhole_hosts_address(const std::string& address) {
    return address == "0.0.0.0" || address == "127.0.0.1" ||
           address == "::" || address == "::1";
}

// Đọc một dòng định dạng hosts. Chỉ chấp nhận địa chỉ sinkhole phổ biến
// để không vô tình biến các ánh xạ hostname -> IP hợp lệ thành blacklist.
inline std::vector<std::string> parse_hosts_line(const std::string& raw_line) {
    const std::size_t comment_position = raw_line.find('#');
    const std::string content = raw_line.substr(0, comment_position);

    std::istringstream input(content);
    std::string address;
    if (!(input >> address) || !is_sinkhole_hosts_address(address)) {
        return {};
    }

    std::vector<std::string> domains;
    std::string token;
    while (input >> token) {
        std::string domain = normalize_domain(token);
        if (!is_valid_domain(domain)) {
            continue;
        }

        if (domain == "localhost" || domain == "localhost.localdomain" ||
            domain == "local" || domain == "broadcasthost" ||
            domain == "ip6-localhost" || domain == "ip6-loopback") {
            continue;
        }

        domains.push_back(std::move(domain));
    }

    return domains;
}

} // namespace familyguard
