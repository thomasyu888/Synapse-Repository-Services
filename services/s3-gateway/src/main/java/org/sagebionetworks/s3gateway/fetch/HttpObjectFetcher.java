package org.sagebionetworks.s3gateway.fetch;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;

/**
 * {@link ObjectFetcher} over HTTP. The body is streamed, never held in memory, so files of any size pass through.
 */
public class HttpObjectFetcher implements ObjectFetcher {

	// until storage starts its answer; the body itself may take as long as it takes
	static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(30);

	private final HttpClient http;

	public HttpObjectFetcher(HttpClient http) {
		this.http = Objects.requireNonNull(http, "http");
	}

	@Override
	public FetchedObject get(URI url, String range) throws IOException {
		HttpRequest.Builder request = HttpRequest.newBuilder(url).timeout(RESPONSE_TIMEOUT).GET();
		if (range != null) {
			request.header("Range", range);
		}
		HttpResponse<InputStream> response;
		try {
			response = sendRetryingStaleConnection(request.build());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			// the URL's query is its signature, so it stays out of the message
			throw new InterruptedIOException("Interrupted while waiting for storage at " + url.getHost());
		}
		HttpHeaders headers = response.headers();
		return new FetchedObject(response.statusCode(), headers.firstValueAsLong("Content-Length").orElse(-1L),
				headers.firstValue("Content-Range").orElse(null), headers.firstValue("Content-Type").orElse(null),
				response.body());
	}

	private HttpResponse<InputStream> sendRetryingStaleConnection(HttpRequest request)
			throws IOException, InterruptedException {
		try {
			return http.send(request, BodyHandlers.ofInputStream());
		} catch (HttpTimeoutException e) {
			throw e;
		} catch (IOException e) {
			// A pooled keep-alive connection the server already closed fails before any byte of an answer. A GET is
			// safe to send again, once, on a new connection.
			return http.send(request, BodyHandlers.ofInputStream());
		}
	}
}
