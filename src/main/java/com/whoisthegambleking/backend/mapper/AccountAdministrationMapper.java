package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.dto.response.AccountStatusResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AccountAdministrationMapper {
    @Mapping(target = "accountId", source = "id")
    AccountStatusResponse toResponse(Account account);
}
