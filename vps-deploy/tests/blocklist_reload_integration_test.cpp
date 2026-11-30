// Kiểm thử in-process cho loader thật trong dns_forwarder.cpp.
// Chỉ gọi reload_external_blocklist() và handle_command(GET_STATUS/RELOAD...).
// Không chạy main daemon, không mở socket và không gọi nhánh firewall.
#define main familyguard_daemon_main_for_test
#include "../dns_forwarder.cpp"
#undef main

#include <filesystem>
#include <iostream>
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

std::size_t status_external_count() {
    const json status = handle_command(json{{"action", "GET_STATUS"}});
    if (!status.value("success", false) || !status.contains("external_blacklist_count")) {
        throw std::runtime_error("GET_STATUS không trả external_blacklist_count");
    }
    return status.at("external_blacklist_count").get<std::size_t>();
}

json reload_via_command() {
    return handle_command(json{{"action", "RELOAD_EXTERNAL_BLOCKLIST"}});
}

bool set_feed_path(const std::filesystem::path& path) {
    return setenv("FAMILYGUARD_BLOCKLIST_FILE", path.string().c_str(), 1) == 0;
}

bool write_file(const std::filesystem::path& path, const std::string& content) {
    std::ofstream output(path, std::ios::binary | std::ios::trunc);
    if (!output.is_open()) return false;
    output << content;
    output.close();
    return output.good();
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 2) {
        std::cerr << "Usage: blocklist_reload_integration_test <hosts-file> [expected-count]\n";
        return 2;
    }

    const std::filesystem::path real_feed = argv[1];
    const std::size_t expected_count = argc >= 3
        ? static_cast<std::size_t>(std::stoull(argv[2]))
        : 0;

    const auto temp_dir = std::filesystem::temp_directory_path();
    const auto unique_suffix = std::to_string(
        std::chrono::steady_clock::now().time_since_epoch().count());
    const auto fixture_path = temp_dir / ("familyguard_reload_" + unique_suffix + ".hosts");
    const auto missing_path = temp_dir / ("familyguard_missing_" + unique_suffix + ".hosts");

    std::cout << "MODE=IN_PROCESS_NO_SOCKET_NO_FIREWALL\n";

    // 1. Gọi chính loader production với file StevenBlack vừa tải.
    check(set_feed_path(real_feed), "set feed path to real StevenBlack file");
    const BlocklistLoadResult real_result = reload_external_blocklist();
    check(real_result.success, "production loader accepts real hosts feed");
    check(real_result.loaded_domains > 0, "real feed loads at least one hostname");
    if (expected_count > 0) {
        check(real_result.loaded_domains == expected_count,
              "C++ loader count equals Python parser count");
    }

    const std::size_t initial_status_count = status_external_count();
    check(initial_status_count == real_result.loaded_domains,
          "GET_STATUS reports the loaded real-feed count");

    // 2. Kiểm tra RELOAD_EXTERNAL_BLOCKLIST thay thế danh sách, không cộng dồn.
    {
        std::unique_lock<std::shared_mutex> lock(state_mutex);
        blacklist.insert("manual-only.example");
    }
    const bool fixture_written = write_file(
        fixture_path,
        "0.0.0.0 reload-check.example\n"
        "127.0.0.1 child.reload-check.example\n");
    check(fixture_written, "write small valid replacement fixture");

    check(set_feed_path(fixture_path), "set feed path to replacement fixture");
    const json reload_response = reload_via_command();
    check(reload_response.value("success", false),
          "RELOAD_EXTERNAL_BLOCKLIST action succeeds for valid fixture");
    check(reload_response.value("loaded_count", std::size_t{0}) == 2,
          "reload response reports two unique fixture hostnames");
    check(status_external_count() == 2,
          "GET_STATUS reports replacement count, not accumulated count");

    {
        std::shared_lock<std::shared_mutex> lock(state_mutex);
        check(external_blacklist.count("reload-check.example") == 1,
              "replacement hostname exists in active external set");
        check(external_blacklist.count("child.reload-check.example") == 1,
              "second replacement hostname exists in active external set");
        check(blacklist.count("manual-only.example") == 1,
              "manual blacklist remains separate and unchanged");
    }

    // 3. File mất/empty phải thất bại an toàn và giữ danh sách active.
    check(set_feed_path(missing_path), "set feed path to missing fixture");
    const json missing_response = reload_via_command();
    check(!missing_response.value("success", true),
          "reload fails when configured file is missing");
    check(status_external_count() == 2,
          "missing file preserves the previously active external set");

    check(write_file(fixture_path, "# intentionally empty feed\n"),
          "write empty fixture");
    check(set_feed_path(fixture_path), "restore feed path to empty fixture");
    const json empty_response = reload_via_command();
    check(!empty_response.value("success", true),
          "reload fails when feed has no valid sinkhole hostname");
    check(status_external_count() == 2,
          "empty feed preserves the previously active external set");

    std::error_code ignored;
    std::filesystem::remove(fixture_path, ignored);
    std::filesystem::remove(missing_path, ignored);
    unsetenv("FAMILYGUARD_BLOCKLIST_FILE");

    std::cout << "\nBLOCKLIST_RELOAD_TESTS=" << (failures == 0 ? "PASS" : "FAIL") << '\n';
    std::cout << "BLOCKLIST_RELOAD_FAILURES=" << failures << '\n';
    return failures == 0 ? 0 : 1;
}
