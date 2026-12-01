package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.SystemPick;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface SystemPickRepository extends JpaRepository<SystemPick, Long> {

    List<SystemPick> findByProposalIdOrderByEventNumberAsc(Long proposalId);
}
