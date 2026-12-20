package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.PlayerAchievementResponse;
import com.whoisthegambleking.backend.dto.response.RuleAchievementResponse;
import com.whoisthegambleking.backend.repository.projection.PlayerAchievementSnapshot;
import java.util.List;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PlayerAchievementMapper {
    RuleAchievementResponse toRuleResponse(PlayerAchievementSnapshot snapshot);

    PlayerAchievementResponse toResponse(boolean timerEnabled, long completedCount, long winCount,
            List<RuleAchievementResponse> rules);
}
