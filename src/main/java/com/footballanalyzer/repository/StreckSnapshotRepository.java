package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.StreckSnapshot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface StreckSnapshotRepository extends JpaRepository<StreckSnapshot, Long> {

    List<StreckSnapshot> findByDrawIdAndCapturedAtOrderByEventNumberAsc(Long drawId, LocalDateTime capturedAt);

    Optional<StreckSnapshot> findFirstByDrawIdOrderByCapturedAtDesc(Long drawId);

    Optional<StreckSnapshot> findFirstByDrawIdAndSourceOrderByCapturedAtDesc(Long drawId, String source);
}
