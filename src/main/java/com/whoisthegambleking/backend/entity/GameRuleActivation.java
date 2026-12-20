package com.whoisthegambleking.backend.entity;

import com.whoisthegambleking.backend.enums.GameMode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "game_rule_activations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameRuleActivation {
    @Id
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16, updatable = false)
    private GameMode mode;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "rule_set_id")
    private GameRuleSet ruleSet;
    @Column(name = "activated_at")
    private Instant activatedAt;
    @Version
    @Column(nullable = false)
    private long revision;

    public void activate(GameRuleSet rules, Instant now) {
        ruleSet = Objects.requireNonNull(rules);
        activatedAt = Objects.requireNonNull(now);
    }
}
