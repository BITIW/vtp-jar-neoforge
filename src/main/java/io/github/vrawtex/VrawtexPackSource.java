package io.github.vrawtex;

import io.github.vrawtex.format.VtpTexturePack;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;

public final class VrawtexPackSource implements RepositorySource {
    private static final PackSelectionConfig SELECTION = new PackSelectionConfig(false, Pack.Position.TOP, false);

    @Override
    public void loadPacks(Consumer<Pack> output) {
        Path resourcePacks = FMLPaths.GAMEDIR.get().resolve("resourcepacks");
        if (!Files.isDirectory(resourcePacks)) {
            return;
        }

        int packFormat = SharedConstants.getCurrentVersion().getPackVersion(PackType.CLIENT_RESOURCES);
        try (Stream<Path> paths = Files.walk(resourcePacks, 4)) {
            paths.filter(Files::isRegularFile)
                    .filter(VrawtexPackSource::isSupportedPack)
                    .sorted()
                    .forEach(path -> addPack(output, resourcePacks, path, packFormat));
        } catch (IOException exception) {
            VrawtexMod.LOGGER.error("Could not scan {}", resourcePacks, exception);
        }
    }

    private static void addPack(Consumer<Pack> output, Path root, Path path, int packFormat) {
        String relative = root.relativize(path).toString().replace('\\', '/');
        String id = "vrawtex/" + Integer.toUnsignedString(relative.hashCode(), 36);
        PackLocationInfo location = new PackLocationInfo(
                id,
                packTitle(path, relative),
                PackSource.DEFAULT,
                Optional.empty()
        );
        try {
            Pack pack = Pack.readMetaAndCreate(
                    location,
                    new VrawtexPackResources.Supplier(path, packFormat),
                    PackType.CLIENT_RESOURCES,
                    SELECTION
            );
            if (pack != null) {
                output.accept(pack);
            }
        } catch (RuntimeException exception) {
            VrawtexMod.LOGGER.error("Could not load VRAWTEX/VTP resource pack {}", path, exception);
        }
    }

    private static Component packTitle(Path path, String relative) {
        if (hasExtension(path, ".vtp")) {
            try {
                return Component.literal(VtpTexturePack.readHeader(path).name());
            } catch (IOException exception) {
                VrawtexMod.LOGGER.warn("Could not read VTP title from {}", path, exception);
            }
        }
        return Component.literal("VRAWTEX: " + relative);
    }

    private static boolean isSupportedPack(Path path) {
        return hasExtension(path, ".vrawtex") || hasExtension(path, ".vtp");
    }

    private static boolean hasExtension(Path path, String extension) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(extension);
    }
}
