package com.tag.stocktrading.service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

public class CsvExporter implements Closeable {
	private final PrintWriter out;

	public CsvExporter(String path) throws IOException {
		this.out = new PrintWriter(new OutputStreamWriter(new FileOutputStream(path), StandardCharsets.UTF_8));
	}

	public void header(String... cols) {
		row(cols);
	}

	public void row(String... cols) {
		String line = Arrays.stream(cols).map(CsvExporter::esc).collect(Collectors.joining(","));
		out.println(line);
		out.flush();
	}

	public static String fmt(double d) {
		return String.format(Locale.US, "%.3f", d);
	}

	public static String safe(String s) {
		return s == null ? "" : s;
	}

	public static String trim(String s, int max) {
		return (s != null && s.length() > max) ? s.substring(0, max - 1) + "…" : s;
	}

	private static String esc(String s) {
		if (s == null)
			return "";
		boolean need = s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r");
		String t = s.replace("\"", "\"\"");
		return need ? "\"" + t + "\"" : t;
	}

	@Override
	public void close() {
		out.close();
	}
}
