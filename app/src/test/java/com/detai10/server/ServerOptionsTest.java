package com.detai10.server;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử phân tích tham số khởi chạy Server (chế độ --headless). */
class ServerOptionsTest {

    private static ServerOptions parse(Map<String, String> env, String... args) {
        return ServerOptions.parse(args, env);
    }

    @Test
    @DisplayName("Không có --headless thì chạy giao diện và bỏ qua tham số khác")
    void testGuiModeByDefault() {
        assertFalse(parse(Map.of()).isHeadless());
        assertFalse(parse(Map.of("SERVER_PORT", "abc"), "--port", "x", "--la").isHeadless());
    }

    @Test
    @DisplayName("--headless không kèm gì dùng mặc định 9876 / KEYSECRET")
    void testHeadlessDefaults() {
        ServerOptions options = parse(Map.of(), "--headless");
        assertTrue(options.isHeadless());
        assertEquals(9876, options.getPort());
        assertEquals("KEYSECRET", options.getCipherKey());
    }

    @Test
    @DisplayName("Đọc --port và --key, không phụ thuộc thứ tự, khóa được chuẩn hóa")
    void testCommandLineValues() {
        ServerOptions options = parse(Map.of(), "--port", "5000", "--headless", "--key", "my-key1");
        assertTrue(options.isHeadless());
        assertEquals(5000, options.getPort());
        assertEquals("MYKEY", options.getCipherKey());
    }

    @Test
    @DisplayName("Fallback biến môi trường SERVER_PORT và VIGENERE_KEY")
    void testEnvironmentFallback() {
        ServerOptions options = parse(Map.of("SERVER_PORT", "6000", "VIGENERE_KEY", "envkey"), "--headless");
        assertEquals(6000, options.getPort());
        assertEquals("ENVKEY", options.getCipherKey());
    }

    @Test
    @DisplayName("Tham số dòng lệnh ưu tiên hơn biến môi trường")
    void testCommandLineOverridesEnvironment() {
        ServerOptions options = parse(Map.of("SERVER_PORT", "6000", "VIGENERE_KEY", "envkey"),
                "--headless", "--port", "7000", "--key", "cli");
        assertEquals(7000, options.getPort());
        assertEquals("CLI", options.getCipherKey());
    }

    @Test
    @DisplayName("Biến môi trường rỗng được coi như chưa đặt")
    void testBlankEnvironmentIgnored() {
        ServerOptions options = parse(Map.of("SERVER_PORT", " ", "VIGENERE_KEY", ""), "--headless");
        assertEquals(9876, options.getPort());
        assertEquals("KEYSECRET", options.getCipherKey());
    }

    @Test
    @DisplayName("Báo lỗi khi cổng, khóa hoặc tham số không hợp lệ")
    void testInvalidInput() {
        String[][] invalid = {
                {"--headless", "--port", "abc"},
                {"--headless", "--port", "0"},
                {"--headless", "--port", "65536"},
                {"--headless", "--port"},
                {"--headless", "--key"},
                {"--headless", "--key", "--port", "1"},
                {"--headless", "--key", "123"},
                {"--headless", "--prot", "9876"},
        };
        for (String[] args : invalid) {
            assertThrows(IllegalArgumentException.class, () -> ServerOptions.parse(args, Map.of()),
                    String.join(" ", args));
        }
        assertThrows(IllegalArgumentException.class, () -> parse(Map.of("SERVER_PORT", "x"), "--headless"));
    }
}
