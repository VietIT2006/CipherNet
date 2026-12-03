package com.detai10.server;

import com.detai10.core.protocol.UdpProtocol;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử tích hợp: chạy {@link ServerApp} với {@code --headless} trong một JVM riêng,
 * giao tiếp UDP thật, rồi dừng tiến trình để kiểm tra ShutdownHook.
 */
class HeadlessServerTest {

    @TempDir
    File workDir;

    @Test
    @Timeout(60)
    @DisplayName("Headless: PING/DATA hoạt động, tạo server_storage, không nạp Swing, đóng an toàn")
    void testHeadlessServerEndToEnd() throws Exception {
        int port;
        try (DatagramSocket probe = new DatagramSocket(0)) {
            port = probe.getLocalPort();
        }
        File log = new File(workDir, "server.log");
        ProcessBuilder builder = new ProcessBuilder(
                new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-verbose:class",
                "-cp", System.getProperty("java.class.path"),
                ServerApp.class.getName(),
                "--headless", "--port", String.valueOf(port), "--key", "KEYSECRET");
        builder.directory(workDir).redirectErrorStream(true).redirectOutput(log);
        builder.environment().keySet().removeIf(name -> name.startsWith("DB_"));

        Process server = builder.start();
        try (DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(500);
            assertTrue(UdpProtocol.PONG.equals(pingUntilReady(client, port)));
            assertTrue(new File(workDir, "server_storage").isDirectory());

            client.setSoTimeout(5000);
            String response = exchange(client, port, "DATA|TEXT|headless.txt|HELLO");
            assertTrue(response.startsWith("RESULT"), response);
            assertTrue(new File(workDir, "server_storage/headless.txt").isFile());

            assertTrue(exchange(client, port, "garbage").startsWith("ERROR"));
        } finally {
            server.destroy();
            if (!server.waitFor(10, TimeUnit.SECONDS)) {
                server.destroyForcibly();
            }
        }

        String output = Files.readString(log.toPath(), StandardCharsets.UTF_8);
        for (String tag : new String[]{"[PING]", "[DATA]", "[FILE]", "[DB]", "[SUCCESS]", "[WARN]"}) {
            assertTrue(output.contains(tag), "Thieu log " + tag);
        }
        assertFalse(output.contains(" javax.swing."), "Che do headless khong duoc nap lop Swing");
        assertFalse(output.contains(" java.awt."), "Che do headless khong duoc nap lop AWT");
        // Trên Windows, Process.destroy() kết thúc cưỡng bức nên ShutdownHook không chạy.
        if (!System.getProperty("os.name").startsWith("Windows")) {
            assertTrue(output.contains("Server UDP Worker da dung"), "ShutdownHook phai dong server");
        }
    }

    private static String pingUntilReady(DatagramSocket client, int port) throws IOException {
        for (int attempt = 0; attempt < 40; attempt++) {
            try {
                return exchange(client, port, "PING");
            } catch (SocketTimeoutException ignored) {
                // Server chưa sẵn sàng, thử lại.
            }
        }
        throw new AssertionError("Server headless khong phan hoi PING");
    }

    private static String exchange(DatagramSocket client, int port, String message) throws IOException {
        client.send(UdpProtocol.createUdpPacket(message, InetAddress.getByName("127.0.0.1"), port));
        byte[] buffer = new byte[UdpProtocol.BUFFER_SIZE];
        DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
        client.receive(reply);
        return new String(reply.getData(), 0, reply.getLength(), StandardCharsets.UTF_8).trim();
    }
}
