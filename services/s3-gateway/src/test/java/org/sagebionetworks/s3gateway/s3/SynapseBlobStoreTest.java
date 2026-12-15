package org.sagebionetworks.s3gateway.s3;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.fetch.FetchedObject;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.synapse.ChildInfo;
import org.sagebionetworks.s3gateway.synapse.ChildrenPage;
import org.sagebionetworks.s3gateway.synapse.EntityInfo;
import org.sagebionetworks.s3gateway.synapse.FileHandleInfo;
import org.sagebionetworks.s3gateway.synapse.PathElement;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.BucketCannedACL;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.ObjectStorageClass;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.model.S3Exception;

@ExtendWith(MockitoExtension.class)
public class SynapseBlobStoreTest {

	private static final String TOKEN = "the-callers-synapse-token";
	private static final String ROOT_ID = "syn4489";
	private static final String PROJECT_ID = "syn100";
	private static final String FOLDER_ID = "syn200";
	private static final String FILE_ID = "syn300";
	private static final String FILE_HANDLE_ID = "9001";
	private static final String FILE_HANDLE_ID_V2 = "9002";
	private static final String PATH_KEY = "data/participants.csv";
	private static final String ALIAS = "demo_project";
	// a project name that is no alias: Synapse aliases have no hyphens
	private static final String PROJECT_NAME = "Demo-project";
	private static final Instant LISTED_ON = Instant.parse("2026-12-10T12:00:00Z");
	private static final long LISTED_SIZE = 70L;
	private static final String MD5 = "0cc175b9c0f1b6a831c399e269772661";
	private static final String ETAG = "\"" + MD5 + "\"";
	private static final String MD5_V2 = "92eb5ffee6ae2fec3ad71c777531578f";
	private static final Instant MODIFIED_ON = Instant.parse("2026-11-02T10:15:30.250Z");
	private static final Instant MODIFIED_ON_V2 = Instant.parse("2026-10-01T08:00:00Z");
	private static final Duration TTL = Duration.ofSeconds(840);
	private static final URI URL = URI.create("http://storage.test/proddata/key?X-Amz-Signature=first");
	private static final URI NEW_URL = URI.create("http://storage.test/proddata/key?X-Amz-Signature=second");
	private static final byte[] CONTENT = "0123456789".getBytes(UTF_8);
	private static final List<String> REQUIRED_ACTIONS = List.of(
			"Accept the terms of use of access requirement 9603055", "Turn on two-factor authentication");

	@Mock
	private SynapseApi mockApi;
	@Mock
	private ObjectFetcher mockFetcher;

	private MutableClock clock;
	private DownloadCache cache;
	private SynapseBlobStore store;

	private EntityInfo project;
	private EntityInfo folder;
	private EntityInfo file;
	private EntityInfo fileVersion2;
	private FileHandleInfo fileHandle;
	private FileHandleInfo fileHandleVersion2;
	private List<PathElement> filePath;

	// The project's tree for listings, as Synapse lists it (by name):
	//   a/x.txt, a b.txt, data/participants.csv, data/raw/r1.csv, empty/, and syn999, a file named like an ID
	private ChildInfo folderA;
	private ChildInfo fileWithSpace;
	private ChildInfo folderData;
	private ChildInfo folderEmpty;
	private ChildInfo fileNamedLikeId;
	private ChildInfo fileX;
	private ChildInfo fileParticipants;
	private ChildInfo folderRaw;
	private ChildInfo fileR1;

	@BeforeEach
	public void before() {
		clock = new MutableClock(Instant.parse("2026-12-12T00:00:00Z"));
		cache = new DownloadCache(clock, TTL, 100);
		store = new SynapseBlobStore(mockApi, mockFetcher, cache, TOKEN);
		project = new EntityInfo(PROJECT_ID, EntityInfo.PROJECT, "Demo project", ROOT_ID, 1L, null, MODIFIED_ON);
		folder = new EntityInfo(FOLDER_ID, EntityInfo.FOLDER, "data", PROJECT_ID, 1L, null, MODIFIED_ON);
		file = new EntityInfo(FILE_ID, EntityInfo.FILE_ENTITY, "participants.csv", FOLDER_ID, 3L, FILE_HANDLE_ID,
				MODIFIED_ON);
		fileVersion2 = new EntityInfo(FILE_ID, EntityInfo.FILE_ENTITY, "participants.csv", FOLDER_ID, 2L,
				FILE_HANDLE_ID_V2, MODIFIED_ON_V2);
		fileHandle = new FileHandleInfo(FILE_HANDLE_ID, CONTENT.length, MD5, "text/csv", "participants.csv");
		fileHandleVersion2 = new FileHandleInfo(FILE_HANDLE_ID_V2, 4L, MD5_V2, "text/csv", "participants-old.csv");
		filePath = List.of(new PathElement(ROOT_ID, "root", EntityInfo.FOLDER),
				new PathElement(PROJECT_ID, "Demo project", EntityInfo.PROJECT),
				new PathElement(FOLDER_ID, "data", EntityInfo.FOLDER),
				new PathElement(FILE_ID, "participants.csv", EntityInfo.FILE_ENTITY));
		folderA = new ChildInfo("syn201", "a", EntityInfo.FOLDER, LISTED_ON);
		fileWithSpace = new ChildInfo("syn302", "a b.txt", EntityInfo.FILE_ENTITY, LISTED_ON);
		folderData = new ChildInfo(FOLDER_ID, "data", EntityInfo.FOLDER, LISTED_ON);
		folderEmpty = new ChildInfo("syn203", "empty", EntityInfo.FOLDER, LISTED_ON);
		fileNamedLikeId = new ChildInfo("syn303", "syn999", EntityInfo.FILE_ENTITY, LISTED_ON);
		fileX = new ChildInfo("syn301", "x.txt", EntityInfo.FILE_ENTITY, LISTED_ON);
		fileParticipants = new ChildInfo(FILE_ID, "participants.csv", EntityInfo.FILE_ENTITY, LISTED_ON);
		folderRaw = new ChildInfo("syn202", "raw", EntityInfo.FOLDER, LISTED_ON);
		fileR1 = new ChildInfo("syn304", "r1.csv", EntityInfo.FILE_ENTITY, LISTED_ON);
	}

