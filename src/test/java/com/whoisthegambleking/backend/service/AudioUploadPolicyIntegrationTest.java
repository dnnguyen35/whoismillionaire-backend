package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.configuration.PlayerPrincipal;
import com.whoisthegambleking.backend.configuration.PlayerPrincipalConverter;
import com.whoisthegambleking.backend.dto.response.AudioUploadPolicyResponse;
import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AudioUploadPolicyRepository;
import com.whoisthegambleking.backend.support.AudioUploadTicketFixtures;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AudioUploadPolicyIntegrationTest extends AuthenticationHttpSupport {
    private static final long MIB=1024*1024;
    @Autowired private AudioUploadPolicyService service;
    @Autowired private AudioUploadPolicyRepository policies;
    @Autowired private AdminBootstrapService bootstrap;
    private final List<UUID> actorAccounts=new ArrayList<>();
    private AudioUploadTicketFixtures content;

    @AfterEach void cleanupOwnedPolicyAndContext() {
        SecurityContextHolder.clearContext();
        if (content != null) content.removeOwned();
        for (UUID account : actorAccounts) jdbc.update("DELETE FROM audio_upload_policies WHERE created_by_account_id=?",account);
    }

    private PlayerPrincipal admin(String name) throws Exception {
        UUID account=bootstrap.bootstrap(name+"@policy.example.test",PASSWORD,"Administrator");
        actorAccounts.add(account);
        var login=mvc.perform(authPost("/api/auth/login",json.writeValueAsString(Map.of("email",name+"@policy.example.test","password",PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        var authentication=new PlayerPrincipalConverter(Clock.fixed(NOW,ZoneOffset.UTC))
                .convert(decoder.decode(data(login).get("accessToken").asString()));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return (PlayerPrincipal)authentication.getPrincipal();
    }

    @Test void defaultAndNoopHaveNoSeedWhileRealChangesCommitRevisionsAndNumericAudit() throws Exception {
        var first=admin("first");
        var before=snapshot(); var history=history();
        var defaults=service.get(first);
        assertThat(defaults.policyId()).isNull();
        assertThat(defaults.maxUploadBytes()).isEqualTo(20*MIB);
        assertThat(defaults.serverMaxBytes()).isEqualTo(20*MIB);
        assertThat(defaults.revision()).isZero();
        assertThat(service.change(first,20*MIB,0L)).isEqualTo(defaults);
        assertThat(snapshot()).isEqualTo(before);
        var changed=service.change(first,10*MIB,0L);
        assertThat(changed.revision()).isEqualTo(1);
        assertThat(changed.maxUploadBytes()).isEqualTo(10*MIB);
        assertThat(changed.createdAt()).isEqualTo(NOW);
        assertThat(changed.updatedAt()).isEqualTo(NOW);
        assertThat(changed.policyId().version()).isEqualTo(7);
        assertThat(changed.policyId().getMostSignificantBits() >>> 16).isEqualTo(NOW.toEpochMilli());
        assertThat(service.get(first)).isEqualTo(changed);
        before=snapshot();
        assertThat(service.change(first,10*MIB,1L)).isEqualTo(changed);
        assertThatThrownBy(() -> service.change(first,10*MIB,0L)).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION));
        assertThat(snapshot()).isEqualTo(before);
        var second=admin("second");
        var raised=service.change(second,15*MIB,1L);
        assertThat(raised.policyId()).isEqualTo(changed.policyId());
        assertThat(raised.revision()).isEqualTo(2);
        assertThat(raised.maxUploadBytes()).isEqualTo(15*MIB);
        var row=jdbc.queryForMap("SELECT * FROM audio_upload_policies WHERE id=?",raised.policyId());
        assertThat(row.get("CREATED_BY_ACCOUNT_ID")).isEqualTo(first.accountId());
        assertThat(row.get("UPDATED_BY_ACCOUNT_ID")).isEqualTo(second.accountId());
        var audit=policyAudits();
        assertThat(audit).hasSize(2).allSatisfy(value -> {
            assertThat(value.get("TARGET_ID")).isEqualTo(raised.policyId().toString());
            assertThat(value.get("ACTOR_ID")).isIn(first.playerId().toString(),second.playerId().toString());
            assertThat(value.get("SUMMARY")).isIn("Audio upload limit bytes: 20971520 -> 10485760","Audio upload limit bytes: 10485760 -> 15728640");
            assertThat(((UUID)value.get("ID")).version()).isEqualTo(7);
            assertThat(((OffsetDateTime)value.get("CREATED_AT")).toInstant()).isEqualTo(NOW);
        });
        assertThat(history()).isEqualTo(history);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_assets",Integer.class)).isZero();
    }

    @Test void loweringLimitPreservesHistoricalAssetsAcceptedLimitAndAllOtherRows() throws Exception {
        var actor=admin("first");
        content=new AudioUploadTicketFixtures(jdbc,NOW); content.seedV20();
        jdbc.update("UPDATE audio_assets SET byte_size=? WHERE id=?",15*MIB,content.legacyAsset);
        var oldAsset=jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?",content.legacyAsset);
        var before=snapshot(); var history=history();
        var result=service.change(actor,10*MIB,0L);
        assertThat(result.revision()).isEqualTo(1);
        assertThat(result.maxUploadBytes()).isEqualTo(10*MIB);
        assertThat(jdbc.queryForMap("SELECT * FROM audio_assets WHERE id=?",content.legacyAsset)).isEqualTo(oldAsset);
        assertThat(oldAsset.get("ACCEPTED_MAX_BYTES")).isEqualTo(20*MIB);
        var after=snapshot();
        before.remove("AUDIO_UPLOAD_POLICIES"); after.remove("AUDIO_UPLOAD_POLICIES");
        before.remove("ADMIN_AUDIT_LOGS"); after.remove("ADMIN_AUDIT_LOGS");
        assertThat(after).isEqualTo(before);
        assertThat(policyAudits()).hasSize(1);
        assertThat(history()).isEqualTo(history);
    }

    @Test void methodSecurityRejectsAnonymousAndPlayerAuthorityEvenWithAnAdminArgument() throws Exception {
        var actor=admin("first"); var before=snapshot();
        var calls=List.<Runnable>of(() -> service.get(actor),() -> service.change(actor,10*MIB,0L));
        SecurityContextHolder.clearContext();
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AuthenticationCredentialsNotFoundException.class));
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actor,null,
                List.of(new SimpleGrantedAuthority("ROLE_PLAYER"))));
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOf(AccessDeniedException.class));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings={"locked","demoted","revoked"})
    void oldAdminTokenDoesNotBypassCurrentPersistedEligibility(String scenario) throws Exception {
        var actor=admin("first");
        switch (scenario) {
            case "locked" -> jdbc.update("UPDATE accounts SET status='LOCKED' WHERE id=?",actor.accountId());
            case "demoted" -> jdbc.update("UPDATE accounts SET role='PLAYER' WHERE id=?",actor.accountId());
            case "revoked" -> jdbc.update("UPDATE auth_sessions SET revoked_at=created_at WHERE id=?",actor.authSessionId());
            default -> throw new AssertionError(scenario);
        }
        var before=snapshot();
        var calls=List.<Runnable>of(() -> service.get(actor),() -> service.change(actor,10*MIB,0L));
        calls.forEach(call -> assertThatThrownBy(call::run).isInstanceOfSatisfying(AppException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN)));
        assertThat(snapshot()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void auditFailureRollsBackFirstCreationOrExistingValueAndRevision(boolean existing) throws Exception {
        var actor=admin("first");
        if (existing) service.change(actor,10*MIB,0L);
        var before=snapshot(); var history=history();
        String rejected="Audio upload limit bytes: " + (existing ? 10*MIB : 20*MIB) + " -> " + 5*MIB;
        jdbc.execute("ALTER TABLE admin_audit_logs ADD CONSTRAINT ck_audio_policy_audit_test CHECK (action <> 'AUDIO_UPLOAD_LIMIT_CHANGED' OR summary <> '" + rejected + "')");
        try {
            assertThatThrownBy(() -> service.change(actor,5*MIB,existing ? 1L : 0L)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(snapshot()).isEqualTo(before);
            assertThat(history()).isEqualTo(history);
        } finally { jdbc.execute("ALTER TABLE admin_audit_logs DROP CONSTRAINT ck_audio_policy_audit_test"); }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void competingInitialOrExistingChangeKeepsOneWinnerAndRejectsStaleRequest(boolean existing) throws Exception {
        var first=admin("first"); var firstAuth=SecurityContextHolder.getContext().getAuthentication();
        var second=admin("second"); var secondAuth=SecurityContextHolder.getContext().getAuthentication();
        SecurityContextHolder.getContext().setAuthentication(firstAuth);
        if (existing) service.change(first,10*MIB,0L);
        long revision=existing ? 1 : 0;
        long winnerLimit=existing ? 5*MIB : 10*MIB;
        var executor=Executors.newSingleThreadExecutor();
        var contender=new AtomicReference<Future<AppException>>();
        try {
            AudioUploadPolicyResponse winner=new TransactionTemplate(transactions).execute(tx -> {
                var result=service.change(first,winnerLimit,revision);
                contender.set(executor.submit(() -> runCompeting(second,secondAuth,existing,winnerLimit,revision)));
                // H2 reports UNIQUE-insert waiting as RUNNING, not BLOCKER_ID row locking.
                String waitingSql = existing
                        ? "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL"
                        : "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE SESSION_STATE='RUNNING' AND LOWER(EXECUTING_STATEMENT) LIKE 'insert into audio_upload_policies %'";
                await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(10)).untilAsserted(() ->
                        assertThat(jdbc.queryForObject(waitingSql,Integer.class)).isGreaterThanOrEqualTo(1));
                assertThat(contender.get().isDone()).isFalse();
                return result;
            });
            var rejected=contender.get().get(5,TimeUnit.SECONDS);
            assertThat(rejected).isNotNull();
            assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.CONCURRENT_MODIFICATION);
            assertThat(service.get(first)).isEqualTo(winner);
            assertThat(winner.maxUploadBytes()).isEqualTo(winnerLimit);
            assertThat(winner.revision()).isEqualTo(existing ? 2 : 1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audio_upload_policies",Integer.class)).isEqualTo(1);
            assertThat(policyAudits()).hasSize(existing ? 2 : 1).allSatisfy(row ->
                    assertThat(row.get("ACTOR_ID")).isEqualTo(first.playerId().toString()));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10,TimeUnit.SECONDS)).isTrue();
        }
    }

    private AppException runCompeting(PlayerPrincipal actor, Authentication authentication, boolean existing, long winnerLimit, long revision) {
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            return catchThrowableOfType(AppException.class,() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var stale=policies.findCurrent();
                if (existing) {
                    assertThat(stale.orElseThrow().getRevision()).isEqualTo(1);
                    assertThat(stale.orElseThrow().getMaxUploadBytes()).isEqualTo(10*MIB);
                } else assertThat(stale).isEmpty();
                service.change(actor,existing ? winnerLimit : 5*MIB,revision);
            }));
        } finally { SecurityContextHolder.clearContext(); }
    }

    private List<Map<String,Object>> policyAudits() {
        return jdbc.queryForList("SELECT * FROM admin_audit_logs WHERE action='AUDIO_UPLOAD_LIMIT_CHANGED' ORDER BY id");
    }

    private List<Map<String,Object>> history() {
        return jdbc.queryForList("SELECT * FROM \"flyway_schema_history\" ORDER BY \"installed_rank\"");
    }
}
