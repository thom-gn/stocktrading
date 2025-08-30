package com.tag.stocktrading.workflow;

import com.tag.stocktrading.config.AppConfig;
import com.tag.stocktrading.config.FeatureFlags;
import com.tag.stocktrading.io.CsvExporter;

import java.sql.Connection;

public interface Analyzer {
    void analyze(TickerTask task, AppConfig cfg, FeatureFlags ff,
                 CsvExporter csv, Connection db) throws Exception;
}
