package com.CodeBySonu.VoxSherpa.local.http;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class WavUtilsTest {

    @Test
    public void buildWavHeader_producesValid44ByteRiffHeader() {
        long pcmLen = 48000L;
        int sampleRate = 24000;
        byte[] header = WavUtils.buildWavHeader(pcmLen, sampleRate, 1, 16);

        assertEquals(44, header.length);
        assertEquals("RIFF", new String(header, 0, 4, StandardCharsets.US_ASCII));
        assertEquals("WAVE", new String(header, 8, 4, StandardCharsets.US_ASCII));
        assertEquals("fmt ", new String(header, 12, 4, StandardCharsets.US_ASCII));
        assertEquals("data", new String(header, 36, 4, StandardCharsets.US_ASCII));

        ByteBuffer bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals((int) (pcmLen + 36), bb.getInt(4));
        assertEquals(16, bb.getInt(16));
        assertEquals((short) 1, bb.getShort(20));
        assertEquals((short) 1, bb.getShort(22));
        assertEquals(sampleRate, bb.getInt(24));
        assertEquals(sampleRate * 2, bb.getInt(28));
        assertEquals((short) 2, bb.getShort(32));
        assertEquals((short) 16, bb.getShort(34));
        assertEquals((int) pcmLen, bb.getInt(40));
    }

    @Test
    public void buildStreamingWavHeader_usesUnknownLengthMarkers() {
        byte[] header = WavUtils.buildStreamingWavHeader(24000, 1, 16);
        assertEquals(44, header.length);
        ByteBuffer bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(-1, bb.getInt(4));
        assertEquals(-1, bb.getInt(40));
        assertEquals(24000, bb.getInt(24));
    }

    @Test
    public void createSilencePcm_returnsEvenAlignedZeroBytes() {
        byte[] silence = WavUtils.createSilencePcm(100, 24000);
        assertEquals(4800, silence.length);
        assertEquals(0, silence[0]);
        assertEquals(0, silence[silence.length - 1]);
    }

    @Test
    public void applyVolumeEnvelopeInPlace_scalesAndClampsSafely() {
        short inputSample = 10000;
        byte[] pcm = new byte[]{(byte) (inputSample & 0xFF), (byte) ((inputSample >> 8) & 0xFF)};
        WavUtils.applyVolumeEnvelopeInPlace(pcm, 24000, 0.5f, 0.5f, 0);
        short out = (short) ((pcm[0] & 0xFF) | (pcm[1] << 8));
        assertEquals(5000, out);
    }

    @Test
    public void openAutoDeletingWavStream_streamsHeaderAndPcmAndDeletesTempFileOnClose() throws Exception {
        File temp = File.createTempFile("wav_utils_test_", ".pcm");
        byte[] samplePcm = new byte[]{1, 2, 3, 4, 5, 6};
        try (FileOutputStream fos = new FileOutputStream(temp)) {
            fos.write(samplePcm);
        }
        assertTrue(temp.exists());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream wavStream = WavUtils.openAutoDeletingWavStream(temp, samplePcm.length, 22050)) {
            byte[] buf = new byte[64];
            int n;
            while ((n = wavStream.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        }

        assertFalse("Temp PCM file must be deleted when stream closes", temp.exists());
        byte[] full = out.toByteArray();
        assertEquals(44 + samplePcm.length, full.length);
        byte[] tail = new byte[samplePcm.length];
        System.arraycopy(full, 44, tail, 0, samplePcm.length);
        assertArrayEquals(samplePcm, tail);
    }

    @Test
    public void validPortRange_checksBoundsCorrectly() {
        assertFalse(HttpServerConfig.isValidPort(80));
        assertFalse(HttpServerConfig.isValidPort(1023));
        assertTrue(HttpServerConfig.isValidPort(9595));
        assertTrue(HttpServerConfig.isValidPort(65535));
        assertFalse(HttpServerConfig.isValidPort(65536));
    }

    @Test
    public void generateRandomToken_hasExpectedPrefixLengthAndUniqueness() {
        String t1 = HttpServerConfig.generateRandomToken();
        String t2 = HttpServerConfig.generateRandomToken();
        assertTrue(t1.startsWith("vox_"));
        assertEquals(20, t1.length());
        assertFalse(t1.equals(t2));
    }

    @Test
    public void isLoopbackAddress_onlyMatchesLocalLoopbackIps() {
        assertTrue(VoxHttpServer.isLoopbackAddress("127.0.0.1"));
        assertTrue(VoxHttpServer.isLoopbackAddress("::1"));
        assertTrue(VoxHttpServer.isLoopbackAddress("0:0:0:0:0:0:0:1"));
        assertTrue(VoxHttpServer.isLoopbackAddress("[::1]"));
        assertTrue(VoxHttpServer.isLoopbackAddress("localhost"));
        assertFalse(VoxHttpServer.isLoopbackAddress("192.168.1.45"));
        assertFalse(VoxHttpServer.isLoopbackAddress("10.241.117.100"));
        assertFalse(VoxHttpServer.isLoopbackAddress(null));
    }

    @Test
    public void maxTextLength_matchesSafePlayStoreCap() {
        assertEquals(20_000, HttpTtsSynthesizer.MAX_TEXT_LENGTH);
    }
}
