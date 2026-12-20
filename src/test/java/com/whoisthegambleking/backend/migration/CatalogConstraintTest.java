package com.whoisthegambleking.backend.migration;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Exercises database constraints with real writes, without service validation. */
class CatalogConstraintTest {
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-12-05T10:00:00+07:00");
    private static final List<String> TABLES = List.of(
            "CATEGORIES", "SUBCATEGORIES", "QUESTIONS", "QUESTION_VERSIONS", "ADMIN_AUDIT_LOGS");

    private Connection connection;
    private long categoryId;
    private long subcategoryId;
    private long questionId;

    @BeforeEach
    void setUp() throws SQLException {
        String url = "jdbc:h2:mem:catalog-constraints-" + UUID.randomUUID();
        connection = DriverManager.getConnection(url, "sa", "");
        Flyway.configure().dataSource(url, "sa", "")
                .locations("classpath:db/migration/common", "classpath:db/migration/h2")
                .cleanDisabled(true).load().migrate();
        categoryId = insertId("INSERT INTO categories(code) VALUES (?)", "KNOWLEDGE");
        subcategoryId = insertId("INSERT INTO subcategories(category_id, code) VALUES (?, ?)", categoryId, "BASICS");
        questionId = insertQuestion("Q_CONSTRAINT_TEST");
        insertVersion(Map.of("version", 1));
    }

    @AfterEach
    void closeDatabase() throws SQLException {
        if (connection != null) connection.close();
    }

    @Test
    void rejectsDuplicateSourceId() throws SQLException {
        rejects("23505", () -> insertQuestion("Q_CONSTRAINT_TEST"));
    }

    @Test
    void rejectsDuplicateVersionWithDifferentInternalUuid() throws SQLException {
        rejects("23505", () -> insertVersion(Map.of("version", 1)));
    }

    @Test
    void rejectsDuplicateCategoryCode() throws SQLException {
        rejects("23505", () -> insertId("INSERT INTO categories(code) VALUES (?)", "KNOWLEDGE"));
    }

    @Test
    void rejectsDuplicateSubcategoryWithinSameCategory() throws SQLException {
        rejects("23505", () -> insertId("INSERT INTO subcategories(category_id, code) VALUES (?, ?)", categoryId, "BASICS"));
    }

    @Test
    void rejectsSubcategoryWithoutParentCategory() throws SQLException {
        rejects("23506", () -> insertId("INSERT INTO subcategories(category_id, code) VALUES (?, ?)", Long.MAX_VALUE, "ORPHAN"));
    }

    @Test
    void rejectsVersionWithoutParentQuestion() throws SQLException {
        rejects("23506", () -> insertVersion(Map.of("question_id", Long.MAX_VALUE)));
    }

    @Test
    void rejectsVersionWithoutCategory() throws SQLException {
        rejects("23506", () -> insertVersion(Map.of("category_id", Long.MAX_VALUE)));
    }

    @Test
    void rejectsVersionWithoutSubcategory() throws SQLException {
        rejects("23506", () -> insertVersion(Map.of("subcategory_id", Long.MAX_VALUE)));
    }

    @Test
    void rejectsExistingSubcategoryUnderWrongExistingCategory() throws SQLException {
        long otherCategory = insertId("INSERT INTO categories(code) VALUES (?)", "OTHER");
        rejects("23506", () -> insertVersion(Map.of("category_id", otherCategory)));
    }

    @Test
    void refusesToDeleteQuestionReferencedByVersions() throws SQLException {
        rejects("23503", () -> execute("DELETE FROM questions WHERE id = ?", questionId));
    }

    @ParameterizedTest
    @CsvSource({"0,1", "4,7", "1,0", "1,4", "2,3", "2,7", "3,6", "3,11", "3,-1"})
    void rejectsInconsistentTierDifficulty(int tier, int difficulty) throws SQLException {
        rejects("23513", () -> insertVersion(Map.of("tier", tier, "difficulty", difficulty)));
    }

