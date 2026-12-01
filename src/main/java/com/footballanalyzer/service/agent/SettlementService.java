package com.footballanalyzer.service.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.footballanalyzer.model.entity.*;
import com.footballanalyzer.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Settles coupons against the official result: correct matches per row and winnings per prize tier (10-13 rätt).
 * Code only. Settles the agent's coupons and the rows the user uploaded as played.
 */
@Service
@RequiredArgsConstructor
public class SettlementService {

    private final StryktipsetEventRepository eventRepository;
    private final StryktipsetPayoutRepository payoutRepository;
    private final CouponRowRepository couponRowRepository;
    private final RoundResultRepository resultRepository;
    private final PlayedCouponRepository playedRepository;
    private final ObjectMapper objectMapper;

    /** bestCorrect = the best row; rowsByCorrect = rows per correct count for 10-13 rätt. */
    public record Tally(int bestCorrect, Map<Integer, Integer> rowsByCorrect) {}

    /** The official result row ("1X2…"), or an exception if any match is missing. */
    public String outcomeRow(Long drawId) {
        StringBuilder outcome = new StringBuilder();
        for (StryktipsetEvent e : eventRepository.findByDrawIdOrderByEventNumberAsc(drawId)) {
            if (e.getActualResult() == null || e.getActualResult().isBlank()) {
                throw new IllegalStateException("Resultat saknas för match " + e.getEventNumber() + ".");
            }
            outcome.append(e.getActualResult().trim().toUpperCase());
        }
        return outcome.toString();
    }

    public RoundResult settle(SystemProposal proposal) {
        String outcome = outcomeRow(proposal.getDrawId());
        List<String> rows = couponRowRepository.findByProposalIdOrderBySeqAsc(proposal.getId()).stream()
                .map(CouponRow::getSigns).toList();
        if (rows.isEmpty()) throw new IllegalStateException("Kupongen har inga rader.");
        Tally tally = tally(rows, outcome);

        RoundResult result = resultRepository.findByProposalId(proposal.getId()).orElseGet(RoundResult::new);
        result.setProposalId(proposal.getId());
        result.setCorrect(tally.bestCorrect());
        result.setWinningsSek(winnings(proposal.getDrawId(), tally));
        result.setOutcomeRow(outcome);
        result.setRowsByCorrect(json(tally.rowsByCorrect()));
        result.setSettledAt(LocalDateTime.now());
        return resultRepository.save(result);
    }

    public PlayedCoupon settle(PlayedCoupon played) {
        Tally tally = tally(played.rows(), outcomeRow(played.getDrawId()));
        played.setCorrect(tally.bestCorrect());
        played.setWinningsSek(winnings(played.getDrawId(), tally));
        played.setRowsByCorrect(json(tally.rowsByCorrect()));
        played.setSettledAt(LocalDateTime.now());
        return playedRepository.save(played);
    }

    private BigDecimal winnings(Long drawId, Tally tally) {
        BigDecimal total = BigDecimal.ZERO;
        for (StryktipsetPayout payout : payoutRepository.findByDrawIdOrderByWinDivAsc(drawId)) {
            int rows = tally.rowsByCorrect().getOrDefault(payout.correctRequired(), 0);
            total = total.add(payout.getAmount().multiply(BigDecimal.valueOf(rows)));
        }
        return total;
    }

    /** Counts the correct matches of every row. Rows are strings with one sign per match. */
    static Tally tally(List<String> rows, String outcome) {
        Map<Integer, Integer> byCorrect = new TreeMap<>(Comparator.reverseOrder());
        int prizeFrom = Math.min(10, outcome.length());
        for (int c = prizeFrom; c <= outcome.length(); c++) byCorrect.put(c, 0);
        int best = 0;
        for (String row : rows) {
            if (row.length() != outcome.length()) {
                throw new IllegalArgumentException("Raden '" + row + "' har inte " + outcome.length() + " tecken.");
            }
            int correct = 0;
            for (int m = 0; m < outcome.length(); m++) {
                if (Character.toUpperCase(row.charAt(m)) == outcome.charAt(m)) correct++;
            }
            best = Math.max(best, correct);
            if (correct >= prizeFrom) byCorrect.merge(correct, 1, Integer::sum);
        }
        return new Tally(best, byCorrect);
    }

    private String json(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
