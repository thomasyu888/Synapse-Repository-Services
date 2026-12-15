package org.sagebionetworks.s3gateway.launcher;

import java.util.Objects;

/** A Synapse OAuth app: its client ID, and the secret it authenticates with at Synapse's token endpoint. */
public record OAuthApp(String clientId, String clientSecret) {

	public OAuthApp {
		Objects.requireNonNull(clientId, "clientId");
		Objects.requireNonNull(clientSecret, "clientSecret");
	}

	/** Names the app without its secret, so that a log line can't leak it. */
	@Override
	public String toString() {
		return "OAuthApp[clientId=" + clientId + "]";
	}
}
