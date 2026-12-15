package org.sagebionetworks.s3gateway.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.gaul.s3proxy.AccessGrant;
import org.gaul.s3proxy.blobstore.BlobStore;
import org.gaul.s3proxy.blobstore.S3Exceptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.s3gateway.fetch.ObjectFetcher;
import org.sagebionetworks.s3gateway.keys.KeyVault;
import org.sagebionetworks.s3gateway.keys.KeyVault.OpenedKey;
import org.sagebionetworks.s3gateway.synapse.EntityInfo;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;

import software.amazon.awssdk.services.s3.model.BucketCannedACL;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.ObjectCannedACL;
import software.amazon.awssdk.services.s3.model.S3Exception;

@ExtendWith(MockitoExtension.class)
public class SynapseBlobStoreLocatorTest {

	private static final String ACCESS_KEY_ID = "SYN1c2VhbGVkLXRva2Vu";
	private static final String SECRET = "derived-secret";
	private static final String TOKEN = "the-callers-synapse-token";
	private static final String PROJECT_ID = "syn100";
	private static final Instant NOW = Instant.parse("2026-12-12T00:00:00Z");

	@Mock
	private KeyVault mockVault;
	@Mock
	private SynapseApi mockApi;
	@Mock
	private ObjectFetcher mockFetcher;

	private MutableClock clock;
	private DownloadCache cache;
	private EntityInfo project;

	@BeforeEach
	public void before() {
		clock = new MutableClock(NOW);
		cache = new DownloadCache(clock, Duration.ofSeconds(840), 100);
		project = new EntityInfo(PROJECT_ID, EntityInfo.PROJECT, "Demo project", "syn4489", 1L, null,
				Instant.parse("2026-11-02T10:15:30Z"));
	}

	@Test
	public void testLocateBlobStoreWithIssuedKey() {
		SynapseBlobStoreLocator locator = locator(true);
		when(mockVault.open(ACCESS_KEY_ID)).thenReturn(Optional.of(new OpenedKey(SECRET, TOKEN)));
		// call under test
		AccessGrant grant = locator.locateBlobStore(ACCESS_KEY_ID, PROJECT_ID, "data/participants.csv");
		assertEquals(Optional.of(SECRET), grant.credential());
		SynapseBlobStore store = assertInstanceOf(SynapseBlobStore.class, grant.blobStore());
		// the store calls Synapse with the token the key stands for
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		store.headBucket(HeadBucketRequest.builder().bucket(PROJECT_ID).build());
		verify(mockApi).getEntity(TOKEN, PROJECT_ID, null);
		assertEquals(BucketCannedACL.PRIVATE, store.getContainerAccess(PROJECT_ID));
	}

	@Test
	public void testLocateBlobStoreWithKeyBeforeExpiry() {
		SynapseBlobStoreLocator locator = locator(true);
		when(mockVault.open(ACCESS_KEY_ID)).thenReturn(Optional.of(new OpenedKey(SECRET, TOKEN, NOW.plusSeconds(1))));
		// call under test
		AccessGrant grant = locator.locateBlobStore(ACCESS_KEY_ID, PROJECT_ID, "data/participants.csv");
		assertEquals(Optional.of(SECRET), grant.credential());
		SynapseBlobStore store = assertInstanceOf(SynapseBlobStore.class, grant.blobStore());
		when(mockApi.getEntity(TOKEN, PROJECT_ID, null)).thenReturn(project);
		store.headBucket(HeadBucketRequest.builder().bucket(PROJECT_ID).build());
		verify(mockApi).getEntity(TOKEN, PROJECT_ID, null);
	}

