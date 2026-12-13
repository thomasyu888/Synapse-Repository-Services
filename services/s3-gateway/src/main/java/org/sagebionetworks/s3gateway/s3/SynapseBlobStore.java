package org.sagebionetworks.s3gateway.s3;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.gaul.s3proxy.blobstore.BlobStore;
import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.gaul.s3proxy.blobstore.domain.MultipartUpload;
import org.sagebionetworks.s3gateway.fetch.FetchedObject;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.s3.DownloadCache.CachedDownload;
import org.sagebionetworks.s3gateway.synapse.EntityInfo;
import org.sagebionetworks.s3gateway.synapse.FileHandleInfo;
import org.sagebionetworks.s3gateway.synapse.PathElement;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.model.BucketCannedACL;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketResponse;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.GetBucketVersioningResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListBucketsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectVersionsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.ObjectStorageClass;
import software.amazon.awssdk.services.s3.model.Part;
import software.amazon.awssdk.services.s3.model.PutBucketVersioningRequest;
import software.amazon.awssdk.services.s3.model.PutBucketVersioningResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

/**
 * One caller's view of Synapse as an S3 store, reads only. The bucket names a project by its ID, its alias or its exact
 * name, tried in that order; the key is a path of names in the project, or a file's ID with an optional version
 * ({@code syn4444.3}); an S3 version ID is a Synapse version number.
 * <p>
 * Every call to Synapse carries the caller's own token (none for a signed-out caller), and Synapse makes every access
 * decision. A listing shows the folders and files Synapse lets the caller see ({@link ProjectLister}). A HEAD asks
 * Synapse whether the caller may download, without a URL and so without a download record; a GET asks Synapse for the
 * file's URL, which runs Synapse's download check and writes its download record, then streams the bytes from that
 * URL. The URL is reused through the {@link DownloadCache}. Everything other than HeadBucket, ListObjects, HeadObject
 * and GetObject answers 501 NotImplemented.
 */
public class SynapseBlobStore implements BlobStore {

	public static final String METADATA_SYNAPSE_ID = "synapse-id";
	public static final String METADATA_SYNAPSE_VERSION = "synapse-version";
	public static final String METADATA_SYNAPSE_FILE_NAME = "synapse-file-name";

	/** The S3 version ID that names the current version. */
	static final String NULL_VERSION_ID = "null";
	static final String NOT_IMPLEMENTED_MESSAGE = "This gateway only lists and downloads";
	static final String TOKEN_NOT_VALID_MESSAGE = "The Synapse token behind this key is no longer valid: it expired or"
			+ " was revoked. Get a new key with a valid token";

	static final String BUCKET_FORMS = "a bucket is a Synapse project's ID (syn123), its alias, or its name";
	static final String DELIMITER_NOT_IMPLEMENTED_MESSAGE = "This gateway lists with the delimiter / only";
	/** A key that names a file by its ID, with an optional version: syn4444 or syn4444.3. */
	static final Pattern ID_KEY = Pattern.compile("^(syn\\d+)(?:\\.(\\d+))?$");

	private static final Pattern PROJECT_ID = Pattern.compile("syn\\d+");
	// what Synapse allows in an alias, up to the length of its column
	private static final Pattern ALIAS = Pattern.compile("[A-Za-z0-9_]{1,64}");
	// S3's own most keys per page
	private static final int MAX_KEYS = 1000;
	private static final Pattern VERSION_NUMBER = Pattern.compile("[1-9]\\d*");
	// bytes first-last/total
	private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/.*");
	// S3's own minimum; only a multipart completion asks, and none starts here
	private static final long MINIMUM_MULTIPART_PART_SIZE = 5L * 1024 * 1024;

	private final SynapseApi api;
	private final ObjectFetcher fetcher;
	private final DownloadCache cache;
	private final String token;
	private final String tokenKey;

