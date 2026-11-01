package dev.tinted.daemon;

import dev.tinted.engine.audit.AuditEvent;
import dev.tinted.engine.audit.AuditSink;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/** Appends one JSON line per event and rotates by size. Holds metadata only, by its event type. */
final class AuditLog implements AuditSink, AutoCloseable {
  static final long MAX_BYTES = 5L * 1024 * 1024;
  private static final int KEPT_FILES = 3;

  private final ReentrantLock lock = new ReentrantLock();
  private final Path file;
  private final long maxBytes;
  private FileChannel channel;
  private long size;
  private boolean closed;

  AuditLog(Path file, long maxBytes) {
    this.file = file;
    this.maxBytes = maxBytes;
  }

  @Override
  public void append(AuditEvent event) throws IOException {
    byte[] json = Json.bytes(event);
    ByteBuffer line = ByteBuffer.allocate(json.length + 1).put(json).put((byte) '\n').flip();
    lock.lock();
    try {
      if (closed) {
        return;
      }
      if (channel == null) {
        open();
      }
      if (size > 0 && size + line.remaining() > maxBytes) {
        rotate();
      }
      int length = line.remaining();
      while (line.hasRemaining()) {
        channel.write(line);
      }
      size += length;
    } catch (IOException e) {
      // Reopen on the next event, which may find the disk has room again.
      closeChannel();
      throw e;
    } finally {
      lock.unlock();
    }
  }

  private void open() throws IOException {
    channel =
        FileChannel.open(
            file,
            Set.of(
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND,
                LinkOption.NOFOLLOW_LINKS),
            PrivateFiles.fileAttributes(file.getParent()));
    PrivateFiles.restrict(file);
    size = channel.size();
    if (endsMidLine()) {
      // A full disk can cut a line short. The next event still gets a line of its own.
      channel.write(ByteBuffer.wrap(new byte[] {'\n'}));
      size++;
    }
  }

  private boolean endsMidLine() throws IOException {
    if (size == 0) {
      return false;
    }
    try (SeekableByteChannel in =
        Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
      ByteBuffer last = ByteBuffer.allocate(1);
      in.position(size - 1).read(last);
      return last.get(0) != '\n';
    }
  }

  private void rotate() throws IOException {
    closeChannel();
    for (int i = KEPT_FILES - 1; i >= 1; i--) {
      moveIfPresent(archive(i), archive(i + 1));
    }
    moveIfPresent(file, archive(1));
    open();
  }

  private Path archive(int number) {
    return file.resolveSibling(
        file.getFileName().toString().replace(".jsonl", "." + number + ".jsonl"));
  }

  private static void moveIfPresent(Path from, Path to) throws IOException {
    if (Files.exists(from, LinkOption.NOFOLLOW_LINKS)) {
      Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private void closeChannel() throws IOException {
    FileChannel open = channel;
    channel = null;
    if (open != null) {
      open.close();
    }
  }

  @Override
  public void close() throws IOException {
    lock.lock();
    try {
      closed = true;
      closeChannel();
    } finally {
      lock.unlock();
    }
  }
}
