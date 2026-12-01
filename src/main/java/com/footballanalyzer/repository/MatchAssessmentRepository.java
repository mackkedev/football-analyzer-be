package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.MatchAssessment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface MatchAssessmentRepository extends JpaRepository<MatchAssessment, Long> {

    List<MatchAssessment> findByRunIdOrderByEventNumberAsc(Long runId);

    Optional<MatchAssessment> findByRunIdAndEventNumber(Long runId, Integer eventNumber);
}
