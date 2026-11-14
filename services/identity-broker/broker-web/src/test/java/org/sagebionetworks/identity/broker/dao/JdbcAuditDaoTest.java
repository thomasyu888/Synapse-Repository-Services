package org.sagebionetworks.identity.broker.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.audit.AuditChain;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
public class JdbcAuditDaoTest {

	static final Instant NOW = Instant.parse("2026-11-13T12:00:00Z");

	@Mock
	JdbcTemplate jdbc;
	@Mock
	TransactionTemplate tx;

	JdbcAuditDao dao;

	@BeforeEach
	public void before() {
		when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
		dao = new JdbcAuditDao(jdbc, tx, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	static AuditEntry draft() {
		return AuditEntry.draft(AuditEvent.CREDENTIALS, "kc-1", "7", "100", "syn102", "read_only", "ALLOWED", null,
				"arn:s", null);
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testFirstRowStartsFromGenesis() {
		when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
		AuditEntry e = dao.append(draft());
		assertEquals(1L, e.id());
		assertEquals(AuditChain.GENESIS, e.prevHash());
		assertEquals(AuditChain.computeHash(e), e.hash());
		assertEquals("2026-11-13T12:00:00.000Z", e.at());
		verify(jdbc).update(anyString(), eq(1L), eq("2026-11-13T12:00:00.000Z"), eq("CREDENTIALS"), eq("kc-1"), eq("7"),
				eq("100"), eq("syn102"), eq("read_only"), eq("ALLOWED"), eq(null), eq("arn:s"), eq(null),
				eq(AuditChain.GENESIS), eq(e.hash()));
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testRetriesWhenAnotherWriterTookThePosition() {
		AuditEntry first = AuditChain.seal(draft(), null, NOW);
		AuditEntry second = AuditChain.seal(draft(), first, NOW);
		when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of(first)).thenReturn(List.of(second));
		when(jdbc.update(anyString(), any(Object[].class))).thenThrow(new DuplicateKeyException("dup")).thenReturn(1);

		AuditEntry e = dao.append(draft());

		assertEquals(3L, e.id());
		assertEquals(second.hash(), e.prevHash());
		verify(jdbc, times(2)).update(anyString(), any(Object[].class));
	}

	@SuppressWarnings("unchecked")
	@Test
	public void testGivesUp() {
		when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
		when(jdbc.update(anyString(), any(Object[].class))).thenThrow(new DuplicateKeyException("dup"));
		assertThrows(DuplicateKeyException.class, () -> dao.append(draft()));
	}
}
