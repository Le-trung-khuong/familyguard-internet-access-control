// Kiem thu DNS handler that cua FamilyGuard trong process cach ly.
// Chi su dung UDP loopback tren 127.0.0.1 va upstream gia lap.
// Khong goi main(), khong bind port 53, khong goi iptables/conntrack,
// khong ket noi DNS public hay AWS Production.

#define main familyguard_daemon_main_for_test
#include "../dns_forwarder.cpp"
#undef main

#include <array>
#include <iostream>
#include <poll.h>
#include <stdexcept>

namespace {

int failures = 0;

void check(bool condition, const std::string& name) {
    if (condition) {
        std::cout << "[PASS] " << name << '\n';
    } else {
        std::cout << "[FAIL] " << name << '\n';
        ++failures;
    }
}

int bind_loopback_udp(sockaddr_in& bound_address) {
    const int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) throw std::runtime_error("socket() failed");

    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_port = 0; // Port ephemeral, khong dung port 53.
    if (inet_pton(AF_INET, "127.0.0.1", &address.sin_addr) != 1) {
        close(fd);
        throw std::runtime_error("inet_pton() failed");
    }
    if (bind(fd, reinterpret_cast<sockaddr*>(&address), sizeof(address)) < 0) {
        close(fd);
        throw std::runtime_error("bind(loopback) failed");
    }

    socklen_t length = sizeof(bound_address);
    if (getsockname(fd, reinterpret_cast<sockaddr*>(&bound_address), &length) < 0) {
        close(fd);
        throw std::runtime_error("getsockname() failed");
    }
    return fd;
}

std::vector<unsigned char> make_dns_query(const std::string& domain) {
    std::vector<unsigned char> packet = {
        0xA5, 0x5A, // Transaction ID
        0x01, 0x00, // Standard query, recursion desired
        0x00, 0x01, // QDCOUNT = 1
        0x00, 0x00, // ANCOUNT = 0
        0x00, 0x00, // NSCOUNT = 0
        0x00, 0x00  // ARCOUNT = 0
    };

    std::size_t start = 0;
    while (start < domain.size()) {
        const std::size_t dot = domain.find('.', start);
        const std::size_t end = (dot == std::string::npos) ? domain.size() : dot;
        const std::size_t label_size = end - start;
        if (label_size == 0 || label_size > 63) {
            throw std::runtime_error("invalid test domain label");
        }
        packet.push_back(static_cast<unsigned char>(label_size));
        packet.insert(packet.end(), domain.begin() + static_cast<std::ptrdiff_t>(start),
                      domain.begin() + static_cast<std::ptrdiff_t>(end));
        if (dot == std::string::npos) break;
        start = dot + 1;
    }
    packet.push_back(0x00); // End QNAME
    packet.insert(packet.end(), {0x00, 0x01, 0x00, 0x01}); // QTYPE=A, QCLASS=IN
    return packet;
}

std::vector<unsigned char> make_mock_dns_answer(const std::vector<unsigned char>& query) {
    std::vector<unsigned char> response = query;
    response[2] = 0x81; // QR=1, RD=1
    response[3] = 0x80; // RA=1, RCODE=NOERROR
    response[6] = 0x00;
    response[7] = 0x01; // ANCOUNT=1
    response.insert(response.end(), {
        0xC0, 0x0C,             // Name pointer to QNAME
        0x00, 0x01,             // TYPE=A
        0x00, 0x01,             // CLASS=IN
        0x00, 0x00, 0x00, 0x3C, // TTL=60
        0x00, 0x04,             // RDLENGTH=4
        192, 0, 2, 10           // TEST-NET-1 documentation address
    });
    return response;
}

struct QueryResult {
    std::vector<unsigned char> response;
    std::vector<unsigned char> forwarded_query;
    bool got_client_response = false;
    bool got_upstream_query = false;
    bool upstream_idle = false;
};

