package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.CsrfResponse;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;
import org.springframework.security.web.csrf.CsrfToken;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface CsrfMapper {
    CsrfResponse toResponse(CsrfToken token);
}
