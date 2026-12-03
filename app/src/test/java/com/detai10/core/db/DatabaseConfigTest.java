package com.detai10.core.db;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kiểm thử thứ tự ưu tiên đọc cấu hình CSDL: biến môi trường, tệp ngoài, classpath. */
class DatabaseConfigTest {

    @TempDir
    File externalDir;

    @TempDir
    File classpathDir;

    private static void writeConfig(File dir, String content) throws IOException {
        Files.writeString(new File(dir, "database.properties").toPath(), content);
    }

    private DatabaseHelper.DbConfig resolve(Map<String, String> env) throws IOException {
        try (URLClassLoader loader = new URLClassLoader(new URL[]{classpathDir.toURI().toURL()}, null)) {
            return DatabaseHelper.resolveConfig(env, List.of(externalDir), loader);
        }
    }

    @Test
    @DisplayName("Biến môi trường được ưu tiên cao nhất")
    void testEnvironmentFirst() throws IOException {
        writeConfig(externalDir, "db.host=external");
        writeConfig(classpathDir, "db.host=classpath");

        DatabaseHelper.DbConfig config = resolve(
                Map.of("DB_URL", "jdbc:h2:mem:envdb", "DB_USER", "u", "DB_PASSWORD", "p"));

        assertEquals("jdbc:h2:mem:envdb", config.url);
        assertEquals("u", config.user);
        assertEquals("p", config.password);
    }

    @Test
    @DisplayName("Tệp ngoài ưu tiên hơn classpath, DB_PASSWORD ghi đè mật khẩu trong tệp")
    void testExternalFileSecond() throws IOException {
        writeConfig(externalDir, "db.host=external\ndb.port=3307\ndb.name=x\ndb.user=app\ndb.password=file");
        writeConfig(classpathDir, "db.host=classpath");

        DatabaseHelper.DbConfig config = resolve(Map.of("DB_PASSWORD", "secret"));

        assertTrue(config.url.startsWith("jdbc:mysql://external:3307/x?"), config.url);
        assertEquals("app", config.user);
        assertEquals("secret", config.password);
    }

    @Test
    @DisplayName("Tệp chỉ khai báo db.url thì dùng nguyên chuỗi URL")
    void testUrlOnlyFile() throws IOException {
        writeConfig(externalDir, "db.url=jdbc:h2:mem:fromfile");

        assertEquals("jdbc:h2:mem:fromfile", resolve(Map.of()).url);
    }

    @Test
    @DisplayName("Không có tệp ngoài thì đọc classpath; không có gì thì trả về null (H2)")
    void testClasspathThenNone() throws IOException {
        assertNull(resolve(Map.of()));

        writeConfig(classpathDir, "db.host=classpath");
        assertTrue(resolve(Map.of()).url.startsWith("jdbc:mysql://classpath:3306/detai10_db?"));
    }

    @Test
    @DisplayName("Mật khẩu trong JDBC URL bị che khi ghi log")
    void testRedactUrl() {
        assertEquals("jdbc:mysql://h/db?user=a&password=***&x=1",
                DatabaseHelper.redactUrl("jdbc:mysql://h/db?user=a&password=s3cret&x=1"));
        assertEquals("jdbc:mysql://a:***@h/db", DatabaseHelper.redactUrl("jdbc:mysql://a:s3cret@h/db"));
    }
}
