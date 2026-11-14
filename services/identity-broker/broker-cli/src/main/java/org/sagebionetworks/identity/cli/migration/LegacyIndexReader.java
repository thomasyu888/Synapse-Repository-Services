package org.sagebionetworks.identity.cli.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.sagebionetworks.identity.cli.migration.IndexRows.ContainerSetting;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRef;
import org.sagebionetworks.identity.cli.migration.IndexRows.FileRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.NodeRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.OtherRevision;
import org.sagebionetworks.identity.cli.migration.IndexRows.RevisionRow;
import org.sagebionetworks.identity.cli.migration.IndexRows.TableColumn;
import org.sagebionetworks.identity.cli.migration.IndexRows.WikiFile;

/**
 * Reads what the index needs from Synapse's database, inside one read-only consistent-snapshot transaction, as a
 * read-only MySQL user: SELECT on {@link #TABLES} only. It never writes.
 */
public class LegacyIndexReader {

	/** Every table the reader selects from: the read-only user's grants. */
	public static final List<String> TABLES = List.of("NODE", "NODE_REVISION", "FILES", "V2_WIKI_OWNERS",
			"V2_WIKI_PAGE", "V2_WIKI_MARKDOWN", "V2_WIKI_ATTACHMENT_RESERVATION", "EVALUATION_SUBMISSION_FILE",
			"BOUND_COLUMN_ORDINAL", "COLUMN_MODEL", "PROJECT_SETTING");

	static final int CHUNK = 500;

	static final String SQL_NODE_TYPE = "SELECT NODE_TYPE FROM NODE WHERE ID = ?";
	static final String SQL_SUBTREE = "WITH RECURSIVE T (ID, NODE_TYPE, PARENT_ID) AS ("
			+ " SELECT ID, NODE_TYPE, PARENT_ID FROM NODE WHERE ID = ?"
			+ " UNION ALL SELECT N.ID, N.NODE_TYPE, N.PARENT_ID FROM NODE N JOIN T ON N.PARENT_ID = T.ID)"
			+ " SELECT ID, NODE_TYPE, PARENT_ID FROM T ORDER BY ID";
	static final String SQL_REVISIONS = "SELECT OWNER_NODE_ID, NUMBER, FILE_HANDLE_ID FROM NODE_REVISION"
			+ " WHERE FILE_HANDLE_ID IS NOT NULL AND OWNER_NODE_ID IN (%s) ORDER BY OWNER_NODE_ID, NUMBER";
	static final String SQL_FILES = "SELECT ID, CREATED_BY, METADATA_TYPE, CONTENT_TYPE, CONTENT_SIZE, CONTENT_MD5,"
			+ " BUCKET_NAME, NAME, `KEY`, STORAGE_LOCATION_ID, STATUS, PREVIEW_ID FROM FILES WHERE ID IN (%s)";
	static final String SQL_SAME_KEY = "SELECT ID, CREATED_BY, METADATA_TYPE, CONTENT_TYPE, CONTENT_SIZE, CONTENT_MD5,"
			+ " BUCKET_NAME, NAME, `KEY`, STORAGE_LOCATION_ID, STATUS, PREVIEW_ID FROM FILES WHERE `KEY` IN (%s)";
	static final String SQL_REVISIONS_OF_FILES = "SELECT OWNER_NODE_ID, NUMBER, FILE_HANDLE_ID FROM NODE_REVISION"
			+ " WHERE FILE_HANDLE_ID IN (%s)";
	static final String SQL_PROJECT_OF = "WITH RECURSIVE A (ID, PARENT_ID, NODE_TYPE) AS ("
			+ " SELECT ID, PARENT_ID, NODE_TYPE FROM NODE WHERE ID = ?"
			+ " UNION ALL SELECT N.ID, N.PARENT_ID, N.NODE_TYPE FROM NODE N JOIN A ON N.ID = A.PARENT_ID)"
			+ " SELECT ID FROM A WHERE NODE_TYPE = 'project'";
	static final String SQL_WIKI_MARKDOWN_REFS = "SELECT WIKI_ID, FILE_HANDLE_ID FROM V2_WIKI_MARKDOWN WHERE FILE_HANDLE_ID IN (%s)";
	static final String SQL_WIKI_ATTACHMENT_REFS = "SELECT WIKI_ID, FILE_HANDLE_ID FROM V2_WIKI_ATTACHMENT_RESERVATION"
			+ " WHERE FILE_HANDLE_ID IN (%s)";
	static final String SQL_SUBMISSION_REFS = "SELECT SUBMISSION_ID, FILE_HANDLE_ID FROM EVALUATION_SUBMISSION_FILE"
			+ " WHERE FILE_HANDLE_ID IN (%s)";
	static final String SQL_OWN_WIKIS = "SELECT O.OWNER_ID, P.ID FROM V2_WIKI_OWNERS O"
			+ " JOIN V2_WIKI_PAGE P ON P.ROOT_ID = O.ROOT_WIKI_ID WHERE O.OWNER_OBJECT_TYPE = 'ENTITY' AND O.OWNER_ID IN (%s)";
	static final String SQL_WIKI_MARKDOWN = "SELECT WIKI_ID, FILE_HANDLE_ID FROM V2_WIKI_MARKDOWN WHERE WIKI_ID IN (%s)";
	static final String SQL_WIKI_ATTACHMENTS = "SELECT WIKI_ID, FILE_HANDLE_ID FROM V2_WIKI_ATTACHMENT_RESERVATION"
			+ " WHERE WIKI_ID IN (%s)";
	static final String SQL_TABLE_FILE_COLUMNS = "SELECT DISTINCT B.OBJECT_ID, C.NAME FROM BOUND_COLUMN_ORDINAL B"
			+ " JOIN COLUMN_MODEL C ON C.ID = B.COLUMN_ID WHERE B.OBJECT_ID IN (%s)"
			+ " AND JSON_UNQUOTE(JSON_EXTRACT(C.JSON, '$.columnType')) = 'FILEHANDLEID' ORDER BY B.OBJECT_ID, C.NAME";
	static final String SQL_SETTINGS = "SELECT PROJECT_ID, JSON FROM PROJECT_SETTING WHERE TYPE = 'upload'"
			+ " AND PROJECT_ID IN (%s) ORDER BY PROJECT_ID";

