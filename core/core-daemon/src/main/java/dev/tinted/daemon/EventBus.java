package dev.tinted.daemon;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.sun.net.httpserver.HttpExchange;
import dev.tinted.engine.audit.AuditEvent;
import dev.tinted.engine.audit.AuditSink;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Fans events out to {@code /v1/events} streams. Publishing never blocks on a subscriber: each one
 * owns a bounded queue, and one that falls behind is dropped and can reconnect.
 */
final class EventBus implements AuditSink, AutoCloseable {
  static final int MAX_SUBSCRIBERS = 8;
  private static final int QUEUED_EVENTS = 256;
  private static final byte[] CONNECTED = ": connected\n\n".getBytes(StandardCharsets.UTF_8);
  private static final byte[] PING = ": ping\n\n".getBytes(StandardCharsets.UTF_8);

  private static final class Subscriber {
    final BlockingQueue<AuditEvent> queue = new ArrayBlockingQueue<>(QUEUED_EVENTS);
    private Thread writer = Thread.currentThread();
    private boolean dropped;

    /**
     * A write blocked on a full socket only ends when the interrupt closes the channel.
     *
     * @return false when it was dropped before: it stays in the set until its writer notices
     */
    synchronized boolean drop() {
      boolean first = !dropped;
      dropped = true;
      if (writer != null) {
        writer.interrupt();
      }
      return first;
    }

    synchronized boolean dropped() {
      return dropped;
    }

    /** The pool reuses this thread, so a late drop must not interrupt its next request. */
    synchronized void writerDone() {
      writer = null;
    }
  }

  private final Set<Subscriber> subscribers = ConcurrentHashMap.newKeySet();
  private final Duration pingInterval;
  private final Counters counters;
  private boolean closed;

  EventBus(Duration pingInterval, Counters counters) {
    this.pingInterval = pingInterval;
    this.counters = counters;
  }

  @Override
  public void append(AuditEvent event) {
    for (Subscriber subscriber : subscribers) {
      if (!subscriber.queue.offer(event) && subscriber.drop()) {
        counters.droppedSubscribers.increment();
      }
    }
  }

  /** Serves one subscriber on the calling thread until it leaves or gets dropped. */
  void stream(HttpExchange exchange) throws IOException {
    // Subscribing before the headers go out means no event after them can be missed.
    Subscriber subscriber = subscribe();
    try {
      exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
      exchange.sendResponseHeaders(200, 0);
      OutputStream out = exchange.getResponseBody();
      write(out, CONNECTED);
      while (!subscriber.dropped()) {
        AuditEvent event = subscriber.queue.poll(pingInterval.toMillis(), TimeUnit.MILLISECONDS);
        write(out, event == null ? PING : frame(event));
      }
    } catch (InterruptedException e) {
      // Dropped while idle. The pool clears the flag when this thread finishes the exchange.
      Thread.currentThread().interrupt();
    } finally {
      subscriber.writerDone();
      subscribers.remove(subscriber);
    }
  }

  private synchronized Subscriber subscribe() {
    if (closed || subscribers.size() >= MAX_SUBSCRIBERS) {
      throw new ApiError.Failure(ApiError.BUSY);
    }
    Subscriber subscriber = new Subscriber();
    subscribers.add(subscriber);
    return subscriber;
  }

  private static void write(OutputStream out, byte[] frame) throws IOException {
    out.write(frame);
    out.flush();
  }

  private static byte[] frame(AuditEvent event) throws JsonProcessingException {
    String data = new String(Json.bytes(event), StandardCharsets.UTF_8);
    return ("id: " + event.id() + "\nevent: audit\ndata: " + data + "\n\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public void close() {
    List<Subscriber> all;
    synchronized (this) {
      closed = true;
      all = new ArrayList<>(subscribers);
    }
    all.forEach(Subscriber::drop);
  }
}
