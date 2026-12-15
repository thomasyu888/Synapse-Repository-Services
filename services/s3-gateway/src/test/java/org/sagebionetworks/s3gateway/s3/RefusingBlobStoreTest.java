package org.sagebionetworks.s3gateway.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;

import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.model.BucketCannedACL;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

public class RefusingBlobStoreTest {

	private final RefusingBlobStore store = new RefusingBlobStore();

	@Test
	public void testGetContainerAccessWithAnyBucket() {
		// call under test
		assertEquals(BucketCannedACL.PRIVATE, store.getContainerAccess("syn100"));
	}

	@Test
	public void testGetBlobAccessWithAnyKey() {
		// call under test
		assertEquals(ObjectCannedACL.PRIVATE, store.getBlobAccess("syn100", "syn300"));
		assertEquals(ObjectCannedACL.PRIVATE, store.getBlobAccess("syn100", "syn300", "2"));
	}

	@Test
	public void testSupportsVersioning() {
		// call under test
		assertTrue(store.supportsVersioning());
	}

	@Test
	public void testGetBlobWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(GetObjectRequest.builder().bucket("syn100").key("syn300").build());
		});
		assertRefused(e);
	}

	@Test
	public void testBlobMetadataWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(HeadObjectRequest.builder().bucket("syn100").key("syn300").build());
		});
		assertRefused(e);
	}

	@Test
	public void testHeadBucketWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(HeadBucketRequest.builder().bucket("syn100").build());
		});
		assertRefused(e);
	}

	@Test
	public void testListWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(ListObjectsV2Request.builder().bucket("syn100").build());
		});
		assertRefused(e);
	}

	@Test
	public void testPutBlobWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.putBlob(PutObjectRequest.builder().bucket("syn100").key("x").contentLength(1L).build(),
					new ByteArrayInputStream(new byte[] { 1 }));
		});
		assertRefused(e);
	}

	private static void assertRefused(S3Exception e) {
		assertEquals(403, e.statusCode());
		assertEquals("AccessDenied", S3Exceptions.errorCode(e));
		assertEquals(RefusingBlobStore.MESSAGE, e.awsErrorDetails().errorMessage());
	}
}
