package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.integration.R2AudioStorage;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.BeforeEach;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import static org.mockito.Mockito.when;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.convention.TestBean;
import static org.mockito.Mockito.mock;

/** Dedicated reusable audio context: real H2/auth, mocked storage, no SDK/cloud calls. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:audio-administration;DB_CLOSE_DELAY=-1",
        "app.audio-storage.endpoint=https://00000000000000000000000000000000.r2.cloudflarestorage.com",
        "app.audio-storage.bucket=private-fixture"
})
@MockitoBean(types = R2AudioStorage.class)
public abstract class AudioAdministrationSupport extends AuthenticationHttpSupport {
    @Autowired protected R2AudioStorage audioStorage;
    @TestBean(name = "groupClock", methodName = "initialAudioClock") protected Clock audioClock;
    protected Instant audioNow = NOW;

    // Startup runners need a valid time before per-test stubbing begins.
    static Clock initialAudioClock() {
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        return clock;
    }

    @BeforeEach void controlledAudioClock() {
        audioNow = NOW;
        when(audioClock.instant()).thenAnswer(call -> audioNow);
        when(audioClock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    @Override protected String expectedDatabaseUrl() { return "jdbc:h2:mem:audio-administration"; }
}
