package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AccessTokenResponse;
import com.whoisthegambleking.backend.service.AccessTokenService;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AccessTokenMapper {
    @Mapping(target = "accessToken", source = "value")
    AccessTokenResponse toResponse(AccessTokenService.AccessToken token);
}
