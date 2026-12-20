package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AdvisorContentResponse;
import com.whoisthegambleking.backend.entity.AdvisorResponse;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AdvisorContentMapper {
    @Mapping(target = "responseId", source = "id")
    @Mapping(target = "advisorId", source = "advisor.id")
    @Mapping(target = "questionVersionId", source = "questionVersion.id")
    @Mapping(target = "approvedByAccountId", source = "approvedByAccount.id")
    AdvisorContentResponse toResponse(AdvisorResponse response);
}
