package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudioUploadPolicyResponse;
import com.whoisthegambleking.backend.entity.AudioUploadPolicy;
import org.mapstruct.BeanMapping;
import org.mapstruct.NullValueMappingStrategy;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudioUploadPolicyMapper {
    @BeanMapping(nullValueMappingStrategy = NullValueMappingStrategy.RETURN_DEFAULT)
    @Mapping(target = "policyId", source = "policy.id")
    @Mapping(target = "maxUploadBytes", source = "maxUploadBytes")
    @Mapping(target = "serverMaxBytes", source = "serverMaxBytes")
    @Mapping(target = "revision", source = "policy.revision")
    @Mapping(target = "createdAt", source = "policy.createdAt")
    @Mapping(target = "updatedAt", source = "policy.updatedAt")
    AudioUploadPolicyResponse toResponse(AudioUploadPolicy policy, long maxUploadBytes, long serverMaxBytes);
}
