package io.github.lifetimeline;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Only the transient checkpoint is replaceable. Completed route files are immutable. */
final class SessionFiles {
    static final String SUFFIX = ".visits";
    private static final int CHECKPOINT = 0x57414c01;
    private static final int VISITS = 0x56535401;
    private final Path checkpoint;

    SessionFiles(File root) { checkpoint = root.toPath().resolve("active-walk-v1"); }

    private static byte[] hash(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static void write(Path path, byte[] bytes, boolean replace) throws IOException {
        Path tmp = Files.createTempFile(path.getParent(), ".walk-", ".pending");
        try {
            try (FileOutputStream stream = new FileOutputStream(tmp.toFile())) {
                stream.write(bytes);
                stream.getFD().sync();
            }
            if (replace) Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else {
                try {
                    Files.createLink(path, tmp);
                } catch (FileAlreadyExistsException exists) {
                    if (!Arrays.equals(bytes, Files.readAllBytes(path))) throw exists;
                }
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    void save(WalkSession session) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(CHECKPOINT);
            session.write(out);
            out.write(hash(bytes.toByteArray()));
        }
        write(checkpoint, bytes.toByteArray(), true);
    }

    WalkSession restore(WalkSession.Policy policy) throws IOException {
        if (!Files.exists(checkpoint)) return new WalkSession(policy);
        byte[] data = Files.readAllBytes(checkpoint);
        int length = data.length - 32;
        if (length < 4 || !Arrays.equals(hash(Arrays.copyOf(data, length)), Arrays.copyOfRange(data, length, data.length)))
            throw new IOException("Damaged walk checkpoint");
        try (var in = new DataInputStream(new ByteArrayInputStream(data, 0, length))) {
            if (in.readInt() != CHECKPOINT) throw new IOException("Unknown walk checkpoint version");
            return WalkSession.read(in, policy);
        }
    }

    void clear() throws IOException { Files.deleteIfExists(checkpoint); }

    static void publish(Path path, byte[] route, List<VisitTracker.Visit> visits) throws IOException {
        if (Files.exists(path) && !Arrays.equals(route, Files.readAllBytes(path)))
            throw new IOException("Conflicting route");
        if (!visits.isEmpty()) {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeInt(VISITS);
                out.writeUTF(path.getFileName().toString());
                out.write(hash(route));
                out.writeInt(visits.size());
                for (var visit : visits) visit.write(out);
                out.write(hash(bytes.toByteArray()));
            }
            write(path.resolveSibling(path.getFileName() + SUFFIX), bytes.toByteArray(), false);
        }
        write(path, route, false);
    }

    static List<VisitTracker.Visit> visits(String name, byte[] route, byte[] data) throws IOException {
        int length = data.length - 32;
        if (length < 4 || !Arrays.equals(hash(Arrays.copyOf(data, length)), Arrays.copyOfRange(data, length, data.length)))
            throw new IOException("Damaged visit data");
        try (var in = new DataInputStream(new ByteArrayInputStream(data, 0, length))) {
            byte[] expected = new byte[32];
            if (in.readInt() != VISITS || !name.equals(in.readUTF())) throw new IOException("Wrong visit session");
            in.readFully(expected);
            if (!Arrays.equals(expected, hash(route))) throw new IOException("Wrong visit route");
            var list = new ArrayList<VisitTracker.Visit>();
            for (int n = in.readInt(); n > 0; n--) list.add(VisitTracker.Visit.read(in));
            return List.copyOf(list);
        }
    }
}
