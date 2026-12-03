package com.innbucks.eventservice.dto.seating;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * A layout version's image (TIC-2): the backdrop the sections are drawn over,
 * in 0 to 1 space from its top left. The addresses are relative to the API's
 * base URL and never change, so a client may cache the files for good.
 */
@Schema(name = "LayoutImage")
public record LayoutImageDTO(
        @Schema(description = "The largest file, relative to the API base URL.",
                example = "/seating-layouts/images/9f2c41d0b7e85a3c6d1f4e2a8b0c7d5e9f3a1b6c4d8e2f0a7b5c3d1e9f8a6b4c/2048.jpg")
        String url,
        @Schema(description = "The largest file's width in pixels.", example = "2048") int width,
        @Schema(description = "The largest file's height in pixels.", example = "1366") int height,
        @Schema(description = "Every size it is served at, narrowest first: 1024 wide for phones, and the "
                + "largest. An image up to 1024 wide has one size.")
        List<Size> sizes) {

    public record Size(
            @Schema(example = "1024") int width,
            @Schema(example = "683") int height,
            @Schema(example = "/seating-layouts/images/9f2c41d0b7e85a3c6d1f4e2a8b0c7d5e9f3a1b6c4d8e2f0a7b5c3d1e9f8a6b4c/1024.jpg")
            String url) {
    }
}
