package com.whoisthegambleking.backend.entity;

import com.github.f4b6a3.uuid.UuidCreator;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** A new ID is a new immutable version. Activation is stored separately. */
@Entity
@Immutable
@Table(name = "game_rule_sets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GameRuleSet {
    @Id private UUID id;
    @Column(name = "system_key", length = 64, unique = true, updatable = false) private String systemKey;
    @Column(name = "question_count", nullable = false, updatable = false) private int questionCount;
    @Column(name = "presentation_seconds", nullable = false, updatable = false) private int presentationSeconds;
    @Column(name = "inactivity_seconds", nullable = false, updatable = false) private int inactivitySeconds;
    @Column(name = "max_per_subcategory", nullable = false, updatable = false) private int maxPerSubcategory;
    @Column(name = "timed_allowed", nullable = false, updatable = false) private boolean timedAllowed;
    @Column(name = "untimed_allowed", nullable = false, updatable = false) private boolean untimedAllowed;
    @Column(name = "default_timer_enabled", nullable = false, updatable = false) private boolean defaultTimerEnabled;
    @Column(name = "created_at", nullable = false, updatable = false) private Instant createdAt;
    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "ruleSet", cascade = CascadeType.PERSIST)
    @OrderBy("tier ASC")
    @Immutable
    private List<GameRuleTier> tiers = new ArrayList<>();
    @Getter(AccessLevel.NONE)
    @OneToMany(mappedBy = "ruleSet", cascade = CascadeType.PERSIST)
    @OrderBy("questionNumber ASC")
    @Immutable
    private List<GameRuleLevel> levels = new ArrayList<>();

    // The owning service validates the complete definition before constructing it.
    public GameRuleSet(GameRuleRequest rules, Instant now) {
        this(rules, now, null);
    }

    public GameRuleSet(GameRuleRequest rules, Instant now, String systemKey) {
        id = UuidCreator.getTimeOrderedEpoch(now);
        this.systemKey = systemKey;
        createdAt = now;
        questionCount = rules.levels().size();
        presentationSeconds = rules.presentationSeconds();
        inactivitySeconds = rules.inactivitySeconds();
        maxPerSubcategory = rules.maxPerSubcategory();
        timedAllowed = rules.timedAllowed();
        untimedAllowed = rules.untimedAllowed();
        defaultTimerEnabled = rules.defaultTimerEnabled();
        for (int index = 0; index < rules.tiers().size(); index++) {
            var tier = rules.tiers().get(index);
            tiers.add(new GameRuleTier(this, index + 1, tier.questionCount(), tier.answerSeconds(), now));
        }
        for (int index = 0; index < rules.levels().size(); index++) {
            var level = rules.levels().get(index);
            levels.add(new GameRuleLevel(this, index + 1, level.score(), level.guaranteed(), now));
        }
    }

    public List<GameRuleTier> getTiers() { return Collections.unmodifiableList(tiers); }
    public List<GameRuleLevel> getLevels() { return Collections.unmodifiableList(levels); }
}
