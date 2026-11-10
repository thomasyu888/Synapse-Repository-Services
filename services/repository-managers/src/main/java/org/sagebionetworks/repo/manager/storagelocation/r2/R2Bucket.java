package org.sagebionetworks.repo.manager.storagelocation.r2;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Cloudflare R2 bucket: the account that holds it, its jurisdiction and its name. A bucket is named the same way
 * in an S3 API endpoint ({@link #endpointUrl()}) and in the resources of a Cloudflare API token
 * ({@link #tokenResource()}).
 *
 * @param accountId    The Cloudflare account ID, 32 lowercase hexadecimal characters
 * @param jurisdiction The bucket's jurisdiction, such as "eu", or {@link #DEFAULT_JURISDICTION}
 * @param name         The bucket's name
 */
public record R2Bucket(String accountId, String jurisdiction, String name) {

	public static final String DEFAULT_JURISDICTION = "default";

	private static final Pattern ENDPOINT = Pattern.compile("^https://([0-9a-f]{32})(?:\\.([a-z0-9-]+))?\\.r2\\.cloudflarestorage\\.com/?$");

	private static final String TOKEN_RESOURCE_PREFIX = "com.cloudflare.edge.r2.bucket.";

	// Neither a jurisdiction nor a bucket name can contain an underscore.
	private static final Pattern TOKEN_RESOURCE = Pattern.compile("^" + Pattern.quote(TOKEN_RESOURCE_PREFIX) + "([0-9a-f]{32})_([a-z0-9-]+)_([a-z0-9-]+)$");

	/**
	 * @param endpointUrl The S3 API endpoint of the account: https://{accountId}.r2.cloudflarestorage.com, or
	 *                    https://{accountId}.{jurisdiction}.r2.cloudflarestorage.com
	 * @param bucketName  The bucket's name
	 * @throws IllegalArgumentException If the endpoint is not an R2 S3 API endpoint
	 */
	public static R2Bucket fromEndpoint(String endpointUrl, String bucketName) {
		Matcher matcher = endpointUrl == null ? null : ENDPOINT.matcher(endpointUrl.trim().toLowerCase());
		// Only R2's own hosts are accepted, so that nobody can make Synapse send signed requests to a host of their choosing.
		if (matcher == null || !matcher.matches()) {
			throw new IllegalArgumentException("The endpointUrl must be the S3 API endpoint of a Cloudflare account, "
					+ "https://<account ID>.r2.cloudflarestorage.com (with the jurisdiction for a bucket that has one, "
					+ "such as https://<account ID>.eu.r2.cloudflarestorage.com), but was: " + endpointUrl);
		}
		String jurisdiction = matcher.group(2) == null ? DEFAULT_JURISDICTION : matcher.group(2);
		return new R2Bucket(matcher.group(1), jurisdiction, bucketName);
	}

	/**
	 * @param resource A resource of a Cloudflare API token policy
	 * @return The bucket the resource names, or empty for a resource that is not an R2 bucket
	 */
	public static Optional<R2Bucket> fromTokenResource(String resource) {
		Matcher matcher = TOKEN_RESOURCE.matcher(resource);
		if (!matcher.matches()) {
			return Optional.empty();
		}
		return Optional.of(new R2Bucket(matcher.group(1), matcher.group(2), matcher.group(3)));
	}

	/**
	 * @return Whether the resource of a Cloudflare API token policy is an R2 bucket
	 */
	public static boolean isTokenResource(String resource) {
		return resource.startsWith(TOKEN_RESOURCE_PREFIX);
	}

	/**
	 * @return The bucket as a resource of a Cloudflare API token policy
	 */
	public String tokenResource() {
		return TOKEN_RESOURCE_PREFIX + accountId + "_" + jurisdiction + "_" + name;
	}

	/**
	 * @return The S3 API endpoint of the account and jurisdiction that hold the bucket
	 */
	public String endpointUrl() {
		String host = DEFAULT_JURISDICTION.equals(jurisdiction) ? accountId : accountId + "." + jurisdiction;
		return "https://" + host + ".r2.cloudflarestorage.com";
	}

}
