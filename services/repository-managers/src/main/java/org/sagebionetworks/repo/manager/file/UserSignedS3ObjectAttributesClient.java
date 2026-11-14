package org.sagebionetworks.repo.manager.file;

import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectAttributesRequest;
import software.amazon.awssdk.services.s3.model.GetObjectAttributesResponse;
import software.amazon.awssdk.services.s3.model.ObjectAttributes;

/**
 * The only S3 access Synapse has to the bucket of a {@link UserSignedS3StorageLocationSetting}: the bucket policy
 * allows the backend s3:GetObjectAttributes and nothing else, so this client exposes that single call and never
 * reads, writes, presigns or deletes an object.
 */
@Service
public class UserSignedS3ObjectAttributesClient {

	private final S3Client s3Client;

	@Autowired
	public UserSignedS3ObjectAttributesClient(AwsCredentialsProvider credentialProvider) {
		// Path-style requests, as the SDK v1 SynapseS3Client makes, so S3-compatible endpoints work too.
		this(S3Client.builder().credentialsProvider(credentialProvider).region(Region.US_EAST_1)
				.forcePathStyle(true).crossRegionAccessEnabled(true).build());
	}

	UserSignedS3ObjectAttributesClient(S3Client s3Client) {
		this.s3Client = s3Client;
	}

	/**
	 * @return The size in bytes of the object at the given bucket and key, as S3 GetObjectAttributes reports it
	 * @throws software.amazon.awssdk.core.exception.SdkException If the object does not exist or cannot be inspected
	 */
	public Long getObjectSize(String bucket, String key) {
		GetObjectAttributesResponse response = s3Client.getObjectAttributes(GetObjectAttributesRequest.builder()
				.bucket(bucket).key(key).objectAttributes(ObjectAttributes.OBJECT_SIZE).build());
		return response.objectSize();
	}

}
