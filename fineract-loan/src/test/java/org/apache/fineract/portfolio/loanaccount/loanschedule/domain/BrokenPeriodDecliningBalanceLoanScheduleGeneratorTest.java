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
package org.apache.fineract.portfolio.loanaccount.loanschedule.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.monetary.mapper.CurrencyMapper;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.loanschedule.service.BrokenPeriodMethodResolver;
import org.apache.fineract.portfolio.loanproduct.domain.InterestCalculationPeriodMethod;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.MockedStatic;

/**
 * Pinned-value tests for the per-product broken-period first-installment math. The stock (super) computation is driven
 * through a mocked {@link LoanApplicationTerms} whose interest/principal calculators return the plain 30-day-month
 * values, matching what the real cumulative generator produces under SAME_AS_REPAYMENT_PERIOD.
 *
 * Golden vectors come from DMI_Logic_Validation.xlsx (5,143 real DMI schedules) and the Vivriti parity harness.
 */
public class BrokenPeriodDecliningBalanceLoanScheduleGeneratorTest {

    // Tenant convention: rounding-mode 4 (HALF_UP), INR with 2 decimals.
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = mockStatic(MoneyHelper.class);
    private static final MathContext MC = new MathContext(19, RoundingMode.HALF_UP);
    private static final MonetaryCurrency INR = new MonetaryCurrency("INR", 2, 0);
    private static final Long PRODUCT_ID = 7L;

    private BrokenPeriodMethodResolver resolver;
    private LoanApplicationTerms terms;
    private BrokenPeriodDecliningBalanceLoanScheduleGenerator generator;