    @ParameterizedTest
    @CsvSource({"1,1", "1,3", "2,4", "2,6", "3,7", "3,10"})
    void acceptsEveryTierBoundary(int tier, int difficulty) throws SQLException {
        insertVersion(Map.of("tier", tier, "difficulty", difficulty));
        try (var query = connection.prepareStatement("SELECT tier, difficulty FROM question_versions WHERE question_id = ? AND version = 2")) {
            query.setLong(1, questionId);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt("tier")).isEqualTo(tier);
                assertThat(rows.getInt("difficulty")).isEqualTo(difficulty);
                assertThat(rows.next()).isFalse();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"question_id", "tier", "difficulty", "correct_answer", "concept_key", "created_at"})
    void rejectsMissingRequiredVersionFields(String column) throws SQLException {
        rejects("23502", () -> insertVersion(Collections.singletonMap(column, null)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"question_text", "option_a", "option_b", "option_c", "option_d"})
    void rejectsBlankQuestionAndOptions(String column) throws SQLException {
        rejects("23513", () -> insertVersion(Map.of(column, "   ")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Invalid.key", "invalid..key", "invalid-key", ".invalid", "invalid."})
    void rejectsMalformedConceptKey(String conceptKey) throws SQLException {
        rejects("23513", () -> insertVersion(Map.of("concept_key", conceptKey)));
    }

    @Test
    void rejectsAnswerOutsideOriginalLabels() throws SQLException {
        rejects("23513", () -> insertVersion(Map.of("correct_answer", "E")));
    }

    @Test
    void rejectsUnknownQuestionStatus() throws SQLException {
        rejects("23513", () -> execute("UPDATE questions SET status = ? WHERE id = ?", "FINISHED", questionId));
    }

    @Test
    void rejectsNonpositiveVersionNumbers() throws SQLException {
        rejects("23513", () -> insertVersion(Map.of("version", 0)));
        rejects("23513", () -> execute("UPDATE questions SET current_version = 0 WHERE id = ?", questionId));
    }

    @Test
    void permitsDifferentQuestionsToShareConceptKey() throws SQLException {
        long otherQuestionId = insertQuestion("Q_SAME_CONCEPT");
        insertVersion(Map.of("question_id", otherQuestionId, "version", 1));
        try (var query = connection.createStatement();
             var rows = query.executeQuery("SELECT COUNT(DISTINCT question_id) FROM question_versions WHERE concept_key = 'knowledge.basic.count'")) {
            assertThat(rows.next()).isTrue();
            assertThat(rows.getInt(1)).isEqualTo(2);
        }
    }

    @Test
    void permitsSameSubcategoryCodeUnderDifferentCategories() throws SQLException {
        long otherCategory = insertId("INSERT INTO categories(code) VALUES (?)", "OTHER");
        long otherSubcategory = insertId("INSERT INTO subcategories(category_id, code) VALUES (?, ?)", otherCategory, "BASICS");
        assertThat(otherSubcategory).isNotEqualTo(subcategoryId);
        insertVersion(Map.of("category_id", otherCategory, "subcategory_id", otherSubcategory));
        assertThat(snapshot().get("SUBCATEGORIES")).hasSize(2);
    }

    private long insertQuestion(String sourceId) throws SQLException {
        return insertId("""
                INSERT INTO questions(source_id, status, current_version, created_at, updated_at)
                VALUES (?, 'DRAFT', 1, ?, ?)
                """, sourceId, NOW, NOW);
    }

    private void insertVersion(Map<String, Object> overrides) throws SQLException {
        var values = new LinkedHashMap<String, Object>();
        values.put("id", UUID.randomUUID());
        values.put("question_id", questionId);
        values.put("version", 2);
        values.put("tier", 1);
        values.put("difficulty", 1);
        values.put("category_id", categoryId);
        values.put("subcategory_id", subcategoryId);
        values.put("region", "VN");
        values.put("question_text", "How many items?");
        values.put("option_a", "One");
        values.put("option_b", "Two");
        values.put("option_c", "Three");
        values.put("option_d", "Four");
        values.put("correct_answer", "B");
        values.put("explanation", "There are two items.");
        values.put("concept_key", "knowledge.basic.count");
        values.put("content_hash", "a".repeat(64));
        values.put("created_at", NOW);
        values.putAll(overrides);
        // All column names are test constants, never external input.
        String columns = String.join(", ", values.keySet());
        String placeholders = String.join(", ", Collections.nCopies(values.size(), "?"));
        execute("INSERT INTO question_versions (" + columns + ") VALUES (" + placeholders + ")", values.values().toArray());
    }

    private void rejects(String expectedSqlState, ThrowingCallable write) throws SQLException {
        var before = snapshot();
        assertThatThrownBy(write).isInstanceOf(SQLException.class)
                .satisfies(error -> assertThat(((SQLException) error).getSQLState()).isEqualTo(expectedSqlState));
        assertThat(snapshot()).as("Rejected writes must not change existing rows").isEqualTo(before);
    }

    private long insertId(String sql, Object... parameters) throws SQLException {
        try (var query = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < parameters.length; i++) query.setObject(i + 1, parameters[i]);
            assertThat(query.executeUpdate()).isEqualTo(1);
            try (var keys = query.getGeneratedKeys()) {
                assertThat(keys.next()).isTrue();
                return keys.getLong(1);
            }
        }
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) query.setObject(i + 1, parameters[i]);
            assertThat(query.executeUpdate()).isEqualTo(1);
        }
    }

    private Map<String, List<Map<String, Object>>> snapshot() throws SQLException {
        var tables = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (String table : TABLES) {
            var snapshot = new ArrayList<Map<String, Object>>();
            try (var query = connection.createStatement();
                 var rows = query.executeQuery("SELECT * FROM " + table + " ORDER BY ID")) {
                var metadata = rows.getMetaData();
                while (rows.next()) {
                    var row = new LinkedHashMap<String, Object>();
                    for (int i = 1; i <= metadata.getColumnCount(); i++) row.put(metadata.getColumnLabel(i), rows.getObject(i));
                    snapshot.add(row);
                }
            }
            tables.put(table, snapshot);
        }
        return tables;
    }
}
