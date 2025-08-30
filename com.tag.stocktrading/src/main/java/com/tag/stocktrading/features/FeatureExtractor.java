package com.tag.stocktrading.features;

import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.model.Bar;
import com.tag.stocktrading.model.Social;
import com.tag.stocktrading.service.NewsService;
import com.tag.stocktrading.service.PriceService;
import com.tag.stocktrading.service.SocialAggregatorService;

import java.time.LocalDate;
import java.util.*;

public class FeatureExtractor {

  public static final int HEADLINE_WINDOW_DAYS = 2;

  public static final class Options {
    public final boolean fetchSocial;   // compute socialPulse/socialVolume
    public final boolean deepPrices;    // 260 bars vs 80 bars
    public final int newsMaxArticles;   // reserved for future deep logic
    public final int newsMaxPages;
    private Options(boolean fetchSocial, boolean deepPrices, int newsMaxArticles, int newsMaxPages) {
      this.fetchSocial = fetchSocial; this.deepPrices = deepPrices;
      this.newsMaxArticles = newsMaxArticles; this.newsMaxPages = newsMaxPages;
    }
    public static Options discoveryCheap(boolean allowSocial) { return new Options(allowSocial, false, 0, 0); }
    public static Options lite(boolean allowSocial)          { return new Options(allowSocial, false, 8, 2); }
    public static Options deep(boolean allowSocial)          { return new Options(allowSocial, true, 25, 4); }
  }

  private final AppConfig cfg;
  private final NewsService news;
  private final SocialAggregatorService social;
  private final PriceService prices;

  // Per-run caches
  private final Map<String,Integer> headlineCache = new HashMap<>();
  private final Map<String,Features> featureCache = new HashMap<>();

  public FeatureExtractor(AppConfig cfg, NewsService news, SocialAggregatorService social, PriceService prices) {
    this.cfg = cfg; this.news = news; this.social = social; this.prices = prices;
  }

  public Map<String,Integer> headlineCache() { return headlineCache; }

  public Features extract(String ticker, Options opt) throws Exception {
    if (featureCache.containsKey(ticker)) return featureCache.get(ticker);

    // 1) News pulse (48h headlines)
    int headlines48h = headlineCache.computeIfAbsent(ticker, t -> {
      try { return news.countHeadlines(t, HEADLINE_WINDOW_DAYS); } catch (Exception e) { return 0; }
    });
    double newsPulse = clamp01(headlines48h / 10.0);

    // 2) Momentum / volSurge proxies
    int barsNeeded = opt.deepPrices ? 260 : 80;
    List<Bar> bars = prices.fetchDailyCloses(ticker, barsNeeded);
    double momentum = 0.5, volSurge = 0.0;
    if (bars.size() >= 6) {
      double today = bars.get(bars.size()-1).close;
      double d1 = today / bars.get(bars.size()-2).close - 1.0;
      double d5 = today / bars.get(bars.size()-6).close - 1.0;
      momentum = clamp01(0.5 + 2.5 * ((d1 + d5) / 2.0));
      volSurge = clamp01(Math.abs(d1) * 10.0);
    }

    // 3) Social pulse (optional; gated by headlines)
    int socialVol = 0; double socialPulse = 0.0;
    boolean allowSocial = opt.fetchSocial && (headlines48h >= cfg.shortcircuitMinNewsHeadlines());
    if (allowSocial) {
      Social soc = social.fetchSocial(ticker, LocalDate.now().minusDays(2));
      socialVol = soc.redditPos + soc.redditNeg + soc.twitterPos + soc.twitterNeg;
      socialPulse = clamp01(socialVol / 300.0);
    }

    Features f = new Features(newsPulse, socialPulse, momentum, volSurge, headlines48h, socialVol);
    featureCache.put(ticker, f);
    return f;
  }

  private static double clamp01(double x) { return x < 0 ? 0 : Math.min(1, x); }
}
