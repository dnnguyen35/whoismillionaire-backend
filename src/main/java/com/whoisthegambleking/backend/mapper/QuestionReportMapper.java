package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.AdminQuestionReportDetailResponse;
import com.whoisthegambleking.backend.dto.response.AdminQuestionReportResponse;
import com.whoisthegambleking.backend.dto.response.QuestionReportResponse;
import com.whoisthegambleking.backend.dto.response.ReportedQuestionResponse;
import com.whoisthegambleking.backend.entity.QuestionReport;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.repository.projection.QuestionReportSnapshot;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;

import java.util.Map;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface QuestionReportMapper {
    QuestionReportResponse toOwner(QuestionReport report);
    QuestionReportResponse toOwner(QuestionReportSnapshot report);
    AdminQuestionReportResponse toAdmin(QuestionReportSnapshot report);

    @Mapping(target = "id", source = "report.id")
    @Mapping(target = "createdAt", source = "report.createdAt")
    @Mapping(target = "question", source = "version")
    AdminQuestionReportDetailResponse toDetail(QuestionReport report, QuestionVersion version);

    @Mapping(target = "sourceId", source = "question.sourceId")
    @Mapping(target = "question", source = "questionText")
    @Mapping(target = "options", source = ".", qualifiedByName = "reportedOptions")
    ReportedQuestionResponse toQuestion(QuestionVersion version);

    @Named("reportedOptions")
    default Map<String, String> options(QuestionVersion version) {
        return Map.of("A", version.getOptionA(), "B", version.getOptionB(),
                "C", version.getOptionC(), "D", version.getOptionD());
    }
}
