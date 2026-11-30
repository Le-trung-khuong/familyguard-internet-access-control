package org.example.desktopver1;

import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.example.desktopver1.controller.MainController;
import org.example.desktopver1.network.VpsClientService;

import java.net.URL;

/**
 * FamilyGuard - Ứng dụng Quản lý & Giám sát Truy cập Internet dành cho Cha Mẹ
 * Điểm khởi chạy chính của ứng dụng Desktop JavaFX.
 */
public class ParentalControlApp extends Application {

    private static final int DEFAULT_WIDTH = 1180;
    private static final int DEFAULT_HEIGHT = 740;
    private static final int MIN_WIDTH = 980;
    private static final int MIN_HEIGHT = 620;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage primaryStage) {
        // Áp dụng theme hiện đại AtlantaFX PrimerLight
        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());

        // Khởi tạo Controller trước để đăng ký listener, tránh bỏ lỡ AUTH/GET_STATUS.
        MainController mainController = new MainController();

        // Bản UI này mặc định LOCAL/OFFLINE và chỉ cho phép loopback để kiểm thử.
        // Chặn rõ 10.0.0.1 vì đây là WireGuard endpoint của AWS PRODUCTION; không
        // được bật kết nối Production trong quá trình phát triển hoặc kiểm thử UI.
        boolean connectionRequested = Boolean.parseBoolean(
                System.getenv().getOrDefault("FAMILYGUARD_ENABLE_VPS_CONNECTION", "false").trim()
        );
        String requestedHost = System.getenv().getOrDefault("FAMILYGUARD_VPS_HOST", "10.0.0.1").trim();
        boolean loopbackOnly = "127.0.0.1".equals(requestedHost);

        if (connectionRequested && loopbackOnly) {
            VpsClientService.getInstance().start();
        } else if (connectionRequested) {
            System.err.println("[FamilyGuard] BLOCKED: this UI build only permits VPS loopback 127.0.0.1. "
                    + "AWS Production endpoint is not allowed.");
        } else {
            System.out.println("[FamilyGuard] LOCAL MODE: VPS connection disabled. "
                    + "No remote endpoint will be contacted.");
        }

        // Tạo Scene chính
        Scene scene = new Scene(mainController.getRoot(), DEFAULT_WIDTH, DEFAULT_HEIGHT);

        // Nạp stylesheet tùy chỉnh
        URL cssResource = getClass().getResource("/styles/style.css");
        if (cssResource != null) {
            scene.getStylesheets().add(cssResource.toExternalForm());
        }

        // Cấu hình cửa sổ Stage
        primaryStage.setTitle("FamilyGuard - Hệ Thống Quản Lý Truy Cập Internet Trẻ Em Dành Cho Cha Mẹ");
        primaryStage.setScene(scene);
        primaryStage.setMinWidth(MIN_WIDTH);
        primaryStage.setMinHeight(MIN_HEIGHT);
        primaryStage.centerOnScreen();

        // Đảm bảo ngắt các luồng ngầm an toàn khi đóng cửa sổ
        primaryStage.setOnCloseRequest(e -> {
            VpsClientService.getInstance().stop();
            Platform.exit();
            System.exit(0);
        });

        primaryStage.show();
    }
}