	/**
	 * @param synapseTokenOrNull the caller's Synapse token, or null for a signed-out caller
	 */
	public SynapseBlobStore(SynapseApi api, ObjectFetcher fetcher, DownloadCache cache, String synapseTokenOrNull) {
		this.api = Objects.requireNonNull(api, "api");
		this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
		this.cache = Objects.requireNonNull(cache, "cache");
		this.token = synapseTokenOrNull;
		this.tokenKey = DownloadCache.tokenKey(synapseTokenOrNull);
	}

	@Override
	public HeadBucketResponse headBucket(HeadBucketRequest request) {
		String bucket = request.bucket();
		try {
			requireProject(bucket, resolveBucket(bucket));
		} catch (UncheckedIOException e) {
			throw synapseUnreachable(e);
		}
		return HeadBucketResponse.builder().build();
	}

	/**
	 * The file's metadata, after Synapse's download decision. Asks Synapse for no URL, so writes no download record.
	 */
	@Override
	public HeadObjectResponse blobMetadata(HeadObjectRequest request) {
		try {
			return headObject(request);
		} catch (UncheckedIOException e) {
			throw synapseUnreachable(e);
		}
	}

	/**
	 * The file's bytes, or the range asked for, read from the URL Synapse issued for this caller. The conditional
	 * headers are judged against the file's ETag and modification time.
	 */
	@Override
	public ResponseInputStream<GetObjectResponse> getBlob(GetObjectRequest request) {
		try {
			return getObject(request);
		} catch (UncheckedIOException e) {
			throw synapseUnreachable(e);
		}
	}

	private HeadObjectResponse headObject(HeadObjectRequest request) {
		String bucket = request.bucket();
		String key = request.key();
		ResolvedKey resolved = resolveKey(bucket, resolveBucket(bucket), key, request.versionId());
		EntityInfo entity = getFile(bucket, key, resolved);
		checkCanDownload(bucket, key, entity.id());
		FileHandleInfo fileHandle = getFileHandle(bucket, key, resolved, entity);
		return HeadObjectResponse.builder()
				.contentLength(fileHandle.contentSize())
				.eTag(eTag(fileHandle))
				.contentType(fileHandle.contentType())
				.lastModified(entity.modifiedOn())
				.versionId(versionId(entity))
				.acceptRanges("bytes")
				.metadata(userMetadata(entity, fileHandle))
				.build();
	}

	private ResponseInputStream<GetObjectResponse> getObject(GetObjectRequest request) {
		String bucket = request.bucket();
		String key = request.key();
		ResolvedKey resolved = resolveKey(bucket, resolveBucket(bucket), key, request.versionId());
		CachedDownload download = getDownload(bucket, key, resolved);
		checkConditions(request, download);
		FetchedObject fetched = fetch(download, request.range());
		if (fetched.statusCode() == 403) {
			// The URL died (it expired, or storage stopped honouring it): ask Synapse for a new one, once
			closeQuietly(fetched);
			cache.invalidate(tokenKey, resolved.entityId(), resolved.version(), download);
			download = getDownload(bucket, key, resolved);
			checkConditions(request, download);
			fetched = fetch(download, request.range());
		}
		return respond(bucket, key, download, fetched);
	}

	@Override
	public boolean supportsVersioning() {
		return true;
	}

	/**
	 * s3proxy serves an unsigned request only from a bucket or object that answers public-read here, and asks before
	 * any read. A signed-out caller's store answers public-read for every bucket, without asking Synapse: Synapse then
	 * judges each anonymous read as it would for anyone signed out (open data with public READ passes, anything else
	 * gets its 403), so this marks no data public. A signed-in caller's store answers private, which s3proxy consults
	 * for no signed request it serves.
	 */
	@Override
	public BucketCannedACL getContainerAccess(String container) {
		requireBucketName(container);
		return token == null ? BucketCannedACL.PUBLIC_READ : BucketCannedACL.PRIVATE;
	}

	/** As {@link #getContainerAccess(String)}. */
	@Override
	public ObjectCannedACL getBlobAccess(String container, String name) {
		requireBucketName(container);
		return token == null ? ObjectCannedACL.PUBLIC_READ : ObjectCannedACL.PRIVATE;
	}