QueryResult send_one_query(const std::string& domain,
                           const sockaddr_in& upstream_address,
                           int upstream_fd,
                           bool start_mock_upstream) {
    sockaddr_in dns_address{};
    sockaddr_in client_address{};
    const int dns_fd = bind_loopback_udp(dns_address);
    const int client_fd = bind_loopback_udp(client_address);

    QueryResult result;
    const auto query = make_dns_query(domain);
    std::thread upstream_thread;

    if (start_mock_upstream) {
        upstream_thread = std::thread([&]() {
            pollfd descriptor{};
            descriptor.fd = upstream_fd;
            descriptor.events = POLLIN;
            if (poll(&descriptor, 1, 3000) <= 0 || !(descriptor.revents & POLLIN)) {
                return;
            }

            std::array<unsigned char, BUFFER_SIZE> buffer{};
            sockaddr_in sender{};
            socklen_t sender_length = sizeof(sender);
            const ssize_t received = recvfrom(
                upstream_fd, buffer.data(), buffer.size(), 0,
                reinterpret_cast<sockaddr*>(&sender), &sender_length);
            if (received <= 0) return;

            result.got_upstream_query = true;
            result.forwarded_query.assign(buffer.begin(), buffer.begin() + received);
            const auto answer = make_mock_dns_answer(result.forwarded_query);
            sendto(upstream_fd, answer.data(), answer.size(), 0,
                   reinterpret_cast<sockaddr*>(&sender), sender_length);
        });
    }

    // Gui query vao socket truoc, sau do moi bat dau handler de tranh thread
    // bi treo neu sendto that bai va handler dang cho recvfrom.
    const ssize_t sent = sendto(
        client_fd, query.data(), query.size(), 0,
        reinterpret_cast<const sockaddr*>(&dns_address), sizeof(dns_address));
    if (sent != static_cast<ssize_t>(query.size())) {
        if (upstream_thread.joinable()) upstream_thread.join();
        close(client_fd);
        close(dns_fd);
        throw std::runtime_error("sendto(loopback DNS server) failed");
    }

    std::thread dns_thread([&]() {
        handle_dns_packet(dns_fd, upstream_address);
    });

    pollfd descriptor{};
    descriptor.fd = client_fd;
    descriptor.events = POLLIN;
    if (poll(&descriptor, 1, TIMEOUT_MS + 1500) > 0 && (descriptor.revents & POLLIN)) {
        std::array<unsigned char, BUFFER_SIZE> buffer{};
        const ssize_t received = recvfrom(client_fd, buffer.data(), buffer.size(), 0, nullptr, nullptr);
        if (received > 0) {
            result.got_client_response = true;
            result.response.assign(buffer.begin(), buffer.begin() + received);
        }
    }

    dns_thread.join();
    if (upstream_thread.joinable()) upstream_thread.join();
    else {
        pollfd upstream_descriptor{};
        upstream_descriptor.fd = upstream_fd;
        upstream_descriptor.events = POLLIN;
        result.upstream_idle = (poll(&upstream_descriptor, 1, 100) == 0);
    }

    close(client_fd);
    close(dns_fd);
    return result;
}

void reset_filter_state() {
    {
        std::unique_lock<std::shared_mutex> lock(state_mutex);
        blacklist.clear();
        external_blacklist.clear();
        whitelist.clear();
        blocked_client_ips.clear();
        client_app_usage.clear();
        filter_enabled = true;
        emergency_pause = false;
        curfew_enabled = false;
    }
    {
        std::lock_guard<std::mutex> lock(pending_logs_mutex);
        pending_logs.clear();
    }
}

bool is_refused(const QueryResult& result) {
    return result.got_client_response && result.response.size() >= 12 &&
           (result.response[2] & 0x80) != 0 && (result.response[3] & 0x0F) == 5;
}

bool is_success_answer(const QueryResult& result) {
    return result.got_client_response && result.response.size() >= 28 &&
           (result.response[2] & 0x80) != 0 && (result.response[3] & 0x0F) == 0 &&
           result.response[7] == 1;
}

} // namespace

int main() {
    std::cout << "MODE=LOOPBACK_DNS_HANDLER_TEST_NO_DAEMON_NO_FIREWALL\n";

    try {
        sockaddr_in upstream_address{};
        const int upstream_fd = bind_loopback_udp(upstream_address);

        // 1. External blacklist phai chan ca subdomain va tra ve DNS REFUSED.
        reset_filter_state();
        {
            std::unique_lock<std::shared_mutex> lock(state_mutex);
            external_blacklist.insert("blocked.test");
        }
        const QueryResult blocked = send_one_query(
            "video.blocked.test", upstream_address, upstream_fd, false);
        check(is_refused(blocked), "external blacklist subdomain receives DNS REFUSED");
        check(blocked.upstream_idle, "blocked domain is not forwarded to upstream");

        // 2. Domain khong bi chan phai duoc forward toi upstream gia lap loopback.
        reset_filter_state();
        const QueryResult allowed = send_one_query(
            "safe.example.test", upstream_address, upstream_fd, true);
        check(allowed.got_upstream_query, "allowed domain is forwarded to loopback mock upstream");
        check(allowed.forwarded_query == make_dns_query("safe.example.test"),
              "forwarded DNS question is preserved");
        check(is_success_answer(allowed), "mock upstream NOERROR answer reaches DNS client");

        // 3. Whitelist van co uu tien cao hon external blacklist.
        reset_filter_state();
        {
            std::unique_lock<std::shared_mutex> lock(state_mutex);
            external_blacklist.insert("school.test");
            whitelist.insert("school.test");
        }
        const QueryResult whitelisted = send_one_query(
            "school.test", upstream_address, upstream_fd, true);
        check(whitelisted.got_upstream_query && is_success_answer(whitelisted),
              "whitelist overrides external blacklist");

        // 4. Tat filter phai bo qua external blacklist, khong can sua list.
        reset_filter_state();
        {
            std::unique_lock<std::shared_mutex> lock(state_mutex);
            external_blacklist.insert("paused-filter.test");
            filter_enabled = false;
        }
        const QueryResult filter_disabled = send_one_query(
            "sub.paused-filter.test", upstream_address, upstream_fd, true);
        check(filter_disabled.got_upstream_query && is_success_answer(filter_disabled),
              "filter disabled bypasses external blacklist and forwards query");

        close(upstream_fd);
    } catch (const std::exception& error) {
        std::cerr << "[ERROR] " << error.what() << '\n';
        ++failures;
    }

    std::cout << "\nDNS_FILTER_RUNTIME_TESTS=" << (failures == 0 ? "PASS" : "FAIL") << '\n';
    std::cout << "DNS_FILTER_RUNTIME_FAILURES=" << failures << '\n';
    return failures == 0 ? 0 : 1;
}
