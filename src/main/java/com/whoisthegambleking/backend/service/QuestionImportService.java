package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.enums.ErrorCode;
import com.whoisthegambleking.backend.enums.QuestionStatus;
import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.ImportReport;
import com.whoisthegambleking.backend.entity.*;
import com.whoisthegambleking.backend.exception.AppException;
import com.whoisthegambleking.backend.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.*;

@Service
public class QuestionImportService {
    private final QuestionRepository questions;
    private final QuestionVersionRepository versions;
    private final CategoryRepository categories;
    private final SubcategoryRepository subcategories;
    private final AdminAuditLogRepository audits;
    private final QuestionImportValidator validator;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    public QuestionImportService(QuestionRepository questions, QuestionVersionRepository versions,
                                 CategoryRepository categories, SubcategoryRepository subcategories,
                                 AdminAuditLogRepository audits, QuestionImportValidator validator, Clock clock) {
        this.questions = questions;
        this.versions = versions;
        this.categories = categories;
        this.subcategories = subcategories;
        this.audits = audits;
        this.validator = validator;
        this.clock = clock;
    }

    @Transactional
    public ImportReport importJson(byte[] file, boolean preview, String actorId) {
        if (file.length > 10 * 1024 * 1024)
            throw new AppException(ErrorCode.FILE_TOO_LARGE);
        List<QuestionImportRequest> rows;
        try {
            rows = json.readerForListOf(QuestionImportRequest.class).readValue(file);
        } catch (tools.jackson.core.JacksonException e) {
            throw new AppException(ErrorCode.INVALID_JSON);
        }
        return apply(rows, preview, actorId, true);
    }

    @Transactional
    public ImportReport update(String sourceId, QuestionImportRequest row, String actorId) {
        if (!Objects.equals(sourceId, row.id()))
            throw new AppException(ErrorCode.QUESTION_ID_MISMATCH);
        questions.findLockedBySourceId(sourceId).orElseThrow(() ->
                new AppException(ErrorCode.QUESTION_NOT_FOUND));
        return apply(List.of(row), false, actorId, false);
    }

    private ImportReport apply(List<QuestionImportRequest> rows, boolean preview, String actorId, boolean activate) {
        var errors = validator.validate(rows);
        if (!errors.isEmpty())
            return new ImportReport(preview, false, rows == null ? 0 : rows.size(), 0, 0, 0, errors);

        // Stable lock order prevents imports containing the same IDs in different orders
        // from deadlocking each other. Concurrent new IDs are protected by DB uniqueness.
        var normalized = rows.stream().map(validator::normalized)
                .sorted(Comparator.comparing(QuestionImportRequest::id)).toList();
        var categoryCache = new HashMap<String, Category>();
        var subcategoryCache = new HashMap<String, Subcategory>();
        int created = 0, updated = 0, skipped = 0;
        for (var row : normalized) {
            String hash = hash(row);
            Optional<Question> existing = preview ? questions.findBySourceId(row.id()) : questions.findLockedBySourceId(row.id());
            Question question = existing.orElse(null);
            if (question != null) {
                var current = versions.findByQuestionIdAndVersion(question.getId(), question.getCurrentVersion())
                        .orElseThrow(() -> new IllegalStateException("Question has no current version"));
                if (current.getContentHash().equals(hash)) {
                    if (activate && question.getStatus() != QuestionStatus.ACTIVE) {
                        updated++;
                        if (!preview) question.changeStatus(QuestionStatus.ACTIVE, clock.instant());
                    } else {
                        skipped++;
                    }
                    continue;
                }
                updated++;
            } else {
                created++;
            }
            if (preview) continue;

            var category = categoryCache.computeIfAbsent(row.category(), code ->
                    categories.findByCode(code).orElseGet(() -> categories.save(new Category(code))));
            String subKey = row.category() + ":" + row.subcategory();
            var subcategory = subcategoryCache.computeIfAbsent(subKey, key ->
                    subcategories.findByCategoryIdAndCode(category.getId(), row.subcategory())
                            .orElseGet(() -> subcategories.save(new Subcategory(category, row.subcategory()))));
            if (question == null) {
                question = questions.save(new Question(row.id(), clock.instant()));
            } else {
                question.nextVersion(clock.instant());
            }
            versions.save(new QuestionVersion(question, category, subcategory, row, hash, clock.instant()));
            if (activate) question.changeStatus(QuestionStatus.ACTIVE, clock.instant());
        }
        if (!preview) {
            versions.flush();
            audits.save(new AdminAuditLog(actorId, "QUESTION_IMPORT", null,
                    "created=" + created + ",updated=" + updated + ",skipped=" + skipped, clock.instant()));
        }
        return new ImportReport(preview, !preview, rows.size(), created, updated, skipped, List.of());
    }

    private String hash(QuestionImportRequest row) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(row)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
