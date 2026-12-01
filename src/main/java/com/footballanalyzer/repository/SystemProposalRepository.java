package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.SystemProposal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface SystemProposalRepository extends JpaRepository<SystemProposal, Long> {

    Optional<SystemProposal> findFirstByDrawIdAndKindOrderByCreatedAtDesc(Long drawId, String kind);

    Optional<SystemProposal> findByRunId(Long runId);

    List<SystemProposal> findByKindOrderByCreatedAtDesc(String kind);
}
