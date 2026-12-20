package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.QuestionImportRequest;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "question_versions", uniqueConstraints = @UniqueConstraint(columnNames = {"question_id", "version"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class QuestionVersion {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "question_id", nullable = false)
    private Question question;
    @Column(nullable = false)
    private int version;
    @Column(nullable = false)
    private int tier;
    @Column(nullable = false)
    private int difficulty;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "category_id", nullable = false)
    private Category category;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "subcategory_id", nullable = false)
    private Subcategory subcategory;
    @Column(nullable = false, length = 50)
    private String region;
    @Column(name = "question_text", nullable = false, length = 4000)
    private String questionText;
    @Column(name = "option_a", nullable = false, length = 1000)
    private String optionA;
    @Column(name = "option_b", nullable = false, length = 1000)
    private String optionB;
    @Column(name = "option_c", nullable = false, length = 1000)
    private String optionC;
    @Column(name = "option_d", nullable = false, length = 1000)
    private String optionD;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 1, columnDefinition = "char(1)")
    private String correctAnswer;
    @Column(nullable = false, length = 8000)
    private String explanation;
    @Column(nullable = false, length = 200)
    private String conceptKey;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 64, columnDefinition = "char(64)")
    private String contentHash;
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public QuestionVersion(Question question, Category category, Subcategory subcategory,
                           QuestionImportRequest data, String contentHash, Instant now) {
        this.id = UuidCreator.getTimeOrderedEpoch(now);
        this.question = question;
        this.version = question.getCurrentVersion();
        this.tier = data.tier();
        this.difficulty = data.difficulty();
        this.category = category;
        this.subcategory = subcategory;
        this.region = data.region();
        this.questionText = data.question();
        this.optionA = data.options().get("A");
        this.optionB = data.options().get("B");
        this.optionC = data.options().get("C");
        this.optionD = data.options().get("D");
        this.correctAnswer = data.correctAnswer();
        this.explanation = data.explanation();
        this.conceptKey = data.conceptKey();
        this.contentHash = contentHash;
        this.createdAt = now;
    }
}
