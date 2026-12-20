package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GameRuleCreatedResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleResponse;
import com.whoisthegambleking.backend.dto.response.GameRuleSummaryResponse;
import com.whoisthegambleking.backend.entity.GameRuleLevel;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.entity.GameRuleTier;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;
import java.util.UUID;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GameRuleMapper {
    @Mapping(target = "ruleSetId", source = "ruleSetId")
    GameRuleCreatedResponse toCreated(UUID ruleSetId);

    @Mapping(target = "ruleSetId", source = "id")
    GameRuleResponse toResponse(GameRuleSet rules);

    @Mapping(target = "ruleSetId", source = "id")
    GameRuleSummaryResponse toSummary(GameRuleSet rules);

    GameRuleResponse.Tier toTier(GameRuleTier tier);
    GameRuleResponse.Level toLevel(GameRuleLevel level);
}
