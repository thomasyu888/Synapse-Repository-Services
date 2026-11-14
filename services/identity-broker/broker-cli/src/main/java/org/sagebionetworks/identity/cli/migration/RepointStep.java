package org.sagebionetworks.identity.cli.migration;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.sagebionetworks.identity.cli.migration.CopyStep.CopyReport;
import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;
import org.sagebionetworks.identity.cli.migration.Manifest.Version;
import org.sagebionetworks.identity.cli.migration.VerifyStep.VerifyReport;

/**
 * {@code repoint} and {@code rollback}: the versions move to the copies, and back, through Synapse's own safeguard,
 * {@code PUT /entity/{id}/version/{n}/filehandle}, which swaps only from the version's current file handle and only
 * to one with the same MD5. Every change is in the {@link Journal} before the next one.
 * <p>
 * Repoint first checks that each version's container uploads to the project's own user-signed bucket (the broker
 * checks the same before it gives anyone credentials to download the copy): a project's default storage switches
 * first ("new uploads first"), not here. Then, for each legacy file handle, it makes a new S3FileHandle on the copy,
 * created by the original creator, and swaps it onto each of the project's versions that used the old one.
 * <p>
 * Rollback swaps each version back while its legacy object exists. The new file handles stay, unused, as do their
 * copies: Synapse cannot delete in a user-signed bucket.
 */
public class RepointStep {

	/** What a run did. */
	public record Result(int fileHandlesCreated, int swapped, int alreadyDone, List<String> failures) {

		public boolean ok() {
			return failures.isEmpty();
		}
	}

	private final SynapseAdmin synapse;
	private final Journal journal;
	private final Clock clock;

	public RepointStep(SynapseAdmin synapse, Journal journal, Clock clock) {
		this.synapse = synapse;
		this.journal = journal;
		this.clock = clock;
	}

	/**
	 * @throws IllegalStateException before any change, when the copies are not verified or a container does not
	 *                               upload to the project's own bucket
	 */
	public Result repoint(Manifest manifest, String manifestSha256, CopyReport copy, VerifyReport verify) {
		if (verify == null || !verify.ok() || !manifestSha256.equals(verify.manifestSha256())) {
			throw new IllegalStateException("The copies of this manifest are not verified: run verify first"
					+ (verify == null ? "" : " (verify.json: ok=" + verify.ok() + ", manifest " + verify.manifestSha256() + ")"));
		}
		if (!manifestSha256.equals(copy.manifestSha256())) {
			throw new IllegalStateException("copy.json is of another manifest: run copy and verify again");
		}
		Map<String, Long> locationOf = storageLocations(manifest, copy.targetBucket());

		Map<String, Journal.Entry> last = journal.stateByVersion();
		int created = 0;
		int swapped = 0;
		int done = 0;
		List<String> failures = new ArrayList<>();
		for (LegacyFile f : manifest.files()) {
			Optional<String> existing = journal.newHandleFor(f.fileHandleId());
			String newId;
			if (existing.isPresent()) {
				newId = existing.get();
			} else {
				long location = locationOf.get(f.versions().get(0).parentId());
				try {
					newId = synapse.createUserSignedFileHandle(new SynapseAdmin.NewFileHandle(f.createdBy(),
							copy.targetBucket(), f.targetKey(), location, f.fileName(), f.contentType(), f.contentMd5(),
							f.contentSize()));
				} catch (RuntimeException e) {
					failures.add("file handle " + f.fileHandleId() + ": " + e.getMessage());
					continue;
				}
				journal.handleCreated(clock.instant(), f.fileHandleId(), newId);
				created++;
			}
			for (Version v : f.versions()) {
				Journal.Entry e = last.get(Journal.versionKey(v.entityId(), v.versionNumber()));
				if (e != null && Journal.SWAPPED.equals(e.action())) {
					done++;
					continue;
				}
				String outcome = swap(v, f.fileHandleId(), newId, false);
				if (outcome == null) {
					swapped++;
				} else {
					failures.add(outcome);
				}
			}
		}
		return new Result(created, swapped, done, failures);
	}

