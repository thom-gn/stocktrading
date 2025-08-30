package com.tag.stocktrading.workflow;

import com.tag.stocktrading.features.Features;
import com.tag.stocktrading.model.Signal;

public class TickerTask {
    public enum Origin { OWNED, DISCOVERED }

    public final String ticker;
    public final Origin origin;

    public boolean deepDivePlanned;

    public Features features;

    public double newsSent;
    public double socialIndex;
    public int socialVolume;
    public double close;
    public double sma50;
    public double sma200;
    public double rsi14;
    public double finalScore;
    public Signal signal;

    public TickerTask(String ticker, Origin origin) {
        this.ticker = ticker;
        this.origin = origin;
    }
}
