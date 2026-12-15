package org.sagebionetworks.s3gateway.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.launcher.GatewayStsClient.S3Key;
import org.sagebionetworks.s3gateway.launcher.Launcher.Consent;
import org.sagebionetworks.s3gateway.launcher.Launcher.RunStarted;

@ExtendWith(MockitoExtension.class)
public class LauncherServerTest {

	private static final String RUN_ID = "aZ09_-runid";
	private static final String SECRET = "the-run-secret";
	private static final S3Key KEY = new S3Key("SYN2sealed", "the-secret", Instant.parse("2026-12-13T10:00:00Z"));
	private static final String BROWSER_SECRET = "the-browser-secret";
	private static final String CLEARED = "launcher-the-state=; Path=/callback; Max-Age=0; HttpOnly; SameSite=Lax";

	@Mock
	private Launcher mockLauncher;

	private LauncherServer server;
	private HttpClient client;

	@BeforeEach
	public void before() throws IOException {
		server = new LauncherServer(new InetSocketAddress("127.0.0.1", 0), mockLauncher, false);
		server.start();
		client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
				.followRedirects(HttpClient.Redirect.NEVER).build();
	}

	@AfterEach
	public void after() {
		server.stop();
	}

	@Test
	public void testHealth() throws Exception {
		// call under test
		HttpResponse<String> response = send(get("/health"));

		assertEquals(200, response.statusCode());
		assertEquals(new JSONObject().put("status", "ok").toMap(), new JSONObject(response.body()).toMap());
		assertEquals(Optional.of("no-store"), response.headers().firstValue("Cache-Control"));
	}

	@Test
	public void testStart() throws Exception {
		URI consent = URI.create("http://127.0.0.1:3010/?response_type=code&client_id=100001&state=the-state");
		when(mockLauncher.start()).thenReturn(new Consent(consent, "the-state", BROWSER_SECRET));

		// call under test
		HttpResponse<String> response = send(get("/start"));

		assertEquals(302, response.statusCode());
		assertEquals(Optional.of(consent.toString()), response.headers().firstValue("Location"));
		assertEquals(Optional.of("no-store"), response.headers().firstValue("Cache-Control"));
		// for the callback alone, for as long as the consent waits, and out of the page's scripts
		assertEquals(List.of("launcher-the-state=the-browser-secret; Path=/callback; Max-Age=600; HttpOnly;"
				+ " SameSite=Lax"), response.headers().allValues("Set-Cookie"));
	}

