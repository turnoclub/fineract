/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.portfolio.loanaccount.loanschedule.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.LocalDate;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

public class CutoffFirstRepaymentDateResolverTest {

    private JdbcTemplate jdbcTemplate;
    private CutoffFirstRepaymentDateResolver resolver;

    @BeforeEach
    public void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        resolver = new CutoffFirstRepaymentDateResolver(jdbcTemplate);
    }

    private void givenConfig(final int installmentDay, final int cutoffDay) {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(new int[] { installmentDay, cutoffDay });
    }

    // DMI convention: installment day 5, cutoff 20.
    @Test
    public void anchorOnCutoffDayGetsNextMonth() {
        givenConfig(5, 20);
        assertEquals(LocalDate.of(2026, 2, 5), resolver.resolve(7L, LocalDate.of(2026, 1, 20)));
    }

    @Test
    public void anchorAfterCutoffDaySkipsAMonth() {
        givenConfig(5, 20);
        assertEquals(LocalDate.of(2026, 3, 5), resolver.resolve(7L, LocalDate.of(2026, 1, 21)));
    }

    // Vivriti convention: installment day 5, cutoff 15 (regression).
    @Test
    public void vivritiCutoffFifteen() {
        givenConfig(5, 15);
        assertEquals(LocalDate.of(2025, 2, 5), resolver.resolve(7L, LocalDate.of(2025, 1, 10)));
        assertEquals(LocalDate.of(2025, 3, 5), resolver.resolve(7L, LocalDate.of(2025, 1, 16)));
    }

    @Test
    public void installmentDayIsClampedToMonthLength() {
        givenConfig(31, 20);
        assertEquals(LocalDate.of(2026, 2, 28), resolver.resolve(7L, LocalDate.of(2026, 1, 15)));
    }

    @Test
    public void returnsNullWithoutConfigRow() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L))).thenReturn(null);
        assertNull(resolver.resolve(7L, LocalDate.of(2026, 1, 15)));
    }

    @ParameterizedTest
    @ValueSource(strings = { "42P01", "42703", "42S02", "42S22" })
    public void returnsNullWhenConfigTableOrColumnIsAbsent(String state) {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new BadSqlGrammarException("query", "sql", new SQLException("missing schema object", state)));
        assertNull(resolver.resolve(7L, LocalDate.of(2026, 1, 15)));
    }

    @Test
    public void returnsNullForNullInputsWithoutQuerying() {
        assertNull(resolver.resolve(null, LocalDate.of(2026, 1, 15)));
        assertNull(resolver.resolve(7L, null));
        verifyNoInteractions(jdbcTemplate);
    }

    private Loan loanWith(final LocalDate stored, final LocalDate expectedDisbursement, final LocalDate interestChargedFrom) {
        final Loan loan = mock(Loan.class);
        final LoanProduct product = mock(LoanProduct.class);
        when(product.getId()).thenReturn(7L);
        when(loan.loanProduct()).thenReturn(product);
        when(loan.getExpectedFirstRepaymentOnDate()).thenReturn(stored);
        when(loan.getExpectedDisbursedOnLocalDate()).thenReturn(expectedDisbursement);
        when(loan.getInterestChargedFromDate()).thenReturn(interestChargedFrom);
        return loan;
    }

    // Created with expected disbursement 7 Dec (-> 5 Jan), actually disbursed 21 Dec (-> 5 Feb).
    @Test
    public void disbursementAfterCutoffMovesDerivedFirstRepaymentDate() {
        givenConfig(5, 20);
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 7), null);
        assertEquals(LocalDate.of(2027, 2, 5), resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
    }

    // Approval overwrites the expected disbursement date with the new one, so it can't be used to detect a derived date.
    @Test
    public void worksWhenApprovalAlreadyMovedExpectedDisbursementDate() {
        givenConfig(5, 20);
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 21), null);
        assertEquals(LocalDate.of(2027, 2, 5), resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
    }

    @Test
    public void disbursementWithinSameCutoffWindowChangesNothing() {
        givenConfig(5, 20);
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 7), null);
        assertNull(resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 15), null));
    }

    @Test
    public void callerSuppliedFirstRepaymentDateIsKept() {
        givenConfig(5, 20);
        final Loan loan = loanWith(LocalDate.of(2027, 3, 12), LocalDate.of(2026, 12, 7), null);
        assertNull(resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
    }

    @Test
    public void interestChargedFromDateStaysTheAnchorOnDisbursement() {
        givenConfig(5, 20);
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 10));
        assertNull(resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
    }

    @Test
    public void finalInterestStartMovesProvisionalFirstEmiAcrossCutoff() {
        givenConfig(5, 20);
        final LocalDate disbursement = LocalDate.of(2026, 4, 18);
        final LocalDate provisionalDue = LocalDate.of(2026, 5, 5);
        final Loan loan = loanWith(provisionalDue, disbursement, disbursement);
        assertEquals(provisionalDue, resolver.resolve(7L, disbursement));
        assertNull(resolver.resolveOnDisbursement(loan, disbursement, null));
        assertEquals(LocalDate.of(2026, 6, 5), resolver.resolveOnDisbursement(loan, disbursement, LocalDate.of(2026, 4, 21)));
    }

    @Test
    public void multiTrancheLoanIsNotRecalculated() {
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 7), null);
        when(loan.isMultiDisburmentLoan()).thenReturn(true);
        assertNull(resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    public void productWithoutConfigIsNotRecalculated() {
        final Loan loan = loanWith(LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 7), null);
        assertNull(resolver.resolveOnDisbursement(loan, LocalDate.of(2026, 12, 21), null));
    }

    @Test
    public void unrelatedSqlGrammarFailurePropagates() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new BadSqlGrammarException("query", "sql", new SQLException("syntax error", "42601")));
        assertThrows(BadSqlGrammarException.class, () -> resolver.resolve(7L, LocalDate.of(2026, 1, 15)));
    }

    @Test
    public void unexpectedDataAccessFailurePropagatesInsteadOfFallingBack() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new DataAccessResourceFailureException("connection lost"));
        assertThrows(DataAccessResourceFailureException.class, () -> resolver.resolve(7L, LocalDate.of(2026, 1, 15)));
    }
}
