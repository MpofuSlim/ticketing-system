package com.innbucks.eventservice.service;

import com.innbucks.eventservice.dto.seating.LayoutVersionDTO;
import com.innbucks.eventservice.entity.SeatingLayout;
import com.innbucks.eventservice.entity.SeatingLayoutVersion;
import com.innbucks.eventservice.exception.ApiProblemException;
import com.innbucks.eventservice.exception.NotFoundException;
import com.innbucks.eventservice.repository.SeatingLayoutImageRepository;
import com.innbucks.eventservice.repository.SeatingLayoutVersionRepository;
import com.innbucks.eventservice.seating.LayoutImageProcessor;
import com.innbucks.eventservice.seating.LayoutImages;
import com.innbucks.eventservice.upload.UploadLine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A layout version's image (TIC-2), stored in Postgres (owner decision,
 * 2026-12-03). See {@link LayoutImageProcessor} for what is accepted and how it
 * is re-encoded, and {@link LayoutImages} for keys and addresses.
 *
 * <p>An upload runs in three steps, and the slow one holds no connection:
 * <ol>
 *   <li>a short read: the caller may change the layout, the version is a
 *       DRAFT of a VENUE layout;</li>
 *   <li>with no transaction open, when the upload's turn has come
 *       ({@link UploadLine}, one image at a time): the file is read, processed
 *       unless an image with the same bytes is already stored (its key is the
 *       hash of the upload), and stored in its own short transaction;</li>
 *   <li>a short write: the version is locked, checked again, and given the
 *       image. Its {@code revision} does not move (see
 *       {@link SeatingLayoutVersionRepository#setImage}).</li>
 * </ol>
 * The image the version had before is removed afterwards if nothing else
 * names it. That is best-effort: a failure leaves an unused image, never a
 * broken version.
 */
@Service
@Slf4j
public class SeatingLayoutImageService {

    static final String VEHICLE_HAS_NO_IMAGE = "A vehicle layout has no image: apps draw its seat grid.";

    private final SeatingLayoutService layouts;
    private final SeatingLayoutVersionRepository versions;
    private final SeatingLayoutImageRepository images;
    private final LayoutImageProcessor processor;
    private final UploadLine line = new UploadLine(1);
    private final TransactionTemplate readOnly;
    private final TransactionTemplate write;

    public SeatingLayoutImageService(SeatingLayoutService layouts, SeatingLayoutVersionRepository versions,
                                     SeatingLayoutImageRepository images, LayoutImageProcessor processor,
                                     PlatformTransactionManager transactions) {
        this.layouts = layouts;
        this.versions = versions;
        this.images = images;
        this.processor = processor;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.write = new TransactionTemplate(transactions);
        this.write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Gives a draft its image, replacing any it had. */
    public LayoutVersionDTO upload(SeatingCaller caller, UUID layoutId, int number, MultipartFile upload) {
        readOnly.executeWithoutResult(status -> requireImageableDraft(caller, layoutId, number, false));
        String key = imageKey(caller, upload);
        Change change = write.execute(status -> {
            SeatingLayoutVersion version = requireImageableDraft(caller, layoutId, number, true);
            String previous = version.getImageKey();
            Integer[] size = images.findById(key).map(i -> new Integer[]{i.getWidth(), i.getHeight()})
                    .orElseThrow(() -> new IllegalStateException("Image " + key + " vanished before use"));
            versions.setImage(version.getVersionId(), key, size[0], size[1], now(), caller.actor());
            return new Change(reloaded(caller, version.getVersionId()), previous);
        });
        removeIfUnused(change.previous(), key);
        log.info("Layout image set layoutId={} number={} key={}", layoutId, number, key);
        return change.version();
    }

    /** Removes a draft's image. A draft with none is answered as it is. */
    public LayoutVersionDTO remove(SeatingCaller caller, UUID layoutId, int number) {
        Change change = write.execute(status -> {
            SeatingLayoutVersion version = requireImageableDraft(caller, layoutId, number, true);
            String previous = version.getImageKey();
            if (previous != null) {
                versions.clearImage(version.getVersionId(), now(), caller.actor());
            }
            return new Change(reloaded(caller, version.getVersionId()), previous);
        });
        removeIfUnused(change.previous(), null);
        return change.version();
    }

    /**
     * Gives one section of a draft a photo of its view (TIC-145), replacing
     * any it had. Stored and re-encoded like the backdrop. The section is
     * named by its code in any letter case and kept as the map spells it.
     */
    public LayoutVersionDTO uploadViewPhoto(SeatingCaller caller, UUID layoutId, int number, String sectionCode,
                                            MultipartFile upload) {
        readOnly.executeWithoutResult(status -> section(requireImageableDraft(caller, layoutId, number, false),
                sectionCode));
        String key = imageKey(caller, upload);
        Change change = write.execute(status -> {
            SeatingLayoutVersion version = requireImageableDraft(caller, layoutId, number, true);
            String code = section(version, sectionCode);
            String previous = images.findSectionPhotoKey(version.getVersionId(), code).stream().findFirst()
                    .orElse(null);
            Integer[] size = images.findById(key).map(i -> new Integer[]{i.getWidth(), i.getHeight()})
                    .orElseThrow(() -> new IllegalStateException("Image " + key + " vanished before use"));
            images.deleteSectionPhoto(version.getVersionId(), code);
            images.insertSectionPhoto(version.getVersionId(), code, key, size[0], size[1], now(), caller.actor());
            return new Change(reloaded(caller, version.getVersionId()), previous);
        });
        removeIfUnused(change.previous(), key);
        log.info("Section view photo set layoutId={} number={} section={} key={}", layoutId, number,
                sectionCode, key);
        return change.version();
    }

    /** Removes a section's photo. A section with none is answered as it is. */
    public LayoutVersionDTO removeViewPhoto(SeatingCaller caller, UUID layoutId, int number, String sectionCode) {
        Change change = write.execute(status -> {
            SeatingLayoutVersion version = requireImageableDraft(caller, layoutId, number, true);
            String code = section(version, sectionCode);
            String previous = images.findSectionPhotoKey(version.getVersionId(), code).stream().findFirst()
                    .orElse(null);
            if (previous != null) {
                images.deleteSectionPhoto(version.getVersionId(), code);
            }
            return new Change(reloaded(caller, version.getVersionId()), previous);
        });
        removeIfUnused(change.previous(), null);
        return change.version();
    }

    /** One file's bytes, by the address {@link LayoutImages#url} built. */
    public Optional<byte[]> file(String hash, int width, String extension) {
        String key = LayoutImages.key(hash, extension);
        if (!LayoutImages.isKey(key)) {
            return Optional.empty();
        }
        return readOnly.execute(status -> images.findFile(key, width));
    }

    /** Removes an image nothing names any more; best-effort, in its own transaction. */
    void removeIfUnused(String key, String keep) {
        if (key == null || key.equals(keep)) {
            return;
        }
        try {
            images.deleteIfUnused(key);
        } catch (RuntimeException e) {
            log.warn("Unused layout image not removed key={} error={}", key, e.toString());
        }
    }

    // ---------------------------------------------------------------- helpers

    private record Change(LayoutVersionDTO version, String previous) {
    }

    /**
     * The version (locked for a write; a read-only transaction may not take
     * the lock): one the caller can change, a DRAFT, on a VENUE layout. Hidden
     * is the same 404 as missing.
     */
    private SeatingLayoutVersion requireImageableDraft(SeatingCaller caller, UUID layoutId, int number,
                                                       boolean lock) {
        SeatingLayout layout = layouts.changeable(caller, layoutId);
        SeatingLayoutVersion version = (lock ? versions.lockByLayoutIdAndNumber(layoutId, number)
                : versions.findByLayoutIdAndNumber(layoutId, number))
                .orElseThrow(() -> new NotFoundException(SeatingLayoutService.VERSION_NOT_FOUND));
        if (version.getStatus() != SeatingLayoutVersion.Status.DRAFT) {
            throw new ApiProblemException(HttpStatus.CONFLICT, "VERSION_NOT_DRAFT",
                    "Only a draft can be changed. Start a new draft to change this layout.",
                    Map.of("status", version.getStatus().name()));
        }
        if (layout.getKind() == SeatingLayout.Kind.VEHICLE) {
            throw new ApiProblemException(HttpStatus.BAD_REQUEST, "VEHICLE_HAS_NO_IMAGE", VEHICLE_HAS_NO_IMAGE);
        }
        return version;
    }

    /**
     * The section of the draft's map with this code (any letter case), as the
     * map spells it; else 404 {@code SECTION_NOT_FOUND}.
     */
    private static String section(SeatingLayoutVersion version, String sectionCode) {
        String wanted = sectionCode == null ? "" : sectionCode.trim();
        return SeatingLayoutService.sectionCodes(version.layout()).stream()
                .filter(code -> code.equalsIgnoreCase(wanted))
                .findFirst()
                .orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "SECTION_NOT_FOUND",
                        "This draft has no section with that code. Save the map with the section first."));
    }

    /**
     * The stored image for this upload: an existing one with the same content,
     * else processed and stored now. What its size and first bytes refuse never
     * waits, and the rest is read only when its turn has come.
     */
    private String imageKey(SeatingCaller caller, MultipartFile upload) {
        LayoutImageProcessor.requireAcceptable(upload == null ? 0 : upload.getSize(), firstBytes(upload));
        return line.inTurn(caller.organizerUuid() == null ? caller.actor() : caller.organizerUuid(), () -> {
            byte[] image = bytes(upload);
            return storedKey(LayoutImageProcessor.hash(image))
                    .orElseGet(() -> store(caller, processor.process(image)));
        });
    }

    private static byte[] firstBytes(MultipartFile upload) {
        if (upload == null) {
            return new byte[0];
        }
        try (InputStream in = upload.getInputStream()) {
            return in.readNBytes(LayoutImageProcessor.SIGNATURE_BYTES);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read an uploaded image", e);
        }
    }

    private static byte[] bytes(MultipartFile upload) {
        try {
            return upload.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read an uploaded image", e);
        }
    }

    /** The key an image with these bytes is already stored under, if any. */
    private Optional<String> storedKey(String hash) {
        List<String> found = readOnly.execute(status -> images.findExistingKeys(
                List.of(LayoutImages.key(hash, "jpg"), LayoutImages.key(hash, "png"))));
        return found == null || found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    private String store(SeatingCaller caller, LayoutImageProcessor.Processed processed) {
        write.executeWithoutResult(status -> {
            images.insertImage(processed.key(), processed.width(), processed.height(), now(), caller.actor());
            for (LayoutImageProcessor.ImageFile file : processed.files()) {
                images.insertFile(processed.key(), file.width(), file.height(), file.data());
            }
        });
        log.info("Layout image stored key={} width={} height={} files={}", processed.key(), processed.width(),
                processed.height(), processed.files().size());
        return processed.key();
    }

    private LayoutVersionDTO reloaded(SeatingCaller caller, UUID versionId) {
        SeatingLayoutVersion version = versions.findById(versionId)
                .orElseThrow(() -> new NotFoundException(SeatingLayoutService.VERSION_NOT_FOUND));
        return layouts.versionDto(version, true, caller.staffReader());
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }
}
