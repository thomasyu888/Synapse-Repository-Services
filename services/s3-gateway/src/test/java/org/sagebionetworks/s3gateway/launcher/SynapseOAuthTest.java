package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;

import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.s3gateway.launcher.StubServer.Recorded;
import org.sagebionetworks.s3gateway.launcher.SynapseOAuth.Tokens;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;

public class SynapseOAuthTest {

	private static final Instant NOW = Instant.parse("2026-12-13T09:00:00Z");
	private static final String CONTEXT = "/services-repository-develop-SNAPSHOT";
	private static final OAuthApp APP = new OAuthApp("100001", "s3cret/with+chars");
	private static final String BASIC = "Basic " + Base64.getEncoder()
			.encodeToString("100001:s3cret%2Fwith%2Bchars".getBytes(UTF_8));
	private static final String JSON = "application/json";
	private static final String TOKENS = """
			{"access_token": "access-1", "refresh_token": "refresh-2", "id_token": "id", "token_type": "Bearer",
			 "expires_in": 259200}""";

	private StubServer synapse;
	private SynapseOAuth oauth;

	@BeforeEach
	public void before() throws Exception {
		synapse = new StubServer();
		oauth = new SynapseOAuth(synapse.uri(CONTEXT + "/"), HttpClient.newHttpClient(), APP,
				Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@AfterEach
	public void after() {
		synapse.close();
	}

	@Test
	public void testAuthorizationEndpoint() {
		synapse.answer(200, JSON, """
				{"issuer": "http://127.0.0.1:8080/auth/v1", "authorization_endpoint": "http://127.0.0.1:3010/"}""");

		// call under test
		URI endpoint = oauth.authorizationEndpoint();

		assertEquals(URI.create("http://127.0.0.1:3010/"), endpoint);
		assertEquals(List.of(new Recorded("GET", CONTEXT + "/auth/v1/.well-known/openid-configuration", null, null,
				null, "")), synapse.requests());
	}

	@Test
	public void testAuthorizationEndpointWithoutOne() {
		synapse.answer(200, JSON, "{\"issuer\": \"http://127.0.0.1:8080/auth/v1\"}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.authorizationEndpoint();
		});

		assertEquals("Synapse's discovery document names no authorization_endpoint", e.getReason());
	}

	@Test
	public void testExchangeCode() {
		synapse.answer(200, JSON, TOKENS);

		// call under test
		Tokens tokens = oauth.exchangeCode("the code", "http://127.0.0.1:8582/callback");

		assertEquals(new Tokens("access-1", "refresh-2", NOW.plusSeconds(259200)), tokens);
		assertEquals(List.of(new Recorded("POST", CONTEXT + "/auth/v1/oauth2/token", null, BASIC,
				"application/x-www-form-urlencoded",
				"grant_type=authorization_code&code=the+code&redirect_uri=http%3A%2F%2F127.0.0.1%3A8582%2Fcallback")),
				synapse.requests());
	}

	@Test
	public void testRefresh() {
		synapse.answer(200, JSON, TOKENS);

		// call under test
		Tokens tokens = oauth.refresh("refresh-1", "view download");

		assertEquals(new Tokens("access-1", "refresh-2", NOW.plusSeconds(259200)), tokens);
		assertEquals(List.of(new Recorded("POST", CONTEXT + "/auth/v1/oauth2/token", null, BASIC,
				"application/x-www-form-urlencoded",
				"grant_type=refresh_token&refresh_token=refresh-1&scope=view+download")), synapse.requests());
	}

	@Test
	public void testRefreshWithTokenRefused() {
		// what Synapse answers for a refresh token it rotated away or revoked
		synapse.answer(400, JSON, "{\"reason\": \"The token does not match an existing token.\"}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals(400, e.getStatusCode());
		assertEquals("The token does not match an existing token.", e.getReason());
	}

	@Test
	public void testRefreshWithOAuthError() {
		synapse.answer(400, JSON, "{\"error\": \"invalid_grant\", \"error_description\": \"Expired.\"}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals("Expired.", e.getReason());
	}

	@Test
	public void testRefreshWithErrorOnlyNamed() {
		synapse.answer(401, JSON, "{\"error\": \"invalid_client\"}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals(401, e.getStatusCode());
		assertEquals("invalid_client", e.getReason());
	}

	@Test
	public void testRefreshWithErrorThatIsNotJson() {
		synapse.answer(502, "text/html", "<html>Bad gateway</html>");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals(502, e.getStatusCode());
		assertEquals("<html>Bad gateway</html>", e.getReason());
	}

	@Test
	public void testRefreshWithErrorWithoutReason() {
		synapse.answer(500, JSON, "{}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals("no reason given", e.getReason());
	}

	@Test
	public void testRefreshWithoutRefreshTokenInAnswer() {
		// an app that did not ask for offline_access gets no refresh token
		synapse.answer(200, JSON, "{\"access_token\": \"access-1\", \"expires_in\": 259200}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertTrue(e.getReason().contains("offline_access"), e.getReason());
	}

	@Test
	public void testRefreshWithAnswerThatIsNotJson() {
		synapse.answer(200, "text/plain", "tokens");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals("Synapse's answer is not JSON", e.getReason());
	}

	@Test
	public void testRefreshWithSynapseUnreachable() throws Exception {
		synapse.close();

		UncheckedIOException e = assertThrows(UncheckedIOException.class, () -> {
			// call under test
			oauth.refresh("refresh-1", "view download");
		});

		assertEquals("Synapse could not be reached: POST " + CONTEXT + "/auth/v1/oauth2/token", e.getMessage());
	}

	@Test
	public void testRevoke() {
		synapse.answer(204, null, "");

		// call under test
		oauth.revoke("refresh-2");

		List<Recorded> requests = synapse.requests();
		assertEquals(1, requests.size());
		Recorded request = requests.get(0);
		assertEquals("POST", request.method());
		assertEquals(CONTEXT + "/auth/v1/oauth2/revoke", request.path());
		assertEquals(BASIC, request.authorization());
		assertEquals(JSON, request.contentType());
		assertEquals(new JSONObject().put("token", "refresh-2").put("token_type_hint", "refresh_token").toMap(),
				new JSONObject(request.body()).toMap());
	}

	@Test
	public void testRevokeWithAccessToken() {
		synapse.answer(200, null, "");

		// call under test
		oauth.revokeWithAccessToken("narrowed-1");

		List<Recorded> requests = synapse.requests();
		assertEquals(1, requests.size());
		Recorded request = requests.get(0);
		assertEquals("POST", request.method());
		assertEquals(CONTEXT + "/auth/v1/oauth2/revoke", request.path());
		assertEquals(BASIC, request.authorization());
		assertEquals(JSON, request.contentType());
		assertEquals(new JSONObject().put("token", "narrowed-1").put("token_type_hint", "access_token").toMap(),
				new JSONObject(request.body()).toMap());
	}

	@Test
	public void testRevokeWithTokenUnknown() {
		synapse.answer(404, JSON, "{\"reason\": \"The token does not exist\"}");

		SynapseApiException e = assertThrows(SynapseApiException.class, () -> {
			// call under test
			oauth.revoke("refresh-2");
		});

		assertEquals(404, e.getStatusCode());
	}

	@Test
	public void testTokensToStringLeavesTokensOut() {
		// call under test
		String text = new Tokens("access-1", "refresh-2", NOW).toString();

		assertFalse(text.contains("access-1") || text.contains("refresh-2"), text);
	}

	@Test
	public void testAppToStringLeavesSecretOut() {
		// call under test
		String text = APP.toString();

		assertEquals("OAuthApp[clientId=100001]", text);
	}
}
