package org.sagebionetworks.identity.http;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * A small JSON-over-HTTP helper on {@link java.net.http.HttpClient}, shared by
 * the Synapse client, the Keycloak admin client and the broker admin client.
 * It has no dependency beyond Jackson, so the Keycloak SPI can use it.
 */
public class JsonHttp {

	public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

	private static final ObjectMapper MAPPER = new ObjectMapper()
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	private final HttpClient client;
	private final Duration timeout;

	public JsonHttp(HttpClient client, Duration timeout) {
		this.client = client;
		this.timeout = timeout;
	}

	public JsonHttp() {
		this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build(),
				DEFAULT_TIMEOUT);
	}

	public static ObjectMapper mapper() {
		return MAPPER;
	}

	/**
	 * The result of one call: the status, the raw body and the response headers.
	 */
	public record Response(int status, String body, Map<String, java.util.List<String>> headers) {

		public boolean isSuccess() {
			return status >= 200 && status < 300;
		}

		public JsonNode json() {
			if (body == null || body.isBlank()) {
				return MAPPER.createObjectNode();
			}
			try {
				return MAPPER.readTree(body);
			} catch (IOException e) {
				throw new UncheckedIOException("Response is not JSON (status " + status + ")", e);
			}
		}

		public <T> T as(Class<T> type) {
			try {
				return MAPPER.readValue(body, type);
			} catch (IOException e) {
				throw new UncheckedIOException("Response is not a " + type.getSimpleName() + " (status " + status + ")", e);
			}
		}

		public String header(String name) {
			for (Map.Entry<String, java.util.List<String>> e : headers.entrySet()) {
				if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) {
					return e.getValue().get(0);
				}
			}
			return null;
		}
	}

	public HttpRequest.Builder request(String url) {
		return HttpRequest.newBuilder(URI.create(url)).timeout(timeout).header("Accept", "application/json");
	}

	public static String toJson(Object body) {
		try {
			return MAPPER.writeValueAsString(body);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	public static HttpRequest.BodyPublisher jsonBody(Object body) {
		return HttpRequest.BodyPublishers.ofString(toJson(body));
	}

	/**
	 * Send a request. Network failures surface as {@link UncheckedIOException}.
	 */
	public Response send(HttpRequest request) {
		try {
			HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
			return new Response(r.statusCode(), r.body(), r.headers().map());
		} catch (IOException e) {
			throw new UncheckedIOException("Call to " + request.uri().getHost() + " failed: " + e.getMessage(), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException(new IOException("Interrupted calling " + request.uri().getHost(), e));
		}
	}

	public Response getJson(String url, String bearerToken) {
		HttpRequest.Builder b = request(url).GET();
		if (bearerToken != null) {
			b.header("Authorization", "Bearer " + bearerToken);
		}
		return send(b.build());
	}

	public Response postJson(String url, String authorizationHeader, Object body) {
		HttpRequest.Builder b = request(url).header("Content-Type", "application/json").POST(jsonBody(body));
		if (authorizationHeader != null) {
			b.header("Authorization", authorizationHeader);
		}
		return send(b.build());
	}

	public static String basicAuth(String user, String password) {
		return "Basic " + java.util.Base64.getEncoder()
				.encodeToString((user + ":" + password).getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	public static String trimTrailingSlash(String url) {
		if (url == null) {
			return null;
		}
		String u = url;
		while (u.endsWith("/")) {
			u = u.substring(0, u.length() - 1);
		}
		return u;
	}
}
