package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.StryktipsetPayout;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface StryktipsetPayoutRepository extends JpaRepository<StryktipsetPayout, Long> {

    List<StryktipsetPayout> findByDrawIdOrderByWinDivAsc(Long drawId);
}
