package org.sagebionetworks.identity.cli.migration;

import java.util.Map;
import java.util.Optional;

/**
 * The S3 calls of the migration, all as the migration principal ({@link S3ObjectStore}). An interface so the steps
 * are unit-tested without S3.
 */
public interface ObjectStore {

	/**
	 * @param eTag                 without quotes
	 * @param serverSideEncryption {@code aws:kms}, {@code AES256} or null
	 * @param checksumSha256       S3's full-object or composite SHA-256 checksum, when the object has one
	 */
	record ObjectInfo(long size, String eTag, String serverSideEncryption, String kmsKeyId, String checksumSha256) {
	}

	/**
	 * A server-side copy into a project's bucket, SSE-KMS with the project's key and encryption context, carrying the
	 * given tags instead of the source's.
	 */
	record CopyRequest(String sourceBucket, String sourceKey, long size, String targetBucket, String targetKey,
			String kmsKeyArn, String projectId, Map<String, String> tags) {
	}

	/** @return the object's metadata, or empty when there is no such object */
	Optional<ObjectInfo> head(String bucket, String key);

	/** @return the copy's ETag */
	String copy(CopyRequest request);

	Map<String, String> getTags(String bucket, String key);

	/** Replaces the object's whole tag set. */
	void putTags(String bucket, String key, Map<String, String> tags);

	/** Reads the object through and returns the hex MD5 of its bytes. */
	String md5Hex(String bucket, String key);

	/** The migration session's ARN, for the audit log. */
	String callerArn();
}