	/** As {@link #getContainerAccess(String)}, for every version. */
	@Override
	public ObjectCannedACL getBlobAccess(String container, String name, String versionId) {
		return getBlobAccess(container, name);
	}

	@Override
	public ListBucketsResponse list() {
		throw notImplemented();
	}

	/**
	 * The project's files under the prefix, keyed by their paths of names, with the folders at that level as common
	 * prefixes for the delimiter "/" (the only one). A file whose size and MD5 Synapse withholds from the caller (unmet
	 * access requirements) is listed as 0 bytes without an ETag. A page holds up to max-keys; its continuation token is its last
	 * key or common prefix. A GetObject of a key just listed finds its file without looking it up again.
	 */
	@Override
	public ListObjectsV2Response list(ListObjectsV2Request request) {
		try {
			return listObjects(request);
		} catch (UncheckedIOException e) {
			throw synapseUnreachable(e);
		}
	}

	private ListObjectsV2Response listObjects(ListObjectsV2Request request) {
		String bucket = request.bucket();
		String delimiter = request.delimiter() == null || request.delimiter().isEmpty() ? null : request.delimiter();
		if (delimiter != null && !ProjectLister.DELIMITER.equals(delimiter)) {
			throw S3Exceptions.withCode(501, "NotImplemented", DELIMITER_NOT_IMPLEMENTED_MESSAGE, null);
		}
		String projectId = resolveBucket(bucket);
		requireProject(bucket, projectId);
		String prefix = request.prefix() == null ? "" : request.prefix();
		// s3proxy passes the continuation token on decoded, or else start-after
		String after = request.continuationToken() != null ? request.continuationToken() : request.startAfter();
		int maxKeys = request.maxKeys() == null ? MAX_KEYS : Math.min(request.maxKeys(), MAX_KEYS);
		ProjectLister.Page page;
		try {
			page = new ProjectLister(api, token).list(projectId, prefix, delimiter != null, after, maxKeys);
		} catch (SynapseApiException e) {
			throw translate(e, bucket, null, null);
		}
		List<S3Object> contents = new ArrayList<>();
		for (ProjectLister.ListedFile file : page.files()) {
			// aws s3 cp --recursive gets each key it just listed
			cache.putEntityId(tokenKey, projectId, file.key(), file.entityId());
			FileHandleInfo fileHandle = file.fileHandle();
			// S3 has no unknown size: a file whose handle Synapse withholds is listed as 0 bytes, without an ETag
			contents.add(S3Object.builder()
					.key(file.key())
					.lastModified(file.modifiedOn())
					.eTag(fileHandle == null ? null : eTag(fileHandle))
					.size(fileHandle == null ? 0L : Math.max(fileHandle.contentSize(), 0L))
					.storageClass(ObjectStorageClass.STANDARD)
					.build());
		}
		List<CommonPrefix> commonPrefixes = page.commonPrefixes().stream()
				.map(commonPrefix -> CommonPrefix.builder().prefix(commonPrefix).build())
				.toList();
		return ListObjectsV2Response.builder()
				.name(bucket)
				.prefix(prefix)
				.delimiter(delimiter)
				.maxKeys(maxKeys)
				.keyCount(contents.size() + commonPrefixes.size())
				.contents(contents)
				.commonPrefixes(commonPrefixes)
				.continuationToken(request.continuationToken())
				.startAfter(request.startAfter())
				.isTruncated(page.nextAfter() != null)
				.nextContinuationToken(page.nextAfter())
				.build();
	}

	@Override
	public CreateBucketResponse createContainer(CreateBucketRequest request) {
		throw notImplemented();
	}

	@Override
	public void setContainerAccess(String container, BucketCannedACL access) {
		throw notImplemented();
	}

	@Override
	public void deleteBucket(String container) {
		throw notImplemented();
	}

	@Override
	public PutObjectResponse putBlob(PutObjectRequest request, InputStream payload) {
		throw notImplemented();
	}

