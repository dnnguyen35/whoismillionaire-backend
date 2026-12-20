package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudienceMapper {
    @Mapping(target = "percentages", source = "use", qualifiedByName = "originalPercentages")
    @Mapping(target = "eliminatedOptions", source = "use", qualifiedByName = "originalEliminations")
    AudienceResponse toResponse(GameAudienceUse use);

    @Mapping(target = "sessionId", source = "use.sessionId")
    @Mapping(target = "questionNumber", source = "use.questionNumber")
    @Mapping(target = "questionVersionId", source = "use.questionVersionId")
    @Mapping(target = "timerEnabled", source = "use.timerEnabled")
    @Mapping(target = "usedAt", source = "use.usedAt")
    @Mapping(target = "percentages", source = "percentages")
    @Mapping(target = "eliminatedOptions", source = "eliminatedOptions")
    AudienceResponse toCurrent(GameAudienceUse use, Map<String, Integer> percentages, List<String> eliminatedOptions);

    @Named("originalPercentages")
    default Map<String, Integer> originalPercentages(GameAudienceUse use) {
        var poll = new LinkedHashMap<String, Integer>();
        poll.put("A", use.getPercentageA());
        poll.put("B", use.getPercentageB());
        poll.put("C", use.getPercentageC());
        poll.put("D", use.getPercentageD());
        return Collections.unmodifiableMap(poll);
    }

    @Named("originalEliminations")
    default List<String> originalEliminations(GameAudienceUse use) {
        return use.getFiftyFiftyId() == null ? List.of() : List.of(use.getEliminatedOptionOne(), use.getEliminatedOptionTwo());
    }
}
