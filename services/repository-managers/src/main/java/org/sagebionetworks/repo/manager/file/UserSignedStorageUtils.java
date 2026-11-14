package org.sagebionetworks.repo.manager.file;

import java.util.Optional;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.sagebionetworks.repo.model.StorageLocationDAO;
import org.sagebionetworks.repo.model.project.StorageLocationSetting;
import org.sagebionetworks.repo.model.project.UserSignedS3StorageLocationSetting;
import org.sagebionetworks.repo.web.NotFoundException;

/**
 * Rules shared by every code path that must treat a {@link UserSignedS3StorageLocationSetting} differently: Synapse
 * holds no credentials that can read or write such a bucket, so clients sign their own requests with credentials from
 * the storage location's identity broker, and objects live under {baseKey/}{projectId}/{userId}/.
 */
public class UserSignedStorageUtils {

	public static final String USER_SIGNED_STORAGE = "USER_SIGNED_STORAGE";

	private static final String SEPARATOR = "/";

	/**
	 * @return The storage location with the given id when it is a {@link UserSignedS3StorageLocationSetting}; empty
	 *         for null, the default Synapse storage location, any other type, or a storage location that does not
	 *         exist (which leaves the behavior of the caller for those unchanged)
	 */
	public static Optional<UserSignedS3StorageLocationSetting> findUserSignedStorageLocation(StorageLocationDAO storageLocationDao,
			Long storageLocationId) {
		if (storageLocationId == null || StorageLocationDAO.DEFAULT_STORAGE_LOCATION_ID.equals(storageLocationId)) {
			return Optional.empty();
		}
		StorageLocationSetting storageLocation;
		try {
			storageLocation = storageLocationDao.get(storageLocationId);
		} catch (NotFoundException e) {
			return Optional.empty();
		}
		if (storageLocation instanceof UserSignedS3StorageLocationSetting) {
			return Optional.of((UserSignedS3StorageLocationSetting) storageLocation);
		}
		return Optional.empty();
	}

	/**
	 * @return The message that tells a client to sign its own request, e.g. "USER_SIGNED_STORAGE: request credentials
	 *         from http://broker/identity-broker/v1"
	 */
	public static String credentialsRequiredMessage(UserSignedS3StorageLocationSetting storageLocation) {
		return USER_SIGNED_STORAGE + ": request credentials from " + storageLocation.getBrokerUrl();
	}

	/**
	 * @return The message that refuses a multipart upload or copy into a user-signed storage location, or from one
	 */
	public static String multipartNotSupportedMessage(UserSignedS3StorageLocationSetting storageLocation) {
		return USER_SIGNED_STORAGE + ": multipart upload and copy through Synapse are not supported for this storage location;"
				+ " request credentials from " + storageLocation.getBrokerUrl()
				+ ", upload to S3 directly and register the file with POST /externalFileHandle/s3";
	}

	/**
	 * @return "{baseKey}/" or the empty string when the storage location has no base key
	 */
	public static String getBasePrefix(UserSignedS3StorageLocationSetting storageLocation) {
		String baseKey = storageLocation.getBaseKey();
		return StringUtils.isEmpty(baseKey) ? "" : baseKey + SEPARATOR;
	}

	/**
	 * @return The key prefix a user writes under in a project: {baseKey/}{projectId}/{userId}/
	 */
	public static String getKeyPrefix(UserSignedS3StorageLocationSetting storageLocation, Long projectId, Long userId) {
		return getBasePrefix(storageLocation) + projectId + SEPARATOR + userId + SEPARATOR;
	}

	/**
	 * @return True if the key is {baseKey/}{some projectId}/{userId}/ followed by at least one more character, the
	 *         only keys the user's broker sessions can write
	 */
	public static boolean isKeyOfUser(UserSignedS3StorageLocationSetting storageLocation, String key, Long userId) {
		Pattern userKeyPattern = Pattern.compile("^" + Pattern.quote(getBasePrefix(storageLocation)) + "[1-9]\\d*"
				+ SEPARATOR + Pattern.quote(userId.toString()) + SEPARATOR + ".+$", Pattern.DOTALL);
		return key != null && userKeyPattern.matcher(key).matches();
	}

}
