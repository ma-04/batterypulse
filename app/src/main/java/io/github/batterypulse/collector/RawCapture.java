package io.github.batterypulse.collector;

public class RawCapture {
    public final String source;
    public final String batterystats;
    public final String history;
    public final String sdhmsRecent;
    public final String packagesUid;
    public final String batteryInfo;

    public RawCapture(
            String source,
            String batterystats,
            String history,
            String sdhmsRecent,
            String packagesUid,
            String batteryInfo
    ) {
        this.source = source;
        this.batterystats = batterystats != null ? batterystats : "";
        this.history = history != null ? history : "";
        this.sdhmsRecent = sdhmsRecent != null ? sdhmsRecent : "";
        this.packagesUid = packagesUid != null ? packagesUid : "";
        this.batteryInfo = batteryInfo != null ? batteryInfo : "";
    }
}
