package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.CouponRow;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CouponRowRepository extends JpaRepository<CouponRow, Long> {

    List<CouponRow> findByProposalIdOrderBySeqAsc(Long proposalId);

    @org.springframework.transaction.annotation.Transactional
    void deleteByProposalId(Long proposalId);
}
