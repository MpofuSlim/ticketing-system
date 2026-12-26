package com.innbucks.eventservice.controller;

/** Swagger bodies for an upload whose turn does not come ({@link com.innbucks.eventservice.upload.UploadLine}). */
final class UploadExamples {

    private UploadExamples() {
    }

    static final String BUSY_429 = """
            {"code":"429 TOO_MANY_REQUESTS","message":"You're already uploading 16 images. Wait for one to finish, then send the next.",
             "data":{"errorCode":"IMAGE_BUSY"}}""";

    static final String BUSY_503 = """
            {"code":"503 SERVICE_UNAVAILABLE","message":"Another image is being processed. Try again in a moment.",
             "data":{"errorCode":"IMAGE_BUSY"}}""";
}
