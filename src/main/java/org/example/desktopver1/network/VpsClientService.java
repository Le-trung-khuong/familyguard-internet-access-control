package org.example.desktopver1.network;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.example.desktopver1.model.AccessLog;
import org.example.desktopver1.model.Device;
import org.example.desktopver1.model.VpsSyncLogPayload;
import org.example.desktopver1.service.DataService;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Service quản lý luồng ngầm (Background Thread) duy trì kết nối TCP Socket tới VPS
 * và cung cấp các hàm gửi gói tin JSON khi phụ huynh thao tác trên ứng dụng FamilyGuard.
 */
public class VpsClientService {

    public enum ConnectionState {
        DISCONNECTED("Mất kết nối VPS", "#EF4444", "🔴"),
        CONNECTING("Đang kết nối VPS...", "#F59E0B", "🟡"),
        CONNECTED("Đã kết nối Socket VPS", "#3B82F6", "🔵"),
        AUTHENTICATED("Đã xác thực với VPS", "#10B981", "🟢");

        private final String description;
        private final String colorHex;
        private final String icon;

        ConnectionState(String description, String colorHex, String icon) {
            this.description = description;
            this.colorHex = colorHex;
            this.icon = icon;
        }

        public String getDescription() {
            return description;
        }

        public String getColorHex() {
            return colorHex;
        }

        public String getIcon() {
            return icon;
        }
    }

    public static class WireGuardPeerResult {
        public boolean success;
        public String action;
        public String deviceName;
        public String deviceType;
        public String assignedIp;
        public String configText;
        public String qrBase64;
        public String error;
        public String message;
    }

    public interface VpsMessageListener {
        void onStateChanged(ConnectionState newState, String message);
        void onMessageReceived(String rawJson);
        void onMessageSent(String rawJson, boolean success);
        default void onWireGuardPeerCreated(WireGuardPeerResult result) {}
    }

    private static VpsClientService instance;

    // TCP Control chỉ được truy cập qua địa chỉ WireGuard của VPS.
    public static final String DEFAULT_HOST = "10.0.0.1";
    public static final int DEFAULT_PORT = 9000;
    /** @deprecated Không còn credential mặc định; sử dụng FAMILYGUARD_AUTH_PASSWORD. */
    @Deprecated
    public static final String DEFAULT_PASS = "";

    private final String host;
    private final int port;
    private final String authPass;

    private static final int CONNECT_TIMEOUT_MS = 4000;
    private static final int RECONNECT_DELAY_MS = 5000;

    // Quản lý trạng thái luồng và kết nối
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ObjectProperty<ConnectionState> connectionState = new SimpleObjectProperty<>(ConnectionState.DISCONNECTED);
    // Snapshot volatile để các luồng mạng kiểm tra trạng thái mà không phụ thuộc Platform.runLater.
    private volatile ConnectionState currentConnectionState = ConnectionState.DISCONNECTED;
    private final StringProperty statusMessage = new SimpleStringProperty("Chưa khởi chạy kết nối.");

    // Hàng đợi bản tin gửi đi (Thread-safe Non-blocking Queue)
    private final BlockingQueue<String> sendQueue = new LinkedBlockingQueue<>();

    // Các luồng ngầm
    private Thread connectionThread;
    private Thread senderThread;

    // Socket I/O
    private Socket socket;
    private PrintWriter socketOut;
    private BufferedReader socketIn;

    // Danh sách các component đăng ký lắng nghe sự kiện mạng
    private final List<VpsMessageListener> listeners = new CopyOnWriteArrayList<>();

    private final DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final Gson gson = new Gson();

    public VpsClientService() {
        this(configuredHost(), configuredPort(),
                System.getenv().getOrDefault("FAMILYGUARD_AUTH_PASSWORD", ""));
    }

    private static String configuredHost() {
        String value = System.getenv("FAMILYGUARD_VPS_HOST");
        if (value == null || value.isBlank()) return DEFAULT_HOST;
        String host = value.trim();
        // Cho phép loopback cho kiểm thử; production control chỉ được truy cập qua WireGuard.
        return host.equals("10.0.0.1") || host.equals("127.0.0.1") ? host : DEFAULT_HOST;
    }

