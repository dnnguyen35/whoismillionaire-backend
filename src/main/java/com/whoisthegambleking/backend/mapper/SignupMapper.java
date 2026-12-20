package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.SignupPendingResponse;
import com.whoisthegambleking.backend.service.PendingSignupService;
import org.mapstruct.Mapper;
import org.mapstruct.MappingConstants;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SignupMapper {
    SignupPendingResponse toResponse(PendingSignupService.Pending pending);
}
