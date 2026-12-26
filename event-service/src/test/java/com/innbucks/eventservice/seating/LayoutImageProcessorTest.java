package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.dto.seating.LayoutImageDTO;
import com.innbucks.eventservice.exception.ApiProblemException;
import org.junit.jupiter.api.Test;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What an uploaded venue image becomes (TIC-2), with no database. */
class LayoutImageProcessorTest {

    private final LayoutImageProcessor processor = new LayoutImageProcessor();

    @Test
    void anOpaqueImage_becomesJpegAt1024And2048_andItsSizesMatchWhatReadsShow() throws IOException {
        byte[] upload = png(image(3000, 2000, false));

        LayoutImageProcessor.Processed done = processor.process(upload);

        assertThat(done.key()).isEqualTo(LayoutImageProcessor.hash(upload) + ".jpg");
        assertThat(done.width()).isEqualTo(2048);
        assertThat(done.height()).isEqualTo(1365);
        assertThat(done.files()).extracting(LayoutImageProcessor.ImageFile::width).containsExactly(1024, 2048);
        for (LayoutImageProcessor.ImageFile file : done.files()) {
            BufferedImage read = ImageIO.read(new ByteArrayInputStream(file.data()));
            assertThat(read.getWidth()).isEqualTo(file.width());
            assertThat(read.getHeight()).isEqualTo(file.height());
            assertThat(file.data()[0] & 0xFF).isEqualTo(0xFF); // JPEG
            assertThat(file.data()[1] & 0xFF).isEqualTo(0xD8);
        }
        LayoutImageDTO view = LayoutImages.view(done.key(), done.width(), done.height());
        assertThat(view.sizes()).extracting(LayoutImageDTO.Size::width, LayoutImageDTO.Size::height)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1024, done.files().get(0).height()),
                        org.assertj.core.groups.Tuple.tuple(2048, done.files().get(1).height()));
        assertThat(view.url()).isEqualTo("/seating-layouts/images/" + LayoutImageProcessor.hash(upload)
                + "/2048.jpg");
    }

    @Test
    void anImageWithTransparency_staysPng() throws IOException {
        LayoutImageProcessor.Processed done = processor.process(png(image(1500, 1000, true)));

        assertThat(done.key()).endsWith(".png");
        assertThat(done.files()).extracting(LayoutImageProcessor.ImageFile::width).containsExactly(1024, 1500);
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(done.files().get(1).data()));
        assertThat(read.getColorModel().hasAlpha()).isTrue();
        assertThat(new Color(read.getRGB(0, 0), true).getAlpha()).isZero();
    }

    @Test
    void anImageUpTo1024Wide_isNeverUpscaled_andHasOneSize() throws IOException {
        LayoutImageProcessor.Processed done = processor.process(jpeg(image(800, 600, false)));

        assertThat(done.width()).isEqualTo(800);
        assertThat(done.files()).hasSize(1);
        assertThat(LayoutImages.view(done.key(), done.width(), done.height()).sizes()).hasSize(1);
    }

    @Test
    void reEncoding_dropsMetadata_comments_andAnythingAfterTheImage() throws IOException {
        byte[] withExif = withApp1(jpeg(image(900, 600, false)), "Exif\0\0GPS -17.82,31.04 secret-location");
        byte[] pngWithText = appendAfterEnd(withTextChunk(png(image(900, 600, false)), "Comment", "secret-comment"),
                "<script>alert(1)</script>");

        for (byte[] upload : new byte[][]{withExif, pngWithText}) {
            for (LayoutImageProcessor.ImageFile file : processor.process(upload).files()) {
                String text = new String(file.data(), StandardCharsets.ISO_8859_1);
                assertThat(text).doesNotContain("Exif", "secret-location", "secret-comment", "<script>");
            }
        }
    }

    @Test
    void svg_andOtherTypes_areRefusedByTheirBytes_whateverTheyAreCalled() {
        assertRefused("<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8), "IMAGE_TYPE");
        assertRefused("GIF89a......".getBytes(StandardCharsets.US_ASCII), "IMAGE_TYPE");
        assertRefused(new byte[0], "IMAGE_REQUIRED");
        assertRefused(null, "IMAGE_REQUIRED");
        byte[] huge = new byte[(int) LayoutImageProcessor.MAX_BYTES + 1];
        huge[0] = (byte) 0x89;
        assertRefused(huge, "IMAGE_TOO_LARGE");
    }

    @Test
    void anImageClaimingTooManyPixels_isRefusedFromItsHeader_beforeDecoding() {
        // A PNG header for 20000 × 20000 with no pixel data at all: refused on
        // the size it claims, so nothing is ever allocated for it.
        ApiProblemException refused = refusal(pngHeaderOnly(20_000, 20_000));
        assertThat(refused.getErrorCode()).isEqualTo("IMAGE_TOO_MANY_PIXELS");
        assertThat(refused.getExtra()).containsEntry("width", 20_000).containsEntry("height", 20_000);

        assertThat(refusal(pngHeaderOnly(5_000, 5_001)).getErrorCode()).isEqualTo("IMAGE_TOO_MANY_PIXELS");
        assertThat(refusal(pngHeaderOnly(20_000, 100)).getErrorCode()).isEqualTo("IMAGE_TOO_MANY_PIXELS");
    }

    @Test
    void aNarrowImage_isRefused() throws IOException {
        ApiProblemException refused = refusal(png(image(300, 200, false)));
        assertThat(refused.getErrorCode()).isEqualTo("IMAGE_TOO_SMALL");
        assertThat(refused.getMessage()).isEqualTo("The image is 300 pixels wide. Send at least 512; about 2048 is best.");
    }

    @Test
    void aBrokenFile_isUnreadable_notAServerError() throws IOException {
        byte[] png = png(image(900, 600, false));
        byte[] truncated = Arrays.copyOf(png, 60);
        assertThat(refusal(truncated).getErrorCode()).isEqualTo("IMAGE_UNREADABLE");
        assertThat(refusal(pngHeaderOnly(900, 600)).getErrorCode()).isEqualTo("IMAGE_UNREADABLE");
    }

    @Test
    void webp_isReadByTheRegisteredReader_andSniffedByItsBytes() {
        assertThat(ImageIO.getImageReadersByFormatName("webp").hasNext()).isTrue();
        byte[] header = "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII);
        assertThat(LayoutImageProcessor.format(header)).isEqualTo(LayoutImageProcessor.Format.WEBP);
    }

    @Test
    void largeImages_areDecodedAtReducedSize_neverNarrowerThan2048_neverOver8Megapixels() {
        assertThat(LayoutImageProcessor.subsampling(2048, 1000)).isEqualTo(1);
        assertThat(LayoutImageProcessor.subsampling(4095, 1900)).isEqualTo(1);
        assertThat(LayoutImageProcessor.subsampling(4095, 2000)).isEqualTo(2); // 8.19 MP decoded
        assertThat(LayoutImageProcessor.subsampling(4096, 3000)).isEqualTo(2);
        assertThat(LayoutImageProcessor.subsampling(6000, 4000)).isEqualTo(2);
        // A tall image: wide enough at every 2nd pixel, but 25 MP needs every 2nd.
        int step = LayoutImageProcessor.subsampling(2500, 10_000);
        long decoded = (long) ((2500 + step - 1) / step) * ((10_000 + step - 1) / step);
        assertThat(decoded).isLessThanOrEqualTo(8_000_000L);
    }

    @Test
    void aProgressiveJpeg_isReadToItsLastPass_andNoFurtherThanTheLimit() throws IOException {
        // A line 3 pixels wide: in the first passes it is a grey smear 8 pixels wide.
        BufferedImage source = image(1600, 1200, false);
        for (int y = 0; y < 1200; y++) {
            for (int x = 1001; x <= 1003; x++) {
                source.setRGB(x, y, 0xFFFFFF);
            }
        }
        byte[] progressive = progressiveJpeg(source);
        assertThat(sharpLine(processor.process(progressive))).isTrue();

        // Far more passes than an encoder writes: what comes after the limit is left out.
        byte[] manyPasses = repeatLastPass(progressive, 20_000);
        assertThat(manyPasses.length).isLessThan((int) LayoutImageProcessor.MAX_BYTES);
        long start = System.nanoTime();
        LayoutImageProcessor.Processed drawn = processor.process(manyPasses);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
        assertThat(sharpLine(drawn)).isTrue();
    }

    private static boolean sharpLine(LayoutImageProcessor.Processed done) throws IOException {
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(done.files().get(1).data()));
        assertThat(read.getWidth()).isEqualTo(1600);
        return (read.getRGB(1002, 100) & 0xFF) > 200 && (read.getRGB(1007, 100) & 0xFF) < 40;
    }

    @Test
    void theSameBytes_alwaysHaveTheSameKey() throws IOException {
        byte[] upload = png(image(900, 600, false));
        assertThat(processor.process(upload).key()).isEqualTo(processor.process(upload.clone()).key());
        assertThat(LayoutImages.isKey(processor.process(upload).key())).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private static ApiProblemException refusal(byte[] upload) {
        try {
            new LayoutImageProcessor().process(upload);
        } catch (ApiProblemException e) {
            return e;
        }
        throw new AssertionError("Expected a refusal");
    }

    private static void assertRefused(byte[] upload, String code) {
        assertThatThrownBy(() -> new LayoutImageProcessor().process(upload))
                .isInstanceOfSatisfying(ApiProblemException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(code);
                    assertThat(e.getStatus().value()).isEqualTo(400);
                });
    }

    static BufferedImage image(int width, int height, boolean alpha) {
        BufferedImage image = new BufferedImage(width, height,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(20, 120, 60));
        g.fillRect(width / 4, height / 4, width / 2, height / 2);
        if (!alpha) {
            g.setColor(Color.DARK_GRAY);
            g.fillRect(0, 0, width / 4, height);
        }
        g.dispose();
        return image;
    }

    static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static byte[] jpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", out);
        return out.toByteArray();
    }

    private static byte[] progressiveJpeg(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** The file's last pass (from its last SOS marker to the end marker), {@code times} more. */
    private static byte[] repeatLastPass(byte[] jpeg, int times) {
        int from = 0;
        for (int i = 0; i + 1 < jpeg.length; i++) {
            if ((jpeg[i] & 0xFF) == 0xFF && (jpeg[i + 1] & 0xFF) == 0xDA) {
                from = i;
            }
        }
        int end = jpeg.length - 2;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, end);
        for (int i = 0; i < times; i++) {
            out.write(jpeg, from, end - from);
        }
        out.write(jpeg, end, 2);
        return out.toByteArray();
    }

    /** An APP1 segment right after the JPEG's start marker. */
    private static byte[] withApp1(byte[] jpeg, String payload) {
        byte[] data = payload.getBytes(StandardCharsets.ISO_8859_1);
        ByteBuffer out = ByteBuffer.allocate(jpeg.length + 4 + data.length);
        out.put(jpeg, 0, 2);
        out.put((byte) 0xFF).put((byte) 0xE1).putShort((short) (data.length + 2)).put(data);
        out.put(jpeg, 2, jpeg.length - 2);
        return out.array();
    }

    /** A tEXt chunk right after IHDR (8-byte signature + 25-byte IHDR chunk). */
    private static byte[] withTextChunk(byte[] png, String keyword, String text) {
        byte[] chunk = chunk("tEXt", (keyword + "\0" + text).getBytes(StandardCharsets.ISO_8859_1));
        ByteBuffer out = ByteBuffer.allocate(png.length + chunk.length);
        out.put(png, 0, 33).put(chunk).put(png, 33, png.length - 33);
        return out.array();
    }

    private static byte[] appendAfterEnd(byte[] file, String trailer) {
        byte[] tail = trailer.getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = Arrays.copyOf(file, file.length + tail.length);
        System.arraycopy(tail, 0, out, file.length, tail.length);
        return out;
    }

    /** A PNG signature and IHDR claiming {@code width} × {@code height}, and nothing else. */
    static byte[] pngHeaderOnly(int width, int height) {
        ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height)
                .put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        byte[] chunk = chunk("IHDR", ihdr.array());
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        return ByteBuffer.allocate(signature.length + chunk.length).put(signature).put(chunk).array();
    }

    private static byte[] chunk(String type, byte[] data) {
        byte[] name = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(name);
        crc.update(data);
        return ByteBuffer.allocate(12 + data.length).putInt(data.length).put(name).put(data)
                .putInt((int) crc.getValue()).array();
    }
}
