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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

public class BrokenPeriodMethodResolverTest {

    private JdbcTemplate jdbcTemplate;
    private BrokenPeriodMethodResolver resolver;

    @BeforeEach
    public void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        resolver = new BrokenPeriodMethodResolver(jdbcTemplate);
    }

    @Test
    public void returnsConfiguredMethodForProduct() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        assertEquals(BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC, resolver.resolve(7L));
    }

    @Test
    public void returnsNullWhenNoConfigRow() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L))).thenReturn(null);
        assertNull(resolver.resolve(7L));
    }

    @Test
    public void returnsNullForNullProductIdWithoutQuerying() {
        assertNull(resolver.resolve(null));
        verifyNoInteractions(jdbcTemplate);
    }

    @ParameterizedTest
    @ValueSource(strings = { "42P01", "42703", "42S02", "42S22" })
    public void returnsNullWhenConfigTableOrColumnIsAbsent(String state) {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new BadSqlGrammarException("query", "sql", new SQLException("missing schema object", state)));
        assertNull(resolver.resolve(7L));
    }

    @Test
    public void unrelatedSqlGrammarFailurePropagates() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new BadSqlGrammarException("query", "sql", new SQLException("syntax error", "42601")));
        assertThrows(BadSqlGrammarException.class, () -> resolver.resolve(7L));
    }

    @Test
    public void unexpectedDataAccessFailurePropagatesInsteadOfFallingBack() {
        when(jdbcTemplate.query(anyString(), any(ResultSetExtractor.class), eq(7L)))
                .thenThrow(new DataAccessResourceFailureException("connection lost"));
        assertThrows(DataAccessResourceFailureException.class, () -> resolver.resolve(7L));
    }
}
