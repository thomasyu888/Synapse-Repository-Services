package org.sagebionetworks.aws;

import com.amazonaws.services.s3.AmazonS3;

/**
 * Finds the client for buckets that are served by an S3-compatible store other than AWS, such as Cloudflare R2
 * buckets linked to Synapse. {@link SynapseS3Client} asks it before looking up a bucket's AWS region.
 */
@FunctionalInterface
public interface S3CompatibleBucketResolver {

	/**
	 * @param bucketName The name of a bucket
	 * @return The client for the bucket, or null when the bucket is in AWS
	 */
	AmazonS3 getClientForBucket(String bucketName);

}
