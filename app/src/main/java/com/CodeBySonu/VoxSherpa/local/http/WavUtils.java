package com.CodeBySonu.VoxSherpa.local.http;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;

/**
 * Low-RAM WAV/PCM streaming & in-place audio utilities.
 * Streams audio directly from a temporary cache file (deleting on close) or builds streaming headers.
 */
public final class WavUtils {

    public static final int WAV_HEADER_SIZE = 44;
    public static final String TEMP_PCM_PREFIX = "vox_http_tts_";
    public static final String TEMP_PCM_SUFFIX = ".pcm";

    private WavUtils() {
    }

    /**
     * Builds a standard 44-byte RIFF/WAVE PCM header (mono, 16-bit little-endian).
     */
    public static byte[] buildWavHeader(long pcmDataLength, int sampleRate, int channels, int bitsPerSample) {
        long totalDataLen = pcmDataLength + 36L;
        return buildHeaderInternal(totalDataLen, pcmDataLength, sampleRate, channels, bitsPerSample);
    }

    /**
     * Builds a streaming 44-byte RIFF/WAVE header using 0xFFFFFFFF (unknown length) for chunked HTTP streaming.
     */
    public static byte[] buildStreamingWavHeader(int sampleRate, int channels, int bitsPerSample) {
        return buildHeaderInternal(0xFFFFFFFFL, 0xFFFFFFFFL, sampleRate, channels, bitsPerSample);
    }

    private static byte[] buildHeaderInternal(
            long riffChunkSize, long dataChunkSize, int sampleRate, int channels, int bitsPerSample) {
        long byteRate = (long) sampleRate * channels * bitsPerSample / 8L;
        int blockAlign = channels * bitsPerSample / 8;

        byte[] header = new byte[WAV_HEADER_SIZE];
        header[0] = 'R';
        header[1] = 'I';
        header[2] = 'F';
        header[3] = 'F';
        header[4] = (byte) (riffChunkSize & 0xff);
        header[5] = (byte) ((riffChunkSize >> 8) & 0xff);
        header[6] = (byte) ((riffChunkSize >> 16) & 0xff);
        header[7] = (byte) ((riffChunkSize >> 24) & 0xff);
        header[8] = 'W';
        header[9] = 'A';
        header[10] = 'V';
        header[11] = 'E';
        header[12] = 'f';
        header[13] = 'm';
        header[14] = 't';
        header[15] = ' ';
        header[16] = 16; // Subchunk1Size for PCM
        header[17] = 0;
        header[18] = 0;
        header[19] = 0;
        header[20] = 1; // AudioFormat = 1 (PCM)
        header[21] = 0;
        header[22] = (byte) (channels & 0xff);
        header[23] = 0;
        header[24] = (byte) (sampleRate & 0xff);
        header[25] = (byte) ((sampleRate >> 8) & 0xff);
        header[26] = (byte) ((sampleRate >> 16) & 0xff);
        header[27] = (byte) ((sampleRate >> 24) & 0xff);
        header[28] = (byte) (byteRate & 0xff);
        header[29] = (byte) ((byteRate >> 8) & 0xff);
        header[30] = (byte) ((byteRate >> 16) & 0xff);
        header[31] = (byte) ((byteRate >> 24) & 0xff);
        header[32] = (byte) (blockAlign & 0xff);
        header[33] = 0;
        header[34] = (byte) (bitsPerSample & 0xff);
        header[35] = 0;
        header[36] = 'd';
        header[37] = 'a';
        header[38] = 't';
        header[39] = 'a';
        header[40] = (byte) (dataChunkSize & 0xff);
        header[41] = (byte) ((dataChunkSize >> 8) & 0xff);
        header[42] = (byte) ((dataChunkSize >> 16) & 0xff);
        header[43] = (byte) ((dataChunkSize >> 24) & 0xff);
        return header;
    }

