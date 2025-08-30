package com.tag.stocktrading.model;

public final class Scoring {
  private Scoring() {}

  public static double score(double newsSent, double socialIdx,
                             double close, double sma50, double sma200, double rsi14,
                             double wNews, double wSocial, double wTrend, double wRsi) {
    // Normalize to 0..1
    double sent = (newsSent + 1.0) / 2.0;   // -1..+1 -> 0..1
    double soc  = (socialIdx + 1.0) / 2.0;  // -1..+1 -> 0..1

    // Trend component
    double trend;
    if (Double.isNaN(close) || Double.isNaN(sma50) || Double.isNaN(sma200) || sma50 == 0 || sma200 == 0) {
      trend = 0.5; // neutral if TA missing
    } else {
      trend = (close > sma50 && sma50 > sma200) ? 1.0 : (close > sma200 ? 0.6 : 0.2);
    }

    // RSI component
    double rsi = (Double.isNaN(rsi14)) ? 0.5 : (rsi14 < 30 ? 1.0 : (rsi14 > 70 ? 0.0 : 0.5));

    // Weighted sum (ensure weights sum ~1.0; but not required)
    return wNews * sent + wSocial * soc + wTrend * trend + wRsi * rsi;
  }

  public static Signal toSignal(double score) {
    if (score >= 0.67) return Signal.BUY;
    if (score <= 0.33) return Signal.SELL;
    return Signal.HOLD;
  }
}