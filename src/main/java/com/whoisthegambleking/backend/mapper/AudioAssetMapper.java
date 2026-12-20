package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.entity.AudioAsset;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudioAssetMapper {
    @Mapping(target = "advisorResponseId", source = "advisorResponse.id")
    @Mapping(target = "uploadedByAccountId", source = "uploadedByAccount.id")
    @Mapping(target = "approvedByAccountId", source = "approvedByAccount.id")
    AudioAssetResponse toResponse(AudioAsset asset);
}
