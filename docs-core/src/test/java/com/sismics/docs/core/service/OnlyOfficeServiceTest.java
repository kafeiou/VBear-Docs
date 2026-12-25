package com.sismics.docs.core.service;

import com.sismics.docs.core.util.ConfigUtil;
import com.sismics.docs.core.util.OnlyOfficeJwtUtil;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;
import org.junit.Assert;
import org.junit.Test;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;

/**
 * Unit tests for {@link OnlyOfficeService}: live self-signed HTTPS connectivity,
 * HS256 JWT validation, Public->Internal URL rewriting, and SSRF origin whitelisting.
 */
public class OnlyOfficeServiceTest {

    @Test
    public void testSelfSignedHttpsConnectionAndJwtCheckAndDownload() throws Exception {
        final String expectedSecret = "test-onlyoffice-jwt-secret-2026";
        final byte[] sampleBytes = "UPDATED-DOCX-CONTENT-BYTES".getBytes(StandardCharsets.UTF_8);

        SSLContext serverSsl = createSelfSignedSslContext();
        HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpsServer.setHttpsConfigurator(new HttpsConfigurator(serverSsl));

        httpsServer.createContext("/healthcheck", exchange -> {
            byte[] ok = "true".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });

        httpsServer.createContext("/coauthoring/CommandService.ashx", exchange -> {
            String body;
            try (InputStream is = exchange.getRequestBody()) {
                body = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            String token = null;
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                token = auth.substring(7).trim();
            }
            if (token == null) {
                try (JsonReader r = Json.createReader(new StringReader(body))) {
                    token = r.readObject().getString("token", null);
                } catch (Exception ignored) {
                }
            }
            String respJson;
            try {
                JsonObject verified = OnlyOfficeJwtUtil.verifyJwt(token, expectedSecret);
                Assert.assertEquals("version", verified.getString("c"));
                respJson = Json.createObjectBuilder()
                        .add("error", 0)
                        .add("version", "8.3.0.99")
                        .build().toString();
            } catch (SecurityException e) {
                respJson = Json.createObjectBuilder().add("error", 6).build().toString();
            }
            byte[] out = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });

        httpsServer.createContext("/cache/files/edited.docx", exchange -> {
            exchange.sendResponseHeaders(200, sampleBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(sampleBytes);
            }
        });

        httpsServer.start();
        try {
            int port = httpsServer.getAddress().getPort();
            String baseUrl = "https://127.0.0.1:" + port;

            // 1. Self-signed HTTPS must FAIL when trustSelfSigned=false
            OnlyOfficeService.TestResult untrusted = OnlyOfficeService.testConnection(
                    baseUrl, "", expectedSecret, false);
            Assert.assertFalse("Expected untrusted self-signed cert to fail", untrusted.isOk());
            Assert.assertTrue("Expected SSL hint, got: " + untrusted.getError(),
                    untrusted.getError().toLowerCase().contains("ssl"));

            // 2. Wrong JWT secret must FAIL with error 6 message
            OnlyOfficeService.TestResult badJwt = OnlyOfficeService.testConnection(
                    baseUrl, "", "wrong-secret", true);
            Assert.assertFalse("Expected wrong JWT secret to fail", badJwt.isOk());
            Assert.assertTrue("Expected JWT mismatch message, got: " + badJwt.getError(),
                    badJwt.getError().toLowerCase().contains("jwt"));

            // 3. Valid self-signed HTTPS + correct JWT secret must PASS and report version
            OnlyOfficeService.TestResult ok = OnlyOfficeService.testConnection(
                    baseUrl, "", expectedSecret, true);
            Assert.assertTrue("Expected self-signed HTTPS test to pass, error=" + ok.getError(), ok.isOk());
            Assert.assertEquals("8.3.0.99", ok.getVersion());

            // 4. Streaming download with Public -> Internal rewrite
            ConfigUtil.OnlyOfficeConfig cfg = new ConfigUtil.OnlyOfficeConfig(
                    true, "https://docs.example.com/onlyoffice", baseUrl, "", expectedSecret, true);
            String rewritten = OnlyOfficeService.resolveAndValidateDownloadUrl(
                    "https://docs.example.com/onlyoffice/cache/files/edited.docx", cfg);
            Assert.assertEquals(baseUrl + "/cache/files/edited.docx", rewritten);

            Path tmp = Files.createTempFile("vbear-oo-test-", ".docx");
            try {
                long downloaded = OnlyOfficeService.downloadEditedFile(
                        "https://docs.example.com/onlyoffice/cache/files/edited.docx", cfg, tmp);
                Assert.assertEquals(sampleBytes.length, downloaded);
                Assert.assertArrayEquals(sampleBytes, Files.readAllBytes(tmp));
            } finally {
                Files.deleteIfExists(tmp);
            }

            // 5. SSRF attempt to unrelated host must be BLOCKED
            try {
                OnlyOfficeService.resolveAndValidateDownloadUrl("http://169.254.169.254/latest/meta-data", cfg);
                Assert.fail("Expected SecurityException for SSRF host");
            } catch (SecurityException expected) {
                // ok
            }
            try {
                OnlyOfficeService.resolveAndValidateDownloadUrl("https://evil.example.com/file.docx", cfg);
                Assert.fail("Expected SecurityException for foreign host");
            } catch (SecurityException expected) {
                // ok
            }
        } finally {
            httpsServer.stop(0);
        }
    }

    @Test
    public void testHttpInternalServerWorks() throws Exception {
        HttpServer httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        httpServer.createContext("/healthcheck", exchange -> {
            byte[] ok = "true".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        httpServer.createContext("/coauthoring/CommandService.ashx", exchange -> {
            byte[] out = "{\"error\":0,\"version\":\"8.2.0\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        httpServer.start();
        try {
            String internalUrl = "http://127.0.0.1:" + httpServer.getAddress().getPort();
            OnlyOfficeService.TestResult ok = OnlyOfficeService.testConnection(
                    "https://docs.example.com/onlyoffice", internalUrl, "my-secret", false);
            Assert.assertTrue(ok.isOk());
            Assert.assertEquals("8.2.0", ok.getVersion());
        } finally {
            httpServer.stop(0);
        }
    }

    private static SSLContext createSelfSignedSslContext() throws Exception {
        // Generate an ephemeral self-signed PKCS12 keystore via JDK keytool for authentic TLS testing
        Path ksPath = Files.createTempFile("vbear-selfsigned-", ".p12");
        Files.deleteIfExists(ksPath);
        try {
            String javaHome = System.getProperty("java.home");
            String keytoolBin = Path.of(javaHome, "bin",
                    System.getProperty("os.name", "").toLowerCase().contains("win") ? "keytool.exe" : "keytool")
                    .toString();
            Process p = new ProcessBuilder(
                    keytoolBin, "-genkeypair",
                    "-alias", "onlyoffice-test",
                    "-keyalg", "RSA",
                    "-keysize", "2048",
                    "-validity", "1",
                    "-dname", "CN=127.0.0.1",
                    "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
                    "-storetype", "PKCS12",
                    "-keystore", ksPath.toString(),
                    "-storepass", "changeit",
                    "-keypass", "changeit"
            ).redirectErrorStream(true).start();
            int exit = p.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("keytool failed with exit code " + exit);
            }
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream is = Files.newInputStream(ksPath)) {
                ks.load(is, "changeit".toCharArray());
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, "changeit".toCharArray());
            SSLContext ssl = SSLContext.getInstance("TLS");
            ssl.init(kmf.getKeyManagers(), null, new SecureRandom());
            return ssl;
        } finally {
            Files.deleteIfExists(ksPath);
        }
    }
}
