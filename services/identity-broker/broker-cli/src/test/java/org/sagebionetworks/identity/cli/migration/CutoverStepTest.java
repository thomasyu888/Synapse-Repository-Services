package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.sagebionetworks.identity.cli.migration.Fixtures.BUCKET;
import static org.sagebionetworks.identity.cli.migration.Fixtures.LEGACY;
import static org.sagebionetworks.identity.cli.migration.Fixtures.NOW;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sagebionetworks.identity.cli.migration.CutoverStep.CutoverReport;
import org.sagebionetworks.identity.cli.migration.IndexRows.OtherRevision;
import org.sagebionetworks.identity.cli.migration.LegacyIndexReader.LegacyObject;

public class CutoverStepTest {

	static final LocalDate TODAY = LocalDate.parse("2026-11-14");

	Manifest m;
	InMemoryObjectStore store;
	Journal journal;
	Map<String, List<String>> usesByKey = new HashMap<>();
	List<Integer> checks = new ArrayList<>();
	CutoverStep step;

	@BeforeEach
	public void before() {
		IndexRows rows = Fixtures.rows();
		// 501's file handle is in another project too: its object stays.
		rows.otherRevisions().add(new OtherRevision(900, 1, 501, 800L));
		m = ManifestBuilder.build(rows, LEGACY, Set.of(1L), NOW);
		store = Fixtures.storeWithLegacyObjects(m);
		journal = Journal.inMemory();
		step = new CutoverStep(store, objects -> {
			checks.add(objects.size());
			Map<LegacyObject, List<String>> out = new HashMap<>();
			objects.forEach(o -> out.put(o, usesByKey.getOrDefault(o.key(), List.of())));
			return out;
		});
	}

	void allSwapped() {
		m.files().forEach(f -> f.versions().forEach(v -> journal.version(NOW, Journal.SWAPPED, v.entityId(),
				v.versionNumber(), f.fileHandleId(), "9" + f.fileHandleId(), null)));
	}

	Map<String, String> tagsOf(int i) {
		return store.get(LEGACY, m.files().get(i).key()).tags;
	}

	@Test
	public void testCutover() {
		allSwapped();

		// call under test
		CutoverReport r = step.cutover(m, "sha", BUCKET, journal, TODAY);

		assertEquals("2026-11-14", r.cutoverOn());
		assertEquals(1, r.marked().size());
		assertEquals(List.of("500"), r.marked().get(0).fileHandleIds());
		assertEquals(Map.of("synapse-migrated-to", BUCKET, "synapse-migrated-on", "2026-11-14"), tagsOf(0));
		// Kept for the other project, with the reason; untouched.
		assertEquals(1, r.kept().size());
		assertTrue(r.kept().get(0).reasons().get(0).contains("project syn800"), r.kept().get(0).reasons().toString());
		assertEquals(Map.of(), tagsOf(1));
		// Only the candidate is checked again against the database.
		assertEquals(List.of(1), checks);
		assertNull(r.retiredOn());
	}

	@Test
	public void testSomethingNewUsesTheObject() {
		allSwapped();
		usesByKey.put(m.files().get(0).key(), List.of("version syn950.1 uses file handle 500"));

		CutoverReport r = step.cutover(m, "sha", BUCKET, journal, TODAY);

		assertEquals(0, r.marked().size());
		assertEquals(2, r.kept().size());
		assertEquals(Map.of(), tagsOf(0));
	}

	@Test
	public void testNotAllSwapped() {
		journal.version(NOW, Journal.SWAPPED, "syn102", 1, "500", "9500", null);

		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> step.cutover(m, "sha", BUCKET, journal, TODAY));

		assertTrue(e.getMessage().contains("syn102.2") && e.getMessage().contains("syn103.1"), e.getMessage());
		assertTrue(store.tagWrites.isEmpty());
	}

	@Test
	public void testRetire() {
		allSwapped();
		CutoverReport r = step.cutover(m, "sha", BUCKET, journal, TODAY);

		assertThrows(IllegalStateException.class, () -> step.retire(r, 30, TODAY.plusDays(29)));

		// call under test
		CutoverReport retired = step.retire(r, 30, TODAY.plusDays(30));

		assertEquals("2026-12-14", retired.retiredOn());
		assertTrue(retired.marked().get(0).retired());
		// Synapse's archive tag, which the data bucket's lifecycle rule expires.
		assertEquals("archive", tagsOf(0).get("synapse-status"));
		assertFalse(tagsOf(1).containsKey("synapse-status"));
	}

	@Test
	public void testRetireChecksAgain() {
		allSwapped();
		CutoverReport r = step.cutover(m, "sha", BUCKET, journal, TODAY);
		usesByKey.put(m.files().get(0).key(), List.of("wiki 42 (attachment)"));

		CutoverReport retired = step.retire(r, 30, TODAY.plusDays(31));

		assertEquals(0, retired.marked().size());
		assertEquals(2, retired.kept().size());
		assertEquals(Map.of(), tagsOf(0));
	}

	@Test
	public void testUnmark() {
		allSwapped();
		CutoverReport r = step.retire(step.cutover(m, "sha", BUCKET, journal, TODAY), 0, TODAY);

		// call under test
		assertEquals(1, step.unmark(r));

		assertEquals(Map.of(), tagsOf(0));
	}
}
