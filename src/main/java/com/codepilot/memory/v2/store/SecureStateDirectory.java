package com.codepilot.memory.v2.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.Objects;
import java.util.Set;

/** Resolves fixed state files without following attacker-controlled links. */
public final class SecureStateDirectory {
    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE);
    private static final Set<PosixFilePermission> FILE_PERMISSIONS = Set.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    private final Path root;

    public SecureStateDirectory(Path requestedRoot) throws IOException {
        Objects.requireNonNull(requestedRoot, "requestedRoot");
        Path absolute = requestedRoot.toAbsolutePath().normalize();
        Files.createDirectories(absolute);
        rejectSymbolicComponents(absolute);
        root = absolute.toRealPath(LinkOption.NOFOLLOW_LINKS);
        rejectNetworkFileSystem(root);
        restrict(root, true);
    }

    public Path root() { return root; }

    public Path resolveFile(String fileName) throws IOException {
        if (fileName == null || fileName.isBlank() || fileName.contains("/") || fileName.contains("\\")
                || fileName.equals(".") || fileName.equals("..")) {
            throw new IOException("invalid memory state file name");
        }
        Path resolved = root.resolve(fileName).normalize();
        if (!resolved.getParent().equals(root)) throw new IOException("memory state path escapes its root");
        if (Files.exists(resolved, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(resolved)) {
            throw new IOException("memory state file cannot be a symbolic link: " + resolved);
        }
        return resolved;
    }

    public Path resolveDirectory(String directoryName) throws IOException {
        Path resolved = resolveFile(directoryName);
        Files.createDirectories(resolved);
        verifyContained(resolved);
        restrict(resolved, true);
        return resolved;
    }

    public Path resolveNested(Path parent, String childName) throws IOException {
        if (childName == null || childName.isBlank() || childName.contains("/") || childName.contains("\\")
                || childName.equals(".") || childName.equals("..")) throw new IOException("invalid state child name");
        Path realParent = parent.toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!realParent.startsWith(root) || Files.isSymbolicLink(parent)) throw new IOException("invalid nested state parent");
        Path child = realParent.resolve(childName).normalize();
        if (!child.getParent().equals(realParent)) throw new IOException("nested state path escapes its parent");
        if (Files.exists(child, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(child)) {
            throw new IOException("symbolic links are forbidden in nested memory state");
        }
        return child;
    }

    public void secureDirectory(Path path) throws IOException {
        verifyContained(path); restrict(path, true);
    }

    public void secureFile(Path path) throws IOException {
        verifyContained(path);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) restrict(path, false);
    }

    public void verifyContained(Path path) throws IOException {
        Path normalized = path.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            throw new IOException("memory state path escapes its root: " + path);
        }
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(normalized)) {
            throw new IOException("symbolic links are forbidden in memory state: " + path);
        }
        rejectSymbolicComponents(normalized.getParent());
        Path parent = normalized.getParent().toRealPath(LinkOption.NOFOLLOW_LINKS);
        if (!parent.startsWith(root)) throw new IOException("memory state parent changed during operation");
    }

    private static void restrict(Path path, boolean directory) throws IOException {
        try {
            Files.setPosixFilePermissions(path, directory ? DIRECTORY_PERMISSIONS : FILE_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (view == null) throw new IOException("file system exposes neither POSIX permissions nor ACLs: " + path);
            var builder = AclEntry.newBuilder().setType(AclEntryType.ALLOW)
                    .setPrincipal(Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))
                    .setPermissions(java.util.EnumSet.allOf(AclEntryPermission.class));
            if (directory) builder.setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT);
            view.setAcl(java.util.List.of(builder.build()));
        }
    }

    private static void rejectSymbolicComponents(Path absolute) throws IOException {
        Path current = absolute.getRoot();
        for (Path component : absolute) {
            current = current == null ? component : current.resolve(component);
            if (Files.isSymbolicLink(current)) throw new IOException("symbolic links are forbidden in memory state root: " + current);
        }
    }

    private static void rejectNetworkFileSystem(Path root) throws IOException {
        String type = Files.getFileStore(root).type().toLowerCase(java.util.Locale.ROOT);
        if (type.contains("nfs") || type.contains("cifs") || type.contains("smb") || type.contains("afs")) {
            throw new IOException("network file system does not guarantee memory store locking: " + type);
        }
    }
}
