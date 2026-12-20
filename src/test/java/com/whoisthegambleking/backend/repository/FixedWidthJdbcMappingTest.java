package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Account;
import com.whoisthegambleking.backend.entity.GameAudienceUse;
import com.whoisthegambleking.backend.entity.PasswordResetToken;
import com.whoisthegambleking.backend.entity.QuestionVersion;
import com.whoisthegambleking.backend.entity.RefreshToken;
import jakarta.persistence.Entity;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.type.BasicType;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.sql.Types;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

class FixedWidthJdbcMappingTest {
    @Test
    void postgresFixedWidthColumnsResolveToJdbcCharInsteadOfVarchar() throws Exception {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", PostgreSQLDialect.class.getName())
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .build();
        try {
            var sources = new MetadataSources(registry);
            var scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
            for (var entity : scanner.findCandidateComponents("com.whoisthegambleking.backend.entity")) {
                sources.addAnnotatedClass(Class.forName(entity.getBeanClassName()));
            }
            var metadata = sources.buildMetadata();
            var columns = List.of(
                    new MappedProperty(Account.class, "signupOwnerHash"),
                    new MappedProperty(RefreshToken.class, "credentialHash"),
                    new MappedProperty(PasswordResetToken.class, "credentialHash"),
                    new MappedProperty(QuestionVersion.class, "correctAnswer"),
                    new MappedProperty(QuestionVersion.class, "contentHash"),
                    new MappedProperty(GameAudienceUse.class, "correctOption"));
            assertAll(columns.stream().map(column -> () -> {
                var property = metadata.getEntityBinding(column.entity().getName()).getProperty(column.name());
                var type = (BasicType<?>) property.getType();
                assertThat(type.getJdbcType().getJdbcTypeCode())
                        .as("%s.%s JDBC type", column.entity().getSimpleName(), column.name())
                        .isEqualTo(Types.CHAR);
            }));
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    private record MappedProperty(Class<?> entity, String name) {}
}
