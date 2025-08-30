package com.tag.stocktrading.service;

import com.tag.stocktrading.model.Bar;

import java.time.LocalDate;
import java.util.*;

/**
 * Cheap/fast prefilter that ranks a universe by simple signals to pick top-N candidates
 * for deep analysis.
 */
public class DiscoveryService {
  private final NewsService news;
  private final SocialService social;
  private final PriceService prices;

  // Weights for discovery score (not the final trading score!)
  private final double wNewsPulse, wSocialPulse, wVolSurge, wMomentum;

  public DiscoveryService(NewsService news, SocialService social, PriceService prices,
                          double wNewsPulse, double wSocialPulse, double wVolSurge, double wMomentum) {
    this.news = news; this.social = social; this.prices = prices;
    this.wNewsPulse = wNewsPulse; this.wSocialPulse = wSocialPulse;
    this.wVolSurge = wVolSurge; this.wMomentum = wMomentum;
  }

  public List<String> findCandidates(List<String> universe, int topN) {
    record Row(String t, double score) {}
    List<Row> rows = new ArrayList<>();

    for (String t : universe) {
      try {
        // Momentum snapshot from last 6 trading days
        List<Bar> bars = prices.fetchDailyCloses(t, 30);
        if (bars.size() < 6) continue;
        double today = bars.get(bars.size()-1).close;
        double d1 = today / bars.get(bars.size()-2).close - 1.0;
        double d5 = today / bars.get(bars.size()-6).close - 1.0;
        double momentum = clamp01(0.5 + 2.5 * ((d1 + d5) / 2.0));

        // Volume surge proxy (if you don't have historical volume: use abs(d1) as proxy)
        double volSurge = clamp01(Math.abs(d1) * 10.0);

        // News pulse: number of fresh headlines (metadata only)
        int newsCount48h = news.countHeadlines(t, 2);
        double newsPulse = clamp01(newsCount48h / 10.0);

        // Social pulse: mentions over 14d window
        var soc = social.fetchSocial(t, LocalDate.now().minusDays(14));
        int total = soc.redditPos + soc.redditNeg + soc.twitterPos + soc.twitterNeg;
        double socialPulse = clamp01(total / 300.0);

        double score = wNewsPulse*newsPulse + wSocialPulse*socialPulse + wVolSurge*volSurge + wMomentum*momentum;
        rows.add(new Row(t, score));
      } catch (Exception ignored) {}
    }

    return rows.stream()
      .sorted((a,b) -> Double.compare(b.score, a.score))
      .limit(topN)
      .map(Row::t)
      .toList();
  }

  private static double clamp01(double x){ return x<0?0:(x>1?1:x); }
}