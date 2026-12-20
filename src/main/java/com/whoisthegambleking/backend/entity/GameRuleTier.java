package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "game_rule_tiers", uniqueConstraints = @UniqueConstraint(columnNames = {"rule_set_id", "tier"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameRuleTier {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rule_set_id", nullable = false, updatable = false) private GameRuleSet ruleSet;
    @Column(nullable = false, updatable = false) private int tier;
    @Column(name = "question_count", nullable = false, updatable = false) private int questionCount;
    @Column(name = "answer_seconds", nullable = false, updatable = false) private int answerSeconds;

    GameRuleTier(GameRuleSet ruleSet, int tier, int questionCount, int answerSeconds, Instant now) {
        id = UuidCreator.getTimeOrderedEpoch(now);
        this.ruleSet = ruleSet;
        this.tier = tier;
        this.questionCount = questionCount;
        this.answerSeconds = answerSeconds;
    }
}
