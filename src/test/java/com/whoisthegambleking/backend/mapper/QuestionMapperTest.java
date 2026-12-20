package com.whoisthegambleking.backend.mapper;

import com.whoisthegambleking.backend.enums.QuestionStatus;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.util.List;

import static com.whoisthegambleking.backend.support.QuestionFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

class QuestionMapperTest {
    private final QuestionMapper mapper = Mappers.getMapper(QuestionMapper.class);

    @Test
    void mapsVersionAndNestedPropertiesToAdministrativeResponse() {
        var question = question();
        question.changeStatus(QuestionStatus.ACTIVE, NOW);
        var version = version(question, "0".repeat(64));
        var response = mapper.toResponse(version);

        assertThat(response.internalId()).isEqualTo(question.getId());
        assertThat(response.id()).isEqualTo(question.getSourceId());
        assertThat(response.versionId()).isEqualTo(version.getId());
        assertThat(response.version()).isEqualTo(1);
        assertThat(response.status()).isEqualTo(QuestionStatus.ACTIVE);
        assertThat(response.tier()).isEqualTo(1);
        assertThat(response.difficulty()).isEqualTo(1);
        assertThat(response.category()).isEqualTo("VIETNAMESE_GAMES");
        assertThat(response.subcategory()).isEqualTo("BA_CAY");
        assertThat(response.region()).isEqualTo("VN");
        assertThat(response.question()).isEqualTo(row().question());
        assertThat(response.options()).containsExactlyInAnyOrderEntriesOf(row().options());
        assertThat(response.correctAnswer()).isEqualTo("B");
        assertThat(response.explanation()).isEqualTo(row().explanation());
        assertThat(response.conceptKey()).isEqualTo(row().conceptKey());
        assertThat(response.createdAt()).isEqualTo(NOW);
    }

    @Test
    void mapsCategoryWithNestedSubcategoryDtos() {
        var category = category();
        var response = mapper.toCategoryResponse(category, List.of(subcategory(category)));
        assertThat(response.id()).isEqualTo(10L);
        assertThat(response.code()).isEqualTo("VIETNAMESE_GAMES");
        assertThat(response.subcategories()).singleElement().satisfies(child -> {
            assertThat(child.id()).isEqualTo(20L);
            assertThat(child.code()).isEqualTo("BA_CAY");
        });
    }

    @Test
    void mapsEmptyCategoryWithoutChildren() {
        assertThat(mapper.toCategoryResponse(category(), List.of()).subcategories()).isEmpty();
    }

    @Test
    void nullVersionProducesNullResponse() {
        assertThat(mapper.toResponse(null)).isNull();
    }
}
