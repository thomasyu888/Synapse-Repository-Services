package org.sagebionetworks.identity.broker.aws;

import java.time.Instant;

public record AssumedSession(String accessKeyId, String secretAccessKey, String sessionToken, Instant expiration,
		String sessionArn) {
}
