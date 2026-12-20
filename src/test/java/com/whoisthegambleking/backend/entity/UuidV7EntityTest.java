package com.whoisthegambleking.backend.entity;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.HashSet;
import java.util.UUID;

import static com.whoisthegambleking.backend.support.QuestionFixtures.NOW;
import static com.whoisthegambleking.backend.support.QuestionFixtures.category;
import static com.whoisthegambleking.backend.support.QuestionFixtures.question;
import static com.whoisthegambleking.backend.support.QuestionFixtures.row;
import static com.whoisthegambleking.backend.support.QuestionFixtures.subcategory;
import static org.assertj.core.api.Assertions.assertThat;

class UuidV7EntityTest {
    @Test
    void questionVersionUsesUuidV7AndSuppliedCreationInstant() {
        var category = category();
        var version = new QuestionVersion(question(), category, subcategory(category), row(), "0".repeat(64), NOW);

        assertUuid(version.getId(), NOW);
        assertThat(version.getCreatedAt()).isEqualTo(NOW);
        assertThat(version.getQuestion().getSourceId()).isEqualTo(row().id());
    }

    @Test
    void auditUsesUuidV7AndSuppliedCreationInstant() {
        var audit = new AdminAuditLog("admin", "QUESTION_IMPORT", null, "created=1", NOW);

        assertUuid((UUID) ReflectionTestUtils.getField(audit, "id"), NOW);
        assertThat(ReflectionTestUtils.getField(audit, "createdAt")).isEqualTo(NOW);
    }

    @Test
    void sameInstantProducesDistinctIdentifiersAndLaterInstantSortsAfterThem() {
        var ids = new HashSet<UUID>();
        var category = category();
        var subcategory = subcategory(category);
        var question = question();
        for (int index = 0; index < 256; index++) {
            var version = new QuestionVersion(question, category, subcategory, row(), "0".repeat(64), NOW);
            var audit = new AdminAuditLog("admin", "QUESTION_IMPORT", null, "created=1", NOW);
            var auditId = (UUID) ReflectionTestUtils.getField(audit, "id");
            assertUuid(version.getId(), NOW);
            assertUuid(auditId, NOW);
            assertThat(ids.add(version.getId())).isTrue();
            assertThat(ids.add(auditId)).isTrue();
        }
        var nextInstant = NOW.plusMillis(1);
        var later = new QuestionVersion(question, category, subcategory, row(), "0".repeat(64), nextInstant);
        assertUuid(later.getId(), nextInstant);
        assertThat(ids).hasSize(512).allSatisfy(id ->
                assertThat(id.toString()).isLessThan(later.getId().toString()));
    }

    private void assertUuid(UUID id, Instant instant) {
        assertThat(id).isNotNull();
        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(instant.toEpochMilli());
    }
}
