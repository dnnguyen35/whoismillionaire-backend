package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GameSessionCreatedResponse;
import com.whoisthegambleking.backend.entity.GameSession;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GameSessionMapper {
    @Mapping(target = "sessionId", source = "id")
    @Mapping(target = "ruleSetId", source = "ruleSet.id")
    @Mapping(target = "questionCount", source = "ruleSet.questionCount")
    GameSessionCreatedResponse toCreated(GameSession session);
}
