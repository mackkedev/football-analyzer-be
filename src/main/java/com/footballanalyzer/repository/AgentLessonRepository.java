package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.AgentLesson;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AgentLessonRepository extends JpaRepository<AgentLesson, Long> {

    Optional<AgentLesson> findByDrawId(Long drawId);

    List<AgentLesson> findTop10ByOrderByCreatedAtDesc();
}
