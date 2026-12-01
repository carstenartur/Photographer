package com.photographer.focusstack.camera.repository;

import com.photographer.focusstack.camera.entity.CameraProfileEntity;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.annotation.Transactional;

/** Assigned IDs make JpaRepository.save merge existing rows. POST exclusively uses an insert. */
public class CameraProfileInsertImpl implements CameraProfileInsert {
    private final EntityManager entities;

    public CameraProfileInsertImpl(EntityManager entities) {
        this.entities = entities;
    }

    @Override @Transactional
    public CameraProfileEntity insert(CameraProfileEntity profile) {
        entities.persist(profile);
        entities.flush();
        return profile;
    }
}
