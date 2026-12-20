package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AuthenticationResponse;
import com.whoisthegambleking.backend.service.LoginService;
import com.whoisthegambleking.backend.service.GuestAuthenticationService;
import com.whoisthegambleking.backend.service.SignupCompletionService;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface AuthenticationMapper {
    @Mapping(target = "accessToken", source = "accessToken.value")
    @Mapping(target = "accessTokenExpiresAt", source = "accessToken.expiresAt")
    AuthenticationResponse toResponse(LoginService.LoginResult login);

    @Mapping(target = "accessToken", source = "accessToken.value")
    @Mapping(target = "accessTokenExpiresAt", source = "accessToken.expiresAt")
    AuthenticationResponse toResponse(SignupCompletionService.RegisteredAccount registration);
    @Mapping(target = "accessToken", source = "accessToken.value")
    @Mapping(target = "accessTokenExpiresAt", source = "accessToken.expiresAt")
    AuthenticationResponse toResponse(GuestAuthenticationService.AuthenticatedGuest guest);
}
