package org.sagebionetworks.identity.jwt;

import java.security.Key;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.Collection;
import java.util.Date;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SigningKeyResolverAdapter;

/**
 * Verifies login-service access tokens: RS256 against the JWKS, then
 * {@code iss}, {@code aud}, {@code azp}, {@code exp} and
 * {@code email_verified}. Uses jjwt, as Synapse's OIDCTokenManagerImpl and
 * JSONWebTokenHelper do.
 */
public class LoginTokenVerifier {

	public static final String RS256 = "RS256";

	private final LoginTokenPolicy policy;
	private final PublicKeySource keys;
	private final Clock clock;

	public LoginTokenVerifier(LoginTokenPolicy policy, PublicKeySource keys, Clock clock) {
		this.policy = policy;
		this.keys = keys;
		this.clock = clock;
	}

	/**
	 * @param authorizationHeader the whole {@code Authorization} header, {@code Bearer <token>}
	 */
	public LoginClaims verifyAuthorizationHeader(String authorizationHeader) {
		return verify(bearer(authorizationHeader));
	}

	public static String bearer(String authorizationHeader) {
		if (authorizationHeader == null || authorizationHeader.isBlank()) {
			return null;
		}
		String h = authorizationHeader.trim();
		if (h.length() > 7 && h.substring(0, 7).equalsIgnoreCase("Bearer ")) {
			String t = h.substring(7).trim();
			return t.isEmpty() ? null : t;
		}
		return null;
	}

	public LoginClaims verify(String token) {
		if (token == null || token.isBlank()) {
			throw new LoginTokenException(LoginTokenException.MISSING_TOKEN, "A login-service access token is required");
		}
		Claims claims;
		try {
			Jws<Claims> jws = Jwts.parserBuilder()
					.setSigningKeyResolver(new SigningKeyResolverAdapter() {
						@Override
						public Key resolveSigningKey(JwsHeader header, Claims c) {
							if (!RS256.equals(header.getAlgorithm())) {
								throw new LoginTokenException(LoginTokenException.INVALID_TOKEN,
										"Only RS256 tokens are accepted");
							}
							RSAPublicKey key = header.getKeyId() == null ? null : keys.getKey(header.getKeyId());
							if (key == null) {
								throw new LoginTokenException(LoginTokenException.INVALID_TOKEN,
										"Unknown signing key " + header.getKeyId());
							}
							return key;
						}
					})
					.setAllowedClockSkewSeconds(policy.clockSkew().toSeconds())
					.setClock(() -> Date.from(clock.instant()))
					.build()
					.parseClaimsJws(token);
			claims = jws.getBody();
		} catch (LoginTokenException e) {
			throw e;
		} catch (ExpiredJwtException e) {
			throw new LoginTokenException(LoginTokenException.TOKEN_EXPIRED, "The login token has expired");
		} catch (JwtException | IllegalArgumentException e) {
			throw new LoginTokenException(LoginTokenException.INVALID_TOKEN, "The login token is not valid: " + e.getMessage());
		}

		// From here the token is genuine: the subject can go in the audit row.
		String sub = claims.getSubject();
		if (sub == null || sub.isBlank()) {
			throw new LoginTokenException(LoginTokenException.INVALID_TOKEN, "The login token has no subject");
		}
		if (claims.getExpiration() == null) {
			throw new LoginTokenException(LoginTokenException.INVALID_TOKEN, "The login token has no expiry", sub);
		}
		if (!policy.issuer().equals(claims.getIssuer())) {
			throw new LoginTokenException(LoginTokenException.WRONG_ISSUER,
					"The login token was issued by " + claims.getIssuer(), sub);
		}
		// Access tokens only: Keycloak marks them typ=Bearer, Cognito token_use=access.
		Object typ = claims.get("typ");
		Object tokenUse = claims.get("token_use");
		if ((typ != null && !"Bearer".equalsIgnoreCase(typ.toString()))
				|| (tokenUse != null && !"access".equals(tokenUse.toString()))) {
			throw new LoginTokenException(LoginTokenException.INVALID_TOKEN, "Not an access token", sub);
		}
		if (!audienceContains(claims.get("aud"), policy.audience())) {
			throw new LoginTokenException(LoginTokenException.WRONG_AUDIENCE,
					"The login token is not for " + policy.audience(), sub);
		}
		String client = stringClaim(claims, "azp");
		if (client == null) {
			client = stringClaim(claims, "client_id");
		}
		if (client == null || !policy.allowedClients().contains(client)) {
			throw new LoginTokenException(LoginTokenException.WRONG_CLIENT,
					"The login token was issued to client " + client, sub);
		}
		boolean serviceAccount = policy.serviceAccountClients().contains(client);
		boolean emailVerified = Boolean.TRUE.equals(claims.get("email_verified"))
				|| "true".equals(String.valueOf(claims.get("email_verified")));
		if (!emailVerified && !serviceAccount) {
			throw new LoginTokenException(LoginTokenException.EMAIL_NOT_VERIFIED,
					"Verify your email with the login service first", sub);
		}
		return new LoginClaims(sub, client, stringClaim(claims, "preferred_username"), stringClaim(claims, "email"),
				emailVerified, serviceAccount, claims.getExpiration().toInstant());
	}

	private static String stringClaim(Claims claims, String name) {
		Object v = claims.get(name);
		return v == null ? null : v.toString();
	}

	static boolean audienceContains(Object aud, String audience) {
		if (aud instanceof String s) {
			return s.equals(audience);
		}
		if (aud instanceof Collection<?> c) {
			return c.contains(audience);
		}
		return false;
	}
}
