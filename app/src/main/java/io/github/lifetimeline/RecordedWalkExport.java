package io.github.lifetimeline;

import android.content.Context;
import android.util.Log;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class RecordedWalkExport {
    private static final String NAME = "recorded-walks.zip";
    private static final long FILE_LIMIT = 16L * 1024 * 1024;
    private static final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean queued = new AtomicBoolean();
    private static List<TrackStore.Walk> published = List.of();

    private RecordedWalkExport() {}

    static void request(Context context) {
        Context app = context.getApplicationContext();
        if (!queued.compareAndSet(false, true)) return;
        worker.execute(() -> {
            queued.set(false);
            try {
                publish(app);
            } catch (IOException error) {
                Log.w("LifeTimeline", "Could not prepare recorded walks for USB sync", error);
            }
        });
    }

    private static void publish(Context context) throws IOException {
        var external = context.getExternalFilesDir(null);
        if (external == null) return;
        Path destination = external.toPath().resolve(NAME);
        List<TrackStore.Walk> walks = new TrackStore(context.getFilesDir()).list().stream()
                .filter(walk -> walk.bytes() <= FILE_LIMIT).collect(java.util.stream.Collectors.toList());
        if (walks.equals(published) && Files.exists(destination)) return;
        Path staging = Files.createTempFile(destination.getParent(), ".recorded-walks-", ".tmp");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(staging))) {
                for (TrackStore.Walk walk : walks) {
                    zip.putNextEntry(new ZipEntry(walk.file().getName()));
                    Files.copy(walk.file().toPath(), zip);
                    zip.closeEntry();
                    Path visits = walk.file().toPath().resolveSibling(walk.file().getName() + SessionFiles.SUFFIX);
                    if (Files.isRegularFile(visits)) {
                        zip.putNextEntry(new ZipEntry(visits.getFileName().toString()));
                        Files.copy(visits, zip);
                        zip.closeEntry();
                    }
                }
            }
            WalkMigration.makeUsbReadable(staging);
            Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            published = walks;
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
