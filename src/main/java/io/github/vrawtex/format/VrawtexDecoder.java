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
    private static final byte[] ANIMATION_MAGIC = {'V', 'R', 'A', 'W', 'A', 'N', 'M', 0};
    private static final int PIXEL_FORMAT_U8 = 1;
    private static final int PIXEL_FORMAT_U16 = 2;
    private static final int MAX_SIDE = 22_000;
    private static final long MAX_RAW_BYTES = 2_000_000_000L;
    private static final int MAX_METADATA = 16 * 1024 * 1024;

    private VrawtexDecoder() {
    }

    /**
     * Decodes a still VRAWTEX v1/v2 image to interleaved RGBA8.
     * Native U16 samples are rounded to eight bits because Minecraft's
     * {@code NativeImage} upload path is byte based.
     */
    public static VrawtexImage decode(byte[] input) throws IOException {
        if (startsWith(input, ANIMATION_MAGIC)) {
            throw new IOException("VRAWANM animations are not Minecraft atlas images");
        }

        try {
            return decodeChecked(input);
        } catch (ArithmeticException exception) {
            throw new IOException("VRAWTEX size arithmetic overflow", exception);
        } catch (RuntimeException exception) {
            throw new IOException("could not decode VRAWTEX", exception);
        }
    }

    private static VrawtexImage decodeChecked(byte[] input) throws IOException {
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
        int sampleBytes = switch (pixelFormat) {
            case PIXEL_FORMAT_U8 -> 1;
            case PIXEL_FORMAT_U16 -> {
                require(version >= 2, "VRAWTEX U16 requires container version 2");
                yield 2;
            }
            default -> throw new IOException("unsupported VRAWTEX pixel format: " + pixelFormat);
        };
        require(channels == 3 || channels == 4, "unsupported channel count: " + channels);

        int width = (int) (dimMask >>> 32);
        int height = (int) dimMask;
        require(width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE,
                "invalid or unsafe dimensions: " + width + "x" + height);
        long pixelCount = Math.multiplyExact((long) width, height);
        long planeSizeLong = Math.multiplyExact(pixelCount, sampleBytes);
        long rawSize = Math.multiplyExact(planeSizeLong, channels);
        require(rawSize <= MAX_RAW_BYTES, "decoded image exceeds the raw-size limit");
        int pixels = Math.toIntExact(pixelCount);
        int planeSize = Math.toIntExact(planeSizeLong);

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
        List<byte[]> planes = new ArrayList<>(storedStreams);
        int[] predictors = new int[storedStreams];

        for (int stream = 0; stream < storedStreams; stream++) {
            require(data.remaining() >= 17, "truncated stream header");
            long originalSize = data.getLong();
            long compressedSize = data.getLong();
            int predictor = u8(data.get());
            int expected = stream == 3 && alphaMode == 3
                    ? Math.toIntExact((pixelCount + 7) / 8)
                    : planeSize;
            require(originalSize == expected, "stream size mismatch");
            require(compressedSize >= 0 && compressedSize <= data.remaining(),
                    "invalid compressed stream size");
            require(predictor >= 0 && predictor <= 3, "unsupported predictor: " + predictor);
            if (stream == 3 && alphaMode == 3) {
                require(predictor == 0, "alpha mask stream must use predictor=none");
            }

            byte[] compressed = new byte[Math.toIntExact(compressedSize)];
            data.get(compressed);
            byte[] plane = Zstd.decompress(compressed, expected);
            require(plane.length == expected, "zstd output size mismatch");
            planes.add(plane);
            predictors[stream] = predictor;
        }
        require(!data.hasRemaining(), "trailing bytes after stream section");

        for (int channel = 0; channel < 3; channel++) {
            decodePredictor(planes.get(channel), width, height, predictors[channel], sampleBytes);
        }
        if (storedAlpha && alphaMode == 0) {
            decodePredictor(planes.get(3), width, height, predictors[3], sampleBytes);
        }
        inverseColorTransform(planes, colorTransform, sampleBytes, pixels);

        byte[] rgba = new byte[Math.multiplyExact(pixels, 4)];
        for (int i = 0; i < pixels; i++) {
            rgba[i * 4] = sampleToU8(planes.get(0), i, sampleBytes);
            rgba[i * 4 + 1] = sampleToU8(planes.get(1), i, sampleBytes);
            rgba[i * 4 + 2] = sampleToU8(planes.get(2), i, sampleBytes);
            rgba[i * 4 + 3] = alphaAt(planes, channels, alphaMode, i, sampleBytes);
        }
        return new VrawtexImage(width, height, rgba, metadata);
    }

    private static byte alphaAt(List<byte[]> planes, int channels, int alphaMode, int pixel,
                                int sampleBytes) {
        if (channels == 3 || alphaMode == 1) {
            return (byte) 255;
        }
        if (alphaMode == 2) {
            return 0;
        }
        if (alphaMode == 3) {
            byte[] mask = planes.get(3);
            return ((mask[pixel >>> 3] >>> (pixel & 7)) & 1) != 0 ? (byte) 255 : 0;
        }
        return sampleToU8(planes.get(3), pixel, sampleBytes);
    }

    private static byte sampleToU8(byte[] plane, int pixel, int sampleBytes) {
        if (sampleBytes == 1) {
            return plane[pixel];
        }
        int sample = readU16(plane, pixel);
        return (byte) ((sample + 128) / 257);
    }

    private static void decodePredictor(byte[] plane, int width, int height, int predictor,
                                        int sampleBytes) {
        if (predictor == 0) {
            return;
        }
        if (sampleBytes == 1) {
            decodePredictorU8(plane, width, height, predictor);
        } else {
            decodePredictorU16(plane, width, height, predictor);
        }
    }

    private static void decodePredictorU8(byte[] plane, int width, int height, int predictor) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int index = row + x;
                int encoded = u8(plane[index]);
                int left = x == 0 ? 0 : u8(plane[index - 1]);
                int up = y == 0 ? 0 : u8(plane[index - width]);
                int upLeft = x == 0 || y == 0 ? 0 : u8(plane[index - width - 1]);
                plane[index] = (byte) predictedValue(encoded, left, up, upLeft, x, predictor);
            }
        }
    }

    private static void decodePredictorU16(byte[] plane, int width, int height, int predictor) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                int index = row + x;
                int encoded = readU16(plane, index);
                int left = x == 0 ? 0 : readU16(plane, index - 1);
                int up = y == 0 ? 0 : readU16(plane, index - width);
                int upLeft = x == 0 || y == 0 ? 0 : readU16(plane, index - width - 1);
                writeU16(plane, index, predictedValue(encoded, left, up, upLeft, x, predictor));
            }
        }
    }

    private static int predictedValue(int encoded, int left, int up, int upLeft, int x,
                                      int predictor) {
        int prediction = switch (predictor) {
            case 1 -> x == 0 ? 0 : left;
            case 2 -> paeth(left, up, upLeft);
            case 3 -> up;
            default -> 0;
        };
        return encoded + prediction;
    }

    private static int paeth(int left, int up, int upLeft) {
        long estimate = (long) left + up - upLeft;
        long leftDistance = Math.abs(estimate - left);
        long upDistance = Math.abs(estimate - up);
        long diagonalDistance = Math.abs(estimate - upLeft);
        if (leftDistance <= upDistance && leftDistance <= diagonalDistance) {
            return left;
        }
        return upDistance <= diagonalDistance ? up : upLeft;
    }

    private static void inverseColorTransform(List<byte[]> planes, int transform,
                                              int sampleBytes, int pixels) throws IOException {
        require(transform >= 0 && transform <= 3, "unsupported color transform: " + transform);
        if (transform == 0) {
            return;
        }

        byte[] r = planes.get(0);
        byte[] g = planes.get(1);
        byte[] b = planes.get(2);
        for (int i = 0; i < pixels; i++) {
            int red = readSample(r, i, sampleBytes);
            int green = readSample(g, i, sampleBytes);
            int blue = readSample(b, i, sampleBytes);
            switch (transform) {
                case 1 -> {
                    red += green;
                    blue += green;
                }
                case 2 -> {
                    green += red;
                    blue += red;
                }
                case 3 -> {
                    red += blue;
                    green += blue;
                }
                default -> {
                }
            }
            writeSample(r, i, sampleBytes, red);
            writeSample(g, i, sampleBytes, green);
            writeSample(b, i, sampleBytes, blue);
        }
    }

    private static int readSample(byte[] plane, int pixel, int sampleBytes) {
        return sampleBytes == 1 ? u8(plane[pixel]) : readU16(plane, pixel);
    }

    private static void writeSample(byte[] plane, int pixel, int sampleBytes, int value) {
        if (sampleBytes == 1) {
            plane[pixel] = (byte) value;
        } else {
            writeU16(plane, pixel, value);
        }
    }

    private static int readU16(byte[] plane, int pixel) {
        int offset = pixel * 2;
        return u8(plane[offset]) | u8(plane[offset + 1]) << 8;
    }

    private static void writeU16(byte[] plane, int pixel, int value) {
        int offset = pixel * 2;
        plane[offset] = (byte) value;
        plane[offset + 1] = (byte) (value >>> 8);
    }

    private static boolean startsWith(byte[] input, byte[] prefix) {
        if (input.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (input[i] != prefix[i]) {
                return false;
            }
        }
        return true;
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
