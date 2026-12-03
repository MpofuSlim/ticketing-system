package com.innbucks.bookingservice.seating;

/** Swagger bodies for the seating plan endpoints (TIC-36); the ids line up across them. */
final class SeatingPlanExamples {

    private SeatingPlanExamples() {
    }

    static final String SAVE_BODY = """
            {"revision":null,"layoutVersionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
             "blocks":[
              {"categoryId":"5d6e7f80-9a1b-4c2d-8e3f-4a5b6c7d8e9f","kind":"SECTION","sectionCode":"F","capacity":300,
               "zoneName":"Golden Circle","zoneShape":[{"x":0.4,"y":0.2},{"x":0.6,"y":0.2},{"x":0.6,"y":0.3},{"x":0.4,"y":0.3}]},
              {"categoryId":"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11","kind":"ROWS","sectionCode":"N1","rows":["A","B"]},
              {"categoryId":"2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091","kind":"UNITS","sectionCode":"VIP","units":["T1","T2"]}],
             "categoryColours":{"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11":"#3b82f6","2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091":"#c9a227"},
             "features":[{"type":"STAGE","name":"Main stage","shape":[{"x":0.4,"y":0.05},{"x":0.6,"y":0.05},{"x":0.6,"y":0.15},{"x":0.4,"y":0.15}]}]}""";

    static final String PLAN = """
            {"eventId":"3fa85f64-5717-4562-b3fc-2c963f66afa6","planId":"0e1f2a3b-4c5d-4e6f-8a9b-0c1d2e3f4a5b",
             "layoutVersionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d","revision":0,"status":"DRAFT","ownEdits":false,
             "totalPlaces":315,"updatedAt":"2026-12-01T10:15:00+02:00",
             "blocks":[
              {"id":"c1d2e3f4-a5b6-4c7d-8e9f-0a1b2c3d4e5f","position":0,
               "categoryId":"5d6e7f80-9a1b-4c2d-8e3f-4a5b6c7d8e9f","kind":"SECTION","sellMode":"BY_COUNT",
               "sectionCode":"F","capacity":300,"placeCount":300,"placesTaken":0,
               "zoneName":"Golden Circle","zoneShape":[{"x":0.4,"y":0.2},{"x":0.6,"y":0.2},{"x":0.6,"y":0.3},{"x":0.4,"y":0.3}]},
              {"id":"d2e3f4a5-b6c7-4d8e-9f0a-1b2c3d4e5f60","position":1,
               "categoryId":"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11","kind":"ROWS","sellMode":"BY_SEAT",
               "sectionCode":"N1","rows":["A","B"],"placeCount":13,"placesTaken":0},
              {"id":"e3f4a5b6-c7d8-4e9f-8a1b-2c3d4e5f6071","position":2,
               "categoryId":"2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091","kind":"UNITS","sellMode":"BY_SEAT",
               "sectionCode":"VIP","units":["T1","T2"],"placeCount":2,"placesTaken":0}],
             "categoryColours":{"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11":"#3b82f6","2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091":"#c9a227"},
             "features":[{"type":"STAGE","name":"Main stage","shape":[{"x":0.4,"y":0.05},{"x":0.6,"y":0.05},{"x":0.6,"y":0.15},{"x":0.4,"y":0.15}]}]}""";

    static final String CHECK = """
            {"code":"200 OK","message":"The plan fits the map",
             "data":{"totalPlaces":315,"eventCapacity":500,
                     "placesByCategory":{"5d6e7f80-9a1b-4c2d-8e3f-4a5b6c7d8e9f":300,
                                         "8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11":13,
                                         "2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091":2}}}""";

    static final String INVALID_400 = """
            {"code":"400 BAD_REQUEST","message":"The seating plan doesn't fit the map.",
             "data":{"errorCode":"SEATING_PLAN_INVALID","blocks":{
               "blocks[1].rows[1]":"Section N1 has no row \\"Z\\".",
               "blocks[2].units[0]":"Unit VIP:T3 is for crew and is never sold.",
               "capacity":"The plan sells 615 places, more than the event's capacity of 500. Raise the event's capacity or sell fewer places."}}}""";

