#include "../domain_filter.h"

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>
#include <unordered_set>
#include <vector>
#include <cstdio>

namespace {
using Clock = std::chrono::steady_clock;
using DomainSet = std::unordered_set<std::string>;

long read_rss_kb() {
    std::ifstream status("/proc/self/status");
    std::string key;
    while (status >> key) {
        if (key == "VmRSS:") {
            long value = 0;
            std::string unit;
            status >> value >> unit;
            return value;
        }
        std::string rest;
        std::getline(status, rest);
    }
    return -1;
}

std::string make_boundary_nearmiss(const std::string& domain) {
    const std::size_t dot = domain.find('.');
    if (dot == std::string::npos) {
        return "not-" + domain;
    }
    return "not" + domain.substr(0, dot) + domain.substr(dot);
}

struct Stats {
    std::uint64_t p50_ns = 0;
    std::uint64_t p95_ns = 0;
    std::uint64_t p99_ns = 0;
    double mean_ns = 0.0;
    std::size_t matches = 0;
};

Stats measure(const std::string& name,
              const std::vector<std::string>& queries,
              const DomainSet& domains,
              int iterations) {
    if (queries.empty()) {
        throw std::runtime_error("No queries for benchmark case: " + name);
    }

    // Warm-up để giảm ảnh hưởng của lần gọi đầu tiên.
    for (int i = 0; i < 1000; ++i) {
        (void)familyguard::domain_matches_set(queries[static_cast<std::size_t>(i) % queries.size()], domains);
    }

    std::vector<std::uint64_t> samples;
    samples.reserve(static_cast<std::size_t>(iterations));
    std::size_t matches = 0;
    std::uint64_t total_ns = 0;

    for (int i = 0; i < iterations; ++i) {
        const std::string& query = queries[static_cast<std::size_t>(i) % queries.size()];
        const auto start = Clock::now();
        const bool matched = familyguard::domain_matches_set(query, domains);
        const auto stop = Clock::now();
        const auto elapsed = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(stop - start).count());
        samples.push_back(elapsed);
        total_ns += elapsed;
        matches += matched ? 1U : 0U;
    }

    std::sort(samples.begin(), samples.end());
    const auto percentile = [&samples](double p) -> std::uint64_t {
        const std::size_t index = static_cast<std::size_t>(
            p * static_cast<double>(samples.size() - 1));
        return samples[index];
    };

    Stats result;
    result.p50_ns = percentile(0.50);
    result.p95_ns = percentile(0.95);
    result.p99_ns = percentile(0.99);
    result.mean_ns = static_cast<double>(total_ns) / static_cast<double>(iterations);
    result.matches = matches;

    std::cout << name
              << "_P50_NS=" << result.p50_ns << '\n'
              << name << "_P95_NS=" << result.p95_ns << '\n'
              << name << "_P99_NS=" << result.p99_ns << '\n'
              << name << "_MEAN_NS=" << result.mean_ns << '\n'
              << name << "_MATCHES=" << result.matches << '/' << iterations << '\n';
    return result;
}

DomainSet load_hosts_file(const std::string& path, std::vector<std::string>& samples,
                          long& lines_read, long& entries_seen,
                          long& load_time_ms) {
    std::ifstream input(path);
    if (!input.is_open()) {
        throw std::runtime_error("Cannot open hosts feed: " + path);
    }

    DomainSet domains;
    std::string line;
    const auto start = Clock::now();
    while (std::getline(input, line)) {
        ++lines_read;
        for (const std::string& domain : familyguard::parse_hosts_line(line)) {
            ++entries_seen;
            const auto inserted = domains.insert(domain);
            if (inserted.second && samples.size() < 512 && domain.find('.') != std::string::npos) {
                samples.push_back(domain);
            }
        }
    }
    const auto stop = Clock::now();
    if (input.bad()) {
        throw std::runtime_error("Read error while parsing hosts feed");
    }
    load_time_ms = static_cast<long>(
        std::chrono::duration_cast<std::chrono::milliseconds>(stop - start).count());
    return domains;
}
} // namespace

