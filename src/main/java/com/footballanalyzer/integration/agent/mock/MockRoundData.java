package com.footballanalyzer.integration.agent.mock;

import com.footballanalyzer.integration.agent.AgentProviders.TeamFormInfo;
import com.footballanalyzer.integration.agent.AgentProviders.TeamNews;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;

/**
 * A realistic example Stryktipset round for the 'mock' profile: Premier League and Championship, odds,
 * Svenska Folket on Friday and Saturday (two matches move more than 5 pp), team news, form and a result.
 */
public final class MockRoundData {

    public static final String PRODUCT = "stryktipset-mock";
    public static final String EUROPA_PRODUCT = "europatipset-mock";

    private MockRoundData() {}

    public record Match(String home, String away, String league, double[] odds, double[] streckFriday,
                        double[] streckSaturday, String outcome, int homeGoals, int awayGoals) {}

    private static double[] a(double x, double y, double z) {
        return new double[]{x, y, z};
    }

    public static final List<Match> MATCHES = List.of(
            new Match("Arsenal", "Brentford", "Premier League", a(1.45, 4.60, 7.00), a(72, 18, 10), a(70, 19, 11), "1", 2, 0),
            new Match("Aston Villa", "Everton", "Premier League", a(1.95, 3.50, 4.00), a(55, 26, 19), a(56, 26, 18), "1", 2, 1),
            new Match("Bournemouth", "Fulham", "Premier League", a(2.20, 3.50, 3.20), a(42, 28, 30), a(34, 28, 38), "X", 1, 1),
            new Match("Brighton", "Crystal Palace", "Premier League", a(2.05, 3.50, 3.60), a(50, 27, 23), a(51, 26, 23), "1", 3, 1),
            new Match("Liverpool", "Wolverhampton", "Premier League", a(1.30, 5.75, 10.0), a(82, 12, 6), a(83, 11, 6), "1", 3, 0),
            new Match("Manchester City", "Newcastle", "Premier League", a(1.62, 4.20, 5.00), a(68, 18, 14), a(66, 19, 15), "2", 1, 2),
            new Match("Nottingham Forest", "West Ham", "Premier League", a(2.30, 3.30, 3.20), a(45, 29, 26), a(44, 29, 27), "1", 1, 0),
            new Match("Tottenham", "Chelsea", "Premier League", a(2.70, 3.60, 2.50), a(37, 25, 38), a(44, 24, 32), "2", 0, 2),
            new Match("Leeds", "Sunderland", "Premier League", a(2.00, 3.40, 3.90), a(48, 28, 24), a(49, 28, 23), "X", 0, 0),
            new Match("Coventry", "Middlesbrough", "Championship", a(2.25, 3.40, 3.15), a(46, 28, 26), a(46, 28, 26), "1", 2, 1),
            new Match("Norwich", "Watford", "Championship", a(2.35, 3.30, 3.05), a(40, 31, 29), a(39, 31, 30), "2", 1, 3),
            new Match("Sheffield United", "West Bromwich", "Championship", a(2.10, 3.30, 3.60), a(47, 29, 24), a(47, 30, 23), "1", 2, 0),
            new Match("Stoke", "Hull", "Championship", a(2.40, 3.25, 3.00), a(38, 32, 30), a(37, 33, 30), "X", 1, 1)
    );

    /** Payout per winning row for 13/12/11/10 rätt (winDiv 0-3). */
    public static final double[] PAYOUTS = {1_284_560, 9_870, 640, 112};
    public static final int[] WINNERS = {3, 412, 6_850, 58_200};
    public static final double NET_SALE = 31_500_000;

    private static TeamNews news(String team, List<String> absences, String... notes) {
        return new TeamNews(team, true, absences, List.of(notes), "MOCK");
    }

