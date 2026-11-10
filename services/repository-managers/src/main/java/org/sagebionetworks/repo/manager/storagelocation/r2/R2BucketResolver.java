package org.sagebionetworks.repo.manager.storagelocation.r2;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.aws.S3CompatibleBucketResolver;
import org.sagebionetworks.aws.SynapseS3Client;
import org.sagebionetworks.util.Clock;
import org.springframework.stereotype.Service;

import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder.EndpointConfiguration;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3ClientBuilder;

/**
 * Knows the Cloudflare R2 buckets linked to Synapse, and gives {@link SynapseS3Client} their clients, so that every
 * S3 call for one of them goes to R2. The buckets are the resources of Synapse's R2 token, re-read from Cloudflare
 * at most once per {@link #REFRESH_INTERVAL_MS}: what Synapse routes to R2 is exactly what its token can reach.
 */
@Service
public class R2BucketResolver implements S3CompatibleBucketResolver {

	// Cloudflare limits API calls per user, and every web app of every instance reads the token as Synapse's one
	// Cloudflare user. Linking a bucket re-reads it at once in the instance that linked it.
	static final long REFRESH_INTERVAL_MS = 5 * 60_000;

	// R2 has one region; AWS SDKs sign for it as "auto".
	static final String R2_SIGNING_REGION = "auto";

	private static final Logger LOG = LogManager.getLogger(R2BucketResolver.class);

	private final StackConfiguration config;
	private final CloudflareTokenClient tokenClient;
	private final Clock clock;

	private final Map<String, AmazonS3> clientsByEndpoint = new ConcurrentHashMap<>();
	private final AtomicBoolean refreshing = new AtomicBoolean(false);

	private volatile Map<String, R2Bucket> bucketsByName = Map.of();
	private volatile Long refreshedOn;

	public R2BucketResolver(SynapseS3Client s3Client, StackConfiguration config, CloudflareTokenClient tokenClient, Clock clock) {
		this.config = config;
		this.tokenClient = tokenClient;
		this.clock = clock;
		s3Client.setS3CompatibleBucketResolver(this);
	}

	@Override
	public AmazonS3 getClientForBucket(String bucketName) {
		return getLinkedBucket(bucketName).map(this::getClient).orElse(null);
	}

	/**
	 * @return The R2 bucket of that name linked to Synapse, or empty when R2 is off or no such bucket is linked
	 */
	public Optional<R2Bucket> getLinkedBucket(String bucketName) {
		if (!config.getR2Enabled()) {
			return Optional.empty();
		}
		if (isStale()) {
			refreshIfStale();
		}
		return Optional.ofNullable(bucketsByName.get(bucketName));
	}

	/**
	 * Re-reads the linked buckets from Cloudflare now.
	 *
	 * @throws IllegalStateException If Cloudflare's API cannot be read; the buckets known before are kept
	 */
	public synchronized void refresh() {
		refreshedOn = clock.currentTimeMillis();
		bucketsByName = indexByName(tokenClient.getBuckets());
	}

	/**
	 * @return The client for the account and jurisdiction that hold the bucket, signing with Synapse's R2 token
	 */
	public AmazonS3 getClient(R2Bucket bucket) {
		return clientsByEndpoint.computeIfAbsent(bucket.endpointUrl(), this::createClient);
	}

	AmazonS3 createClient(String endpointUrl) {
		BasicAWSCredentials credentials = new BasicAWSCredentials(config.getR2AccessKeyId(), config.getR2SecretAccessKey());
		return AmazonS3ClientBuilder.standard()
				.withEndpointConfiguration(new EndpointConfiguration(endpointUrl, R2_SIGNING_REGION))
				.withCredentials(new AWSStaticCredentialsProvider(credentials))
				.withPathStyleAccessEnabled(true)
				// R2 takes unsigned payloads over HTTPS rather than the SDK's aws-chunked encoding.
				.withChunkedEncodingDisabled(true)
				.build();
	}

	private boolean isStale() {
		Long last = refreshedOn;
		return last == null || clock.currentTimeMillis() - last >= REFRESH_INTERVAL_MS;
	}

	private void refreshIfStale() {
		// One caller refreshes; every other S3 call, for AWS buckets too, goes on with the buckets known so far
		// rather than wait on Cloudflare.
		if (!refreshing.compareAndSet(false, true)) {
			return;
		}
		try {
			if (isStale()) {
				refresh();
			}
		} catch (RuntimeException e) {
			// The next call after the interval tries again.
			LOG.error("Could not read the R2 buckets linked to Synapse from Cloudflare", e);
		} finally {
			refreshing.set(false);
		}
	}

	/**
	 * Synapse tells buckets apart by name only. A name linked from more than one Cloudflare account is left out, so
	 * that it is never routed to the wrong bucket; linking refuses a second one in the first place.
	 */
	static Map<String, R2Bucket> indexByName(Set<R2Bucket> buckets) {
		Map<String, R2Bucket> byName = new HashMap<>();
		Set<String> ambiguous = new HashSet<>();
		for (R2Bucket bucket : buckets) {
			if (byName.putIfAbsent(bucket.name(), bucket) != null) {
				ambiguous.add(bucket.name());
			}
		}
		for (String name : ambiguous) {
			LOG.error("The R2 bucket name '{}' is linked from more than one Cloudflare account: no S3 call goes to either", name);
			byName.remove(name);
		}
		return Map.copyOf(byName);
	}

}
