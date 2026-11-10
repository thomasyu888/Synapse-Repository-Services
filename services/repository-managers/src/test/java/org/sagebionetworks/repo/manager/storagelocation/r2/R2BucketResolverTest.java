package org.sagebionetworks.repo.manager.storagelocation.r2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.aws.SynapseS3Client;
import org.sagebionetworks.util.Clock;

import com.amazonaws.services.s3.AmazonS3;

@ExtendWith(MockitoExtension.class)
public class R2BucketResolverTest {

	private static final String ACCOUNT_A = "5a6355dcb8183786875f70f54da17015";
	private static final String ACCOUNT_B = "c6f0385635f2d7cd6dbab33653562fee";

	private static final R2Bucket SAGE_BUCKET = new R2Bucket(ACCOUNT_B, "us", "tyu-test");
	private static final R2Bucket LAB_BUCKET = new R2Bucket(ACCOUNT_A, "default", "svc-test-b");

	@Mock
	private SynapseS3Client mockS3Client;

	@Mock
	private StackConfiguration mockConfig;

	@Mock
	private CloudflareTokenClient mockTokenClient;

	@Mock
	private Clock mockClock;

	@Mock
	private AmazonS3 mockR2Client;

	private R2BucketResolver resolver;

	@BeforeEach
	public void before() {
		resolver = new R2BucketResolver(mockS3Client, mockConfig, mockTokenClient, mockClock);
	}

	@Test
	public void testConstructorRegistersWithS3Client() {
		verify(mockS3Client).setS3CompatibleBucketResolver(resolver);
	}

	@Test
	public void testGetLinkedBucketWithR2Disabled() {
		when(mockConfig.getR2Enabled()).thenReturn(false);

		// call under test
		Optional<R2Bucket> result = resolver.getLinkedBucket(SAGE_BUCKET.name());

		assertEquals(Optional.empty(), result);
		verifyNoInteractions(mockTokenClient);
	}

	@Test
	public void testGetLinkedBucketReadsTokenOncePerInterval() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		// The first call refreshes at 1000; the second is just inside the interval.
		when(mockClock.currentTimeMillis()).thenReturn(1_000L, 1_000L + R2BucketResolver.REFRESH_INTERVAL_MS - 1);
		when(mockTokenClient.getBuckets()).thenReturn(Set.of(SAGE_BUCKET, LAB_BUCKET));

		// call under test
		assertEquals(Optional.of(SAGE_BUCKET), resolver.getLinkedBucket(SAGE_BUCKET.name()));
		assertEquals(Optional.of(LAB_BUCKET), resolver.getLinkedBucket(LAB_BUCKET.name()));

		verify(mockTokenClient, times(1)).getBuckets();
	}

	@Test
	public void testGetLinkedBucketReadsTokenAgainAfterInterval() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		long later = 1_000L + R2BucketResolver.REFRESH_INTERVAL_MS;
		when(mockClock.currentTimeMillis()).thenReturn(1_000L, later);
		when(mockTokenClient.getBuckets()).thenReturn(Set.of(SAGE_BUCKET), Set.of(SAGE_BUCKET, LAB_BUCKET));

		assertEquals(Optional.empty(), resolver.getLinkedBucket(LAB_BUCKET.name()));

		// call under test
		Optional<R2Bucket> result = resolver.getLinkedBucket(LAB_BUCKET.name());

		assertEquals(Optional.of(LAB_BUCKET), result);
		verify(mockTokenClient, times(2)).getBuckets();
	}

	@Test
	public void testGetLinkedBucketWithCloudflareFailureKeepsKnownBuckets() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		long later = 1_000L + R2BucketResolver.REFRESH_INTERVAL_MS;
		when(mockClock.currentTimeMillis()).thenReturn(1_000L, later);
		when(mockTokenClient.getBuckets()).thenReturn(Set.of(SAGE_BUCKET)).thenThrow(new IllegalStateException("Cloudflare is down"));

		assertEquals(Optional.of(SAGE_BUCKET), resolver.getLinkedBucket(SAGE_BUCKET.name()));

		// call under test
		Optional<R2Bucket> result = resolver.getLinkedBucket(SAGE_BUCKET.name());

		assertEquals(Optional.of(SAGE_BUCKET), result);
	}

	@Test
	public void testRefreshWithCloudflareFailure() {
		when(mockClock.currentTimeMillis()).thenReturn(1_000L);
		when(mockTokenClient.getBuckets()).thenThrow(new IllegalStateException("Cloudflare is down"));

		assertThrows(IllegalStateException.class, () -> {
			// call under test
			resolver.refresh();
		});
	}

	@Test
	public void testGetClientForBucketWithLinkedBucket() {
		R2BucketResolver spyResolver = spy(resolver);
		doReturn(Optional.of(SAGE_BUCKET)).when(spyResolver).getLinkedBucket(SAGE_BUCKET.name());
		doReturn(mockR2Client).when(spyResolver).createClient(SAGE_BUCKET.endpointUrl());

		// call under test
		AmazonS3 result = spyResolver.getClientForBucket(SAGE_BUCKET.name());

		assertSame(mockR2Client, result);
	}

	@Test
	public void testGetClientForBucketWithOtherBucket() {
		R2BucketResolver spyResolver = spy(resolver);
		doReturn(Optional.empty()).when(spyResolver).getLinkedBucket("aws-bucket");

		// call under test
		AmazonS3 result = spyResolver.getClientForBucket("aws-bucket");

		assertNull(result);
	}

	@Test
	public void testGetClientIsSharedByBucketsOfOneEndpoint() {
		when(mockConfig.getR2AccessKeyId()).thenReturn("access-key-id");
		when(mockConfig.getR2SecretAccessKey()).thenReturn("secret-access-key");
		R2Bucket otherSageBucket = new R2Bucket(ACCOUNT_B, "us", "other");

		// call under test
		AmazonS3 sage = resolver.getClient(SAGE_BUCKET);
		AmazonS3 otherSage = resolver.getClient(otherSageBucket);
		AmazonS3 lab = resolver.getClient(LAB_BUCKET);

		assertNotNull(sage);
		assertSame(sage, otherSage);
		assertNotSame(sage, lab);
	}

	@Test
	public void testIndexByName() {
		// call under test
		Map<String, R2Bucket> result = R2BucketResolver.indexByName(Set.of(SAGE_BUCKET, LAB_BUCKET));

		assertEquals(Map.of(SAGE_BUCKET.name(), SAGE_BUCKET, LAB_BUCKET.name(), LAB_BUCKET), result);
	}

	@Test
	public void testIndexByNameWithNameInTwoAccounts() {
		R2Bucket sameNameInLab = new R2Bucket(ACCOUNT_A, "default", SAGE_BUCKET.name());

		// call under test
		Map<String, R2Bucket> result = R2BucketResolver.indexByName(Set.of(SAGE_BUCKET, sameNameInLab, LAB_BUCKET));

		assertEquals(Map.of(LAB_BUCKET.name(), LAB_BUCKET), result);
	}

}
