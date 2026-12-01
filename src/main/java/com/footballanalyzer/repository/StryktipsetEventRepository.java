package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.StryktipsetEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface StryktipsetEventRepository extends JpaRepository<StryktipsetEvent, Long> {

    List<StryktipsetEvent> findByDrawIdOrderByEventNumberAsc(Long drawId);

    @Query("SELECT e FROM StryktipsetEvent e WHERE e.draw.id = :drawId AND e.aiPrediction IS NULL ORDER BY e.eventNumber ASC")
    List<StryktipsetEvent> findByDrawIdWithoutPrediction(@Param("drawId") Long drawId);

    @Query("SELECT e FROM StryktipsetEvent e WHERE e.draw.id = :drawId AND e.couponSigns IS NULL ORDER BY e.eventNumber ASC")
    List<StryktipsetEvent> findByDrawIdWithoutCoupon(@Param("drawId") Long drawId);

    /** Settled matches with Svenska Folket of a product's closed draws: what the public bias is computed from. */
    @Query("SELECT e FROM StryktipsetEvent e WHERE e.draw.product = :product AND e.draw.drawState <> 'Open' "
            + "AND e.actualResult IS NOT NULL AND e.sf1 IS NOT NULL AND e.sfX IS NOT NULL AND e.sf2 IS NOT NULL")
    List<StryktipsetEvent> findSettledWithStreck(@Param("product") String product);
}