	@Override
	public CopyObjectResponse copyBlob(CopyObjectRequest request) {
		throw notImplemented();
	}

	@Override
	public DeleteObjectResponse removeBlob(DeleteObjectRequest request) {
		throw notImplemented();
	}

	/** Refused as a whole, rather than by the default's one NotImplemented per key inside a 200. */
	@Override
	public DeleteObjectsResponse removeBlobs(DeleteObjectsRequest request) {
		throw notImplemented();
	}

	@Override
	public void setBlobAccess(String container, String name, ObjectCannedACL access) {
		throw notImplemented();
	}

	@Override
	public void setBlobAccess(String container, String name, ObjectCannedACL access, String versionId) {
		throw notImplemented();
	}

	// The three below default to a bare 501; supportsVersioning lets s3proxy reach them

	@Override
	public GetBucketVersioningResponse getBucketVersioning(GetBucketVersioningRequest request) {
		throw notImplemented();
	}

	@Override
	public PutBucketVersioningResponse putBucketVersioning(PutBucketVersioningRequest request) {
		throw notImplemented();
	}

	@Override
	public ListObjectVersionsResponse listVersions(ListObjectVersionsRequest request) {
		throw notImplemented();
	}

	@Override
	public MultipartUpload initiateMultipartUpload(CreateMultipartUploadRequest request) {
		throw notImplemented();
	}

	@Override
	public void abortMultipartUpload(MultipartUpload mpu) {
		throw notImplemented();
	}

	@Override
	public CompleteMultipartUploadResponse completeMultipartUpload(MultipartUpload mpu,
			CompleteMultipartUploadRequest request) {
		throw notImplemented();
	}

	@Override
	public UploadPartResponse uploadMultipartPart(MultipartUpload mpu, UploadPartRequest request, InputStream is) {
		throw notImplemented();
	}

	@Override
	public List<Part> listMultipartUpload(MultipartUpload mpu) {
		throw notImplemented();
	}

	@Override
	public List<software.amazon.awssdk.services.s3.model.MultipartUpload> listMultipartUploads(String container) {
		throw notImplemented();
	}

	@Override
	public long getMinimumMultipartPartSize() {
		return MINIMUM_MULTIPART_PART_SIZE;
	}

	/**
	 * The entity a key names, and the version asked for (null for the current one).
	 */
	private record ResolvedKey(String entityId, Long version) {

		String versionIdOrNull() {
			return version == null ? null : version.toString();
		}
	}

	private static void requireBucketName(String bucket) {
		if (bucket == null || bucket.isEmpty()) {
			throw S3Exceptions.noSuchBucket(String.valueOf(bucket), BUCKET_FORMS);
		}
	}

	/**
	 * The ID of the project the bucket names: by its ID, taken as it is and checked where it is used, or else by its
	 * alias or its exact name, looked up once per caller and cache lifetime. A project named like an ID is named by
	 * its alias or ID.
	 */
	private String resolveBucket(String bucket) {
		requireBucketName(bucket);
		if (PROJECT_ID.matcher(bucket).matches()) {
			return bucket;
		}
		Optional<String> cached = cache.getProjectId(tokenKey, bucket);
		if (cached.isPresent()) {
			return cached.get();
		}
		String projectId = lookUpProject(bucket);
		cache.putProjectId(tokenKey, bucket, projectId);
		return projectId;
	}

	private String lookUpProject(String bucket) {
		Optional<String> projectId;
		try {
			projectId = ALIAS.matcher(bucket).matches() ? api.getEntityIdForAlias(token, bucket) : Optional.empty();
			if (projectId.isEmpty()) {
				// projects are the children of Synapse's root, which a lookup without a parent searches
				projectId = api.lookupChild(token, null, bucket);
			}
		} catch (SynapseApiException e) {
			throw translate(e, bucket, null, null);
		}
		return projectId.orElseThrow(() -> S3Exceptions.noSuchBucket(bucket,
				"No project has the ID, alias or name " + bucket + ": " + BUCKET_FORMS));
	}

