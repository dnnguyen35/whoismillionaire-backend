package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.DecoderException;
import javazoom.jl.decoder.SampleBuffer;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.LongSupplier;

@Service
public class AudioValidationService {
    private static final int[] MPEG1_BITRATES = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_BITRATES = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[] SAMPLE_RATES = {44100, 48000, 32000};
    private final AudioStorageProperties properties;
    private final LongSupplier monotonicTime;

    @org.springframework.beans.factory.annotation.Autowired
    public AudioValidationService(AudioStorageProperties properties) {
        this(properties, System::nanoTime);
    }

    // Monotonic time bounds CPU/I/O work, not business/game time or audio playback duration.
    AudioValidationService(AudioStorageProperties properties, LongSupplier monotonicTime) {
        this.properties = properties;
        this.monotonicTime = monotonicTime;
    }

    public ValidatedAudio validate(InputStream input, long acceptedMaxBytes) {
        if (acceptedMaxBytes <= 0) throw new IllegalArgumentException("Accepted audio limit must be positive");
        long started = monotonicTime.getAsLong();
        int limit = Math.toIntExact(Math.min(acceptedMaxBytes, properties.serverMaxBytes()));
        byte[] bytes = readBounded(input, limit, started);
        int start = tagEnd(bytes);
        int end = bytes.length;
        if (end - start >= 128 && matches(bytes, end - 128, "TAG")) end -= 128;
        int position = start;
        int frames = 0;
        int frequency = 0;
        int channels = 0;
        long samples = 0;
        while (position < end) {
            checkBudget(started);
            if (end - position < 4) throw invalid();
            int header = (bytes[position] & 255) << 24 | (bytes[position + 1] & 255) << 16
                    | (bytes[position + 2] & 255) << 8 | bytes[position + 3] & 255;
            int version = header >>> 19 & 3;
            int bitrateIndex = header >>> 12 & 15;
            int rateIndex = header >>> 10 & 3;
            if ((header & 0xffe00000) != 0xffe00000 || version == 1 || (header >>> 17 & 3) != 1
                    || bitrateIndex == 0 || bitrateIndex == 15 || rateIndex == 3 || (header & 3) == 2) throw invalid();
            int rate = SAMPLE_RATES[rateIndex] / (version == 3 ? 1 : version == 2 ? 2 : 4);
            int frameChannels = (header >>> 6 & 3) == 3 ? 1 : 2;
            int bitrate = (version == 3 ? MPEG1_BITRATES : MPEG2_BITRATES)[bitrateIndex] * 1000;
            int length = (version == 3 ? 144 : 72) * bitrate / rate + (header >>> 9 & 1);
            if (length > end - position || (frequency != 0 && (rate != frequency || frameChannels != channels))) throw invalid();
            frequency = rate;
            channels = frameChannels;
            samples += version == 3 ? 1152 : 576;
            position += length;
            frames++;
        }
        if (frames == 0 || position != end) throw invalid();
        decode(bytes, start, end, frames, frequency, channels, started);
        checkBudget(started);
        long durationMillis = (samples * 1000 + frequency - 1) / frequency;
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new ValidatedAudio(bytes, durationMillis, hash);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Required SHA-256 provider unavailable");
        }
    }

    private byte[] readBounded(InputStream input, int limit, long started) {
        var output = new ByteArrayOutputStream(Math.min(limit, 8192));
        var buffer = new byte[8192];
        try {
            while (true) {
                checkBudget(started);
                int read = input.read(buffer, 0, Math.min(buffer.length, limit - output.size() + 1));
                if (read < 0) break;
                if (read > limit - output.size()) throw new AppException(ErrorCode.AUDIO_FILE_TOO_LARGE);
                output.write(buffer, 0, read);
            }
        } catch (IOException failure) {
            throw new AppException(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
        }
        return output.toByteArray();
    }

    private int tagEnd(byte[] bytes) {
        if (!matches(bytes, 0, "ID3")) return 0;
        if (bytes.length < 10) throw invalid();
        int version = bytes[3] & 255;
        int flags = bytes[5] & 255;
        if (version < 2 || version > 4 || (bytes[4] & 255) == 255
                || (flags & (version == 2 ? 63 : version == 3 ? 31 : 15)) != 0) throw invalid();
        int size = 0;
        for (int i = 6; i < 10; i++) {
            if ((bytes[i] & 128) != 0) throw invalid();
            size = size << 7 | bytes[i] & 127;
        }
        boolean footer = version == 4 && (flags & 16) != 0;
        long end = 10L + size + (footer ? 10 : 0);
        if (end > bytes.length) throw invalid();
        if (footer) {
            int offset = 10 + size;
            if (!matches(bytes, offset, "3DI")) throw invalid();
            for (int i = 3; i < 10; i++) if (bytes[i] != bytes[offset + i]) throw invalid();
        }
        return (int) end;
    }

    private void decode(byte[] bytes, int start, int end, int expectedFrames, int frequency, int channels, long started) {
        var bitstream = new Bitstream(new ByteArrayInputStream(bytes, start, end - start));
        try {
            var decoder = new Decoder();
            int count = 0;
            for (var header = bitstream.readFrame(); header != null; header = bitstream.readFrame()) {
                checkBudget(started);
                var decoded = (SampleBuffer) decoder.decodeFrame(header, bitstream);
                int samples = header.version() == javazoom.jl.decoder.Header.MPEG1 ? 1152 : 576;
                if (decoded.getSampleFrequency() != frequency || decoded.getChannelCount() != channels
                        || decoded.getBufferLength() != samples * channels) throw invalid();
                count++;
                bitstream.closeFrame();
            }
            if (count != expectedFrames) throw invalid();
        } catch (AppException failure) {
            throw failure;
        } catch (BitstreamException | DecoderException | RuntimeException failure) {
            throw invalid();
        } finally {
            try { bitstream.close(); } catch (BitstreamException ignored) { /* Byte-array input owns no external resource. */ }
        }
    }

    private void checkBudget(long started) {
        if (Thread.currentThread().isInterrupted() || monotonicTime.getAsLong() - started >= properties.validationTimeout().toNanos()) {
            throw new AppException(ErrorCode.AUDIO_VALIDATION_TIMEOUT);
        }
    }

    private static boolean matches(byte[] bytes, int offset, String text) {
        if (offset < 0 || offset + text.length() > bytes.length) return false;
        for (int i = 0; i < text.length(); i++) if (bytes[offset + i] != text.charAt(i)) return false;
        return true;
    }

    private static AppException invalid() { return new AppException(ErrorCode.INVALID_AUDIO); }

    /** Constructible only after validation; defensive byte access prevents validation/promotion races. */
    public static final class ValidatedAudio {
        private final byte[] bytes;
        private final long durationMillis;
        private final String sha256;

        private ValidatedAudio(byte[] bytes, long durationMillis, String sha256) {
            this.bytes = bytes;
            this.durationMillis = durationMillis;
            this.sha256 = sha256;
        }

        public long byteSize() { return bytes.length; }
        public long durationMillis() { return durationMillis; }
        public String sha256() { return sha256; }
        public byte[] copyBytes() { return bytes.clone(); }
        @Override public String toString() { return "ValidatedAudio[bytes=" + bytes.length + ", durationMillis=" + durationMillis + "]"; }
    }
}
