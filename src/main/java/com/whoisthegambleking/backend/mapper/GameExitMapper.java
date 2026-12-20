package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.dto.response.GameSessionResultResponse;
import com.whoisthegambleking.backend.enums.GameSessionResult;
import com.whoisthegambleking.backend.repository.projection.GameSessionResultSnapshot;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GameExitMapper {
    @Mapping(target = "sessionId", source = "command.sessionId")
    @Mapping(target = "ruleSetId", source = "game.ruleSet.id")
    @Mapping(target = "mode", source = "game.mode")
    @Mapping(target = "timerEnabled", source = "command.timerEnabled")
    @Mapping(target = "result", source = "command.result")
    @Mapping(target = "questionNumber", source = "command.questionNumber")
    @Mapping(target = "score", source = "command.score")
    @Mapping(target = "guaranteedScore", source = "command.guaranteedScore")
    @Mapping(target = "createdAt", source = "game.createdAt")
    @Mapping(target = "lastAnsweredAt", source = "command.lastAnsweredAt")
    @Mapping(target = "finishedAt", source = "command.finishedAt")
    GameSessionResultSnapshot toResult(GamePresentationCommand command, GameSession game);

    @Mapping(target = "won", source = "result")
    GameSessionResultResponse toResponse(GameSessionResultSnapshot snapshot);

    default boolean isWon(GameSessionResult result) { return result == GameSessionResult.WON; }
}