    static final String TAKEN_400 = """
            {"code":"400 BAD_REQUEST","message":"The seating plan doesn't fit the map.",
             "data":{"errorCode":"SEATING_PLAN_INVALID","blocks":{
               "blocks[0].capacity":"120 places are held, sold or kept off sale in this block, so it can't sell fewer than 120."}}}""";

    static final String NOT_APPROVED_400 = """
            {"code":"400 BAD_REQUEST","message":"That seating layout version doesn't exist or isn't approved.",
             "data":{"errorCode":"LAYOUT_NOT_APPROVED"}}""";

    static final String CHANGED_409 = """
            {"code":"409 CONFLICT","message":"This seating plan was changed by someone else just now. Reload it and try again.",
             "data":{"errorCode":"PLAN_CHANGED","revision":4}}""";

    static final String HAS_BOOKINGS_409 = """
            {"code":"409 CONFLICT","message":"This event already has bookings without a place on the map, so it can't get a seating plan.",
             "data":{"errorCode":"EVENT_HAS_BOOKINGS","activeBookings":3}}""";

    static final String NOT_TEMPLATE_409 = """
            {"code":"409 CONFLICT","message":"This event isn't a series template. Save a plan on it directly.",
             "data":{"errorCode":"NOT_A_SERIES_TEMPLATE"}}""";

    static final String PUBLISHED = """
            {"code":"200 OK","message":"Seating plan published",
             "data":{"plan":{"eventId":"3fa85f64-5717-4562-b3fc-2c963f66afa6","planId":"0e1f2a3b-4c5d-4e6f-8a9b-0c1d2e3f4a5b",
               "layoutVersionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d","revision":0,"status":"PUBLISHED",
               "publishedAt":"2026-12-01T11:00:00+02:00","ownEdits":false,"totalPlaces":315,
               "updatedAt":"2026-12-01T10:15:00+02:00","blocks":[],"categoryColours":{}},
              "dates":[{"eventId":"7c8d9e0f-1a2b-4c3d-8e4f-5a6b7c8d9e0f","outcome":"PUBLISHED"},
                       {"eventId":"8d9e0f1a-2b3c-4d4e-9f5a-6b7c8d9e0f1a","outcome":"NOT_READY"},
                       {"eventId":"9e0f1a2b-3c4d-4e5f-8a6b-7c8d9e0f1a2b","outcome":"NO_PLAN"}]}}""";

    static final String NOT_READY_400 = """
            {"code":"400 BAD_REQUEST","message":"The seating plan isn't ready to publish.",
             "data":{"errorCode":"SEATING_PLAN_INVALID","blocks":{
               "categories[2b3c4d5e-6f70-4812-9a3b-4c5d6e7f8091]":"VIP Tables has no places on the map. Give it a block, or remove the ticket type."}}}""";

    static final String IN_USE_409 = """
            {"code":"409 CONFLICT","message":"12 places are held, sold or kept off sale on this plan, so it can't go back to a draft. Pause the event's ticket sales instead.",
             "data":{"errorCode":"PLAN_IN_USE","placesTaken":12}}""";

    static final String PLAN_404 = """
            {"code":"404 NOT_FOUND","message":"Seating plan not found","data":null}""";

    static final String EVENT_404 = """
            {"code":"404 NOT_FOUND","message":"Event not found","data":null}""";

    static final String UNAVAILABLE_503 = """
            {"code":"503 SERVICE_UNAVAILABLE","message":"We couldn't check this event just now. Try again.","data":null}""";

    static final String APPLY = """
            {"code":"200 OK","message":"Seating plan applied to the series' dates",
             "data":{"templateEventId":"3fa85f64-5717-4562-b3fc-2c963f66afa6","dates":[
               {"eventId":"7c8d9e0f-1a2b-4c3d-8e4f-5a6b7c8d9e0f","outcome":"UPDATED"},
               {"eventId":"8d9e0f1a-2b3c-4d4e-9f5a-6b7c8d9e0f1a","outcome":"COPIED"},
               {"eventId":"9e0f1a2b-3c4d-4e5f-8a6b-7c8d9e0f1a2b","outcome":"KEPT_OWN"},
               {"eventId":"0f1a2b3c-4d5e-4f6a-9b7c-8d9e0f1a2b3c","outcome":"KEPT_SOLD"}]}}""";

