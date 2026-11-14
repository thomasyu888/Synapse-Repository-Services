package org.sagebionetworks.repo.manager.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.model.StorageLocationDAO;
import org.sagebionetworks.repo.model.project.ExternalS3StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.sagebionetworks.repo.web.NotFoundException;

@ExtendWith(MockitoExtension.class)
public class UserSignedStorageUtilsTest {

	@Mock
	private StorageLocationDAO mockStorageLocationDao;

	/** One bucket for every project, such as a partner's. */
	private UserSignedS3StorageLocationSetting storageLocation;

	/** One bucket per project. */
	private UserSignedS3StorageLocationSetting projectBuckets;

	@BeforeEach
	public void before() {
		storageLocation = new UserSignedS3StorageLocationSetting()
				.setBucket("partner-data")
				.setBrokerUrl("http://127.0.0.1:8190/identity-broker/v1");
		projectBuckets = new UserSignedS3StorageLocationSetting()
				.setBucketNamePattern("sandbox-project-{projectId}")
				.setBrokerUrl("http://127.0.0.1:8190/identity-broker/v1");
	}

	@Test
	public void testFindUserSignedStorageLocation() {
		when(mockStorageLocationDao.get(7777L)).thenReturn(storageLocation);

		// call under test
		assertEquals(Optional.of(storageLocation), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 7777L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithOtherType() {
		when(mockStorageLocationDao.get(987L)).thenReturn(new ExternalS3StorageLocationSetting());

		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 987L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithMissingStorageLocation() {
		when(mockStorageLocationDao.get(987L)).thenThrow(new NotFoundException("gone"));

		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, 987L));
	}

	@Test
	public void testFindUserSignedStorageLocationWithNullOrDefault() {
		// call under test
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao, null));
		assertEquals(Optional.empty(), UserSignedStorageUtils.findUserSignedStorageLocation(mockStorageLocationDao,
				StorageLocationDAO.DEFAULT_STORAGE_LOCATION_ID));

		verifyNoInteractions(mockStorageLocationDao);
	}

	@Test
	public void testCredentialsRequiredMessage() {
		// call under test
		assertEquals("USER_SIGNED_STORAGE: request credentials from http://127.0.0.1:8190/identity-broker/v1",
				UserSignedStorageUtils.credentialsRequiredMessage(storageLocation));
	}

	@Test
	public void testGetKeyPrefix() {
		// call under test
		assertEquals("123/987/", UserSignedStorageUtils.getKeyPrefix(storageLocation, 123L, 987L));
	}

	@Test
	public void testGetKeyPrefixWithBaseKey() {
		storageLocation.setBaseKey("partner/data");

		// call under test
		assertEquals("partner/data/123/987/", UserSignedStorageUtils.getKeyPrefix(storageLocation, 123L, 987L));
	}

	@Test
	public void testIsKeyOfUser() {
		// call under test
		assertTrue(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/9876/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/98/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "syn123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "/123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, null, 987L));
	}

	@Test
	public void testGetBucket() {
		// call under test
		assertEquals("partner-data", UserSignedStorageUtils.getBucket(storageLocation, 123L));
		assertEquals("sandbox-project-123", UserSignedStorageUtils.getBucket(projectBuckets, 123L));
		assertFalse(UserSignedStorageUtils.hasProjectBuckets(storageLocation));
		assertTrue(UserSignedStorageUtils.hasProjectBuckets(projectBuckets));
	}

	@Test
	public void testGetKeyPrefixWithProjectBuckets() {
		// call under test: the project is the bucket
		assertEquals("987/", UserSignedStorageUtils.getKeyPrefix(projectBuckets, 123L, 987L));
		assertEquals("", UserSignedStorageUtils.getProjectPrefix(projectBuckets, 123L));
		assertEquals("987/", UserSignedStorageUtils.describeKeyPrefix(projectBuckets, 987L));
		assertEquals("{projectId}/987/", UserSignedStorageUtils.describeKeyPrefix(storageLocation, 987L));
	}

	@Test
	public void testIsBucketOf() {
		// call under test
		assertTrue(UserSignedStorageUtils.isBucketOf(storageLocation, "partner-data"));
		assertFalse(UserSignedStorageUtils.isBucketOf(storageLocation, "sandbox-project-123"));
		assertTrue(UserSignedStorageUtils.isBucketOf(projectBuckets, "sandbox-project-123"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, "sandbox-project-"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, "sandbox-project-0123"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, "sandbox-project-123x"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, "xsandbox-project-123"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, "partner-data"));
		assertFalse(UserSignedStorageUtils.isBucketOf(projectBuckets, null));
	}

	@Test
	public void testGetProjectIdOfBucket() {
		// call under test
		assertEquals(Optional.of(123L), UserSignedStorageUtils.getProjectIdOfBucket("sandbox-project-{projectId}", "sandbox-project-123"));
		assertEquals(Optional.of(5L), UserSignedStorageUtils.getProjectIdOfBucket("p{projectId}.data", "p5.data"));
		// the literal parts are matched literally, not as a pattern
		assertEquals(Optional.empty(), UserSignedStorageUtils.getProjectIdOfBucket("p{projectId}.data", "p5xdata"));
		assertEquals(Optional.empty(), UserSignedStorageUtils.getProjectIdOfBucket("sandbox-project-{projectId}",
				"sandbox-project-99999999999999999999"));
	}

	@Test
	public void testIsKeyOfUserWithProjectBuckets() {
		// call under test
		assertTrue(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "987/", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "9876/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "555/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, "/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(projectBuckets, null, 987L));
	}

	@Test
	public void testIsValidBucketNamePattern() {
		// call under test
		assertTrue(UserSignedStorageUtils.isValidBucketNamePattern("sandbox-project-{projectId}"));
		assertTrue(UserSignedStorageUtils.isValidBucketNamePattern("synapse-prod-project-{projectId}"));
		assertTrue(UserSignedStorageUtils.isValidBucketNamePattern("{projectId}.projects.example.org"));
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("sandbox-project"));
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("p-{projectId}-{projectId}"));
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("Sandbox-{projectId}"));
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("{projectId}-"));
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("192.168.0.{projectId}"));
		// too long for the longest project id
		assertFalse(UserSignedStorageUtils.isValidBucketNamePattern("a-very-long-project-bucket-name-prefix-for-synapse-{projectId}"));
	}

	@Test
	public void testIsKeyOfUserWithBaseKey() {
		storageLocation.setBaseKey("base.key");

		// call under test
		assertTrue(UserSignedStorageUtils.isKeyOfUser(storageLocation, "base.key/123/987/uuid/data.csv", 987L));
		// the base key is matched literally, not as a pattern
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "baseXkey/123/987/uuid/data.csv", 987L));
		assertFalse(UserSignedStorageUtils.isKeyOfUser(storageLocation, "123/987/uuid/data.csv", 987L));
	}
}
