package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudioAssetResponse;
import com.whoisthegambleking.backend.dto.response.AudioPublicationResponse;
import com.whoisthegambleking.backend.dto.response.AudioReviewResponse;
import com.whoisthegambleking.backend.entity.AudioPublication;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

import java.util.UUID;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudioPublicationMapper {
    @Mapping(target = "advisorResponseId", source = "responseId")
    @Mapping(target = "assetId", source = "publication.asset.id")
    @Mapping(target = "revision", source = "publication.revision")
    @Mapping(target = "updatedAt", source = "publication.updatedAt")
    @Mapping(target = "eligible", source = "eligible")
    AudioPublicationResponse toPublication(AudioPublication publication, UUID responseId, boolean eligible);

    AudioReviewResponse toReview(AudioAssetResponse asset, AudioPublicationResponse publication);
}
