package org.sagebionetworks.s3gateway.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

public class ProjectListerTest {

	@Test
	public void testCompareKeysWithSpaceBeforeSlash() {
		// call under test
		assertTrue(ProjectLister.compareKeys("a b.txt", "a/x.txt") < 0);
	}

	@Test
	public void testCompareKeysWithPrefix() {
		// call under test
		assertTrue(ProjectLister.compareKeys("data", "data/raw") < 0);
		assertEquals(0, ProjectLister.compareKeys("data/", "data/"));
	}

	@Test
	public void testCompareKeysWithCharactersBeyondBasicPlane() {
		// U+E000 and U+1F600: Java's own order puts the emoji (its surrogate 0xD83D) first, S3's UTF-8 order last
		String privateUse = "";
		String emoji = "😀";
		assertTrue(emoji.compareTo(privateUse) < 0);
		// call under test
		assertTrue(ProjectLister.compareKeys(privateUse, emoji) < 0);
	}

	@Test
	public void testCompareKeysSortsAsS3Does() {
		List<String> keys = new ArrayList<>(List.of("data/raw/r1.csv", "a/x.txt", "Zeta.csv", "a b.txt",
				"données.csv", "data/participants.csv"));
		// call under test
		keys.sort(ProjectLister::compareKeys);
		assertEquals(List.of("Zeta.csv", "a b.txt", "a/x.txt", "data/participants.csv", "data/raw/r1.csv",
				"données.csv"), keys);
	}
}
