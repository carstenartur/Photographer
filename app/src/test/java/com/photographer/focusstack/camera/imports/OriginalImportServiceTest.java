package com.photographer.focusstack.camera.imports;

import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import com.photographer.focusstack.common.camera.CameraBackend;
import com.photographer.focusstack.common.camera.OriginalMediaProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OriginalImportServiceTest {
    @TempDir Path temp;
    final DirectCameraControlExecutor control = mock();
    final Device device = mock();
    interface Device extends CameraBackend, OriginalMediaProvider {}
    byte[] bytes;
    OriginalMediaProvider.Item item;
    OriginalImportService service;
    Path backup;

    @BeforeEach void setUp() throws Exception {
        bytes = Files.readAllBytes(Path.of("../canon-cr3-core/src/test/resources/com/photographer/focusstack/cr3/decode/four-sites.cr3"));
        item = new OriginalMediaProvider.Item("handle", "card", "100CANON", "test.CR3", (long) bytes.length, "revision");
        doAnswer(call -> call.<Function<CameraBackend, Object>>getArgument(1).apply(device))
                .when(control).withBackend(eq("camera"), any());
        when(device.originalSourceIdentity()).thenReturn("camera-a");
        when(device.listOriginals()).thenReturn(new OriginalMediaProvider.Catalog(List.of(item), false));
        when(device.inspectOriginal(item)).thenReturn(item);
        when(device.readOriginal(eq(item), anyLong(), anyInt())).thenAnswer(call -> {
            int offset = Math.toIntExact(call.<Long>getArgument(1));
            int end = Math.min(offset + 64, bytes.length);
            return new OriginalMediaProvider.Chunk(offset, Arrays.copyOfRange(bytes, offset, end),
                    (long) bytes.length, end == bytes.length);
        });
        backup = temp.resolve("backup");
        open();
    }

    private void open() throws Exception {
        service = new OriginalImportService(control, temp.resolve("primary").toString(), backup.toString());
    }
    @AfterEach void close() throws Exception { if (service != null) service.close(); }

    private UUID submit() {
        var listed = service.browse("alice", "camera").items().getFirst();
        return service.start("alice", "camera", listed.id()).id();
    }
    private OriginalImportService.Status await(UUID id, String state, String backupState) throws Exception {
        long end = System.nanoTime() + 5_000_000_000L;
        OriginalImportService.Status status;
        do {
            status = service.status("alice", id);
            if (state.equals(status.state()) && (backupState == null || backupState.equals(status.backup()))) return status;
            Thread.sleep(10);
        } while (System.nanoTime() < end);
        throw new AssertionError(status);
    }

    @Test void cancellingDuringInspectionLeavesOlderDownloadsAndNewImportsUsable() throws Exception {
        UUID verified = submit();
        await(verified, "VERIFIED", "FAILED");
        var inspecting = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call -> {
            inspecting.countDown();
            while (!release.get()) java.util.concurrent.locks.LockSupport.parkNanos(200_000);
            return item;
        }).when(device).inspectOriginal(item);
        UUID id = service.start("bob", "camera", service.browse("bob", "camera").items().getFirst().id()).id();
        try {
            assertThat(inspecting.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(service.cancel("bob", id).state()).isEqualTo("CANCELLED");
        } finally {
            release.set(true);
        }
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (service.activeCameraExecutions() != 0 && System.nanoTime() < deadline) Thread.sleep(2);
        assertThat(Files.readAllBytes(service.original("alice", verified))).isEqualTo(bytes);
        assertThat(service.status("bob", id).state()).isEqualTo("CANCELLED");
        await(submit(), "VERIFIED", "FAILED");
    }

    @Test void sameImportRediscoversClosedUsbTransportOnRetry() throws Exception {
        var profile = new com.photographer.focusstack.common.model.CameraProfile("camera","USB","canon-usb",null,1,1,0.1);
        var repository = mock(com.photographer.focusstack.camera.repository.CameraProfileRepository.class);
        when(repository.currentSnapshot("camera")).thenReturn(java.util.Optional.of(profile));
        var profiles = new com.photographer.focusstack.camera.service.CameraProfileService(repository);
        var factory = new com.photographer.focusstack.camera.backend.CameraBackendFactory(0,0,0,0,0,mock(),mock(),profiles);
        var first = mock(com.photographer.ptp.backend.PtpCameraBackend.class, RETURNS_DEEP_STUBS);
        var next = mock(com.photographer.ptp.backend.PtpCameraBackend.class, RETURNS_DEEP_STUBS);
        var firstOpen = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(first.isTransportOpen()).thenAnswer(call -> firstOpen.get());
        when(next.isTransportOpen()).thenReturn(true);
        when(first.listOriginals()).thenReturn(new OriginalMediaProvider.Catalog(List.of(item), false));
        for (var backend : List.of(first, next)) {
            when(backend.originalSourceIdentity()).thenReturn("camera-a");
            when(backend.inspectOriginal(item)).thenReturn(item);
        }
        when(first.readOriginal(eq(item), anyLong(), anyInt())).thenAnswer(call -> {
            firstOpen.set(false);
            throw new IllegalStateException("broken USB transfer");
        });
        when(next.readOriginal(eq(item), eq(0L), anyInt())).thenReturn(
                new OriginalMediaProvider.Chunk(0, bytes, (long) bytes.length, true));
        var opens = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call -> {
            try (var scanner = mockStatic(com.photographer.ptp.backend.PtpCameraBackendFactory.class)) {
                scanner.when(com.photographer.ptp.backend.PtpCameraBackendFactory::createUsbBackend)
                        .thenAnswer(ignored -> opens.getAndIncrement() == 0 ? first : next);
                return call.<Function<CameraBackend, Object>>getArgument(1).apply(factory.getBackend(profile));
            }
        }).when(control).withBackend(eq("camera"), any());
        UUID id = submit();
        await(id, "FAILED", null);
        service.retry("alice", id);
        await(id, "VERIFIED", "FAILED");
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
        assertThat(opens.get()).isEqualTo(2);
    }

    @Test void continuationIsOwnerAndSourceBoundAndImportsFileBeyondFirstWindow() throws Exception {
        var cursor = new OriginalMediaProvider.Cursor() {};
        var earlier = java.util.stream.IntStream.range(0, 256)
                .mapToObj(i -> new OriginalMediaProvider.Item("k"+i, "sd", "dir", "early"+i+".CR3", 1L, "")).toList();
        when(device.listOriginals()).thenReturn(new OriginalMediaProvider.Catalog(earlier, false, cursor));
        when(device.listOriginals(cursor)).thenReturn(new OriginalMediaProvider.Catalog(List.of(item), false));
        var first = service.browse("alice", "camera");
        assertThat(first.items()).hasSize(256);
        clearInvocations(control);
        assertThatThrownBy(() -> service.browse("bob", "camera", first.nextCursor())).isInstanceOf(ImportProblem.class);
        assertThatThrownBy(() -> service.browse("alice", "wrong", first.nextCursor())).isInstanceOf(ImportProblem.class);
        verifyNoInteractions(control);
        when(device.originalSourceIdentity()).thenReturn("different");
        assertThatThrownBy(() -> service.browse("alice", "camera", first.nextCursor())).hasMessage("SOURCE_CHANGED");
        verify(device, never()).listOriginals(cursor);
        when(device.originalSourceIdentity()).thenReturn("camera-a");
        var next = service.browse("alice", "camera", first.nextCursor());
        assertThat(next.nextCursor()).isNull();
        var id = service.start("alice", "camera", next.items().getFirst().id()).id();
        await(id, "VERIFIED", "FAILED");
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
    }

    @Test void importsExactOriginalAndDeduplicatesAcrossRestartEvenWhenBackupIsOffline() throws Exception {
        UUID id = submit();
        var primary = await(id, "VERIFIED", "FAILED");
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
        service.close();
        open();
        assertThat(service.history("alice")).extracting(OriginalImportService.Status::id).contains(id);
        assertThat(await(submit(), "VERIFIED", "FAILED").duplicate()).isTrue();
        clearInvocations(control);
        Files.createDirectory(backup);
        Files.createFile(backup.resolve(".photographer-backup"));
        service.retryBackup("alice", id);
        await(id, "VERIFIED", "VERIFIED");
        assertThat(Files.readAllBytes(backup.resolve(primary.sha256()))).isEqualTo(bytes);
        verifyNoInteractions(control);
    }

    @Test void retryRestartsAtZeroAfterInterruptedReadEvenWhenSameNameAndSizeAreReused() throws Exception {
        when(device.readOriginal(item, 64L, OriginalImportService.CHUNK)).thenThrow(new IllegalStateException());
        UUID id = submit();
        await(id, "FAILED", null);
        bytes[30] ^= 1;
        doReturn(new OriginalMediaProvider.Chunk(64, Arrays.copyOfRange(bytes, 64, bytes.length),
                (long) bytes.length, true)).when(device).readOriginal(item, 64, OriginalImportService.CHUNK);
        service.retry("alice", id);
        await(id, "VERIFIED", "FAILED");
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
    }

    @Test void foreignSelectionsAreRejectedBeforeCameraResolutionAndForeignJobsStayPrivate() throws Exception {
        UUID token = service.browse("alice", "camera").items().getFirst().id();
        clearInvocations(control);
        assertThatThrownBy(() -> service.start("bob", "camera", token)).isInstanceOf(ImportProblem.class);
        assertThatThrownBy(() -> service.start("alice", "other", token)).isInstanceOf(ImportProblem.class);
        verifyNoInteractions(control);
        UUID id = service.start("alice", "camera", token).id();
        await(id, "VERIFIED", "FAILED");
        assertThat(service.history("bob")).isEmpty();
        assertThatThrownBy(() -> service.original("bob", id)).isInstanceOf(ImportProblem.class);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "sample-iso-high.cr3, 0ffad358d62d59aa037f3ba7b55b5ccf13c1b456c26f4990f700e476b1ca16d9",
            "research/g5xm2-detail-iso1600-ss0p4s-ff1p6-iq3-20260511-201012-02.cr3, e3b30d62772103c8ef88008d084cc75036cb7dd6723b874e71bb782bab16034c"
    })
    void importsCheckedInRawAndCRawAcrossMultipleTransferChunks(String fixtureName, String expectedHash) throws Exception {
        Path fixture = Path.of("../canon-cr3-imageio/src/test/resources/samples").resolve(fixtureName);
        long size = Files.size(fixture);
        var source = new OriginalMediaProvider.Item("handle", "sd", "100CANON", "IMG.CR3", size, "fixed");
        when(device.listOriginals()).thenReturn(new OriginalMediaProvider.Catalog(List.of(source), false));
        when(device.inspectOriginal(source)).thenReturn(source);
        when(device.readOriginal(eq(source), anyLong(), anyInt())).thenAnswer(call -> {
            long offset = call.getArgument(1);
            int maximum = call.getArgument(2);
            byte[] chunk = new byte[(int)Math.min(maximum, size - offset)];
            try (var input = new java.io.RandomAccessFile(fixture.toFile(), "r")) {
                input.seek(offset);
                input.readFully(chunk);
            }
            return new OriginalMediaProvider.Chunk(offset, chunk, size, offset + chunk.length == size);
        });
        UUID id = submit();
        assertThat(await(id, "VERIFIED", "FAILED").sha256()).isEqualTo(expectedHash);
        assertThat(Files.mismatch(fixture, service.original("alice", id))).isEqualTo(-1);
    }

    @Test void changedPhysicalCameraCannotReuseASelection() throws Exception {
        UUID token = service.browse("alice", "camera").items().getFirst().id();
        when(device.originalSourceIdentity()).thenReturn("camera-b");
        var id = service.start("alice", "camera", token).id();
        assertThat(await(id, "FAILED", null).error()).isEqualTo("SOURCE_CHANGED");
        verify(device, never()).readOriginal(any(), anyLong(), anyInt());
    }

    @Test void failsIfContentChangesUnderAnUnchangedSizeAndTimestamp() throws Exception {
        var original = bytes.clone();
        var replacement = bytes.clone();
        replacement[31] ^= 1;
        when(device.readOriginal(item, 0, OriginalImportService.CHUNK))
                .thenReturn(new OriginalMediaProvider.Chunk(0, original, (long) bytes.length, true))
                .thenReturn(new OriginalMediaProvider.Chunk(0, replacement, (long) bytes.length, true));
        assertThat(await(submit(), "FAILED", null).error()).isEqualTo("INTEGRITY");
    }

    @Test void repairsCrashBetweenIntentAndPrimaryPublicationWithoutCameraAccess() throws Exception {
        UUID id = submit();
        var job = await(id, "VERIFIED", "FAILED");
        service.close();
        Path root = temp.resolve("primary");
        Files.move(root.resolve(job.sha256()), root.resolve(id + ".part"));
        Path journal = root.resolve(id + ".json");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(journal.toFile());
        payload.put("state", "PUBLISHING");
        payload.put("backup", "WAITING");
        json.writeValue(journal.toFile(), payload);
        clearInvocations(control);
        open();
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
        assertThat(service.status("alice", id).backup()).isEqualTo("FAILED");
        verifyNoInteractions(control);
    }

    @Test void leavesConflictingBackupFileUntouchedAndPrimaryReadable() throws Exception {
        UUID id = submit();
        var primary = await(id, "VERIFIED", "FAILED");
        Files.createDirectory(backup);
        Files.createFile(backup.resolve(".photographer-backup"));
        Path foreign = Files.writeString(backup.resolve(primary.sha256()), "keep");
        service.retryBackup("alice", id);
        await(id, "VERIFIED", "FAILED");
        assertThat(Files.readString(foreign)).isEqualTo("keep");
        assertThat(Files.readAllBytes(service.original("alice", id))).isEqualTo(bytes);
    }

    @Test void rejectsJpegMasqueradingAsCr3() throws Exception {
        Arrays.fill(bytes, (byte) 0xff);
        UUID id = submit();
        assertThat(await(id, "FAILED", null).error()).isEqualTo("INTEGRITY");
        assertThatThrownBy(() -> service.original("alice", id)).isInstanceOf(ImportProblem.class);
    }
}
