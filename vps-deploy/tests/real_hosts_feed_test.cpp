#include "../domain_filter.h"

#include <algorithm>
#include <fstream>
#include <iostream>
#include <string>
#include <unordered_set>

int main(int argc, char* argv[]) {
    if (argc != 2) {
        std::cerr << "Usage: real_hosts_feed_test <hosts-file>\n";
        return 2;
    }

    const std::string file_path = argv[1];
    std::ifstream input(file_path);
    if (!input.is_open()) {
        std::cerr << "FEED_OPEN=FAIL path=" << file_path << '\n';
        return 1;
    }

    std::unordered_set<std::string> domains;
    std::size_t line_count = 0;
    std::size_t accepted_records = 0;
    std::string line;

    while (std::getline(input, line)) {
        ++line_count;
        const auto parsed = familyguard::parse_hosts_line(line);
        accepted_records += parsed.size();
        for (const auto& domain : parsed) {
            domains.insert(domain);
        }
    }

    if (input.bad()) {
        std::cerr << "FEED_READ=FAIL\n";
        return 1;
    }

    std::cout << "HOSTS_LINES=" << line_count << '\n';
    std::cout << "HOSTNAMES_ACCEPTED=" << accepted_records << '\n';
    std::cout << "UNIQUE_DOMAINS=" << domains.size() << '\n';

    if (domains.size() < 1000) {
        std::cerr << "REAL_HOSTS_FEED_TEST=FAIL reason=too_few_domains\n";
        return 1;
    }

    const auto sample_it = std::find_if(domains.begin(), domains.end(),
        [](const std::string& value) { return value.find('.') != std::string::npos; });
    if (sample_it == domains.end()) {
        std::cerr << "REAL_HOSTS_FEED_TEST=FAIL reason=no_fqdn_sample\n";
        return 1;
    }

    const std::string sample = *sample_it;
    const std::string subdomain = "fg-filter-probe." + sample;
    const std::string extended_suffix = sample + ".invalid";

    if (!familyguard::domain_matches_set(sample, domains)) {
        std::cerr << "MATCH_EXACT=FAIL\n";
        return 1;
    }
    std::cout << "MATCH_EXACT=PASS\n";

    if (!familyguard::domain_matches_set(subdomain, domains)) {
        std::cerr << "MATCH_SUBDOMAIN=FAIL\n";
        return 1;
    }
    std::cout << "MATCH_SUBDOMAIN=PASS\n";

    // A blocked domain followed by the reserved .invalid suffix must not
    // match the original entry merely because it contains the same text.
    if (domains.count("invalid") == 0 &&
        !familyguard::domain_matches_set(extended_suffix, domains)) {
        std::cout << "MATCH_BOUNDARY=PASS\n";
    } else {
        std::cerr << "MATCH_BOUNDARY=INCONCLUSIVE sample=" << sample << '\n';
        return 1;
    }

    std::cout << "SAMPLE_DOMAIN=" << sample << '\n';
    std::cout << "REAL_HOSTS_FEED_TEST=PASS\n";
    return 0;
}
