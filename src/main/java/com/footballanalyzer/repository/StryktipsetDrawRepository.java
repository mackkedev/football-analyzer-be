package com.footballanalyzer.repository;

import com.footballanalyzer.model.entity.StryktipsetDraw;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface StryktipsetDrawRepository extends JpaRepository<StryktipsetDraw, Long> {

    Optional<StryktipsetDraw> findByProductAndDrawNumber(String product, Integer drawNumber);

    @Query("SELECT d FROM StryktipsetDraw d WHERE d.product = :product AND d.drawState = 'Open' ORDER BY d.drawNumber DESC")
    List<StryktipsetDraw> findOpenDraws(@Param("product") String product);

    @Query("SELECT d FROM StryktipsetDraw d WHERE d.product = :product ORDER BY d.drawNumber DESC")
    List<StryktipsetDraw> findAllByProductOrderByDrawNumberDesc(@Param("product") String product);

    default Optional<StryktipsetDraw> findLatestOpen(String product) {
        List<StryktipsetDraw> open = findOpenDraws(product);
        return open.isEmpty() ? Optional.empty() : Optional.of(open.get(0));
    }

    /** Latest open draw, or the latest draw of any state if none is open. */
    default Optional<StryktipsetDraw> findCurrent(String product) {
        return findLatestOpen(product).or(() -> {
            List<StryktipsetDraw> all = findAllByProductOrderByDrawNumberDesc(product);
            return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
        });
    }
}
