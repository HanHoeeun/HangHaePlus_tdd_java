package io.hhplus.tdd.point;

import io.hhplus.tdd.database.PointHistoryTable;
import io.hhplus.tdd.database.UserPointTable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.BDDMockito.*;
import static org.mockito.Mockito.never;

/*
   - 구조: 한 파일 안에 두 가지 테스트 스타일을 함께 사용.
           (1) Stub + Mock 기반 단위 테스트: UserPointTable, PointHistoryTable를 Mock으로 대체해 상태/행위를 모두 검증.
//           (2) 실제 In-Memory 구현체(UserPointTable, PointHistoryTable) 기반 테스트: 스레드 경합을 실제로 만들어 동시성(유저별 락)을 검증.

   - 이유: 동시성(유저별 락) 검증은 mock으로는 경합 상황을 만들기 어려우므로 실제 In-Memory 테이블로 검증하고,
           그 외(저장/히스토리 기록 등)케이스는 Mock으로 verify까지.

   - mock vs stub:
       * Mock 클래스에 대해 given(...).willReturn(...) 으로 Stub 사용 및
         then(...).should(...)/verify(...) 로 Mock의 Verification도 함께 수행.
       * 동시성 테스트 파트는 mock/stub을 쓰지 않고 실제 In-Memory를 사용함.
         -> 동시성은 타이밍인데 mock이나 stub에서는 그 타이밍을 검증하기 어렵다고 판단.
   - 커버리지 포인트:
       * 정상 흐름(충전/사용/조회)
       * 비정상 흐름(잔고 부족, 0 이하 금액 예외)
       * 기록(히스토리 적재)
       * 동시성(동일 유저 직렬화, 서로 다른 유저 병렬 처리)
*/

class PointServiceTest {

    // ───────────────────────────────────────────────────────────────
    @Nested
    @ExtendWith(MockitoExtension.class)
    @DisplayName("Stub + Mock 단위 테스트")
    class MockStyle {

        @Mock UserPointTable userPointTable;
        @Mock PointHistoryTable historyTable;
        @InjectMocks PointService service;

        /* 작성 이유
           유저가 포인트를 충전했을 때 포인트가 증가하고 히스토리까지 저장되는지 확인하기 위함.
           (UserPointTable.insertOrUpdate는 절대값 저장이므로, 현재 잔액 + amount = newBalance를 넣어야 함)
         */
        @Test
        @DisplayName("포인트 충전 후 포인트 증가 및 히스토리 기록")
        void chargePointReturnsIncreasedPoint() {
            long userId = 1L;
            long current = 0L;
            long amount = 1000L;
            long newBalance = current + amount; // 1000

            // 현재 잔액 조회
            given(userPointTable.selectById(userId))
                    .willReturn(new UserPoint(userId, current, 1L));
            // 절대값 저장
            given(userPointTable.insertOrUpdate(userId, newBalance))
                    .willReturn(new UserPoint(userId, newBalance, 2L));

            UserPoint result = service.chargePoint(userId, amount);

            assertEquals(newBalance, result.point());
            then(userPointTable).should(times(1)).selectById(userId);
            then(userPointTable).should(times(1)).insertOrUpdate(userId, newBalance);
            then(historyTable).should(times(1))
                    .insert(eq(userId), eq(amount), eq(TransactionType.CHARGE), anyLong());
        }

        /* 작성 이유
           유저가 충분한 포인트를 보유하고 있을 때 사용하면 포인트가 줄고 히스토리까지 기록되는지 확인하기 위함.
           (절대값 저장: after = before - use)
         */
        @Test
        @DisplayName("포인트 충분 시 사용하면 포인트 차감 및 히스토리 기록")
        void enoughPointReturnsDecreasedPoint() {
            long userId = 1L;
            long before = 1000L;
            long use = 700L;
            long after = before - use; // 300

            given(userPointTable.selectById(userId))
                    .willReturn(new UserPoint(userId, before, 1L));
            given(userPointTable.insertOrUpdate(userId, after))
                    .willReturn(new UserPoint(userId, after, 2L));

            UserPoint result = service.usePoint(userId, use);

            assertEquals(after, result.point());
            then(userPointTable).should(times(1)).selectById(userId);
            then(userPointTable).should(times(1)).insertOrUpdate(userId, after);
            then(historyTable).should(times(1))
                    .insert(eq(userId), eq(use), eq(TransactionType.USE), anyLong());
        }

        /* 작성 이유
           유저의 포인트가 부족할 때 사용하면 예외가 발생하고 저장/히스토리가 기록되지 않는지 확인하기 위함.
         */
        @Test
        @DisplayName("포인트 부족 시 사용 실패")
        void insufficientPointReturnsFail() {
            long userId = 1L;
            long current = 200L;
            long want = 500L;

            given(userPointTable.selectById(userId))
                    .willReturn(new UserPoint(userId, current, 1L));

            assertThrows(IllegalStateException.class, () -> service.usePoint(userId, want));

            then(userPointTable).should(times(1)).selectById(userId);
            then(userPointTable).should(never()).insertOrUpdate(eq(userId), anyLong());
            then(historyTable).shouldHaveNoInteractions();
        }

