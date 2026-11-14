package org.sagebionetworks.identity.broker.service;

/** Body of POST /credentials. */
public record CredentialRequest(String entityId, String permission) {
}
