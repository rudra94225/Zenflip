package com.zenflip.focus;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class AppUpdateIntegrityTest {

    @Test
    public void versionPartParsingHandlesTagsAndBuildNumbers() {
        assertArrayEquals(new int[]{5, 2, 2}, AppUpdateManager.parseVersionParts("v5.2.2.14"));
        assertArrayEquals(new int[]{5, 3, 0}, AppUpdateManager.parseVersionParts("5.3.0"));
        assertArrayEquals(new int[]{6, 0, 0}, AppUpdateManager.parseVersionParts("V6"));
        assertArrayEquals(new int[]{0, 0, 0}, AppUpdateManager.parseVersionParts(""));
    }

    @Test
    public void sha256ExtractionAndConstantTimeComparisonWork() throws Exception {
        String sampleSha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        assertEquals(sampleSha, AppUpdateManager.extractSha256Hex(sampleSha + "  ZenFlip-v5.2.2-signed.apk\n"));
        assertEquals(sampleSha, AppUpdateManager.extractSha256Hex("SHA-256: " + sampleSha.toUpperCase()));
        assertEquals("", AppUpdateManager.extractSha256Hex("no hash here"));

        assertTrue(AppUpdateManager.sha256MatchesConstantTime(sampleSha.toUpperCase(), sampleSha));
        assertFalse(AppUpdateManager.sha256MatchesConstantTime(sampleSha, "0".repeat(64)));
        assertFalse(AppUpdateManager.sha256MatchesConstantTime("short", sampleSha));

        File tmp = File.createTempFile("zenflip_hash_test", ".bin");
        tmp.deleteOnExit();
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write("zenflip-integrity-check".getBytes(StandardCharsets.UTF_8));
        }
        String computed = AppUpdateManager.computeFileSha256Hex(tmp);
        assertEquals(64, computed.length());
        assertTrue(AppUpdateManager.sha256MatchesConstantTime(computed, computed));
    }
}
