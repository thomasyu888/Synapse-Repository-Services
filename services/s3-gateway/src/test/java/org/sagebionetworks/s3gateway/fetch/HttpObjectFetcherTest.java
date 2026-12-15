package org.sagebionetworks.s3gateway.fetch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

@ExtendWith(MockitoExtension.class)
public class HttpObjectFetcherTest {

	private static final String OBJECT_PATH = "/proddata.sagebase.org/3350396/1b2c/participants.csv";
	private static final String SIGNED_QUERY = "X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=test%2F20261212%2Fus-east-1%2Fs3%2Faws4_request"
			+ "&X-Amz-Expires=900&X-Amz-SignedHeaders=host&X-Amz-Signature=3f9a0c";
	private static final String CONTENT = "id,age\n1,34\n2,51\n";

	@Mock
	private HttpClient mockHttp;
	@Mock
	private HttpResponse<InputStream> mockResponse;
	@Mock
	private InputStream mockBody;
	@Captor
	private ArgumentCaptor<HttpRequest> requestCaptor;

	private HttpServer server;
	private URI url;
	private HttpObjectFetcher fetcher;

	private final List<Recorded> recorded = new CopyOnWriteArrayList<>();
	private Answer answer;

	private record Recorded(String method, String path, String query, Headers headers) {
	}

	/** @param contentLength as for HttpExchange.sendResponseHeaders: 0 sends the body chunked, without a length */
	private record Answer(int status, Map<String, String> headers, String body, long contentLength) {
	}

	@BeforeEach
	public void before() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.start();
		url = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + OBJECT_PATH + "?" + SIGNED_QUERY);
		fetcher = new HttpObjectFetcher(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build());
	}

	@AfterEach
	public void after() {
		server.stop(0);
	}

	// the stub storage: records each request and gives the one answer set up
	private void handle(HttpExchange exchange) throws IOException {
		exchange.getRequestBody().readAllBytes();
		recorded.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
				exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders()));
		answer.headers().forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
		exchange.sendResponseHeaders(answer.status(), answer.contentLength());
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(answer.body().getBytes(StandardCharsets.UTF_8));
		}
	}

	private Recorded onlyRequest() {
		assertEquals(1, recorded.size());
		return recorded.get(0);
	}

	private static String read(FetchedObject fetched) throws IOException {
		try (fetched) {
			return new String(fetched.body().readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	@Test
	public void testGet() throws IOException {
		answer = new Answer(200, Map.of("Content-Type", "text/csv", "ETag", "\"8d777f385d3dfec8815d20f7496026dc\""),
				CONTENT, CONTENT.length());

		// call under test
		FetchedObject fetched = fetcher.get(url, null);

		assertEquals(200, fetched.statusCode());
		assertEquals(CONTENT.length(), fetched.contentLength());
		assertNull(fetched.contentRange());
		assertEquals("text/csv", fetched.contentType());
		assertEquals(CONTENT, read(fetched));
		Recorded request = onlyRequest();
		assertEquals("GET", request.method());
		assertEquals(OBJECT_PATH, request.path());
		assertEquals(SIGNED_QUERY, request.query());
		assertFalse(request.headers().containsKey("Range"));
		assertFalse(request.headers().containsKey("Authorization"));
	}

	@Test
	public void testGetWithRange() throws IOException {
		String part = CONTENT.substring(7, 12);
		answer = new Answer(206, Map.of("Content-Type", "text/csv", "Content-Range", "bytes 7-11/" + CONTENT.length()),
				part, part.length());

		// call under test
		FetchedObject fetched = fetcher.get(url, "bytes=7-11");

		assertEquals(206, fetched.statusCode());
		assertEquals(5, fetched.contentLength());
		assertEquals("bytes 7-11/" + CONTENT.length(), fetched.contentRange());
		assertEquals("text/csv", fetched.contentType());
		assertEquals(part, read(fetched));
		Recorded request = onlyRequest();
		assertEquals("bytes=7-11", request.headers().getFirst("Range"));
		assertEquals(SIGNED_QUERY, request.query());
		assertFalse(request.headers().containsKey("Authorization"));
	}

	@Test
	public void testGetWithExpiredUrl() throws IOException {
		String error = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>AccessDenied</Code>"
				+ "<Message>Request has expired</Message></Error>";
		answer = new Answer(403, Map.of("Content-Type", "application/xml"), error, error.length());

		// call under test
		FetchedObject fetched = fetcher.get(url, "bytes=0-99");

		assertEquals(403, fetched.statusCode());
		assertEquals(error.length(), fetched.contentLength());
		assertNull(fetched.contentRange());
		assertEquals("application/xml", fetched.contentType());
		assertEquals(error, read(fetched));
	}

	@Test
	public void testGetWithoutContentLength() throws IOException {
		answer = new Answer(200, Map.of(), CONTENT, 0);

		// call under test
		FetchedObject fetched = fetcher.get(url, null);

		assertEquals(200, fetched.statusCode());
		assertEquals(-1, fetched.contentLength());
		assertNull(fetched.contentType());
		assertEquals(CONTENT, read(fetched));
	}

	@Test
	public void testGetWithResponseTimeout() throws Exception {
		fetcher = new HttpObjectFetcher(mockHttp);
		when(mockHttp.send(requestCaptor.capture(), any(BodyHandler.class))).thenReturn(mockResponse);
		when(mockResponse.statusCode()).thenReturn(200);
		when(mockResponse.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
		when(mockResponse.body()).thenReturn(mockBody);

		// call under test
		FetchedObject fetched = fetcher.get(url, null);

		assertEquals(new FetchedObject(200, -1, null, null, mockBody), fetched);
		assertEquals(Optional.of(HttpObjectFetcher.RESPONSE_TIMEOUT), requestCaptor.getValue().timeout());
		assertEquals(url, requestCaptor.getValue().uri());
	}

	@Test
	public void testGetWithStaleConnection() throws Exception {
		fetcher = new HttpObjectFetcher(mockHttp);
		when(mockHttp.send(any(HttpRequest.class), any(BodyHandler.class)))
				.thenThrow(new IOException("HTTP/1.1 header parser received no bytes")).thenReturn(mockResponse);
		when(mockResponse.statusCode()).thenReturn(206);
		when(mockResponse.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Length", List.of("10"),
				"Content-Range", List.of("bytes 0-9/100")), (name, value) -> true));
		when(mockResponse.body()).thenReturn(mockBody);

		// call under test
		FetchedObject fetched = fetcher.get(url, "bytes=0-9");

		assertEquals(new FetchedObject(206, 10, "bytes 0-9/100", null, mockBody), fetched);
		verify(mockHttp, times(2)).send(any(HttpRequest.class), any(BodyHandler.class));
	}

	@Test
	public void testGetWithTimeoutIsNotRetried() throws Exception {
		fetcher = new HttpObjectFetcher(mockHttp);
		when(mockHttp.send(any(HttpRequest.class), any(BodyHandler.class)))
				.thenThrow(new HttpTimeoutException("request timed out"));

		assertThrows(HttpTimeoutException.class, () -> {
			// call under test
			fetcher.get(url, null);
		});

		verify(mockHttp, times(1)).send(any(HttpRequest.class), any(BodyHandler.class));
	}
}
