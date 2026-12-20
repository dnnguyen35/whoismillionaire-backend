package com.whoisthegambleking.backend.support;

import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.Question;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Map;

public final class QuestionFixtures {
    public static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    private QuestionFixtures() {}

    public static QuestionImportRequest row() {
        return row("Q00001", "Trong Ba cây, mỗi người được chia bao nhiêu lá?");
    }

    public static QuestionImportRequest row(String id, String text) {
        return new QuestionImportRequest(id, 1, 1, "VIETNAMESE_GAMES", "BA_CAY", "VN", text,
                Map.of("A", "5 lá", "B", "3 lá", "C", "2 lá", "D", "4 lá"),
                "B", "Mỗi người nhận ba lá.", "ba_cay.deal.hand_size");
    }

    public static Category category() {
        var category = new Category("VIETNAMESE_GAMES");
        ReflectionTestUtils.setField(category, "id", 10L);
        return category;
    }

    public static Subcategory subcategory(Category category) {
        var subcategory = new Subcategory(category, "BA_CAY");
        ReflectionTestUtils.setField(subcategory, "id", 20L);
        return subcategory;
    }

    public static Question question() {
        var question = new Question("Q00001", NOW);
        ReflectionTestUtils.setField(question, "id", 30L);
        return question;
    }

    public static QuestionVersion version(Question question, String hash) {
        var category = category();
        return new QuestionVersion(question, category, subcategory(category), row(), hash, NOW);
    }
}