int main(int argc, char** argv) {
    try {
        if (argc < 2 || argc > 4) {
            std::cerr << "Usage: domain_filter_performance <hosts-file> [expected-unique-domains] [iterations]\n";
            return 2;
        }

        const std::string feed_path = argv[1];
        const long expected_domains = argc >= 3 ? std::stol(argv[2]) : 0;
        const int iterations = argc >= 4 ? std::stoi(argv[3]) : 20000;
        if (iterations < 1000 || iterations > 500000) {
            throw std::runtime_error("Iterations must be between 1000 and 500000");
        }

        const long rss_before_kb = read_rss_kb();
        std::vector<std::string> samples;
        long lines_read = 0;
        long entries_seen = 0;
        long load_time_ms = 0;
        DomainSet domains = load_hosts_file(feed_path, samples, lines_read,
                                            entries_seen, load_time_ms);
        const long rss_after_kb = read_rss_kb();

        if (domains.empty()) {
            throw std::runtime_error("No valid domains loaded from feed");
        }
        if (samples.empty()) {
            throw std::runtime_error("No multi-label domain available for lookup benchmark");
        }

        std::cout << "FEED_LINES=" << lines_read << '\n'
                  << "HOST_ENTRIES_ACCEPTED=" << entries_seen << '\n'
                  << "UNIQUE_DOMAINS=" << domains.size() << '\n'
                  << "LOAD_TIME_MS=" << load_time_ms << '\n'
                  << "RSS_BEFORE_KB=" << rss_before_kb << '\n'
                  << "RSS_AFTER_KB=" << rss_after_kb << '\n'
                  << "RSS_DELTA_KB=" << ((rss_before_kb >= 0 && rss_after_kb >= 0)
                                               ? rss_after_kb - rss_before_kb : -1) << '\n'
                  << "BENCHMARK_ITERATIONS_PER_CASE=" << iterations << '\n';

        if (expected_domains > 0) {
            std::cout << "EXPECTED_UNIQUE_DOMAINS=" << expected_domains << '\n';
            if (static_cast<long>(domains.size()) != expected_domains) {
                std::cerr << "FAIL: unique domain count differs from expected value\n";
                return 1;
            }
            std::cout << "FEED_COUNT_MATCH=PASS\n";
        } else {
            std::cout << "FEED_COUNT_MATCH=SKIPPED\n";
        }

        std::vector<std::string> exact_queries;
        std::vector<std::string> subdomain_queries;
        std::vector<std::string> allowed_queries;
        std::vector<std::string> boundary_queries;
        exact_queries.reserve(samples.size());
        subdomain_queries.reserve(samples.size());
        allowed_queries.reserve(samples.size());
        boundary_queries.reserve(samples.size());

        for (std::size_t i = 0; i < samples.size(); ++i) {
            const std::string& domain = samples[i];
            exact_queries.push_back(domain);
            subdomain_queries.push_back("child.deep." + domain);
            allowed_queries.push_back("allowed-benchmark-" + std::to_string(i) + ".example.test");

            std::string near_miss = make_boundary_nearmiss(domain);
            // Chọn các near-miss chắc chắn không tồn tại trong set để đo negative lookup.
            if (!familyguard::domain_matches_set(near_miss, domains)) {
                boundary_queries.push_back(std::move(near_miss));
            }
        }

        if (boundary_queries.empty()) {
            throw std::runtime_error("Could not construct safe boundary near-miss queries");
        }

        const Stats exact = measure("EXACT_BLOCKED", exact_queries, domains, iterations);
        const Stats subdomain = measure("SUBDOMAIN_BLOCKED", subdomain_queries, domains, iterations);
        const Stats allowed = measure("ALLOWED_MISS", allowed_queries, domains, iterations);
        const Stats boundary = measure("BOUNDARY_NEAR_MISS", boundary_queries, domains, iterations);

        const bool exact_ok = exact.matches == static_cast<std::size_t>(iterations);
        const bool subdomain_ok = subdomain.matches == static_cast<std::size_t>(iterations);
        const bool allowed_ok = allowed.matches == 0;
        const bool boundary_ok = boundary.matches == 0;

        std::cout << "EXACT_MATCH_CHECK=" << (exact_ok ? "PASS" : "FAIL") << '\n'
                  << "SUBDOMAIN_MATCH_CHECK=" << (subdomain_ok ? "PASS" : "FAIL") << '\n'
                  << "ALLOWED_NONMATCH_CHECK=" << (allowed_ok ? "PASS" : "FAIL") << '\n'
                  << "BOUNDARY_NONMATCH_CHECK=" << (boundary_ok ? "PASS" : "FAIL") << '\n';

        if (!exact_ok || !subdomain_ok || !allowed_ok || !boundary_ok) {
            std::cout << "DOMAIN_FILTER_BENCHMARK=FAIL\n";
            return 1;
        }

        std::cout << "DOMAIN_FILTER_BENCHMARK=PASS\n";
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "BENCHMARK_ERROR=" << error.what() << '\n';
        return 1;
    }
}
