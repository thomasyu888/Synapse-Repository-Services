package org.sagebionetworks.s3gateway.s3;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

import org.sagebionetworks.s3gateway.synapse.ChildInfo;
import org.sagebionetworks.s3gateway.synapse.ChildrenPage;
import org.sagebionetworks.s3gateway.synapse.FileHandleInfo;
import org.sagebionetworks.s3gateway.synapse.SynapseApi;
import org.sagebionetworks.s3gateway.synapse.SynapseApiException;

/**
 * One caller's S3 listing of a project. A file's key is its path of names from the project down, the key GetObject
 * takes, and keys come in S3's order: by their UTF-8 bytes. Rolled up at "/", the folders at the listing's level are
 * its common prefixes, empty ones included, and the walk goes no deeper; otherwise it walks every folder under the
 * prefix.
 * <p>
 * Synapse lists only the children the caller may see. A file's size and MD5 come from its file handle, which Synapse
 * counts as the file's content: it withholds them from a caller who has not met the file's access requirements, who
 * still sees the file, as in the web client. Whether the caller may download a file is Synapse's decision at GetObject.
 */
final class ProjectLister {

	static final String DELIMITER = "/";
	// Synapse gives each file's handle in a call of its own: this many at once, per listing page
	static final int FILE_HANDLE_CALLS_AT_ONCE = 8;

	private final SynapseApi api;
	private final String token;

	/**
	 * @param tokenOrNull the caller's Synapse token, or null for a signed-out caller
	 */
	ProjectLister(SynapseApi api, String tokenOrNull) {
		this.api = Objects.requireNonNull(api, "api");
		this.token = tokenOrNull;
	}

	/**
	 * A file the listing names.
	 *
	 * @param modifiedOn when its current version was last modified
	 * @param fileHandle its current version's file handle; null when Synapse withholds it (unmet access requirements)
	 */
	record ListedFile(String key, String entityId, Instant modifiedOn, FileHandleInfo fileHandle) {
	}

	/**
	 * One page of a listing.
	 *
	 * @param nextAfter the last key or common prefix of this page when more follow, to list after; null on the last page
	 */
	record Page(List<ListedFile> files, List<String> commonPrefixes, String nextAfter) {
	}

	/**
	 * @param prefix        what each key starts with; "" for the whole project
	 * @param rollUpFolders true for the delimiter "/"
	 * @param afterOrNull   list only what comes after this key or common prefix, in S3's order
	 * @param maxKeys       the most files and common prefixes the page holds
	 */
	Page list(String projectId, String prefix, boolean rollUpFolders, String afterOrNull, int maxKeys) {
		String folderKey = prefix.substring(0, prefix.lastIndexOf('/') + 1);
		String namePrefix = prefix.substring(folderKey.length());
		Collector collected = new Collector(maxKeys);
		if (maxKeys > 0) {
			findFolder(projectId, folderKey).ifPresent(
					folderId -> walk(folderId, folderKey, namePrefix, rollUpFolders, afterOrNull, collected));
		}
		return new Page(describe(collected.files), collected.commonPrefixes,
				collected.truncated ? collected.lastKey : null);
	}

	/**
	 * Compares two keys as S3 orders them, by their UTF-8 bytes. Java's own string order differs for characters beyond
	 * U+FFFF.
	 */
	static int compareKeys(String a, String b) {
		return Arrays.compareUnsigned(a.getBytes(UTF_8), b.getBytes(UTF_8));
	}

	/**
	 * The entity the folder part of a prefix ("data/raw/" of "data/raw/sam") names, if every name in it exists. It may
	 * be a file, whose children Synapse lists as none, as S3 lists no keys under an object's key.
	 */
	private Optional<String> findFolder(String projectId, String folderKey) {
		if (folderKey.isEmpty()) {
			return Optional.of(projectId);
		}
		List<String> names = List.of(folderKey.substring(0, folderKey.length() - 1).split(DELIMITER, -1));
		if (names.contains("")) {
			// no Synapse name is empty, so nothing is under "data//"
			return Optional.empty();
		}
		String entityId = projectId;
		for (String name : names) {
			Optional<String> child = api.lookupChild(token, entityId, name);
			if (child.isEmpty()) {
				return Optional.empty();
			}
			entityId = child.get();
		}
		return Optional.of(entityId);
	}

