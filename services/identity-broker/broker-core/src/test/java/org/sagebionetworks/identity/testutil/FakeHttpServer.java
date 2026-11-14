package org.sagebionetworks.identity.testutil;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** A JDK HttpServer that answers canned responses by "METHOD path" and records requests. */
public class FakeHttpServer implements AutoCloseable {

	public record Recorded(String method, String pathAndQuery, Map<String, List<String>> headers, String body) {
		public String header(String name) {
			for (Map.Entry<String, List<String>> e : headers.entrySet()) {
				if (e.getKey().equalsIgnoreCase(name)) {
					return e.getValue().get(0);
				}
			}
			return null;
		}
	}

	public record Canned(int status, String body, Map<String, String> headers) {
	}

	private final HttpServer server;
	private final Map<String, Canned> routes = new ConcurrentHashMap<>();
	public final List<Recorded> requests = new CopyOnWriteArrayList<>();
	/** How long each answer waits, to make a client time out. */
	public volatile long delayMillis;

	public FakeHttpServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
	}

	public String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	public FakeHttpServer on(String methodAndPath, int status, String body) {
		return on(methodAndPath, status, body, Map.of());
	}

	public FakeHttpServer on(String methodAndPath, int status, String body, Map<String, String> headers) {
		routes.put(methodAndPath, new Canned(status, body, headers));
		return this;
	}

	private void handle(HttpExchange ex) throws IOException {
		String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		String pq = ex.getRequestURI().getRawPath()
				+ (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
		requests.add(new Recorded(ex.getRequestMethod(), pq, ex.getRequestHeaders(), body));
		if (delayMillis > 0) {
			try {
				Thread.sleep(delayMillis);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		Canned c = routes.get(ex.getRequestMethod() + " " + pq);
		if (c == null) {
			c = routes.get(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath());
		}
		if (c == null) {
			c = new Canned(404, "{\"reason\":\"no route " + pq + "\"}", Map.of());
		}
		byte[] out = c.body().getBytes(StandardCharsets.UTF_8);
		c.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
		ex.getResponseHeaders().add("Content-Type", "application/json");
		ex.sendResponseHeaders(c.status(), out.length == 0 ? -1 : out.length);
		if (out.length > 0) {
			ex.getResponseBody().write(out);
		}
		ex.close();
	}

	@Override
	public void close() {
		server.stop(0);
	}
}