    static final String PUBLIC_PLAN_200 = """
            {"code":"200 OK","message":"Seating plan retrieved","data":{
              "eventId":"3f0b7c1e-2a4d-4b8e-9c1f-5d6e7a8b9c01",
              "layoutVersionId":"9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
              "mapPath":"/seating-layouts/approved/9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d",
              "salesStatus":"ON_SALE",
              "blocks":[
                {"blockId":"1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d","categoryId":"1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f",
                 "ticketType":"Floor","sectionCode":"F","kind":"SECTION","sellMode":"BY_COUNT",
                 "zoneName":"Golden Circle","zoneShape":[{"x":0.4,"y":0.2},{"x":0.6,"y":0.2},{"x":0.6,"y":0.3},{"x":0.4,"y":0.3}]},
                {"blockId":"2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e","categoryId":"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                 "ticketType":"General","sectionCode":"N1","kind":"ROWS","sellMode":"BY_SEAT","places":["A","B"]},
                {"blockId":"3c4d5e6f-7a8b-4c9d-8e1f-2a3b4c5d6e7f","categoryId":"4e5f6a7b-8c9d-4e0f-9a1b-2c3d4e5f6a7b",
                 "ticketType":"VIP","sectionCode":"VIP","kind":"UNITS","sellMode":"BY_SEAT","places":["T1","T2"]}],
              "categoryColours":{"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11":"#3b82f6","4e5f6a7b-8c9d-4e0f-9a1b-2c3d4e5f6a7b":"#c9a227"},
              "features":[{"type":"STAGE","name":"Main stage","shape":[{"x":0.4,"y":0.05},{"x":0.6,"y":0.05},{"x":0.6,"y":0.15},{"x":0.4,"y":0.15}]}]}}""";

    static final String AVAILABILITY_200 = """
            {"code":"200 OK","message":"Seating availability retrieved","data":{
              "eventId":"3f0b7c1e-2a4d-4b8e-9c1f-5d6e7a8b9c01","salesStatus":"ON_SALE","pollSeconds":10,
              "blocks":[
                {"blockId":"1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d","categoryId":"1c2d3e4f-5a6b-4c7d-8e9f-0a1b2c3d4e5f",
                 "sectionCode":"F","sellMode":"BY_COUNT","level":"AVAILABLE","currentPrice":25.00},
                {"blockId":"2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e","categoryId":"8f1d4a3e-1c0f-4d19-9a0b-1f4d9b6a7c11",
                 "sectionCode":"N1","sellMode":"BY_SEAT","level":"FEW_LEFT","currentPrice":100.00,
                 "priceTierName":"Early bird","held":["N1:A:3"],"sold":["N1:A:1","N1:A:2"],"unavailable":[]},
                {"blockId":"3c4d5e6f-7a8b-4c9d-8e1f-2a3b4c5d6e7f","categoryId":"4e5f6a7b-8c9d-4e0f-9a1b-2c3d4e5f6a7b",
                 "sectionCode":"VIP","sellMode":"BY_SEAT","level":"SOLD_OUT","currentPrice":500.00,
                 "held":[],"sold":["VIP:T1","VIP:T2"],"unavailable":[]}]}}""";

    static final String PUBLIC_404 = """
            {"code":"404 NOT_FOUND","message":"Seating plan not found","data":null}""";

    static final String PUBLIC_503 = """
            {"code":"503 SERVICE_UNAVAILABLE","message":"We're having trouble reaching part of the system right now. Please try again in a moment.","data":null}""";

    // ------------------------------------------------- seats kept off sale (TIC-7)

