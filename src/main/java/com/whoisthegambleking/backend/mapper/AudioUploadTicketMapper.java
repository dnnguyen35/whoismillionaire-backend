package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AudioPresignedRequestResponse;
import com.whoisthegambleking.backend.dto.response.AudioUploadTicketResponse;
import com.whoisthegambleking.backend.entity.AudioUploadTicket;
import com.whoisthegambleking.backend.integration.R2AudioStorage;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AudioUploadTicketMapper {
    @Mapping(target = "ticketId", source = "ticket.id")
    @Mapping(target = "advisorResponseId", source = "ticket.advisorResponse.id")
    @Mapping(target = "requestId", source = "ticket.requestId")
    @Mapping(target = "status", source = "ticket.status")
    @Mapping(target = "createdAt", source = "ticket.createdAt")
    @Mapping(target = "expiresAt", source = "ticket.expiresAt")
    @Mapping(target = "completedAssetId", source = "ticket.completedAsset.id")
    @Mapping(target = "replayed", source = "replayed")
    @Mapping(target = "upload", source = "upload")
    AudioUploadTicketResponse toResponse(AudioUploadTicket ticket, R2AudioStorage.SignedRequest upload, boolean replayed);

    AudioPresignedRequestResponse toResponse(R2AudioStorage.SignedRequest request);
}
