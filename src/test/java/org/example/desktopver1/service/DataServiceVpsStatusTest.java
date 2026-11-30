package org.example.desktopver1.service;

import org.example.desktopver1.database.DatabaseManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("DataService nhận trạng thái DNS Forwarder")
class DataServiceVpsStatusTest {

    private static final String DB_FILE = "target/test_vps_status.db";
    private DataService dataService;

    @BeforeEach
    void setUp() {
        File file = new File(DB_FILE);
        if (file.exists()) file.delete();
        dataService = new DataService(new DatabaseManager("jdbc:sqlite:" + DB_FILE), null);
    }

    @AfterEach
    void tearDown() {
        File file = new File(DB_FILE);
        if (file.exists()) file.delete();
    }

    @Test
    @DisplayName("GET_STATUS cập nhật đúng số liệu server và trạng thái filter")
    void parsesGetStatusResponse() {
        dataService.acceptVpsControlMessage("""
                {"success":true,"action":"GET_STATUS","filter_enabled":true,
                 "emergency_pause":false,"curfew_active":true,"blacklist_count":12,"external_blacklist_count":166886,
                 "whitelist_count":8,"blocked_devices_count":2,"server_time":"2026-11-25 10:00:00"}
                """);

        assertEquals(166886, dataService.getRemoteExternalBlacklistCount());
        assertEquals(12, dataService.getRemoteManualBlacklistCount());
        assertEquals(8, dataService.getRemoteWhitelistCount());
        assertEquals(2, dataService.getRemoteBlockedDevicesCount());
        assertTrue(dataService.isRemoteFilterEnabled());
        assertFalse(dataService.isRemoteEmergencyPause());
        assertTrue(dataService.isRemoteCurfewActive());
        assertEquals("2026-11-25 10:00:00", dataService.getRemoteServerTime());
        assertEquals("Đã nhận trạng thái thực tế từ DNS server.", dataService.getRemoteStatusMessage());
    }

    @Test
    @DisplayName("RELOAD thành công cập nhật số domain được nạp")
    void parsesSuccessfulReloadResponse() {
        dataService.acceptVpsControlMessage("""
                {"success":true,"action":"RELOAD_EXTERNAL_BLOCKLIST","loaded_count":166886}
                """);

        assertEquals(166886, dataService.getRemoteExternalBlacklistCount());
        assertTrue(dataService.getExternalReloadMessage().contains("166886"));
    }

    @Test
    @DisplayName("RELOAD thất bại không xóa số liệu đã biết")
    void failedReloadPreservesLastKnownCount() {
        dataService.acceptVpsControlMessage("""
                {"success":true,"action":"GET_STATUS","filter_enabled":true,
                 "emergency_pause":false,"curfew_active":false,"blacklist_count":4,"external_blacklist_count":100,
                 "whitelist_count":3,"blocked_devices_count":0,"server_time":"2026-11-25 10:00:00"}
                """);

        dataService.acceptVpsControlMessage("""
                {"success":false,"action":"RELOAD_EXTERNAL_BLOCKLIST","error":"Feed is empty"}
                """);

        assertEquals(100, dataService.getRemoteExternalBlacklistCount());
        assertTrue(dataService.getExternalReloadMessage().contains("Reload thất bại"));
    }

    @Test
    @DisplayName("Không gửi lệnh GET_STATUS hoặc reload khi chưa có VPS được xác thực")
    void refusesRemoteRequestsWithoutAuthenticatedClient() {
        assertFalse(dataService.requestVpsStatus());
        assertFalse(dataService.reloadExternalBlocklist());
        assertTrue(dataService.getRemoteStatusMessage().contains("chưa xác thực"));
        assertTrue(dataService.getExternalReloadMessage().contains("Chưa gửi"));
    }
    @Test
    @DisplayName("Bỏ qua phản hồi JSON thiếu action hoặc sai kiểu mà không làm hỏng trạng thái")
    void ignoresMalformedStatusMessages() {
        dataService.acceptVpsControlMessage("[]");
        dataService.acceptVpsControlMessage("{\"action\":{\"unexpected\":true},\"success\":true}");
        dataService.acceptVpsControlMessage("not-json");

        assertEquals(-1, dataService.getRemoteExternalBlacklistCount());
        assertEquals("Chế độ local – chưa kết nối DNS server.", dataService.getRemoteStatusMessage());
    }

}
