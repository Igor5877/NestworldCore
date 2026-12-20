package net.nestworld.compat.cucumber.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.nestworld.compat.cucumber.gate.Gate;

/**
 * The single owner of config/cucumber-tags.json. Pure Java (no Minecraft), unit-tested. Every method is synchronized: one
 * read-merge-validate-publish cycle at a time, and the caller (the reload coordinator) only calls it from the thread that
 * applies resources, never from recipe workers or Netty.
 * <p>Write protocol: unique temp file in the same directory → full content → force(true) → close → re-read + strict parse +
 * key check → refresh .bak (also temp + atomic move) → re-check that the main file still has the hash we last saw →
 * ATOMIC_MOVE over the main file → fsync the directory. Any failure leaves the previous main file in place and keeps the
 * decisions pending; there is no fallback to truncating the main file.
 */
public final class TagConfigStore {
    public enum Status { OK, GENERATED, RECOVERED_FROM_BAK, KEPT_PREVIOUS, UNSAFE_NO_BACKUP }

    /** Fault points for tests; production passes {@link #NO_FAULTS}. */
    public enum Point { BEFORE_TMP_WRITE, AFTER_TMP_WRITE, AFTER_BACKUP, AFTER_REPLACE }

    @FunctionalInterface
    public interface Faults { void at(Point p) throws IOException; }

    public static final Faults NO_FAULTS = p -> {};

    private final Path file, bak, dir;
    private final Faults faults;
    private final Consumer<String> log;
    private TagConfig current;
    private String currentSha;
    private Status status = Status.OK;
    private boolean writable = true;

    public final AtomicLong writeAttempts = new AtomicLong(), writeOk = new AtomicLong(), writeFailed = new AtomicLong(),
            conflicts = new AtomicLong(), recoveries = new AtomicLong(), parseErrors = new AtomicLong(),
            unchangedSkips = new AtomicLong();
    public final AtomicInteger activeWriters = new AtomicInteger(), maxWriters = new AtomicInteger();
    private volatile String lastError = "";

    public TagConfigStore(Path file, Faults faults, Consumer<String> log) {
        this.file = file;
        this.dir = file.toAbsolutePath().getParent();
        this.bak = file.resolveSibling(file.getFileName() + ".bak");
        this.faults = faults;
        this.log = log;
    }

    public synchronized TagConfig current() { return current; }
    public synchronized String currentSha() { return currentSha; }
    public synchronized Status status() { return status; }
    public synchronized boolean writable() { return writable; }
    public String lastError() { return lastError; }
    public Path file() { return file; }
    public Path bak() { return bak; }

