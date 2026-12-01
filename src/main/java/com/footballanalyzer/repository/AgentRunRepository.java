package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.AgentRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface AgentRunRepository extends JpaRepository<AgentRun, Long> {

    List<AgentRun> findByDrawIdOrderByStartedAtDesc(Long drawId);

    Optional<AgentRun> findFirstByDrawIdOrderByStartedAtDesc(Long drawId);

    Optional<AgentRun> findFirstByDrawIdAndStatus(Long drawId, AgentRun.Status status);

    List<AgentRun> findByStatus(AgentRun.Status status);

    Optional<AgentRun> findFirstByOrderByStartedAtDesc();
}
