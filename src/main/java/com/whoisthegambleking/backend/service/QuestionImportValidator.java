package com.whoisthegambleking.backend.service;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.dto.response.ImportReport.ImportError;
import org.springframework.stereotype.Component;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

@Component
public class QuestionImportValidator {
    public static final int MAX_QUESTIONS = 10_000;
    private static final Set<String> LABELS = Set.of("A", "B", "C", "D");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CONCEPT = Pattern.compile("[a-z0-9_]+(?:\\.[a-z0-9_]+)*");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_\\-]+");

    public List<ImportError> validate(List<QuestionImportRequest> rows) {
        var errors = new ArrayList<ImportError>();
        if (rows == null || rows.isEmpty() || rows.size() > MAX_QUESTIONS) {
            errors.add(new ImportError(-1, null, "file", "Provide between 1 and 10000 questions"));
            return errors;
        }
        var ids = new HashSet<String>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (row == null) {
                errors.add(new ImportError(i, null, "item", "Question must not be null"));
                continue;
            }
            text(errors, i, row.id(), "id", row.id(), 100);
            if (row.id() != null && !ids.add(normalize(row.id()))) {
                error(errors, i, row.id(), "id", "Duplicate source ID");
            }
            text(errors, i, row.id(), "category", row.category(), 100);
            text(errors, i, row.id(), "subcategory", row.subcategory(), 100);
            text(errors, i, row.id(), "region", row.region(), 50);
            text(errors, i, row.id(), "question", row.question(), 4000);
            text(errors, i, row.id(), "explanation", row.explanation(), 8000);
            text(errors, i, row.id(), "conceptKey", row.conceptKey(), 200);
            if (row.category() != null && !CODE.matcher(normalize(row.category())).matches())
                error(errors, i, row.id(), "category", "Invalid category code");
            if (row.subcategory() != null && !CODE.matcher(normalize(row.subcategory())).matches())
                error(errors, i, row.id(), "subcategory", "Invalid subcategory code");
            if (row.conceptKey() != null && !CONCEPT.matcher(normalize(row.conceptKey())).matches())
                error(errors, i, row.id(), "conceptKey", "Use lowercase segments separated by dots");
            if (row.tier() == null || row.difficulty() == null || !validTier(row.tier(), row.difficulty()))
                error(errors, i, row.id(), "difficulty", "Tier 1: 1-3; tier 2: 4-6; tier 3: 7-10");
            if (!LABELS.contains(row.correctAnswer() == null ? "" : row.correctAnswer()))
                error(errors, i, row.id(), "correctAnswer", "Expected A, B, C or D");
            if (row.options() == null || !row.options().keySet().equals(LABELS)) {
                error(errors, i, row.id(), "options", "Provide exactly A, B, C and D");
            } else {
                var distinct = new HashSet<String>();
                for (String label : List.of("A", "B", "C", "D")) {
                    String option = row.options().get(label);
                    text(errors, i, row.id(), "options." + label, option, 1000);
                    if (option != null && !distinct.add(normalize(option).toLowerCase(Locale.ROOT)))
                        error(errors, i, row.id(), "options." + label, "Options must be distinct after whitespace normalization");
                }
            }
        }
        return errors;
    }

    public QuestionImportRequest normalized(QuestionImportRequest q) {
        var options = new LinkedHashMap<String, String>();
        for (String label : List.of("A", "B", "C", "D")) options.put(label, normalize(q.options().get(label)));
        return new QuestionImportRequest(normalize(q.id()), q.tier(), q.difficulty(), normalize(q.category()),
                normalize(q.subcategory()), normalize(q.region()), normalize(q.question()), options,
                q.correctAnswer(), normalize(q.explanation()), normalize(q.conceptKey()));
    }

    private boolean validTier(int tier, int difficulty) {
        return (tier == 1 && difficulty >= 1 && difficulty <= 3)
                || (tier == 2 && difficulty >= 4 && difficulty <= 6)
                || (tier == 3 && difficulty >= 7 && difficulty <= 10);
    }

    public static String normalize(String value) {
        return WHITESPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFC)).replaceAll(" ").strip();
    }

    private void text(List<ImportError> errors, int index, String id, String field, String value, int max) {
        if (value == null || normalize(value).isEmpty() || value.length() > max)
            error(errors, index, id, field, "Required nonblank text, maximum " + max + " characters");
    }

    private void error(List<ImportError> errors, int index, String id, String field, String message) {
        errors.add(new ImportError(index, id, field, message));
    }
}
