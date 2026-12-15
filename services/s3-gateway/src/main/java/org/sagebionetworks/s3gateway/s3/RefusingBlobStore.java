package org.sagebionetworks.s3gateway.s3;

import java.io.InputStream;
import java.util.List;

import org.gaul.s3proxy.blobstore.BlobStore;
import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.gaul.s3proxy.blobstore.domain.MultipartUpload;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.BucketCannedACL;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketResponse;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListBucketsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

/**
 * The store for unsigned requests when signed-out access is off, and s3proxy's default store. s3proxy serves an unsigned
 * request from the default store whenever {@link org.gaul.s3proxy.BlobStoreLocator#locateAnonymousBlobStore} has none,
 * so the default must refuse. Every bucket and object answers private, which s3proxy refuses with AccessDenied before
 * any read; every other operation throws AccessDenied. Calls nothing.
 */
public class RefusingBlobStore implements BlobStore {

	static final String MESSAGE = "Signed-out access is off on this gateway: sign the request with a key from"
			+ " POST /keys";

	public RefusingBlobStore() {
	}

	@Override
	public BucketCannedACL getContainerAccess(String container) {
		return BucketCannedACL.PRIVATE;
	}

	@Override
	public ObjectCannedACL getBlobAccess(String container, String name) {
		return ObjectCannedACL.PRIVATE;
	}

	@Override
	public ObjectCannedACL getBlobAccess(String container, String name, String versionId) {
		return ObjectCannedACL.PRIVATE;
	}

	/** So that s3proxy asks the versioned getBlobAccess, and refuses a read naming a version as it refuses any other. */
	@Override
	public boolean supportsVersioning() {
		return true;
	}

	@Override
	public ListBucketsResponse list() {
		throw refused();
	}

	@Override
	public ListObjectsV2Response list(ListObjectsV2Request request) {
		throw refused();
	}

	@Override
	public HeadBucketResponse headBucket(HeadBucketRequest request) {
		throw refused();
	}

	@Override
	public CreateBucketResponse createContainer(CreateBucketRequest request) {
		throw refused();
	}

	@Override
	public void setContainerAccess(String container, BucketCannedACL access) {
		throw refused();
	}

	@Override
	public void deleteBucket(String container) {
		throw refused();
	}

	@Override
	public PutObjectResponse putBlob(PutObjectRequest request, InputStream payload) {
		throw refused();
	}

	@Override
	public CopyObjectResponse copyBlob(CopyObjectRequest request) {
		throw refused();
	}

	@Override
	public HeadObjectResponse blobMetadata(HeadObjectRequest request) {
		throw refused();
	}

	@Override
	public ResponseInputStream<GetObjectResponse> getBlob(GetObjectRequest request) {
		throw refused();
	}

	@Override
	public DeleteObjectResponse removeBlob(DeleteObjectRequest request) {
		throw refused();
	}

	@Override
	public void setBlobAccess(String container, String name, ObjectCannedACL access) {
		throw refused();
	}

	@Override
	public MultipartUpload initiateMultipartUpload(CreateMultipartUploadRequest request) {
		throw refused();
	}

	@Override
	public void abortMultipartUpload(MultipartUpload mpu) {
		throw refused();
	}

	@Override
	public CompleteMultipartUploadResponse completeMultipartUpload(MultipartUpload mpu,
			CompleteMultipartUploadRequest request) {
		throw refused();
	}

	@Override
	public UploadPartResponse uploadMultipartPart(MultipartUpload mpu, UploadPartRequest request, InputStream is) {
		throw refused();
	}

	@Override
	public List<Part> listMultipartUpload(MultipartUpload mpu) {
		throw refused();
	}

	@Override
	public List<software.amazon.awssdk.services.s3.model.MultipartUpload> listMultipartUploads(String container) {
		throw refused();
	}

	@Override
	public long getMinimumMultipartPartSize() {
		throw refused();
	}

	private static S3Exception refused() {
		return S3Exceptions.accessDenied(MESSAGE, null);
	}
}
