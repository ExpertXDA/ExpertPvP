package dev.expertpvp.analytics;

/** Saved formula parameters; regeneration never substitutes a new version silently. */
public record MetricDefinitions(String metricVersion,double readyCooldown,long comboGapUs,long pingMaxGapUs,
                                int pingSpikeDeltaMs,int highPingThresholdMs,int minimumHighPingSamples) {
    public MetricDefinitions{
        AnalyticsModel.text(metricVersion,128);if(metricVersion.isBlank()||!Double.isFinite(readyCooldown)||readyCooldown<0||readyCooldown>1
            ||comboGapUs<1||comboGapUs>60_000_000||pingMaxGapUs<1||pingMaxGapUs>60_000_000||pingSpikeDeltaMs<1
            ||highPingThresholdMs<0||minimumHighPingSamples<2||minimumHighPingSamples>1024)throw new IllegalArgumentException("Metric definition bounds");
    }
    public static MetricDefinitions v1(){return new MetricDefinitions("expertpvp.metrics/1",.9,3_000_000,2_000_000,50,150,2);}
    public static MetricDefinitions v2(){return new MetricDefinitions("expertpvp.metrics/2",.9,3_000_000,2_000_000,50,150,2);}
}