	/** The bucket as the caller named it, with the project's ID when the name was an alias or a project name. */
	private static String describeBucket(String bucket, String projectId) {
		return bucket.equals(projectId) ? bucket : bucket + " (" + projectId + ")";
	}

	private void requireProject(String bucket, String projectId) {
		EntityInfo entity;
		try {
			entity = api.getEntity(token, projectId, null);
		} catch (SynapseApiException e) {
			if (e.isNotFound()) {
				throw S3Exceptions.noSuchBucket(bucket, e.getReason(), e);
			}
			throw translate(e, bucket, null, null);
		}
		if (!entity.isProject()) {
			throw S3Exceptions.noSuchBucket(bucket, describeBucket(bucket, projectId) + " is not a project");
		}
	}

	private ResolvedKey resolveKey(String bucket, String projectId, String key, String versionId) {
		Long requestedVersion = parseVersionId(versionId);
		if (key == null || key.isEmpty()) {
			throw S3Exceptions.noSuchKey(bucket, key, "no key");
		}
		Matcher idForm = ID_KEY.matcher(key);
		if (idForm.matches()) {
			return resolveIdKey(bucket, projectId, key, idForm.group(1), idForm.group(2), requestedVersion);
		}
		// Filed under the project's ID, so that a bucket's ID, alias and name share one entry
		String entityId = cache.getEntityId(tokenKey, projectId, key).orElse(null);
		if (entityId == null) {
			entityId = walkPath(bucket, projectId, key);
			cache.putEntityId(tokenKey, projectId, key, entityId);
		}
		return new ResolvedKey(entityId, requestedVersion);
	}

	private ResolvedKey resolveIdKey(String bucket, String projectId, String key, String entityId,
			String keyVersionOrNull, Long requestedVersion) {
		Long version = requestedVersion;
		if (keyVersionOrNull != null) {
			Long keyVersion = parseKeyVersion(bucket, key, keyVersionOrNull);
			if (requestedVersion != null && !requestedVersion.equals(keyVersion)) {
				throw S3Exceptions.invalidArgument("The key names version " + keyVersion
						+ " and the version ID names version " + requestedVersion);
			}
			version = keyVersion;
		}
		// Filed under the ID alone, so that every version of the file shares the one project check. No path key is
		// shaped like an ID, so the two kinds of entry never meet.
		if (cache.getEntityId(tokenKey, projectId, entityId).isEmpty()) {
			requireInProject(bucket, projectId, key, entityId);
			cache.putEntityId(tokenKey, projectId, entityId, entityId);
		}
		return new ResolvedKey(entityId, version);
	}

	/**
	 * The Synapse version an S3 version ID names, or null for the current one: none given, or S3's "null".
	 */
	private static Long parseVersionId(String versionId) {
		if (versionId == null || NULL_VERSION_ID.equals(versionId)) {
			return null;
		}
		if (VERSION_NUMBER.matcher(versionId).matches()) {
			try {
				return Long.valueOf(versionId);
			} catch (NumberFormatException e) {
				// too many digits for any version, as below
			}
		}
		throw S3Exceptions.invalidArgument("Invalid version id specified: a version ID is a Synapse version number,"
				+ " such as 3");
	}

	private static Long parseKeyVersion(String bucket, String key, String keyVersion) {
		if (VERSION_NUMBER.matcher(keyVersion).matches()) {
			try {
				return Long.valueOf(keyVersion);
			} catch (NumberFormatException e) {
				// too many digits for any version, as below
			}
		}
		throw S3Exceptions.noSuchKey(bucket, key, "no such version");
	}

