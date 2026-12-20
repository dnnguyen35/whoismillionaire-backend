package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GameRuleActivationResponse;
import com.whoisthegambleking.backend.entity.GameRuleActivation;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GameRuleActivationMapper {
    @Mapping(target = "ruleSetId", source = "ruleSet.id")
    GameRuleActivationResponse toResponse(GameRuleActivation activation);
}
