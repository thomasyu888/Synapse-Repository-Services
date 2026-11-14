package org.sagebionetworks.repo.manager.oauth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.repo.model.UnauthenticatedException;
import org.sagebionetworks.repo.model.auth.JSONWebTokenHelper;
import org.sagebionetworks.repo.model.oauth.JsonWebKey;
import org.sagebionetworks.repo.model.oauth.JsonWebKeyRSA;
import org.sagebionetworks.repo.model.oauth.JsonWebKeySet;
import org.sagebionetworks.repo.model.oauth.OIDCClaimName;
import org.sagebionetworks.repo.web.OAuthUnauthenticatedException;
import org.sagebionetworks.repo.web.TemporarilyUnavailableException;
import org.sagebionetworks.simpleHttpClient.SimpleHttpClient;
import org.sagebionetworks.simpleHttpClient.SimpleHttpRequest;
import org.sagebionetworks.simpleHttpClient.SimpleHttpResponse;
import org.sagebionetworks.util.Clock;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.Jwt;
import io.jsonwebtoken.JwtException;

/**
 * Verifies an ID token that the Sage Bionetworks identity provider ({@code SAGE_BIONETWORKS}) issued to its direct
 * sign-in client: the public client a browser signs in with on Synapse's own sign-in page, sending the password to the
 * provider and never to Synapse. The token comes from the browser, not from the provider's token endpoint, so it is
 * checked against the provider's discovery document ({@link StackConfiguration#getOAuth2SageBioDiscoveryDocument()}):
 * an RS256 signature by a key of its {@code jwks_uri}, {@code iss} equal to its {@code issuer}, {@code aud} the direct
 * sign-in client alone ({@link StackConfiguration#getOAuth2SageBioDirectClientId()}), an {@code exp} not passed, and
 * the type of an ID token: {@code typ} {@code ID} (Keycloak) or {@code token_use} {@code id} (Cognito).
 */
@Service
public class SageBioIdTokenVerifier {

	private static final Logger LOGGER = LogManager.getLogger(SageBioIdTokenVerifier.class);

	static final String RS256 = "RS256";
	static final String RSA = "RSA";
	static final String SIGNATURE_USE = "sig";
	static final String CLAIM_TYPE = "typ";
	static final String CLAIM_TOKEN_USE = "token_use";
	static final String CLAIM_AUTHORIZED_PARTY = "azp";
	static final String KEYCLOAK_ID_TOKEN_TYPE = "ID";
	static final String COGNITO_ID_TOKEN_USE = "id";

	/**
	 * A token naming a key the cached set lacks fetches the provider's keys again at most this often, so that tokens
	 * with made-up key ids cannot make Synapse call the provider on every request.
	 */
	static final long MIN_KEY_REFRESH_INTERVAL_MS = 30_000L;

	private final OIDCConfig oidcConfig;
	private final SimpleHttpClient httpClient;
	private final String directClientId;
	private final Clock clock;

	private JsonWebKeySet signingKeys;
	private Long signingKeysFetchedOn;

	public SageBioIdTokenVerifier(StackConfiguration config, SimpleHttpClient httpClient, Clock clock) {
		this.oidcConfig = new OIDCConfig(httpClient, config.getOAuth2SageBioDiscoveryDocument());
		this.httpClient = httpClient;
		this.directClientId = config.getOAuth2SageBioDirectClientId();
		this.clock = clock;
	}

	/**
	 * @param idToken the ID token, a JWT, as the provider issued it to the browser
	 * @return what the token says about the user: its subject, email, and the email as verified only when the
	 *         provider says so
	 * @throws UnauthenticatedException if the token is not a genuine, unexpired ID token of the provider for its
	 *                                  direct sign-in client, or direct sign-in is not configured
	 * @throws TemporarilyUnavailableException if the provider's discovery document or signing keys cannot be read
	 */
	public ProvidedUserInfo verifyIdToken(String idToken) {
		if (StringUtils.isBlank(directClientId)) {
			throw new UnauthenticatedException("Signing in with a SAGE_BIONETWORKS ID token is not enabled.");
		}
		ValidateArgument.requiredNotBlank(idToken, "The idToken");
		Claims claims = verifySignature(idToken);
		verifyClaims(claims);
		return toProvidedUserInfo(claims);
	}