	/** A file named by its ID must be in the bucket's project. */
	private void requireInProject(String bucket, String projectId, String key, String entityId) {
		List<PathElement> path;
		try {
			path = api.getEntityPath(token, entityId);
		} catch (SynapseApiException e) {
			throw translate(e, bucket, key, null);
		}
		String fileProjectId = path.stream()
				.filter(element -> EntityInfo.PROJECT.equals(element.type()))
				.map(PathElement::id)
				.findFirst()
				.orElse(null);
		if (!projectId.equals(fileProjectId)) {
			throw S3Exceptions.noSuchKey(bucket, key, entityId + " is not in " + describeBucket(bucket, projectId));
		}
	}

	/** The entity a path of names leads to, one name at a time from the project down. */
	private String walkPath(String bucket, String projectId, String key) {
		String[] names = key.split("/", -1);
		for (String name : names) {
			if (name.isEmpty()) {
				throw S3Exceptions.noSuchKey(bucket, key, "a path has no empty names");
			}
		}
		requireProject(bucket, projectId);
		String entityId = projectId;
		for (String name : names) {
			Optional<String> child;
			try {
				child = api.lookupChild(token, entityId, name);
			} catch (SynapseApiException e) {
				throw translate(e, bucket, key, null);
			}
			if (child.isEmpty()) {
				throw S3Exceptions.noSuchKey(bucket, key, "nothing named " + name + " in " + entityId);
			}
			entityId = child.get();
		}
		return entityId;
	}

	private EntityInfo getFile(String bucket, String key, ResolvedKey resolved) {
		EntityInfo entity;
		try {
			entity = api.getEntity(token, resolved.entityId(), resolved.version());
		} catch (SynapseApiException e) {
			throw translate(e, bucket, key, resolved.versionIdOrNull());
		}
		if (!entity.isFile() || entity.dataFileHandleId() == null) {
			throw S3Exceptions.noSuchKey(bucket, key, resolved.entityId() + " is not a file");
		}
		return entity;
	}

	/** The file handle of the version just read, so that the two describe one version even as a new one arrives. */
	private FileHandleInfo getFileHandle(String bucket, String key, ResolvedKey resolved, EntityInfo entity) {
		try {
			return api.getFileHandle(token, entity.id(), entity.versionNumber(), entity.dataFileHandleId());
		} catch (SynapseApiException e) {
			if (e.isForbidden()) {
				// Synapse counts the file handle as content, so unmet access requirements refuse it before the URL
				throw downloadDenied(entity.id(), e.getReason(), e);
			}
			throw translate(e, bucket, key, resolved.versionIdOrNull());
		}
	}

	private void checkCanDownload(String bucket, String key, String entityId) {
		boolean canDownload;
		try {
			canDownload = api.canDownload(token, entityId);
		} catch (SynapseApiException e) {
			throw translate(e, bucket, key, null);
		}
		if (!canDownload) {
			throw downloadDenied(entityId, null, null);
		}
	}

	private CachedDownload getDownload(String bucket, String key, ResolvedKey resolved) {
		return cache.getDownload(tokenKey, resolved.entityId(), resolved.version(),
				() -> newDownload(bucket, key, resolved));
	}

	/** Asks Synapse for the file's URL, which runs its download check and writes its download record. */
	private CachedDownload newDownload(String bucket, String key, ResolvedKey resolved) {
		EntityInfo entity = getFile(bucket, key, resolved);
		FileHandleInfo fileHandle = getFileHandle(bucket, key, resolved, entity);
		URI url;
		try {
			url = api.getDownloadUrl(token, fileHandle.id(), entity.id());
		} catch (SynapseApiException e) {
			if (e.isForbidden()) {
				throw downloadDenied(entity.id(), e.getReason(), e);
			}
			throw translate(e, bucket, key, resolved.versionIdOrNull());
		}
		return new CachedDownload(entity, fileHandle, url);
	}

