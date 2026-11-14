package org.sagebionetworks.identity.cli.migration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The migration table, {@code repoint.jsonl}: one JSON line per change to Synapse, appended and flushed before the
 * next one, so a run that stops half-way leaves a true record. Each new file handle (old to new), each swap and each
 * rollback of a version. A rollback reads it; so does a repoint run again, which then neither makes a second file
 * handle nor swaps a version twice.
 */
public class Journal {

	public static final String HANDLE_CREATED = "HANDLE_CREATED";
	public static final String SWAPPED = "SWAPPED";
	public static final String ROLLED_BACK = "ROLLED_BACK";
	public static final String FAILED = "FAILED";

	/** One line. {@code entityId} and {@code versionNumber} are null for HANDLE_CREATED. */
	public record Entry(String at, String action, String entityId, Long versionNumber, String oldFileHandleId,
			String newFileHandleId, String reason) {
	}

	private static final ObjectMapper LINE = new ObjectMapper();

	private final Path file;
	private final List<Entry> entries = new ArrayList<>();

	public Journal(Path file) {
		this.file = file;
		if (file != null && Files.exists(file)) {
			try {
				for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
					if (!line.isBlank()) {
						entries.add(LINE.readValue(line, Entry.class));
					}
				}
			} catch (IOException e) {
				throw new UncheckedIOException("Could not read " + file, e);
			}
		}
	}

	/** An in-memory journal, for tests. */
	public static Journal inMemory() {
		return new Journal(null);
	}

	public synchronized void append(Entry e) {
		entries.add(e);
		if (file == null) {
			return;
		}
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Files.writeString(file, LINE.writeValueAsString(e) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND, StandardOpenOption.SYNC);
		} catch (IOException ex) {
			throw new UncheckedIOException("Could not append to " + file, ex);
		}
	}

	public void handleCreated(Instant at, String oldId, String newId) {
		append(new Entry(at.toString(), HANDLE_CREATED, null, null, oldId, newId, null));
	}

	public void version(Instant at, String action, String entityId, long versionNumber, String oldId, String newId,
			String reason) {
		append(new Entry(at.toString(), action, entityId, versionNumber, oldId, newId, reason));
	}

	public List<Entry> entries() {
		return List.copyOf(entries);
	}

	/** The file handle made for an old one, if any. */
	public Optional<String> newHandleFor(String oldFileHandleId) {
		String found = null;
		for (Entry e : entries) {
			if (HANDLE_CREATED.equals(e.action()) && oldFileHandleId.equals(e.oldFileHandleId())) {
				found = e.newFileHandleId();
			}
		}
		return Optional.ofNullable(found);
	}

	/**
	 * Where each version is, keyed {@code syn1.2}: its last swap ({@value #SWAPPED}: on the copy) or rollback
	 * ({@value #ROLLED_BACK}: on the legacy file handle). A failure changed nothing, so it does not count.
	 * {@code oldFileHandleId} is always the legacy file handle and {@code newFileHandleId} the copy's.
	 */
	public Map<String, Entry> stateByVersion() {
		Map<String, Entry> last = new LinkedHashMap<>();
		for (Entry e : entries) {
			if (e.entityId() != null && !FAILED.equals(e.action())) {
				last.put(versionKey(e.entityId(), e.versionNumber()), e);
			}
		}
		return last;
	}

	/** The failures since each version's last swap or rollback. */
	public List<Entry> failures() {
		Map<String, Entry> last = new LinkedHashMap<>();
		for (Entry e : entries) {
			if (e.entityId() != null) {
				last.put(versionKey(e.entityId(), e.versionNumber()), e);
			}
		}
		return last.values().stream().filter(e -> FAILED.equals(e.action())).toList();
	}

	public static String versionKey(String entityId, long versionNumber) {
		return entityId + "." + versionNumber;
	}
}