	Claims verifySignature(String idToken) {
		JSONObject header = decodeHeader(idToken);
		if (!RS256.equals(header.optString(JwsHeader.ALGORITHM, null))) {
			throw refused("The ID token must be signed with " + RS256 + ".");
		}
		String keyId = header.optString(JwsHeader.KEY_ID, null);
		if (keyId == null) {
			throw refused("The ID token names no signing key.");
		}
		Jwt<JwsHeader, Claims> jwt;
		try {
			jwt = JSONWebTokenHelper.parseJWT(idToken, getSigningKeys(keyId));
			// The helper parses whatever the token holds: a body that is not a claims set fails here.
			return jwt.getBody();
		} catch (IllegalArgumentException | JwtException | OAuthUnauthenticatedException | ClassCastException e) {
			throw refused("The ID token is not valid: " + e.getMessage());
		}
	}

	void verifyClaims(Claims claims) {
		if (!oidcIssuer().equals(claims.getIssuer())) {
			throw refused("The ID token was not issued by SAGE_BIONETWORKS.");
		}
		if (!isOnlyAudience(claims.get(Claims.AUDIENCE), directClientId)) {
			throw refused("The ID token was not issued to " + directClientId + ".");
		}
		Object authorizedParty = claims.get(CLAIM_AUTHORIZED_PARTY);
		if (authorizedParty != null && !directClientId.equals(authorizedParty.toString())) {
			throw refused("The ID token was not issued to " + directClientId + ".");
		}
		if (claims.getExpiration() == null) {
			throw refused("The ID token has no expiry.");
		}
		if (!isIdToken(claims)) {
			throw refused("The token is not an ID token.");
		}
		if (StringUtils.isBlank(claims.getSubject())) {
			throw refused("The ID token has no subject.");
		}
	}

	static boolean isOnlyAudience(Object audience, String clientId) {
		if (audience instanceof String single) {
			return single.equals(clientId);
		}
		if (audience instanceof Collection<?> list) {
			return list.size() == 1 && clientId.equals(String.valueOf(list.iterator().next()));
		}
		return false;
	}

	static boolean isIdToken(Claims claims) {
		Object type = claims.get(CLAIM_TYPE);
		if (type != null) {
			return KEYCLOAK_ID_TOKEN_TYPE.equals(type.toString());
		}
		Object tokenUse = claims.get(CLAIM_TOKEN_USE);
		return tokenUse != null && COGNITO_ID_TOKEN_USE.equals(tokenUse.toString());
	}

	static ProvidedUserInfo toProvidedUserInfo(Claims claims) {
		ProvidedUserInfo info = new ProvidedUserInfo();
		info.setSubject(claims.getSubject());
		info.setEmail(stringClaim(claims, OIDCClaimName.email.name()));
		Object emailVerified = claims.get(OIDCClaimName.email_verified.name());
		info.setEmailVerified(emailVerified == null ? null : emailVerified.toString());
		// Cognito has sent email_verified as the string "true"; Keycloak sends a boolean.
		if (info.getEmail() != null && (Boolean.TRUE.equals(emailVerified) || "true".equals(emailVerified))) {
			info.setUsersVerifiedEmail(info.getEmail());
		}
		info.setFirstName(stringClaim(claims, OIDCClaimName.given_name.name()));
		info.setLastName(stringClaim(claims, OIDCClaimName.family_name.name()));
		return info;
	}

	private static String stringClaim(Claims claims, String name) {
		Object value = claims.get(name);
		return value == null ? null : value.toString();
	}

