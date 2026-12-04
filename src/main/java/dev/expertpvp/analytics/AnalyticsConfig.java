package dev.expertpvp.analytics;

import java.util.*;

/** Domain configuration only. Root owns persistence/migration of the existing user configuration. */
public record AnalyticsConfig(MetricDefinitions definitions,int maxEvents,boolean keepSummaryWhenDisabled,List<CardSelection> cards) {
    public record CardSelection(String id,int order,boolean visible){public CardSelection{Objects.requireNonNull(id);if(order<0||order>1024)throw new IllegalArgumentException("Card order");}}
    public AnalyticsConfig{
        Objects.requireNonNull(definitions);if(maxEvents<64||maxEvents>262144)throw new IllegalArgumentException("Analytics telemetry cap");
        cards=List.copyOf(cards);if(cards.size()>64)throw new IllegalArgumentException("Analytics cards cap");Set<String> seen=new HashSet<>();
        for(var card:cards)if(!CardDefinitions.ids().contains(card.id())||!seen.add(card.id()))throw new IllegalArgumentException("Unknown/duplicate analytics card");
    }
    public static AnalyticsConfig defaults(){return new AnalyticsConfig(MetricDefinitions.v2(),65536,true,CardDefinitions.defaults());}
}
