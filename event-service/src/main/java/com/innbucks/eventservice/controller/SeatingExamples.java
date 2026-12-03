package com.innbucks.eventservice.controller;

/**
 * Swagger example bodies for the venue and seating-layout endpoints (TIC-33),
 * one set of records so the POSTs and the GETs show the same venue, layout and
 * version. Messages are the services' own.
 */
final class SeatingExamples {

    private SeatingExamples() {
    }

    static final String VENUE = """
            {"venueId":"3f6c1a2b-8d4e-4f0a-9b1c-2d3e4f5a6b7c","name":"National Sports Stadium","city":"Harare",
             "address":"Bindura Road, Harare","latitude":-17.8214,"longitude":31.089,"shared":true,"editable":false,
             "createdAt":"2026-11-30T10:00:00+02:00","updatedAt":null}""";

    static final String MY_VENUE = """
            {"venueId":"6d5c4b3a-2f1e-4d0c-9b8a-7f6e5d4c3b2a","name":"Reps Theatre","city":"Harare",
             "address":"Second Street Extension, Avondale","latitude":-17.7964,"longitude":31.0402,"shared":false,
             "editable":true,"createdAt":"2026-11-30T10:05:00+02:00","updatedAt":null}""";

    static final String MAP = """
            {"schemaVersion":1,
             "gates":[{"code":"G1","name":"Gate 1","position":{"x":0.0,"y":0.5}}],
             "sections":[
              {"code":"N1","name":"North Stand Lower","type":"SEATED","capacity":40,"gates":["G1"],
               "shape":[{"x":0.1,"y":0.1},{"x":0.4,"y":0.1},{"x":0.4,"y":0.3},{"x":0.1,"y":0.3}],
               "rows":[{"label":"A","seatFrom":1,"seatTo":20},{"label":"B","seatFrom":1,"seatTo":20}]},
              {"code":"S-TERRACE","name":"South Terrace","type":"STANDING","capacity":500,"gates":["G1"],
               "shape":[{"x":0.1,"y":0.7},{"x":0.9,"y":0.7},{"x":0.9,"y":0.9},{"x":0.1,"y":0.9}]}]}""";

    static final String DRAFT_SUMMARY = """
            {"versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d","number":1,"status":"DRAFT","revision":0,
             "sectionCount":2,"seatCount":40,"unitCount":0,"standingCapacity":500,"totalCapacity":540,
             "createdAt":"2026-11-30T10:10:00+02:00"}""";