    @BeforeEach
    public void setUp() {
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_UP);
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(MC);
        resolver = mock(BrokenPeriodMethodResolver.class);
        terms = mock(LoanApplicationTerms.class);
        generator = new BrokenPeriodDecliningBalanceLoanScheduleGenerator(mock(ScheduledDateGenerator.class),
                mock(PaymentPeriodsInOneYearCalculator.class), mock(LoanTransactionRepository.class), mock(CurrencyMapper.class), resolver);
    }

    @AfterAll
    public static void tearDown() {
        MONEY_HELPER.close();
    }

    private void givenLoan(final BigDecimal principal, final BigDecimal annualRate, final int tenure, final LocalDate interestStart,
            final String method) {
        when(resolver.resolve(PRODUCT_ID)).thenReturn(method);
        when(terms.getLoanProductId()).thenReturn(PRODUCT_ID);
        when(terms.getInterestCalculationPeriodMethod()).thenReturn(InterestCalculationPeriodMethod.SAME_AS_REPAYMENT_PERIOD);
        when(terms.getExpectedDisbursementDate()).thenReturn(interestStart);
        when(terms.getAnnualNominalInterestRate()).thenReturn(annualRate);
        when(terms.getNumberOfRepayments()).thenReturn(tenure);
        when(terms.getPrincipalGrace()).thenReturn(0);
        // Stock SAME_AS_REPAYMENT period-1 values: interest = OB * rate/1200, principal = unroundedEMI - interest.
        final BigDecimal monthlyRate = annualRate.divide(BigDecimal.valueOf(1200), MC);
        final BigDecimal stockInterest = principal.multiply(monthlyRate, MC);
        final BigDecimal pow = BigDecimal.ONE.add(monthlyRate).pow(tenure, MC);
        final BigDecimal emiUnrounded = principal.multiply(monthlyRate, MC)
                .divide(BigDecimal.ONE.subtract(BigDecimal.ONE.divide(pow, MC)), MC);
        when(terms.calculateTotalInterestForPeriod(any(), any(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(new PrincipalInterest(Money.zero(INR, MC), Money.of(INR, stockInterest, MC), Money.zero(INR, MC)));
        when(terms.calculateTotalPrincipalForPeriod(any(), any(), anyInt(), any(), any()))
                .thenReturn(Money.of(INR, emiUnrounded.subtract(stockInterest), MC));
        when(terms.adjustPrincipalIfLastRepaymentPeriod(any(), any(), anyInt())).thenAnswer(AdditionalAnswers.returnsFirstArg());
    }

    private PrincipalInterest generate(final BigDecimal principal, final LocalDate periodStart, final LocalDate periodEnd,
            final int periodNumber) {
        final Money outstanding = Money.of(INR, principal, MC);
        return generator.calculatePrincipalInterestComponentsForPeriod(mock(PaymentPeriodsInOneYearCalculator.class), BigDecimal.ZERO,
                Money.zero(INR, MC), Money.zero(INR, MC), Money.zero(INR, MC), Money.zero(INR, MC), outstanding, terms, periodNumber, MC,
                new TreeMap<>(), new HashMap<>(), periodStart, periodEnd, new ArrayList<>());
    }

    // --- DMI: ADJUSTED_DAYS_SYMMETRIC ---

    @Test
    public void dmiLongBrokenPeriodSurchargesFirstInstallment() {
        // xlsx golden: 312000 @22%/36m, interest start 21-Apr-2026 (30d month), first coupon 05-Jun-2026:
        // raw 45 days, adjusted 45; EMI 11915.42, first installment 14775.42 (interest 8580.00, principal 6195.42).
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        assertEquals(new BigDecimal("8580.00"), result.interest().getAmount());
        assertEquals(new BigDecimal("6195.42"), result.principal().getAmount());
    }

    @Test
    public void dmiShortBrokenPeriodShrinksFirstInstallmentBelowEmi() {
        // xlsx golden: 320000 @23%/36m, interest start 14-Jul-2025 (31d month -> -1), first coupon 05-Aug-2025:
        // raw 22 days, adjusted 21; EMI 12387.11, first installment 10547.11 (interest 4293.33, principal 6253.78).
        final BigDecimal principal = BigDecimal.valueOf(320000);
        givenLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2025, 7, 14), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2025, 7, 5), LocalDate.of(2025, 8, 5), 1);
        assertEquals(new BigDecimal("4293.33"), result.interest().getAmount());
        assertEquals(new BigDecimal("6253.78"), result.principal().getAmount());
    }

    @Test
    public void dmiFebruaryStartAddsTwoDays() {
        // 300000 @22%/36m, interest start 10-Feb-2026 (28d month -> +2), first coupon 05-Mar-2026:
        // raw 23 days, adjusted 25; interest = 300000*22/36000*25 = 4583.33.
        final BigDecimal principal = BigDecimal.valueOf(300000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 2, 10), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 2, 5), LocalDate.of(2026, 3, 5), 1);
        assertEquals(new BigDecimal("4583.33"), result.interest().getAmount());
    }

    @Test
    public void dmiAdjustedThirtyDayBoundaryReturnsStock() {
        // Interest start 05-Dec-2026 (31d month): raw 31, adjusted 30 -> stock result must be returned as-is.
        final BigDecimal principal = BigDecimal.valueOf(300000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 12, 5), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 12, 5), LocalDate.of(2027, 1, 5), 1);
        // stock 30-day interest = 300000*22/1200 = 5500.00
        assertEquals(new BigDecimal("5500.00"), result.interest().getAmount());
    }

    @Test
    public void dmiAnchorsOnInterestChargedFromDateWhenPresent() {
        // Disbursed 18-Apr but interest runs from 21-Apr: same numbers as the long-broken-period golden.
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 18), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        when(terms.getInterestChargedFromLocalDate()).thenReturn(LocalDate.of(2026, 4, 21));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        assertEquals(new BigDecimal("8580.00"), result.interest().getAmount());
        assertEquals(new BigDecimal("6195.42"), result.principal().getAmount());
    }

    // --- DMI: DAYS_360_SYMMETRIC ---

    private void givenDmiLoan(final BigDecimal principal, final BigDecimal annualRate, final int tenure, final LocalDate interestStart) {
        givenLoan(principal, annualRate, tenure, interestStart, BrokenPeriodMethodResolver.DAYS_360_SYMMETRIC);
        when(terms.getPrincipal()).thenReturn(Money.of(INR, principal, MC));
        when(terms.getRepaymentPeriodFrequencyType()).thenReturn(PeriodFrequencyType.MONTHS);
        when(terms.getRepaymentEvery()).thenReturn(1);
        when(terms.isLastRepaymentPeriod(anyInt())).thenAnswer(inv -> (int) inv.getArgument(0) == tenure);
    }

    // DMI loan 44823: 328500 @22%/36m, interest from 26-Feb-2025, first due 05-Apr-2025 (39 days on 30/360).
    private static final double[] DMI_44823_PRINCIPAL = { 6523.07, 6642.65, 6764.44, 6888.45, 7014.74, 7143.34, 7274.3, 7407.67, 7543.47,
            7681.77, 7822.6, 7966.02, 8112.06, 8260.78, 8412.23, 8566.45, 8723.51, 8883.44, 9046.3, 9212.15, 9381.04, 9553.02, 9728.16,
            9906.51, 10088.13, 10273.08, 10461.42, 10653.21, 10848.52, 11047.41, 11249.95, 11456.2, 11666.23, 11880.11, 12097.91,
            12319.66 };
    private static final double[] DMI_44823_INTEREST = { 7829.23, 5902.91, 5781.12, 5657.11, 5530.82, 5402.22, 5271.26, 5137.89, 5002.09,
            4863.79, 4722.96, 4579.54, 4433.5, 4284.78, 4133.33, 3979.11, 3822.05, 3662.12, 3499.26, 3333.41, 3164.52, 2992.54, 2817.4,
            2639.05, 2457.43, 2272.48, 2084.14, 1892.35, 1697.04, 1498.15, 1295.61, 1089.36, 879.33, 665.45, 447.65, 225.86 };

    // DMI loan 47384: 330945 @24%/48m, interest from 18-Mar-2025, first due 05-Apr-2025 (17 days).
    private static final double[] DMI_47384_PRINCIPAL = { 4170.51, 4253.93, 4339.0, 4425.78, 4514.3, 4604.59, 4696.68, 4790.61, 4886.42,
            4984.15, 5083.83, 5185.51, 5289.22, 5395.01, 5502.91, 5612.96, 5725.22, 5839.73, 5956.52, 6075.65, 6197.17, 6321.11, 6447.53,
            6576.48, 6708.01, 6842.17, 6979.01, 7118.6, 7260.97, 7406.19, 7554.31, 7705.4, 7859.5, 8016.69, 8177.03, 8340.57, 8507.38,
            8677.53, 8851.08, 9028.1, 9208.66, 9392.84, 9580.69, 9772.31, 9967.75, 10167.11, 10370.45, 10577.83 };
    private static final double[] DMI_47384_INTEREST = { 3750.71, 6535.48, 6450.41, 6363.63, 6275.11, 6184.82, 6092.73, 5998.8, 5902.99,
            5805.26, 5705.58, 5603.9, 5500.19, 5394.4, 5286.5, 5176.45, 5064.19, 4949.68, 4832.89, 4713.76, 4592.24, 4468.3, 4341.88,
            4212.93, 4081.4, 3947.24, 3810.4, 3670.81, 3528.44, 3383.22, 3235.1, 3084.01, 2929.91, 2772.72, 2612.38, 2448.84, 2282.03,
            2111.88, 1938.33, 1761.31, 1580.75, 1396.57, 1208.72, 1017.1, 821.66, 622.3, 418.96, 211.55 };

    // DMI loan 47752: 408074 @22%/36m, interest from 05-Mar-2025, first due 05-Apr-2025 (exactly 30 days).
    private static final double[] DMI_47752_PRINCIPAL = { 8103.18, 8251.74, 8403.02, 8557.07, 8713.95, 8873.71, 9036.39, 9202.06, 9370.77,
            9542.56, 9717.51, 9895.66, 10077.08, 10261.83, 10449.96, 10641.55, 10836.64, 11035.31, 11237.63, 11443.65, 11653.45, 11867.1,
            12084.66, 12306.21, 12531.83, 12761.58, 12995.54, 13233.79, 13476.41, 13723.48, 13975.08, 14231.29, 14492.19, 14757.88,
            15028.44, 15303.8 };
    private static final double[] DMI_47752_INTEREST = { 7481.35, 7332.79, 7181.51, 7027.46, 6870.58, 6710.82, 6548.14, 6382.47, 6213.76,
            6041.97, 5867.02, 5688.87, 5507.45, 5322.7, 5134.57, 4942.98, 4747.89, 4549.22, 4346.9, 4140.88, 3931.08, 3717.43, 3499.87,
            3278.32, 3052.7, 2822.95, 2588.99, 2350.74, 2108.12, 1861.05, 1609.45, 1353.24, 1092.34, 826.65, 556.09, 280.56 };

    @Test
    public void days360SymmetricMatchesDmiScheduleWithFebruaryInBrokenPeriod() {
        givenDmiLoan(BigDecimal.valueOf(328500), BigDecimal.valueOf(22), 36, LocalDate.of(2025, 2, 26));
        assertNacSchedule(BigDecimal.valueOf(328500), LocalDate.of(2025, 4, 5), DMI_44823_PRINCIPAL, DMI_44823_INTEREST);
    }

    @Test
    public void days360SymmetricMatchesDmiScheduleWithShortBrokenPeriod() {
        givenDmiLoan(BigDecimal.valueOf(330945), BigDecimal.valueOf(24), 48, LocalDate.of(2025, 3, 18));
        assertNacSchedule(BigDecimal.valueOf(330945), LocalDate.of(2025, 4, 5), DMI_47384_PRINCIPAL, DMI_47384_INTEREST);
    }

    @Test
    public void days360SymmetricMatchesDmiScheduleWithThirtyDayFirstPeriod() {
        givenDmiLoan(BigDecimal.valueOf(408074), BigDecimal.valueOf(22), 36, LocalDate.of(2025, 3, 5));
        assertNacSchedule(BigDecimal.valueOf(408074), LocalDate.of(2025, 4, 5), DMI_47752_PRINCIPAL, DMI_47752_INTEREST);
    }

    @Test
    public void days360SymmetricStartOnThe31stCountsFromTheFirst() {
        // 340000 @24%/36m, interest start 31-Mar-2025, first due 05-May-2025: 34 days as on DMI's schedule.
        final BigDecimal principal = BigDecimal.valueOf(340000);
        givenDmiLoan(principal, BigDecimal.valueOf(24), 36, LocalDate.of(2025, 3, 31));
        final PrincipalInterest result = generate(principal, LocalDate.of(2025, 4, 5), LocalDate.of(2025, 5, 5), 1);
        // trunc(trunc(340000 * 24 / 1200) / 30 * 34) = trunc(6800.00 / 30 * 34) = 7706.66, as DMI shows
        assertEquals(new BigDecimal("7706.66"), result.interest().getAmount());
        // trunc(EMI) - trunc(month interest) = 13339.16 - 6800.00
        assertEquals(new BigDecimal("6539.16"), result.principal().getAmount());
    }

    @Test
    public void days360SymmetricTruncatesRegularInterestAndEmi() {
        // 383901.13 * 22 / 1200 = 7038.1874 -> 7038.18 (DMI loan 44179, installment 4); EMI 12602.4311 -> 12602.43.
        final BigDecimal principal = BigDecimal.valueOf(400000);
        givenDmiLoan(principal, BigDecimal.valueOf(22), 48, LocalDate.of(2025, 2, 12));
        final PrincipalInterest result = generator.calculatePrincipalInterestComponentsForPeriod(
                mock(PaymentPeriodsInOneYearCalculator.class), BigDecimal.ZERO, Money.zero(INR, MC), Money.zero(INR, MC),
                Money.zero(INR, MC), Money.zero(INR, MC),
                Money.of(INR, new BigDecimal("383901.13"), MC), terms, 4, MC, new TreeMap<>(), new HashMap<>(), LocalDate.of(2025, 5, 5),
                LocalDate.of(2025, 6, 5), new ArrayList<>());
        assertEquals(new BigDecimal("7038.18"), result.interest().getAmount());
        assertEquals(new BigDecimal("5564.25"), result.principal().getAmount());
    }

    @Test
    public void days360SymmetricRejectsUnsupportedTerms() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenDmiLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21));
        when(terms.isMultiDisburseLoan()).thenReturn(true);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), 2));
    }

    @Test
    public void brokenPeriodDays360() {
        assertEquals(39, BrokenPeriodDecliningBalanceLoanScheduleGenerator.brokenPeriodDays360(LocalDate.of(2025, 2, 26),
                LocalDate.of(2025, 4, 5)));
        assertEquals(34, BrokenPeriodDecliningBalanceLoanScheduleGenerator.brokenPeriodDays360(LocalDate.of(2025, 3, 31),
                LocalDate.of(2025, 5, 5)));
        assertEquals(37, BrokenPeriodDecliningBalanceLoanScheduleGenerator.brokenPeriodDays360(LocalDate.of(2025, 2, 28),
                LocalDate.of(2025, 4, 5)));
        assertEquals(65, BrokenPeriodDecliningBalanceLoanScheduleGenerator.brokenPeriodDays360(LocalDate.of(2026, 11, 30),
                LocalDate.of(2027, 2, 5)));
    }

    // --- Legacy (null method) and Vivriti (ACTUAL_DAYS_SURCHARGE) ---

    @Test
    public void legacyShortBrokenPeriodKeepsInstallmentEqualToEmi() {
        // Vivriti-style: 420000 @21.18%/24m disbursed 10-Jan-2025, first EMI 05-Feb-2025 -> 26 actual days.
        // Interest = 420000*21.18/36000*26 = 6424.60; installment stays = stock EMI (interest saved moves to
        // principal).
        final BigDecimal principal = BigDecimal.valueOf(420000);
        givenLoan(principal, BigDecimal.valueOf(21.18), 24, LocalDate.of(2025, 1, 10), null);
        final PrincipalInterest result = generate(principal, LocalDate.of(2025, 1, 5), LocalDate.of(2025, 2, 5), 1);
        assertEquals(new BigDecimal("6424.60"), result.interest().getAmount());
        // installment == stock EMI: principal + interest must equal the stock principal + stock 30-day interest
        final BigDecimal stockEmi = new BigDecimal("14206.12").add(new BigDecimal("7413.00")); // unroundedEMI split
                                                                                               // @21.18%/24m
        assertEquals(stockEmi, result.principal().getAmount().add(result.interest().getAmount()));
    }

    @Test
    public void actualDaysSurchargeMatchesLegacyBehaviour() {
        final BigDecimal principal = BigDecimal.valueOf(420000);
        givenLoan(principal, BigDecimal.valueOf(21.18), 24, LocalDate.of(2025, 1, 10), BrokenPeriodMethodResolver.ACTUAL_DAYS_SURCHARGE);
        final PrincipalInterest explicit = generate(principal, LocalDate.of(2025, 1, 5), LocalDate.of(2025, 2, 5), 1);
        givenLoan(principal, BigDecimal.valueOf(21.18), 24, LocalDate.of(2025, 1, 10), null);
        final PrincipalInterest legacy = generate(principal, LocalDate.of(2025, 1, 5), LocalDate.of(2025, 2, 5), 1);
        assertEquals(legacy.interest().getAmount(), explicit.interest().getAmount());
        assertEquals(legacy.principal().getAmount(), explicit.principal().getAmount());
    }

    @Test
    public void legacyThirtyOneDayMonthDoesNotNormalize() {
        // Same dates as the DMI short golden but with NO config row: legacy counts 22 ACTUAL days (no -1).
        final BigDecimal principal = BigDecimal.valueOf(320000);
        givenLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2025, 7, 14), null);
        final PrincipalInterest result = generate(principal, LocalDate.of(2025, 7, 5), LocalDate.of(2025, 8, 5), 1);
        // 320000*23/36000*22 = 4497.78 (not the DMI 4293.33)
        assertEquals(new BigDecimal("4497.78"), result.interest().getAmount());
    }

    // --- Dispatch edges ---

    @Test
    public void standardMethodReturnsStockUntouched() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), BrokenPeriodMethodResolver.STANDARD);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        // stock values pass through even though the broken period is 45 days
        assertEquals(new BigDecimal("5720.00"), result.interest().getAmount());
    }

    @Test
    public void unknownMethodFailsLoudly() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), "ADJUSTED_DAY_SYMMETRIC"); // typo
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1));
    }

    @Test
    public void laterPeriodsOfFirstPeriodMethodsKeepStock() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 6, 5), LocalDate.of(2026, 7, 5), 2);
        assertEquals(new BigDecimal("5720.00"), result.interest().getAmount());
    }

    @Test
    public void memoizedMethodSkipsTheResolver() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        when(terms.isBrokenPeriodMethodResolved()).thenReturn(true);
        when(terms.getBrokenPeriodMethod()).thenReturn(BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        assertEquals(new BigDecimal("8580.00"), result.interest().getAmount());
        verifyNoInteractions(resolver);
    }

    @Test
    public void firstLookupIsMemoizedOnTheTerms() {
        final BigDecimal principal = BigDecimal.valueOf(312000);
        givenLoan(principal, BigDecimal.valueOf(22), 36, LocalDate.of(2026, 4, 21), BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        generate(principal, LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        verify(terms).setBrokenPeriodMethod(BrokenPeriodMethodResolver.ADJUSTED_DAYS_SYMMETRIC);
        verify(terms).setBrokenPeriodMethodResolved(true);
    }

    // --- Northern Arc: DAYS_360_LEVEL_EMI (every period) ---
    // Golden schedules copied from Turno's NorthernArcEmiServiceImplTest, which match NAC's own schedules/demands.

    // NACL-generated schedule: 335000 @ 23%, 36 months, disbursed 2026-11-10, EMI 12968.
    private static final double[] NAC_335000_PRINCIPAL = { 7617.25, 6693.2, 6821.3, 6952.1, 7085.3, 7221.2, 7359.5, 7500.8, 7644.5, 7790.9,
            7940.3, 8092.4, 8247.5, 8405.6, 8566.7, 8731.1, 8898.2, 9068.9, 9242.6, 9419.9, 9600.5, 9784.4, 9971.9, 10163, 10358, 10556.3,
            10758.8, 10964.9, 11175.2, 11389.4, 11607.5, 11830.1, 12056.9, 12287.9, 12523.4, 10672.55 };
    private static final double[] NAC_335000_INTEREST = { 5350.75, 6274.8, 6146.7, 6015.9, 5882.7, 5746.8, 5608.5, 5467.2, 5323.5, 5177.1,
            5027.7, 4875.6, 4720.5, 4562.4, 4401.3, 4236.9, 4069.8, 3899.1, 3725.4, 3548.1, 3367.5, 3183.6, 2996.1, 2805, 2610, 2411.7,
            2209.2, 2003.1, 1792.8, 1578.6, 1360.5, 1137.9, 911.1, 680.1, 444.6, 204.6 };

    // NAC demand schedule for loan 363491: 337900 @ 23%, 36 months, disbursed 2026-11-03, EMI 13081.
    private static final double[] NAC_363491_PRINCIPAL = { 6172.84, 6722.8, 6851.8, 6983.2, 7117.0, 7253.2, 7392.4, 7534.0, 7678.3, 7825.6,
            7975.6, 8128.6, 8284.3, 8443.0, 8605.0, 8769.7, 8938.0, 9109.3, 9283.9, 9461.8, 9643.0, 9827.8, 10016.2, 10208.2, 10403.8,
            10603.3, 10806.4, 11013.7, 11224.9, 11440.0, 11659.3, 11882.5, 12110.5, 12342.4, 12579.1, 13608.56 };
    private static final double[] NAC_363491_INTEREST = { 6908.16, 6358.2, 6229.2, 6097.8, 5964.0, 5827.8, 5688.6, 5547.0, 5402.7, 5255.4,
            5105.4, 4952.4, 4796.7, 4638.0, 4476.0, 4311.3, 4143.0, 3971.7, 3797.1, 3619.2, 3438.0, 3253.2, 3064.8, 2872.8, 2677.2, 2477.7,
            2274.6, 2067.3, 1856.1, 1641.0, 1421.7, 1198.5, 970.5, 738.6, 501.9, 260.7 };

    private void givenNacLoan(final BigDecimal principal, final BigDecimal annualRate, final int tenure, final LocalDate disbursement) {
        when(resolver.resolve(PRODUCT_ID)).thenReturn(BrokenPeriodMethodResolver.DAYS_360_LEVEL_EMI);
        when(terms.getLoanProductId()).thenReturn(PRODUCT_ID);
        when(terms.getInterestCalculationPeriodMethod()).thenReturn(InterestCalculationPeriodMethod.SAME_AS_REPAYMENT_PERIOD);
        when(terms.getExpectedDisbursementDate()).thenReturn(disbursement);
        when(terms.getAnnualNominalInterestRate()).thenReturn(annualRate);
        when(terms.getNumberOfRepayments()).thenReturn(tenure);
        when(terms.getPrincipal()).thenReturn(Money.of(INR, principal, MC));
        when(terms.getPrincipalGrace()).thenReturn(0);
        when(terms.getInterestPaymentGrace()).thenReturn(0);
        when(terms.getInterestChargingGrace()).thenReturn(0);
        when(terms.getRepaymentPeriodFrequencyType()).thenReturn(PeriodFrequencyType.MONTHS);
        when(terms.getRepaymentEvery()).thenReturn(1);
        when(terms.isLastRepaymentPeriod(anyInt())).thenAnswer(inv -> (int) inv.getArgument(0) == tenure);
    }

    /** Drives the generator period by period the way the cumulative generator does (balance carried forward). */
    private void assertNacSchedule(final BigDecimal principal, final LocalDate firstDue, final double[] expectedPrincipal,
            final double[] expectedInterest) {
        Money balance = Money.of(INR, principal, MC);
        LocalDate due = firstDue;
        LocalDate periodStart = firstDue.minusMonths(1); // nominal month start under SAME_AS_REPAYMENT
        for (int i = 0; i < expectedPrincipal.length; i++) {
            final PrincipalInterest result = generator.calculatePrincipalInterestComponentsForPeriod(
                    mock(PaymentPeriodsInOneYearCalculator.class), BigDecimal.ZERO, Money.zero(INR, MC), Money.zero(INR, MC),
                    Money.zero(INR, MC), Money.zero(INR, MC), balance, terms, i + 1, MC, new TreeMap<>(), new HashMap<>(), periodStart, due,
                    new ArrayList<>());
            assertEquals(0, BigDecimal.valueOf(expectedInterest[i]).compareTo(result.interest().getAmount()),
                    "interest #" + (i + 1) + " was " + result.interest().getAmount());
            assertEquals(0, BigDecimal.valueOf(expectedPrincipal[i]).compareTo(result.principal().getAmount()),
                    "principal #" + (i + 1) + " was " + result.principal().getAmount());
            balance = balance.minus(result.principal());
            periodStart = due;
            due = due.plusMonths(1);
        }
        assertEquals(0, BigDecimal.ZERO.compareTo(balance.getAmount()), "closing balance");
    }

    @Test
    public void nacScheduleMatchesNaclScheduleFor335000() {
        givenNacLoan(BigDecimal.valueOf(335000), BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        assertNacSchedule(BigDecimal.valueOf(335000), LocalDate.of(2026, 12, 5), NAC_335000_PRINCIPAL, NAC_335000_INTEREST);
    }

    @Test
    public void nacScheduleMatchesNacDemandsForLoan363491() {
        givenNacLoan(BigDecimal.valueOf(337900), BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 3));
        assertNacSchedule(BigDecimal.valueOf(337900), LocalDate.of(2026, 12, 5), NAC_363491_PRINCIPAL, NAC_363491_INTEREST);
    }

    // --- MAS Financial: ACTUAL_365_LEVEL_EMI ---

    private void givenMasLoan(final BigDecimal principal, final BigDecimal annualRate, final int tenure, final LocalDate disbursement) {
        givenNacLoan(principal, annualRate, tenure, disbursement);
        when(resolver.resolve(PRODUCT_ID)).thenReturn(BrokenPeriodMethodResolver.ACTUAL_365_LEVEL_EMI);
    }

    // MAS RPS loan 8654925: 321000 @23%/36m, disbursed 29-Apr-2026 (after the cutoff), first EMI 05-Jun-2026, EMI 12426.
    private static final double[] MAS_8654925_PRINCIPAL = { 4942, 6451, 6378, 6503, 6817, 6763, 7073, 7033, 7171, 7806, 7463, 7764,
            7761, 8058, 8070, 8227, 8518, 8554, 8841, 8894, 9068, 9450, 9430, 9704, 9803, 10073, 10192, 10391, 10653, 10802, 11058,
            11229, 11448, 11745, 11901, 14966 };
    private static final double[] MAS_8654925_INTEREST = { 7484, 5975, 6048, 5923, 5609, 5663, 5353, 5393, 5255, 4620, 4963, 4662, 4665,
            4368, 4356, 4199, 3908, 3872, 3585, 3532, 3358, 2976, 2996, 2722, 2623, 2353, 2234, 2035, 1773, 1624, 1368, 1197, 978, 681,
            525, 283 };

    // MAS RPS loan 8655255: 375000 @24%/48m, disbursed 06-May-2026, first EMI 05-Jun-2026; runs through Feb 2028 (leap).
    private static final double[] MAS_8655255_PRINCIPAL = { 4829, 4924, 4781, 4878, 5212, 5084, 5415, 5298, 5406, 6166, 5642, 5966,
            5879, 6199, 6125, 6250, 6566, 6511, 6824, 6783, 6921, 7395, 7213, 7517, 7513, 7813, 7825, 7985, 8279, 8316, 8607, 8661,
            8838, 9329, 9208, 9487, 9589, 9863, 9986, 10189, 10456, 10610, 10872, 11048, 11273, 11573, 11739, 12157 };
    private static final double[] MAS_8655255_INTEREST = { 7397, 7302, 7445, 7348, 7014, 7142, 6811, 6928, 6820, 6060, 6584, 6260, 6347,
            6027, 6101, 5976, 5660, 5715, 5402, 5443, 5305, 4831, 5013, 4709, 4713, 4413, 4401, 4241, 3947, 3910, 3619, 3565, 3388,
            2897, 3018, 2739, 2637, 2363, 2240, 2037, 1770, 1616, 1354, 1178, 953, 653, 487, 240 };

    // MAS RPS loan 8795209: 320000 @24%/36m, disbursed 21-Apr-2026, first EMI 05-May-2026 (14-day first period).
    private static final double[] MAS_8795209_PRINCIPAL = { 9609, 6228, 6555, 6489, 6621, 6943, 6897, 7216, 7185, 7332, 7972, 7644,
            7953, 7961, 8267, 8292, 8461, 8760, 8812, 9107, 9178, 9365, 9749, 9754, 10037, 10158, 10435, 10577, 10793, 11063, 11238,
            11503, 11702, 11941, 12220, 5983 };
    private static final double[] MAS_8795209_INTEREST = { 2946, 6327, 6000, 6066, 5934, 5612, 5658, 5339, 5370, 5223, 4583, 4911, 4602,
            4594, 4288, 4263, 4094, 3795, 3743, 3448, 3377, 3190, 2806, 2801, 2518, 2397, 2120, 1978, 1762, 1492, 1317, 1052, 853, 614,
            335, 122 };

    @Test
    public void actual365MatchesMasScheduleWithLongFirstPeriod() {
        givenMasLoan(BigDecimal.valueOf(321000), BigDecimal.valueOf(23), 36, LocalDate.of(2026, 4, 29));
        assertNacSchedule(BigDecimal.valueOf(321000), LocalDate.of(2026, 6, 5), MAS_8654925_PRINCIPAL, MAS_8654925_INTEREST);
    }

    @Test
    public void actual365MatchesMasScheduleThroughLeapYear() {
        givenMasLoan(BigDecimal.valueOf(375000), BigDecimal.valueOf(24), 48, LocalDate.of(2026, 5, 6));
        assertNacSchedule(BigDecimal.valueOf(375000), LocalDate.of(2026, 6, 5), MAS_8655255_PRINCIPAL, MAS_8655255_INTEREST);
    }

    @Test
    public void actual365MatchesMasScheduleWithShortFirstPeriod() {
        givenMasLoan(BigDecimal.valueOf(320000), BigDecimal.valueOf(24), 36, LocalDate.of(2026, 4, 21));
        assertNacSchedule(BigDecimal.valueOf(320000), LocalDate.of(2026, 5, 5), MAS_8795209_PRINCIPAL, MAS_8795209_INTEREST);
    }

    @Test
    public void actual365AnchorsFirstPeriodOnInterestChargedFromDate() {
        // Disbursed 25-Apr but interest from 29-Apr: same first installment as loan 8654925 (37 days).
        givenMasLoan(BigDecimal.valueOf(321000), BigDecimal.valueOf(23), 36, LocalDate.of(2026, 4, 25));
        when(terms.getInterestChargedFromLocalDate()).thenReturn(LocalDate.of(2026, 4, 29));
        final PrincipalInterest result = generate(BigDecimal.valueOf(321000), LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1);
        assertEquals(0, new BigDecimal("7484").compareTo(result.interest().getAmount()));
        assertEquals(0, new BigDecimal("4942").compareTo(result.principal().getAmount()));
    }

    @Test
    public void actual365RejectsUnsupportedTerms() {
        givenMasLoan(BigDecimal.valueOf(321000), BigDecimal.valueOf(23), 36, LocalDate.of(2026, 4, 29));
        when(terms.getPrincipalGrace()).thenReturn(1);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(BigDecimal.valueOf(321000), LocalDate.of(2026, 5, 5), LocalDate.of(2026, 6, 5), 1));
    }

    /**
     * NAC demand schedule fixture. The last principal is the balance carried through every installment, so any 0.30
     * rounding drift shows up there. The first due date is given explicitly (installment day 5; a disbursal after the
     * 20th moves it a further month).
     */
    private record NacLoan(String loanId, long amount, int rate, int tenure, LocalDate disbursement, LocalDate firstDue, long emi,
            String lastPrincipal, String lastInterest) {
    }

    private static final List<NacLoan> NAC_LOANS = List.of(
            new NacLoan("19464382", 335000, 23, 36, LocalDate.of(2026, 11, 10), LocalDate.of(2026, 12, 5), 12968, "10672.55", "204.6"),
            new NacLoan("19639079", 320000, 23, 42, LocalDate.of(2026, 11, 28), LocalDate.of(2027, 1, 5), 11162, "13997.58", "268.2"),
            new NacLoan("19636925", 342000, 23, 48, LocalDate.of(2026, 11, 28), LocalDate.of(2027, 1, 5), 10962, "14390.8", "275.7"),
            new NacLoan("19643125", 320000, 22, 42, LocalDate.of(2026, 11, 30), LocalDate.of(2027, 1, 5), 10992, "12783.6", "234.3"),
            new NacLoan("19636186", 328000, 22, 36, LocalDate.of(2026, 11, 27), LocalDate.of(2027, 1, 5), 12527, "15248.42", "279.6"),
            new NacLoan("19582247", 196000, 22, 30, LocalDate.of(2026, 11, 21), LocalDate.of(2027, 1, 5), 8553, "11154.32", "204.6"),
            new NacLoan("19640508", 300000, 23, 36, LocalDate.of(2026, 11, 29), LocalDate.of(2027, 1, 5), 11613, "13585.02", "260.4"),
            new NacLoan("19637918", 349500, 22, 36, LocalDate.of(2026, 11, 28), LocalDate.of(2027, 1, 5), 13348, "15859.16", "290.7"),
            new NacLoan("19639748", 360000, 23, 48, LocalDate.of(2026, 11, 29), LocalDate.of(2027, 1, 5), 11539, "14590.6", "279.6"));

    @Test
    public void nacScheduleMatchesNacDemandsForAllFixtureLoans() {
        for (final NacLoan loan : NAC_LOANS) {
            final BigDecimal principal = BigDecimal.valueOf(loan.amount());
            givenNacLoan(principal, BigDecimal.valueOf(loan.rate()), loan.tenure(), loan.disbursement());
            final String label = "loan " + loan.loanId() + " (" + loan.amount() + " @ " + loan.rate() + "%)";

            Money balance = Money.of(INR, principal, MC);
            LocalDate periodStart = loan.firstDue().minusMonths(1);
            LocalDate due = loan.firstDue();
            PrincipalInterest result = null;
            for (int i = 1; i <= loan.tenure(); i++) {
                result = generator.calculatePrincipalInterestComponentsForPeriod(mock(PaymentPeriodsInOneYearCalculator.class),
                        BigDecimal.ZERO, Money.zero(INR, MC), Money.zero(INR, MC), Money.zero(INR, MC), Money.zero(INR, MC), balance,
                        terms, i, MC, new TreeMap<>(), new HashMap<>(), periodStart, due, new ArrayList<>());
                if (i == 1) {
                    assertEquals(0, BigDecimal.valueOf(loan.emi()).compareTo(result.principal().plus(result.interest()).getAmount()),
                            label + " EMI");
                }
                balance = balance.minus(result.principal());
                periodStart = due;
                due = due.plusMonths(1);
            }
            assertEquals(0, new BigDecimal(loan.lastPrincipal()).compareTo(result.principal().getAmount()),
                    label + " last principal was " + result.principal().getAmount());
            assertEquals(0, new BigDecimal(loan.lastInterest()).compareTo(result.interest().getAmount()),
                    label + " last interest was " + result.interest().getAmount());
            assertEquals(0, BigDecimal.ZERO.compareTo(balance.getAmount()), label + " closing balance");
        }
    }

    @Test
    public void nacRoundsDailyRateToEightDecimals() {
        // 290449.30 x 23/36000 = 185.5648 (-> 185.56), but NAC applies 0.00063889 -> 185.5652 -> 185.57 x 30 days.
        givenNacLoan(BigDecimal.valueOf(342000), BigDecimal.valueOf(23), 48, LocalDate.of(2026, 11, 28));
        assertEquals(new BigDecimal("5567.10"),
                generate(new BigDecimal("290449.30"), LocalDate.of(2027, 11, 5), LocalDate.of(2027, 12, 5), 12).interest().getAmount());
        // 77702.86 x 22/36000 = 47.48508 (-> 47.49), but NAC applies 0.00061111 -> 47.48498 -> 47.48 x 30 days.
        givenNacLoan(BigDecimal.valueOf(349500), BigDecimal.valueOf(22), 36, LocalDate.of(2026, 11, 28));
        assertEquals(new BigDecimal("1424.40"),
                generate(new BigDecimal("77702.86"), LocalDate.of(2029, 6, 5), LocalDate.of(2029, 7, 5), 31).interest().getAmount());
    }

    @Test
    public void nacFirstInstallmentEqualsCeiledEmi() {
        // 335000 @ 23%/36m: annuity 12967.xx -> 12968 (ceil); first installment = EMI despite the 25-day broken period.
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1);
        assertEquals(new BigDecimal("12968.00"), result.principal().getAmount().add(result.interest().getAmount()));
    }

    @Test
    public void nacLongBrokenPeriodUses30360Days() {
        // Disbursed 21-Nov-2026 (after cutoff 20), first EMI 05-Jan-2027: days360 = 44.
        // 100000*23/100 = 23000.00; /360 = 63.89; *44 = 2811.16.
        final BigDecimal principal = BigDecimal.valueOf(100000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 12, LocalDate.of(2026, 11, 21));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 12, 5), LocalDate.of(2027, 1, 5), 1);
        assertEquals(new BigDecimal("2811.16"), result.interest().getAmount());
    }

    @Test
    public void nacAnchorsOnInterestChargedFromDateWhenPresent() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 3));
        when(terms.getInterestChargedFromLocalDate()).thenReturn(LocalDate.of(2026, 11, 10));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1);
        assertEquals(new BigDecimal("5350.75"), result.interest().getAmount()); // 25 days from 10-Nov
    }

    @Test
    public void nacHonoursFixedEmiAmount() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getActualFixedEmiAmount()).thenReturn(BigDecimal.valueOf(13000));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1);
        assertEquals(new BigDecimal("13000.00"), result.principal().getAmount().add(result.interest().getAmount()));
    }

    @Test
    public void nacIgnoresGeneratorPrefilledEmi() {
        // The cumulative generator pre-fills getFixedEmiAmount() with its own 2dp PMT (12967.76 here); the ceiled
        // 12968 must still win because no EMI was supplied on the loan.
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getFixedEmiAmount()).thenReturn(new BigDecimal("12967.76"));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1);
        assertEquals(new BigDecimal("12968.00"), result.principal().getAmount().add(result.interest().getAmount()));
    }

    @Test
    public void nacRejectsInterestRecalculation() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.isInterestRecalculationEnabled()).thenReturn(true);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacRejectsNonMonthlyFrequency() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getRepaymentPeriodFrequencyType()).thenReturn(PeriodFrequencyType.WEEKS);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacRejectsNonSameAsRepaymentInterestPeriod() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getInterestCalculationPeriodMethod()).thenReturn(InterestCalculationPeriodMethod.DAILY);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacRejectsGraceAndMultiDisbursement() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getPrincipalGrace()).thenReturn(1);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
        when(terms.getPrincipalGrace()).thenReturn(0);
        when(terms.isMultiDisburseLoan()).thenReturn(true);
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacZeroRateLoanSplitsPrincipalEvenly() {
        final BigDecimal principal = BigDecimal.valueOf(12000);
        givenNacLoan(principal, BigDecimal.ZERO, 12, LocalDate.of(2026, 11, 10));
        final PrincipalInterest result = generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1);
        assertEquals(new BigDecimal("1000.00"), result.principal().getAmount());
        assertEquals(0, BigDecimal.ZERO.compareTo(result.interest().getAmount()));
    }

    @Test
    public void nacRejectsInterestStartAfterDueDate() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 12, 20));
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacRejectsInterestExceedingEmi() {
        final BigDecimal principal = BigDecimal.valueOf(335000);
        givenNacLoan(principal, BigDecimal.valueOf(23), 36, LocalDate.of(2026, 11, 10));
        when(terms.getActualFixedEmiAmount()).thenReturn(BigDecimal.valueOf(1000));
        assertThrows(GeneralPlatformDomainRuleException.class,
                () -> generate(principal, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 1));
    }

    @Test
    public void nacDays360CapsBothDaysAt30() {
        assertEquals(25, BrokenPeriodDecliningBalanceLoanScheduleGenerator.days360(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 12, 5)));
        assertEquals(30, BrokenPeriodDecliningBalanceLoanScheduleGenerator.days360(LocalDate.of(2027, 2, 5), LocalDate.of(2027, 3, 5)));
        assertEquals(44, BrokenPeriodDecliningBalanceLoanScheduleGenerator.days360(LocalDate.of(2026, 11, 21), LocalDate.of(2027, 1, 5)));
        assertEquals(5, BrokenPeriodDecliningBalanceLoanScheduleGenerator.days360(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 5)));
        assertEquals(32, BrokenPeriodDecliningBalanceLoanScheduleGenerator.days360(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 12, 5)));
    }
}
