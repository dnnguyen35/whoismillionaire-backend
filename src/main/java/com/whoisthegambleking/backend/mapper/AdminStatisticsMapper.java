package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AdminStatisticsResponse;
import com.whoisthegambleking.backend.repository.projection.AdminStatisticsSnapshot;
import com.whoisthegambleking.backend.service.AdminStatisticsCriteriaService.Criteria;
import java.util.List;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AdminStatisticsMapper {
    @Mapping(target = "mode", constant = "CHALLENGE")
    @Mapping(target = "timeZone", source = "criteria.timeZone.id")
    AdminStatisticsResponse toResponse(Criteria criteria, List<AdminStatisticsResponse.Timing> timings);

    List<AdminStatisticsResponse.Timing> toTimings(List<AdminStatisticsSnapshot> snapshots);

    @Mapping(target = "sessions", source = "snapshot")
    @Mapping(target = "answers", source = "snapshot")
    @Mapping(target = "lifelines", source = "snapshot")
    @Mapping(target = "reports", source = "snapshot")
    AdminStatisticsResponse.Timing toTiming(AdminStatisticsSnapshot snapshot);

    @Mapping(target = "created", source = "sessionsCreated")
    @Mapping(target = "finished", source = "sessionsFinished")
    @Mapping(target = "won", source = "sessionsWon")
    @Mapping(target = "lost", source = "sessionsLost")
    @Mapping(target = "stopped", source = "sessionsStopped")
    @Mapping(target = "abandoned", source = "sessionsAbandoned")
    @Mapping(target = "inactivity", source = "sessionsInactivity")
    AdminStatisticsResponse.Sessions toSessions(AdminStatisticsSnapshot snapshot);

    @Mapping(target = "total", source = "answersTotal")
    @Mapping(target = "correct", source = "answersCorrect")
    @Mapping(target = "wrong", source = "answersWrong")
    @Mapping(target = "timeout", source = "answersTimeout")
    AdminStatisticsResponse.Answers toAnswers(AdminStatisticsSnapshot snapshot);

    @Mapping(target = "total", source = "lifelinesTotal")
    @Mapping(target = "fiftyFifty", source = "lifelinesFiftyFifty")
    @Mapping(target = "askAudience", source = "lifelinesAskAudience")
    @Mapping(target = "phoneAFriend", source = "lifelinesPhoneAFriend")
    @Mapping(target = "askExperts", source = "lifelinesAskExperts")
    AdminStatisticsResponse.Lifelines toLifelines(AdminStatisticsSnapshot snapshot);

    @Mapping(target = "created", source = "reportsCreated")
    @Mapping(target = "reviewed", source = "reportsReviewed")
    @Mapping(target = "resolved", source = "reportsResolved")
    @Mapping(target = "dismissed", source = "reportsDismissed")
    AdminStatisticsResponse.Reports toReports(AdminStatisticsSnapshot snapshot);
}
