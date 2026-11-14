package org.sagebionetworks.identity.cli.migration;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.sagebionetworks.identity.cli.migration.LegacyIndexReader.LegacyObject;
import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;
import org.sagebionetworks.identity.cli.migration.Manifest.OtherUses;
import org.sagebionetworks.identity.cli.migration.Manifest.Version;

/**
 * {@code cutover}: the project is migrated once every version is on its copy. The legacy objects that nothing else
 * uses are marked ({@link ObjectTags#markMigrated}); the others are kept, with the reason. Each object is checked
 * again against Synapse's database first, since the manifest is as old as the index.
 * <p>
 * {@code cutover --retire}, once the retention window has passed, checks again and tags the marked objects with
 * Synapse's archive tag, which the data bucket's lifecycle rule expires. Until then {@code rollback} can bring every
 * version back; after it, a version whose object is gone stays on its copy.
 */
public class CutoverStep {

	/** What still uses legacy objects: Synapse's database ({@link LegacyIndexReader#remainingUses}). */
	@FunctionalInterface
	public interface UsageChecker {
		Map<LegacyObject, List<String>> remainingUses(Collection<LegacyObject> objects);
	}

	/** {@code cutover.json}. */
	public record CutoverReport(int format, String projectId, String manifestSha256, String targetBucket,
			String cutoverOn, List<ObjectState> marked, List<ObjectState> kept, String retiredOn) {
	}

	/** A legacy object, the project's file handles on it, and why it is kept (empty when marked). */
	public record ObjectState(String bucket, String key, List<String> fileHandleIds, List<String> reasons,
			boolean retired) {
	}

	private final ObjectStore store;
	private final UsageChecker usage;

	public CutoverStep(ObjectStore store, UsageChecker usage) {
		this.store = store;
		this.usage = usage;
	}

	/**
	 * @throws IllegalStateException before any change, when a version of the manifest is not on its copy
	 */
	public CutoverReport cutover(Manifest manifest, String manifestSha256, String targetBucket, Journal journal,
			LocalDate today) {
		Map<String, Journal.Entry> state = journal.stateByVersion();
		List<String> notMoved = new ArrayList<>();
		for (LegacyFile f : manifest.files()) {
			for (Version v : f.versions()) {
				Journal.Entry e = state.get(Journal.versionKey(v.entityId(), v.versionNumber()));
				if (e == null || !Journal.SWAPPED.equals(e.action())) {
					notMoved.add(Journal.versionKey(v.entityId(), v.versionNumber()));
				}
			}
		}
		if (!notMoved.isEmpty()) {
			throw new IllegalStateException(notMoved.size() + " version(s) are not on their copies yet: " + notMoved
					+ ". Run repoint (it resumes), then cutover. Nothing was changed.");
		}

		Map<String, LegacyObject> candidates = new LinkedHashMap<>();
		List<ObjectState> kept = new ArrayList<>();
		for (LegacyFile f : manifest.files()) {
			String k = ManifestBuilder.objectKey(f.bucket(), f.key());
			if (f.retireLegacyObject()) {
				LegacyObject o = candidates.get(k);
				List<String> ids = new ArrayList<>(o == null ? List.of() : o.fileHandleIds());
				ids.add(f.fileHandleId());
				candidates.put(k, new LegacyObject(f.bucket(), f.key(), ids));
			} else {
				kept.add(new ObjectState(f.bucket(), f.key(), List.of(f.fileHandleId()), reasons(f.otherUses()), false));
			}
		}
		Map<LegacyObject, List<String>> uses = usage.remainingUses(candidates.values());
		List<ObjectState> marked = new ArrayList<>();
		String date = today.toString();
		for (LegacyObject o : candidates.values()) {
			List<String> remaining = uses.getOrDefault(o, List.of());
			if (!remaining.isEmpty()) {
				kept.add(new ObjectState(o.bucket(), o.key(), o.fileHandleIds(), remaining, false));
				continue;
			}
			store.putTags(o.bucket(), o.key(), ObjectTags.markMigrated(store.getTags(o.bucket(), o.key()), targetBucket,
					date));
			marked.add(new ObjectState(o.bucket(), o.key(), o.fileHandleIds(), List.of(), false));
		}
		return new CutoverReport(1, manifest.projectId(), manifestSha256, targetBucket, date, marked, kept, null);
	}

	/**
	 * @throws IllegalStateException when the retention window has not passed yet
	 */
	public CutoverReport retire(CutoverReport report, int retentionDays, LocalDate today) {
		LocalDate due = LocalDate.parse(report.cutoverOn()).plusDays(retentionDays);
		if (today.isBefore(due)) {
			throw new IllegalStateException("The retention window of " + retentionDays + " days ends on " + due
					+ ": until then rollback can bring every version back. Nothing was changed.");
		}
		List<LegacyObject> pending = new ArrayList<>();
		report.marked().stream().filter(o -> !o.retired())
				.forEach(o -> pending.add(new LegacyObject(o.bucket(), o.key(), o.fileHandleIds())));
		Map<LegacyObject, List<String>> uses = usage.remainingUses(pending);
		List<ObjectState> marked = new ArrayList<>();
		List<ObjectState> kept = new ArrayList<>(report.kept());
		for (ObjectState o : report.marked()) {
			if (o.retired()) {
				marked.add(o);
				continue;
			}
			List<String> remaining = uses.getOrDefault(new LegacyObject(o.bucket(), o.key(), o.fileHandleIds()), List.of());
			if (!remaining.isEmpty()) {
				// Something started using it since the cut-over: it stays, unmarked.
				store.putTags(o.bucket(), o.key(), ObjectTags.unmark(store.getTags(o.bucket(), o.key()), false));
				kept.add(new ObjectState(o.bucket(), o.key(), o.fileHandleIds(), remaining, false));
				continue;
			}
			if (store.head(o.bucket(), o.key()).isPresent()) {
				store.putTags(o.bucket(), o.key(), ObjectTags.markRetired(store.getTags(o.bucket(), o.key())));
			}
			marked.add(new ObjectState(o.bucket(), o.key(), o.fileHandleIds(), List.of(), true));
		}
		return new CutoverReport(report.format(), report.projectId(), report.manifestSha256(), report.targetBucket(),
				report.cutoverOn(), marked, kept, today.toString());
	}

	/** For a rollback: the marked objects that still exist lose the cut-over's tags (and the archive tag, if set). */
	public int unmark(CutoverReport report) {
		int n = 0;
		for (ObjectState o : report.marked()) {
			if (store.head(o.bucket(), o.key()).isPresent()) {
				store.putTags(o.bucket(), o.key(), ObjectTags.unmark(store.getTags(o.bucket(), o.key()), o.retired()));
				n++;
			}
		}
		return n;
	}

	static List<String> reasons(OtherUses u) {
		List<String> r = new ArrayList<>();
		u.projects().forEach(p -> r.add("project " + p + " uses the file handle (it gets its own copy when migrated)"));
		u.outsideProjects().forEach(v -> r.add("version " + v + " (in no project: the trash) uses the file handle"));
		u.wikis().forEach(w -> r.add(w + " uses the file handle"));
		u.submissions().forEach(s -> r.add(s + " holds the file handle"));
		u.fileHandlesOnSameKey().forEach(id -> r.add("file handle " + id + " is on the same object"));
		if (r.isEmpty()) {
			r.add("another file handle on the same object has other uses");
		}
		return r;
	}
}