	static JSONObject decodeHeader(String token) {
		String[] parts = token.split("\\.");
		if (parts.length != 3) {
			throw refused("The ID token is not a signed JWT.");
		}
		try {
			return new JSONObject(new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8));
		} catch (IllegalArgumentException | JSONException e) {
			throw refused("The ID token is not a signed JWT.");
		}
	}

	/**
	 * @return the cached signing keys, fetched again when they lack the key the token names (rate limited)
	 */
	synchronized JsonWebKeySet getSigningKeys(String keyId) {
		boolean known = signingKeys != null && hasKey(signingKeys, keyId);
		boolean mayRefresh = signingKeysFetchedOn == null
				|| clock.currentTimeMillis() - signingKeysFetchedOn >= MIN_KEY_REFRESH_INTERVAL_MS;
		if (!known && mayRefresh) {
			signingKeysFetchedOn = clock.currentTimeMillis();
			try {
				signingKeys = fetchSigningKeys();
			} catch (TemporarilyUnavailableException e) {
				if (signingKeys == null) {
					throw e;
				}
				LOGGER.warn("Keeping the SAGE_BIONETWORKS signing keys fetched before: {}", e.getMessage());
			}
		}
		return signingKeys;
	}

	private static boolean hasKey(JsonWebKeySet keys, String keyId) {
		return keys.getKeys().stream().anyMatch(key -> keyId.equals(key.getKid()));
	}

	JsonWebKeySet fetchSigningKeys() {
		String jwksUri;
		try {
			jwksUri = oidcConfig.getJwksUri();
		} catch (IllegalStateException e) {
			throw new TemporarilyUnavailableException("Could not read the SAGE_BIONETWORKS discovery document", e);
		}
		SimpleHttpRequest request = new SimpleHttpRequest();
		request.setUri(jwksUri);
		SimpleHttpResponse response;
		try {
			response = httpClient.get(request);
		} catch (IOException e) {
			throw new TemporarilyUnavailableException("Could not fetch the SAGE_BIONETWORKS signing keys from " + jwksUri, e);
		}
		if (response.getStatusCode() != HttpStatus.OK.value()) {
			throw new TemporarilyUnavailableException("Could not fetch the SAGE_BIONETWORKS signing keys",
					new IllegalStateException(jwksUri + " answered " + response.getStatusCode()));
		}
		try {
			return parseSigningKeys(new JSONObject(response.getContent()));
		} catch (JSONException e) {
			throw new TemporarilyUnavailableException("The SAGE_BIONETWORKS signing keys are not a JSON Web Key Set", e);
		}
	}

	/**
	 * @return the RSA signature keys of a JSON Web Key Set; encryption keys and other key types are left out
	 */
	static JsonWebKeySet parseSigningKeys(JSONObject jwks) {
		List<JsonWebKey> keys = new ArrayList<>();
		JSONArray all = jwks.optJSONArray("keys");
		for (int i = 0; all != null && i < all.length(); i++) {
			JSONObject key = all.optJSONObject(i);
			if (key == null || !RSA.equals(key.optString("kty", null)) || !key.has("kid") || !key.has("n")
					|| !key.has("e")) {
				continue;
			}
			String use = key.optString("use", SIGNATURE_USE);
			String algorithm = key.optString("alg", RS256);
			if (!SIGNATURE_USE.equals(use) || !RS256.equals(algorithm)) {
				continue;
			}
			JsonWebKeyRSA rsa = new JsonWebKeyRSA();
			rsa.setKid(key.getString("kid"));
			rsa.setKty(RSA);
			rsa.setUse(SIGNATURE_USE);
			rsa.setN(key.getString("n"));
			rsa.setE(key.getString("e"));
			keys.add(rsa);
		}
		JsonWebKeySet set = new JsonWebKeySet();
		set.setKeys(keys);
		return set;
	}

	private String oidcIssuer() {
		try {
			return oidcConfig.getIssuer();
		} catch (IllegalStateException e) {
			throw new TemporarilyUnavailableException("Could not read the SAGE_BIONETWORKS discovery document", e);
		}
	}

	private static UnauthenticatedException refused(String reason) {
		// Never the token itself: it is a bearer credential.
		LOGGER.warn("Refused a SAGE_BIONETWORKS ID token: {}", reason);
		return new UnauthenticatedException(reason);
	}

}
