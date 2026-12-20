package com.whoisthegambleking.backend.repository;

import com.whoisthegambleking.backend.entity.AudioAssetLocation;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/** Insert-only R2 binding. Legacy assets may have no known location. Caller owns the transaction. */
@Repository
public class AudioAssetLocationRepository {
    private final EntityManager entities;

    public AudioAssetLocationRepository(EntityManager entities) { this.entities = entities; }

    public AudioAssetLocation saveAndFlush(AudioAssetLocation location) {
        entities.persist(location);
        entities.flush();
        return location;
    }

    public Optional<AudioAssetLocation> findById(UUID id) {
        return Optional.ofNullable(entities.find(AudioAssetLocation.class, id));
    }
}
