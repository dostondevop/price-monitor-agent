package uz.pricemonitor.support;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Exclusive lock on data/app.lock held for the whole process lifetime. */
public final class SingleInstanceLock {
    private static FileChannel channel;
    private static FileLock lock;

    private SingleInstanceLock() {}

    public static synchronized boolean acquire(Path file) {
        try {
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = channel.tryLock();
            if (lock == null) {
                channel.close();
                return false;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(SingleInstanceLock::release, "lock-release"));
            return true;
        } catch (OverlappingFileLockException e) {
            return false;
        } catch (IOException e) {
            System.err.println("Cannot lock " + file + ": " + e.getMessage());
            return false;
        }
    }

    private static synchronized void release() {
        try {
            if (lock != null) lock.release();
            if (channel != null) channel.close();
        } catch (IOException ignored) {
            // process is exiting
        }
    }
}
