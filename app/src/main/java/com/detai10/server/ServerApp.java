package com.detai10.server;

import com.detai10.server.ui.ServerMainFrame;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Điểm khởi chạy chính (Main Entry Point) của ứng dụng Server.
 * <p>
 * Mặc định mở giao diện Swing. Chạy không giao diện:
 * {@code java -jar udp-server.jar --headless [--port 9876] [--key KEYSECRET]}.
 */
public class ServerApp {

    public static void main(String[] args) {
        ServerOptions options;
        try {
            options = ServerOptions.parse(args, System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("[ERROR] " + e.getMessage());
            System.err.println("Cu phap: java -jar udp-server.jar --headless [--port <1-65535>] [--key <KHOA>]");
            System.exit(2);
            return;
        }

        if (options.isHeadless()) {
            // Phải đặt trước khi lớp mạng được nạp để socket gắn đúng vào IPv4 0.0.0.0.
            if (System.getProperty("java.net.preferIPv4Stack") == null) {
                System.setProperty("java.net.preferIPv4Stack", "true");
            }
            System.setProperty("java.awt.headless", "true");
            HeadlessServer.useUtf8Console();
        }

        System.out.println("==================================================");
        System.out.println("  VIGEN UDP SERVER SYSTEM - ĐỀ TÀI 10");
        System.out.println("  Java Version: " + System.getProperty("java.version"));
        System.out.println("==================================================");

        if (options.isHeadless()) {
            int exitCode = HeadlessServer.run(options);
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }

        Gui.launch();
    }

    /** Tách riêng để chế độ headless không nạp bất kỳ lớp Swing/AWT nào. */
    private static final class Gui {
        static void launch() {
            SwingUtilities.invokeLater(() -> {
                try {
                    UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
                } catch (Exception ignored) {
                }
                new ServerMainFrame().setVisible(true);
            });
        }
    }
}
