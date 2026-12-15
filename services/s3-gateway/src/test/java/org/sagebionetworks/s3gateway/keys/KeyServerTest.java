package org.sagebionetworks.s3gateway.keys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.keys.KeyVault.IssuedKey;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;
import org.sagebionetworks.s3gateway.synapse.UserProfileInfo;

@ExtendWith(MockitoExtension.class)
public class KeyServerTest {

	private static final String TOKEN = TokenCheckTest.token("view", "download");
	private static final String LAUNCHER = "100001";

	@Mock
	private KeyVault mockVault;
	@Mock
	private SynapseApi mockApi;

	private KeyServer keyServer;
	private HttpClient client;

	@BeforeEach
	public void before() throws IOException {
		keyServer = new KeyServer(new InetSocketAddress("127.0.0.1", 0), mockVault, mockApi,
				new TokenCheck(Set.of(LAUNCHER)), Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"), ZoneOffset.UTC));
		keyServer.start();
		client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
	}

	@AfterEach
	public void after() {
		keyServer.stop();
	}

	@Test
	public void testPostKeysWithValidToken() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(new UserProfileInfo("3350396", "researcher"));
		when(mockVault.issue(TOKEN)).thenReturn(new IssuedKey("SYN1sealed", "the-secret"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(200, response.statusCode());
		assertEquals(Optional.of("application/json"), response.headers().firstValue("Content-Type"));
		assertEquals(Optional.of("no-store"), response.headers().firstValue("Cache-Control"));
		JSONObject expected = new JSONObject().put("accessKeyId", "SYN1sealed").put("secretAccessKey", "the-secret")
				.put("userId", "3350396").put("userName", "researcher");
		assertEquals(expected.toMap(), new JSONObject(response.body()).toMap());
	}

	@Test
	public void testPostKeysWithLowerCaseScheme() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(new UserProfileInfo("3350396", "researcher"));
		when(mockVault.issue(TOKEN)).thenReturn(new IssuedKey("SYN1sealed", "the-secret"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "bearer " + TOKEN));

		assertEquals(200, response.statusCode());
		assertEquals("SYN1sealed", new JSONObject(response.body()).getString("accessKeyId"));
	}

	@Test
	public void testPostKeysWithoutAuthorization() throws Exception {
		// call under test
		HttpResponse<String> response = send(post("/keys"));

		assertEquals(401, response.statusCode());
		assertEquals(Optional.of("Bearer"), response.headers().firstValue("WWW-Authenticate"));
		assertEquals("Send a Synapse token as Authorization: Bearer <token>",
				new JSONObject(response.body()).getString("reason"));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostKeysWithMalformedAuthorization() throws Exception {
		for (String authorization : new String[] { "Basic YWRtaW46YWRtaW4=", "Bearer", "Bearer  ", "Bearer a b",
				TOKEN }) {
			// call under test
			HttpResponse<String> response = send(post("/keys").header("Authorization", authorization));

			assertEquals(401, response.statusCode(), authorization);
			assertEquals("Send a Synapse token as Authorization: Bearer <token>",
					new JSONObject(response.body()).getString("reason"));
		}
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostKeysWithTokenSynapseRejects() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new SynapseApiException(401, "Invalid access token"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(401, response.statusCode());
		assertEquals(new JSONObject().put("reason", "Invalid access token").toMap(),
				new JSONObject(response.body()).toMap());
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithTokenSynapseForbids() throws Exception {
		when(mockApi.getMyProfile(TOKEN))
				.thenThrow(new SynapseApiException(403, "The token lacks the scope this call needs"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(401, response.statusCode());
		assertEquals("The token lacks the scope this call needs", new JSONObject(response.body()).getString("reason"));
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithTokenOfOtherScopes() throws Exception {
		String token = TokenCheckTest.token("view", "download", "modify");
		when(mockApi.getMyProfile(token)).thenReturn(new UserProfileInfo("3350396", "researcher"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + token));

		assertEquals(403, response.statusCode());
		assertEquals(new JSONObject().put("reason", "This token also has the scopes modify. " + TokenCheck.HOW_TO)
				.toMap(), new JSONObject(response.body()).toMap());
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithListedAppToken() throws Exception {
		String token = TokenCheckTest.appToken(LAUNCHER, "view", "download");
		when(mockApi.getMyProfile(token)).thenReturn(new UserProfileInfo("3350396", "researcher"));
		when(mockVault.issue(token)).thenReturn(new IssuedKey("SYN1sealed", "the-secret"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + token));

		assertEquals(200, response.statusCode());
		assertEquals("SYN1sealed", new JSONObject(response.body()).getString("accessKeyId"));
	}

	@Test
	public void testPostKeysWithAppNotListed() throws Exception {
		String token = TokenCheckTest.appToken("100002", "view", "download");
		when(mockApi.getMyProfile(token)).thenReturn(new UserProfileInfo("3350396", "researcher"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + token));

		assertEquals(403, response.statusCode());
		assertEquals("This token belongs to the Synapse app 100002, which this gateway does not give S3 keys to. "
				+ TokenCheck.HOW_TO, new JSONObject(response.body()).getString("reason"));
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithTokenWithoutScopeClaim() throws Exception {
		String token = "eyJ0eXAiOiJKV1QifQ.eyJzdWIiOiIzMzUwMzk2In0.c2lnbmF0dXJl";
		when(mockApi.getMyProfile(token)).thenReturn(new UserProfileInfo("3350396", "researcher"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + token));

		assertEquals(403, response.statusCode());
		assertEquals("The gateway cannot read this token's scopes. " + TokenCheck.HOW_TO,
				new JSONObject(response.body()).getString("reason"));
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithSynapseServerError() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new SynapseApiException(503, "Synapse is down for maintenance"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(502, response.statusCode());
		assertEquals("Synapse answered 503: Synapse is down for maintenance",
				new JSONObject(response.body()).getString("reason"));
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithSynapseUnreachable() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenThrow(new UncheckedIOException(new IOException("Connection refused")));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(502, response.statusCode());
		assertEquals("Synapse could not be reached", new JSONObject(response.body()).getString("reason"));
		verify(mockVault, never()).issue(anyString());
	}

	@Test
	public void testPostKeysWithVaultFailure() throws Exception {
		when(mockApi.getMyProfile(TOKEN)).thenReturn(new UserProfileInfo("3350396", "researcher"));
		when(mockVault.issue(TOKEN)).thenThrow(new IllegalStateException("AES-GCM is unavailable"));

		// call under test
		HttpResponse<String> response = send(post("/keys").header("Authorization", "Bearer " + TOKEN));

		assertEquals(500, response.statusCode());
		assertEquals("The gateway could not issue a key", new JSONObject(response.body()).getString("reason"));
	}

	@Test
	public void testGetKeys() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/keys").GET().header("Authorization", "Bearer " + TOKEN));

		assertEquals(405, response.statusCode());
		assertEquals(Optional.of("POST"), response.headers().firstValue("Allow"));
		assertEquals("Use POST /keys", new JSONObject(response.body()).getString("reason"));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostKeysWithSubPath() throws Exception {
		// call under test
		HttpResponse<String> response = send(post("/keys/more").header("Authorization", "Bearer " + TOKEN));

		assertEquals(404, response.statusCode());
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testGetHealth() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/health").GET());

		assertEquals(200, response.statusCode());
		assertEquals(Optional.of("application/json"), response.headers().firstValue("Content-Type"));
		assertEquals(new JSONObject().put("status", "ok").toMap(), new JSONObject(response.body()).toMap());
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostHealth() throws Exception {
		// call under test
		HttpResponse<String> response = send(post("/health"));

		assertEquals(405, response.statusCode());
		assertEquals(Optional.of("GET"), response.headers().firstValue("Allow"));
	}

	@Test
	public void testGetWithUnknownPath() throws Exception {
		// call under test
		HttpResponse<String> response = send(request("/other").GET());

		assertEquals(404, response.statusCode());
		assertEquals("Not found", new JSONObject(response.body()).getString("reason"));
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPostWithUnknownPath() throws Exception {
		// call under test
		HttpResponse<String> response = send(post("/other"));

		// only / itself is STS
		assertEquals(404, response.statusCode());
		verifyNoInteractions(mockApi, mockVault);
	}

	@Test
	public void testPortWithStoppedServer() {
		keyServer.stop();

		assertThrows(IllegalStateException.class, () -> {
			// call under test
			keyServer.port();
		});
	}

	@Test
	public void testStartWithServerStarted() {
		assertThrows(IllegalStateException.class, () -> {
			// call under test
			keyServer.start();
		});
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + keyServer.port() + path));
	}

	private HttpRequest.Builder post(String path) {
		return request(path).POST(HttpRequest.BodyPublishers.noBody());
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
