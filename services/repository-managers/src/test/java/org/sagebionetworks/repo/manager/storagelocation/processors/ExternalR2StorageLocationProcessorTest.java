package org.sagebionetworks.repo.manager.storagelocation.processors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.StackConfiguration;
import org.sagebionetworks.aws.SynapseS3Client;
import org.sagebionetworks.repo.manager.storagelocation.BucketOwnerVerifier;
import org.sagebionetworks.repo.manager.storagelocation.r2.CloudflareTokenClient;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2Bucket;
import org.sagebionetworks.repo.manager.storagelocation.r2.R2BucketResolver;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.file.UploadType;
import org.sagebionetworks.repo.model.project.ExternalR2StorageLocationSetting;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.util.Clock;

import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.AmazonS3Exception;
import com.amazonaws.services.s3.model.ListObjectsV2Request;
import com.amazonaws.services.s3.model.ListObjectsV2Result;

@ExtendWith(MockitoExtension.class)
public class ExternalR2StorageLocationProcessorTest {

	private static final String ACCOUNT_A = "5a6355dcb8183786875f70f54da17015";
	private static final String ACCOUNT_B = "c6f0385635f2d7cd6dbab33653562fee";
	private static final String BUCKET_NAME = "svc-test-b";
	private static final R2Bucket BUCKET = new R2Bucket(ACCOUNT_A, "default", BUCKET_NAME);
	private static final String SERVICE_USER = "synapse-svc@sagebase.org";

	@Mock
	private StackConfiguration mockConfig;

	@Mock
	private R2BucketResolver mockResolver;

	@Mock
	private CloudflareTokenClient mockTokenClient;

	@Mock
	private SynapseS3Client mockS3Client;

	@Mock
	private BucketOwnerVerifier mockOwnerVerifier;

	@Mock
	private Clock mockClock;

	@Mock
	private AmazonS3 mockAwsClient;

	@Mock
	private AmazonS3 mockR2Client;

	@Mock
	private UserInfo mockUser;

	@InjectMocks
	private ExternalR2StorageLocationProcessor processor;

	private ExternalR2StorageLocationSetting storageLocation;

	@BeforeEach
	public void before() {
		storageLocation = new ExternalR2StorageLocationSetting()
				.setEndpointUrl("https://" + ACCOUNT_A + ".r2.cloudflarestorage.com/")
				.setBucket(BUCKET_NAME);
	}

	@Test
	public void testSupports() {
		assertTrue(processor.supports(ExternalR2StorageLocationSetting.class));
	}

	@Test
	public void testSupportsWithOtherType() {
		assertFalse(processor.supports(ExternalS3StorageLocationSetting.class));
	}

