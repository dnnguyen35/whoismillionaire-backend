package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.QuestionVersion;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import java.util.Optional;
import java.util.UUID;

public interface QuestionVersionRepository extends JpaRepository<QuestionVersion, UUID>,
        JpaSpecificationExecutor<QuestionVersion> {
    @EntityGraph(attributePaths = {"question", "category", "subcategory"})
    Optional<QuestionVersion> findByQuestionIdAndVersion(Long questionId, int version);
}
