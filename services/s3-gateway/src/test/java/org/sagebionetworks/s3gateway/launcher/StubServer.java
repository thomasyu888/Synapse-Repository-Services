package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** A local HTTP server that records each request and answers the next queued answer (404 when none is left). */
class StubServer implements AutoCloseable {

	record Recorded(String method, String path, String query, String authorization, String contentType,
			String body) {
	}

	record Answer(int status, String contentType, String body) {
	}

	private final HttpServer server;
	private final Deque<Answer> answers = new ArrayDeque<>();
	private final List<Recorded> requests = new ArrayList<>();

	StubServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.start();
	}

	URI uri(String path) {
		return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
	}

	synchronized void answer(int status, String contentType, String body) {
		answers.add(new Answer(status, contentType, body));
	}

	synchronized List<Recorded> requests() {
		return List.copyOf(requests);
	}

	@Override
	public void close() {
		server.stop(0);
	}

	private void handle(HttpExchange exchange) throws IOException {
		Answer answer;
		synchronized (this) {
			requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
					exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders().getFirst("Authorization"),
					exchange.getRequestHeaders().getFirst("Content-Type"),
					new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
			answer = answers.isEmpty() ? new Answer(404, "text/plain", "no answer queued") : answers.poll();
		}
		byte[] body = answer.body().getBytes(UTF_8);
		if (answer.contentType() != null) {
			exchange.getResponseHeaders().putAll(Map.of("Content-Type", List.of(answer.contentType())));
		}
		exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(body);
		}
	}
}
