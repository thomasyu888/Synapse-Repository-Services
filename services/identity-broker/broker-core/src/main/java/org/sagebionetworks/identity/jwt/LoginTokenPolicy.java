package org.sagebionetworks.identity.jwt;

import java.time.Duration;
import java.util.Set;

/**
 * What a login-service access token must look like.
 *
 * @param issuer                the exact {@code iss}
 * @param audience              must be in {@code aud}
 * @param allowedClients        {@code azp} (or {@code client_id}) must be one of these
 * @param serviceAccountClients clients whose tokens are service accounts
 *                              (client-credentials grant), exempt from
 *                              {@code email_verified}
 * @param clockSkew             tolerance on {@code exp} and {@code nbf}
 */
public record LoginTokenPolicy(String issuer, String audience, Set<String> allowedClients,
		Set<String> serviceAccountClients, Duration clockSkew) {
}
