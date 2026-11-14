package org.sagebionetworks.identity.broker.web;

/** The contract's error body. */
public record ErrorBody(String code, String reason) {
}