    public static final Map<String, TeamNews> NEWS = Map.ofEntries(
            Map.entry("Arsenal", news("Arsenal", List.of("Bukayo Saka (baksida lår) – borta"), "Tre raka segrar hemma.")),
            Map.entry("Brentford", news("Brentford", List.of())),
            Map.entry("Aston Villa", news("Aston Villa", List.of())),
            Map.entry("Everton", news("Everton", List.of("James Tarkowski (avstängd, fem gula kort)"))),
            Map.entry("Bournemouth", news("Bournemouth", List.of("Justin Kluivert (knä) – tveksam"))),
            Map.entry("Fulham", news("Fulham", List.of(), "Spelat 120 minuter i ligacupen i veckan.")),
            Map.entry("Brighton", news("Brighton", List.of())),
            Map.entry("Crystal Palace", news("Crystal Palace", List.of("Eberechi Eze (fotled) – borta", "Marc Guéhi (avstängd)"))),
            Map.entry("Liverpool", news("Liverpool", List.of())),
            Map.entry("Wolverhampton", news("Wolverhampton", List.of(), "Ny tränare sedan i måndags.")),
            Map.entry("Manchester City", news("Manchester City", List.of("Rodri (knä) – borta", "Rúben Dias (lår) – tveksam"))),
            Map.entry("Newcastle", news("Newcastle", List.of(), "Full trupp tillgänglig.")),
            Map.entry("Nottingham Forest", news("Nottingham Forest", List.of())),
            Map.entry("West Ham", news("West Ham", List.of("Jarrod Bowen (hälsena) – tveksam"))),
            Map.entry("Tottenham", news("Tottenham", List.of("Son Heung-min (lår) – borta", "Cristian Romero (avstängd)"))),
            Map.entry("Chelsea", news("Chelsea", List.of())),
            Map.entry("Leeds", news("Leeds", List.of())),
            Map.entry("Sunderland", news("Sunderland", List.of())),
            Map.entry("Norwich", news("Norwich", List.of())),
            Map.entry("Watford", news("Watford", List.of())),
            Map.entry("Sheffield United", news("Sheffield United", List.of())),
            Map.entry("West Bromwich", news("West Bromwich", List.of("Alex Mowatt (vad) – borta"))),
            Map.entry("Stoke", news("Stoke", List.of())),
            Map.entry("Hull", news("Hull", List.of()))
            // Coventry and Middlesbrough are left out on purpose: shows how unknown news is handled
    );

    public static final Map<String, TeamFormInfo> FORM = Map.ofEntries(
            Map.entry("Arsenal", form("Arsenal", "VVOVV", 2)), Map.entry("Brentford", form("Brentford", "FOVFF", 14)),
            Map.entry("Aston Villa", form("Aston Villa", "VOVFV", 6)), Map.entry("Everton", form("Everton", "FFOVO", 15)),
            Map.entry("Bournemouth", form("Bournemouth", "OVFVO", 9)), Map.entry("Fulham", form("Fulham", "VVOFV", 10)),
            Map.entry("Brighton", form("Brighton", "VOVOF", 8)), Map.entry("Crystal Palace", form("Crystal Palace", "FOFOV", 12)),
            Map.entry("Liverpool", form("Liverpool", "VVVOV", 1)), Map.entry("Wolverhampton", form("Wolverhampton", "FFFOF", 19)),
            Map.entry("Manchester City", form("Manchester City", "VFOVF", 4)), Map.entry("Newcastle", form("Newcastle", "VVVOV", 5)),
            Map.entry("Nottingham Forest", form("Nottingham Forest", "OVFOV", 11)), Map.entry("West Ham", form("West Ham", "FOVFO", 13)),
            Map.entry("Tottenham", form("Tottenham", "FFOFV", 16)), Map.entry("Chelsea", form("Chelsea", "VVOVV", 3)),
            Map.entry("Leeds", form("Leeds", "OOVFO", 17)), Map.entry("Sunderland", form("Sunderland", "VFOVO", 7)),
            Map.entry("Coventry", form("Coventry", "VVVOV", 1)), Map.entry("Middlesbrough", form("Middlesbrough", "VOVVF", 4)),
            Map.entry("Norwich", form("Norwich", "FOFFO", 18)), Map.entry("Watford", form("Watford", "VVFVO", 8)),
            Map.entry("Sheffield United", form("Sheffield United", "VOVOV", 5)), Map.entry("West Bromwich", form("West Bromwich", "FVOFO", 12))
            // Stoke and Hull are left out on purpose: unknown form
    );

    private static TeamFormInfo form(String team, String last5, int position) {
        return new TeamFormInfo(team, true, last5, position, null, "MOCK");
    }

    /** The coming Saturday (today if it is Saturday before 15:59). */
    public static LocalDate nextSaturday(LocalDateTime now) {
        LocalDate saturday = now.toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY));
        if (saturday.equals(now.toLocalDate()) && now.toLocalTime().isAfter(LocalTime.of(15, 59))) {
            saturday = saturday.plusWeeks(1);
        }
        return saturday;
    }

    /** Example draw numbers continue from the real numbering, one per week. */
    public static int drawNumber(LocalDate saturday) {
        return 4981 + (int) ChronoUnit.WEEKS.between(LocalDate.of(2026, 11, 28), saturday);
    }
}
