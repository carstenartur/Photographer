package com.photographer.focusstack.camera.repository;

import com.photographer.focusstack.camera.entity.CameraProfileEntity;
import com.photographer.focusstack.common.model.CameraProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
public interface CameraProfileRepository extends JpaRepository<CameraProfileEntity, String>, CameraProfileInsert {
    // Constructor projection reads committed fields instead of reusing an OSIV-managed entity.
    @Query("""
            select new com.photographer.focusstack.common.model.CameraProfile(
                p.id, p.name, p.backendType, p.host, p.defaultStepSize, p.maxFrames, p.movementThreshold)
            from CameraProfileEntity p where p.id = :id
            """)
    Optional<CameraProfile> currentSnapshot(String id);
}
