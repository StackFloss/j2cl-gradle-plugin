package org.treblereel.j2cl.plugin.task;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** BundleJarTask.copyIfChanged: an unchanged file (same size and time) isn't written again. */
class CopyIfChangedTest {

    private static final Instant SOURCE_TIME = Instant.ofEpochSecond(1_700_000_000L, 123_456_789L);

    @TempDir
    Path dir;

    @Test
    void skipsATargetWhoseTimeWasStoredLessPrecisely() throws Exception {
        // As when the copy's time is kept to the microsecond only (JDK 21 on Linux)
        Path target = copyThenMark(SOURCE_TIME.minusNanos(789));

        BundleJarTask.copyIfChanged(dir.resolve("from.js"), target);

        assertEquals("#", Files.readString(target), "the unchanged file was written again");
    }

    @Test
    void copiesOverATargetWithAnotherTime() throws Exception {
        Path target = copyThenMark(SOURCE_TIME.minusMillis(5));

        BundleJarTask.copyIfChanged(dir.resolve("from.js"), target);

        assertEquals("a", Files.readString(target));
    }

    /** A one-byte source and a target of the same size holding '#', with the given time. */
    private Path copyThenMark(Instant targetTime) throws Exception {
        Path from = Files.writeString(dir.resolve("from.js"), "a");
        Files.setLastModifiedTime(from, FileTime.from(SOURCE_TIME));
        Path target = Files.writeString(dir.resolve("to.js"), "#");
        Files.setLastModifiedTime(target, FileTime.from(targetTime));
        return target;
    }
}
