package dev.expertpvp.analytics;

import java.util.*;

/** Stable post-match card IDs. These definitions have no in-combat display or advice. */
public final class CardDefinitions {
    public record Card(String id,String title,List<String> metricIds){public Card{metricIds=List.copyOf(metricIds);}}
    private static final List<Card> ALL=List.of(
        new Card("activity","Боевая активность",List.of("attack_attempts","swing_observed","gameplay_clicks_left","gameplay_clicks_right","attacks_per_second","click_to_swing_ratio")),
        new Card("outcomes","Попадания и точность",List.of("confirmed_hits","estimated_hits","estimated_accuracy_percent","estimated_unmatched_attempts","accuracy_percent","probable_hits","proven_misses","unknown_attempts")),
        new Card("cps","Клики",List.of("cps_left_mean","cps_right_mean","cps_left_peak","cps_right_peak")),
        new Card("cooldown","Собственный кулдаун",List.of("cooldown_ready_attempts","cooldown_unready_attempts","cooldown_unknown_attempts","cooldown_ready_ratio")),
        new Card("distance","Наблюдаемая дистанция",List.of("observed_distance_mean","observed_distance_max")),
        new Card("intervals","Интервалы",List.of("attempt_interval_mean_us","confirmed_hit_interval_mean_us")),
        new Card("combos","Серии попаданий",List.of("estimated_combo_max","estimated_combo_mean","confirmed_combo_max","confirmed_combo_mean")),
        new Card("health","Собственное состояние",List.of("self_hp_min","self_hp_max","absorption_delta","received_damage_observations","estimated_received_damage","received_damage_amount","self_deaths","self_resurrections")),
        new Card("criticals","Наблюдаемые криты",List.of("criticals_confirmed","criticals_observed")),
        new Card("ping","Наблюдаемый пинг",List.of("ping_mean","ping_median","ping_max","ping_jitter")),
        new Card("result","Результат и покрытие",List.of("match_duration_s","active_duration_s","round_count","wins","losses","draws","incomplete_coverage_fraction")));
    private static final Set<String> IDS=Set.copyOf(ALL.stream().map(Card::id).toList());
    private CardDefinitions(){}
    public static List<Card> all(){return ALL;}
    public static Set<String> ids(){return IDS;}
    public static List<AnalyticsConfig.CardSelection> defaults(){List<AnalyticsConfig.CardSelection> cards=new ArrayList<>();for(int i=0;i<ALL.size();i++)cards.add(new AnalyticsConfig.CardSelection(ALL.get(i).id(),i,true));return List.copyOf(cards);}
}