	@Test
	public void testLocateBlobStoreWithKeyAtExpiry() {
		SynapseBlobStoreLocator locator = locator(true);
		when(mockVault.open(ACCESS_KEY_ID)).thenReturn(Optional.of(new OpenedKey(SECRET, TOKEN, NOW)));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			locator.locateBlobStore(ACCESS_KEY_ID, PROJECT_ID, "data/participants.csv");
		});
		assertEquals(400, e.statusCode());
		assertEquals("ExpiredToken", S3Exceptions.errorCode(e));
		assertEquals("This key expired at 2026-12-12T00:00:00Z. AWS clients with a web identity profile get a new one"
				+ " themselves; with POST /keys, get another", e.awsErrorDetails().errorMessage());
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testLocateBlobStoreWithKeyPastExpiry() {
		SynapseBlobStoreLocator locator = locator(true);
		when(mockVault.open(ACCESS_KEY_ID)).thenReturn(Optional.of(new OpenedKey(SECRET, TOKEN, NOW)));
		clock.advance(Duration.ofHours(1));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			// call under test
			locator.locateBlobStore(ACCESS_KEY_ID, PROJECT_ID, "data/participants.csv");
		});
		assertEquals("ExpiredToken", S3Exceptions.errorCode(e));
		verifyNoInteractions(mockApi, mockFetcher);
	}

	@Test
	public void testLocateBlobStoreWithUnknownKey() {
		SynapseBlobStoreLocator locator = locator(true);
		when(mockVault.open("AKIAIOSFODNN7EXAMPLE")).thenReturn(Optional.empty());
		// call under test
		assertNull(locator.locateBlobStore("AKIAIOSFODNN7EXAMPLE", PROJECT_ID, "data/participants.csv"));
		verifyNoInteractions(mockApi);
	}

	@Test
	public void testLocateBlobStoreWithNoIdentity() {
		SynapseBlobStoreLocator locator = locator(true);
		// call under test
		assertNull(locator.locateBlobStore(null, PROJECT_ID, "data/participants.csv"));
		verifyNoInteractions(mockVault, mockApi);
	}

	@Test
	public void testScopesBuckets() {
		// call under test
		assertFalse(locator(true).scopesBuckets());
	}

	@Test
	public void testLocateAnonymousBlobStoreWithAnonymousAllowed() {
		SynapseBlobStoreLocator locator = locator(true);
		// call under test
		AccessGrant grant = locator.locateAnonymousBlobStore(PROJECT_ID, "data/participants.csv");
		assertEquals(Optional.empty(), grant.credential());
		BlobStore store = assertInstanceOf(SynapseBlobStore.class, grant.blobStore());
		assertEquals(BucketCannedACL.PUBLIC_READ, store.getContainerAccess(PROJECT_ID));
		assertEquals(ObjectCannedACL.PUBLIC_READ, store.getBlobAccess(PROJECT_ID, "data/participants.csv"));
		// the read reaches Synapse, signed out
		when(mockApi.getEntity(null, PROJECT_ID, null)).thenReturn(project);
		store.headBucket(HeadBucketRequest.builder().bucket(PROJECT_ID).build());
		verify(mockApi).getEntity(null, PROJECT_ID, null);
		verifyNoInteractions(mockVault);
	}

	@Test
	public void testLocateAnonymousBlobStoreWithAnonymousOff() {
		SynapseBlobStoreLocator locator = locator(false);
		// call under test
		AccessGrant grant = locator.locateAnonymousBlobStore(PROJECT_ID, "data/participants.csv");
		assertEquals(Optional.empty(), grant.credential());
		BlobStore store = assertInstanceOf(RefusingBlobStore.class, grant.blobStore());
		assertEquals(BucketCannedACL.PRIVATE, store.getContainerAccess(PROJECT_ID));
		assertEquals(ObjectCannedACL.PRIVATE, store.getBlobAccess(PROJECT_ID, "data/participants.csv"));
		S3Exception e = assertThrows(S3Exception.class, () -> {
			store.getBlob(GetObjectRequest.builder().bucket(PROJECT_ID).key("data/participants.csv").build());
		});
		assertEquals(403, e.statusCode());
		verifyNoInteractions(mockVault, mockApi, mockFetcher);
	}

	private SynapseBlobStoreLocator locator(boolean allowAnonymous) {
		return new SynapseBlobStoreLocator(mockVault, mockApi, mockFetcher, cache, allowAnonymous, clock);
	}
}
