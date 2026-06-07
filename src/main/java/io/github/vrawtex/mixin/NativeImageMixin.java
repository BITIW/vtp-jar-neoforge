package io.github.vrawtex.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.vrawtex.client.VrawtexTextureInputStream;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.InputStream;

@Mixin(NativeImage.class)
public abstract class NativeImageMixin {
    @Inject(method = "read(Ljava/io/InputStream;)Lcom/mojang/blaze3d/platform/NativeImage;", at = @At("HEAD"), cancellable = true)
    private static void vrawtex$readDirect(InputStream stream, CallbackInfoReturnable<NativeImage> callback) throws IOException {
        readVrawtex(stream, callback);
    }

    @Inject(method = "read(Lcom/mojang/blaze3d/platform/NativeImage$Format;Ljava/io/InputStream;)Lcom/mojang/blaze3d/platform/NativeImage;", at = @At("HEAD"), cancellable = true)
    private static void vrawtex$readDirect(@Nullable NativeImage.Format format, InputStream stream, CallbackInfoReturnable<NativeImage> callback) throws IOException {
        readVrawtex(stream, callback);
    }

    private static void readVrawtex(InputStream stream, CallbackInfoReturnable<NativeImage> callback) throws IOException {
        if (stream instanceof VrawtexTextureInputStream vrawtexStream) {
            try {
                callback.setReturnValue(vrawtexStream.loadNativeImage());
            } finally {
                stream.close();
            }
        }
    }
}
