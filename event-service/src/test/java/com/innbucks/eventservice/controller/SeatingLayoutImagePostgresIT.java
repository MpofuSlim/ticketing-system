package com.innbucks.eventservice.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.innbucks.eventservice.security.AuthDetailsKeys;
import com.innbucks.eventservice.seating.LayoutContent;
import com.innbucks.eventservice.seating.LayoutFixtures;
import com.innbucks.eventservice.testsupport.PostgresIntegrationTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.WebApplicationContext;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/**
 * A layout version's image end to end (TIC-2): the real security chain, real
 * Postgres (V32's tables, the foreign key, V28's freeze trigger).
 */
class SeatingLayoutImagePostgresIT extends PostgresIntegrationTestBase {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired WebApplicationContext wac;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mvc;
    private final UUID organizer = UUID.randomUUID();
    private final String tag = UUID.randomUUID().toString().substring(0, 8);

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(wac).apply(springSecurity()).build();
    }

    private static RequestPostProcessor as(UUID organizerUuid, String... roles) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken("someone@example.com",
                null, Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList());
        Map<String, Object> details = new LinkedHashMap<>();
        if (organizerUuid != null) {
            details.put(AuthDetailsKeys.ORGANIZER_UUID, organizerUuid);
        }
        token.setDetails(details);
        return authentication(token);
    }

    private RequestPostProcessor me() {
        return as(organizer, "EVENT_ORGANIZER");
    }

    private static RequestPostProcessor staff() {
        return as(null, "SUPER_ADMIN");
    }

    private static JsonNode data(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString()).get("data");
    }

    private String newLayout() throws Exception {
        return newLayout(me());
    }

    private String newLayout(RequestPostProcessor who) throws Exception {
        String venueId = data(mvc.perform(post("/venues").with(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Stadium " + tag + "\",\"city\":\"Harare\"}"))
                .andExpect(status().isCreated()).andReturn()).get("venueId").asText();
        return data(mvc.perform(post("/seating-layouts").with(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"" + venueId + "\",\"name\":\"Football " + tag + "\",\"content\":"
                                + JSON.writeValueAsString(LayoutFixtures.stadium()) + "}"))
                .andExpect(status().isCreated()).andReturn()).get("layoutId").asText();
    }

    private static byte[] png(int width, int height, int shade) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(shade, 120, 60));
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private MvcResult upload(String layoutId, int number, byte[] bytes, RequestPostProcessor who) throws Exception {
        return mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/" + number + "/image")
                .file(new MockMultipartFile("image", "backdrop.png", "image/png", bytes)).with(who)).andReturn();
    }

    @Test
    void aDraftTakesAnImage_servedForAnyone_cachedForGood_andTheRevisionDoesNotMove() throws Exception {
        String layoutId = newLayout();
        MvcResult result = upload(layoutId, 1, png(2600, 1500, 10), me());
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode version = data(result);
        assertThat(version.get("revision").asLong()).isZero();
        JsonNode image = version.get("image");
        assertThat(image.get("width").asInt()).isEqualTo(2048);
        assertThat(image.get("height").asInt()).isEqualTo(1182);
        assertThat(image.get("url").asText()).matches("/seating-layouts/images/[0-9a-f]{64}/2048\\.jpg");
        assertThat(image.get("sizes")).hasSize(2);

        // The map can still be saved with the revision loaded before the image.
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(me())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":0,\"content\":" + JSON.writeValueAsString(LayoutFixtures.stadium())
                                + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image.url").value(image.get("url").asText()));

        // Anyone reads the files, with no session, cached for a year.
        for (JsonNode size : image.get("sizes")) {
            MvcResult file = mvc.perform(get(size.get("url").asText()))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", "image/jpeg"))
                    .andExpect(header().string("Cache-Control", "max-age=31536000, public, immutable"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    .andReturn();
            BufferedImage read = ImageIO.read(new ByteArrayInputStream(file.getResponse().getContentAsByteArray()));
            assertThat(read.getWidth()).isEqualTo(size.get("width").asInt());
            assertThat(read.getHeight()).isEqualTo(size.get("height").asInt());
            String etag = file.getResponse().getHeader("ETag");
            mvc.perform(get(size.get("url").asText()).header("If-None-Match", etag))
                    .andExpect(status().isNotModified());
        }
        mvc.perform(get("/seating-layouts/images/" + "0".repeat(64) + "/2048.jpg")).andExpect(status().isNotFound());

        // The layout's version summaries carry it too.
        mvc.perform(get("/seating-layouts/" + layoutId).with(me()))
                .andExpect(jsonPath("$.data.versions[0].image.url").value(image.get("url").asText()));
    }

    @Test
    void theSameImage_isStoredOnce_andAReplacedImageNothingNames_isRemoved() throws Exception {
        String first = newLayout();
        String second = newLayout();
        byte[] backdrop = png(1200, 800, 20);
        String key = data(upload(first, 1, backdrop, me())).get("image").get("url").asText();
        String again = data(upload(second, 1, backdrop, me())).get("image").get("url").asText();
        assertThat(again).isEqualTo(key);
        String hash = key.split("/")[3];
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_layout_images WHERE image_key LIKE ?",
                Integer.class, hash + "%")).isEqualTo(1);

        // Replacing it on one layout keeps it: the other still names it.
        upload(first, 1, png(1200, 800, 30), me());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_layout_images WHERE image_key LIKE ?",
                Integer.class, hash + "%")).isEqualTo(1);
        // Removing it from the other too lets it go, files and all.
        mvc.perform(delete("/seating-layouts/" + second + "/versions/1/image").with(me()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_layout_images WHERE image_key LIKE ?",
                Integer.class, hash + "%")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_layout_image_files WHERE image_key LIKE ?",
                Integer.class, hash + "%")).isZero();
        mvc.perform(get(key)).andExpect(status().isNotFound());
    }

    @Test
    void anApprovedVersion_keepsItsImage_forGood_andANewDraftStartsWithIt() throws Exception {
        String layoutId = newLayout();
        String url = data(upload(layoutId, 1, png(1600, 900, 40), me())).get("image").get("url").asText();
        String versionId = data(mvc.perform(get("/seating-layouts/" + layoutId + "/versions/1").with(me()))
                .andReturn()).get("versionId").asText();
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions/1/submit").with(me())
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":0}")).andExpect(status().isOk());
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions/1/approve").with(staff()))
                .andExpect(status().isOk());

        mvc.perform(get("/seating-layouts/approved/" + versionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.image.url").value(url));
        assertThat(upload(layoutId, 1, png(1600, 900, 50), me()).getResponse().getStatus()).isEqualTo(409);
        mvc.perform(delete("/seating-layouts/" + layoutId + "/versions/1/image").with(me()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("VERSION_NOT_DRAFT"));
        // The database refuses it too, whoever asks.
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE seating_layout_versions SET image_key = NULL, image_width = NULL, image_height = NULL "
                        + "WHERE version_id = ?::uuid", versionId)).hasMessageContaining("approved");

        mvc.perform(post("/seating-layouts/" + layoutId + "/versions").with(me())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated());
        mvc.perform(get("/seating-layouts/" + layoutId + "/versions/2").with(me()))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.image.url").value(url));
    }

    @Test
    void refusals_saySoInTheirOwnWords_andChangeNothing() throws Exception {
        String layoutId = newLayout();
        MvcResult svg = upload(layoutId, 1,
                "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8), me());
        assertThat(svg.getResponse().getStatus()).isEqualTo(400);
        assertThat(data(svg).get("errorCode").asText()).isEqualTo("IMAGE_TYPE");
        MvcResult small = upload(layoutId, 1, png(300, 200, 60), me());
        assertThat(data(small).get("errorCode").asText()).isEqualTo("IMAGE_TOO_SMALL");
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/image").with(me()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("IMAGE_REQUIRED"));
        mvc.perform(get("/seating-layouts/" + layoutId + "/versions/1").with(me()))
                .andExpect(jsonPath("$.data.image").doesNotExist());

        // Nobody else's draft, and never without a session.
        MvcResult stranger = upload(layoutId, 1, png(900, 600, 70), as(UUID.randomUUID(), "EVENT_ORGANIZER"));
        assertThat(stranger.getResponse().getStatus()).isEqualTo(404);
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/image")
                        .file(new MockMultipartFile("image", "x.png", "image/png", png(900, 600, 80))))
                .andExpect(status().isUnauthorized());
    }

    /** An upload whose file says when it is read, and can keep its reader waiting. */
    private static final class WatchedFile extends MockMultipartFile {

        private final AtomicInteger reading;
        private final AtomicInteger most;
        private final CountDownLatch goOn;

        WatchedFile(byte[] content, AtomicInteger reading, AtomicInteger most, CountDownLatch goOn) {
            super("image", "x.png", "image/png", content);
            this.reading = reading;
            this.most = most;
            this.goOn = goOn;
        }

        @Override
        public byte[] getBytes() throws IOException {
            most.accumulateAndGet(reading.incrementAndGet(), Math::max);
            try {
                assertThat(goOn.await(30, TimeUnit.SECONDS)).isTrue();
                return super.getBytes();
            } catch (InterruptedException e) {
                throw new IOException(e);
            } finally {
                reading.decrementAndGet();
            }
        }
    }

    @Test
    void whatRefusesAnUpload_isAskedBeforeItsFileIsRead() throws Exception {
        String layoutId = newLayout();
        AtomicInteger read = new AtomicInteger();
        CountDownLatch open = new CountDownLatch(0);
        WatchedFile svg = new WatchedFile("<svg xmlns=\"x\"/>".getBytes(StandardCharsets.UTF_8),
                new AtomicInteger(), read, open);
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/image").file(svg).with(me()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("IMAGE_TYPE"));
        WatchedFile image = new WatchedFile(png(900, 600, 91), new AtomicInteger(), read, open);
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/image").file(image)
                .with(as(UUID.randomUUID(), "EVENT_ORGANIZER"))).andExpect(status().isNotFound());
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/sections/B99/view-photo").file(image)
                .with(me())).andExpect(status().isNotFound());
        assertThat(read.get()).isZero();

        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/image").file(image).with(me()))
                .andExpect(status().isOk());
        assertThat(read.get()).isEqualTo(1);
    }

    @Test
    void manyUploadsAtOnce_areReadOneAtATime_andOneOrganizerLeavesRoomForTheOthers() throws Exception {
        String mine = newLayout();
        UUID neighbour = UUID.randomUUID();
        String theirs = newLayout(as(neighbour, "EVENT_ORGANIZER"));
        AtomicInteger reading = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch goOn = new CountDownLatch(1);
        ExecutorService browsers = Executors.newFixedThreadPool(24);
        try {
            List<Future<MvcResult>> uploads = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                WatchedFile file = new WatchedFile(png(600, 400, 100 + i), reading, most, goOn);
                uploads.add(browsers.submit(() -> mvc.perform(multipart("/seating-layouts/" + mine
                        + "/versions/1/image").file(file).with(me())).andReturn()));
            }
            // 16 of theirs wait or are worked on; the other four are told at once, while nothing has finished.
            awaitTrue(() -> uploads.stream().filter(Future::isDone).count() == 4);
            for (Future<MvcResult> refused : uploads.stream().filter(Future::isDone).toList()) {
                assertThat(refused.get().getResponse().getStatus()).isEqualTo(429);
                assertThat(data(refused.get()).get("errorCode").asText()).isEqualTo("IMAGE_BUSY");
            }
            // A neighbour still gets in line, and everything else still answers.
            WatchedFile file = new WatchedFile(png(600, 400, 130), reading, most, goOn);
            Future<MvcResult> neighbours = browsers.submit(() -> mvc.perform(multipart("/seating-layouts/" + theirs
                    + "/versions/1/image").file(file).with(as(neighbour, "EVENT_ORGANIZER"))).andReturn());
            mvc.perform(get("/seating-layouts/" + mine).with(me())).andExpect(status().isOk());
            assertThat(neighbours.isDone()).isFalse();

            goOn.countDown();
            assertThat(neighbours.get(60, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
            int saved = 0;
            for (Future<MvcResult> upload : uploads) {
                saved += upload.get(60, TimeUnit.SECONDS).getResponse().getStatus() == 200 ? 1 : 0;
            }
            assertThat(saved).isEqualTo(16);
            assertThat(most.get()).as("files in memory at once").isEqualTo(1);
        } finally {
            goOn.countDown();
            browsers.shutdownNow();
        }
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 4000 && !condition.getAsBoolean(); i++) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test
    void aVehicleLayout_hasNoImage() throws Exception {
        String layoutId = data(mvc.perform(post("/seating-layouts").with(me()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"VEHICLE\",\"name\":\"Bus " + tag + "\",\"content\":"
                                + JSON.writeValueAsString(LayoutFixtures.bus()) + "}"))
                .andExpect(status().isCreated()).andReturn()).get("layoutId").asText();
        MvcResult refused = upload(layoutId, 1, png(900, 600, 90), me());
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(data(refused).get("errorCode").asText()).isEqualTo("VEHICLE_HAS_NO_IMAGE");
    }

    // ------------------------------------------------- section view photos (TIC-145)

    private MvcResult photo(String layoutId, int number, String code, byte[] bytes, RequestPostProcessor who)
            throws Exception {
        return mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/" + number + "/sections/" + code
                + "/view-photo").file(new MockMultipartFile("image", "view.png", "image/png", bytes)).with(who))
                .andReturn();
    }

    @Test
    void aSectionTakesAViewPhoto_besideTheMap_underTheMapsSpelling_andTheRevisionDoesNotMove() throws Exception {
        String layoutId = newLayout();
        MvcResult result = photo(layoutId, 1, "n1", png(1600, 1200, 11), me());
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode version = data(result);
        assertThat(version.get("revision").asLong()).isZero();
        JsonNode view = version.get("viewPhotos").get("N1");
        assertThat(view.get("url").asText()).matches("/seating-layouts/images/[0-9a-f]{64}/1600\\.jpg");
        assertThat(view.get("sizes")).hasSize(2);
        assertThat(version.get("content").toString()).doesNotContain("viewPhoto");
        mvc.perform(get(view.get("url").asText())).andExpect(status().isOk());

        // Unknown section: 404 in its own words, nothing stored.
        MvcResult unknown = photo(layoutId, 1, "B99", png(900, 600, 12), me());
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(data(unknown).get("errorCode").asText()).isEqualTo("SECTION_NOT_FOUND");

        // A map save with the revision loaded before the photo goes through and keeps it.
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(me())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":0,\"content\":" + JSON.writeValueAsString(LayoutFixtures.stadium())
                                + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.viewPhotos.N1.url").value(view.get("url").asText()));

        // Removing it.
        mvc.perform(delete("/seating-layouts/" + layoutId + "/versions/1/sections/N1/view-photo").with(me()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.viewPhotos").doesNotExist());
        String hash = view.get("url").asText().split("/")[3];
        assertThat(jdbc.queryForObject("SELECT count(*) FROM seating_layout_images WHERE image_key LIKE ?",
                Integer.class, hash + "%")).isZero();
    }

    @Test
    void aMapSaveThatDropsASection_dropsItsPhoto() throws Exception {
        String layoutId = newLayout();
        photo(layoutId, 1, "VIP", png(1200, 900, 13), me());
        LayoutContent stadium = LayoutFixtures.stadium();
        LayoutContent withoutVip = new LayoutContent(null, stadium.gates(), stadium.sections().stream()
                .filter(sec -> !"VIP".equals(sec.code())).toList());
        mvc.perform(put("/seating-layouts/" + layoutId + "/versions/1").with(me())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"revision\":0,\"content\":" + JSON.writeValueAsString(withoutVip) + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.viewPhotos").doesNotExist());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM seating_layout_section_photos p
                  JOIN seating_layout_versions v ON v.version_id = p.version_id
                 WHERE v.layout_id = ?::uuid""", Integer.class, layoutId)).isZero();
    }

    @Test
    void anApprovedVersionsPhotos_neverChange_publicReadCarriesThem_andANewDraftKeepsThem() throws Exception {
        String layoutId = newLayout();
        String url = data(photo(layoutId, 1, "S-TERRACE", png(1400, 1000, 14), me()))
                .get("viewPhotos").get("S-TERRACE").get("url").asText();
        String versionId = data(mvc.perform(get("/seating-layouts/" + layoutId + "/versions/1").with(me()))
                .andReturn()).get("versionId").asText();
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions/1/submit").with(me())
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":0}")).andExpect(status().isOk());
        assertThat(photo(layoutId, 1, "N1", png(1400, 1000, 15), me()).getResponse().getStatus()).isEqualTo(409);
        mvc.perform(post("/seating-layouts/" + layoutId + "/versions/1/approve").with(staff()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.viewPhotos.S-TERRACE.url").value(url));

        mvc.perform(get("/seating-layouts/approved/" + versionId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.viewPhotos.S-TERRACE.url").value(url));
        mvc.perform(delete("/seating-layouts/" + layoutId + "/versions/1/sections/S-TERRACE/view-photo").with(me()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.data.errorCode").value("VERSION_NOT_DRAFT"));
        // The database refuses it too, whoever asks.
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM seating_layout_section_photos WHERE version_id = ?::uuid", versionId))
                .hasMessageContaining("Only a DRAFT");

        mvc.perform(post("/seating-layouts/" + layoutId + "/versions").with(me())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated());
        mvc.perform(get("/seating-layouts/" + layoutId + "/versions/2").with(me()))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.viewPhotos.S-TERRACE.url").value(url));

        // Deleting the new draft leaves the approved version's photo, and its image, in place.
        mvc.perform(delete("/seating-layouts/" + layoutId + "/versions/2").with(me()))
                .andExpect(status().is2xxSuccessful());
        mvc.perform(get(url)).andExpect(status().isOk());
    }

    @Test
    void nobodyElse_changesASectionsPhoto() throws Exception {
        String layoutId = newLayout();
        MvcResult stranger = photo(layoutId, 1, "N1", png(900, 600, 16), as(UUID.randomUUID(), "EVENT_ORGANIZER"));
        assertThat(stranger.getResponse().getStatus()).isEqualTo(404);
        mvc.perform(multipart("/seating-layouts/" + layoutId + "/versions/1/sections/N1/view-photo")
                        .file(new MockMultipartFile("image", "x.png", "image/png", png(900, 600, 17))))
                .andExpect(status().isUnauthorized());
    }
}