	/** Every query, for the test that they only read. */
	static final List<String> QUERIES = List.of(SQL_NODE_TYPE, SQL_SUBTREE, SQL_REVISIONS, SQL_FILES, SQL_SAME_KEY,
			SQL_REVISIONS_OF_FILES, SQL_PROJECT_OF, SQL_WIKI_MARKDOWN_REFS, SQL_WIKI_ATTACHMENT_REFS,
			SQL_SUBMISSION_REFS, SQL_OWN_WIKIS, SQL_WIKI_MARKDOWN, SQL_WIKI_ATTACHMENTS, SQL_TABLE_FILE_COLUMNS,
			SQL_SETTINGS);

	private final Connection c;

	public LegacyIndexReader(Connection c) {
		this.c = c;
	}

	/**
	 * @throws IllegalArgumentException when the id is not a project's
	 */
	public IndexRows read(long projectId) throws SQLException {
		return inSnapshot(() -> {
			String type = nodeType(projectId);
			if (!"project".equals(type)) {
				throw new IllegalArgumentException("syn" + projectId + " is " + (type == null ? "not an entity" : "a " + type)
						+ ", not a project");
			}
			List<NodeRow> nodes = new ArrayList<>();
			try (PreparedStatement ps = c.prepareStatement(SQL_SUBTREE)) {
				ps.setLong(1, projectId);
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						long parent = rs.getLong(3);
						nodes.add(new NodeRow(rs.getLong(1), rs.getString(2), rs.wasNull() ? null : parent));
					}
				}
			}
			Set<Long> projectNodes = new LinkedHashSet<>();
			List<Long> fileNodes = new ArrayList<>();
			List<Long> tableNodes = new ArrayList<>();
			List<Long> containers = new ArrayList<>();
			for (NodeRow n : nodes) {
				projectNodes.add(n.id());
				switch (n.type()) {
					case "file" -> fileNodes.add(n.id());
					case "table" -> tableNodes.add(n.id());
					case "project", "folder" -> containers.add(n.id());
					default -> {
					}
				}
			}

			List<RevisionRow> revisions = new ArrayList<>();
			query(SQL_REVISIONS, fileNodes, rs -> revisions.add(new RevisionRow(rs.getLong(1), rs.getLong(2), rs.getLong(3))));
			Set<Long> fileHandles = new TreeSet<>();
			revisions.forEach(r -> fileHandles.add(r.fileHandleId()));

			// The wikis of the project's entities: left for a second pass, but listed.
			Map<Long, Long> wikiOwner = new HashMap<>();
			query(SQL_OWN_WIKIS, new ArrayList<>(projectNodes), rs -> wikiOwner.put(rs.getLong(2), rs.getLong(1)));
			List<WikiFile> ownWikiFiles = new ArrayList<>();
			List<Long> wikiIds = new ArrayList<>(new TreeSet<>(wikiOwner.keySet()));
			query(SQL_WIKI_MARKDOWN, wikiIds, rs -> ownWikiFiles.add(new WikiFile(wikiOwner.get(rs.getLong(1)),
					rs.getLong(1), rs.getLong(2), "WIKI_MARKDOWN")));
			query(SQL_WIKI_ATTACHMENTS, wikiIds, rs -> ownWikiFiles.add(new WikiFile(wikiOwner.get(rs.getLong(1)),
					rs.getLong(1), rs.getLong(2), "WIKI_ATTACHMENT")));

			Set<Long> allHandles = new TreeSet<>(fileHandles);
			ownWikiFiles.forEach(w -> allHandles.add(w.fileHandleId()));
			List<FileRow> files = files(SQL_FILES, new ArrayList<>(allHandles));

			// Other uses of the FileEntity versions' file handles, and of their objects.
			List<Long> handles = new ArrayList<>(fileHandles);
			List<OtherRevision> otherRevisions = new ArrayList<>();
			Map<Long, Long> projectOf = new HashMap<>();
			List<RevisionRow> elsewhere = new ArrayList<>();
			query(SQL_REVISIONS_OF_FILES, handles, rs -> {
				long node = rs.getLong(1);
				if (!projectNodes.contains(node)) {
					elsewhere.add(new RevisionRow(node, rs.getLong(2), rs.getLong(3)));
				}
			});
			for (RevisionRow r : elsewhere) {
				Long p = projectOf.computeIfAbsent(r.nodeId(), this::projectOfQuietly);
				otherRevisions.add(new OtherRevision(r.nodeId(), r.versionNumber(), r.fileHandleId(), p == -1L ? null : p));
			}
			List<FileRef> refs = refs(handles);
			Set<Long> fileHandleSet = new LinkedHashSet<>(handles);
			List<String> keys = files.stream().filter(f -> fileHandleSet.contains(f.id()) && f.key() != null)
					.map(FileRow::key).distinct().toList();
			// Every file handle on those objects, these included: ManifestBuilder keeps the ones that do not move.
			List<FileRow> sameKey = filesByKey(keys);

			List<TableColumn> tableColumns = new ArrayList<>();
			query(SQL_TABLE_FILE_COLUMNS, tableNodes, rs -> tableColumns.add(new TableColumn(rs.getLong(1), rs.getString(2))));
			List<ContainerSetting> settings = new ArrayList<>();
			query(SQL_SETTINGS, containers, rs -> settings.add(new ContainerSetting(rs.getLong(1), rs.getString(2))));
			return new IndexRows(projectId, c.getCatalog(), nodes, revisions, files, otherRevisions, sameKey, refs,
					ownWikiFiles, tableColumns, settings);
		});
	}

	/**
	 * At the cut-over: what still uses each legacy object, now that the project's versions point at their copies.
	 * Every remaining version (anywhere, the trash included), wiki page and submission that uses a file handle on the
	 * object, and every other file handle on it.
	 *
	 * @param objects legacy objects (bucket, key) and the file handles this project migrated off them
	 * @return the remaining uses of each object; an object nothing uses has none
	 */
	public Map<LegacyObject, List<String>> remainingUses(Collection<LegacyObject> objects) throws SQLException {
		return inSnapshot(() -> {
			Map<LegacyObject, List<String>> uses = new LinkedHashMap<>();
			Map<Long, LegacyObject> objectOf = new HashMap<>();
			for (LegacyObject o : objects) {
				uses.put(o, new ArrayList<>());
				o.fileHandleIds().forEach(id -> objectOf.put(Long.parseLong(id), o));
			}
			List<Long> handles = new ArrayList<>(new TreeSet<>(objectOf.keySet()));
			query(SQL_REVISIONS_OF_FILES, handles, rs -> uses.get(objectOf.get(rs.getLong(3)))
					.add("version syn" + rs.getLong(1) + "." + rs.getLong(2) + " uses file handle " + rs.getLong(3)));
			for (FileRef r : refs(handles)) {
				uses.get(objectOf.get(r.fileHandleId())).add(ManifestBuilder.describe(r));
			}
			Map<String, List<LegacyObject>> byKey = new HashMap<>();
			objects.forEach(o -> byKey.computeIfAbsent(o.key(), k -> new ArrayList<>()).add(o));
			for (FileRow f : filesByKey(new ArrayList<>(byKey.keySet()))) {
				for (LegacyObject o : byKey.get(f.key())) {
					if (o.bucket().equals(f.bucket()) && !o.fileHandleIds().contains(String.valueOf(f.id()))) {
						uses.get(o).add("file handle " + f.id() + " (" + f.metadataType() + ", " + f.status()
								+ ") is on the same object");
					}
				}
			}
			return uses;
		});
	}

	/** A legacy object, and the file handles on it that the project migrated. */
	public record LegacyObject(String bucket, String key, List<String> fileHandleIds) {
	}

	private List<FileRef> refs(List<Long> handles) throws SQLException {
		List<FileRef> refs = new ArrayList<>();
		query(SQL_WIKI_MARKDOWN_REFS, handles, rs -> refs.add(new FileRef("WIKI_MARKDOWN", rs.getLong(1), rs.getLong(2))));
		query(SQL_WIKI_ATTACHMENT_REFS, handles, rs -> refs.add(new FileRef("WIKI_ATTACHMENT", rs.getLong(1), rs.getLong(2))));
		query(SQL_SUBMISSION_REFS, handles, rs -> refs.add(new FileRef("SUBMISSION", rs.getLong(1), rs.getLong(2))));
		return refs;
	}

	private String nodeType(long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(SQL_NODE_TYPE)) {
			ps.setLong(1, id);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getString(1) : null;
			}
		}
	}

	/** @return the node's project, or -1 for none */
	private Long projectOfQuietly(long nodeId) {
		try (PreparedStatement ps = c.prepareStatement(SQL_PROJECT_OF)) {
			ps.setLong(1, nodeId);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : -1L;
			}
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}

	private List<FileRow> files(String sql, List<Long> ids) throws SQLException {
		Map<Long, FileRow> rows = new TreeMap<>();
		query(sql, ids, rs -> {
			FileRow f = fileRow(rs);
			rows.put(f.id(), f);
		});
		return new ArrayList<>(rows.values());
	}

	private List<FileRow> filesByKey(List<String> keys) throws SQLException {
		Map<Long, FileRow> rows = new TreeMap<>();
		for (int i = 0; i < keys.size(); i += CHUNK) {
			List<String> chunk = keys.subList(i, Math.min(keys.size(), i + CHUNK));
			try (PreparedStatement ps = c.prepareStatement(String.format(SQL_SAME_KEY, placeholders(chunk.size())))) {
				for (int j = 0; j < chunk.size(); j++) {
					ps.setString(j + 1, chunk.get(j));
				}
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						FileRow f = fileRow(rs);
						rows.put(f.id(), f);
					}
				}
			}
		}
		return new ArrayList<>(rows.values());
	}

	static FileRow fileRow(ResultSet rs) throws SQLException {
		long size = rs.getLong(5);
		Long contentSize = rs.wasNull() ? null : size;
		long location = rs.getLong(10);
		Long storageLocationId = rs.wasNull() ? null : location;
		long preview = rs.getLong(12);
		Long previewId = rs.wasNull() ? null : preview;
		return new FileRow(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), contentSize, rs.getString(6),
				rs.getString(7), rs.getString(8), rs.getString(9), storageLocationId, rs.getString(11), previewId);
	}

	interface RowHandler {
		void row(ResultSet rs) throws SQLException;
	}

	/** Runs {@code sql} (one {@code %s} for the IN list) over the ids in chunks. */
	private void query(String sql, List<Long> ids, RowHandler handler) throws SQLException {
		for (int i = 0; i < ids.size(); i += CHUNK) {
			List<Long> chunk = ids.subList(i, Math.min(ids.size(), i + CHUNK));
			try (PreparedStatement ps = c.prepareStatement(String.format(sql, placeholders(chunk.size())))) {
				for (int j = 0; j < chunk.size(); j++) {
					ps.setLong(j + 1, chunk.get(j));
				}
				try (ResultSet rs = ps.executeQuery()) {
					while (rs.next()) {
						handler.row(rs);
					}
				}
			}
		}
	}

	static String placeholders(int n) {
		return String.join(", ", java.util.Collections.nCopies(n, "?"));
	}

	interface SnapshotWork<T> {
		T run() throws SQLException;
	}

	private <T> T inSnapshot(SnapshotWork<T> work) throws SQLException {
		c.setReadOnly(true);
		c.setAutoCommit(false);
		try (Statement st = c.createStatement()) {
			st.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY");
		}
		try {
			return work.run();
		} finally {
			c.rollback();
		}
	}
}
