package com.photographer.focusstack.camera.service;

import com.photographer.focusstack.camera.entity.CameraProfileEntity;
import com.photographer.focusstack.camera.repository.CameraProfileRepository;
import com.photographer.focusstack.common.model.CameraProfile;
import com.photographer.focusstack.camera.exception.CameraNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import com.photographer.focusstack.camera.exception.CameraProfileAlreadyExistsException;

import java.util.List;
import java.util.function.Supplier;
import com.photographer.focusstack.camera.exception.CameraProfileChangedException;

@Service
public class CameraProfileService {

    private final CameraProfileRepository repository;

    private final Object[] bindingLocks = new Object[128];

    public CameraProfileService(CameraProfileRepository repository) {
        java.util.Arrays.setAll(bindingLocks, i -> new Object());
        this.repository = repository;
    }

    /** Check the post-lease binding and serialize cache resolution with profile replacement/eviction. */
    public <T> T whileCurrent(CameraProfile selected, Supplier<T> operation) {
        Object lock = bindingLocks[Math.floorMod(selected.id().hashCode(), bindingLocks.length)];
        synchronized (lock) {
            if (repository.currentSnapshot(selected.id()).filter(selected::equals).isEmpty()) {
                throw new CameraProfileChangedException();
            }
            return operation.get();
        }
    }

    public CameraProfile createProfile(CameraProfile profile) {
        CameraProfileEntity entity = CameraProfileEntity.fromRecord(profile);
        try {
            return repository.insert(entity).toRecord();
        } catch (DataIntegrityViolationException collision) {
            if (repository.existsById(profile.id())) throw new CameraProfileAlreadyExistsException();
            throw collision;
        }
    }

    public CameraProfile getProfile(String id) {
        return repository.findById(id)
                .map(CameraProfileEntity::toRecord)
                .orElseThrow(() -> new CameraNotFoundException("Camera profile not found: " + id));
    }

    public List<CameraProfile> getAllProfiles() {
        return repository.findAll().stream()
                .map(CameraProfileEntity::toRecord)
                .toList();
    }

    public CameraProfile updateProfile(String id, CameraProfile profile) {
        if (!repository.existsById(id)) {
            throw new CameraNotFoundException("Camera profile not found: " + id);
        }
        CameraProfileEntity entity = CameraProfileEntity.fromRecord(
                new CameraProfile(id, profile.name(), profile.backendType(), profile.host(),
                        profile.defaultStepSize(), profile.maxFrames(), profile.movementThreshold())
        );
        return repository.save(entity).toRecord();
    }

    public void deleteProfile(String id) {
        if (!repository.existsById(id)) {
            throw new CameraNotFoundException("Camera profile not found: " + id);
        }
        repository.deleteById(id);
    }
}
