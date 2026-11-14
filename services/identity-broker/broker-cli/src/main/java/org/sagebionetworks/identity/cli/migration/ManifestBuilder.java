package org.sagebionetworks.identity.cli.migration;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.sagebionetworks.identity.cli.migration.IndexRows.ContainerSetting;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRef;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.NodeRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.OtherRevision;
import org.sagebionetworks.identity.cli.migration.IndexRows.RevisionRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.TableColumn;
import org.sagebionetworks.identity.cli.migration.IndexRows.WikiFile;
import org.sagebionetworks.identity.cli.migration.Manifest.ContainerStorage;
import org.sagebionetworks.identity.cli.migration.Manifest.LegacyFile;
import org.sagebionetworks.identity.cli.migration.Manifest.OtherUses;
import org.sagebionetworks.identity.cli.migration.Manifest.SecondPass;
import org.sagebionetworks.identity.cli.migration.Manifest.SkippedVersion;
import org.sagebionetworks.identity.cli.migration.Manifest.Version;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Turns {@link IndexRows} into a {@link Manifest}, without I/O, so the rules are unit-tested:
 * <ul>
 * <li>A version moves when its file handle is an S3 file handle in the legacy bucket, in Synapse's default storage
 * location (or none), AVAILABLE, with a contentMd5 (Synapse swaps file handles only between equal MD5s) and a size.
 * Any other version is listed under {@code skipped} with the reason.</li>
 * <li>Each file handle moves once, however many of the project's versions use it: one copy and one new file handle
 * for this project. A file handle that other projects use too is copied again when each of them is migrated.</li>
 * <li>A legacy object can be retired after the cut-over only if nothing else uses it: no version outside the project
 * (another project or the trash), no wiki page, no submission, and no other file handle on the same object.</li>
 * <li>The project's wikis and its tables' file-handle columns are listed for a second pass.</li>
 * </ul>
 */
public final class ManifestBuilder {

	private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
			.withZone(ZoneOffset.UTC);

	/** Synapse's default storage location: its own bucket. */
	public static final long DEFAULT_STORAGE_LOCATION_ID = 1L;

	private ManifestBuilder() {
	}

	public static Manifest build(IndexRows rows, String legacyBucket, Set<Long> legacyStorageLocationIds,
			Instant now) {
		Map<Long, NodeRow> nodes = new HashMap<>();
		rows.nodes().forEach(n -> nodes.put(n.id(), n));
		Map<Long, FileRow> files = new HashMap<>();
		rows.files().forEach(f -> files.put(f.id(), f));

		// 1. Each version: moves, or is skipped with the reason.
		Map<Long, List<Version>> versionsByHandle = new TreeMap<>();
		List<SkippedVersion> skipped = new ArrayList<>();
		for (RevisionRow r : rows.revisions()) {
			NodeRow node = nodes.get(r.nodeId());
			String entityId = "syn" + r.nodeId();
			FileRow f = files.get(r.fileHandleId());
			String reason = skipReason(f, legacyBucket, legacyStorageLocationIds);
			if (reason != null) {
				skipped.add(new SkippedVersion(entityId, r.versionNumber(), String.valueOf(r.fileHandleId()), reason));
				continue;
			}
			String parent = node == null || node.parentId() == null ? null : "syn" + node.parentId();
			versionsByHandle.computeIfAbsent(r.fileHandleId(), k -> new ArrayList<>())
					.add(new Version(entityId, r.versionNumber(), parent));
		}

		// 2. What else uses each of them.
		Map<Long, Set<String>> projects = new HashMap<>();
		Map<Long, Set<String>> outside = new HashMap<>();
		for (OtherRevision o : rows.otherRevisions()) {
			if (o.projectId() != null) {
				projects.computeIfAbsent(o.fileHandleId(), k -> new TreeSet<>()).add("syn" + o.projectId());
			} else {
				outside.computeIfAbsent(o.fileHandleId(), k -> new TreeSet<>()).add("syn" + o.nodeId() + "." + o.versionNumber());
			}
		}
		Map<Long, Set<String>> wikis = new HashMap<>();
		Map<Long, Set<String>> submissions = new HashMap<>();
		for (FileRef ref : rows.refs()) {
			(ref.kind().equals("SUBMISSION") ? submissions : wikis).computeIfAbsent(ref.fileHandleId(),
					k -> new TreeSet<>()).add(describe(ref));
		}
		// Other file handles on the same object (that this project does not move).
		Map<String, Set<String>> othersOnObject = new HashMap<>();
		for (FileRow f : rows.sameKey()) {
			if (!versionsByHandle.containsKey(f.id())) {
				othersOnObject.computeIfAbsent(objectKey(f.bucket(), f.key()), k -> new TreeSet<>()).add(String.valueOf(f.id()));
			}
		}

		Map<Long, OtherUses> uses = new LinkedHashMap<>();
		Map<String, Boolean> objectRetirable = new HashMap<>();
		for (Long id : versionsByHandle.keySet()) {
			FileRow f = files.get(id);
			String object = objectKey(f.bucket(), f.key());
			OtherUses u = new OtherUses(list(projects.get(id)), list(outside.get(id)), list(wikis.get(id)),
					list(submissions.get(id)), list(othersOnObject.get(object)));
			uses.put(id, u);
			// An object is retired only if every file handle on it moves and none has another use.
			objectRetirable.merge(object, OtherUses.none(u), Boolean::logicalAnd);
		}

		List<LegacyFile> legacy = new ArrayList<>();
		long bytes = 0;
		int shared = 0;
		for (Map.Entry<Long, List<Version>> e : versionsByHandle.entrySet()) {
			FileRow f = files.get(e.getKey());
			OtherUses u = uses.get(e.getKey());
			if (!u.projects().isEmpty()) {
				shared++;
			}
			List<Version> versions = new ArrayList<>(e.getValue());
			versions.sort(Comparator.comparing((Version v) -> Long.parseLong(v.entityId().substring(3)))
					.thenComparingLong(Version::versionNumber));
			bytes += f.contentSize();
			legacy.add(new LegacyFile(String.valueOf(f.id()), String.valueOf(f.createdBy()), f.bucket(), f.key(), f.name(),
					f.contentType(), f.contentSize(), f.contentMd5(), f.previewId() == null ? null : String.valueOf(f.previewId()),
					targetKey(rows.projectId(), f), versions, u, objectRetirable.get(objectKey(f.bucket(), f.key()))));
		}
		int toRetire = (int) objectRetirable.values().stream().filter(b -> b).count();
		int kept = objectRetirable.size() - toRetire;

		List<SecondPass> secondPass = secondPass(rows, files, legacyBucket);
		List<ContainerStorage> storage = new ArrayList<>();
		for (ContainerSetting s : rows.settings()) {
			storage.add(new ContainerStorage("syn" + s.containerId(), locations(s.json())));
		}
		int versionCount = legacy.stream().mapToInt(l -> l.versions().size()).sum();
		return new Manifest(Manifest.FORMAT, String.valueOf(rows.projectId()), AT.format(now),
				"synapse db " + rows.schema(), legacyBucket,
				new Manifest.Summary(versionCount, legacy.size(), bytes, shared, toRetire, kept, skipped.size(),
						secondPass.size()),
				legacy, skipped, secondPass, storage);
	}

