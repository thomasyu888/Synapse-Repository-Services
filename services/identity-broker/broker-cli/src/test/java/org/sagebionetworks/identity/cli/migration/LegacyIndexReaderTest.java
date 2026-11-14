package org.sagebionetworks.identity.cli.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;

import org.junit.jupiter.api.Test;

public class LegacyIndexReaderTest {

	@Test
	public void testQueriesOnlyRead() {
		for (String sql : LegacyIndexReader.QUERIES) {
			String s = sql.toUpperCase(Locale.ROOT);
			assertTrue(s.startsWith("SELECT ") || s.startsWith("WITH RECURSIVE "), sql);
			for (String verb : new String[] { "INSERT ", "UPDATE ", "DELETE ", "REPLACE ", "DROP ", "ALTER ", "CREATE " }) {
				assertFalse(s.contains(verb), sql);
			}
		}
	}

	@Test
	public void testQueriesUseOnlyTheGrantedTables() {
		String all = String.join(" ", LegacyIndexReader.QUERIES);
		for (String word : all.split("[^A-Z0-9_]+")) {
			if (word.matches("[A-Z][A-Z0-9_]+") && (all.contains("FROM " + word) || all.contains("JOIN " + word))) {
				assertTrue(LegacyIndexReader.TABLES.contains(word) || word.equals("T") || word.equals("A"), word);
			}
		}
	}

	@Test
	public void testPlaceholders() {
		assertEquals("?, ?, ?", LegacyIndexReader.placeholders(3));
	}
}
