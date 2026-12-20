package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.CategoryRepository;
import com.whoisthegambleking.backend.repository.QuestionRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.SubcategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static com.whoisthegambleking.backend.support.QuestionFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QuestionImportServiceTest {
    @Mock private QuestionRepository questions;
    @Mock private QuestionVersionRepository versions;
    @Mock private CategoryRepository categories;
    @Mock private SubcategoryRepository subcategories;
    @Mock private AdminAuditLogRepository audits;
    private QuestionImportService service;
    private final JsonMapper json = JsonMapper.builder().build();

    @BeforeEach
    void setUp() {
        service = new QuestionImportService(questions, versions, categories, subcategories,
                audits, new QuestionImportValidator(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void previewCountsNewQuestionWithoutWritingAnything() {
        var report = service.importJson(bytes(List.of(row())), true, "admin");
        assertThat(report.preview()).isTrue();
        assertThat(report.applied()).isFalse();
        assertThat(report.created()).isEqualTo(1);
        assertThat(report.updated()).isZero();
        assertThat(report.skipped()).isZero();
        verify(questions, never()).save(any());
        verifyNoInteractions(versions, categories, subcategories, audits);
    }

    @Test
    void invalidFileRejectsEntireBatchBeforeDatabaseAccess() {
        var report = service.importJson(bytes(List.of(row(), row("Q2", " "))), false, "admin");
        assertThat(report.applied()).isFalse();
        assertThat(report.errors()).anyMatch(e -> e.index() == 1 && e.field().equals("question"));
        assertThat(report.created()).isZero();
        verifyNoInteractions(questions, versions, categories, subcategories, audits);
    }

    @Test
    void createsActiveQuestionCatalogVersionAndAudit() {
        stubNewCatalog();
        when(questions.save(any())).thenAnswer(call -> {
            Question question = call.getArgument(0);
            ReflectionTestUtils.setField(question, "id", 30L);
            return question;
        });
        var report = service.importJson(bytes(List.of(row())), false, "admin");
        assertThat(report.applied()).isTrue();
        assertThat(report.created()).isEqualTo(1);
        var version = ArgumentCaptor.forClass(QuestionVersion.class);
        verify(versions).save(version.capture());
        assertThat(version.getValue().getQuestion().getSourceId()).isEqualTo("Q00001");
        assertThat(version.getValue().getQuestion().getId()).isEqualTo(30L);
        assertThat(version.getValue().getQuestion().getStatus()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(version.getValue().getVersion()).isEqualTo(1);
        assertThat(version.getValue().getCorrectAnswer()).isEqualTo("B");
        assertThat(version.getValue().getCreatedAt()).isEqualTo(NOW);
        assertThat(version.getValue().getContentHash()).hasSize(64);
        verify(audits).save(any());
    }

    @Test
    void repeatedNormalizedContentSkipsWithoutCreatingVersionOrChangingActiveStatus() {
        var q = question();
        q.changeStatus(QuestionStatus.ACTIVE, NOW);
        var normalized = new QuestionImportValidator().normalized(row());
        String hash = sha(bytes(normalized));
        when(questions.findLockedBySourceId("Q00001")).thenReturn(Optional.of(q));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(version(q, hash)));
        var report = service.importJson(bytes(List.of(row(" Q00001 ", "  " + row().question() + "  "))), false, "admin");
        assertThat(report.skipped()).isEqualTo(1);
        assertThat(q.getCurrentVersion()).isEqualTo(1);
        assertThat(q.getStatus()).isEqualTo(QuestionStatus.ACTIVE);
        verify(versions, never()).save(any());
        verifyNoInteractions(categories, subcategories);
    }

    @Test
    void changedContentCreatesNextVersionAndLeavesOldVersionUntouched() {
        var q = question();
        q.changeStatus(QuestionStatus.ACTIVE, NOW);
        var old = version(q, "0".repeat(64));
        when(questions.findLockedBySourceId("Q00001")).thenReturn(Optional.of(q));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(old));
        stubExistingCatalog();
        var report = service.importJson(bytes(List.of(row("Q00001", "Nội dung mới?"))), false, "admin");
        assertThat(report.updated()).isEqualTo(1);
        assertThat(q.getCurrentVersion()).isEqualTo(2);
        assertThat(q.getStatus()).isEqualTo(QuestionStatus.ACTIVE);
        var captor = ArgumentCaptor.forClass(QuestionVersion.class);
        verify(versions).save(captor.capture());
        assertThat(captor.getValue().getVersion()).isEqualTo(2);
        assertThat(captor.getValue().getQuestionText()).isEqualTo("Nội dung mới?");
        assertThat(old.getVersion()).isEqualTo(1);
        assertThat(old.getQuestionText()).isEqualTo(row().question());
    }

    @Test
    void previewCountsActivationWithoutWritesAndCommitActivatesWithoutAnotherVersion() {
        var q = question();
        String hash = sha(bytes(new QuestionImportValidator().normalized(row())));
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(q));
        when(questions.findLockedBySourceId("Q00001")).thenReturn(Optional.of(q));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(version(q, hash)));

        var preview = service.importJson(bytes(List.of(row())), true, "admin");
        assertThat(preview.updated()).isEqualTo(1);
        assertThat(preview.skipped()).isZero();
        assertThat(q.getStatus()).isEqualTo(QuestionStatus.DRAFT);
        verifyNoInteractions(audits);

        var committed = service.importJson(bytes(List.of(row())), false, "admin");
        assertThat(committed.updated()).isEqualTo(preview.updated());
        assertThat(committed.applied()).isTrue();
        assertThat(q.getStatus()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(q.getCurrentVersion()).isEqualTo(1);
        verify(versions, never()).save(any());
        verifyNoInteractions(categories, subcategories);
    }

    @Test
    void changedPreviewDoesNotChangeExistingQuestion() {
        var q = question();
        q.changeStatus(QuestionStatus.ACTIVE, NOW);
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(q));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(version(q, "0".repeat(64))));
        var report = service.importJson(bytes(List.of(row("Q00001", "Nội dung khác?"))), true, "admin");
        assertThat(report.updated()).isEqualTo(1);
        assertThat(q.getCurrentVersion()).isEqualTo(1);
        assertThat(q.getStatus()).isEqualTo(QuestionStatus.ACTIVE);
        verify(versions, never()).save(any());
        verifyNoInteractions(categories, subcategories, audits);
    }

    @Test
    void malformedUnknownDuplicateAndTrailingJsonAreRejected() {
        String valid = json.writeValueAsString(List.of(row()));
        for (String input : List.of("not json", "{}", valid + " []",
                valid.replace("\"tier\":1", "\"tier\":1,\"tier\":2"),
                valid.replace("\"tier\":1", "\"tier\":1,\"unexpected\":true"),
                valid.replace("\"tier\":1", "\"tier\":1.5"))) {
            assertThatThrownBy(() -> service.importJson(input.getBytes(StandardCharsets.UTF_8), false, "admin"))
                    .isInstanceOf(AppException.class)
                    .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_JSON));
        }
        verifyNoInteractions(questions, versions, categories, subcategories, audits);
    }

    @Test
    void oversizedUploadIsRejectedBeforeParsingOrDatabaseAccess() {
        assertThatThrownBy(() -> service.importJson(new byte[10 * 1024 * 1024 + 1], false, "admin"))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getStatus().value()).isEqualTo(413));
        verifyNoInteractions(questions, versions, categories, subcategories, audits);
    }

    @Test
    void updateRejectsMismatchedOrMissingSourceId() {
        assertThatThrownBy(() -> service.update("OTHER", row(), "admin"))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.QUESTION_ID_MISMATCH));
        assertThatThrownBy(() -> service.update("Q00001", row(), "admin"))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getStatus().value()).isEqualTo(404));
        verifyNoInteractions(versions, categories, subcategories, audits);
    }

    private void stubNewCatalog() {
        when(categories.save(any(Category.class))).thenReturn(category());
        when(subcategories.save(any(Subcategory.class))).thenReturn(subcategory(category()));
    }

    private void stubExistingCatalog() {
        when(categories.findByCode("VIETNAMESE_GAMES")).thenReturn(Optional.of(category()));
        when(subcategories.findByCategoryIdAndCode(10L, "BA_CAY")).thenReturn(Optional.of(subcategory(category())));
    }

    private byte[] bytes(Object value) { return json.writeValueAsBytes(value); }

    private String sha(byte[] value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
