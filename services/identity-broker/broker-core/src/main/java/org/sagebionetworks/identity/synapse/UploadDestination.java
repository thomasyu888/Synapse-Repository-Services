package org.sagebionetworks.identity.synapse;

/**
 * An UploadDestination as Synapse returns it. For this POC only
 * {@code org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination}
 * counts. {@code roleArn}, {@code externalId} and {@code kmsKeyArn} are read
 * when Synapse includes them (partner storage); the contract's upload
 * destination does not carry them yet.
 */
public record UploadDestination(String concreteType, Long storageLocationId, String bucket, String baseKey,
		String brokerUrl, String endpointUrl, String keyPrefix, String roleArn, String externalId, String kmsKeyArn) {

	public static final String USER_SIGNED_S3 = "org.sagebionetworks.repo.model.file.UserSignedS3UploadDestination";

	public boolean isUserSigned() {
		return USER_SIGNED_S3.equals(concreteType);
	}
}