	/**
	 * Judges the conditional headers as s3proxy judges them for a HEAD: If-Match first, then If-None-Match, then the
	 * dates, whole seconds against whole seconds. A refusal S3 answers 304 is thrown as a bare 304, which s3proxy
	 * sends as it stands, with the ETag.
	 */
	private static void checkConditions(GetObjectRequest request, CachedDownload download) {
		String eTag = eTag(download.fileHandle());
		String ifMatch = request.ifMatch();
		String ifNoneMatch = request.ifNoneMatch();
		if (ifMatch != null && !"*".equals(ifMatch) && eTag != null && !quote(ifMatch).equals(eTag)) {
			throw S3Exceptions.preconditionFailed(null);
		}
		if (ifNoneMatch != null && ("*".equals(ifNoneMatch) || (eTag != null && quote(ifNoneMatch).equals(eTag)))) {
			throw notModified(eTag);
		}
		Instant lastModified = download.entity().modifiedOn();
		if (lastModified == null) {
			return;
		}
		Instant modifiedSecond = lastModified.truncatedTo(ChronoUnit.SECONDS);
		if (request.ifModifiedSince() != null && !modifiedSecond.isAfter(request.ifModifiedSince())) {
			throw notModified(eTag);
		}
		// S3 lets a holding If-Match settle a request that also carries If-Unmodified-Since
		if (request.ifUnmodifiedSince() != null && ifMatch == null
				&& modifiedSecond.isAfter(request.ifUnmodifiedSince())) {
			throw S3Exceptions.preconditionFailed(null);
		}
	}

	private FetchedObject fetch(CachedDownload download, String range) {
		try {
			return fetcher.get(download.url(), range);
		} catch (IOException e) {
			throw S3Exceptions.withCode(503, "ServiceUnavailable", "Storage could not be reached", e);
		}
	}

	private ResponseInputStream<GetObjectResponse> respond(String bucket, String key, CachedDownload download,
			FetchedObject fetched) {
		int status = fetched.statusCode();
		if (status < 200 || status >= 300) {
			closeQuietly(fetched);
			throw storageError(bucket, key, download.entity().id(), status);
		}
		EntityInfo entity = download.entity();
		FileHandleInfo fileHandle = download.fileHandle();
		GetObjectResponse response = GetObjectResponse.builder()
				.contentLength(bodyLength(fetched))
				.contentRange(fetched.contentRange())
				.eTag(eTag(fileHandle))
				.contentType(fileHandle.contentType() != null ? fileHandle.contentType() : fetched.contentType())
				.lastModified(entity.modifiedOn())
				.versionId(versionId(entity))
				.acceptRanges("bytes")
				.metadata(userMetadata(entity, fileHandle))
				.build();
		InputStream body = fetched.body() != null ? fetched.body() : InputStream.nullInputStream();
		return new ResponseInputStream<>(response, AbortableInputStream.create(body, () -> closeQuietly(fetched)));
	}

	private static S3Exception storageError(String bucket, String key, String entityId, int status) {
		if (status == 403) {
			return S3Exceptions.accessDenied("Storage refused the URL Synapse issued for " + entityId, null);
		}
		if (status == 404) {
			return S3Exceptions.noSuchKey(bucket, key, "storage has no object for " + entityId);
		}
		S3Exception known = S3Exceptions.fromBackendStatus(status, null);
		if (known != null) {
			return known;
		}
		if (status >= 400 && status < 500) {
			return S3Exceptions.fromStatusCode(status);
		}
		return S3Exceptions.internalError(null);
	}

	/** The length of this body: storage's Content-Length, else what its Content-Range spans, else unknown. */
	private static Long bodyLength(FetchedObject fetched) {
		if (fetched.contentLength() >= 0) {
			return fetched.contentLength();
		}
		String contentRange = fetched.contentRange();
		if (contentRange != null) {
			Matcher matcher = CONTENT_RANGE.matcher(contentRange.trim());
			if (matcher.matches()) {
				try {
					return Long.parseLong(matcher.group(2)) - Long.parseLong(matcher.group(1)) + 1;
				} catch (NumberFormatException e) {
					// too long to be a real range; leave the length unknown
				}
			}
		}
		return null;
	}

