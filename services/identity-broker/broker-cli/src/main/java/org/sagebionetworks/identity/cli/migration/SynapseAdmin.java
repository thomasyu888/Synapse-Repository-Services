package org.sagebionetworks.identity.cli.migration;

/**
 * The Synapse calls of the repoint and the rollback, as a Synapse administrator. An interface so the steps are
 * unit-tested without Synapse.
 */
public interface SynapseAdmin {

	/** The default upload destination of a container, as {@code GET /entity/{id}/uploadDestination} gives it. */
	record UploadDestination(String concreteType, String bucket, Long storageLocationId) {

		public boolean isUserSigned() {
			return concreteType != null && concreteType.endsWith(".UserSignedS3UploadDestination");
		}
	}

	/** A new S3FileHandle in a user-signed storage location, registered for its original creator. */
	record NewFileHandle(String createdBy, String bucketName, String key, long storageLocationId, String fileName,
			String contentType, String contentMd5, long contentSize) {
	}

	/** The version no longer has the file handle the swap expected (HTTP 409). */
	class ConflictException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public ConflictException(String message) {
			super(message);
		}
	}

	UploadDestination defaultUploadDestination(String containerId);

	/**
	 * {@code POST /admin/externalFileHandle/s3/userSigned}: as {@code POST /externalFileHandle/s3} would for the
	 * creator (the key under the creator's folder, the object checked with GetObjectAttributes), with {@code createdBy}
	 * the creator.
	 *
	 * @return the new file handle's id
	 */
	String createUserSignedFileHandle(NewFileHandle handle);

	/**
	 * {@code PUT /entity/{id}/version/{versionNumber}/filehandle}: Synapse's own safeguard, which swaps only from the
	 * version's current file handle and only to one with the same MD5.
	 *
	 * @throws ConflictException when the version's file handle is not {@code oldFileHandleId}
	 */
	void swapFileHandle(String entityId, long versionNumber, String oldFileHandleId, String newFileHandleId);

	/** The version's current file handle. */
	String versionFileHandleId(String entityId, long versionNumber);
}