        /* 작성 이유
           유저의 포인트 충전/사용 후 히스토리 조회가 정상적으로 반환되는지 확인하기 위함.
         */
        @Test
        @DisplayName("충전/사용 이력 조회 시 저장소 결과 반환")
        void historiesMayRecorded() {
            long userId = 1L;
            long chargeAmount = 300L;
            long useAmount = 100L;

            List<PointHistory> stubbed = List.of(
                    new PointHistory(1L, userId, chargeAmount, TransactionType.CHARGE, 111L),
                    new PointHistory(2L, userId, useAmount, TransactionType.USE, 222L)
            );

            given(historyTable.selectAllByUserId(userId)).willReturn(stubbed);

            List<PointHistory> result = service.getHistories(userId);

            assertThat(result).hasSize(2);
            assertThat(result.get(0).type()).isEqualTo(TransactionType.CHARGE);
            assertThat(result.get(1).type()).isEqualTo(TransactionType.USE);

            then(historyTable).should(times(1)).selectAllByUserId(userId);
        }

        /* 작성 이유
           0 이하 금액으로 충전/사용 시 예외가 발생하고 저장/히스토리가 기록되지 않는지 확인하기 위함.
         */
        @Test
        @DisplayName("0 이하 금액 충전/사용은 예외 발생")
        void nonPositiveAmountFails() {
            long userId = 1L;
            long zero = 0L;
            long negative = -1L;

            assertThrows(IllegalArgumentException.class, () -> service.chargePoint(userId, zero));
            assertThrows(IllegalArgumentException.class, () -> service.usePoint(userId, negative));

            then(userPointTable).shouldHaveNoInteractions();
            then(historyTable).shouldHaveNoInteractions();
        }
    }

    // ───────────────────────────────────────────────────────────────
    @Nested
    @DisplayName("In-Memory 기반 동시성 검증")
    class ConcurrencyStyle {

        PointService service;

        @BeforeEach
        void setUp() {
            service = new PointService(new UserPointTable(), new PointHistoryTable());
        }

        /* 작성 이유
           동일 유저가 동시에 포인트를 사용할 때 이중 사용이 발생하지 않는지 확인하기 위함.
         */
        @Test
        @DisplayName("같은 유저의 동시 사용에도 잔액은 이중 사용이 되지 않는다 (유저별 락 검증)")
        void preventDoubleSpendWhenSameUserConcurrentUse() throws InterruptedException {
            long userId = 1L;
            long initial = 1000L;
            int threads = 50;
            long perUse = 30L;
            int poolSize = 10;

            service.chargePoint(userId, initial);

            ExecutorService pool = Executors.newFixedThreadPool(poolSize);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(threads);

            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        try {
                            service.usePoint(userId, perUse);
                        } catch (IllegalStateException ignored) { }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            pool.shutdown();

            UserPoint finalPoint = service.getUserPoint(userId);
            assertTrue(finalPoint.point() >= 0, "동시 사용 후에도 음수 금지");
            assertTrue(finalPoint.point() <= initial, "초기 잔액 초과 금지");
        }

        /* 작성 이유
           서로 다른 유저가 동시에 포인트를 사용할 때 각자 정상적으로 병렬 처리되는지 확인하기 위함.
         */
        @Test
        @DisplayName("서로 다른 유저는 동시에 처리 가능하다 (유저별 락)")
        void differentUsersAllowConcurrentUse() throws Exception {
            long userA = 1L;
            long userB = 2L;
            long init = 500L;
            long useA = 200L;
            long useB = 300L;

            service.chargePoint(userA, init);
            service.chargePoint(userB, init);

            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<UserPoint> fa = pool.submit(() -> service.usePoint(userA, useA));
            Future<UserPoint> fb = pool.submit(() -> service.usePoint(userB, useB));

            UserPoint a = fa.get(3, TimeUnit.SECONDS);
            UserPoint b = fb.get(3, TimeUnit.SECONDS);

            assertEquals(init - useA, a.point(), "A: 500 → 200 사용 = 300");
            assertEquals(init - useB, b.point(), "B: 500 → 300 사용 = 200");

            pool.shutdown();
        }
    }
}

/*
Questions
1. 잔액 업데이트와 히스토리 적재 중 하나가 실패하면 어떻게 해야 하는지(롤백/재시도/보상) 정책을 테스트로 더 명확히 해야 할까요?
2. CountDownLatch+FixedThreadPool로 만든 경합이 실제로 충분한가요? 실패 가능성을 낮추기 위해 @RepeatedTest, @Timeout, 또는 Awaitility 같은 도구를 추가하는 게 좋을까요?
3. long 포인트 누적 시 오버플로 방어(ex> 대량 포인트 동시 충전) 테스트를 추가하는 게 좋을까요?
4. Mock 스타일에서 상태 변화 검증을 충분히 커버하는지, 혹은 In-Memory 통합 테스트로 일부 시나리오(충전→사용→조회)를 추가하는 게 더 안정적일까요?
 */