package com.detai10.server;

import com.detai10.core.db.DatabaseHelper;
import com.detai10.server.worker.UdpServerWorker;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CountDownLatch;

/**
 * Chế độ chạy Server không giao diện (Headless CLI) cho máy chủ không có màn hình.
 * Không import thư viện giao diện AWT/Swing.
 */
final class HeadlessServer {

    private static final String BIND_HOST = "0.0.0.0";
    private static final String STORAGE_DIR = "server_storage";
    private static final DateTimeFormatter LOG_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private HeadlessServer() {
    }

    /**
     * Khởi chạy Server và chặn luồng hiện tại cho tới khi tiến trình nhận SIGTERM/SIGINT.
     *
     * @return mã thoát khác 0 nếu không khởi động được.
     */
    static int run(ServerOptions options) {
        File storageDir = new File(STORAGE_DIR);
        UdpServerWorker worker;
        try {
            Files.createDirectories(storageDir.toPath());
            worker = new UdpServerWorker(
                    InetAddress.getByName(BIND_HOST),
                    options.getPort(),
                    options.getCipherKey(),
                    storageDir,
                    DatabaseHelper.getInstance(),
                    HeadlessServer::log,
                    null);
            worker.start();
        } catch (IOException e) {
            System.err.println("[ERROR] Khong the khoi dong Server headless tren " + BIND_HOST + ":"
                    + options.getPort() + " - " + e);
            return 1;
        }

        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log("[INFO] Nhan tin hieu dung (SIGTERM/SIGINT), dang dong socket va thread pool...");
            worker.stop();
            stopped.countDown();
        }, "UdpServerShutdownHook"));

        log("[INFO] Che do headless: lang nghe UDP tren " + BIND_HOST + ":" + worker.getLocalPort());
        log("[INFO] Thu muc luu tru: " + storageDir.getAbsolutePath());

        try {
            stopped.await();
        } catch (InterruptedException e) {
            worker.stop();
            Thread.currentThread().interrupt();
        }
        return 0;
    }

    /** Ép stdout/stderr dùng UTF-8 để log tiếng Việt không bị lỗi khi chạy với locale POSIX. */
    static void useUtf8Console() {
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
    }

    private static void log(String message) {
        System.out.println(LocalDateTime.now().format(LOG_TIME) + " " + message);
    }
}
