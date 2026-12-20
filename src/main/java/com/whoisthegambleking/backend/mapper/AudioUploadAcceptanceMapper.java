package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudioUploadAcceptanceResponse;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudioUploadAcceptanceMapper {
    @Mapping(target = "ticketId", source = "ticket.id")
    @Mapping(target = "assetId", source = "ticket.completedAsset.id")
    @Mapping(target = "advisorResponseId", source = "ticket.advisorResponse.id")
    @Mapping(target = "status", constant = "DRAFT")
    @Mapping(target = "contentType", source = "ticket.completedAsset.contentType")
    @Mapping(target = "byteSize", source = "ticket.completedAsset.byteSize")
    @Mapping(target = "acceptedMaxBytes", source = "ticket.completedAsset.acceptedMaxBytes")
    @Mapping(target = "durationMillis", source = "ticket.completedAsset.durationMillis")
    @Mapping(target = "contentSha256", source = "ticket.completedAsset.contentSha256")
    @Mapping(target = "createdAt", source = "ticket.completedAsset.createdAt")
    @Mapping(target = "acceptedAt", source = "ticket.completedAt")
    @Mapping(target = "replayed", source = "replayed")
    AudioUploadAcceptanceResponse toResponse(AudioUploadTicket ticket, boolean replayed);
}