    /**
     * Applies a gradual attack volume envelope in-place on 16-bit LE mono PCM bytes without extra buffer allocation.
     */
    public static void applyVolumeEnvelopeInPlace(
            byte[] pcm, int sampleRate, float startVol, float targetVol, int attackTimeMs) {
        if (pcm == null || pcm.length < 2 || (startVol == 1.0f && targetVol == 1.0f)) {
            return;
        }
        int totalSamples = pcm.length / 2;
        int transitionSamples = (sampleRate > 0 && attackTimeMs > 0) ? (sampleRate * attackTimeMs) / 1000 : 0;
        transitionSamples = Math.min(transitionSamples, totalSamples);
        float volumeStep = transitionSamples > 0 ? (targetVol - startVol) / transitionSamples : 0f;

        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int lower = pcm[i] & 0xFF;
            int upper = pcm[i + 1] << 8;
            int sample = (short) (lower | upper);

            int sampleIndex = i / 2;
            float currentVol = (sampleIndex < transitionSamples)
                    ? (startVol + (volumeStep * sampleIndex))
                    : targetVol;

            sample = (int) (sample * currentVol);
            if (sample > 32767) sample = 32767;
            if (sample < -32768) sample = -32768;

            pcm[i] = (byte) (sample & 0xFF);
            pcm[i + 1] = (byte) ((sample >> 8) & 0xFF);
        }
    }

    /**
     * Creates even-aligned 16-bit mono silence bytes for natural punctuation and speaker-change pauses.
     */
    public static byte[] createSilencePcm(int durationMs, int sampleRate) {
        if (durationMs <= 0 || sampleRate <= 0) {
            return new byte[0];
        }
        long bytesPerSecond = (long) sampleRate * 2L;
        int bytesNeeded = (int) Math.min(bytesPerSecond * 10L, (bytesPerSecond * durationMs) / 1000L);
        if ((bytesNeeded & 1) != 0) {
            bytesNeeded++;
        }
        return new byte[bytesNeeded];
    }

    /**
     * Opens a streaming WAV InputStream (44-byte header + FileInputStream) that deletes tempPcmFile on close().
     */
    public static InputStream openAutoDeletingWavStream(File tempPcmFile, long pcmByteLength, int sampleRate)
            throws IOException {
        byte[] header = buildWavHeader(pcmByteLength, sampleRate, 1, 16);
        FileInputStream fileStream = new FileInputStream(tempPcmFile);
        SequenceInputStream seqStream = new SequenceInputStream(new ByteArrayInputStream(header), fileStream);
        return new AutoDeletingInputStream(seqStream, tempPcmFile);
    }

    /**
     * Opens a streaming raw PCM InputStream that deletes tempPcmFile on close().
     */
    public static InputStream openAutoDeletingPcmStream(File tempPcmFile) throws IOException {
        return new AutoDeletingInputStream(new FileInputStream(tempPcmFile), tempPcmFile);
    }

    /**
     * Removes any leftover temporary PCM files from previous crashed or cancelled runs.
     */
    public static void cleanupStaleTempFiles(Context context) {
        if (context == null) {
            return;
        }
        File cacheDir = context.getCacheDir();
        if (cacheDir == null || !cacheDir.exists()) {
            return;
        }
        File[] files = cacheDir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith(TEMP_PCM_PREFIX) && f.getName().endsWith(TEMP_PCM_SUFFIX)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    private static final class AutoDeletingInputStream extends InputStream {
        private final InputStream delegate;
        private final File fileToDelete;
        private boolean closed = false;

        AutoDeletingInputStream(InputStream delegate, File fileToDelete) {
            this.delegate = delegate;
            this.fileToDelete = fileToDelete;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, len);
        }

        @Override
        public int available() throws IOException {
            return delegate.available();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                delegate.close();
            } finally {
                if (fileToDelete != null && fileToDelete.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    fileToDelete.delete();
                }
            }
        }
    }
}
