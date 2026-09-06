package io.github.vrawtex.format;

import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.MapValue;
import org.msgpack.value.Value;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record VtpTexturePack(
        String name,
        String description,
        String packMcmeta,
        List<MinecraftAtlasMetadata.Sidecar> sidecars,
        Blob icon,
        List<AtlasBlob> atlases
) {
    private static final byte[] MAGIC = {'V', 'R', 'A', 'W', 'V', 'T', 'P', 0};
    private static final int PREAMBLE_LENGTH = 8 + 2 + 8;
    private static final int CONTAINER_VERSION = 1;
    private static final int HEADER_VERSION = 1;
    private static final int MAX_HEADER = 16 * 1024 * 1024;

    public VtpTexturePack {
        sidecars = List.copyOf(sidecars);
        atlases = List.copyOf(atlases);
    }

    public static boolean isTexturePack(byte[] bytes) {
        return bytes.length >= MAGIC.length && Arrays.equals(Arrays.copyOf(bytes, MAGIC.length), MAGIC);
    }

    public static VtpTexturePack decode(byte[] bytes) throws IOException {
        return decode(bytes, bytes.length);
    }

    public static VtpTexturePack readHeader(Path path) throws IOException {
        long fileLength = Files.size(path);
        try (InputStream input = Files.newInputStream(path)) {
            byte[] preamble = input.readNBytes(PREAMBLE_LENGTH);
            require(preamble.length == PREAMBLE_LENGTH, "truncated VTP preamble");
            require(isTexturePack(preamble), "not a VTP texture pack");

            long headerLength = ByteBuffer.wrap(preamble, 10, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            require(headerLength >= 0 && headerLength <= MAX_HEADER, "invalid VTP header length: " + headerLength);
            byte[] header = input.readNBytes(Math.toIntExact(headerLength));
            require(header.length == headerLength, "truncated VTP header");

            byte[] bytes = new byte[Math.addExact(PREAMBLE_LENGTH, Math.toIntExact(headerLength))];
            System.arraycopy(preamble, 0, bytes, 0, PREAMBLE_LENGTH);
            System.arraycopy(header, 0, bytes, PREAMBLE_LENGTH, header.length);
            return decode(bytes, fileLength);
        }
    }

    private static VtpTexturePack decode(byte[] bytes, long fileLength) throws IOException {
        require(bytes.length >= PREAMBLE_LENGTH, "truncated VTP preamble");
        require(isTexturePack(bytes), "not a VTP texture pack");

        ByteBuffer prelude = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        prelude.position(MAGIC.length);
        int containerVersion = Short.toUnsignedInt(prelude.getShort());
        require(containerVersion == CONTAINER_VERSION, "unsupported VTP container version: " + containerVersion);

        long headerLength = prelude.getLong();
        require(headerLength >= 0 && headerLength <= MAX_HEADER, "invalid VTP header length: " + headerLength);
        int headerStart = PREAMBLE_LENGTH;
        int headerEnd = Math.addExact(headerStart, Math.toIntExact(headerLength));
        require(headerEnd <= bytes.length, "truncated VTP header");

        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes, headerStart, Math.toIntExact(headerLength))) {
            MapValue root = unpacker.unpackValue().asMapValue();
            String kind = string(root, "kind", true);
            int version = integer(root, "version", true);
            require("vrawtex.texture_pack".equals(kind), "not vrawtex texture pack metadata");
            require(version == HEADER_VERSION, "unsupported VTP header version: " + version);

            long blobSectionOffset = longInteger(root, "blob_section_offset", true);
            require(blobSectionOffset == headerEnd, "invalid VTP blob_section_offset");

            List<MinecraftAtlasMetadata.Sidecar> sidecars = new ArrayList<>();
            for (Value value : array(root, "sidecars")) {
                MapValue sidecar = value.asMapValue();
                sidecars.add(new MinecraftAtlasMetadata.Sidecar(
                        string(sidecar, "resource", true),
                        string(sidecar, "overlay", false),
                        string(sidecar, "mcmeta", true)
                ));
            }

            Blob icon = null;
            Value iconValue = get(root, "icon");
            if (iconValue != null && !iconValue.isNilValue()) {
                icon = blob(iconValue.asMapValue());
                validateBlob(fileLength, blobSectionOffset, icon, "icon");
            }

            List<AtlasBlob> atlases = new ArrayList<>();
            Set<Integer> atlasIndices = new HashSet<>();
            for (Value value : array(root, "atlases")) {
                MapValue atlas = value.asMapValue();
                AtlasBlob blob = new AtlasBlob(
                        integer(atlas, "index", true),
                        longInteger(atlas, "offset", true),
                        longInteger(atlas, "len", true),
                        integer(atlas, "width", true),
                        integer(atlas, "height", true),
                        integer(atlas, "entries", true)
                );
                require(blob.index() >= 0 && atlasIndices.add(blob.index()),
                        "duplicate or negative VTP atlas index: " + blob.index());
                require(blob.width() > 0 && blob.height() > 0 && blob.entries() > 0,
                        "invalid VTP atlas declaration: " + blob.index());
                validateBlob(fileLength, blobSectionOffset, blob.asBlob(), "atlas");
                atlases.add(blob);
            }
            require(!atlases.isEmpty(), "VTP contains no atlas blobs");
            validateNonOverlapping(icon, atlases);
            require(!unpacker.hasNext(), "trailing values after VTP header");

            return new VtpTexturePack(
                    string(root, "name", true),
                    string(root, "description", false),
                    string(root, "pack_mcmeta", false),
                    sidecars,
                    icon,
                    atlases
            );
        } catch (RuntimeException exception) {
            throw new IOException("invalid VTP MessagePack header", exception);
        }
    }

    public static byte[] copyBlob(byte[] source, Blob blob) {
        int start = Math.toIntExact(blob.offset());
        int end = Math.toIntExact(Math.addExact(blob.offset(), blob.length()));
        return Arrays.copyOfRange(source, start, end);
    }

    private static Blob blob(MapValue map) throws IOException {
        return new Blob(
                longInteger(map, "offset", true),
                longInteger(map, "len", true),
                string(map, "format", false)
        );
    }

    private static void validateBlob(long fileLength, long blobSectionOffset, Blob blob, String kind)
            throws IOException {
        require(blob.offset() >= 0 && blob.length() >= 0, "invalid VTP " + kind + " blob range");
        long end = Math.addExact(blob.offset(), blob.length());
        require(blob.offset() >= blobSectionOffset,
                "VTP " + kind + " blob starts inside the header");
        require(end <= fileLength, "VTP " + kind + " blob range exceeds file size");
        require(end <= Integer.MAX_VALUE, "VTP " + kind + " blob is too large for this build");
    }

    private static void validateNonOverlapping(Blob icon, List<AtlasBlob> atlases)
            throws IOException {
        List<Blob> blobs = new ArrayList<>(atlases.size() + (icon == null ? 0 : 1));
        if (icon != null) {
            blobs.add(icon);
        }
        atlases.stream().map(AtlasBlob::asBlob).forEach(blobs::add);
        blobs.sort(Comparator.comparingLong(Blob::offset));
        long previousEnd = -1;
        for (Blob blob : blobs) {
            require(blob.offset() >= previousEnd, "overlapping VTP blob ranges");
            previousEnd = Math.addExact(blob.offset(), blob.length());
        }
    }

    private static List<Value> array(MapValue map, String key) {
        Value value = get(map, key);
        return value == null || value.isNilValue() ? List.of() : value.asArrayValue().list();
    }

    private static String string(MapValue map, String key, boolean required) throws IOException {
        Value value = get(map, key);
        if (value == null || value.isNilValue()) {
            if (required) {
                throw new IOException("missing VTP field: " + key);
            }
            return null;
        }
        return value.asStringValue().asString();
    }

    private static int integer(MapValue map, String key, boolean required) throws IOException {
        Value value = get(map, key);
        if (value == null || value.isNilValue()) {
            if (required) {
                throw new IOException("missing VTP field: " + key);
            }
            return 0;
        }
        return value.asIntegerValue().asInt();
    }

    private static long longInteger(MapValue map, String key, boolean required) throws IOException {
        Value value = get(map, key);
        if (value == null || value.isNilValue()) {
            if (required) {
                throw new IOException("missing VTP field: " + key);
            }
            return 0;
        }
        return value.asIntegerValue().asLong();
    }

    private static Value get(MapValue map, String key) {
        for (Map.Entry<Value, Value> entry : map.map().entrySet()) {
            Value candidate = entry.getKey();
            if (candidate.isStringValue() && key.equals(candidate.asStringValue().asString())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException(message);
        }
    }

    public record Blob(long offset, long length, String format) {
    }

    public record AtlasBlob(int index, long offset, long length, int width, int height, int entries) {
        private Blob asBlob() {
            return new Blob(offset, length, "vrawtex");
        }
    }
}
