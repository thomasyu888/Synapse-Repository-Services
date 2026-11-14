package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.CopyObjectResult;
import software.amazon.awssdk.services.s3.model.CopyPartResult;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectTaggingRequest;
import software.amazon.awssdk.services.s3.model.Tag;
import software.amazon.awssdk.services.s3.model.UploadPartCopyRequest;
import software.amazon.awssdk.services.s3.model.UploadPartCopyResponse;
import software.amazon.awssdk.services.sts.StsClient;

@ExtendWith(MockitoExtension.class)
public class S3ObjectStoreTest {

	static final String KMS = "arn:aws:kms:us-east-1:000000000000:key/k-100";

	@Mock
	S3Client s3;
	@Mock
	StsClient sts;

	S3ObjectStore store;
	ObjectStore.CopyRequest request;

	@BeforeEach
	public void before() {
		store = new S3ObjectStore(s3, sts, 100, 40, true);
		Map<String, String> tags = new LinkedHashMap<>();
		tags.put("fileHandleId", "500");
		tags.put("sourceKey", "7/u/a b.csv");
		request = new ObjectStore.CopyRequest("devdata.sagebase.org", "7/u/a b.csv", 100, "sandbox-project-100",
				"7/v/a b.csv", KMS, "100", tags);
	}

	@Test
	public void testCopyObject() {
		when(s3.copyObject(any(CopyObjectRequest.class))).thenReturn(CopyObjectResponse.builder()
				.copyObjectResult(CopyObjectResult.builder().eTag("\"e1\"").build()).build());

		// call under test
		assertEquals("e1", store.copy(request));

		ArgumentCaptor<CopyObjectRequest> c = ArgumentCaptor.forClass(CopyObjectRequest.class);
		verify(s3).copyObject(c.capture());
		CopyObjectRequest r = c.getValue();
		assertEquals("devdata.sagebase.org", r.sourceBucket());
		assertEquals("sandbox-project-100", r.destinationBucket());
		assertEquals("7/v/a b.csv", r.destinationKey());
		// SSE-KMS with the project's key and encryption context, as every upload to the bucket.
		assertEquals("aws:kms", r.serverSideEncryptionAsString());
		assertEquals(KMS, r.ssekmsKeyId());
		assertEquals("{\"synapseProjectId\":\"100\"}", new String(Base64.getDecoder().decode(r.ssekmsEncryptionContext()),
				StandardCharsets.UTF_8));
		assertEquals("REPLACE", r.taggingDirectiveAsString());
		assertEquals("fileHandleId=500&sourceKey=7%2Fu%2Fa%20b.csv", r.tagging());
		assertEquals("SHA256", r.checksumAlgorithmAsString());
		verify(s3, never()).createMultipartUpload(any(CreateMultipartUploadRequest.class));
	}

	@Test
	public void testMultipartCopyAboveTheThreshold() {
		request = new ObjectStore.CopyRequest("devdata.sagebase.org", "7/u/big", 101, "sandbox-project-100", "7/v/big", KMS,
				"100", Map.of("fileHandleId", "500"));
		when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
				.thenReturn(CreateMultipartUploadResponse.builder().uploadId("u1").build());
		when(s3.uploadPartCopy(any(UploadPartCopyRequest.class))).thenAnswer(i -> UploadPartCopyResponse.builder()
				.copyPartResult(CopyPartResult.builder().eTag("p" + ((UploadPartCopyRequest) i.getArgument(0)).partNumber())
						.build()).build());
		when(s3.completeMultipartUpload(any(CompleteMultipartUploadRequest.class)))
				.thenReturn(CompleteMultipartUploadResponse.builder().eTag("\"m-3\"").build());

		// call under test
		assertEquals("m-3", store.copy(request));

		ArgumentCaptor<CreateMultipartUploadRequest> create = ArgumentCaptor.forClass(CreateMultipartUploadRequest.class);
		verify(s3).createMultipartUpload(create.capture());
		assertEquals("aws:kms", create.getValue().serverSideEncryptionAsString());
		assertEquals(KMS, create.getValue().ssekmsKeyId());
		assertEquals("fileHandleId=500", create.getValue().tagging());
		ArgumentCaptor<UploadPartCopyRequest> parts = ArgumentCaptor.forClass(UploadPartCopyRequest.class);
		verify(s3, times(3)).uploadPartCopy(parts.capture());
		assertEquals(List.of("bytes=0-39", "bytes=40-79", "bytes=80-100"),
				parts.getAllValues().stream().map(UploadPartCopyRequest::copySourceRange).toList());
		ArgumentCaptor<CompleteMultipartUploadRequest> done = ArgumentCaptor.forClass(CompleteMultipartUploadRequest.class);
		verify(s3).completeMultipartUpload(done.capture());
		assertEquals(3, done.getValue().multipartUpload().parts().size());
	}

	@Test
	public void testMultipartCopyAbortsOnFailure() {
		request = new ObjectStore.CopyRequest("b", "k", 101, "t", "k2", KMS, "100", Map.of());
		when(s3.createMultipartUpload(any(CreateMultipartUploadRequest.class)))
				.thenReturn(CreateMultipartUploadResponse.builder().uploadId("u1").build());
		when(s3.uploadPartCopy(any(UploadPartCopyRequest.class))).thenThrow(new IllegalStateException("boom"));

		assertThrows(IllegalStateException.class, () -> store.copy(request));

		ArgumentCaptor<AbortMultipartUploadRequest> abort = ArgumentCaptor.forClass(AbortMultipartUploadRequest.class);
		verify(s3).abortMultipartUpload(abort.capture());
		assertEquals("u1", abort.getValue().uploadId());
	}

	@Test
	public void testHead() {
		when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder().contentLength(5L)
				.eTag("\"abc\"").serverSideEncryption("aws:kms").ssekmsKeyId(KMS).checksumSHA256("c2hh").build());

		assertEquals(Optional.of(new ObjectStore.ObjectInfo(5, "abc", "aws:kms", KMS, "c2hh")), store.head("b", "k"));

		when(s3.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().message("no").build());
		assertEquals(Optional.empty(), store.head("b", "k"));
	}

	@Test
	public void testPutTagsReplacesTheSet() {
		store.putTags("b", "k", Map.of("synapse-status", "archive"));

		ArgumentCaptor<PutObjectTaggingRequest> put = ArgumentCaptor.forClass(PutObjectTaggingRequest.class);
		verify(s3).putObjectTagging(put.capture());
		assertEquals(List.of(Tag.builder().key("synapse-status").value("archive").build()), put.getValue().tagging().tagSet());
	}

	@Test
	public void testMd5() throws Exception {
		assertEquals("5d41402abc4b2a76b9719d911017c592",
				S3ObjectStore.md5Hex(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8))));
		assertTrue(S3ObjectStore.unquote("\"x\"").equals("x"));
	}
}
