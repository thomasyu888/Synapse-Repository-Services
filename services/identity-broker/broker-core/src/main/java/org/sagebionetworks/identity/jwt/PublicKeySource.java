package org.sagebionetworks.identity.jwt;

import java.security.interfaces.RSAPublicKey;

/** Signing keys of the login service, by key id. */
public interface PublicKeySource {

	/** @return the key, or null when the key id is unknown */
	RSAPublicKey getKey(String keyId);
}
