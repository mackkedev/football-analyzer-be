package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.RoundResult;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface RoundResultRepository extends JpaRepository<RoundResult, Long> {

    Optional<RoundResult> findByProposalId(Long proposalId);
}
