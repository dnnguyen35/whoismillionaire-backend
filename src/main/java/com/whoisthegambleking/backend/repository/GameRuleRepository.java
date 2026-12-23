package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.GameRuleSet;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import java.util.Optional;
import java.util.UUID;

/** Caller owns the transaction and initializes lazy children before mapping. */
@Repository
public class GameRuleRepository {
    private final EntityManager entities;

    public GameRuleRepository(EntityManager entities) { this.entities = entities; }

    public void insert(GameRuleSet rules) { entities.persist(rules); }
    public Optional<GameRuleSet> findById(UUID id) { return Optional.ofNullable(entities.find(GameRuleSet.class, id)); }

    public Optional<GameRuleSet> findBySystemKey(String systemKey) {
        return entities.createQuery("select r from GameRuleSet r where r.systemKey = :key", GameRuleSet.class)
                .setParameter("key", systemKey).getResultList().stream().findFirst();
    }

    public Page<GameRuleSet> findPage(int page, int size) {
        var content = entities.createQuery("select r from GameRuleSet r order by r.createdAt desc, r.id desc", GameRuleSet.class)
                .setFirstResult(page * size).setMaxResults(size).getResultList();
        long count = entities.createQuery("select count(r) from GameRuleSet r", Long.class).getSingleResult();
        return new PageImpl<>(content, PageRequest.of(page, size), count);
    }
}
