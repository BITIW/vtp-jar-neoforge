package io.github.vrawtex.format;

import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.ArrayValue;
import org.msgpack.value.MapValue;
import org.msgpack.value.Value;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public record MinecraftAtlasMetadata(
        int version,
        String packMcmeta,
        List<Sidecar> sidecars,
        List<Entry> entries
) {
    public static MinecraftAtlasMetadata decode(byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new IOException("VRAWTEX file has no metadata");
        }
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(bytes)) {
            MapValue root = unpacker.unpackValue().asMapValue();
            String kind = string(root, "kind", true);
            int version = integer(root, "version", true);
            if (!"vrawtex.minecraft_atlas".equals(kind) || version != 2) {
                throw new IOException("not a supported vrawtex.minecraft_atlas v2");
            }

            List<Sidecar> sidecars = new ArrayList<>();
            for (Value value : array(root, "sidecars")) {
                MapValue sidecar = value.asMapValue();
                sidecars.add(new Sidecar(
                        string(sidecar, "resource", true),
                        string(sidecar, "overlay", false),
                        string(sidecar, "mcmeta", true)
                ));
            }

            List<Entry> entries = new ArrayList<>();
            for (Value value : array(root, "entries")) {
                MapValue entry = value.asMapValue();
                entries.add(new Entry(
                        string(entry, "resource", true),
                        string(entry, "overlay", false),
                        integer(entry, "x", true),
                        integer(entry, "y", true),
                        integer(entry, "w", true),
                        integer(entry, "h", true),
                        string(entry, "mcmeta", false)
                ));
            }
            return new MinecraftAtlasMetadata(version, string(root, "pack_mcmeta", false), sidecars, entries);
        } catch (RuntimeException exception) {
            throw new IOException("invalid minecraft-atlas MessagePack metadata", exception);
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
                throw new IOException("missing metadata field: " + key);
            }
            return null;
        }
        return value.asStringValue().asString();
    }

    private static int integer(MapValue map, String key, boolean required) throws IOException {
        Value value = get(map, key);
        if (value == null || value.isNilValue()) {
            if (required) {
                throw new IOException("missing metadata field: " + key);
            }
            return 0;
        }
        return value.asIntegerValue().asInt();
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

    public record Sidecar(String resource, String overlay, String mcmeta) {
    }

    public record Entry(String resource, String overlay, int x, int y, int width, int height, String mcmeta) {
    }
}
