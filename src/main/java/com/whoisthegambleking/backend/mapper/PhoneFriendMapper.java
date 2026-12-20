package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import com.whoisthegambleking.backend.entity.GamePhoneFriendUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PhoneFriendMapper {
    @Mapping(target = "sessionId", source = "use.sessionId")
    @Mapping(target = "questionNumber", source = "use.questionNumber")
    @Mapping(target = "questionVersionId", source = "use.questionVersionId")
    @Mapping(target = "timerEnabled", source = "use.timerEnabled")
    @Mapping(target = "advisorId", source = "use.advisorId")
    @Mapping(target = "responseId", source = "use.responseId")
    @Mapping(target = "suggestedOption", source = "use.suggestedOption")
    @Mapping(target = "usedAt", source = "use.usedAt")
    @Mapping(target = "contentText", source = "response.contentText")
    @Mapping(target = "expiresAt", source = "receipt.expiresAt")
    PhoneFriendResponse toResponse(GamePhoneFriendUse use, AdvisorResponse response, GamePresentationCommand receipt);
}
