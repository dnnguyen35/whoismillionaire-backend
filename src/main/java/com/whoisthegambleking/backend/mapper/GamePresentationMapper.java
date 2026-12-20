package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.GamePresentationResponse;
import com.whoisthegambleking.backend.dto.response.GameQuestionResponse;
import com.whoisthegambleking.backend.dto.response.FiftyFiftyStateResponse;
import com.whoisthegambleking.backend.entity.GameFiftyFiftyUse;
import com.whoisthegambleking.backend.entity.GamePresentationCommand;
import com.whoisthegambleking.backend.entity.GameSession;
import com.whoisthegambleking.backend.repository.projection.GameCurrentQuestion;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;
import java.util.List;
import java.util.Map;
import com.whoisthegambleking.backend.dto.response.AudienceResponse;
import com.whoisthegambleking.backend.dto.response.AudienceStateResponse;
import com.whoisthegambleking.backend.dto.response.ExpertPanelResponse;
import com.whoisthegambleking.backend.dto.response.ExpertPanelStateResponse;
import com.whoisthegambleking.backend.dto.response.PhoneFriendResponse;
import com.whoisthegambleking.backend.dto.response.PhoneFriendStateResponse;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface GamePresentationMapper {
    @Mapping(target = "sessionId", source = "game.id")
    @Mapping(target = "ruleSetId", source = "game.ruleSet.id")
    @Mapping(target = "timerEnabled", source = "game.timerEnabled")
    @Mapping(target = "phase", source = "game.phase")
    @Mapping(target = "questionNumber", source = "game.currentQuestionNumber")
    @Mapping(target = "presentedAt", source = "game.presentedAt")
    @Mapping(target = "presentationExpiresAt", source = "game.presentationExpiresAt")
    @Mapping(target = "answerStartedAt", source = "game.answerStartedAt")
    @Mapping(target = "expiresAt", source = "game.expiresAt")
    @Mapping(target = "question", source = "question")
    @Mapping(target = "fiftyFifty", expression = "java(toFiftyFiftyState(game, question, use))")
    @Mapping(target = "audience", expression = "java(toAudienceState(game, question, audience))")
    @Mapping(target = "phoneFriend", expression = "java(toPhoneState(game, question, phone))")
    @Mapping(target = "expertPanel", expression = "java(toExpertState(game, question, experts))")
    GamePresentationResponse toCurrent(GameSession game, GameCurrentQuestion question, GameFiftyFiftyUse use,
            AudienceResponse audience, PhoneFriendResponse phone, ExpertPanelResponse experts);

    @Mapping(target = "sessionId", source = "command.sessionId")
    @Mapping(target = "ruleSetId", source = "game.ruleSet.id")
    @Mapping(target = "timerEnabled", source = "game.timerEnabled")
    @Mapping(target = "phase", source = "command.phase")
    @Mapping(target = "questionNumber", source = "command.questionNumber")
    @Mapping(target = "presentedAt", source = "command.presentedAt")
    @Mapping(target = "presentationExpiresAt", source = "command.presentationExpiresAt")
    @Mapping(target = "answerStartedAt", source = "command.answerStartedAt")
    @Mapping(target = "expiresAt", source = "command.expiresAt")
    @Mapping(target = "question", source = "question")
    @Mapping(target = "fiftyFifty", ignore = true)
    @Mapping(target = "audience", ignore = true)
    @Mapping(target = "phoneFriend", ignore = true)
    @Mapping(target = "expertPanel", ignore = true)
    GamePresentationResponse toReceipt(GamePresentationCommand command, GameSession game, GameCurrentQuestion question);

    GameQuestionResponse toQuestion(GameCurrentQuestion question);

    @Mapping(target = "used", expression = "java(use != null)")
    @Mapping(target = "eliminatedOptions", expression = "java(eliminatedOptions(question, use))")
    FiftyFiftyStateResponse toFiftyFiftyState(GameSession game, GameCurrentQuestion question, GameFiftyFiftyUse use);

    @Mapping(target = "used", expression = "java(audience != null)")
    @Mapping(target = "percentages", expression = "java(audiencePercentages(question, audience))")
    AudienceStateResponse toAudienceState(GameSession game, GameCurrentQuestion question, AudienceResponse audience);

    @Mapping(target = "used", expression = "java(phone != null)")
    @Mapping(target = "suggestion", expression = "java(currentPhoneSuggestion(question, phone))")
    PhoneFriendStateResponse toPhoneState(GameSession game, GameCurrentQuestion question, PhoneFriendResponse phone);

    @Mapping(target = "used", expression = "java(experts != null)")
    @Mapping(target = "panel", expression = "java(currentExpertPanel(question, experts))")
    ExpertPanelStateResponse toExpertState(GameSession game, GameCurrentQuestion question, ExpertPanelResponse experts);

    default ExpertPanelResponse currentExpertPanel(GameCurrentQuestion question, ExpertPanelResponse experts) {
        return experts != null && question != null && experts.questionNumber() == question.questionNumber()
                && experts.questionVersionId().equals(question.questionVersionId()) ? experts : null;
    }

    default PhoneFriendResponse currentPhoneSuggestion(GameCurrentQuestion question, PhoneFriendResponse phone) {
        return phone != null && question != null && phone.questionNumber() == question.questionNumber()
                && phone.questionVersionId().equals(question.questionVersionId()) ? phone : null;
    }

    default Map<String, Integer> audiencePercentages(GameCurrentQuestion question, AudienceResponse audience) {
        if (audience == null || question == null || audience.questionNumber() != question.questionNumber()
                || !audience.questionVersionId().equals(question.questionVersionId())) {
            return Map.of();
        }
        return audience.percentages();
    }

    default List<String> eliminatedOptions(GameCurrentQuestion question, GameFiftyFiftyUse use) {
        if (use == null || question == null || use.getQuestionNumber() != question.questionNumber()
                || !use.getQuestionVersionId().equals(question.questionVersionId())) {
            return List.of();
        }
        return List.of(use.getEliminatedOptionOne(), use.getEliminatedOptionTwo());
    }
}
