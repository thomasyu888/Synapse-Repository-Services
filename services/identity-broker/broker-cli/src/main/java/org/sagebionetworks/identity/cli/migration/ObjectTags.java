package org.sagebionetworks.identity.cli.migration;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The tags the migration writes.
 * <ul>
 * <li>On each copy: where it came from ({@value #FILE_HANDLE_ID}, {@value #CREATED_BY}, {@value #SOURCE_BUCKET},
 * {@value #SOURCE_KEY}, {@value #MIGRATED_AT}).</li>
 * <li>On each legacy object at the cut-over: {@value #MIGRATED_TO} (the project's bucket) and {@value #MIGRATED_ON}
 * (the date), which no lifecycle rule acts on. Once the retention window has passed, {@code cutover --retire} adds
 * Synapse's own {@value #ARCHIVE_KEY}={@value #ARCHIVE_VALUE}, which the data bucket's lifecycle rule (Stack Builder's
 * tagExpirationConfiguration) expires. S3 counts a rule's days from the object's creation, not from its tagging, so
 * the window has to be kept by the tool, not by the rule.</li>
 * </ul>
 * Tag values may hold letters, digits, spaces and {@code + - = . _ : / @}, up to 256 characters: a source key that does
 * not fit is tagged {@code sha256:<hex of the key>} (the manifest has it in full).
 */
public final class ObjectTags {

	public static final String FILE_HANDLE_ID = "fileHandleId";
	public static final String CREATED_BY = "createdBy";
	public static final String SOURCE_BUCKET = "sourceBucket";
	public static final String SOURCE_KEY = "sourceKey";
	public static final String MIGRATED_AT = "migratedAt";

	public static final String MIGRATED_TO = "synapse-migrated-to";
	public static final String MIGRATED_ON = "synapse-migrated-on";
	public static final String ARCHIVE_KEY = "synapse-status";
	public static final String ARCHIVE_VALUE = "archive";

	private static final Pattern VALUE = Pattern.compile("[\\p{L}\\p{Z}\\p{N}_.:/=+\\-@]{0,256}");

	private ObjectTags() {
	}

	public static Map<String, String> forCopy(Manifest.LegacyFile f, String migratedAt) {
		Map<String, String> tags = new LinkedHashMap<>();
		tags.put(FILE_HANDLE_ID, f.fileHandleId());
		tags.put(CREATED_BY, f.createdBy());
		tags.put(SOURCE_BUCKET, value(f.bucket()));
		tags.put(SOURCE_KEY, value(f.key()));
		tags.put(MIGRATED_AT, migratedAt);
		return tags;
	}

	/** The value itself when S3 accepts it as a tag value, else {@code sha256:<hex>}. */
	public static String value(String v) {
		if (v != null && VALUE.matcher(v).matches()) {
			return v;
		}
		return "sha256:" + JsonFiles.sha256Hex((v == null ? "" : v).getBytes(StandardCharsets.UTF_8));
	}

	/** The tags of a legacy object after the cut-over: its own, plus where it went and when. */
	public static Map<String, String> markMigrated(Map<String, String> existing, String targetBucket, String date) {
		Map<String, String> tags = new LinkedHashMap<>(existing);
		tags.put(MIGRATED_TO, targetBucket);
		tags.put(MIGRATED_ON, date);
		return tags;
	}

	/** The tags of a legacy object to retire: Synapse's archive tag, which the bucket's lifecycle rule expires. */
	public static Map<String, String> markRetired(Map<String, String> existing) {
		Map<String, String> tags = new LinkedHashMap<>(existing);
		tags.put(ARCHIVE_KEY, ARCHIVE_VALUE);
		return tags;
	}

	/**
	 * The tags of a legacy object after a rollback: without the cut-over's, and without the archive tag if the
	 * migration set it.
	 */
	public static Map<String, String> unmark(Map<String, String> existing, boolean retiredByMigration) {
		Map<String, String> tags = new LinkedHashMap<>(existing);
		tags.remove(MIGRATED_TO);
		tags.remove(MIGRATED_ON);
		if (retiredByMigration && ARCHIVE_VALUE.equals(tags.get(ARCHIVE_KEY))) {
			tags.remove(ARCHIVE_KEY);
		}
		return tags;
	}
}
