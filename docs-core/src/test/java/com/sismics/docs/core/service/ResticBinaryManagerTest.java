package com.sismics.docs.core.service;

import com.sun.net.httpserver.HttpServer;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Unit tests for {@link ResticBinaryManager} (semver ranking, platform asset mapping,
 * SHA256SUMS verification, zip/bz2 decompression, Linux executable permissions, and safe rollback).
 */
public class ResticBinaryManagerTest {

    @Test
    public void testSemverExtractionAndComparison() {
        Assert.assertEquals("0.18.1", ResticBinaryManager.extractSemver("restic 0.18.1 compiled with go1.24.0 on linux/amd64"));
        Assert.assertEquals("0.17.3", ResticBinaryManager.extractSemver("restic v0.17.3"));
        Assert.assertEquals("1.2.10", ResticBinaryManager.extractSemver("1.2.10"));
        Assert.assertEquals("", ResticBinaryManager.extractSemver("unknown binary"));

        Assert.assertTrue(ResticBinaryManager.compareSemver("0.18.1", "0.18.0") > 0);
        Assert.assertTrue(ResticBinaryManager.compareSemver("0.18.0", "0.17.9") > 0);
        Assert.assertTrue(ResticBinaryManager.compareSemver("0.17.3", "0.18.1") < 0);
        Assert.assertEquals(0, ResticBinaryManager.compareSemver("0.18.1", "0.18.1"));
        Assert.assertTrue(ResticBinaryManager.compareSemver("0.18.1", "") > 0);
    }

    @Test
    public void testPlatformAssetMapping() {
        ResticBinaryManager.PlatformAsset win = ResticBinaryManager.resolvePlatformAsset("Windows 11", "amd64", "0.18.1");
        Assert.assertNotNull(win);
        Assert.assertEquals("restic_0.18.1_windows_amd64.zip", win.assetName);
        Assert.assertTrue(win.zipArchive);
        Assert.assertEquals("restic.exe", win.binaryFileName);

        ResticBinaryManager.PlatformAsset lin64 = ResticBinaryManager.resolvePlatformAsset("Linux", "amd64", "0.18.1");
        Assert.assertNotNull(lin64);
        Assert.assertEquals("restic_0.18.1_linux_amd64.bz2", lin64.assetName);
        Assert.assertFalse(lin64.zipArchive);
        Assert.assertEquals("restic", lin64.binaryFileName);

        ResticBinaryManager.PlatformAsset linArm = ResticBinaryManager.resolvePlatformAsset("Linux", "aarch64", "0.18.1");
        Assert.assertNotNull(linArm);
        Assert.assertEquals("restic_0.18.1_linux_arm64.bz2", linArm.assetName);
        Assert.assertFalse(linArm.zipArchive);

        ResticBinaryManager.PlatformAsset macArm = ResticBinaryManager.resolvePlatformAsset("Mac OS X", "arm64", "0.18.1");
        Assert.assertNotNull(macArm);
        Assert.assertEquals("restic_0.18.1_darwin_arm64.bz2", macArm.assetName);

        Assert.assertNull(ResticBinaryManager.resolvePlatformAsset("Linux", "riscv64", "0.18.1"));
        Assert.assertNull(ResticBinaryManager.resolvePlatformAsset("Linux", "amd64", "invalid"));
    }

    @Test
    public void testSha256SumsParsing() {
        String h1 = "a".repeat(64);
        String h2 = "B".repeat(64);
        String sums = h1 + "  restic_0.18.1_windows_amd64.zip\n"
                + h2 + " *./restic_0.18.1_linux_amd64.bz2\n";
        Assert.assertEquals(h1, ResticBinaryManager.parseExpectedSha256(sums, "restic_0.18.1_windows_amd64.zip"));
        Assert.assertEquals(h2.toLowerCase(), ResticBinaryManager.parseExpectedSha256(sums, "restic_0.18.1_linux_amd64.bz2"));
        Assert.assertNull(ResticBinaryManager.parseExpectedSha256(sums, "restic_0.18.1_darwin_arm64.bz2"));
    }

