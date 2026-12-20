package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.dto.response.QuestionResponse;
import com.whoisthegambleking.backend.dto.response.CategoryResponse;
import com.whoisthegambleking.backend.entity.Category;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.Subcategory;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;

import java.util.List;
import java.util.Map;

@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        injectionStrategy = InjectionStrategy.CONSTRUCTOR, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface QuestionMapper {
    @Mapping(target = "internalId", source = "question.id")
    @Mapping(target = "id", source = "question.sourceId")
    @Mapping(target = "versionId", source = "id")
    @Mapping(target = "status", source = "question.status")
    @Mapping(target = "category", source = "category.code")
    @Mapping(target = "subcategory", source = "subcategory.code")
    @Mapping(target = "question", source = "questionText")
    @Mapping(target = "options", source = ".", qualifiedByName = "options")
    QuestionResponse toResponse(QuestionVersion version);

    @Mapping(target = "id", source = "category.id")
    @Mapping(target = "code", source = "category.code")
    @Mapping(target = "subcategories", source = "children")
    CategoryResponse toCategoryResponse(Category category, List<Subcategory> children);

    CategoryResponse.SubcategoryResponse toSubcategoryResponse(Subcategory subcategory);

    @Named("options")
    default Map<String, String> options(QuestionVersion version) {
        return Map.of("A", version.getOptionA(), "B", version.getOptionB(),
                "C", version.getOptionC(), "D", version.getOptionD());
    }
}
