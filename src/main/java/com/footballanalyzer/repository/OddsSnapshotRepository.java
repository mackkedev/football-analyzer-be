package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.OddsSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OddsSnapshotRepository extends JpaRepository<OddsSnapshot, Long> {

    List<OddsSnapshot> findByDrawIdAndCapturedAtOrderByEventNumberAsc(Long drawId, LocalDateTime capturedAt);

    Optional<OddsSnapshot> findFirstByDrawIdOrderByCapturedAtDesc(Long drawId);
}