	/** @return why a version with this file handle stays as it is, or null when it moves */
	static String skipReason(FileRow f, String legacyBucket, Set<Long> legacyStorageLocationIds) {
		if (f == null) {
			return "its file handle is missing";
		}
		if (!"S3".equals(f.metadataType())) {
			return "not an S3 file handle (" + f.metadataType() + "): it stays where it is";
		}
		if (!legacyBucket.equals(f.bucket())) {
			return "not in the legacy bucket (s3://" + f.bucket() + ")";
		}
		if (f.storageLocationId() != null && !legacyStorageLocationIds.contains(f.storageLocationId())) {
			return "storage location " + f.storageLocationId()
					+ " on the legacy bucket (STS or a base key): not part of this migration";
		}
		if (!"AVAILABLE".equals(f.status())) {
			return "file handle status " + f.status() + ": restore it first";
		}
		if (f.contentMd5() == null || f.contentMd5().isBlank()) {
			return "no contentMd5: Synapse swaps a version's file handle only for one with the same MD5";
		}
		if (f.contentSize() == null) {
			return "no contentSize";
		}
		return null;
	}

	/**
	 * {@code {createdBy}/{uuid}/{fileName}} in the project's bucket: the creator's folder, which the user-signed
	 * storage location requires of a new file handle's key. The uuid is derived from the project and the file handle
	 * (a name-based UUID), so every step finds the same key again.
	 */
	public static String targetKey(long projectId, FileRow f) {
		UUID uuid = UUID.nameUUIDFromBytes(("synapse-migration/syn" + projectId + "/" + f.id())
				.getBytes(StandardCharsets.UTF_8));
		String name = f.name() == null || f.name().isBlank() ? "file" : f.name().replace('/', '_');
		return f.createdBy() + "/" + uuid + "/" + name;
	}

	static String describe(FileRef r) {
		return switch (r.kind()) {
			case "WIKI_MARKDOWN" -> "wiki " + r.ownerId() + " (markdown)";
			case "WIKI_ATTACHMENT" -> "wiki " + r.ownerId() + " (attachment)";
			default -> "submission " + r.ownerId();
		};
	}

	private static List<SecondPass> secondPass(IndexRows rows, Map<Long, FileRow> files, String legacyBucket) {
		List<SecondPass> out = new ArrayList<>();
		Map<Long, Map<Long, Set<String>>> byOwner = new TreeMap<>();
		for (WikiFile w : rows.ownWikiFiles()) {
			FileRow f = files.get(w.fileHandleId());
			if (f != null && "S3".equals(f.metadataType()) && legacyBucket.equals(f.bucket())) {
				byOwner.computeIfAbsent(w.ownerEntityId(), k -> new TreeMap<>())
						.computeIfAbsent(w.wikiId(), k -> new TreeSet<>(Comparator.comparingLong(Long::parseLong)))
						.add(String.valueOf(w.fileHandleId()));
			}
		}
		byOwner.forEach((owner, pages) -> pages.forEach((wiki, ids) -> out.add(new SecondPass("WIKI", "syn" + owner,
				"wiki " + wiki + ": its markdown and attachments are in the legacy bucket", List.copyOf(ids)))));
		Map<Long, List<String>> columns = new TreeMap<>();
		for (TableColumn t : rows.tableColumns()) {
			columns.computeIfAbsent(t.tableId(), k -> new ArrayList<>()).add(t.columnName());
		}
		columns.forEach((table, names) -> out.add(new SecondPass("TABLE", "syn" + table, "file-handle columns "
				+ String.join(", ", names) + ": the file handles in its rows are not indexed", List.of())));
		return out;
	}

	static List<Long> locations(String json) {
		List<Long> out = new ArrayList<>();
		try {
			JsonNode n = JsonFiles.mapper().readTree(json).get("locations");
			if (n != null) {
				n.forEach(l -> out.add(l.asLong()));
			}
		} catch (Exception e) {
			// An unreadable setting is listed with no locations.
		}
		return out;
	}

	static String objectKey(String bucket, String key) {
		return bucket + "\n" + key;
	}

	private static List<String> list(Set<String> s) {
		return s == null ? List.of() : List.copyOf(s);
	}
}
