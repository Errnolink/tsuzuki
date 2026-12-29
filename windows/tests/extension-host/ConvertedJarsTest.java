package tsuzuki.host;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class ConvertedJarsTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("tsuzuki-jars");
        Path jars = root.resolve("jars-" + DexConverter.VERSION);
        Files.createDirectories(jars);
        Path stale = Files.createFile(jars.resolve("extension-old.jar"));
        Files.createFile(jars.resolve("extension-old.jar.tmp"));

        Path lock = jars.resolve(".lock");
        try (FileChannel other = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock held = other.lock()) {
            new Extensions(root.toString());
            if (!Files.exists(stale)) throw new AssertionError("Cleaned while another host held the folder");
        }
        new Extensions(root.toString());
        if (Files.exists(stale) || Files.exists(jars.resolve("extension-old.jar.tmp"))) throw new AssertionError("Stale converted files kept");
        Path mine = Files.createFile(jars.resolve("extension-mine.jar"));
        new Extensions(root.toString());
        if (!Files.exists(mine)) throw new AssertionError("Cleaned a converted file its own process still uses");
        System.out.println("ConvertedJarsTest passed");
    }
}
