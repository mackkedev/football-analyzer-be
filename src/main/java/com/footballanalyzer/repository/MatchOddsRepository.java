package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.MatchOdds;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface MatchOddsRepository extends JpaRepository<MatchOdds, Long> {

    Optional<MatchOdds> findByMatchId(Long matchId);
}
