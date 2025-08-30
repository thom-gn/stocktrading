package com.tag.stocktrading.workflow;

import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.config.FeatureFlags;
import com.tag.stocktrading.features.FeatureExtractor;
import com.tag.stocktrading.features.Features;
import com.tag.stocktrading.io.CsvExporter;
import com.tag.stocktrading.io.DbService;
import com.tag.stocktrading.model.Scoring;
import com.tag.stocktrading.model.Signal;

import java.sql.Connection;
import java.util.Map;

public class LiteAnalyzer implements Analyzer {

    private final FeatureExtractor fx;
    private final Map<String,Integer> headlineCache;

    public LiteAnalyzer(FeatureExtractor fx, Map<String,Integer> headlineCache) {
        this.fx = fx;
        this.headlineCache = headlineCache;
    }

    @Override
    public void analyze(TickerTask task, AppConfig cfg, FeatureFlags ff,
                        CsvExporter csv, Connection db) throws Exception {
        final String ticker = task.ticker;
        System.out.println("----- " + ticker + " [lite] -----");

        Features f = fx.extract(ticker, FeatureExtractor.Options.lite(true));

        double newsSent = f.newsPulse();
        double socialIdx = f.socialPulse();
        int socialVol = f.socialVolume();
        double finalScore = Scoring.score(
                newsSent, socialIdx, 0.0, 0.0, 0.0, 0.0,
                cfg.weightNews(), cfg.weightSocial(), cfg.weightTrend(), cfg.weightRsi());
        Signal signal = Scoring.toSignal(finalScore);

        task.newsSent = newsSent;
        task.socialIndex = socialIdx;
        task.socialVolume = socialVol;
        task.close = 0; task.sma50 = 0; task.sma200 = 0; task.rsi14 = 0;
        task.finalScore = finalScore; task.signal = signal;

        System.out.println("[" + ticker + "][lite] "
                + "Headlines(48h)=" + headlineCache.getOrDefault(ticker, f.headlineCount48h())
                + " | NewsPulse " + String.format("%.3f", f.newsPulse())
                + " | Social " + String.format("%.3f", socialIdx) + " (vol " + socialVol + ")"
                + " | Momentum " + String.format("%.3f", f.momentum())
                + " | VolSurge " + String.format("%.3f", f.volSurge())
                + " | Score " + String.format("%.3f", finalScore)
        );

        if (ff.enableDb() && db != null) {
            DbService.insertSignal(db, ticker, newsSent,
                    0.0, 0.0, 0.0, 0.0, socialIdx, socialVol, finalScore, signal);
        }

        if (csv != null && ff.enableNews()) {
            csv.row(ticker, "", "",
                    String.format("%.3f", newsSent), String.format("%.3f", newsSent),
                    "", "", "",
                    "0","0","0","0",
                    String.format("%.3f", socialIdx),
                    Integer.toString(socialVol),
                    String.format("%.3f", finalScore), signal.name());
        }
    }
}
