package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AuthSessionResponse;
import com.whoisthegambleking.backend.entity.AuthSession;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.ReportingPolicy;
import java.util.UUID;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AuthSessionMapper {
    @Mapping(target = "authSessionId", source = "session.id")
    @Mapping(target = "current", expression = "java(session.getId().equals(currentId))")
    AuthSessionResponse toResponse(AuthSession session, UUID currentId);
}
