package com.tag.stocktrading.workflow;

import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.config.FeatureFlags;
import com.tag.stocktrading.features.FeatureExtractor;
import com.tag.stocktrading.io.CsvExporter;
import com.tag.stocktrading.io.DbService;
import com.tag.stocktrading.service.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.*;

public class Orchestrator {

    private final AppConfig cfg;
    private final FeatureFlags ff;
    private final NewsService news;
    private final PriceService prices;
    private final SocialAggregatorService socialAgg;
    private final SlackNotifier slack;
    private final FeatureExtractor fx;

    private final TickerDiscoveryService discovery;
    private final Analyzer deep;
    private final Analyzer lite;

    public Orchestrator(AppConfig cfg, FeatureFlags ff,
                        NewsService news, PriceService prices, SocialAggregatorService socialAgg,
                        SlackNotifier slack,
                        FeatureExtractor fx) {
        this.cfg = cfg; this.ff = ff;
        this.news = news; this.prices = prices; this.socialAgg = socialAgg; this.slack = slack; this.fx = fx;
        this.discovery = new TickerDiscoveryService(cfg, fx);
        this.deep = null;
        this.lite = null;
    }

    public Orchestrator setAnalyzers(Analyzer deep, Analyzer lite) {
        return new OrchestratorWithAnalyzers(this, deep, lite);
    }

    private static class OrchestratorWithAnalyzers extends Orchestrator {
        private final Analyzer deepA, liteA;
        OrchestratorWithAnalyzers(Orchestrator base, Analyzer deep, Analyzer lite) {
            super(base.cfg, base.ff, base.news, base.prices, base.socialAgg, base.slack, base.fx);
            this.deepA = deep; this.liteA = lite;
        }
        @Override
        public void runOnce() { super.runOnceImpl(deepA, liteA); }
    }

    public void runOnce() { runOnceImpl(deep, lite); }

    private void runOnceImpl(Analyzer deepAnalyzer, Analyzer liteAnalyzer) {
        System.out.println("=== Run @ " + ZonedDateTime.now(cfg.zone()) + " ===");
        try {
            Path outDir = cfg.outputDir();
            Files.createDirectories(outDir);
            CsvExporter csv = ff.enableCsv() ? new CsvExporter(outDir.resolve("news_scoped_export.csv").toString()) : null;
            Connection db = ff.enableDb() ? DbService.open(cfg.jdbcUrl(), cfg.jdbcUser(), cfg.jdbcPassword()) : null;
            if (csv != null) {
                csv.header("ticker", "publishedAt", "scope", "rawSentiment", "weightedScore", "source", "title", "url",
                        "redditPos", "redditNeg", "twitterPos", "twitterNeg", "socialIndex", "socialVolume",
                        "finalScore", "finalSignal");
            }

            // 1) DISCOVER
            List<String> owned = (cfg.tickers() == null) ? List.of() : cfg.tickers();
            List<String> discovered = List.of();
            Map<String,Integer> headlineCache = Map.of();

            if (cfg.discoveryEnabled()) {
                discovered = discovery.discoverTopN(cfg.discoveryTopN());
                System.out.println("Discovered candidates: " + discovered);
                headlineCache = fx.headlineCache();
                if (db != null && !discovered.isEmpty()) {
                    DbService.insertDiscoveryCandidates(db, Instant.now(), discovered,
                            discovered.stream().map(t -> 0.0).toList());
                }
            }

            // 2) PLAN
            LinkedHashSet<String> all = new LinkedHashSet<>();
            all.addAll(owned);
            all.addAll(discovered);

            List<TickerTask> plan = new ArrayList<>();
            for (String t : all) {
                TickerTask task = new TickerTask(t, owned.contains(t) ? TickerTask.Origin.OWNED : TickerTask.Origin.DISCOVERED);
                int heads = headlineCache.getOrDefault(t, 0);
                boolean deepDive = !cfg.shortcircuitEnabled()
                        || (task.origin == TickerTask.Origin.OWNED && cfg.shortcircuitAlwaysDeepDiveOwned())
                        || heads >= cfg.shortcircuitMinNewsHeadlines();
                task.deepDivePlanned = deepDive;
                try { task.features = fx.extract(t, FeatureExtractor.Options.lite(true)); } catch (Exception ignore) {}
                plan.add(task);
            }

            // 3) ANALYZE (respect budget)
            int budget = cfg.shortcircuitMaxDeepDivePerRun();
            for (TickerTask task : plan) {
                try {
                    if (task.deepDivePlanned && budget-- > 0) {
                        System.out.println(">>> Deep dive (includes social) for " + task.ticker);
                        deepAnalyzer.analyze(task, cfg, ff, csv, db);
                    } else {
                        System.out.println(">>> Lite pass for " + task.ticker);
                        liteAnalyzer.analyze(task, cfg, ff, csv, db);
                    }
                    Thread.sleep(cfg.apiPauseMs());
                } catch (Exception ex) {
                    System.err.println("Error for ticker " + task.ticker + ": " + ex.getMessage());
                }
            }

            if (csv != null) csv.close();
            if (db != null) db.close();

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