    @Test
    public void testZipAndBz2Extraction() throws Exception {
        Path tmpDir = Files.createTempDirectory("restic-extract-test-");
        try {
            byte[] payload = "FAKE-RESTIC-BINARY-PAYLOAD-12345".getBytes(StandardCharsets.UTF_8);

            // 1. Test ZIP extraction
            Path zipPath = tmpDir.resolve("restic_0.18.1_windows_amd64.zip");
            try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
                zos.putNextEntry(new ZipEntry("restic_0.18.1_windows_amd64.exe"));
                zos.write(payload);
                zos.closeEntry();
            }
            Path outZip = tmpDir.resolve("out-win.exe");
            ResticBinaryManager.extractArchiveBinary(zipPath, true, outZip);
            Assert.assertArrayEquals(payload, Files.readAllBytes(outZip));

            // 2. Test BZ2 extraction (via commons-compress)
            Path bz2Path = tmpDir.resolve("restic_0.18.1_linux_amd64.bz2");
            try (OutputStream fos = Files.newOutputStream(bz2Path);
                 BZip2CompressorOutputStream bzos = new BZip2CompressorOutputStream(fos)) {
                bzos.write(payload);
            }
            Path outBz2 = tmpDir.resolve("out-linux");
            ResticBinaryManager.extractArchiveBinary(bz2Path, false, outBz2);
            Assert.assertArrayEquals(payload, Files.readAllBytes(outBz2));
        } finally {
            deleteQuietly(tmpDir);
        }
    }

    @Test
    public void testFetchLatestReleaseVersionRedirectAndApiFallback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/releases/latest", ex -> {
            ex.getResponseHeaders().add("Location", "https://github.com/restic/restic/releases/tag/v0.18.1");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/releases/broken", ex -> {
            ex.sendResponseHeaders(500, -1);
            ex.close();
        });
        server.createContext("/api/latest", ex -> {
            byte[] body = "{\"tag_name\":\"v0.18.2\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + port;
            // Redirect primary path
            Assert.assertEquals("0.18.1",
                    ResticBinaryManager.fetchLatestReleaseVersion(base + "/releases/latest", base + "/api/latest"));
            // API JSON fallback when redirect page fails
            Assert.assertEquals("0.18.2",
                    ResticBinaryManager.fetchLatestReleaseVersion(base + "/releases/broken", base + "/api/latest"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testUpgradeRejectsTamperedSha256AndPreservesExistingBinary() throws Exception {
        Path tmpDataBin = Files.createTempDirectory("restic-sha-test-");
        String osName = System.getProperty("os.name", "");
        String osArch = System.getProperty("os.arch", "");
        ResticBinaryManager.PlatformAsset asset = ResticBinaryManager.resolvePlatformAsset(osName, osArch, "0.18.9");
        Assert.assertNotNull("Test host platform should be supported", asset);

        Path existingTarget = tmpDataBin.resolve(asset.binaryFileName);
        byte[] originalMarker = "ORIGINAL-EXISTING-BINARY".getBytes(StandardCharsets.UTF_8);
        Files.write(existingTarget, originalMarker);

        byte[] archiveBytes = makeDummyArchive(asset.zipArchive, "TAMPERED-CONTENT".getBytes(StandardCharsets.UTF_8));
        String wrongHash = "0".repeat(64);
        String shaSums = wrongHash + "  " + asset.assetName + "\n";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/latest", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/tag/v0.18.9");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/dl/v0.18.9/SHA256SUMS", ex -> {
            byte[] b = shaSums.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.createContext("/dl/v0.18.9/" + asset.assetName, ex -> {
            ex.sendResponseHeaders(200, archiveBytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(archiveBytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + port;
            try {
                ResticBinaryManager.upgradeToLatest(
                        base + "/latest", null, base + "/dl/", tmpDataBin, osName, osArch, true);
                Assert.fail("Expected SecurityException on tampered SHA-256");
            } catch (SecurityException expected) {
                Assert.assertTrue(expected.getMessage().contains("SHA-256"));
            }
            // Existing binary must remain completely intact
            Assert.assertArrayEquals(originalMarker, Files.readAllBytes(existingTarget));
            // No leftover staging temp files
            long leftovers = Files.list(tmpDataBin).filter(p -> p.getFileName().toString().startsWith(".restic-upgrade-")).count();
            Assert.assertEquals(0L, leftovers);
        } finally {
            server.stop(0);
            deleteQuietly(tmpDataBin);
        }
    }

    @Test
    public void testUpgradeRejectsNonExecutableOrInvalidBinaryAndCleansUp() throws Exception {
        Path tmpDataBin = Files.createTempDirectory("restic-preflight-test-");
        String osName = System.getProperty("os.name", "");
        String osArch = System.getProperty("os.arch", "");
        ResticBinaryManager.PlatformAsset asset = ResticBinaryManager.resolvePlatformAsset(osName, osArch, "0.18.9");
        Assert.assertNotNull(asset);

        Path existingTarget = tmpDataBin.resolve(asset.binaryFileName);
        byte[] originalMarker = "KEEP-ME-INTACT".getBytes(StandardCharsets.UTF_8);
        Files.write(existingTarget, originalMarker);

        byte[] archiveBytes = makeDummyArchive(asset.zipArchive, "NOT-A-REAL-EXECUTABLE".getBytes(StandardCharsets.UTF_8));
        String validHash = sha256Hex(archiveBytes);
        String shaSums = validHash + "  " + asset.assetName + "\n";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/latest", ex -> {
            ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/tag/v0.18.9");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/dl/v0.18.9/SHA256SUMS", ex -> {
            byte[] b = shaSums.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.createContext("/dl/v0.18.9/" + asset.assetName, ex -> {
            ex.sendResponseHeaders(200, archiveBytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(archiveBytes);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + port;
            try {
                ResticBinaryManager.upgradeToLatest(
                        base + "/latest", null, base + "/dl/", tmpDataBin, osName, osArch, true);
                Assert.fail("Expected IOException when preflight `version` fails");
            } catch (IOException expected) {
                Assert.assertNotNull(expected.getMessage());
            }
            Assert.assertArrayEquals(originalMarker, Files.readAllBytes(existingTarget));
            long leftovers = Files.list(tmpDataBin).filter(p -> p.getFileName().toString().startsWith(".restic-upgrade-")).count();
            Assert.assertEquals(0L, leftovers);
        } finally {
            server.stop(0);
            deleteQuietly(tmpDataBin);
        }
    }

    @Test
    public void testUnixBinaryRankingAndPermissionRepair() throws Exception {
        if (ResticBinaryManager.isWindows()) {
            return; // POSIX script execution test runs on Linux/macOS
        }
        Path tmp = Files.createTempDirectory("restic-rank-test-");
        try {
            Path dataBin = tmp.resolve("data-bin");
            Path portableBin = tmp.resolve("portable-bin");
            Path envBin = tmp.resolve("env-bin").resolve("restic");
            Files.createDirectories(dataBin);
            Files.createDirectories(portableBin);
            Files.createDirectories(envBin.getParent());

            Path dataRestic = dataBin.resolve("restic");
            Path portableRestic = portableBin.resolve("restic");

            // Write 0.17.3 to data/bin (executable) and 0.18.1 to portable/bin (NON-executable 0644 to test auto-chmod!)
            Files.writeString(dataRestic, "#!/bin/sh\necho \"restic 0.17.3 compiled with go1.23\"\n");
            Files.setPosixFilePermissions(dataRestic, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));

            Files.writeString(portableRestic, "#!/bin/sh\necho \"restic 0.18.1 compiled with go1.24\"\n");
            Files.setPosixFilePermissions(portableRestic, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));

            Files.writeString(envBin, "#!/bin/sh\necho \"restic 0.16.4 compiled with go1.22\"\n");
            Files.setPosixFilePermissions(envBin, EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE));

            // 1. Without RESTIC_BIN: repairs 0644 -> 0755 on portable/bin and selects newer 0.18.1 over data/bin 0.17.3
            ResticBinaryManager.ResolvedBinary best = ResticBinaryManager.resolveBestBinary(
                    null, dataBin, List.of(portableBin), false);
            Assert.assertTrue(best.installed);
            Assert.assertEquals("0.18.1", best.semver);
            Assert.assertEquals("portable_bin", best.source);
            Assert.assertTrue(Files.isExecutable(portableRestic));

            // 2. With RESTIC_BIN set: explicit env override wins even over newer versions
            ResticBinaryManager.ResolvedBinary envOverride = ResticBinaryManager.resolveBestBinary(
                    envBin.toAbsolutePath().toString(), dataBin, List.of(portableBin), false);
            Assert.assertTrue(envOverride.installed);
            Assert.assertEquals("0.16.4", envOverride.semver);
            Assert.assertEquals("env", envOverride.source);
            Assert.assertTrue(envOverride.overriddenByEnv);
        } finally {
            deleteQuietly(tmp);
        }
    }

    private static byte[] makeDummyArchive(boolean zipArchive, byte[] innerPayload) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (zipArchive) {
            try (ZipOutputStream zos = new ZipOutputStream(baos)) {
                zos.putNextEntry(new ZipEntry("restic_0.18.9_windows_amd64.exe"));
                zos.write(innerPayload);
                zos.closeEntry();
            }
        } else {
            try (BZip2CompressorOutputStream bzos = new BZip2CompressorOutputStream(baos)) {
                bzos.write(innerPayload);
            }
        }
        return baos.toByteArray();
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(data));
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            Files.walk(dir)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }
}
