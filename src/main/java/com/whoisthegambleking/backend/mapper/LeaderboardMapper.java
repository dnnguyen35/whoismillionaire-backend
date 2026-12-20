package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.LeaderboardEntryResponse;
import com.whoisthegambleking.backend.dto.response.LeaderboardResponse;
import com.whoisthegambleking.backend.dto.response.PageResponse;
import com.whoisthegambleking.backend.entity.GameRuleSet;
import com.whoisthegambleking.backend.repository.projection.LeaderboardEntrySnapshot;
import com.whoisthegambleking.backend.service.LeaderboardCriteriaService.Criteria;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface LeaderboardMapper {
    LeaderboardEntryResponse toEntry(LeaderboardEntrySnapshot snapshot);

    @Mapping(target = "mode", constant = "CHALLENGE")
    @Mapping(target = "ruleSetId", source = "rule.id")
    @Mapping(target = "questionCount", source = "rule.questionCount")
    @Mapping(target = "timerEnabled", source = "criteria.timerEnabled")
    @Mapping(target = "period", source = "criteria.period")
    @Mapping(target = "timeZone", source = "criteria.timeZone.id")
    @Mapping(target = "periodStart", source = "criteria.periodStart")
    @Mapping(target = "periodEnd", source = "criteria.periodEnd")
    LeaderboardResponse toResponse(GameRuleSet rule, Criteria criteria, PageResponse<LeaderboardEntryResponse> entries);
}
