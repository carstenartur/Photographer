package com.photographer.focusstack.camera.service;

import com.photographer.focusstack.common.model.CameraProfile;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import static org.assertj.core.api.Assertions.*;

@DataJpaTest(properties = "spring.jpa.properties.hibernate.search.enabled=false")
@Import(CameraProfileService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CameraProfileCreationTest {
    @Autowired CameraProfileService profiles;

    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test void revalidationReadsCommittedBindingEvenWhenCallerStillManagesPreviousEntity() {
        var old = new CameraProfile("rebind","Old","mock",null,1,1,0);
        var current = new CameraProfile("rebind","Updated","canon-ccapi","other.local",1,1,0);
        profiles.createProfile(old);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertThat(profiles.getProfile(old.id())).isEqualTo(old);
            try (var writer = Executors.newSingleThreadExecutor()) {
                writer.submit(() -> profiles.updateProfile(old.id(),current)).get();
            } catch (Exception failed) { throw new AssertionError(failed); }
            assertThatThrownBy(() -> profiles.whileCurrent(old, () -> {
                throw new AssertionError("Stale profile reached cache mutation");
            })).isInstanceOf(com.photographer.focusstack.camera.exception.CameraProfileChangedException.class);
            assertThat(profiles.whileCurrent(current, () -> true)).isTrue();
        });
    }

    @Test void createCannotReplaceExistingIdentityEvenWhenTwoClientsRace() throws Exception {
        var first = new CameraProfile("studio","First","mock",null,1,1,0);
        var other = new CameraProfile("studio","Second","canon-ccapi","other.local",1,1,0);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> create(first,start));
            var b = pool.submit(() -> create(other,start));
            start.countDown();
            boolean createdFirst = a.get();
            assertThat(b.get()).isNotEqualTo(createdFirst);
            var winner = createdFirst ? first : other;
            assertThat(profiles.getProfile("studio")).isEqualTo(winner);
            assertThatThrownBy(() -> profiles.createProfile(createdFirst ? other : first))
                    .hasMessage("Camera profile ID already exists");
            assertThat(profiles.getProfile("studio")).isEqualTo(winner);
        }
    }

    private boolean create(CameraProfile profile, CountDownLatch start) throws InterruptedException {
        start.await();
        try { profiles.createProfile(profile); return true; }
        catch (RuntimeException conflict) {
            assertThat(conflict).hasMessage("Camera profile ID already exists");
            return false;
        }
    }
}
