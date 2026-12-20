package com.whoisthegambleking.backend.repository;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.repository.projection.QuestionSelectionCandidate;
import com.whoisthegambleking.backend.support.AuthenticationHttpSupport;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.transaction.annotation.Transactional;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class QuestionSelectionRepositoryTest extends AuthenticationHttpSupport {
    @Autowired private QuestionSelectionRepository candidates;
    private final OffsetDateTime timestamp = OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC);

    private long category(String code) {
        jdbc.update("INSERT INTO categories(code) VALUES (?)", code);
        return jdbc.queryForObject("SELECT id FROM categories WHERE code=?", Long.class, code);
    }
    private long subcategory(long category, String code) {
        jdbc.update("INSERT INTO subcategories(category_id,code) VALUES (?,?)", category, code);
        return jdbc.queryForObject("SELECT id FROM subcategories WHERE category_id=? AND code=?", Long.class, category, code);
    }
    private long question(String source, String status, int currentVersion) {
        jdbc.update("INSERT INTO questions(source_id,status,current_version,created_at,updated_at) VALUES (?,?,?,?,?)",
                source, status, currentVersion, timestamp, timestamp);
        return jdbc.queryForObject("SELECT id FROM questions WHERE source_id=?", Long.class, source);
    }
    private UUID version(long question, int version, int tier, int difficulty, long category, long subcategory, String concept) {
        UUID id = UuidCreator.getTimeOrderedEpoch(NOW);
        jdbc.update("""
                INSERT INTO question_versions(id,question_id,version,tier,difficulty,category_id,subcategory_id,region,
                    question_text,option_a,option_b,option_c,option_d,correct_answer,explanation,concept_key,content_hash,created_at)
                VALUES (?,?,?,?,?,?,?,'VN','Fixture question','First','Second','Third','Fourth','A','Fixture explanation',?,?,?)
                """, id, question, version, tier, difficulty, category, subcategory, concept, "a".repeat(64), timestamp);
        return id;
    }

    @Test void projectsOnlyCurrentActiveMetadataWithoutHydratingQuestionContentOrFallingBackToHistory() {
        long firstCategory = category("FIRST"); long secondCategory = category("SECOND");
        long firstSubcategory = subcategory(firstCategory, "SHARED"); long secondSubcategory = subcategory(secondCategory, "SHARED");
        long updated = question("UPDATED", "ACTIVE", 2);
        version(updated, 1, 1, 1, firstCategory, firstSubcategory, "old_concept");
        UUID current = version(updated, 2, 2, 5, secondCategory, secondSubcategory, "current_concept");
        long draft = question("DRAFT", "DRAFT", 1); version(draft, 1, 1, 1, firstCategory, firstSubcategory, "draft_concept");
        long disabled = question("DISABLED", "DISABLED", 1); version(disabled, 1, 1, 2, firstCategory, firstSubcategory, "disabled_concept");
        long active = question("ACTIVE", "ACTIVE", 1); UUID activeVersion = version(active, 1, 3, 8, firstCategory, firstSubcategory, "active_concept");
        long missingCurrent = question("MISSING_CURRENT", "ACTIVE", 2);
        version(missingCurrent, 1, 1, 3, firstCategory, firstSubcategory, "historical_only");
        question("NO_VERSION", "ACTIVE", 1);
        var before = snapshot(); entities.clear();
        var result = candidates.findCurrentActiveCandidates(10);
        assertThat(result).containsExactly(
                new QuestionSelectionCandidate(updated, current, 2, 5, secondSubcategory, "current_concept"),
                new QuestionSelectionCandidate(active, activeVersion, 3, 8, firstSubcategory, "active_concept"));
        assertThat(result).extracting(QuestionSelectionCandidate::subcategoryId).doesNotHaveDuplicates();
        assertThat(entities.unwrap(Session.class).getStatistics().getEntityCount()).isZero();
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void fetchesOneOverflowSentinelInStableOrderInsteadOfHidingExcessEligibleRows() {
        long category = category("LIMIT"); long subcategory = subcategory(category, "SUBCATEGORY");
        var expected = new ArrayList<Long>();
        for (int index = 0; index < 5; index++) {
            long id = question("LIMIT_" + index, "ACTIVE", 1); expected.add(id);
            version(id, 1, 1, 1, category, subcategory, "concept_" + index);
        }
        var before = snapshot();
        assertThat(candidates.findCurrentActiveCandidates(2)).extracting(QuestionSelectionCandidate::questionId)
                .containsExactlyElementsOf(expected.subList(0, 3));
        assertThat(candidates.findCurrentActiveCandidates(5)).extracting(QuestionSelectionCandidate::questionId)
                .containsExactlyElementsOf(expected);
        assertThatThrownBy(() -> candidates.findCurrentActiveCandidates(0)).isInstanceOf(InvalidDataAccessApiUsageException.class);
        assertThat(snapshot()).isEqualTo(before);
    }

    @Test void emptyEligiblePoolIsAnEmptyReadWithoutCreatingOrImportingQuestions() {
        var before = snapshot();
        assertThat(candidates.findCurrentActiveCandidates(10)).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }
}
