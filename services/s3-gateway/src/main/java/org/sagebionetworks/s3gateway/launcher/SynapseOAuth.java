package org.sagebionetworks.s3gateway.launcher;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.json.JSONException;
import org.json.JSONObject;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;

/**
 * Synapse's OAuth endpoints, as the launcher's app calls them: discovery, the token endpoint (the authorization code
 * and refresh token grants) and revocation. The app authenticates with HTTP basic ({@code client_secret_basic}).
 * <p>
 * Synapse answers errors with a status of 400 or more, thrown as {@link SynapseApiException} with its reason; an
 * unreachable Synapse throws {@link UncheckedIOException}.
 */
public class SynapseOAuth {

	static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

	private final HttpClient http;
	private final String authBase;
	private final OAuthApp app;
	private final Clock clock;

	/**
	 * @param endpoint the backend's address; the endpoints are under {@code /auth/v1}
	 * @param clock    when an access token expires is now plus Synapse's {@code expires_in}
	 */
	public SynapseOAuth(URI endpoint, HttpClient http, OAuthApp app, Clock clock) {
		this.http = Objects.requireNonNull(http, "http");
		this.app = Objects.requireNonNull(app, "app");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.authBase = endpoint.toString().replaceAll("/+$", "") + "/auth/v1";
	}

	/** Synapse's authorization endpoint, its consent page, from its OpenID Connect discovery document. */
	public URI authorizationEndpoint() {
		HttpRequest request = HttpRequest.newBuilder(URI.create(authBase + "/.well-known/openid-configuration"))
				.timeout(REQUEST_TIMEOUT).header("Accept", "application/json").GET().build();
		String endpoint = send(request).optString("authorization_endpoint", "");
		if (endpoint.isEmpty()) {
			throw new SynapseApiException(200, "Synapse's discovery document names no authorization_endpoint");
		}
		return URI.create(endpoint);
	}

	/** Redeems the code Synapse's consent page sent the browser back with. */
	public Tokens exchangeCode(String code, String redirectUri) {
		Map<String, String> form = new LinkedHashMap<>();
		form.put("grant_type", "authorization_code");
		form.put("code", code);
		form.put("redirect_uri", redirectUri);
		return tokens(form);
	}

	/**
	 * New tokens for the refresh token, whose access token has the scopes asked for (fewer than the user approved
	 * narrows it). Synapse rotates the refresh token: the one passed no longer works, and the answer's replaces it.
	 */
	public Tokens refresh(String refreshToken, String scope) {
		Map<String, String> form = new LinkedHashMap<>();
		form.put("grant_type", "refresh_token");
		form.put("refresh_token", refreshToken);
		form.put("scope", scope);
		return tokens(form);
	}

	/**
	 * Revokes the refresh token, and with it every access token it gave. Synapse answers 404 for a token it does not
	 * have (revoked, or rotated away).
	 */
	public void revoke(String refreshToken) {
		revoke(refreshToken, "refresh_token");
	}

	/**
	 * Revokes the refresh token the access token came from, and with it every access token that refresh token gave.
	 * Synapse finds the refresh token by its ID, which rotation keeps, so this reaches it even when the launcher no
	 * longer holds its current value. The access token must not have expired.
	 */
	public void revokeWithAccessToken(String accessToken) {
		revoke(accessToken, "access_token");
	}

	private void revoke(String token, String tokenTypeHint) {
		JSONObject body = new JSONObject().put("token", token).put("token_type_hint", tokenTypeHint);
		HttpRequest request = HttpRequest.newBuilder(URI.create(authBase + "/oauth2/revoke"))
				.timeout(REQUEST_TIMEOUT).header("Authorization", basicAuthorization())
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body.toString(), UTF_8)).build();
		send(request);
	}

	private Tokens tokens(Map<String, String> form) {
		String body = form.entrySet().stream()
				.map(e -> URLEncoder.encode(e.getKey(), UTF_8) + "=" + URLEncoder.encode(e.getValue(), UTF_8))
				.collect(Collectors.joining("&"));
		HttpRequest request = HttpRequest.newBuilder(URI.create(authBase + "/oauth2/token"))
				.timeout(REQUEST_TIMEOUT).header("Authorization", basicAuthorization())
				.header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body, UTF_8)).build();
		Instant asked = clock.instant();
		JSONObject answer = send(request);
		String accessToken = answer.optString("access_token", "");
		String refreshToken = answer.optString("refresh_token", "");
		long expiresIn = answer.optLong("expires_in", 0);
		if (accessToken.isEmpty() || refreshToken.isEmpty() || expiresIn <= 0) {
			throw new SynapseApiException(200, "Synapse's token answer lacks an access token, a refresh token or"
					+ " expires_in; ask for offline_access at consent to get a refresh token");
		}
		return new Tokens(accessToken, refreshToken, asked.plusSeconds(expiresIn));
	}

	private String basicAuthorization() {
		// RFC 6749 2.3.1: the client ID and secret are form-encoded before they are joined
		String credentials = URLEncoder.encode(app.clientId(), UTF_8) + ":"
				+ URLEncoder.encode(app.clientSecret(), UTF_8);
		return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(UTF_8));
	}

	private JSONObject send(HttpRequest request) {
		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString(UTF_8));
		} catch (IOException e) {
			throw new UncheckedIOException("Synapse could not be reached: " + request.method() + " "
					+ request.uri().getPath(), e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException(new IOException("Interrupted while calling Synapse", e));
		}
		String body = response.body() == null ? "" : response.body();
		JSONObject json;
		try {
			json = body.isBlank() ? new JSONObject() : new JSONObject(body);
		} catch (JSONException e) {
			json = null;
		}
		if (response.statusCode() >= 400) {
			throw new SynapseApiException(response.statusCode(), reason(json, body));
		}
		if (json == null) {
			throw new SynapseApiException(response.statusCode(), "Synapse's answer is not JSON");
		}
		return json;
	}

	// Synapse's OAuth errors carry error and error_description (RFC 6749 5.2), its other errors a reason
	private static String reason(JSONObject json, String body) {
		if (json == null) {
			return body.length() > 200 ? body.substring(0, 200) : body;
		}
		for (String field : new String[] { "error_description", "reason", "error" }) {
			String value = json.optString(field, "");
			if (!value.isEmpty()) {
				return value;
			}
		}
		return "no reason given";
	}

	/** An access token, the refresh token that came with it, and when the access token expires. */
	public record Tokens(String accessToken, String refreshToken, Instant accessTokenExpiry) {

		public Tokens {
			Objects.requireNonNull(accessToken, "accessToken");
			Objects.requireNonNull(refreshToken, "refreshToken");
			Objects.requireNonNull(accessTokenExpiry, "accessTokenExpiry");
		}

		/** Leaves the tokens out, so that a log line can't leak them. */
		@Override
		public String toString() {
			return "Tokens[accessTokenExpiry=" + accessTokenExpiry + "]";
		}
	}
}
