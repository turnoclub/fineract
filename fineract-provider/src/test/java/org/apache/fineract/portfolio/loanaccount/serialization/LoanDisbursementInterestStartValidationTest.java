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
package org.apache.fineract.portfolio.loanaccount.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.dataqueries.service.EntityDatatableChecksWritePlatformService;
import org.apache.fineract.portfolio.calendar.domain.CalendarInstanceRepository;
import org.apache.fineract.portfolio.loanaccount.data.HolidayDetailDTO;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.service.LoanUtilService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProduct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoanDisbursementInterestStartValidationTest {

    private final FromJsonHelper json = new FromJsonHelper();
    private LoanTransactionValidatorImpl validator;

    @BeforeEach
    void setUp() {
        final LoanRepositoryWrapper repository = mock(LoanRepositoryWrapper.class);
        final LoanUtilService util = mock(LoanUtilService.class);
        validator = new LoanTransactionValidatorImpl(json, null, null, repository, null, util,
                mock(EntityDatatableChecksWritePlatformService.class), mock(CalendarInstanceRepository.class), null,
                mock(LoanDisbursementValidator.class), null, null, null);
        final Loan loan = mock(Loan.class);
        final LoanProduct product = mock(LoanProduct.class);
        when(repository.findOneWithNotFoundDetection(1L, true)).thenReturn(loan);
        when(loan.getLoanProduct()).thenReturn(product);
        when(loan.loanProduct()).thenReturn(product);
        when(loan.getStatus()).thenReturn(LoanStatus.APPROVED);
        when(loan.isApproved()).thenReturn(true);
        when(loan.isNotDisbursed()).thenReturn(true);
        final ScheduleGeneratorDTO dto = mock(ScheduleGeneratorDTO.class);
        final HolidayDetailDTO holidays = mock(HolidayDetailDTO.class);
        when(util.buildScheduleGeneratorDTO(loan, null)).thenReturn(dto);
        when(dto.getHolidayDetailDTO()).thenReturn(holidays);
        when(holidays.isAllowTransactionsOnHoliday()).thenReturn(true);
        when(holidays.isAllowTransactionsOnNonWorkingDay()).thenReturn(true);
    }

    private JsonCommand command(String field) {
        return JsonCommand.fromJsonElement(1L, json.parse("""
                {"locale":"en", "dateFormat":"dd MMMM yyyy", "actualDisbursementDate":"20 May 2025"%s}
                """.formatted(field)), json);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void acceptsProvidedOrOmittedInterestStart(boolean transfer) {
        validator.validateDisbursement(command(", \"interestChargedFromDate\": \"21 May 2025\""), transfer, 1L);
        validator.validateDisbursement(command(""), transfer, 1L);
    }

    @ParameterizedTest
    @ValueSource(strings = { "null", "\"\"", "\"2025-05-21\"", "{}" })
    void rejectsInvalidInterestStart(String value) {
        final var exception = assertThrows(PlatformApiDataValidationException.class,
                () -> validator.validateDisbursement(command(", \"interestChargedFromDate\": " + value), false, 1L));
        assertEquals("interestChargedFromDate", exception.getErrors().getFirst().getParameterName());
    }
}
