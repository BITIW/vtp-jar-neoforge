package io.github.vrawtex;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.vrawtex.client.VrawtexTextureInputStream;
import io.github.vrawtex.format.MinecraftAtlasMetadata;
import io.github.vrawtex.format.VrawtexDecoder;
import io.github.vrawtex.format.VrawtexImage;
import io.github.vrawtex.format.VtpTexturePack;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.AbstractPackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
import net.minecraft.server.packs.metadata.pack.PackMetadataSection;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.util.FastColor;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class VrawtexPackResources extends AbstractPackResources {
    private final Map<ResourceLocation, TextureEntry> textures;
    private final Map<ResourceLocation, byte[]> metadataResources;
    private final Set<String> namespaces;
    private final PackMetadataSection packMetadata;
    private final byte[] iconBytes;
    private final VrawtexImage iconImage;

    private VrawtexPackResources(PackLocationInfo location, Path packPath, int packFormat) throws IOException {
        super(location);
        this.textures = new LinkedHashMap<>();
        this.metadataResources = new LinkedHashMap<>();

        byte[] loadedIconBytes = null;
        VrawtexImage loadedIconImage = null;

        if (isTexturePack(packPath)) {
            VtpTexturePack pack = VtpTexturePack.readHeader(packPath);
            Set<String> activeOverlays = activeOverlays(pack.packMcmeta(), packFormat);
            addSidecars(pack.sidecars(), activeOverlays);

            for (VtpTexturePack.AtlasBlob atlasBlob : pack.atlases()) {
                byte[] atlasBytes = readBlob(packPath, atlasBlob.offset(), atlasBlob.length());
                VrawtexImage atlas = VrawtexDecoder.decode(atlasBytes);
                MinecraftAtlasMetadata metadata = MinecraftAtlasMetadata.decode(atlas.metadata());
                validateAtlasDeclaration(atlasBlob, atlas, metadata);
                addAtlas(atlas, metadata, activeOverlays);
            }

            if (pack.icon() != null) {
                byte[] icon = readBlob(packPath, pack.icon().offset(), pack.icon().length());
                String format = pack.icon().format() == null
                        ? ""
                        : pack.icon().format().toLowerCase(java.util.Locale.ROOT);
                if ("vrawtex".equals(format)) {
                    loadedIconImage = VrawtexDecoder.decode(icon);
                } else if ("png".equals(format)) {
                    loadedIconBytes = icon;
                } else {
                    VrawtexMod.LOGGER.warn(
                            "Ignoring unsupported legacy VTP icon format '{}' in {}",
                            format,
                            packPath
                    );
                }
            }

            this.packMetadata = new PackMetadataSection(Component.literal(pack.description() == null ? "" : pack.description()), packFormat);
        } else {
            byte[] bytes = Files.readAllBytes(packPath);
            VrawtexImage atlas = VrawtexDecoder.decode(bytes);
            MinecraftAtlasMetadata metadata = MinecraftAtlasMetadata.decode(atlas.metadata());
            Set<String> activeOverlays = activeOverlays(metadata.packMcmeta(), packFormat);
            addAtlas(atlas, metadata, activeOverlays);
            this.packMetadata = new PackMetadataSection(Component.literal("VRAWTEX: " + packPath.getFileName()), packFormat);
        }

        this.iconBytes = loadedIconBytes;
        this.iconImage = loadedIconImage;

        Set<String> namespaceSet = new HashSet<>();
        textures.keySet().stream().map(ResourceLocation::getNamespace).forEach(namespaceSet::add);
        metadataResources.keySet().stream().map(ResourceLocation::getNamespace).forEach(namespaceSet::add);
        this.namespaces = Set.copyOf(namespaceSet);
    }

    private static boolean isTexturePack(Path path) throws IOException {
        byte[] prefix = new byte[8];
        try (InputStream input = Files.newInputStream(path)) {
            int read = input.readNBytes(prefix, 0, prefix.length);
            return read == prefix.length && VtpTexturePack.isTexturePack(prefix);
        }
    }

    private static byte[] readBlob(Path path, long offset, long length) throws IOException {
        int size;
        try {
            size = Math.toIntExact(length);
        } catch (ArithmeticException exception) {
            throw new IOException("VTP blob is too large for this build", exception);
        }
        byte[] bytes = new byte[size];
        ByteBuffer target = ByteBuffer.wrap(bytes);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            long position = offset;
            while (target.hasRemaining()) {
                int read = channel.read(target, position);
                if (read < 0) {
                    throw new IOException("truncated VTP blob");
                }
                if (read == 0) {
                    continue;
                }
                position += read;
            }
        }
        return bytes;
    }

    private void addAtlas(VrawtexImage atlas, MinecraftAtlasMetadata metadata, Set<String> activeOverlays) throws IOException {
        for (MinecraftAtlasMetadata.Entry entry : metadata.entries()) {
            if (entry.overlay() == null || activeOverlays.contains(entry.overlay())) {
                ResourceLocation locationId = parseLocation(entry.resource());
                validateEntry(atlas, entry);
                TextureEntry texture = new TextureEntry(atlas, entry);
                if (entry.overlay() == null) {
                    textures.putIfAbsent(locationId, texture);
                } else {
                    textures.put(locationId, texture);
                }
                if (entry.mcmeta() != null) {
                    putMetadata(withSuffix(locationId, ".mcmeta"), entry.overlay(), entry.mcmeta(), activeOverlays);
                }
            }
        }
        addSidecars(metadata.sidecars(), activeOverlays);
    }

    private void addSidecars(Iterable<MinecraftAtlasMetadata.Sidecar> sidecars, Set<String> activeOverlays) throws IOException {
        for (MinecraftAtlasMetadata.Sidecar sidecar : sidecars) {
            if (sidecar.overlay() == null || activeOverlays.contains(sidecar.overlay())) {
                putMetadata(withSuffix(parseLocation(sidecar.resource()), ".mcmeta"), sidecar.overlay(), sidecar.mcmeta(), activeOverlays);
            }
        }
    }

    private void putMetadata(ResourceLocation location, String overlay, String mcmeta, Set<String> activeOverlays) {
        if (overlay == null) {
            metadataResources.putIfAbsent(location, utf8(mcmeta));
        } else if (activeOverlays.contains(overlay)) {
            metadataResources.put(location, utf8(mcmeta));
        }
    }

    @SuppressWarnings("unchecked")
    @Nullable
    @Override
    public <T> T getMetadataSection(MetadataSectionSerializer<T> serializer) {
        return "pack".equals(serializer.getMetadataSectionName()) ? (T) packMetadata : null;
    }

    @Nullable
    @Override
    public IoSupplier<InputStream> getRootResource(String... paths) {
        if (paths.length == 1 && "pack.png".equals(paths[0])) {
            if (iconImage != null) {
                return () -> new VrawtexTextureInputStream(() -> copyWholeImage(iconImage));
            }
            if (iconBytes != null) {
                return () -> new ByteArrayInputStream(iconBytes);
            }
        }
        return null;
    }

    @Nullable
    @Override
    public IoSupplier<InputStream> getResource(PackType type, ResourceLocation location) {
        if (type != PackType.CLIENT_RESOURCES) {
            return null;
        }
        byte[] bytes = metadataResources.get(location);
        if (bytes != null) {
            return () -> new ByteArrayInputStream(bytes);
        }
        if (textures.containsKey(location)) {
            return () -> new VrawtexTextureInputStream(this, location);
        }
        return null;
    }

    @Override
    public void listResources(PackType type, String namespace, String path, PackResources.ResourceOutput output) {
        if (type != PackType.CLIENT_RESOURCES) {
            return;
        }
        textures.forEach((location, entry) -> {
            if (location.getNamespace().equals(namespace) && location.getPath().startsWith(path)) {
                output.accept(location, () -> new VrawtexTextureInputStream(this, location));
            }
        });
        metadataResources.forEach((location, bytes) -> {
            if (location.getNamespace().equals(namespace) && location.getPath().startsWith(path)) {
                output.accept(location, () -> new ByteArrayInputStream(bytes));
            }
        });
    }

    @Override
    public Set<String> getNamespaces(PackType type) {
        return type == PackType.CLIENT_RESOURCES ? namespaces : Set.of();
    }

    @Override
    public void close() {
    }

    public NativeImage loadNativeImage(ResourceLocation location) throws IOException {
        TextureEntry texture = textures.get(location);
        if (texture == null) {
            throw new IOException("missing VRAWTEX texture: " + location);
        }
        return copyRect(texture.atlas(), texture.entry());
    }

    static NativeImage copyRect(VrawtexImage atlas, MinecraftAtlasMetadata.Entry entry) {
        NativeImage image = new NativeImage(entry.width(), entry.height(), false);
        byte[] rgba = atlas.rgba();
        for (int y = 0; y < entry.height(); y++) {
            for (int x = 0; x < entry.width(); x++) {
                int source = ((entry.y() + y) * atlas.width() + entry.x() + x) * 4;
                int r = rgba[source] & 0xff;
                int g = rgba[source + 1] & 0xff;
                int b = rgba[source + 2] & 0xff;
                int a = rgba[source + 3] & 0xff;
                image.setPixelRGBA(x, y, FastColor.ABGR32.color(a, b, g, r));
            }
        }
        return image;
    }

    static NativeImage copyWholeImage(VrawtexImage image) {
        NativeImage nativeImage = new NativeImage(image.width(), image.height(), false);
        byte[] rgba = image.rgba();
        for (int y = 0; y < image.height(); y++) {
            for (int x = 0; x < image.width(); x++) {
                int source = (y * image.width() + x) * 4;
                int r = rgba[source] & 0xff;
                int g = rgba[source + 1] & 0xff;
                int b = rgba[source + 2] & 0xff;
                int a = rgba[source + 3] & 0xff;
                nativeImage.setPixelRGBA(x, y, FastColor.ABGR32.color(a, b, g, r));
            }
        }
        return nativeImage;
    }

    private static void validateEntry(VrawtexImage atlas, MinecraftAtlasMetadata.Entry entry) throws IOException {
        if (entry.x() < 0 || entry.y() < 0 || entry.width() <= 0 || entry.height() <= 0
                || (long) entry.x() + entry.width() > atlas.width()
                || (long) entry.y() + entry.height() > atlas.height()) {
            throw new IOException("atlas entry is outside image: " + entry.resource());
        }
    }

    private static void validateAtlasDeclaration(
            VtpTexturePack.AtlasBlob declared,
            VrawtexImage decoded,
            MinecraftAtlasMetadata metadata
    ) throws IOException {
        if (declared.width() != decoded.width() || declared.height() != decoded.height()) {
            throw new IOException(
                    "VTP atlas #" + declared.index() + " dimensions do not match its VRAWTEX blob"
            );
        }
        if (declared.entries() != metadata.entries().size()) {
            throw new IOException(
                    "VTP atlas #" + declared.index() + " entry count does not match its metadata"
            );
        }
    }

    private static Set<String> activeOverlays(String packMcmeta, int packFormat) {
        Set<String> result = new HashSet<>();
        if (packMcmeta == null) {
            return result;
        }
        try {
            JsonObject root = JsonParser.parseString(packMcmeta).getAsJsonObject();
            if (!root.has("overlays") || !root.getAsJsonObject("overlays").has("entries")) {
                return result;
            }
            for (JsonElement value : root.getAsJsonObject("overlays").getAsJsonArray("entries")) {
                JsonObject entry = value.getAsJsonObject();
                if (matchesFormat(entry.get("formats"), packFormat)) {
                    result.add(entry.get("directory").getAsString());
                }
            }
        } catch (RuntimeException ignored) {
            VrawtexMod.LOGGER.warn("Could not parse embedded pack.mcmeta overlays");
        }
        return result;
    }

    private static boolean matchesFormat(JsonElement formats, int packFormat) {
        if (formats.isJsonPrimitive()) {
            return formats.getAsInt() == packFormat;
        }
        JsonObject range = formats.getAsJsonObject();
        int min = range.has("min_inclusive") ? range.get("min_inclusive").getAsInt() : Integer.MIN_VALUE;
        int max = range.has("max_inclusive") ? range.get("max_inclusive").getAsInt() : Integer.MAX_VALUE;
        return packFormat >= min && packFormat <= max;
    }

    private static ResourceLocation parseLocation(String value) throws IOException {
        ResourceLocation location = ResourceLocation.tryParse(value);
        if (location == null) {
            throw new IOException("invalid resource location in atlas metadata: " + value);
        }
        return location;
    }

    private static ResourceLocation withSuffix(ResourceLocation location, String suffix) {
        return ResourceLocation.fromNamespaceAndPath(location.getNamespace(), location.getPath() + suffix);
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public record Supplier(Path atlasPath, int packFormat) implements Pack.ResourcesSupplier {
        @Override
        public PackResources openPrimary(PackLocationInfo location) {
            try {
                return new VrawtexPackResources(location, atlasPath, packFormat);
            } catch (IOException exception) {
                throw new UncheckedIOException("Could not decode " + atlasPath, exception);
            }
        }

        @Override
        public PackResources openFull(PackLocationInfo location, Pack.Metadata metadata) {
            return openPrimary(location);
        }
    }

    private record TextureEntry(VrawtexImage atlas, MinecraftAtlasMetadata.Entry entry) {
    }
}
