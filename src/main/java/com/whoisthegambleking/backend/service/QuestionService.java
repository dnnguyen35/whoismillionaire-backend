package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.dto.response.*;
import com.whoisthegambleking.backend.entity.*;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.mapper.QuestionMapper;
import com.whoisthegambleking.backend.repository.*;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class QuestionService {
    private final QuestionRepository questions;
    private final QuestionVersionRepository versions;
    private final CategoryRepository categories;
    private final SubcategoryRepository subcategories;
    private final AdminAuditLogRepository audits;
    private final QuestionMapper mapper;
    private final Clock clock;

    public QuestionService(QuestionRepository questions, QuestionVersionRepository versions,
                           CategoryRepository categories, SubcategoryRepository subcategories,
                           AdminAuditLogRepository audits, QuestionMapper mapper, Clock clock) {
        this.questions = questions;
        this.versions = versions;
        this.categories = categories;
        this.subcategories = subcategories;
        this.audits = audits;
        this.mapper = mapper;
        this.clock = clock;
    }

    public PageResponse<QuestionResponse> search(String text, String category, String subcategory,
            String conceptKey, Integer tier, Integer difficulty, QuestionStatus status,
            int page, int size, String sort, String direction) {
        validatePage(page, size);
        String sortField = switch (sort) {
            case "sourceId" -> "question.sourceId";
            case "tier", "difficulty", "createdAt" -> sort;
            default -> throw badFilter("Unsupported sort field");
        };
        if (!Set.of("asc", "desc").contains(direction)) throw badFilter("Direction must be asc or desc");
        if (tier != null && (tier < 1 || tier > 3)) throw badFilter("Tier must be 1-3");
        if (difficulty != null && (difficulty < 1 || difficulty > 10)) throw badFilter("Difficulty must be 1-10");
        for (String value : Arrays.asList(text, category, subcategory, conceptKey))
            if (value != null && value.length() > 200) throw badFilter("Filter exceeds 200 characters");
        Specification<QuestionVersion> spec = (root, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            predicates.add(cb.equal(root.get("version"), root.get("question").get("currentVersion")));
            if (text != null && !text.isBlank()) {
                String escaped = text.toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                predicates.add(cb.like(cb.lower(root.get("questionText")), "%" + escaped + "%", '\\'));
            }
            if (category != null) predicates.add(cb.equal(root.get("category").get("code"), category));
            if (subcategory != null) predicates.add(cb.equal(root.get("subcategory").get("code"), subcategory));
            if (conceptKey != null) predicates.add(cb.equal(root.get("conceptKey"), conceptKey));
            if (tier != null) predicates.add(cb.equal(root.get("tier"), tier));
            if (difficulty != null) predicates.add(cb.equal(root.get("difficulty"), difficulty));
            if (status != null) predicates.add(cb.equal(root.get("question").get("status"), status));
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        var order = Sort.by(Sort.Direction.fromString(direction), sortField).and(Sort.by("question.sourceId"));
        return PageResponse.from(versions.findAll(spec, PageRequest.of(page, size, order)).map(mapper::toResponse));
    }

    public QuestionResponse get(String sourceId, Integer version) {
        var question = getQuestion(sourceId);
        return mapper.toResponse(versions.findByQuestionIdAndVersion(question.getId(),
                        version == null ? question.getCurrentVersion() : version)
                .orElseThrow(() -> new AppException(ErrorCode.QUESTION_VERSION_NOT_FOUND)));
    }

    public PageResponse<QuestionResponse> versions(String sourceId, int page, int size) {
        validatePage(page, size);
        long questionId = getQuestion(sourceId).getId();
        Specification<QuestionVersion> spec = (root, query, cb) -> cb.equal(root.get("question").get("id"), questionId);
        return PageResponse.from(versions.findAll(spec, PageRequest.of(page, size, Sort.by("version").descending())).map(mapper::toResponse));
    }

    @Transactional
    public QuestionResponse changeStatus(String sourceId, QuestionStatus status, String actorId) {
        var question = questions.findLockedBySourceId(sourceId).orElseThrow(() ->
                new AppException(ErrorCode.QUESTION_NOT_FOUND));
        var previous = question.getStatus();
        if (previous != status) {
            question.changeStatus(status, clock.instant());
            audits.save(new AdminAuditLog(actorId, "QUESTION_STATUS_CHANGED", sourceId,
                    previous + " -> " + status, clock.instant()));
        }
        return get(sourceId, null);
    }

    public List<CategoryResponse> categories() {
        var subs = subcategories.findAll();
        return categories.findAll(Sort.by("code")).stream().map(category -> mapper.toCategoryResponse(
                category, subs.stream()
                .filter(s -> s.getCategory().getId().equals(category.getId()))
                .sorted(Comparator.comparing(Subcategory::getCode))
                .toList())).toList();
    }

    private Question getQuestion(String sourceId) {
        return questions.findBySourceId(sourceId).orElseThrow(() ->
                new AppException(ErrorCode.QUESTION_NOT_FOUND));
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw badFilter("Page must be nonnegative and size between 1 and 100");
    }

    private AppException badFilter(String message) {
        return new AppException(ErrorCode.INVALID_FILTER, message);
    }
}
