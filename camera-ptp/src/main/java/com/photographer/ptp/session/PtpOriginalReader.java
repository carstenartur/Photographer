package com.photographer.ptp.session;

import com.photographer.focusstack.common.camera.OriginalMediaProvider;
import com.photographer.ptp.core.*;
import com.photographer.ptp.usb.PtpTransport;

import java.util.ArrayList;
import java.util.concurrent.CancellationException;

import static com.photographer.ptp.core.PtpConstants.*;

/** Bounded, read-only ISO PTP original access under PtpCamera event-loop suspension. */
public final class PtpOriginalReader implements OriginalMediaProvider {
    private final PtpSession session;
    private final PtpDeviceInfo device;

    PtpOriginalReader(PtpSession session, PtpDeviceInfo device) {
        this.session = session;
        this.device = device;
        if (!session.getTransport().supportsBoundedReceive() || device == null
                || !device.supportsOperation(OP_GET_STORAGE_IDS)
                || !device.supportsOperation(OP_GET_OBJECT_HANDLES)
                || !device.supportsOperation(OP_GET_OBJECT_INFO)
                || !device.supportsOperation(OP_GET_PARTIAL_OBJECT)) {
            throw new UnsupportedOperationException("Bounded PTP original access unavailable");
        }
    }

    @Override public String originalSourceIdentity() {
        String identity = device.manufacturer() + "\n" + device.model() + "\n" + device.serialNumber();
        return java.util.UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    private record Position(int[] storages, int storageIndex, int[] handles, int index) implements Cursor {}

    @Override public Catalog listOriginals() { return listOriginals(null); }

    @Override public Catalog listOriginals(Cursor after) {
        Position position = after == null ? new Position(ids(OP_GET_STORAGE_IDS, 16), 0, null, 0) : (Position) after;
        int[] storages = position.storages;
        int[] handles = position.handles;
        int index = position.index;
        int visited = 0;
        var items = new ArrayList<Item>();
        for (int slot = position.storageIndex; slot < storages.length; slot++) {
            int storage = storages[slot];
            if (visited == MAX_ITEMS) return new Catalog(items, false, new Position(storages, slot, handles, index));
            if (handles == null) handles = ids(OP_GET_OBJECT_HANDLES, 65536, storage, 0, 0);
            while (index < handles.length && visited < MAX_ITEMS) {
                int handle = handles[index++];
                visited++;
                PtpObjectInfo info = info(handle);
                if (info.storageId() != storage) throw new PtpException("PTP storage changed");
                if (info.associationType() == 0 && info.compressedSize() > 0) items.add(item(handle, info));
            }
            if (index < handles.length) return new Catalog(items, false, new Position(storages, slot, handles, index));
            handles = null;
            index = 0;
        }
        return new Catalog(items, false);
    }

    @Override public Item inspectOriginal(Item listed) {
        int handle = Integer.parseUnsignedInt(listed.key());
        return item(handle, info(handle));
    }

    @Override public Chunk readOriginal(Item selected, long offset, int limit) {
        if (offset < 0 || offset > 0xffff_ffffL || offset >= selected.size() || limit < 1 || limit > MAX_CHUNK) {
            throw new IllegalArgumentException("Invalid PTP object range");
        }
        int count = (int)Math.min(limit, selected.size() - offset);
        var data = receive(OP_GET_PARTIAL_OBJECT, count, Integer.parseUnsignedInt(selected.key()), (int)offset, count);
        if (data.data().length != count || data.response().getParam1() != count) {
            throw new PtpException("Incomplete PTP partial object");
        }
        return new Chunk(offset, data.data(), selected.size(), offset + count == selected.size());
    }

    private Item item(int handle, PtpObjectInfo info) {
        return new Item(Integer.toUnsignedString(handle), Integer.toUnsignedString(info.storageId()),
                Integer.toUnsignedString(info.parentObject()), info.filename(), info.compressedSize(),
                info.captureDate() + "/" + info.modificationDate() + "/" + info.sequenceNumber());
    }

    private PtpObjectInfo info(int handle) {
        return PtpObjectInfo.parse(receive(OP_GET_OBJECT_INFO, 4096, handle).data());
    }

    private int[] ids(int operation, int maximum, int... parameters) {
        byte[] bytes = receive(operation, 4 + 4 * maximum, parameters).data();
        var reader = new PtpTypeReader(bytes);
        int count = reader.readInt32();
        if (count < 0 || count > maximum || count * 4 != reader.remaining()) {
            throw new PtpException("Invalid PTP identifier count");
        }
        int[] result = new int[count];
        for (int i = 0; i < count; i++) result[i] = reader.readInt32();
        return result;
    }

    private PtpTransport.DataResponse receive(int operation, int limit, int... params) {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
        PtpContainer request = PtpContainer.createCommand(operation, session.nextTransactionId(), params);
        var response = session.getTransport().executeReceiveBounded(request, limit);
        PtpOperationResponse.from(response.response()).checkOk();
        if (response.data().length > limit) throw new PtpException("Excess PTP payload");
        return response;
    }
}