    private static int configuredPort() {
        String value = System.getenv("FAMILYGUARD_VPS_PORT");
        if (value == null || value.isBlank()) return DEFAULT_PORT;
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed > 0 && parsed <= 65535 ? parsed : DEFAULT_PORT;
        } catch (NumberFormatException ignored) {
            return DEFAULT_PORT;
        }
    }

    public VpsClientService(String host, int port, String authPass) {
        String requestedHost = host == null || host.isBlank() ? DEFAULT_HOST : host.trim();
        if (!requestedHost.equals("10.0.0.1") && !requestedHost.equals("127.0.0.1")) {
            throw new IllegalArgumentException(
                    "TCP Control chỉ được kết nối qua WireGuard 10.0.0.1 hoặc loopback dùng cho kiểm thử.");
        }
        this.host = requestedHost;
        this.port = port;
        this.authPass = authPass == null ? "" : authPass.trim();
    }

    public static synchronized VpsClientService getInstance() {
        if (instance == null) {
            instance = new VpsClientService();
        }
        return instance;
    }

    public static synchronized void setInstance(VpsClientService customInstance) {
        instance = customInstance;
    }

    /**
     * Khởi chạy luồng ngầm duy trì kết nối tới VPS.
     * Tự động tái kết nối định kỳ khi gặp sự cố mạng hoặc Server chưa sẵn sàng.
     */
    public synchronized void start() {
        if (running.get()) {
            return;
        }
        if (authPass.isBlank()) {
            updateState(ConnectionState.DISCONNECTED,
                    "Thiếu FAMILYGUARD_AUTH_PASSWORD; từ chối kết nối VPS khi chưa cấu hình credential.");
            return;
        }
        running.set(true);

        // 1. Luồng ngầm quản lý kết nối và nhận dữ liệu từ VPS
        connectionThread = new Thread(this::connectionLoop, "VPS-Connection-Maintainer");
        connectionThread.setDaemon(true);
        connectionThread.start();

        // 2. Luồng ngầm gửi dữ liệu từ hàng đợi lên VPS
        senderThread = new Thread(this::senderLoop, "VPS-Message-Sender");
        senderThread.setDaemon(true);
        senderThread.start();

        System.out.println("[VPS-Client] Đã kích hoạt luồng ngầm kết nối tới " + host + ":" + port);
    }

    /**
     * Dừng các luồng ngầm và đóng kết nối an toàn khi thoát ứng dụng.
     */
    public synchronized void stop() {
        if (!running.get()) {
            return;
        }
        running.set(false);
        sendQueue.clear();
        closeSocket();

        if (connectionThread != null) {
            connectionThread.interrupt();
        }
        if (senderThread != null) {
            senderThread.interrupt();
        }

        updateState(ConnectionState.DISCONNECTED, "Đã ngắt kết nối an toàn.");
        System.out.println("[VPS-Client] Đã dừng luồng ngầm VPS.");
    }

    /**
     * Vòng lặp chính của luồng duy trì kết nối (Connection Maintainer Thread).
     */
    private void connectionLoop() {
        while (running.get()) {
            try {
                updateState(ConnectionState.CONNECTING, "Đang kết nối tới VPS " + host + ":" + port + "...");
                System.out.println("[VPS-Client] Đang thử kết nối tới " + host + ":" + port + "...");

                socket = new Socket();
                socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                socket.setKeepAlive(true);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(10000); // Timeout riêng cho AUTH handshake.

                socketOut = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
                socketIn = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

                updateState(ConnectionState.CONNECTED, "Đã kết nối Socket tới " + host + ":" + port);
                System.out.println("[VPS-Client] Kết nối thành công! Đang xác thực với VPS...");

                // Chỉ chuyển AUTHENTICATED sau khi nhận AUTH_SUCCESS từ đúng socket này.
                sendAuthHandshake();
                socket.setSoTimeout(90000);
                updateState(ConnectionState.AUTHENTICATED, "VPS đã xác nhận AUTH_SUCCESS.");

                // Vòng lặp nhận dữ liệu từ VPS
                String incomingLine;
                while (running.get() && (incomingLine = socketIn.readLine()) != null) {
                    processIncomingMessage(incomingLine);
                }

                System.out.println("[VPS-Client] Kết nối với VPS đã bị đóng bởi máy chủ.");
                updateState(ConnectionState.DISCONNECTED, "VPS đã đóng kết nối.");
            } catch (IOException e) {
                String errMsg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                System.out.println("[VPS-Client] Lỗi kết nối (" + errMsg + "). Sẽ thử lại sau " + (RECONNECT_DELAY_MS / 1000) + " giây...");
                updateState(ConnectionState.DISCONNECTED, "Không thể kết nối VPS: " + errMsg);
            } catch (Exception e) {
                System.out.println("[VPS-Client] Sự cố ngoài dự kiến: " + e.getMessage());
                updateState(ConnectionState.DISCONNECTED, "Lỗi kết nối: " + e.getMessage());
            } finally {
                closeSocket();
            }

            // Chờ trước khi thử lại vòng lặp kết nối tiếp theo
            if (running.get()) {
                sleepInterruptibly(RECONNECT_DELAY_MS);
            }
        }
    }

    /**
     * Vòng lặp gửi thông điệp trong hàng đợi (Sender Thread).
     */
    private void senderLoop() {
        while (running.get()) {
            try {
                String jsonMessage = sendQueue.take();
                boolean sent = false;

                // Không giữ lệnh điều khiển cũ để gửi muộn sau khi kết nối lại.
                // Mỗi lệnh chỉ được gửi trên socket đã AUTHENTICATED tại thời điểm xử lý.
                if (!running.get()) {
                    notifySent(jsonMessage, false);
                    break;
                }

                if (currentConnectionState == ConnectionState.AUTHENTICATED && socketOut != null) {
                    try {
                        socketOut.println(jsonMessage);
                        socketOut.flush();
                        sent = !socketOut.checkError();
                        if (sent) {
                            System.out.println("[VPS-Client] -> Đã gửi lệnh: " + describeJsonMessage(jsonMessage));
                        } else {
                            System.err.println("[VPS-Client] ! Lỗi khi ghi dữ liệu ra socket -> Buộc ngắt kết nối để tự động kết nối lại.");
                            closeSocket();
                        }
                    } catch (Exception e) {
                        System.err.println("[VPS-Client] ! Lỗi truyền tin: " + e.getMessage());
                        closeSocket();
                    }
                } else {
                    System.err.println("[VPS-Client] ! Socket không còn xác thực; hủy lệnh thay vì xếp hàng gửi muộn.");
                }

                notifySent(jsonMessage, sent);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /**
     * Gửi gói tin xác thực bí mật lên VPS khi vừa thiết lập TCP Socket.
     */
    private void sendAuthHandshake() throws IOException {
        if (socketOut == null || socketIn == null || authPass.isBlank()) {
            throw new IOException("Thiếu socket hoặc credential để xác thực VPS.");
        }

        String authJson = JsonUtil.builder()
                .put("action", "AUTH")
                .put("auth_key", authPass)
                .put("password", authPass)
                .put("client_type", "PARENT_DESKTOP_APP")
                .put("app_name", "FamilyGuard")
                .put("version", "1.0")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();

        socketOut.println(authJson);
        socketOut.flush();
        if (socketOut.checkError()) {
            throw new IOException("Không thể gửi AUTH tới VPS.");
        }

        String authResponse = socketIn.readLine();
        if (authResponse == null) {
            throw new IOException("VPS đóng kết nối trước khi xác nhận AUTH.");
        }

        try {
            JsonObject response = gson.fromJson(authResponse, JsonObject.class);
            String status = response != null && response.has("status")
                    ? response.get("status").getAsString() : "";
            if (!"AUTH_SUCCESS".equals(status)) {
                throw new IOException("VPS từ chối xác thực (" + (status.isBlank() ? "không có trạng thái" : status) + ").");
            }
        } catch (com.google.gson.JsonSyntaxException | IllegalStateException e) {
            throw new IOException("Phản hồi AUTH từ VPS không hợp lệ.", e);
        }

        System.out.println("[VPS-Client] <- VPS xác nhận AUTH_SUCCESS.");
        processIncomingMessage(authResponse);
    }

    /** Chỉ ghi action/status, tuyệt đối không ghi nguyên JSON có thể chứa secret hoặc PrivateKey. */
    private String describeJsonMessage(String rawJson) {
        try {
            JsonObject object = gson.fromJson(rawJson, JsonObject.class);
            if (object == null) return "JSON không xác định";
            String action = object.has("action") ? object.get("action").getAsString() : "UNKNOWN";
            String status = object.has("status") ? object.get("status").getAsString() : "";
            return status.isBlank() ? action : action + " / " + status;
        } catch (Exception ignored) {
            return "JSON không hợp lệ";
        }
    }

    /**
     * Xử lý gói tin phản hồi nhận được từ VPS.
     * Tự động giải mã và nạp danh sách DNS logs khi nhận được gói "SYNC_LOGS" định kỳ từ VPS.
     */
    private void processIncomingMessage(String rawJson) {
        System.out.println("[VPS-Client] <- Nhận từ VPS: " + describeJsonMessage(rawJson));

        // Tự động phân tích và đồng bộ bản ghi DNS logs từ VPS về ứng dụng phụ huynh
        if (rawJson != null && rawJson.contains("\"SYNC_LOGS\"")) {
            parseAndSyncLogs(rawJson);
        }

        // Tự động phân tích và đồng bộ thời gian sử dụng 5 ứng dụng di động từ VPS
        if (rawJson != null && rawJson.contains("\"SYNC_APP_USAGE\"")) {
            parseAndSyncAppUsage(rawJson);
        }

        // Tự động phân tích phản hồi cấp cấu hình WireGuard từ VPS
        if (rawJson != null && rawJson.contains("\"CREATE_WIREGUARD_PEER\"")) {
            try {
                WireGuardPeerResult result = gson.fromJson(rawJson, WireGuardPeerResult.class);
                if (result != null) {
                    for (VpsMessageListener listener : listeners) {
                        try {
                            runOnFxThread(() -> listener.onWireGuardPeerCreated(result));
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception e) {
                System.err.println("[VPS-Client] Lỗi giải mã phản hồi CREATE_WIREGUARD_PEER: " + e.getMessage());
            }
        }

        // Báo cho các listener đã đăng ký
        for (VpsMessageListener listener : listeners) {
            try {
                listener.onMessageReceived(rawJson);
            } catch (Exception e) {
                System.err.println("[VPS-Client] Lỗi listener khi nhận tin: " + e.getMessage());
            }
        }
    }

    /**
     * Giải mã gói SYNC_APP_USAGE từ VPS và cập nhật trạng thái thời gian thực cho 5 ứng dụng
     */
    private void parseAndSyncAppUsage(String rawJson) {
        try {
            JsonObject root = gson.fromJson(rawJson, JsonObject.class);
            if (root != null && root.has("devices") && root.get("devices").isJsonArray()) {
                JsonArray devices = root.getAsJsonArray("devices");
                for (JsonElement devElem : devices) {
                    if (!devElem.isJsonObject()) continue;
                    JsonObject devObj = devElem.getAsJsonObject();
                    String clientIp = devObj.has("client_ip") ? devObj.get("client_ip").getAsString() : "10.0.0.2";
                    if (devObj.has("apps") && devObj.get("apps").isJsonArray()) {
                        JsonArray apps = devObj.getAsJsonArray("apps");
                        for (JsonElement appElem : apps) {
                            if (!appElem.isJsonObject()) continue;
                            JsonObject appObj = appElem.getAsJsonObject();
                            String appId = appObj.has("app_id") ? appObj.get("app_id").getAsString() : "";
                            int usedSec = appObj.has("used_seconds") ? appObj.get("used_seconds").getAsInt() : 0;
                            int limitMin = appObj.has("time_limit_minutes") ? appObj.get("time_limit_minutes").getAsInt() : 60;
                            boolean blk = appObj.has("blocked") && appObj.get("blocked").getAsBoolean();

                            runOnFxThread(() -> {
                                DataService.getInstance().updateAppPolicyFromVps(clientIp, appId, usedSec, limitMin, blk);
                            });
                        }
                    }
                }
                System.out.println("[VPS-Client] Đã đồng bộ thành công dữ liệu lưu lượng thời gian của 5 ứng dụng từ VPS.");
            }
        } catch (Exception e) {
            System.err.println("[VPS-Client] Lỗi giải mã gói SYNC_APP_USAGE: " + e.getMessage());
        }
    }

    /**
     * Giải mã mảng JSON SYNC_LOGS từ VPS bằng thư viện Gson, chuyển thành đối tượng AccessLog và lưu vào SQLite.
     * Sử dụng DataService và Platform.runLater() để cập nhật giao diện thời gian thực.
     */
    private void parseAndSyncLogs(String rawJson) {
        try {
            VpsSyncLogPayload payload = gson.fromJson(rawJson, VpsSyncLogPayload.class);
            if (payload == null || payload.getLogs() == null || payload.getLogs().isEmpty()) {
                return;
            }

            DataService dataService = DataService.getInstance();
            List<AccessLog> newLogs = new java.util.ArrayList<>();

            int count = 0;
            for (VpsSyncLogPayload.VpsLogEntry entry : payload.getLogs()) {
                if (entry == null) continue;
                String domain = entry.getDomain() != null ? entry.getDomain() : "UNKNOWN";
                String status = entry.getStatus() != null ? entry.getStatus() : "ALLOWED";
                String clientIp = entry.getClientIp() != null ? entry.getClientIp() : "10.0.0.2";
                String timestamp = entry.getTimestamp() != null ? entry.getTimestamp() : LocalDateTime.now().format(timeFormatter);

                String action = "BLOCKED".equalsIgnoreCase(status) ? "ĐÃ CHẶN" : "CHO PHÉP";
                String id = "VPS-DNS-" + System.currentTimeMillis() + "-" + (++count);
                String deviceName = dataService.findDeviceNameByIp(clientIp);

                AccessLog log = new AccessLog(
                        id,
                        timestamp,
                        deviceName,
                        domain,
                        "DNS Firewall",
                        action,
                        "Đồng bộ từ VPS"
                );
                newLogs.add(log);
            }

            if (!newLogs.isEmpty()) {
                // Lưu vào SQLite đồng thời cập nhật ObservableList bằng Platform.runLater()
                dataService.addAccessLogs(newLogs);
                System.out.println("[VPS-Client] Đã dùng Gson parse thành công " + newLogs.size() + " đối tượng AccessLog và lưu vào SQLite.");
            }
        } catch (Exception e) {
            System.err.println("[VPS-Client] Lỗi khi xử lý gói SYNC_LOGS: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
            e.printStackTrace();
        }
    }

    private void sleepInterruptibly(int ms) {
        try {
            int elapsed = 0;
            while (elapsed < ms && running.get()) {
                Thread.sleep(100);
                elapsed += 100;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized void closeSocket() {
        try {
            if (socketOut != null) {
                socketOut.close();
                socketOut = null;
            }
            if (socketIn != null) {
                socketIn.close();
                socketIn = null;
            }
            if (socket != null && !socket.isClosed()) {
                socket.close();
                socket = null;
            }
        } catch (IOException ignored) {
        }
    }

    private void updateState(ConnectionState newState, String message) {
        currentConnectionState = newState;
        runOnFxThread(() -> {
            connectionState.set(newState);
            statusMessage.set(message);
        });

        for (VpsMessageListener listener : listeners) {
            try {
                listener.onStateChanged(newState, message);
            } catch (Exception ignored) {
            }
        }
    }

    private void notifySent(String json, boolean success) {
        for (VpsMessageListener listener : listeners) {
            try {
                listener.onMessageSent(json, success);
            } catch (Exception ignored) {
            }
        }
    }

    private void runOnFxThread(Runnable action) {
        try {
            if (Platform.isFxApplicationThread()) {
                action.run();
            } else {
                Platform.runLater(action);
            }
        } catch (IllegalStateException e) {
            // Trường hợp chạy dưới Unit Test không có JavaFX Runtime
            action.run();
        }
    }

    // =========================================================================
    // CÁC HÀM GỬI CHUỖI JSON LÊN VPS KHI PHỤ HUYNH THAO TÁC TRÊN GIAO DIỆN
    // =========================================================================

    /**
     * Hàm cơ bản gửi một chuỗi JSON tùy ý lên VPS qua hàng đợi ngầm.
     * Hàm này trả về ngay lập tức, không gây lag/đơ giao diện phụ huynh.
     *
     * @param jsonString chuỗi JSON cần gửi
     */
    public void sendJson(String jsonString) {
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return;
        }

        String cleanJson = jsonString.trim();
        if (!running.get() || currentConnectionState != ConnectionState.AUTHENTICATED) {
            // Từ chối ngay để lệnh tạo khi offline không bị gửi bất ngờ về sau.
            notifySent(cleanJson, false);
            return;
        }
        sendQueue.offer(cleanJson);
    }

    /** Yêu cầu chỉ đọc trạng thái DNS Forwarder; không thay đổi cấu hình máy chủ. */
    public void requestServerStatus() {
        sendJson(JsonUtil.builder().put("action", "GET_STATUS").build());
    }

    /** Yêu cầu DNS Forwarder nạp lại file hosts đã cấu hình sẵn trên chính máy chủ. */
    public void reloadExternalBlocklist() {
        sendJson(JsonUtil.builder().put("action", "RELOAD_EXTERNAL_BLOCKLIST").build());
    }

    /**
     * Gửi lệnh Bật/Tắt chế độ bảo vệ toàn hệ thống theo chuẩn SET_STATUS của VPS daemon.
     */
    public void sendProtectionToggle(boolean active) {
        String json = JsonUtil.builder()
                .put("action", "SET_STATUS")
                .put("enabled", active)
                .build();
        sendJson(json);
    }

    /**
     * Gửi lệnh Khóa mạng khẩn cấp (Panic Pause) tất cả thiết bị.
     */
    public void sendEmergencyPause(boolean pause) {
        String json = JsonUtil.builder()
                .put("action", "EMERGENCY_PAUSE")
                .put("paused", pause)
                .build();
        sendJson(json);
    }

    /**
     * Gửi lệnh Cắt mạng hoặc Khôi phục mạng cho một thiết bị con cụ thể.
     */
    public void sendDeviceBlock(String deviceId, String deviceName, String ip, String mac, boolean blocked) {
        String json = JsonUtil.builder()
                .put("action", "DEVICE_BLOCK")
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("ip", ip)
                .put("mac", mac)
                .put("blocked", blocked)
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi thao tác Cập nhật danh sách đen (Blacklist domain).
     * Chuẩn hóa theo đúng giao thức dns_forwarder.cpp trên VPS:
     * - Thêm domain: {"action":"ADD_BLACKLIST", "domain":"..."}
     * - Xóa domain: {"action":"REMOVE_BLACKLIST", "domain":"..."}
     *
     * @param domain tên miền (VD: tiktok.com)
     * @param operation "ADD" hoặc "REMOVE"
     */
    public void sendBlacklistDomain(String domain, String operation) {
        String action = "REMOVE".equalsIgnoreCase(operation) ? "REMOVE_BLACKLIST" : "ADD_BLACKLIST";
        String json = JsonUtil.builder()
                .put("action", action)
                .put("domain", domain)
                .build();
        sendJson(json);
    }

    /**
     * Gửi thao tác Cập nhật danh sách trắng (Whitelist domain).
     *
     * @param domain tên miền (VD: hocmai.vn)
     * @param operation "ADD" hoặc "REMOVE"
     */
    public void sendWhitelistDomain(String domain, String operation) {
        String action = "REMOVE".equalsIgnoreCase(operation) ? "REMOVE_WHITELIST" : "ADD_WHITELIST";
        String json = JsonUtil.builder()
                .put("action", action)
                .put("domain", domain)
                .build();
        sendJson(json);
    }

    /**
     * Gửi toàn bộ trạng thái hệ thống và danh sách lọc từ SQLite lên VPS (SYNC_RULES)
     */
    public void sendSyncRules(boolean filterEnabled, boolean emergencyPause, List<String> blacklist, List<String> whitelist, List<String> blockedIps) {
        StringBuilder bl = new StringBuilder("[");
        if (blacklist != null) {
            for (int i = 0; i < blacklist.size(); i++) {
                if (i > 0) bl.append(",");
                bl.append("\"").append(JsonUtil.escape(blacklist.get(i))).append("\"");
            }
        }
        bl.append("]");

        StringBuilder wl = new StringBuilder("[");
        if (whitelist != null) {
            for (int i = 0; i < whitelist.size(); i++) {
                if (i > 0) wl.append(",");
                wl.append("\"").append(JsonUtil.escape(whitelist.get(i))).append("\"");
            }
        }
        wl.append("]");

        StringBuilder ips = new StringBuilder("[");
        if (blockedIps != null) {
            for (int i = 0; i < blockedIps.size(); i++) {
                if (i > 0) ips.append(",");
                ips.append("\"").append(JsonUtil.escape(blockedIps.get(i))).append("\"");
            }
        }
        ips.append("]");

        String json = "{\"action\":\"SYNC_RULES\","
                + "\"filter_enabled\":" + filterEnabled + ","
                + "\"emergency_pause\":" + emergencyPause + ","
                + "\"blacklist\":" + bl.toString() + ","
                + "\"whitelist\":" + wl.toString() + ","
                + "\"blocked_ips\":" + ips.toString() + "}";
        sendJson(json);
    }

    /**
     * Gửi thao tác Bật/Tắt chặn danh mục nội dung nhạy cảm.
     */
    public void sendCategoryRuleUpdate(String ruleId, String ruleName, boolean blocked) {
        String json = JsonUtil.builder()
                .put("action", "CATEGORY_RULE_UPDATE")
                .put("ruleId", ruleId)
                .put("ruleName", ruleName)
                .put("blocked", blocked)
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi cấu hình hạn mức thời gian dùng máy (Daily Limits).
     */
    public void sendTimeLimits(double weekdayHours, double weekendHours) {
        String json = JsonUtil.builder()
                .put("action", "TIME_LIMIT_UPDATE")
                .put("weekdayHours", weekdayHours)
                .put("weekendHours", weekendHours)
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi cấu hình giờ giới nghiêm ban đêm (Bedtime Curfew).
     */
    public void sendCurfew(boolean enabled, String startTime, String endTime) {
        String json = JsonUtil.builder()
                .put("action", "CURFEW_UPDATE")
                .put("enabled", enabled)
                .put("startTime", startTime)
                .put("endTime", endTime)
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi thông tin thêm thiết bị mới trong gia đình lên VPS.
     */
    public void sendAddDevice(Device device) {
        String json = JsonUtil.builder()
                .put("action", "ADD_DEVICE")
                .put("deviceId", device.getId())
                .put("name", device.getName())
                .put("type", device.getType())
                .put("ip", device.getIpAddress())
                .put("mac", device.getMacAddress())
                .put("blocked", device.isBlocked())
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi yêu cầu lên VPS để tự động sinh cặp khóa WireGuard, cấp IP ảo và tạo mã QR.
     *
     * @param deviceName Tên thiết bị (VD: iPhone Bé Minh)
     * @param deviceType Loại thiết bị (VD: Điện thoại, Laptop...)
     */
    public void sendCreateWireGuardPeer(String deviceName, String deviceType) {
        String json = JsonUtil.builder()
                .put("action", "CREATE_WIREGUARD_PEER")
                .put("deviceName", deviceName != null ? deviceName.trim() : "ThietBiCon")
                .put("deviceType", deviceType != null ? deviceType.trim() : "Điện thoại")
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi cập nhật chính sách chặn/hạn mức thời gian sử dụng của 1 ứng dụng di động lên VPS.
     *
     * @param clientIp Địa chỉ IP WireGuard của máy con (VD: 10.0.0.2)
     * @param appId Mã ứng dụng (YOUTUBE, FACEBOOK, TIKTOK, INSTAGRAM, MLBB)
     * @param timeLimitMinutes Hạn mức sử dụng hàng ngày theo phút (-1: không giới hạn)
     * @param blocked Có bị phụ huynh chặn hoàn toàn hay không
     */
    public void sendAppPolicyUpdate(String clientIp, String appId, int timeLimitMinutes, boolean blocked) {
        String json = JsonUtil.builder()
                .put("action", "SET_APP_POLICY")
                .put("client_ip", clientIp != null ? clientIp : "10.0.0.2")
                .put("app_id", appId)
                .put("time_limit_minutes", timeLimitMinutes)
                .put("blocked", blocked)
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    /**
     * Gửi yêu cầu đặt lại bộ đếm thời gian sử dụng hôm nay cho ứng dụng (hoặc toàn bộ) trên máy con.
     */
    public void sendResetAppUsage(String clientIp, String appId) {
        String json = JsonUtil.builder()
                .put("action", "RESET_APP_USAGE")
                .put("client_ip", clientIp != null ? clientIp : "10.0.0.2")
                .put("app_id", appId != null ? appId : "")
                .put("sender", "PARENT")
                .put("timestamp", LocalDateTime.now().format(timeFormatter))
                .build();
        sendJson(json);
    }

    // =========================================================================
    // GETTERS & LISTENERS
    // =========================================================================

    public boolean isConnected() {
        return socket != null && !socket.isClosed() && socket.isConnected();
    }

    public ConnectionState getConnectionState() {
        return currentConnectionState;
    }

    public boolean isAuthenticated() {
        return currentConnectionState == ConnectionState.AUTHENTICATED;
    }

    public ReadOnlyObjectProperty<ConnectionState> connectionStateProperty() {
        return connectionState;
    }

    public String getStatusMessage() {
        return statusMessage.get();
    }

    public ReadOnlyStringProperty statusMessageProperty() {
        return statusMessage;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public void addListener(VpsMessageListener listener) {
        listeners.add(listener);
    }

    public void removeListener(VpsMessageListener listener) {
        listeners.remove(listener);
    }
}