	@Test
	public void testBeforeCreateWithNewBucket() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.empty());
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(new ListObjectsV2Result());

		// call under test
		processor.beforeCreate(mockUser, storageLocation);

		assertEquals("https://" + ACCOUNT_A + ".r2.cloudflarestorage.com", storageLocation.getEndpointUrl());
		assertEquals(UploadType.S3, storageLocation.getUploadType());
		InOrder inOrder = inOrder(mockAwsClient, mockResolver, mockTokenClient, mockR2Client, mockOwnerVerifier);
		inOrder.verify(mockAwsClient).doesBucketExistV2(BUCKET_NAME);
		inOrder.verify(mockResolver).refresh();
		inOrder.verify(mockTokenClient).addBucket(BUCKET);
		inOrder.verify(mockResolver).refresh();
		inOrder.verify(mockR2Client).listObjectsV2(any(ListObjectsV2Request.class));
		inOrder.verify(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);
	}

	@Test
	public void testBeforeCreateWithBucketAlreadyLinked() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.of(BUCKET));
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(new ListObjectsV2Result());

		// call under test
		processor.beforeCreate(mockUser, storageLocation);

		verify(mockTokenClient, never()).addBucket(any());
		verify(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);
	}

	@Test
	public void testBeforeCreateWithBucketAlreadyLinkedAndOwnerCheckFailure() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.of(BUCKET));
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(new ListObjectsV2Result());
		IllegalArgumentException ownerFailure = new IllegalArgumentException("No user identifier found under key owner.txt");
		doThrow(ownerFailure).when(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);

		IllegalArgumentException result = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		});

		assertSame(ownerFailure, result);
		// Another storage location may use the bucket: it stays on the token.
		verify(mockTokenClient, never()).removeBucket(any());
	}

	@Test
	public void testBeforeCreateWithNewBucketAndOwnerCheckFailure() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.empty());
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(new ListObjectsV2Result());
		IllegalArgumentException ownerFailure = new IllegalArgumentException("No user identifier found under key owner.txt");
		doThrow(ownerFailure).when(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);

		IllegalArgumentException result = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		});

		assertSame(ownerFailure, result);
		verify(mockTokenClient).removeBucket(BUCKET);
		verify(mockResolver, times(3)).refresh();
	}

	@Test
	public void testBeforeCreateWithNewBucketAndRemoveFailure() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.empty());
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(new ListObjectsV2Result());
		IllegalArgumentException ownerFailure = new IllegalArgumentException("No user identifier found under key owner.txt");
		doThrow(ownerFailure).when(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);
		doThrow(new IllegalStateException("Cloudflare is down")).when(mockTokenClient).removeBucket(BUCKET);

		IllegalArgumentException result = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		});

		assertSame(ownerFailure, result);
	}

	@Test
	public void testBeforeCreateWaitsForAccess() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.empty());
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockClock.currentTimeMillis()).thenReturn(0L, 1_000L);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class)))
				.thenThrow(new AmazonS3Exception("Access Denied"))
				.thenReturn(new ListObjectsV2Result());

		// call under test
		processor.beforeCreate(mockUser, storageLocation);

		verify(mockClock).sleepNoInterrupt(ExternalR2StorageLocationProcessor.ACCESS_RETRY_MS);
		verify(mockR2Client, times(2)).listObjectsV2(any(ListObjectsV2Request.class));
		verify(mockOwnerVerifier).verifyBucketOwnership(mockUser, storageLocation);
		verify(mockTokenClient, never()).removeBucket(any());
	}

	@Test
	public void testBeforeCreateWithNoAccess() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockConfig.getR2ServiceUserEmail()).thenReturn(SERVICE_USER);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.empty());
		when(mockResolver.getClient(BUCKET)).thenReturn(mockR2Client);
		when(mockClock.currentTimeMillis()).thenReturn(0L, ExternalR2StorageLocationProcessor.ACCESS_WAIT_MS);
		when(mockR2Client.listObjectsV2(any(ListObjectsV2Request.class))).thenThrow(new AmazonS3Exception("Access Denied"));

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		}).getMessage();

		assertEquals("Synapse cannot reach the R2 bucket 'svc-test-b' in the Cloudflare account " + ACCOUNT_A + ". Invite " + SERVICE_USER
				+ " to that account as a member, with the role Cloudflare R2 Admin (or Cloudflare R2 Read to only download),"
				+ " check that the bucket exists, and try again.", message);
		verify(mockTokenClient).removeBucket(BUCKET);
		verify(mockOwnerVerifier, never()).verifyBucketOwnership(any(), any());
	}

	@Test
	public void testBeforeCreateWithNameLinkedFromOtherAccount() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(false);
		when(mockResolver.getLinkedBucket(BUCKET_NAME)).thenReturn(Optional.of(new R2Bucket(ACCOUNT_B, "us", BUCKET_NAME)));

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		}).getMessage();

		assertEquals("An R2 bucket named 'svc-test-b' in another Cloudflare account is already linked to Synapse."
				+ " Synapse tells buckets apart by name: use a bucket with another name.", message);
		verifyNoInteractions(mockTokenClient, mockOwnerVerifier);
	}

	@Test
	public void testBeforeCreateWithNameOfAwsBucket() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		when(mockS3Client.getUSStandardAmazonClient()).thenReturn(mockAwsClient);
		when(mockAwsClient.doesBucketExistV2(BUCKET_NAME)).thenReturn(true);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		}).getMessage();

		assertEquals("An S3 bucket named 'svc-test-b' exists in AWS. Synapse tells buckets apart by name: use an R2 bucket with another name.", message);
		verifyNoInteractions(mockResolver, mockTokenClient, mockOwnerVerifier);
	}

	@Test
	public void testBeforeCreateWithOtherEndpoint() {
		when(mockConfig.getR2Enabled()).thenReturn(true);
		storageLocation.setEndpointUrl("https://s3.amazonaws.com");

		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		});

		verifyNoInteractions(mockS3Client, mockResolver, mockTokenClient, mockOwnerVerifier);
	}

	@Test
	public void testBeforeCreateWithR2Disabled() {
		when(mockConfig.getR2Enabled()).thenReturn(false);

		String message = assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			processor.beforeCreate(mockUser, storageLocation);
		}).getMessage();

		assertEquals("Cloudflare R2 storage locations are not enabled on this stack.", message);
		verifyNoInteractions(mockS3Client, mockResolver, mockTokenClient, mockOwnerVerifier);
	}

}
