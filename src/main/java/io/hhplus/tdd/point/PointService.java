package io.hhplus.tdd.point;

import io.hhplus.tdd.database.PointHistoryTable;
import io.hhplus.tdd.database.UserPointTable;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

@Service
public class PointService {

    private final UserPointTable pointTable;
    private final PointHistoryTable historyTable;

    // 유저별 Lock 관리
    private final Map<Long, ReentrantLock> userLocks = new ConcurrentHashMap<>();

    public PointService(UserPointTable pointTable, PointHistoryTable historyTable) {
        this.pointTable = pointTable;
        this.historyTable = historyTable;
    }

    // 특정 유저의 현재 포인트 조회
    public UserPoint getUserPoint(long userId) {
        return pointTable.selectById(userId);
    }

    // 특정 유저의 포인트 내역 조회
    public List<PointHistory> getHistories(long userId) {
        return historyTable.selectAllByUserId(userId);
    }

    // 포인트 충전
    public UserPoint chargePoint(long userId, long amount) {
        if (amount <= 0) throw new IllegalArgumentException("amount는 0 이상이여야합니다.");

        ReentrantLock lock = userLocks.computeIfAbsent(userId, k -> new ReentrantLock());
        lock.lock();
        try {
            UserPoint updated = pointTable.insertOrUpdate(userId, amount);
            historyTable.insert(userId, amount, TransactionType.CHARGE, System.currentTimeMillis());
            return updated;
        } finally {
            lock.unlock();
        }
    }

    // 포인트 사용
    public UserPoint usePoint(long userId, long amount) {
        if (amount <= 0) throw new IllegalArgumentException("amount는 0 이상이여야합니다.");

        ReentrantLock lock = userLocks.computeIfAbsent(userId, k -> new ReentrantLock());
        lock.lock();
        try {
            UserPoint current = pointTable.selectById(userId);
            if (current.point() < amount) throw new IllegalStateException("잔액 부족");

            UserPoint updated = pointTable.insertOrUpdate(userId, -amount);
            historyTable.insert(userId, amount, TransactionType.USE, System.currentTimeMillis());
            return updated;
        } finally {
            lock.unlock();
        }
    }
}
