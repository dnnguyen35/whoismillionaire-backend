package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GameAnswerResponse;
import com.whoisthegambleking.backend.entity.GameAnswer;
import com.whoisthegambleking.backend.repository.projection.GameAnswerKey;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GameAnswerMapper {
    @Mapping(target = "questionNumber", source = "answer.questionNumber")
    @Mapping(target = "correctOption", source = "answer.correctOption")
    GameAnswerResponse toResponse(GameAnswer answer, GameAnswerKey key);
}
