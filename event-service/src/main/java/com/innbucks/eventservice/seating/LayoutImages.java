package com.innbucks.eventservice.seating;

import com.innbucks.eventservice.dto.seating.LayoutImageDTO;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The rules a venue image's key, sizes and addresses follow (TIC-2), in one
 * place so the processor that makes the files and every read that names them
 * agree without asking the database.
 *
 * <ul>
 *   <li>A key is the SHA-256 of the uploaded bytes (64 lower-case hex) and the
 *       extension of what is served: {@code <hash>.jpg} or {@code <hash>.png}.</li>
 *   <li>An image is served at {@link #LARGE} pixels wide and at {@link #SMALL},
 *       never wider than the upload: an image up to 1024 wide has one size.</li>
 *   <li>A file's address is {@code /seating-layouts/images/<hash>/<width>.<ext>}.
 *       It ends in an image extension so Cloudflare caches it with no rule of
 *       our own, and it never changes, so it is cached for a year.</li>
 * </ul>
 */
public final class LayoutImages {

    /** The widest file served. */
    public static final int LARGE = 2048;
    /** The narrower file, for phones. */
    public static final int SMALL = 1024;

    public static final String PATH = "/seating-layouts/images/";

    private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}\\.(jpg|png)");

    private LayoutImages() {
    }

    public static String key(String hash, String extension) {
        return hash + "." + extension;
    }

    public static boolean isKey(String key) {
        return key != null && KEY.matcher(key).matches();
    }

    public static String hash(String key) {
        return key.substring(0, key.indexOf('.'));
    }

    public static String extension(String key) {
        return key.substring(key.indexOf('.') + 1);
    }

    public static String contentType(String extension) {
        return "png".equals(extension) ? "image/png" : "image/jpeg";
    }

    /** The height of a file {@code width} wide, cut from an image {@code fullWidth} × {@code fullHeight}. */
    public static int heightAt(int width, int fullWidth, int fullHeight) {
        return Math.max(1, (int) Math.round(fullHeight * (double) width / fullWidth));
    }

    /** The widths an image whose largest file is {@code largeWidth} wide is served at, narrowest first. */
    public static List<Integer> widths(int largeWidth) {
        return largeWidth > SMALL ? List.of(SMALL, largeWidth) : List.of(largeWidth);
    }

    public static String url(String key, int width) {
        return PATH + hash(key) + "/" + width + "." + extension(key);
    }

    /** What a read shows of a version's image, or null when it has none. */
    public static LayoutImageDTO view(String key, Integer width, Integer height) {
        if (key == null || width == null || height == null) {
            return null;
        }
        List<LayoutImageDTO.Size> sizes = new ArrayList<>();
        for (int w : widths(width)) {
            sizes.add(new LayoutImageDTO.Size(w, w == width ? height : heightAt(w, width, height), url(key, w)));
        }
        return new LayoutImageDTO(url(key, width), width, height, sizes);
    }
}