    /**
     * Reads and validates the file once for a new generation. Missing → generate (clean install). Corrupt → keep an evidence
     * copy, restore from a valid .bak; without one keep the previous in-memory state (reload) or enter UNSAFE (first start:
     * in-memory defaults, writes disabled, the corrupt file is left untouched).
     */
    public synchronized Status load() {
        try {
            if (!Files.exists(file)) {
                TagConfig fromBak = readValid(bak);
                if (fromBak != null) {
                    publish(fromBak.serialize(), false);
                    current = fromBak;
                    recoveries.incrementAndGet();
                    log.accept("cucumber-tags.json was missing — restored from " + bak.getFileName());
                    return setStatus(Status.RECOVERED_FROM_BAK, true);
                }
                TagConfig fresh = TagConfig.empty();
                publish(fresh.serialize(), false);
                current = fresh;
                log.accept("cucumber-tags.json was missing — generated a new one (single owner)");
                return setStatus(Status.GENERATED, true);
            }
            byte[] bytes = Files.readAllBytes(file);
            try {
                TagConfig c = TagConfig.parse(bytes);
                current = c;
                currentSha = Gate.sha256(bytes);
                for (String w : c.warnings()) log.accept("cucumber-tags.json: " + w);
                if (!Files.exists(bak)) writeBak(bytes);
                return setStatus(Status.OK, true);
            } catch (TagConfig.ParseException pe) {
                parseErrors.incrementAndGet();
                String sha = Gate.sha256(bytes);
                Path evidence = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis() + "-" + sha.substring(0, 12));
                if (!alreadyKept(sha)) Files.write(evidence, bytes, StandardOpenOption.CREATE_NEW);
                log.accept("cucumber-tags.json is corrupt (" + pe.getMessage() + ", " + bytes.length + " bytes, sha256 " + sha
                        + ") — evidence kept as " + evidence.getFileName());
                TagConfig fromBak = readValid(bak);
                if (fromBak != null) {
                    currentSha = sha;
                    publish(fromBak.serialize(), true);
                    current = fromBak;
                    recoveries.incrementAndGet();
                    log.accept("restored cucumber-tags.json from " + bak.getFileName());
                    return setStatus(Status.RECOVERED_FROM_BAK, true);
                }
                if (current != null) {
                    log.accept("no valid backup — keeping the last good in-memory state, the corrupt file is NOT overwritten");
                    currentSha = sha;
                    return setStatus(Status.KEPT_PREVIOUS, false);
                }
                current = TagConfig.empty();
                currentSha = sha;
                log.accept("no valid backup and no previous state — UNSAFE: in-memory defaults, writes disabled, corrupt file kept");
                return setStatus(Status.UNSAFE_NO_BACKUP, false);
            }
        } catch (IOException e) {
            lastError = e.toString();
            log.accept("cannot read cucumber-tags.json: " + e);
            if (current == null) current = TagConfig.empty();
            return setStatus(Status.UNSAFE_NO_BACKUP, false);
        }
    }

    private boolean alreadyKept(String sha) throws IOException {
        try (var s = Files.list(dir)) {
            return s.anyMatch(p -> p.getFileName().toString().startsWith(file.getFileName() + ".corrupt-")
                    && p.getFileName().toString().endsWith(sha.substring(0, 12)));
        }
    }

    private Status setStatus(Status s, boolean w) {
        status = s;
        writable = w;
        return s;
    }

    public enum SaveResult { WRITTEN, UNCHANGED, CONFLICT, FAILED, DISABLED }

    /** Merges the decisions into the current state and publishes it atomically. Never writes stale data over a foreign edit. */
    public synchronized SaveResult save(Map<String, TagConfig.Decision> decisions) {
        if (decisions.isEmpty()) return SaveResult.UNCHANGED;
        if (!writable) return SaveResult.DISABLED;
        TagConfig next = current.with(decisions);
        if (next == current) {
            unchangedSkips.incrementAndGet();
            return SaveResult.UNCHANGED;
        }
        try {
            byte[] onDisk = Files.exists(file) ? Files.readAllBytes(file) : null;
            String diskSha = onDisk == null ? null : Gate.sha256(onDisk);
            if (currentSha != null && !currentSha.equals(diskSha)) {
                conflicts.incrementAndGet();
                lastError = "conflict: file changed outside the owner (expected " + currentSha + ", found " + diskSha + ")";
                log.accept(lastError + " — not overwriting; decisions stay pending until the next reload re-reads the file");
                writable = false;
                return SaveResult.CONFLICT;
            }
            publish(next.serialize(), true);
            current = next;
            return SaveResult.WRITTEN;
        } catch (IOException e) {
            lastError = e.toString();
            log.accept("could not save cucumber-tags.json (kept the previous file, decisions stay pending): " + e);
            return SaveResult.FAILED;
        }
    }

    /** Temp file → force → validate → .bak → hash re-check → atomic replace → dir fsync. */
    private void publish(byte[] content, boolean refreshBak) throws IOException {
        writeAttempts.incrementAndGet();
        int w = activeWriters.incrementAndGet();
        maxWriters.accumulateAndGet(w, Math::max);
        Path tmp = null;
        try {
            faults.at(Point.BEFORE_TMP_WRITE);
            tmp = Files.createTempFile(dir, "." + file.getFileName() + ".", ".tmp");
            copyPermissions(tmp);
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer b = ByteBuffer.wrap(content);
                while (b.hasRemaining()) ch.write(b);
                ch.force(true);
            }
            faults.at(Point.AFTER_TMP_WRITE);
            byte[] back = Files.readAllBytes(tmp);
            TagConfig check;
            try {
                check = TagConfig.parse(back);
            } catch (TagConfig.ParseException pe) {
                throw new IOException("re-read of the temp file failed validation: " + pe.getMessage());
            }
            if (!check.keys().equals(TagConfig.parse(content).keys())) throw new IOException("re-read key set differs");
            if (refreshBak && Files.exists(file)) {
                byte[] prev = Files.readAllBytes(file);
                if (readValidBytes(prev)) writeBak(prev);
            }
            faults.at(Point.AFTER_BACKUP);
            String diskSha = Files.exists(file) ? Gate.sha256(Files.readAllBytes(file)) : null;
            if (currentSha != null && diskSha != null && !currentSha.equals(diskSha))
                throw new IOException("main file changed during the write (expected " + currentSha + ", found " + diskSha + ")");
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                throw new IOException("atomic replace is not supported here — main file left untouched", e);
            }
            tmp = null;
            fsyncDir();
            currentSha = Gate.sha256(content);
            writeOk.incrementAndGet();
            faults.at(Point.AFTER_REPLACE);
        } catch (IOException | RuntimeException e) {
            writeFailed.incrementAndGet();
            throw e instanceof IOException io ? io : new IOException(e);
        } catch (TagConfig.ParseException pe) {
            writeFailed.incrementAndGet();
            throw new IOException(pe.getMessage());
        } finally {
            activeWriters.decrementAndGet();
            if (tmp != null) Files.deleteIfExists(tmp);
        }
    }

    private void writeBak(byte[] content) throws IOException {
        Path tmp = Files.createTempFile(dir, "." + bak.getFileName() + ".", ".tmp");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer b = ByteBuffer.wrap(content);
                while (b.hasRemaining()) ch.write(b);
                ch.force(true);
            }
            Files.move(tmp, bak, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        } finally {
            if (tmp != null) Files.deleteIfExists(tmp);
        }
    }

    private void copyPermissions(Path tmp) {
        try {
            if (!Files.exists(file)) return;
            PosixFileAttributeView src = Files.getFileAttributeView(file, PosixFileAttributeView.class);
            if (src == null) return;
            Set<PosixFilePermission> perms = src.readAttributes().permissions();
            Files.setPosixFilePermissions(tmp, perms);
        } catch (IOException | UnsupportedOperationException ignored) {
            // best effort; content correctness does not depend on it
        }
    }

    private void fsyncDir() {
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // not supported on every filesystem; the rename itself is atomic
        }
    }

    private static TagConfig readValid(Path p) {
        try {
            return Files.exists(p) ? TagConfig.parse(Files.readAllBytes(p)) : null;
        } catch (IOException | TagConfig.ParseException e) {
            return null;
        }
    }

    private static boolean readValidBytes(byte[] b) {
        try {
            TagConfig.parse(b);
            return true;
        } catch (TagConfig.ParseException e) {
            return false;
        }
    }
}
