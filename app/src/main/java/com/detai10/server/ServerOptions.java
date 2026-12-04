package com.detai10.server;

import com.detai10.core.cipher.VigenereCipher;
import com.detai10.core.protocol.UdpProtocol;

import java.util.Map;
import java.util.Objects;

/**
 * Cấu hình khởi chạy Server, phân tích từ tham số dòng lệnh và biến môi trường.
 * <p>
 * Thứ tự ưu tiên: tham số dòng lệnh, sau đó biến môi trường, cuối cùng là giá trị mặc định.
 * Không import thư viện giao diện AWT/Swing (dùng được trên máy chủ không màn hình).
 */
public final class ServerOptions {

    public static final String FLAG_HEADLESS = "--headless";
    public static final String FLAG_PORT = "--port";
    public static final String FLAG_KEY = "--key";
    public static final String ENV_PORT = "SERVER_PORT";
    public static final String ENV_KEY = "VIGENERE_KEY";

    private final boolean headless;
    private final int port;
    private final String cipherKey;

    private ServerOptions(boolean headless, int port, String cipherKey) {
        this.headless = headless;
        this.port = port;
        this.cipherKey = cipherKey;
    }

    /**
     * Phân tích cấu hình khởi chạy.
     * <p>
     * Khi không có {@code --headless}, mọi tham số và biến môi trường khác được bỏ qua
     * (giữ nguyên hành vi mở giao diện Swing như trước).
     *
     * @param args tham số dòng lệnh.
     * @param env  biến môi trường.
     * @return cấu hình đã kiểm tra hợp lệ.
     * @throws IllegalArgumentException nếu tham số lạ, thiếu giá trị, cổng hoặc khóa không hợp lệ.
     */
    public static ServerOptions parse(String[] args, Map<String, String> env) {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(env, "env");

        boolean headless = false;
        for (String arg : args) {
            if (FLAG_HEADLESS.equals(arg)) {
                headless = true;
                break;
            }
        }
        if (!headless) {
            return new ServerOptions(false, UdpProtocol.DEFAULT_PORT, VigenereCipher.DEFAULT_KEY);
        }

        String portText = null;
        String keyText = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case FLAG_HEADLESS:
                    break;
                case FLAG_PORT:
                    portText = requireValue(args, ++i, FLAG_PORT);
                    break;
                case FLAG_KEY:
                    keyText = requireValue(args, ++i, FLAG_KEY);
                    break;
                default:
                    throw new IllegalArgumentException("Tham số không được hỗ trợ: " + args[i]);
            }
        }

        if (portText == null) {
            portText = nonBlankOrNull(env.get(ENV_PORT));
        }
        if (keyText == null) {
            keyText = nonBlankOrNull(env.get(ENV_KEY));
        }

        int port = portText != null ? parsePort(portText) : UdpProtocol.DEFAULT_PORT;
        String key = VigenereCipher.normalizeKey(keyText != null ? keyText : VigenereCipher.DEFAULT_KEY);
        return new ServerOptions(true, port, key);
    }

    private static String requireValue(String[] args, int index, String flag) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException("Thiếu giá trị cho tham số " + flag);
        }
        return args[index];
    }

    private static String nonBlankOrNull(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text.trim());
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Cổng UDP phải là số nguyên từ 1 đến 65535: " + text, e);
        }
        throw new IllegalArgumentException("Cổng UDP phải là số nguyên từ 1 đến 65535: " + text);
    }

    public boolean isHeadless() {
        return headless;
    }

    public int getPort() {
        return port;
    }

    public String getCipherKey() {
        return cipherKey;
    }
}
