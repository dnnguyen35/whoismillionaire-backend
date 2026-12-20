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
@Table(name = "game_rule_levels", uniqueConstraints = @UniqueConstraint(columnNames = {"rule_set_id", "question_number"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameRuleLevel {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rule_set_id", nullable = false, updatable = false) private GameRuleSet ruleSet;
    @Column(name = "question_number", nullable = false, updatable = false) private int questionNumber;
    @Column(nullable = false, updatable = false) private long score;
    @Column(nullable = false, updatable = false) private boolean guaranteed;

    GameRuleLevel(GameRuleSet ruleSet, int questionNumber, long score, boolean guaranteed, Instant now) {
        id = UuidCreator.getTimeOrderedEpoch(now);
        this.ruleSet = ruleSet;
        this.questionNumber = questionNumber;
        this.score = score;
        this.guaranteed = guaranteed;
    }
}
