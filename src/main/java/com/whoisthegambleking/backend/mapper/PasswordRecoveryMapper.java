package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.entity.PasswordMailOutbox;
import com.whoisthegambleking.backend.service.PasswordRecoveryService;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PasswordRecoveryMapper {
    @Mapping(target = "tokenId", source = "resetToken.id")
    @Mapping(target = "attempt", source = "attempts")
    @Mapping(target = "recipient", source = "resetToken.account.email")
    PasswordRecoveryService.MailAttempt toAttempt(PasswordMailOutbox mail);
}
