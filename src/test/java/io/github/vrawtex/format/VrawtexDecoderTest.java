package io.github.vrawtex.format;

import com.github.luben.zstd.Zstd;
import org.junit.jupiter.api.Test;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class VrawtexDecoderTest {
    @Test
    void decodesVersion2PredictorsAndColorTransform() throws IOException {
        int width = 3;
        int height = 2;
        byte[] rgba = {
                10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120,
                (byte) 130, (byte) 140, (byte) 150, (byte) 160,
                (byte) 170, (byte) 180, (byte) 190, (byte) 200,
                (byte) 210, (byte) 220, (byte) 230, (byte) 240
        };

        byte[] encoded = fixture(width, height, rgba, 0, 1, new int[]{1, 2, 3, 0});
        VrawtexImage decoded = VrawtexDecoder.decode(encoded);

        assertEquals(width, decoded.width());
        assertEquals(height, decoded.height());
        assertArrayEquals(rgba, decoded.rgba());
    }

    @Test
    void decodesOneBitAlphaMask() throws IOException {
        byte[] rgba = {
                1, 2, 3, 0,
                4, 5, 6, (byte) 255,
                7, 8, 9, 0,
                10, 11, 12, (byte) 255
        };

        VrawtexImage decoded = VrawtexDecoder.decode(fixture(2, 2, rgba, 3, 0, new int[]{0, 0, 0, 0}));
        assertArrayEquals(rgba, decoded.rgba());
    }

    @Test
    void decodesMinecraftAtlasMetadataVersion2() throws IOException {
        byte[] bytes;
        try (MessageBufferPacker packer = MessagePack.newDefaultBufferPacker()) {
            packer.packMapHeader(5);
            packer.packString("kind").packString("vrawtex.minecraft_atlas");
            packer.packString("version").packInt(2);
            packer.packString("pack_mcmeta").packNil();
            packer.packString("sidecars").packArrayHeader(0);
            packer.packString("entries").packArrayHeader(1);
            packer.packMapHeader(8);
            packer.packString("resource").packString("minecraft:textures/block/stone.png");
            packer.packString("overlay").packNil();
            packer.packString("x").packInt(2);
            packer.packString("y").packInt(3);
            packer.packString("w").packInt(16);
            packer.packString("h").packInt(16);
            packer.packString("source_width").packInt(16);
            packer.packString("mcmeta").packNil();
            bytes = packer.toByteArray();
        }

        MinecraftAtlasMetadata metadata = MinecraftAtlasMetadata.decode(bytes);
        assertEquals(1, metadata.entries().size());
        assertEquals("minecraft:textures/block/stone.png", metadata.entries().getFirst().resource());
        assertEquals(16, metadata.entries().getFirst().width());
    }

    private static byte[] fixture(int width, int height, byte[] rgba, int alphaMode, int transform, int[] predictors) {
        int pixels = width * height;
        List<byte[]> planes = new ArrayList<>();
        for (int channel = 0; channel < 4; channel++) {
            byte[] plane = new byte[pixels];
            for (int i = 0; i < pixels; i++) {
                plane[i] = rgba[i * 4 + channel];
            }
            planes.add(plane);
        }
        applyColorTransform(planes, transform);

        List<byte[]> streams = new ArrayList<>();
        for (int channel = 0; channel < 3; channel++) {
            streams.add(applyPredictor(planes.get(channel), width, height, predictors[channel]));
        }
        if (alphaMode == 0) {
            streams.add(applyPredictor(planes.get(3), width, height, predictors[3]));
        } else if (alphaMode == 3) {
            byte[] mask = new byte[(pixels + 7) / 8];
            for (int i = 0; i < pixels; i++) {
                if (planes.get(3)[i] != 0) {
                    mask[i >>> 3] |= (byte) (1 << (i & 7));
                }
            }
            streams.add(mask);
        }

        int featureByte = 1 | alphaMode << 1 | transform << 4;
        int flags = 1 << 16 | featureByte << 8 | 4;
        long dimensions = (long) width << 32 | height;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(new byte[]{'V', 'R', 'T', 'X', 2});
        output.writeBytes(leInt(flags));
        output.writeBytes(leLong(dimensions));
        for (int i = 0; i < streams.size(); i++) {
            byte[] stream = streams.get(i);
            byte[] compressed = Zstd.compress(stream);
            output.writeBytes(leLong(stream.length));
            output.writeBytes(leLong(compressed.length));
            output.write(i == 3 && alphaMode == 3 ? 0 : predictors[i]);
            output.writeBytes(compressed);
        }
        return output.toByteArray();
    }

    private static byte[] applyPredictor(byte[] source, int width, int height, int predictor) {
        byte[] result = new byte[source.length];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = y * width + x;
                int current = source[index] & 0xff;
                int left = x == 0 ? 0 : source[index - 1] & 0xff;
                int up = y == 0 ? 0 : source[index - width] & 0xff;
                int upLeft = x == 0 || y == 0 ? 0 : source[index - width - 1] & 0xff;
                int predicted = switch (predictor) {
                    case 0 -> 0;
                    case 1 -> x == 0 ? 0 : left;
                    case 2 -> paeth(left, up, upLeft);
                    case 3 -> up;
                    default -> throw new IllegalArgumentException();
                };
                result[index] = (byte) (current - predicted);
            }
        }
        return result;
    }

    private static int paeth(int left, int up, int upLeft) {
        int pa = Math.abs(up - upLeft);
        int pb = Math.abs(left - upLeft);
        int pc = Math.abs(left + up - 2 * upLeft);
        return pa <= pb && pa <= pc ? left : pb <= pc ? up : upLeft;
    }

    private static void applyColorTransform(List<byte[]> planes, int transform) {
        for (int i = 0; i < planes.get(0).length; i++) {
            byte r = planes.get(0)[i];
            byte g = planes.get(1)[i];
            byte b = planes.get(2)[i];
            if (transform == 1) {
                planes.get(0)[i] = (byte) (r - g);
                planes.get(2)[i] = (byte) (b - g);
            } else if (transform == 2) {
                planes.get(1)[i] = (byte) (g - r);
                planes.get(2)[i] = (byte) (b - r);
            } else if (transform == 3) {
                planes.get(0)[i] = (byte) (r - b);
                planes.get(1)[i] = (byte) (g - b);
            }
        }
    }

    private static byte[] leInt(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array();
    }

    private static byte[] leLong(long value) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
    }
}
