package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.QuestionMapper;
import com.whoisthegambleking.backend.repository.AdminAuditLogRepository;
import com.whoisthegambleking.backend.repository.CategoryRepository;
import com.whoisthegambleking.backend.repository.QuestionRepository;
import com.whoisthegambleking.backend.repository.QuestionVersionRepository;
import com.whoisthegambleking.backend.repository.SubcategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mapstruct.factory.Mappers;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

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
class QuestionServiceTest {
    @Mock private QuestionRepository questions;
    @Mock private QuestionVersionRepository versions;
    @Mock private CategoryRepository categories;
    @Mock private SubcategoryRepository subcategories;
    @Mock private AdminAuditLogRepository audits;
    private QuestionService service;

    @BeforeEach
    void setUp() {
        service = new QuestionService(questions, versions, categories, subcategories, audits,
                Mappers.getMapper(QuestionMapper.class), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void returnsCurrentAndExplicitHistoricalVersionsAsDtos() {
        var question = question();
        var old = version(question, "0".repeat(64));
        question.nextVersion(NOW);
        var current = version(question, "1".repeat(64));
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(question));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(old));
        when(versions.findByQuestionIdAndVersion(30L, 2)).thenReturn(Optional.of(current));

        var latest = service.get("Q00001", null);
        assertThat(latest.internalId()).isEqualTo(30);
        assertThat(latest.id()).isEqualTo("Q00001");
        assertThat(latest.version()).isEqualTo(2);
        assertThat(latest.category()).isEqualTo("VIETNAMESE_GAMES");
        assertThat(latest.options()).containsEntry("B", "3 lá");
        assertThat(service.get("Q00001", 1).version()).isEqualTo(1);
    }

    @Test
    void missingQuestionAndVersionProduceDifferentNotFoundCodes() {
        assertThatThrownBy(() -> service.get("missing", null))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.QUESTION_NOT_FOUND));
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(question()));
        assertThatThrownBy(() -> service.get("Q00001", 99))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.QUESTION_VERSION_NOT_FOUND));
    }

    @Test
    void statusChangeLocksQuestionAndAuditsActualChange() {
        var question = question();
        when(questions.findLockedBySourceId("Q00001")).thenReturn(Optional.of(question));
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(question));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(version(question, "0".repeat(64))));
        var result = service.changeStatus("Q00001", QuestionStatus.ACTIVE, "admin");
        assertThat(result.status()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(question.getUpdatedAt()).isEqualTo(NOW);
        verify(audits).save(any());
        verify(versions, never()).save(any());
    }

    @Test
    void sameStatusDoesNotCreateAuditOrVersion() {
        var question = question();
        when(questions.findLockedBySourceId("Q00001")).thenReturn(Optional.of(question));
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(question));
        when(versions.findByQuestionIdAndVersion(30L, 1)).thenReturn(Optional.of(version(question, "0".repeat(64))));
        assertThat(service.changeStatus("Q00001", QuestionStatus.DRAFT, "admin").status()).isEqualTo(QuestionStatus.DRAFT);
        verifyNoInteractions(audits);
        verify(versions, never()).save(any());
    }

    @Test
    void missingStatusTargetDoesNotWriteAudit() {
        assertThatThrownBy(() -> service.changeStatus("missing", QuestionStatus.DISABLED, "admin"))
                .isInstanceOf(AppException.class);
        verifyNoInteractions(audits, versions);
    }

    @ParameterizedTest
    @CsvSource({"-1,20,sourceId,asc", "0,0,sourceId,asc", "0,101,sourceId,asc",
            "0,20,correctAnswer,asc", "0,20,sourceId,random"})
    void invalidPaginationAndSortingAreRejectedBeforeQuery(int page, int size, String sort, String direction) {
        assertThatThrownBy(() -> service.search(null, null, null, null, null, null, null, page, size, sort, direction))
                .isInstanceOf(AppException.class)
                .satisfies(e -> assertThat(((AppException) e).getErrorCode()).isEqualTo(ErrorCode.INVALID_FILTER));
        verifyNoInteractions(versions);
    }

    @Test
    void invalidTierDifficultyAndExcessiveFilterAreRejected() {
        assertThatThrownBy(() -> search(0, 1, null)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> search(1, 11, null)).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> search(1, 1, "x".repeat(201))).isInstanceOf(AppException.class);
        verifyNoInteractions(versions);
    }

    @Test
    void searchUsesBoundedPageAndAllowedSortAndMapsResults() {
        var version = version(question(), "0".repeat(64));
        when(versions.findAll(org.mockito.ArgumentMatchers.<Specification<QuestionVersion>>any(), any(Pageable.class)))
                .thenAnswer(call -> new PageImpl<>(List.of(version), call.getArgument(1), 21));
        var result = service.search("Ba cây", "VIETNAMESE_GAMES", "BA_CAY", "ba_cay.deal.hand_size",
                1, 1, QuestionStatus.DRAFT, 1, 20, "difficulty", "desc");
        assertThat(result.page()).isEqualTo(1);
        assertThat(result.totalElements()).isEqualTo(21);
        assertThat(result.content()).singleElement().satisfies(q -> assertThat(q.id()).isEqualTo("Q00001"));
        var page = ArgumentCaptor.forClass(Pageable.class);
        verify(versions).findAll(org.mockito.ArgumentMatchers.<Specification<QuestionVersion>>any(), page.capture());
        assertThat(page.getValue().getSort().getOrderFor("difficulty").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void versionHistoryIsPaginatedAndNewestFirst() {
        when(questions.findBySourceId("Q00001")).thenReturn(Optional.of(question()));
        when(versions.findAll(org.mockito.ArgumentMatchers.<Specification<QuestionVersion>>any(), any(Pageable.class)))
                .thenReturn(Page.empty());
        assertThat(service.versions("Q00001", 0, 10).content()).isEmpty();
        var page = ArgumentCaptor.forClass(Pageable.class);
        verify(versions).findAll(org.mockito.ArgumentMatchers.<Specification<QuestionVersion>>any(), page.capture());
        assertThat(page.getValue().getSort().getOrderFor("version").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void catalogReturnsSubcategoriesUnderTheirParent() {
        var category = category();
        when(categories.findAll(Sort.by("code"))).thenReturn(List.of(category));
        when(subcategories.findAll()).thenReturn(List.of(subcategory(category)));
        var catalog = service.categories();
        assertThat(catalog).singleElement().satisfies(c -> {
            assertThat(c.code()).isEqualTo("VIETNAMESE_GAMES");
            assertThat(c.subcategories()).singleElement().satisfies(s -> assertThat(s.code()).isEqualTo("BA_CAY"));
        });
    }

    private void search(Integer tier, Integer difficulty, String text) {
        service.search(text, null, null, null, tier, difficulty, null, 0, 20, "sourceId", "asc");
    }
}
