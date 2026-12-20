package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.configuration.AudioStorageProperties;

import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;

/** Public fake signing credentials and generated silent MPEG Layer-III frames; never contacts R2. */
public final class AudioStorageFixtures {
    public static final Instant NOW = Instant.parse("2026-12-09T04:00:00Z");
    public static final String ENDPOINT = "https://00000000000000000000000000000000.r2.cloudflarestorage.com";
    public static final String BUCKET = "private-fixture";
    public static final String ACCESS = "public-fixture-access-key";
    public static final String SECRET = "public-fixture-signing-secret-only-for-offline-tests";

    private AudioStorageFixtures() {}

    public static AudioStorageProperties properties() {
        return new AudioStorageProperties(true, ENDPOINT, BUCKET, ACCESS, SECRET, 20971520,
                Duration.ofMinutes(5), Duration.ofMinutes(1), Duration.ofSeconds(2), Duration.ofSeconds(5),
                Duration.ofSeconds(30), Duration.ofSeconds(30));
    }

    public static byte[] frame(int version, int bitrateIndex, boolean stereo) {
        int[] rates = version == 3 ? new int[]{0,32,40,48,56,64,80,96,112,128,160,192,224,256,320}
                : new int[]{0,8,16,24,32,40,48,56,64,80,96,112,128,144,160};
        int frequency = 44100 / (version == 3 ? 1 : version == 2 ? 2 : 4);
        int length = (version == 3 ? 144 : 72) * rates[bitrateIndex] * 1000 / frequency;
        var frame = new byte[length];
        frame[0] = (byte) 255;
        frame[1] = (byte) (0xe0 | version << 3 | 3); // Layer III, no CRC.
        frame[2] = (byte) (bitrateIndex << 4);
        frame[3] = (byte) (stereo ? 0 : 0xc0);
        // Zero side information declares zero-length coded granules: valid silent audio.
        return frame;
    }

    public static byte[] mp3() { return join(frame(3, 9, false), frame(3, 9, false), frame(3, 9, false)); }

    public static byte[] join(byte[]... parts) {
        var output = new ByteArrayOutputStream();
        for (byte[] part : parts) output.writeBytes(part);
        return output.toByteArray();
    }
}
