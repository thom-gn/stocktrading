package com.tag.stocktrading.classify;

import com.tag.stocktrading.model.*;

import java.time.*;
import java.util.*;

public class ScopeClassifier {
	public Scope classify(Article a, CompanyProfile p) {
		String text = a.bodyOrFallback().toLowerCase(Locale.ROOT);
		if (mentionsSector(text, p.sector))
			return Scope.SECTOR;
		if (mentionsCountry(text, p.country) || domainImpliesCountry(a.url, p.country))
			return Scope.NATIONAL;
		// regions optional: extend model with regions Set
		if (mentionsGlobalMacro(text) || domainImpliesGlobal(a.url))
			return Scope.GLOBAL;
		return Scope.UNKNOWN;
	}

	public double weightedSentiment(Article a) {
		Instant now = Instant.now();
		long ageHrs = Math.max(1, Duration.between(a.publishedAt != null ? a.publishedAt : now, now).toHours());
		double recencyW = 1.0 / Math.sqrt(ageHrs);
		double lengthW = Math.min(1.0, (a.body != null ? a.body.length() : 0) / 4000.0);
		double scopeW = switch (a.scope) {
		case SECTOR -> 1.30;
		case NATIONAL -> 1.20;
		case REGIONAL -> 1.15;
		case GLOBAL -> 1.10;
		default -> 1.00;
		};
		double w = scopeW * (0.5 * recencyW + 0.5 * lengthW);
		return a.sentiment * (0.6 + 0.4 * w);
	}

	public double averageScoped(java.util.List<Article> arts) {
		if (arts.isEmpty())
			return 0.0;
		double num = 0, den = 0;
		Instant now = Instant.now();
		for (Article a : arts) {
			long ageHrs = Math.max(1, Duration.between(a.publishedAt != null ? a.publishedAt : now, now).toHours());
			double recencyW = 1.0 / Math.sqrt(ageHrs);
			double lengthW = Math.min(1.0, (a.body != null ? a.body.length() : 0) / 4000.0);
			double scopeW = switch (a.scope) {
			case SECTOR -> 1.30;
			case NATIONAL -> 1.20;
			case REGIONAL -> 1.15;
			case GLOBAL -> 1.10;
			default -> 1.00;
			};
			double w = scopeW * (0.5 * recencyW + 0.5 * lengthW);
			num += a.sentiment * w;
			den += w;
		}
		return den == 0 ? 0.0 : num / den;
	}

	// === heuristics ===
	private static boolean mentionsSector(String text, String sector) {
		if (sector == null || sector.isBlank())
			return false;
		var m = sectorKeywords();
		var kws = m.getOrDefault(sector.toLowerCase(Locale.ROOT), java.util.List.of());
		for (String k : kws)
			if (text.contains(k))
				return true;
		return text.contains(sector.toLowerCase(Locale.ROOT));
	}

	private static boolean mentionsCountry(String text, String country) {
		if (country == null || country.isBlank())
			return false;
		var m = countryAliases();
		var aliases = m.getOrDefault(country.toLowerCase(Locale.ROOT),
				java.util.List.of(country.toLowerCase(Locale.ROOT)));
		for (String a : aliases)
			if (text.contains(a))
				return true;
		return false;
	}

	private static boolean domainImpliesCountry(String url, String country) {
		if (url == null || country == null)
			return false;
		String u = url.toLowerCase(Locale.ROOT);
		if (country.equalsIgnoreCase("Netherlands") && (u.contains(".nl/") || u.endsWith(".nl")))
			return true;
		if (country.equalsIgnoreCase("United States") && (u.contains(".gov/") || u.endsWith(".gov")))
			return true;
		if (country.equalsIgnoreCase("United Kingdom") && (u.endsWith(".uk") || u.contains(".gov.uk")))
			return true;
		if (country.equalsIgnoreCase("Germany") && (u.endsWith(".de")))
			return true;
		return false;
	}

	private static boolean mentionsGlobalMacro(String text) {
		return text.contains("federal reserve") || text.contains("ecb") || text.contains("bank of england")
				|| text.contains("rate hike") || text.contains("rate cut") || text.contains("opec")
				|| text.contains("geopolitical") || text.contains("tariff") || text.contains("inflation")
				|| text.contains("cpi") || text.contains("pmi") || text.contains("fx") || text.contains("currency");
	}

	private static boolean domainImpliesGlobal(String url) {
		if (url == null)
			return false;
		String u = url.toLowerCase(Locale.ROOT);
		return u.contains("imf.org") || u.contains("worldbank.org") || u.contains("ecb.europa.eu")
				|| u.contains("bis.org") || u.contains("opec.org") || u.contains("who.int") || u.contains("wto.org");
	}

	private static java.util.Map<String, java.util.List<String>> countryAliases() {
		var m = new java.util.HashMap<String, java.util.List<String>>();
		m.put("united states", java.util.List.of("united states", "u.s.", "us", "usa", "america"));
		m.put("netherlands", java.util.List.of("netherlands", "nederland", "dutch"));
		m.put("united kingdom", java.util.List.of("united kingdom", "uk", "u.k.", "britain", "england"));
		m.put("germany", java.util.List.of("germany", "deutschland"));
		m.put("france", java.util.List.of("france", "français"));
		m.put("italy", java.util.List.of("italy", "italia"));
		m.put("china", java.util.List.of("china", "prc"));
		m.put("japan", java.util.List.of("japan", "nihon"));
		return m;
	}

	private static java.util.Map<String, java.util.List<String>> sectorKeywords() {
		var m = new java.util.HashMap<String, java.util.List<String>>();
		m.put("technology", java.util.List.of("semiconductor", "chip", "cloud", "ai", "artificial intelligence",
				"data center", "software", "hardware", "gpu", "foundry"));
		m.put("communication services",
				java.util.List.of("social media", "advertising", "streaming", "telecom", "broadband"));
		m.put("consumer discretionary",
				java.util.List.of("retail", "e-commerce", "ev", "automotive", "apparel", "luxury"));
		m.put("consumer staples", java.util.List.of("grocery", "beverage", "household products", "tobacco"));
		m.put("health care",
				java.util.List.of("fda", "clinical trial", "drug approval", "biotech", "vaccine", "medtech"));
		m.put("financials", java.util.List.of("bank", "loan", "credit", "mortgage", "insurance", "fintech", "basel"));
		m.put("industrials",
				java.util.List.of("manufacturing", "logistics", "aerospace", "defense", "supply chain", "machinery"));
		m.put("energy",
				java.util.List.of("opec", "oil", "gas", "lng", "refinery", "upstream", "downstream", "renewables"));
		m.put("materials", java.util.List.of("mining", "steel", "lithium", "copper", "chemicals", "commodities"));
		m.put("utilities", java.util.List.of("electricity", "grid", "power plant", "tariff", "renewable"));
		m.put("real estate", java.util.List.of("reits", "rent", "occupancy", "commercial real estate", "cap rate"));
		return m;
	}
}