package io.github.vrawtex.format;

import org.junit.jupiter.api.Test;
import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VtpTexturePackTest {
    @Test
    void decodesTexturePackHeaderAndBlobRanges() throws IOException {
        byte[] icon = {1, 2, 3, 4};
        byte[] atlas = {'V', 'R', 'T', 'X', 2};

        byte[] header = header(0, 0, icon.length);
        for (int i = 0; i < 8; i++) {
            long blobSectionOffset = 18L + header.length;
            byte[] next = header(blobSectionOffset, blobSectionOffset, blobSectionOffset + icon.length);
            if (next.length == header.length) {
                header = next;
                break;
            }
            header = next;
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(new byte[]{'V', 'R', 'A', 'W', 'V', 'T', 'P', 0});
        output.writeBytes(leShort(1));
        output.writeBytes(leLong(header.length));
        output.writeBytes(header);
        output.writeBytes(icon);
        output.writeBytes(atlas);

        byte[] bytes = output.toByteArray();
        VtpTexturePack pack = VtpTexturePack.decode(bytes);

        assertTrue(VtpTexturePack.isTexturePack(bytes));
        assertEquals("Fixture Pack", pack.name());
        assertEquals("Tiny fixture", pack.description());
        assertEquals("{\"pack\":{\"description\":\"test\"}}", pack.packMcmeta());
        assertEquals(1, pack.sidecars().size());
        assertEquals("example:textures/block/fallback.png", pack.sidecars().getFirst().resource());
        assertArrayEquals(icon, VtpTexturePack.copyBlob(bytes, pack.icon()));
        assertEquals(1, pack.atlases().size());

        VtpTexturePack.AtlasBlob atlasBlob = pack.atlases().getFirst();
        assertEquals(0, atlasBlob.index());
        assertEquals(32, atlasBlob.width());
        assertEquals(32, atlasBlob.height());
        assertEquals(2, atlasBlob.entries());
        assertArrayEquals(atlas, VtpTexturePack.copyBlob(bytes,
                new VtpTexturePack.Blob(atlasBlob.offset(), atlasBlob.length(), "vrawtex")));
    }

    @Test
    void rejectsOverlappingBlobRanges() {
        byte[] header;
        try {
            header = header(0, 0, 0);
            for (int i = 0; i < 8; i++) {
                long blobSectionOffset = 18L + header.length;
                byte[] next = header(
                        blobSectionOffset,
                        blobSectionOffset,
                        blobSectionOffset + 2
                );
                if (next.length == header.length) {
                    header = next;
                    break;
                }
                header = next;
            }
        } catch (IOException exception) {
            throw new AssertionError(exception);
        }

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(new byte[]{'V', 'R', 'A', 'W', 'V', 'T', 'P', 0});
        output.writeBytes(leShort(1));
        output.writeBytes(leLong(header.length));
        output.writeBytes(header);
        output.writeBytes(new byte[9]);

        byte[] bytes = output.toByteArray();
        assertThrows(IOException.class, () -> VtpTexturePack.decode(bytes));
    }

    private static byte[] header(long blobSectionOffset, long iconOffset, long atlasOffset) throws IOException {
        try (MessageBufferPacker packer = MessagePack.newDefaultBufferPacker()) {
            packer.packMapHeader(9);
            packer.packString("kind").packString("vrawtex.texture_pack");
            packer.packString("version").packInt(1);
            packer.packString("name").packString("Fixture Pack");
            packer.packString("description").packString("Tiny fixture");
            packer.packString("pack_mcmeta").packString("{\"pack\":{\"description\":\"test\"}}");
            packer.packString("sidecars").packArrayHeader(1);
            packer.packMapHeader(3);
            packer.packString("resource").packString("example:textures/block/fallback.png");
            packer.packString("overlay").packNil();
            packer.packString("mcmeta").packString("{\"texture\":{\"blur\":true}}");
            packer.packString("blob_section_offset").packLong(blobSectionOffset);
            packer.packString("icon").packMapHeader(3);
            packer.packString("offset").packLong(iconOffset);
            packer.packString("len").packLong(4);
            packer.packString("format").packString("png");
            packer.packString("atlases").packArrayHeader(1);
            packer.packMapHeader(6);
            packer.packString("index").packInt(0);
            packer.packString("offset").packLong(atlasOffset);
            packer.packString("len").packLong(5);
            packer.packString("width").packInt(32);
            packer.packString("height").packInt(32);
            packer.packString("entries").packInt(2);
            return packer.toByteArray();
        }
    }

    private static byte[] leShort(int value) {
        return ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) value).array();
    }

    private static byte[] leLong(long value) {
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array();
    }
}
