package org.sagebionetworks.identity.jwt;

import java.time.Instant;

/**
 * A verified login-service access token. The broker never uses a Synapse id
 * claim from the token; it looks the subject up in its own binding table.
 */
public record LoginClaims(String subject, String clientId, String username, String email, boolean emailVerified,
		boolean serviceAccount, Instant expiresAt) {
}
