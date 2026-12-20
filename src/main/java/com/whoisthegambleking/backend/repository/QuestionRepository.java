package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.Question;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

public interface QuestionRepository extends JpaRepository<Question, Long> {
    Optional<Question> findBySourceId(String sourceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from Question q where q.sourceId = :sourceId")
    Optional<Question> findLockedBySourceId(@Param("sourceId") String sourceId);
}
