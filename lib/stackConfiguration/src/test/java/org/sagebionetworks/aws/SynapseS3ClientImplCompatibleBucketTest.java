package org.sagebionetworks.aws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.Collections;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.model.CannedAccessControlList;
import com.amazonaws.services.s3.model.CopyPartRequest;
import com.amazonaws.services.s3.model.CopyPartResult;
import com.amazonaws.services.s3.model.HeadBucketRequest;
import com.amazonaws.services.s3.model.HeadBucketResult;
import com.amazonaws.services.s3.model.InitiateMultipartUploadRequest;
import com.amazonaws.services.s3.model.InitiateMultipartUploadResult;
import com.amazonaws.services.s3.model.ObjectMetadata;
import com.amazonaws.services.s3.model.PutObjectRequest;
import com.amazonaws.services.s3.model.PutObjectResult;
import com.amazonaws.services.s3.model.Region;

@ExtendWith(MockitoExtension.class)
public class SynapseS3ClientImplCompatibleBucketTest {

	private static final String R2_BUCKET = "r2-bucket";
	private static final String AWS_BUCKET = "aws-bucket";

	@Mock
	private AmazonS3 mockAwsClient;

	@Mock
	private AmazonS3 mockR2Client;

	private SynapseS3ClientImpl client;

	@BeforeEach
	public void before() {
		client = new SynapseS3ClientImpl(Collections.singletonMap(Region.US_Standard, mockAwsClient));
		client.setS3CompatibleBucketResolver(bucketName -> R2_BUCKET.equals(bucketName) ? mockR2Client : null);
	}

	@Test
	public void testGetS3ClientForBucketWithCompatibleBucket() {
		// call under test
		AmazonS3 result = client.getS3ClientForBucket(R2_BUCKET);

		assertSame(mockR2Client, result);
		verifyNoInteractions(mockAwsClient);
	}

	@Test
	public void testGetS3ClientForBucketWithAwsBucket() {
		when(mockAwsClient.headBucket(any(HeadBucketRequest.class))).thenReturn(new HeadBucketResult());

		// call under test
		AmazonS3 result = client.getS3ClientForBucket(AWS_BUCKET);

		assertSame(mockAwsClient, result);
	}

	@Test
	public void testGetS3ClientForBucketWithoutResolver() {
		client = new SynapseS3ClientImpl(Collections.singletonMap(Region.US_Standard, mockAwsClient));
		when(mockAwsClient.headBucket(any(HeadBucketRequest.class))).thenReturn(new HeadBucketResult());

		// call under test
		AmazonS3 result = client.getS3ClientForBucket(R2_BUCKET);

		assertSame(mockAwsClient, result);
	}

	@Test
	public void testGetRegionForBucketWithCompatibleBucket() {
		// call under test
		Region result = client.getRegionForBucket(R2_BUCKET);

		assertEquals(Region.US_Standard, result);
		verifyNoInteractions(mockAwsClient);
	}

	@Test
	public void testInitiateMultipartUploadWithCompatibleBucket() {
		InitiateMultipartUploadRequest request = new InitiateMultipartUploadRequest(R2_BUCKET, "key")
				.withCannedACL(CannedAccessControlList.BucketOwnerFullControl);
		InitiateMultipartUploadResult expected = new InitiateMultipartUploadResult();
		when(mockR2Client.initiateMultipartUpload(request)).thenReturn(expected);

		// call under test
		InitiateMultipartUploadResult result = client.initiateMultipartUpload(request);

		assertSame(expected, result);
		assertNull(request.getCannedACL());
		verifyNoInteractions(mockAwsClient);
	}

	@Test
	public void testInitiateMultipartUploadWithAwsBucket() {
		InitiateMultipartUploadRequest request = new InitiateMultipartUploadRequest(AWS_BUCKET, "key")
				.withCannedACL(CannedAccessControlList.BucketOwnerFullControl);
		when(mockAwsClient.headBucket(any(HeadBucketRequest.class))).thenReturn(new HeadBucketResult());
		when(mockAwsClient.initiateMultipartUpload(request)).thenReturn(new InitiateMultipartUploadResult());

		// call under test
		client.initiateMultipartUpload(request);

		assertEquals(CannedAccessControlList.BucketOwnerFullControl, request.getCannedACL());
		verifyNoInteractions(mockR2Client);
	}

	@Test
	public void testPutObjectWithCompatibleBucket() {
		PutObjectRequest request = new PutObjectRequest(R2_BUCKET, "key", new ByteArrayInputStream(new byte[] { 1 }), new ObjectMetadata())
				.withCannedAcl(CannedAccessControlList.BucketOwnerFullControl);
		PutObjectResult expected = new PutObjectResult();
		when(mockR2Client.putObject(request)).thenReturn(expected);

		// call under test
		PutObjectResult result = client.putObject(request);

		assertSame(expected, result);
		assertNull(request.getCannedAcl());
	}

	@Test
	public void testCopyPartWithCompatibleBucketAndMatchingETag() {
		CopyPartRequest request = newCopyPartRequest().withMatchingETagConstraint("abc");
		ObjectMetadata sourceMetadata = new ObjectMetadata();
		sourceMetadata.setHeader("ETag", "abc");
		when(mockR2Client.getObjectMetadata(R2_BUCKET, "part-key")).thenReturn(sourceMetadata);
		CopyPartResult expected = new CopyPartResult();
		when(mockR2Client.copyPart(request)).thenReturn(expected);

		// call under test
		CopyPartResult result = client.copyPart(request);

		assertSame(expected, result);
		assertEquals(Collections.emptyList(), request.getMatchingETagConstraints());
		verifyNoInteractions(mockAwsClient);
	}

	@Test
	public void testCopyPartWithCompatibleBucketAndOtherETag() {
		CopyPartRequest request = newCopyPartRequest().withMatchingETagConstraint("abc");
		ObjectMetadata sourceMetadata = new ObjectMetadata();
		sourceMetadata.setHeader("ETag", "def");
		when(mockR2Client.getObjectMetadata(R2_BUCKET, "part-key")).thenReturn(sourceMetadata);

		// call under test
		CopyPartResult result = client.copyPart(request);

		assertNull(result);
		verify(mockR2Client, never()).copyPart(any());
	}

	@Test
	public void testCopyPartWithCompatibleBucketAndNoETagConstraint() {
		CopyPartRequest request = newCopyPartRequest();
		CopyPartResult expected = new CopyPartResult();
		when(mockR2Client.copyPart(request)).thenReturn(expected);

		// call under test
		CopyPartResult result = client.copyPart(request);

		assertSame(expected, result);
		verify(mockR2Client, never()).getObjectMetadata(any(), any());
	}

	private static CopyPartRequest newCopyPartRequest() {
		return new CopyPartRequest()
				.withSourceBucketName(R2_BUCKET)
				.withSourceKey("part-key")
				.withDestinationBucketName(R2_BUCKET)
				.withDestinationKey("key")
				.withUploadId("upload-id")
				.withPartNumber(1);
	}

}
