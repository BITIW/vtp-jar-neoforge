package io.github.vrawtex.client;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.vrawtex.VrawtexPackResources;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.io.IOException;

public final class VrawtexTextureInputStream extends ByteArrayInputStream {
    private static final byte[] SENTINEL_TEXTURE_BYTES = new byte[]{'V', 'R', 'A', 'W', 'T', 'E', 'X'};

    private final NativeImageSupplier supplier;

    public VrawtexTextureInputStream(VrawtexPackResources pack, ResourceLocation location) {
        this(() -> pack.loadNativeImage(location));
    }

    public VrawtexTextureInputStream(NativeImageSupplier supplier) {
        super(SENTINEL_TEXTURE_BYTES);
        this.supplier = supplier;
    }

    public NativeImage loadNativeImage() throws IOException {
        return supplier.loadNativeImage();
    }

    @FunctionalInterface
    public interface NativeImageSupplier {
        NativeImage loadNativeImage() throws IOException;
    }
}
