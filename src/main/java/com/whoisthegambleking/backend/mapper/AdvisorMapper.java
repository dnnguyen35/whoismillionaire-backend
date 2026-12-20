package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AdvisorResponse;
import com.whoisthegambleking.backend.entity.Advisor;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AdvisorMapper {
    @Mapping(target = "advisorId", source = "id")
    AdvisorResponse toResponse(Advisor advisor);
}
