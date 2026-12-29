package tsuzuki.host;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

final class ConvertedJars {
    private static FileLock resident;

    private ConvertedJars() {
    }

    static synchronized void hold(Path jars) throws IOException {
        if (resident != null) return;
        Files.createDirectories(jars);
        var channel = FileChannel.open(jars.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            try (var exclusive = channel.tryLock()) {
                if (exclusive != null) {
                    try (var files = Files.newDirectoryStream(jars, "extension-*.jar*")) {
                        for (var file : files) {
                            try {
                                Files.deleteIfExists(file);
                            } catch (IOException busy) {
                            }
                        }
                    }
                }
            }
            resident = channel.lock(0, Long.MAX_VALUE, true);
        } catch (OverlappingFileLockException inUse) {
            channel.close();
        } catch (IOException failure) {
            channel.close();
            throw failure;
        }
    }
}
