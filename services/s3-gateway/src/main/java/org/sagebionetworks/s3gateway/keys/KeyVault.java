package org.sagebionetworks.s3gateway.keys;

import java.time.Instant;
import java.util.Optional;

/**
 * S3 key pairs that stand for a Synapse token. The gateway stores nothing: the access key ID carries the token,
 * sealed with the gateway's own key, and the secret is derived from the access key ID.
 */
public interface KeyVault {

	/** A new key pair for the token, which works for as long as the token does. */
	IssuedKey issue(String synapseToken);

	/** A new key pair for the token, which stops working at {@code expiresAt}, or sooner if the token does. */
	IssuedKey issue(String synapseToken, Instant expiresAt);

	/**
	 * The secret to check a request's signature against, the token the key stands for, and when the key expires;
	 * empty for any access key ID this vault did not issue (malformed, tampered with, or sealed with another key).
	 * An expired key still opens: the caller decides how to refuse it.
	 */
	Optional<OpenedKey> open(String accessKeyId);

	record IssuedKey(String accessKeyId, String secretAccessKey) {
	}

	/**
	 * @param expiresAt when the key stops working, to the second; null for a key that works as long as its token
	 */
	record OpenedKey(String secretAccessKey, String synapseToken, Instant expiresAt) {

		/** A key without an expiry. */
		public OpenedKey(String secretAccessKey, String synapseToken) {
			this(secretAccessKey, synapseToken, null);
		}
	}
}
