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

    @Test
    public void testConvertServicePollingMagicHeaderAndErrors() throws Exception {
        final String secret = "conv-secret-2026";
        final byte[] validPdf = "%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.UTF_8);
        final byte[] invalidPdf = "NOT-A-PDF-HTML-ERROR".getBytes(StandardCharsets.UTF_8);
        final java.util.concurrent.atomic.AtomicInteger callCount = new java.util.concurrent.atomic.AtomicInteger(0);

        Assert.assertTrue(OnlyOfficeService.prefersOnlyOfficePdf("report.doc"));
        Assert.assertTrue(OnlyOfficeService.prefersOnlyOfficePdf("sheet.xls"));
        Assert.assertTrue(OnlyOfficeService.prefersOnlyOfficePdf("deck.ppt"));
        Assert.assertTrue(OnlyOfficeService.prefersOnlyOfficePdf("notes.rtf"));
        Assert.assertFalse(OnlyOfficeService.prefersOnlyOfficePdf("modern.docx"));
        Assert.assertTrue(OnlyOfficeService.supportsOnlyOfficePdf("modern.docx"));
        Assert.assertFalse(OnlyOfficeService.supportsOnlyOfficePdf("photo.png"));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final String[] mode = { "POLL_OK" };
        final String[] baseRef = new String[1];

        server.createContext("/ConvertService.ashx", exchange -> {
            Assert.assertEquals("application/json", exchange.getRequestHeaders().getFirst("Accept"));
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            Assert.assertNotNull(auth);
            Assert.assertTrue(auth.startsWith("Bearer "));
            JsonObject claims = OnlyOfficeJwtUtil.verifyJwt(auth.substring(7).trim(), secret);
            Assert.assertEquals("pdf", claims.getString("outputtype"));

            String resp;
            if ("POLL_OK".equals(mode[0])) {
                int n = callCount.incrementAndGet();
                if (n == 1) {
                    resp = "{\"endConvert\":false,\"percent\":50}";
                } else {
                    resp = "{\"endConvert\":true,\"percent\":100,\"fileUrl\":\"" + baseRef[0] + "/cache/output.pdf\"}";
                }
            } else if ("BAD_MAGIC".equals(mode[0])) {
                resp = "{\"endConvert\":true,\"percent\":100,\"fileUrl\":\"" + baseRef[0] + "/cache/notpdf.bin\"}";
            } else {
                resp = "{\"error\":-5}";
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.createContext("/cache/output.pdf", exchange -> {
            exchange.sendResponseHeaders(200, validPdf.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(validPdf);
            }
        });
        server.createContext("/cache/notpdf.bin", exchange -> {
            exchange.sendResponseHeaders(200, invalidPdf.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(invalidPdf);
            }
        });

        server.start();
        try {
            baseRef[0] = "http://127.0.0.1:" + server.getAddress().getPort();
            ConfigUtil.OnlyOfficeConfig cfg = new ConfigUtil.OnlyOfficeConfig(
                    true, baseRef[0], baseRef[0], "", secret, false);

            // 1. Poll once (endConvert=false) then succeed & verify %PDF- bytes
            Path outOk = Files.createTempFile("oo-conv-ok-", ".pdf");
            try {
                boolean ok = OnlyOfficeService.convertViaEndpoint(
                        baseRef[0], "http://localhost:8080/api/onlyoffice/download/f1?token=t",
                        "doc", "QRS827.doc", "conv-f1-1", cfg, outOk, 10_000L, 100L);
                Assert.assertTrue(ok);
                Assert.assertEquals(2, callCount.get());
                Assert.assertArrayEquals(validPdf, Files.readAllBytes(outOk));
            } finally {
                Files.deleteIfExists(outOk);
            }

            // 2. Non-PDF response payload rejected and temp file deleted
            mode[0] = "BAD_MAGIC";
            Path outBad = Files.createTempFile("oo-conv-bad-", ".pdf");
            try {
                boolean ok = OnlyOfficeService.convertViaEndpoint(
                        baseRef[0], "http://localhost:8080/api/onlyoffice/download/f2?token=t",
                        "doc", "broken.doc", "conv-f2-1", cfg, outBad, 10_000L, 100L);
                Assert.assertFalse(ok);
                Assert.assertFalse(Files.exists(outBad));
            } finally {
                Files.deleteIfExists(outBad);
            }

            // 3. Password-protected error (-5) fails cleanly without throwing
            mode[0] = "ERROR_PWD";
            Path outErr = Files.createTempFile("oo-conv-err-", ".pdf");
            try {
                boolean ok = OnlyOfficeService.convertViaEndpoint(
                        baseRef[0], "http://localhost:8080/api/onlyoffice/download/f3?token=t",
                        "doc", "locked.doc", "conv-f3-1", cfg, outErr, 10_000L, 100L);
                Assert.assertFalse(ok);
            } finally {
                Files.deleteIfExists(outErr);
            }

            // 4. Oversized (> 100 MB) file rejected before contacting OnlyOffice
            com.sismics.docs.core.model.jpa.File huge = new com.sismics.docs.core.model.jpa.File();
            huge.setId("f-huge");
            huge.setDocumentId("d-1");
            huge.setUserId("admin");
            huge.setName("huge.doc");
            huge.setSize(OnlyOfficeService.MAX_PDF_CONVERSION_BYTES + 1L);
            Path outHuge = Files.createTempFile("oo-conv-huge-", ".pdf");
            try {
                Assert.assertFalse(OnlyOfficeService.convertFileToPdf(huge, cfg, "http://localhost:8080", outHuge));
            } finally {
                Files.deleteIfExists(outHuge);
            }
        } finally {
            server.stop(0);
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