	@Test
	public void testHeadBucketWithProject() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		HeadBucketResponse response = store.headBucket(headBucket(PROJECT_ID));
		assertEquals(HeadBucketResponse.builder().build(), response);
	}

	@Test
	public void testHeadBucketWithFolder() {
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(FOLDER_ID));
		});
		assertError(404, "NoSuchBucket", e);
	}

	@Test
	public void testHeadBucketWithNotFound() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenThrow(new SynapseApiException(404, "not found"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(PROJECT_ID));
		});
		assertError(404, "NoSuchBucket", e);
	}

	@Test
	public void testHeadBucketWithForbidden() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null))
				.thenThrow(new SynapseApiException(403, "You lack READ access to the requested entity."));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(PROJECT_ID));
		});
		assertError(403, "AccessDenied", e);
		assertTrue(errorMessage(e).contains("You lack READ access"));
	}

	@Test
	public void testHeadBucketWithUnauthorized() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenThrow(new SynapseApiException(401, "Invalid token"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(PROJECT_ID));
		});
		assertError(403, "AccessDenied", e);
		assertEquals(SynapseBlobStore.TOKEN_NOT_VALID_MESSAGE, errorMessage(e));
		assertFalse(e.getMessage().contains(TOKEN));
	}

	@Test
	public void testHeadBucketWithEmptyName() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(""));
		});
		assertError(404, "NoSuchBucket", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testHeadBucketWithSynapseUnreachable() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null))
				.thenThrow(new UncheckedIOException(new ConnectException("Connection refused")));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(PROJECT_ID));
		});
		assertError(503, "ServiceUnavailable", e);
	}

	@Test
	public void testBlobMetadataWithIdKey() {
		stubIdResolution();
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(FILE_ID, null));
		assertEquals(expectedHead(file, fileHandle), response);
		// a HEAD asks for no URL, so Synapse writes no download record
		verify(mockApi, never()).getDownloadUrl(anyString(), anyString(), anyString());
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testBlobMetadataWithIdKeyAndVersion() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, 2L)).thenReturn(fileVersion2);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenReturn(true);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 2L, FILE_HANDLE_ID_V2)).thenReturn(fileHandleVersion2);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(FILE_ID + ".2", null));
		assertEquals(expectedHead(fileVersion2, fileHandleVersion2), response);
	}

	@Test
	public void testBlobMetadataWithIdKeyAndSameVersionId() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, 2L)).thenReturn(fileVersion2);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenReturn(true);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 2L, FILE_HANDLE_ID_V2)).thenReturn(fileHandleVersion2);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(FILE_ID + ".2", "2"));
		assertEquals(expectedHead(fileVersion2, fileHandleVersion2), response);
	}

	@Test
	public void testBlobMetadataWithVersionMismatch() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID + ".2", "3"));
		});
		assertError(400, "InvalidArgument", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testBlobMetadataWithVersionIdNotANumber() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, "3HL4kqtJlcpXroDTDmJ"));
		});
		assertError(400, "InvalidArgument", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testBlobMetadataWithVersionIdZero() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, "0"));
		});
		assertError(400, "InvalidArgument", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testBlobMetadataWithNullVersionId() {
		stubIdResolution();
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(FILE_ID, SynapseBlobStore.NULL_VERSION_ID));
		assertEquals(expectedHead(file, fileHandle), response);
	}

	@Test
	public void testBlobMetadataWithVersionIdNotFound() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, 7L)).thenThrow(new SynapseApiException(404, "no version 7"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, "7"));
		});
		assertError(404, "NoSuchVersion", e);
		verify(mockApi, never()).canDownload(any(), anyString());
	}

	@Test
	public void testBlobMetadataWithFileInOtherProject() {
		when(mockApi.getEntityPath(TOKEN, FILE_ID)).thenReturn(List.of(new PathElement(ROOT_ID, "root",
				EntityInfo.FOLDER), new PathElement("syn999", "Other project", EntityInfo.PROJECT),
				new PathElement(FILE_ID, "participants.csv", EntityInfo.FILE_ENTITY)));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(404, "NoSuchKey", e);
		verify(mockApi, never()).getEntity(any(), anyString(), any());
		verify(mockApi, never()).canDownload(any(), anyString());
	}

	@Test
	public void testBlobMetadataWithIdKeyForbidden() {
		when(mockApi.getEntityPath(TOKEN, FILE_ID)).thenThrow(new SynapseApiException(403, "no READ"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(403, "AccessDenied", e);
		verify(mockApi, never()).getEntity(any(), anyString(), any());
	}

	@Test
	public void testBlobMetadataWithPathKey() {
		stubPathResolution();
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(PATH_KEY, null));
		assertEquals(expectedHead(file, fileHandle), response);
	}

	@Test
	public void testBlobMetadataWithPathKeyResolvedBefore() {
		stubPathResolution();
		stubHead(file, fileHandle);
		store.blobMetadata(headObject(PATH_KEY, null));
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(PATH_KEY, null));
		assertEquals(expectedHead(file, fileHandle), response);
		verify(mockApi, times(1)).getEntity(TOKEN, PROJECT_ID, null);
		verify(mockApi, times(1)).lookupChild(TOKEN, PROJECT_ID, "data");
		verify(mockApi, times(1)).lookupChild(TOKEN, FOLDER_ID, "participants.csv");
		verify(mockApi, times(2)).canDownload(TOKEN, FILE_ID);
	}

	@Test
	public void testBlobMetadataWithMissingName() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenReturn(Optional.of(FOLDER_ID));
		when(mockApi.lookupChild(TOKEN, FOLDER_ID, "missing.csv")).thenReturn(Optional.empty());
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject("data/missing.csv", null));
		});
		assertError(404, "NoSuchKey", e);
		// only the bucket's project was read
		verify(mockApi, times(1)).getEntity(any(), anyString(), any());
		verify(mockApi, never()).canDownload(any(), anyString());
		assertEquals(Optional.empty(), cache.getEntityId(DownloadCache.tokenKey(TOKEN), PROJECT_ID,
				"data/missing.csv"));
	}

	@Test
	public void testBlobMetadataWithEmptyName() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject("data//participants.csv", null));
		});
		assertError(404, "NoSuchKey", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testBlobMetadataWithTrailingSlash() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject("data/", null));
		});
		assertError(404, "NoSuchKey", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testBlobMetadataWithPathKeyInFolderBucket() {
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(HeadObjectRequest.builder().bucket(FOLDER_ID).key("participants.csv").build());
		});
		assertError(404, "NoSuchBucket", e);
		verify(mockApi, never()).lookupChild(any(), anyString(), anyString());
	}

	@Test
	public void testBlobMetadataWithFolder() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenReturn(Optional.of(FOLDER_ID));
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject("data", null));
		});
		assertError(404, "NoSuchKey", e);
		verify(mockApi, never()).canDownload(any(), anyString());
		verify(mockApi, never()).getFileHandle(any(), anyString(), any(), anyString());
	}

	@Test
	public void testBlobMetadataWithLookupForbidden() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenThrow(new SynapseApiException(403, "no READ"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(PATH_KEY, null));
		});
		assertError(403, "AccessDenied", e);
		verify(mockApi, never()).lookupChild(TOKEN, FOLDER_ID, "participants.csv");
		verify(mockApi, never()).getEntity(TOKEN, FILE_ID, null);
	}

	@Test
	public void testBlobMetadataWithDownloadDenied() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenReturn(false);
		when(mockApi.getRequiredDownloadActions(TOKEN, FILE_ID)).thenReturn(REQUIRED_ACTIONS);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(403, "AccessDenied", e);
		assertEquals("Synapse does not let you download syn300. First: Accept the terms of use of access requirement"
				+ " 9603055; Turn on two-factor authentication", errorMessage(e));
		verify(mockApi, never()).getFileHandle(any(), anyString(), any(), anyString());
		verify(mockApi, never()).getDownloadUrl(any(), anyString(), anyString());
	}

	@Test
	public void testBlobMetadataWithDownloadDeniedAndActionsUnavailable() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenReturn(false);
		when(mockApi.getRequiredDownloadActions(TOKEN, FILE_ID)).thenThrow(new SynapseApiException(500, "oops"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(403, "AccessDenied", e);
		assertEquals("Synapse does not let you download syn300", errorMessage(e));
		verify(mockApi, never()).getFileHandle(any(), anyString(), any(), anyString());
	}

	@Test
	public void testBlobMetadataWithUnauthorized() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenThrow(new SynapseApiException(401, "The token has expired"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(403, "AccessDenied", e);
		assertEquals(SynapseBlobStore.TOKEN_NOT_VALID_MESSAGE, errorMessage(e));
		assertFalse(e.getMessage().contains(TOKEN));
		verify(mockApi, never()).getFileHandle(any(), anyString(), any(), anyString());
	}

	@Test
	public void testBlobMetadataWithSynapseUnreachable() {
		when(mockApi.getEntityPath(TOKEN, FILE_ID))
				.thenThrow(new UncheckedIOException(new IOException("request timed out")));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(503, "ServiceUnavailable", e);
		verify(mockApi, never()).getEntity(any(), anyString(), any());
	}

	@Test
	public void testBlobMetadataWithSynapseError() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenThrow(new SynapseApiException(503, "down for maintenance"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(503, "ServiceUnavailable", e);
		verify(mockApi, never()).canDownload(any(), anyString());
	}

	@Test
	public void testGetBlobWithFullRead() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).build())) {
			assertEquals(expectedGet(CONTENT.length, null), blob.response());
			assertArrayEquals(CONTENT, blob.readAllBytes());
		}
	}

	@Test
	public void testGetBlobWithRange() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, "bytes=2-5")).thenReturn(fetched(206, 4, "bytes 2-5/10", "2345".getBytes(UTF_8)));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).range("bytes=2-5")
				.build())) {
			assertEquals(expectedGet(4L, "bytes 2-5/10"), blob.response());
			assertArrayEquals("2345".getBytes(UTF_8), blob.readAllBytes());
		}
	}

	@Test
	public void testGetBlobWithRangeAndNoContentLength() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, "bytes=2-5")).thenReturn(fetched(206, -1, "bytes 2-5/10", "2345".getBytes(UTF_8)));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).range("bytes=2-5")
				.build())) {
			assertEquals(4L, blob.response().contentLength());
		}
	}

	@Test
	public void testGetBlobWithVersion() throws IOException {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, 2L)).thenReturn(fileVersion2);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 2L, FILE_HANDLE_ID_V2)).thenReturn(fileHandleVersion2);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID_V2, FILE_ID)).thenReturn(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, 4, null, "abcd".getBytes(UTF_8)));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).versionId("2").build())) {
			assertEquals("2", blob.response().versionId());
			assertEquals("\"" + MD5_V2 + "\"", blob.response().eTag());
			assertEquals(MODIFIED_ON_V2, blob.response().lastModified());
		}
	}

	@Test
	public void testGetBlobWithCachedDownload() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, "bytes=0-4")).thenReturn(fetched(206, 5, "bytes 0-4/10", "01234".getBytes(UTF_8)));
		when(mockFetcher.get(URL, "bytes=5-9")).thenReturn(fetched(206, 5, "bytes 5-9/10", "56789".getBytes(UTF_8)));
		store.getBlob(getObject(FILE_ID).range("bytes=0-4").build()).close();
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).range("bytes=5-9")
				.build())) {
			assertArrayEquals("56789".getBytes(UTF_8), blob.readAllBytes());
		}
		// one URL, so one download record, for both ranges
		verify(mockApi, times(1)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
		verify(mockApi, times(1)).getEntityPath(TOKEN, FILE_ID);
		verify(mockApi, times(1)).getEntity(TOKEN, FILE_ID, null);
		verify(mockApi, times(1)).getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID);
	}

	@Test
	public void testGetBlobWithExpiredDownload() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT),
				fetched(200, CONTENT.length, null, CONTENT));
		store.getBlob(getObject(FILE_ID).build()).close();
		clock.advance(TTL);
		// call under test
		store.getBlob(getObject(FILE_ID).build()).close();
		verify(mockApi, times(2)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
	}

	@Test
	public void testGetBlobWithStorageForbiddenOnce() throws IOException {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID)).thenReturn(URL, NEW_URL);
		TrackedStream refusal = new TrackedStream("<Error><Code>AccessDenied</Code></Error>".getBytes(UTF_8));
		when(mockFetcher.get(URL, null)).thenReturn(new FetchedObject(403, -1, null, "application/xml", refusal));
		when(mockFetcher.get(NEW_URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).build())) {
			assertArrayEquals(CONTENT, blob.readAllBytes());
		}
		assertTrue(refusal.closed);
		verify(mockApi, times(2)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
		verify(mockFetcher, times(1)).get(URL, null);
		verify(mockFetcher, times(1)).get(NEW_URL, null);
		assertEquals(NEW_URL, cache.getDownload(DownloadCache.tokenKey(TOKEN), FILE_ID, null).get().url());
	}

	@Test
	public void testGetBlobWithStorageForbiddenTwice() throws IOException {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID)).thenReturn(URL, NEW_URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(403, 0, null, new byte[0]));
		when(mockFetcher.get(NEW_URL, null)).thenReturn(fetched(403, 0, null, new byte[0]));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(403, "AccessDenied", e);
		// a new URL once, no more
		verify(mockApi, times(2)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
		verify(mockFetcher, times(2)).get(any(URI.class), any());
	}

	@Test
	public void testGetBlobWithRangeNotSatisfiable() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, "bytes=20-30")).thenReturn(fetched(416, 0, null, new byte[0]));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).range("bytes=20-30").build());
		});
		assertError(416, "InvalidRange", e);
		verify(mockApi, times(1)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
	}

	@Test
	public void testGetBlobWithStorageUnavailable() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(503, 0, null, new byte[0]));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(503, "ServiceUnavailable", e);
		verify(mockApi, times(1)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
	}

	@Test
	public void testGetBlobWithStorageNotFound() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(404, 0, null, new byte[0]));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(404, "NoSuchKey", e);
		verify(mockApi, times(1)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
	}

	@Test
	public void testGetBlobWithStorageUnreachable() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenThrow(new ConnectException("Connection refused"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(503, "ServiceUnavailable", e);
		verify(mockApi, times(1)).getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID);
	}

	@Test
	public void testGetBlobWithSynapseUnreachable() throws IOException {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID))
				.thenThrow(new UncheckedIOException(new IOException("request timed out")));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(503, "ServiceUnavailable", e);
		verifyNoInteractions(mockFetcher);
		assertEquals(Optional.empty(), cache.getDownload(DownloadCache.tokenKey(TOKEN), FILE_ID, null));
	}

	@Test
	public void testGetBlobWithDownloadUrlForbidden() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID))
				.thenThrow(new SynapseApiException(403, "There are unmet access requirements"));
		when(mockApi.getRequiredDownloadActions(TOKEN, FILE_ID)).thenReturn(REQUIRED_ACTIONS);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(403, "AccessDenied", e);
		assertEquals("Synapse does not let you download syn300: There are unmet access requirements. First: Accept"
				+ " the terms of use of access requirement 9603055; Turn on two-factor authentication",
				errorMessage(e));
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithFileHandleForbidden() {
		stubIdResolution();
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenThrow(new SynapseApiException(403,
				"There are unmet access requirements that must be met to read content in the requested container."));
		when(mockApi.getRequiredDownloadActions(TOKEN, FILE_ID)).thenReturn(REQUIRED_ACTIONS);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).build());
		});
		assertError(403, "AccessDenied", e);
		assertEquals("Synapse does not let you download syn300: There are unmet access requirements that must be met"
				+ " to read content in the requested container. First: Accept the terms of use of access requirement"
				+ " 9603055; Turn on two-factor authentication", errorMessage(e));
		verify(mockApi, never()).getDownloadUrl(any(), anyString(), anyString());
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithFolder() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenReturn(Optional.of(FOLDER_ID));
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject("data").build());
		});
		assertError(404, "NoSuchKey", e);
		verify(mockApi, never()).getDownloadUrl(any(), anyString(), anyString());
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithIfMatchHolding() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID).ifMatch(MD5).build())) {
			assertArrayEquals(CONTENT, blob.readAllBytes());
		}
	}

	@Test
	public void testGetBlobWithIfMatchFailing() {
		stubIdResolution();
		stubDownload(URL);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).ifMatch("\"" + MD5_V2 + "\"").build());
		});
		assertError(412, "PreconditionFailed", e);
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithIfNoneMatchMatching() {
		stubIdResolution();
		stubDownload(URL);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).ifNoneMatch(ETAG).build());
		});
		// a bare 304, which s3proxy sends as it stands, with the ETag
		assertEquals(304, e.statusCode());
		assertNull(S3Exceptions.errorCode(e));
		assertEquals(Optional.of(ETAG), S3Exceptions.httpResponse(e).firstMatchingHeader("ETag"));
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithIfNoneMatchNotMatching() throws IOException {
		stubIdResolution();
		stubDownload(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = store.getBlob(getObject(FILE_ID)
				.ifNoneMatch("\"" + MD5_V2 + "\"").build())) {
			assertArrayEquals(CONTENT, blob.readAllBytes());
		}
	}

	@Test
	public void testGetBlobWithIfModifiedSinceNotModified() {
		stubIdResolution();
		stubDownload(URL);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test, at the whole second of the modification
			store.getBlob(getObject(FILE_ID).ifModifiedSince(Instant.parse("2026-11-02T10:15:30Z")).build());
		});
		assertEquals(304, e.statusCode());
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithIfUnmodifiedSinceFailing() {
		stubIdResolution();
		stubDownload(URL);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getBlob(getObject(FILE_ID).ifUnmodifiedSince(Instant.parse("2026-11-02T10:15:29Z")).build());
		});
		assertError(412, "PreconditionFailed", e);
		verifyNoInteractions(mockFetcher);
	}

	@Test
	public void testGetBlobWithAnonymousCaller() throws IOException {
		SynapseBlobStore anonymous = new SynapseBlobStore(mockApi, mockFetcher, cache, null);
		when(mockApi.getEntityPath(null, FILE_ID)).thenReturn(filePath);
		when(mockApi.getEntity(null, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(null, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(null, FILE_HANDLE_ID, FILE_ID)).thenReturn(URL);
		when(mockFetcher.get(URL, null)).thenReturn(fetched(200, CONTENT.length, null, CONTENT));
		// call under test
		try (ResponseInputStream<GetObjectResponse> blob = anonymous.getBlob(getObject(FILE_ID).build())) {
			assertArrayEquals(CONTENT, blob.readAllBytes());
		}
		assertEquals(URL, cache.getDownload(DownloadCache.ANONYMOUS, FILE_ID, null).get().url());
		assertEquals(Optional.empty(), cache.getDownload(DownloadCache.tokenKey(TOKEN), FILE_ID, null));
	}

	@Test
	public void testBlobMetadataWithAnonymousCallerDenied() {
		SynapseBlobStore anonymous = new SynapseBlobStore(mockApi, mockFetcher, cache, null);
		when(mockApi.getEntityPath(null, FILE_ID)).thenReturn(filePath);
		when(mockApi.getEntity(null, FILE_ID, null)).thenReturn(file);
		when(mockApi.canDownload(null, FILE_ID)).thenReturn(false);
		when(mockApi.getRequiredDownloadActions(null, FILE_ID)).thenReturn(List.of("Sign in"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			anonymous.blobMetadata(headObject(FILE_ID, null));
		});
		assertError(403, "AccessDenied", e);
		assertEquals("Synapse does not let you download syn300. First: Sign in", errorMessage(e));
		verify(mockApi, never()).getFileHandle(any(), anyString(), any(), anyString());
	}

	@Test
	public void testGetContainerAccessWithAnonymousCaller() {
		SynapseBlobStore anonymous = new SynapseBlobStore(mockApi, mockFetcher, cache, null);
		// call under test
		assertEquals(BucketCannedACL.PUBLIC_READ, anonymous.getContainerAccess(PROJECT_ID));
		assertEquals(ObjectCannedACL.PUBLIC_READ, anonymous.getBlobAccess(PROJECT_ID, PATH_KEY));
		assertEquals(ObjectCannedACL.PUBLIC_READ, anonymous.getBlobAccess(PROJECT_ID, FILE_ID, "2"));
		// Synapse judges each read, not these answers
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testGetContainerAccessWithSignedInCaller() {
		// call under test
		assertEquals(BucketCannedACL.PRIVATE, store.getContainerAccess(PROJECT_ID));
		assertEquals(ObjectCannedACL.PRIVATE, store.getBlobAccess(PROJECT_ID, PATH_KEY));
		assertEquals(ObjectCannedACL.PRIVATE, store.getBlobAccess(PROJECT_ID, FILE_ID, "2"));
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testGetContainerAccessWithEmptyBucket() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.getContainerAccess("");
		});
		assertError(404, "NoSuchBucket", e);
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testGetContainerAccessWithNamedBucket() {
		// call under test
		assertEquals(BucketCannedACL.PRIVATE, store.getContainerAccess(ALIAS));
		// an alias or name is looked up when a request reads through it, not here
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testSupportsVersioning() {
		// call under test
		assertTrue(store.supportsVersioning());
	}

	@Test
	public void testPutBlobWithAnyRequest() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.putBlob(PutObjectRequest.builder().bucket(PROJECT_ID).key(PATH_KEY).contentLength(1L).build(),
					new ByteArrayInputStream(new byte[] { 1 }));
		});
		assertError(501, "NotImplemented", e);
		assertEquals(SynapseBlobStore.NOT_IMPLEMENTED_MESSAGE, errorMessage(e));
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testHeadBucketWithAlias() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		HeadBucketResponse response = store.headBucket(headBucket(ALIAS));
		assertEquals(HeadBucketResponse.builder().build(), response);
		verify(mockApi, never()).lookupChild(any(), any(), anyString());
	}

	@Test
	public void testHeadBucketWithProjectName() {
		when(mockApi.lookupChild(TOKEN, null, PROJECT_NAME)).thenReturn(Optional.of(PROJECT_ID));
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		HeadBucketResponse response = store.headBucket(headBucket(PROJECT_NAME));
		assertEquals(HeadBucketResponse.builder().build(), response);
		// no alias has a hyphen, so Synapse is not asked for one
		verify(mockApi, never()).getEntityIdForAlias(any(), anyString());
	}

	@Test
	public void testHeadBucketWithProjectNameShapedLikeAlias() {
		when(mockApi.getEntityIdForAlias(TOKEN, "DemoProject")).thenReturn(Optional.empty());
		when(mockApi.lookupChild(TOKEN, null, "DemoProject")).thenReturn(Optional.of(PROJECT_ID));
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		HeadBucketResponse response = store.headBucket(headBucket("DemoProject"));
		assertEquals(HeadBucketResponse.builder().build(), response);
	}

	@Test
	public void testHeadBucketWithAliasOfFolder() {
		when(mockApi.getEntityIdForAlias(TOKEN, "demo_folder")).thenReturn(Optional.of(FOLDER_ID));
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket("demo_folder"));
		});
		assertError(404, "NoSuchBucket", e);
		// the detail is logged; the client gets S3's own message
		assertTrue(e.getMessage().contains("demo_folder (" + FOLDER_ID + ") is not a project"));
	}

	@Test
	public void testHeadBucketWithUnknownName() {
		when(mockApi.lookupChild(TOKEN, null, "my-bucket")).thenReturn(Optional.empty());
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket("my-bucket"));
		});
		assertError(404, "NoSuchBucket", e);
		assertTrue(e.getMessage().contains("No project has the ID, alias or name my-bucket"));
		verify(mockApi, never()).getEntity(any(), anyString(), any());
	}

	@Test
	public void testHeadBucketWithProjectNameForbidden() {
		when(mockApi.lookupChild(TOKEN, null, PROJECT_NAME))
				.thenThrow(new SynapseApiException(403, "Lack of READ permission on the requested entity."));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(PROJECT_NAME));
		});
		assertError(403, "AccessDenied", e);
		assertTrue(errorMessage(e).contains("Lack of READ permission"));
		verify(mockApi, never()).getEntity(any(), anyString(), any());
	}

	@Test
	public void testHeadBucketWithAliasLookupUnreachable() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS))
				.thenThrow(new UncheckedIOException(new ConnectException("Connection refused")));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.headBucket(headBucket(ALIAS));
		});
		assertError(503, "ServiceUnavailable", e);
	}

	@Test
	public void testBlobMetadataWithPathKeyInAliasBucket() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		stubPathResolution();
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(
				HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		assertEquals(expectedHead(file, fileHandle), response);
	}

	@Test
	public void testBlobMetadataWithAliasBucketResolvedBefore() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		stubPathResolution();
		stubHead(file, fileHandle);
		store.blobMetadata(HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		// call under test
		HeadObjectResponse response = store.blobMetadata(
				HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		assertEquals(expectedHead(file, fileHandle), response);
		verify(mockApi, times(1)).getEntityIdForAlias(TOKEN, ALIAS);
		verify(mockApi, times(1)).lookupChild(TOKEN, PROJECT_ID, "data");
	}

	@Test
	public void testBlobMetadataWithAliasBucketAfterExpiry() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		stubPathResolution();
		stubHead(file, fileHandle);
		store.blobMetadata(HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		clock.advance(TTL);
		// call under test
		store.blobMetadata(HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		// a changed alias names another project within one cache lifetime
		verify(mockApi, times(2)).getEntityIdForAlias(TOKEN, ALIAS);
	}

	@Test
	public void testBlobMetadataWithPathKeyByIdAfterAlias() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		stubPathResolution();
		stubHead(file, fileHandle);
		store.blobMetadata(HeadObjectRequest.builder().bucket(ALIAS).key(PATH_KEY).build());
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(PATH_KEY, null));
		assertEquals(expectedHead(file, fileHandle), response);
		// the bucket's ID and alias share the path's entry
		verify(mockApi, times(1)).lookupChild(TOKEN, PROJECT_ID, "data");
	}

	@Test
	public void testBlobMetadataWithIdKeyInNamedBucket() {
		when(mockApi.lookupChild(TOKEN, null, PROJECT_NAME)).thenReturn(Optional.of(PROJECT_ID));
		stubIdResolution();
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(
				HeadObjectRequest.builder().bucket(PROJECT_NAME).key(FILE_ID).build());
		assertEquals(expectedHead(file, fileHandle), response);
	}

	@Test
	public void testBlobMetadataWithIdKeyInOtherNamedProject() {
		when(mockApi.lookupChild(TOKEN, null, PROJECT_NAME)).thenReturn(Optional.of("syn999"));
		stubIdResolution();
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.blobMetadata(HeadObjectRequest.builder().bucket(PROJECT_NAME).key(FILE_ID).build());
		});
		assertError(404, "NoSuchKey", e);
		assertTrue(e.getMessage().contains(FILE_ID + " is not in " + PROJECT_NAME + " (syn999)"));
		verify(mockApi, never()).canDownload(any(), anyString());
	}

	@Test
	public void testListWithDelimiterAtTop() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubListedHandle(fileWithSpace);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.contents(listed("a b.txt", fileWithSpace))
				.commonPrefixes(commonPrefix("a/"), commonPrefix("data/"), commonPrefix("empty/"))
				.keyCount(4)
				.isTruncated(false)
				.build(), response);
		// the folders are rolled up, not walked; a file named like an ID is reached by its ID only
		verify(mockApi, never()).getChildren(any(), eqNot(PROJECT_ID), any());
		verify(mockApi, never()).getDataFileHandle(TOKEN, fileNamedLikeId.id());
	}

	@Test
	public void testListWithRecursion() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubWholeTree();
		stubListedHandle(fileWithSpace);
		stubListedHandle(fileX);
		stubListedHandle(fileParticipants);
		stubListedHandle(fileR1);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", null).build());
		// in S3's order: "a b.txt" before "a/x.txt", as a space comes before a slash
		assertEquals(expectedListing(PROJECT_ID, "", null, 1000)
				.contents(listed("a b.txt", fileWithSpace), listed("a/x.txt", fileX),
						listed("data/participants.csv", fileParticipants), listed("data/raw/r1.csv", fileR1))
				.keyCount(4)
				.isTruncated(false)
				.build(), response);
		verify(mockApi, never()).getDataFileHandle(TOKEN, fileNamedLikeId.id());
	}

	@Test
	public void testListWithDelimiterAndMaxKeys() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubListedHandle(fileWithSpace);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").maxKeys(2).build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 2)
				.contents(listed("a b.txt", fileWithSpace))
				.commonPrefixes(commonPrefix("a/"))
				.keyCount(2)
				.isTruncated(true)
				.nextContinuationToken("a/")
				.build(), response);
	}

	@Test
	public void testListWithDelimiterAndContinuationToken() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").continuationToken("a/").build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.commonPrefixes(commonPrefix("data/"), commonPrefix("empty/"))
				.keyCount(2)
				.continuationToken("a/")
				.isTruncated(false)
				.build(), response);
		verify(mockApi, never()).getDataFileHandle(any(), anyString());
	}

	@Test
	public void testListWithRecursionAndMaxKeys() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubChildren(folderA.id(), fileX);
		// the walk looks one key past the page, to know another follows
		stubChildren(FOLDER_ID, fileParticipants, folderRaw);
		stubListedHandle(fileWithSpace);
		stubListedHandle(fileX);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", null).maxKeys(2).build());
		assertEquals(expectedListing(PROJECT_ID, "", null, 2)
				.contents(listed("a b.txt", fileWithSpace), listed("a/x.txt", fileX))
				.keyCount(2)
				.isTruncated(true)
				.nextContinuationToken("a/x.txt")
				.build(), response);
		verify(mockApi, never()).getDataFileHandle(TOKEN, FILE_ID);
	}

	@Test
	public void testListWithRecursionAndContinuationTokenInsideFolder() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubWholeTree();
		stubListedHandle(fileParticipants);
		stubListedHandle(fileR1);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", null).continuationToken("a/x.txt").build());
		assertEquals(expectedListing(PROJECT_ID, "", null, 1000)
				.contents(listed("data/participants.csv", fileParticipants), listed("data/raw/r1.csv", fileR1))
				.keyCount(2)
				.continuationToken("a/x.txt")
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithRecursionAndContinuationTokenPastFolder() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubChildren(FOLDER_ID, fileParticipants, folderRaw);
		stubChildren(folderRaw.id(), fileR1);
		stubChildren(folderEmpty.id());
		stubListedHandle(fileR1);
		// call under test
		ListObjectsV2Response response = store.list(
				listRequest("", null).continuationToken("data/participants.csv").build());
		assertEquals(expectedListing(PROJECT_ID, "", null, 1000)
				.contents(listed("data/raw/r1.csv", fileR1))
				.keyCount(1)
				.continuationToken("data/participants.csv")
				.isTruncated(false)
				.build(), response);
		// every key in "a/" comes before the token, so the folder is not listed again
		verify(mockApi, never()).getChildren(TOKEN, folderA.id(), null);
	}

	@Test
	public void testListWithStartAfter() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").startAfter("data/").build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.commonPrefixes(commonPrefix("empty/"))
				.keyCount(1)
				.startAfter("data/")
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithFolderPrefix() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenReturn(Optional.of(FOLDER_ID));
		stubChildren(FOLDER_ID, fileParticipants, folderRaw);
		stubListedHandle(fileParticipants);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("data/", "/").build());
		assertEquals(expectedListing(PROJECT_ID, "data/", "/", 1000)
				.contents(listed("data/participants.csv", fileParticipants))
				.commonPrefixes(commonPrefix("data/raw/"))
				.keyCount(2)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithPartialNamePrefix() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubListedHandle(fileWithSpace);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("a", "/").build());
		assertEquals(expectedListing(PROJECT_ID, "a", "/", 1000)
				.contents(listed("a b.txt", fileWithSpace))
				.commonPrefixes(commonPrefix("a/"))
				.keyCount(2)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithMissingFolderPrefix() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "nope")).thenReturn(Optional.empty());
		// call under test
		ListObjectsV2Response response = store.list(listRequest("nope/sub", "/").build());
		// S3 lists nothing, rather than an error, for a prefix nothing has
		assertEquals(expectedListing(PROJECT_ID, "nope/sub", "/", 1000)
				.keyCount(0)
				.isTruncated(false)
				.build(), response);
		verify(mockApi, never()).getChildren(any(), anyString(), any());
	}

	@Test
	public void testListWithEmptyNameInPrefix() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("data//", null).build());
		assertEquals(expectedListing(PROJECT_ID, "data//", null, 1000)
				.keyCount(0)
				.isTruncated(false)
				.build(), response);
		verify(mockApi, never()).lookupChild(any(), any(), anyString());
	}

	@Test
	public void testListWithMaxKeysZero() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").maxKeys(0).build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 0)
				.keyCount(0)
				.isTruncated(false)
				.build(), response);
		verify(mockApi, never()).getChildren(any(), anyString(), any());
	}

	@Test
	public void testListWithMaxKeysAboveS3Limit() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").maxKeys(5000).build());
		assertEquals(1000, response.maxKeys());
	}

	@Test
	public void testListWithChildrenOverPages() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.getChildren(TOKEN, PROJECT_ID, null)).thenReturn(new ChildrenPage(List.of(folderA), "50a50"));
		when(mockApi.getChildren(TOKEN, PROJECT_ID, "50a50"))
				.thenReturn(new ChildrenPage(List.of(fileWithSpace), null));
		stubListedHandle(fileWithSpace);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.contents(listed("a b.txt", fileWithSpace))
				.commonPrefixes(commonPrefix("a/"))
				.keyCount(2)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithFileGoneSinceListed() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, fileWithSpace, folderData);
		when(mockApi.getDataFileHandle(TOKEN, fileWithSpace.id())).thenThrow(new SynapseApiException(404, "gone"));
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").build());
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.commonPrefixes(commonPrefix("data/"))
				.keyCount(1)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithFileHandleWithheld() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, fileWithSpace, fileParticipants);
		when(mockApi.getDataFileHandle(TOKEN, fileWithSpace.id())).thenThrow(new SynapseApiException(403,
				"There are unmet access requirements that must be met to read content in the requested container."));
		stubListedHandle(fileParticipants);
		// call under test
		ListObjectsV2Response response = store.list(listRequest("", "/").build());
		// the caller sees the file, as in the web client, but not its size or MD5
		S3Object withheld = S3Object.builder()
				.key("a b.txt")
				.lastModified(LISTED_ON)
				.size(0L)
				.storageClass(ObjectStorageClass.STANDARD)
				.build();
		assertEquals(expectedListing(PROJECT_ID, "", "/", 1000)
				.contents(withheld, listed("participants.csv", fileParticipants))
				.keyCount(2)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithFileHandleUnauthorized() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, fileWithSpace);
		when(mockApi.getDataFileHandle(TOKEN, fileWithSpace.id()))
				.thenThrow(new SynapseApiException(401, "Invalid token"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(listRequest("", "/").build());
		});
		assertError(403, "AccessDenied", e);
		assertEquals(SynapseBlobStore.TOKEN_NOT_VALID_MESSAGE, errorMessage(e));
	}

	@Test
	public void testListWithChildrenForbidden() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.getChildren(TOKEN, PROJECT_ID, null))
				.thenThrow(new SynapseApiException(403, "You lack READ access to the requested entity."));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(listRequest("", "/").build());
		});
		assertError(403, "AccessDenied", e);
		verify(mockApi, never()).getDataFileHandle(any(), anyString());
	}

	@Test
	public void testListWithSynapseUnreachable() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.getChildren(TOKEN, PROJECT_ID, null))
				.thenThrow(new UncheckedIOException(new ConnectException("Connection refused")));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(listRequest("", "/").build());
		});
		assertError(503, "ServiceUnavailable", e);
	}

	@Test
	public void testListWithFolderBucket() {
		when(mockApi.getEntity(TOKEN, FOLDER_ID, null)).thenReturn(folder);
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(ListObjectsV2Request.builder().bucket(FOLDER_ID).build());
		});
		assertError(404, "NoSuchBucket", e);
		verify(mockApi, never()).getChildren(any(), anyString(), any());
	}

	@Test
	public void testListWithOtherDelimiter() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list(listRequest("", "|").build());
		});
		assertError(501, "NotImplemented", e);
		assertEquals(SynapseBlobStore.DELIMITER_NOT_IMPLEMENTED_MESSAGE, errorMessage(e));
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testListWithAliasBucket() {
		when(mockApi.getEntityIdForAlias(TOKEN, ALIAS)).thenReturn(Optional.of(PROJECT_ID));
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, fileWithSpace);
		stubListedHandle(fileWithSpace);
		// call under test
		ListObjectsV2Response response = store.list(
				ListObjectsV2Request.builder().bucket(ALIAS).delimiter("/").build());
		assertEquals(expectedListing(ALIAS, "", "/", 1000)
				.contents(listed("a b.txt", fileWithSpace))
				.keyCount(1)
				.isTruncated(false)
				.build(), response);
	}

	@Test
	public void testListWithAnonymousCaller() {
		SynapseBlobStore anonymous = new SynapseBlobStore(mockApi, mockFetcher, cache, null);
		when(mockApi.getEntity(null, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.getChildren(null, PROJECT_ID, null)).thenReturn(new ChildrenPage(List.of(fileWithSpace), null));
		when(mockApi.getDataFileHandle(null, fileWithSpace.id())).thenReturn(listedHandle(fileWithSpace));
		// call under test
		ListObjectsV2Response response = anonymous.list(listRequest("", "/").build());
		assertEquals(List.of(listed("a b.txt", fileWithSpace)), response.contents());
	}

	@Test
	public void testBlobMetadataWithKeyJustListed() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		stubChildren(PROJECT_ID, folderData);
		stubChildren(FOLDER_ID, fileParticipants);
		when(mockApi.getDataFileHandle(TOKEN, FILE_ID)).thenReturn(fileHandle);
		store.list(listRequest("", null).build());
		stubHead(file, fileHandle);
		// call under test
		HeadObjectResponse response = store.blobMetadata(headObject(PATH_KEY, null));
		assertEquals(expectedHead(file, fileHandle), response);
		// the listing already named the file: no lookups, and the project checked once, by the listing
		verify(mockApi, never()).lookupChild(any(), any(), anyString());
		verify(mockApi, times(1)).getEntity(TOKEN, PROJECT_ID, null);
	}

	@Test
	public void testListWithNoBucket() {
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			store.list();
		});
		assertError(501, "NotImplemented", e);
		verifyNoInteractions(mockApi, mockFetcher);
	}

	private void stubChildren(String parentId, ChildInfo... children) {
		when(mockApi.getChildren(TOKEN, parentId, null)).thenReturn(new ChildrenPage(List.of(children), null));
	}

	private void stubWholeTree() {
		stubChildren(PROJECT_ID, folderA, fileWithSpace, folderData, folderEmpty, fileNamedLikeId);
		stubChildren(folderA.id(), fileX);
		stubChildren(FOLDER_ID, fileParticipants, folderRaw);
		stubChildren(folderRaw.id(), fileR1);
		stubChildren(folderEmpty.id());
	}

	private void stubListedHandle(ChildInfo child) {
		when(mockApi.getDataFileHandle(TOKEN, child.id())).thenReturn(listedHandle(child));
	}

	private static FileHandleInfo listedHandle(ChildInfo child) {
		return new FileHandleInfo("fh-" + child.id(), LISTED_SIZE, "md5-" + child.id(), "text/plain", child.name());
	}

	private static S3Object listed(String key, ChildInfo child) {
		return S3Object.builder()
				.key(key)
				.lastModified(child.modifiedOn())
				.eTag("\"md5-" + child.id() + "\"")
				.size(LISTED_SIZE)
				.storageClass(ObjectStorageClass.STANDARD)
				.build();
	}

	private static CommonPrefix commonPrefix(String prefix) {
		return CommonPrefix.builder().prefix(prefix).build();
	}

	private static ListObjectsV2Request.Builder listRequest(String prefix, String delimiter) {
		return ListObjectsV2Request.builder().bucket(PROJECT_ID).prefix(prefix).delimiter(delimiter);
	}

	/** The listing's echo of the request, with no contents or common prefixes yet. */
	private static ListObjectsV2Response.Builder expectedListing(String bucket, String prefix, String delimiter,
			int maxKeys) {
		return ListObjectsV2Response.builder()
				.name(bucket)
				.prefix(prefix)
				.delimiter(delimiter)
				.maxKeys(maxKeys)
				.contents(List.of())
				.commonPrefixes(List.of());
	}

	private static String eqNot(String value) {
		return argThat(argument -> !value.equals(argument));
	}

	private void stubIdResolution() {
		when(mockApi.getEntityPath(TOKEN, FILE_ID)).thenReturn(filePath);
	}

	private void stubPathResolution() {
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		when(mockApi.lookupChild(TOKEN, PROJECT_ID, "data")).thenReturn(Optional.of(FOLDER_ID));
		when(mockApi.lookupChild(TOKEN, FOLDER_ID, "participants.csv")).thenReturn(Optional.of(FILE_ID));
	}

	private void stubHead(EntityInfo entity, FileHandleInfo handle) {
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(entity);
		when(mockApi.canDownload(TOKEN, FILE_ID)).thenReturn(true);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, entity.versionNumber(), entity.dataFileHandleId()))
				.thenReturn(handle);
	}

	private void stubDownload(URI url) {
		when(mockApi.getEntity(TOKEN, FILE_ID, null)).thenReturn(file);
		when(mockApi.getFileHandle(TOKEN, FILE_ID, 3L, FILE_HANDLE_ID)).thenReturn(fileHandle);
		when(mockApi.getDownloadUrl(TOKEN, FILE_HANDLE_ID, FILE_ID)).thenReturn(url);
	}

	private static HeadBucketRequest headBucket(String bucket) {
		return HeadBucketRequest.builder().bucket(bucket).build();
	}

	private static HeadObjectRequest headObject(String key, String versionId) {
		return HeadObjectRequest.builder().bucket(PROJECT_ID).key(key).versionId(versionId).build();
	}

	private static GetObjectRequest.Builder getObject(String key) {
		return GetObjectRequest.builder().bucket(PROJECT_ID).key(key);
	}

	private static FetchedObject fetched(int status, long contentLength, String contentRange, byte[] body) {
		return new FetchedObject(status, contentLength, contentRange, "binary/octet-stream",
				new ByteArrayInputStream(body));
	}

	private static HeadObjectResponse expectedHead(EntityInfo entity, FileHandleInfo handle) {
		return HeadObjectResponse.builder()
				.contentLength(handle.contentSize())
				.eTag("\"" + handle.contentMd5() + "\"")
				.contentType("text/csv")
				.lastModified(entity.modifiedOn())
				.versionId(entity.versionNumber().toString())
				.acceptRanges("bytes")
				.metadata(Map.of("synapse-id", FILE_ID, "synapse-version", entity.versionNumber().toString(),
						"synapse-file-name", handle.fileName()))
				.build();
	}

	private static GetObjectResponse expectedGet(long contentLength, String contentRange) {
		return GetObjectResponse.builder()
				.contentLength(contentLength)
				.contentRange(contentRange)
				.eTag(ETAG)
				.contentType("text/csv")
				.lastModified(MODIFIED_ON)
				.versionId("3")
				.acceptRanges("bytes")
				.metadata(Map.of("synapse-id", FILE_ID, "synapse-version", "3", "synapse-file-name",
						"participants.csv"))
				.build();
	}

	private static void assertError(int status, String code, S3Exception e) {
		assertEquals(status, e.statusCode());
		assertEquals(code, S3Exceptions.errorCode(e));
	}

	private static String errorMessage(S3Exception e) {
		return e.awsErrorDetails().errorMessage();
	}

	/** A body that records whether it was closed. */
	private static final class TrackedStream extends ByteArrayInputStream {

		private boolean closed;

		TrackedStream(byte[] content) {
			super(content);
		}

		@Override
		public void close() throws IOException {
			closed = true;
			super.close();
		}
	}
}