    static final String HOLDS_200 = """
            {"code":"200 OK","message":"Seats kept off sale retrieved","data":{"count":2,"seats":[
             {"seatKey":"N1:A:12","sectionCode":"N1","blockId":"3f1c2b4a-5d6e-4f70-8a91-b2c3d4e5f607",
              "categoryId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","reason":"Camera position","heldBy":"You",
              "heldAt":"2026-12-03T12:30:00+02:00"},
             {"seatKey":"N1:A:13","sectionCode":"N1","blockId":"3f1c2b4a-5d6e-4f70-8a91-b2c3d4e5f607",
              "categoryId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","reason":"Camera position","heldBy":"You",
              "heldAt":"2026-12-03T12:30:00+02:00"}],
             "blocks":[{"blockId":"8a7b6c5d-4e3f-4a2b-9c1d-0e9f8a7b6c5d","sectionCode":"F",
              "categoryId":"1b2c3d4e-5f60-4718-92a3-b4c5d6e7f809","capacity":400,"sold":120,"held":4,
              "keptOffSale":20,"free":256,"reason":"Sponsor allocation","heldBy":"You",
              "heldAt":"2026-12-03T13:00:00+02:00"}]}}""";

    static final String HOLD_200 = """
            {"code":"200 OK","message":"Seats kept off sale","data":{"held":[
             {"seatKey":"N1:A:12","sectionCode":"N1","blockId":"3f1c2b4a-5d6e-4f70-8a91-b2c3d4e5f607",
              "categoryId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","reason":"Camera position","heldBy":"You",
              "heldAt":"2026-12-03T12:30:00+02:00"}],"alreadyHeld":["N1:A:13"]}}""";

    static final String HOLD_SEAT_NOT_ON_PLAN_400 = """
            {"code":"400 BAD_REQUEST","message":"Seat N1:Z:99 isn't sold by seat on this plan, so there's nothing to keep off sale.",
             "data":{"errorCode":"SEAT_NOT_ON_PLAN","seatKeys":{"N1:Z:99":"Seat N1:Z:99 isn't sold by seat on this plan, so there's nothing to keep off sale."}}}""";

    static final String HOLD_REASON_400 = """
            {"code":"400 BAD_REQUEST","message":"Say why these seats are kept off sale, e.g. Camera position.",
             "data":{"errorCode":"REASON_REQUIRED"}}""";

    static final String HOLD_SEAT_TAKEN_409 = """
            {"code":"409 CONFLICT","message":"Seat N1:A:7 is held for a buyer or sold, so can't be kept off sale. Nothing was changed.",
             "data":{"errorCode":"SEAT_TAKEN","seatKeys":["N1:A:7"]}}""";

    static final String RELEASE_200 = """
            {"code":"200 OK","message":"Seats back on sale","data":{"released":["N1:A:12"],"notHeld":["N1:A:7"]}}""";

    static final String HOLD_HISTORY_200 = """
            {"code":"200 OK","message":"Seat holds history retrieved","data":[
             {"seatKey":"N1:A:12","action":"RELEASE","reason":"Camera moved","by":"InnBucks","at":"2026-12-03T15:00:00+02:00"},
             {"seatKey":"N1:A:12","action":"HOLD","reason":"Camera position","by":"You","at":"2026-12-03T12:30:00+02:00"}]}""";

    static final String BLOCK_HOLD_200 = """
            {"code":"200 OK","message":"Places kept off sale","data":{"blockId":"8a7b6c5d-4e3f-4a2b-9c1d-0e9f8a7b6c5d",
             "sectionCode":"F","categoryId":"1b2c3d4e-5f60-4718-92a3-b4c5d6e7f809","capacity":400,"sold":120,"held":4,
             "keptOffSale":20,"free":256,"reason":"Sponsor allocation","heldBy":"You",
             "heldAt":"2026-12-03T13:00:00+02:00"}}""";

    static final String BLOCK_HOLD_NOT_ENOUGH_409 = """
            {"code":"409 CONFLICT","message":"Only 276 of section F's places can be kept off sale: the rest are sold or held for buyers. Nothing was changed.",
             "data":{"errorCode":"NOT_ENOUGH_PLACES","mostYouCanKeep":276,"places":300}}""";

    static final String BLOCK_NOT_FOUND_404 = """
            {"code":"404 NOT_FOUND","message":"This plan has no block sold by count with that id.",
             "data":{"errorCode":"BLOCK_NOT_FOUND"}}""";
}
