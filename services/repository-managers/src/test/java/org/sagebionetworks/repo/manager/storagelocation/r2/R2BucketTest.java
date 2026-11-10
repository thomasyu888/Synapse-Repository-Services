package org.sagebionetworks.repo.manager.storagelocation.r2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

public class R2BucketTest {

	private static final String ACCOUNT = "c6f0385635f2d7cd6dbab33653562fee";

	@Test
	public void testFromEndpointWithDefaultJurisdiction() {
		// call under test
		R2Bucket result = R2Bucket.fromEndpoint("https://" + ACCOUNT + ".r2.cloudflarestorage.com", "tyu-test");

		assertEquals(new R2Bucket(ACCOUNT, R2Bucket.DEFAULT_JURISDICTION, "tyu-test"), result);
	}

	@Test
	public void testFromEndpointWithJurisdiction() {
		// call under test
		R2Bucket result = R2Bucket.fromEndpoint("https://" + ACCOUNT + ".us.r2.cloudflarestorage.com", "tyu-test");

		assertEquals(new R2Bucket(ACCOUNT, "us", "tyu-test"), result);
	}

	@Test
	public void testFromEndpointWithTrailingSlashSpacesAndUpperCase() {
		// call under test
		R2Bucket result = R2Bucket.fromEndpoint(" https://" + ACCOUNT.toUpperCase() + ".EU.r2.cloudflarestorage.com/ ", "b");

		assertEquals(new R2Bucket(ACCOUNT, "eu", "b"), result);
	}

	@Test
	public void testFromEndpointWithOtherHost() {
		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			R2Bucket.fromEndpoint("https://" + ACCOUNT + ".r2.cloudflarestorage.com.evil.org", "b");
		}).getMessage();

		assertTrue(message.startsWith("The endpointUrl must be the S3 API endpoint of a Cloudflare account"));
	}

	@Test
	public void testFromEndpointWithHttp() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			R2Bucket.fromEndpoint("http://" + ACCOUNT + ".r2.cloudflarestorage.com", "b");
		});
	}

	@Test
	public void testFromEndpointWithPath() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			R2Bucket.fromEndpoint("https://" + ACCOUNT + ".r2.cloudflarestorage.com/b", "b");
		});
	}

	@Test
	public void testFromEndpointWithShortAccountId() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			R2Bucket.fromEndpoint("https://c6f0.r2.cloudflarestorage.com", "b");
		});
	}

	@Test
	public void testFromEndpointWithNull() {
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			R2Bucket.fromEndpoint(null, "b");
		});
	}

	@Test
	public void testEndpointUrlWithDefaultJurisdiction() {
		// call under test
		assertEquals("https://" + ACCOUNT + ".r2.cloudflarestorage.com", new R2Bucket(ACCOUNT, "default", "b").endpointUrl());
	}

	@Test
	public void testEndpointUrlWithJurisdiction() {
		// call under test
		assertEquals("https://" + ACCOUNT + ".us.r2.cloudflarestorage.com", new R2Bucket(ACCOUNT, "us", "b").endpointUrl());
	}

	@Test
	public void testTokenResource() {
		// call under test
		assertEquals("com.cloudflare.edge.r2.bucket." + ACCOUNT + "_us_tyu-test", new R2Bucket(ACCOUNT, "us", "tyu-test").tokenResource());
	}

	@Test
	public void testFromTokenResourceRoundTrip() {
		R2Bucket bucket = new R2Bucket(ACCOUNT, "default", "svc-test-b");

		// call under test
		assertEquals(Optional.of(bucket), R2Bucket.fromTokenResource(bucket.tokenResource()));
	}

	@Test
	public void testFromTokenResourceWithOtherResource() {
		// call under test
		assertEquals(Optional.empty(), R2Bucket.fromTokenResource("com.cloudflare.api.account." + ACCOUNT));
	}

	@Test
	public void testIsTokenResource() {
		assertTrue(R2Bucket.isTokenResource("com.cloudflare.edge.r2.bucket." + ACCOUNT + "_default_b"));
		assertFalse(R2Bucket.isTokenResource("com.cloudflare.api.account." + ACCOUNT));
	}

}
