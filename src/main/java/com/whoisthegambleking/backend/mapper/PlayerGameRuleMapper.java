package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GameLifelineAvailabilityResponse;
import com.whoisthegambleking.backend.dto.response.PlayerGameRulesResponse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.enums.GameLifeline;
import java.time.Instant;
import java.util.List;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, uses = GameRuleMapper.class,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PlayerGameRuleMapper {
    PlayerGameRulesResponse toRules(GameRuleSet rules, PlayerGameRulesResponse.PayoutRules payouts,
                                    List<PlayerGameRulesResponse.LifelineRule> lifelines);

    @Mapping(target = "correctAnswer", constant = "LEVEL_TOTAL")
    @Mapping(target = "wrongAnswer", constant = "GUARANTEED_SCORE")
    @Mapping(target = "timeout", constant = "GUARANTEED_SCORE")
    @Mapping(target = "stop", constant = "CURRENT_SCORE")
    @Mapping(target = "abandon", constant = "GUARANTEED_SCORE")
    @Mapping(target = "inactivity", constant = "GUARANTEED_SCORE")
    PlayerGameRulesResponse.PayoutRules toPayouts(GameRuleSet rules);

    @Mapping(target = "maxUses", constant = "1")
    PlayerGameRulesResponse.LifelineRule toLifelineRule(GameLifeline type, int unlockQuestionNumber,
                                                       int timedExtensionSeconds, int advisorCount);

    GameLifelineAvailabilityResponse.LifelineState toLifelineState(GameLifeline type, boolean used,
            boolean unlocked, boolean eligible, int unlockQuestionNumber);

    @Mapping(target = "sessionId", source = "game.id")
    @Mapping(target = "ruleSetId", source = "game.ruleSet.id")
    @Mapping(target = "questionNumber", source = "game.currentQuestionNumber")
    GameLifelineAvailabilityResponse toAvailability(GameSession game, Instant serverTime,
            List<GameLifelineAvailabilityResponse.LifelineState> lifelines);
}
