package org.sagebionetworks.s3gateway.keys;

import java.util.Optional;

/**
 * S3 key pairs that stand for a Synapse token. The gateway stores nothing: the access key ID carries the token,
 * sealed with the gateway's own key, and the secret is derived from the access key ID.
 */
public interface KeyVault {

	/** A new key pair for the token. */
	IssuedKey issue(String synapseToken);

	/**
	 * The secret to check a request's signature against, and the token the key stands for; empty for any access key
	 * ID this vault did not issue (malformed, tampered with, or sealed with another key).
	 */
	Optional<OpenedKey> open(String accessKeyId);

	record IssuedKey(String accessKeyId, String secretAccessKey) {
	}

	record OpenedKey(String secretAccessKey, String synapseToken) {
	}
}