	/**
	 * Adds what is under the folder, in S3's order, until the page is full.
	 *
	 * @return false once the page is full
	 */
	private boolean walk(String folderId, String folderKey, String namePrefix, boolean rollUpFolders, String after,
			Collector collected) {
		for (Child child : sortedChildren(folderId)) {
			if (!child.segment().startsWith(namePrefix)) {
				continue;
			}
			String key = folderKey + child.segment();
			boolean isAfter = after == null || compareKeys(key, after) > 0;
			if (child.info().isFile()) {
				// GetObject reads a key like syn123 or syn123.4 as a file's ID, so a file at the top named so is
				// reached by its own ID only
				boolean readAsId = folderKey.isEmpty() && SynapseBlobStore.ID_KEY.matcher(key).matches();
				if (isAfter && !readAsId && !collected.addFile(key, child.info())) {
					return false;
				}
			} else if (rollUpFolders) {
				if (isAfter && !collected.addCommonPrefix(key)) {
					return false;
				}
			} else if (isAfter || after.startsWith(key)) {
				// A folder before the resume point holds only keys before it too, unless the resume point is inside
				if (!walk(child.info().id(), key, "", false, after, collected)) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Every folder and file in the folder, each with the segment its keys start with ("name/" for a folder), in S3's
	 * order of those segments. Sorting the segments, not Synapse's names, keeps a whole walk in key order: the folder
	 * "a" holds "a/x", which S3 puts after the file "a b".
	 */
	private List<Child> sortedChildren(String folderId) {
		List<Child> children = new ArrayList<>();
		String pageToken = null;
		do {
			ChildrenPage page = api.getChildren(token, folderId, pageToken);
			for (ChildInfo child : page.children()) {
				if (child.isFolder()) {
					children.add(new Child(child.name() + DELIMITER, child));
				} else if (child.isFile()) {
					children.add(new Child(child.name(), child));
				}
			}
			pageToken = page.nextPageToken();
		} while (pageToken != null);
		children.sort(Comparator.comparing(Child::segment, ProjectLister::compareKeys));
		return children;
	}

	/**
	 * Each file with its file handle, asked of Synapse a few at a time. Files gone since the listing are left out, and
	 * a file whose handle Synapse withholds is listed without it.
	 */
	private List<ListedFile> describe(List<Entry> files) {
		if (files.isEmpty()) {
			return List.of();
		}
		Semaphore permits = new Semaphore(FILE_HANDLE_CALLS_AT_ONCE);
		List<Future<Optional<ListedFile>>> futures = new ArrayList<>();
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (Entry file : files) {
				futures.add(executor.submit(() -> {
					permits.acquire();
					try {
						return describeFile(file);
					} finally {
						permits.release();
					}
				}));
			}
			List<ListedFile> described = new ArrayList<>();
			for (Future<Optional<ListedFile>> future : futures) {
				try {
					result(future).ifPresent(described::add);
				} catch (RuntimeException | Error e) {
					futures.forEach(other -> other.cancel(true));
					throw e;
				}
			}
			return described;
		}
	}

	private Optional<ListedFile> describeFile(Entry file) {
		try {
			FileHandleInfo fileHandle = api.getDataFileHandle(token, file.child().id());
			return Optional.of(new ListedFile(file.key(), file.child().id(), file.child().modifiedOn(), fileHandle));
		} catch (SynapseApiException e) {
			if (e.isNotFound()) {
				// deleted or moved since Synapse listed it
				return Optional.empty();
			}
			if (e.isForbidden()) {
				// The caller may see the file but not its content yet; GetObject will say what Synapse requires
				return Optional.of(new ListedFile(file.key(), file.child().id(), file.child().modifiedOn(), null));
			}
			throw e;
		}
	}

	private static <T> T result(Future<T> future) {
		try {
			return future.get();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException("Interrupted while listing", new InterruptedIOException(e.getMessage()));
		} catch (ExecutionException e) {
			if (e.getCause() instanceof RuntimeException runtime) {
				throw runtime;
			}
			if (e.getCause() instanceof Error error) {
				throw error;
			}
			throw new IllegalStateException(e.getCause());
		}
	}

	/** A folder's child, with the segment of the keys it gives. */
	private record Child(String segment, ChildInfo info) {
	}

	/** A file on the page, under its key. */
	private record Entry(String key, ChildInfo child) {
	}

	/** What the page holds so far, up to its limit; asked for one more, it marks the page truncated. */
	private static final class Collector {

		private final int limit;
		private final List<Entry> files = new ArrayList<>();
		private final List<String> commonPrefixes = new ArrayList<>();
		private int count;
		private String lastKey;
		private boolean truncated;

		Collector(int limit) {
			this.limit = limit;
		}

		boolean addFile(String key, ChildInfo child) {
			if (!hasRoom()) {
				return false;
			}
			files.add(new Entry(key, child));
			added(key);
			return true;
		}

		boolean addCommonPrefix(String prefix) {
			if (!hasRoom()) {
				return false;
			}
			commonPrefixes.add(prefix);
			added(prefix);
			return true;
		}

		private boolean hasRoom() {
			if (count < limit) {
				return true;
			}
			truncated = true;
			return false;
		}

		private void added(String key) {
			count++;
			lastKey = key;
		}
	}
}
