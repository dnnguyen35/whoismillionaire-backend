package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AuthSession;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface AuthSessionRepository extends JpaRepository<AuthSession, UUID> {
    org.springframework.data.domain.Page<AuthSession> findByPlayerId(UUID playerId, org.springframework.data.domain.Pageable pageable);

    Optional<AuthSession> findByIdAndPlayerId(UUID id, UUID playerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "2000"))
    @Query("select s from AuthSession s where s.id = :sessionId and s.player.id = :playerId")
    Optional<AuthSession> findLockedByIdAndPlayerId(@Param("sessionId") UUID sessionId,
                                                @Param("playerId") UUID playerId);
}
