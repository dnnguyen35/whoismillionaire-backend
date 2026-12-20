package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.ExpertPanelResponse;
import com.whoisthegambleking.backend.dto.response.ExpertSuggestionResponse;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.GameExpertPanelUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import java.util.List;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ExpertPanelMapper {
    @Mapping(target = "sessionId", source = "use.sessionId")
    @Mapping(target = "questionNumber", source = "use.questionNumber")
    @Mapping(target = "questionVersionId", source = "use.questionVersionId")
    @Mapping(target = "timerEnabled", source = "use.timerEnabled")
    @Mapping(target = "experts", source = "panel", qualifiedByName = "frozenPanel")
    @Mapping(target = "usedAt", source = "use.usedAt")
    @Mapping(target = "expiresAt", source = "receipt.expiresAt")
    ExpertPanelResponse toResponse(GameExpertPanelUse use, List<AdvisorResponse> panel, GamePresentationCommand receipt);

    @Mapping(target = "advisorId", source = "advisor.id")
    @Mapping(target = "responseId", source = "id")
    ExpertSuggestionResponse toSuggestion(AdvisorResponse response);

    List<ExpertSuggestionResponse> toSuggestions(List<AdvisorResponse> panel);

    @Named("frozenPanel")
    default List<ExpertSuggestionResponse> frozenPanel(List<AdvisorResponse> panel) {
        return List.copyOf(toSuggestions(panel));
    }
}
