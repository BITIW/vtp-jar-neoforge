package io.github.vrawtex.format;

import com.github.luben.zstd.Zstd;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class VrawtexDecoder {
    private static final byte[] MAGIC = {'V', 'R', 'T', 'X'};
    private static final int MAX_SIDE = 22_000;
    private static final int MAX_METADATA = 16 * 1024 * 1024;

    private VrawtexDecoder() {
    }

    public static VrawtexImage decode(byte[] input) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN);
        require(data.remaining() >= 17, "file is too small");

        byte[] magic = new byte[4];
        data.get(magic);
        require(Arrays.equals(magic, MAGIC), "missing VRTX magic");

        int version = u8(data.get());
        require(version == 1 || version == 2, "unsupported VRAWTEX version: " + version);

        int flags = data.getInt();
        long dimMask = data.getLong();
        int pixelFormat = flags >>> 16;
        int features = (flags >>> 8) & 0xff;
        int channels = flags & 0xff;
        require(pixelFormat == 1, "only planar U8 VRAWTEX is supported");
        require(channels == 3 || channels == 4, "unsupported channel count: " + channels);

        int width = (int) (dimMask >>> 32);
        int height = (int) dimMask;
        require(width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE,
                "invalid or unsafe dimensions: " + width + "x" + height);
        int pixels = Math.multiplyExact(width, height);

        int alphaMode = (features >>> 1) & 3;
        boolean hasMetadata = ((features >>> 3) & 1) != 0;
        int colorTransform = version >= 2 ? (features >>> 4) & 3 : 0;

        byte[] metadata = null;
        if (hasMetadata) {
            require(data.remaining() >= 4, "missing metadata length");
            int length = data.getInt();
            require(length >= 0 && length <= MAX_METADATA && data.remaining() >= length,
                    "invalid metadata length: " + length);
            metadata = new byte[length];
            data.get(metadata);
        }

        boolean storedAlpha = channels == 4 && alphaMode != 1 && alphaMode != 2;
        int storedStreams = 3 + (storedAlpha ? 1 : 0);
        List<byte[]> planes = new ArrayList<>(4);
        List<Integer> predictors = new ArrayList<>(4);

        for (int stream = 0; stream < storedStreams; stream++) {
            require(data.remaining() >= 17, "truncated stream header");
            long originalSize = data.getLong();
            long compressedSize = data.getLong();
            int predictor = u8(data.get());
            int expected = stream == 3 && alphaMode == 3 ? (pixels + 7) / 8 : pixels;
            require(originalSize == expected, "stream size mismatch");
            require(compressedSize >= 0 && compressedSize <= data.remaining(), "invalid compressed stream size");

            byte[] compressed = new byte[(int) compressedSize];
            data.get(compressed);
            byte[] plane = Zstd.decompress(compressed, expected);
            require(plane.length == expected, "zstd output size mismatch");
            planes.add(plane);
            predictors.add(predictor);
        }
        require(!data.hasRemaining(), "trailing bytes after stream section");

        if (channels == 4) {
            if (!storedAlpha) {
                byte fill = alphaMode == 2 ? (byte) 0 : (byte) 255;
                byte[] alpha = new byte[pixels];
                Arrays.fill(alpha, fill);
                planes.add(alpha);
                predictors.add(0);
            } else if (alphaMode == 3) {
                byte[] mask = planes.set(3, new byte[pixels]);
                byte[] alpha = planes.get(3);
                for (int i = 0; i < pixels; i++) {
                    alpha[i] = ((mask[i >>> 3] >>> (i & 7)) & 1) != 0 ? (byte) 255 : 0;
                }
                predictors.set(3, 0);
            }
        }

        for (int i = 0; i < planes.size(); i++) {
            decodePredictor(planes.get(i), width, height, predictors.get(i));
        }
        inverseColorTransform(planes, colorTransform);

        byte[] rgba = new byte[Math.multiplyExact(pixels, 4)];
        for (int i = 0; i < pixels; i++) {
            rgba[i * 4] = planes.get(0)[i];
            rgba[i * 4 + 1] = planes.get(1)[i];
            rgba[i * 4 + 2] = planes.get(2)[i];
            rgba[i * 4 + 3] = channels == 4 ? planes.get(3)[i] : (byte) 255;
        }
        return new VrawtexImage(width, height, rgba, metadata);
    }

    private static void decodePredictor(byte[] plane, int width, int height, int predictor) throws IOException {
        require(predictor >= 0 && predictor <= 3, "unsupported predictor: " + predictor);
        if (predictor == 0) {
            return;
        }

        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int index = row + x;
                int encoded = u8(plane[index]);
                int left = x == 0 ? 0 : u8(plane[index - 1]);
                int up = y == 0 ? 0 : u8(plane[index - width]);
                int upLeft = x == 0 || y == 0 ? 0 : u8(plane[index - width - 1]);
                int decoded = switch (predictor) {
                    case 1 -> x == 0 ? encoded : encoded + left;
                    case 2 -> encoded + paeth(left, up, upLeft);
                    case 3 -> encoded + up;
                    default -> throw new IOException("unsupported predictor: " + predictor);
                };
                plane[index] = (byte) decoded;
            }
        }
    }

    private static int paeth(int left, int up, int upLeft) {
        int pa = Math.abs(up - upLeft);
        int pb = Math.abs(left - upLeft);
        int pc = Math.abs(left + up - 2 * upLeft);
        if (pa <= pb && pa <= pc) {
            return left;
        }
        return pb <= pc ? up : upLeft;
    }

    private static void inverseColorTransform(List<byte[]> planes, int transform) throws IOException {
        require(transform >= 0 && transform <= 3, "unsupported color transform: " + transform);
        byte[] r = planes.get(0);
        byte[] g = planes.get(1);
        byte[] b = planes.get(2);
        for (int i = 0; i < r.length; i++) {
            switch (transform) {
                case 1 -> {
                    r[i] = (byte) (r[i] + g[i]);
                    b[i] = (byte) (b[i] + g[i]);
                }
                case 2 -> {
                    g[i] = (byte) (g[i] + r[i]);
                    b[i] = (byte) (b[i] + r[i]);
                }
                case 3 -> {
                    r[i] = (byte) (r[i] + b[i]);
                    g[i] = (byte) (g[i] + b[i]);
                }
                default -> {
                }
            }
        }
    }

    private static int u8(byte value) {
        return value & 0xff;
    }

    private static void require(boolean condition, String message) throws IOException {
        if (!condition) {
            throw new IOException(message);
        }
    }
}
