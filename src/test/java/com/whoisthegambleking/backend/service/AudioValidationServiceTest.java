package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static com.whoisthegambleking.backend.support.AudioStorageFixtures.frame;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.join;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.mp3;
import static com.whoisthegambleking.backend.support.AudioStorageFixtures.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AudioValidationServiceTest {
    private final AudioValidationService validation = new AudioValidationService(properties());

    @ParameterizedTest
    @CsvSource({"3,9,false,79", "3,9,true,79", "2,8,false,79", "0,4,false,157"})
    void decodesMpegVersionsAndMeasuresSamples(int version, int bitrate, boolean stereo, long millis) throws Exception {
        byte[] frame = frame(version, bitrate, stereo);
        byte[] bytes = join(frame, frame, frame);
        var result = validation.validate(new ByteArrayInputStream(bytes), bytes.length);
        assertThat(result.byteSize()).isEqualTo(bytes.length);
        assertThat(result.durationMillis()).isEqualTo(millis);
        assertThat(result.sha256()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        assertThat(result.copyBytes()).containsExactly(bytes);
        result.copyBytes()[0] = 0;
        bytes[0] = 0;
        assertThat(result.copyBytes()[0]).isEqualTo((byte) 255);
    }

    @Test
    void variableBitrateAndTagsDoNotReplaceActualDurationOrHash() throws Exception {
        var id3 = new byte[]{'I','D','3',4,0,0,0,0,0,0};
        var id3v1 = new byte[128]; id3v1[0] = 'T'; id3v1[1] = 'A'; id3v1[2] = 'G';
        byte[] bytes = join(id3, frame(3,9,false), frame(3,7,false), frame(3,10,false), id3v1);
        var result = validation.validate(new ByteArrayInputStream(bytes), bytes.length);
        assertThat(result.durationMillis()).isEqualTo(79);
        assertThat(result.sha256()).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    @Test
    void id3FooterIsBoundedAndMustMatchItsHeader() {
        var header = new byte[]{'I','D','3',4,0,16,0,0,0,0};
        var footer = new byte[]{'3','D','I',4,0,16,0,0,0,0};
        byte[] bytes = join(header,footer,mp3());
        assertThat(validation.validate(new ByteArrayInputStream(bytes),bytes.length).durationMillis()).isEqualTo(79);
        footer[3] = 3;
        assertThatThrownBy(() -> validation.validate(new ByteArrayInputStream(join(header,footer,mp3())),20971520))
                .isInstanceOfSatisfying(AppException.class,error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_AUDIO));
    }

    @Test
    void deploymentCeilingCannotBeBypassedByAHigherCallerLimit() {
        var consumed = new java.util.concurrent.atomic.AtomicLong();
        var input = new InputStream() {
            @Override public int read() { consumed.incrementAndGet(); return 1; }
            @Override public int read(byte[] bytes,int offset,int length) {
                Arrays.fill(bytes,offset,offset+length,(byte)1); consumed.addAndGet(length); return length;
            }
        };
        assertThatThrownBy(() -> validation.validate(input,Long.MAX_VALUE))
                .isInstanceOfSatisfying(AppException.class,error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
        assertThat(consumed.get()).isEqualTo(properties().serverMaxBytes()+1);
    }

    @Test
    void positiveAudioLongerThanTwoMinutesHasNoDurationCap() {
        byte[] frame = frame(0,4,false);
        var bytes = new byte[frame.length * 2400];
        for (int i = 0; i < 2400; i++) System.arraycopy(frame,0,bytes,i * frame.length,frame.length);
        var result = validation.validate(new ByteArrayInputStream(bytes), properties().serverMaxBytes());
        assertThat(result.durationMillis()).isEqualTo((2400L * 576 * 1000 + 11024) / 11025).isGreaterThan(120000);
    }

    static Stream<byte[]> malformed() {
        var layer2 = mp3(); layer2[1] = (byte) 0xfd;
        var freeBitrate = mp3(); freeBitrate[2] = 0;
        var corruptSideInfo = mp3(); corruptSideInfo[4] = (byte) 255; corruptSideInfo[5] = (byte) 128;
        return Stream.of(new byte[0], new byte[]{'R','I','F','F'}, new byte[]{'I','D','3',4,0,0,0,0,0,0},
                Arrays.copyOf(mp3(), mp3().length - 1), join(mp3(),new byte[]{1}), layer2,freeBitrate,
                join(frame(3,9,false),frame(2,8,false)), new byte[]{'I','D','3',4,0,0,(byte)128,0,0,0}, new byte[]{'I','D','3',4,0,0,0,0,0,127},corruptSideInfo);
    }

    @ParameterizedTest
    @MethodSource("malformed")
    void rejectsNonMp3GarbageTruncationInvalidTagsAndUndecodableFrames(byte[] bytes) {
        assertThatThrownBy(() -> validation.validate(new ByteArrayInputStream(bytes), properties().serverMaxBytes()))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_AUDIO));
    }

    @Test
    void detectsActualOverflowAfterAtMostOneExtraByte() {
        var input = new ByteArrayInputStream(mp3());
        assertThatThrownBy(() -> validation.validate(input, mp3().length - 1))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
        assertThat(input.available()).isZero();
        var endless = new InputStream() {
            int consumed;
            @Override public int read() { consumed++; return 1; }
            @Override public int read(byte[] bytes, int offset, int length) {
                assertThat(consumed + length).isLessThanOrEqualTo(101);
                Arrays.fill(bytes,offset,offset + length,(byte)1); consumed += length; return length;
            }
        };
        assertThatThrownBy(() -> validation.validate(endless,100)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_FILE_TOO_LARGE));
    }

    @Test
    void monotonicBudgetRejectsWorkWithoutUsingAnAudioSecondsCap() {
        var calls = new AtomicInteger();
        var bounded = new AudioValidationService(properties(), () -> calls.getAndIncrement() < 2 ? 0L : 30_000_000_000L);
        assertThatThrownBy(() -> bounded.validate(new ByteArrayInputStream(mp3()),20971520))
                .isInstanceOfSatisfying(AppException.class, error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_VALIDATION_TIMEOUT));
    }

    @Test
    void inputIoFailureIsSafeAndDoesNotExposeRemoteDetails() {
        var input = new InputStream() {
            @Override public int read() throws IOException { throw new IOException("private remote details"); }
        };
        assertThatThrownBy(() -> validation.validate(input,20971520)).isInstanceOfSatisfying(AppException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AUDIO_STORAGE_UNAVAILABLE);
            assertThat(error.getCause()).isNull();
            assertThat(error.getMessage()).doesNotContain("private remote");
        });
    }
}
