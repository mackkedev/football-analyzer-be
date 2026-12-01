package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.AiPoolAnalysis;
import com.footballanalyzer.model.entity.StryktipsetDraw;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface AiPoolAnalysisRepository extends JpaRepository<AiPoolAnalysis, Long> {

    List<AiPoolAnalysis> findByDrawIdOrderByCreatedAtAsc(Long drawId);

    /** Closed draws with AI runs that still need evaluating or a post-mortem. */
    @Query("SELECT DISTINCT a.draw FROM AiPoolAnalysis a " +
           "WHERE a.draw.product = :product AND a.draw.regCloseTime < :now " +
           "AND (a.evaluatedAt IS NULL OR a.draw.aiLessons IS NULL)")
    List<StryktipsetDraw> findDrawsToLearnFrom(@Param("product") String product, @Param("now") LocalDateTime now);

    /** Draws that have a post-mortem, most recent first. */
    @Query("SELECT DISTINCT a.draw FROM AiPoolAnalysis a " +
           "WHERE a.draw.product = :product AND a.draw.aiLessons IS NOT NULL " +
           "ORDER BY a.draw.drawNumber DESC")
    List<StryktipsetDraw> findDrawsWithLessons(@Param("product") String product,
                                               org.springframework.data.domain.Pageable page);
}