	/**
	 * Synapse's refusal of a download, with what Synapse says the caller must do first, for the S3 client to show.
	 */
	private S3Exception downloadDenied(String entityId, String reason, Throwable cause) {
		StringBuilder message = new StringBuilder("Synapse does not let you download ").append(entityId);
		if (reason != null && !reason.isBlank()) {
			// Synapse's reasons end in a period, and the actions below start a sentence of their own
			message.append(": ").append(reason.strip().replaceFirst("\\.$", ""));
		}
		List<String> actions = requiredDownloadActions(entityId);
		if (!actions.isEmpty()) {
			message.append(". First: ").append(String.join("; ", actions));
		}
		return S3Exceptions.accessDenied(message.toString(), cause);
	}

	/** What Synapse says the caller must do first; nothing when Synapse cannot say. */
	private List<String> requiredDownloadActions(String entityId) {
		try {
			List<String> actions = api.getRequiredDownloadActions(token, entityId);
			return actions == null ? List.of() : actions;
		} catch (SynapseApiException | UncheckedIOException e) {
			return List.of();
		}
	}

	/**
	 * The S3 error for a Synapse error response.
	 *
	 * @param versionIdOrNull the version asked for, for which a 404 is NoSuchVersion
	 */
	private static S3Exception translate(SynapseApiException e, String bucket, String key, String versionIdOrNull) {
		if (e.isNotFound()) {
			if (versionIdOrNull != null) {
				return S3Exceptions.noSuchVersion(bucket, key, versionIdOrNull, e.getReason());
			}
			if (key == null) {
				return S3Exceptions.noSuchBucket(bucket, e.getReason(), e);
			}
			return S3Exceptions.noSuchKey(bucket, key, e.getReason(), e);
		}
		if (e.isForbidden()) {
			return S3Exceptions.accessDenied("Synapse refused: " + e.getReason(), e);
		}
		if (e.isUnauthorized()) {
			// an expired or revoked token: the key stands for it, so the key is no good either
			return S3Exceptions.accessDenied(TOKEN_NOT_VALID_MESSAGE, e);
		}
		S3Exception known = S3Exceptions.fromBackendStatus(e.getStatusCode(), e);
		if (known != null) {
			return known;
		}
		if (e.getStatusCode() >= 400 && e.getStatusCode() < 500) {
			return S3Exceptions.fromStatusCode(e.getStatusCode(), e);
		}
		return S3Exceptions.internalError(e);
	}

	private static S3Exception notModified(String eTag) {
		return S3Exceptions.fromStatusCode(304, eTag, Map.of(), null);
	}

	private static S3Exception synapseUnreachable(UncheckedIOException e) {
		return S3Exceptions.withCode(503, "ServiceUnavailable", "Synapse could not be reached", e);
	}

	private static S3Exception notImplemented() {
		return S3Exceptions.withCode(501, "NotImplemented", NOT_IMPLEMENTED_MESSAGE, null);
	}

	private static String eTag(FileHandleInfo fileHandle) {
		return fileHandle.contentMd5() == null ? null : quote(fileHandle.contentMd5());
	}

	private static String quote(String eTag) {
		return eTag.startsWith("\"") && eTag.endsWith("\"") && eTag.length() > 1 ? eTag : "\"" + eTag + "\"";
	}

	private static String versionId(EntityInfo entity) {
		return entity.versionNumber() == null ? null : entity.versionNumber().toString();
	}

	private static Map<String, String> userMetadata(EntityInfo entity, FileHandleInfo fileHandle) {
		Map<String, String> metadata = new LinkedHashMap<>();
		metadata.put(METADATA_SYNAPSE_ID, entity.id());
		if (entity.versionNumber() != null) {
			metadata.put(METADATA_SYNAPSE_VERSION, entity.versionNumber().toString());
		}
		if (fileHandle.fileName() != null) {
			metadata.put(METADATA_SYNAPSE_FILE_NAME, fileHandle.fileName());
		}
		return metadata;
	}

	private static void closeQuietly(FetchedObject fetched) {
		try {
			fetched.close();
		} catch (IOException e) {
			// the response is being abandoned
		}
	}
}