    static final String LAYOUT = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","kind":"VENUE",
             "venueId":"3f6c1a2b-8d4e-4f0a-9b1c-2d3e4f5a6b7c","venueName":"National Sports Stadium",
             "name":"Football","shared":false,"editable":true,
             "openVersion":""" + DRAFT_SUMMARY + """
            ,"versions":[""" + DRAFT_SUMMARY + """
            ],"createdAt":"2026-11-30T10:10:00+02:00"}""";

    static final String LAYOUT_IN_LIST = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","kind":"VENUE",
             "venueId":"3f6c1a2b-8d4e-4f0a-9b1c-2d3e4f5a6b7c","venueName":"National Sports Stadium",
             "name":"Football","shared":false,"editable":true,
             "openVersion":""" + DRAFT_SUMMARY + """
            ,"createdAt":"2026-11-30T10:10:00+02:00"}""";

    static final String VERSION = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"DRAFT","revision":1,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,"createdAt":"2026-11-30T10:10:00+02:00",
             "updatedAt":"2026-11-30T10:25:00+02:00","content":""" + MAP + "}";

    static final String IMAGE = """
            {"url":"/seating-layouts/images/9f2c41d0b7e85a3c6d1f4e2a8b0c7d5e9f3a1b6c4d8e2f0a7b5c3d1e9f8a6b4c/2048.jpg",
             "width":2048,"height":1366,
             "sizes":[{"width":1024,"height":683,"url":"/seating-layouts/images/9f2c41d0b7e85a3c6d1f4e2a8b0c7d5e9f3a1b6c4d8e2f0a7b5c3d1e9f8a6b4c/1024.jpg"},
                      {"width":2048,"height":1366,"url":"/seating-layouts/images/9f2c41d0b7e85a3c6d1f4e2a8b0c7d5e9f3a1b6c4d8e2f0a7b5c3d1e9f8a6b4c/2048.jpg"}]}""";

    static final String VERSION_WITH_IMAGE = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"DRAFT","revision":1,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,"createdAt":"2026-11-30T10:10:00+02:00",
             "updatedAt":"2026-11-30T10:30:00+02:00","image":""" + IMAGE + """
            ,"content":""" + MAP + "}";

    static final String VIEW_PHOTO = """
            {"url":"/seating-layouts/images/4e1d7a9c0b2f5e8a3c6d9f1b4e7a0c3d6f9b2e5a8c1d4f7b0e3a6c9d2f5b8e1a/2048.jpg",
             "width":2048,"height":1536,
             "sizes":[{"width":1024,"height":768,"url":"/seating-layouts/images/4e1d7a9c0b2f5e8a3c6d9f1b4e7a0c3d6f9b2e5a8c1d4f7b0e3a6c9d2f5b8e1a/1024.jpg"},
                      {"width":2048,"height":1536,"url":"/seating-layouts/images/4e1d7a9c0b2f5e8a3c6d9f1b4e7a0c3d6f9b2e5a8c1d4f7b0e3a6c9d2f5b8e1a/2048.jpg"}]}""";

    static final String VERSION_WITH_VIEW_PHOTO = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"DRAFT","revision":1,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,"createdAt":"2026-11-30T10:10:00+02:00",
             "updatedAt":"2026-11-30T10:30:00+02:00","image":""" + IMAGE + """
            ,"viewPhotos":{"N1":""" + VIEW_PHOTO + """
            },"content":""" + MAP + "}";

    static final String SECTION_404 = """
            {"code":"404 NOT_FOUND","message":"This draft has no section with that code. Save the map with the section first.",
             "data":{"errorCode":"SECTION_NOT_FOUND"}}""";

    static final String APPROVED_VERSION = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"APPROVED","schemaVersion":1,"sectionCount":2,"seatCount":40,"unitCount":0,
             "standingCapacity":500,"totalCapacity":540,"decidedAt":"2026-12-01T09:00:00+02:00",
             "content":""" + MAP + "}";

    static final String VALIDATION_400 = """
            {"code":"400 BAD_REQUEST","message":"Validation failed",
             "data":{"content.sections[0].rows[1].seatTo":"The last seat number must be between the first seat number and 9999.",
                     "content.sections[0].seatsTo":"The map has no field called \\"seatsTo\\"."}}""";

    static final String VENUE_404 = """
            {"code":"404 NOT_FOUND","message":"Venue not found","data":null}""";
    static final String LAYOUT_404 = """
            {"code":"404 NOT_FOUND","message":"Layout not found","data":null}""";
    static final String VERSION_404 = """
            {"code":"404 NOT_FOUND","message":"Layout version not found","data":null}""";
    static final String SHARED_VENUE_403 = """
            {"code":"403 FORBIDDEN","message":"Only InnBucks can change a shared venue.","data":null}""";
    static final String SHARED_LAYOUT_403 = """
            {"code":"403 FORBIDDEN","message":"Only InnBucks can change a shared layout. Copy it to make your own.",
             "data":null}""";
    static final String ROLE_403 = """
            {"code":"403 FORBIDDEN","message":"Forbidden - you do not have the required role (EVENT_ORGANIZER or SUPER_ADMIN)",
             "data":null}""";
    static final String NOT_DRAFT_409 = """
            {"code":"409 CONFLICT","message":"Only a draft can be changed. Start a new draft to change this layout.",
             "data":{"errorCode":"VERSION_NOT_DRAFT","status":"APPROVED"}}""";

    // ------------------------------------------------------------ review (TIC-12)

    static final String SUBMITTED_VERSION = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"SUBMITTED","revision":2,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,
             "submittedAt":"2026-11-30T11:00:00+02:00","createdAt":"2026-11-30T10:10:00+02:00",
             "updatedAt":"2026-11-30T11:00:00+02:00","content":""" + MAP + "}";

    static final String APPROVED_VERSION_STAFF = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"APPROVED","revision":3,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,
             "submittedAt":"2026-11-30T11:00:00+02:00","submittedBy":"events@harare-arts.example",
             "decidedAt":"2026-12-01T09:00:00+02:00","decidedBy":"reviewer@innbucks.co.zw",
             "createdAt":"2026-11-30T10:10:00+02:00","updatedAt":"2026-12-01T09:00:00+02:00",
             "content":""" + MAP + "}";

    static final String REJECTED_VERSION_STAFF = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "number":1,"status":"REJECTED","revision":3,"schemaVersion":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,
             "submittedAt":"2026-11-30T11:00:00+02:00","submittedBy":"events@harare-arts.example",
             "decidedAt":"2026-12-01T09:00:00+02:00","decidedBy":"reviewer@innbucks.co.zw",
             "rejectionReason":"The North Stand has 40 seats on the map but the venue's licence allows 36.",
             "createdAt":"2026-11-30T10:10:00+02:00","updatedAt":"2026-12-01T09:00:00+02:00",
             "content":""" + MAP + "}";

    static final String QUEUE_ITEM = """
            {"layoutId":"5b4a3c2d-1e0f-4a9b-8c7d-6e5f4a3b2c1d","layoutName":"Football","kind":"VENUE",
             "venueId":"3f6c1a2b-8d4e-4f0a-9b1c-2d3e4f5a6b7c","venueName":"National Sports Stadium","shared":false,
             "ownerOrganizerUuid":"8b3a9c0e-9d12-4a3c-9c8a-2a1f0bda1d3e","organizerName":"Harare Arts Festival",
             "versionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d","number":1,"sectionCount":2,"seatCount":40,
             "unitCount":0,"standingCapacity":500,"totalCapacity":540,
             "submittedAt":"2026-11-30T11:00:00+02:00","submittedBy":"events@harare-arts.example"}""";

    static final String NOT_SUBMITTED_409 = """
            {"code":"409 CONFLICT","message":"Only a version waiting for review can be approved.",
             "data":{"errorCode":"VERSION_NOT_SUBMITTED","status":"APPROVED"}}""";
}
