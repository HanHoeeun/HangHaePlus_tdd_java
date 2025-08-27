package io.hhplus.tdd.point;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/point")
public class PointController {

    private static final Logger log = LoggerFactory.getLogger(PointController.class);

    // 생성자 주입
    public PointController(PointService pointservice){
    	this.pointService = pointService;
    }

    // 특정 유저의 포인트 조회 
    @GetMapping("{id}")
    public UserPoint point(@PathVariable long id) {
        return pointService.getUserPoint(id);
    }

    // 특정 유저의 포인트 충전/사용 내역 조회 
    @GetMapping("{id}/histories")
    public List<PointHistory> history(@PathVariable long id) {
        return pointService.getHistories(id);
    }

    // 특정 유저의 포인트 충전
    @PatchMapping("{id}/charge")
    public UserPoint charge(@PathVariable long id, @RequestBody long amount) {
        return pointService.chargePoint(id, amount);
    }

    // 특정 유저의 포인트 사용
    @PatchMapping("{id}/use")
    public UserPoint use(@PathVariable long id, @RequestBody long amount) {
        return pointService.usePoint(id, amount);
    }
}
