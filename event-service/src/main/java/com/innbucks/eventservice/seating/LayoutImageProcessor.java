package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.exception.ApiProblemException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Turns an uploaded venue image into the files we serve (TIC-2).
 *
 * <ul>
 *   <li><b>What is accepted is decided by the bytes, never the name or the
 *       declared type:</b> PNG, JPEG or WebP. Anything else, SVG above all (it
 *       can carry scripts and links to other servers, and we would serve it from
 *       our own domain), is refused.</li>
 *   <li><b>The size is read from the header before anything is decoded,</b> and
 *       an image over {@link #MAX_PIXELS} or {@link #MAX_SIDE} is refused, so a
 *       small file that claims to be enormous never allocates its pixels.</li>
 *   <li><b>Large images are decoded at reduced size</b> (every n-th pixel, so
 *       the decoded image is at least {@link LayoutImages#LARGE} wide and at most
 *       {@link #MAX_DECODED_PIXELS}), and <b>one image is processed at a time</b>
 *       ({@link #GATE}), so uploads cannot together exhaust the heap.</li>
 *   <li><b>Every image is re-encoded</b> from its pixels alone, which drops
 *       location data, comments, colour profiles and anything hidden after the
 *       image: JPEG at {@link #JPEG_QUALITY}, or PNG when it has transparency.
 *       It is served at {@link LayoutImages#widths} (1024 and 2048 wide, never
 *       wider than the upload).</li>
 * </ul>
 */
@Component
@Slf4j
public class LayoutImageProcessor {

    public static final long MAX_BYTES = 10L * 1024 * 1024;
    public static final long MAX_PIXELS = 25_000_000L;
    public static final int MAX_SIDE = 16_384;
    public static final int MIN_WIDTH = 512;
    static final long MAX_DECODED_PIXELS = 8_000_000L;
    static final float JPEG_QUALITY = 0.85f;
    /** How long an upload waits for the one before it to finish. */
    static final long WAIT_SECONDS = 20;

    private static final Semaphore GATE = new Semaphore(1, true);

    /** What a stored image is: its key and one file per width. */
    public record Processed(String key, int width, int height, List<ImageFile> files) {
    }

    public record ImageFile(int width, int height, byte[] data) {
    }

    enum Format {
        PNG("png"), JPEG("jpeg"), WEBP("webp");

        final String readerName;

        Format(String readerName) {
            this.readerName = readerName;
        }
    }

    /** The SHA-256 of the uploaded bytes, 64 lower-case hex. */
    public static String hash(byte[] upload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(upload));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from this JVM", e);
        }
    }

    /** Refuses an empty, oversized or unsupported upload before any decoding. */
    public static void requireAcceptable(byte[] upload) {
        if (upload == null || upload.length == 0) {
            throw refusal("IMAGE_REQUIRED", "Choose an image to upload.");
        }
        if (upload.length > MAX_BYTES) {
            throw refusal("IMAGE_TOO_LARGE", "The image is larger than 10 MB. A PNG or JPEG about 2048 pixels "
                    + "wide is enough.");
        }
        format(upload);
    }

    /**
     * The image's files. Throws a 400 for anything that is not a readable PNG,
     * JPEG or WebP within the limits, and a 503 when another image has been
     * processing for {@link #WAIT_SECONDS}.
     */
    public Processed process(byte[] upload) {
        requireAcceptable(upload);
        Format format = format(upload);
        boolean acquired;
        try {
            acquired = GATE.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            throw new ApiProblemException(HttpStatus.SERVICE_UNAVAILABLE, "IMAGE_BUSY",
                    "Another image is being processed. Try again in a moment.");
        }
        try {
            return encode(hash(upload), decode(upload, format));
        } finally {
            GATE.release();
        }
    }

    // ---------------------------------------------------------------- decode

    static Format format(byte[] b) {
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A) {
            return Format.PNG;
        }
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return Format.JPEG;
        }
        if (b.length >= 12 && "RIFF".equals(new String(b, 0, 4, StandardCharsets.US_ASCII))
                && "WEBP".equals(new String(b, 8, 4, StandardCharsets.US_ASCII))) {
            return Format.WEBP;
        }
        throw refusal("IMAGE_TYPE", "Upload a PNG, JPEG or WebP image. SVG and other types aren't accepted.");
    }

    private static BufferedImage decode(byte[] upload, Format format) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format.readerName);
        if (!readers.hasNext()) {
            throw new IllegalStateException("No ImageIO reader for " + format);
        }
        ImageReader reader = readers.next();
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            // seekForwardOnly, ignoreMetadata: nothing but the pixels is read.
            reader.setInput(in, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
                    || (long) width * height > MAX_PIXELS) {
                throw refusal("IMAGE_TOO_MANY_PIXELS", "The image is " + width + " × " + height + " pixels. Send "
                        + "at most 25 megapixels and 16384 pixels a side; about 2048 pixels wide is enough.",
                        Map.of("width", width, "height", height));
            }
            if (width < MIN_WIDTH) {
                throw refusal("IMAGE_TOO_SMALL", "The image is " + width + " pixels wide. Send at least "
                        + MIN_WIDTH + "; about 2048 is best.", Map.of("width", width, "height", height));
            }
            ImageReadParam param = reader.getDefaultReadParam();
            int step = subsampling(width, height);
            if (step > 1) {
                param.setSourceSubsampling(step, step, 0, 0);
            }
            BufferedImage image = reader.read(0, param);
            if (image == null) {
                throw unreadable();
            }
            return image;
        } catch (ApiProblemException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            log.warn("Venue image could not be decoded format={} error={}", format, e.toString());
            throw unreadable();
        } finally {
            reader.dispose();
        }
    }

    /**
     * Every n-th pixel: as coarse as possible while the result stays at least
     * {@link LayoutImages#LARGE} wide, then coarser until it is at most
     * {@link #MAX_DECODED_PIXELS}.
     */
    static int subsampling(int width, int height) {
        int step = Math.max(1, width / LayoutImages.LARGE);
        while (decoded(width, step) * decoded(height, step) > MAX_DECODED_PIXELS) {
            step++;
        }
        return step;
    }

    private static long decoded(int side, int step) {
        return (side + step - 1) / step;
    }

    // ---------------------------------------------------------------- encode

    private static Processed encode(String hash, BufferedImage source) {
        boolean alpha = source.getColorModel().hasAlpha();
        String extension = alpha ? "png" : "jpg";
        int largeWidth = Math.min(source.getWidth(), LayoutImages.LARGE);
        int largeHeight = LayoutImages.heightAt(largeWidth, source.getWidth(), source.getHeight());
        BufferedImage large = scale(source, largeWidth, largeHeight, alpha);
        List<ImageFile> files = new ArrayList<>();
        for (int width : LayoutImages.widths(largeWidth)) {
            BufferedImage file = width == largeWidth ? large
                    : scale(large, width, LayoutImages.heightAt(width, largeWidth, largeHeight), alpha);
            files.add(new ImageFile(file.getWidth(), file.getHeight(), write(file, alpha)));
        }
        return new Processed(LayoutImages.key(hash, extension), largeWidth, largeHeight, files);
    }

    /**
     * Scales to {@code width} × {@code height} by averaging each output pixel's
     * area of the source (alpha-weighted, so a transparent pixel adds no colour).
     * Plain array arithmetic, on purpose: no Java2D, so nothing here needs the
     * desktop libraries a slim runtime image may not have. It also leaves every
     * image in one plain RGB or ARGB form, whatever its colour model was.
     */
    static BufferedImage scale(BufferedImage source, int width, int height, boolean alpha) {
        int sw = source.getWidth();
        int sh = source.getHeight();
        int[] in = source.getRGB(0, 0, sw, sh, null, 0, sw);
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            int y0 = (int) ((long) y * sh / height);
            int y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * sh / height));
            for (int x = 0; x < width; x++) {
                int x0 = (int) ((long) x * sw / width);
                int x1 = Math.max(x0 + 1, (int) ((long) (x + 1) * sw / width));
                long a = 0;
                long r = 0;
                long g = 0;
                long b = 0;
                for (int sy = y0; sy < y1; sy++) {
                    int row = sy * sw;
                    for (int sx = x0; sx < x1; sx++) {
                        int p = in[row + sx];
                        int pa = alpha ? p >>> 24 : 255;
                        a += pa;
                        r += (long) ((p >> 16) & 0xFF) * pa;
                        g += (long) ((p >> 8) & 0xFF) * pa;
                        b += (long) (p & 0xFF) * pa;
                    }
                }
                int count = (y1 - y0) * (x1 - x0);
                int oa = (int) (a / count);
                out[y * width + x] = a == 0 ? 0
                        : (oa << 24) | (int) (r / a) << 16 | (int) (g / a) << 8 | (int) (b / a);
            }
        }
        BufferedImage target = new BufferedImage(width, height,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        target.setRGB(0, 0, width, height, out, 0, width);
        return target;
    }

    private static byte[] write(BufferedImage image, boolean png) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (png) {
                if (!ImageIO.write(image, "png", out)) {
                    throw new IllegalStateException("No PNG writer");
                }
                return out.toByteArray();
            }
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(stream);
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
                writer.write(null, new IIOImage(image, null, null), param);
            } finally {
                writer.dispose();
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not encode a venue image", e);
        }
    }

    // ---------------------------------------------------------------- errors

    private static ApiProblemException unreadable() {
        return refusal("IMAGE_UNREADABLE", "We couldn't read this image. Export it again as a PNG or an RGB JPEG.");
    }

    private static ApiProblemException refusal(String code, String message) {
        return refusal(code, message, Map.of());
    }

    private static ApiProblemException refusal(String code, String message, Map<String, Object> extra) {
        return new ApiProblemException(HttpStatus.BAD_REQUEST, code, message, extra);
    }
}
