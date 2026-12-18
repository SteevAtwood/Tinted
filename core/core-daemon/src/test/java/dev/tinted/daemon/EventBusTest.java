package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import dev.tinted.engine.audit.AuditEvent;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Source;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EventBusTest {
  private static AuditEvent event(long id) {
    return new AuditEvent(id, "2026-01-01T00:00:00Z", Source.CLIPBOARD, Action.WARN, List.of(), 1);
  }

  @Test
  void aSubscriberThatStaysBehindCountsAsDroppedOnce() throws Exception {
    Counters counters = new Counters();
    EventBus bus = new EventBus(Duration.ofSeconds(30), counters);
    StalledExchange exchange = new StalledExchange();
    Thread writer =
        new Thread(
            () -> {
              try {
                bus.stream(exchange);
              } catch (IOException e) {
                // The interrupt that drops the subscriber ends the blocked write this way.
              }
            });
    writer.start();
    try {
      assertThat(exchange.writing.await(10, TimeUnit.SECONDS)).isTrue();

      // The writer never takes one, so the queue fills and every event after that finds it full.
      for (int id = 1; id <= 400; id++) {
        bus.append(event(id));
      }

      assertThat(counters.droppedSubscribers.sum()).isOne();
    } finally {
      bus.close();
      exchange.release.countDown();
      writer.join(TimeUnit.SECONDS.toMillis(10));
    }
    assertThat(writer.isAlive()).isFalse();
  }

  /** An exchange whose first body write blocks, like a socket nobody reads from. */
  private static final class StalledExchange extends HttpExchange {
    final CountDownLatch writing = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    private final Headers responseHeaders = new Headers();

    @Override
    public OutputStream getResponseBody() {
      return new OutputStream() {
        @Override
        public void write(int b) throws IOException {
          block();
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
          block();
        }

        private void block() throws IOException {
          writing.countDown();
          try {
            release.await();
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
          }
        }
      };
    }

    @Override
    public Headers getResponseHeaders() {
      return responseHeaders;
    }

    @Override
    public void sendResponseHeaders(int code, long length) {}

    @Override
    public Headers getRequestHeaders() {
      return new Headers();
    }

    @Override
    public URI getRequestURI() {
      return URI.create("/v1/events");
    }

    @Override
    public String getRequestMethod() {
      return "GET";
    }

    @Override
    public HttpContext getHttpContext() {
      return null;
    }

    @Override
    public void close() {}

    @Override
    public InputStream getRequestBody() {
      return InputStream.nullInputStream();
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
      return null;
    }

    @Override
    public int getResponseCode() {
      return 200;
    }

    @Override
    public InetSocketAddress getLocalAddress() {
      return null;
    }

    @Override
    public String getProtocol() {
      return "HTTP/1.1";
    }

    @Override
    public Object getAttribute(String name) {
      return null;
    }

    @Override
    public void setAttribute(String name, Object value) {}

    @Override
    public void setStreams(InputStream in, OutputStream out) {}

    @Override
    public HttpPrincipal getPrincipal() {
      return null;
    }
  }
}
