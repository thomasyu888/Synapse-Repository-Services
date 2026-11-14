package org.sagebionetworks.identity.broker.service;

public record LinkResponse(String loginSub, String synapseUserId, String source) {
}