	@Test
	public void testStartWithSecureCookies() throws Exception {
		LauncherServer overHttps = new LauncherServer(new InetSocketAddress("127.0.0.1", 0), mockLauncher, true);
		overHttps.start();
		try {
			when(mockLauncher.start()).thenReturn(new Consent(URI.create("https://signin.synapse.org/"),
					"the-state", BROWSER_SECRET));

			// call under test
			HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
					+ overHttps.port() + "/start")).GET().build(),
					HttpResponse.BodyHandlers.ofString());

			assertEquals(List.of("launcher-the-state=the-browser-secret; Path=/callback; Max-Age=600; HttpOnly;"
					+ " SameSite=Lax; Secure"), response.headers().allValues("Set-Cookie"));
		} finally {
			overHttps.stop();
		}
	}

	@Test
	public void testStartWithPost() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/start").POST(HttpRequest.BodyPublishers.noBody()));

		assertEquals(405, response.statusCode());
		assertEquals(Optional.of("GET"), response.headers().firstValue("Allow"));
		verifyNoInteractions(mockLauncher);
	}

	@Test
	public void testCallback() throws Exception {
		when(mockLauncher.complete("the code", "the-state", BROWSER_SECRET)).thenReturn(new RunStarted(RUN_ID, SECRET,
				"3350396", "researcher", "http://127.0.0.1:8582/runs/" + RUN_ID + "/credentials",
				"http://127.0.0.1:8580"));

		// call under test
		HttpResponse<String> response = send(get("/callback?code=the+code&state=the-state")
				.header("Cookie", "launcher-other-state=another; launcher-the-state=" + BROWSER_SECRET + "; theme=dark"));

		assertEquals(200, response.statusCode());
		JSONObject expected = new JSONObject().put("runId", RUN_ID)
				.put("userId", "3350396").put("userName", "researcher")
				.put("credentialsUrl", "http://127.0.0.1:8582/runs/" + RUN_ID + "/credentials")
				.put("authorizationToken", SECRET).put("s3Endpoint", "http://127.0.0.1:8580");
		assertEquals(expected.toMap(), new JSONObject(response.body()).toMap());
		assertEquals(List.of(CLEARED), response.headers().allValues("Set-Cookie"));
	}

	@Test
	public void testCallbackWithoutCookie() throws Exception {
		when(mockLauncher.complete("the code", "the-state", null))
				.thenThrow(new LauncherException(400, "This sign-in was started in another browser"));

		// call under test
		HttpResponse<String> response = send(get("/callback?code=the+code&state=the-state")
				.header("Cookie", "launcher-other-state=" + BROWSER_SECRET));

		assertEquals(400, response.statusCode());
		assertEquals("This sign-in was started in another browser", new JSONObject(response.body()).getString("reason"));
		assertEquals(List.of(CLEARED), response.headers().allValues("Set-Cookie"));
	}

	@Test
	public void testCallbackWithStateNotOne() throws Exception {
		when(mockLauncher.complete("the code", "bad state", null))
				.thenThrow(new LauncherException(400, "This sign-in is unknown"));

		// call under test
		HttpResponse<String> response = send(get("/callback?code=the+code&state=bad%20state")
				.header("Cookie", "launcher-bad state=" + BROWSER_SECRET));

		assertEquals(400, response.statusCode());
		// such a state names no cookie, to read or to clear
		assertEquals(List.of(), response.headers().allValues("Set-Cookie"));
	}

	@Test
	public void testCallbackWithConsentDenied() throws Exception {
		// call under test
		HttpResponse<String> response = send(get(
				"/callback?error=access_denied&error_description=The%20user%20declined&state=the-state"));

		assertEquals(400, response.statusCode());
		assertEquals("Synapse did not authorize the run: access_denied (The user declined)",
				new JSONObject(response.body()).getString("reason"));
		assertEquals(List.of(CLEARED), response.headers().allValues("Set-Cookie"));
		verifyNoInteractions(mockLauncher);
	}

	@Test
	public void testCallbackWithParameterTwice() throws Exception {
		// call under test
		HttpResponse<String> response = send(get("/callback?code=a&code=b&state=s"));

		assertEquals(400, response.statusCode());
		assertEquals("The query names code twice", new JSONObject(response.body()).getString("reason"));
		verifyNoInteractions(mockLauncher);
	}

	@Test
	public void testCallbackWithQueryNotUrlEncoded() throws Exception {
		// java.net.URI refuses to send a malformed escape, so the request is written by hand; the JDK's server
		// refuses it before the launcher sees it
		String answer;
		try (Socket socket = new Socket("127.0.0.1", server.port())) {
			socket.getOutputStream().write(("GET /callback?code=%zz&state=s HTTP/1.1\r\nHost: 127.0.0.1\r\n"
					+ "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
			// call under test
			answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		}

		assertTrue(answer.startsWith("HTTP/1.1 400 "), answer);
		verifyNoInteractions(mockLauncher);
	}

	@Test
	public void testCredentials() throws Exception {
		when(mockLauncher.credentials(RUN_ID, SECRET)).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID + "/credentials").header("Authorization", SECRET));

		assertEquals(200, response.statusCode());
		assertEquals(Optional.of("application/json"), response.headers().firstValue("Content-Type"));
		assertEquals(Optional.of("no-store"), response.headers().firstValue("Cache-Control"));
		// the container credentials format; an empty Token, so that clients send no x-amz-security-token
		JSONObject expected = new JSONObject().put("AccessKeyId", "SYN2sealed").put("SecretAccessKey", "the-secret")
				.put("Token", "").put("Expiration", "2026-12-13T10:00:00Z");
		assertEquals(expected.toMap(), new JSONObject(response.body()).toMap());
	}

	@Test
	public void testCredentialsWithBearer() throws Exception {
		when(mockLauncher.credentials(RUN_ID, SECRET)).thenReturn(KEY);

		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID + "/credentials")
				.header("Authorization", "Bearer " + SECRET));

		assertEquals(200, response.statusCode());
	}

	@Test
	public void testCredentialsWithoutSecret() throws Exception {
		when(mockLauncher.credentials(RUN_ID, null))
				.thenThrow(new LauncherException(401, "Send the run's secret as the Authorization header"));

		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID + "/credentials"));

		assertEquals(401, response.statusCode());
		assertEquals("Send the run's secret as the Authorization header",
				new JSONObject(response.body()).getString("reason"));
	}

	@Test
	public void testCredentialsWithSynapseDown() throws Exception {
		when(mockLauncher.credentials(RUN_ID, SECRET)).thenThrow(new LauncherException(502, "Synapse is down"));

		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID + "/credentials").header("Authorization", SECRET));

		assertEquals(502, response.statusCode());
		assertEquals("Synapse is down", new JSONObject(response.body()).getString("reason"));
	}

	@Test
	public void testCredentialsWithLauncherFailing() throws Exception {
		when(mockLauncher.credentials(RUN_ID, SECRET)).thenThrow(new IllegalStateException("a bug"));

		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID + "/credentials").header("Authorization", SECRET));

		assertEquals(500, response.statusCode());
		assertEquals("The launcher failed; see its log", new JSONObject(response.body()).getString("reason"));
	}

	@Test
	public void testEnd() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/runs/" + RUN_ID).DELETE().header("Authorization", SECRET));

		assertEquals(204, response.statusCode());
		verify(mockLauncher).end(RUN_ID, SECRET);
	}

	@Test
	public void testEndWithWrongSecret() throws Exception {
		doThrow(new LauncherException(401, "Send the run's secret as the Authorization header")).when(mockLauncher)
				.end(RUN_ID, "wrong");

		// call under test
		HttpResponse<String> response = send(request("/runs/" + RUN_ID).DELETE().header("Authorization", "wrong"));

		assertEquals(401, response.statusCode());
	}

	@Test
	public void testRunWithGet() throws Exception {
		// call under test
		HttpResponse<String> response = send(get("/runs/" + RUN_ID));

		assertEquals(405, response.statusCode());
		assertEquals(Optional.of("DELETE"), response.headers().firstValue("Allow"));
		verifyNoInteractions(mockLauncher);
	}

	@Test
	public void testUnknownPaths() throws Exception {
		for (String path : new String[] { "/", "/other", "/runs/", "/runs/a/b", "/runs/" + RUN_ID + "/other",
				"/runs/no%20such/credentials", "/startx" }) {
			// call under test
			HttpResponse<String> response = send(get(path));

			assertEquals(404, response.statusCode(), path);
		}
		verify(mockLauncher, never()).credentials(anyString(), any());
	}

	private HttpRequest.Builder request(String pathAndQuery) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + pathAndQuery));
	}

	private HttpRequest.Builder get(String pathAndQuery) {
		return request(pathAndQuery).GET();
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
