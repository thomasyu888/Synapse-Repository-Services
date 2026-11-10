package org.sagebionetworks.repo.manager.storagelocation.processors;

import java.util.Optional;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.aws.SynapseS3Client;
import org.sagebionetworks.repo.manager.storagelocation.BucketOwnerVerifier;
import org.sagebionetworks.repo.manager.storagelocation.StorageLocationProcessor;
import org.sagebionetworks.repo.manager.storagelocation.r2.CloudflareTokenClient;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2Bucket;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2BucketResolver;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalR2StorageLocationSetting;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;
import org.sagebionetworks.util.Clock;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.stereotype.Service;

import com.amazonaws.SdkClientException;
import com.amazonaws.services.s3.model.ListObjectsV2Request;

/**
 * Links a Cloudflare R2 bucket to Synapse: adds it to Synapse's R2 token, waits until Synapse can reach it, and
 * checks its owner.txt. A bucket that fails is taken off the token again.
 */
@Service
public class ExternalR2StorageLocationProcessor implements StorageLocationProcessor<ExternalR2StorageLocationSetting> {

	// Cloudflare takes a while to apply a change to a token; in tests it was under two minutes.
	static final long ACCESS_WAIT_MS = 120_000;
	static final long ACCESS_RETRY_MS = 5_000;

	private static final Logger LOG = LogManager.getLogger(ExternalR2StorageLocationProcessor.class);

	private final StackConfiguration config;
	private final R2BucketResolver bucketResolver;
	private final CloudflareTokenClient tokenClient;
	private final SynapseS3Client s3Client;
	private final BucketOwnerVerifier bucketOwnerVerifier;
	private final Clock clock;

	public ExternalR2StorageLocationProcessor(StackConfiguration config, R2BucketResolver bucketResolver, CloudflareTokenClient tokenClient,
			SynapseS3Client s3Client, BucketOwnerVerifier bucketOwnerVerifier, Clock clock) {
		this.config = config;
		this.bucketResolver = bucketResolver;
		this.tokenClient = tokenClient;
		this.s3Client = s3Client;
		this.bucketOwnerVerifier = bucketOwnerVerifier;
		this.clock = clock;
	}

	@Override
	public boolean supports(Class<? extends StorageLocationSetting> storageLocationClass) {
		return ExternalR2StorageLocationSetting.class.isAssignableFrom(storageLocationClass);
	}

	@Override
	public void beforeCreate(UserInfo userInfo, ExternalR2StorageLocationSetting storageLocation) {
		ValidateArgument.requirement(config.getR2Enabled(), "Cloudflare R2 storage locations are not enabled on this stack.");
		ValidateArgument.required(storageLocation.getBucket(), "The bucket");

		R2Bucket bucket = R2Bucket.fromEndpoint(storageLocation.getEndpointUrl(), storageLocation.getBucket());

		storageLocation.setEndpointUrl(bucket.endpointUrl());
		// Files in R2 are S3 file handles, uploaded with Synapse's S3 multipart upload.
		storageLocation.setUploadType(UploadType.S3);

		boolean added = linkBucket(bucket);
		try {
			waitForAccess(bucket);
			bucketOwnerVerifier.verifyBucketOwnership(userInfo, storageLocation);
		} catch (RuntimeException e) {
			if (added) {
				unlinkBucket(bucket);
			}
			throw e;
		}
	}

	/**
	 * @return Whether the bucket was added to Synapse's R2 token, rather than already on it
	 */
	boolean linkBucket(R2Bucket bucket) {
		// Every S3 call for a linked name goes to R2, so the name must not belong to a bucket in AWS. Ask AWS
		// directly: the Synapse S3 client would itself route a linked name to R2.
		ValidateArgument.requirement(!s3Client.getUSStandardAmazonClient().doesBucketExistV2(bucket.name()), "An S3 bucket named '"
				+ bucket.name() + "' exists in AWS. Synapse tells buckets apart by name: use an R2 bucket with another name.");

		bucketResolver.refresh();

		Optional<R2Bucket> linked = bucketResolver.getLinkedBucket(bucket.name());
		if (linked.isPresent()) {
			ValidateArgument.requirement(linked.get().equals(bucket), "An R2 bucket named '" + bucket.name()
					+ "' in another Cloudflare account is already linked to Synapse. Synapse tells buckets apart by name: use a bucket with another name.");
			return false;
		}

		tokenClient.addBucket(bucket);
		bucketResolver.refresh();
		return true;
	}

	void waitForAccess(R2Bucket bucket) {
		ListObjectsV2Request request = new ListObjectsV2Request().withBucketName(bucket.name()).withMaxKeys(1);
		long deadline = clock.currentTimeMillis() + ACCESS_WAIT_MS;
		while (true) {
			try {
				bucketResolver.getClient(bucket).listObjectsV2(request);
				return;
			} catch (SdkClientException e) {
				if (clock.currentTimeMillis() >= deadline) {
					throw new IllegalArgumentException("Synapse cannot reach the R2 bucket '" + bucket.name() + "' in the Cloudflare account "
							+ bucket.accountId() + ". Invite " + config.getR2ServiceUserEmail()
							+ " to that account as a member, with the role Cloudflare R2 Admin (or Cloudflare R2 Read to only download),"
							+ " check that the bucket exists, and try again.", e);
				}
				clock.sleepNoInterrupt(ACCESS_RETRY_MS);
			}
		}
	}

	private void unlinkBucket(R2Bucket bucket) {
		try {
			tokenClient.removeBucket(bucket);
			bucketResolver.refresh();
		} catch (RuntimeException e) {
			LOG.error("Could not remove the R2 bucket '{}' of account {} from Synapse's R2 token", bucket.name(), bucket.accountId(), e);
		}
	}

}
