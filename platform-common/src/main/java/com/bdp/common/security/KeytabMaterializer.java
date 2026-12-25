package com.bdp.common.security;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe, reference-counted protected temporary file manager for Kerberos keytabs
 * and binary truststores.
 * <p>
 * Guarantees that active in-flight leases keep their materialized file intact during version
 * rotation/retirement, and securely zero-overwrites + deletes retired files once the last
 * {@link Lease} closes.
 */
public class KeytabMaterializer implements AutoCloseable {
    public static final String DEFAULT_DIR_NAME = "bdp-secrets";

    private static final Set<PosixFilePermission> POSIX_DIR_0700 = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE
    );
    private static final Set<PosixFilePermission> POSIX_FILE_0600 = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE
    );

    private final Path baseDirectory;
    private final Object lock = new Object();
    private final Map<VersionKey, MaterializedEntry> entries = new HashMap<>();

    public KeytabMaterializer() {
        this(Path.of(System.getProperty("java.io.tmpdir"), DEFAULT_DIR_NAME));
    }

    public KeytabMaterializer(Path baseDirectory) {
        this.baseDirectory = Objects.requireNonNull(baseDirectory, "baseDirectory must not be null")
                .toAbsolutePath()
                .normalize();
    }

    public Path getBaseDirectory() {
        return baseDirectory;
    }

    public Lease acquire(String logicalKey, int configVersion, byte[] secretBytes, String fileSuffix) {
        if (logicalKey == null || logicalKey.isBlank()) {
            throw new IllegalArgumentException("logicalKey must not be blank");
        }
        if (secretBytes == null || secretBytes.length == 0) {
            throw new IllegalArgumentException("secretBytes must not be null or empty");
        }
        String normalizedKey = logicalKey.trim();
        String normalizedSuffix = normalizeSuffix(fileSuffix);
        VersionKey versionKey = new VersionKey(normalizedKey, configVersion);

        synchronized (lock) {
            MaterializedEntry existing = entries.get(versionKey);
            if (existing != null && !existing.retired && !existing.deleted && Files.isRegularFile(existing.path)) {
                existing.refCount.incrementAndGet();
                return new Lease(this, existing);
            }

            Path file = createRestrictedSecretFile(normalizedKey, configVersion, secretBytes, normalizedSuffix);
            MaterializedEntry created = new MaterializedEntry(versionKey, file);
            created.refCount.set(1);
            entries.put(versionKey, created);
            return new Lease(this, created);
        }
    }

    public void retireVersion(String logicalKey, int configVersion) {
        if (logicalKey == null || logicalKey.isBlank()) {
            return;
        }
        VersionKey versionKey = new VersionKey(logicalKey.trim(), configVersion);
        Path toDeleteNow = null;
        synchronized (lock) {
            MaterializedEntry entry = entries.get(versionKey);
            if (entry != null) {
                entry.retired = true;
                if (entry.refCount.get() <= 0 && !entry.deleted) {
                    entry.deleted = true;
                    entries.remove(versionKey, entry);
                    toDeleteNow = entry.path;
                }
            }
        }
        if (toDeleteNow != null) {
            secureWipeAndDelete(toDeleteNow);
        }
    }

    public void retireAllForKey(String logicalKey) {
        if (logicalKey == null || logicalKey.isBlank()) {
            return;
        }
        String normalizedKey = logicalKey.trim();
        List<Path> toDeleteNow = new ArrayList<>();
        synchronized (lock) {
            List<VersionKey> keys = new ArrayList<>(entries.keySet());
            for (VersionKey vk : keys) {
                if (!vk.logicalKey().equals(normalizedKey)) {
                    continue;
                }
                MaterializedEntry entry = entries.get(vk);
                if (entry != null) {
                    entry.retired = true;
                    if (entry.refCount.get() <= 0 && !entry.deleted) {
                        entry.deleted = true;
                        entries.remove(vk, entry);
                        toDeleteNow.add(entry.path);
                    }
                }
            }
        }
        for (Path path : toDeleteNow) {
            secureWipeAndDelete(path);
        }
    }

    public int activeRefCount(String logicalKey, int configVersion) {
        if (logicalKey == null || logicalKey.isBlank()) {
            return 0;
        }
        synchronized (lock) {
            MaterializedEntry entry = entries.get(new VersionKey(logicalKey.trim(), configVersion));
            return entry == null ? 0 : entry.refCount.get();
        }
    }

    public boolean isVersionTracked(String logicalKey, int configVersion) {
        if (logicalKey == null || logicalKey.isBlank()) {
            return false;
        }
        synchronized (lock) {
            MaterializedEntry entry = entries.get(new VersionKey(logicalKey.trim(), configVersion));
            return entry != null && !entry.deleted;
        }
    }

    private void releaseLease(MaterializedEntry entry) {
        Path toDeleteNow = null;
        synchronized (lock) {
            int remaining = entry.refCount.decrementAndGet();
            if (remaining < 0) {
                entry.refCount.set(0);
                remaining = 0;
            }
            if (entry.retired && remaining == 0 && !entry.deleted) {
                entry.deleted = true;
                entries.remove(entry.key, entry);
                toDeleteNow = entry.path;
            }
        }
        if (toDeleteNow != null) {
            secureWipeAndDelete(toDeleteNow);
        }
    }

    @Override
    public void close() {
        List<Path> toDeleteNow = new ArrayList<>();
        synchronized (lock) {
            List<VersionKey> keys = new ArrayList<>(entries.keySet());
            for (VersionKey vk : keys) {
                MaterializedEntry entry = entries.get(vk);
                if (entry != null) {
                    entry.retired = true;
                    if (entry.refCount.get() <= 0 && !entry.deleted) {
                        entry.deleted = true;
                        entries.remove(vk, entry);
                        toDeleteNow.add(entry.path);
                    }
                }
            }
        }
        for (Path path : toDeleteNow) {
            secureWipeAndDelete(path);
        }
    }

    private Path createRestrictedSecretFile(String logicalKey,
                                            int configVersion,
                                            byte[] secretBytes,
                                            String suffix) {
        try {
            if (!Files.exists(baseDirectory)) {
                Files.createDirectories(baseDirectory);
            }
            applyRestrictedPermissions(baseDirectory, true);

            String prefix = sanitizeFilePrefix(logicalKey) + "-v" + configVersion + "-";
            if (Files.getFileAttributeView(baseDirectory, AclFileAttributeView.class) != null) {
                return createWithOwnerAcl(prefix, suffix, secretBytes);
            }
            Path tempFile = Files.createTempFile(baseDirectory, prefix, suffix);

            applyRestrictedPermissions(tempFile, false);
            Files.write(tempFile, secretBytes, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            applyRestrictedPermissions(tempFile, false);
            return tempFile;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to materialize protected secret file for " + logicalKey, ex);
        }
    }

    // Windows may deny WRITE_DAC after creation. Supply the ACL atomically and verify it
    // before the first byte is written, using the original CREATE_NEW handle.
    private Path createWithOwnerAcl(String prefix, String suffix, byte[] secretBytes) throws IOException {
        var owner = Files.getOwner(baseDirectory);
        var grant = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        var acl = new FileAttribute<List<AclEntry>>() {
            @Override public String name() { return "acl:acl"; }
            @Override public List<AclEntry> value() { return List.of(grant); }
        };
        Path path = baseDirectory.resolve(prefix + java.util.UUID.randomUUID() + suffix);
        var channel = FileChannel.open(path, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), acl);
        try (channel) {
            var view = Files.getFileAttributeView(path, AclFileAttributeView.class);
            var entries = view.getAcl();
            if (!owner.equals(view.getOwner()) || entries.size() != 1
                    || !owner.equals(entries.get(0).principal()) || entries.get(0).type() != AclEntryType.ALLOW)
                throw new IOException("Owner-only ACL required for secret file");
            var data = ByteBuffer.wrap(secretBytes);
            while (data.hasRemaining()) channel.write(data);
            return path;
        } catch (IOException ex) {
            Files.deleteIfExists(path);
            throw ex;
        }
    }

    private static void applyRestrictedPermissions(Path path, boolean directory) throws IOException {
        PosixFileAttributeView posixView = Files.getFileAttributeView(path, PosixFileAttributeView.class);
        if (posixView != null) {
            posixView.setPermissions(directory ? POSIX_DIR_0700 : POSIX_FILE_0600);
            return;
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (aclView != null) {
            try {
                UserPrincipal owner = aclView.getOwner();
                AclEntry.Builder builder = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class));
                if (directory) {
                    builder.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
                }
                aclView.setAcl(List.of(builder.build()));
                return;
            } catch (IOException ignored) {
                // Fall back to the platform file API.
            }
        }

        var ioFile = path.toFile();
        ioFile.setReadable(false, false);
        ioFile.setReadable(true, true);
        ioFile.setWritable(false, false);
        ioFile.setWritable(true, true);
        if (directory) {
            ioFile.setExecutable(false, false);
            ioFile.setExecutable(true, true);
        }
    }

    private static void secureWipeAndDelete(Path path) {
        try {
            if (Files.exists(path) && Files.isRegularFile(path)) {
                long size = Files.size(path);
                long bytesToZero = Math.max(size, 64L);
                byte[] zeros = new byte[(int) Math.min(bytesToZero, 4096L)];
                try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
                    channel.position(0);
                    long written = 0;
                    while (written < bytesToZero) {
                        int chunk = (int) Math.min(zeros.length, bytesToZero - written);
                        written += channel.write(ByteBuffer.wrap(zeros, 0, chunk));
                    }
                    channel.force(true);
                }
            }
        } catch (IOException ignored) {
            // Proceed to deletion attempt even if overwrite encounters an I/O error
        } finally {
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                path.toFile().deleteOnExit();
            }
        }
    }

    private static String normalizeSuffix(String fileSuffix) {
        if (fileSuffix == null || fileSuffix.isBlank()) {
            return ".secret";
        }
        String trimmed = fileSuffix.trim();
        if (!trimmed.matches("[.A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid secret file suffix");
        return trimmed.startsWith(".") ? trimmed : "." + trimmed;
    }

    private static String sanitizeFilePrefix(String logicalKey) {
        String cleaned = logicalKey.replaceAll("[^A-Za-z0-9._-]", "_");
        if (cleaned.length() > 32) {
            cleaned = cleaned.substring(0, 32);
        }
        return cleaned.length() < 3 ? "bdp-" + cleaned : cleaned;
    }

    private record VersionKey(String logicalKey, int configVersion) {}

    private static final class MaterializedEntry {
        private final VersionKey key;
        private final Path path;
        private final AtomicInteger refCount = new AtomicInteger(0);
        private boolean retired;
        private boolean deleted;

        private MaterializedEntry(VersionKey key, Path path) {
            this.key = key;
            this.path = path;
        }
    }

    /**
     * Reference-counted handle to a materialized secret file. Calling {@link #close()} is idempotent.
     */
    public static final class Lease implements AutoCloseable {
        private final KeytabMaterializer owner;
        private final MaterializedEntry entry;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Lease(KeytabMaterializer owner, MaterializedEntry entry) {
            this.owner = owner;
            this.entry = entry;
        }

        public Path getPath() {
            return entry.path;
        }

        public String getLogicalKey() {
            return entry.key.logicalKey();
        }

        public int getConfigVersion() {
            return entry.key.configVersion();
        }

        public int getRefCount() {
            return entry.refCount.get();
        }

        public boolean isClosed() {
            return closed.get();
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                owner.releaseLease(entry);
            }
        }
    }
}
