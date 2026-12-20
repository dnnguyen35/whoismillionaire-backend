package com.whoisthegambleking.backend.configuration;

import com.whoisthegambleking.backend.dto.request.AccountStatusRequest;
import com.whoisthegambleking.backend.dto.request.AudioCommandRequest;
import com.whoisthegambleking.backend.dto.request.AudioReviewRequest;
import com.whoisthegambleking.backend.dto.request.AudioUploadInitiationRequest;
import com.whoisthegambleking.backend.dto.request.AudioUploadPolicyRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorCreateRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorEnabledRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorContentRequest;
import com.whoisthegambleking.backend.dto.request.AdvisorContentReviewRequest;
import com.whoisthegambleking.backend.dto.request.GameAnswerRequest;
import com.whoisthegambleking.backend.dto.request.GameExitRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleActivationRequest;
import com.whoisthegambleking.backend.dto.request.GameRuleRequest;
import com.whoisthegambleking.backend.dto.request.GameQuestionCommandRequest;
import com.whoisthegambleking.backend.dto.request.GameSessionCreateRequest;
import com.whoisthegambleking.backend.dto.request.GuestRequest;
import com.whoisthegambleking.backend.dto.request.GuestUpgradeRequest;
import com.whoisthegambleking.backend.dto.request.LoginRequest;
import com.whoisthegambleking.backend.dto.request.PasswordChangeRequest;
import com.whoisthegambleking.backend.dto.request.PasswordForgotRequest;
import com.whoisthegambleking.backend.dto.request.PasswordResetRequest;
import com.whoisthegambleking.backend.dto.request.PlayerProfileUpdateRequest;
import com.whoisthegambleking.backend.dto.request.RegistrationRequest;
import com.whoisthegambleking.backend.dto.request.QuestionReportCreateRequest;
import com.whoisthegambleking.backend.dto.request.QuestionReportReviewRequest;
import com.whoisthegambleking.backend.dto.request.SignupOtpVerifyRequest;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.type.LogicalType;

@Configuration(proxyBeanMethods = false)
public class AuthenticationJsonConfiguration implements WebMvcConfigurer {
    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        builder.configureMessageConverters(converter -> {
            if (converter instanceof JacksonJsonHttpMessageConverter json) {
                // Scope strict binding to the explicit auth/profile contracts.
                var strict = json.getMapper().rebuild()
                        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                        .enable(EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .withCoercionConfig(LogicalType.Enum, config -> config
                                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail))
                        .withCoercionConfig(LogicalType.Textual, config -> config
                                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
                        .build();
                json.registerMappersForType(SignupOtpVerifyRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(PasswordChangeRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(PasswordForgotRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(PasswordResetRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(AccountStatusRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(LoginRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(RegistrationRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(GuestUpgradeRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(GuestRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                json.registerMappersForType(PlayerProfileUpdateRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strict));
                var strictRules = strict.rebuild()
                        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                        .withCoercionConfig(LogicalType.Integer, config -> config
                                .setCoercion(CoercionInputShape.String, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
                        .withCoercionConfig(LogicalType.Boolean, config -> config
                                .setCoercion(CoercionInputShape.String, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail))
                        .build();
                json.registerMappersForType(GameRuleRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictRules));
                json.registerMappersForType(GameRuleActivationRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictRules));
                var strictGames = strictRules.rebuild()
                        .withCoercionConfig(LogicalType.Boolean, config -> config
                                .setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail))
                        .build();
                json.registerMappersForType(GameSessionCreateRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(GameQuestionCommandRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(GameAnswerRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(QuestionReportCreateRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(QuestionReportReviewRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(GameExitRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AdvisorCreateRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AdvisorEnabledRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AdvisorContentRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AdvisorContentReviewRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AudioCommandRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AudioReviewRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AudioUploadInitiationRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
                json.registerMappersForType(AudioUploadPolicyRequest.class, mappings -> mappings.put(MediaType.APPLICATION_JSON, strictGames));
            }
        });
    }
}
