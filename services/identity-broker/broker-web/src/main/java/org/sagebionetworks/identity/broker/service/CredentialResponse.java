package org.sagebionetworks.identity.broker.service;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 200 body of POST /credentials (identity/CONTRACT.md). writePrefix only for read_write. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record CredentialResponse(String accessKeyId, String secretAccessKey, String sessionToken, String expiration,
		String region, String endpointUrl, String bucket, String baseKey, String projectId, String userId,
		String readPrefix, String writePrefix, String kmsKeyArn, String sourceIdentity, String sessionArn) {
}