	/**
	 * Swaps every version the journal shows on its copy back to its legacy file handle, if the legacy object still
	 * exists.
	 */
	public Result rollback(Manifest manifest, ObjectStore store) {
		Map<String, LegacyFile> byOld = new LinkedHashMap<>();
		manifest.files().forEach(f -> byOld.put(f.fileHandleId(), f));
		int rolledBack = 0;
		int already = 0;
		List<String> failures = new ArrayList<>();
		for (Journal.Entry e : journal.stateByVersion().values()) {
			if (!Journal.SWAPPED.equals(e.action())) {
				if (Journal.ROLLED_BACK.equals(e.action())) {
					already++;
				}
				continue;
			}
			LegacyFile f = byOld.get(e.oldFileHandleId());
			if (f == null) {
				failures.add(Journal.versionKey(e.entityId(), e.versionNumber()) + ": file handle " + e.oldFileHandleId()
						+ " is not in this manifest");
				continue;
			}
			if (store.head(f.bucket(), f.key()).isEmpty()) {
				failures.add(Journal.versionKey(e.entityId(), e.versionNumber()) + ": the legacy object s3://" + f.bucket()
						+ "/" + f.key() + " is gone (retired): it stays on its copy");
				continue;
			}
			String outcome = swap(new Version(e.entityId(), e.versionNumber(), null), e.oldFileHandleId(),
					e.newFileHandleId(), true);
			if (outcome == null) {
				rolledBack++;
			} else {
				failures.add(outcome);
			}
		}
		return new Result(0, rolledBack, already, failures);
	}

	/**
	 * One swap, journaled: onto the copy's file handle, or {@code back} onto the legacy one. A 409 is checked against
	 * the version's file handle now: already the target (a run that stopped between the swap and its journal line)
	 * counts as done.
	 *
	 * @return null when the version now has the target, else what went wrong
	 */
	private String swap(Version v, String legacyId, String newId, boolean back) {
		String label = Journal.versionKey(v.entityId(), v.versionNumber());
		String from = back ? newId : legacyId;
		String to = back ? legacyId : newId;
		try {
			synapse.swapFileHandle(v.entityId(), v.versionNumber(), from, to);
		} catch (SynapseAdmin.ConflictException conflict) {
			String now;
			try {
				now = synapse.versionFileHandleId(v.entityId(), v.versionNumber());
			} catch (RuntimeException e) {
				now = null;
			}
			if (!to.equals(now)) {
				String reason = "it has file handle " + now + ", not " + from + ": index again";
				journal.version(clock.instant(), Journal.FAILED, v.entityId(), v.versionNumber(), legacyId, newId, reason);
				return label + ": " + reason;
			}
		} catch (RuntimeException e) {
			journal.version(clock.instant(), Journal.FAILED, v.entityId(), v.versionNumber(), legacyId, newId,
					e.getMessage());
			return label + ": " + e.getMessage();
		}
		journal.version(clock.instant(), back ? Journal.ROLLED_BACK : Journal.SWAPPED, v.entityId(), v.versionNumber(),
				legacyId, newId, null);
		return null;
	}

	/** The user-signed storage location of each container the versions are in, which must be the project's bucket. */
	Map<String, Long> storageLocations(Manifest manifest, String targetBucket) {
		Set<String> containers = new LinkedHashSet<>();
		manifest.files().forEach(f -> f.versions().forEach(v -> containers.add(v.parentId())));
		Map<String, Long> locations = new LinkedHashMap<>();
		List<String> wrong = new ArrayList<>();
		for (String container : containers) {
			SynapseAdmin.UploadDestination d = synapse.defaultUploadDestination(container);
			if (d.isUserSigned() && targetBucket.equals(d.bucket()) && d.storageLocationId() != null) {
				locations.put(container, d.storageLocationId());
			} else {
				wrong.add(container + " (" + d.concreteType() + ", " + d.bucket() + ")");
			}
		}
		if (!wrong.isEmpty()) {
			throw new IllegalStateException("New uploads first: these containers do not upload to the project's own "
					+ "bucket " + targetBucket + ", so the broker would refuse to sign downloads of the copies: " + wrong
					+ ". Make the user-signed storage location the project's upload destination (POST /projectSettings),"
					+ " and remove a folder's own setting, then repoint again. Nothing was changed.");
		}
		return locations;
	}
}
